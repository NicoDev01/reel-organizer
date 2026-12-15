package de.reelorganizer.capture.data

import android.content.Context
import de.reelorganizer.capture.App
import de.reelorganizer.capture.capture.Abspieler
import de.reelorganizer.capture.ui.VideoCache
import java.io.File
import java.util.UUID

/** Alle lokalen Schreibvorgänge. Jede Änderung zählt lokalVersion hoch -> wird beim nächsten Sync hochgeladen. */
object Repo {
    private val dao get() = App.db.dao()
    private fun jetzt() = System.currentTimeMillis()

    /** Legt den Beitrag an, falls neu. true = neu, false = gab es schon. */
    suspend fun erfassen(link: Link): Boolean {
        val t = jetzt()
        return dao.erfassenAtomar(
            ItemEntity(
                shortcode = link.shortcode,
                remoteId = UUID.randomUUID().toString(),
                url = link.url,
                quelle = link.quelle,
                geteiltAm = t,
            ),
            t,
        )
    }

    suspend fun notiz(sc: String, text: String) = dao.setzeNotiz(sc, text, jetzt())
    suspend fun absicht(sc: String, a: String?) = dao.setzeAbsicht(sc, a)
    suspend fun projekt(sc: String, p: String?) {
        Projekte.gemerkt(p)
        dao.setzeProjekt(sc, p)
    }
    suspend fun kategorie(sc: String, k: String?) = dao.setzeKategorie(sc, k)
    suspend fun analyseModus(sc: String, m: String) = dao.setzeAnalyseModus(sc, m)
    suspend fun review(sc: String, entscheidung: String?, wert: String?) = dao.setzeReview(sc, entscheidung, wert, jetzt())
    suspend fun erneut(sc: String) = dao.erneut(sc, jetzt())
    suspend fun erneutAlle(codes: Collection<String>) {
        val eindeutig = codes.distinct()
        if (eindeutig.isNotEmpty()) dao.erneutAlle(eindeutig, jetzt())
    }

    /** Löscht Beiträge lokal samt Sprachnotiz-Dateien, Antwort-Audios und Video-Cache und merkt sie zum Entfernen in Supabase vor. */
    suspend fun loeschen(ctx: Context, codes: Collection<String>) {
        val eindeutig = codes.distinct()
        if (eindeutig.isEmpty()) return
        Abspieler.stoppen()
        val (items, voices, nachrichten) = dao.lokalLoeschen(eindeutig, jetzt())
        voices.forEach { v -> runCatching { File(v.datei).delete() } }
        nachrichten.mapNotNull { it.sprachDatei }.forEach { p -> runCatching { File(p).delete() } }
        items.forEach { it.ergebnisVideo?.let { pfad -> VideoCache.entfernen(ctx, pfad) } }
    }

    fun neueVoiceDatei(ctx: Context): File = File(File(ctx.filesDir, "voice"), "${UUID.randomUUID()}.m4a")

    suspend fun sprachnotiz(sc: String, datei: File, sekunden: Int) {
        val t = jetzt()
        val gespeichert = dao.sprachnotizAtomar(
            VoiceEntity(datei.nameWithoutExtension, sc, datei.absolutePath, sekunden, t),
            t,
        )
        if (!gespeichert) runCatching { datei.delete() }
    }

    suspend fun nachrichtText(sc: String, text: String, modus: String): Boolean {
        val sauber = text.trim()
        if (sauber.isEmpty()) return false
        return dao.nachrichtAtomar(
            NachrichtEntity(
                id = UUID.randomUUID().toString(),
                shortcode = sc,
                rolle = "nico",
                modus = modus,
                text = sauber,
                status = "lokal",
                erstelltAm = jetzt(),
                hochgeladen = false,
            )
        )
    }

    suspend fun nachrichtVoice(sc: String, datei: File, sekunden: Int, modus: String): Boolean {
        val gespeichert = dao.nachrichtAtomar(
            NachrichtEntity(
                id = datei.nameWithoutExtension,
                shortcode = sc,
                rolle = "nico",
                modus = modus,
                sprachDatei = datei.absolutePath,
                sprachDauerS = sekunden,
                status = "lokal",
                erstelltAm = jetzt(),
                hochgeladen = false,
            )
        )
        if (!gespeichert) runCatching { datei.delete() }
        return gespeichert
    }
}
