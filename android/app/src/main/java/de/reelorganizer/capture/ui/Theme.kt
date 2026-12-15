package de.reelorganizer.capture.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/** Farb-Tokens im Stil von shadcn/ui (Zink-Neutraltöne, eine Akzentfarbe). */
@Immutable
data class Farben(
    val hintergrund: Color,
    val karte: Color,
    val vordergrund: Color,
    val gedaempft: Color,
    val gedaempftText: Color,
    val rand: Color,
    val primaer: Color,
    val primaerText: Color,
    val akzent: Color,
    val akzentWeich: Color,
    val gefahr: Color,
    val erfolg: Color,
)

private val Hell = Farben(
    hintergrund = Color(0xFFF7F7F8),
    karte = Color(0xFFFFFFFF),
    vordergrund = Color(0xFF09090B),
    gedaempft = Color(0xFFF1F1F3),
    gedaempftText = Color(0xFF71717A),
    rand = Color(0xFFE4E4E7),
    primaer = Color(0xFF18181B),
    primaerText = Color(0xFFFAFAFA),
    akzent = Color(0xFF7C5CFF),
    akzentWeich = Color(0xFFEDE9FF),
    gefahr = Color(0xFFEF4444),
    erfolg = Color(0xFF22C55E),
)

private val Dunkel = Farben(
    hintergrund = Color(0xFF09090B),
    karte = Color(0xFF141417),
    vordergrund = Color(0xFFFAFAFA),
    gedaempft = Color(0xFF1F1F23),
    gedaempftText = Color(0xFFA1A1AA),
    rand = Color(0xFF27272A),
    primaer = Color(0xFFFAFAFA),
    primaerText = Color(0xFF18181B),
    akzent = Color(0xFF9B87FF),
    akzentWeich = Color(0xFF2A2440),
    gefahr = Color(0xFFF87171),
    erfolg = Color(0xFF4ADE80),
)

val LocalFarben = staticCompositionLocalOf { Hell }

/** Kurzzugriff: F.karte, F.rand ... */
val F: Farben @Composable get() = LocalFarben.current

private fun typo(): Typography {
    val t = Typography()
    fun TextStyle.eng() = copy(letterSpacing = (-0.01).em)
    return t.copy(
        headlineLarge = t.headlineLarge.copy(fontWeight = FontWeight.Bold, fontSize = 32.sp, letterSpacing = (-0.03).em),
        headlineSmall = t.headlineSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.02).em),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.SemiBold).eng(),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.SemiBold).eng(),
        titleSmall = t.titleSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 15.sp).eng(),
        bodyLarge = t.bodyLarge.eng(),
        bodyMedium = t.bodyMedium.copy(fontSize = 15.sp, lineHeight = 21.sp).eng(),
        labelLarge = t.labelLarge.copy(fontWeight = FontWeight.Medium, fontSize = 14.sp),
        labelMedium = t.labelMedium.copy(fontWeight = FontWeight.Medium),
    )
}

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val dunkel = isSystemInDarkTheme()
    val f = if (dunkel) Dunkel else Hell
    val m3 = (if (dunkel) darkColorScheme() else lightColorScheme()).copy(
        primary = f.primaer, onPrimary = f.primaerText,
        background = f.hintergrund, onBackground = f.vordergrund,
        surface = f.hintergrund, onSurface = f.vordergrund,
        surfaceContainerLow = f.karte, surfaceContainer = f.karte,
        surfaceVariant = f.gedaempft, onSurfaceVariant = f.gedaempftText,
        outline = f.rand, outlineVariant = f.rand, error = f.gefahr,
    )
    CompositionLocalProvider(LocalFarben provides f) {
        MaterialTheme(colorScheme = m3, typography = typo()) {
            // Texte ohne eigene Farbe folgen dem Theme (sonst schwarz auf schwarz im Dunkelmodus)
            CompositionLocalProvider(LocalContentColor provides f.vordergrund, content = content)
        }
    }
}

fun wertFarbe(wert: String?): Color = when (wert) {
    "A" -> Color(0xFF16A34A)
    "B" -> Color(0xFFD97706)
    "C" -> Color(0xFF71717A)
    else -> Color(0xFF64748B)
}

fun vorZeit(ms: Long): String {
    val min = (System.currentTimeMillis() - ms) / 60_000
    return when {
        min < 1 -> "gerade eben"
        min < 60 -> "vor $min Min."
        min < 60 * 24 -> "vor ${min / 60} Std."
        min < 60 * 24 * 2 -> "gestern"
        else -> "vor ${min / (60 * 24)} Tagen"
    }
}
