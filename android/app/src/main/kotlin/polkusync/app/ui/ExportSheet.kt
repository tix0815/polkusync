package polkusync.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import polkusync.app.ExportFile
import polkusync.app.fileStem
import polkusync.app.fitBytes
import polkusync.app.saveFile
import polkusync.app.shareFile
import polkusync.core.ExportFormat
import polkusync.core.ExportOptions
import polkusync.core.Exported
import polkusync.core.Session
import polkusync.core.exportSession
import polkusync.core.tr

/** Speichern und Teilen einer Datei, die erst auf Knopfdruck erzeugt wird. */
class ExportActions(
    val busy: Boolean,
    /** Ergebnis oder Fehler des letzten Versuchs. */
    val message: String?,
    val save: (suspend () -> ExportFile) -> Unit,
    val share: (suspend () -> ExportFile) -> Unit,
)

@Composable
fun rememberExportActions(): ExportActions {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<ExportFile?>(null) }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val file = pending
        pending = null
        if (uri != null && file != null) {
            scope.launch {
                message = runCatching { saveFile(context, uri, file.bytes) }
                    .fold({ tr("Gespeichert: ${file.name}", "Saved: ${file.name}") }, { tr("Speichern fehlgeschlagen: ${it.message}", "Saving failed: ${it.message}") })
            }
        }
    }

    fun perform(build: suspend () -> ExportFile, then: suspend (ExportFile) -> Unit) {
        if (busy) return
        scope.launch {
            busy = true
            message = null
            try {
                then(build())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.message ?: tr("Der Export ist fehlgeschlagen.", "The export failed.")
            } finally {
                busy = false
            }
        }
    }
    return ExportActions(
        busy = busy,
        message = message,
        save = { build -> perform(build) { pending = it; create.launch(it.name) } },
        share = { build -> perform(build) { shareFile(context, it) } },
    )
}

fun fileSize(bytes: Int): String = if (bytes < 1_000_000) "${number(bytes / 1000.0)} kB" else "${number(bytes / 1_000_000.0, 1)} MB"

