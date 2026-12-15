package de.reelorganizer.capture.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

/**
 * Lokaler Stand eines geteilten Beitrags. Schlüssel ist der Shortcode (Dedupe).
 * lokalVersion != syncVersion heißt: Handy-Felder noch nicht hochgeladen.
 */
@Entity(tableName = "items")
data class ItemEntity(
    @PrimaryKey val shortcode: String,
    val remoteId: String,
    val url: String,
    val quelle: String,
    val geteiltAm: Long,
    val absicht: String? = null,
    val kategorie: String? = null,
    val notizText: String = "",
    val notizGeaendertAm: Long? = null,
    val entscheidung: String? = null,
    val wertNeu: String? = null,
    val reviewAm: Long? = null,
    val projekt: String? = null,
    /** "Erneut versuchen"/"Neu auswerten" angefordert (Server-Trigger setzt dann status = neu). */
    val erneutAm: Long? = null,
    /** Auswertungs-Modus: beides (Standard), audio oder video. */
    val analyseModus: String = "beides",
    val lokalVersion: Int = 1,
    val syncVersion: Int = 0,
    // vom Server (schreibt der PC)
    val status: String = "lokal",
    val fehler: String? = null,
    val ergebnisTitel: String? = null,
    val ergebnisWert: String? = null,
    val ergebnisUrteil: String? = null,
    val ergebnisKategorie: String? = null,
    val ergebnisFazit: String? = null,
    val verarbeitetAm: Long? = null,
    val projektPasst: String? = null,
    val projektKurz: String? = null,
    val ergebnisAnalyse: String? = null,
    val ergebnisVideo: String? = null,
)

@Entity(tableName = "voice")
data class VoiceEntity(
    @PrimaryKey val id: String,
    val shortcode: String,
    val datei: String,
    val dauerS: Int,
    val aufgenommenAm: Long,
    val hochgeladen: Boolean = false,
    val transkript: String? = null,
)

/** Antworten & Projekt-Umsetzungsaufträge zu einem Beitrag (Handy <-> PC). */
@Entity(tableName = "nachrichten", indices = [Index("shortcode")])
data class NachrichtEntity(
    @PrimaryKey val id: String,
    val shortcode: String,
    val rolle: String,
    val modus: String = "rueckfrage",
    val text: String? = null,
    val sprachDatei: String? = null,
    val sprachPfad: String? = null,
    val sprachDauerS: Int? = null,
    val status: String = "lokal",
    val fehler: String? = null,
    val metaBranch: String? = null,
    val metaDateien: Int = 0,
    val erstelltAm: Long,
    val hochgeladen: Boolean = false,
)

/** Ausstehende Löschungen für Supabase (offline-fähig; verhindert Wiederauftauchen beim Abholen). */
@Entity(tableName = "geloescht")
data class GeloeschtEntity(
    @PrimaryKey val shortcode: String,
    val remoteId: String,
    val ergebnisVideo: String? = null,
    val voiceIds: String = "",
    val geloeschtAm: Long,
)

@Dao
interface ItemDao {
    @Query("SELECT * FROM items ORDER BY geteiltAm DESC")
    fun alle(): Flow<List<ItemEntity>>

    @Query("SELECT * FROM items WHERE shortcode = :sc")
    fun item(sc: String): Flow<ItemEntity?>

    @Query("SELECT * FROM items WHERE shortcode = :sc")
    suspend fun itemJetzt(sc: String): ItemEntity?

    @Query("SELECT * FROM items WHERE remoteId = :rid LIMIT 1")
    suspend fun itemVonRemoteId(rid: String): ItemEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun einfuegen(i: ItemEntity): Long

    @Query("UPDATE items SET notizText = :t, notizGeaendertAm = :jetzt, lokalVersion = lokalVersion + 1 WHERE shortcode = :sc")
    suspend fun setzeNotiz(sc: String, t: String, jetzt: Long)

    @Query("UPDATE items SET absicht = :a, lokalVersion = lokalVersion + 1 WHERE shortcode = :sc")
    suspend fun setzeAbsicht(sc: String, a: String?)

    @Query("UPDATE items SET projekt = :p, projektPasst = NULL, projektKurz = NULL, lokalVersion = lokalVersion + 1 WHERE shortcode = :sc")
    suspend fun setzeProjekt(sc: String, p: String?)

