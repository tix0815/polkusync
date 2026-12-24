package polkusync.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/*
 * Schlaf: die Datei, die die Uhr auf Anfrage anlegt (docs/protocol-notes.md, 13.6 und 13.8).
 *
 * Ein Container "SBEM0102": nach der Kennung eine Folge [id:u8][Länge:u8][Wert] wie im Workout
 * (Sbem.kt), aber ohne Descriptor-Tabelle; die ids stehen fest. Dass es so ist und was die ids
 * 2 bis 8, 13 und 14 bedeuten, stammt aus ref/harbour-suuntosync (MIT, Copyright (c) 2026
 * Jarno), src/ble/sleepdecoder.*; dort an einer Suunto Race gegen die Zahlen der Suunto-Cloud
 * geprüft. Eine Race liefert mehr (Schlafphasen, HRV, SpO2); das wird hier überlesen.
 *
 * An der eigenen Uhr (9 Baro) besteht die Datei aus Einträgen, die je mit Chunk 14 beginnen,
 * und je Schlafabschnitt sind es drei:
 *
 *   14 Zeit, 13 Quelle, 1 = 0     der Abschnitt beginnt
 *   14 Zeit, 13 Quelle, 1 = 1     der Abschnitt endet
 *   14 Zeit, 13 Quelle, 2 bis 8   die Zusammenfassung, mit der Zeit des Beginns
 *
 *   id 14  uint64   Zeit des Eintrags, Mikrosekunden seit 1970
 *   id 13  Text     "suunto-247-sleep-<Seriennummer>"
 *   id 1   uint8    Marke: 0 Beginn, 1 Ende
 *   id 2   uint64   Beginn des Abschnitts, gleich der Zeit des Eintrags
 *   id 3   float32  Dauer in Sekunden (ganzzahlig, die Spanne der beiden Marken aufgerundet)
 *   id 4   float32  laut Referenz die Einschlafzeit; an der 9 Baro immer 0
 *   id 5   uint8    Güte in Prozent, 255 = kein Wert
 *   id 6   float32  Tiefschlaf in Sekunden
 *   id 7   float32  niedrigster Puls in Hertz, 0 = kein Wert
 *   id 8   float32  mittlerer Puls in Hertz; fehlt, wenn kein Puls gemessen wurde
 *
 * [ANNAHME] Die Zeiten sind Weltzeit. Dafür spricht, dass Einschlafen und Aufwachen in den
 * Sommermonaten beide um rund eine Stunde früher gestempelt sind als im Winter.
 * [ANNAHME] Die Deutung der Marken (id 1) ist aus den Daten abgelesen, nicht aus einer Quelle.
 * Mit der Anzeige der Uhr oder der Suunto-App ist noch nichts davon verglichen.
 */

private val SLEEP_MAGIC = "SBEM0102".toByteArray(Charsets.US_ASCII)

private const val ID_MARK = 1
private const val ID_START = 2
private const val ID_DURATION = 3
private const val ID_QUALITY = 5
private const val ID_DEEP = 6
private const val ID_HR_MIN = 7
private const val ID_HR_AVG = 8
private const val ID_ENTRY = 14

/** Zeiten außerhalb davon sind keine: 2015 bis 2100. */
private const val SLEEP_EARLIEST_MS = 1_420_070_400_000L
private const val SLEEP_LATEST_MS = 4_102_444_800_000L

private class Tlv(val id: Int, val at: Int, val valueAt: Int, val length: Int) {
    val end: Int get() = valueAt + length
}

/** Die Chunks ab [from]. Hört am ersten unvollständigen auf: Was davor steht, bleibt brauchbar. */
private fun tlvs(buf: ByteArray, from: Int): List<Tlv> {
    val out = ArrayList<Tlv>()
    var pos = from
    while (pos + 2 <= buf.size) {
        val id = u8(buf, pos)
        // Erweiterte ids kommen in der Schlafdatei nicht vor; lieber aufhören als raten (wie Sbem.kt).
        if (id == 0xFF) break
        var length = u8(buf, pos + 1).toLong()
        var valueAt = pos + 2
        if (length == 0xFFL) {
            if (valueAt + 4 > buf.size) break
            length = u32(buf, valueAt)
            valueAt += 4
        }
        if (valueAt + length > buf.size) break
        out.add(Tlv(id, pos, valueAt, length.toInt()))
        pos = valueAt + length.toInt()
    }
    return out
}

