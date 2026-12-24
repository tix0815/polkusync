package polkusync.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import polkusync.app.App
import polkusync.app.MapFeature
import polkusync.app.PhotoOutcome
import polkusync.core.CoordinateFormat
import polkusync.core.Metric
import polkusync.core.Session
import polkusync.core.Source
import polkusync.core.Stat
import polkusync.core.formatCoordinate
import polkusync.core.gpsQuality
import polkusync.core.rangeStats
import polkusync.core.tr

@Composable
fun DetailScreen(id: String, onBack: () -> Unit) {
    val loaded by produceState<Result<Session>?>(initialValue = null, id) {
        value = runCatching { App.instance.library.load(id) }
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        val result = loaded
        when {
            result == null -> Column {
                TopAppBar(
                    title = {}, navigationIcon = { IconButton(onClick = onBack) { Icon(AppIcons.Back, tr("Zurück", "Back")) } },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                )
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
            result.isFailure -> Column {
                TopAppBar(
                    title = { Text(tr("Nicht lesbar", "Unreadable")) }, navigationIcon = { IconButton(onClick = onBack) { Icon(AppIcons.Back, tr("Zurück", "Back")) } },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                )
                Text(
                    tr("Diese Aufzeichnung lässt sich nicht lesen: ${result.exceptionOrNull()?.message}", "This recording cannot be read: ${result.exceptionOrNull()?.message}"),
                    Modifier.padding(24.dp), color = MaterialTheme.colorScheme.error,
                )
            }
            else -> DetailContent(result.getOrThrow(), onBack)
        }
    }
}

@Composable
private fun DetailContent(session: Session, onBack: () -> Unit) {
    val app = App.instance
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val viz = LocalViz.current
    val look by app.settings.mapLook.collectAsState()
    val speedSmooth by app.settings.speedSmooth.collectAsState()
    val start = local(session.startMs, session.utcOffsetMin)
    val hasTrack = session.fixes.size >= 2

    val track = remember(session) { Projected(session) }
    val camera = remember(session) { MapCamera() }
    var cursorMs by remember(session) { mutableStateOf<Long?>(null) }

    val totalDistance = remember(session) {
        (session.distance?.values?.lastOrNull() ?: session.fixes.along.lastOrNull() ?: 0.0).toFloat()
    }
    val totalSeconds = (session.endMs - session.startMs) / 1000f
    var axisName by rememberSaveable(session.id) { mutableStateOf(if (totalDistance > 10f) Axis.DISTANCE.name else Axis.TIME.name) }
    val axis = Axis.valueOf(axisName)
    val full = if (axis == Axis.DISTANCE) Window(0f, totalDistance) else Window(0f, maxOf(totalSeconds, 1f))
    var window by remember(session, axis) { mutableStateOf(full) }
    val zoomed = window != full

    val available = remember(session) { Metric.entries.filter { it in session.channels } }
    var selectedNames by rememberSaveable(session.id) {
        mutableStateOf(listOf(Metric.ALTITUDE, Metric.HEART_RATE, Metric.SPEED).filter { it in session.channels }.map { it.name })
    }
    val selected = available.filter { it.name in selectedNames }

    fun timeAt(x: Float): Long = when (axis) {
        Axis.TIME -> session.startMs + (x * 1000).toLong()
        Axis.DISTANCE -> session.timeAtDistance(x.toDouble()) ?: session.startMs
    }
    val rangeFrom = if (zoomed) timeAt(window.from) else session.startMs
    val rangeTo = if (zoomed) timeAt(window.to) else session.endMs
    val stats = remember(session, rangeFrom, rangeTo) { rangeStats(session, rangeFrom, rangeTo) }

    var colorByName by rememberSaveable(session.id) { mutableStateOf<String?>(null) }
    val coloring = remember(session, colorByName) {
        colorByName?.let { trackColoring(session, Metric.valueOf(it), viz.ramp.size) }
    }
    var mapFraction by rememberSaveable { mutableFloatStateOf(0.42f) }
    var showLayers by remember { mutableStateOf(false) }
    var showExport by remember { mutableStateOf(false) }
    var showPicture by rememberSaveable(session.id) { mutableStateOf(false) }
    val stored by app.photos.photos.collectAsState()
    val photos = remember(stored, session) { stored.filter { it.belongsTo(session.startMs) } }
    var viewing by rememberSaveable(session.id) { mutableStateOf<String?>(null) }
    var background by rememberSaveable(session.id) { mutableStateOf<String?>(null) }
    var editNames by remember { mutableStateOf(false) }
    val names = rememberNames(session.id)
    val title = names.title(session.sport.label)
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }

    val addPhotos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        app.scope.launch {
            var failed = 0
            for (uri in uris) {
                val outcome = runCatching {
                    val data = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)!!.use { it.readBytes() } }
                    app.photos.add(data, uri.lastPathSegment ?: "", startMs = session.startMs)
                }.getOrDefault(PhotoOutcome.UNREADABLE)
                if (outcome == PhotoOutcome.UNREADABLE) failed++
            }
            if (failed > 0) notice = tr("$failed Fotos ließen sich nicht lesen.", "$failed photos could not be read.")
        }
    }
    val pickPhotos = { addPhotos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                // Antippen öffnet den Dialog für Name und Orte.
                Column(Modifier.clickable { editNames = true }) {
                    Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(
                            session.sport.label.takeIf { title != it }, names.route?.takeIf { names.custom != null },
                            dayShort(start), clock(start),
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            },
            navigationIcon = { IconButton(onClick = onBack) { Icon(AppIcons.Back, tr("Zurück", "Back")) } },
            actions = {
                if (hasTrack) IconButton(onClick = { background = null; showPicture = true }) { Icon(AppIcons.Picture, tr("Als Bild teilen", "Share as picture")) }
                IconButton(onClick = { showExport = true }) { Icon(AppIcons.Share, tr("Exportieren und teilen", "Export and share")) }
                IconButton(onClick = { menu = true }) { Icon(AppIcons.More, tr("Mehr", "More")) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(tr("Name und Orte bearbeiten", "Edit name and places")) }, onClick = { menu = false; editNames = true })
                    DropdownMenuItem(text = { Text(tr("Fotos hinzufügen", "Add photos")) }, onClick = { menu = false; pickPhotos() })
                    if (session.source == Source.FIT) {
                        DropdownMenuItem(text = { Text(tr("Import löschen", "Delete import")) }, onClick = { menu = false; confirmDelete = true })
                    }
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
        )

        BoxWithConstraints(Modifier.fillMaxSize()) {
            val totalHeight = maxHeight
            val totalPx = with(LocalDensity.current) { totalHeight.toPx() }
            Column(Modifier.fillMaxSize()) {
                if (hasTrack) {
                    Box(Modifier.fillMaxWidth().height(totalHeight * mapFraction)) {
                        TrackMap(
                            session = session, track = track, camera = camera, look = look, coloring = coloring,
                            cursorMs = cursorMs, focus = if (zoomed) rangeFrom..rangeTo else null,
                            onPick = { cursorMs = it }, modifier = Modifier.fillMaxSize(),
                        )
                        MapControls(
                            expanded = mapFraction > 0.6f,
                            onLayers = { showLayers = true },
                            onFit = { camera.fitted = false; camera.zoom += 0.0001 },
                            onExpand = { mapFraction = if (mapFraction > 0.6f) 0.42f else 0.86f },
                            modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
                        )
                        coloring?.let { ColorLegend(it, Modifier.align(Alignment.TopStart).padding(8.dp)) }
                        MapAttribution(look, Modifier.align(Alignment.BottomEnd))
                    }
                    // Griff: zieht die Grenze zwischen Karte und Auswertung.
                    Box(
                        Modifier.fillMaxWidth().height(22.dp)
                            .draggable(
                                orientation = Orientation.Vertical,
                                state = rememberDraggableState { delta -> mapFraction = (mapFraction + delta / totalPx).coerceIn(0f, 0.9f) },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(Modifier.width(36.dp).height(4.dp).clip(CircleShape).background(MaterialTheme.colorScheme.outlineVariant))
                    }
                }
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 24.dp),
                ) {
                    KeyFigures(session)

                    if (photos.isNotEmpty()) {
                        Card(tr("Fotos", "Photos")) {
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                for (photo in photos) PhotoThumb(photo, 104.dp) { viewing = photo.id }
                            }
                            TextButton(onClick = pickPhotos) { Text(tr("Hinzufügen", "Add")) }
                        }
                    }

                    if (available.isNotEmpty()) {
                        Card(tr("Verlauf", "Charts")) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (totalDistance > 10f) {
                                    SingleChoiceSegmentedButtonRow {
                                        Axis.entries.forEachIndexed { index, option ->
                                            SegmentedButton(
                                                selected = axis == option, onClick = { axisName = option.name },
                                                shape = SegmentedButtonDefaults.itemShape(index, Axis.entries.size),
                                            ) { Text(option.label) }
                                        }
                                    }
                                }
                                Spacer(Modifier.weight(1f))
                                if (zoomed) TextButton(onClick = { window = full }) { Text(tr("Ganze Strecke", "Whole track")) }
                            }
                            Spacer(Modifier.height(8.dp))
                            // Eine Zeile zum Wischen: so bleiben die Diagramme ohne Rollen sichtbar.
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                for (metric in available) {
                                    val on = metric.name in selectedNames
                                    FilterChip(
                                        selected = on,
                                        onClick = { selectedNames = if (on) selectedNames - metric.name else selectedNames + metric.name },
                                        label = { Text(metric.label) },
                                    )
                                }
                            }
                            Readout(session, cursorMs, zoomed, stats, onClear = { cursorMs = null })
                            if (selected.isNotEmpty()) {
                                ChartStack(
                                    session = session, axis = axis, metrics = selected, full = full, window = window,
                                    rangeStats = stats, cursorMs = cursorMs,
                                    onCursor = { cursorMs = it }, onWindow = { window = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    smoothSpeed = speedSmooth,
                                )
                                if (Metric.SPEED in selected) {
                                    // Bereinigt ist der Normalfall; der Schalter ist für den Blick auf die Werte des Geräts.
                                    if (speedSmooth) {
                                        Note(
                                            if (axis == Axis.TIME) tr("Tempo: Stand ist blau hinterlegt statt als Sprung auf 0 gezeichnet, steile Zacken sind abgeflacht. Hineinzoomen zeigt mehr.", "Speed: standing is shaded blue instead of drawn as a jump to 0, steep spikes are flattened. Zooming in shows more.")
                                            else tr("Tempo: Stand fällt weg statt als Nadel auf 0 gezeichnet zu werden, steile Zacken sind abgeflacht. Hineinzoomen zeigt mehr.", "Speed: standing is left out instead of drawn as a needle to 0, steep spikes are flattened. Zooming in shows more."),
                                        )
                                    } else {
                                        Note(tr("Tempo: jeder Wert des Geräts, auch die Sprünge auf 0 im Stand.", "Speed: every value from the device, including the jumps to 0 while standing."))
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(tr("Rohwerte des Tempos zeigen", "Show raw speed values"), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                        Switch(checked = !speedSmooth, onCheckedChange = { app.settings.setSpeedSmooth(!it) })
                                    }
                                }
                                if (axis == Axis.TIME && session.pauses.isNotEmpty()) {
                                    Note(tr("Grau hinterlegt: Pause. Die Uhr misst den Puls dort weiter, alles andere ruht.", "Grey background: pause. The watch keeps measuring heart rate there, everything else rests."))
                                }
                            } else {
                                Note(tr("Wähle oben mindestens eine Messgröße.", "Choose at least one metric above."))
                            }
                        }
                    }

                    Sections(session)
                }
            }
        }
    }

    if (editNames) {
        val fixes = session.fixes
        val last = fixes.size - 1
        NamesDialog(
            id = session.id, sport = session.sport.label,
            startPoint = if (last >= 0) fixes.lat[0] to fixes.lon[0] else null,
            endPoint = if (last >= 0) fixes.lat[last] to fixes.lon[last] else null,
            onDismiss = { editNames = false },
        )
    }

    if (showLayers) {
        MapLayersSheet(camera, MapFeature.entries, onDismiss = { showLayers = false }) {
            LayerLabel(tr("Spur einfärben nach", "Colour track by"))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = colorByName == null, onClick = { colorByName = null }, label = { Text(tr("Einfarbig", "Single colour")) })
                for (metric in available.filter { it in COLORABLE }) {
                    FilterChip(selected = metric.name == colorByName, onClick = { colorByName = metric.name }, label = { Text(metric.label) })
                }
            }
        }
    }
    viewing?.let { id ->
        PhotoViewer(photos, id, onShare = if (hasTrack) ({ photo -> background = app.photos.uri(photo).toString(); showPicture = true }) else null, onBack = { viewing = null })
    }
    if (showPicture) {
        ShareScreen(listOf(session), names.custom ?: names.route ?: session.sport.label, background = background?.let { Uri.parse(it) }, onBack = { showPicture = false })
    }
    if (showExport) {
        val label = when {
            !zoomed -> ""
            axis == Axis.DISTANCE -> "km ${km(window.from.toDouble())}–${km(window.to.toDouble())}"
            else -> "${duration(window.from.toDouble())}–${duration(window.to.toDouble())}"
        }
        ExportSheet(session, if (zoomed) rangeFrom..rangeTo else null, label, onDismiss = { showExport = false })
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(tr("Import löschen?", "Delete import?")) },
            text = { Text(tr("Die importierte FIT-Datei wird aus dieser App entfernt. Die Originaldatei bleibt, wo sie ist.", "The imported FIT file is removed from this app. The original file stays where it is.")) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    scope.launch { app.library.deleteImport(session.id); app.names.forget(session.id); onBack() }
                }) { Text(tr("Löschen", "Delete")) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(tr("Abbrechen", "Cancel")) } },
        )
    }
    notice?.let {
        AlertDialog(
            onDismissRequest = { notice = null }, confirmButton = { TextButton(onClick = { notice = null }) { Text("OK") } },
            text = { Text(it) },
        )
    }
}

