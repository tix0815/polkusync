package polkusync.core

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlin.math.sqrt

/*
 * Gesundheitsdaten der Uhr außerhalb der Workouts: Tagesaktivität (Schritte, Energie,
 * Puls in 10-Minuten-Blöcken) und Ressourcen.
 *
 * Die Satzformate stammen aus ref/harbour-suuntosync (MIT, Copyright (c) 2026 Jarno):
 * src/ble/activitydecoder.cpp, src/ble/recoverydecoder.cpp und
 * docs/watch-push-resources.md. Dort sind sie an einer Suunto Race gegen die Zahlen der
 * Uhr geprüft; von einer 9 Baro gibt es dort eine einzige Antwort mit einem Satz.
 * An der eigenen Uhr ist noch nichts davon geprüft: docs/protocol-notes.md, Abschnitt 11.
 */

const val ACTIVITY_RECORD_SIZE = 40
const val ACTIVITY_INTERVAL_MS = 600_000L
const val RECOVERY_RECORD_SIZE = 8
const val RECOVERY_INTERVAL_S = 1800L

private const val JOULES_PER_KCAL = 4184.0

/**
 * Ein 10-Minuten-Block aus /Activity/TrendData, so wie ihn die Uhr sendet (40 Byte).
 *
 *   0..3   float32  Energie in Joule
 *   4..5   uint16   Schritte
 *   8..15  uint64   Zeitstempel, Unix-Millisekunden, nicht genau auf der 10-Minuten-Marke
 *   16     uint8    1 = in diesem Block wurde der Puls gemessen, 0 = nicht
 *   17     uint8    Puls in Schlägen je Minute; gilt nur mit Byte 16 = 1
 *   Rest            ungedeutet; bleibt in [raw] erhalten
 *
 * Ohne Messung (Uhr nicht am Arm, Tages-HF aus) steht in Byte 17 kein Puls, sondern ein
 * stehengebliebener Wert: an der Testuhr in jedem geprüften Fall derselbe wie zehn Blöcke davor
 * (docs/protocol-notes.md, Abschnitt 11). Solche Werte sehen aus wie ein Puls und sind keiner.
 */
class ActivityRecord(val raw: ByteArray) {
    init {
        require(raw.size == ACTIVITY_RECORD_SIZE) { "ActivityRecord: ${raw.size} Byte" }
    }

    /** Zeitstempel der Uhr; nur der Abruf braucht ihn, als Cursor. */
    val rawTimeMs: Long get() = u64(raw, 8)

    /** Auf das 10-Minuten-Raster gerundet: der Schlüssel des Blocks. */
    val timeMs: Long get() = (rawTimeMs + ACTIVITY_INTERVAL_MS / 2) / ACTIVITY_INTERVAL_MS * ACTIVITY_INTERVAL_MS

    val steps: Int get() = u16(raw, 4)

    val energyJoule: Float get() = Float.fromBits(u32(raw, 0).toInt())

    val energyKcal: Double get() = energyJoule / JOULES_PER_KCAL

    /** Hat die Uhr in diesem Block den Puls gemessen? Sonst ist Byte 17 ein Rest und kein Messwert. */
    val heartRateMeasured: Boolean get() = u8(raw, 16) != 0

    /** Schläge je Minute; 0, wenn die Uhr keinen Puls gemessen hat. */
    val heartRate: Int get() = if (heartRateMeasured) u8(raw, 17) else 0
}

/**
 * Ein Block aus Zahlen statt von der Uhr (Import): dieselben 40 Byte, die ungedeuteten bleiben 0.
 * Ohne Puls bleibt Byte 16 auf 0, wie bei einem Block, in dem die Uhr nicht gemessen hat.
 */
fun activityRecordOf(timeMs: Long, steps: Int, energyJoule: Float, heartRate: Int?): ActivityRecord {
    require(steps in 0..0xFFFF) { "steps $steps" }
    require(heartRate == null || heartRate in 1..255) { "heartRate $heartRate" }
    val raw = ByteArray(ACTIVITY_RECORD_SIZE)
    le32(energyJoule.toRawBits().toLong() and 0xFFFFFFFFL).copyInto(raw, 0)
    le16(steps).copyInto(raw, 4)
    le64(timeMs).copyInto(raw, 8)
    if (heartRate != null) {
        raw[16] = 1
        raw[17] = heartRate.toByte()
    }
    return ActivityRecord(raw)
}

