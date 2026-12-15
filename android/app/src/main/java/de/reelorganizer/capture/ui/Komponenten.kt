package de.reelorganizer.capture.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Weiche Feder für alles, was sich bewegt. */
fun <T> feder() = spring<T>(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow)
fun <T> federRuhig() = spring<T>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)

/** Leichtes Eindrücken beim Antippen. */
@Composable
fun Modifier.druck(quelle: MutableInteractionSource, tief: Float = 0.96f): Modifier {
    val gedrueckt by quelle.collectIsPressedAsState()
    val s by animateFloatAsState(if (gedrueckt) tief else 1f, feder(), label = "druck")
    return scale(s)
}

enum class Variante { Primaer, Umriss, Geist, Gefahr, Akzent }

@Composable
fun PillenButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    variante: Variante = Variante.Primaer,
    aktiv: Boolean = true,
    laedt: Boolean = false,
    haptik: HapticFeedbackType = HapticFeedbackType.ContextClick,
    hoehe: Dp = 48.dp,
    innenHorizontal: Dp = 20.dp,
) {
    val f = F
    val haptic = LocalHapticFeedback.current
    val quelle = remember { MutableInteractionSource() }
    val (bg, fg, rand) = when (variante) {
        Variante.Primaer -> Triple(f.primaer, f.primaerText, null)
        Variante.Akzent -> Triple(f.akzent, Color.White, null)
        Variante.Gefahr -> Triple(f.gefahr, Color.White, null)
        Variante.Umriss -> Triple(f.karte, f.vordergrund, f.rand)
        Variante.Geist -> Triple(Color.Transparent, f.vordergrund, null)
    }
    val alpha by animateFloatAsState(if (aktiv) 1f else 0.4f, label = "alpha")
    Row(
        modifier
            .druck(quelle)
            .height(hoehe)
            .clip(CircleShape)
            .background(bg.copy(alpha = bg.alpha * alpha))
            .then(if (rand != null) Modifier.border(1.dp, rand, CircleShape) else Modifier)
            .clickable(quelle, null, enabled = aktiv && !laedt) { haptic.performHapticFeedback(haptik); onClick() }
            .padding(horizontal = innenHorizontal),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        val inhalt = fg.copy(alpha = alpha)
        if (laedt) {
            CircularProgressIndicator(Modifier.size(18.dp), color = inhalt, strokeWidth = 2.dp)
            Box(Modifier.width(8.dp))
        } else if (icon != null) {
            Icon(icon, null, Modifier.size(18.dp), tint = inhalt)
            Box(Modifier.width(6.dp))
        }
        Text(text, color = inhalt, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

@Composable
fun IconPille(
    icon: ImageVector,
    beschreibung: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    umriss: Boolean = true,
    tint: Color = F.vordergrund,
    hintergrund: Color? = null,
    groesse: Dp = 42.dp,
) {
    val f = F
    val haptic = LocalHapticFeedback.current
    val quelle = remember { MutableInteractionSource() }
    val bg = hintergrund ?: if (umriss) f.karte else Color.Transparent
    Box(
        modifier
            .druck(quelle, 0.9f)
            .size(groesse)
            .clip(CircleShape)
            .background(bg)
            .then(if (umriss) Modifier.border(1.dp, f.rand, CircleShape) else Modifier)
            .clickable(quelle, null) { haptic.performHapticFeedback(HapticFeedbackType.ContextClick); onClick() },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, beschreibung, Modifier.size(20.dp), tint = tint) }
}

/** Kleine Auswahl-Pille (Chip). `leise`: ohne Rand, gedämpft (z. B. „+12 weitere"). */
@Composable
fun Pille(text: String, gewaehlt: Boolean, onClick: () -> Unit, leise: Boolean = false) {
    val f = F
    val haptic = LocalHapticFeedback.current
    val quelle = remember { MutableInteractionSource() }
    val bg by animateColorAsState(if (gewaehlt) f.primaer else if (leise) f.gedaempft else f.karte, federRuhig(), label = "bg")
    val fg by animateColorAsState(
        if (gewaehlt) f.primaerText else if (leise) f.gedaempftText else f.vordergrund, federRuhig(), label = "fg",
    )
    val rand by animateColorAsState(if (gewaehlt) f.primaer else if (leise) f.gedaempft else f.rand, federRuhig(), label = "rand")
    Box(
        Modifier
            .druck(quelle, 0.92f)
            .height(32.dp)
            .clip(CircleShape)
            .background(bg)
            .border(1.dp, rand, CircleShape)
            .clickable(quelle, null) { haptic.performHapticFeedback(HapticFeedbackType.SegmentTick); onClick() }
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = fg, style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp)) }
}

