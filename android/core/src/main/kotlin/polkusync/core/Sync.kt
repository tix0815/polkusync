package polkusync.core

import java.io.File
import java.nio.file.Files

/* Abruf-Ablauf und Export. Übertragen aus src/suunto/cli.py (pull_entries, export, sync). */

/** Ordner mit den Rohdateien, Namen wie auf dem Mac: logbook-<id>.<teil>. */
class RawStore(val dir: File) {
    fun file(name: String) = File(dir, name)

    fun exists(name: String) = file(name).exists()

    /**
     * Rohdaten nie überschreiben. false, wenn die Datei schon existiert.
     * Geschrieben wird erst unter einem Hilfsnamen, damit nach einem Abbruch
     * keine halbe Datei unter dem endgültigen Namen liegt.
     */
    fun save(name: String, data: ByteArray): Boolean {
        dir.mkdirs()
        val target = file(name)
        if (target.exists()) return false
        val part = file("$name.part")
        part.writeBytes(data)
        Files.move(part.toPath(), target.toPath())
        return true
    }

    /** IDs, zu denen alle drei Rohdateien da sind. */
    fun completeIds(): List<Long> =
        (dir.list() ?: emptyArray())
            .filter { it.startsWith("logbook-") && it.endsWith(".data.heatshrink") }
            .mapNotNull { it.removePrefix("logbook-").removeSuffix(".data.heatshrink").toLongOrNull() }
            .filter { isComplete(it) }
            .sorted()

    fun isComplete(id: Long) = PARTS.all { exists(rawName(id, it.second)) }

    companion object {
        /** Pfadteil auf der Uhr -> Dateiendung. Reihenfolge = Abrufreihenfolge. */
        val PARTS = listOf(
            "Descriptors" to "descriptors.sbem",
            "Summary" to "summary.sbem",
            "Data" to "data.heatshrink",
        )

        fun rawName(id: Long, suffix: String) = "logbook-$id.$suffix"
    }
}

class PullResult(
    /** neu vollständig geholt */
    val done: List<Long>,
    /** unvollständig übertragen und deshalb nicht gespeichert */
    val failed: List<Long>,
)

interface PullListener {
    fun entryStarted(id: Long) {}

    fun saved(name: String, bytes: Int) {}

    /** received Byte von expected (0 = unbekannt) des Data-Stroms. */
    fun progress(id: Long, received: Int, expected: Long) {}

    fun notSaved(id: Long, reason: String) {}
}

/** Fehlende Rohdateien der genannten Einträge holen. */
suspend fun pullEntries(
    wb: Whiteboard,
    entries: List<LogEntry>,
    ids: List<Long>,
    store: RawStore,
    listener: PullListener = object : PullListener {},
): PullResult {
    val sizes = entries.associate { it.id to it.size }
    val done = mutableListOf<Long>()
    val failed = mutableListOf<Long>()
    for (id in ids) {
        if (store.isComplete(id)) continue
        val base = "/Logbook/byId/$id"
        listener.entryStarted(id)
        for ((part, suffix) in RawStore.PARTS.take(2)) {
            val name = RawStore.rawName(id, suffix)
            if (!store.exists(name)) {
                val data = wb.readPaged("$base/$part")
                if (store.save(name, data)) listener.saved(name, data.size)
            }
        }
        val dataName = RawStore.rawName(id, "data.heatshrink")
        if (store.exists(dataName)) continue
        // Die Uhr nennt in der Eintragsliste die Größe von Data + Summary
        // (Annahme aus zwei Workouts, protocol-notes.md Abschnitt 8). Ein
        // abgerissener Stream würde sonst als vollständig gespeichert und nie
        // wieder geholt.
        val total = sizes[id]
        val expected = (total ?: 0L) - store.file(RawStore.rawName(id, "summary.sbem")).length()
        val data = wb.readBulk("$base/Data") { listener.progress(id, it, if (total != null) expected else 0L) }
        if (total != null && data.size.toLong() != expected) {
            listener.notSaved(id, tr("${data.size} Byte empfangen, die Uhr nennt $expected", "${data.size} bytes received, the watch says $expected"))
            failed.add(id)
            continue
        }
        val magic = "SBEM0103".toByteArray(Charsets.US_ASCII)
        val plain = heatshrinkDecode(data)
        if (plain.size < 8 || !plain.copyOfRange(0, 8).contentEquals(magic)) {
            listener.notSaved(id, tr("Data lässt sich nicht entpacken", "Data cannot be unpacked"))
            failed.add(id)
            continue
        }
        if (store.save(dataName, data)) listener.saved(dataName, data.size)
        done.add(id)
    }
    return PullResult(done, failed)
}

/**
 * GPX und FIT eines Workouts schreiben. Liefert die geschriebenen Dateien.
 *
 * skipExported: nichts tun, wenn es zu diesem Workout schon eine Exportdatei gibt.
 */
fun exportWorkout(store: RawStore, id: Long, outDir: File, skipExported: Boolean = false): List<File> {
    val stem = exportStem(Workout.load(store.dir, id, samples = false))
    val gpx = File(outDir, "$stem.gpx")
    val fit = File(outDir, "$stem.fit")
    if (skipExported && (gpx.exists() || fit.exists())) return emptyList()
    val workout = Workout.load(store.dir, id)
    outDir.mkdirs()
    val written = mutableListOf<File>()
    if (workout.points.isNotEmpty()) {
        gpx.writeText(toGpx(workout), Charsets.UTF_8)
        written.add(gpx)
    }
    fit.writeBytes(encodeFit(workout))
    written.add(fit)
    return written
}
