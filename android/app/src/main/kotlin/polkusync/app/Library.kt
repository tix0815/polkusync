package polkusync.app

import android.content.Context
import android.util.Log
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import polkusync.core.RawStore
import polkusync.core.Session
import polkusync.core.SessionSummary
import polkusync.core.Source
import polkusync.core.Sport
import polkusync.core.SportGroup
import polkusync.core.Stat
import polkusync.core.GpxException
import polkusync.core.Workout
import polkusync.core.hex
import polkusync.core.readGpxTrack
import polkusync.core.sessionOf
import polkusync.core.sessionOfFit
import polkusync.core.tr
import polkusync.core.withGpxTrack

private const val TAG = "PolkuSync"

/** Bei jeder Änderung an dem, was eine Zusammenfassung enthält, hochzählen: der Index wird dann neu gebaut. */
private const val INDEX_VERSION = 5

enum class ImportOutcome { IMPORTED, DUPLICATE, FAILED }

class ImportResult(val outcome: ImportOutcome, val name: String, val detail: String = "", val id: String? = null)

/**
 * Alle Aufzeichnungen auf dem Gerät: von der Uhr geholte Rohdaten (files/captures)
 * und importierte FIT-Dateien (files/imports). Die Übersicht kommt aus einem
 * Index, damit nicht bei jedem Start alles dekodiert wird.
 *
 * Neben einer importierten FIT-Datei kann eine GPX-Datei gleichen Namens liegen: der Track zu
 * einer FIT-Datei, die nur die Zusammenfassung enthält (so kommt es im Konto-Export der
 * Suunto-App vor). Beide Dateien bleiben unverändert.
 */
class Library(private val context: Context) {
    val captures = RawStore(File(context.filesDir, "captures"))
    val imports = File(context.filesDir, "imports")
    private val indexFile = File(context.filesDir, "index.json")
    private val mutex = Mutex()
    private val recent = LinkedHashMap<String, Session>()

    /** Geladene Aufzeichnungen verwerfen: Sie tragen fertige Texte (Liste „Alle Werte“) in der alten Sprache. */
    fun forgetLoaded() {
        synchronized(recent) { recent.clear() }
    }

    private val _summaries = MutableStateFlow<List<SessionSummary>?>(null)

    /** null, solange noch nichts geladen ist. Neueste zuerst. */
    val summaries: StateFlow<List<SessionSummary>?> = _summaries

    private class Entry(val stamp: String, val summary: SessionSummary)

    private fun zoneOffsetMin(timeMs: Long): Int =
        ZoneId.systemDefault().rules.getOffset(Instant.ofEpochMilli(timeMs)).totalSeconds / 60

    private fun importFile(id: String) = File(imports, "${id.removePrefix("f")}.fit")

    /** Der Track zu einer FIT-Datei ohne Messreihen, wenn einer beiliegt. */
    private fun trackFile(id: String) = File(imports, "${id.removePrefix("f")}.gpx")

    private fun importStamp(id: String): String {
        val track = trackFile(id)
        return "$INDEX_VERSION/${importFile(id).length()}" + if (track.exists()) "+${track.length()}" else ""
    }

    private fun decode(id: String): Session =
        if (id.startsWith("w")) {
            sessionOf(Workout.load(captures.dir, id.removePrefix("w").toLong()))
        } else {
            val session = sessionOfFit(id, importFile(id).readBytes(), ::zoneOffsetMin)
            val track = trackFile(id)
            if (!track.exists()) {
                session
            } else {
                try {
                    withGpxTrack(session, readGpxTrack(track.readBytes()))
                } catch (error: GpxException) {
                    session
                }
            }
        }

    /** Eine Aufzeichnung mit allen Messreihen. */
    suspend fun load(id: String): Session = withContext(Dispatchers.Default) {
        synchronized(recent) { recent[id] }?.let { return@withContext it }
        val session = decode(id)
        synchronized(recent) {
            recent[id] = session
            while (recent.size > 2) recent.remove(recent.keys.first())
        }
        session
    }