/**
 * Alle Optionen auf einen Blick, umbrechend statt seitlich scrollen; die Reihenfolge bleibt beim Wählen fest.
 * `ohne`: erste Pille für „nichts gewählt". Ab `max` Optionen erst „+N weitere" (klappt an Ort und Stelle auf).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <K> PillenWolke(
    optionen: List<Pair<K, String>>,
    gewaehlt: K?,
    ohne: String? = "Ohne",
    max: Int = Int.MAX_VALUE,
    beiWahl: (K?) -> Unit,
) {
    val index = optionen.indexOfFirst { it.first == gewaehlt }
    var alle by remember { mutableStateOf(false) }
    val gekuerzt = !alle && index < max && optionen.size - max > 1 // nicht max + 1: läuft bei Int.MAX_VALUE über
    FlowRow(
        Modifier.fillMaxWidth().animateContentSize(federRuhig()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (ohne != null) Pille(ohne, gewaehlt == null, { beiWahl(null) })
        (if (gekuerzt) optionen.take(max) else optionen).forEach { (key, label) ->
            Pille(label, key == gewaehlt, { beiWahl(key) })
        }
        if (gekuerzt) Pille("+${optionen.size - max} weitere", false, { alle = true }, leise = true)
    }
}

/** Segment-Schalter mit gleitender Pille. */
@Composable
fun <K> Segmente(optionen: List<Pair<K, String>>, gewaehlt: K?, beiWahl: (K?) -> Unit, abwaehlbar: Boolean = true) {
    val f = F
    val haptic = LocalHapticFeedback.current
    val index = optionen.indexOfFirst { it.first == gewaehlt }
    BoxWithConstraints(
        Modifier.fillMaxWidth().height(44.dp).clip(CircleShape).background(f.gedaempft).padding(4.dp)
    ) {
        val breite = maxWidth / optionen.size
        val x by animateDpAsState(breite * index.coerceAtLeast(0), feder(), label = "x")
        val sichtbar by animateFloatAsState(if (index >= 0) 1f else 0f, label = "sichtbar")
        Box(
            Modifier.offset(x = x).width(breite).fillMaxHeight().scale(0.85f + 0.15f * sichtbar)
                .clip(CircleShape).background(f.karte.copy(alpha = sichtbar))
                .border(1.dp, f.rand.copy(alpha = sichtbar), CircleShape)
        )
        Row(Modifier.fillMaxWidth().fillMaxHeight()) {
            optionen.forEachIndexed { i, (key, label) ->
                val aktiv = i == index
                val fg by animateColorAsState(if (aktiv) f.vordergrund else f.gedaempftText, label = "fg")
                Box(
                    Modifier.weight(1f).fillMaxHeight().clip(CircleShape)
                        .clickable { haptic.performHapticFeedback(HapticFeedbackType.SegmentTick); beiWahl(if (aktiv && abwaehlbar) null else key) },
                    contentAlignment = Alignment.Center,
                ) { Text(label, color = fg, style = MaterialTheme.typography.labelLarge) }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Karte(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    haltedauerMs: Long? = null,
    farbe: Color = F.karte,
    rand: Color = F.rand,
    randBreite: Dp = 1.dp,
    innen: PaddingValues = PaddingValues(18.dp),
    quelle: MutableInteractionSource = remember { MutableInteractionSource() },
    klickHaptik: HapticFeedbackType = HapticFeedbackType.ContextClick,
    inhalt: @Composable () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val interaktiv = onClick != null || onLongClick != null
    val basis = LocalViewConfiguration.current
    val konf = remember(basis, haltedauerMs) {
        if (haltedauerMs == null) basis else object : ViewConfiguration by basis {
            override val longPressTimeoutMillis: Long = haltedauerMs
        }
    }
    CompositionLocalProvider(LocalViewConfiguration provides konf) {
        Box(
            modifier
                .then(if (interaktiv) Modifier.druck(quelle, 0.98f) else Modifier)
                .clip(RoundedCornerShape(24.dp))
                .background(farbe)
                .border(randBreite, rand, RoundedCornerShape(24.dp))
                .then(
                    when {
                        onLongClick != null -> Modifier.combinedClickable(
                            interactionSource = quelle,
                            indication = null,
                            onLongClickLabel = "Auswählen",
                            onClick = {
                                if (onClick != null) {
                                    haptic.performHapticFeedback(klickHaptik)
                                    onClick()
                                }
                            },
                            onLongClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onLongClick()
                            },
                        )
                        onClick != null -> Modifier.clickable(quelle, null) {
                            haptic.performHapticFeedback(klickHaptik)
                            onClick()
                        }
                        else -> Modifier
                    }
                )
                .padding(innen)
        ) { inhalt() }
    }
}

/** Kleine Pillen-Marke für Status, Absicht usw. */
@Composable
fun Marke(text: String, farbe: Color = F.gedaempftText, hintergrund: Color = F.gedaempft, icon: ImageVector? = null) {
    Row(
        Modifier.clip(CircleShape).background(hintergrund).padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(13.dp), tint = farbe)
            Box(Modifier.width(4.dp))
        }
        Text(text, color = farbe, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
fun WertMarke(wert: String, groesse: Dp = 38.dp) {
    Box(
        Modifier.size(groesse).clip(RoundedCornerShape(groesse / 3)).background(wertFarbe(wert)),
        contentAlignment = Alignment.Center,
    ) { Text(wert, color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium) }
}

/** Pulsierender Punkt (PC online, Aufnahme läuft). */
@Composable
fun PulsPunkt(farbe: Color, aktiv: Boolean, groesse: Dp = 10.dp) {
    val t = rememberInfiniteTransition(label = "puls")
    val p by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1400, easing = FastOutSlowInEasing), RepeatMode.Restart), label = "p")
    Box(Modifier.size(groesse * 2.4f), contentAlignment = Alignment.Center) {
        if (aktiv) Box(
            Modifier.size(groesse * (1f + 1.4f * p)).clip(CircleShape).background(farbe.copy(alpha = 0.35f * (1f - p)))
        )
        Box(Modifier.size(groesse).clip(CircleShape).background(farbe))
    }
}

/** Abgerundetes Eingabefeld mit Fokus-Ring. */
@Composable
fun Eingabefeld(
    wert: String,
    beiAenderung: (String) -> Unit,
    platzhalter: String,
    modifier: Modifier = Modifier,
    minZeilen: Int = 1,
    einzeilig: Boolean = false,
    passwort: Boolean = false,
    tastatur: KeyboardType = KeyboardType.Text,
) {
    val f = F
    val quelle = remember { MutableInteractionSource() }
    val fokus by quelle.collectIsFocusedAsState()
    val randFarbe by animateColorAsState(if (fokus) f.akzent else f.rand, label = "rand")
    val randBreite by animateDpAsState(if (fokus) 1.5.dp else 1.dp, label = "breite")
    BasicTextField(
        value = wert,
        onValueChange = beiAenderung,
        modifier = modifier.fillMaxWidth(),
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = f.vordergrund),
        cursorBrush = SolidColor(f.akzent),
        singleLine = einzeilig,
        minLines = minZeilen,
        interactionSource = quelle,
        visualTransformation = if (passwort) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = tastatur),
        decorationBox = { feld ->
            Box(
                Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(f.karte)
                    .border(BorderStroke(randBreite, randFarbe), RoundedCornerShape(20.dp))
                    .padding(horizontal = 18.dp, vertical = 15.dp)
            ) {
                if (wert.isEmpty()) Text(platzhalter, color = f.gedaempftText, style = MaterialTheme.typography.bodyLarge)
                feld()
            }
        },
    )
}

@Composable
fun Abschnitt(titel: String, modifier: Modifier = Modifier, inhalt: @Composable () -> Unit) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(titel.uppercase(), style = MaterialTheme.typography.labelMedium, color = F.gedaempftText)
        inhalt()
    }
}

@Composable
fun RowScope.Abstand() = Box(Modifier.weight(1f))
