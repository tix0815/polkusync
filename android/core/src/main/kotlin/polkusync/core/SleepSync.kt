package polkusync.core

import java.io.ByteArrayOutputStream
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/*
 * Schlaf von der Uhr lesen: der dritte Schreibzugriff dieser App, vom Nutzer am 2026-12-24
 * erlaubt. Die Uhr gibt den Schlaf nicht als Antwort heraus, sondern legt auf Anfrage eine
 * Datei an, die gelesen und danach auf der Uhr gelöscht wird.
 *
 * Alles hier folgt dem Mitschnitt der Original-App an einer Suunto 9 Baro
 * (docs/protocol-notes.md, 13.6), Rahmen für Rahmen; weggelassen sind nur ihre Abfragen der
 * Typbeschreibungen (/Meta/Hash und die Typ-Abfragen). Der Ablauf steht auch in
 * ref/harbour-suuntosync (MIT, Copyright (c) 2026 Jarno), src/ble/mdswhiteboardclient.cpp
 * (fetchTimelineFile), dort an einer Suunto Race.
 *
 *   GET   /Daily/Sleep/Timeline/Data          Verb 1
 *   FETCH  int64 Zeit, Text "mdsSlp.sbm"      -> 201: Die Uhr hat die Datei angelegt
 *   GET   /Dev/FileSystem/Stream              Verb 3, Sitzung 1
 *   FETCH  Text Dateiname, int32 Offset       -> 100 mit einem Stück, 200 mit dem letzten
 *   GET   /Dev/FileSystem/FileDelete          Verb 3, Sitzung 1
 *   PUT    Text Dateiname                     -> 200
 *
 * Der Dateiname und die beiden Pfade unter /Dev/FileSystem stehen fest und sind von außen nicht
 * wählbar: Über diese Pfade ließe sich sonst jede Datei der Uhr lesen und löschen.
 * Kein Handle wird freigegeben, wie bei der Original-App.
 */

/** Der Name, unter dem die Uhr die Datei anlegt; die Original-App nimmt genau diesen. */
const val SLEEP_FILE_NAME = "mdsSlp.sbm"

/**
 * Der Zeitstempel, den die Original-App mitschickt: 2018-01-01 00:00 UTC in Millisekunden.
 * Die Uhr liefert damit alles, was sie hat. [ANNAHME] Laut Referenz ist es "neuer als"; ob ein
 * späterer Wert die Datei kürzt, ist an dieser Uhr nicht probiert.
 */
const val SLEEP_SINCE_MS = 1_514_764_800_000L

private const val FILE_STREAM_PATH = "/Dev/FileSystem/Stream"
private const val FILE_DELETE_PATH = "/Dev/FileSystem/FileDelete"

/** Mehr liest die App nicht; die Datei der Testuhr hatte 42 kB und reichte mehr als ein Jahr zurück. */
private const val SLEEP_MAX_BYTES = 4 * 1024 * 1024

private const val STATUS_CONTINUE = 100
private const val STATUS_CREATED = 201

private fun text(value: String): ByteArray = byteArrayOf(0x0C, 0x00) + value.toByteArray(Charsets.US_ASCII) + byteArrayOf(0x00)

/** Die Parameter der Anfrage, auf die hin die Uhr die Datei anlegt: int64 Zeit, Text Dateiname. */
fun sleepRenderParameters(): ByteArray = byteArrayOf(0x02, 0x08, 0x00) + le64(SLEEP_SINCE_MS) + text(SLEEP_FILE_NAME)

/** Die Parameter einer Leseanfrage: Text Dateiname, int32 Offset. */
fun sleepReadParameters(offset: Int): ByteArray = byteArrayOf(0x02) + text(SLEEP_FILE_NAME) + byteArrayOf(0x06, 0x00) + le32(offset.toLong())

/** Der Parameter des Löschens: Text Dateiname. */
fun sleepDeleteParameters(): ByteArray = byteArrayOf(0x01) + text(SLEEP_FILE_NAME)

