package polkusync.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue

private class MemoryStore : RemoteStore {
    val files = LinkedHashMap<String, ByteArray>()
    var writes = 0
    var failAfter = Int.MAX_VALUE

    override fun list(dir: String): Map<String, Long>? =
        files.filterKeys { it.substringBeforeLast('/', "") == dir }.map { it.key.substringAfterLast('/') to it.value.size.toLong() }.toMap().takeIf { it.isNotEmpty() || dir.isEmpty() }

    override fun read(path: String) = files[path] ?: throw BackupException(BackupProblem.FOLDER, path)

    override fun write(path: String, data: ByteArray) {
        if (writes >= failAfter) throw BackupException(BackupProblem.UNREACHABLE, "weg")
        writes++
        // Der Grundsatz des Formats: Unter einem Namen gibt es nie einen anderen gültigen Inhalt.
        files[path]?.let { assertNotEquals(it.size, data.size, "$path überschrieben") }
        files[path] = data
    }

    override fun close() = Unit
}

class BackupTest {
    private fun bytes(size: Int, seed: Int) = ByteArray(size).also { java.util.Random(seed.toLong()).nextBytes(it) }

    private fun sources(files: Map<String, ByteArray>) = files.map { (path, data) -> BackupSource(path, sha256(data)) { data } }

    private val first = mapOf(
        "imports/2031-05-17_0930_hiking.fit" to bytes(5000, 1),
        "photos/abc.jpg" to bytes(9000, 2),
        "names.json" to "{}".toByteArray(),
        "health/activity.rec" to bytes(150_000, 3),
    )

    private fun run(store: RemoteStore, files: Map<String, ByteArray>, memo: BackupMemo = BackupMemo(), pass: String = "", now: Long = 2_000_000_000, install: String = "aaaa1111") =
        Backup.open(store, pass, create = true, rounds = 1000).update(sources(files), memo, install, "Testgerät", 1, now)

    private fun restore(store: RemoteStore, pass: String = "", index: Int = 0): Map<String, ByteArray> {
        val backup = Backup.open(store, pass, create = false)
        return backup.state(backup.stateNames()[index]).entries.associate { it.path to backup.load(it) }
    }

    private fun assertSame(want: Map<String, ByteArray>, got: Map<String, ByteArray>) {
        assertEquals(want.keys, got.keys)
        for ((path, data) in want) assertContentEquals(data, got[path], path)
    }

    @Test
    fun plainAndEncryptedComeBackUnchanged() {
        for (pass in listOf("", "blaue Uhr über dem Fluß")) {
            val store = MemoryStore()
            run(store, first, pass = pass)
            assertSame(first, restore(store, pass))
            if (pass.isNotEmpty()) {
                assertTrue(store.files.keys.none { "hiking" in it || "photos" in it }, "Namen verraten nichts")
                assertTrue(store.files.values.none { data -> String(data, Charsets.ISO_8859_1).contains("hiking") })
            } else {
                assertTrue(store.files.keys.any { it.startsWith("files/imports/2031-05-17_0930_hiking.") && it.endsWith(".fit") })
            }
        }
    }

    @Test
    fun onlyChangesAreSentAndOldStatesStay() {
        val store = MemoryStore()
        val memo = BackupMemo()
        run(store, first, memo)
        val quiet = run(store, first, memo)
        assertEquals(0, quiet.uploaded)
        assertFalse(quiet.newState)
        val grown = first + mapOf("health/activity.rec" to first.getValue("health/activity.rec") + bytes(400, 9), "names.json" to """{"a":1}""".toByteArray())
        val second = run(store, grown, memo, now = 2_000_000_100)
        assertEquals(2, second.uploaded, "letztes Stück der Aktivität und die Namen")
        assertSame(grown, restore(store))
        assertSame(first, restore(store, index = 1))
        // Gelöscht auf dem Handy: im neuen Stand weg, im alten noch da.
        run(store, grown - "photos/abc.jpg", memo, now = 2_000_000_200)
        assertFalse("photos/abc.jpg" in restore(store))
        assertTrue("photos/abc.jpg" in restore(store, index = 1))
    }

    @Test
    fun whatIsMissingOnTheServerIsNoticedAndSentAgain() {
        val store = MemoryStore()
        val memo = BackupMemo()
        run(store, first, memo)
        val photo = store.files.keys.first { it.startsWith("files/photos/") }
        store.files.remove(photo)
        val fit = store.files.keys.first { it.startsWith("files/imports/") }
        store.files[fit] = store.files.getValue(fit).copyOf(100)
        assertEquals(2, run(store, first, memo).uploaded)
        assertSame(first, restore(store))
        // Auch der Stand selbst: Ist er weg, entsteht ein neuer.
        store.files.keys.removeAll { it.startsWith("states/") }
        assertTrue(run(store, first, memo).newState)
        assertSame(first, restore(store))
    }

