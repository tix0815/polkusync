package polkusync.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * Rechnen für das Teilen-Bild: Spur, Profil, Kartenausschnitt, Kennzahlen. Gezeichnet wird in der App.
 * Projektion: Web-Mercator, die Welt ist das Quadrat 0..1.
 */

fun mercatorX(lon: Double): Double = (lon + 180.0) / 360.0

fun mercatorY(lat: Double): Double {
    val s = sin(Math.toRadians(lat)).coerceIn(-0.9999, 0.9999)
    return 0.5 - ln((1 + s) / (1 - s)) / (4 * PI)
}

/** Die Zahlen, die auf einem Teilen-Bild stehen können, in fester Reihenfolge. */
enum class ShareFigure(val byDefault: Boolean) {
    DISTANCE(true), DURATION(true), ASCENT(true), SPEED_AVG(true), HR_AVG(false),
    ENERGY(false), DESCENT(false), ALT_MAX(false), SPEED_MAX(false), HR_MAX(false),
    ;

    companion object {
        val DEFAULT: Set<ShareFigure> = entries.filter { it.byDefault }.toSet()
    }
}

/**
 * Der Wert einer Zahl (SI-Einheiten) für eine Aufzeichnung oder eine Reise aus mehreren.
 * Eine einzelne Aufzeichnung behält die Zahl des Geräts. Bei einer Reise: Summen, Höchstwerte,
 * das Tempo aus Gesamtstrecke und Gesamtdauer, der Puls nach Dauer gewichtet.
 */
fun shareFigure(figure: ShareFigure, sessions: List<Session>): Double? {
    fun all(stat: Stat) = sessions.mapNotNull { it.stats[stat] }
    fun sum(stat: Stat) = all(stat).takeIf { it.isNotEmpty() }?.sum()
    return when (figure) {
        ShareFigure.DISTANCE -> sum(Stat.DISTANCE)
        ShareFigure.DURATION -> sum(Stat.DURATION)
        ShareFigure.ASCENT -> sum(Stat.ASCENT)
        ShareFigure.DESCENT -> sum(Stat.DESCENT)
        ShareFigure.ENERGY -> sum(Stat.ENERGY)
        ShareFigure.ALT_MAX -> all(Stat.ALT_MAX).maxOrNull()
        ShareFigure.SPEED_MAX -> all(Stat.SPEED_MAX).maxOrNull()
        ShareFigure.HR_MAX -> all(Stat.HR_MAX).maxOrNull()
        ShareFigure.SPEED_AVG -> {
            sessions.singleOrNull()?.stats?.get(Stat.SPEED_AVG)?.let { return it }
            val rows = sessions.filter { it.stats[Stat.DISTANCE] != null && (it.stats[Stat.DURATION] ?: 0.0) > 0 }
            if (rows.isEmpty()) null else rows.sumOf { it.stats.getValue(Stat.DISTANCE) } / rows.sumOf { it.stats.getValue(Stat.DURATION) }
        }
        ShareFigure.HR_AVG -> {
            sessions.singleOrNull()?.let { return it.stats[Stat.HR_AVG] }
            val rows = sessions.filter { it.stats[Stat.HR_AVG] != null && (it.stats[Stat.DURATION] ?: 0.0) > 0 }
            if (rows.isEmpty()) null
            else rows.sumOf { it.stats.getValue(Stat.HR_AVG) * it.stats.getValue(Stat.DURATION) } / rows.sumOf { it.stats.getValue(Stat.DURATION) }
        }
    }
}

/** Eine Messgröße über der Strecke, in gleich langen Stücken gemittelt. */
class ShareProfile(val values: DoubleArray) {
    val low: Double = values.min()
    val high: Double = values.max()
}

/** Die Spur einer Aufzeichnung für das Bild, um die Privatzone gekürzt. */
class ShareTrack(
    val session: Session,
    /** Weltkoordinaten je Fix. */
    val x: DoubleArray,
    val y: DoubleArray,
    /** Wahr, wo nach einer Pause ein neuer Abschnitt beginnt. */
    val breaks: BooleanArray,
    val startLat: Double,
    val startLon: Double,
    /** Höhe in m und Tempo in km/h je Fix; NaN ohne Wert. */
    val altitude: DoubleArray,
    val speed: DoubleArray,
    /** null: keine Höhen bzw. kein Tempo aufgezeichnet. */
    val altitudeProfile: ShareProfile?,
    val speedProfile: ShareProfile?,
    /** Länge des gezeigten Stücks in m. */
    val meters: Double,
    /** Zeit des ersten und des letzten gezeigten Fixes. */
    val fromMs: Long = session.startMs,
    val toMs: Long = session.endMs,
) {
    val box = WorldBox(x.min(), x.max(), y.min(), y.max())
}

