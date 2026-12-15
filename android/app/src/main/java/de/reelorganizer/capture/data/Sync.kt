package de.reelorganizer.capture.data

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import de.reelorganizer.capture.App
import de.reelorganizer.capture.R
import de.reelorganizer.capture.ui.MainActivity
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.exceptions.RestException
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.storage.storage
import io.ktor.http.ContentType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.concurrent.TimeUnit

/** Abgleich Handy <-> Supabase. Handy schickt Erfassung/Review, holt Status/Ergebnis/Transkript. */
object Sync {
    private val mutex = Mutex()

    /** false = nicht angemeldet, nichts getan. */
    suspend fun alles(): Boolean = mutex.withLock {
        supabase.auth.awaitInitialization()
        val user = supabase.auth.currentUserOrNull() ?: return false
        val fehlerLoeschen = runCatching { loeschenAufServer(user.id) }.exceptionOrNull()
        val fehlerHochladen = runCatching { hochladen(user.id) }.exceptionOrNull() // Ergebnisse trotzdem abholen
        abholen()
        (fehlerLoeschen ?: fehlerHochladen)?.let { throw it }
        true
    }

    /** Entfernt vorgemerkte Löschungen in Supabase (erst Storage-Sprachnotizen, dann Item inkl. CASCADE). */
    private suspend fun loeschenAufServer(uid: String) {
        val dao = App.db.dao()
        var fehler: Exception? = null
        for (g in dao.geloeschte()) try {
            // Falls derselbe Beitrag inzwischen lokal neu erfasst wurde, nicht löschen
            if (dao.itemJetzt(g.shortcode) != null) {
                dao.geloeschtEntfernen(g.shortcode)
                continue
            }
            val serverId = supabase.from("items").select(Columns.list("id")) {
                filter { eq("shortcode", g.shortcode) }
            }.decodeList<ServerId>().firstOrNull()?.id

            val voicePfade = buildSet {
                if (serverId != null) {
                    runCatching {
                        supabase.from("sprachnotizen").select(Columns.list("pfad")) {
                            filter { eq("item_id", serverId) }
                        }.decodeList<ServerPfad>().forEach { add(it.pfad) }
                    }
                    runCatching {
                        supabase.from("nachrichten").select(Columns.list("sprach_pfad")) {
                            filter { eq("item_id", serverId) }
                        }.decodeList<ServerSprachPfad>().mapNotNull { it.sprachPfad }.forEach { add(it) }
                    }
                }
                g.voiceIds.split(',').filter { it.isNotBlank() }.forEach { vid ->
                    add("$uid/${g.remoteId}/$vid.m4a")
                    if (serverId != null && serverId != g.remoteId) add("$uid/$serverId/$vid.m4a")
                }
            }.toList()

            if (voicePfade.isNotEmpty()) {
                runCatching { supabase.storage.from("voice").delete(voicePfade) }
            }
            g.ergebnisVideo?.let { pfad ->
                runCatching { supabase.storage.from("videos").delete(pfad) }
            }
            if (serverId != null) {
                supabase.from("items").delete {
                    filter { eq("shortcode", g.shortcode) }
                }
            }
            dao.geloeschtEntfernen(g.shortcode)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            android.util.Log.w("ReelSync", "Löschen von ${g.shortcode} fehlgeschlagen", e)
            fehler = e
        }
        fehler?.let { throw it }
    }

