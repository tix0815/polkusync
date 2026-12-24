package polkusync.app.ui

import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import polkusync.app.App
import polkusync.app.Photo
import polkusync.app.decodePhoto
import polkusync.app.suggestions
import polkusync.app.unassigned
import polkusync.core.SessionSummary
import polkusync.core.Stat
import polkusync.core.tr

private const val THUMB_EDGE = 400
private const val FULL_EDGE = 2200

private val thumbs = object : LruCache<String, ImageBitmap>(40 * 1024 * 1024) {
    override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
}
private val decoding = Semaphore(3)

@Composable
private fun PhotoImage(photo: Photo, edge: Int, scale: ContentScale, modifier: Modifier) {
    val context = LocalContext.current
    val image by produceState(if (edge == THUMB_EDGE) thumbs[photo.id] else null, photo.id, edge) {
        if (value != null) return@produceState
        value = withContext(Dispatchers.IO) {
            decoding.withPermit { runCatching { decodePhoto(context, App.instance.photos.uri(photo), edge).asImageBitmap() }.getOrNull() }
        }
        value?.let { if (edge == THUMB_EDGE) thumbs.put(photo.id, it) }
    }
    val shown = image
    if (shown != null) Image(shown, tr("Foto", "Photo"), modifier, contentScale = scale) else Box(modifier)
}

/** Ein Foto als Hintergrund einer kleinen Vorschau. */
@Composable
fun PhotoCover(photo: Photo, modifier: Modifier) = PhotoImage(photo, THUMB_EDGE, ContentScale.Crop, modifier)

@Composable
fun PhotoThumb(photo: Photo, size: Dp, onClick: () -> Unit) {
    PhotoImage(
        photo, THUMB_EDGE, ContentScale.Crop,
        Modifier.size(size).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest).clickable(onClick = onClick),
    )
}

/** Fotos bildschirmfüllend, zum Blättern. [onShare] teilt das Workout mit diesem Foto als Hintergrund. */
@Composable
fun PhotoViewer(photos: List<Photo>, startId: String, onShare: ((Photo) -> Unit)?, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    if (photos.isEmpty()) return
    val app = App.instance
    val pager = rememberPagerState(photos.indexOfFirst { it.id == startId }.coerceAtLeast(0)) { photos.size }
    val photo = photos[pager.currentPage.coerceIn(photos.indices)]
    var menu by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf<Photo?>(null) }
    var deleting by remember { mutableStateOf<Photo?>(null) }
    fun leaveIfLast() {
        if (photos.size <= 1) onBack()
    }
    Box(Modifier.fillMaxSize().background(Color.Black).clickable(enabled = false) {}) {
        HorizontalPager(pager, Modifier.fillMaxSize(), key = { photos.getOrNull(it)?.id ?: it }) { page ->
            photos.getOrNull(page)?.let { PhotoImage(it, FULL_EDGE, ContentScale.Fit, Modifier.fillMaxSize()) }
        }
        Row(Modifier.fillMaxWidth().background(Color(0x66000000)).systemBarsPadding().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(AppIcons.Back, tr("Zurück", "Back"), tint = Color.White) }
            Text(if (photos.size > 1) "${pager.currentPage + 1} / ${photos.size}" else "", Modifier.weight(1f), color = Color.White)
            if (onShare != null) IconButton(onClick = { onShare(photo) }) { Icon(AppIcons.Share, tr("Mit Track teilen", "Share with track"), tint = Color.White) }
            Box {
                IconButton(onClick = { menu = true }) { Icon(AppIcons.More, tr("Mehr", "More"), tint = Color.White) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(if (photo.startMs == null) tr("Workout wählen", "Choose workout") else tr("Anderem Workout zuordnen", "Assign to another workout")) },
                        onClick = { menu = false; choosing = photo },
                    )
                    if (photo.startMs != null) {
                        DropdownMenuItem(
                            text = { Text(tr("Zuordnung aufheben", "Remove from workout")) },
                            onClick = { menu = false; leaveIfLast(); app.scope.launch { app.photos.release(photo.id) } },
                        )
                    }
                    DropdownMenuItem(text = { Text(tr("Foto löschen", "Delete photo")) }, onClick = { menu = false; deleting = photo })
                }
            }
        }
        if (photo.startMs == null || photo.unchecked) {
            // Zuordnen, und das nächste Foto rückt nach.
            Button(onClick = { choosing = photo }, modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(24.dp)) {
                Text(if (photo.unchecked) tr("Anderes Workout", "Other workout") else tr("Workout wählen", "Choose workout"))
            }
        }
    }
    choosing?.let { target ->
        WorkoutPicker(target.timeMs ?: target.nearMs ?: target.startMs, onDismiss = { choosing = null }) { summary ->
            choosing = null
            leaveIfLast()
            app.scope.launch { app.photos.assign(mapOf(target.id to summary.startMs)) }
        }
    }
    deleting?.let { target ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(tr("Foto löschen?", "Delete photo?")) },
            text = { Text(tr("Es wird aus dieser App entfernt. Das Original in deiner Galerie oder im Archiv bleibt.", "It is removed from this app. The original in your gallery or in the archive stays.")) },
            confirmButton = {
                TextButton(onClick = { deleting = null; leaveIfLast(); app.scope.launch { app.photos.delete(target.id) } }) { Text(tr("Löschen", "Delete")) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(tr("Abbrechen", "Cancel")) } },
        )
    }
}

