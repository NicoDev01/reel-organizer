package de.reelorganizer.capture.ui

import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import android.content.Context
import java.io.File
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.m3.markdownTypography
import de.reelorganizer.capture.data.supabase
import io.github.jan.supabase.storage.storage
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.hours

// ---------- Analyse ----------

private const val INTRO = "Worum es geht"

/** Zerlegt die Notiz an den "## "-Überschriften. Text vor der ersten Überschrift ist die Kurzbeschreibung. */
private fun teile(md: String): List<Pair<String, String>> {
    val out = mutableListOf<Pair<String, String>>()
    var titel = INTRO
    val buf = StringBuilder()
    fun abschliessen() {
        val t = buf.toString().trim().removePrefix("**Kurz:**").trim()
        if (t.isNotEmpty()) out += titel to t
        buf.clear()
    }
    md.lines().forEach { l ->
        if (l.startsWith("## ")) { abschliessen(); titel = l.removePrefix("## ").trim() } else buf.appendLine(l)
    }
    abschliessen()
    return out
}

fun projektBericht(md: String?, projekt: String?): String? =
    if (md == null || projekt == null) null
    else teile(md).firstOrNull { it.first == "Projekt-Check: $projekt" }?.second
        ?.replace(Regex("""^\*\*Passt:[^\n]*\n*"""), "")
        ?.trim()
        ?.takeIf { it.isNotEmpty() }

/**
 * Kompakte Analyse-Darstellung:
 * - Neues Kurzformat ("Auf einen Blick"): direkt lesbar in einer Karte, ohne Aufklapp-Klicks.
 * - Ältere lange Notizen: Kurz + "Für Nico" offen, Details eingeklappt.
 */
@Composable
fun Analyse(md: String) {
    val liste = teile(md)
        .filterNot { it.first.startsWith("Projekt-Check") || it.first == "Nicos Notiz" }
        .sortedBy {
            when (it.first) {
                INTRO -> 0
                "Auf einen Blick" -> 1
                "Für Nico" -> 2
                else -> 3
            }
        }
    if (liste.isEmpty()) return
    val kompaktFormat = liste.any { it.first == "Auf einen Blick" } && liste.size <= 3
    Abschnitt("Analyse") {
        Karte(Modifier.fillMaxWidth(), innen = PaddingValues(horizontal = 18.dp, vertical = if (kompaktFormat) 14.dp else 4.dp)) {
            if (kompaktFormat) {
                Column {
                    liste.forEachIndexed { n, (titel, text) ->
                        if (n > 0) HorizontalDivider(Modifier.padding(vertical = 12.dp), color = F.rand)
                        if (titel != INTRO && titel != "Auf einen Blick") {
                            Text(titel, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(bottom = 6.dp))
                        }
                        MarkdownText(text)
                    }
                }
            } else {
                Column {
                    liste.forEachIndexed { n, (titel, text) ->
                        if (n > 0) HorizontalDivider(color = F.rand)
                        Klappteil(titel, text, offenAnfangs = liste.size == 1 || titel == INTRO || titel == "Für Nico")
                    }
                }
            }
        }
    }
}