    private suspend fun hochladen(uid: String) {
        val dao = App.db.dao()
        var fehler: Exception? = null // ein kaputter Eintrag soll die anderen nicht aufhalten
        for (i in dao.ungesendet()) try {
            if (dao.itemJetzt(i.shortcode) == null) continue // zwischenzeitlich gelöscht
            supabase.from("items").upsert(NeuesItem(i.remoteId, i.shortcode, i.url, i.quelle, i.geteiltAm.iso())) {
                onConflict = "shortcode"
                ignoreDuplicates = true
            }
            val server = supabase.from("items").update(
                HandyFelder(
                    absicht = i.absicht,
                    kategorieHinweis = i.kategorie,
                    notizText = i.notizText.ifBlank { null },
                    notizGeaendertAm = i.notizGeaendertAm?.iso(),
                    entscheidung = i.entscheidung,
                    wertNeu = i.wertNeu,
                    reviewAm = i.reviewAm?.iso(),
                    projekt = i.projekt,
                    erneutAm = i.erneutAm?.iso(),
                    analyseModus = i.analyseModus,
                )
            ) {
                select()
                filter { eq("shortcode", i.shortcode) }
            }.decodeSingle<ServerItem>()
            dao.gesendet(i.shortcode, i.lokalVersion, server.id)
        } catch (e: RestException) {
            android.util.Log.w("ReelSync", "Eintrag ${i.shortcode} abgelehnt", e)
            fehler = e
        }
        for (v in dao.ungesendeteVoice()) {
            val item = dao.itemJetzt(v.shortcode) ?: continue
            if (item.syncVersion == 0) continue // Item noch nicht oben
            val datei = File(v.datei)
            if (!datei.exists()) { dao.voiceGesendet(v.id); continue }
            val pfad = "$uid/${item.remoteId}/${v.id}.m4a"
            try {
                supabase.storage.from("voice").upload(pfad, datei.readBytes()) {
                    upsert = false
                    contentType = ContentType.parse("audio/mp4")
                }
            } catch (e: RestException) {
                if (!(e.message ?: "").contains("exists", ignoreCase = true)) throw e // Wiederholung: Datei schon da
            }
            supabase.from("sprachnotizen").upsert(
                NeueSprachnotiz(v.id, item.remoteId, pfad, v.dauerS, v.aufgenommenAm.iso())
            ) {
                onConflict = "id"
                ignoreDuplicates = true
            }
            dao.voiceGesendet(v.id)
        }
        for (n in dao.ungesendeteNachrichten()) try {
            val item = dao.itemJetzt(n.shortcode) ?: continue
            if (item.syncVersion == 0) continue // Item noch nicht oben
            var sprachPfad = n.sprachPfad
            if (n.sprachDatei != null) {
                val datei = File(n.sprachDatei)
                if (datei.exists()) {
                    val pfad = "$uid/${item.remoteId}/${n.id}.m4a"
                    try {
                        supabase.storage.from("voice").upload(pfad, datei.readBytes()) {
                            upsert = false
                            contentType = ContentType.parse("audio/mp4")
                        }
                    } catch (e: RestException) {
                        if (!(e.message ?: "").contains("exists", ignoreCase = true)) throw e
                    }
                    sprachPfad = pfad
                }
            }
            if (n.text.isNullOrBlank() && sprachPfad == null) {
                dao.nachrichtGesendet(n.id, null)
                continue
            }
            supabase.from("nachrichten").upsert(
                NeueNachricht(
                    id = n.id,
                    itemId = item.remoteId,
                    rolle = "nico",
                    modus = n.modus,
                    text = n.text?.ifBlank { null },
                    sprachPfad = sprachPfad,
                    sprachDauerS = n.sprachDauerS,
                    erstelltAm = n.erstelltAm.iso(),
                )
            ) {
                onConflict = "id"
                ignoreDuplicates = true
            }
            dao.nachrichtGesendet(n.id, sprachPfad)
        } catch (e: RestException) {
            android.util.Log.w("ReelSync", "Nachricht ${n.id} abgelehnt", e)
            fehler = e
        }
        fehler?.let { throw it } // später erneut versuchen
    }

    /** Letzter Kontakt des PC-Dienstes (kommt beim Abholen mit, ohne eigene Abfrage). */
    val pcZuletzt = MutableStateFlow<Long?>(null)

    private const val STAND = "abgleich_stand"
    private const val NACHRICHTEN_STAND = "nachrichten_stand"

