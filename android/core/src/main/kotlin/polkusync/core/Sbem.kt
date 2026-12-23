package polkusync.core

import kotlin.math.abs
import kotlin.math.pow

/*
 * SBEM0103: Container, Descriptor-Tabelle der Uhr, tabellengetriebener Decoder.
 * Übertragen aus src/suunto/sbem.py (Format nach ref/harbour-suuntosync, MIT).
 * Die Chunk-IDs sind modell- und firmwareabhängig und kommen deshalb immer aus
 * /Descriptors der Uhr, nie aus einer festen Tabelle.
 *
 * Zahlen sind durchgehend Double. Python rechnet mit int und float gemischt;
 * alle hier vorkommenden Ganzzahlen (bis 2^53) sind als Double exakt.
 */

private val MAGIC = "SBEM0103".toByteArray(Charsets.US_ASCII)

/** Format -> Bytes. d0 = "unverändert" (0 Byte), utf8 = bis NUL (-1). */
private val FORMAT_SIZES = mapOf(
    "uint8" to 1, "int8" to 1, "bool" to 1, "enum" to 1,
    "uint16" to 2, "int16" to 2, "uint32" to 4, "int32" to 4,
    "float32" to 4, "float64" to 8, "local64" to 8,
    "dint8" to 1, "duint8" to 1, "dint16" to 2,
    "d0" to 0, "utf8" to -1,
)

private val PREFIXES = listOf(
    "Samples.TimelineSample.Attributes.suunto/sml.",
    "Samples+TimelineSample.",
    "Samples.TimelineSample.",
)

class SbemException(message: String) : Exception(message)

class Chunk(val id: Int, val value: ByteArray)

/** TLV-Folge nach der Magic: [id:u8][len:u8, 0xFF -> u32 LE][value]. */
fun readChunks(buf: ByteArray): List<Chunk> {
    if (buf.size < 8 || !buf.copyOfRange(0, 8).contentEquals(MAGIC)) {
        throw SbemException("kein SBEM0103-Container")
    }
    val chunks = mutableListOf<Chunk>()
    var pos = 8
    while (pos < buf.size) {
        if (pos + 2 > buf.size) throw SbemException("Container endet mitten im Chunk-Kopf (Offset $pos)")
        val chunkId = u8(buf, pos)
        var length = u8(buf, pos + 1).toLong()
        pos += 2
        if (chunkId == 0xFF) {
            // Die Referenz liest hier an zwei Stellen verschieden breite IDs;
            // in unseren Daten kommt der Fall nicht vor. Lieber abbrechen als raten.
            throw SbemException("erweiterte Chunk-ID bei Offset ${pos - 2} wird nicht unterstützt")
        }
        if (length == 0xFFL) {
            if (pos + 4 > buf.size) throw SbemException("Container endet mitten im Chunk-Kopf (Offset $pos)")
            length = u32(buf, pos)
            pos += 4
        }
        if (pos + length > buf.size) {
            throw SbemException("Chunk 0x%02x ragt über das Ende hinaus (Offset %d)".format(chunkId, pos))
        }
        chunks.add(Chunk(chunkId, buf.copyOfRange(pos, pos + length.toInt())))
        pos += length.toInt()
    }
    return chunks
}

/** Obere 8 Bit eines local64: UTC-Offset in Viertelstunden, vorzeichenbehaftet. */
private fun quarterHours(raw: Long): Int = (raw ushr 56).toInt().toByte().toInt()

/** local64 -> UTC-Millisekunden. Untere 56 Bit: ms seit Epoche in Ortszeit. */
fun decodeLocal64(raw: Long): Long = (raw and 0x00FFFFFFFFFFFFFFL) - quarterHours(raw) * 15L * 60 * 1000