private fun float(buf: ByteArray, chunk: Tlv): Float = if (chunk.length == 4) Float.fromBits(u32(buf, chunk.valueAt).toInt()) else 0f

private fun micros(buf: ByteArray, chunk: Tlv): Long = if (chunk.length == 8) u64(buf, chunk.valueAt) / 1000 else 0L

/**
 * Ein Schlafabschnitt: die Einträge der Uhr dazu (Marken und Zusammenfassung), unverändert in
 * [raw]. Die Uhr teilt eine Nacht in mehrere Abschnitte, wenn man zwischendurch wach war.
 */
class SleepRecord(val raw: ByteArray) {
    /** Beginn und Ende in Unix-Millisekunden. */
    val startMs: Long
    val endMs: Long
    val durationS: Int
    val deepS: Int

    /** Güte in Prozent, wie die Uhr sie nennt; null ohne Wert. */
    val quality: Int?

    /** Puls in Schlägen je Minute; null ohne Messung. */
    val hrMin: Double?
    val hrAvg: Double?

    init {
        var entryMs = 0L
        var marked: Long? = null
        var start = 0L
        var duration = 0f
        var deep = 0f
        var grade: Int? = null
        var low = 0f
        var mean = 0f
        for (chunk in tlvs(raw, 0)) {
            when (chunk.id) {
                ID_ENTRY -> entryMs = micros(raw, chunk)
                ID_MARK -> if (chunk.length == 1 && u8(raw, chunk.valueAt) == 1) marked = entryMs
                ID_START -> start = micros(raw, chunk)
                ID_DURATION -> duration = float(raw, chunk)
                ID_QUALITY -> if (chunk.length == 1) grade = u8(raw, chunk.valueAt).takeIf { it <= 100 }
                ID_DEEP -> deep = float(raw, chunk)
                ID_HR_MIN -> low = float(raw, chunk)
                ID_HR_AVG -> mean = float(raw, chunk)
            }
        }
        // Die Zusammenfassung ist der letzte Eintrag; ohne id 2 gilt dessen eigene Zeit.
        startMs = if (start != 0L) start else entryMs
        durationS = if (duration.isFinite() && duration > 0f) duration.roundToInt() else 0
        deepS = if (deep.isFinite() && deep > 0f) deep.roundToInt().coerceAtMost(durationS) else 0
        endMs = marked?.takeIf { it > startMs } ?: (startMs + durationS * 1000L)
        quality = grade
        hrMin = low.takeIf { it.isFinite() && it > 0f }?.let { it * 60.0 }
        hrAvg = mean.takeIf { it.isFinite() && it > 0f }?.let { it * 60.0 }
    }

    val valid: Boolean get() = startMs in SLEEP_EARLIEST_MS..SLEEP_LATEST_MS && durationS > 0
}

/**
 * Liest eine Schlafdatei: je Abschnitt ein Satz, zeitlich sortiert. Ein Abschnitt reicht von
 * seinen Marken bis einschließlich des Eintrags mit der Zusammenfassung. Marken ohne
 * Zusammenfassung am Ende (ein Schlaf, der noch läuft) fallen weg, ebenso ein letzter
 * Abschnitt, hinter dem die Datei mitten in einem Chunk endet.
 */