/** null, wenn keine Spur da ist oder die Privatzone nichts übrig lässt. */
fun shareTrack(session: Session, privacyMeters: Double = 0.0, samples: Int = 240): ShareTrack? {
    val fixes = session.fixes
    if (fixes.size < 2) return null
    val window = exportWindow(session, ExportOptions(privacyMeters = privacyMeters)) ?: return null
    val index = (0 until fixes.size).filter { fixes.timeMs[it] in window }
    if (index.size < 2) return null
    val starts = fixes.segmentStarts.toSet()
    val whole = privacyMeters <= 0
    val from = if (whole) session.startMs else fixes.timeMs[index.first()]
    val to = if (whole) session.endMs else fixes.timeMs[index.last()]
    val d0 = session.distanceAt(from) ?: 0.0
    val d1 = session.distanceAt(to) ?: 0.0
    fun at(metric: Metric) = DoubleArray(index.size) { session.valueAt(metric, fixes.timeMs[index[it]]) ?: Double.NaN }
    return ShareTrack(
        session = session,
        x = DoubleArray(index.size) { mercatorX(fixes.lon[index[it]]) },
        y = DoubleArray(index.size) { mercatorY(fixes.lat[index[it]]) },
        breaks = BooleanArray(index.size) { it > 0 && index[it] in starts },
        startLat = fixes.lat[index.first()], startLon = fixes.lon[index.first()],
        altitude = at(Metric.ALTITUDE), speed = at(Metric.SPEED),
        altitudeProfile = overDistance(session, Metric.ALTITUDE, from, to, d0, d1, samples) { true },
        // Im Stand meldet die Uhr 0; über der Strecke hat ein Stand keine Breite.
        speedProfile = overDistance(session, Metric.SPEED, from, to, d0, d1, samples) { it > 0 },
        meters = d1 - d0,
        fromMs = fixes.timeMs[index.first()], toMs = fixes.timeMs[index.last()],
    )
}

private fun overDistance(
    session: Session, metric: Metric, from: Long, to: Long, d0: Double, d1: Double, samples: Int, keep: (Double) -> Boolean,
): ShareProfile? {
    val series = session.channels[metric] ?: return null
    if (d1 - d0 <= 0) return null
    val sums = DoubleArray(samples)
    val counts = IntArray(samples)
    for (i in 0 until series.size) {
        val t = series.times[i]
        val v = series.values[i]
        if (t < from || t > to || v.isNaN() || !keep(v)) continue
        val d = session.distanceAt(t) ?: continue
        val k = ((d - d0) / (d1 - d0) * samples).toInt().coerceIn(0, samples - 1)
        sums[k] += v
        counts[k]++
    }
    val filled = (0 until samples).filter { counts[it] > 0 }
    if (filled.size < 2) return null
    val out = DoubleArray(samples)
    var next = 0
    for (k in 0 until samples) {
        while (next < filled.size && filled[next] < k) next++
        // Leere Stücke liegen linear zwischen ihren Nachbarn; vor dem ersten und nach dem letzten gilt dieser.
        val b = filled[min(next, filled.size - 1)]
        val a = if (b <= k || next == 0) b else filled[next - 1]
        val va = sums[a] / counts[a]
        val vb = sums[b] / counts[b]
        out[k] = if (a == b) va else va + (vb - va) * (k - a) / (b - a)
    }
    return ShareProfile(out)
}

/** Stufe 0..steps-1 je Wert zwischen [low] und [high]; ohne Wert die des Vorgängers. */
fun shareLevels(values: DoubleArray, low: Double, high: Double, steps: Int): IntArray {
    var last = 0
    val span = max(high - low, 1e-9)
    return IntArray(values.size) {
        val v = values[it]
        if (!v.isNaN()) last = ((v - low) / span * steps).toInt().coerceIn(0, steps - 1)
        last
    }
}

/** Oberes Ende der Tempo-Skala: das 97. Perzentil, damit einzelne Spitzen sie nicht stauchen. */
fun speedTop(speed: DoubleArray): Double? {
    val moving = speed.filter { !it.isNaN() && it > 0 }.sorted()
    return moving.getOrNull((moving.size * 0.97).toInt().coerceAtMost(moving.size - 1))
}

class WorldBox(val minX: Double, val maxX: Double, val minY: Double, val maxY: Double) {
    val centerX: Double get() = (minX + maxX) / 2
    val centerY: Double get() = (minY + maxY) / 2
}

fun boxOf(boxes: List<WorldBox>) =
    WorldBox(boxes.minOf { it.minX }, boxes.maxOf { it.maxX }, boxes.minOf { it.minY }, boxes.maxOf { it.maxY })

/** Weltkoordinaten nach Bildpunkten: x * scale + offset. Die Welt ist [scale] Bildpunkte breit. */
class PictureView(val scale: Double, val offsetX: Double, val offsetY: Double) {
    fun x(world: Double): Float = (offsetX + world * scale).toFloat()
    fun y(world: Double): Float = (offsetY + world * scale).toFloat()