@Composable
fun OptionLabel(text: String) {
    Text(
        text, Modifier.padding(top = 16.dp, bottom = 4.dp),
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
fun OptionNote(text: String) {
    Text(text, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Genau eine Möglichkeit aus mehreren, als Reihe von Chips. */
@Composable
fun <T> Choice(options: List<Pair<T, String>>, selected: T, enabled: (T) -> Boolean = { true }, onSelect: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((value, label) in options) {
            FilterChip(selected = value == selected, enabled = enabled(value), onClick = { onSelect(value) }, label = { Text(label) })
        }
    }
}

@Composable
fun Toggle(title: String, note: String? = null, checked: Boolean, onChange: (Boolean) -> Unit) {
    // Die ganze Zeile schaltet, nicht nur der kleine Schalter.
    Row(
        Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Switch, onValueChange = onChange).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** Was in der Datei landet, und die beiden Knöpfe. */
@Composable
fun ExportFooter(summary: String, problem: Boolean, actions: ExportActions, enabled: Boolean, onSave: () -> Unit, onShare: () -> Unit) {
    Spacer(Modifier.height(16.dp))
    Text(
        summary,
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest).padding(12.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = if (problem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
    )
    actions.message?.let {
        Text(it, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Spacer(Modifier.height(16.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(onClick = onSave, enabled = enabled && !actions.busy, modifier = Modifier.weight(1f)) {
            Icon(AppIcons.Download, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(tr("Speichern …", "Save …"))
        }
        Button(onClick = onShare, enabled = enabled && !actions.busy, modifier = Modifier.weight(1f)) {
            Icon(AppIcons.Share, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(tr("Teilen", "Share"))
        }
    }
}

val SIMPLIFY_CHOICES: List<Pair<Double, String>>
    get() = listOf(0.0 to tr("Aus", "Off"), 2.0 to "2 m", 5.0 to "5 m", 10.0 to "10 m", 25.0 to "25 m", 50.0 to "50 m")

/**
 * Export einer Aufzeichnung: Format, Bereich, Privatzone, Vereinfachung, Marker.
 * [zoom] ist der Ausschnitt, den die Diagramme gerade zeigen, falls gezoomt ist.
 */
@Composable
fun ExportSheet(session: Session, zoom: LongRange?, zoomLabel: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val actions = rememberExportActions()
    val hasTrack = session.fixes.size >= 2
    var formatName by rememberSaveable { mutableStateOf((if (hasTrack) ExportFormat.GPX else ExportFormat.FIT).name) }
    val format = ExportFormat.valueOf(formatName)
    var options by remember { mutableStateOf(ExportOptions()) }
    var useZoom by rememberSaveable { mutableStateOf(zoom != null) }
    val cropped = format.window && useZoom && zoom != null
    val effective = when {
        !format.window -> ExportOptions()
        cropped -> options.copy(fromMs = zoom.first, toMs = zoom.last)
        else -> options
    }
    val start = local(session.startMs, session.utcOffsetMin)
    val names = rememberNames(session.id)
    val stageTitle = names.title(session.sport.label)
    val title = "$stageTitle ${dayShort(start)}"

    val preview by produceState<Result<Exported>?>(null, session, format, effective, names) {
        value = null
        if (format != ExportFormat.FIT) {
            value = withContext(Dispatchers.Default) { runCatching { exportSession(session, format, title, effective, names) } }
        }
    }

    suspend fun build(): ExportFile {
        val name = fileStem(session, stageTitle) + (if (cropped) tr("_ausschnitt", "_section") else "") + "." + format.extension
        val bytes = when {
            format == ExportFormat.FIT -> fitBytes(context, session)
            else -> preview?.getOrNull()?.bytes ?: withContext(Dispatchers.Default) { exportSession(session, format, title, effective, names).bytes }
        }
        return ExportFile(name, format.mime, bytes)
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding(),
        ) {
            Text(tr("Exportieren", "Export"), style = MaterialTheme.typography.titleLarge)
            Text("$title · ${clock(start)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            OptionLabel("Format")
            Choice(
                options = ExportFormat.entries.map { it to it.label }, selected = format,
                enabled = { !it.shape || hasTrack }, onSelect = { formatName = it.name },
            )
            OptionNote(format.about)

            if (format.window && zoom != null) {
                OptionLabel(tr("Bereich", "Range"))
                Choice(listOf(false to tr("Ganze Aufzeichnung", "Whole recording"), true to tr("Ausschnitt $zoomLabel", "Section $zoomLabel")), useZoom) { useZoom = it }
            }
            if (format.window && hasTrack) {
                OptionLabel(tr("Privatzone", "Privacy zone"))
                Choice(
                    listOf(0.0 to tr("Aus", "Off"), 100.0 to "100 m", 250.0 to "250 m", 500.0 to "500 m", 1000.0 to "1 km"),
                    options.privacyMeters,
                ) { options = options.copy(privacyMeters = it) }
                OptionNote(tr("Lässt alles weg, was im gewählten Umkreis um Start und Ziel liegt. Führt die Spur unterwegs noch einmal dort vorbei, bleibt dieses Stück drin.", "Leaves out everything within the chosen radius around start and finish. If the track passes there again on the way, that part stays in."))
            }
            if (format.shape) {
                OptionLabel(tr("Vereinfachen", "Simplify"))
                Choice(SIMPLIFY_CHOICES, options.simplifyMeters) { options = options.copy(simplifyMeters = it) }
                OptionNote(tr("Lässt Punkte weg, solange die Linie höchstens so weit vom Original abweicht (Douglas-Peucker). Für Geräte mit Punktlimit.", "Drops points as long as the line deviates from the original by no more than this (Douglas-Peucker). For devices with a point limit."))

                OptionLabel(tr("Marker", "Markers"))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(options.markStartEnd, { options = options.copy(markStartEnd = !options.markStartEnd) }, { Text(tr("Start und Ziel", "Start and finish")) })
                    FilterChip(options.markSummit, { options = options.copy(markSummit = !options.markSummit) }, { Text(tr("Höchster Punkt", "Highest point")) })
                    FilterChip(options.markPauses, { options = options.copy(markPauses = !options.markPauses) }, { Text(tr("Pausen ab 1 min", "Pauses from 1 min")) })
                }
                OptionLabel(tr("Kilometermarken", "Kilometre marks"))
                Choice(listOf(0 to tr("Aus", "Off"), 1 to tr("jeden km", "every km"), 5 to tr("alle 5 km", "every 5 km"), 10 to tr("alle 10 km", "every 10 km")), options.markEveryKm) { options = options.copy(markEveryKm = it) }

                Spacer(Modifier.height(12.dp))
                Toggle(tr("Zeit je Punkt", "Time per point"), tr("Aus: Die Datei verrät nicht, wann du unterwegs warst.", "Off: the file does not reveal when you were out."), options.timestamps) { options = options.copy(timestamps = it) }
                if (format == ExportFormat.GPX) {
                    Toggle(tr("Puls, Temperatur, Kadenz", "Heart rate, temperature, cadence"), null, options.sensors) { options = options.copy(sensors = it) }
                    Toggle(tr("Als Route statt Track", "As a route instead of a track"), tr("Wegpunkte ohne Zeit, zum Nachfahren auf Navigationsgeräten. Am besten vereinfacht.", "Route points without time, for following on navigation devices. Best simplified."), options.asRoute) {
                        options = options.copy(asRoute = it)
                    }
                }
            }

            val result = preview
            val summary = when {
                format == ExportFormat.FIT ->
                    if (session.source == polkusync.core.Source.FIT) tr("Die importierte Originaldatei, unverändert.", "The imported original file, unchanged.") else tr("Die FIT-Datei, die die App aus den Daten der Uhr erzeugt.", "The FIT file the app builds from the watch's data.")
                result == null -> tr("Wird berechnet …", "Computing …")
                result.isFailure -> result.exceptionOrNull()?.message ?: tr("Der Export ist fehlgeschlagen.", "The export failed.")
                else -> {
                    val done = result.getOrThrow()
                    val parts = ArrayList<String>()
                    when {
                        format.shape -> {
                            parts.add(if (done.points == done.sourcePoints) tr("${number(done.points.toDouble())} Punkte", "${number(done.points.toDouble())} points") else tr("${number(done.points.toDouble())} von ${number(done.sourcePoints.toDouble())} Punkten", "${number(done.points.toDouble())} of ${number(done.sourcePoints.toDouble())} points"))
                            parts.add(if (done.segments == 1) tr("1 Abschnitt", "1 segment") else tr("${done.segments} Abschnitte", "${done.segments} segments"))
                            done.lengthMeters?.let { parts.add(distance(it)) }
                            if (done.markers > 0) parts.add(tr("${done.markers} Marker", "${done.markers} markers"))
                        }
                        format == ExportFormat.JSON -> parts.add(tr("alle Daten", "all data"))
                        else -> parts.add(tr("${number(done.points.toDouble())} Zeilen", "${number(done.points.toDouble())} rows"))
                    }
                    parts.add(fileSize(done.bytes.size))
                    parts.joinToString(" · ")
                }
            }
            ExportFooter(
                summary = summary, problem = result?.isFailure == true, actions = actions,
                enabled = format == ExportFormat.FIT || result?.isSuccess == true,
                onSave = { actions.save { build() } }, onShare = { actions.share { build() } },
            )
        }
    }
}
