package polkusync.core

import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import java.security.MessageDigest
import java.util.Properties

/** Rohdaten und Python-Exporte des Repos; sie sind privat und fehlen in einer fremden Kopie. */
object Fixtures {
    private val repo = File(System.getProperty("polkusync.repo") ?: "..")
    val captures = File(repo, "captures")
    val exports = File(repo, "exports")

    /**
     * Vergleichswerte aus dem Python-Code (make_golden.py). Sie stammen aus den privaten Rohdaten
     * und liegen deshalb nicht im Repository; ohne sie werden die Tests übersprungen, die sie brauchen.
     */
    val golden: Properties = Properties().apply {
        Fixtures::class.java.getResourceAsStream("/golden.properties")?.use { load(it) }
    }

    val ids: List<Long> =
        golden.stringPropertyNames().filter { it.startsWith("stem.") }.map { it.removePrefix("stem.").toLong() }.sorted()

    fun golden(key: String, id: Long): String = golden.getProperty("$key.$id") ?: error("kein Vergleichswert $key.$id")

    /** Überspringt den Test, wenn die privaten Rohdaten nicht da sind. */
    fun requireCaptures() {
        assumeTrue(ids.isNotEmpty() && ids.all { RawStore(captures).isComplete(it) }, "captures/ fehlt")
    }

    fun sha256(data: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(data).hex()

    /** Gleiche kanonische Form wie digest() in make_golden.py. */
    fun digest(records: List<Record>): String {
        val h = MessageDigest.getInstance("SHA-256")
        for (r in records) {
            h.update("${r.chunkId}|${r.timeMs ?: ""}|${r.utcOffsetMin ?: ""}".toByteArray())
            for (name in r.values.keys.sorted()) {
                val value = r.values.getValue(name)
                h.update("|$name=".toByteArray())
                for (item in if (value is List<*>) value else listOf(value)) {
                    when (item) {
                        is String -> h.update("s$item;".toByteArray())
                        is Double -> h.update("n%016x;".format(java.lang.Double.doubleToRawLongBits(item)).toByteArray())
                        else -> error("unerwarteter Werttyp $item")
                    }
                }
            }
            h.update("\n".toByteArray())
        }
        return h.digest().hex()
    }
}