/**
 * <MOD>-Ausdruck über x, ausgewertet mit den Regeln von Python (dort wird der
 * Ausdruck nach Ersetzen von ^ durch ** geparst). Erlaubt sind nur Zahlen, x,
 * PI, + - * / ^, Klammern und das Vorzeichen-Minus.
 */
private class Expression(private val text: String) {
    private var pos = 0
    private var x = 0.0

    class Invalid : Exception()

    fun at(value: Double): Double {
        pos = 0
        x = value
        val result = sum()
        skip()
        if (pos != text.length) throw Invalid()
        return result
    }

    private fun skip() {
        while (pos < text.length && text[pos].isWhitespace()) pos++
    }

    private fun take(token: String): Boolean {
        skip()
        if (!text.startsWith(token, pos)) return false
        pos += token.length
        return true
    }

    private fun sum(): Double {
        var value = product()
        while (true) {
            value = when {
                take("+") -> value + product()
                take("-") -> value - product()
                else -> return value
            }
        }
    }

    private fun product(): Double {
        var value = unary()
        while (true) {
            value = when {
                take("*") -> value * unary()
                take("/") -> {
                    val divisor = unary()
                    if (divisor == 0.0) throw Invalid() // Python: ZeroDivisionError
                    value / divisor
                }
                else -> return value
            }
        }
    }

    private fun unary(): Double = if (take("-")) -unary() else power()

    // Potenz bindet stärker als das Vorzeichen links und ist rechtsassoziativ.
    private fun power(): Double {
        val base = atom()
        return if (take("^")) base.pow(unary()) else base
    }

    private fun atom(): Double {
        skip()
        if (take("(")) {
            val value = sum()
            if (!take(")")) throw Invalid()
            return value
        }
        if (take("PI")) return Math.PI
        if (take("x")) return x
        val start = pos
        while (pos < text.length && (text[pos].isDigit() || text[pos] == '.')) pos++
        if (pos < text.length && (text[pos] == 'e' || text[pos] == 'E') && pos > start) {
            var end = pos + 1
            if (end < text.length && (text[end] == '+' || text[end] == '-')) end++
            if (end < text.length && text[end].isDigit()) {
                while (end < text.length && text[end].isDigit()) end++
                pos = end
            }
        }
        return text.substring(start, pos).toDoubleOrNull() ?: throw Invalid()
    }
}

/** (Faktor, Offset) eines linearen <MOD>-Ausdrucks; null, wenn nicht auswertbar. */
internal fun linear(expression: String): Pair<Double, Double>? {
    return try {
        val f = Expression(expression)
        val offset = f.at(0.0)
        val scale = f.at(1.0) - offset
        val far = f.at(1000.0)
        val expected = offset + 1000.0 * scale
        if (!far.isFinite() || !expected.isFinite()) return null
        // wie math.isclose(..., rel_tol=1e-9): nicht linear -> lieber keinen Wert als einen falschen
        if (abs(far - expected) > 1e-9 * maxOf(abs(far), abs(expected))) return null
        scale to offset
    } catch (_: Expression.Invalid) {
        null
    }
}

class Descriptor(val id: Int) {
    /** Pfad ohne die gemeinsamen Präfixe, "+" als ".". */
    var name = ""
    var format = ""

    /** null = unbekanntes Format. */
    var size: Int? = 0

    /** Rohwert, der "kein Messwert" bedeutet. */
    var nil: Double? = null
    var scale = 1.0
    var offset = 0.0

    /** <MOD>-Ausdruck; gesetzt, aber nicht auswertbar -> scaled false. */
    var mod = ""
    var scaled = true
    var deltaOf = 0
    val enum = LinkedHashMap<Int, String>()

    /** nicht leer = Gruppe. */
    var children: List<Int> = emptyList()
}

