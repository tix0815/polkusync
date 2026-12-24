package polkusync.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import polkusync.app.App
import polkusync.app.ExportFile
import polkusync.app.SyncSnapshot
import polkusync.app.shareFile
import polkusync.core.ACTIVITY_INTERVAL_MS
import polkusync.core.HealthData
import polkusync.core.HealthDay
import polkusync.core.HealthMetric
import polkusync.core.RECOVERY_INTERVAL_S
import polkusync.core.SessionSummary
import polkusync.core.SleepRecord
import polkusync.core.Stat
import polkusync.core.TrendPoint
import polkusync.core.TrendSpan
import polkusync.core.activityCsv
import polkusync.core.baseline
import polkusync.core.daysCsv
import polkusync.core.healthDays
import polkusync.core.minutesAfterNoon
import polkusync.core.rollingMean
import polkusync.core.sleepCsv
import polkusync.core.sleepRhythm
import polkusync.core.tr
import polkusync.core.trend
import polkusync.core.trendStats
import polkusync.core.weekdayMeans

private const val HALF_HOUR_MS = 1_800_000L

/** So viele Tage zeigt die Tabelle höchstens. */
private const val TABLE_ROWS = 62

/** Die Gesundheitsdaten der Uhr: ein Tag im Einzelnen, darunter der Verlauf über Wochen und Monate. */
@Composable
fun HealthScreen(
    summaries: List<SessionSummary>?,
    sync: SyncSnapshot,
    onSync: () -> Unit,
    onSettings: () -> Unit,
    onOpen: (String) -> Unit,
) {
    val app = App.instance
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val data by app.health.data.collectAsState()
    val goal by app.settings.stepGoal.collectAsState()
    val sleepGoal by app.settings.sleepGoal.collectAsState()
    val fetching by app.settings.health.collectAsState()
    val zone = remember { ZoneId.systemDefault() }
    val days = remember(data) { data?.let { healthDays(it, zone) } ?: emptyList() }
    val today = LocalDate.now(zone)
    val list = rememberLazyListState()

    var selectedText by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = selectedText?.let { LocalDate.parse(it) } ?: days.lastOrNull()?.date ?: today
    var metricName by rememberSaveable { mutableStateOf(HealthMetric.STEPS.name) }
    var spanName by rememberSaveable { mutableStateOf(TrendSpan.WEEK.name) }
    val metric = HealthMetric.valueOf(metricName)
    val span = TrendSpan.valueOf(spanName)
    var share by remember { mutableStateOf(false) }

    /** [what]: 0 Tageswerte, 1 die 10-Minuten-Blöcke, 2 die Schlafabschnitte. */
    fun shareCsv(what: Int) {
        val all = data ?: return
        scope.launch {
            val text = withContext(Dispatchers.Default) {
                when (what) {
                    0 -> daysCsv(days)
                    1 -> activityCsv(all.activity, zone)
                    else -> sleepCsv(all.sleep, zone)
                }
            }
            val name = when (what) {
                0 -> tr("polkusync-gesundheit-tage.csv", "polkusync-health-days.csv")
                1 -> tr("polkusync-gesundheit-10min.csv", "polkusync-health-10min.csv")
                else -> tr("polkusync-schlaf.csv", "polkusync-sleep.csv")
            }
            shareFile(context, ExportFile(name, "text/csv", text.toByteArray(Charsets.UTF_8)))
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(tr("Gesundheit", "Health")) },
                actions = {
                    IconButton(onClick = onSync) {
                        if (sync.running) {
                            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
                        } else {
                            Icon(AppIcons.Sync, tr("Mit der Uhr synchronisieren", "Sync with the watch"))
                        }
                    }
                    IconButton(onClick = { share = true }, enabled = data?.isEmpty == false) { Icon(AppIcons.Share, tr("Daten teilen", "Share data")) }
                    DropdownMenu(expanded = share, onDismissRequest = { share = false }) {
                        DropdownMenuItem(text = { Text(tr("Tageswerte als CSV", "Daily values as CSV")) }, onClick = { share = false; shareCsv(0) })
                        if (data?.activity?.isNotEmpty() == true) {
                            DropdownMenuItem(text = { Text(tr("10-Minuten-Blöcke als CSV", "Ten-minute blocks as CSV")) }, onClick = { share = false; shareCsv(1) })
                        }
                        if (data?.sleep?.isNotEmpty() == true) {
                            DropdownMenuItem(text = { Text(tr("Schlafabschnitte als CSV", "Sleep segments as CSV")) }, onClick = { share = false; shareCsv(2) })
                        }
                    }
                    IconButton(onClick = onSettings) { Icon(AppIcons.Settings, tr("Einstellungen", "Settings")) }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        val all = data
        when {
            all == null -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            all.isEmpty -> EmptyHealth(Modifier.padding(padding), sync, fetching, onSync, onSettings)
            else -> {
                val day = days.firstOrNull { it.date == selected } ?: HealthDay(selected, emptyList(), emptyList())
                val metrics = HealthMetric.entries.filter {
                    (it != HealthMetric.RESOURCES || all.recovery.isNotEmpty()) && (!it.sleep || all.sleep.isNotEmpty())
                }
                val shownMetric = if (metric in metrics) metric else metrics.first()
                // Die Tabelle folgt der gewählten Größe: Schlaf oder Aktivität.
                val sleepTable = shownMetric.sleep
                val tableDays = remember(days, span, today, sleepTable) {
                    val from = trend(days, HealthMetric.STEPS, span, today).first().from
                    days.filter { !it.date.isBefore(from) && (if (sleepTable) it.night != null else it.blocks.isNotEmpty() || it.recovery.isNotEmpty()) }
                        .asReversed().take(TABLE_ROWS)
                }
                // Von vielen Nächten gibt es nur den Schlaf: Die Uhr hält ihn weit länger als die Tagesaktivität.
                val activity = day.blocks.isNotEmpty() || day.recovery.isNotEmpty()
                fun pick(date: LocalDate) {
                    selectedText = date.toString()
                }
                LazyColumn(Modifier.fillMaxSize().padding(padding), state = list, contentPadding = PaddingValues(bottom = 24.dp)) {
                    item(key = "day") {
                        DaySwitcher(
                            selected = selected, today = today,
                            earlier = days.lastOrNull { it.date.isBefore(selected) }?.date,
                            later = days.firstOrNull { it.date.isAfter(selected) }?.date,
                            newest = days.last().date,
                            onPick = ::pick,
                        )
                    }
                    if (activity || day.night == null) item(key = "tiles") { DayTiles(day, days, goal, zone, today) }
                    if (all.sleep.isNotEmpty()) item(key = "sleep") { SleepCard(day, days, zone, sleepGoal) }
                    if (activity) item(key = "course") { DayCourse(day, zone, summaries ?: emptyList(), all.sleep, onOpen) }
                    item(key = "trend") {
                        TrendCard(
                            days = days, metrics = metrics, metric = shownMetric, span = span, today = today, goal = goal, sleepGoal = sleepGoal,
                            onMetric = { metricName = it.name }, onSpan = { spanName = it.name },
                            onDay = { date -> if (days.any { it.date == date }) pick(date) },
                        )
                    }
                    if (shownMetric.sleep) {
                        item(key = "schedule") { ScheduleCard(days, span, today, zone, onDay = { date -> if (days.any { it.date == date }) pick(date) }) }
                    }
                    if (shownMetric.additive && days.size >= 14) {
                        item(key = "weekdays") { WeekdayCard(days, shownMetric, today) }
                    }
                    item(key = "tableHead") { TableHead(span, sleepTable, empty = tableDays.isEmpty()) }
                    itemsIndexed(tableDays, key = { _, it -> "d${it.date}" }) { index, row ->
                        TableRow(row, sleepTable, selected = row.date == selected, last = index == tableDays.lastIndex) {
                            pick(row.date)
                            scope.launch { list.animateScrollToItem(0) }
                        }
                    }
                    item(key = "about") { About() }
                }
            }
        }
    }
}

@Composable
private fun EmptyHealth(modifier: Modifier, sync: SyncSnapshot, fetching: Boolean, onSync: () -> Unit, onSettings: () -> Unit) {
    Column(
        modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(AppIcons.Heart, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(20.dp))
        Text(tr("Noch keine Gesundheitsdaten", "No health data yet"), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            if (fetching) tr("Beim nächsten Abruf liest die App Schritte, aktive Energie und Puls der letzten 30 Tage von der Uhr, in Blöcken zu 10 Minuten, und den Schlaf, soweit die Uhr ihn noch hat. Für den Puls muss an der Uhr „Tages-HF“ eingeschaltet sein.", "On the next sync the app reads steps, active energy and heart rate of the last 30 days from the watch, in ten-minute blocks, and sleep as far back as the watch still has it. For the heart rate “Daily HR” must be switched on at the watch.")
            else tr("Das Lesen der Gesundheitsdaten ist in den Einstellungen ausgeschaltet.", "Reading health data is switched off in the settings."),
            textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
        if (!fetching) {
            OutlinedButton(onClick = onSettings) { Text(tr("Einstellungen öffnen", "Open settings")) }
        } else if (sync.running) {
            CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
            Spacer(Modifier.height(8.dp))
            Text(sync.status, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, maxLines = 2)
        } else {
            Button(onClick = onSync) {
                Icon(AppIcons.Sync, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(tr("Mit der Uhr synchronisieren", "Sync with the watch"))
            }
        }
    }
}

@Composable
private fun Card(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(20.dp),
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Column(Modifier.padding(16.dp)) { content() }
    }
}

@Composable
private fun Caption(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun DaySwitcher(selected: LocalDate, today: LocalDate, earlier: LocalDate?, later: LocalDate?, newest: LocalDate, onPick: (LocalDate) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { earlier?.let(onPick) }, enabled = earlier != null) { Icon(AppIcons.ChevronLeft, tr("Früherer Tag", "Earlier day")) }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                when (selected) {
                    today -> tr("Heute", "Today")
                    today.minusDays(1) -> tr("Gestern", "Yesterday")
                    else -> dayBrief(selected)
                },
                style = MaterialTheme.typography.titleMedium,
            )
            Caption(dayLong(selected.atStartOfDay().atOffset(java.time.ZoneOffset.UTC)))
        }
        if (selected != newest) {
            TextButton(onClick = { onPick(newest) }) { Text(tr("Neuester", "Latest")) }
        }
        IconButton(onClick = { later?.let(onPick) }, enabled = later != null) { Icon(AppIcons.ChevronRight, tr("Späterer Tag", "Later day")) }
    }
}