    /** Liest neu ein, was auf dem Gerät liegt. */
    suspend fun refresh() = withContext(Dispatchers.Default) {
        mutex.withLock {
            val old = readIndex()
            val next = LinkedHashMap<String, Entry>()
            var changed = false

            fun take(id: String, stamp: String) {
                val known = old[id]?.takeIf { it.stamp == stamp }
                if (known != null) {
                    next[id] = known
                    return
                }
                try {
                    next[id] = Entry(stamp, SessionSummary.of(decode(id)))
                    changed = true
                } catch (error: Exception) {
                    Log.e(TAG, tr("Aufzeichnung $id nicht lesbar", "Recording $id cannot be read"), error)
                }
            }

            for (id in captures.completeIds()) {
                val size = RawStore.PARTS.sumOf { captures.file(RawStore.rawName(id, it.second)).length() }
                take("w$id", "$INDEX_VERSION/$size")
            }
            for (file in imports.listFiles()?.filter { it.name.endsWith(".fit") }?.sortedBy { it.name } ?: emptyList()) {
                val id = "f${file.name.removeSuffix(".fit")}"
                take(id, importStamp(id))
            }
            if (changed || next.keys != old.keys) writeIndex(next)
            publish(next.values.map { it.summary })
        }
    }

    /** Importe, die dasselbe Workout wie eine Aufzeichnung der Uhr sind, werden nicht doppelt gezeigt. */
    private fun publish(all: List<SessionSummary>) {
        val watchStarts = all.filter { it.source == Source.WATCH }.map { it.startMs }
        _summaries.value = all
            .filter { s -> s.source == Source.WATCH || watchStarts.none { abs(it - s.startMs) <= SAME_START_MS } }
            .sortedByDescending { it.startMs }
    }

    /** Eine FIT-Datei aufnehmen. Schreibt nichts, wenn sie unlesbar oder schon vorhanden ist. */
    suspend fun importFit(name: String, data: ByteArray): ImportResult = withContext(Dispatchers.Default) {
        mutex.withLock {
            val hash = MessageDigest.getInstance("SHA-256").digest(data).hex().take(24)
            val id = "f$hash"
            val target = importFile(id)
            if (target.exists()) return@withLock ImportResult(ImportOutcome.DUPLICATE, name, tr("schon importiert", "already imported"), id)
            val session = try {
                sessionOfFit(id, data, ::zoneOffsetMin)
            } catch (error: Exception) {
                return@withLock ImportResult(ImportOutcome.FAILED, name, error.message ?: error.javaClass.simpleName)
            }
            val same = _summaries.value?.firstOrNull { abs(it.startMs - session.startMs) <= SAME_START_MS }
            if (same != null) {
                val where = if (same.source == Source.WATCH) tr("schon von der Uhr vorhanden", "already here from the watch") else tr("schon importiert", "already imported")
                return@withLock ImportResult(ImportOutcome.DUPLICATE, name, where, same.id)
            }
            imports.mkdirs()
            val part = File(imports, "${target.name}.part")
            part.writeBytes(data)
            Files.move(part.toPath(), target.toPath())
            val index = readIndex()
            index[id] = Entry(importStamp(id), SessionSummary.of(session))
            writeIndex(index)
            publish(index.values.map { it.summary })
            ImportResult(ImportOutcome.IMPORTED, name, id = id)
        }
    }

    /** Ein Import ohne Messreihen (FIT nur mit Zusammenfassung), dem noch kein Track beiliegt. */
    suspend fun wantsTrack(id: String): Boolean = withContext(Dispatchers.Default) {
        if (!id.startsWith("f") || !importFile(id).exists() || trackFile(id).exists()) return@withContext false
        val session = try {
            sessionOfFit(id, importFile(id).readBytes(), ::zoneOffsetMin)
        } catch (error: Exception) {
            return@withContext false
        }
        session.fixes.size == 0 && session.channels.isEmpty()
    }