    @Test
    fun anAbortedRunLeavesNoStateAndContinues() {
        val store = MemoryStore().apply { failAfter = 3 }
        assertFailsWith<BackupException> { run(store, first) }
        assertNull(store.list("states"))
        store.failAfter = Int.MAX_VALUE
        assertEquals(4, run(store, first).uploaded, "sechs Stücke, zwei waren schon oben")
        assertSame(first, restore(store))
    }

    @Test
    fun twoPhonesShareAFolder() {
        val store = MemoryStore()
        run(store, first)
        val other = mapOf("names.json" to "[]".toByteArray())
        run(store, other, install = "bbbb2222", now = 2_000_000_050)
        assertEquals(listOf("bbbb2222", "aaaa1111"), Backup.open(store, "", false).stateNames().map { it.install })
        assertSame(other, restore(store))
        assertSame(first, restore(store, index = 1))
    }

    @Test
    fun wrongPasswordAndDamageAreNoticed() {
        val store = MemoryStore()
        run(store, first, pass = "richtig")
        for (wrong in listOf("falsch", "")) assertEquals(BackupProblem.PASSPHRASE, assertFailsWith<BackupException> { restore(store, wrong) }.problem)
        val place = store.files.keys.filter { it.startsWith("objects/") }
        store.files[place[0]] = store.files.getValue(place[1])
        assertEquals(BackupProblem.DAMAGED, assertFailsWith<BackupException> { restore(store, "richtig") }.problem)
        val plain = MemoryStore()
        run(plain, first)
        assertEquals(BackupProblem.PASSPHRASE, assertFailsWith<BackupException> { run(plain, first, pass = "neu") }.problem)
        assertEquals(BackupProblem.FOLDER, assertFailsWith<BackupException> { restore(MemoryStore()) }.problem)
    }

    @Test
    fun aStateFromTheServerCannotLeaveTheFolder() {
        for (path in listOf("../x", "a/../../x", "/etc/x", "a//b", "", "a\\b", "a/./b")) assertFalse(safeBackupPath(path), path)
        val good = BackupState(2_000_000_000, "x", 1, listOf(BackupEntry("names.json", 1, "00", listOf(BackupPart("files/names.0.json", 1))))).text()
        assertEquals(1, BackupState.parse(good).entries.size)
        for (bad in listOf(good.replace("\tnames.json", "\t../names.json"), good.substringBefore("end\t"), good.lines().filterNot { it.startsWith("file") }.joinToString("\n"), "")) {
            assertEquals(BackupProblem.DAMAGED, assertFailsWith<BackupException> { BackupState.parse(bad) }.problem)
        }
    }

    /** Gegen einen echten Server, wenn einer genannt ist: POLKUSYNC_SFTP=host:port:user:passwort:ordner. */
    @Test
    fun realServer() {
        val setting = System.getProperty("polkusync.sftp").orEmpty().split(":")
        assumeTrue(setting.size == 5)
        val open = SftpTarget(setting[0], setting[1].toInt(), setting[2], "${setting[4]}/lauf-${System.nanoTime()}", null)
        val key = assertFailsWith<UnknownHostKey> { SftpStore.connect(open, setting[3]) }.key
        println("${hostKeyType(key)} ${hostKeyFingerprint(key)}")
        val target = open.copy(hostKey = key)
        assertEquals(BackupProblem.LOGIN, assertFailsWith<BackupException> { SftpStore.connect(target, "falsch") }.problem)
        val otherKey = key.dropLast(8) + "AAAAAAA="
        assertEquals(BackupProblem.HOST_KEY_CHANGED, assertFailsWith<BackupException> { SftpStore.connect(target.copy(hostKey = otherKey), setting[3]) }.problem)
        assertEquals(BackupProblem.UNREACHABLE, assertFailsWith<BackupException> { SftpStore.connect(target.copy(port = 1), setting[3]) }.problem)
        for (pass in listOf("", "geheim")) {
            val here = target.copy(folder = target.folder + pass)
            SftpStore.connect(here, setting[3]).use { store ->
                assertNull(Backup.header(store).also { store.list("") })
                assertEquals(6, run(store, first, pass = pass).uploaded)
                assertEquals(0, run(store, first, pass = pass).uploaded)
            }
            SftpStore.connect(here, setting[3]).use { store -> assertSame(first, restore(store, pass)) }
        }
        assertEquals(BackupProblem.FOLDER, assertFailsWith<BackupException> { SftpStore.connect(target.copy(folder = "/gesperrt/x"), setting[3]).use { run(it, first) } }.problem)
    }
}
