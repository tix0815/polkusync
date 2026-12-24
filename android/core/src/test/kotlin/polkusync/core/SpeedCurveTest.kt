package polkusync.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Die Tempo-Kurve für die Anzeige: Steigungsgrenze und Standzeiten. Erfundene Reihen. */
class SpeedCurveTest {
    private fun seconds(count: Int) = FloatArray(count) { it.toFloat() }

    @Test
    fun aGentleSeriesStaysAsItIs() {
        val x = seconds(6)
        val y = floatArrayOf(4.0f, 4.1f, 4.2f, 4.1f, 4.0f, 4.1f)
        assertContentEquals(y, limitSlope(x, y, 0.5f))
        // ohne Grenze, mit unsinniger Grenze und für einen einzelnen Punkt ebenfalls
        assertContentEquals(y, limitSlope(x, y, Float.POSITIVE_INFINITY))
        assertContentEquals(y, limitSlope(x, y, 0f))
        assertContentEquals(floatArrayOf(3f), limitSlope(floatArrayOf(0f), floatArrayOf(3f), 0.5f))
    }

    @Test
    fun noFlankIsSteeperThanTheLimit() {
        // ein Sprung nach oben, eine Spitze und ein Einbruch
        val y = FloatArray(60) { 4f }
        for (i in 20 until 60) y[i] = 6f
        y[10] = 9f
        y[40] = 0f
        val x = seconds(y.size)
        val out = limitSlope(x, y, 0.25f)
        for (i in 1 until out.size) assertTrue(abs(out[i] - out[i - 1]) <= 0.25f + 1e-5f, "Stelle $i: ${out[i - 1]} -> ${out[i]}")
        // der Sprung bleibt an seinem Ort: auf halber Höhe genau dort, wo er war
        assertEquals(5f, (out[19] + out[20]) / 2, 0.13f)
        // weit weg von allem bleibt der Wert der Reihe
        assertEquals(4f, out[0])
        assertEquals(6f, out[59])
        // die Spitze und der Einbruch von je einem Wert sind fast verschwunden
        assertTrue(out[10] <= 4.25f, "Spitze: ${out[10]}")
        assertTrue(out[40] >= 5.75f, "Einbruch: ${out[40]}")
    }

    @Test
    fun theLimitCountsAlongXNotPerSample() {
        // derselbe Sprung über eine Lücke von 100 Einheiten: dort ist jede Änderung erlaubt
        val x = floatArrayOf(0f, 1f, 2f, 102f, 103f)
        val y = floatArrayOf(4f, 4f, 4f, 1f, 1f)
        assertContentEquals(y, limitSlope(x, y, 0.25f))
        // zwei Punkte am selben Ort haben keinen Spielraum: Sie landen auf demselben Wert
        val same = limitSlope(floatArrayOf(0f, 5f, 5f, 10f), floatArrayOf(4f, 4f, 0f, 0f), 0.2f)
        assertEquals(same[1], same[2])
        assertEquals(2f, same[1], 1e-5f)
    }

    @Test
    fun standstillsAreTheRunsOfZeroSpeed() {
        val times = LongArray(10) { 1_000L * it }
        val speed = Series(times, doubleArrayOf(4.0, 0.0, 0.0, 0.0, 1.2, 0.0, 3.9, 4.0, 0.0, 0.0))
        val stops = standstills(speed)
        assertEquals(listOf(1_000L to 3_000L, 5_000L to 5_000L, 8_000L to 9_000L), stops.map { it.startMs to it.endMs })
        assertTrue(standstills(Series(times, DoubleArray(10) { 4.0 })).isEmpty())
        assertTrue(standstills(Series(LongArray(0), DoubleArray(0))).isEmpty())
    }

    @Test
    fun theReferenceIsABriskPaceWithoutStandstill() {
        val values = FloatArray(100) { if (it < 50) 0f else (it - 49) / 10f } // 0,1 bis 5,0 und fünfzigmal 0
        assertEquals(4.6f, speedReference(values), 1e-5f)
        assertEquals(0f, speedReference(FloatArray(5)))
        assertEquals(0f, speedReference(FloatArray(0)))
    }
}
