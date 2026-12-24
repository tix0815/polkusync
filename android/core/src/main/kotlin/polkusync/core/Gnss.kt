package polkusync.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/*
 * GPS-Hilfsdaten: Bahnvorhersagen der Satelliten, mit denen die Uhr schneller einen Fix bekommt
 * (in der Original-App der Schritt "Optimizing GPS performance").
 *
 * Ein Schreibzugriff, der zweite neben der Uhrzeit. Pfade, Ablauf und Stückelung stammen aus
 * einem Mitschnitt der Original-App an einer Suunto 9 Baro (docs/protocol-notes.md, 13.5) und
 * decken sich mit ref/harbour-suuntosync (MIT, Copyright (c) 2026 Jarno),
 * docs/watch-push-resources.md; von dort stammt auch die Quelle der Datei. Die Datei geht
 * unverändert auf die Uhr.
 */

const val GNSS_DATE_PATH = "/Device/GNSS/ExtendedEphemerisData/Date"
const val GNSS_FORMAT_PATH = "/Device/GNSS/ExtendedEphemerisData/Format"
const val GNSS_UPLOAD_PATH = "/Device/GNSS/ExtendedEphemerisData/Upload/0"
const val GNSS_LOAD_PATH = "/Device/GNSS/ExtendedEphemerisData/Load"

/** Das Format, das die Testuhr meldet; nur dafür ist Ablauf und Datei bekannt. */
const val GNSS_FORMAT = 2

/** Die Datei für [GNSS_FORMAT]. Der Server verlangt weder Konto noch Schlüssel. */
const val GNSS_URL = "https://devices.suunto-operations.com/devices/gpsorbit/sony"

/** Stückgröße der Original-App. */
const val GNSS_CHUNK = 453

/** So beginnt die Datei im Mitschnitt; alles andere (etwa eine Fehlerseite) geht nicht auf die Uhr. */
private val GNSS_START = "2a12a002".unhex()

/** Bisher gesehen: 61440 und 65536 Byte. */
private val GNSS_SIZES = 16_384..262_144

/**
 * Ab diesem Alter in Tagen wird neu geladen. Annahme: Gesehen ist nur, dass die Original-App bei
 * "N/A" lädt und beim Datum von heute nicht.
 */
const val GNSS_MAX_AGE_DAYS = 3L

/** Was die Uhr über ihre Hilfsdaten sagt. */
class GnssState(
    /** "N/A" oder ein Datum in der Form `2031-05-17T00:00:00Z`; null, wenn nicht lesbar. */
    val date: String?,
    val format: Int?,
)

/** Passt [data] zu dem, was die Original-App schreibt? */
fun gnssFileLooksRight(data: ByteArray): Boolean =
    data.size in GNSS_SIZES && data.copyOfRange(0, GNSS_START.size).contentEquals(GNSS_START)

/**
 * Sind die Hilfsdaten der Uhr veraltet? null, wenn die Angabe der Uhr nicht zu deuten ist; dann
 * wird nichts geschrieben.
 */
fun gnssIsStale(date: String?, today: LocalDate, maxAgeDays: Long = GNSS_MAX_AGE_DAYS): Boolean? {
    if (date == null) return null
    if (date == "N/A") return true
    val day = try {
        Instant.parse(date).atOffset(ZoneOffset.UTC).toLocalDate()
    } catch (error: java.time.DateTimeException) {
        return null
    }
    return ChronoUnit.DAYS.between(day, today) > maxAgeDays
}

/** Was mit den Hilfsdaten zu tun ist. */
enum class GnssPlan {
    /** Die Uhr meldet ein anderes Format als [GNSS_FORMAT]; dafür ist der Ablauf nicht bekannt. */
    UNKNOWN_FORMAT,

    /** Der Stand der Uhr ist nicht zu deuten. */
    UNREADABLE,

    /** Die Uhr hält ihre Daten für aktuell. */
    CURRENT,

    /** Laden und schreiben. */
    WRITE,
}

/**
 * Entscheidet aus dem, was die Uhr meldet. [force]: vom Nutzer von Hand ausgelöst; dann wird auch
 * ein aktueller Stand erneuert. Format und Lesbarkeit des Stands gelten weiter: Ohne sie ist nicht
 * gesagt, dass diese Uhr die Datei so erwartet wie die Testuhr.
 */
fun gnssPlan(state: GnssState, today: LocalDate, force: Boolean = false): GnssPlan {
    if (state.format != GNSS_FORMAT) return GnssPlan.UNKNOWN_FORMAT
    return when (gnssIsStale(state.date, today)) {
        null -> GnssPlan.UNREADABLE
        true -> GnssPlan.WRITE
        false -> if (force) GnssPlan.WRITE else GnssPlan.CURRENT
    }
}