    @Query("UPDATE items SET kategorie = :k, lokalVersion = lokalVersion + 1 WHERE shortcode = :sc")
    suspend fun setzeKategorie(sc: String, k: String?)

    @Query("UPDATE items SET analyseModus = :m, lokalVersion = lokalVersion + 1 WHERE shortcode = :sc")
    suspend fun setzeAnalyseModus(sc: String, m: String)

    @Query("UPDATE items SET entscheidung = :e, wertNeu = :w, reviewAm = :jetzt, lokalVersion = lokalVersion + 1 WHERE shortcode = :sc")
    suspend fun setzeReview(sc: String, e: String?, w: String?, jetzt: Long)

    @Query("UPDATE items SET erneutAm = :jetzt, status = 'neu', fehler = NULL, projektPasst = NULL, projektKurz = NULL, lokalVersion = lokalVersion + 1 WHERE shortcode = :sc")
    suspend fun erneut(sc: String, jetzt: Long)

    @Query("UPDATE items SET erneutAm = :jetzt, status = 'neu', fehler = NULL, projektPasst = NULL, projektKurz = NULL, lokalVersion = lokalVersion + 1 WHERE shortcode IN (:codes)")
    suspend fun erneutAlle(codes: List<String>, jetzt: Long)

    /** Neue Sprachnotiz zählt als Notiz-Änderung (PC bewertet neu). */
    @Query("UPDATE items SET notizGeaendertAm = :jetzt, lokalVersion = lokalVersion + 1 WHERE shortcode = :sc")
    suspend fun markiereGeaendert(sc: String, jetzt: Long)

    @Query("SELECT * FROM items WHERE lokalVersion != syncVersion")
    suspend fun ungesendet(): List<ItemEntity>

    @Query("SELECT COUNT(*) FROM items WHERE lokalVersion != syncVersion")
    fun anzahlUngesendet(): Flow<Int>

    @Query("UPDATE items SET syncVersion = :v, remoteId = :rid, status = CASE WHEN status = 'lokal' THEN 'neu' ELSE status END WHERE shortcode = :sc")
    suspend fun gesendet(sc: String, v: Int, rid: String)

    @Query(
        "UPDATE items SET remoteId = :rid, status = :status, fehler = :fehler, ergebnisTitel = :titel, ergebnisWert = :wert, " +
            "ergebnisUrteil = :urteil, ergebnisKategorie = :kategorie, ergebnisFazit = :fazit, verarbeitetAm = :verarbeitetAm, " +
            "projektPasst = :projektPasst, projektKurz = :projektKurz, ergebnisAnalyse = :analyse, ergebnisVideo = :video WHERE shortcode = :sc"
    )
    suspend fun serverStand(
        sc: String, rid: String, status: String, fehler: String?, titel: String?, wert: String?,
        urteil: String?, kategorie: String?, fazit: String?, verarbeitetAm: Long?,
        projektPasst: String?, projektKurz: String?, analyse: String?, video: String?,
    )

    @Insert
    suspend fun voiceEinfuegen(v: VoiceEntity)

    @Query("SELECT * FROM voice WHERE shortcode = :sc ORDER BY aufgenommenAm")
    fun voice(sc: String): Flow<List<VoiceEntity>>

    @Query("SELECT * FROM voice WHERE hochgeladen = 0")
    suspend fun ungesendeteVoice(): List<VoiceEntity>

    @Query("SELECT COUNT(*) FROM voice WHERE hochgeladen = 0")
    fun anzahlVoiceUngesendet(): Flow<Int>

    @Query("UPDATE voice SET hochgeladen = 1 WHERE id = :id")
    suspend fun voiceGesendet(id: String)

    @Query("UPDATE voice SET transkript = :t WHERE id = :id")
    suspend fun voiceTranskript(id: String, t: String)

    @Query("SELECT id FROM voice WHERE hochgeladen = 1 AND transkript IS NULL")
    suspend fun voiceOhneTranskript(): List<String>

    @Query("SELECT COUNT(*) FROM items")
    suspend fun anzahl(): Int

    @Query("SELECT * FROM nachrichten WHERE shortcode = :sc ORDER BY erstelltAm ASC")
    fun nachrichten(sc: String): Flow<List<NachrichtEntity>>

    @Query("SELECT * FROM nachrichten WHERE id = :id")
    suspend fun nachrichtJetzt(id: String): NachrichtEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun nachrichtSpeichern(n: NachrichtEntity)