/** Liste aller Workouts, aufgeschlagen bei dem, das der Zeit [nearMs] am nächsten liegt. */
@Composable
private fun WorkoutPicker(nearMs: Long?, onDismiss: () -> Unit, onPick: (SessionSummary) -> Unit) {
    val summaries = App.instance.library.summaries.collectAsState().value.orEmpty()
    val names by App.instance.names.names.collectAsState()
    val nearest = if (nearMs == null) 0 else summaries.indices.minByOrNull { abs(summaries[it].startMs - nearMs) } ?: 0
    val state = rememberLazyListState((nearest - 2).coerceAtLeast(0))
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().systemBarsPadding().padding(16.dp), shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface) {
            Column {
                Row(Modifier.padding(start = 20.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("Workout wählen", "Choose workout"), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    IconButton(onClick = onDismiss) { Icon(AppIcons.Close, tr("Schließen", "Close")) }
                }
                LazyColumn(Modifier.weight(1f), state) {
                    items(summaries, key = { it.id }) { summary ->
                        Row(Modifier.fillMaxWidth().clickable { onPick(summary) }.padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Outline(summary.outline, MaterialTheme.colorScheme.primary, Modifier.size(36.dp))
                            Spacer(Modifier.width(14.dp))
                            WorkoutLine(summary, names[summary.id]?.title(summary.sport.label) ?: summary.sport.label)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WorkoutLine(summary: SessionSummary, title: String) {
    val start = local(summary.startMs, summary.utcOffsetMin)
    Column {
        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            listOfNotNull(
                summary.sport.label.takeIf { it != title }, dayShort(start), clock(start), summary.stats[Stat.DISTANCE]?.takeIf { it > 0 }?.let { distance(it) },
            ).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** @param done schon automatisch zugeordnet, nur noch durchzusehen */
private class PhotoGroup(val key: String, val photos: List<Photo>, val workout: SessionSummary?, val done: Boolean = false)

/** Mit Vorschlag je Workout eine Gruppe; ohne Vorschlag gehören Fotos zusammen, zwischen denen weniger als sechs Stunden liegen. */
private fun groupsOf(open: List<Photo>, proposed: Map<String, SessionSummary>): List<PhotoGroup> {
    val known = open.filter { it.id in proposed }.groupBy { proposed.getValue(it.id) }
        .map { (workout, photos) -> PhotoGroup(workout.id, photos.sortedBy { it.timeMs }, workout) }
        .sortedByDescending { it.workout!!.startMs }
    val rest = ArrayList<PhotoGroup>()
    var run = ArrayList<Photo>()
    fun close() {
        if (run.isNotEmpty()) rest.add(PhotoGroup("-${run.first().id}", run, null))
        run = ArrayList()
    }
    for (photo in open.filter { it.id !in proposed && it.timeMs != null }.sortedBy { it.timeMs }) {
        if (run.isNotEmpty() && photo.timeMs!! - run.last().timeMs!! > 6 * 3_600_000L) close()
        run.add(photo)
    }
    close()
    for (photo in open.filter { it.timeMs == null }) rest.add(PhotoGroup("-${photo.id}", listOf(photo), null))
    return known + rest
}

/** Fotos ohne Workout: Vorschläge bestätigen, den Rest von Hand zuordnen. */
@Composable
fun PhotosScreen(onBack: () -> Unit) {
    val app = App.instance
    val scope = rememberCoroutineScope()
    val photos by app.photos.photos.collectAsState()
    val summaries = app.library.summaries.collectAsState().value.orEmpty()
    val names by app.names.names.collectAsState()
    val all = remember(photos, summaries) { unassigned(photos, summaries) }
    val open = all.filter { !it.aside }
    val aside = all.filter { it.aside }
    val proposed = remember(all, summaries) { suggestions(all, summaries) }
    val groups = remember(open, proposed) { groupsOf(open, proposed) }
    val matched = remember(photos, summaries) {
        summaries.mapNotNull { s -> photos.filter { it.unchecked && it.belongsTo(s.startMs) }.takeIf { it.isNotEmpty() }?.let { PhotoGroup("+${s.id}", it.sortedBy { p -> p.timeMs }, s, done = true) } }
    }
    val withProposal = open.filter { it.id in proposed }
    var choosing by remember { mutableStateOf<PhotoGroup?>(null) }
    var viewing by remember { mutableStateOf<Pair<List<String>, String>?>(null) }

    fun accept(list: List<Photo>) {
        val starts = list.associate { it.id to proposed.getValue(it.id).startMs }
        scope.launch { app.photos.assign(starts) }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column {
            TopAppBar(
                title = { Text(tr("Fotos durchsehen", "Review photos")) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(AppIcons.Back, tr("Zurück", "Back")) } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
                item(key = "intro") {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
                        Text(
                            if (open.isEmpty()) (if (matched.isEmpty()) tr("Nichts mehr zu tun.", "Nothing left to do.") else tr("Alle Fotos sind zugeordnet, bitte sieh sie noch kurz durch.", "All photos are assigned, please have a quick look at them."))
                            else tr(
                                "Bei diesen Fotos ist nach der Zeit nicht eindeutig, zu welchem Workout sie gehören. Tippe ein Foto an, um es groß zu sehen oder einzeln zuzuordnen.",
                                "For these photos the time does not clearly tell which workout they belong to. Tap a photo to see it large or to assign it on its own.",
                            ),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (withProposal.isNotEmpty()) {
                            Spacer(Modifier.height(12.dp))
                            Button(onClick = { accept(withProposal) }, modifier = Modifier.fillMaxWidth()) {
                                Text(tr("Alle Vorschläge übernehmen (${withProposal.size})", "Accept all suggestions (${withProposal.size})"))
                            }
                        }
                    }
                }
                items(groups + matched, key = { it.key }) { group ->
                    if (group === matched.firstOrNull()) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
                            Text(tr("Automatisch zugeordnet", "Assigned automatically"), style = MaterialTheme.typography.titleLarge)
                            OptionNote(
                                tr(
                                    "Die Zeit im Archiv ist oft die des Hochladens. Fotos, die später nachgeladen wurden, können deshalb beim falschen Workout sitzen.",
                                    "The time in the archive is often that of the upload. Photos added later can therefore sit with the wrong workout.",
                                ),
                            )
                            Spacer(Modifier.height(10.dp))
                            val count = matched.sumOf { it.photos.size }
                            Button(onClick = { scope.launch { app.photos.confirm(matched.flatMap { it.photos }.map { it.id }.toSet()) } }, modifier = Modifier.fillMaxWidth()) {
                                Text(tr("Alle passen ($count)", "All correct ($count)"))
                            }
                        }
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(20.dp),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    ) {
                        Column(Modifier.padding(16.dp)) {
                            val workout = group.workout
                            if (workout != null) WorkoutLine(workout, names[workout.id]?.title(workout.sport.label) ?: workout.sport.label)
                            else Text(tr("Kein passendes Workout gefunden", "No matching workout found"), style = MaterialTheme.typography.titleMedium)
                            val time = group.photos.first().timeMs
                            val offset = workout?.utcOffsetMin ?: 0
                            Text(
                                if (time == null) tr("Datum des Fotos unbekannt", "Date of the photo unknown")
                                else local(time, offset).let { tr("Foto laut Archiv: ${dayShort(it)}, ${clock(it)}", "Photo according to the archive: ${dayShort(it)}, ${clock(it)}") },
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (workout == null && group.photos.size > 1) {
                                OptionNote(
                                    tr(
                                        "Zusammen hochgeladen, womöglich von verschiedenen Ausflügen. Tippe ein Foto an, um sie einzeln zuzuordnen.",
                                        "Uploaded together, possibly from different outings. Tap a photo to assign them one by one.",
                                    ),
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                for (photo in group.photos) PhotoThumb(photo, 92.dp) { viewing = group.photos.map { it.id } to photo.id }
                            }
                            Spacer(Modifier.height(10.dp))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (group.done) {
                                    OutlinedButton(onClick = { scope.launch { app.photos.confirm(group.photos.map { it.id }.toSet()) } }) { Text(tr("Passt", "Correct")) }
                                    TextButton(onClick = { choosing = group }) { Text(tr("Ändern", "Change")) }
                                } else if (workout != null) {
                                    Button(onClick = { accept(group.photos) }) { Text(tr("Übernehmen", "Accept")) }
                                    TextButton(onClick = { choosing = group }) { Text(tr("Ändern", "Change")) }
                                } else {
                                    OutlinedButton(onClick = { choosing = group }) { Text(if (group.photos.size > 1) tr("Alle einem Workout", "All to one workout") else tr("Workout wählen", "Choose workout")) }
                                }
                                if (!group.done) TextButton(onClick = { scope.launch { app.photos.setAside(group.photos.map { it.id }.toSet(), true) } }) { Text(tr("Beiseitelegen", "Set aside")) }
                            }
                        }
                    }
                }
                if (aside.isNotEmpty()) {
                    item(key = "aside") {
                        TextButton(
                            onClick = { scope.launch { app.photos.setAside(aside.map { it.id }.toSet(), false) } },
                            modifier = Modifier.padding(horizontal = 12.dp).navigationBarsPadding(),
                        ) { Text(tr("Beiseitegelegte wieder zeigen (${aside.size})", "Show the ones set aside again (${aside.size})")) }
                    }
                }
            }
        }
        viewing?.let { (ids, start) ->
            val shown = photos.filter { it.id in ids && (it in all || it.unchecked) }
            if (shown.isEmpty()) viewing = null else PhotoViewer(shown, start, onShare = null, onBack = { viewing = null })
        }
    }
    choosing?.let { group ->
        val first = group.photos.first()
        WorkoutPicker(first.timeMs ?: first.nearMs, onDismiss = { choosing = null }) { summary ->
            choosing = null
            scope.launch { app.photos.assign(group.photos.associate { it.id to summary.startMs }) }
        }
    }
}
