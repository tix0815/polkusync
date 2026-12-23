package polkusync.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Dekodierung und Export gegen die echten Rohdaten: Ergebnis muss dem des Python-Codes gleichen. */
class CapturesTest {
    @Test
    fun heatshrinkMatchesPython() {
        Fixtures.requireCaptures()
        for (id in Fixtures.ids) {
            val plain = heatshrinkDecode(File(Fixtures.captures, "logbook-$id.data.heatshrink").readBytes())
            assertEquals(Fixtures.golden("heatshrink", id), Fixtures.sha256(plain), "Workout $id")
        }
    }

    @Test
    fun decodedRecordsMatchPython() {
        Fixtures.requireCaptures()
        for (id in Fixtures.ids) {
            val table = Table(File(Fixtures.captures, "logbook-$id.descriptors.sbem").readBytes())
            assertTrue(table.unknownFormats.isEmpty() && table.unknownMods.isEmpty())
            val summary = decodeRecords(readChunks(File(Fixtures.captures, "logbook-$id.summary.sbem").readBytes()), table)
            assertEquals(Fixtures.golden("summary", id), Fixtures.digest(summary), "Summary $id")
            val workout = Workout.load(Fixtures.captures, id)
            assertEquals(Fixtures.golden("records", id), Fixtures.digest(workout.records), "Data $id")
            assertEquals(Fixtures.golden("points", id).toInt(), workout.points.size)
            assertEquals(Fixtures.golden("segments", id).toInt(), workout.segments.size)
            assertEquals(Fixtures.golden("stem", id), exportStem(workout))
            assertEquals(exportStem(workout), exportStem(Workout.load(Fixtures.captures, id, samples = false)))
        }
    }

    @Test
    fun gpxAndFitAreByteIdenticalToPython() {
        Fixtures.requireCaptures()
        for (id in Fixtures.ids) {
            val workout = Workout.load(Fixtures.captures, id)
            val stem = exportStem(workout)
            assertContentEquals(File(Fixtures.exports, "$stem.gpx").readBytes(), toGpx(workout).toByteArray(), "$stem.gpx")
            assertContentEquals(File(Fixtures.exports, "$stem.fit").readBytes(), encodeFit(workout), "$stem.fit")
        }
    }

    @Test
    fun exportWritesBothFilesAndSkipsExisting() {
        Fixtures.requireCaptures()
        val out = kotlin.io.path.createTempDirectory("export").toFile()
        try {
            val store = RawStore(Fixtures.captures)
            assertEquals(Fixtures.ids, store.completeIds())
            val id = Fixtures.ids.first()
            val written = exportWorkout(store, id, out)
            assertEquals(listOf("gpx", "fit"), written.map { it.extension })
            for (file in written) assertContentEquals(File(Fixtures.exports, file.name).readBytes(), file.readBytes())
            assertTrue(exportWorkout(store, id, out, skipExported = true).isEmpty())
        } finally {
            out.deleteRecursively()
        }
    }
}
