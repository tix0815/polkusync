package polkusync.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Mehrere Etappen als eine Aufzeichnung; alle Daten sind erfunden. */
class TourSessionTest {
    private val hike = Sport("Wandern", "Hiking", SportGroup.HIKE)
    private val day = 86_400_000L
    private val base = 1_900_000_000_000L / day * day + 8 * 3_600_000L

    /** [seconds] lang mit 1 m/s nach Norden; Höhe steigt von [from] bis [to]. */
    private fun stage(id: String, start: Long, seconds: Int, from: Double, to: Double, hr: Double, ownDistance: Boolean = true, track: Boolean = true, pauses: List<Span> = emptyList()): Session {
        val times = LongArray(seconds + 1) { start + it * 1000L }
        val step = Math.toDegrees(1 / 6371008.8)
        return Session(
            id, Source.FIT, start, 60, hike,
            mapOf(
                Stat.DURATION to seconds.toDouble(), Stat.ELAPSED to seconds.toDouble(), Stat.DISTANCE to seconds.toDouble(),
                Stat.ASCENT to maxOf(to - from, 0.0), Stat.HR_AVG to hr, Stat.ALT_MAX to maxOf(from, to), Stat.ALT_MIN to minOf(from, to), Stat.EPOC to 10.0,
            ),
            emptySet(),
            if (track) Fixes(times, DoubleArray(times.size) { 10 + it * step }, DoubleArray(times.size) { 20.0 }, intArrayOf(0)) else Fixes.EMPTY,
            mapOf(Metric.ALTITUDE to Series(times, DoubleArray(times.size) { from + (to - from) * it / seconds })),
            if (ownDistance) Series(times, DoubleArray(times.size) { it.toDouble() }) else null,
            pauses, emptyList(), null, emptyList(),
        )
    }

    private fun near(expected: Double, actual: Double?, tolerance: Double = 0.5) {
        assertNotNull(actual)
        assertTrue(abs(expected - actual) <= tolerance, "erwartet $expected, ist $actual")
    }

    private val first = stage("a", base, 3000, 500.0, 900.0, 100.0)
    private val second = stage("b", base + day, 1000, 1200.0, 700.0, 140.0, ownDistance = false)
    private val third = stage("c", base + day + 7_200_000, 2000, 700.0, 800.0, 120.0, pauses = listOf(Span(base + day + 7_300_000, base + day + 7_400_000)))

    @Test
    fun distanceRunsThroughAllStages() {
        val tour = joinTour(listOf(third, first, second))!!
        assertEquals(listOf("a", "b", "c"), tour.stages.map { it.session.id })
        assertEquals(listOf(1, 2, 2), tour.stages.map { it.day })
        near(6000.0, tour.session.distance!!.values.last())
        // Kilometer 3,5 liegt 500 m in der zweiten Etappe.
        val at = tour.session.timeAtDistance(3500.0)!!
        assertEquals("b", tour.stageAt(at).session.id)
        near((second.startMs + 500_000).toDouble(), tour.realMs(at).toDouble(), 1500.0)
        near(second.fixes.lat[500], tour.session.positionAt(at)!!.first, 2e-5)
        near(3500.0, tour.session.distanceAt(at))
        for (stage in tour.stages) near(stage.fromMeters, tour.session.distanceAt(stage.fromMs))
        // Die Linie entlang der Fixe zählt den Sprung zwischen den Etappen nicht mit.
        near(6000.0, tour.session.fixes.along.last(), 1.0)
    }

    @Test
    fun timeAxisIsShortAndAscending() {
        val tour = joinTour(listOf(first, second, third))!!
        val session = tour.session
        assertEquals(first.startMs, session.startMs)
        near(6000.0 + 2 * STAGE_GAP_MS / 1000, (session.endMs - session.startMs) / 1000.0)
        for (times in listOf(session.fixes.timeMs, session.distance!!.times) + session.channels.values.map { it.times }) {
            for (i in 1 until times.size) assertTrue(times[i] >= times[i - 1])
        }
        val values = session.distance!!.values
        for (i in 1 until values.size) assertTrue(values[i] >= values[i - 1])
        // Zwischen den Etappen ist Pause, an ihren Rändern nicht; Werte reichen nicht hinüber.
        val a = tour.stages[0]
        val b = tour.stages[1]
        assertTrue(session.isPaused(a.toMs + 1000))
        assertTrue(!session.isPaused(a.toMs) && !session.isPaused(b.fromMs))
        assertNull(session.valueAt(Metric.ALTITUDE, b.fromMs - 1000))
        assertEquals(1200.0, session.valueAt(Metric.ALTITUDE, b.fromMs))
        assertEquals(3, session.pauses.size)
        near(5900.0, session.activeSeconds(session.startMs, session.endMs), 1.0)
        assertEquals(tour.stages.map { it.firstFix }, session.fixes.segmentStarts.toList())
    }

    @Test
    fun figuresComeFromTheStages() {
        val tour = joinTour(listOf(first, second, third))!!
        val stats = tour.session.stats
        assertEquals(6000.0, stats[Stat.DISTANCE])
        assertEquals(1200.0, stats[Stat.ALT_MAX])
        assertEquals(500.0, stats[Stat.ALT_MIN])
        near((100.0 * 3000 + 140.0 * 1000 + 120.0 * 2000) / 6000, stats[Stat.HR_AVG], 1e-9)
        near(1.0, stats[Stat.SPEED_AVG], 1e-9)
        assertTrue(Stat.HR_AVG in tour.session.computed && Stat.DISTANCE !in tour.session.computed)
        assertNull(stats[Stat.EPOC])
        assertNull(stats[Stat.ELAPSED])
        assertEquals(hike, tour.session.sport)
        val (time, height) = summitOf(tour.session)!!
        assertEquals(1200.0, height)
        assertEquals("b", tour.stageAt(time).session.id)
        // Der Anstieg zwischen zwei Etappen zählt nicht als Aufstieg.
        near(500.0, rangeStats(tour.session, tour.session.startMs, tour.session.endMs).climb!!.ascent, 5.0)
    }

    @Test
    fun recordingsWithoutTrackAreLeftOut() {
        val indoor = stage("x", base + 2 * day, 600, 0.0, 0.0, 90.0, track = false)
        val tour = joinTour(listOf(first, indoor))!!
        assertEquals(listOf("x"), tour.left.map { it.id })
        assertEquals(3000.0, tour.session.stats[Stat.DISTANCE])
        assertNull(joinTour(listOf(indoor)))
    }
}
