package de.reelorganizer.capture.data

import de.reelorganizer.capture.BuildConfig
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.storage.Storage
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.time.OffsetDateTime

val supabase = createSupabaseClient(BuildConfig.SUPABASE_URL, BuildConfig.SUPABASE_KEY) {
    install(Auth)
    install(Postgrest)
    install(Storage)
}

fun Long.iso(): String = Instant.ofEpochMilli(this).toString()
fun String.millis(): Long = OffsetDateTime.parse(this).toInstant().toEpochMilli()

@Serializable
data class NeuesItem(
    val id: String,
    val shortcode: String,
    val url: String,
    val quelle: String,
    @SerialName("geteilt_am") val geteiltAm: String,
)

/** Felder, die das Handy besitzt (Spaltenrechte in Supabase erlauben nur diese). */
@Serializable
data class HandyFelder(
    val absicht: String?,
    @SerialName("kategorie_hinweis") val kategorieHinweis: String?,
    @SerialName("notiz_text") val notizText: String?,
    @SerialName("notiz_geaendert_am") val notizGeaendertAm: String?,
    val entscheidung: String?,
    @SerialName("wert_neu") val wertNeu: String?,
    @SerialName("review_am") val reviewAm: String?,
    val projekt: String?,
    @SerialName("erneut_am") val erneutAm: String?,
    @SerialName("analyse_modus") val analyseModus: String = "beides",
)

@Serializable
data class ServerItem(
    val id: String,
    val shortcode: String,
    val url: String,
    val quelle: String,
    @SerialName("geteilt_am") val geteiltAm: String,
    val absicht: String? = null,
    @SerialName("kategorie_hinweis") val kategorieHinweis: String? = null,
    @SerialName("notiz_text") val notizText: String? = null,
    @SerialName("notiz_geaendert_am") val notizGeaendertAm: String? = null,
    val status: String,
    val fehler: String? = null,
    val ergebnis: JsonObject? = null,
    @SerialName("verarbeitet_am") val verarbeitetAm: String? = null,
    val entscheidung: String? = null,
    @SerialName("wert_neu") val wertNeu: String? = null,
    @SerialName("review_am") val reviewAm: String? = null,
    val projekt: String? = null,
    @SerialName("analyse_modus") val analyseModus: String = "beides",
    @SerialName("geaendert_am") val geaendertAm: String? = null,
)

@Serializable
data class NeueNachricht(
    val id: String,
    @SerialName("item_id") val itemId: String,
    val rolle: String = "nico",
    val modus: String = "rueckfrage",
    val text: String? = null,
    @SerialName("sprach_pfad") val sprachPfad: String? = null,
    @SerialName("sprach_dauer_s") val sprachDauerS: Int? = null,
    @SerialName("erstellt_am") val erstelltAm: String,
)

@Serializable
data class ServerNachricht(
    val id: String,
    @SerialName("item_id") val itemId: String,
    val rolle: String,
    val modus: String = "rueckfrage",
    val text: String? = null,
    @SerialName("sprach_pfad") val sprachPfad: String? = null,
    @SerialName("sprach_dauer_s") val sprachDauerS: Int? = null,
    val status: String = "offen",
    val fehler: String? = null,
    @SerialName("ergebnis_meta") val ergebnisMeta: JsonObject? = null,
    @SerialName("erstellt_am") val erstelltAm: String,
    @SerialName("geaendert_am") val geaendertAm: String? = null,
)

@Serializable
data class ServerSprachPfad(@SerialName("sprach_pfad") val sprachPfad: String? = null)

@Serializable
data class NeueSprachnotiz(
    val id: String,
    @SerialName("item_id") val itemId: String,
    val pfad: String,
    @SerialName("dauer_s") val dauerS: Int,
    @SerialName("aufgenommen_am") val aufgenommenAm: String,
)

@Serializable
data class ServerSprachnotiz(val id: String, val transkript: String? = null)

@Serializable
data class ServerId(val id: String)

@Serializable
data class ServerPfad(val pfad: String)

@Serializable
data class Geraet(val name: String, @SerialName("zuletzt_gesehen") val zuletztGesehen: String, val info: JsonObject? = null)

@Serializable
data class NeuerAuftrag(@SerialName("angefordert_am") val angefordertAm: String)

@Serializable
data class Auftrag(
    val id: Long,
    @SerialName("angefordert_am") val angefordertAm: String,
    val status: String,
    val meldung: String? = null,
)
