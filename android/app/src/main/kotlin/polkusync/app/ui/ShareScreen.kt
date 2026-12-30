package polkusync.app.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import polkusync.app.App
import polkusync.app.ExportFile
import polkusync.app.MapStyle
import polkusync.app.TileKey
import polkusync.app.decodePhoto
import polkusync.app.fileStem
import polkusync.app.saveToGallery
import polkusync.app.shareFile
import polkusync.app.slug
import polkusync.core.Metric
import polkusync.core.Session
import polkusync.core.ShareFigure
import polkusync.core.StageNames
import polkusync.core.shareFigure
import polkusync.core.shareTrack
import polkusync.core.tr
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

private const val PHOTO_EDGE = 2600

/** Kleiner lässt sich die Spur nicht stellen. */
private const val MIN_TRACK = 0.3f

/** Ein Workout oder (bei mehreren) eine Reise als Bild: Entwurf, Zahlen und Titel wählen, teilen oder sichern. */
@Composable
fun ShareScreen(sessions: List<Session>, suggestedTitle: String, trip: Boolean = false, background: Uri? = null, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val app = App.instance
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val designs = PictureDesign.entries.filter { it.trip == trip && (it != PictureDesign.SPEED || Metric.SPEED in sessions.first().channels) }
    var designName by rememberSaveable { mutableStateOf((designs.firstOrNull { background != null && it.takesPhoto && it.format == PictureFormat.R9_16 } ?: designs.first()).name) }
    val design = PictureDesign.valueOf(designName)
    var formatName by rememberSaveable { mutableStateOf<String?>(null) }
    val format = formatName?.let { PictureFormat.valueOf(it) } ?: design.format ?: PictureFormat.R4_5
    var title by rememberSaveable { mutableStateOf(suggestedTitle) }
    val figures by app.settings.shareFigures.collectAsState()
    val privacy by app.settings.sharePrivacy.collectAsState()
    val tint by app.settings.shareTint.collectAsState()
    val mark by app.settings.shareMark.collectAsState()
    val look by app.settings.mapLook.collectAsState()
    var styleName by rememberSaveable { mutableStateOf(look.style.name) }
    val style = MapStyle.valueOf(styleName)
    var heroName by rememberSaveable { mutableStateOf(defaultHero(sessions.first()).name) }
    var lightInk by rememberSaveable { mutableStateOf(true) }
    var photoUri by rememberSaveable { mutableStateOf(background?.toString()) }
    val stored by app.photos.photos.collectAsState()
    val ownPhotos = remember(stored, sessions) { stored.filter { photo -> sessions.any { photo.belongsTo(it.startMs) } } }
    var place by remember(photoUri) { mutableStateOf(PhotoPlace()) }
    var trackPlace by remember(designName) { mutableStateOf(TrackPlace()) }
    var moveTrack by rememberSaveable { mutableStateOf(false) }
    var trackColor by rememberSaveable { mutableStateOf<Int?>(null) }
    var endMarks by rememberSaveable { mutableStateOf(true) }
    var kmMarks by rememberSaveable { mutableStateOf(false) }
    var dayMarks by rememberSaveable { mutableStateOf(true) }
    var scaleBar by rememberSaveable { mutableStateOf(true) }
    // Längere Seite in Bildpunkten; 0: die des Formats.
    var longSide by rememberSaveable { mutableIntStateOf(0) }
    // Nur Karte: Der Ausschnitt lässt sich auch vergrößern und weiter verschieben.
    val maxTrack = if (design.plain) 3f else 1f
    val maxShift = if (design.plain) 1.5f else 0.4f
    val names by app.names.names.collectAsState()
    val available = remember(sessions) { ShareFigure.entries.filter { shareFigure(it, sessions) != null } }
    val hero = ShareFigure.valueOf(heroName).takeIf { it in available } ?: available.firstOrNull()

    val photo by produceState<Result<Bitmap>?>(null, photoUri) {
        value = null
        photoUri?.let { uri ->
            value = withContext(Dispatchers.IO) {
                runCatching { decodePhoto(context, Uri.parse(uri), PHOTO_EDGE) }
            }
        }
    }
    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) photoUri = uri.toString() }

    val stages by produceState<List<PictureStage>?>(null, sessions, privacy, names) {
        value = withContext(Dispatchers.Default) {
            val tracks = sessions.map { shareTrack(it, privacy.toDouble()) }
            val days = sessions.map { local(it.startMs, it.utcOffsetMin).toLocalDate() }
            // Gezählt werden nur Tage, die auf dem Bild sind; die Farben bleiben die der Tour-Ansicht.
            val dayOf = days.filterIndexed { i, _ -> tracks[i] != null }.distinct().withIndex().associate { it.value to it.index + 1 }
            sessions.mapIndexedNotNull { i, session ->
                val track = tracks[i] ?: return@mapIndexedNotNull null
                val own = names[session.id] ?: StageNames.NONE
                PictureStage(track, dayOf.getValue(days[i]), STAGE_COLORS[i % STAGE_COLORS.size].toArgb(), own.custom ?: own.route ?: session.sport.label)
            }
        }
    }

    // Erst mit dem zeichnen, was da ist; fehlende Kacheln holen und noch einmal zeichnen.
    var retry by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    val tiles = remember { HashMap<TileKey, ImageBitmap>() }
    var drawn by remember { mutableStateOf<DrawnPicture?>(null) }
    var drawnDesign by remember { mutableStateOf<PictureDesign?>(null) }
    val list = stages
    fun content() = PictureContent(
        design, format, list.orEmpty(), title.trim(), figures, hero, style, lightInk, mark, photo?.getOrNull(), place, trackPlace, tint.first, tint.second / 100f,
        trackColor.takeIf { design.trip || design.plain }, endMarks, kmMarks, dayMarks, scaleBar, longSide,
    )
    LaunchedEffect(list, design, format, title, figures, hero, style, lightInk, mark, photo, place, trackPlace, tint, trackColor, endMarks, kmMarks, dayMarks, scaleBar, longSide, retry) {
        if (list.isNullOrEmpty()) {
            drawn = null
            return@LaunchedEffect
        }
        val now = content()
        suspend fun draw() {
            val known = HashMap(tiles)
            val picture = withContext(Dispatchers.Default) { drawPicture(now) { known[it]?.asAndroidBitmap() } }
            drawn = picture
            drawnDesign = design
        }
        loading = true
        try {
            draw()
            val missing = drawn?.missing.orEmpty()
            if (missing.isNotEmpty()) {
                val got = app.tiles.fetch(missing)
                if (tiles.size > 200) tiles.keys.retainAll(drawn?.needed.orEmpty())
                tiles.putAll(got)
                if (got.isNotEmpty()) draw()
            }
        } finally {
            loading = false
        }
    }

    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    fun perform(then: suspend (ExportFile) -> String?) {
        val picture = drawn ?: return
        if (busy) return
        scope.launch {
            busy = true
            message = null
            try {
                val file = withContext(Dispatchers.Default) {
                    // Fotos als JPEG, alles andere verlustfrei; der Sticker braucht die Durchsichtigkeit.
                    val jpeg = picture.photoArea != null
                    val bytes = ByteArrayOutputStream().also { picture.bitmap.compress(if (jpeg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG, 93, it) }.toByteArray()
                    ExportFile("${fileStem(sessions.first(), title.trim())}_${slug(design.label)}.${if (jpeg) "jpg" else "png"}", if (jpeg) "image/jpeg" else "image/png", bytes)
                }
                message = then(file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.message ?: tr("Das hat nicht geklappt.", "That did not work.")
            } finally {
                busy = false
            }
        }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column {
            TopAppBar(
                title = { Text(if (trip) tr("Reise als Bild", "Trip as picture") else tr("Als Bild teilen", "Share as picture")) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(AppIcons.Back, tr("Zurück", "Back")) } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
            Column(Modifier.weight(1f).fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
                Box(Modifier.fillMaxWidth().height(400.dp), contentAlignment = Alignment.Center) {
                    val picture = drawn
                    if (list != null && list.isEmpty()) {
                        Text(tr("Mit dieser Privatzone bleibt von der Spur nichts übrig.", "With this privacy zone nothing of the track is left."), color = MaterialTheme.colorScheme.error)
                    } else if (picture != null) {
                        val area = picture.photoArea
                        val movesTrack = design.plain || design.takesPhoto && moveTrack
                        val movable = area != null || movesTrack
                        Box(
                            Modifier.heightIn(max = 400.dp).aspectRatio(picture.bitmap.width.toFloat() / picture.bitmap.height).clip(RoundedCornerShape(10.dp))
                                .pointerInput(movable, movesTrack, photoUri, drawnDesign, maxTrack) {
                                    if (!movable) return@pointerInput
                                    detectTransformGestures { _, pan, zoom, _ ->
                                        if (movesTrack) {
                                            trackPlace = TrackPlace(
                                                (trackPlace.size * zoom).coerceIn(MIN_TRACK, maxTrack),
                                                (trackPlace.x + pan.x / size.width).coerceIn(-maxShift, maxShift), (trackPlace.y + pan.y / size.height).coerceIn(-maxShift, maxShift),
                                            )
                                            return@detectTransformGestures
                                        }
                                        val shot = photo?.getOrNull() ?: return@detectTransformGestures
                                        val z = (place.zoom * zoom).coerceIn(1f, 5f)
                                        // Überstand des Fotos über das Bild, in Bildpunkten der Vorschau
                                        val shown = drawn?.photoArea ?: return@detectTransformGestures
                                        val preview = size.width.toFloat() / (drawn?.bitmap?.width ?: return@detectTransformGestures)
                                        val cover = max(shown.width() / shot.width, shown.height() / shot.height) * z * preview
                                        val spareX = (shot.width * cover - shown.width() * preview) / 2
                                        val spareY = (shot.height * cover - shown.height() * preview) / 2
                                        place = PhotoPlace(
                                            z,
                                            if (spareX > 1) (place.x + pan.x / spareX).coerceIn(-1f, 1f) else 0f,
                                            if (spareY > 1) (place.y + pan.y / spareY).coerceIn(-1f, 1f) else 0f,
                                        )
                                    }
                                },
                        ) {
                            if (drawnDesign == PictureDesign.STICKER) Checkerboard(lightInk)
                            Image(remember(picture) { picture.bitmap.asImageBitmap() }, tr("Vorschau des Bildes", "Preview of the picture"), Modifier.fillMaxSize())
                        }
                    }
                    if (picture == null && (list == null || list.isNotEmpty())) CircularProgressIndicator()
                    else if (loading && picture?.missing?.isNotEmpty() == true) CircularProgressIndicator()
                }

                OptionLabel(tr("Entwurf", "Design"))
                Choice(designs.map { it to it.label }, design) { designName = it.name }

                if (design.format != null) {
                    OptionLabel(tr("Format", "Format"))
                    Choice(PictureFormat.entries.map { it to it.label }, format) { formatName = it.name }
                }
                if (design.map) {
                    val base = max(format.width, format.height)
                    // Gezeichnet wird erst beim Loslassen: Ein großes Bild braucht dafür spürbar Zeit.
                    var sliding by remember(format) { mutableFloatStateOf(longSide.coerceIn(base, MAX_LONG_SIDE).toFloat()) }
                    val factor = sliding / base
                    OptionLabel(tr("Auflösung", "Resolution") + " · ${(format.width * factor).roundToInt()} × ${(format.height * factor).roundToInt()}")
                    Slider(
                        sliding, { sliding = (it / 20).roundToInt() * 20f }, valueRange = base.toFloat()..MAX_LONG_SIDE.toFloat(),
                        onValueChangeFinished = { longSide = if (sliding <= base) 0 else sliding.roundToInt() },
                    )
                    OptionNote(tr("Linien und Schrift wachsen mit; ein großes Bild lädt mehr und feinere Kartenkacheln, das dauert länger.", "Lines and lettering grow with it; a large picture loads more and finer map tiles, which takes longer."))
                }

                if (design.takesPhoto) {
                    OptionLabel(tr("Hintergrundfoto", "Background photo"))
                    if (ownPhotos.isNotEmpty()) {
                        Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (own in ownPhotos) PhotoThumb(own, 64.dp) { photoUri = app.photos.uri(own).toString() }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                            Icon(AppIcons.Picture, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(if (photoUri == null) tr("Foto wählen", "Choose photo") else tr("Anderes Foto", "Other photo"))
                        }
                        if (place != PhotoPlace()) TextButton(onClick = { place = PhotoPlace() }) { Text(tr("Foto zurücksetzen", "Reset photo")) }
                        if (photoUri != null) TextButton(onClick = { photoUri = null }) { Text(tr("Ohne Foto", "No photo")) }
                    }
                    if (photo?.isFailure == true) Text(tr("Das Foto lässt sich nicht lesen.", "The photo cannot be read."), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    else if (photoUri != null) OptionNote(tr("Ausschnitt wählen: in der Vorschau mit einem Finger schieben, mit zweien vergrößern.", "Choose the crop: in the preview, drag with one finger, pinch with two."))
                }
                if (design != PictureDesign.TRIP_DAYS) {
                    OptionLabel(tr("Größe der Spur", "Track size") + " · ${(trackPlace.size * 100).roundToInt()} %")
                    Slider(trackPlace.size, { trackPlace = trackPlace.copy(size = it) }, valueRange = MIN_TRACK..maxTrack)
                    if (design.plain) {
                        OptionNote(tr("Ausschnitt wählen: in der Vorschau mit einem Finger schieben, mit zweien vergrößern.", "Choose the section: in the preview, drag with one finger, pinch with two."))
                        if (trackPlace != TrackPlace()) TextButton(onClick = { trackPlace = TrackPlace() }) { Text(tr("Ausschnitt zurücksetzen", "Reset section")) }
                    }
                    if (design.takesPhoto) {
                        OptionNote(tr("Mit den Fingern in der Vorschau bewegen:", "Move with your fingers in the preview:"))
                        val other = if (photo?.isSuccess == true) tr("Foto", "Photo") else tr("Nichts", "Nothing")
                        Choice(listOf(false to other, true to tr("Spur", "Track")), moveTrack) { moveTrack = it }
                        if (trackPlace != TrackPlace()) TextButton(onClick = { trackPlace = TrackPlace() }) { Text(tr("Spur zurücksetzen", "Reset track")) }
                    }
                }
                if (design.trip || design.plain) TrackColorChoice(trackColor, sessions.size > 1) { trackColor = it }
                if (design.plain) {
                    OptionLabel(tr("Marken", "Markers"))
                    Toggle(tr("Start und Ziel", "Start and finish"), null, endMarks) { endMarks = it }
                    Toggle(tr("Kilometermarken", "Kilometre markers"), null, kmMarks) { kmMarks = it }
                    if (sessions.size > 1) Toggle(tr("Nummern der Tage", "Day numbers"), null, dayMarks) { dayMarks = it }
                    Toggle(tr("Maßstab", "Scale bar"), null, scaleBar) { scaleBar = it }
                }
                if (design == PictureDesign.STICKER) {
                    OptionLabel(tr("Schrift", "Ink"))
                    Choice(listOf(true to tr("Hell", "Light"), false to tr("Dunkel", "Dark")), lightInk) { lightInk = it }
                    OptionNote(tr("Der Hintergrund ist durchsichtig (Karomuster); zum Auflegen auf ein eigenes Bild.", "The background is transparent (checkerboard); for placing on a picture of your own."))
                }

                if (design.takesTint && (design != PictureDesign.NIGHT || photoUri != null)) {
                    TintChoice(tint.first, tint.second) { color, percent -> app.settings.setShareTint(color, percent) }
                }

                if (!design.plain) OutlinedTextField(
                    value = title, onValueChange = { title = it.take(60) }, singleLine = true,
                    label = { Text(tr("Titel", "Title")) }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                )

                if (!design.plain) OptionLabel(tr("Zahlen", "Figures"))
                if (!design.plain) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (figure in ShareFigure.entries) {
                        val there = figure in available
                        FilterChip(
                            selected = there && figure in figures, enabled = there,
                            onClick = { app.settings.setShareFigures(if (figure in figures) figures - figure else figures + figure) },
                            label = { Text(figureLabel(figure)) },
                        )
                    }
                }
                if (!design.plain && figures != ShareFigure.DEFAULT) {
                    TextButton(onClick = { app.settings.setShareFigures(ShareFigure.DEFAULT) }) { Text(tr("Vorauswahl wiederherstellen", "Restore preselection")) }
                }
                if (design.hasHero && hero != null) {
                    OptionLabel(tr("Große Zahl", "Large figure"))
                    Choice(available.map { it to figureLabel(it) }, hero) { heroName = it.name }
                }

                if (design.map) {
                    OptionLabel(tr("Karte", "Map"))
                    Choice(MapStyle.entries.map { it to it.label }, style) { styleName = it.name }
                }

                OptionLabel(tr("Privatzone", "Privacy zone"))
                Choice(listOf(0 to tr("Aus", "Off"), 100 to "100 m", 250 to "250 m", 500 to "500 m", 1000 to "1 km"), privacy) { app.settings.setSharePrivacy(it) }
                OptionNote(tr("Lässt die Spur um Start und Ziel weg. Die Zahlen bleiben die der ganzen Aufzeichnung.", "Leaves out the track around start and finish. The figures remain those of the whole recording."))
                if (design.plain) OptionNote(tr("Der Vermerk zur Karte unten rechts muss auf dem Bild bleiben; das verlangen die Kartenanbieter.", "The map credit at the bottom right has to stay on the picture; the map providers require it."))
                else Toggle(tr("Symbol und Schriftzug ${App.name}", "${App.name} icon and lettering"), null, mark) { app.settings.setShareMark(it) }
                Spacer(Modifier.height(12.dp))
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp).navigationBarsPadding()) {
                val missing = drawn?.missing?.size ?: 0
                if (!loading && missing > 0) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            tr("$missing Kartenkacheln fehlen (kein Netz?).", "$missing map tiles are missing (no network?)."),
                            Modifier.weight(1f), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                        )
                        TextButton(onClick = { retry++ }) { Text(tr("Nochmal", "Retry")) }
                    }
                }
                message?.let { Text(it, Modifier.padding(bottom = 6.dp), style = MaterialTheme.typography.bodySmall) }
                val ready = drawn != null && !loading && !busy && drawnDesign == design
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(
                        onClick = { perform { saveToGallery(context, it); tr("In der Galerie gesichert: ${it.name}", "Saved to the gallery: ${it.name}") } },
                        enabled = ready, modifier = Modifier.weight(1f),
                    ) { Text(tr("In die Galerie", "To gallery")) }
                    Button(onClick = { perform { shareFile(context, it); null } }, enabled = ready, modifier = Modifier.weight(1f)) {
                        Icon(AppIcons.Share, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(tr("Teilen", "Share"))
                    }
                }
            }
        }
    }
}