@Composable
private fun MapControls(expanded: Boolean, onLayers: () -> Unit, onFit: () -> Unit, onExpand: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MapButton(AppIcons.Layers, tr("Kartenebenen", "Map layers"), onLayers)
        MapButton(AppIcons.Fit, tr("Ganze Spur zeigen", "Show whole track"), onFit)
        MapButton(if (expanded) AppIcons.Shorter else AppIcons.Taller, if (expanded) tr("Karte verkleinern", "Shrink map") else tr("Karte vergrößern", "Enlarge map"), onExpand)
    }
}

private val COLORABLE = setOf(
    Metric.ALTITUDE, Metric.HEART_RATE, Metric.SPEED, Metric.CADENCE, Metric.POWER, Metric.TEMPERATURE,
    Metric.VERTICAL_SPEED, Metric.SATELLITES, Metric.SNR,
)

@Composable
private fun MenuLabel(text: String) {
    Text(
        text, Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Skala zur Einfärbung der Spur: eine Farbe von hell (niedrig) nach dunkel (hoch). */
@Composable
private fun ColorLegend(coloring: TrackColoring, modifier: Modifier = Modifier) {
    val viz = LocalViz.current
    Surface(shape = RoundedCornerShape(10.dp), color = Color(0xE6FFFFFF), modifier = modifier) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 5.dp)) {
            Text(
                coloring.metric.label + if (coloring.metric.unit.isEmpty()) "" else " (${coloring.metric.unit})",
                fontSize = 10.sp, lineHeight = 12.sp, color = Color(0xFF191919),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(metricValue(coloring.metric, coloring.low), fontSize = 10.sp, color = Color(0xFF191919))
                Box(Modifier.padding(horizontal = 6.dp).width(72.dp).height(6.dp).clip(CircleShape).background(Brush.horizontalGradient(viz.ramp)))
                Text(metricValue(coloring.metric, coloring.high), fontSize = 10.sp, color = Color(0xFF191919))
            }
        }
    }
}

