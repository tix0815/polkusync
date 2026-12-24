package polkusync.app.ui

import polkusync.core.Metric
import polkusync.core.Sport
import polkusync.core.Stat
import polkusync.core.Texts
import polkusync.core.tr
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/* Zahlen und Zeiten in der Schreibweise der eingestellten Sprache (1.234,5 oder 1,234.5). */

private val ROOT = Locale.ROOT

fun number(value: Double, digits: Int = 0): String = String.format(Texts.locale, "%,.${digits}f", value)

/** 2:03:38 oder 45:12. */
fun duration(seconds: Double): String {
    val total = seconds.roundToLong()
    val h = total / 3600
    val m = total % 3600 / 60
    val s = total % 60
    return if (h > 0) String.format(ROOT, "%d:%02d:%02d", h, m, s) else String.format(ROOT, "%d:%02d", m, s)
}

/** 3 h 46 min – für Summen, bei denen Sekunden stören. */
fun durationShort(seconds: Double): String {
    val minutes = (seconds / 60).roundToLong()
    return if (minutes >= 60) "${minutes / 60} h ${String.format(ROOT, "%02d", minutes % 60)} min" else "$minutes min"
}

fun distance(meters: Double): String =
    if (meters < 1000) "${number(meters)} m" else "${number(meters / 1000, if (meters < 100_000) 2 else 1)} km"

fun km(meters: Double): String = number(meters / 1000, if (meters < 100_000) 2 else 1)

fun meters(value: Double): String = "${number(value)} m"

fun speed(metersPerSecond: Double): String = "${number(metersPerSecond * 3.6, 1)} km/h"

/** Minuten je Kilometer, z. B. 5:42 /km. */
fun pace(metersPerSecond: Double): String? {
    if (metersPerSecond < 0.2) return null
    val seconds = (1000 / metersPerSecond).roundToLong()
    return String.format(ROOT, "%d:%02d /km", seconds / 60, seconds % 60)
}

fun metricValue(metric: Metric, value: Double): String = number(value, metric.digits)

fun metricText(metric: Metric, value: Double): String =
    if (metric.unit.isEmpty()) metricValue(metric, value) else "${metricValue(metric, value)} ${metric.unit}"

fun local(timeMs: Long, offsetMin: Int): OffsetDateTime =
    Instant.ofEpochMilli(timeMs).atOffset(ZoneOffset.ofTotalSeconds(offsetMin * 60))

/** Datumsmuster je Sprache; die Uhrzeit hat überall 24 Stunden, wie in GPS-Daten üblich. */
private fun formatter(de: String, en: String): DateTimeFormatter =
    DateTimeFormatter.ofPattern(tr(de, en), Texts.locale)

private val CLOCK = DateTimeFormatter.ofPattern("HH:mm", ROOT)
private val CLOCK_SECONDS = DateTimeFormatter.ofPattern("HH:mm:ss", ROOT)

/** Samstag, 17. Mai 2025 / Saturday, 17 May 2025 */
fun dayLong(time: OffsetDateTime): String = formatter("EEEE, d. MMMM yyyy", "EEEE, d MMMM yyyy").format(time)

/** Sa., 17. Mai 2025 / Sat, 17 May 2025 */
fun dayShort(time: OffsetDateTime): String = formatter("EE, d. MMM yyyy", "EEE, d MMM yyyy").format(time)

fun clock(time: OffsetDateTime): String = CLOCK.format(time)

fun clockSeconds(time: OffsetDateTime): String = CLOCK_SECONDS.format(time)

fun monthName(date: LocalDate): String = formatter("MMMM yyyy", "MMMM yyyy").format(date)

/** Mo., 22. Dez. / Mon, 22 Dec */
fun dayBrief(date: LocalDate): String = formatter("EE, d. MMM", "EEE, d MMM").format(date)

/** 22. Dez. / 22 Dec */
fun dayMonth(date: LocalDate): String = formatter("d. MMM", "d MMM").format(date)

/** Dez. / Dec; im Januar mit Jahr, damit der Jahreswechsel in einer Achse zu sehen ist. */
fun monthShort(date: LocalDate): String =
    if (date.monthValue == 1) formatter("MMM yy", "MMM yy").format(date) else formatter("MMM", "MMM").format(date)

/** Mo. / Mon */
fun weekdayShort(date: LocalDate): String = formatter("EE", "EEE").format(date)

