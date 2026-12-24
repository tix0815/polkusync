package polkusync.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/*
 * Diagramme der Gesundheitsansicht. Regeln wie bei den Verlaufsdiagrammen der Workouts:
 * je Feld eine Messgröße und eine eigene y-Achse (nie zwei Skalen in einem Feld), alle Felder
 * über derselben x-Achse und mit gemeinsamem Cursor. Balken wachsen von der Null-Linie, haben
 * oben runde Ecken und zwischen sich eine Lücke; Hilfslinien (Ziel, Durchschnitt) sind
 * gestrichelt und tragen Namen und Wert. Text ist nie in der Farbe der Reihe.
 */

/** Eine Hilfslinie: Ziel, Durchschnitt, Ruhepuls. */
class Reference(val value: Float, val label: String)

/** Ein Feld der Tagesansicht. */
class DayPanel(
    val title: String,
    val unit: String,
    val color: Color,
    /** true: Balken je halbe Stunde ab null; false: Linie über den 10-Minuten-Werten. */
    val bars: Boolean,
    /** Balken: ein Wert je halbe Stunde, NaN ohne Daten. Linie: x in Stunden seit Tagesbeginn. */
    val x: FloatArray,
    val y: FloatArray,
    /** Linie: vor diesem Punkt ist die Linie unterbrochen. */
    val gap: BooleanArray = BooleanArray(0),
    val reference: Reference? = null,
    /** Feste Achse (z. B. 0 bis 100 %); sonst aus den Daten. */
    val fixed: ClosedFloatingPointRange<Float>? = null,
    /** Was rechts oben steht: der Wert am Cursor bzw. die Zusammenfassung des Tages. */
    val readout: (bin: Int?) -> String,
)

private val DASH = floatArrayOf(6f, 4f)

/** Rand links für die Achsenwerte: Sie stehen neben der Zeichenfläche, nie auf den Balken. */
private val GUTTER = 42.dp

private fun DrawScope.referenceLine(y: Float, reference: Reference, measurer: TextMeasurer, viz: Viz) {
    val density = 1.dp.toPx()
    drawLine(
        viz.textSecondary, Offset(GUTTER.toPx(), y), Offset(size.width, y), strokeWidth = 1.5f * density,
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(DASH[0] * density, DASH[1] * density)),
    )
    val label = measurer.measure(reference.label, TextStyle(fontSize = 10.sp, color = viz.textSecondary, fontWeight = FontWeight.Medium))
    val left = size.width - label.size.width - 4 * density
    val top = if (y - label.size.height - 2 * density >= 0) y - label.size.height - 2 * density else y + 2 * density
    drawRect(viz.surface.copy(alpha = 0.8f), Offset(left - 2 * density, top), Size(label.size.width + 4 * density, label.size.height.toFloat()))
    drawText(label, topLeft = Offset(left, top))
}

/** Balken mit runden Ecken am Datenende und gerader Kante an der Grundlinie. */
private fun DrawScope.bar(color: Color, left: Float, top: Float, width: Float, bottom: Float) {
    val height = bottom - top
    if (height <= 0f || width <= 0f) return
    val radius = min(4.dp.toPx(), min(width / 2, height))
    val path = Path().apply {
        addRoundRect(RoundRect(Rect(left, top, left + width, bottom), topLeft = CornerRadius(radius), topRight = CornerRadius(radius)))
    }
    drawPath(path, color)
}

private class Scale(val low: Float, val high: Float, val step: Double)

private fun scale(lo: Float, hi: Float, fromZero: Boolean, fixed: ClosedFloatingPointRange<Float>?, minSpan: Double): Scale {
    if (fixed != null) return Scale(fixed.start, fixed.endInclusive, niceStep((fixed.endInclusive - fixed.start).toDouble(), 2))
    val low = if (fromZero) 0f else lo
    val high = if (hi > low) hi else low + 1f
    // Linien nutzen die Höhe besser mit einer feineren Teilung: Ihre Achse beginnt nicht bei null.
    val step = niceStep(max((high - low).toDouble(), minSpan), if (fromZero) 3 else 4)
    val axisLow = if (fromZero) 0f else (floor(low / step) * step).toFloat()
    val axisHigh = max((ceil(high / step) * step).toFloat(), axisLow + step.toFloat())
    return Scale(axisLow, axisHigh, step)
}