    @Query("SELECT * FROM nachrichten WHERE hochgeladen = 0 ORDER BY erstelltAm ASC")
    suspend fun ungesendeteNachrichten(): List<NachrichtEntity>

    @Query("SELECT COUNT(*) FROM nachrichten WHERE hochgeladen = 0")
    fun anzahlNachrichtenUngesendet(): Flow<Int>

    @Query("SELECT COUNT(*) FROM nachrichten WHERE rolle = 'nico' AND status IN ('lokal', 'offen', 'in_arbeit')")
    fun anzahlNachrichtenOffen(): Flow<Int>

    @Query("SELECT COUNT(*) FROM nachrichten")
    suspend fun anzahlNachrichten(): Int

    @Query("SELECT (SELECT COUNT(*) FROM items WHERE status IN ('neu', 'in_arbeit')) + (SELECT COUNT(*) FROM nachrichten WHERE rolle = 'nico' AND status IN ('offen', 'in_arbeit'))")
    suspend fun anzahlAusstehend(): Int

    @Query("UPDATE nachrichten SET hochgeladen = 1, sprachPfad = COALESCE(:pfad, sprachPfad), status = CASE WHEN status = 'lokal' THEN 'offen' ELSE status END WHERE id = :id")
    suspend fun nachrichtGesendet(id: String, pfad: String?)

    @Query("SELECT * FROM nachrichten WHERE shortcode IN (:codes)")
    suspend fun nachrichtenFuer(codes: List<String>): List<NachrichtEntity>

    @Query("DELETE FROM nachrichten WHERE shortcode IN (:codes)")
    suspend fun nachrichtenLoeschenFuer(codes: List<String>)

    @Query("SELECT * FROM items WHERE shortcode IN (:codes)")
    suspend fun itemsFuer(codes: List<String>): List<ItemEntity>

    @Query("SELECT * FROM voice WHERE shortcode IN (:codes)")
    suspend fun voicesFuer(codes: List<String>): List<VoiceEntity>

    @Query("DELETE FROM voice WHERE shortcode IN (:codes)")
    suspend fun voiceLoeschenFuer(codes: List<String>)

    @Query("DELETE FROM items WHERE shortcode IN (:codes)")
    suspend fun itemsLoeschen(codes: List<String>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun geloeschtMerken(liste: List<GeloeschtEntity>)

    @Query("SELECT * FROM geloescht ORDER BY geloeschtAm")
    suspend fun geloeschte(): List<GeloeschtEntity>

    @Query("SELECT shortcode FROM geloescht")
    suspend fun geloeschteCodes(): List<String>

    @Query("SELECT COUNT(*) FROM geloescht")
    fun anzahlGeloescht(): Flow<Int>

    @Query("DELETE FROM geloescht WHERE shortcode = :sc")
    suspend fun geloeschtEntfernen(sc: String): Int

    /** Löscht lokal in einer Transaktion und merkt die Einträge zum Entfernen auf Supabase vor. */
    @Transaction
    suspend fun lokalLoeschen(codes: List<String>, jetzt: Long): Triple<List<ItemEntity>, List<VoiceEntity>, List<NachrichtEntity>> {
        if (codes.isEmpty()) return Triple(emptyList(), emptyList(), emptyList())
        val items = mutableListOf<ItemEntity>()
        val voices = mutableListOf<VoiceEntity>()
        val nachrichten = mutableListOf<NachrichtEntity>()
        for (teil in codes.chunked(500)) {
            val teilItems = itemsFuer(teil)
            val teilVoices = voicesFuer(teil)
            val teilNachrichten = nachrichtenFuer(teil)
            items += teilItems
            voices += teilVoices
            nachrichten += teilNachrichten
            val voiceIdsNachCode = buildMap<String, MutableList<String>> {
                teilVoices.forEach { v -> getOrPut(v.shortcode) { mutableListOf() }.add(v.id) }
                teilNachrichten.filter { it.sprachDatei != null || it.sprachPfad != null }
                    .forEach { n -> getOrPut(n.shortcode) { mutableListOf() }.add(n.id) }
            }.mapValues { (_, l) -> l.joinToString(",") }
            if (teilItems.isNotEmpty()) {
                geloeschtMerken(
                    teilItems.map {
                        GeloeschtEntity(
                            shortcode = it.shortcode,
                            remoteId = it.remoteId,
                            ergebnisVideo = it.ergebnisVideo,
                            voiceIds = voiceIdsNachCode[it.shortcode].orEmpty(),
                            geloeschtAm = jetzt,
                        )
                    }
                )
            }
            nachrichtenLoeschenFuer(teil)
            voiceLoeschenFuer(teil)
            itemsLoeschen(teil)
        }
        return Triple(items, voices, nachrichten)
    }

    /** Erfasst einen Beitrag und hebt eine ggf. noch offene Lösch-Vormerkung desselben Shortcodes sauber auf. */
    @Transaction
    suspend fun erfassenAtomar(item: ItemEntity, jetzt: Long): Boolean {
        val warGeloescht = geloeschtEntfernen(item.shortcode) > 0
        val ziel = if (warGeloescht) item.copy(erneutAm = jetzt) else item
        return einfuegen(ziel) != -1L
    }

    /** Speichert eine Sprachnotiz nur, solange der zugehörige Beitrag noch existiert. */
    @Transaction
    suspend fun sprachnotizAtomar(v: VoiceEntity, jetzt: Long): Boolean {
        if (itemJetzt(v.shortcode) == null) return false
        voiceEinfuegen(v)
        markiereGeaendert(v.shortcode, jetzt)
        return true
    }

    /** Speichert eine Antwort/Umsetzungs-Nachricht nur, solange der zugehörige Beitrag noch existiert. */
    @Transaction
    suspend fun nachrichtAtomar(n: NachrichtEntity): Boolean {
        if (itemJetzt(n.shortcode) == null) return false
        nachrichtSpeichern(n)
        return true
    }
}

@Database(entities = [ItemEntity::class, VoiceEntity::class, GeloeschtEntity::class, NachrichtEntity::class], version = 6, exportSchema = false)
abstract class AppDb : RoomDatabase() {
    abstract fun dao(): ItemDao

