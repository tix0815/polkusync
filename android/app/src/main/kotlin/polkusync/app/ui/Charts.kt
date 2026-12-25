package polkusync.app.ui

import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import polkusync.core.tr
import polkusync.core.Metric
import polkusync.core.RangeStats
import polkusync.core.Session
import polkusync.core.limitSlope
import polkusync.core.speedReference
import polkusync.core.standstills
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/* Verlaufsdiagramme: eine Messgröße je Feld, alle über derselben x-Achse und mit gemeinsamem Cursor. */

enum class Axis(private val de: String, private val en: String) {
    DISTANCE("Distanz", "Distance"),
    TIME("Zeit", "Time"),
    ;

    val label: String get() = tr(de, en)
}

/** Sichtbarer Ausschnitt der x-Achse: Meter bzw. Sekunden seit dem Start. */
data class Window(val from: Float, val to: Float) {
    val span: Float get() = to - from
}

/** Eine Messreihe über der gewählten x-Achse. gap[i]: keine Linie vom Vorgänger zu i. */
class PlotData(val x: FloatArray, val y: FloatArray, val gap: BooleanArray)

/** Länger als so viele Sekunden ohne Messwert: die Linie wird unterbrochen statt durchgezogen. */
private const val GAP_SECONDS = 30

/**
 * So viel Breite bekommt eine Flanke über die ganze Höhe mindestens, wenn das Tempo bereinigt
 * gezeichnet wird: Die Steigungsgrenze gilt im Bild, nicht in Sekunden oder Metern.
 */
private val FLANK_WIDTH = 6.dp

/**
 * [withoutStandstill]: Werte von genau 0 fallen weg (Tempo im Stand, core/SpeedCurve.kt). Über
 * der Zeit ist die Linie dort unterbrochen, über der Strecke läuft sie durch: Der Stand hat dort
 * keine Ausdehnung.
 */
fun plotData(session: Session, metric: Metric, axis: Axis, withoutStandstill: Boolean = false): PlotData {
    val series = session.channels[metric] ?: return PlotData(FloatArray(0), FloatArray(0), BooleanArray(0))
    val xs = ArrayList<Float>(series.size)
    val ys = ArrayList<Float>(series.size)
    val gaps = ArrayList<Boolean>(series.size)
    var lastTime = Long.MIN_VALUE
    var stood = false
    for (i in 0 until series.size) {
        val time = series.times[i]
        if (withoutStandstill && series.values[i] == 0.0) {
            stood = true
            continue
        }
        val x = when (axis) {
            Axis.TIME -> (time - session.startMs) / 1000f
            // Über der Strecke haben Pausen keine Ausdehnung; Werte daraus fallen weg.
            Axis.DISTANCE -> if (session.isPaused(time)) continue else (session.distanceAt(time) ?: continue).toFloat()
        }
        xs.add(x)
        ys.add(series.values[i].toFloat())
        gaps.add(lastTime == Long.MIN_VALUE || time - lastTime > GAP_SECONDS * 1000L || (stood && axis == Axis.TIME))
        lastTime = time
        stood = false
    }
    return PlotData(xs.toFloatArray(), ys.toFloatArray(), gaps.toBooleanArray())
}

/** Die Linie mit begrenzter Steigung; bleibt die Grenze gleich (Verschieben ohne Zoomen), wird nicht neu gerechnet. */
private class SlopeLimited(private val data: PlotData) {
    private var limit = Float.NaN
    private var values = data.y

    fun at(maxPerX: Float): FloatArray {
        if (maxPerX != limit) {
            limit = maxPerX
            values = limitSlope(data.x, data.y, maxPerX)
        }
        return values
    }
}

/** Der Wert der gezeichneten Linie an der Stelle [x]; null in einer Lücke und außerhalb. */
private fun lineAt(data: PlotData, y: FloatArray, x: Float): Float? {
    val next = firstIndexAtOrAfter(data.x, x)
    if (next >= data.x.size) return null
    if (data.x[next] == x) return y[next]
    if (next == 0 || data.gap[next]) return null
    val width = data.x[next] - data.x[next - 1]
    return if (width <= 0f) y[next] else y[next - 1] + (y[next] - y[next - 1]) * (x - data.x[next - 1]) / width
}

/** Glatte Schrittweite (1, 2, 5 mal Zehnerpotenz), sodass höchstens [maxTicks] Marken in den Bereich fallen. */
internal fun niceStep(span: Double, maxTicks: Int): Double {
    if (span <= 0) return 1.0
    val raw = span / maxTicks
    val power = 10.0.pow(floor(log10(raw)))
    val unit = raw / power
    return power * when {
        unit <= 1 -> 1.0
        unit <= 2 -> 2.0
        unit <= 5 -> 5.0
        else -> 10.0
    }
}