/** Gitterlinien über die Zeichenfläche und die Achsenwerte im Rand links daneben. */
private fun DrawScope.grid(scale: Scale, measurer: TextMeasurer, viz: Viz, py: (Float) -> Float) {
    val style = TextStyle(fontSize = 10.sp, color = viz.textSecondary)
    val left = GUTTER.toPx()
    var tick = scale.low.toDouble()
    while (tick <= scale.high + scale.step / 2) {
        val y = py(tick.toFloat())
        drawLine(if (tick == scale.low.toDouble()) viz.axis else viz.grid, Offset(left, y), Offset(size.width, y), strokeWidth = 1f)
        val label = measurer.measure(compact(tick, scale), style)
        val top = (y - label.size.height / 2f).coerceIn(0f, size.height - label.size.height)
        drawText(label, topLeft = Offset(left - 6.dp.toPx() - label.size.width, top))
        tick += scale.step
    }
}

/** Achsenwerte in einer Schreibweise je Achse: ausgeschrieben, solange sie in den Rand passen, sonst in Tausend. */
private fun compact(value: Double, scale: Scale): String = when {
    scale.high >= 100_000 -> if (value == 0.0) "0" else "${number(value / 1000, if (scale.step % 1000 == 0.0) 0 else 1)}${polkusync.core.tr(" Tsd.", "k")}"
    scale.step < 1 -> number(value, 1)
    else -> number(value)
}

/** Ein einzelner Wert über einem Balken. */
private fun capText(value: Double): String =
    if (abs(value) >= 100_000) "${number(value / 1000, 0)}${polkusync.core.tr(" Tsd.", "k")}" else number(value)

/** Tippen setzt den Cursor, waagerechtes Ziehen führt ihn; senkrechtes Ziehen bleibt dem Rollen der Seite. */
private suspend fun PointerInputScope.cursorGestures(onTap: (Float) -> Unit, onDrag: (Float) -> Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val slop = viewConfiguration.touchSlop
        val left = GUTTER.toPx()
        // Anteil an der Zeichenfläche rechts vom Rand
        fun fraction(x: Float) = (x - left) / (size.width - left)
        var mode = 0 // 0 offen, 1 Cursor ziehen, 2 senkrecht
        while (true) {
            val event = awaitPointerEvent()
            val pressed = event.changes.filter { it.pressed }
            if (pressed.isEmpty()) {
                if (mode == 0) onTap(fraction(down.position.x))
                break
            }
            if (mode == 0) {
                val delta = pressed[0].position - down.position
                if (abs(delta.x) > slop && abs(delta.x) > abs(delta.y)) mode = 1 else if (abs(delta.y) > slop) mode = 2
            }
            if (mode == 1) {
                onDrag(fraction(pressed[0].position.x))
                pressed[0].consume()
            }
        }
    }
}

/**
 * Der Tag von 0 bis 24 Uhr: ein Feld je Messgröße, gemeinsamer Cursor auf dem Halbstunden-Raster.
 * [hours] ist die Länge des Tages (23 oder 25 an den Tagen der Zeitumstellung), [bands] sind
 * Zeiträume in Stunden seit Tagesbeginn, die grau hinterlegt werden (Workouts), [sleep] solche,
 * die in der Farbe des Schlafs hinterlegt werden.
 */
