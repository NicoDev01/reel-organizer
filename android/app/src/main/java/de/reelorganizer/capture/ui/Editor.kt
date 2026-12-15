package de.reelorganizer.capture.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.foundation.layout.PaddingValues
import de.reelorganizer.capture.data.NachrichtEntity
import java.io.File
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import de.reelorganizer.capture.App
import de.reelorganizer.capture.capture.Abspieler
import de.reelorganizer.capture.capture.Recorder
import de.reelorganizer.capture.data.Auswahl
import de.reelorganizer.capture.data.ItemEntity
import de.reelorganizer.capture.data.Projekte
import de.reelorganizer.capture.data.Repo
import de.reelorganizer.capture.data.VoiceEntity
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Absicht, Kategorie, Text- und Sprachnotiz. Wird im Teilen-Sheet und in der Detailansicht genutzt. */
@Composable
fun ItemEditor(item: ItemEntity, voices: List<VoiceEntity>, recorder: Recorder, modifier: Modifier = Modifier, kompakt: Boolean = false) {
    val ctx = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val sc = item.shortcode
    var notiz by rememberSaveable(sc) { mutableStateOf(item.notizText) }
    var aufnahme by remember { mutableStateOf(recorder.laeuft) }

    fun stoppen() {
        if (!recorder.laeuft) return
        aufnahme = false
        haptic.performHapticFeedback(HapticFeedbackType.ToggleOff)
        recorder.stoppen()?.let { (datei, sek) -> App.scope.launch { Repo.sprachnotiz(sc, datei, sek) } }
    }

    fun starten() {
        try {
            recorder.starten(Repo.neueVoiceDatei(ctx)) { Handler(Looper.getMainLooper()).post { stoppen() } }
            aufnahme = true
            haptic.performHapticFeedback(HapticFeedbackType.ToggleOn)
        } catch (e: Exception) {
            Toast.makeText(ctx, "Aufnahme nicht möglich: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    val mikrofon = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) starten() else Toast.makeText(ctx, "Ohne Mikrofon-Recht keine Sprachnotiz", Toast.LENGTH_SHORT).show()
    }
    DisposableEffect(Unit) { onDispose { stoppen(); Abspieler.stoppen() } }

    fun mikroKlick() {
        if (aufnahme) stoppen() else {
            val erlaubt = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            if (erlaubt) starten() else mikrofon.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val projekte by Projekte.liste.collectAsState()

    Column(modifier, verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Abschnitt("Warum?") {
            PillenWolke(Auswahl.absichten, item.absicht) { neu -> App.scope.launch { Repo.absicht(sc, neu) } }
        }
        // Feste Reihenfolge (zuletzt bearbeitete Projekte zuerst); ein gewähltes, nicht mehr gemeldetes Projekt hinten an
        val auswahl = (projekte + listOfNotNull(item.projekt)).distinct()
        if (auswahl.isNotEmpty()) Abschnitt("Gegen Projekt prüfen") {
            PillenWolke(auswahl.map { it to it }, item.projekt, max = 8) { neu -> App.scope.launch { Repo.projekt(sc, neu) } }
        }
        Abschnitt("Auswertung") {
            PillenWolke(Auswahl.analyseModi, item.analyseModus, ohne = null) { neu ->
                if (neu != null) App.scope.launch { Repo.analyseModus(sc, neu) }
            }
        }
        Abschnitt("Kategorie") {
            PillenWolke(Auswahl.kategorien, item.kategorie, ohne = "Automatisch") { neu -> App.scope.launch { Repo.kategorie(sc, neu) } }
        }
        Abschnitt("Gedanken") {
            AnimatedContent(aufnahme, transitionSpec = { fadeIn(federRuhig()) togetherWith fadeOut(federRuhig()) }, label = "notiz") { an ->
                if (an) AufnahmeKnopf(recorder, ::mikroKlick) else Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Eingabefeld(
                        wert = notiz,
                        beiAenderung = { notiz = it; App.scope.launch { Repo.notiz(sc, it) } },
                        platzhalter = "Wofür willst du es nutzen?",
                        modifier = Modifier.weight(1f),
                        minZeilen = 2,
                    )
                    MikroKnopf(::mikroKlick)
                }
            }
            voices.forEach { v -> SprachnotizZeile(v) }
        }
    }
}

@Composable
private fun MikroKnopf(onClick: () -> Unit) {
    val f = F
    val quelle = remember { MutableInteractionSource() }
    Box(
        Modifier.druck(quelle, 0.88f).size(52.dp).clip(CircleShape).background(f.primaer)
            .clickable(quelle, null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(Icons.Rounded.Mic, "Sprachnotiz aufnehmen", Modifier.size(24.dp), tint = f.primaerText) }
}

/** Laufende Aufnahme: Tippen stoppt. */
@Composable
private fun AufnahmeKnopf(recorder: Recorder, onClick: () -> Unit) {
    val f = F
    val quelle = remember { MutableInteractionSource() }
    var sekunden by remember { mutableIntStateOf(0) }
    val pegel = remember { mutableStateListOf<Float>() }
    LaunchedEffect(Unit) {
        while (true) {
            sekunden = ((System.currentTimeMillis() - recorder.startZeit) / 1000).toInt()
            pegel.add(recorder.pegel())
            if (pegel.size > 40) pegel.removeAt(0)
            delay(70)
        }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .druck(quelle, 0.97f)
            .height(56.dp)
            .clip(CircleShape)
            .background(f.gefahr)
            .clickable(quelle, null, onClick = onClick)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.2f)), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Stop, "Aufnahme beenden", Modifier.size(22.dp), tint = Color.White)
        }
        Box(Modifier.width(12.dp))
        Text(
            "${sekunden / 60}:${"%02d".format(sekunden % 60)}",
            color = Color.White, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleSmall,
        )
        Box(Modifier.width(12.dp))
        Canvas(Modifier.weight(1f).height(28.dp).padding(end = 12.dp)) {
            val n = 40
            val b = size.width / n
            pegel.forEachIndexed { i, p ->
                val h = (0.12f + 0.88f * kotlin.math.sqrt(p)) * size.height
                drawRoundRect(
                    Color.White.copy(alpha = 0.9f),
                    topLeft = Offset(i * b + b * 0.2f, (size.height - h) / 2),
                    size = Size(b * 0.6f, h),
                    cornerRadius = CornerRadius(b),
                )
            }
        }
    }
}