/**
 * Die Parameter aller PUTs eines Uploads, in Sendereihenfolge: zuerst der Beginn ohne Parameter,
 * dann je Stück ein Bytefeld (Typ 0x000D) mit Kennung 2, Gesamtlänge, Stand nach diesem Stück
 * und eigener Länge.
 */
fun gnssPuts(data: ByteArray, chunk: Int = GNSS_CHUNK): List<ByteArray> {
    require(data.size in 1..0xFFFFFF && chunk in 1..0xFFFF)
    val out = ArrayList<ByteArray>()
    out.add(byteArrayOf(0x00))
    var done = 0
    while (done < data.size) {
        val part = data.copyOfRange(done, minOf(data.size, done + chunk))
        done += part.size
        out.add(byteArrayOf(0x01, 0x0D, 0x00, 0x02) + le24(data.size) + le24(done) + le16(part.size) + part)
    }
    return out
}

private fun valueOf(frame: Frame): ByteArray? =
    if (frame.status == 200 && frame.body.size > 8) frame.body.copyOfRange(8, frame.body.size) else null

/** Liest einen Wert ohne Parameter und gibt den Handle wieder frei. null, wenn die Uhr den Pfad nicht kennt. */
private suspend fun readValue(wb: Whiteboard, path: String): ByteArray? {
    val ack = wb.register(path)
    if (ack.status != 200 || ack.body.size < 6) {
        wb.remark(tr("GET $path -> Status ${ack.status}", "GET $path -> status ${ack.status}"))
        return null
    }
    val handle = ack.body.copyOfRange(0, 6)
    try {
        return valueOf(wb.fetch(handle))
    } finally {
        wb.release(handle)
    }
}

/** Stand und Format der Hilfsdaten auf der Uhr. Nur lesend. */
suspend fun readGnssState(wb: Whiteboard): GnssState {
    // Text: Typcode 0x000C, dann die Zeichen und ein Nullbyte.
    val date = readValue(wb, GNSS_DATE_PATH)?.let { value ->
        if (value.size >= 3 && u16(value, 0) == 0x000C && value.last().toInt() == 0) String(value, 2, value.size - 3, Charsets.US_ASCII) else null
    }
    // Aufzählung: Typcode 0x0003, ein Byte.
    val format = readValue(wb, GNSS_FORMAT_PATH)?.let { value ->
        if (value.size == 3 && u16(value, 0) == 0x0003) u8(value, 2) else null
    }
    wb.remark(tr("GPS-Hilfsdaten der Uhr: Stand $date, Format $format", "GPS assistance data on the watch: date $date, format $format"))
    return GnssState(date, format)
}

/**
 * Schreibt [data] auf die Uhr und lässt sie die Datei laden: GET Upload/0, PUT ohne Parameter
 * (Status 100), die Stücke (100, beim letzten 200), GET Load, PUT ohne Parameter (202).
 * Jede andere Antwort bricht ab. Die beiden Handles bleiben wie bei der Original-App gehalten.
 */
suspend fun uploadGnss(wb: Whiteboard, data: ByteArray, progress: (sent: Int, total: Int) -> Unit = { _, _ -> }) {
    if (!gnssFileLooksRight(data)) throw WhiteboardException(tr("GPS-Hilfsdatei hat nicht die erwartete Form", "The GPS assistance file does not have the expected form"))
    val puts = gnssPuts(data)
    val handle = wb.get(GNSS_UPLOAD_PATH)
    var sent = 0
    for ((index, parameters) in puts.withIndex()) {
        val reply = wb.put(handle, parameters)
        val expected = if (index == puts.lastIndex) 200 else 100
        if (reply.status != expected) {
            throw WhiteboardException(tr("GPS-Hilfsdaten, Stück $index von ${puts.lastIndex}: Status ${reply.status} statt $expected", "GPS assistance data, chunk $index of ${puts.lastIndex}: status ${reply.status} instead of $expected"))
        }
        if (index > 0) sent = minOf(data.size, sent + GNSS_CHUNK)
        progress(sent, data.size)
    }
    val load = wb.get(GNSS_LOAD_PATH)
    val loaded = wb.put(load, byteArrayOf(0x00))
    if (loaded.status != 202) {
        throw WhiteboardException(tr("GPS-Hilfsdaten laden: Status ${loaded.status} statt 202", "Loading GPS assistance data: status ${loaded.status} instead of 202"))
    }
    wb.remark(tr("GPS-Hilfsdaten geschrieben: ${data.size} Byte in ${puts.size - 1} Stücken", "GPS assistance data written: ${data.size} bytes in ${puts.size - 1} chunks"))
}