/** +02:00 */
fun utcOffset(offsetMin: Int): String =
    String.format(ROOT, "UTC%s%02d:%02d", if (offsetMin < 0) "−" else "+", abs(offsetMin) / 60, abs(offsetMin) % 60)

/** Dezimalgrad mit Hemisphäre, 5 Stellen (etwa 1 m). */
fun coordinate(lat: Double, lon: Double): String =
    String.format(Texts.locale, "%.5f° %s  %.5f° %s", abs(lat), if (lat >= 0) "N" else "S", abs(lon), if (lon >= 0) tr("O", "E") else "W")

class StatText(val label: String, val value: String)

/** Beschriftung und formatierter Wert einer Kennzahl. */
fun statText(stat: Stat, value: Double, sport: Sport): StatText = when (stat) {
    Stat.DURATION -> StatText(tr("Dauer", "Duration"), duration(value))
    Stat.ELAPSED -> StatText(tr("Gesamtzeit", "Elapsed time"), duration(value))
    Stat.PAUSE -> StatText(tr("Pausen", "Pauses"), duration(value))
    Stat.DISTANCE -> StatText(tr("Distanz", "Distance"), distance(value))
    Stat.SPEED_AVG -> StatText(tr("Ø Tempo", "Avg speed"), speed(value))
    Stat.SPEED_MAX -> StatText(tr("Max. Tempo", "Max speed"), speed(value))
    Stat.ASCENT -> StatText(tr("Aufstieg", "Ascent"), meters(value))
    Stat.DESCENT -> StatText(tr("Abstieg", "Descent"), meters(value))
    Stat.ASCENT_TIME -> StatText(tr("Zeit im Aufstieg", "Time ascending"), duration(value))
    Stat.DESCENT_TIME -> StatText(tr("Zeit im Abstieg", "Time descending"), duration(value))
    Stat.ALT_MIN -> StatText(tr("Tiefster Punkt", "Lowest point"), meters(value))
    Stat.ALT_MAX -> StatText(tr("Höchster Punkt", "Highest point"), meters(value))
    Stat.HR_AVG -> StatText(tr("Ø Puls", "Avg heart rate"), "${number(value)} bpm")
    Stat.HR_MIN -> StatText(tr("Min. Puls", "Min heart rate"), "${number(value)} bpm")
    Stat.HR_MAX -> StatText(tr("Max. Puls", "Max heart rate"), "${number(value)} bpm")
    Stat.HR_PERSONAL_MAX -> StatText(tr("Persönlicher Maximalpuls", "Personal max heart rate"), "${number(value)} bpm")
    Stat.CADENCE_AVG -> StatText(tr("Ø Kadenz", "Avg cadence"), "${number(value)} /min")
    Stat.CADENCE_MAX -> StatText(tr("Max. Kadenz", "Max cadence"), "${number(value)} /min")
    Stat.POWER_AVG -> StatText(tr("Ø Leistung", "Avg power"), "${number(value)} W")
    Stat.POWER_MAX -> StatText(tr("Max. Leistung", "Max power"), "${number(value)} W")
    Stat.TEMP_AVG -> StatText(tr("Ø Temperatur", "Avg temperature"), "${number(value, 1)} °C")
    Stat.TEMP_MIN -> StatText(tr("Min. Temperatur", "Min temperature"), "${number(value, 1)} °C")
    Stat.TEMP_MAX -> StatText(tr("Max. Temperatur", "Max temperature"), "${number(value, 1)} °C")
    Stat.ENERGY -> StatText(tr("Energie", "Energy"), "${number(value)} kcal")
    Stat.STEPS -> StatText(tr("Schritte", "Steps"), number(value))
    Stat.RECOVERY -> StatText(tr("Erholungszeit", "Recovery time"), durationShort(value))
    Stat.TRAINING_EFFECT -> StatText(tr("Trainingseffekt (PTE)", "Training effect (PTE)"), number(value, 1))
    Stat.EPOC -> StatText("EPOC", "${number(value, 1)} ml/kg")
    Stat.FEELING -> StatText(tr("Gefühl", "Feeling"), FEELINGS.getOrElse(value.toInt()) { number(value) })
}

/** Annahme: Skala der Suunto-App von 1 (schlecht) bis 5 (ausgezeichnet). */
private val FEELINGS: List<String>
    get() = listOf("–", tr("Schlecht", "Poor"), tr("Mäßig", "Fair"), tr("Normal", "Normal"), tr("Gut", "Good"), tr("Ausgezeichnet", "Excellent"))