@Composable
private fun SprachnotizZeile(v: VoiceEntity) {
    val f = F
    val haptic = LocalHapticFeedback.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(f.gedaempft)
            .padding(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            Modifier.size(36.dp).clip(CircleShape).background(f.primaer)
                .clickable { haptic.performHapticFeedback(HapticFeedbackType.ContextClick); Abspieler.abspielen(v.datei) },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.PlayArrow, "Abspielen", Modifier.size(20.dp), tint = f.primaerText) }
        Column(Modifier.padding(start = 12.dp, top = 2.dp).weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.GraphicEq, null, Modifier.size(14.dp), tint = f.gedaempftText)
                Text(
                    " ${v.dauerS / 60}:${"%02d".format(v.dauerS % 60)}",
                    style = MaterialTheme.typography.labelMedium, color = f.gedaempftText,
                )
            }
            Text(
                v.transkript ?: if (v.hochgeladen) "Wird am PC transkribiert …" else "Wartet auf Upload …",
                style = MaterialTheme.typography.bodyMedium,
                color = if (v.transkript != null) f.vordergrund else f.gedaempftText,
            )
        }
    }
}

/** Antworten & direkt im Projekt weiterarbeiten (Text oder Sprache). */
@Composable
fun AntwortBereich(
    item: ItemEntity,
    nachrichten: List<NachrichtEntity>,
    recorder: Recorder,
    pcOnline: Boolean,
    beiTextSenden: (text: String, modus: String) -> Unit,
    beiVoiceSenden: (datei: File, sekunden: Int, modus: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val f = F
    val haptic = LocalHapticFeedback.current
    val sc = item.shortcode
    val projekt = item.projekt
    var eingabe by rememberSaveable(sc, "antwort") { mutableStateOf("") }
    var modus by rememberSaveable(sc, "antwortModus") { mutableStateOf("rueckfrage") }
    if (projekt == null && modus == "umsetzen") modus = "rueckfrage"
    var aufnahme by remember { mutableStateOf(false) }

    fun stoppen() {
        if (!aufnahme || !recorder.laeuft) { aufnahme = false; return }
        aufnahme = false
        haptic.performHapticFeedback(HapticFeedbackType.ToggleOff)
        recorder.stoppen()?.let { (datei, sek) -> beiVoiceSenden(datei, sek, modus) }
    }

    fun starten() {
        try {
            recorder.starten(Repo.neueVoiceDatei(ctx)) { Handler(Looper.getMainLooper()).post { stoppen() } }
            aufnahme = true
            haptic.performHapticFeedback(HapticFeedbackType.ToggleOn)
        } catch (e: Exception) {
            Toast.makeText(ctx, "Aufnahme nicht möglich: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    val mikrofon = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) starten() else Toast.makeText(ctx, "Ohne Mikrofon-Recht keine Sprachantwort", Toast.LENGTH_SHORT).show()
    }
    DisposableEffect(Unit) { onDispose { if (aufnahme) stoppen(); Abspieler.stoppen() } }

    fun mikroKlick() {
        if (aufnahme) stoppen() else {
            val erlaubt = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            if (erlaubt) starten() else mikrofon.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    Abschnitt("Antworten & Weiterarbeiten", modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            nachrichten.forEach { n -> NachrichtKarte(n, projekt) }

            if (projekt != null) {
                PillenWolke(
                    listOf("rueckfrage" to "Nachfragen", "umsetzen" to "In $projekt umsetzen"),
                    modus,
                    ohne = null,
                ) { neu -> if (neu != null) modus = neu }
            }

            AnimatedContent(aufnahme, transitionSpec = { fadeIn(federRuhig()) togetherWith fadeOut(federRuhig()) }, label = "antwort") { an ->
                if (an) {
                    AufnahmeKnopf(recorder, ::mikroKlick)
                } else {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Eingabefeld(
                            wert = eingabe,
                            beiAenderung = { eingabe = it },
                            platzhalter = if (modus == "umsetzen" && projekt != null) {
                                "Was soll in $projekt umgesetzt werden?"
                            } else {
                                "Nachfrage oder Anweisung …"
                            },
                            modifier = Modifier.weight(1f),
                            minZeilen = 1,
                        )
                        if (eingabe.isNotBlank()) {
                            IconPille(
                                icon = Icons.AutoMirrored.Rounded.Send,
                                beschreibung = "Senden",
                                onClick = {
                                    val t = eingabe.trim()
                                    if (t.isNotEmpty()) {
                                        eingabe = ""
                                        beiTextSenden(t, modus)
                                    }
                                },
                                umriss = false,
                                hintergrund = f.akzent,
                                tint = Color.White,
                                groesse = 52.dp,
                            )
                        } else {
                            MikroKnopf(::mikroKlick)
                        }
                    }
                }
            }
            Text(
                if (modus == "umsetzen" && projekt != null) {
                    if (pcOnline) "Läuft am PC im eigenen Git-Branch (ohne offene Änderungen zu überschreiben)."
                    else "Wird gespeichert und umgesetzt, sobald dein PC online ist."
                } else {
                    if (pcOnline) "Antwort wird direkt am PC erstellt (Text oder Sprache)."
                    else "Wird gespeichert und beantwortet, sobald dein PC online ist."
                },
                color = f.gedaempftText,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun NachrichtKarte(n: NachrichtEntity, projekt: String?) {
    val f = F
    val haptic = LocalHapticFeedback.current
    val vonNico = n.rolle == "nico"
    Karte(
        Modifier.fillMaxWidth(),
        farbe = if (vonNico) f.gedaempft else f.karte,
        rand = if (vonNico) Color.Transparent else f.rand,
        innen = PaddingValues(14.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    if (vonNico) "Du" else "Claude",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = if (vonNico) f.vordergrund else f.akzent,
                )
                if (n.modus == "umsetzen") {
                    Marke(
                        projekt?.let { "Umsetzen · $it" } ?: "Umsetzen",
                        f.akzent, f.akzentWeich, Icons.Rounded.Build,
                    )
                }
                Abstand()
                if (vonNico) when (n.status) {
                    "lokal" -> Marke("wartet auf Upload")
                    "offen" -> Marke("wartet auf PC")
                    "in_arbeit" -> Marke("PC arbeitet …", f.akzent, f.akzentWeich)
                    "fehler" -> Marke("Fehler", f.gefahr, f.gefahr.copy(alpha = 0.12f), Icons.Rounded.ErrorOutline)
                }
            }

            if (n.sprachDatei != null && File(n.sprachDatei).exists()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(
                        Modifier.size(32.dp).clip(CircleShape).background(f.primaer)
                            .clickable { haptic.performHapticFeedback(HapticFeedbackType.ContextClick); Abspieler.abspielen(n.sprachDatei) },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Rounded.PlayArrow, "Abspielen", Modifier.size(18.dp), tint = f.primaerText) }
                    val sek = n.sprachDauerS ?: 0
                    Text(
                        "Sprachnachricht ${sek / 60}:${"%02d".format(sek % 60)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = f.gedaempftText,
                    )
                }
            }

            if (!n.metaBranch.isNullOrBlank()) {
                val info = if (n.metaDateien > 0) "Branch ${n.metaBranch} · ${n.metaDateien} Dateien" else "Branch ${n.metaBranch}"
                Marke(info, f.erfolg, f.erfolg.copy(alpha = 0.14f))
            }

            val text = n.text
            if (!text.isNullOrBlank()) {
                if (vonNico) Text(text, style = MaterialTheme.typography.bodyMedium)
                else MarkdownText(text)
            } else if (vonNico) {
                Text(
                    if (n.hochgeladen) "Wird am PC transkribiert …" else "Sprachnachricht wartet auf Upload …",
                    style = MaterialTheme.typography.bodyMedium,
                    color = f.gedaempftText,
                )
            }

            if (n.status == "fehler" && !n.fehler.isNullOrBlank()) {
                Text(n.fehler, color = f.gefahr, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
