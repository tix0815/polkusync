package polkusync.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import polkusync.app.App
import polkusync.app.ExportFile
import polkusync.app.MapFeature
import polkusync.app.slug
import polkusync.core.ExportFormat
import polkusync.core.ExportTrack
import polkusync.core.Exported
import polkusync.core.JoinedTour
import polkusync.core.Session
import polkusync.core.StageNames
import polkusync.core.Stat
import polkusync.core.Tour
import polkusync.core.TourOptions
import polkusync.core.exportTour
import polkusync.core.joinTour
import polkusync.core.stageSummary
import polkusync.core.tourName
import polkusync.core.tourOf
import polkusync.core.tr

/** Mehrere Aufzeichnungen als eine Tour: ansehen und auswerten wie ein einzelnes Workout, exportieren, als Bild teilen. */
@Composable
fun TourScreen(ids: List<String>, onBack: () -> Unit) {
    val loaded by produceState<Result<Pair<List<Session>, JoinedTour?>>?>(initialValue = null, ids) {
        value = runCatching {
            val sessions = ids.map { App.instance.library.load(it) }.sortedBy { it.startMs }
            sessions to withContext(Dispatchers.Default) { joinTour(sessions) }
        }
    }
    var pictureTitle by rememberSaveable { mutableStateOf<String?>(null) }
    var exporting by rememberSaveable { mutableStateOf(false) }

    @Composable
    fun bar(title: String, back: () -> Unit) = TopAppBar(
        title = { Text(title) },
        navigationIcon = { IconButton(onClick = back) { Icon(AppIcons.Back, tr("Zurück", "Back")) } },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
    )

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        val result = loaded
        when {
            result == null -> Column {
                bar("Tour", onBack)
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
            result.isFailure -> Column {
                bar("Tour", onBack)
                Text(
                    tr("Die Aufzeichnungen lassen sich nicht lesen: ${result.exceptionOrNull()?.message}", "The recordings cannot be read: ${result.exceptionOrNull()?.message}"),
                    Modifier.padding(24.dp), color = MaterialTheme.colorScheme.error,
                )
            }
            else -> {
                val (sessions, tour) = result.getOrThrow()
                if (tour != null) TourView(tour, sessions, onBack, onExport = { exporting = true }, onPicture = { pictureTitle = it })
                // Ohne jede GPS-Spur gibt es nichts anzusehen: dann wie bisher nur die Liste.
                if (tour == null || exporting) {
                    val back = { if (tour == null) onBack() else exporting = false }
                    BackHandler(onBack = back)
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        Column {
                            bar(tr("Tour exportieren", "Export tour"), back)
                            TourContent(sessions, onPicture = { pictureTitle = it })
                        }
                    }
                }
                pictureTitle?.let { ShareScreen(sessions, it, trip = true, onBack = { pictureTitle = null }) }
            }
        }
    }
}