/**
 * Das Stück Datei aus einer Leseantwort: nach Handle und Status der Typcode 0x000D, die
 * Kennung 2, zweimal drei Byte Länge, zwei Byte Länge, dann die Daten. Null, wenn die Antwort
 * anders aufgebaut ist.
 */
internal fun fileChunk(body: ByteArray): ByteArray? {
    if (body.size < 19 || u16(body, 8) != 0x000D || u8(body, 10) != 2) return null
    val length = u16(body, 17)
    if (19 + length != body.size) return null
    return body.copyOfRange(19, body.size)
}

enum class SleepOutcome {
    /** Datei gelesen. */
    READ,

    /** Die Uhr kennt den Pfad nicht; nichts weiter gesendet. */
    UNKNOWN_WATCH,

    /** Die Uhr hat auf die Anfrage keine Datei angelegt; nichts gelesen, nichts gelöscht. */
    NO_FILE,
}

class SleepPull(
    val outcome: SleepOutcome,
    val file: ByteArray? = null,
    /** Die Uhr hat das Löschen mit 200 bestätigt. */
    val deleted: Boolean = false,
    /** Zahl der Leseanfragen. */
    val fragments: Int = 0,
    /** Status der Antwort, die den Ausgang bestimmt hat. */
    val status: Int = 0,
    /** Nur mit Nachprüfung: der Status, mit dem die Uhr nach dem Löschen auf ein Lesen antwortet. */
    val afterDelete: Int? = null,
)

/** GET mit Verb 3 und Sitzung 1: So meldet die Original-App die Pfade unter /Dev/FileSystem an. */
private suspend fun registerFileResource(wb: Whiteboard, path: String): ByteArray {
    val raw = path.toByteArray(Charsets.US_ASCII)
    val frame = wb.request(FrameType.GET, byteArrayOf(0x03, 0x80.toByte(), 0x01, raw.size.toByte()) + raw)
    if (frame.status != 200 || frame.body.size < 6) {
        throw WhiteboardException(tr("GET $path: Status ${frame.status} (${frame.body.hex()})", "GET $path: status ${frame.status} (${frame.body.hex()})"))
    }
    return frame.body.copyOfRange(0, 6)
}

private suspend fun readSleepFile(wb: Whiteboard, progress: (Int) -> Unit): Pair<ByteArray, Int> {
    val stream = registerFileResource(wb, FILE_STREAM_PATH)
    val out = ByteArrayOutputStream()
    var fragments = 0
    while (true) {
        val frame = wb.request(FrameType.FETCH, stream + sleepReadParameters(out.size()))
        fragments++
        val more = frame.status == STATUS_CONTINUE
        if (!more && frame.status != 200) {
            throw WhiteboardException(tr("Lesen der Schlafdatei bei ${out.size()}: Status ${frame.status}", "Reading the sleep file at ${out.size()}: status ${frame.status}"))
        }
        val data = fileChunk(frame.body)
            ?: throw WhiteboardException(tr("Lesen der Schlafdatei bei ${out.size()}: unbekannter Aufbau (${frame.body.copyOfRange(0, minOf(frame.body.size, 24)).hex()})", "Reading the sleep file at ${out.size()}: unknown layout (${frame.body.copyOfRange(0, minOf(frame.body.size, 24)).hex()})"))
        out.write(data)
        progress(out.size())
        if (!more) return out.toByteArray() to fragments
        if (data.isEmpty()) throw WhiteboardException(tr("Schlafdatei: leeres Stück, obwohl mehr folgen soll", "Sleep file: empty piece although more should follow"))
        if (out.size() > SLEEP_MAX_BYTES) throw WhiteboardException(tr("Schlafdatei: mehr als ${SLEEP_MAX_BYTES / 1024} kB, abgebrochen", "Sleep file: more than ${SLEEP_MAX_BYTES / 1024} kB, stopped"))
    }
}

