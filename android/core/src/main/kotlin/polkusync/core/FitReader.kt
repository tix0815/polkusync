package polkusync.core

/*
 * FIT-Dateien lesen (Garmin "Flexible and Interoperable Data Transfer").
 * Liest jede Nachricht als Feldnummer -> Rohwert; Skalierung und Bedeutung
 * kommen erst in SessionFromFit.kt dazu. Feldnummern und Typen nach dem
 * FIT-Profil des Garmin-SDK (Profil 21.x).
 */

class FitException(message: String) : Exception(message)

/** Eine Datennachricht. Werte: Long (Ganzzahlen), Double (Fließkomma), String oder List davon. */
class FitMessage(val number: Int, val fields: Map<Int, Any>) {
    fun long(field: Int): Long? = (fields[field] as? Number)?.toLong()

    fun double(field: Int): Double? = (fields[field] as? Number)?.toDouble()

    /** Feld als Liste, auch wenn nur ein Wert darin steht. */
    fun list(field: Int): List<Number> = when (val value = fields[field]) {
        is Number -> listOf(value)
        is List<*> -> value.filterIsInstance<Number>()
        else -> emptyList()
    }
}

class FitFile(
    val messages: List<FitMessage>,
    /** false: Prüfsumme am Dateiende stimmt nicht oder die Datei ist abgeschnitten. */
    val intact: Boolean,
)

private class FieldDef(val number: Int, val size: Int, val baseType: Int)

private class Definition(val global: Int, val bigEndian: Boolean, val fields: List<FieldDef>, val developerBytes: Int)

/** Feld 253 = timestamp in fast allen Nachrichten. */
const val FIT_TIMESTAMP = 253

/** Sekunden zwischen 1970-01-01 und der FIT-Epoche 1989-12-31, beide UTC. */
const val FIT_EPOCH_OFFSET = 631065600L

fun readFit(data: ByteArray): FitFile {
    if (data.size < 12) throw FitException(tr("zu kurz für eine FIT-Datei", "too short for a FIT file"))
    val headerSize = u8(data, 0)
    if (headerSize < 12 || data.size < headerSize) throw FitException(tr("kein FIT-Kopf", "no FIT header"))
    if (String(data, 8, 4, Charsets.US_ASCII) != ".FIT") throw FitException(tr("keine FIT-Datei (Kennung fehlt)", "not a FIT file (signature missing)"))
    val dataSize = u32(data, 4)
    var end = headerSize + dataSize
    var intact = true
    if (end + 2 > data.size) {
        // abgeschnitten: lesen, was da ist
        end = data.size.toLong()
        intact = false
    } else if (fitCrc16(data.copyOfRange(0, (end + 2).toInt())) != 0) {
        intact = false
    }

    val definitions = arrayOfNulls<Definition>(16)
    val messages = ArrayList<FitMessage>()
    var lastTimestamp = 0L
    var pos = headerSize
    try {
        while (pos < end) {
            val header = u8(data, pos++)
            if (header and 0x80 != 0) {
                // Kurzkopf: 2 Bit lokaler Typ, 5 Bit Zeitversatz zum letzten Zeitstempel
                val definition = definitions[(header shr 5) and 0x3] ?: throw FitException(tr("Daten ohne Definition", "data without definition"))
                val offset = (header and 0x1F).toLong()
                var time = (lastTimestamp and 0x1FL.inv()) + offset
                if (offset < (lastTimestamp and 0x1F)) time += 0x20
                lastTimestamp = time
                val fields = readFields(data, pos, definition)
                fields[FIT_TIMESTAMP] = time
                messages.add(FitMessage(definition.global, fields))
                pos += definition.fields.sumOf { it.size } + definition.developerBytes
            } else if (header and 0x40 != 0) {
                val bigEndian = u8(data, pos + 1) == 1
                val global = if (bigEndian) (u8(data, pos + 2) shl 8) or u8(data, pos + 3) else u16(data, pos + 2)
                val count = u8(data, pos + 4)
                pos += 5
                val fields = ArrayList<FieldDef>(count)
                repeat(count) {
                    fields.add(FieldDef(u8(data, pos), u8(data, pos + 1), u8(data, pos + 2)))
                    pos += 3
                }
                var developerBytes = 0
                if (header and 0x20 != 0) {
                    val developerCount = u8(data, pos++)
                    repeat(developerCount) {
                        developerBytes += u8(data, pos + 1)
                        pos += 3
                    }
                }
                definitions[header and 0x0F] = Definition(global, bigEndian, fields, developerBytes)
            } else {
                val definition = definitions[header and 0x0F] ?: throw FitException(tr("Daten ohne Definition", "data without definition"))
                val fields = readFields(data, pos, definition)
                (fields[FIT_TIMESTAMP] as? Long)?.let { lastTimestamp = it }
                messages.add(FitMessage(definition.global, fields))
                pos += definition.fields.sumOf { it.size } + definition.developerBytes
            }
        }
    } catch (error: IndexOutOfBoundsException) {
        intact = false // mitten in einer Nachricht zu Ende
    }
    if (messages.isEmpty()) throw FitException(tr("FIT-Datei ohne Daten", "FIT file without data"))
    return FitFile(messages, intact)
}

