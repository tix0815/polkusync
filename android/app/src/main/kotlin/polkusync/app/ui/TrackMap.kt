package polkusync.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import polkusync.app.App
import polkusync.app.MapFeature
import polkusync.app.MapLook
import polkusync.app.MapOverlay
import polkusync.app.TileKey
import polkusync.app.TileSource
import polkusync.app.TileStore
import polkusync.core.Metric
import polkusync.core.Session
import polkusync.core.summitOf
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.atan

/* Karte mit Spur. Projektion: Web-Mercator, die Welt ist das Quadrat 0..1. */

private fun worldX(lon: Double) = (lon + 180.0) / 360.0

private fun worldY(lat: Double): Double {
    val s = sin(Math.toRadians(lat)).coerceIn(-0.9999, 0.9999)
    return 0.5 - ln((1 + s) / (1 - s)) / (4 * PI)
}

private fun latitude(worldY: Double): Double = Math.toDegrees(atan(sinh(PI * (1 - 2 * worldY))))

/** Die Fixe einer Aufzeichnung in Weltkoordinaten. */
class Projected(lat: DoubleArray, lon: DoubleArray) {
    constructor(session: Session) : this(session.fixes.lat, session.fixes.lon)

    val x = DoubleArray(lon.size) { worldX(lon[it]) }
    val y = DoubleArray(lat.size) { worldY(lat[it]) }
    val minX = x.minOrNull() ?: 0.5
    val maxX = x.maxOrNull() ?: 0.5
    val minY = y.minOrNull() ?: 0.5
    val maxY = y.maxOrNull() ?: 0.5
}

const val MIN_ZOOM = 1.0
const val MAX_ZOOM = 22.0

@Stable
class MapCamera {
    var centerX by mutableDoubleStateOf(0.5)
    var centerY by mutableDoubleStateOf(0.5)

    /** Die Welt ist 256 * 2^zoom Bildschirmpixel breit. */
    var zoom by mutableDoubleStateOf(2.0)
    var fitted = false

    /** Worauf [fitted] = false die Karte einpasst; null: die ganze Spur. */
    var target: Projected? = null

    /** Größe der Karte, vom Zeichnen gesetzt. */
    var width = 0f
    var height = 0f

    /** Schiebt die Karte nach, wenn dieser Ort dem Rand zu nahe kommt. */
    fun follow(lat: Double, lon: Double) {
        if (!fitted || width <= 0f || height <= 0f) return
        val dx = (worldX(lon) - centerX) * scale
        val dy = (worldY(lat) - centerY) * scale
        val roomX = width * 0.32
        val roomY = height * 0.32
        if (abs(dx) > roomX) centerX = (centerX + (dx - dx.coerceIn(-roomX, roomX)) / scale).coerceIn(0.0, 1.0)
        if (abs(dy) > roomY) centerY = (centerY + (dy - dy.coerceIn(-roomY, roomY)) / scale).coerceIn(0.0, 1.0)
    }

    val scale: Double get() = 256.0 * 2.0.pow(zoom)

    fun fit(track: Projected, width: Float, height: Float, padding: Float) =
        fit(track.minX, track.maxX, track.minY, track.maxY, width, height, padding)

    fun fit(minX: Double, maxX: Double, minY: Double, maxY: Double, width: Float, height: Float, padding: Float) {
        val w = max(maxX - minX, 1e-7)
        val h = max(maxY - minY, 1e-7)
        val usableW = max(width - 2 * padding, 32f)
        val usableH = max(height - 2 * padding, 32f)
        zoom = min(log2(usableW / (w * 256.0)), log2(usableH / (h * 256.0))).coerceIn(MIN_ZOOM, 19.5)
        centerX = (minX + maxX) / 2
        centerY = (minY + maxY) / 2
        fitted = true
    }

    fun pan(dx: Float, dy: Float) {
        centerX = (centerX - dx / scale).coerceIn(0.0, 1.0)
        centerY = (centerY - dy / scale).coerceIn(0.0, 1.0)
    }