/** Sätze einer Antwort und ob dahinter noch ein echter Satz stand, der nicht mehr gelesen wurde. */
class ActivityPage(val records: List<ActivityRecord>, val cutShort: Boolean)

private const val EARLIEST_MS = 1_500_000_000_000L // 2017
private const val LATEST_MS = 4_000_000_000_000L // 2096
private const val MAX_GAP_MS = 7L * 24 * 3600 * 1000
private const val JITTER_MS = 5_000L
private const val MAX_RECORDS = 4096

private fun plausibleMs(ms: Long) = ms in EARLIEST_MS..LATEST_MS

private fun activityTimeAt(body: ByteArray, at: Int): Long = if (at + 16 > body.size) 0 else u64(body, at + 8)

/** Genau ein Abstand von zehn Minuten, mit etwas Spiel: Die Uhr trifft die Marke nie genau. */
private fun oneInterval(gap: Long) = gap in (ACTIVITY_INTERVAL_MS - JITTER_MS)..(ACTIVITY_INTERVAL_MS + JITTER_MS)

/**
 * Wo die Sätze beginnen. Vor ihnen steht ein Kopf (in den bekannten Antworten 26 Byte), dessen
 * Aufbau niemand belegt hat. Deshalb wird der Anfang am Takt der Daten gesucht: zwei Sätze im
 * Abstand von 40 Byte, deren Zeitstempel zehn Minuten auseinanderliegen. Erst wenn das nichts
 * findet (Antwort mit einem einzigen Satz): ein glaubhafter Zeitstempel an einer Stelle, hinter
 * der eine ganze Zahl von Sätzen Platz hat.
 */
private fun activityStart(body: ByteArray): Int {
    var at = 0
    while (at + 2 * ACTIVITY_RECORD_SIZE <= body.size) {
        val first = activityTimeAt(body, at)
        val second = activityTimeAt(body, at + ACTIVITY_RECORD_SIZE)
        if (plausibleMs(first) && plausibleMs(second) && oneInterval(second - first)) {
            // Davor kann ein echter Satz außerhalb des Takts stehen (Uhr neu gestartet):
            // zurückgehen, solange der Platz davor ein früherer, glaubhafter Satz ist.
            var start = at
            while (start >= ACTIVITY_RECORD_SIZE) {
                val before = activityTimeAt(body, start - ACTIVITY_RECORD_SIZE)
                val next = activityTimeAt(body, start)
                if (!plausibleMs(before) || before >= next || next - before > MAX_GAP_MS) break
                start -= ACTIVITY_RECORD_SIZE
            }
            return start
        }
        at++
    }
    at = 0
    while (at + ACTIVITY_RECORD_SIZE <= body.size) {
        if ((body.size - at) % ACTIVITY_RECORD_SIZE == 0 && plausibleMs(activityTimeAt(body, at))) return at
        at++
    }
    return body.size
}

/**
 * Liest die Sätze aus einer Antwort auf den Fetch von /Activity/TrendData (mit Kopf).
 *
 * Gelesen wird bis zum ersten Satz, der nicht passt: Hinter den echten Sätzen stehen leere
 * oder alte Plätze. Anders als in der Vorlage muss ein Folgesatz nicht im 10-Minuten-Takt
 * liegen, nur später als sein Vorgänger und höchstens eine Woche: Der einzige bekannte Satz
 * einer 9 Baro lag nicht auf dem Raster (Uhr gerade erst geladen). [ANNAHME]
 */
fun decodeActivity(body: ByteArray): ActivityPage {
    val out = ArrayList<ActivityRecord>()
    var at = activityStart(body)
    var previous = 0L
    var cutShort = false
    while (at + ACTIVITY_RECORD_SIZE <= body.size && out.size < MAX_RECORDS) {
        val ms = activityTimeAt(body, at)
        if (!plausibleMs(ms)) break
        if (previous != 0L && (ms <= previous || ms - previous > MAX_GAP_MS)) {
            cutShort = ms > previous
            break
        }
        out.add(ActivityRecord(body.copyOfRange(at, at + ACTIVITY_RECORD_SIZE)))
        previous = ms
        at += ACTIVITY_RECORD_SIZE
    }
    return ActivityPage(out, cutShort)
}

