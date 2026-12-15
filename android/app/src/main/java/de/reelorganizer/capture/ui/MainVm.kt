package de.reelorganizer.capture.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.reelorganizer.capture.App
import de.reelorganizer.capture.data.Auftrag
import de.reelorganizer.capture.data.Geraet
import de.reelorganizer.capture.data.NeuerAuftrag
import de.reelorganizer.capture.data.Repo
import de.reelorganizer.capture.data.Sync
import de.reelorganizer.capture.data.iso
import de.reelorganizer.capture.data.millis
import de.reelorganizer.capture.data.supabase
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.providers.builtin.Email
import io.github.jan.supabase.auth.status.SessionStatus
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Order
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

data class PcStatus(val online: Boolean, val zuletzt: Long?)

class MainVm(app: Application) : AndroidViewModel(app) {
    private val dao = App.db.dao()

    /** null = wird noch geprüft */
    val angemeldet: StateFlow<Boolean?> = supabase.auth.sessionStatus.map {
        when (it) {
            is SessionStatus.Authenticated -> true
            is SessionStatus.NotAuthenticated -> false
            is SessionStatus.RefreshFailure -> true
            is SessionStatus.Initializing -> null
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val items = dao.alle().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val ungesendet = combine(
        dao.anzahlUngesendet(),
        dao.anzahlVoiceUngesendet(),
        dao.anzahlGeloescht(),
        dao.anzahlNachrichtenUngesendet(),
    ) { a, b, c, d -> a + b + c + d }
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    val offeneNachrichten = dao.anzahlNachrichtenOffen().stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    val pc = MutableStateFlow<PcStatus?>(null)
    val auftrag = MutableStateFlow<Auftrag?>(null)
    val beschaeftigt = MutableStateFlow(false)
    val meldung = MutableStateFlow<String?>(null)

    fun anmelden(mail: String, passwort: String) = viewModelScope.launch {
        meldung.value = null
        anmeldungLaeuft.value = true
        try {
            supabase.auth.signInWith(Email) {
                email = mail.trim()
                password = passwort
            }
            Sync.planen(getApplication())
            aktualisieren()
        } catch (e: Exception) {
            meldung.value = "Anmeldung fehlgeschlagen: ${e.message?.lineSequence()?.firstOrNull()}"
        } finally {
            anmeldungLaeuft.value = false
        }
    }

    val laedt = MutableStateFlow(false)
    val anmeldungLaeuft = MutableStateFlow(false)

    /** Setzt die Activity (onStart/onStop). Im Hintergrund fragt die App nichts ab. */
    val sichtbar = MutableStateFlow(false)
    private var zuletztAbgeglichen = 0L

    /** Beim Öffnen höchstens alle 60 s abgleichen (z. B. kurz zu Instagram und zurück); Runterziehen erzwingt es. */
    fun aktualisieren(erzwingen: Boolean = false) = viewModelScope.launch {
        if (laedt.value || angemeldet.value != true) return@launch
        if (!erzwingen && System.currentTimeMillis() - zuletztAbgeglichen < 60_000) return@launch
        laedt.value = true
        try {
            Sync.alles()
            zuletztAbgeglichen = System.currentTimeMillis()
            ladePc()
            if (!beschaeftigt.value) meldung.value = null
            laufendenAuftragFortsetzen()
        } catch (e: Exception) {
            android.util.Log.w("ReelSync", "Abgleich fehlgeschlagen", e)
            meldung.value = "Offline – Änderungen werden später hochgeladen"
        } finally {
            laedt.value = false
        }
    }

    private fun ladePc() {  // Stand kommt mit dem Abgleich, keine eigene Abfrage
        val zuletzt = Sync.pcZuletzt.value
        pc.value = PcStatus(zuletzt != null && System.currentTimeMillis() - zuletzt < 11 * 60_000, zuletzt)
    }

    /** Lädt alles hoch und bittet den PC per Auftrag (Realtime-Push) um sofortige Verarbeitung. */
    fun uebermitteln() = viewModelScope.launch {
        if (beschaeftigt.value) return@launch
        beschaeftigt.value = true
        meldung.value = null
        try {
            Sync.alles()
            val a = supabase.from("sync_auftraege").insert(NeuerAuftrag(System.currentTimeMillis().iso())) {
                select()
            }.decodeSingle<Auftrag>()
            beobachten(a)
        } catch (e: Exception) {
            meldung.value = "Übermitteln fehlgeschlagen: ${e.message?.lineSequence()?.firstOrNull()}"
        } finally {
            beschaeftigt.value = false
        }
    }

    /**
     * Schaut alle 20 s nach dem Auftrag, aber nur solange die App offen ist (max. 15 Min.).
     * Geht die App in den Hintergrund, endet das; beim nächsten Öffnen geht es weiter (laufendenAuftragFortsetzen).
     */
    private suspend fun beobachten(a: Auftrag) {
        auftrag.value = a
        val ende = System.currentTimeMillis() + 15 * 60_000
        while (auftrag.value?.status in setOf("offen", "laeuft") && System.currentTimeMillis() < ende && sichtbar.value) {
            delay(20_000)
            if (!sichtbar.value) break
            auftrag.value = supabase.from("sync_auftraege").select { filter { eq("id", a.id) } }.decodeSingle<Auftrag>()
            Sync.alles() // holt nur Geänderte: Zwischenstände (in Arbeit, fertig) erscheinen
            zuletztAbgeglichen = System.currentTimeMillis()
        }
        ladePc()
    }

    /** App neu geöffnet, während der PC noch arbeitet: Fortschritt wieder anzeigen. */
    private fun laufendenAuftragFortsetzen() = viewModelScope.launch {
        if (beschaeftigt.value || !sichtbar.value) return@launch
        val a = runCatching {
            supabase.from("sync_auftraege").select {
                filter { isIn("status", listOf("offen", "laeuft")) }
                order("id", Order.DESCENDING)
                limit(1)
            }.decodeList<Auftrag>().firstOrNull()
        }.getOrNull() ?: return@launch
        beschaeftigt.value = true
        try { beobachten(a) } catch (_: Exception) { } finally { beschaeftigt.value = false }
    }

    /** Setzt mehrere Einträge zurück auf "neu" und stößt bei online PC sofort den Lauf an. */
    fun erneutAlle(codes: Set<String>) = viewModelScope.launch {
        if (codes.isEmpty()) return@launch
        Repo.erneutAlle(codes)
        Sync.planen(getApplication())
        if (pc.value?.online == true && !beschaeftigt.value) {
            uebermitteln()
        } else if (angemeldet.value == true) {
            runCatching { Sync.alles() }
                .onFailure { android.util.Log.w("ReelSync", "Erneut-Sync wird im Hintergrund nachgeholt", it) }
        }
    }

    fun nachrichtText(sc: String, text: String, modus: String) = viewModelScope.launch {
        if (!Repo.nachrichtText(sc, text, modus)) return@launch
        nachrichtAnstossen()
    }

    fun nachrichtVoice(sc: String, datei: File, sekunden: Int, modus: String) = viewModelScope.launch {
        if (!Repo.nachrichtVoice(sc, datei, sekunden, modus)) return@launch
        nachrichtAnstossen()
    }

    private fun nachrichtAnstossen() {
        Sync.planen(getApplication())
        if (pc.value?.online == true && !beschaeftigt.value) {
            uebermitteln()
        } else if (angemeldet.value == true) {
            viewModelScope.launch {
                runCatching { Sync.alles() }
                    .onFailure { android.util.Log.w("ReelSync", "Antwort-Upload wird im Hintergrund nachgeholt", it) }
            }
        }
    }

    /** Löscht lokal sofort (samt Sprachnotizen/Video-Cache) und entfernt die Einträge in Supabase (offline-fähig). */
    fun loeschen(codes: Set<String>) = viewModelScope.launch {
        if (codes.isEmpty()) return@launch
        Repo.loeschen(getApplication(), codes)
        Sync.planen(getApplication())
        if (angemeldet.value == true) {
            runCatching { Sync.alles() }
                .onFailure { android.util.Log.w("ReelSync", "Löschen wird im Hintergrund nachgeholt", it) }
        }
    }

    fun abmelden() = viewModelScope.launch { runCatching { supabase.auth.signOut() } }

    init {
        // Sitzung wird beim Start asynchron geladen: sobald sie da ist, einmal abgleichen.
        viewModelScope.launch { angemeldet.collect { if (it == true) aktualisieren() } }
    }
}