    /** Zoomt so, dass der Punkt unter dem Finger liegen bleibt. */
    fun zoomBy(factor: Float, focus: Offset, size: Size) {
        val before = scale
        val worldFx = centerX + (focus.x - size.width / 2) / before
        val worldFy = centerY + (focus.y - size.height / 2) / before
        zoom = (zoom + log2(factor.toDouble())).coerceIn(MIN_ZOOM, MAX_ZOOM)
        val after = scale
        centerX = (worldFx - (focus.x - size.width / 2) / after).coerceIn(0.0, 1.0)
        centerY = (worldFy - (focus.y - size.height / 2) / after).coerceIn(0.0, 1.0)
    }
}

/** Je Fix die Stufe (0..stufen-1) seiner Messgröße, -1 ohne Wert; dazu der Wertebereich. */
class TrackColoring(val metric: Metric, val levels: IntArray, val low: Double, val high: Double)

fun trackColoring(session: Session, metric: Metric, steps: Int): TrackColoring? {
    val n = session.fixes.size
    val values = DoubleArray(n) { session.valueAt(metric, session.fixes.timeMs[it]) ?: Double.NaN }
    val present = values.filter { !it.isNaN() }.sorted()
    if (present.size < 2) return null
    // Ausreißer sollen die Skala nicht stauchen: 2. bis 98. Perzentil.
    val low = present[(present.size * 0.02).toInt()]
    val high = present[min(present.size - 1, (present.size * 0.98).toInt())]
    val span = max(high - low, 1e-9)
    val levels = IntArray(n) {
        val v = values[it]
        if (v.isNaN()) -1 else (((v - low) / span) * steps).toInt().coerceIn(0, steps - 1)
    }
    return TrackColoring(metric, levels, low, high)
}

private val TRACK = Color(0xFF257DE0)
private val TRACK_FADED = Color(0xFF7FA3CC)
private val NO_VALUE = Color(0xFF8A8A8A)

/** Eine Etappe in der gemeinsamen Spur einer Tour: ab welchem Fix, in welcher Farbe, mit welcher Nummer. */
class StageMark(val firstFix: Int, val color: Color, val label: String)