/**
 * Ein Wert aus /Activity/Moments/Sync/Data (8 Byte), alle 30 Minuten.
 *
 *   0..3  uint32  Zeitstempel, Unix-Sekunden
 *   4     uint8   Ressourcen in Prozent
 *   5     uint8   Stresszustand, Zählung der Uhr (Bedeutung der Werte nicht belegt)
 *   6..7          ungedeutet
 */
class RecoveryRecord(val raw: ByteArray) {
    init {
        require(raw.size == RECOVERY_RECORD_SIZE) { "RecoveryRecord: ${raw.size} Byte" }
    }

    val timeS: Long get() = u32(raw, 0)
    val timeMs: Long get() = timeS * 1000
    val balance: Int get() = u8(raw, 4)
    val stressState: Int get() = u8(raw, 5)
}

/** Ein Ressourcen-Wert aus Zahlen statt von der Uhr (Import): dieselben 8 Byte, die ungedeuteten bleiben 0. */
fun recoveryRecordOf(timeS: Long, balance: Int, stressState: Int): RecoveryRecord {
    require(balance in 0..255 && stressState in 0..255) { "balance $balance, stressState $stressState" }
    val raw = ByteArray(RECOVERY_RECORD_SIZE)
    le32(timeS).copyInto(raw, 0)
    raw[4] = balance.toByte()
    raw[5] = stressState.toByte()
    return RecoveryRecord(raw)
}

private fun plausibleS(seconds: Long) = seconds in (EARLIEST_MS / 1000)..(LATEST_MS / 1000)

private fun recoveryTimeAt(body: ByteArray, at: Int): Long = if (at + 4 > body.size) 0 else u32(body, at)

private fun recoveryStart(body: ByteArray): Int {
    var at = 0
    while (at + 2 * RECOVERY_RECORD_SIZE <= body.size) {
        val first = recoveryTimeAt(body, at)
        val second = recoveryTimeAt(body, at + RECOVERY_RECORD_SIZE)
        if (plausibleS(first) && plausibleS(second) && second - first == RECOVERY_INTERVAL_S) return at
        at++
    }
    at = 0
    while (at + RECOVERY_RECORD_SIZE <= body.size) {
        if ((body.size - at) % RECOVERY_RECORD_SIZE == 0 && plausibleS(recoveryTimeAt(body, at))) return at
        at++
    }
    return body.size
}

/** Liest die Sätze aus einer Antwort auf den Fetch von /Activity/Moments/Sync/Data. Regeln wie in der Vorlage. */
fun decodeRecovery(body: ByteArray): List<RecoveryRecord> {
    val out = ArrayList<RecoveryRecord>()
    var at = recoveryStart(body)
    var previous = 0L
    while (at + RECOVERY_RECORD_SIZE <= body.size && out.size < MAX_RECORDS) {
        val seconds = recoveryTimeAt(body, at)
        if (!plausibleS(seconds)) break
        if (u8(body, at + 4) > 100) break // ein Prozentwert
        if (previous != 0L) {
            val gap = seconds - previous
            if (gap <= 0 || gap % RECOVERY_INTERVAL_S != 0L || gap > MAX_GAP_MS / 1000) break
        }
        out.add(RecoveryRecord(body.copyOfRange(at, at + RECOVERY_RECORD_SIZE)))
        previous = seconds
        at += RECOVERY_RECORD_SIZE
    }
    return out
}

/** Bestand und neu Gelesenes zusammenführen: je Block ein Satz, der zuletzt gelesene gilt. Zeitlich sortiert. */
fun mergeActivity(known: List<ActivityRecord>, fresh: List<ActivityRecord>): List<ActivityRecord> {
    val byTime = HashMap<Long, ActivityRecord>(known.size + fresh.size)
    for (record in known) byTime[record.timeMs] = record
    for (record in fresh) byTime[record.timeMs] = record
    return byTime.values.sortedBy { it.timeMs }
}

fun mergeRecovery(known: List<RecoveryRecord>, fresh: List<RecoveryRecord>): List<RecoveryRecord> {
    val byTime = HashMap<Long, RecoveryRecord>(known.size + fresh.size)
    for (record in known) byTime[record.timeS] = record
    for (record in fresh) byTime[record.timeS] = record
    return byTime.values.sortedBy { it.timeS }
}

/** Alles, was an Gesundheitsdaten auf dem Gerät liegt. Alle Listen zeitlich sortiert. */
class HealthData(val activity: List<ActivityRecord>, val recovery: List<RecoveryRecord>, val sleep: List<SleepRecord> = emptyList()) {
    val isEmpty: Boolean get() = activity.isEmpty() && recovery.isEmpty() && sleep.isEmpty()