@Composable
private fun Klappteil(titel: String, text: String, offenAnfangs: Boolean) {
    val haptic = LocalHapticFeedback.current
    var offen by rememberSaveable(titel) { mutableStateOf(offenAnfangs) }
    val drehung by animateFloatAsState(if (offen) 180f else 0f, federRuhig(), label = "pfeil")
    Column {
        Row(
            Modifier.fillMaxWidth()
                .clickable(remember { MutableInteractionSource() }, null) {
                    haptic.performHapticFeedback(HapticFeedbackType.ContextClick); offen = !offen
                }
                .padding(vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(titel, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Icon(Icons.Rounded.ExpandMore, if (offen) "Zuklappen" else "Aufklappen", Modifier.rotate(drehung), tint = F.gedaempftText)
        }
        AnimatedVisibility(offen, enter = expandVertically(federRuhig()) + fadeIn(), exit = shrinkVertically(federRuhig()) + fadeOut()) {
            MarkdownText(text, Modifier.padding(bottom = 16.dp))
        }
    }
}

@Composable
fun MarkdownText(md: String, modifier: Modifier = Modifier) {
    val f = F
    val t = MaterialTheme.typography
    val body = t.bodyMedium.copy(color = f.vordergrund)
    Markdown(
        md,
        colors = markdownColor(text = f.vordergrund),
        typography = markdownTypography(
            text = body, paragraph = body, bullet = body, list = body, ordered = body,
            h4 = t.titleSmall, h5 = t.titleSmall, h6 = t.titleSmall,
            textLink = TextLinkStyles(SpanStyle(color = f.akzent, fontWeight = FontWeight.SemiBold)),
        ),
        modifier = modifier.fillMaxWidth(),
    )
}

// ---------- Video ----------

/** Einmal geladene Videos bleiben auf dem Handy (bis 300 MB, älteste fliegen zuerst raus). Muss ein Singleton sein. */
@OptIn(UnstableApi::class)
object VideoCache {
    @Volatile private var cache: SimpleCache? = null
    @Volatile private var fabrik: DataSource.Factory? = null

    private fun speicher(ctx: Context): SimpleCache = cache ?: synchronized(this) {
        cache ?: SimpleCache(
            File(ctx.cacheDir, "videos"),
            LeastRecentlyUsedCacheEvictor(300L * 1024 * 1024),
            StandaloneDatabaseProvider(ctx.applicationContext),
        ).also { cache = it }
    }

    fun quelle(ctx: Context): DataSource.Factory = fabrik ?: synchronized(this) {
        fabrik ?: CacheDataSource.Factory()
            .setCache(speicher(ctx))
            .setUpstreamDataSourceFactory(DefaultHttpDataSource.Factory())
            .also { fabrik = it }
    }

    /** Entfernt ein gecachtes Video nach dem Löschen eines Beitrags. */
    fun entfernen(ctx: Context, pfad: String) {
        runCatching { speicher(ctx).removeResource(pfad) }
    }
}

/** Das Reel selbst (vom PC verkleinert, privat in Supabase). Tippen: Abspielen/Pause, läuft in Schleife. */
@OptIn(UnstableApi::class)
@Composable
fun ReelVideo(pfad: String, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val url by produceState<String?>(null, pfad) {
        value = runCatching { supabase.storage.from("videos").createSignedUrl(pfad, 2.hours) }.getOrNull()
    }
    val player = remember {
        ExoPlayer.Builder(ctx)
            .setMediaSourceFactory(DefaultMediaSourceFactory(ctx).setDataSourceFactory(VideoCache.quelle(ctx)))
            .build().apply { repeatMode = Player.REPEAT_MODE_ONE }
    }
    var spielt by remember { mutableStateOf(false) }
    var laedt by remember { mutableStateOf(false) }
    var anteil by remember { mutableFloatStateOf(0f) }
    DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { spielt = isPlaying }
            override fun onPlaybackStateChanged(state: Int) { laedt = state == Player.STATE_BUFFERING }
        }
        player.addListener(l)
        onDispose { player.removeListener(l); player.release() }
    }
    // Cache-Schlüssel = Pfad im Speicher, nicht die signierte URL (die ist bei jedem Öffnen anders)
    LaunchedEffect(url) { url?.let { player.setMediaItem(MediaItem.Builder().setUri(it).setCustomCacheKey(pfad).build()); player.prepare() } }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { player.pause() }
    LaunchedEffect(spielt) {
        while (spielt) {
            val d = player.duration
            if (d > 0) anteil = player.currentPosition.toFloat() / d
            delay(100)
        }
    }

    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(
            modifier.height(440.dp).aspectRatio(9f / 16f).clip(RoundedCornerShape(28.dp)).background(Color.Black)
                .clickable(remember { MutableInteractionSource() }, null, enabled = url != null) {
                    haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                    if (player.isPlaying) player.pause() else player.play()
                },
            contentAlignment = Alignment.Center,
        ) {
            ContentFrame(player, Modifier.fillMaxSize(), surfaceType = SURFACE_TYPE_TEXTURE_VIEW, shutter = {})
            AnimatedVisibility(!spielt, enter = scaleIn(feder()) + fadeIn(), exit = scaleOut() + fadeOut()) {
                Box(Modifier.size(64.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                    if (url == null || laedt) CircularProgressIndicator(Modifier.size(26.dp), color = Color.White, strokeWidth = 2.5.dp)
                    else Icon(Icons.Rounded.PlayArrow, "Abspielen", Modifier.size(34.dp), tint = Color.White)
                }
            }
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp)) {
                Box(Modifier.fillMaxWidth().height(3.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.25f)))
                Box(Modifier.fillMaxWidth(anteil).height(3.dp).clip(CircleShape).background(Color.White))
            }
        }
    }
}