@Composable
fun TrackMap(
    session: Session,
    track: Projected,
    camera: MapCamera,
    look: MapLook,
    coloring: TrackColoring?,
    cursorMs: Long?,
    /** Zeitbereich, den das Diagramm gerade zeigt; der Rest der Spur tritt zurück. */
    focus: LongRange?,
    onPick: (Long) -> Unit,
    modifier: Modifier = Modifier,
    /** Die Etappen einer Tour; leer bei einer einzelnen Aufzeichnung. */
    stages: List<StageMark> = emptyList(),
) {
    val style = look.style
    val kmMarks = look.shows(MapFeature.KM)
    val marks = remember(session, kmMarks) { if (kmMarks) kilometerMarks(session) else emptyList() }
    val summit = remember(session) {
        summitOf(session)?.let { (time, height) -> session.positionAt(time)?.let { MapMark(worldX(it.second), worldY(it.first), "${number(height)} m") } }
    }
    val stageOf = remember(session, stages) {
        if (stages.isEmpty()) null else IntArray(session.fixes.size).also { of ->
            for ((k, stage) in stages.withIndex()) of.fill(k, stage.firstFix, stages.getOrNull(k + 1)?.firstFix ?: of.size)
        }
    }
    val tiles = App.instance.tiles
    val generation by tiles.generation.collectAsState()
    val viz = LocalViz.current
    val measurer = rememberTextMeasurer()
    val pick by rememberUpdatedState(onPick)
    val ground = if (style.url == null) viz.surface else Color(0xFFE8E6E1)
    val casing = if (style.url == null && viz.dark) Color(0xFF000000) else Color.White
    val ink = if (style.url == null && viz.dark) viz.text else Color(0xFF191919)

    Box(modifier.clipToBounds()) {
    Canvas(
        Modifier.fillMaxSize().graphicsLayer()
            .pointerInput(track) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    if (zoom != 1f) camera.zoomBy(zoom, centroid, Size(size.width.toFloat(), size.height.toFloat()))
                    camera.pan(pan.x, pan.y)
                }
            }
            .pointerInput(track) {
                detectTapGestures(
                    onDoubleTap = { camera.zoomBy(2f, it, Size(size.width.toFloat(), size.height.toFloat())) },
                    onTap = { tap ->
                        // Nächster Fix unter dem Finger wird zur Cursor-Position.
                        val scale = camera.scale
                        val left = camera.centerX * scale - size.width / 2
                        val top = camera.centerY * scale - size.height / 2
                        var best = -1
                        var bestDistance = (32.dp.toPx()).let { it * it }
                        for (i in track.x.indices) {
                            val dx = (track.x[i] * scale - left).toFloat() - tap.x
                            val dy = (track.y[i] * scale - top).toFloat() - tap.y
                            val d = dx * dx + dy * dy
                            if (d < bestDistance) {
                                bestDistance = d
                                best = i
                            }
                        }
                        if (best >= 0) pick(session.fixes.timeMs[best])
                    },
                )
            },
    ) {
        camera.width = size.width
        camera.height = size.height
        if (!camera.fitted && track.x.isNotEmpty()) camera.fit(camera.target ?: track, size.width, size.height, 36.dp.toPx())
        if (generation < 0) return@Canvas // gelesen, damit neu gezeichnet wird, sobald eine Kachel eintrifft
        val scale = camera.scale
        val left = camera.centerX * scale - size.width / 2
        val top = camera.centerY * scale - size.height / 2
        drawRect(ground)
        drawMap(tiles, look, camera.zoom, scale, left, top)

        fun sx(i: Int) = (track.x[i] * scale - left).toFloat()
        fun sy(i: Int) = (track.y[i] * scale - top).toFloat()

        val n = track.x.size
        if (n == 0) return@Canvas
        val starts = session.fixes.segmentStarts
        val width = 4.dp.toPx()
        val lineStyle = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val casingStyle = Stroke(width + 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)

        val showTrack = look.shows(MapFeature.TRACK)

        // Verbindung über eine Pause hinweg: dünn und grau, damit man sieht, dass dort nichts aufgezeichnet ist.
        if (showTrack) for (s in 1 until starts.size) {
            val i = starts[s]
            if (stageOf != null && stageOf[i] != stageOf[i - 1]) continue // zwischen zwei Etappen liegt kein Weg der Tour
            drawLine(NO_VALUE, Offset(sx(i - 1), sy(i - 1)), Offset(sx(i), sy(i)), strokeWidth = 1.5.dp.toPx())
        }

        // Wegstücke: aufeinanderfolgende Fixe gleicher Farbe und im selben Abschnitt.
        fun colorOf(i: Int): Color {
            val inFocus = focus == null || session.fixes.timeMs[i] in focus
            return when {
                coloring == null && stageOf != null -> stages[stageOf[i]].color.let { if (inFocus) it else it.copy(alpha = 0.45f) }
                coloring == null -> if (inFocus) TRACK else TRACK_FADED
                coloring.levels[i] < 0 -> NO_VALUE
                else -> viz.ramp[coloring.levels[i]].let { if (inFocus) it else it.copy(alpha = 0.45f) }
            }
        }

        val startSet = BooleanArray(n).also { for (s in starts) if (s < n) it[s] = true }
        val whole = Path()
        var lastX = Float.NaN
        var lastY = Float.NaN
        for (i in 0 until n) {
            val x = sx(i)
            val y = sy(i)
            if (startSet[i] || lastX.isNaN()) {
                whole.moveTo(x, y)
            } else if (abs(x - lastX) + abs(y - lastY) >= 0.75f || i == n - 1 || (i + 1 < n && startSet[i + 1])) {
                whole.lineTo(x, y)
            } else {
                continue
            }
            lastX = x
            lastY = y
        }
        if (showTrack) drawPath(whole, casing, style = casingStyle)

        var run = Path()
        var runColor = colorOf(0)
        var open = false
        lastX = Float.NaN
        lastY = Float.NaN
        if (showTrack) for (i in 0 until n) {
            val x = sx(i)
            val y = sy(i)
            val color = colorOf(i)
            if (startSet[i] || !open) {
                if (open) drawPath(run, runColor, style = lineStyle)
                run = Path().apply { moveTo(x, y) }
                runColor = color
                open = true
            } else if (color != runColor) {
                run.lineTo(x, y)
                drawPath(run, runColor, style = lineStyle)
                run = Path().apply { moveTo(x, y) }
                runColor = color
            } else if (abs(x - lastX) + abs(y - lastY) >= 0.75f || i == n - 1 || (i + 1 < n && startSet[i + 1])) {
                run.lineTo(x, y)
            } else {
                continue
            }
            lastX = x
            lastY = y
        }
        if (open) drawPath(run, runColor, style = lineStyle)

        // Weit hineingezoomt: jeder einzelne Fix als Punkt.
        if (look.shows(MapFeature.POINTS) && camera.zoom >= 17.5) {
            val r = 2.5.dp.toPx()
            for (i in 0 until n) {
                val x = sx(i)
                val y = sy(i)
                if (x < -r || y < -r || x > size.width + r || y > size.height + r) continue
                drawCircle(casing, r + 1.5.dp.toPx(), Offset(x, y))
                drawCircle(ink, r, Offset(x, y))
            }
        }

        // Start: heller Ring. Ziel: gefüllter Punkt.
        if (look.shows(MapFeature.ENDS)) {
            val marker = 6.dp.toPx()
            drawCircle(ink, marker + 2.dp.toPx(), Offset(sx(0), sy(0)))
            drawCircle(casing, marker - 1.dp.toPx(), Offset(sx(0), sy(0)))
            drawCircle(casing, marker + 2.dp.toPx(), Offset(sx(n - 1), sy(n - 1)))
            drawCircle(ink, marker, Offset(sx(n - 1), sy(n - 1)))
        }

        // Kilometermarken; zu dicht beieinander liegende werden ausgelassen.
        if (marks.isNotEmpty()) {
            val markStyle = TextStyle(fontSize = 10.sp, color = ink)
            val gap = 26.dp.toPx()
            var lastAt: Offset? = null
            for (mark in marks) {
                val at = Offset((mark.x * scale - left).toFloat(), (mark.y * scale - top).toFloat())
                val previous = lastAt
                if (previous != null && abs(at.x - previous.x) + abs(at.y - previous.y) < gap) continue
                lastAt = at
                if (at.x < -gap || at.y < -gap || at.x > size.width + gap || at.y > size.height + gap) continue
                val text = measurer.measure(mark.label, markStyle)
                val r = max(8.dp.toPx(), text.size.width / 2f + 3.dp.toPx())
                drawCircle(ink, r + 1.dp.toPx(), at)
                drawCircle(casing, r, at)
                drawText(text, topLeft = Offset(at.x - text.size.width / 2f, at.y - text.size.height / 2f))
            }
        }

        if (summit != null && look.shows(MapFeature.SUMMIT)) {
            val at = Offset((summit.x * scale - left).toFloat(), (summit.y * scale - top).toFloat())
            val half = 8.dp.toPx()
            val triangle = Path().apply {
                moveTo(at.x, at.y - half * 1.1f); lineTo(at.x + half, at.y + half * 0.7f); lineTo(at.x - half, at.y + half * 0.7f); close()
            }
            drawPath(triangle, casing, style = Stroke(4.dp.toPx(), join = StrokeJoin.Round))
            drawPath(triangle, ink)
            val text = measurer.measure(summit.label, TextStyle(fontSize = 11.sp, color = ink))
            // Rechts am Rand liegen die Knöpfe der Karte: dort steht die Höhe links vom Zeichen.
            val room = half + 7.dp.toPx()
            val corner = Offset(if (at.x > size.width * 0.66f) at.x - room - text.size.width else at.x + room, at.y - text.size.height / 2f)
            drawRoundRect(
                casing.copy(alpha = 0.85f), Offset(corner.x - 3.dp.toPx(), corner.y), Size(text.size.width + 6.dp.toPx(), text.size.height.toFloat()),
                androidx.compose.ui.geometry.CornerRadius(4.dp.toPx()),
            )
            drawText(text, topLeft = corner)
        }

        // Nummern der Etappen zuletzt: so überdeckt sie nichts.
        if (stages.isNotEmpty() && look.shows(MapFeature.ENDS)) {
            drawStageNumbers(measurer, stages.map { Triple(Offset(sx(it.firstFix), sy(it.firstFix)), it.color, it.label) }, casing)
        }

        if (look.shows(MapFeature.SCALE)) drawScaleBar(measurer, latitude(camera.centerY), scale, ink, casing)
    }

    // Der Cursor auf einer eigenen Ebene: Beim Ziehen im Diagramm wird nicht jedes Mal die ganze Spur neu gezeichnet.
    val cursor = cursorMs?.let { session.positionAt(it) }
    Canvas(Modifier.fillMaxSize()) {
        val (lat, lon) = cursor ?: return@Canvas
        val scale = camera.scale
        val at = Offset(((worldX(lon) - camera.centerX) * scale + size.width / 2).toFloat(), ((worldY(lat) - camera.centerY) * scale + size.height / 2).toFloat())
        drawCircle(Color(0x33000000), 13.dp.toPx(), at)
        drawCircle(Color.White, 9.dp.toPx(), at)
        drawCircle(Color(0xFFEC4647), 6.5.dp.toPx(), at)
    }
    }
}

