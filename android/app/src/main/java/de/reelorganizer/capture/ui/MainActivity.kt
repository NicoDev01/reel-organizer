package de.reelorganizer.capture.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.ui.draw.rotate
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.reelorganizer.capture.App
import de.reelorganizer.capture.capture.Abspieler
import de.reelorganizer.capture.capture.Recorder
import de.reelorganizer.capture.data.Auftrag
import de.reelorganizer.capture.data.Auswahl
import de.reelorganizer.capture.data.ItemEntity
import de.reelorganizer.capture.data.Repo
import de.reelorganizer.capture.data.Sync
import de.reelorganizer.capture.data.millis
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    companion object {
        private const val HALTE_AUSWAHL_MS = 450L
    }

    private val vm: MainVm by viewModels()
    private val recorder by lazy { Recorder(this) }
    private var zielShortcode by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        zielShortcode = intent?.getStringExtra("shortcode")
        setContent { AppTheme { Box(Modifier.fillMaxSize().background(F.hintergrund)) { Wurzel() } } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra("shortcode")?.let { zielShortcode = it }
    }

    override fun onStart() {
        super.onStart()
        App.sichtbar = true
        vm.sichtbar.value = true
    }

    override fun onResume() {
        super.onResume()
        vm.aktualisieren()
    }

    override fun onStop() {
        super.onStop()
        App.sichtbar = false
        vm.sichtbar.value = false
        if (vm.ungesendet.value > 0) Sync.planen(this)  // nur, wenn wirklich etwas hochzuladen ist
    }

    @Composable
    private fun Wurzel() {
        val angemeldet by vm.angemeldet.collectAsStateWithLifecycle()
        var offen by rememberSaveable { mutableStateOf<String?>(null) }
        val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
        LaunchedEffect(zielShortcode, angemeldet) {
            if (angemeldet == true && zielShortcode != null) {
                offen = zielShortcode
                zielShortcode = null
            }
        }
        LaunchedEffect(angemeldet) {
            if (angemeldet == true && Build.VERSION.SDK_INT >= 33 && !App.prefs.getBoolean("notif_gefragt", false)) {
                App.prefs.edit().putBoolean("notif_gefragt", true).apply()
                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }
        AnimatedContent(angemeldet, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "wurzel") { a ->
            when (a) {
                null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = F.akzent, strokeWidth = 3.dp)
                }
                false -> Anmeldung()
                true -> {
                    BackHandler(enabled = offen != null) { offen = null }
                    AnimatedContent(
                        offen,
                        transitionSpec = {
                            val vor = targetState != null
                            (slideInHorizontally(federRuhig()) { if (vor) it / 3 else -it / 3 } + fadeIn(federRuhig())) togetherWith
                                (slideOutHorizontally(federRuhig()) { if (vor) -it / 4 else it / 4 } + fadeOut(federRuhig()))
                        },
                        label = "seite",
                    ) { sc ->
                        if (sc == null) Liste { offen = it } else Detail(sc) { offen = null }
                    }
                }
            }
        }
    }

    // ---------- Anmeldung ----------

    @Composable
    private fun Anmeldung() {
        val f = F
        var mail by rememberSaveable { mutableStateOf("") }
        var pw by remember { mutableStateOf("") }
        val meldung by vm.meldung.collectAsStateWithLifecycle()
        val laeuft by vm.anmeldungLaeuft.collectAsStateWithLifecycle()
        Column(
            Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        ) {
            Box(Modifier.size(64.dp).background(f.akzent, CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Inbox, null, Modifier.size(32.dp), tint = Color.White)
            }
            Spacer(Modifier.height(8.dp))
            Text("Reel-Inbox", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Eingabefeld(mail, { mail = it }, "E-Mail", einzeilig = true, tastatur = KeyboardType.Email)
            Eingabefeld(pw, { pw = it }, "Passwort", einzeilig = true, passwort = true, tastatur = KeyboardType.Password)
            PillenButton(
                "Anmelden", { vm.anmelden(mail, pw) }, Modifier.fillMaxWidth(),
                aktiv = mail.isNotBlank() && pw.isNotBlank(), laedt = laeuft, hoehe = 52.dp,
                haptik = HapticFeedbackType.Confirm,
            )
            AnimatedVisibility(meldung != null) {
                Text(meldung.orEmpty(), color = f.gefahr, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }

    // ---------- Liste ----------

    private val auswahlSaver = Saver<Set<String>, ArrayList<String>>(
        save = { ArrayList(it) },
        restore = { it.toSet() },
    )

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Liste(oeffnen: (String) -> Unit) {
        val f = F
        val haptic = LocalHapticFeedback.current
        val alle by vm.items.collectAsStateWithLifecycle()
        val laedt by vm.laedt.collectAsStateWithLifecycle()
        var filter by rememberSaveable { mutableStateOf("alle") }
        var projektFilter by rememberSaveable { mutableStateOf<String?>(null) }
        var projektFilterOffen by rememberSaveable { mutableStateOf(false) }
        var suche by rememberSaveable { mutableStateOf("") }
        var sortierung by rememberSaveable { mutableStateOf("neu") }
        var auswahl by rememberSaveable(stateSaver = auswahlSaver) { mutableStateOf(emptySet()) }
        var loeschDialog by remember { mutableStateOf<Set<String>?>(null) }
        val auswahlModus = auswahl.isNotEmpty()

        val vorhandene = remember(alle) { alle.map { it.shortcode }.toSet() }
        val genutzteProjekte = remember(alle) { alle.mapNotNull { it.projekt }.distinct().sorted() }
        LaunchedEffect(vorhandene) {
            if (auswahl.isNotEmpty()) {
                val gueltig = auswahl.intersect(vorhandene)
                if (gueltig.size != auswahl.size) auswahl = gueltig
            }
        }
        LaunchedEffect(genutzteProjekte, projektFilter) {
            if (projektFilter != null && projektFilter !in genutzteProjekte) projektFilter = null
        }
        val hatFehler = alle.any { it.status == "fehler" || it.projektPasst == "fehler" }
        LaunchedEffect(hatFehler, filter) {
            if (filter == "fehler" && !hatFehler) {
                filter = "alle"
            }
        }

        BackHandler(enabled = auswahlModus) { auswahl = emptySet() }

        val suchQuery = suche.trim().lowercase()
        val gefiltert = remember(alle, filter, projektFilter, suchQuery) {
            alle.filter { it ->
                val okFilter = when (filter) {
                    "offen" -> it.status != "fertig" || (it.projekt != null && it.projektPasst == null)
                    "passt" -> it.projektPasst == "ja" || it.projektPasst == "teilweise"
                    "passt_nicht" -> it.projektPasst == "nein"
                    "a" -> (it.wertNeu ?: it.ergebnisWert) == "A"
                    "fehler" -> it.status == "fehler" || it.projektPasst == "fehler"
                    else -> true
                }
                val okProjekt = projektFilter == null || it.projekt == projektFilter
                val okSuche = suchQuery.isEmpty() || listOfNotNull(
                    it.ergebnisTitel, it.ergebnisFazit, it.projekt, it.ergebnisKategorie, it.notizText, it.shortcode,
                ).any { feld -> feld.lowercase().contains(suchQuery) }
                okFilter && okProjekt && okSuche
            }
        }
        val items = remember(gefiltert, sortierung) {
            if (sortierung == "wert") {
                gefiltert.sortedWith(
                    compareBy<ItemEntity> {
                        when (it.wertNeu ?: it.ergebnisWert) {
                            "A" -> 0
                            "B" -> 1
                            "C" -> 2
                            else -> 3
                        }
                    }.thenByDescending { it.geteiltAm }
                )
            } else {
                gefiltert
            }
        }
        val untenPad by animateDpAsState(if (auswahlModus) 104.dp else 24.dp, federRuhig(), label = "untenPad")

        fun umschalten(sc: String) {
            auswahl = if (sc in auswahl) auswahl - sc else auswahl + sc
        }

        Box(Modifier.fillMaxSize().systemBarsPadding()) {
            PullToRefreshBox(
                isRefreshing = laedt,
                onRefresh = {
                    if (!auswahlModus) {
                        haptic.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                        vm.aktualisieren(erzwingen = true)
                    }
                },
                modifier = Modifier.fillMaxSize(),
            ) {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = untenPad),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item(key = "kopf") {
                        Row(
                            Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "Inbox", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f),
                            )
                            if (alle.size > 1) {
                                PillenButton(
                                    if (sortierung == "wert") "Nach Wert" else "Neueste",
                                    { sortierung = if (sortierung == "neu") "wert" else "neu" },
                                    icon = Icons.Rounded.SwapVert,
                                    variante = Variante.Umriss,
                                    hoehe = 36.dp,
                                    innenHorizontal = 12.dp,
                                )
                            }
                        }
                    }
                    item(key = "pc") { PcBereich() }
                    if (alle.size > 4) item(key = "suche") {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Eingabefeld(
                                wert = suche,
                                beiAenderung = { suche = it },
                                platzhalter = "Suchen …",
                                einzeilig = true,
                                modifier = Modifier.weight(1f),
                            )
                            if (suche.isNotEmpty()) {
                                IconPille(Icons.Rounded.Close, "Suche leeren", { suche = "" }, groesse = 42.dp)
                            }
                        }
                    }
                    if (alle.size > 1) item(key = "filter") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            PillenWolke(
                                listOf(
                                    "alle" to "Alle",
                                    "offen" to "Offen",
                                    "passt" to "Passt",
                                    "passt_nicht" to "Passt nicht",
                                    "a" to "Wert A",
                                ) + (if (hatFehler) listOf("fehler" to "Fehler") else emptyList()),
                                filter, ohne = null,
                            ) { neu ->
                                val ziel = neu ?: "alle"
                                if (ziel != filter) {
                                    filter = ziel
                                    auswahl = emptySet() // keine versteckten Einträge aus anderem Filter mitlöschen
                                }
                            }
                            if (genutzteProjekte.isNotEmpty()) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Pille(
                                        text = if (projektFilter != null) "Projekt: $projektFilter" else "Nach Projekt filtern",
                                        gewaehlt = projektFilter != null || projektFilterOffen,
                                        onClick = { projektFilterOffen = !projektFilterOffen },
                                        leise = projektFilter == null && !projektFilterOffen,
                                    )
                                    if (projektFilter != null) {
                                        Pille("Zurücksetzen", false, { projektFilter = null; projektFilterOffen = false }, leise = true)
                                    }
                                }
                                AnimatedVisibility(
                                    projektFilterOffen,
                                    enter = expandVertically(federRuhig()) + fadeIn(),
                                    exit = shrinkVertically(federRuhig()) + fadeOut(),
                                ) {
                                    PillenWolke(
                                        genutzteProjekte.map { it to it },
                                        projektFilter,
                                        ohne = "Alle Projekte",
                                    ) { neu ->
                                        projektFilter = neu
                                        projektFilterOffen = false
                                        auswahl = emptySet()
                                    }
                                }
                            }
                        }
                    }
                    if (items.isEmpty()) item(key = "leer") { Leer(alle.isEmpty()) }
                    items(items, key = { it.shortcode }) { item ->
                        val gewaehlt = item.shortcode in auswahl
                        ItemZeile(
                            i = item,
                            gewaehlt = gewaehlt,
                            auswahlModus = auswahlModus,
                            modifier = Modifier.animateItem(fadeInSpec = federRuhig(), placementSpec = federRuhig(), fadeOutSpec = federRuhig()),
                            beiKlick = { if (auswahlModus) umschalten(item.shortcode) else oeffnen(item.shortcode) },
                            beiLangKlick = { umschalten(item.shortcode) },
                        )
                    }
                    item(key = "abmelden") {
                        Box(Modifier.fillMaxWidth().padding(top = 16.dp), contentAlignment = Alignment.Center) {
                            PillenButton("Abmelden", { vm.abmelden() }, variante = Variante.Geist, hoehe = 40.dp)
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = auswahlModus,
                modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp, vertical = 14.dp),
                enter = slideInVertically(federRuhig()) { it } + fadeIn(federRuhig()),
                exit = slideOutVertically(federRuhig()) { it } + fadeOut(federRuhig()),
            ) {
                val sichtbare = items.map { it.shortcode }.toSet()
                val alleGewaehlt = sichtbare.isNotEmpty() && sichtbare.all { it in auswahl }
                AuswahlLeiste(
                    anzahl = auswahl.size,
                    alleGewaehlt = alleGewaehlt,
                    beiAlle = { auswahl = if (alleGewaehlt) emptySet() else sichtbare },
                    beiAbbrechen = { auswahl = emptySet() },
                    beiErneut = {
                        val ziel = auswahl
                        auswahl = emptySet()
                        vm.erneutAlle(ziel)
                    },
                    beiLoeschen = { loeschDialog = auswahl },
                )
            }
        }

        loeschDialog?.let { codes ->
            val betroffene = alle.filter { it.shortcode in codes }
            if (betroffene.isEmpty()) {
                loeschDialog = null
            } else {
                LoeschDialog(
                    items = betroffene,
                    abbrechen = { loeschDialog = null },
                    bestaetigen = {
                        loeschDialog = null
                        auswahl = emptySet()
                        vm.loeschen(codes)
                    },
                )
            }
        }
    }

    @Composable
    private fun AuswahlLeiste(
        anzahl: Int,
        alleGewaehlt: Boolean,
        beiAlle: () -> Unit,
        beiAbbrechen: () -> Unit,
        beiErneut: () -> Unit,
        beiLoeschen: () -> Unit,
    ) {
        val f = F
        Row(
            Modifier
                .fillMaxWidth()
                .shadow(12.dp, RoundedCornerShape(28.dp))
                .clip(RoundedCornerShape(28.dp))
                .background(f.karte)
                .border(1.dp, f.rand, RoundedCornerShape(28.dp))
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconPille(Icons.Rounded.Close, "Auswahl aufheben", beiAbbrechen, umriss = false, groesse = 38.dp)
            Text(
                "$anzahl",
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                modifier = Modifier.padding(start = 2.dp, end = 4.dp),
            )
            Abstand()
            IconPille(
                icon = Icons.Rounded.DoneAll,
                beschreibung = if (alleGewaehlt) "Alle abwählen" else "Alle auswählen",
                onClick = beiAlle,
                umriss = !alleGewaehlt,
                hintergrund = if (alleGewaehlt) f.akzentWeich else null,
                tint = if (alleGewaehlt) f.akzent else f.vordergrund,
                groesse = 38.dp,
            )
            Spacer(Modifier.width(6.dp))
            PillenButton(
                "Erneut", beiErneut,
                icon = Icons.Rounded.Refresh,
                variante = Variante.Akzent,
                hoehe = 40.dp,
                innenHorizontal = 12.dp,
                haptik = HapticFeedbackType.Confirm,
            )
            Spacer(Modifier.width(6.dp))
            PillenButton(
                "Löschen", beiLoeschen,
                icon = Icons.Rounded.DeleteOutline,
                variante = Variante.Gefahr,
                hoehe = 40.dp,
                innenHorizontal = 12.dp,
                haptik = HapticFeedbackType.Confirm,
            )
        }
    }

    @Composable
    private fun LoeschDialog(
        items: List<ItemEntity>,
        abbrechen: () -> Unit,
        bestaetigen: () -> Unit,
    ) {
        val f = F
        val einzeln = items.size == 1
        val titel = if (einzeln) "Beitrag löschen?" else "${items.size} Beiträge löschen?"
        val hatFertig = items.any { it.status == "fertig" }
        val hatInArbeit = items.any { it.status == "in_arbeit" }
        AlertDialog(
            onDismissRequest = abbrechen,
            containerColor = f.karte,
            shape = RoundedCornerShape(28.dp),
            title = { Text(titel, style = MaterialTheme.typography.titleLarge) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (einzeln) {
                        val name = items.first().ergebnisTitel ?: "${quelleName(items.first().quelle)}-Beitrag"
                        Text(
                            "„$name“ wird aus der App und der Inbox entfernt.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    } else {
                        Text(
                            "Die ausgewählten Beiträge werden aus der App und der Inbox entfernt.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    if (hatFertig) {
                        Text(
                            "Bereits erzeugte Notizen am PC bleiben erhalten.",
                            color = f.gedaempftText,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (hatInArbeit) {
                        Text(
                            "Laufende Auswertungen am PC laufen ggf. noch zu Ende.",
                            color = f.gedaempftText,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            },
            confirmButton = {
                PillenButton(
                    "Löschen", bestaetigen,
                    variante = Variante.Gefahr,
                    hoehe = 42.dp,
                    haptik = HapticFeedbackType.Confirm,
                )
            },
            dismissButton = {
                PillenButton("Abbrechen", abbrechen, variante = Variante.Umriss, hoehe = 42.dp)
            },
        )
    }

    @Composable
    private fun Leer(ganzLeer: Boolean) {
        val f = F
        Column(
            Modifier.fillMaxWidth().padding(vertical = 40.dp, horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(if (ganzLeer) "Noch nichts geteilt" else "Nichts in diesem Filter", style = MaterialTheme.typography.titleMedium)
            if (ganzLeer) Text(
                "In Instagram ein Reel teilen und „In Reel-Inbox“ wählen.",
                color = f.gedaempftText, style = MaterialTheme.typography.bodyMedium,
            )
        }
    }

    /** Eine Zeile PC-Status. Der Übermitteln-Knopf erscheint nur, wenn etwas wartet. */
    @Composable
    private fun PcBereich() {
        val f = F
        val pc by vm.pc.collectAsStateWithLifecycle()
        val auftrag by vm.auftrag.collectAsStateWithLifecycle()
        val busy by vm.beschaeftigt.collectAsStateWithLifecycle()
        val offeneNachrichten by vm.offeneNachrichten.collectAsStateWithLifecycle()
        val meldung by vm.meldung.collectAsStateWithLifecycle()
        val items by vm.items.collectAsStateWithLifecycle()
        // Fehler-Einträge werden erst nach explizitem „Erneut“ vom PC verarbeitet – hier nicht mitzählen
        val wartendItems = items.count {
            it.status in setOf("lokal", "neu")
                || (it.status == "fertig" && it.projekt != null && it.projektPasst == null)
                || it.lokalVersion != it.syncVersion
        }
        val wartend = wartendItems + offeneNachrichten
        val online = pc?.online == true
        val zuletzt = pc?.zuletzt
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PulsPunkt(if (online) f.erfolg else f.gedaempftText, aktiv = online, groesse = 8.dp)
                Text(
                    when {
                        pc == null -> "PC wird geprüft …"
                        online -> "PC online"
                        zuletzt != null -> "PC offline · ${vorZeit(zuletzt)}"
                        else -> "PC noch nie verbunden"
                    },
                    color = f.gedaempftText, style = MaterialTheme.typography.bodyMedium,
                )
            }
            AnimatedVisibility(wartend > 0 && !busy, enter = expandVertically(federRuhig()) + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                PillenButton(
                    "$wartend an PC übermitteln",
                    { vm.uebermitteln() },
                    Modifier.fillMaxWidth(),
                    icon = Icons.AutoMirrored.Rounded.Send,
                    variante = Variante.Akzent,
                    aktiv = online,
                    haptik = HapticFeedbackType.Confirm,
                )
            }
            val a = auftrag
            AnimatedVisibility(busy, enter = expandVertically(federRuhig()) + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                Fortschritt(a, items.firstOrNull { it.projekt != null && it.projektPasst == null }?.projekt)
            }
            AnimatedVisibility(!busy && a?.status == "fehler") {
                Text("Fehler am PC: ${a?.meldung ?: "unbekannt"}", color = f.gefahr, style = MaterialTheme.typography.bodySmall)
            }
            AnimatedVisibility(meldung != null) {
                Text(meldung.orEmpty(), color = f.gefahr, style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    /** Was der PC gerade tut, als Schritte. Die Schritte meldet inbox_sync.py in sync_auftraege.meldung. */
    @Composable
    private fun Fortschritt(a: Auftrag?, offenesProjekt: String?) {
        val f = F
        val m = a?.meldung.orEmpty()
        val istAntwort = m == "antwort" || m.startsWith("umsetzen:")
        val projekt = when {
            m.startsWith("projekt:") -> m.removePrefix("projekt:")
            m.startsWith("umsetzen:") -> m.removePrefix("umsetzen:").ifBlank { offenesProjekt }
            else -> offenesProjekt
        }
        val schritte = if (istAntwort) {
            listOf("PC startet", if (m.startsWith("umsetzen:") && !projekt.isNullOrBlank()) "In $projekt umsetzen" else "Antwort erstellen")
        } else {
            listOfNotNull("PC startet", "Reel herunterladen", "Auswerten", projekt?.let { "Gegen $it prüfen" })
        }
        val aktuell = when {
            a == null || a.status == "offen" -> 0
            istAntwort -> 1
            m == "auswerten" -> 2
            m.startsWith("projekt:") -> 3
            else -> 1
        }
        val start = remember(a?.id) { runCatching { a?.angefordertAm?.millis() }.getOrNull() ?: System.currentTimeMillis() }
        val sekunden by produceState(0, start) {
            while (true) { value = ((System.currentTimeMillis() - start) / 1000).toInt().coerceAtLeast(0); delay(1000) }
        }
        Karte(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("PC arbeitet", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    Text("${sekunden / 60}:${"%02d".format(sekunden % 60)}", color = f.gedaempftText, style = MaterialTheme.typography.labelMedium)
                }
                schritte.forEachIndexed { i, s ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
                            when {
                                i < aktuell -> Box(Modifier.size(20.dp).background(f.erfolg.copy(alpha = 0.16f), CircleShape), contentAlignment = Alignment.Center) {
                                    Icon(Icons.Rounded.Check, null, Modifier.size(14.dp), tint = f.erfolg)
                                }
                                i == aktuell -> PulsPunkt(f.akzent, true, 8.dp)
                                else -> Box(Modifier.size(8.dp).background(f.rand, CircleShape))
                            }
                        }
                        Text(
                            s, modifier = Modifier.padding(start = 10.dp),
                            color = if (i == aktuell) f.vordergrund else f.gedaempftText,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (i == aktuell) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
                Text(
                    "Dauert meist 2–5 Minuten. Du kannst die App schließen, das Ergebnis ist beim nächsten Öffnen da.",
                    color = f.gedaempftText, style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }

    @Composable
    private fun ItemZeile(
        i: ItemEntity,
        gewaehlt: Boolean,
        auswahlModus: Boolean,
        modifier: Modifier,
        beiKlick: () -> Unit,
        beiLangKlick: () -> Unit,
    ) {
        val f = F
        val quelle = remember { MutableInteractionSource() }
        val gedrueckt by quelle.collectIsPressedAsState()
        val halteFortschritt = remember { Animatable(0f) }
        LaunchedEffect(gedrueckt, auswahlModus) {
            if (gedrueckt && !auswahlModus) {
                halteFortschritt.snapTo(0f)
                delay(180) // kurze Tipps und Scrollen blitzen nicht auf
                halteFortschritt.animateTo(1f, tween((HALTE_AUSWAHL_MS - 180L).toInt(), easing = LinearEasing))
            } else {
                halteFortschritt.animateTo(0f, tween(140))
            }
        }
        val basisFarbe by animateColorAsState(if (gewaehlt) lerp(f.karte, f.akzentWeich, 0.55f) else f.karte, federRuhig(), label = "karteBg")
        val basisRand by animateColorAsState(if (gewaehlt) f.akzent else f.rand, federRuhig(), label = "karteRand")
        val p = halteFortschritt.value
        val farbe = if (p > 0f && !auswahlModus) lerp(basisFarbe, f.akzentWeich, p * 0.45f) else basisFarbe
        val rand = if (p > 0f && !auswahlModus) lerp(basisRand, f.akzent, p) else basisRand
        val randBreite by animateDpAsState(if (gewaehlt || p > 0.25f) 1.5.dp else 1.dp, federRuhig(), label = "karteRandBreite")

        Karte(
            modifier = modifier.fillMaxWidth(),
            onClick = beiKlick,
            onLongClick = if (auswahlModus) beiKlick else beiLangKlick,
            haltedauerMs = if (auswahlModus) null else HALTE_AUSWAHL_MS,
            farbe = farbe,
            rand = rand,
            randBreite = randBreite,
            innen = PaddingValues(16.dp),
            quelle = quelle,
            klickHaptik = if (auswahlModus) HapticFeedbackType.SegmentTick else HapticFeedbackType.ContextClick,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AnimatedVisibility(
                    visible = auswahlModus,
                    enter = expandHorizontally(federRuhig()) + fadeIn(federRuhig()),
                    exit = shrinkHorizontally(federRuhig()) + fadeOut(federRuhig()),
                ) {
                    val kreisBg by animateColorAsState(if (gewaehlt) f.akzent else Color.Transparent, federRuhig(), label = "kreisBg")
                    val kreisRand by animateColorAsState(if (gewaehlt) f.akzent else f.rand, federRuhig(), label = "kreisRand")
                    Box(Modifier.padding(end = 12.dp)) {
                        Box(
                            Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(kreisBg)
                                .border(1.5.dp, kreisRand, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            androidx.compose.animation.AnimatedVisibility(
                                visible = gewaehlt,
                                enter = scaleIn(feder()) + fadeIn(),
                                exit = scaleOut(federRuhig()) + fadeOut(),
                            ) {
                                Icon(Icons.Rounded.Check, null, Modifier.size(15.dp), tint = Color.White)
                            }
                        }
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        i.ergebnisTitel ?: "${quelleName(i.quelle)}-Beitrag",
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    // Priorität: Fehler zuerst > laufender/offener Status > Projekt-Check > Fazit
                    when {
                        i.status == "fehler" -> Marke(
                            if (i.projekt != null) "${i.projekt} · Fehler" else "Fehler",
                            f.gefahr, f.gefahr.copy(alpha = 0.12f), Icons.Rounded.ErrorOutline,
                        )
                        i.status != "fertig" -> StatusMarke(i)
                        i.projekt != null -> ProjektMarke(i)
                        else -> i.ergebnisFazit?.let {
                            Text(it, color = f.gedaempftText, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                val wert = i.wertNeu ?: i.ergebnisWert
                if (wert != null) {
                    Box(Modifier.width(12.dp))
                    WertMarke(wert)
                }
            }
        }
    }

    @Composable
    private fun StatusMarke(i: ItemEntity) {
        val f = F
        val praefix = i.projekt?.let { "$it · " }.orEmpty()
        when (i.status) {
            "fehler" -> Marke("${praefix}Fehler", f.gefahr, f.gefahr.copy(alpha = 0.12f), Icons.Rounded.ErrorOutline)
            "in_arbeit" -> Marke("${praefix}wird ausgewertet", f.akzent, f.akzentWeich)
            "lokal" -> Marke("${praefix}nicht hochgeladen")
            else -> Marke("${praefix}wartet auf PC")
        }
    }

    @Composable
    private fun ProjektMarke(i: ItemEntity) {
        val f = F
        val p = i.projekt ?: return
        when (i.projektPasst) {
            "ja" -> Marke("$p · passt", f.erfolg, f.erfolg.copy(alpha = 0.12f), Icons.Rounded.Check)
            "teilweise" -> Marke("$p · teilweise", wertFarbe("B"), wertFarbe("B").copy(alpha = 0.12f), Icons.Rounded.Remove)
            "nein" -> Marke("$p · passt nicht", f.gedaempftText, f.gedaempft, Icons.Rounded.Close)
            "fehler" -> Marke("$p · Fehler", f.gefahr, f.gefahr.copy(alpha = 0.12f), Icons.Rounded.ErrorOutline)
            else -> Marke("$p · wird geprüft", f.akzent, f.akzentWeich, Icons.Rounded.Folder)
        }
    }

    private fun quelleName(q: String) = when (q) {
        "instagram" -> "Instagram"
        "youtube" -> "YouTube"
        "x" -> "X"
        else -> "Web"
    }

    // ---------- Detail ----------

    @Composable
    private fun Detail(sc: String, zurueck: () -> Unit) {
        val dao = App.db.dao()
        val item by remember(sc) { dao.item(sc) }.collectAsStateWithLifecycle(null)
        val voices by remember(sc) { dao.voice(sc) }.collectAsStateWithLifecycle(emptyList())
        val nachrichten by remember(sc) { dao.nachrichten(sc) }.collectAsStateWithLifecycle(emptyList())
        val pc by vm.pc.collectAsStateWithLifecycle()
        var loeschDialog by remember { mutableStateOf(false) }
        val i = item ?: return
        val ausgewertet = i.ergebnisWert != null || i.ergebnisFazit != null
        var einstellungenOffen by rememberSaveable(sc) { mutableStateOf(!ausgewertet) }
        Column(
            Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp).padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Row(
                Modifier.padding(top = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IconPille(Icons.AutoMirrored.Rounded.ArrowBack, "Zurück", zurueck)
                Abstand()
                IconPille(Icons.Rounded.DeleteOutline, "Beitrag löschen", { loeschDialog = true }, tint = F.gefahr)
                PillenButton(
                    "Öffnen", { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(i.url))) },
                    icon = Icons.AutoMirrored.Rounded.OpenInNew, variante = Variante.Umriss, hoehe = 42.dp,
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    i.ergebnisTitel ?: "${quelleName(i.quelle)}-Beitrag",
                    style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                )
                if (i.analyseModus != "beides") {
                    Auswahl.label(Auswahl.analyseModi, i.analyseModus)?.let { Marke(it) }
                }
            }
            i.ergebnisVideo?.let { ReelVideo(it) }
            Ergebnis(i)
            ProjektErgebnis(i)
            i.ergebnisAnalyse?.let { Analyse(it) }
            if (ausgewertet || nachrichten.isNotEmpty()) {
                AntwortBereich(
                    item = i,
                    nachrichten = nachrichten,
                    recorder = recorder,
                    pcOnline = pc?.online == true,
                    beiTextSenden = { text, modus -> vm.nachrichtText(sc, text, modus) },
                    beiVoiceSenden = { datei, sek, modus -> vm.nachrichtVoice(sc, datei, sek, modus) },
                )
            }
            if (ausgewertet) {
                val drehung by animateFloatAsState(if (einstellungenOffen) 180f else 0f, federRuhig(), label = "einst")
                Karte(Modifier.fillMaxWidth(), innen = PaddingValues(horizontal = 18.dp, vertical = 4.dp)) {
                    Column {
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable(remember { MutableInteractionSource() }, null) { einstellungenOffen = !einstellungenOffen }
                                .padding(vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Vorgaben & Modus anpassen", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                            Icon(Icons.Rounded.ExpandMore, null, Modifier.rotate(drehung), tint = F.gedaempftText)
                        }
                        AnimatedVisibility(
                            einstellungenOffen,
                            enter = expandVertically(federRuhig()) + fadeIn(),
                            exit = shrinkVertically(federRuhig()) + fadeOut(),
                        ) {
                            Column(Modifier.padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                ItemEditor(i, voices, recorder)
                                if (i.status == "fertig") Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                    PillenButton("Neu auswerten", { erneut(sc) }, icon = Icons.Rounded.Refresh, variante = Variante.Umriss, hoehe = 40.dp)
                                }
                            }
                        }
                    }
                }
            } else {
                ItemEditor(i, voices, recorder)
            }
        }
        if (loeschDialog) {
            LoeschDialog(
                items = listOf(i),
                abbrechen = { loeschDialog = false },
                bestaetigen = {
                    loeschDialog = false
                    if (recorder.laeuft) recorder.stoppen()?.first?.delete() // laufende Aufnahme verwerfen
                    Abspieler.stoppen()
                    zurueck()
                    vm.loeschen(setOf(sc))
                },
            )
        }
    }

    /** Eintrag zurück in die Warteschlange und den PC (falls online) sofort anstoßen. */
    private fun erneut(sc: String) {
        vm.erneutAlle(setOf(sc))
    }

    @Composable
    private fun Ergebnis(i: ItemEntity) {
        val f = F
        when {
            i.status == "fehler" -> Karte(Modifier.fillMaxWidth(), farbe = f.gefahr.copy(alpha = 0.08f), rand = f.gefahr.copy(alpha = 0.3f)) {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.ErrorOutline, null, tint = f.gefahr)
                        Text(
                            i.fehler ?: "Fehler am PC", color = f.gefahr, modifier = Modifier.padding(start = 10.dp),
                            style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    PillenButton(
                        "Erneut versuchen", { erneut(i.shortcode) }, icon = Icons.Rounded.Refresh,
                        variante = Variante.Umriss, hoehe = 40.dp, haptik = HapticFeedbackType.Confirm,
                    )
                }
            }
            i.ergebnisWert == null && i.ergebnisFazit == null -> Karte(Modifier.fillMaxWidth(), farbe = f.gedaempft, rand = Color.Transparent) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PulsPunkt(if (i.status == "in_arbeit") f.akzent else f.gedaempftText, i.status == "in_arbeit", 6.dp)
                    Text(
                        when (i.status) {
                            "in_arbeit" -> "Wird gerade ausgewertet …"
                            "lokal" -> "Noch nicht hochgeladen"
                            else -> "Wartet auf den PC"
                        },
                        color = f.gedaempftText,
                    )
                }
            }
            else -> Karte(Modifier.fillMaxWidth(), farbe = f.akzentWeich, rand = Color.Transparent) {
                Row(verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        i.ergebnisUrteil?.let {
                            Text(it.uppercase(), color = f.akzent, style = MaterialTheme.typography.labelMedium)
                        }
                        i.ergebnisFazit?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    }
                    i.ergebnisWert?.let {
                        Box(Modifier.width(12.dp))
                        AnimatedContent(i.wertNeu ?: it, transitionSpec = { scaleIn(feder()) + fadeIn() togetherWith fadeOut() }, label = "wert") { w ->
                            WertMarke(w, 44.dp)
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun ProjektErgebnis(i: ItemEntity) {
        val f = F
        val p = i.projekt ?: return
        val (farbe, icon, titel) = when (i.projektPasst) {
            "ja" -> Triple(f.erfolg, Icons.Rounded.Check, "Passt zu $p")
            "teilweise" -> Triple(wertFarbe("B"), Icons.Rounded.Remove, "Passt teilweise zu $p")
            "nein" -> Triple(f.gedaempftText, Icons.Rounded.Close, "Passt nicht zu $p")
            "fehler" -> Triple(f.gefahr, Icons.Rounded.ErrorOutline, "Fehler bei $p")
            else -> Triple(f.akzent, Icons.Rounded.Folder, "Wird gegen $p geprüft")
        }
        // Ausführlicher Bericht nur, wenn er zum gewählten Projekt gehört
        val bericht = if (i.projektPasst != null && i.projektPasst != "fehler") projektBericht(i.ergebnisAnalyse, p) else null
        var offen by rememberSaveable(i.shortcode, p) { mutableStateOf(false) }
        Karte(Modifier.fillMaxWidth(), onClick = bericht?.let { { offen = !offen } }) {
            Column {
                Row(verticalAlignment = Alignment.Top) {
                    Box(Modifier.size(36.dp).background(farbe.copy(alpha = 0.14f), CircleShape), contentAlignment = Alignment.Center) {
                        Icon(icon, null, Modifier.size(20.dp), tint = farbe)
                    }
                    Column(Modifier.padding(start = 12.dp).weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(titel, style = MaterialTheme.typography.titleSmall)
                        Text(
                            i.projektKurz ?: "Sobald der PC den Fund ausgewertet hat.",
                            color = f.gedaempftText, style = MaterialTheme.typography.bodyMedium,
                        )
                        if (bericht != null && !offen) Text(
                            "Begründung ansehen", color = f.akzent, style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
                AnimatedVisibility(offen && bericht != null, enter = expandVertically(federRuhig()) + fadeIn(), exit = shrinkVertically(federRuhig()) + fadeOut()) {
                    MarkdownText(bericht ?: "", Modifier.padding(top = 14.dp))
                }
            }
        }
    }
}