@Composable
private fun TourView(tour: JoinedTour, sessions: List<Session>, onBack: () -> Unit, onExport: () -> Unit, onPicture: (String) -> Unit) {
    val analysis = rememberAnalysis(tour.session, tour)
    val names by App.instance.names.names.collectAsState()
    val days = tour.stages.last().day
    Column(Modifier.fillMaxSize()) {
        if (!analysis.fullscreen) TopAppBar(
            title = {
                Column {
                    val name = tourName(sessions, names)
                    Text(if (" · " in name) name.substringBeforeLast(" · ") else name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(
                            name.substringAfterLast(" · ", "").ifEmpty { null },
                            if (days == 1) tr("1 Tag", "1 day") else tr("$days Tage", "$days days"),
                            if (tour.stages.size == 1) tr("1 Etappe", "1 stage") else tr("${tour.stages.size} Etappen", "${tour.stages.size} stages"),
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            },
            navigationIcon = { IconButton(onClick = onBack) { Icon(AppIcons.Back, tr("Zurück", "Back")) } },
            actions = {
                IconButton(onClick = {
                    val ends = listOfNotNull(names[sessions.first().id]?.start, names[sessions.last().id]?.end).distinct()
                    onPicture(ends.joinToString(" – ").ifEmpty { tr("Unsere Reise", "Our trip") })
                }) { Icon(AppIcons.Picture, tr("Reise als Bild teilen", "Share trip as picture")) }
                IconButton(onClick = onExport) { Icon(AppIcons.Share, tr("Tour exportieren", "Export tour")) }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
        )
        TrackAnalysis(analysis) {
            Card(tr("Etappen", "Stages")) {
                for ((i, stage) in tour.stages.withIndex()) {
                    val session = stage.session
                    val own = names[session.id] ?: StageNames.NONE
                    val shown = analysis.zoomed && analysis.camera.target != null && analysis.rangeFrom >= stage.fromMs - 1000 && analysis.rangeTo <= stage.toMs + 1000
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .background(if (shown) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                            .clickable { analysis.show(if (shown) null else stage) }.padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(26.dp).clip(CircleShape).background(STAGE_COLORS[i % STAGE_COLORS.size]), contentAlignment = Alignment.Center) {
                            Text("${stage.day}", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(own.title(session.sport.label), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${dayShort(local(session.startMs, session.utcOffsetMin))} · ${stageSummary(session)}",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                Text(
                    listOfNotNull(
                        tr("Antippen zeigt nur diese Etappe, noch einmal die ganze Tour.", "Tap to show only this stage, tap again for the whole tour."),
                        if (tour.left.isEmpty()) null else tr("Ohne GPS-Spur und deshalb nicht dabei: ${tour.left.size}.", "Left out because they have no GPS track: ${tour.left.size}."),
                    ).joinToString(" "),
                    Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private val TOUR_FORMATS = listOf(ExportFormat.GPX, ExportFormat.KML, ExportFormat.KMZ, ExportFormat.GEOJSON)

@Composable
private fun TourContent(sessions: List<Session>, onPicture: (String) -> Unit) {
    val actions = rememberExportActions()
    val look by App.instance.settings.mapLook.collectAsState()
    var showLayers by remember { mutableStateOf(false) }
    val names by App.instance.names.names.collectAsState()
    var name by rememberSaveable { mutableStateOf(tourName(sessions, names)) }
    // Solange der Name nicht von Hand geändert ist, folgt er den Ortsnamen der Etappen.
    var nameEdited by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(names) { if (!nameEdited) name = tourName(sessions, names) }
    var editing by remember { mutableStateOf<Session?>(null) }
    var formatName by rememberSaveable { mutableStateOf(ExportFormat.GPX.name) }
    val format = ExportFormat.valueOf(formatName)
    var options by remember { mutableStateOf(TourOptions()) }

    // Die Tour ohne Namen; er kommt erst beim Schreiben dazu, damit Tippen nichts neu berechnet.
    val tour by produceState<Tour?>(null, sessions, options, names) {
        value = withContext(Dispatchers.Default) { tourOf(sessions, "Tour", options, names) }
    }
    val preview by produceState<Result<Exported>?>(null, tour, format, options) {
        value = null
        tour?.let { value = withContext(Dispatchers.Default) { runCatching { exportTour(it, format, options) } } }
    }

    fun named(base: Tour): Tour {
        val title = name.trim().ifEmpty { "Tour" }
        val tracks = if (options.singleTrack) base.tracks.map { ExportTrack(title, it.type, it.description, it.segments) } else base.tracks
        return Tour(title, base.stages, tracks, base.waypoints)
    }

    /** Das Datum steht auf dem Bild für sich; der selbst gewählte Name gilt, sonst die Orte. */
    fun pictureTitle(): String {
        if (nameEdited && name.isNotBlank()) return name.trim()
        val ends = listOfNotNull(names[sessions.first().id]?.start, names[sessions.last().id]?.end).distinct()
        return ends.joinToString(" – ").ifEmpty { tr("Unsere Reise", "Our trip") }
    }

    suspend fun build(): ExportFile {
        val base = tour ?: withContext(Dispatchers.Default) { tourOf(sessions, "Tour", options, names) }
        val bytes = withContext(Dispatchers.Default) { exportTour(named(base), format, options).bytes }
        return ExportFile("${slug(name)}.${format.extension}", format.mime, bytes)
    }

    // Für die Karte: jede Aufzeichnung mit GPS in der Farbe ihrer Stelle in der Tour.
    val lines = remember(sessions) {
        val days = sessions.map { local(it.startMs, it.utcOffsetMin).toLocalDate() }
        val dayOf = days.distinct().withIndex().associate { it.value to it.index + 1 }
        sessions.mapIndexedNotNull { i, session ->
            if (session.fixes.size < 2) null
            else TourLine(Projected(session), session.fixes.segmentStarts, STAGE_COLORS[i % STAGE_COLORS.size], "${dayOf.getValue(days[i])}")
        }
    }
    val camera = remember(sessions) { MapCamera() }

    Column(Modifier.fillMaxSize()) {
        if (lines.isNotEmpty()) {
            Box(Modifier.fillMaxWidth().height(260.dp)) {
                TourMap(lines, camera, look, Modifier.fillMaxSize())
                Column(Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                    MapButton(AppIcons.Layers, tr("Kartenebenen", "Map layers")) { showLayers = true }
                }
                MapAttribution(look, Modifier.align(Alignment.BottomEnd))
            }
        }
        if (showLayers) {
            MapLayersSheet(camera, listOf(MapFeature.TRACK, MapFeature.ENDS, MapFeature.SCALE), onDismiss = { showLayers = false })
        }
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp).navigationBarsPadding(),
        ) {
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(
                value = name, onValueChange = { name = it.take(80); nameEdited = true }, singleLine = true,
                label = { Text(tr("Name der Tour", "Tour name")) }, modifier = Modifier.fillMaxWidth(),
            )

            // Summen über alle Tage
            val totalDistance = sessions.sumOf { it.stats[Stat.DISTANCE] ?: 0.0 }
            val totalAscent = sessions.sumOf { it.stats[Stat.ASCENT] ?: 0.0 }
            val totalDuration = sessions.sumOf { it.stats[Stat.DURATION] ?: 0.0 }
            val dayCount = sessions.map { local(it.startMs, it.utcOffsetMin).toLocalDate() }.distinct().size
            Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 4.dp)) {
                for ((label, value) in listOf(
                    (if (dayCount == 1) tr("Tag", "Day") else tr("Tage", "Days")) to "$dayCount",
                    tr("Distanz", "Distance") to distance(totalDistance),
                    tr("Aufstieg", "Ascent") to meters(totalAscent),
                    tr("Dauer", "Duration") to durationShort(totalDuration),
                )) {
                    Column(Modifier.weight(1f)) {
                        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            if (lines.isNotEmpty()) {
                FilledTonalButton(onClick = { onPicture(pictureTitle()) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    Icon(AppIcons.Picture, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(tr("Reise als Bild teilen", "Share trip as picture"))
                }
            }

            OptionLabel(tr("Etappen", "Stages"))
            val days = sessions.map { local(it.startMs, it.utcOffsetMin).toLocalDate() }
            val dayOf = days.distinct().withIndex().associate { it.value to it.index + 1 }
            for ((i, session) in sessions.withIndex()) {
                val start = local(session.startMs, session.utcOffsetMin)
                val hasTrack = session.fixes.size >= 2
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { editing = session }.padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(26.dp).clip(CircleShape)
                            .background(if (hasTrack) STAGE_COLORS[i % STAGE_COLORS.size] else MaterialTheme.colorScheme.outlineVariant),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("${dayOf.getValue(days[i])}", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            (names[session.id] ?: StageNames.NONE).title(session.sport.label),
                            style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        val stageNames = names[session.id] ?: StageNames.NONE
                        Text(
                            listOfNotNull(
                                dayShort(start), stageNames.route?.takeIf { stageNames.custom != null },
                                if (hasTrack) stageSummary(session) else tr("ohne GPS-Spur, wird ausgelassen", "no GPS track, left out"),
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(AppIcons.Edit, tr("Name und Orte bearbeiten", "Edit name and places"), Modifier.padding(start = 8.dp).size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            OptionLabel("Format")
            Choice(TOUR_FORMATS.map { it to it.label }, format) { formatName = it.name }
            OptionNote(format.about)

            OptionLabel(tr("Aufbau", "Structure"))
            Choice(listOf(false to tr("Ein Track je Tag", "One track per day"), true to tr("Alles in einem Track", "Everything in one track")), options.singleTrack) { options = options.copy(singleTrack = it) }
            OptionNote(
                if (options.singleTrack) tr("Ein einziger Track mit einem Abschnitt je Teilstück. Für Programme und Geräte, die nur den ersten Track einer Datei lesen.", "A single track with one segment per part. For programs and devices that read only the first track of a file.")
                else tr("Jeder Tag bleibt ein eigener Track mit Namen, Datum und Kennzahlen.", "Each day remains a track of its own with name, date and figures."),
            )

            OptionLabel(tr("Marker", "Markers"))
            Toggle(tr("Start jedes Tages", "Start of each day"), tr("Mit Tag, Datum, Ort, Distanz, Aufstieg und Dauer.", "With day, date, place, distance, ascent and duration."), options.markDayStart) { options = options.copy(markDayStart = it) }
            Toggle(tr("Ziel jedes Tages", "Finish of each day"), null, options.markDayEnd) { options = options.copy(markDayEnd = it) }

            OptionLabel(tr("Vereinfachen", "Simplify"))
            Choice(SIMPLIFY_CHOICES, options.simplifyMeters) { options = options.copy(simplifyMeters = it) }

            Spacer(Modifier.height(12.dp))
            Toggle(tr("Zeit je Punkt", "Time per point"), tr("Aus: Die Datei verrät nicht, wann du unterwegs warst.", "Off: the file does not reveal when you were out."), options.timestamps) { options = options.copy(timestamps = it) }
            if (format == ExportFormat.GPX) {
                Toggle(tr("Puls, Temperatur, Kadenz", "Heart rate, temperature, cadence"), null, options.sensors) { options = options.copy(sensors = it) }
            }

            val result = preview
            val summary = when {
                result == null -> tr("Wird berechnet …", "Computing …")
                result.isFailure -> result.exceptionOrNull()?.message ?: tr("Der Export ist fehlgeschlagen.", "The export failed.")
                else -> {
                    val done = result.getOrThrow()
                    val trackCount = tour?.tracks?.size ?: 0
                    listOfNotNull(
                        if (trackCount == 1) tr("1 Track", "1 track") else tr("$trackCount Tracks", "$trackCount tracks"),
                        if (done.points == done.sourcePoints) tr("${number(done.points.toDouble())} Punkte", "${number(done.points.toDouble())} points") else tr("${number(done.points.toDouble())} von ${number(done.sourcePoints.toDouble())} Punkten", "${number(done.points.toDouble())} of ${number(done.sourcePoints.toDouble())} points"),
                        done.lengthMeters?.let { distance(it) },
                        if (done.markers > 0) tr("${done.markers} Marker", "${done.markers} markers") else null,
                        fileSize(done.bytes.size),
                    ).joinToString(" · ")
                }
            }
            ExportFooter(
                summary = summary, problem = result?.isFailure == true, actions = actions, enabled = result?.isSuccess == true,
                onSave = { actions.save { build() } }, onShare = { actions.share { build() } },
            )
        }
    }

    editing?.let { session ->
        val fixes = session.fixes
        val last = fixes.size - 1
        NamesDialog(
            id = session.id, sport = session.sport.label,
            startPoint = if (last >= 0) fixes.lat[0] to fixes.lon[0] else null,
            endPoint = if (last >= 0) fixes.lat[last] to fixes.lon[last] else null,
            onDismiss = { editing = null },
        )
    }
}