/** Nummern am Anfang jeder Etappe. Beginnen zwei am selben Ort, rückt die spätere nach rechts daneben. */
private fun DrawScope.drawStageNumbers(measurer: TextMeasurer, stages: List<Triple<Offset, Color, String>>, casing: Color) {
    val style = TextStyle(fontSize = 11.sp, color = Color.White, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
    val placed = ArrayList<Offset>()
    for ((start, color, label) in stages) {
        val text = measurer.measure(label, style)
        val r = max(10.dp.toPx(), text.size.width / 2f + 4.dp.toPx())
        var at = start
        while (placed.any { abs(it.x - at.x) < 2 * r && abs(it.y - at.y) < 2 * r }) at = Offset(at.x + 2 * r + 2.dp.toPx(), at.y)
        placed.add(at)
        drawCircle(casing, r + 2.dp.toPx(), at)
        drawCircle(color, r, at)
        drawText(text, topLeft = Offset(at.x - text.size.width / 2f, at.y - text.size.height / 2f))
    }
}

/**
 * Die Kachelstufe für einen Kamerazoom. Kacheln sind für 160 dpi gezeichnet; auf dichten
 * Bildschirmen werden sie vergrößert, damit Beschriftungen lesbar bleiben. Der Detailgrad
 * verschiebt die Stufe: +1 nimmt die nächstfeinere Karte (viermal so viele Kacheln, halb
 * so große Schrift), -1 die nächstgröbere.
 */
fun tileLevel(zoom: Double, density: Float, detail: Int, maxZoom: Int): Int {
    val enlarge = max(1.0, density * 0.62)
    return (zoom - log2(enlarge) + detail).roundToInt().coerceIn(0, maxZoom)
}

/**
 * Zeichnet Grundkarte und Überlagerungen und meldet dem Speicher, was noch fehlt.
 * Der Detailgrad über der Regel gilt nur für die Grundkarte: Die Routen-Ebenen bleiben auf der
 * Regelstufe, damit ihre Zeichen lesbar bleiben und ihr Server nicht die vierfache Last bekommt.
 */
private fun DrawScope.drawMap(tiles: TileStore, look: MapLook, zoom: Double, scale: Double, left: Double, top: Double) {
    val missing = ArrayList<TileKey>()
    var visible = 0
    for (source in look.sources) {
        val detail = if (source is MapOverlay) min(look.detail, 0) else look.detail
        var level = tileLevel(zoom, density, detail, source.maxZoom)
        // Passen so viele Kacheln nicht in den Speicher, eine Stufe gröber: lieber unscharf als endloses Nachladen.
        val room = max(TileStore.MAX_VISIBLE - visible, 24)
        while (level > 0 && tilesOnScreen(level, scale) > room) level--
        visible += drawTiles(tiles, source, level, scale, left, top, missing)
    }
    tiles.want(missing, visible)
}

private fun DrawScope.tilesOnScreen(level: Int, scale: Double): Int {
    val tileSize = scale / (1 shl level)
    return (floor(size.width / tileSize).toInt() + 2) * (floor(size.height / tileSize).toInt() + 2)
}

/** Zeichnet die Kacheln einer Quelle, hängt die fehlenden an (nächste zur Bildmitte zuerst) und gibt zurück, wie viele zu sehen sind. */
private fun DrawScope.drawTiles(
    tiles: TileStore, source: TileSource, z: Int, scale: Double, left: Double, top: Double, missing: MutableList<TileKey>,
): Int {
    val count = 1 shl z
    val tileSize = scale / count
    val x0 = floor(left / tileSize).toInt().coerceIn(0, count - 1)
    val x1 = floor((left + size.width) / tileSize).toInt().coerceIn(0, count - 1)
    val y0 = floor(top / tileSize).toInt().coerceIn(0, count - 1)
    val y1 = floor((top + size.height) / tileSize).toInt().coerceIn(0, count - 1)
    val centerTileX = (left + size.width / 2) / tileSize
    val centerTileY = (top + size.height / 2) / tileSize
    val wanted = ArrayList<TileKey>()
    for (ty in y0..y1) {
        for (tx in x0..x1) {
            val key = TileKey(source, z, tx, ty)
            val l = (tx * tileSize - left).roundToInt()
            val t = (ty * tileSize - top).roundToInt()
            val r = ((tx + 1) * tileSize - left).roundToInt()
            val b = ((ty + 1) * tileSize - top).roundToInt()
            val image = tiles.cached(key)
            if (image != null) {
                drawImage(
                    image, srcOffset = IntOffset.Zero, srcSize = IntSize(image.width, image.height),
                    dstOffset = IntOffset(l, t), dstSize = IntSize(r - l, b - t), filterQuality = FilterQuality.Medium,
                )
                continue
            }
            wanted.add(key)
            // Solange die Kachel fehlt: den passenden Ausschnitt einer gröberen zeigen, falls eine da ist.
            for (up in 1..5) {
                if (z - up < 0) break
                val parent = tiles.cached(TileKey(source, z - up, tx shr up, ty shr up)) ?: continue
                val parts = 1 shl up
                val w = parent.width / parts
                val h = parent.height / parts
                if (w < 1 || h < 1) break
                drawImage(
                    parent,
                    srcOffset = IntOffset((tx and (parts - 1)) * w, (ty and (parts - 1)) * h), srcSize = IntSize(w, h),
                    dstOffset = IntOffset(l, t), dstSize = IntSize(r - l, b - t), filterQuality = FilterQuality.Low,
                )
                break
            }
        }
    }
    wanted.sortBy { abs(it.x + 0.5 - centerTileX) + abs(it.y + 0.5 - centerTileY) }
    missing.addAll(wanted)
    return (x1 - x0 + 1) * (y1 - y0 + 1)
}

private fun DrawScope.drawScaleBar(measurer: TextMeasurer, latitude: Double, scale: Double, ink: Color, casing: Color) {
    val metersPerPixel = cos(Math.toRadians(latitude)) * 40_075_016.686 / scale
    val target = metersPerPixel * 110.dp.toPx()
    var length = 10.0.pow(floor(kotlin.math.log10(target)))
    length = when {
        target / length >= 5 -> length * 5
        target / length >= 2 -> length * 2
        else -> length
    }
    val px = (length / metersPerPixel).toFloat()
    val x = 14.dp.toPx()
    val y = size.height - 14.dp.toPx()
    val label = if (length >= 1000) "${number(length / 1000)} km" else "${number(length)} m"
    val text = measurer.measure(label, TextStyle(fontSize = 11.sp, color = ink))
    drawRect(casing.copy(alpha = 0.8f), Offset(x - 4.dp.toPx(), y - text.size.height - 6.dp.toPx()), Size(px + 8.dp.toPx(), text.size.height + 12.dp.toPx()))
    drawText(text, topLeft = Offset(x, y - text.size.height - 4.dp.toPx()))
    drawLine(ink, Offset(x, y), Offset(x + px, y), strokeWidth = 2.dp.toPx())
    drawLine(ink, Offset(x, y - 4.dp.toPx()), Offset(x, y), strokeWidth = 2.dp.toPx())
    drawLine(ink, Offset(x + px, y - 4.dp.toPx()), Offset(x + px, y), strokeWidth = 2.dp.toPx())
}

private class MapMark(val x: Double, val y: Double, val label: String)

/** Marken bei vollen Kilometern; der Abstand wächst mit der Länge, damit es höchstens etwa 40 werden. */
private fun kilometerMarks(session: Session): List<MapMark> {
    val total = session.distance?.values?.lastOrNull() ?: session.fixes.along.lastOrNull() ?: return emptyList()
    val step = listOf(1, 2, 5, 10, 20, 50, 100).firstOrNull { total / 1000 / it <= 40 } ?: 200
    val out = ArrayList<MapMark>()
    var km = step
    while (km * 1000.0 <= total) {
        val time = session.timeAtDistance(km * 1000.0)
        val position = time?.let { session.positionAt(it) }
        if (position != null) out.add(MapMark(worldX(position.second), worldY(position.first), "$km"))
        km += step
    }
    return out
}

/** Farben für die Tage einer Tour, in fester Reihenfolge; dieselben wie im KML-Export. */
val STAGE_COLORS = listOf(0xFF257DE0, 0xFFF47230, 0xFF00B894, 0xFFF2A600, 0xFFEE7FAC, 0xFF008A17, 0xFF6A4CE2, 0xFFEC4647).map { Color(it) }

/** Eine Etappe auf der Tour-Karte. */
class TourLine(val track: Projected, val segmentStarts: IntArray, val color: Color, val label: String)

/** Karte mit mehreren Spuren: jede in ihrer Farbe, am Anfang jeder Spur ihre Nummer. */
@Composable
fun TourMap(lines: List<TourLine>, camera: MapCamera, look: MapLook, modifier: Modifier = Modifier) {
    val style = look.style
    val tiles = App.instance.tiles
    val generation by tiles.generation.collectAsState()
    val viz = LocalViz.current
    val measurer = rememberTextMeasurer()
    val ground = if (style.url == null) viz.surface else Color(0xFFE8E6E1)
    val casing = if (style.url == null && viz.dark) Color(0xFF000000) else Color.White
    val ink = if (style.url == null && viz.dark) viz.text else Color(0xFF191919)

    Canvas(
        modifier
            .clipToBounds()
            .pointerInput(lines) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    if (zoom != 1f) camera.zoomBy(zoom, centroid, Size(size.width.toFloat(), size.height.toFloat()))
                    camera.pan(pan.x, pan.y)
                }
            }
            .pointerInput(lines) {
                detectTapGestures(onDoubleTap = { camera.zoomBy(2f, it, Size(size.width.toFloat(), size.height.toFloat())) })
            },
    ) {
        val drawn = lines.filter { it.track.x.isNotEmpty() }
        if (!camera.fitted && drawn.isNotEmpty()) {
            camera.fit(
                drawn.minOf { it.track.minX }, drawn.maxOf { it.track.maxX }, drawn.minOf { it.track.minY }, drawn.maxOf { it.track.maxY },
                size.width, size.height, 40.dp.toPx(),
            )
        }
        if (generation < 0) return@Canvas // gelesen, damit neu gezeichnet wird, sobald eine Kachel eintrifft
        val scale = camera.scale
        val left = camera.centerX * scale - size.width / 2
        val top = camera.centerY * scale - size.height / 2
        drawRect(ground)
        drawMap(tiles, look, camera.zoom, scale, left, top)

        val width = 4.dp.toPx()
        val lineStyle = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val casingStyle = Stroke(width + 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        if (look.shows(MapFeature.TRACK)) for (line in drawn) {
            val n = line.track.x.size
            val starts = BooleanArray(n).also { for (s in line.segmentStarts) if (s < n) it[s] = true }
            val path = Path()
            var lastX = Float.NaN
            var lastY = Float.NaN
            for (i in 0 until n) {
                val x = (line.track.x[i] * scale - left).toFloat()
                val y = (line.track.y[i] * scale - top).toFloat()
                if (starts[i] || lastX.isNaN()) {
                    path.moveTo(x, y)
                } else if (abs(x - lastX) + abs(y - lastY) >= 0.75f || i == n - 1 || (i + 1 < n && starts[i + 1])) {
                    path.lineTo(x, y)
                } else {
                    continue
                }
                lastX = x
                lastY = y
            }
            drawPath(path, casing, style = casingStyle)
            drawPath(path, line.color, style = lineStyle)
        }
        // Das Ziel der letzten Etappe zuerst, die Nummern zuletzt: so überdeckt nichts eine Nummer.
        val ends = look.shows(MapFeature.ENDS)
        if (ends) drawn.lastOrNull()?.let { line ->
            val n = line.track.x.size
            val at = Offset((line.track.x[n - 1] * scale - left).toFloat(), (line.track.y[n - 1] * scale - top).toFloat())
            drawCircle(casing, 8.dp.toPx(), at)
            drawCircle(ink, 6.dp.toPx(), at)
        }
        if (ends) {
            drawStageNumbers(
                measurer,
                drawn.map { Triple(Offset((it.track.x[0] * scale - left).toFloat(), (it.track.y[0] * scale - top).toFloat()), it.color, it.label) },
                casing,
            )
        }
        if (look.shows(MapFeature.SCALE)) drawScaleBar(measurer, latitude(camera.centerY), scale, ink, casing)
    }
}