private val TIME_STEPS = intArrayOf(10, 30, 60, 120, 300, 600, 900, 1800, 3600, 7200, 14400, 28800)

private fun timeStep(span: Float, maxTicks: Int): Int = TIME_STEPS.firstOrNull { span / it <= maxTicks } ?: 86400

private fun timeLabel(seconds: Float): String {
    val total = seconds.toInt()
    return if (total % 60 == 0) String.format(java.util.Locale.ROOT, "%d:%02d", total / 3600, total % 3600 / 60) else duration(seconds.toDouble())
}

private fun firstIndexAtOrAfter(x: FloatArray, value: Float): Int {
    var low = 0
    var high = x.size
    while (low < high) {
        val mid = (low + high) ushr 1
        if (x[mid] < value) low = mid + 1 else high = mid
    }
    return low
}

/** Der Maßstab, in dem ein Feld zuletzt gezeichnet wurde; der Cursor darüber braucht ihn. */
private class ChartFrame {
    var low = 0f
    var high = 1f
    var values: FloatArray? = null
}

@Composable
fun ChartStack(
    session: Session,
    axis: Axis,
    metrics: List<Metric>,
    full: Window,
    window: Window,
    /** Kennzahlen des sichtbaren Ausschnitts, für die Kopfzeile jedes Feldes. */
    rangeStats: RangeStats?,
    cursorMs: Long?,
    onCursor: (Long?) -> Unit,
    onWindow: (Window) -> Unit,
    modifier: Modifier = Modifier,
    /** Das Tempo bereinigt zeichnen: ohne Stand und mit begrenzter Steigung (core/SpeedCurve.kt). */
    smoothSpeed: Boolean = false,
    /** Zeiten, an denen eine neue Etappe beginnt: dort steht eine senkrechte Linie. */
    boundaries: List<Long> = emptyList(),
) {
    val viz = LocalViz.current
    val measurer = rememberTextMeasurer()
    val currentWindow by rememberUpdatedState(window)
    val currentFull by rememberUpdatedState(full)
    val setCursor by rememberUpdatedState(onCursor)
    val setWindow by rememberUpdatedState(onWindow)

    fun timeAt(x: Float): Long? = when (axis) {
        Axis.TIME -> session.startMs + (x * 1000).toLong()
        Axis.DISTANCE -> session.timeAtDistance(x.toDouble())
    }

    val cursorX: Float? = cursorMs?.let {
        when (axis) {
            Axis.TIME -> (it - session.startMs) / 1000f
            Axis.DISTANCE -> session.distanceAt(it)?.toFloat()
        }
    }

    Column(
        modifier.pointerInput(session, axis) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val slop = viewConfiguration.touchSlop
                var mode = 0 // 0 offen, 1 Cursor ziehen, 2 Zoomen, 3 senkrecht (gehört dem Rollen der Seite)
                fun xOf(px: Float): Float = currentWindow.from + (px / size.width).coerceIn(0f, 1f) * currentWindow.span
                while (true) {
                    val event = awaitPointerEvent()
                    val pressed = event.changes.filter { it.pressed }
                    if (pressed.isEmpty()) {
                        if (mode == 0) setCursor(timeAt(xOf(down.position.x)))
                        break
                    }
                    if (pressed.size >= 2) {
                        mode = 2
                        val zoom = event.calculateZoom()
                        val pan = event.calculatePan()
                        val centroid = event.calculateCentroid(useCurrent = true)
                        val w = currentWindow
                        val f = currentFull
                        val anchor = w.from + (centroid.x / size.width).coerceIn(0f, 1f) * w.span
                        val minSpan = f.span / 200f
                        val span = (w.span / zoom).coerceIn(minSpan, f.span)
                        var from = anchor - (anchor - w.from) * (span / w.span) - pan.x / size.width * span
                        from = from.coerceIn(f.from, f.to - span)
                        setWindow(Window(from, from + span))
                        event.changes.forEach { it.consume() }
                    } else if (mode == 0) {
                        val delta = pressed[0].position - down.position
                        if (abs(delta.x) > slop && abs(delta.x) > abs(delta.y)) mode = 1 else if (abs(delta.y) > slop) mode = 3
                    }
                    if (mode == 1 && pressed.size == 1) {
                        setCursor(timeAt(xOf(pressed[0].position.x)))
                        pressed[0].consume()
                    }
                }
            }
        },
    ) {
        for (metric in metrics) {
            val smooth = smoothSpeed && metric == Metric.SPEED
            val data = remember(session, metric, axis, smooth) { plotData(session, metric, axis, withoutStandstill = smooth) }
            val limited = remember(data) { SlopeLimited(data) }
            val reference = remember(data) { if (smooth) speedReference(data.y) else 0f }
            val stops = remember(session, smooth, axis) {
                if (smooth && axis == Axis.TIME) session.channels[Metric.SPEED]?.let { standstills(it) } ?: emptyList() else emptyList()
            }
            val color = viz.color(metric)
            val atCursor = cursorMs?.let { session.valueAt(metric, it) }
            val stats = rangeStats?.metrics?.get(metric)

            Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Canvas(Modifier.width(14.dp).height(10.dp)) {
                    drawLine(color, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
                }
                Spacer(Modifier.width(8.dp))
                Text(metric.label, style = MaterialTheme.typography.labelLarge)
                if (metric.unit.isNotEmpty()) {
                    Text(" ${metric.unit}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.weight(1f))
                if (cursorMs != null) {
                    Text(
                        atCursor?.let { metricValue(metric, it) } ?: "–",
                        style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                    )
                } else if (stats != null) {
                    Text(
                        "Ø ${metricValue(metric, stats.first)} · ${metricValue(metric, stats.second)}–${metricValue(metric, stats.third)}",
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            val frame = remember(data) { ChartFrame() }
            Box(Modifier.fillMaxWidth().height(if (metric == Metric.ALTITUDE) 132.dp else 104.dp)) {
            // Eigene Ebene: Bewegt sich nur der Cursor, wird die Linie nicht neu gezeichnet.
            Canvas(Modifier.fillMaxSize().graphicsLayer()) {
                val w = size.width
                val h = size.height
                val pad = 6.dp.toPx()
                val from = window.from
                val span = max(window.span, 1e-6f)
                // Bereinigtes Tempo: eine Flanke über das zügige Tempo braucht mindestens FLANK_WIDTH.
                val ys = if (smooth && reference > 0f) limited.at(reference / (FLANK_WIDTH.toPx() * span / w)) else data.y

                // Wertebereich des sichtbaren Ausschnitts
                var first = firstIndexAtOrAfter(data.x, from)
                var last = firstIndexAtOrAfter(data.x, window.to)
                first = max(0, first - 1)
                last = min(data.x.size - 1, last)
                var lo = Float.MAX_VALUE
                var hi = -Float.MAX_VALUE
                for (i in first..last) {
                    lo = min(lo, ys[i])
                    hi = max(hi, ys[i])
                }
                if (first > last || lo > hi) {
                    lo = 0f; hi = 1f
                }
                val step = niceStep(max((hi - lo).toDouble(), 10.0.pow(-metric.digits) * 4), 3)
                val axisLo = (floor(lo / step) * step).toFloat()
                val axisHi = max((ceil(hi / step) * step).toFloat(), axisLo + step.toFloat())
                frame.low = axisLo
                frame.high = axisHi
                frame.values = ys
                fun px(x: Float) = (x - from) / span * w
                fun py(y: Float) = h - pad - (y - axisLo) / (axisHi - axisLo) * (h - 2 * pad)

                // Pausen: über der Zeit als graues Band
                if (axis == Axis.TIME) {
                    for (pause in session.pauses) {
                        val a = px((pause.startMs - session.startMs) / 1000f).coerceIn(0f, w)
                        val b = px((pause.endMs - session.startMs) / 1000f).coerceIn(0f, w)
                        if (b > a) drawRect(viz.textSecondary.copy(alpha = 0.10f), Offset(a, 0f), Size(b - a, h))
                    }
                }
                // Stand: dort hat die bereinigte Tempo-Linie keine Werte
                for (stop in stops) {
                    val a = px((stop.startMs - session.startMs) / 1000f).coerceIn(0f, w)
                    val b = px((stop.endMs - session.startMs) / 1000f).coerceIn(0f, w)
                    if (b > a) drawRect(color.copy(alpha = 0.10f), Offset(a, 0f), Size(b - a, h))
                }

                for (time in boundaries) {
                    val at = if (axis == Axis.TIME) (time - session.startMs) / 1000f else session.distanceAt(time)?.toFloat() ?: continue
                    if (at > from && at < window.to) drawLine(viz.axis, Offset(px(at), 0f), Offset(px(at), h), strokeWidth = 1.dp.toPx())
                }

                // Gitter; die Achsenwerte kommen zum Schluss über die Linie
                val labelStyle = TextStyle(fontSize = 10.sp, color = viz.textSecondary)
                val ticks = ArrayList<Double>()
                var tick = axisLo.toDouble()
                while (tick <= axisHi + step / 2) {
                    val y = py(tick.toFloat())
                    drawLine(if (tick == axisLo.toDouble()) viz.axis else viz.grid, Offset(0f, y), Offset(w, y), strokeWidth = 1f)
                    if (tick > axisLo) {
                        ticks.add(tick)
                    }
                    tick += step
                }

                // Linie; bei mehr Punkten als Pixeln je Pixelspalte Minimum und Maximum
                if (first <= last) {
                    val line = Path()
                    val area = Path()
                    var open = false
                    var areaStartX = 0f
                    var lastPx = 0f
                    val dense = (last - first) > 2 * w
                    fun close() {
                        if (open && metric == Metric.ALTITUDE) {
                            area.lineTo(lastPx, h)
                            area.lineTo(areaStartX, h)
                            area.close()
                        }
                        open = false
                    }
                    var i = first
                    while (i <= last) {
                        val x = px(data.x[i])
                        if (data.gap[i] && i != first) close()
                        if (!open) {
                            line.moveTo(x, py(ys[i]))
                            area.moveTo(x, py(ys[i]))
                            areaStartX = x
                            open = true
                            lastPx = x
                            i++
                            continue
                        }
                        if (dense) {
                            val column = floor(x)
                            var lowY = ys[i]
                            var highY = ys[i]
                            var j = i
                            while (j + 1 <= last && !data.gap[j + 1] && floor(px(data.x[j + 1])) == column) {
                                j++
                                lowY = min(lowY, ys[j])
                                highY = max(highY, ys[j])
                            }
                            if (j > i) {
                                line.lineTo(x, py(lowY)); line.lineTo(x, py(highY)); line.lineTo(x, py(ys[j]))
                                area.lineTo(x, py(highY))
                            } else {
                                line.lineTo(x, py(ys[i]))
                                area.lineTo(x, py(ys[i]))
                            }
                            i = j + 1
                        } else {
                            line.lineTo(x, py(ys[i]))
                            area.lineTo(x, py(ys[i]))
                            i++
                        }
                        lastPx = x
                    }
                    close()
                    if (metric == Metric.ALTITUDE) drawPath(area, color.copy(alpha = 0.10f))
                    drawPath(line, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                }

                for (value in ticks) {
                    val label = measurer.measure(number(value, if (step < 1) max(metric.digits, 1) else 0), labelStyle)
                    val at = Offset(2.dp.toPx(), py(value.toFloat()) + 2.dp.toPx())
                    drawRect(viz.surface.copy(alpha = 0.75f), at, Size(label.size.width + 4.dp.toPx(), label.size.height.toFloat()))
                    drawText(label, topLeft = Offset(at.x + 2.dp.toPx(), at.y))
                }
            }
            Canvas(Modifier.fillMaxSize()) {
                if (cursorX == null || cursorX < window.from || cursorX > window.to) return@Canvas
                val x = (cursorX - window.from) / max(window.span, 1e-6f) * size.width
                drawLine(viz.textSecondary, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1.dp.toPx())
                // Der Punkt sitzt auf der gezeichneten Linie; die Zahl im Kopf bleibt der Wert des Geräts.
                val dot = (if (smooth) lineAt(data, frame.values ?: data.y, cursorX) else atCursor?.toFloat()) ?: return@Canvas
                val pad = 6.dp.toPx()
                val y = size.height - pad - (dot - frame.low) / (frame.high - frame.low) * (size.height - 2 * pad)
                drawCircle(viz.surface, 6.dp.toPx(), Offset(x, y))
                drawCircle(color, 4.dp.toPx(), Offset(x, y))
            }
            }
        }

        // x-Achse unter dem letzten Feld
        Canvas(Modifier.fillMaxWidth().height(20.dp)) {
            val w = size.width
            val labelStyle = TextStyle(fontSize = 10.sp, color = viz.textSecondary)
            val maxTicks = max(2, (w / 72.dp.toPx()).toInt())
            val step = when (axis) {
                Axis.TIME -> timeStep(window.span, maxTicks).toDouble()
                Axis.DISTANCE -> niceStep(window.span.toDouble(), maxTicks)
            }
            var tick = ceil(window.from / step) * step
            while (tick <= window.to) {
                val x = ((tick - window.from) / window.span * w).toFloat()
                val text = when (axis) {
                    Axis.TIME -> timeLabel(tick.toFloat())
                    Axis.DISTANCE -> if (step < 1000) "${number(tick / 1000, if (step < 100) 2 else 1)} km" else "${number(tick / 1000)} km"
                }
                val label = measurer.measure(text, labelStyle)
                drawLine(viz.axis, Offset(x, 0f), Offset(x, 4.dp.toPx()), strokeWidth = 1f)
                drawText(label, topLeft = Offset((x - label.size.width / 2).coerceIn(0f, w - label.size.width), 5.dp.toPx()))
                tick += step
            }
        }
    }
}