    companion object {
        val EMPTY = HealthData(emptyList(), emptyList())
    }
}

/** Ein Kalendertag in der Zeitzone des Handys. */
class HealthDay(
    val date: LocalDate,
    /** Blöcke des Tages in zeitlicher Reihenfolge. */
    val blocks: List<ActivityRecord>,
    val recovery: List<RecoveryRecord>,
    /** Die Nacht, die an diesem Tag endete. */
    val night: SleepNight? = null,
) {
    val steps: Int = blocks.sumOf { it.steps }
    val energyKcal: Double = blocks.sumOf { it.energyKcal }
    private val rates = blocks.map { it.heartRate }.filter { it > 0 }
    val hrMin: Int? = rates.minOrNull()
    val hrMax: Int? = rates.maxOrNull()
    val hrAvg: Double? = if (rates.isEmpty()) null else rates.average()

    /**
     * Ruhepuls als eigene Rechnung: der niedrigste Mittelwert aus drei aufeinanderfolgenden
     * Blöcken (30 Minuten) des Tages. Ein einzelner tiefer Block wäre zu anfällig für Messfehler
     * des optischen Sensors. Die Uhr selbst zeigt etwas Ähnliches, den tiefsten Wert der letzten
     * zwölf Stunden.
     */
    val restingHr: Double? = run {
        var best: Double? = null
        for (i in 0..blocks.size - 3) {
            val a = blocks[i]
            val b = blocks[i + 1]
            val c = blocks[i + 2]
            if (a.heartRate == 0 || b.heartRate == 0 || c.heartRate == 0) continue
            if (b.timeMs - a.timeMs != ACTIVITY_INTERVAL_MS || c.timeMs - b.timeMs != ACTIVITY_INTERVAL_MS) continue
            val mean = (a.heartRate + b.heartRate + c.heartRate) / 3.0
            if (best == null || mean < best) best = mean
        }
        best
    }

    val balanceLow: Int? = recovery.minOfOrNull { it.balance }
    val balanceHigh: Int? = recovery.maxOfOrNull { it.balance }

    fun value(metric: HealthMetric): Double? = when (metric) {
        HealthMetric.STEPS -> if (blocks.isEmpty()) null else steps.toDouble()
        HealthMetric.ENERGY -> if (blocks.isEmpty()) null else energyKcal
        HealthMetric.RESTING_HR -> restingHr
        HealthMetric.HR_AVG -> hrAvg
        HealthMetric.RESOURCES -> balanceHigh?.toDouble()
        HealthMetric.SLEEP -> night?.let { it.asleepS / 3600.0 }
        HealthMetric.DEEP_SLEEP -> night?.let { it.deepS / 3600.0 }
        HealthMetric.SLEEP_QUALITY -> night?.quality
        HealthMetric.SLEEP_HR -> night?.hrAvg
    }
}

/** Was sich über Tage vergleichen lässt. Beide Namen als Felder, damit ein Sprachwechsel sofort wirkt. */
enum class HealthMetric(
    private val de: String,
    private val en: String,
    private val unitDe: String,
    private val unitEn: String,
    val digits: Int,
    /** true: Tageswerte summieren sich (Schritte); false: Messwert (Puls). */
    val additive: Boolean,
    /** true: Der Wert ist eine Dauer in Stunden und wird als Stunden und Minuten gezeigt. */
    val hours: Boolean = false,
) {
    STEPS("Schritte", "Steps", "", "", 0, true),
    ENERGY("Aktive Energie", "Active energy", "kcal", "kcal", 0, true),
    RESTING_HR("Ruhepuls", "Resting heart rate", "bpm", "bpm", 0, false),
    HR_AVG("Ø Puls", "Avg heart rate", "bpm", "bpm", 0, false),
    RESOURCES("Ressourcen (Tageshoch)", "Resources (daily high)", "%", "%", 0, false),
    SLEEP("Schlaf", "Sleep", "h", "h", 1, true, hours = true),
    DEEP_SLEEP("Tiefschlaf", "Deep sleep", "h", "h", 1, true, hours = true),
    SLEEP_QUALITY("Schlafgüte", "Sleep quality", "%", "%", 0, false),
    SLEEP_HR("Ø Puls im Schlaf", "Avg heart rate asleep", "bpm", "bpm", 0, false),
    ;

    /** Gehört zum Schlaf: nur zu zeigen, wenn Nächte vorliegen. */
    val sleep: Boolean get() = this == SLEEP || this == DEEP_SLEEP || this == SLEEP_QUALITY || this == SLEEP_HR


    val label: String get() = tr(de, en)
    val unit: String get() = tr(unitDe, unitEn)
}