/** Python-`float()` für die Zahlen in nillable=...; kennt auch nan/inf. */
private fun pythonFloat(text: String): Double? {
    val t = text.trim()
    return when (t.lowercase().removePrefix("+")) {
        "nan", "-nan" -> Double.NaN
        "inf", "infinity" -> Double.POSITIVE_INFINITY
        "-inf", "-infinity" -> Double.NEGATIVE_INFINITY
        else -> if (t.any { it.isLetter() && it != 'e' && it != 'E' }) null else t.toDoubleOrNull()
    }
}

/** Die Feldtabelle einer Uhr, aus dem rohen /Descriptors-Abruf. */
class Table(raw: ByteArray) {
    val byId = LinkedHashMap<Int, Descriptor>()
    val unknownFormats = mutableListOf<String>()
    val unknownMods = mutableListOf<String>()

    init {
        for (chunk in readChunks(raw)) {
            val value = chunk.value
            if (chunk.id != 0 || value.size < 3) continue
            val descriptorId = u16(value, 0)
            var end = 2
            while (end < value.size && value[end] != 0.toByte()) end++
            byId[descriptorId] = parse(descriptorId, String(value, 2, end - 2, Charsets.UTF_8))
        }
    }

    private fun parse(descriptorId: Int, text: String): Descriptor {
        val tags = HashMap<String, String>()
        for (line in text.split("\n")) {
            if (line.startsWith("<") && line.contains(">")) {
                val close = line.indexOf('>')
                tags[line.substring(1, close)] = line.substring(close + 1)
            }
        }
        val d = Descriptor(descriptorId)
        tags["GRP"]?.let { group ->
            d.children = group.split(",").filter { it.isNotEmpty() }.map { it.trim().toInt() }
            return d
        }
        var path = tags["PTH"] ?: ""
        PREFIXES.firstOrNull { path.startsWith(it) }?.let { path = path.substring(it.length) }
        d.name = path.replace("+", ".")
        d.deltaOf = tags["DELTAREF"]?.trim()?.toInt() ?: 0
        val frm = tags["FRM"] ?: ""
        if (frm.startsWith("enum:")) {
            d.format = "enum"
            for (item in frm.substring(5).split(",")) {
                val number = item.substringBefore("=").trim()
                val label = item.substringAfter("=", "")
                if (number.trimStart('-').isNotEmpty() && number.trimStart('-').all { it.isDigit() }) {
                    number.toIntOrNull()?.let { d.enum[it] = label }
                }
            }
        } else if (frm.isNotEmpty()) {
            val parts = frm.split(",")
            d.format = parts[0]
            for (flag in parts.drop(1)) {
                if (flag.startsWith("nillable=")) {
                    d.nil = pythonFloat(flag.substring(9))
                        ?: throw SbemException("Descriptor $descriptorId: nillable nicht lesbar ($flag)")
                }
            }
        }
        if (d.format in FORMAT_SIZES) {
            d.size = FORMAT_SIZES.getValue(d.format)
        } else if (frm.isNotEmpty()) {
            d.size = null
            unknownFormats.add("$descriptorId: $frm")
        }
        tags["MOD"]?.let { mod ->
            d.mod = mod.split(",")[0].trim()
            val result = linear(d.mod)
            if (result != null) {
                d.scale = result.first
                d.offset = result.second
            } else {
                d.scaled = false
                unknownMods.add("$descriptorId: ${d.mod}")
            }
        }
        return d
    }

    /** Für einwertige Enums (Gerätename, Firmware, ...): der Text selbst. */
    fun enumLabel(name: String): String? =
        byId.values.firstOrNull { it.name == name && it.enum.size == 1 }?.enum?.values?.first()
}

/** Ein dekodierter Chunk: Zeitstempel der Timeline plus Felder nach Name. */
class Record(
    val chunkId: Int,
    /** UTC-Millisekunden. */
    val timeMs: Long?,
    /** Double, String oder – bei wiederholten Feldern – eine Liste davon. */
    val values: Map<String, Any>,
    /** Zeitzone der Uhr in Minuten, aus dem ersten local64-Feld. */
    val utcOffsetMin: Int?,
)

