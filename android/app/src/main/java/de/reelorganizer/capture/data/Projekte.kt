package de.reelorganizer.capture.data

import de.reelorganizer.capture.App
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Projektordner am PC (meldet der PC-Dienst), lokal gemerkt.
 * Reihenfolge: zuletzt in der App gewählte Projekte ganz vorn, danach die Aktivitäts-Reihenfolge vom PC.
 */
object Projekte {
    private const val KEY = "projekte"
    private const val KEY_ZULETZT = "projekte_zuletzt"
    private var roh: List<String> = emptyList()
    private var zuletzt: List<String> = emptyList()
    private val _liste = MutableStateFlow<List<String>>(emptyList())
    val liste: StateFlow<List<String>> = _liste

    private fun aktualisieren() {
        val bekannt = roh.toSet()
        val vorn = zuletzt.filter { it in bekannt }
        _liste.value = (vorn + roh).distinct()
    }

    fun laden() {
        roh = App.prefs.getString(KEY, "").orEmpty().split("\n").filter { it.isNotBlank() }
        zuletzt = App.prefs.getString(KEY_ZULETZT, "").orEmpty().split("\n").filter { it.isNotBlank() }
        aktualisieren()
    }

    fun speichern(l: List<String>) {
        if (l == roh) return
        roh = l
        App.prefs.edit().putString(KEY, l.joinToString("\n")).apply()
        aktualisieren()
    }

    /** Merkt ein gewähltes Projekt, damit es beim nächsten Teilen direkt ganz vorn steht. */
    fun gemerkt(name: String?) {
        if (name.isNullOrBlank()) return
        val neu = (listOf(name) + zuletzt).distinct().take(10)
        if (neu == zuletzt) return
        zuletzt = neu
        App.prefs.edit().putString(KEY_ZULETZT, neu.joinToString("\n")).apply()
        aktualisieren()
    }
}
