package polkusync.core

import java.time.OffsetDateTime
import kotlin.math.abs

/*
 * Der Konto-Export der Suunto-App: ein ZIP, das der Nutzer dort selbst anfordert. Hier die
 * Zeitreihen daraus (Ordner activity, recovery und sleep, je Monat eine .ndjson-Datei) und ihre
 * Umwandlung in die Sätze, in denen auch die Uhr diese Daten liefert. Der Aufbau ist an einem
 * echten Archiv gelesen und gegen den Bestand der Uhr geprüft (docs/protocol-notes.md,
 * Abschnitt 14): Jede Zeile ist {"timestamp": ISO-Zeit mit Versatz, "entryData": {Zahlen}}.
 *
 * Umgewandelt wird nur, was sich ohne Verlust als Satz der Uhr schreiben lässt. Alles andere
 * wird gezählt und nicht stillschweigend gerundet.
 */

/** Eine Zeile einer Zeitreihe: der Zeitpunkt und die Zahlen aus entryData. */
class TimelineEntry(val timeMs: Long, val values: Map<String, Double>)

/** Wenige Namen mit Zahlen, ohne den Aufwand einer HashMap: Ein Archiv hat rund hunderttausend Zeilen. */
private class SmallMap(private val names: Array<String>, private val numbers: DoubleArray) : AbstractMap<String, Double>() {
    override val size: Int get() = names.size

    override val entries: Set<Map.Entry<String, Double>>
        get() = names.indices.mapTo(LinkedHashSet()) { java.util.AbstractMap.SimpleImmutableEntry(names[it], numbers[it]) }

    override val keys: Set<String> get() = names.toCollection(LinkedHashSet())

    override fun containsKey(key: String): Boolean = names.contains(key)

    override fun get(key: String): Double? {
        for (i in names.indices) if (names[i] == key) return numbers[i]
        return null
    }
}

/** Die lesbaren Zeilen einer Datei und wie viele nicht lesbar waren. */
class Timeline(val entries: List<TimelineEntry>, val unreadable: Int)

private class JsonReader(private val text: String) {
    private var at = 0

    private fun blank() {
        while (at < text.length && text[at].isWhitespace()) at++
    }

    private fun fail(what: String): Nothing = throw IllegalArgumentException("JSON: $what bei $at")

    fun whole(): Any? {
        val value = value()
        blank()
        if (at != text.length) fail("Rest")
        return value
    }

    private fun value(): Any? {
        blank()
        if (at >= text.length) fail("Ende")
        return when (val c = text[at]) {
            '{' -> obj()
            '[' -> list()
            '"' -> string()
            't' -> word("true", true)
            'f' -> word("false", false)
            'n' -> word("null", null)
            else -> if (c == '-' || c.isDigit()) number() else fail("Zeichen '$c'")
        }
    }

    private fun word(word: String, value: Any?): Any? {
        if (!text.startsWith(word, at)) fail("Wort")
        at += word.length
        return value
    }

    private fun number(): Double {
        val start = at
        while (at < text.length && (text[at].isDigit() || text[at] in "+-.eE")) at++
        return text.substring(start, at).toDoubleOrNull() ?: fail("Zahl")
    }

    private fun string(): String {
        at++
        val out = StringBuilder()
        while (true) {
            if (at >= text.length) fail("offene Zeichenkette")
            val c = text[at++]
            when {
                c == '"' -> return out.toString()
                c != '\\' -> out.append(c)
                else -> {
                    if (at >= text.length) fail("offene Zeichenkette")
                    when (val e = text[at++]) {
                        'n' -> out.append('\n')
                        't' -> out.append('\t')
                        'r' -> out.append('\r')
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'u' -> {
                            if (at + 4 > text.length) fail("\\u")
                            out.append(text.substring(at, at + 4).toIntOrNull(16)?.toChar() ?: fail("\\u"))
                            at += 4
                        }
                        else -> out.append(e)
                    }
                }
            }
        }
    }

    private fun obj(): Map<String, Any?> {
        at++
        val out = LinkedHashMap<String, Any?>()
        blank()
        if (at < text.length && text[at] == '}') {
            at++
            return out
        }
        while (true) {
            blank()
            if (at >= text.length || text[at] != '"') fail("Schlüssel")
            val key = string()
            blank()
            if (at >= text.length || text[at] != ':') fail("Doppelpunkt")
            at++
            out[key] = value()
            blank()
            if (at >= text.length) fail("offenes Objekt")
            when (text[at++]) {
                ',' -> continue
                '}' -> return out
                else -> fail("Objekt")
            }
        }
    }

    private fun list(): List<Any?> {
        at++
        val out = ArrayList<Any?>()
        blank()
        if (at < text.length && text[at] == ']') {
            at++
            return out
        }
        while (true) {
            out.add(value())
            blank()
            if (at >= text.length) fail("offene Liste")
            when (text[at++]) {
                ',' -> continue
                ']' -> return out
                else -> fail("Liste")
            }
        }
    }
}