private fun readFields(data: ByteArray, start: Int, definition: Definition): MutableMap<Int, Any> {
    val out = HashMap<Int, Any>(definition.fields.size * 2)
    var pos = start
    for (field in definition.fields) {
        if (pos + field.size > data.size) throw IndexOutOfBoundsException()
        readValue(data, pos, field, definition.bigEndian)?.let { out[field.number] = it }
        pos += field.size
    }
    return out
}

/** Größe eines Basistyps in Byte; 0 = unbekannter Typ. */
private fun baseSize(baseType: Int): Int = when (baseType and 0x1F) {
    0x00, 0x01, 0x02, 0x0A, 0x0D -> 1
    0x03, 0x04, 0x0B -> 2
    0x05, 0x06, 0x08, 0x0C -> 4
    0x09, 0x0E, 0x0F, 0x10 -> 8
    else -> 0
}

private fun readValue(data: ByteArray, pos: Int, field: FieldDef, bigEndian: Boolean): Any? {
    val type = field.baseType and 0x1F
    if (type == 0x07) {
        var length = 0
        while (length < field.size && data[pos + length].toInt() != 0) length++
        return if (length == 0) null else String(data, pos, length, Charsets.UTF_8)
    }
    val size = baseSize(field.baseType)
    if (size == 0 || field.size % size != 0) return null
    val count = field.size / size
    if (count == 1) return readNumber(data, pos, type, size, bigEndian)
    val values = ArrayList<Number>(count)
    for (i in 0 until count) readNumber(data, pos + i * size, type, size, bigEndian)?.let { values.add(it) }
    return if (values.isEmpty()) null else values
}

/** null, wenn der Wert der "ungültig"-Wert seines Typs ist. */
private fun readNumber(data: ByteArray, pos: Int, type: Int, size: Int, bigEndian: Boolean): Number? {
    var raw = 0L
    for (i in 0 until size) {
        val byte = u8(data, if (bigEndian) pos + i else pos + size - 1 - i).toLong()
        raw = (raw shl 8) or byte
    }
    return when (type) {
        0x00, 0x02, 0x0D -> raw.takeIf { it != 0xFFL } // enum, uint8, byte
        0x01 -> raw.toByte().toLong().takeIf { it != 0x7FL } // sint8
        0x0A -> raw.takeIf { it != 0L } // uint8z
        0x03 -> raw.toShort().toLong().takeIf { it != 0x7FFFL } // sint16
        0x04 -> raw.takeIf { it != 0xFFFFL } // uint16
        0x0B -> raw.takeIf { it != 0L } // uint16z
        0x05 -> raw.toInt().toLong().takeIf { it != 0x7FFFFFFFL } // sint32
        0x06 -> raw.takeIf { it != 0xFFFFFFFFL } // uint32
        0x0C -> raw.takeIf { it != 0L } // uint32z
        0x08 -> Float.fromBits(raw.toInt()).toDouble().takeIf { raw != 0xFFFFFFFFL && it.isFinite() }
        0x09 -> Double.fromBits(raw).takeIf { raw != -1L && it.isFinite() }
        0x0E -> raw.takeIf { it != Long.MAX_VALUE } // sint64
        0x0F -> raw.takeIf { it != -1L } // uint64 (über 2^63 negativ; kommt in Aktivitäten nicht vor)
        0x10 -> raw.takeIf { it != 0L } // uint64z
        else -> null
    }
}