    /**
     * Legt einem Import ohne Messreihen den Track aus einer GPX-Datei bei. Die Datei wird
     * unverändert gespeichert. Liefert, ob sie etwas gebracht hat.
     */
    suspend fun attachTrack(id: String, gpx: ByteArray): Boolean = withContext(Dispatchers.Default) {
        mutex.withLock {
            if (!id.startsWith("f") || !importFile(id).exists() || trackFile(id).exists()) return@withLock false
            val bare = sessionOfFit(id, importFile(id).readBytes(), ::zoneOffsetMin)
            val filled = try {
                withGpxTrack(bare, readGpxTrack(gpx))
            } catch (error: GpxException) {
                return@withLock false
            }
            if (filled === bare) return@withLock false
            val target = trackFile(id)
            val part = File(imports, "${target.name}.part")
            part.writeBytes(gpx)
            Files.move(part.toPath(), target.toPath())
            synchronized(recent) { recent.remove(id) }
            val index = readIndex()
            index[id] = Entry(importStamp(id), SessionSummary.of(filled))
            writeIndex(index)
            publish(index.values.map { it.summary })
            true
        }
    }

    /** Löscht einen Import. Aufzeichnungen der Uhr bleiben: ihre Rohdaten sind die Quelle. */
    suspend fun deleteImport(id: String) = withContext(Dispatchers.Default) {
        mutex.withLock {
            if (!id.startsWith("f")) return@withLock
            importFile(id).delete()
            trackFile(id).delete()
            synchronized(recent) { recent.remove(id) }
            val index = readIndex()
            index.remove(id)
            writeIndex(index)
            publish(index.values.map { it.summary })
        }
    }

    private fun point(array: JSONArray?): Pair<Double, Double>? =
        if (array != null && array.length() == 2) array.getDouble(0) to array.getDouble(1) else null

    private fun readIndex(): LinkedHashMap<String, Entry> {
        val out = LinkedHashMap<String, Entry>()
        if (!indexFile.exists()) return out
        try {
            val array = JSONArray(indexFile.readText())
            for (i in 0 until array.length()) {
                val o = array.getJSONObject(i)
                val stats = LinkedHashMap<Stat, Double>()
                val statObject = o.getJSONObject("stats")
                for (key in statObject.keys()) {
                    runCatching { Stat.valueOf(key) }.getOrNull()?.let { stats[it] = statObject.getDouble(key) }
                }
                val outline = o.getJSONArray("outline")
                val summary = SessionSummary(
                    id = o.getString("id"),
                    source = Source.valueOf(o.getString("source")),
                    startMs = o.getLong("start"),
                    utcOffsetMin = o.getInt("offset"),
                    sport = Sport(o.getString("sport"), o.getString("sportEn"), SportGroup.valueOf(o.getString("group"))),
                    stats = stats,
                    fixCount = o.getInt("fixes"),
                    outline = FloatArray(outline.length()) { if (outline.isNull(it)) Float.NaN else outline.getDouble(it).toFloat() },
                    startPoint = point(o.optJSONArray("startPoint")),
                    endPoint = point(o.optJSONArray("endPoint")),
                )
                out[summary.id] = Entry(o.getString("stamp"), summary)
            }
        } catch (error: Exception) {
            Log.w(TAG, "Index unlesbar, wird neu gebaut: ${error.message}")
            out.clear()
        }
        return out
    }

    private fun writeIndex(entries: Map<String, Entry>) {
        val array = JSONArray()
        for (entry in entries.values) {
            val s = entry.summary
            val stats = JSONObject()
            for ((stat, value) in s.stats) stats.put(stat.name, value)
            val outline = JSONArray()
            for (value in s.outline) outline.put(if (value.isNaN()) JSONObject.NULL else value.toDouble())
            array.put(
                JSONObject()
                    .put("id", s.id).put("stamp", entry.stamp).put("source", s.source.name)
                    .put("start", s.startMs).put("offset", s.utcOffsetMin)
                    .put("sport", s.sport.de).put("sportEn", s.sport.en).put("group", s.sport.group.name)
                    .put("stats", stats).put("fixes", s.fixCount).put("outline", outline)
                    .put("startPoint", s.startPoint?.let { JSONArray().put(it.first).put(it.second) } ?: JSONObject.NULL)
                    .put("endPoint", s.endPoint?.let { JSONArray().put(it.first).put(it.second) } ?: JSONObject.NULL)
            )
        }
        val part = File(indexFile.path + ".part")
        part.writeText(array.toString())
        Files.move(part.toPath(), indexFile.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    }

    companion object {
        /** So nah beieinander beginnende Aufzeichnungen gelten als dasselbe Workout. */
        const val SAME_START_MS = 2000L
    }
}