@Composable
fun DayChart(
    panels: List<DayPanel>,
    hours: Float,
    bands: List<ClosedFloatingPointRange<Float>>,
    cursorBin: Int?,
    onCursor: (Int?) -> Unit,
    modifier: Modifier = Modifier,
    sleep: List<ClosedFloatingPointRange<Float>> = emptyList(),
    sleepColor: Color = Color.Unspecified,
) {
    val viz = LocalViz.current
    val measurer = rememberTextMeasurer()
    val bins = max(1, (hours * 2).toInt())
    val current by rememberUpdatedState(cursorBin)
    val setCursor by rememberUpdatedState(onCursor)
    fun binAt(fraction: Float) = (fraction.coerceIn(0f, 0.9999f) * bins).toInt()

    Column(
        modifier.pointerInput(bins) {
            cursorGestures(
                onTap = { binAt(it).let { bin -> setCursor(if (bin == current) null else bin) } },
                onDrag = { setCursor(binAt(it)) },
            )
        },
    ) {
        for (panel in panels) {
            Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Canvas(Modifier.width(14.dp).height(10.dp)) {
                    drawLine(panel.color, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
                }
                Spacer(Modifier.width(8.dp))
                Text(panel.title, style = MaterialTheme.typography.labelLarge)
                if (panel.unit.isNotEmpty()) {
                    Text(" ${panel.unit}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.weight(1f))
                Text(
                    panel.readout(cursorBin),
                    style = if (cursorBin != null) MaterialTheme.typography.titleSmall else MaterialTheme.typography.labelMedium,
                    fontWeight = if (cursorBin != null) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (cursorBin != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Canvas(Modifier.fillMaxWidth().height(96.dp)) {
                val w = size.width
                val h = size.height
                val pad = 6.dp.toPx()
                var lo = Float.MAX_VALUE
                var hi = -Float.MAX_VALUE
                for (value in panel.y) {
                    if (value.isNaN()) continue
                    lo = min(lo, value)
                    hi = max(hi, value)
                }
                panel.reference?.let { lo = min(lo, it.value); hi = max(hi, it.value) }
                if (lo > hi) {
                    lo = 0f; hi = 1f
                }
                val axis = scale(lo, hi, panel.bars, panel.fixed, 4.0)
                val left = GUTTER.toPx()
                fun px(hour: Float) = left + hour / hours * (w - left)
                fun py(value: Float) = h - (if (panel.bars) 0f else pad) - (value - axis.low) / (axis.high - axis.low) * (h - (if (panel.bars) pad else 2 * pad))

                for (band in sleep) {
                    val a = px(band.start).coerceIn(left, w)
                    val b = px(band.endInclusive).coerceIn(left, w)
                    if (b > a) drawRect(sleepColor.copy(alpha = 0.14f), Offset(a, 0f), Size(b - a, h))
                }
                for (band in bands) {
                    val a = px(band.start).coerceIn(left, w)
                    val b = px(band.endInclusive).coerceIn(left, w)
                    if (b > a) drawRect(viz.textSecondary.copy(alpha = 0.10f), Offset(a, 0f), Size(b - a, h))
                }
                grid(axis, measurer, viz, ::py)

                if (panel.bars) {
                    val slot = (w - left) / bins
                    val gapPx = 2.dp.toPx()
                    val width = min(24.dp.toPx(), max(1f, slot - gapPx))
                    for (i in panel.y.indices) {
                        val value = panel.y[i]
                        if (value.isNaN() || value <= 0f) continue
                        val alpha = if (cursorBin == null || cursorBin == i) 1f else 0.45f
                        bar(panel.color.copy(alpha = alpha), left + i * slot + (slot - width) / 2, py(value), width, py(0f))
                    }
                } else if (panel.x.isNotEmpty()) {
                    val line = Path()
                    var open = false
                    for (i in panel.x.indices) {
                        val x = px(panel.x[i])
                        val y = py(panel.y[i])
                        if (!open || panel.gap.getOrElse(i) { false }) {
                            line.moveTo(x, y)
                            // ein einzelner Punkt zwischen zwei Lücken bliebe sonst unsichtbar
                            val alone = (i + 1 >= panel.x.size || panel.gap.getOrElse(i + 1) { false })
                            if (alone) drawCircle(panel.color, 1.5.dp.toPx(), Offset(x, y))
                            open = true
                        } else {
                            line.lineTo(x, y)
                        }
                    }
                    drawPath(line, panel.color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                }

                panel.reference?.let { referenceLine(py(it.value), it, measurer, viz) }

                if (cursorBin != null) {
                    val x = left + (cursorBin + 0.5f) / bins * (w - left)
                    if (!panel.bars) drawLine(viz.textSecondary, Offset(x, 0f), Offset(x, h), strokeWidth = 1.dp.toPx())
                }
            }
        }

        // x-Achse: Uhrzeit
        Canvas(Modifier.fillMaxWidth().height(20.dp)) {
            val w = size.width
            val left = GUTTER.toPx()
            val style = TextStyle(fontSize = 10.sp, color = viz.textSecondary)
            var hour = 0
            while (hour <= hours) {
                val x = left + hour / hours * (w - left)
                val label = measurer.measure(String.format(java.util.Locale.ROOT, "%02d:00", hour % 24), style)
                drawLine(viz.axis, Offset(x, 0f), Offset(x, 4.dp.toPx()), strokeWidth = 1f)
                drawText(label, topLeft = Offset((x - label.size.width / 2).coerceIn(left, w - label.size.width), 5.dp.toPx()))
                hour += 6
            }
        }
    }
}

/**
 * Verlauf über Tage, Wochen oder Monate: Balken für Summen (Schritte), Linie mit Punkten für
 * Messwerte (Puls). Zeiträume ohne Daten bleiben leer, die Linie wird dort unterbrochen.
 */
@Composable
fun TrendChart(
    values: List<Double?>,
    /** Beschriftung unter dem Balken; null lässt die Stelle frei. */
    labels: List<String?>,
    color: Color,
    bars: Boolean,
    selected: Int?,
    onSelect: (Int?) -> Unit,
    modifier: Modifier = Modifier,
    reference: Reference? = null,
    /** Der übliche Bereich, als graues Band hinterlegt. */
    band: ClosedFloatingPointRange<Float>? = null,
    /** Zweite Linie: der gleitende Mittelwert. */
    smooth: List<Double?>? = null,
    /** Werte über den Balken, nur bei wenigen Balken sinnvoll. */
    capLabels: Boolean = false,
    /** Schreibweise dieser Werte. */
    capFormat: (Double) -> String = ::capText,
) {
    val viz = LocalViz.current
    val measurer = rememberTextMeasurer()
    val count = max(1, values.size)
    val current by rememberUpdatedState(selected)
    val select by rememberUpdatedState(onSelect)
    fun indexAt(fraction: Float) = (fraction.coerceIn(0f, 0.9999f) * count).toInt()

    Column(
        modifier.pointerInput(count) {
            cursorGestures(
                onTap = { indexAt(it).let { index -> select(if (index == current) null else index) } },
                onDrag = { select(indexAt(it)) },
            )
        },
    ) {
        Canvas(Modifier.fillMaxWidth().height(168.dp)) {
            val w = size.width
            val h = size.height
            val pad = 8.dp.toPx()
            val top = if (capLabels) 16.dp.toPx() else pad
            var lo = Float.MAX_VALUE
            var hi = -Float.MAX_VALUE
            for (value in values) {
                value ?: continue
                lo = min(lo, value.toFloat())
                hi = max(hi, value.toFloat())
            }
            smooth?.forEach { it?.let { v -> lo = min(lo, v.toFloat()); hi = max(hi, v.toFloat()) } }
            reference?.let { lo = min(lo, it.value); hi = max(hi, it.value) }
            band?.let { lo = min(lo, it.start); hi = max(hi, it.endInclusive) }
            if (lo > hi) {
                lo = 0f; hi = 1f
            }
            val axis = scale(lo, hi, bars, null, if (bars) 4.0 else 8.0)
            val left = GUTTER.toPx()
            val slot = (w - left) / count
            fun cx(index: Int) = left + (index + 0.5f) * slot
            fun py(value: Float) = h - (if (bars) 0f else pad) - (value - axis.low) / (axis.high - axis.low) * (h - top - (if (bars) 0f else pad))

            band?.let { drawRect(viz.textSecondary.copy(alpha = 0.10f), Offset(left, py(it.endInclusive)), Size(w - left, py(it.start) - py(it.endInclusive))) }
            grid(axis, measurer, viz, ::py)

            if (bars) {
                val width = min(24.dp.toPx(), max(1f, slot - 2.dp.toPx()))
                val style = TextStyle(fontSize = 10.sp, color = viz.text)
                for ((i, value) in values.withIndex()) {
                    value ?: continue
                    val alpha = if (selected == null || selected == i) 1f else 0.45f
                    val y = py(value.toFloat())
                    bar(color.copy(alpha = alpha), cx(i) - width / 2, y, width, py(axis.low))
                    if (capLabels) {
                        val label = measurer.measure(capFormat(value), style)
                        if (label.size.width <= slot) drawText(label, topLeft = Offset(cx(i) - label.size.width / 2, y - label.size.height - 1.dp.toPx()))
                    }
                }
            } else {
                val line = Path()
                var open = false
                for ((i, value) in values.withIndex()) {
                    if (value == null) {
                        open = false
                        continue
                    }
                    if (open) line.lineTo(cx(i), py(value.toFloat())) else line.moveTo(cx(i), py(value.toFloat()))
                    open = true
                }
                // Mit gleitendem Mittel tritt die Tageslinie zurück: Die geglättete Linie trägt die Aussage.
                val daily = if (smooth != null) color.copy(alpha = 0.35f) else color
                drawPath(line, daily, style = Stroke((if (smooth != null) 1.5f else 2f).dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                if (smooth != null) {
                    val mean = Path()
                    var meanOpen = false
                    for ((i, value) in smooth.withIndex()) {
                        if (value == null) {
                            meanOpen = false
                            continue
                        }
                        if (meanOpen) mean.lineTo(cx(i), py(value.toFloat())) else mean.moveTo(cx(i), py(value.toFloat()))
                        meanOpen = true
                    }
                    drawPath(mean, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
                // Punkte mit einem Ring in der Farbe des Grundes, damit sie auf der Linie lesbar bleiben
                val radius = if (count <= 14) 4.dp.toPx() else 3.dp.toPx()
                for ((i, value) in values.withIndex()) {
                    value ?: continue
                    val center = Offset(cx(i), py(value.toFloat()))
                    val emphasised = selected == i
                    if (smooth != null && !emphasised && count > 14) continue
                    drawCircle(viz.surface, radius + 2.dp.toPx(), center)
                    drawCircle(if (selected == null || emphasised) color else color.copy(alpha = 0.45f), radius, center)
                }
            }

            reference?.let { referenceLine(py(it.value), it, measurer, viz) }

            if (selected != null && !bars && values.getOrNull(selected) != null) {
                drawLine(viz.textSecondary, Offset(cx(selected), 0f), Offset(cx(selected), h), strokeWidth = 1.dp.toPx())
                val center = Offset(cx(selected), py(values[selected]!!.toFloat()))
                drawCircle(viz.surface, 6.dp.toPx(), center)
                drawCircle(color, 4.dp.toPx(), center)
            }
        }
        Canvas(Modifier.fillMaxWidth().height(20.dp)) {
            val gutter = GUTTER.toPx()
            val slot = (size.width - gutter) / count
            val style = TextStyle(fontSize = 10.sp, color = viz.textSecondary)
            var lastRight = -1f
            for ((i, text) in labels.withIndex()) {
                text ?: continue
                val label = measurer.measure(text, style)
                val at = (gutter + (i + 0.5f) * slot - label.size.width / 2).coerceIn(gutter / 2, size.width - label.size.width)
                if (at < lastRight + 4.dp.toPx()) continue
                drawText(label, topLeft = Offset(at, 4.dp.toPx()))
                lastRight = at + label.size.width
            }
        }
    }
}

/** Eine Nacht im Diagramm der Schlafzeiten: ihre Abschnitte als Minuten nach 12 Uhr mittags. */
class NightSpan(val segments: List<ClosedFloatingPointRange<Float>>)

/**
 * Schlafzeiten über mehrere Nächte: je Nacht ein senkrechter Balken vom Einschlafen bis zum
 * Aufwachen, unterbrochen, wo man wach war. Die Achse läuft von oben (Abend) nach unten
 * (Morgen); eine Nacht ohne Daten bleibt leer.
 */
@Composable
fun SleepScheduleChart(
    nights: List<NightSpan?>,
    labels: List<String?>,
    color: Color,
    selected: Int?,
    onSelect: (Int?) -> Unit,
    modifier: Modifier = Modifier,
    /** Mittlere Zeiten von Einschlafen und Aufwachen, als gestrichelte Linien. */
    usual: Pair<Reference, Reference>? = null,
) {
    val viz = LocalViz.current
    val measurer = rememberTextMeasurer()
    val count = max(1, nights.size)
    val current by rememberUpdatedState(selected)
    val select by rememberUpdatedState(onSelect)
    fun indexAt(fraction: Float) = (fraction.coerceIn(0f, 0.9999f) * count).toInt()

    Column(
        modifier.pointerInput(count) {
            cursorGestures(
                onTap = { indexAt(it).let { index -> select(if (index == current) null else index) } },
                onDrag = { select(indexAt(it)) },
            )
        },
    ) {
        Canvas(Modifier.fillMaxWidth().height(168.dp)) {
            val w = size.width
            val h = size.height
            val pad = 8.dp.toPx()
            var lo = Float.MAX_VALUE
            var hi = -Float.MAX_VALUE
            for (night in nights) {
                for (segment in night?.segments ?: emptyList()) {
                    lo = min(lo, segment.start)
                    hi = max(hi, segment.endInclusive)
                }
            }
            if (lo > hi) {
                lo = 600f; hi = 1140f // ohne Daten: 22 bis 7 Uhr
            }
            // ganze Stunden, alle zwei Stunden eine Linie
            val low = floor(lo / 120f) * 120f
            val high = max(ceil(hi / 120f) * 120f, low + 240f)
            val left = GUTTER.toPx()
            val slot = (w - left) / count
            fun cx(index: Int) = left + (index + 0.5f) * slot
            fun py(minutes: Float) = pad + (minutes - low) / (high - low) * (h - 2 * pad)

            val style = TextStyle(fontSize = 10.sp, color = viz.textSecondary)
            var tick = low
            while (tick <= high + 1f) {
                val y = py(tick)
                drawLine(viz.grid, Offset(left, y), Offset(w, y), strokeWidth = 1f)
                val clock = ((tick.toInt() + 720) % 1440)
                val label = measurer.measure(String.format(java.util.Locale.ROOT, "%02d:%02d", clock / 60, clock % 60), style)
                drawText(label, topLeft = Offset(left - 6.dp.toPx() - label.size.width, (y - label.size.height / 2f).coerceIn(0f, h - label.size.height)))
                tick += 120f
            }

            val width = min(24.dp.toPx(), max(1f, slot - 2.dp.toPx()))
            for ((i, night) in nights.withIndex()) {
                night ?: continue
                val alpha = if (selected == null || selected == i) 1f else 0.45f
                for (segment in night.segments) {
                    val top = py(segment.start)
                    val height = max(py(segment.endInclusive) - top, 2.dp.toPx())
                    val radius = min(4.dp.toPx(), min(width / 2, height / 2))
                    drawRoundRect(color.copy(alpha = alpha), Offset(cx(i) - width / 2, top), Size(width, height), CornerRadius(radius))
                }
            }
            usual?.let { (bed, wake) ->
                referenceLine(py(bed.value), bed, measurer, viz)
                referenceLine(py(wake.value), wake, measurer, viz)
            }
        }
        Canvas(Modifier.fillMaxWidth().height(20.dp)) {
            val gutter = GUTTER.toPx()
            val slot = (size.width - gutter) / count
            val style = TextStyle(fontSize = 10.sp, color = viz.textSecondary)
            var lastRight = -1f
            for ((i, text) in labels.withIndex()) {
                text ?: continue
                val label = measurer.measure(text, style)
                val at = (gutter + (i + 0.5f) * slot - label.size.width / 2).coerceIn(gutter / 2, size.width - label.size.width)
                if (at < lastRight + 4.dp.toPx()) continue
                drawText(label, topLeft = Offset(at, 4.dp.toPx()))
                lastRight = at + label.size.width
            }
        }
    }
}

/**
 * Eine Nacht als Band vom Einschlafen bis zum Aufwachen: gefüllt, wo geschlafen wurde, die
 * helle Spur dazwischen ist die Zeit wach. [segments] sind Anteile der ganzen Spanne (0 bis 1).
 */
@Composable
fun NightBand(segments: List<ClosedFloatingPointRange<Float>>, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxWidth().height(18.dp)) {
        val radius = CornerRadius(4.dp.toPx())
        drawRoundRect(color.copy(alpha = 0.18f), size = size, cornerRadius = radius)
        for (segment in segments) {
            val from = size.width * segment.start.coerceIn(0f, 1f)
            val to = size.width * segment.endInclusive.coerceIn(0f, 1f)
            if (to > from) drawRoundRect(color, Offset(from, 0f), Size(max(to - from, 2.dp.toPx()), size.height), radius)
        }
    }
}

/** Ein schmaler Balken für einen Anteil an einem Ziel; die leere Spur ist dieselbe Farbe, heller. */
@Composable
fun Meter(fraction: Float, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxWidth().height(8.dp)) {
        val radius = CornerRadius(size.height / 2)
        drawRoundRect(color.copy(alpha = 0.18f), size = size, cornerRadius = radius)
        val width = size.width * fraction.coerceIn(0f, 1f)
        if (width > 0f) drawRoundRect(color, size = Size(max(width, size.height), size.height), cornerRadius = radius)
    }
}
