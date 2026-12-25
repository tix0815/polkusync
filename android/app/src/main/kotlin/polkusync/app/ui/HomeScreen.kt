package polkusync.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.YearMonth
import polkusync.app.App
import polkusync.app.Photo
import polkusync.app.toReview
import polkusync.app.unassigned
import polkusync.app.SyncSnapshot
import polkusync.core.SessionSummary
import polkusync.core.Source
import polkusync.core.SportGroup
import polkusync.core.Stat
import polkusync.core.Lang
import polkusync.core.Texts
import polkusync.core.tr

private fun SessionSummary.localDate(): LocalDate = local(startMs, utcOffsetMin).toLocalDate()

@Composable
fun HomeScreen(
    summaries: List<SessionSummary>?,
    sync: SyncSnapshot,
    onOpen: (String) -> Unit,
    onSync: () -> Unit,
    onShowSync: () -> Unit,
    onSettings: () -> Unit,
    onImport: () -> Unit,
    onTour: (List<String>) -> Unit,
    onPhotos: () -> Unit,
    onBackup: () -> Unit,
) {
    var calendar by rememberSaveable { mutableStateOf(false) }
    val names by App.instance.names.names.collectAsState()
    val photos by App.instance.photos.photos.collectAsState()
    val photosOf = remember(photos, summaries) { summaries.orEmpty().associate { s -> s.id to photos.filter { it.belongsTo(s.startMs) } } }
    val loose = remember(photos, summaries) { unassigned(photos, summaries.orEmpty()) }
    val backups = App.instance.backups.map { it to it.status.collectAsState().value }
    val waiting = remember(photos, summaries) { toReview(photos, summaries.orEmpty()) }
    // Mehrfachauswahl: mehrere Tage als eine Tour exportieren.
    var selecting by rememberSaveable { mutableStateOf(false) }
    var selectedIds by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var more by remember { mutableStateOf(false) }
    fun toggle(id: String) {
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
    }
    fun endSelection() {
        selecting = false
        selectedIds = emptyList()
    }
    BackHandler(enabled = selecting) { endSelection() }
    val row: @Composable (SessionSummary) -> Unit = { summary ->
        WorkoutRow(
            summary = summary,
            title = names[summary.id]?.title(summary.sport.label) ?: summary.sport.label,
            route = names[summary.id]?.let { n -> n.route?.takeIf { n.custom != null } },
            photos = photosOf[summary.id].orEmpty(),
            selected = if (selecting) summary.id in selectedIds else null,
            onClick = { if (selecting) toggle(summary.id) else onOpen(summary.id) },
            onLongClick = {
                if (selecting) toggle(summary.id) else {
                    selecting = true
                    selectedIds = listOf(summary.id)
                }
            },
        )
    }
    var groupNames by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var year by rememberSaveable { mutableStateOf<Int?>(null) }
    var monthText by rememberSaveable { mutableStateOf<String?>(null) }
    var dayText by rememberSaveable { mutableStateOf<String?>(null) }
    val groups = groupNames.map { SportGroup.valueOf(it) }.toSet()

    val all = summaries ?: emptyList()
    val bySport = remember(all, groups) { all.filter { groups.isEmpty() || it.sport.group in groups } }
    val filtered = remember(bySport, year) { bySport.filter { year == null || it.localDate().year == year } }

    Scaffold(
        topBar = {
            if (selecting) {
                TopAppBar(
                    title = { Text(if (selectedIds.isEmpty()) tr("Auswählen", "Select") else tr("${selectedIds.size} ausgewählt", "${selectedIds.size} selected")) },
                    navigationIcon = { IconButton(onClick = { endSelection() }) { Icon(AppIcons.Close, tr("Auswahl beenden", "End selection")) } },
                    actions = {
                        TextButton(onClick = { onTour(selectedIds) }, enabled = selectedIds.isNotEmpty()) {
                            Text(tr("Als Tour ansehen", "View as tour"))
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                )
            } else TopAppBar(
                title = { Text("Workouts") },
                actions = {
                    IconButton(onClick = { calendar = !calendar }) {
                        Icon(if (calendar) AppIcons.List else AppIcons.Calendar, if (calendar) tr("Als Liste zeigen", "Show as list") else tr("Als Kalender zeigen", "Show as calendar"))
                    }
                    IconButton(onClick = onSync) {
                        if (sync.running) {
                            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
                        } else {
                            Icon(AppIcons.Sync, tr("Mit der Uhr synchronisieren", "Sync with the watch"))
                        }
                    }
                    IconButton(onClick = onSettings) { Icon(AppIcons.Settings, tr("Einstellungen", "Settings")) }
                    IconButton(onClick = { more = true }) { Icon(AppIcons.More, tr("Mehr", "More")) }
                    DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                        DropdownMenuItem(
                            text = { Text(tr("Mehrere auswählen (Tour)", "Select several (tour)")) }, enabled = all.isNotEmpty(),
                            onClick = { more = false; selecting = true },
                        )
                        DropdownMenuItem(text = { Text(tr("Dateien importieren (FIT, ZIP)", "Import files (FIT, ZIP)")) }, onClick = { more = false; onImport() })
                        if (loose.isNotEmpty() || waiting > 0) {
                            DropdownMenuItem(text = { Text(tr("Fotos durchsehen", "Review photos")) }, onClick = { more = false; onPhotos() })
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        when {
            summaries == null -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            all.isEmpty() -> EmptyState(Modifier.padding(padding), sync, onSync, onShowSync, onImport, onBackup)
            else -> LazyColumn(
                Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                if (sync.running || sync.error != null) {
                    item(key = "sync") { SyncBanner(sync, onShowSync) }
                }
                if (selecting) {
                    item(key = "selecting") { Hint(tr("Tippe alle Tage an, die zusammen eine Tour ergeben. Die Reihenfolge ergibt sich aus dem Datum.", "Tap every day that belongs to the tour. The order follows the date.")) }
                }
                item(key = "filters") {
                    Filters(
                        all = all, groups = groups, year = if (calendar) null else year, showYears = !calendar,
                        onGroups = { next -> groupNames = next.map { it.name } },
                        onYear = { year = it },
                    )
                }
                if (!selecting) {
                    for ((store, backupStatus) in backups) {
                    val overdue = store.overdueDays()
                    if (backupStatus.needsUser || overdue != null) {
                        item(key = "backup-${store.kind}") {
                            Surface(
                                onClick = onBackup, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.errorContainer,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                            ) {
                                Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        if (backupStatus.needsUser) tr("Backup braucht dich: ${backupStatus.error}", "Backup needs you: ${backupStatus.error}")
                                        else tr("Seit $overdue Tagen kein Backup", "No backup for $overdue days"),
                                        Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                                    )
                                    Icon(AppIcons.ChevronRight, null)
                                }
                            }
                        }
                    }
                    }
                }
                if (waiting > 0 && !selecting) {
                    item(key = "photos") {
                        Surface(
                            onClick = onPhotos, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                        ) {
                            Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(AppIcons.Picture, null, Modifier.size(20.dp))
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    if (waiting == 1) tr("1 Foto durchsehen", "Review 1 photo")
                                    else tr("$waiting Fotos durchsehen", "Review $waiting photos"),
                                    Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                                )
                                Icon(AppIcons.ChevronRight, null)
                            }
                        }
                    }
                }
                if (calendar) {
                    val month = monthText?.let { YearMonth.parse(it) }
                        ?: bySport.firstOrNull()?.let { YearMonth.from(it.localDate()) } ?: YearMonth.now()
                    val day = dayText?.let { LocalDate.parse(it) }?.takeIf { YearMonth.from(it) == month }
                    val inMonth = bySport.filter { YearMonth.from(it.localDate()) == month }
                    val shown = if (day == null) inMonth else inMonth.filter { it.localDate() == day }
                    item(key = "calendar") {
                        MonthCalendar(
                            month = month, selected = day, sessions = inMonth,
                            onMonth = { monthText = it.toString(); dayText = null },
                            onDay = { dayText = if (it == day) null else it.toString() },
                            newest = bySport.firstOrNull()?.let { YearMonth.from(it.localDate()) },
                        )
                    }
                    item(key = "totals") {
                        Totals(if (day == null) monthName(month.atDay(1)) else dayLong(day.atStartOfDay().atOffset(java.time.ZoneOffset.UTC)), shown)
                    }
                    items(shown, key = { it.id }) { row(it) }
                } else {
                    item(key = "totals") {
                        val title = when {
                            year != null -> "$year"
                            else -> tr("Alle Workouts", "All workouts")
                        }
                        Totals(title, filtered)
                    }
                    val months = filtered.groupBy { YearMonth.from(it.localDate()) }
                    for ((month, sessions) in months) {
                        stickyHeader(key = "m$month") { MonthHeader(month, sessions) }
                        items(sessions, key = { it.id }) { row(it) }
                    }
                    if (filtered.isEmpty()) {
                        item { Hint(tr("Kein Workout passt zu diesem Filter.", "No workout matches this filter.")) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text, Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun EmptyState(modifier: Modifier, sync: SyncSnapshot, onSync: () -> Unit, onShowSync: () -> Unit, onImport: () -> Unit, onBackup: () -> Unit) {
    Column(
        modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(AppIcons.Watch, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(20.dp))
        Text(tr("Noch keine Workouts", "No workouts yet"), style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(8.dp))
        Text(
            tr("Hol deine Workouts direkt von der Uhr. Sie muss in der Nähe liegen und darf mit keinem anderen Gerät gekoppelt sein – auch nicht mit der Suunto-App.", "Fetch your workouts straight from the watch. It must be nearby and must not be paired with any other device – not with the Suunto app either."),
            textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
        if (sync.running) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onShowSync) { Text(sync.status, maxLines = 2, textAlign = TextAlign.Center) }
        } else {
            Button(onClick = onSync) {
                Icon(AppIcons.Sync, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(tr("Mit der Uhr synchronisieren", "Sync with the watch"))
            }
            sync.error?.let {
                Spacer(Modifier.height(8.dp))
                Text(tr("Letzter Versuch: $it", "Last attempt: $it"), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
            }
        }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = onImport) {
            Icon(AppIcons.Download, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(tr("Dateien importieren (FIT, ZIP)", "Import files (FIT, ZIP)"))
        }
        TextButton(onClick = onBackup) { Text(tr("Aus Backup wiederherstellen", "Restore from backup")) }
    }
}

@Composable
private fun SyncBanner(sync: SyncSnapshot, onShowSync: () -> Unit) {
    Surface(
        onClick = onShowSync,
        color = if (sync.running) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.errorContainer,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(if (sync.running) tr("Abruf von der Uhr", "Sync from the watch") else tr("Abruf nicht fertig geworden", "Sync not finished"), style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(4.dp))
            Text(if (sync.running) sync.status else sync.error ?: "", style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (sync.running) {
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun Filters(
    all: List<SessionSummary>,
    groups: Set<SportGroup>,
    year: Int?,
    showYears: Boolean,
    onGroups: (Set<SportGroup>) -> Unit,
    onYear: (Int?) -> Unit,
) {
    val viz = LocalViz.current
    val present = remember(all) { SportGroup.entries.filter { group -> all.any { it.sport.group == group } } }
    val years = remember(all) { all.map { it.localDate().year }.distinct().sortedDescending() }
    Column {
        if (present.size > 1) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (group in present) {
                    val on = group in groups
                    FilterChip(
                        selected = on,
                        onClick = { onGroups(if (on) groups - group else groups + group) },
                        label = { Text(group.label) },
                        leadingIcon = {
                            Icon(
                                AppIcons.sport(group), null, Modifier.size(FilterChipDefaults.IconSize),
                                tint = if (on) MaterialTheme.colorScheme.onSecondaryContainer else viz.color(group),
                            )
                        },
                    )
                }
            }
        }
        if (showYears && years.size > 1) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(selected = year == null, onClick = { onYear(null) }, label = { Text(tr("Alle Jahre", "All years")) })
                for (y in years) FilterChip(selected = year == y, onClick = { onYear(if (year == y) null else y) }, label = { Text("$y") })
            }
        }
    }
}

/** Summen über die gezeigten Workouts. */
@Composable
private fun Totals(title: String, sessions: List<SessionSummary>) {
    val distance = sessions.sumOf { it.stats[Stat.DISTANCE] ?: 0.0 }
    val time = sessions.sumOf { it.stats[Stat.DURATION] ?: 0.0 }
    val ascent = sessions.sumOf { it.stats[Stat.ASCENT] ?: 0.0 }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) {
            Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Tile(if (sessions.size == 1) "Workout" else "Workouts", "${sessions.size}")
                // Über Jahre werden die Summen breit: dann ohne Nachkommastellen und ohne Minuten.
                Tile("km", if (distance >= 1_000_000) number(distance / 1000) else km(distance))
                Tile(tr("Dauer", "Duration"), if (time >= 100 * 3600) "${number(time / 3600)} h" else durationShort(time))
                Tile(tr("Aufstieg", "Ascent"), meters(ascent))
            }
        }
    }
}

@Composable
private fun Tile(label: String, value: String) {
    Column {
        Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

@Composable
private fun MonthHeader(month: YearMonth, sessions: List<SessionSummary>) {
    val distance = sessions.sumOf { it.stats[Stat.DISTANCE] ?: 0.0 }
    val ascent = sessions.sumOf { it.stats[Stat.ASCENT] ?: 0.0 }
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Text(monthName(month.atDay(1)), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        Text(
            "${sessions.size} · ${km(distance)} km · ↑ ${meters(ascent)}",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun WorkoutRow(
    summary: SessionSummary,
    title: String,
    /** Orte von Start und Ziel, wenn sie nicht schon im Titel stehen. */
    route: String?,
    photos: List<Photo>,
    /** null: es wird gerade nichts ausgewählt. */
    selected: Boolean?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val viz = LocalViz.current
    val color = viz.color(summary.sport.group)
    val start = local(summary.startMs, summary.utcOffsetMin)
    val shape = RoundedCornerShape(20.dp)
    Surface(
        color = if (selected == true) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        shape = shape,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(shape)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(64.dp).clip(RoundedCornerShape(14.dp)).background(color.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                val cover = photos.firstOrNull()
                if (cover != null) PhotoCover(cover, Modifier.fillMaxSize())
                if (cover != null) {
                    // Auf dem Foto: leicht abgedunkelt, die Spur weiß mit dunklem Saum. Die Sportart steht neben dem Titel.
                    if (summary.outline.size >= 4) {
                        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.25f)))
                        Outline(summary.outline, Color.Black.copy(alpha = 0.45f), Modifier.fillMaxSize().padding(9.dp), 4.5.dp)
                        Outline(summary.outline, Color.White, Modifier.fillMaxSize().padding(9.dp))
                    }
                } else if (summary.outline.size >= 4) {
                    Outline(summary.outline, color, Modifier.fillMaxSize().padding(9.dp))
                } else {
                    Icon(AppIcons.sport(summary.sport.group), null, Modifier.size(28.dp), tint = color)
                }
                if (selected != null) {
                    // Auswahlzeichen über der Vorschau
                    Box(
                        Modifier.align(Alignment.TopStart).padding(4.dp).size(22.dp).clip(CircleShape)
                            .background(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface)
                            .border(1.5.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (selected) Icon(AppIcons.Check, tr("ausgewählt", "selected"), Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onPrimary)
                    }
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(AppIcons.sport(summary.sport.group), null, Modifier.size(16.dp), tint = color)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        title, style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                    )
                    if (summary.source == Source.FIT) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "FIT", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp)).padding(horizontal = 5.dp, vertical = 1.dp),
                        )
                    }
                }
                Text(
                    "${dayShort(start)} · ${clock(start)}" + (route?.let { " · $it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    summary.stats[Stat.DISTANCE]?.takeIf { it > 0 }?.let { Figure(distance(it)) }
                    summary.stats[Stat.DURATION]?.let { Figure(duration(it)) }
                    summary.stats[Stat.ASCENT]?.takeIf { it >= 1 }?.let { Figure("↑ ${meters(it)}") }
                    summary.stats[Stat.HR_AVG]?.let { Figure("♥\uFE0E ${number(it)}") }
                    if (photos.isNotEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(AppIcons.Picture, tr("Fotos", "Photos"), Modifier.size(15.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.width(3.dp))
                            Figure("${photos.size}")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Figure(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1)
}

/** Die vereinfachte Spur als kleine Zeichnung. */
@Composable
fun Outline(points: FloatArray, color: Color, modifier: Modifier = Modifier, width: Dp = 2.dp) {
    Canvas(modifier) {
        val path = Path()
        var pen = false
        var i = 0
        while (i + 1 < points.size) {
            val x = points[i]
            val y = points[i + 1]
            if (x.isNaN()) {
                pen = false
            } else {
                if (pen) path.lineTo(x * size.width, y * size.height) else path.moveTo(x * size.width, y * size.height)
                pen = true
            }
            i += 2
        }
        drawPath(path, color, style = Stroke(width = width.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** Die Woche beginnt in beiden Sprachen am Montag. */
private val WEEKDAYS: List<String>
    get() = if (Texts.lang == Lang.DE) listOf("Mo", "Di", "Mi", "Do", "Fr", "Sa", "So") else listOf("Mo", "Tu", "We", "Th", "Fr", "Sa", "Su")

@Composable
private fun MonthCalendar(
    month: YearMonth,
    selected: LocalDate?,
    sessions: List<SessionSummary>,
    onMonth: (YearMonth) -> Unit,
    onDay: (LocalDate) -> Unit,
    newest: YearMonth?,
) {
    val viz = LocalViz.current
    val byDay = remember(sessions) { sessions.groupBy { it.localDate() } }
    val today = remember { LocalDate.now() }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { onMonth(month.minusMonths(1)) }) { Icon(AppIcons.ChevronLeft, tr("Voriger Monat", "Previous month")) }
                Text(
                    monthName(month.atDay(1)), style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center, modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { onMonth(month.plusMonths(1)) }) { Icon(AppIcons.ChevronRight, tr("Nächster Monat", "Next month")) }
            }
            Row(Modifier.fillMaxWidth()) {
                for (name in WEEKDAYS) {
                    Text(
                        name, Modifier.weight(1f), textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            val first = month.atDay(1)
            val lead = first.dayOfWeek.value - 1 // Montag zuerst
            val rows = (lead + month.lengthOfMonth() + 6) / 7
            for (row in 0 until rows) {
                Row(Modifier.fillMaxWidth()) {
                    for (column in 0 until 7) {
                        val number = row * 7 + column - lead + 1
                        if (number < 1 || number > month.lengthOfMonth()) {
                            Spacer(Modifier.weight(1f).aspectRatio(1f))
                            continue
                        }
                        val date = month.atDay(number)
                        val here = byDay[date] ?: emptyList()
                        val isSelected = date == selected
                        Box(
                            Modifier.weight(1f).aspectRatio(1f).padding(3.dp).clip(CircleShape)
                                .background(if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent)
                                .then(if (date == today && !isSelected) Modifier.border(1.dp, MaterialTheme.colorScheme.outline, CircleShape) else Modifier)
                                .then(if (here.isNotEmpty()) Modifier.clickable { onDay(date) } else Modifier),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    "$number",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (here.isNotEmpty()) FontWeight.SemiBold else FontWeight.Normal,
                                    color = when {
                                        isSelected -> MaterialTheme.colorScheme.onPrimary
                                        here.isNotEmpty() -> MaterialTheme.colorScheme.onSurface
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                                    },
                                )
                                Row(Modifier.height(6.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    for (session in here.take(3)) {
                                        Box(
                                            Modifier.size(6.dp).clip(CircleShape)
                                                .background(if (isSelected) MaterialTheme.colorScheme.onPrimary else viz.color(session.sport.group)),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (sessions.isEmpty() && newest != null && newest != month) {
                TextButton(onClick = { onMonth(newest) }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                    Text(tr("Zum letzten Workout (${monthName(newest.atDay(1))})", "Go to the latest workout (${monthName(newest.atDay(1))})"))
                }
            }
        }
    }
}