fun decodeSleep(file: ByteArray): List<SleepRecord> {
    if (file.size < 8 || !file.copyOfRange(0, 8).contentEquals(SLEEP_MAGIC)) {
        throw SbemException(tr("keine Schlafdatei (SBEM0102)", "not a sleep file (SBEM0102)"))
    }
    val out = ArrayList<SleepRecord>()
    var groupAt = -1
    var summary = false
    var end = 8
    fun close(until: Int) {
        if (groupAt >= 0 && summary) SleepRecord(file.copyOfRange(groupAt, until)).takeIf { it.valid }?.let(out::add)
    }
    for (chunk in tlvs(file, 8)) {
        if (chunk.id == ID_ENTRY) {
            if (summary) {
                close(chunk.at)
                groupAt = chunk.at
                summary = false
            } else if (groupAt < 0) {
                groupAt = chunk.at
            }
        } else if (chunk.id == ID_START && groupAt >= 0) {
            summary = true
        }
        end = chunk.end
    }
    if (end == file.size) close(end)
    return mergeSleep(emptyList(), out)
}

/**
 * Ein Abschnitt aus Zahlen statt aus der Datei der Uhr (Import aus dem Konto-Export der
 * Suunto-App): ein einzelner Eintrag mit den Chunks der Zusammenfassung. Die Marken, die
 * Kennung der Uhr (id 13) und die id 4 fehlen, weil der Export sie nicht nennt. Puls in Hertz
 * wie in der Datei der Uhr; null lässt den Chunk weg.
 */
fun sleepRecordOf(startMs: Long, durationS: Float, deepS: Float?, quality: Int?, hrMinHz: Float?, hrAvgHz: Float?): SleepRecord {
    val out = java.io.ByteArrayOutputStream(64)
    fun chunk(id: Int, value: ByteArray) {
        out.write(id)
        out.write(value.size)
        out.write(value)
    }
    fun f32(value: Float) = le32(value.toRawBits().toLong() and 0xFFFFFFFFL)
    chunk(ID_ENTRY, le64(startMs * 1000))
    chunk(ID_START, le64(startMs * 1000))
    chunk(ID_DURATION, f32(durationS))
    if (quality != null) chunk(ID_QUALITY, byteArrayOf(quality.toByte()))
    if (deepS != null) chunk(ID_DEEP, f32(deepS))
    if (hrMinHz != null) chunk(ID_HR_MIN, f32(hrMinHz))
    if (hrAvgHz != null) chunk(ID_HR_AVG, f32(hrAvgHz))
    return SleepRecord(out.toByteArray())
}

/** Bestand und neu Gelesenes zusammenführen: je Beginn ein Abschnitt, der zuletzt gelesene gilt. Zeitlich sortiert. */
fun mergeSleep(known: List<SleepRecord>, fresh: List<SleepRecord>): List<SleepRecord> {
    val byStart = HashMap<Long, SleepRecord>(known.size + fresh.size)
    for (record in known) byStart[record.startMs] = record
    for (record in fresh) byStart[record.startMs] = record
    return byStart.values.sortedBy { it.startMs }
}

/** Die Abschnitte wieder als Datei im Format der Uhr: so liegen sie auf dem Gerät. */
fun sleepFile(records: List<SleepRecord>): ByteArray {
    val out = java.io.ByteArrayOutputStream(8 + records.sumOf { it.raw.size })
    out.write(SLEEP_MAGIC)
    for (record in records) out.write(record.raw)
    return out.toByteArray()
}

/**
 * Eine Nacht: alle Abschnitte, die zwischen 12 Uhr und 12 Uhr des Folgetags beginnen. Sie
 * gehört zu dem Tag, an dem sie endet ([date], der Tag des Aufwachens).
 *
 * Die Summen sind Rechnungen dieser App; die Uhr liefert nur die Abschnitte.
 */
class SleepNight(val date: LocalDate, val segments: List<SleepRecord>) {
    val startMs: Long = segments.first().startMs
    val endMs: Long = segments.maxOf { it.endMs }

    /** Geschlafen: die Summe der Abschnitte. */
    val asleepS: Int = segments.sumOf { it.durationS }
    val deepS: Int = segments.sumOf { it.deepS }

    /** Vom ersten Einschlafen bis zum letzten Aufwachen. */
    val spanS: Int = ((endMs - startMs) / 1000).toInt()