    /** Meter je Bildpunkt in der Bildhöhe [worldY]. */
    fun metersPerPixel(worldY: Double): Double {
        val lat = Math.atan(Math.sinh(PI * (1 - 2 * worldY)))
        return EQUATOR_METERS * cos(lat) / scale
    }

    /** Kachelstufe, deren Kacheln (256 px) etwa [prefer]-fach vergrößert im Bild liegen. */
    fun tileZoom(prefer: Double, maxZoom: Int): Int = log2(scale / 256.0 / prefer).roundToInt().coerceIn(0, maxZoom)
}

private const val EQUATOR_METERS = 40_075_016.686

/** Größte Vergrößerung: Eine sehr kurze Spur soll nicht weiter hineinzoomen, als Karten zeigen. */
private val MAX_SCALE = 256.0 * 2.0.pow(18.5)

/** Legt [box] mittig und so groß wie möglich in das Rechteck. */
fun fitView(box: WorldBox, left: Double, top: Double, width: Double, height: Double): PictureView {
    val scale = min(min(width / max(box.maxX - box.minX, 1e-12), height / max(box.maxY - box.minY, 1e-12)), MAX_SCALE)
    return PictureView(scale, left + width / 2 - box.centerX * scale, top + height / 2 - box.centerY * scale)
}

/** Länge eines Maßstabsbalkens in m: die größte runde, die in [maxPixels] passt. */
fun scaleBarMeters(metersPerPixel: Double, maxPixels: Double): Int {
    val room = metersPerPixel * maxPixels
    var best = 1
    var decade = 1
    while (decade <= 1_000_000) {
        for (n in intArrayOf(1, 2, 5)) if (n * decade <= room) best = n * decade
        decade *= 10
    }
    return best
}

/**
 * Etappen, die so weit abseits liegen, dass die Karte ohne sie mindestens doppelt so groß würde;
 * sie kommen auf ein Lagekärtchen. Höchstens knapp die Hälfte. [aspect]: Breite zu Höhe der Karte.
 */
fun farStages(boxes: List<WorldBox>, aspect: Double): Set<Int> {
    if (boxes.size < 3) return emptySet()
    val midX = boxes.map { it.centerX }.sorted()[boxes.size / 2]
    val midY = boxes.map { it.centerY }.sorted()[boxes.size / 2]
    fun extent(index: List<Int>): Double {
        val all = boxOf(index.map { boxes[it] })
        return max(max(all.maxX - all.minX, (all.maxY - all.minY) * aspect), 1e-9)
    }
    var keep = boxes.indices.sortedBy { hypot(boxes[it].centerX - midX, boxes[it].centerY - midY) }
    val far = HashSet<Int>()
    val most = (boxes.size - 1) / 2
    // Auch mehrere zusammen liegende Ausreißer finden: das kleinste Stück suchen, das genug bringt.
    while (far.size < most) {
        val drop = (1..most - far.size).firstOrNull { extent(keep) / extent(keep.dropLast(it)) >= 2 } ?: break
        far += keep.takeLast(drop)
        keep = keep.dropLast(drop)
    }
    return far
}

/**
 * Je Spur eine Stelle für ihre Nummer: auf der eigenen Spur, möglichst weit weg von den anderen
 * Spuren und Nummern. [tracks]: Bildpunkte als Folge x, y.
 */
fun badgeSpots(tracks: List<FloatArray>): List<Pair<Float, Float>> {
    val thin = tracks.map { t ->
        val n = t.size / 2
        val step = max(1, n / 100)
        (0 until n step step).map { t[2 * it] to t[2 * it + 1] }
    }
    val spots = ArrayList<Pair<Float, Float>>()
    fun distance(a: Pair<Float, Float>, b: Pair<Float, Float>) = hypot(a.first - b.first, a.second - b.second)
    for ((i, own) in thin.withIndex()) {
        spots += own.maxBy { q ->
            var near = 90f
            for ((j, other) in thin.withIndex()) if (j != i) for (o in other) near = min(near, distance(q, o))
            var taken = 140f
            for (s in spots) taken = min(taken, distance(q, s))
            near + taken * 2
        }
    }
    return spots
}

/** Kacheln (x, y), die das Rechteck bei Stufe [z] braucht. */
fun tilesIn(view: PictureView, z: Int, left: Double, top: Double, width: Double, height: Double): List<Pair<Int, Int>> {
    val count = 1 shl z
    val size = view.scale / count
    fun tile(pixel: Double, offset: Double) = floor((pixel - offset) / size).toInt()
    val out = ArrayList<Pair<Int, Int>>()
    for (ty in max(0, tile(top, view.offsetY))..min(count - 1, tile(top + height - 0.01, view.offsetY))) {
        for (tx in max(0, tile(left, view.offsetX))..min(count - 1, tile(left + width - 0.01, view.offsetX))) out += tx to ty
    }
    val cx = (left + width / 2 - view.offsetX) / size
    val cy = (top + height / 2 - view.offsetY) / size
    return out.sortedBy { abs(it.first + 0.5 - cx) + abs(it.second + 0.5 - cy) }
}
