package polkusync.core

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/* Koordinaten (WGS 84) in den Schreibweisen, die Karten, Geräte und Dienste erwarten. */

enum class CoordinateFormat(private val de: String, private val en: String) {
    DD("Dezimalgrad", "Decimal degrees"),
    DMM("Grad, Minuten", "Degrees, minutes"),
    DMS("Grad, Minuten, Sekunden", "Degrees, minutes, seconds"),
    UTM("UTM", "UTM"),
    ;

    val label: String get() = tr(de, en)
}

class Utm(val zone: Int, val band: Char, val easting: Double, val northing: Double)

private const val BANDS = "CDEFGHJKLMNPQRSTUVWX"

private fun root(pattern: String, vararg values: Any): String = String.format(java.util.Locale.ROOT, pattern, *values)

/** UTM-Koordinate (WGS 84) mit Zonenfeld; null außerhalb von 80° S bis 84° N. */
fun utm(lat: Double, lon: Double): Utm? {
    if (lat < -80.0 || lat >= 84.0 || lon < -180.0 || lon > 180.0) return null
    var zone = (floor((lon + 180.0) / 6.0).toInt() % 60) + 1
    // Ausnahmen des Gitters: Südwest-Norwegen und Spitzbergen.
    if (lat >= 56.0 && lat < 64.0 && lon >= 3.0 && lon < 12.0) zone = 32
    if (lat >= 72.0 && lon >= 0.0 && lon < 42.0) {
        zone = when {
            lon < 9.0 -> 31
            lon < 21.0 -> 33
            lon < 33.0 -> 35
            else -> 37
        }
    }
    val a = 6378137.0
    val f = 1 / 298.257223563
    val k0 = 0.9996
    val e2 = f * (2 - f)
    val ep2 = e2 / (1 - e2)
    val phi = Math.toRadians(lat)
    val lambda = Math.toRadians(lon - ((zone - 1) * 6 - 180 + 3))
    val n = a / sqrt(1 - e2 * sin(phi).pow(2))
    val t = tan(phi).pow(2)
    val c = ep2 * cos(phi).pow(2)
    val aa = cos(phi) * lambda
    val m = a * (
        (1 - e2 / 4 - 3 * e2 * e2 / 64 - 5 * e2.pow(3) / 256) * phi -
            (3 * e2 / 8 + 3 * e2 * e2 / 32 + 45 * e2.pow(3) / 1024) * sin(2 * phi) +
            (15 * e2 * e2 / 256 + 45 * e2.pow(3) / 1024) * sin(4 * phi) -
            (35 * e2.pow(3) / 3072) * sin(6 * phi)
        )
    val easting = k0 * n * (aa + (1 - t + c) * aa.pow(3) / 6 + (5 - 18 * t + t * t + 72 * c - 58 * ep2) * aa.pow(5) / 120) + 500000.0
    var northing = k0 * (
        m + n * tan(phi) * (
            aa * aa / 2 + (5 - t + 9 * c + 4 * c * c) * aa.pow(4) / 24 +
                (61 - 58 * t + t * t + 600 * c - 330 * ep2) * aa.pow(6) / 720
            )
        )
    if (lat < 0) northing += 10_000_000.0
    val band = BANDS[minOf(((lat + 80.0) / 8.0).toInt(), BANDS.length - 1)]
    return Utm(zone, band, easting, northing)
}

fun formatCoordinate(lat: Double, lon: Double, format: CoordinateFormat): String {
    val ns = if (lat < 0) 'S' else 'N'
    val ew = if (lon < 0) 'W' else 'E'
    return when (format) {
        CoordinateFormat.DD -> root("%.6f, %.6f", lat, lon)
        CoordinateFormat.DMM -> {
            // In Tausendstel Minuten runden, damit nie 60,000' entsteht.
            fun part(value: Double, width: Int): String {
                val total = Math.round(abs(value) * 60000)
                return root("%0${width}d° %06.3f'", total / 60000, (total % 60000) / 1000.0)
            }
            "$ns ${part(lat, 2)} $ew ${part(lon, 3)}"
        }
        CoordinateFormat.DMS -> {
            fun part(value: Double): String {
                val total = Math.round(abs(value) * 36000) // Zehntelsekunden
                return root("%d°%02d'%04.1f\"", total / 36000, total % 36000 / 600, (total % 600) / 10.0)
            }
            "${part(lat)}$ns ${part(lon)}$ew"
        }
        CoordinateFormat.UTM -> utm(lat, lon)?.let { root("%d%c %d %d", it.zone, it.band, Math.round(it.easting), Math.round(it.northing)) }
            ?: tr("außerhalb des UTM-Gitters", "outside the UTM grid")
    }
}
