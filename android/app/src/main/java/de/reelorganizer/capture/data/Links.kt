package de.reelorganizer.capture.data

import java.security.MessageDigest

data class Link(val url: String, val shortcode: String, val quelle: String)

/** Liest den geteilten Text, entfernt Tracking und bestimmt einen stabilen Schlüssel. */
object Links {
    private val URL = Regex("""https?://\S+""")
    private val INSTAGRAM = Regex("""instagram\.com/(?:[A-Za-z0-9_.]+/)?(reels?|p|tv)/([A-Za-z0-9_-]+)""")
    private val YT_KURZ = Regex("""youtu\.be/([\w-]{11})""")
    private val YT = Regex("""youtube\.com/(?:watch\?(?:.*&)?v=|shorts/)([\w-]{11})""")
    private val X = Regex("""(?:x|twitter)\.com/([A-Za-z0-9_]+)/status/(\d+)""")

    fun lesen(text: String?): Link? {
        val url = text?.let { URL.find(it)?.value?.trimEnd('.', ',', ')', '"') } ?: return null
        INSTAGRAM.find(url)?.let {
            val (art, sc) = it.destructured
            val pfad = if (art.startsWith("reel")) "reel" else art
            return Link("https://www.instagram.com/$pfad/$sc/", sc, "instagram")
        }
        (YT_KURZ.find(url) ?: YT.find(url))?.let {
            val id = it.groupValues[1]
            val shorts = url.contains("/shorts/")
            val norm = if (shorts) "https://www.youtube.com/shorts/$id" else "https://www.youtube.com/watch?v=$id"
            return Link(norm, "yt-$id", "youtube")
        }
        X.find(url)?.let {
            val (user, id) = it.destructured
            return Link("https://x.com/$user/status/$id", "x-$id", "x")
        }
        val ohneQuery = url.substringBefore('#')
        return Link(ohneQuery, "web-" + sha1(ohneQuery).take(10), "web")
    }

    private fun sha1(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}

object Auswahl {
    val absichten = listOf(
        "ausprobieren" to "Ausprobieren",
        "nachbauen" to "Nachbauen",
        "lernen" to "Lernen",
        "echt-pruefen" to "Echt?",
        "inspiration" to "Inspiration",
        "merken" to "Nur merken",
    )
    val kategorien = listOf(
        "ai-tools" to "KI-Tools",
        "ai-video" to "KI-Video",
        "claude-und-prompts" to "Claude & Prompts",
        "dev-tools-und-repos" to "Dev-Tools",
        "app-dev" to "App-Dev",
        "app-design" to "App-Design",
        "webdesign" to "Webdesign",
        "3d-und-blender" to "3D & Blender",
        "business-und-steuern" to "Business & Steuern",
        "privat" to "Privat",
        "ui-referenzen" to "UI-Referenz",
    )
    val entscheidungen = listOf("behalten" to "Behalten", "spaeter" to "Später", "verwerfen" to "Verwerfen")
    val analyseModi = listOf(
        "beides" to "Audio + Video",
        "audio" to "Nur Audio",
        "video" to "Nur Video",
    )

    fun label(liste: List<Pair<String, String>>, key: String?) = liste.firstOrNull { it.first == key }?.second
}