const val TIME = "TimeISO8601"

private fun readRaw(format: String, b: ByteArray, at: Int): Double = when (format) {
    "uint8", "bool", "enum", "duint8" -> u8(b, at).toDouble()
    "int8", "dint8" -> b[at].toDouble()
    "uint16" -> u16(b, at).toDouble()
    "int16", "dint16" -> u16(b, at).toShort().toDouble()
    "uint32" -> u32(b, at).toDouble()
    "int32" -> u32(b, at).toInt().toDouble()
    "float32" -> Float.fromBits(u32(b, at).toInt()).toDouble()
    "float64" -> Double.fromBits(u64(b, at))
    else -> throw SbemException("Format $format hat keinen Leser")
}

/**
 * Jeden Gruppen-Chunk in seine Felder zerlegen.
 *
 * Werte kommen in der Einheit des Schemas (<MOD> angewandt): Hz für HR und
 * Kadenz, Kelvin, Radiant für Breite/Länge, m, m/s. local64 wird zu UTC-ms.
 * Delta-Felder werden auf ihr Bezugsfeld aufaddiert und unter dessen Namen
 * gemeldet. Felder ohne Messwert (nillable) fehlen im Ergebnis.
 */
fun decodeRecords(chunks: List<Chunk>, table: Table): List<Record> {
    val running = HashMap<Int, Double>() // laufender Rohwert je Descriptor
    val records = ArrayList<Record>(chunks.size)
    for (chunk in chunks) {
        val group = table.byId[chunk.id]
        if (group == null || group.children.isEmpty()) continue
        val value = chunk.value
        val values = LinkedHashMap<String, Any>()
        var utcOffset: Int? = null
        var pos = 0
        for (childId in group.children) {
            val d = table.byId[childId] ?: break
            val size = d.size ?: break // ab hier ist die Aufteilung des Chunks unbekannt
            if (size == 0) continue
            if (d.format == "utf8") {
                val from = minOf(pos, value.size)
                var end = from
                while (end < value.size && value[end] != 0.toByte()) end++
                put(values, d.name, String(value, from, end - from, Charsets.UTF_8))
                pos = end + 1
                continue
            }
            if (pos + size > value.size) break // Gruppen können kürzer sein als die Kinderliste
            var raw: Double
            if (d.format == "local64") {
                val bits = u64(value, pos)
                if (utcOffset == null) utcOffset = quarterHours(bits) * 15
                raw = decodeLocal64(bits).toDouble()
            } else {
                raw = readRaw(d.format, value, pos)
            }
            pos += size

            var target = d
            if (d.deltaOf != 0) {
                val base = table.byId[d.deltaOf]
                val previous = base?.let { running[it.id] }
                if (base == null || previous == null) continue // noch kein absoluter Wert für das Delta
                target = base
                raw += previous
                running[target.id] = raw
            } else {
                val nil = d.nil
                if (nil != null && raw == nil) continue // darf nicht Basis späterer Deltas werden
                running[d.id] = raw
            }
            val nil = target.nil
            if (nil != null && raw == nil) continue
            if (!target.scaled) continue
            if (target.mod.isNotEmpty()) raw = raw * target.scale + target.offset
            put(values, target.name, raw)
        }
        val timeMs = (values[TIME] as? Double)?.toLong()
        records.add(Record(chunk.id, timeMs, values, utcOffset))
    }
    return records
}

/** Wiederholte Felder einer Gruppe (z. B. R-R-Intervalle) werden zur Liste. */
private fun put(values: MutableMap<String, Any>, name: String, value: Any) {
    val existing = values[name]
    when {
        existing == null -> values[name] = value
        existing is MutableList<*> -> {
            @Suppress("UNCHECKED_CAST")
            (existing as MutableList<Any>).add(value)
        }
        else -> values[name] = mutableListOf(existing, value)
    }
}