/** Farbe der Spur: wie in der App (je Etappe bzw. je Sportart) oder eine für alles. */
@Composable
private fun TrackColorChoice(color: Int?, stages: Boolean, onChange: (Int?) -> Unit) {
    OptionLabel(tr("Farbe der Spur", "Track colour"))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        @Composable
        fun swatch(fill: Modifier, on: Boolean, label: String, onClick: () -> Unit) {
            Box(
                Modifier.size(40.dp).clip(CircleShape).then(fill)
                    .border(if (on) 3.dp else 1.dp, if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, CircleShape)
                    .semantics { contentDescription = label; selected = on }.clickable(onClick = onClick),
            )
        }
        val own = if (stages) tr("Je Etappe eine Farbe", "One colour per stage") else tr("Farbe der Sportart", "Colour of the sport")
        swatch(Modifier.background(Brush.sweepGradient(STAGE_COLORS + STAGE_COLORS.first())), color == null, own) { onChange(null) }
        for ((i, option) in TRACK_COLORS.withIndex()) {
            swatch(Modifier.background(Color(option)), option == color, tr("Farbe ${i + 1}", "Colour ${i + 1}")) { onChange(option) }
        }
    }
    OptionNote(if (color != null) tr("Eine Farbe für alles.", "One colour for everything.") else own(stages))
}