/** Teilt die Sätze nach Kalendertagen der Zone auf. Nur Tage mit Daten, aufsteigend. */
fun healthDays(data: HealthData, zone: ZoneId): List<HealthDay> {
    fun dateOf(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
    val blocks = data.activity.groupBy { dateOf(it.timeMs) }
    val recovery = data.recovery.groupBy { dateOf(it.timeMs) }
    val nights = sleepNights(data.sleep, zone).associateBy { it.date }
    return (blocks.keys + recovery.keys + nights.keys).sorted().map { date ->
        HealthDay(date, blocks[date] ?: emptyList(), recovery[date] ?: emptyList(), nights[date])
    }
}

/** Zeitraum des Verlaufs: wie viele Balken und was ein Balken umfasst. */
enum class TrendSpan(private val de: String, private val en: String, val bars: Int, val unit: ChronoUnit) {
    WEEK("7 Tage", "7 days", 7, ChronoUnit.DAYS),
    MONTH("4 Wochen", "4 weeks", 28, ChronoUnit.DAYS),
    HALF_YEAR("6 Monate", "6 months", 26, ChronoUnit.WEEKS),
    YEAR("1 Jahr", "1 year", 12, ChronoUnit.MONTHS),
    ;

    val label: String get() = tr(de, en)

    /** Ein Balken ist ein einzelner Tag. */
    val daily: Boolean get() = unit == ChronoUnit.DAYS
}

/** Ein Balken des Verlaufs: der Tageswert bzw. der Durchschnitt der Tage mit Daten im Zeitraum. */
class TrendPoint(val from: LocalDate, val to: LocalDate, val value: Double?, val days: Int)

/**
 * Die Balken bis einschließlich [end]. Wochen beginnen am Montag, Monate am Ersten. Für Wochen
 * und Monate steht je Balken der Durchschnitt je Tag, damit auch ein angefangener Zeitraum
 * vergleichbar bleibt. Tage ohne Daten zählen nicht mit; ein Zeitraum ganz ohne Daten hat
 * keinen Wert und wird als Lücke gezeichnet, nicht als null Schritte.
 */
fun trend(days: List<HealthDay>, metric: HealthMetric, span: TrendSpan, end: LocalDate): List<TrendPoint> {
    val byDate = days.associateBy { it.date }
    val lastStart = when (span.unit) {
        ChronoUnit.WEEKS -> end.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        ChronoUnit.MONTHS -> end.withDayOfMonth(1)
        else -> end
    }
    return List(span.bars) { index ->
        val back = (span.bars - 1 - index).toLong()
        val from = lastStart.minus(back, span.unit)
        val to = minOf(from.plus(1, span.unit).minusDays(1), end)
        var sum = 0.0
        var count = 0
        var date = from
        while (!date.isAfter(to)) {
            byDate[date]?.value(metric)?.let { sum += it; count++ }
            date = date.plusDays(1)
        }
        TrendPoint(from, to, if (count == 0) null else sum / count, count)
    }
}

/** Kennzahlen eines Verlaufs. */
class TrendStats(
    /** Durchschnitt je Tag über alle Tage mit Daten. */
    val mean: Double,
    val low: Double,
    val high: Double,
    val daysWithData: Int,
    /** Durchschnitt je Tag im gleich langen Zeitraum davor; null, wenn dort nichts liegt. */
    val previousMean: Double?,
)

fun trendStats(days: List<HealthDay>, metric: HealthMetric, span: TrendSpan, end: LocalDate): TrendStats? {
    val points = trend(days, metric, span, end)
    val from = points.first().from
    val values = days.filter { !it.date.isBefore(from) && !it.date.isAfter(end) }.mapNotNull { it.value(metric) }
    if (values.isEmpty()) return null
    val length = ChronoUnit.DAYS.between(from, end) + 1
    val before = days.filter { it.date.isBefore(from) && !it.date.isBefore(from.minusDays(length)) }.mapNotNull { it.value(metric) }
    return TrendStats(values.average(), values.min(), values.max(), values.size, if (before.isEmpty()) null else before.average())
}

/** Gleitender Mittelwert über [window] Tage, endend am jeweiligen Tag; braucht mindestens [atLeast] Werte. */
fun rollingMean(values: List<Double?>, window: Int, atLeast: Int): List<Double?> = List(values.size) { index ->
    val part = values.subList(maxOf(0, index - window + 1), index + 1).filterNotNull()
    if (part.size < atLeast) null else part.average()
}

/** Der übliche Bereich eines Messwerts: Mittel und Streuung der Tage vor [before]. */
class Baseline(val mean: Double, val deviation: Double, val days: Int) {
    val low: Double get() = mean - deviation
    val high: Double get() = mean + deviation
}

/** Aus den [window] Tagen vor [before]; null, wenn dort weniger als [atLeast] Tage mit Wert liegen. */
fun baseline(days: List<HealthDay>, metric: HealthMetric, before: LocalDate, window: Int = 28, atLeast: Int = 7): Baseline? {
    val values = days.filter { it.date.isBefore(before) && !it.date.isBefore(before.minusDays(window.toLong())) }.mapNotNull { it.value(metric) }
    if (values.size < atLeast) return null
    val mean = values.average()
    val variance = values.sumOf { (it - mean) * (it - mean) } / values.size
    return Baseline(mean, sqrt(variance), values.size)
}

/** Durchschnitt je Wochentag, Montag zuerst; null für Wochentage ohne Daten. */
fun weekdayMeans(days: List<HealthDay>, metric: HealthMetric, from: LocalDate, to: LocalDate): List<Double?> {
    val sums = DoubleArray(7)
    val counts = IntArray(7)
    for (day in days) {
        if (day.date.isBefore(from) || day.date.isAfter(to)) continue
        val value = day.value(metric) ?: continue
        val index = day.date.dayOfWeek.value - 1
        sums[index] += value
        counts[index]++
    }
    return List(7) { if (counts[it] == 0) null else sums[it] / counts[it] }
}

/**
 * Die 10-Minuten-Blöcke als CSV: eine Zeile je Block, Zeit mit Zonenversatz (ISO 8601),
 * Dezimalpunkt, Komma als Trenner. Ohne Pulswert bleibt das Feld leer.
 */
fun activityCsv(activity: List<ActivityRecord>, zone: ZoneId): String = buildString {
    append("time,steps,active_energy_kcal,heart_rate_bpm\n")
    for (record in activity) {
        val time = Instant.ofEpochMilli(record.timeMs).atZone(zone).toOffsetDateTime()
        append(time).append(',').append(record.steps).append(',')
        append(String.format(java.util.Locale.ROOT, "%.2f", record.energyKcal)).append(',')
        if (record.heartRate > 0) append(record.heartRate)
        append('\n')
    }
}

/** Die Tageswerte als CSV: eine Zeile je Kalendertag. */
fun daysCsv(days: List<HealthDay>): String = buildString {
    append("date,steps,active_energy_kcal,resting_hr_bpm,hr_min_bpm,hr_avg_bpm,hr_max_bpm,blocks,resources_low_pct,resources_high_pct,")
    append("sleep_min,deep_sleep_min,awake_min,sleep_segments,sleep_quality_pct,sleep_hr_avg_bpm,sleep_hr_min_bpm\n")
    fun one(value: Double?) = value?.let { String.format(java.util.Locale.ROOT, "%.1f", it) } ?: ""
    for (day in days) {
        append(day.date).append(',').append(day.steps).append(',').append(one(day.energyKcal)).append(',')
        append(one(day.restingHr)).append(',').append(day.hrMin ?: "").append(',').append(one(day.hrAvg)).append(',')
        append(day.hrMax ?: "").append(',').append(day.blocks.size).append(',')
        append(day.balanceLow ?: "").append(',').append(day.balanceHigh ?: "").append(',')
        val night = day.night
        append(one(night?.let { it.asleepS / 60.0 })).append(',').append(one(night?.let { it.deepS / 60.0 })).append(',')
        append(one(night?.let { it.awakeS / 60.0 })).append(',').append(night?.segments?.size ?: "").append(',')
        append(one(night?.quality)).append(',').append(one(night?.hrAvg)).append(',').append(one(night?.hrMin)).append('\n')
    }
}
