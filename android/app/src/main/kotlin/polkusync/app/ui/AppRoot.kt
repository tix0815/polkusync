package polkusync.app.ui

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import polkusync.app.App
import polkusync.app.BackupScheduler
import polkusync.app.ImportOutcome
import polkusync.app.ImportReport
import polkusync.app.SyncMode
import polkusync.app.SyncService
import polkusync.app.SyncSnapshot
import polkusync.app.SyncState
import polkusync.app.toReview
import polkusync.core.SportGroup
import polkusync.core.tr

private const val TAB_WORKOUTS = "workouts"
private const val TAB_HEALTH = "health"

private val BLUETOOTH = listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)

private fun Context.granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

@Composable
fun AppRoot(incoming: MutableStateFlow<List<Uri>>) {
    val app = App.instance
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val summaries by app.library.summaries.collectAsState()
    val sync by SyncState.flow.collectAsState()
    var detailId by rememberSaveable { mutableStateOf<String?>(null) }
    var shownId by rememberSaveable { mutableStateOf<String?>(null) } // bleibt während der Ausblend-Animation
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var tab by rememberSaveable { mutableStateOf(TAB_WORKOUTS) }
    val tabs = rememberSaveableStateHolder() // jede Seite behält Filter und Rollstand, während die andere zu sehen ist
    var showSync by rememberSaveable { mutableStateOf(false) }
    var tourIds by rememberSaveable { mutableStateOf<List<String>?>(null) }
    var shownTour by rememberSaveable { mutableStateOf<List<String>?>(null) } // bleibt während der Ausblend-Animation
    var showPhotos by rememberSaveable { mutableStateOf(false) }
    var showBackup by rememberSaveable { mutableStateOf(false) }
    val photos by app.photos.photos.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    var importing by remember { mutableStateOf<String?>(null) }
    var report by remember { mutableStateOf<ImportReport?>(null) }

    fun open(id: String) {
        shownId = id
        detailId = id
    }

    fun runImport(uris: List<Uri>) {
        if (importing != null) return
        scope.launch {
            importing = tr("Lese Dateien …", "Reading files …")
            val result = app.importer.import(uris) { importing = it }
            importing = null
            report = result
            BackupScheduler.requestAll(context)
        }
    }

    val pending by incoming.collectAsState()
    LaunchedEffect(pending) {
        if (pending.isNotEmpty()) {
            incoming.value = emptyList()
            runImport(pending)
        }
    }

    // Merkt über die Berechtigungsfrage hinweg, welcher Lauf gemeint war.
    var modeNext by remember { mutableStateOf(SyncMode.SYNC) }

    fun startSync() {
        if (context.getSystemService(BluetoothManager::class.java).adapter?.isEnabled != true) {
            scope.launch { snackbar.showSnackbar(tr("Bluetooth ist ausgeschaltet. Bitte einschalten und noch einmal tippen.", "Bluetooth is switched off. Please switch it on and tap again.")) }
            return
        }
        SyncService.start(context, modeNext)
        showSync = true
    }

    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (BLUETOOTH.all { context.granted(it) }) {
            startSync() // läuft auch ohne Benachrichtigungen, dann nur ohne sichtbaren Fortschritt außerhalb der App
        } else {
            scope.launch { snackbar.showSnackbar(tr("Ohne die Berechtigung „Geräte in der Nähe“ erreicht die App die Uhr nicht.", "Without the “Nearby devices” permission the app cannot reach the watch.")) }
        }
    }

    fun requestSync(mode: SyncMode = SyncMode.SYNC) {
        if (sync.running) {
            showSync = true
            return
        }
        modeNext = mode
        val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        val missing = BLUETOOTH.filter { !context.granted(it) }.toMutableList()
        if (!context.granted(Manifest.permission.POST_NOTIFICATIONS) && (missing.isNotEmpty() || !prefs.getBoolean("askedNotifications", false))) {
            missing.add(Manifest.permission.POST_NOTIFICATIONS)
            prefs.edit().putBoolean("askedNotifications", true).apply()
        }
        if (missing.isEmpty()) startSync() else permissions.launch(missing.toTypedArray())
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) runImport(uris)
    }
    val pickFiles = { picker.launch(arrayOf("*/*")) }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.fillMaxSize()) {
            // Die Leiste unten hält selbst Abstand zur Systemleiste; die Seiten darüber dürfen ihn nicht noch einmal lassen.
            Box(Modifier.weight(1f).consumeWindowInsets(WindowInsets.navigationBars)) {
                tabs.SaveableStateProvider(tab) {
                    if (tab == TAB_HEALTH) {
                        HealthScreen(
                            summaries = summaries,
                            sync = sync,
                            onSync = { requestSync() },
                            onSettings = { showSettings = true },
                            onOpen = ::open,
                        )
                    } else {
                        HomeScreen(
                            summaries = summaries,
                            sync = sync,
                            onOpen = ::open,
                            onSync = { requestSync() },
                            onShowSync = { showSync = true },
                            onSettings = { showSettings = true },
                            onImport = pickFiles,
                            onTour = { ids ->
                                shownTour = ids
                                tourIds = ids
                            },
                            onPhotos = { showPhotos = true },
                            onBackup = { showBackup = true },
                        )
                    }
                }
            }
            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                NavigationBarItem(
                    selected = tab == TAB_WORKOUTS, onClick = { tab = TAB_WORKOUTS },
                    icon = { Icon(AppIcons.sport(SportGroup.HIKE), null) }, label = { Text("Workouts") },
                )
                NavigationBarItem(
                    selected = tab == TAB_HEALTH, onClick = { tab = TAB_HEALTH },
                    icon = { Icon(AppIcons.Heart, null) }, label = { Text(tr("Gesundheit", "Health")) },
                )
            }
        }
        AnimatedVisibility(
            visible = showSettings,
            enter = slideInHorizontally { it / 4 } + fadeIn(),
            exit = slideOutHorizontally { it / 4 } + fadeOut(),
        ) {
            SettingsScreen(
                sync = sync, onBack = { showSettings = false }, onSync = { requestSync() }, onVerify = { requestSync(SyncMode.VERIFY) }, onGnss = { requestSync(SyncMode.GNSS) },
                onShowSync = { showSync = true }, onImport = pickFiles, onBackup = { showBackup = true },
            )
        }
        AnimatedVisibility(
            visible = detailId != null,
            enter = slideInHorizontally { it / 4 } + fadeIn(),
            exit = slideOutHorizontally { it / 4 } + fadeOut(),
        ) {
            shownId?.let { id -> DetailScreen(id = id, onBack = { detailId = null }) }
        }
        AnimatedVisibility(
            visible = tourIds != null,
            enter = slideInHorizontally { it / 4 } + fadeIn(),
            exit = slideOutHorizontally { it / 4 } + fadeOut(),
        ) {
            shownTour?.let { ids -> TourScreen(ids = ids, onBack = { tourIds = null }) }
        }
        AnimatedVisibility(
            visible = showPhotos,
            enter = slideInHorizontally { it / 4 } + fadeIn(),
            exit = slideOutHorizontally { it / 4 } + fadeOut(),
        ) {
            BackHandler { showPhotos = false }
            PhotosScreen(onBack = { showPhotos = false })
        }
        AnimatedVisibility(
            visible = showBackup,
            enter = slideInHorizontally { it / 4 } + fadeIn(),
            exit = slideOutHorizontally { it / 4 } + fadeOut(),
        ) {
            BackHandler { showBackup = false }
            BackupScreen(onBack = { showBackup = false })
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
    }
    BackHandler(enabled = tourIds != null) { tourIds = null }
    BackHandler(enabled = showSettings) { showSettings = false }
    BackHandler(enabled = detailId != null) { detailId = null }

    if (showSync) {
        ModalBottomSheet(onDismissRequest = { showSync = false }) {
            SyncPanel(sync, onStart = { requestSync(modeNext) }, onClose = { showSync = false })
        }
    }

    importing?.let { current ->
        AlertDialog(
            onDismissRequest = {},
            confirmButton = {},
            title = { Text(tr("Import läuft", "Import running")) },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.width(28.dp).height(28.dp), strokeWidth = 3.dp)
                    Spacer(Modifier.width(16.dp))
                    Text(current, maxLines = 2)
                }
            },
        )
    }

    report?.let { done ->
        val single = done.results.singleOrNull()?.takeIf { it.id != null }
        val waiting = (done.archive?.photos ?: 0) > 0 && toReview(photos, summaries.orEmpty()) > 0
        AlertDialog(
            onDismissRequest = { report = null },
            confirmButton = {
                TextButton(onClick = {
                    report = null
                    if (waiting) showPhotos = true else single?.id?.let { showSettings = false; open(it) }
                }) { Text(if (waiting) tr("Fotos durchsehen", "Review photos") else if (single != null) tr("Anzeigen", "Show") else "OK") }
            },
            dismissButton = if (single != null || waiting) ({ TextButton(onClick = { report = null }) { Text(tr("Schließen", "Close")) } }) else null,
            title = { Text("Import") },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    Text(done.summary())
                    for (line in done.archiveLines()) {
                        Spacer(Modifier.height(8.dp))
                        Text(line, style = MaterialTheme.typography.bodySmall)
                    }
                    for (failure in done.failed) {
                        Spacer(Modifier.height(8.dp))
                        Text("${failure.name}: ${failure.detail}", style = MaterialTheme.typography.bodySmall)
                    }
                    if (single?.outcome == ImportOutcome.DUPLICATE) {
                        Spacer(Modifier.height(8.dp))
                        Text(tr("Diese Aufzeichnung ist ${single.detail}.", "This recording is ${single.detail}."), style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
        )
    }
}

/** Stand und Protokoll des Abrufs. */
@Composable
fun SyncPanel(sync: SyncSnapshot, onStart: () -> Unit, onClose: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding()) {
        Text(tr("Abruf von der Uhr", "Sync from the watch"), style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(12.dp))
        Text(
            when {
                sync.running -> sync.status
                sync.error != null -> tr("Nicht fertig geworden: ${sync.error}", "Not finished: ${sync.error}")
                sync.result != null -> sync.result
                else -> tr("Die Uhr muss in der Nähe sein und darf mit keinem anderen Gerät gekoppelt sein.", "The watch must be nearby and must not be paired with any other device.")
            },
            style = MaterialTheme.typography.bodyLarge,
            color = if (!sync.running && sync.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
        if (sync.running) {
            Spacer(Modifier.height(12.dp))
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Text(
                tr("Läuft im Hintergrund weiter, auch wenn du die App verlässt oder den Bildschirm ausschaltest.", "Keeps running in the background, even if you leave the app or switch the screen off."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (sync.lines.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            val scroll = rememberScrollState()
            LaunchedEffect(sync.lines.size) { scroll.scrollTo(scroll.maxValue) }
            Box(
                Modifier.fillMaxWidth().heightIn(max = 220.dp).clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest).verticalScroll(scroll).padding(12.dp),
            ) {
                Text(
                    sync.lines.joinToString("\n"),
                    fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(20.dp))
        // Der große Knopf ist immer der nächste sinnvolle Schritt; schließen lässt sich das Fenster in jedem Zustand.
        when {
            sync.running -> OutlinedButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text(tr("Im Hintergrund weiterlaufen lassen", "Continue in the background")) }
            sync.error != null -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onClose, modifier = Modifier.weight(1f)) { Text(tr("Schließen", "Close")) }
                Button(onClick = onStart, modifier = Modifier.weight(1f)) { Text(tr("Nochmal versuchen", "Try again")) }
            }
            sync.result != null -> Button(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text(tr("Fertig", "Done")) }
            else -> Button(onClick = onStart, modifier = Modifier.fillMaxWidth()) { Text(tr("Jetzt synchronisieren", "Sync now")) }
        }
    }
}
