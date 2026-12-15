package de.reelorganizer.capture.capture

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import de.reelorganizer.capture.App
import de.reelorganizer.capture.data.Link
import de.reelorganizer.capture.data.Links
import de.reelorganizer.capture.data.Repo
import de.reelorganizer.capture.data.Sync
import de.reelorganizer.capture.ui.AppTheme
import de.reelorganizer.capture.ui.F
import de.reelorganizer.capture.ui.ItemEditor
import de.reelorganizer.capture.ui.PillenButton
import de.reelorganizer.capture.ui.Variante
import de.reelorganizer.capture.ui.feder
import kotlinx.coroutines.launch

/**
 * Teilen-Ziel. Speichert sofort beim Öffnen; alles Weitere ist optional.
 * Wegwischen, Zurück oder "Fertig" schließt das Sheet, der Upload läuft im Hintergrund.
 */
class CaptureActivity : ComponentActivity() {
    private val recorder by lazy { Recorder(this) }
    private var link by mutableStateOf<Link?>(null)
    private var neu by mutableStateOf(true)
    private var bereit by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Instagram startet das Teilen „for result“: ohne das hier meldet Android „abgebrochen“ zurück
        setResult(RESULT_OK)
        verarbeiten(intent)
        setContent { AppTheme { Sheet() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        verarbeiten(intent)
    }

    private fun verarbeiten(i: Intent?) {
        val l = Links.lesen(i?.getStringExtra(Intent.EXTRA_TEXT))
        link = l
        bereit = l == null
        if (l != null) lifecycleScope.launch {
            neu = Repo.erfassen(l)
            bereit = true
        }
    }

    override fun onStop() {
        super.onStop()
        if (recorder.laeuft) recorder.stoppen()?.let { (f, s) -> link?.let { l -> App.scope.launch { Repo.sprachnotiz(l.shortcode, f, s) } } }
        Sync.planen(this)
        if (!isChangingConfigurations) finish() // alles ist gespeichert; kein halb offenes Sheet zurücklassen
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Sheet() {
        val f = F
        val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val scope = rememberCoroutineScope()
        val maxHoehe = (LocalConfiguration.current.screenHeightDp * 0.85f).dp
        fun schliessen() {
            scope.launch { state.hide() }.invokeOnCompletion { finish() }
        }

        ModalBottomSheet(
            onDismissRequest = { finish() },
            sheetState = state,
            shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
            containerColor = f.hintergrund,
            scrimColor = Color.Black.copy(alpha = 0.32f),
            dragHandle = null,
        ) {
            Box(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 14.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(40.dp, 5.dp).clip(CircleShape).background(f.rand))
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxHoehe)
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 16.dp)
                    .navigationBarsPadding()
            ) {
                val l = link
                if (l == null) {
                    KeinLink()
                    return@Column
                }
                Kopf { schliessen() }
                Spacer(Modifier.height(22.dp))
                val dao = App.db.dao()
                val item by remember(l.shortcode) { dao.item(l.shortcode) }.collectAsStateWithLifecycle(null)
                val voices by remember(l.shortcode) { dao.voice(l.shortcode) }.collectAsStateWithLifecycle(emptyList())
                item?.let { ItemEditor(it, voices, recorder, kompakt = true) }
            }
        }
    }

    @Composable
    private fun Kopf(fertig: () -> Unit) {
        val f = F
        val haptic = LocalHapticFeedback.current
        LaunchedEffect(bereit) { if (bereit) haptic.performHapticFeedback(HapticFeedbackType.Confirm) }
        val s by animateFloatAsState(if (bereit) 1f else 0.4f, feder(), label = "haken")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(44.dp).scale(s).clip(CircleShape).background(if (neu) f.erfolg else f.akzent),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.Check, null, Modifier.size(24.dp), tint = Color.White) }
            AnimatedContent(
                if (!bereit) "Speichere …" else if (neu) "Gespeichert" else "Schon gespeichert",
                Modifier.padding(start = 14.dp).weight(1f),
                transitionSpec = { (fadeIn() + scaleIn(initialScale = 0.96f)) togetherWith fadeOut() },
                label = "titel",
            ) { Text(it, style = MaterialTheme.typography.titleLarge) }
            Box(Modifier.width(8.dp))
            PillenButton("Fertig", fertig, hoehe = 40.dp, haptik = HapticFeedbackType.Confirm)
        }
    }

    @Composable
    private fun KeinLink() {
        Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Rounded.LinkOff, null, Modifier.size(40.dp), tint = F.gedaempftText)
            Text("Kein Link gefunden", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 10.dp))
            Text("Teile einen Beitrag mit Link (Instagram, YouTube, X).", color = F.gedaempftText)
            Spacer(Modifier.height(16.dp))
            PillenButton("Schließen", { finish() }, variante = Variante.Umriss)
        }
    }

}