private fun own(stages: Boolean) = if (stages) tr("Bunt: je Etappe eine Farbe.", "Multicoloured: one colour per stage.") else tr("Die Farbe der Sportart.", "The colour of the sport.")

private val TRACK_COLORS = listOf(0xFFE5332A, 0xFF257DE0, 0xFFF47230, 0xFF008A17, 0xFF6A4CE2, 0xFFD6249F, 0xFF171D1B).map { it.toInt() }

/** Fertige Farben für die Tönung; daneben gibt es eine eigene. */
private val TINTS = listOf(0xFF000000, 0xFFFFFFFF, 0xFF1F2A33, 0xFF0F4C3A, 0xFF174A7C, 0xFF5B2A6E, 0xFF8C1D2F, 0xFFB4561B, 0xFFF9A800, 0xFFF5F0E6).map { it.toInt() }

/** Tönung hinter dem Datenblock: Deckkraft und Farbe. */
@Composable
private fun TintChoice(color: Int, percent: Int, onChange: (Int, Int) -> Unit) {
    var own by rememberSaveable { mutableStateOf(color !in TINTS) }
    val hsv = FloatArray(3).also { android.graphics.Color.colorToHSV(color, it) }
    // Bei Schwarz und Grau verliert die Farbe ihren Ton; die Regler merken ihn sich selbst.
    var hue by rememberSaveable { mutableFloatStateOf(hsv[0]) }
    var bright by rememberSaveable { mutableFloatStateOf(hsv[2]) }
    fun mix() = android.graphics.Color.HSVToColor(floatArrayOf(hue, 0.7f, bright))
    val shown = if (percent == 0) 50 else percent
    OptionLabel(tr("Datenblock tönen", "Tint behind the data") + " · " + if (percent == 0) tr("aus", "off") else "$percent %")
    Slider(percent.toFloat(), { onChange(color, (it / 5).roundToInt() * 5) }, valueRange = 0f..100f)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        @Composable
        fun swatch(fill: Modifier, on: Boolean, label: String, onClick: () -> Unit) {
            Box(
                Modifier.size(40.dp).clip(CircleShape).then(fill)
                    .border(if (on) 3.dp else 1.dp, if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, CircleShape)
                    .semantics { contentDescription = label; selected = on }.clickable(onClick = onClick),
            )
        }
        for ((i, option) in TINTS.withIndex()) {
            swatch(Modifier.background(Color(option)), percent > 0 && !own && option == color, tr("Farbe ${i + 1}", "Colour ${i + 1}")) { own = false; onChange(option, shown) }
        }
        val rainbow = Brush.sweepGradient(List(7) { Color.hsv(it * 60f % 360, 0.7f, 0.9f) })
        swatch(Modifier.background(rainbow), percent > 0 && own, tr("Eigene Farbe", "Custom colour")) {
            own = true
            if (bright < 0.2f) bright = 0.5f
            onChange(mix(), shown)
        }
    }
    if (own && percent > 0) {
        OptionNote(tr("Farbton", "Hue"))
        Slider(hue, { hue = it; onChange(mix(), percent) }, valueRange = 0f..359f)
        OptionNote(tr("Helligkeit", "Brightness"))
        Slider(bright, { bright = it; onChange(mix(), percent) }, valueRange = 0.1f..1f)
    }
}

/** Zeigt, wo ein Bild durchsichtig ist; gehört nur zur Vorschau. */
@Composable
private fun Checkerboard(dark: Boolean) {
    val a = if (dark) Color(0xFF3A3F3D) else Color(0xFFE9ECEA)
    val b = if (dark) Color(0xFF4A504D) else Color(0xFFD7DCD9)
    Canvas(Modifier.fillMaxSize()) {
        drawRect(a)
        val cell = 10.dp.toPx()
        for (row in 0..(size.height / cell).toInt()) for (column in 0..(size.width / cell).toInt()) {
            if ((row + column) % 2 == 0) drawRect(b, Offset(column * cell, row * cell), Size(cell, cell))
        }
    }
}