/** Liest eine .ndjson-Datei des Exports. Leere Zeilen zählen nicht, unlesbare werden gezählt. */
fun parseTimeline(text: String): Timeline {
    val out = ArrayList<TimelineEntry>()
    val shared = HashMap<String, String>()
    var unreadable = 0
    for (line in text.lineSequence()) {
        if (line.isBlank()) continue
        val entry = try {
            val root = JsonReader(line).whole() as? Map<*, *>
            val stamp = root?.get("timestamp") as? String
            val data = root?.get("entryData") as? Map<*, *>
            if (stamp == null || data == null) {
                null
            } else {
                val numbers = data.entries.filter { it.key is String && it.value is Double }
                val names = Array(numbers.size) { i -> (numbers[i].key as String).let { shared.getOrPut(it) { it } } }
                TimelineEntry(OffsetDateTime.parse(stamp).toInstant().toEpochMilli(), SmallMap(names, DoubleArray(numbers.size) { numbers[it].value as Double }))
            }
        } catch (error: Exception) {
            null
        }
        if (entry == null) unreadable++ else out.add(entry)
    }
    return Timeline(out, unreadable)
}

/**
 * Ergebnis einer Umwandlung.
 *
 * @param entries Zeilen, die hineingingen
 * @param duplicates Zeilen, die eine frühere genau wiederholen
 * @param combined Zeilen, die mit einer anderen zu einem Satz wurden (siehe die Funktionen)
 * @param rejected Zeilen, die sich nicht ohne Verlust als Satz der Uhr schreiben lassen
 * @param unknownFields Namen in entryData, die hier niemand kennt; sie gehen nicht mit
 */
class Converted<T>(
    val records: List<T>,
    val entries: Int,
    val duplicates: Int,
    val combined: Int,
    val rejected: Int,
    val unknownFields: Set<String>,
)

/** Die ganze Zahl, wenn der Wert bis auf [tolerance] eine ist. */
private fun whole(value: Double, tolerance: Double): Int? {
    if (!value.isFinite() || abs(value) > 1e9) return null
    val rounded = Math.rint(value)
    return if (abs(value - rounded) <= tolerance) rounded.toInt() else null
}

/** Der Wert als float32, wenn dabei nichts verloren geht (der Export schreibt float32 als Dezimalzahl). */
private fun exactFloat(value: Double): Float? {
    if (!value.isFinite()) return null
    val narrow = value.toFloat()
    return if (abs(narrow.toDouble() - value) <= 1e-6 * maxOf(1.0, abs(value))) narrow else null
}

/**
 * Tagesaktivität: stepCount, energyConsumption (Joule) und hr (Hertz) je 10-Minuten-Block.
 * Fehlt hr, hat die Uhr in dem Block nicht gemessen.
 *
 * Die Uhr schreibt nach einem Neustart manchmal einen Teilblock neben der Marke; im Export
 * liegen dann zwei Zeilen im selben Block. Hier bekommt jeder Block einen Satz: Schritte und
 * Energie werden addiert, Zeit und Puls kommen von der Zeile, die näher an der Marke liegt
 * (sonst von der anderen). So bleiben die Summen des Tages, wie sie im Export stehen.
 */
fun activityOfExport(entries: List<TimelineEntry>): Converted<ActivityRecord> {
    class Block(val timeMs: Long, val steps: Int, val energy: Float, val rate: Int?)

    val known = setOf("stepCount", "energyConsumption", "hr")
    val unknown = LinkedHashSet<String>()
    val seen = HashSet<String>()
    val cells = LinkedHashMap<Long, ArrayList<Block>>()
    var duplicates = 0
    var rejected = 0
    for (entry in entries) {
        unknown.addAll(entry.values.keys - known)
        val steps = whole(entry.values["stepCount"] ?: 0.0, 0.0)
        val energy = exactFloat(entry.values["energyConsumption"] ?: 0.0)
        val hertz = entry.values["hr"]
        val rate = hertz?.let { whole(it * 60, 0.01) }
        if (steps == null || steps !in 0..0xFFFF || energy == null || energy < 0f || (hertz != null && (rate == null || rate !in 0..255))) {
            rejected++
            continue
        }
        val block = Block(entry.timeMs, steps, energy, rate?.takeIf { it > 0 })
        if (!seen.add("${block.timeMs}|${block.steps}|${block.energy.toRawBits()}|${block.rate}")) {
            duplicates++
            continue
        }
        val cell = Math.floorDiv(block.timeMs + ACTIVITY_INTERVAL_MS / 2, ACTIVITY_INTERVAL_MS) * ACTIVITY_INTERVAL_MS
        cells.getOrPut(cell) { ArrayList(1) }.add(block)
    }
    val out = ArrayList<ActivityRecord>(cells.size)
    var combined = 0
    for ((cell, blocks) in cells) {
        if (blocks.size == 1) {
            val b = blocks[0]
            out.add(activityRecordOf(b.timeMs, b.steps, b.energy, b.rate))
            continue
        }
        val byNearness = blocks.sortedBy { abs(it.timeMs - cell) }
        val steps = blocks.sumOf { it.steps }
        if (steps > 0xFFFF) {
            rejected += blocks.size
            continue
        }
        combined += blocks.size - 1
        val energy = blocks.fold(0f) { sum, b -> sum + b.energy }
        out.add(activityRecordOf(byNearness[0].timeMs, steps, energy, byNearness.firstNotNullOfOrNull { it.rate }))
    }
    return Converted(out.sortedBy { it.timeMs }, entries.size, duplicates, combined, rejected, unknown)
}