@Composable
private fun StatTile(label: String, value: String, unit: String, note: String?, modifier: Modifier = Modifier, extra: (@Composable () -> Unit)? = null) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(20.dp), modifier = modifier) {
        Column(Modifier.padding(14.dp)) {
            Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, maxLines = 1)
                if (unit.isNotEmpty()) {
                    Text(" $unit", Modifier.padding(bottom = 3.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (extra != null) {
                Spacer(Modifier.height(8.dp))
                extra()
            }
            if (note != null) {
                Spacer(Modifier.height(if (extra != null) 6.dp else 2.dp))
                Caption(note)
            }
        }
    }
}

/** Vorzeichen und Betrag, z. B. „+3“ oder „−2“. */
private fun signed(value: Double, digits: Int = 0): String = (if (value < 0) "−" else "+") + number(abs(value), digits)

@Composable
private fun DayTiles(day: HealthDay, days: List<HealthDay>, goal: Int, zone: ZoneId, today: LocalDate) {
    val viz = LocalViz.current
    // Vergleich: die sieben Tage davor, soweit Daten da sind
    val week = days.filter { it.date.isBefore(day.date) && !it.date.isBefore(day.date.minusDays(7)) && it.blocks.isNotEmpty() }
    val usual = remember(days, day.date) { baseline(days, HealthMetric.RESTING_HR, day.date) }
    val gap = 8.dp
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(gap)) {
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
            StatTile(
                label = HealthMetric.STEPS.label,
                value = if (day.blocks.isEmpty()) "–" else number(day.steps.toDouble()),
                unit = "",
                note = if (day.blocks.isEmpty()) null else tr("${(day.steps * 100.0 / goal).roundToInt()} % von ${number(goal.toDouble())}", "${(day.steps * 100.0 / goal).roundToInt()} % of ${number(goal.toDouble())}"),
                modifier = Modifier.weight(1f).fillMaxHeight(),
                extra = { Meter(day.steps.toFloat() / goal, viz.color(HealthMetric.STEPS)) },
            )
            StatTile(
                label = HealthMetric.ENERGY.label,
                value = if (day.blocks.isEmpty()) "–" else number(day.energyKcal),
                unit = "kcal",
                note = week.takeIf { it.isNotEmpty() }?.let { tr("Ø der 7 Tage davor: ${number(it.map { d -> d.energyKcal }.average())}", "Avg of the 7 days before: ${number(it.map { d -> d.energyKcal }.average())}") },
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
        }
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
            val resting = day.restingHr
            StatTile(
                label = HealthMetric.RESTING_HR.label,
                value = resting?.let { number(it) } ?: "–",
                unit = "bpm",
                note = when {
                    resting == null -> tr("kein Puls aufgezeichnet", "no heart rate recorded")
                    usual == null -> tr("tiefste halbe Stunde", "lowest half hour")
                    resting > usual.high + 0.5 -> tr("${signed(resting - usual.mean)} über deinem Üblichen (${number(usual.mean)})", "${signed(resting - usual.mean)} above your usual (${number(usual.mean)})")
                    resting < usual.low - 0.5 -> tr("${signed(resting - usual.mean)} unter deinem Üblichen (${number(usual.mean)})", "${signed(resting - usual.mean)} below your usual (${number(usual.mean)})")
                    else -> tr("im üblichen Bereich (${number(usual.low)}–${number(usual.high)})", "within your usual range (${number(usual.low)}–${number(usual.high)})")
                },
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            StatTile(
                label = tr("Puls", "Heart rate"),
                value = if (day.hrMin == null) "–" else "${day.hrMin}–${day.hrMax}",
                unit = "bpm",
                note = day.hrAvg?.let { tr("Ø ${number(it)} über den Tag", "avg ${number(it)} over the day") },
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
        }
        if (day.balanceLow != null) {
            StatTile(
                label = tr("Ressourcen", "Resources"),
                value = "${day.balanceLow}–${day.balanceHigh}",
                unit = "%",
                note = tr("tiefster und höchster Stand des Tages", "lowest and highest level of the day"),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        // Wie viel des Tages die Uhr überhaupt aufgezeichnet hat: Ein halber Tag ist kein schwacher Tag.
        val start = day.date.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = if (day.date == today) System.currentTimeMillis() else day.date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val possible = ((end - start) / ACTIVITY_INTERVAL_MS).toInt().coerceAtLeast(1)
        if (day.blocks.isEmpty()) {
            Caption(tr("Für diesen Tag liegen keine Blöcke der Uhr vor.", "There are no blocks from the watch for this day."), Modifier.padding(horizontal = 4.dp))
        } else if (day.blocks.size < possible * 0.95) {
            Caption(
                tr("Aufgezeichnet sind ${durationShort(day.blocks.size * 600.0)} von ${durationShort(possible * 600.0)}${if (day.date == today) " bis jetzt" else ""}.", "Recorded: ${durationShort(day.blocks.size * 600.0)} of ${durationShort(possible * 600.0)}${if (day.date == today) " so far" else ""}."),
                Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}

private fun clockOf(timeMs: Long, zone: ZoneId): String =
    String.format(java.util.Locale.ROOT, "%02d:%02d", Instant.ofEpochMilli(timeMs).atZone(zone).hour, Instant.ofEpochMilli(timeMs).atZone(zone).minute)

@Composable
private fun DayCourse(day: HealthDay, zone: ZoneId, summaries: List<SessionSummary>, sleep: List<SleepRecord>, onOpen: (String) -> Unit) {
    val viz = LocalViz.current
    val names by App.instance.names.names.collectAsState()
    var cursor by remember(day.date) { mutableStateOf<Int?>(null) }
    val start = remember(day.date) { day.date.atStartOfDay(zone).toInstant().toEpochMilli() }
    val end = remember(day.date) { day.date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() }
    val hours = (end - start) / 3_600_000f
    val bins = ((end - start) / HALF_HOUR_MS).toInt()

    class Bins(val steps: FloatArray, val energy: FloatArray, val rateSum: FloatArray, val rateCount: IntArray, val rateLow: IntArray, val rateHigh: IntArray)

    val binned = remember(day) {
        val b = Bins(FloatArray(bins) { Float.NaN }, FloatArray(bins) { Float.NaN }, FloatArray(bins), IntArray(bins), IntArray(bins) { Int.MAX_VALUE }, IntArray(bins))
        for (block in day.blocks) {
            val bin = ((block.timeMs - start) / HALF_HOUR_MS).toInt()
            if (bin !in 0 until bins) continue
            b.steps[bin] = (if (b.steps[bin].isNaN()) 0f else b.steps[bin]) + block.steps
            b.energy[bin] = (if (b.energy[bin].isNaN()) 0f else b.energy[bin]) + block.energyKcal.toFloat()
            if (block.heartRate > 0) {
                b.rateSum[bin] += block.heartRate
                b.rateCount[bin]++
                b.rateLow[bin] = minOf(b.rateLow[bin], block.heartRate)
                b.rateHigh[bin] = maxOf(b.rateHigh[bin], block.heartRate)
            }
        }
        b
    }
    val rated = remember(day) { day.blocks.filter { it.heartRate > 0 } }
    val workouts = remember(summaries, day.date) {
        summaries.filter { local(it.startMs, it.utcOffsetMin).toLocalDate() == day.date }.sortedBy { it.startMs }
    }
    // Alles, was an diesem Kalendertag geschlafen wurde: der Morgen der einen Nacht, der Abend der nächsten.
    val asleep = remember(sleep, day.date) {
        sleep.filter { it.endMs > start && it.startMs < end }
            .map { ((maxOf(it.startMs, start) - start) / 3_600_000f)..((minOf(it.endMs, end) - start) / 3_600_000f) }
    }

    val panels = ArrayList<DayPanel>()
    panels.add(
        DayPanel(
            title = HealthMetric.STEPS.label, unit = "", color = viz.color(HealthMetric.STEPS), bars = true,
            x = FloatArray(0), y = binned.steps,
            readout = { bin -> if (bin == null) tr("Summe ${number(day.steps.toDouble())}", "total ${number(day.steps.toDouble())}") else binned.steps.getOrNull(bin)?.takeIf { !it.isNaN() }?.let { number(it.toDouble()) } ?: "–" },
        )
    )
    panels.add(
        DayPanel(
            title = HealthMetric.ENERGY.label, unit = "kcal", color = viz.color(HealthMetric.ENERGY), bars = true,
            x = FloatArray(0), y = binned.energy,
            readout = { bin -> if (bin == null) tr("Summe ${number(day.energyKcal)}", "total ${number(day.energyKcal)}") else binned.energy.getOrNull(bin)?.takeIf { !it.isNaN() }?.let { number(it.toDouble(), 1) } ?: "–" },
        )
    )
    if (rated.isNotEmpty()) {
        panels.add(
            DayPanel(
                title = tr("Puls", "Heart rate"), unit = "bpm", color = viz.color(HealthMetric.HR_AVG), bars = false,
                // Annahme: Der Zeitstempel markiert den Anfang des Blocks; der Punkt sitzt in seiner Mitte.
                x = FloatArray(rated.size) { (rated[it].timeMs - start + ACTIVITY_INTERVAL_MS / 2) / 3_600_000f },
                y = FloatArray(rated.size) { rated[it].heartRate.toFloat() },
                gap = BooleanArray(rated.size) { it == 0 || rated[it].timeMs - rated[it - 1].timeMs > ACTIVITY_INTERVAL_MS },
                reference = day.restingHr?.let { Reference(it.toFloat(), tr("Ruhepuls ${number(it)}", "Resting ${number(it)}")) },
                readout = { bin ->
                    when {
                        bin == null -> "${day.hrMin}–${day.hrMax}"
                        binned.rateCount.getOrElse(bin) { 0 } == 0 -> "–"
                        binned.rateLow[bin] == binned.rateHigh[bin] -> "${binned.rateLow[bin]}"
                        else -> "Ø ${number((binned.rateSum[bin] / binned.rateCount[bin]).toDouble())} (${binned.rateLow[bin]}–${binned.rateHigh[bin]})"
                    }
                },
            )
        )
    }
    if (day.recovery.isNotEmpty()) {
        val values = day.recovery
        panels.add(
            DayPanel(
                title = tr("Ressourcen", "Resources"), unit = "%", color = viz.color(HealthMetric.RESOURCES), bars = false,
                x = FloatArray(values.size) { (values[it].timeMs - start) / 3_600_000f },
                y = FloatArray(values.size) { values[it].balance.toFloat() },
                gap = BooleanArray(values.size) { it == 0 || values[it].timeS - values[it - 1].timeS > RECOVERY_INTERVAL_S },
                fixed = 0f..100f,
                readout = { bin ->
                    if (bin == null) "${day.balanceLow}–${day.balanceHigh}"
                    else values.lastOrNull { ((it.timeMs - start) / HALF_HOUR_MS).toInt() == bin }?.let { "${it.balance}" } ?: "–"
                },
            )
        )
    }

    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tr("Tagesverlauf", "Course of the day"), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            val at = cursor
            if (at != null) {
                Text(
                    "${clockOf(start + at * HALF_HOUR_MS, zone)}–${clockOf(start + (at + 1) * HALF_HOUR_MS, zone)}",
                    style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                )
            } else {
                Caption(tr("je halbe Stunde · tippen oder ziehen", "per half hour · tap or drag"))
            }
        }
        DayChart(
            panels = panels, hours = hours,
            bands = workouts.map { w ->
                val from = (w.startMs - start) / 3_600_000f
                val length = ((w.stats[Stat.ELAPSED] ?: w.stats[Stat.DURATION] ?: 0.0) / 3600).toFloat()
                from..(from + length)
            },
            cursorBin = cursor, onCursor = { cursor = it },
            sleep = asleep, sleepColor = viz.color(HealthMetric.SLEEP),
        )
        if (asleep.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(width = 14.dp, height = 10.dp).clip(RoundedCornerShape(2.dp)).background(viz.color(HealthMetric.SLEEP).copy(alpha = 0.3f)))
                Spacer(Modifier.width(8.dp))
                Caption(tr("Farbig hinterlegt: Schlaf", "Shaded in colour: sleep"))
            }
        }
        if (workouts.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Caption(tr("Grau hinterlegt: Workouts dieses Tages", "Shaded grey: workouts of this day"))
            for (workout in workouts) {
                val time = local(workout.startMs, workout.utcOffsetMin)
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onOpen(workout.id) }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(AppIcons.sport(workout.sport.group), null, Modifier.size(18.dp), tint = viz.color(workout.sport.group))
                    Spacer(Modifier.width(10.dp))
                    Text(
                        names[workout.id]?.title(workout.sport.label) ?: workout.sport.label,
                        Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Caption("${clock(time)} · ${workout.stats[Stat.DURATION]?.let { duration(it) } ?: ""}")
                    Icon(AppIcons.ChevronRight, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** Wert einer Messgröße mit Einheit; Dauern als Stunden und Minuten. */
private fun shown(metric: HealthMetric, value: Double): String =
    if (metric.hours) durationShort(value * 3600) else number(value, metric.digits) + (if (metric.unit.isEmpty()) "" else " ${metric.unit}")

/** Minuten nach 12 Uhr mittags als Uhrzeit. */
private fun clockOfNoonMinutes(minutes: Double): String {
    val clock = ((minutes.roundToInt() % 1440) + 1440 + 720) % 1440
    return String.format(java.util.Locale.ROOT, "%02d:%02d", clock / 60, clock % 60)
}

@Composable
private fun Fact(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}

/** Die Nacht, die am gewählten Tag endete: Dauer, Verlauf vom Einschlafen bis zum Aufwachen, Kennzahlen. */
@Composable
private fun SleepCard(day: HealthDay, days: List<HealthDay>, zone: ZoneId, goalMinutes: Int) {
    val color = LocalViz.current.color(HealthMetric.SLEEP)
    val night = day.night
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tr("Schlaf", "Sleep"), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (night != null) Caption(tr("Nacht auf ${dayBrief(day.date)}", "Night to ${dayBrief(day.date)}"))
        }
        if (night == null) {
            Spacer(Modifier.height(4.dp))
            Caption(tr("Für die Nacht auf diesen Tag hat die Uhr keinen Schlaf gemeldet.", "The watch reported no sleep for the night before this day."))
        } else {
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(durationShort(night.asleepS.toDouble()), Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                val percent = (night.asleepS / (goalMinutes * 60.0) * 100).roundToInt()
                Caption(tr("$percent % von ${durationShort(goalMinutes * 60.0)}", "$percent % of ${durationShort(goalMinutes * 60.0)}"), Modifier.padding(bottom = 3.dp))
            }
            Spacer(Modifier.height(8.dp))
            val whole = (night.endMs - night.startMs).coerceAtLeast(1).toFloat()
            NightBand(night.segments.map { ((it.startMs - night.startMs) / whole)..((it.endMs - night.startMs) / whole) }, color)
            Spacer(Modifier.height(4.dp))
            Row {
                Caption(clockOf(night.startMs, zone), Modifier.weight(1f))
                Caption(clockOf(night.endMs, zone))
            }
            Spacer(Modifier.height(8.dp))
            Fact(
                tr("Tiefschlaf", "Deep sleep"),
                "${durationShort(night.deepS.toDouble())} · ${(night.deepS * 100.0 / night.asleepS.coerceAtLeast(1)).roundToInt()} %",
            )
            Fact(
                tr("Wach dazwischen", "Awake in between"),
                if (night.interruptions == 0) tr("nicht unterbrochen", "not interrupted") else "${durationShort(night.awakeS.toDouble())} · ${night.interruptions}×",
            )
            Fact(tr("Güte", "Quality"), night.quality?.let { "${number(it)} %" } ?: "–")
            Fact(
                tr("Puls", "Heart rate"),
                night.hrAvg?.let { mean -> "Ø ${number(mean)}" + (night.hrMin?.let { " · min ${number(it)}" } ?: "") + " bpm" } ?: "–",
            )
            if (night.segments.size > 1) {
                Spacer(Modifier.height(4.dp))
                Caption(tr("Abschnitte: ", "Segments: ") + night.segments.joinToString(" · ") { "${clockOf(it.startMs, zone)}–${clockOf(it.endMs, zone)}" })
            }
            val before = days.filter { it.date.isBefore(day.date) && !it.date.isBefore(day.date.minusDays(7)) }.mapNotNull { it.night }
            if (before.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                val mean = before.map { it.asleepS }.average()
                Caption(
                    if (before.size == 1) tr("Die eine Nacht in den 7 Tagen davor: ${durationShort(mean)}", "The one night in the 7 days before: ${durationShort(mean)}")
                    else tr("Ø der ${before.size} Nächte in den 7 Tagen davor: ${durationShort(mean)}", "Avg of the ${before.size} nights in the 7 days before: ${durationShort(mean)}"),
                )
            }
        }
    }
}

/** Schlafzeiten über die letzten Nächte: wann eingeschlafen, wann aufgewacht, wie regelmäßig. */
@Composable
private fun ScheduleCard(days: List<HealthDay>, span: TrendSpan, today: LocalDate, zone: ZoneId, onDay: (LocalDate) -> Unit) {
    val viz = LocalViz.current
    // Je Nacht ein Balken: bei längeren Zeiträumen bleiben es die letzten vier Wochen.
    val window = if (span == TrendSpan.WEEK) TrendSpan.WEEK else TrendSpan.MONTH
    val points = remember(days, window, today) { trend(days, HealthMetric.SLEEP, window, today) }
    val nights = remember(days, points) {
        val byDate = days.associateBy { it.date }
        points.map { byDate[it.from]?.night }
    }
    val rhythm = remember(nights) { sleepRhythm(nights.filterNotNull(), zone) }
    var index by remember(window) { mutableStateOf<Int?>(null) }
    Card {
        Text(tr("Schlafzeiten", "Sleep times"), style = MaterialTheme.typography.titleMedium)
        val at = index
        val picked = at?.let { nights.getOrNull(it) }
        Caption(
            when {
                picked != null -> "${dayBrief(picked.date)}: ${clockOf(picked.startMs, zone)}–${clockOf(picked.endMs, zone)}"
                at != null -> "${dayBrief(points[at].from)}: ${tr("kein Schlaf gemeldet", "no sleep reported")}"
                else -> tr("Vom Einschlafen bis zum Aufwachen, ${window.label}", "From falling asleep to waking up, ${window.label}")
            },
        )
        Spacer(Modifier.height(6.dp))
        SleepScheduleChart(
            nights = nights.map { night ->
                night?.let { n ->
                    NightSpan(n.segments.map { s ->
                        val from = minutesAfterNoon(s.startMs, zone).toFloat()
                        from..(from + (s.endMs - s.startMs) / 60_000f)
                    })
                }
            },
            labels = trendLabels(points, window),
            color = viz.color(HealthMetric.SLEEP),
            selected = index,
            onSelect = { chosen ->
                index = chosen
                if (chosen != null) onDay(points[chosen].from)
            },
            usual = rhythm?.let {
                Reference(it.bedtime.toFloat(), "Ø ${clockOfNoonMinutes(it.bedtime)}") to Reference(it.wake.toFloat(), "Ø ${clockOfNoonMinutes(it.wake)}")
            },
        )
        Spacer(Modifier.height(6.dp))
        if (rhythm != null) {
            Caption(
                tr(
                    "Im Mittel von ${clockOfNoonMinutes(rhythm.bedtime)} bis ${clockOfNoonMinutes(rhythm.wake)} · Streuung ±${number(rhythm.bedtimeDeviation)} min beim Einschlafen, ±${number(rhythm.wakeDeviation)} min beim Aufwachen (${rhythm.nights} Nächte)",
                    "On average from ${clockOfNoonMinutes(rhythm.bedtime)} to ${clockOfNoonMinutes(rhythm.wake)} · deviation ±${number(rhythm.bedtimeDeviation)} min falling asleep, ±${number(rhythm.wakeDeviation)} min waking up (${rhythm.nights} nights)",
                ),
            )
            Caption(tr("Eine Lücke im Balken ist Zeit wach. Je kleiner die Streuung, desto regelmäßiger die Schlafzeiten.", "A gap in a bar is time awake. The smaller the deviation, the more regular the sleep times."))
        } else {
            Caption(tr("Für Mittel und Streuung braucht es mindestens drei Nächte im Zeitraum.", "Mean and deviation need at least three nights in the period."))
        }
    }
}

/** Was unter einem Balken steht. */
private fun trendLabels(points: List<TrendPoint>, span: TrendSpan): List<String?> = when (span) {
    TrendSpan.WEEK -> points.map { weekdayShort(it.from) }
    TrendSpan.MONTH -> points.mapIndexed { index, point -> if ((points.size - 1 - index) % 7 == 0) dayMonth(point.from) else null }
    // die Woche, in der ein Monat beginnt, trägt seinen Namen
    TrendSpan.HALF_YEAR -> points.map { point -> if (point.from.dayOfMonth <= 7) monthShort(point.from.withDayOfMonth(1)) else null }
    TrendSpan.YEAR -> points.map { monthShort(it.from) }
}

private fun periodText(point: TrendPoint, span: TrendSpan): String = when (span.unit) {
    ChronoUnit.DAYS -> dayBrief(point.from)
    ChronoUnit.WEEKS -> "${dayMonth(point.from)} – ${dayMonth(point.to)}"
    else -> monthName(point.from)
}

@Composable
private fun <T> Chips(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (option in options) {
            FilterChip(selected = option == selected, onClick = { onSelect(option) }, label = { Text(label(option)) })
        }
    }
}

@Composable
private fun TrendCard(
    days: List<HealthDay>,
    metrics: List<HealthMetric>,
    metric: HealthMetric,
    span: TrendSpan,
    today: LocalDate,
    goal: Int,
    sleepGoal: Int,
    onMetric: (HealthMetric) -> Unit,
    onSpan: (TrendSpan) -> Unit,
    onDay: (LocalDate) -> Unit,
) {
    val viz = LocalViz.current
    var index by remember(metric, span) { mutableStateOf<Int?>(null) }
    val points = remember(days, metric, span, today) { trend(days, metric, span, today) }
    val stats = remember(days, metric, span, today) { trendStats(days, metric, span, today) }
    // Der übliche Bereich eines Messwerts aus den vier Wochen vor dem gezeigten Zeitraum
    val usual = remember(days, metric, span, today) { if (metric.additive) null else baseline(days, metric, points.first().from) }
    // Geglättet wird nur, wo ein Balken ein Tag ist und genug Tage zu sehen sind
    val smooth = remember(days, metric, span, today) {
        if (metric.additive || span != TrendSpan.MONTH) null else {
            val lead = 6
            val from = points.first().from.minusDays(lead.toLong())
            val byDate = days.associateBy { it.date }
            val values = List(points.size + lead) { byDate[from.plusDays(it.toLong())]?.value(metric) }
            rollingMean(values, window = 7, atLeast = 4).drop(lead)
        }
    }
    val unit = if (metric.unit.isEmpty()) "" else " ${metric.unit}"

    Card {
        Text(tr("Verlauf", "Trend"), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Chips(metrics, metric, { it.label }, onMetric)
        Chips(TrendSpan.entries, span, { it.label }, onSpan)
        Spacer(Modifier.height(10.dp))

        val picked = index?.let { points.getOrNull(it) }
        Row(verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f)) {
                Caption(
                    when {
                        picked != null && span.daily -> periodText(picked, span)
                        picked != null && metric.sleep -> tr("${periodText(picked, span)} · Ø je Nacht", "${periodText(picked, span)} · avg per night")
                        picked != null -> tr("${periodText(picked, span)} · Ø je Tag", "${periodText(picked, span)} · avg per day")
                        metric.sleep -> tr("Ø je Nacht, ${span.label}", "Avg per night, ${span.label}")
                        else -> tr("Ø je Tag, ${span.label}", "Avg per day, ${span.label}")
                    },
                )
                val value = if (picked != null) picked.value else stats?.mean
                Text(
                    value?.let { shown(metric, it) } ?: "–",
                    style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold,
                )
            }
            val before = stats?.previousMean
            if (picked == null && stats != null && before != null && before > 0) {
                val text = if (metric.additive) {
                    val percent = (stats.mean - before) / before * 100
                    "${if (percent < 0) "▼" else "▲"} ${number(abs(percent))} %"
                } else {
                    val delta = stats.mean - before
                    "${if (delta < 0) "▼" else "▲"} ${number(abs(delta), 1)}$unit"
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(text, style = MaterialTheme.typography.titleSmall)
                    Caption(
                        when (span) {
                            TrendSpan.WEEK -> tr("gegenüber den 7 Tagen davor", "vs the 7 days before")
                            TrendSpan.MONTH -> tr("gegenüber den 4 Wochen davor", "vs the 4 weeks before")
                            TrendSpan.HALF_YEAR -> tr("gegenüber den 6 Monaten davor", "vs the 6 months before")
                            TrendSpan.YEAR -> tr("gegenüber dem Jahr davor", "vs the year before")
                        },
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))

        val reference = when {
            metric == HealthMetric.STEPS && span.daily -> Reference(goal.toFloat(), tr("Ziel ${number(goal.toDouble())}", "Goal ${number(goal.toDouble())}"))
            metric == HealthMetric.SLEEP && span.daily -> Reference(sleepGoal / 60f, tr("Ziel ${durationShort(sleepGoal * 60.0)}", "Goal ${durationShort(sleepGoal * 60.0)}"))
            metric.additive && stats != null -> Reference(stats.mean.toFloat(), "Ø ${if (metric.hours) durationShort(stats.mean * 3600) else number(stats.mean)}")
            else -> null
        }
        TrendChart(
            values = points.map { it.value },
            labels = trendLabels(points, span),
            color = viz.color(metric),
            bars = metric.additive,
            selected = index,
            onSelect = { picked ->
                index = picked
                if (picked != null && span.daily) onDay(points[picked].from)
            },
            reference = reference,
            band = usual?.let { it.low.toFloat()..it.high.toFloat() },
            smooth = smooth,
        )

        if (stats != null) {
            Spacer(Modifier.height(6.dp))
            val total = (ChronoUnit.DAYS.between(points.first().from, today) + 1).toInt()
            val low = if (metric.hours) durationShort(stats.low * 3600) else number(stats.low, metric.digits)
            val high = shown(metric, stats.high)
            Caption(
                tr(
                    "${if (metric.sleep) "Nächte" else "Tageswerte"} von $low bis $high · ${stats.daysWithData} von $total Tagen mit Daten",
                    "${if (metric.sleep) "Nights" else "Daily values"} from $low to $high · ${stats.daysWithData} of $total days with data",
                ),
            )
            if (usual != null) {
                Caption(
                    tr(
                        "Grau hinterlegt: dein üblicher Bereich, ${number(usual.low)}–${number(usual.high)}$unit (Mittel ± Streuung der 4 Wochen davor, ${usual.days} Tage)",
                        "Shaded grey: your usual range, ${number(usual.low)}–${number(usual.high)}$unit (mean ± deviation of the 4 weeks before, ${usual.days} days)",
                    ),
                )
            }
            if (smooth != null) Caption(tr("Dünne Linie: Tageswerte · kräftige Linie: Mittel der letzten 7 Tage", "Thin line: daily values · strong line: mean of the last 7 days"))
            if (!span.daily) {
                Caption(
                    if (metric.additive) tr("Ein Balken ist der Durchschnitt je Tag in der Woche bzw. im Monat.", "A bar is the average per day in that week or month.")
                    else tr("Ein Punkt ist der Durchschnitt je Tag in der Woche bzw. im Monat.", "A point is the average per day in that week or month."),
                )
            }
        } else {
            Caption(tr("In diesem Zeitraum liegen keine Werte vor.", "There are no values in this period."))
        }
    }
}

@Composable
private fun WeekdayCard(days: List<HealthDay>, metric: HealthMetric, today: LocalDate) {
    val viz = LocalViz.current
    val from = today.minusWeeks(12).plusDays(1)
    val means = remember(days, metric, today) { weekdayMeans(days, metric, from, today) }
    val monday = today.with(java.time.DayOfWeek.MONDAY)
    Card {
        Text(tr("Wochentage", "Weekdays"), style = MaterialTheme.typography.titleMedium)
        Caption(tr("${metric.label}: Durchschnitt je Wochentag, letzte 12 Wochen", "${metric.label}: average per weekday, last 12 weeks"))
        Spacer(Modifier.height(6.dp))
        TrendChart(
            values = means,
            labels = List(7) { weekdayShort(monday.plusDays(it.toLong())) },
            color = viz.color(metric), bars = true, selected = null, onSelect = {}, capLabels = true,
            capFormat = if (metric.hours) { value -> number(value, 1) } else { value -> number(value) },
        )
    }
}

private val COLUMNS = listOf(1.6f, 1.2f, 1f, 1f, 1.3f)

@Composable
private fun TableCells(cells: List<String>, header: Boolean) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = if (header) 6.dp else 14.dp)) {
        for ((i, cell) in cells.withIndex()) {
            Text(
                cell, Modifier.weight(COLUMNS[i]),
                textAlign = if (i == 0) TextAlign.Start else TextAlign.End,
                style = if (header) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodyMedium,
                color = if (header) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Dauer als Stunden:Minuten, für die schmale Tabellenspalte. */
private fun hoursMinutes(seconds: Int): String = String.format(java.util.Locale.ROOT, "%d:%02d", seconds / 3600, seconds % 3600 / 60)

@Composable
private fun TableHead(span: TrendSpan, sleep: Boolean, empty: Boolean) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = if (empty) RoundedCornerShape(20.dp) else RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 6.dp, bottom = if (empty) 6.dp else 0.dp),
    ) {
        Column(Modifier.padding(top = 16.dp, bottom = if (empty) 16.dp else 0.dp)) {
            Text(if (sleep) tr("Nächte", "Nights") else tr("Tage", "Days"), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleMedium)
            if (empty) {
                Caption(tr("In diesem Zeitraum liegen keine Werte vor.", "There are no values in this period."), Modifier.padding(horizontal = 16.dp))
            } else {
                Caption(tr("Dieselben Werte als Tabelle, ${span.label}, neueste zuerst. Tippen öffnet den Tag.", "The same values as a table, ${span.label}, newest first. Tap to open the day."), Modifier.padding(horizontal = 16.dp))
                Spacer(Modifier.height(6.dp))
                TableCells(
                    if (sleep) listOf(tr("Nacht auf", "Night to"), tr("Schlaf", "Sleep"), tr("Tief", "Deep"), tr("Güte", "Quality"), tr("Puls", "HR"))
                    else listOf(tr("Tag", "Day"), tr("Schritte", "Steps"), "kcal", tr("Ruhe", "Rest"), tr("Puls", "HR")),
                    header = true,
                )
            }
        }
    }
}

@Composable
private fun TableRow(day: HealthDay, sleep: Boolean, selected: Boolean, last: Boolean, onClick: () -> Unit) {
    // Kein anklickbares Surface: Das hielte um jede Zeile Abstand, und die Tabelle zerfiele in Streifen.
    val shape = if (last) RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp) else RoundedCornerShape(0.dp)
    Box(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = if (last) 6.dp else 0.dp).clip(shape)
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow)
            .clickable(onClick = onClick),
    ) {
        val night = day.night
        TableCells(
            if (sleep) listOf(
                dayBrief(day.date),
                night?.let { hoursMinutes(it.asleepS) } ?: "–",
                night?.let { hoursMinutes(it.deepS) } ?: "–",
                night?.quality?.let { "${number(it)} %" } ?: "–",
                night?.hrAvg?.let { number(it) } ?: "–",
            ) else listOf(
                dayBrief(day.date),
                if (day.blocks.isEmpty()) "–" else number(day.steps.toDouble()),
                if (day.blocks.isEmpty()) "–" else number(day.energyKcal),
                day.restingHr?.let { number(it) } ?: "–",
                if (day.hrMin == null) "–" else "${day.hrMin}–${day.hrMax}",
            ),
            header = false,
        )
    }
}

