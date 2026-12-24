package polkusync.core

import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs

/*
 * Uhrzeit und Zeitzone der Uhr: /Settings/General/TimeZoneInfo.
 *
 * Ein Schreibzugriff. Pfad, Typcode und Aufbau stammen aus einem Mitschnitt der Original-App
 * an einer Suunto 9 Baro; die Namen der Felder nennt die Uhr dort selbst
 * (docs/protocol-notes.md, 13.4). Die Original-App schreibt diesen Wert bei jedem Verbinden.
 *
 * Geschrieben wird nur, was der Mitschnitt deckt: Vorher liest die App den Wert der Uhr und
 * schreibt nicht, wenn er anders aufgebaut ist als erwartet (anderes Modell, andere Firmware).
 */

const val CLOCK_PATH = "/Settings/General/TimeZoneInfo"

/** Der Versatz der Ortszeit in Minuten, wie die Uhr ihn gerade rechnet (int16). Nur gelesen. */
const val LOCAL_OFFSET_PATH = "/Settings/User/Time/LocalTime/Offset"

private const val CLOCK_TYPE = 0x3510

/** Feste Felder und Offsets; dahinter beginnt die Liste der Umstellzeitpunkte. */
private const val CLOCK_FIXED = 32

/** Die Länge steht in einem Byte; was die Original-App jenseits von 127 täte, ist nicht bekannt. */
private const val CLOCK_MAX = 124

/** Der Wert der Uhr, Feld für Feld mit den Namen, die die Uhr selbst nennt. */
data class WatchClock(
    /** Unix-Sekunden, UTC. */
    val utcTime: Long,
    /** Versatz der Normalzeit gegen UTC in Minuten. */
    val utcOffset: Int,
    /** Versatz in der Sommerzeit in Minuten. Im Mitschnitt (Winter) 60 mehr als [utcOffset]. */
    val dstOffset: Int,
    val dstActive: Boolean,
    /** Unix-Sekunden; im Mitschnitt die letzte Umstellung und die beiden nächsten. */
    val dstChangeTimes: List<Long>,
    /** Name der Zone in der Form `Europe/Helsinki`. */
    val tzName: String,
    val tzShort: String = "",
    val locationName: String = "",
) {
    /** Versatz der Ortszeit in Minuten, wenn [dstActive] zwischen den beiden Versätzen wählt (Annahme). */
    val localOffset: Int get() = if (dstActive) dstOffset else utcOffset
}

private fun WatchClock.struct(): ByteArray {
    val name = tzName.toByteArray(Charsets.UTF_8)
    val short = tzShort.toByteArray(Charsets.UTF_8)
    val location = locationName.toByteArray(Charsets.UTF_8)
    val nameAt = CLOCK_FIXED + 4 * dstChangeTimes.size
    val shortAt = nameAt + name.size + 1
    val locationAt = shortAt + short.size + 1
    val zero = byteArrayOf(0)
    return le32(utcTime) + le16(utcOffset) + le16(dstOffset) +
        byteArrayOf(if (dstActive) 1 else 0, 0, 0, 0) +
        le32(dstChangeTimes.size.toLong()) + le32(CLOCK_FIXED.toLong()) +
        le32(nameAt.toLong()) + le32(shortAt.toLong()) + le32(locationAt.toLong()) +
        dstChangeTimes.fold(ByteArray(0)) { all, time -> all + le32(time) } +
        name + zero + short + zero + location + zero
}

internal fun parseClockStruct(s: ByteArray): WatchClock? {
    if (s.size < CLOCK_FIXED) return null
    val count = u16(s, 12)
    val nameAt = u32(s, 20)
    if (u32(s, 16) != CLOCK_FIXED.toLong() || nameAt != CLOCK_FIXED + 4L * count || nameAt >= s.size) return null
    var at = nameAt.toInt()
    val texts = ArrayList<String>()
    for (field in 0 until 3) {
        if (u32(s, 20 + 4 * field) != at.toLong()) return null
        var end = at
        while (end < s.size && s[end].toInt() != 0) end++
        if (end == s.size) return null
        texts.add(String(s, at, end - at, Charsets.UTF_8))
        at = end + 1
    }
    if (at != s.size) return null
    return WatchClock(
        utcTime = u32(s, 0),
        utcOffset = i16(s, 4),
        dstOffset = i16(s, 6),
        dstActive = u8(s, 8) != 0,
        dstChangeTimes = List(count) { u32(s, CLOCK_FIXED + 4 * it) },
        tzName = texts[0],
        tzShort = texts[1],
        locationName = texts[2],
    )
}

/**
 * Die Parameter des PUT, wie die Original-App sie sendet: ein Parameter vom Typ 0x3510, davor
 * Länge, `14` und `34 00 00`. null, wenn der Wert nicht in die bekannte Form passt.
 */
