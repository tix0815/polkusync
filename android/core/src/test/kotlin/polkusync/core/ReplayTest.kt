package polkusync.core

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Spielt einen Rohmitschnitt des Mac-Tools (captures/<label>-*.jsonl) ab: Der Kotlin-Client
 * muss dieselben Bytes senden wie damals der Python-Client und aus den aufgezeichneten
 * Antworten der Uhr dieselben Dateien zusammensetzen.
 */
private class Replay(log: File) : Transport {
    lateinit var whiteboard: Whiteboard
    private val events: List<Pair<String, ByteArray>> = log.readLines().mapNotNull { line ->
        val dir = Regex("\"dir\": \"(tx|rx)\"").find(line)?.groupValues?.get(1) ?: return@mapNotNull null
        dir to Regex("\"hex\": \"([0-9a-f]*)\"").find(line)!!.groupValues[1].unhex()
    }
    private var at = 0
    var sent = 0
        private set

    override suspend fun write(data: ByteArray) {
        var matched = 0
        while (matched < data.size) {
            if (at >= events.size) fail("Client sendet mehr als im Mitschnitt: ${data.hex()}")
            val (dir, bytes) = events[at++]
            if (dir == "rx") {
                whiteboard.onNotify(bytes)
                continue
            }
            val ours = data.copyOfRange(matched, minOf(data.size, matched + bytes.size))
            assertEquals(bytes.hex(), ours.hex(), "gesendete Bytes ab Offset $matched von ${data.hex()}")
            matched += bytes.size
        }
        sent++
        while (at < events.size && events[at].first == "rx") whiteboard.onNotify(events[at++].second)
    }

    val finished: Boolean get() = at == events.size
}

class ReplayTest {
    private fun replay(logName: String, alreadyThere: List<Long>, expectPulled: List<Long>) = runTest {
        Fixtures.requireCaptures()
        val log = File(Fixtures.captures, logName)
        assumeTrue(log.exists(), "$logName fehlt")
        val dir = kotlin.io.path.createTempDirectory("replay").toFile()
        try {
            val store = RawStore(dir)
            for (id in alreadyThere) {
                for ((_, suffix) in RawStore.PARTS) {
                    File(Fixtures.captures, RawStore.rawName(id, suffix)).copyTo(store.file(RawStore.rawName(id, suffix)))
                }
            }
            val notes = mutableListOf<String>()
            val transport = Replay(log)
            val whiteboard = Whiteboard(transport) { notes.add(it) }
            transport.whiteboard = whiteboard

            whiteboard.start()
            val entries = whiteboard.listEntries()
            assertEquals(Fixtures.ids, entries.map { it.id })
            val result = pullEntries(whiteboard, entries, alreadyThere + expectPulled, store)

            assertEquals(expectPulled, result.done)
            assertTrue(result.failed.isEmpty())
            assertTrue(transport.finished, "Mitschnitt nicht bis zum Ende abgespielt")
            assertFalse(notes.any { it.startsWith("unerwartet") || "verworfen" in it }, notes.joinToString("\n"))
            for (id in expectPulled) {
                for ((_, suffix) in RawStore.PARTS) {
                    val name = RawStore.rawName(id, suffix)
                    assertContentEquals(File(Fixtures.captures, name).readBytes(), store.file(name).readBytes(), name)
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun pullOfNewestEntryReproducesCapture() {
        Fixtures.requireCaptures()
        replay("pull-20261223-154245.jsonl", alreadyThere = emptyList(), expectPulled = listOf(Fixtures.ids[1]))
    }

    @Test
    fun pullOfRemainingEntryReproducesCapture() {
        Fixtures.requireCaptures()
        replay("pull-20261223-154500.jsonl", alreadyThere = listOf(Fixtures.ids[1]), expectPulled = listOf(Fixtures.ids[0]))
    }

    /** Der erste vollständige Abruf der Android-App an der Uhr, beide Einträge nacheinander. */
    @Test
    fun fullSyncFromThePhoneReproducesCapture() {
        Fixtures.requireCaptures()
        replay("android-sync-20261223-164905.jsonl", alreadyThere = emptyList(), expectPulled = Fixtures.ids)
    }

    @Test
    fun rawStoreNeverOverwrites() {
        val dir = kotlin.io.path.createTempDirectory("store").toFile()
        try {
            val store = RawStore(dir)
            assertTrue(store.save("a.bin", byteArrayOf(1, 2, 3)))
            assertFalse(store.save("a.bin", byteArrayOf(9)))
            assertContentEquals(byteArrayOf(1, 2, 3), store.file("a.bin").readBytes())
            assertEquals(listOf("a.bin"), dir.list()!!.toList())
        } finally {
            dir.deleteRecursively()
        }
    }
}