    /** Wach dazwischen: die Lücken zwischen den Abschnitten. */
    val awakeS: Int = (spanS - asleepS).coerceAtLeast(0)
    val interruptions: Int get() = segments.size - 1

    /** Güte der Abschnitte, nach ihrer Dauer gewichtet. */
    val quality: Double? = weighted { it.quality?.toDouble() }

    /** Mittlerer Puls der Abschnitte, nach ihrer Dauer gewichtet. */
    val hrAvg: Double? = weighted { it.hrAvg }
    val hrMin: Double? = segments.mapNotNull { it.hrMin }.minOrNull()

    private fun weighted(value: (SleepRecord) -> Double?): Double? {
        var sum = 0.0
        var weight = 0.0
        for (segment in segments) {
            val v = value(segment) ?: continue
            sum += v * segment.durationS
            weight += segment.durationS
        }
        return if (weight > 0) sum / weight else null
    }
}

/** Fasst die Abschnitte zu Nächten zusammen. Aufsteigend nach Tag. */
fun sleepNights(sleep: List<SleepRecord>, zone: ZoneId): List<SleepNight> =
    sleep.sortedBy { it.startMs }
        .groupBy { Instant.ofEpochMilli(it.startMs).atZone(zone).plusHours(12).toLocalDate() }
        .map { (date, segments) -> SleepNight(date, segments) }
        .sortedBy { it.date }

/** Uhrzeit als Minuten nach 12 Uhr mittags: So liegen Abend und Morgen einer Nacht nebeneinander (0 bis 1440). */
fun minutesAfterNoon(timeMs: Long, zone: ZoneId): Int {
    val time = Instant.ofEpochMilli(timeMs).atZone(zone).toLocalTime()
    return (time.hour * 60 + time.minute + 720) % 1440
}

/** Wie regelmäßig die Schlafzeiten sind: Mittel und Streuung von Einschlafen und Aufwachen. */
class SleepRhythm(
    /** Minuten nach 12 Uhr mittags. */
    val bedtime: Double,
    val bedtimeDeviation: Double,
    val wake: Double,
    val wakeDeviation: Double,
    val nights: Int,
)

/** Null bei weniger als [atLeast] Nächten. */
fun sleepRhythm(nights: List<SleepNight>, zone: ZoneId, atLeast: Int = 3): SleepRhythm? {
    if (nights.size < atLeast) return null
    val beds = nights.map { minutesAfterNoon(it.startMs, zone).toDouble() }
    val wakes = nights.map { minutesAfterNoon(it.endMs, zone).toDouble() }
    fun deviation(values: List<Double>): Double {
        val mean = values.average()
        return kotlin.math.sqrt(values.sumOf { (it - mean) * (it - mean) } / values.size)
    }
    return SleepRhythm(beds.average(), deviation(beds), wakes.average(), deviation(wakes), nights.size)
}

/** Die Abschnitte als CSV: eine Zeile je Abschnitt, Zeiten mit Zonenversatz, leere Felder ohne Wert. */
fun sleepCsv(sleep: List<SleepRecord>, zone: ZoneId): String = buildString {
    append("night,start,end,asleep_min,deep_min,quality_pct,hr_min_bpm,hr_avg_bpm\n")
    fun one(value: Double?) = value?.let { String.format(java.util.Locale.ROOT, "%.1f", it) } ?: ""
    for (night in sleepNights(sleep, zone)) {
        for (segment in night.segments) {
            append(night.date).append(',')
            append(Instant.ofEpochMilli(segment.startMs).atZone(zone).toOffsetDateTime().withNano(0)).append(',')
            append(Instant.ofEpochMilli(segment.endMs).atZone(zone).toOffsetDateTime().withNano(0)).append(',')
            append(one(segment.durationS / 60.0)).append(',').append(one(segment.deepS / 60.0)).append(',')
            append(segment.quality ?: "").append(',').append(one(segment.hrMin)).append(',').append(one(segment.hrAvg)).append('\n')
        }
    }
}