fun clockParameters(clock: WatchClock): ByteArray? {
    if (clock.utcTime !in 0..0xFFFFFFFFL || clock.dstChangeTimes.any { it !in 0..0xFFFFFFFFL }) return null
    if (listOf(clock.tzName, clock.tzShort, clock.locationName).any { 0.toChar() in it }) return null
    val struct = clock.struct()
    if (struct.size > CLOCK_MAX) return null
    return byteArrayOf(0x01) + le16(CLOCK_TYPE) + byteArrayOf((struct.size + 3).toByte(), 0x14, 0x34, 0x00, 0x00) + struct
}

/** Die Parameter eines PUT wieder lesen (für die Tests gegen den Mitschnitt). */
internal fun parseClockParameters(parameters: ByteArray): WatchClock? {
    if (parameters.size < 8 || parameters[0].toInt() != 1 || u16(parameters, 1) != CLOCK_TYPE) return null
    if (u8(parameters, 3) != parameters.size - 5) return null
    return parseClockStruct(parameters.copyOfRange(8, parameters.size))
}

/**
 * Der Wert aus einer Antwort der Uhr (alles nach Handle und Status): Typcode, Länge, ein Byte,
 * zwei Füllbytes, dann die Struktur. null, wenn die Uhr etwas anderes schickt als im Mitschnitt.
 */
fun decodeWatchClock(value: ByteArray): WatchClock? {
    if (value.size < 6 || u16(value, 0) != CLOCK_TYPE || u8(value, 2) != value.size - 4) return null
    return parseClockStruct(value.copyOfRange(6, value.size))
}

/**
 * Was für [zone] zum Zeitpunkt [now] zu schreiben ist, nach dem Muster des Mitschnitts:
 * Normalzeit-Versatz, Sommerzeit-Versatz, ob gerade Sommerzeit gilt, dazu die letzte Umstellung
 * und die beiden nächsten.
 *
 * null für Zonen ohne Sommerzeit oder mit anderem Rhythmus: Was die Original-App dort schreibt,
 * ist nicht mitgeschnitten. Für die Sommerzeit selbst ([WatchClock.dstActive]) gilt das auch;
 * ob dann geschrieben wird, entscheidet der Aufrufer.
 */
fun watchClock(now: Instant, zone: ZoneId): WatchClock? {
    val rules = zone.rules
    val previous = rules.previousTransition(now) ?: return null
    val next = rules.nextTransition(now) ?: return null
    val after = rules.nextTransition(next.instant) ?: return null
    val summer = rules.isDaylightSavings(now)
    // Genau das Muster Normalzeit <-> Sommerzeit, bei gleichbleibender Normalzeit.
    if (rules.isDaylightSavings(next.instant) == summer || rules.isDaylightSavings(after.instant) != summer) return null
    val standard = rules.getStandardOffset(now).totalSeconds
    if (rules.getStandardOffset(next.instant).totalSeconds != standard || rules.getStandardOffset(after.instant).totalSeconds != standard) return null
    val daylight = (if (summer) rules.getOffset(now) else next.offsetAfter).totalSeconds
    if (standard % 60 != 0 || daylight % 60 != 0 || daylight <= standard) return null
    return WatchClock(
        utcTime = now.epochSecond,
        utcOffset = standard / 60,
        dstOffset = daylight / 60,
        dstActive = summer,
        dstChangeTimes = listOf(previous.instant.epochSecond, next.instant.epochSecond, after.instant.epochSecond),
        tzName = zone.id,
    )
}

enum class ClockOutcome {
    /** Geschrieben, und die Uhr zeigt danach Zeit und Versatz des Handys. */
    SET,

    /** Die Uhr kennt den Pfad nicht oder ihr Wert ist anders aufgebaut: nichts geschrieben. */
    UNKNOWN_WATCH,

    /** Die Zone des Handys passt nicht zum Muster des Mitschnitts: nichts geschrieben. */
    UNSUPPORTED_ZONE,

    /** Sommerzeit, und der Fall ist nicht freigegeben: nichts geschrieben. */
    SUMMER_UNVERIFIED,

    /** Die Uhr hat den Schreibzugriff nicht mit 200 beantwortet. */
    REFUSED,

    /** Geschrieben, aber die Uhr meldet danach etwas anderes als gesendet oder rechnet mit einem anderen Versatz. */
    MISMATCH,
}

class ClockSync(
    val outcome: ClockOutcome,
    /** Der Wert der Uhr vor dem Schreiben. */
    val before: WatchClock? = null,
    /** Sekunden, die die Uhr vor dem Schreiben vorging (negativ: nachging). */
    val aheadSeconds: Long? = null,
    val written: WatchClock? = null,
    val after: WatchClock? = null,
    val status: Int = 0,
    /** Der Versatz der Ortszeit in Minuten, den die Uhr nach dem Schreiben meldet; null, wenn nicht lesbar. */
    val localOffset: Int? = null,
    /** Der Versatz, den das Handy zur selben Zeit hat. */
    val phoneOffset: Int? = null,
)