@Composable
private fun About() {
    Card {
        Text(tr("Zu den Zahlen", "About the figures"), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Caption(tr("Schritte, aktive Energie und Puls stammen aus den 10-Minuten-Blöcken der Uhr und sind unverändert übernommen. Ein Tag reicht von 0 bis 24 Uhr in der Zeitzone dieses Handys.", "Steps, active energy and heart rate come from the watch's ten-minute blocks and are taken over unchanged. A day runs from midnight to midnight in this phone's time zone."))
        Spacer(Modifier.height(6.dp))
        Caption(tr("Die Zeit jedes Blocks stammt von der Uhr. Geht die Uhr falsch, etwa nach leerem Akku, liegen die Werte dieser Zeit an der falschen Stelle, und die App kann das im Nachhinein nicht erkennen. Damit es nicht dazu kommt, stellt sie die Uhr bei jedem Abruf (abschaltbar in den Einstellungen).", "The time of every block comes from the watch. If the watch's clock is wrong, for example after an empty battery, the values of that time sit in the wrong place, and the app cannot detect this afterwards. To keep it from happening, the app sets the watch on every sync (can be switched off in the settings)."))
        Spacer(Modifier.height(6.dp))
        Caption(tr("Der Ruhepuls ist eine Rechnung dieser App: der niedrigste Mittelwert aus drei aufeinanderfolgenden Blöcken (30 Minuten) eines Tages. Der übliche Bereich ist das Mittel der 28 Tage davor, plus und minus deren Streuung. Ein Ruhepuls, der mehrere Tage über dem Üblichen liegt, kann auf fehlende Erholung oder einen Infekt hinweisen; eine Diagnose ist das nicht.", "The resting heart rate is this app's own calculation: the lowest mean of three consecutive blocks (30 minutes) of a day. The usual range is the mean of the 28 days before, plus and minus their deviation. A resting heart rate that stays above the usual for several days can point to missing recovery or an infection; it is not a diagnosis."))
        Spacer(Modifier.height(6.dp))
        Caption(tr("Den Schlaf meldet die Uhr in Abschnitten: War man nachts wach, beginnt danach ein neuer. Die App fasst alle Abschnitte, die zwischen 12 Uhr mittags und 12 Uhr des Folgetags beginnen, zu einer Nacht zusammen und zählt sie zu dem Tag, an dem sie endet. Dauer, Tiefschlaf, Güte und Puls je Abschnitt kommen von der Uhr. Die Summen, die Zeit wach (die Lücken zwischen den Abschnitten) und die nach Dauer gewichteten Mittel von Güte und Puls rechnet die App. Schlafphasen wie Leicht- und REM-Schlaf zeichnet diese Uhr nicht auf. Mit der Anzeige der Uhr sind die Schlafzahlen noch nicht verglichen.", "The watch reports sleep in segments: after being awake at night a new one begins. The app combines all segments that begin between noon and noon of the following day into one night and counts it towards the day on which it ends. Duration, deep sleep, quality and heart rate per segment come from the watch. The totals, the time awake (the gaps between segments) and the duration-weighted means of quality and heart rate are calculated by the app. This watch does not record sleep stages such as light and REM sleep. The sleep figures have not yet been compared with what the watch itself shows."))
    }
}