    /**
     * Holt nur, was sich seit dem letzten Abgleich am Server geändert hat (Spalte geaendert_am, Trigger in Supabase).
     * Der Stand ist eine Serverzeit, daher spielt die Uhr des Handys keine Rolle. Leere lokale DB → einmal alles.
     */
    private suspend fun abholen() {
        val dao = App.db.dao()
        val stand = App.prefs.getString(STAND, null)?.takeIf { dao.anzahl() > 0 }
        val server = supabase.from("items").select {
            if (stand != null) filter { gte("geaendert_am", stand) }
        }.decodeList<ServerItem>()
        val geloescht = dao.geloeschteCodes().toSet()
        val neuFertig = mutableListOf<Pair<String, String>>() // (shortcode, titel)
        for (s in server) {
            if (s.shortcode in geloescht) continue // lokal zum Löschen vorgemerkt – nicht wiederherstellen
            val e = s.ergebnis
            val lokal = dao.itemJetzt(s.shortcode)
            if (lokal == null) { // z. B. nach Neuinstallation
                dao.einfuegen(
                    ItemEntity(
                        shortcode = s.shortcode, remoteId = s.id, url = s.url, quelle = s.quelle,
                        geteiltAm = s.geteiltAm.millis(), absicht = s.absicht, kategorie = s.kategorieHinweis,
                        notizText = s.notizText ?: "", notizGeaendertAm = s.notizGeaendertAm?.millis(),
                        entscheidung = s.entscheidung, wertNeu = s.wertNeu, reviewAm = s.reviewAm?.millis(),
                        projekt = s.projekt, analyseModus = s.analyseModus,
                        lokalVersion = 0, syncVersion = 0,
                    )
                )
            } else if (lokal.lokalVersion != lokal.syncVersion) {
                // Lokale Änderung noch nicht hochgeladen (z. B. Rerun nach Upload-Fehler) – nicht mit altem Server-Status überschreiben
                continue
            } else if (lokal.status in setOf("lokal", "neu", "in_arbeit") && s.status == "fertig") {
                neuFertig += s.shortcode to (e.text("titel") ?: "Reel-Analyse")
            }
            // Projekt-Check nur anzeigen, wenn er zum aktuell gewählten Projekt gehört
            val check = (e?.get("projekt_check") as? JsonObject)?.takeIf { it.text("projekt") == (lokal?.projekt ?: s.projekt) }
            dao.serverStand(
                s.shortcode, s.id, s.status, s.fehler, e.text("titel"), e.text("wert"), e.text("urteil"),
                e.text("kategorie"), e.text("fazit"), s.verarbeitetAm?.millis(), check.text("passt"), check.text("kurz"),
                e.text("analyse"), e.text("video"),
            )
        }
        server.maxByOrNull { it.geaendertAm?.millis() ?: 0L }?.geaendertAm?.let { App.prefs.edit().putString(STAND, it).apply() }

        // Antworten & Projekt-Umsetzungen abholen
        val nStand = App.prefs.getString(NACHRICHTEN_STAND, null)?.takeIf { dao.anzahlNachrichten() > 0 }
        val serverNachrichten = supabase.from("nachrichten").select {
            if (nStand != null) filter { gte("geaendert_am", nStand) }
        }.decodeList<ServerNachricht>()
        val neueAntworten = mutableListOf<Triple<String, String, String>>() // (shortcode, titel, text)
        for (sn in serverNachrichten) {
            val item = dao.itemVonRemoteId(sn.itemId) ?: continue
            if (item.shortcode in geloescht) continue
            val lokal = dao.nachrichtJetzt(sn.id)
            val meta = sn.ergebnisMeta
            val dateien = (meta?.get("dateien") as? JsonArray)?.size ?: 0
            if (lokal == null && sn.rolle == "claude" && nStand != null) {
                val kopf = if (sn.modus == "umsetzen") "Umsetzung fertig" else "Antwort von Claude"
                neueAntworten += Triple(item.shortcode, kopf, item.ergebnisTitel ?: sn.text.orEmpty().take(80))
            }
            dao.nachrichtSpeichern(
                NachrichtEntity(
                    id = sn.id,
                    shortcode = item.shortcode,
                    rolle = sn.rolle,
                    modus = sn.modus,
                    text = sn.text ?: lokal?.text,
                    sprachDatei = lokal?.sprachDatei,
                    sprachPfad = sn.sprachPfad ?: lokal?.sprachPfad,
                    sprachDauerS = sn.sprachDauerS ?: lokal?.sprachDauerS,
                    status = sn.status,
                    fehler = sn.fehler,
                    metaBranch = meta.text("branch"),
                    metaDateien = dateien,
                    erstelltAm = sn.erstelltAm.millis(),
                    hochgeladen = true,
                )
            )
        }
        serverNachrichten.maxByOrNull { it.geaendertAm?.millis() ?: 0L }?.geaendertAm?.let {
            App.prefs.edit().putString(NACHRICHTEN_STAND, it).apply()
        }

        if (!App.sichtbar) {
            if (neuFertig.size == 1) {
                benachrichtigen("Analyse fertig", neuFertig[0].second, neuFertig[0].first)
            } else if (neuFertig.size > 1) {
                benachrichtigen("${neuFertig.size} Analysen fertig", neuFertig.first().second, neuFertig.first().first)
            }
            neueAntworten.lastOrNull()?.let { (sc, kopf, text) -> benachrichtigen(kopf, text, sc) }
        }
        hintergrundAbrufAktualisieren(dao.anzahlAusstehend() > 0)

        // Transkripte nur für eigene Sprachnotizen, die noch keins haben
        val ohne = dao.voiceOhneTranskript()
        if (ohne.isNotEmpty()) {
            supabase.from("sprachnotizen").select(Columns.list("id", "transkript")) {
                filter { isIn("id", ohne) }
            }.decodeList<ServerSprachnotiz>().forEach { n -> n.transkript?.let { dao.voiceTranskript(n.id, it) } }
        }
        // PC-Status und Projektordner (für „Für Projekt prüfen“), lokal gemerkt, damit das Teilen-Sheet sie sofort hat
        val pc = supabase.from("geraete").select { filter { eq("name", "pc") } }.decodeList<Geraet>().firstOrNull()
        pcZuletzt.value = pc?.zuletztGesehen?.millis()
        pc?.info?.get("projekte")?.let { el -> (el as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull } }
            ?.let { Projekte.speichern(it) }
    }