/**
 * Stellt die Uhr auf Zeit und Zone des Handys.
 *
 * Ablauf: GET (Lese-Verb), Wert lesen und prüfen, PUT, Wert noch einmal lesen. GET und PUT wie
 * die Original-App; das Lesen davor ist unsere Sicherung, das Lesen danach macht die
 * Original-App später im Sync ebenfalls. Der Handle bleibt wie dort gehalten.
 *
 * [summerToo]: auch in der Sommerzeit schreiben. Dieser Fall ist nicht mitgeschnitten; der Wert
 * folgt dann den Feldnamen der Uhr (dstActive wahr, sonst wie im Winter). Zur Kontrolle liest die
 * App danach, mit welchem Versatz die Uhr rechnet, und meldet eine Abweichung vom Handy.
 */
suspend fun syncClock(wb: Whiteboard, zone: ZoneId, summerToo: Boolean = false, now: () -> Instant = Instant::now): ClockSync {
    val ack = wb.register(CLOCK_PATH)
    if (ack.status != 200 || ack.body.size < 6) {
        wb.remark(tr("GET $CLOCK_PATH -> Status ${ack.status}: Uhrzeit nicht gestellt", "GET $CLOCK_PATH -> status ${ack.status}: time not set"))
        return ClockSync(ClockOutcome.UNKNOWN_WATCH, status = ack.status)
    }
    val handle = ack.body.copyOfRange(0, 6)
    suspend fun read(): WatchClock? {
        val frame = wb.fetch(handle)
        return if (frame.status == 200 && frame.body.size > 8) decodeWatchClock(frame.body.copyOfRange(8, frame.body.size)) else null
    }

    val before = read()
    if (before == null) {
        wb.remark(tr("Zeitangabe der Uhr hat einen unbekannten Aufbau: Uhrzeit nicht gestellt", "The watch's time value has an unknown layout: time not set"))
        return ClockSync(ClockOutcome.UNKNOWN_WATCH)
    }
    val ahead = before.utcTime - now().epochSecond
    wb.remark(tr("Uhr vor dem Stellen: ${ahead} s gegen das Handy, Zone ${before.tzName}, Versatz ${before.localOffset} min", "Watch before setting: ${ahead} s against the phone, zone ${before.tzName}, offset ${before.localOffset} min"))

    val wanted = watchClock(now(), zone)
    val parameters = wanted?.let { clockParameters(it) }
    if (wanted == null || parameters == null) {
        wb.remark(tr("Zone ${zone.id}: kein mitgeschnittener Fall, Uhrzeit nicht gestellt", "Zone ${zone.id}: not a captured case, time not set"))
        return ClockSync(ClockOutcome.UNSUPPORTED_ZONE, before, ahead)
    }
    if (wanted.dstActive && !summerToo) {
        wb.remark(tr("Sommerzeit ist nicht mitgeschnitten: Uhrzeit nicht gestellt", "Summer time has not been captured: time not set"))
        return ClockSync(ClockOutcome.SUMMER_UNVERIFIED, before, ahead)
    }

    val reply = wb.put(handle, parameters)
    if (reply.status != 200) {
        wb.remark(tr("PUT $CLOCK_PATH -> Status ${reply.status}", "PUT $CLOCK_PATH -> status ${reply.status}"))
        return ClockSync(ClockOutcome.REFUSED, before, ahead, wanted, status = reply.status)
    }
    val after = read()
    val matches = after != null && abs(after.utcTime - now().epochSecond) <= 3 &&
        after.copy(utcTime = 0) == wanted.copy(utcTime = 0)
    wb.remark(
        if (matches) tr("Uhrzeit gestellt, die Uhr bestätigt Zeit und Zone", "Time set, the watch confirms time and zone")
        else tr("Uhrzeit geschrieben, aber die Uhr meldet danach: $after", "Time written, but afterwards the watch reports: $after")
    )
    // Mit welchem Versatz rechnet die Uhr jetzt? Das prüft die Deutung der beiden Versätze.
    val phoneOffset = zone.rules.getOffset(now()).totalSeconds / 60
    val localOffset = readLocalOffset(wb)
    if (localOffset != null && localOffset != phoneOffset) {
        wb.remark(tr("Die Uhr rechnet mit $localOffset min Versatz, das Handy mit $phoneOffset", "The watch uses an offset of $localOffset min, the phone $phoneOffset"))
    }
    val ok = matches && (localOffset == null || localOffset == phoneOffset)
    return ClockSync(if (ok) ClockOutcome.SET else ClockOutcome.MISMATCH, before, ahead, wanted, after, 200, localOffset, phoneOffset)
}

/** Liest den Versatz der Ortszeit: Typcode 0x0004, dann int16. null, wenn die Uhr den Pfad nicht kennt oder anders antwortet. */
private suspend fun readLocalOffset(wb: Whiteboard): Int? {
    val ack = wb.register(LOCAL_OFFSET_PATH)
    if (ack.status != 200 || ack.body.size < 6) return null
    val handle = ack.body.copyOfRange(0, 6)
    try {
        val frame = wb.fetch(handle)
        val body = frame.body
        return if (frame.status == 200 && body.size == 12 && u16(body, 8) == 0x0004) i16(body, 10) else null
    } finally {
        wb.release(handle)
    }
}