/**
 * Ressourcen: balance (0 bis 1) und stressState alle 30 Minuten. Zwei verschiedene Zeilen zur
 * selben Sekunde kamen im geprüften Archiv nicht vor; dann gälte die spätere und zählte als
 * zusammengelegt.
 */
fun recoveryOfExport(entries: List<TimelineEntry>): Converted<RecoveryRecord> {
    val known = setOf("balance", "stressState")
    val unknown = LinkedHashSet<String>()
    val byTime = LinkedHashMap<Long, RecoveryRecord>()
    var duplicates = 0
    var combined = 0
    var rejected = 0
    for (entry in entries) {
        unknown.addAll(entry.values.keys - known)
        val balance = entry.values["balance"]?.let { whole(it * 100, 0.01) }
        val state = entry.values["stressState"]?.let { whole(it, 0.0) }
        val seconds = entry.timeMs / 1000
        if (entry.timeMs % 1000 != 0L || seconds !in 0..0xFFFFFFFFL || balance == null || balance !in 0..100 || state == null || state !in 0..255) {
            rejected++
            continue
        }
        val record = recoveryRecordOf(seconds, balance, state)
        val before = byTime[seconds]
        when {
            before == null -> byTime[seconds] = record
            before.raw.contentEquals(record.raw) -> duplicates++
            else -> {
                combined++
                byTime[seconds] = record
            }
        }
    }
    return Converted(byTime.values.sortedBy { it.timeS }, entries.size, duplicates, combined, rejected, unknown)
}

/**
 * Schlaf: je Abschnitt duration und deepSleepDuration (Sekunden), quality (0 bis 1), hrAvg und
 * hrMin (Hertz, 0 = kein Wert); der Zeitpunkt ist der Beginn. Ältere Zeilen nennen nur einen Teil
 * davon. Derselbe Beginn mit anderem Inhalt kam im geprüften Archiv nicht vor; dann gälte die
 * Zeile mit mehr Angaben und zählte als zusammengelegt.
 */
fun sleepOfExport(entries: List<TimelineEntry>): Converted<SleepRecord> {
    val known = setOf("duration", "deepSleepDuration", "quality", "hrAvg", "hrMin")
    val unknown = LinkedHashSet<String>()
    val byStart = LinkedHashMap<Long, SleepRecord>()
    var duplicates = 0
    var combined = 0
    var rejected = 0
    for (entry in entries) {
        unknown.addAll(entry.values.keys - known)
        val duration = entry.values["duration"]?.let(::exactFloat)
        val deep = entry.values["deepSleepDuration"]
        val grade = entry.values["quality"]
        val low = entry.values["hrMin"]
        val mean = entry.values["hrAvg"]
        val deepF = deep?.let(::exactFloat)
        val gradeI = grade?.let { whole(it * 100, 0.01) }
        val lowF = low?.let(::exactFloat)
        val meanF = mean?.let(::exactFloat)
        val fits = duration != null && duration > 0f &&
            (deep == null || (deepF != null && deepF >= 0f)) &&
            (grade == null || (gradeI != null && gradeI in 0..100)) &&
            (low == null || (lowF != null && lowF >= 0f)) &&
            (mean == null || (meanF != null && meanF >= 0f))
        val record = if (fits) sleepRecordOf(entry.timeMs, duration!!, deepF, gradeI, lowF, meanF).takeIf { it.valid } else null
        if (record == null) {
            rejected++
            continue
        }
        val before = byStart[record.startMs]
        when {
            before == null -> byStart[record.startMs] = record
            before.raw.contentEquals(record.raw) -> duplicates++
            else -> {
                combined++
                if (record.raw.size >= before.raw.size) byStart[record.startMs] = record
            }
        }
    }
    return Converted(byStart.values.sortedBy { it.startMs }, entries.size, duplicates, combined, rejected, unknown)
}