    private fun JsonObject?.text(key: String): String? = (this?.get(key) as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull

    private fun benachrichtigen(titel: String, text: String, shortcode: String) {
        val ctx = App.instanz
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val intent = Intent(ctx, MainActivity::class.java).apply {
            putExtra("shortcode", shortcode)
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            ctx, shortcode.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(ctx, App.KANAL_FERTIG)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(titel)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        runCatching { NotificationManagerCompat.from(ctx).notify(shortcode.hashCode(), n) }
    }

    /** Solange etwas am PC aussteht, alle 15 Min. im Hintergrund nachsehen – danach automatisch stoppen (0 Akku-Verbrauch im Leerlauf). */
    private fun hintergrundAbrufAktualisieren(aktiv: Boolean) {
        val wm = WorkManager.getInstance(App.instanz)
        if (aktiv) {
            val req = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            wm.enqueueUniquePeriodicWork("ergebnis_poll", ExistingPeriodicWorkPolicy.KEEP, req)
        } else {
            wm.cancelUniqueWork("ergebnis_poll")
        }
    }

    /** Upload im Hintergrund einplanen (läuft, sobald Netz da ist; Wiederholung bei Fehlern).
     *  REPLACE: Neues Teilen wartet nicht hinter einem Versuch, der gerade in langer Wartezeit hängt. */
    fun planen(ctx: Context) {
        val req = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("sync", ExistingWorkPolicy.REPLACE, req)
    }
}

class SyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = try {
        Sync.alles()
        Result.success()
    } catch (e: Exception) {
        android.util.Log.w("ReelSync", "Abgleich fehlgeschlagen (Versuch $runAttemptCount)", e)
        if (runAttemptCount < 8) Result.retry() else Result.failure()
    }
}