/** Löscht die Datei auf der Uhr. Scheitert das, steht es im Protokoll; ein Fehler des Abrufs ist es nicht. */
private suspend fun deleteSleepFile(wb: Whiteboard): Boolean = try {
    val handle = registerFileResource(wb, FILE_DELETE_PATH)
    val reply = wb.put(handle, sleepDeleteParameters())
    if (reply.status != 200) wb.remark(tr("Löschen von $SLEEP_FILE_NAME: Status ${reply.status}", "Deleting $SLEEP_FILE_NAME: status ${reply.status}"))
    reply.status == 200
} catch (error: Exception) {
    wb.remark(tr("Löschen von $SLEEP_FILE_NAME gescheitert: ${error.message}", "Deleting $SLEEP_FILE_NAME failed: ${error.message}"))
    false
}

/**
 * Lässt die Uhr die Schlafdatei anlegen, liest sie und löscht sie wieder.
 *
 * Sobald die Uhr das Anlegen bestätigt hat, wird am Ende gelöscht, auch wenn das Lesen
 * scheitert oder der Abruf abgebrochen wird. Kennt die Uhr den Pfad nicht oder legt sie keine
 * Datei an, wird nichts weiter gesendet.
 *
 * [checkDeleted]: Danach einmal dieselbe Leseanfrage wie zuvor (Offset 0) senden und den Status
 * festhalten. Nur so zeigt sich, ob das Löschen gewirkt hat; die Original-App tut das nicht.
 */
suspend fun pullSleepFile(wb: Whiteboard, checkDeleted: Boolean = false, progress: (bytes: Int) -> Unit = {}): SleepPull {
    val ack = wb.register(SLEEP_PATH)
    if (ack.status != 200 || ack.body.size < 6) {
        wb.remark(tr("GET $SLEEP_PATH -> Status ${ack.status}: Diese Uhr gibt den Schlaf so nicht heraus", "GET $SLEEP_PATH -> status ${ack.status}: this watch does not hand out sleep this way"))
        return SleepPull(SleepOutcome.UNKNOWN_WATCH, status = ack.status)
    }
    val handle = ack.body.copyOfRange(0, 6)
    // Im Mitschnitt brauchte die Uhr dafür 1,5 s.
    val made = wb.request(FrameType.FETCH, handle + sleepRenderParameters(), timeoutMs = 30_000)
    if (made.status != STATUS_CREATED) {
        if (made.status !in 200..299) {
            throw WhiteboardException(tr("$SLEEP_PATH: Status ${made.status} (${made.body.hex()})", "$SLEEP_PATH: status ${made.status} (${made.body.hex()})"))
        }
        wb.remark(tr("$SLEEP_PATH: Status ${made.status} statt 201, keine Datei gelesen", "$SLEEP_PATH: status ${made.status} instead of 201, no file read"))
        return SleepPull(SleepOutcome.NO_FILE, status = made.status)
    }
    val read = runCatching { readSleepFile(wb, progress) }
    val deleted = withContext(NonCancellable) { deleteSleepFile(wb) }
    val (file, fragments) = read.getOrThrow()
    var after: Int? = null
    if (checkDeleted && deleted) {
        try {
            val stream = registerFileResource(wb, FILE_STREAM_PATH)
            after = wb.request(FrameType.FETCH, stream + sleepReadParameters(0)).status
            wb.remark(tr("Nach dem Löschen antwortet die Uhr auf das Lesen von $SLEEP_FILE_NAME mit Status $after", "After the deletion the watch answers reading $SLEEP_FILE_NAME with status $after"))
        } catch (error: WhiteboardException) {
            wb.remark(tr("Nachprüfung des Löschens ohne Antwort: ${error.message}", "Check of the deletion without reply: ${error.message}"))
        }
    }
    return SleepPull(SleepOutcome.READ, file, deleted, fragments, STATUS_CREATED, after)
}