@Composable
private fun KeyFigures(session: Session) {
    val figures = buildList {
        session.stats[Stat.DISTANCE]?.takeIf { it > 0 }?.let { add(tr("Distanz", "Distance") to distance(it)) }
        session.stats[Stat.DURATION]?.let { add(tr("Dauer", "Duration") to duration(it)) }
        session.stats[Stat.ASCENT]?.takeIf { it >= 1 }?.let { add(tr("Aufstieg", "Ascent") to meters(it)) }
        session.stats[Stat.HR_AVG]?.let { add(tr("Ø Puls", "Avg HR") to number(it)) }
        if (size < 4) session.stats[Stat.ENERGY]?.let { add(tr("Energie", "Energy") to "${number(it)} kcal") }
    }.take(4)
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        for ((label, value) in figures) {
            Column {
                Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Eine Zeile über den Diagrammen: Werte am Cursor, sonst die des gezoomten Ausschnitts. */
@Composable
private fun Readout(session: Session, cursorMs: Long?, zoomed: Boolean, stats: polkusync.core.RangeStats, onClear: () -> Unit) {
    val context = LocalContext.current
    val position = cursorMs?.let { session.positionAt(it) }
    var copyMenu by remember { mutableStateOf(false) }
    val text: String
    val second: String?
    if (cursorMs != null) {
        val time = local(cursorMs, session.utcOffsetMin)
        val parts = ArrayList<String>()
        session.distanceAt(cursorMs)?.let { parts.add("km ${km(it)}") }
        parts.add(duration((cursorMs - session.startMs) / 1000.0))
        parts.add(tr("${clockSeconds(time)} Uhr", "${clockSeconds(time)}"))
        if (session.isPaused(cursorMs)) parts.add("Pause")
        text = parts.joinToString(" · ")
        second = position?.let { coordinate(it.first, it.second) }
    } else if (zoomed) {
        val parts = ArrayList<String>()
        stats.distance?.let { parts.add(distance(it)) }
        parts.add(duration(stats.activeSeconds))
        stats.climb?.let { parts.add("↑ ${meters(it.ascent)} ↓ ${meters(it.descent)}") }
        text = tr("Ausschnitt: ", "Section: ") + parts.joinToString(" · ")
        second = tr("Auf- und Abstieg des Ausschnitts sind aus der Höhenreihe berechnet.", "Ascent and descent of the section are computed from the altitude series.")
    } else {
        text = tr("Tippen oder ziehen setzt den Cursor, zwei Finger zoomen.", "Tap or drag to set the cursor, two fingers to zoom.")
        second = null
    }
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (cursorMs != null || zoomed) FontWeight.Medium else FontWeight.Normal,
                color = if (cursorMs != null || zoomed) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            second?.let {
                Box {
                    Text(
                        it + if (position != null) "  ⧉" else "",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontFamily = if (cursorMs != null) FontFamily.Monospace else null,
                        modifier = if (position != null) Modifier.clickable { copyMenu = true } else Modifier,
                    )
                    // Koordinaten des Cursors in der Schreibweise kopieren, die das Ziel erwartet.
                    if (position != null) {
                        DropdownMenu(expanded = copyMenu, onDismissRequest = { copyMenu = false }) {
                            MenuLabel(tr("Koordinaten kopieren (WGS 84)", "Copy coordinates (WGS 84)"))
                            for (format in CoordinateFormat.entries) {
                                val value = formatCoordinate(position.first, position.second, format)
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text(value, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
                                            Text(format.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    },
                                    onClick = {
                                        copyMenu = false
                                        context.getSystemService(ClipboardManager::class.java)
                                            .setPrimaryClip(ClipData.newPlainText(tr("Koordinaten", "Coordinates"), value))
                                    },
                                )
                            }
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text(tr("In anderer Karten-App öffnen", "Open in another map app")) },
                                onClick = {
                                    copyMenu = false
                                    val at = formatCoordinate(position.first, position.second, CoordinateFormat.DD).replace(" ", "")
                                    try {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:$at?q=$at")))
                                    } catch (_: android.content.ActivityNotFoundException) {
                                        // keine Karten-App installiert: dann passiert nichts
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
        if (cursorMs != null) {
            IconButton(onClick = onClear, modifier = Modifier.size(32.dp)) { Icon(AppIcons.Close, tr("Cursor entfernen", "Remove cursor"), Modifier.size(18.dp)) }
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Card(title: String, content: @Composable () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

private class Entry(val label: String, val value: String, val computed: Boolean = false)

/** Zwei Spalten Beschriftung/Wert. */
@Composable
private fun Grid(entries: List<Entry>) {
    for (pair in entries.chunked(2)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
            for (entry in pair) {
                Column(Modifier.weight(1f)) {
                    Text(entry.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text((if (entry.computed) "≈ " else "") + entry.value, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                }
            }
            if (pair.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun Sections(session: Session) {
    val start = local(session.startMs, session.utcOffsetMin)
    val end = local(session.endMs, session.utcOffsetMin)

    fun entries(vararg stats: Stat): List<Entry> = stats.mapNotNull { stat ->
        session.stats[stat]?.let { value ->
            val text = statText(stat, value, session.sport)
            Entry(text.label, text.value, stat in session.computed)
        }
    }

    Card(tr("Strecke und Zeit", "Distance and time")) {
        val list = ArrayList(entries(Stat.DISTANCE, Stat.DURATION, Stat.ELAPSED, Stat.PAUSE, Stat.SPEED_AVG, Stat.SPEED_MAX))
        if (session.sport.onFoot) {
            session.stats[Stat.SPEED_AVG]?.let { pace(it) }?.let { list.add(Entry(tr("Ø Pace", "Avg pace"), it, Stat.SPEED_AVG in session.computed)) }
        }
        list.add(Entry("Start", tr("${clock(start)} Uhr", "${clock(start)}")))
        list.add(Entry(tr("Ende", "End"), tr("${clock(end)} Uhr", "${clock(end)}")))
        Grid(list)
        Note(tr("${dayLong(start)} · Zeiten in ${utcOffset(session.utcOffsetMin)}", "${dayLong(start)} · times in ${utcOffset(session.utcOffsetMin)}"))
    }

    val climb = ArrayList(entries(Stat.ASCENT, Stat.DESCENT, Stat.ALT_MAX, Stat.ALT_MIN, Stat.ASCENT_TIME, Stat.DESCENT_TIME))
    val ascent = session.stats[Stat.ASCENT]
    val ascentTime = session.stats[Stat.ASCENT_TIME]
    if (ascent != null && ascentTime != null && ascentTime > 60) climb.add(Entry(tr("Ø Steigrate", "Avg vertical speed"), "${number(ascent / ascentTime * 3600)} m/h"))
    if (climb.isNotEmpty()) Card(tr("Höhe", "Altitude")) { Grid(climb) }

    val heart = entries(Stat.HR_AVG, Stat.HR_MAX, Stat.HR_MIN, Stat.HR_PERSONAL_MAX)
    if (heart.isNotEmpty() || session.hrZones != null) {
        Card(tr("Puls", "Heart rate")) {
            Grid(heart)
            session.hrZones?.let { zones ->
                Spacer(Modifier.height(8.dp))
                HeartZones(zones)
            }
        }
    }

    val effort = entries(Stat.ENERGY, Stat.TRAINING_EFFECT, Stat.EPOC, Stat.RECOVERY, Stat.STEPS, Stat.FEELING)
    if (effort.isNotEmpty()) Card(tr("Belastung und Erholung", "Load and recovery")) { Grid(effort) }

    val motion = entries(Stat.CADENCE_AVG, Stat.CADENCE_MAX, Stat.POWER_AVG, Stat.POWER_MAX)
    if (motion.isNotEmpty()) Card(tr("Kadenz und Leistung", "Cadence and power")) { Grid(motion) }

    val temperature = entries(Stat.TEMP_AVG, Stat.TEMP_MIN, Stat.TEMP_MAX)
    if (temperature.isNotEmpty()) Card(tr("Temperatur", "Temperature")) { Grid(temperature) }

    if (session.laps.isNotEmpty()) {
        Card(tr("Runden", "Laps")) {
            Row(Modifier.fillMaxWidth()) {
                for ((label, weight) in listOf(tr("Nr.", "No.") to 0.5f, tr("Dauer", "Duration") to 1f, tr("Distanz", "Distance") to 1f, tr("Ø Tempo", "Avg speed") to 1f, tr("Ø Puls", "Avg HR") to 0.7f)) {
                    Text(label, Modifier.weight(weight), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            for ((index, lap) in session.laps.withIndex()) {
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Text("${index + 1}", Modifier.weight(0.5f), style = MaterialTheme.typography.bodyMedium)
                    Text(lap.duration?.let { duration(it) } ?: "–", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text(lap.distance?.let { distance(it) } ?: "–", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text(lap.speedAvg?.let { speed(it) } ?: "–", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text(lap.hrAvg?.let { number(it) } ?: "–", Modifier.weight(0.7f), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }

    if (session.fixes.size > 0) {
        val quality = remember(session) { gpsQuality(session) }
        Card(tr("GPS-Aufzeichnung", "GPS recording")) {
            val list = ArrayList<Entry>()
            list.add(Entry(tr("Fixe", "Fixes"), number(quality.fixes.toDouble())))
            list.add(Entry(tr("Abschnitte", "Segments"), "${quality.segments}"))
            quality.intervalMedian?.let { list.add(Entry(tr("Abstand der Fixe (Median)", "Fix interval (median)"), "${number(it, 1)} s")) }
            quality.intervalMax?.let { list.add(Entry(tr("Größter Abstand", "Longest interval"), duration(it))) }
            quality.gapShare?.let { list.add(Entry(tr("Abstände über 2 s", "Intervals above 2 s"), "${number(it * 100, 1)} %")) }
            list.add(Entry(tr("Länge entlang der Fixe", "Length along the fixes"), distance(quality.trackLength)))
            session.stats[Stat.DISTANCE]?.takeIf { it > 0 }?.let { device ->
                val difference = (quality.trackLength - device) / device * 100
                list.add(Entry(tr("Abweichung zur Distanz", "Difference to distance"), "${if (difference >= 0) "+" else "−"}${number(abs(difference), 1)} %"))
            }
            quality.satellitesAvg?.let { list.add(Entry(tr("Satelliten (Ø / min)", "Satellites (avg / min)"), "${number(it, 1)} / ${number(quality.satellitesMin ?: 0.0)}")) }
            quality.snrAvg?.let { list.add(Entry(tr("Signal der 5 besten (Ø)", "Signal of the best 5 (avg)"), "${number(it, 1)} dB")) }
            quality.altitudeBias?.let { list.add(Entry(tr("GPS-Höhe minus Höhe", "GPS altitude minus altitude"), "${if (it >= 0) "+" else "−"}${number(abs(it), 1)} m")) }
            Grid(list)
            Note(tr("Die Länge entlang der Fixe ist die Summe der Großkreis-Abstände, ohne Glättung und ohne Höhe. „Distanz“ oben ist der Wert des Geräts.", "The length along the fixes is the sum of the great-circle distances, without smoothing and without altitude. “Distance” above is the device's value."))
        }
    }

    var showAll by rememberSaveable(session.id) { mutableStateOf(false) }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().clickable { showAll = !showAll }.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(tr("Alle Werte", "All values"), style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (session.source == Source.WATCH) tr("Rohwerte der Zusammenfassung von der Uhr", "Raw values of the watch's summary") else tr("Rohwerte aus der FIT-Datei", "Raw values from the FIT file"),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(if (showAll) AppIcons.ExpandLess else AppIcons.ExpandMore, null)
            }
            if (showAll) {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                    for ((name, value) in session.details) {
                        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                            Text(name, Modifier.weight(1.6f), fontSize = 11.sp, lineHeight = 14.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(value, Modifier.weight(1f), fontSize = 11.sp, lineHeight = 14.sp, fontFamily = FontFamily.Monospace, textAlign = TextAlign.End)
                        }
                    }
                }
            }
        }
    }

    if (session.computed.isNotEmpty()) {
        Text(
            tr("≈ aus den Messwerten berechnet, nicht vom Gerät gemeldet.", "≈ computed from the samples, not reported by the device."),
            Modifier.padding(horizontal = 32.dp, vertical = 8.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Zeit je Pulszone als Balken; die Länge ist der Anteil an der längsten Zone. */
@Composable
private fun HeartZones(zones: polkusync.core.HrZones) {
    val viz = LocalViz.current
    val longest = zones.seconds.max().coerceAtLeast(1.0)
    for (zone in 5 downTo 1) {
        val seconds = zones.seconds[zone - 1]
        val label = when {
            zones.lowerLimits.size != 4 -> "Zone $zone"
            zone == 1 -> tr("Zone 1 · unter ${number(zones.lowerLimits[0])}", "Zone 1 · below ${number(zones.lowerLimits[0])}")
            else -> tr("Zone $zone · ab ${number(zones.lowerLimits[zone - 2])}", "Zone $zone · from ${number(zones.lowerLimits[zone - 2])}")
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.width(128.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Box(Modifier.weight(1f).height(8.dp)) {
                Box(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape).background(viz.grid))
                if (seconds > 0) {
                    Box(
                        Modifier.fillMaxWidth((seconds / longest).toFloat().coerceIn(0.02f, 1f)).height(8.dp)
                            .clip(CircleShape).background(viz.color(Metric.HEART_RATE)),
                    )
                }
            }
            Text(duration(seconds), Modifier.width(72.dp), textAlign = TextAlign.End, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
