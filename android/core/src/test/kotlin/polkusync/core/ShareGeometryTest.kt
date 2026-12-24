package polkusync.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Teilen-Bild: Rechnungen an erfundenen Spuren. */
class ShareGeometryTest {
    /** Geradeaus nach Osten, je Sekunde 10 m, Höhe steigt um 1 m; in Sekunde 50 bis 59 Tempo 0. */
    private fun session(stats: Map<Stat, Double> = emptyMap(), n: Int = 200): Session {
        val times = LongArray(n) { it * 1000L }
        val lon = DoubleArray(n) { it * 10.0 / 111_195.0 }
        return Session(
            id = "x", source = Source.FIT, startMs = 0, utcOffsetMin = 0, sport = Sport("Wandern", "Hiking", SportGroup.HIKE),
            stats = stats, computed = emptySet(), fixes = Fixes(times, DoubleArray(n), lon, intArrayOf(0, 100)),
            channels = mapOf(
                Metric.ALTITUDE to Series(times, DoubleArray(n) { it.toDouble() }),
                Metric.SPEED to Series(times, DoubleArray(n) { if (it in 50..59) 0.0 else 36.0 }),
            ),
            distance = Series(times, DoubleArray(n) { it * 10.0 }), pauses = emptyList(), laps = emptyList(), hrZones = null, details = emptyList(),
        )
    }

    @Test
    fun trackAndProfile() {
        val track = assertNotNull(shareTrack(session(), samples = 20))
        assertEquals(200, track.x.size)
        assertEquals(listOf(100), track.breaks.indices.filter { track.breaks[it] })
        assertEquals(1990.0, track.meters, 1e-6)
        val profile = assertNotNull(track.altitudeProfile)
        assertTrue(profile.values.toList().zipWithNext().all { (a, b) -> b > a })
        // Der Stand zieht das Tempo über der Strecke nicht herunter.
        assertTrue(assertNotNull(track.speedProfile).values.all { it == 36.0 })
    }

    @Test
    fun emptyPiecesAreInterpolated() {
        // Mehr Stücke als Messwerte: Es darf keine Löcher und keine Sprünge geben.
        val values = assertNotNull(assertNotNull(shareTrack(session(n = 20), samples = 100)).altitudeProfile).values
        assertTrue(values.toList().zipWithNext().all { (a, b) -> b >= a && b - a < 1.0 })
        assertEquals(19.0, values.last(), 1e-9)
    }

    @Test
    fun privacyCutsTrackProfileAndStart() {
        val track = assertNotNull(shareTrack(session(), privacyMeters = 205.0))
        assertTrue(track.startLon * 111_195 >= 204)
        assertTrue(track.meters < 1990 - 2 * 200)
        assertTrue(assertNotNull(track.altitudeProfile).low >= 20)
        assertNull(shareTrack(session(), privacyMeters = 5000.0))
    }

    @Test
    fun figures() {
        val a = session(mapOf(Stat.DISTANCE to 1000.0, Stat.DURATION to 100.0, Stat.HR_AVG to 100.0, Stat.ALT_MAX to 5.0, Stat.SPEED_AVG to 11.0))
        val b = session(mapOf(Stat.DISTANCE to 3000.0, Stat.DURATION to 300.0, Stat.HR_AVG to 140.0, Stat.ALT_MAX to 9.0))
        val c = session(mapOf(Stat.DURATION to 600.0))
        assertEquals(11.0, shareFigure(ShareFigure.SPEED_AVG, listOf(a))) // die Zahl des Geräts
        assertEquals(10.0, shareFigure(ShareFigure.SPEED_AVG, listOf(a, b, c)))
        assertEquals(130.0, shareFigure(ShareFigure.HR_AVG, listOf(a, b, c)))
        assertEquals(4000.0, shareFigure(ShareFigure.DISTANCE, listOf(a, b, c)))
        assertEquals(9.0, shareFigure(ShareFigure.ALT_MAX, listOf(a, b, c)))
        assertNull(shareFigure(ShareFigure.ENERGY, listOf(a, b, c)))
        assertEquals(10, ShareFigure.entries.size)
        assertEquals(4, ShareFigure.DEFAULT.size)
    }

    @Test
    fun viewFitsAndNeedsTheRightTiles() {
        val box = WorldBox(0.5, 0.51, 0.3, 0.32)
        val view = fitView(box, 100.0, 50.0, 400.0, 400.0)
        assertEquals(50f, view.y(0.3), 0.01f)
        assertEquals(450f, view.y(0.32), 0.01f)
        assertEquals(300f, view.x(0.505), 0.01f)
        val z = view.tileZoom(1.0, 19)
        val size = view.scale / (1 shl z)
        val tiles = tilesIn(view, z, 0.0, 0.0, 600.0, 500.0)
        assertEquals(tiles.size, tiles.toSet().size)
        assertTrue(tiles.minOf { it.first } * size + view.offsetX <= 0)
        assertTrue((tiles.maxOf { it.first } + 1) * size + view.offsetX >= 600)
        assertTrue((tiles.maxOf { it.second } + 1) * size + view.offsetY >= 500)
        assertTrue(tiles.size <= 5 * 4)
        // Eine Spur ohne Ausdehnung zoomt nicht ins Unendliche.
        assertTrue(fitView(WorldBox(0.5, 0.5, 0.5, 0.5), 0.0, 0.0, 100.0, 100.0).tileZoom(1.0, 19) <= 19)
    }

    @Test
    fun scaleBar() {
        assertEquals(200, scaleBarMeters(1.0, 240.0))
        assertEquals(1000, scaleBarMeters(5.0, 240.0))
        assertEquals(500, scaleBarMeters(2.1, 240.0))
    }

    private fun square(x: Double, y: Double, r: Double = 0.01) = WorldBox(x - r, x + r, y - r, y + r)

    @Test
    fun farStagesGoToTheInset() {
        val base = listOf(square(0.50, 0.50), square(0.51, 0.51), square(0.52, 0.50), square(0.50, 0.52))
        assertEquals(emptySet(), farStages(base, 1.0))
        assertEquals(setOf(4), farStages(base + square(0.9, 0.5), 1.0))
        assertEquals(setOf(4, 5), farStages(base + square(0.9, 0.5) + square(0.9, 0.51), 1.0))
        // Eine Durchquerung bleibt ganz auf der Karte.
        assertEquals(emptySet(), farStages((0 until 8).map { square(0.3 + it * 0.02, 0.5) }, 1.0))
    }

    @Test
    fun badgesKeepApart() {
        val same = FloatArray(200) { if (it % 2 == 0) it * 4f else 100f }
        val spots = badgeSpots(listOf(same, same))
        assertTrue(abs(spots[0].first - spots[1].first) >= 140f)
    }

    @Test
    fun levels() {
        assertEquals(listOf(0, 0, 5, 5, 3), shareLevels(doubleArrayOf(Double.NaN, 0.0, 10.0, Double.NaN, 5.0), 0.0, 10.0, 6).toList())
        assertEquals(36.0, speedTop(DoubleArray(100) { if (it < 50) 0.0 else 36.0 }))
        assertNull(speedTop(doubleArrayOf(0.0, Double.NaN)))
    }
}