    companion object {
        fun erstellen(ctx: Context): AppDb =
            Room.databaseBuilder(ctx, AppDb::class.java, "reel-inbox.db")
                .addMigrations(V1_V2, V2_V3, V3_V4, V4_V5, V5_V6).build()

        /** Auswertungs-Modus (Audio/Video) und Antworten/Projekt-Aufträge. */
        private val V5_V6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE items ADD COLUMN analyseModus TEXT NOT NULL DEFAULT 'beides'")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `nachrichten` (" +
                        "`id` TEXT NOT NULL, " +
                        "`shortcode` TEXT NOT NULL, " +
                        "`rolle` TEXT NOT NULL, " +
                        "`modus` TEXT NOT NULL, " +
                        "`text` TEXT, " +
                        "`sprachDatei` TEXT, " +
                        "`sprachPfad` TEXT, " +
                        "`sprachDauerS` INTEGER, " +
                        "`status` TEXT NOT NULL, " +
                        "`fehler` TEXT, " +
                        "`metaBranch` TEXT, " +
                        "`metaDateien` INTEGER NOT NULL, " +
                        "`erstelltAm` INTEGER NOT NULL, " +
                        "`hochgeladen` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`id`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_nachrichten_shortcode` ON `nachrichten` (`shortcode`)")
            }
        }

        /** Offline-fähige Lösch-Warteschlange für Supabase. */
        private val V4_V5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `geloescht` (" +
                        "`shortcode` TEXT NOT NULL, " +
                        "`remoteId` TEXT NOT NULL, " +
                        "`ergebnisVideo` TEXT, " +
                        "`voiceIds` TEXT NOT NULL, " +
                        "`geloeschtAm` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`shortcode`))"
                )
            }
        }

        /** Erneut versuchen / neu auswerten. */
        private val V3_V4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE items ADD COLUMN erneutAm INTEGER")
            }
        }

        /** Projekt-Check: Projektwahl und Ergebnis. */
        private val V1_V2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE items ADD COLUMN projekt TEXT")
                db.execSQL("ALTER TABLE items ADD COLUMN projektPasst TEXT")
                db.execSQL("ALTER TABLE items ADD COLUMN projektKurz TEXT")
            }
        }

        /** Ganze Analyse (Markdown) und Video-Pfad im Bucket `videos`. */
        private val V2_V3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE items ADD COLUMN ergebnisAnalyse TEXT")
                db.execSQL("ALTER TABLE items ADD COLUMN ergebnisVideo TEXT")
            }
        }
    }
}
