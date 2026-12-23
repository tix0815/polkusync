package polkusync.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Erwartungswerte hier stammen aus CPython 3.13 (siehe make_golden.py und dessen Aufrufausgabe). */
class PythonParityTest {
    private fun bits(hexFloat: String) = java.lang.Double.doubleToRawLongBits(java.lang.Double.parseDouble(hexFloat))

    private fun assertLinear(expression: String, scale: String, offset: String) {
        val result = linear(expression) ?: error("$expression nicht auswertbar")
        assertEquals(bits(scale), java.lang.Double.doubleToRawLongBits(result.first), "Faktor von $expression")
        assertEquals(bits(offset), java.lang.Double.doubleToRawLongBits(result.second), "Offset von $expression")
    }

    @Test
    fun modExpressionsMatchPython() {
        assertLinear("x/5-1000", "0x1.999999999a000p-3", "-0x1.f400000000000p+9")
        assertLinear("PI*x/(10^7*180)", "0x1.dfc0a0acf97e2p-30", "0x0.0p+0")
        assertLinear("PI*x/100/180", "0x1.6e05a695f8191p-13", "0x0.0p+0")
        assertLinear("x*3.6", "0x1.ccccccccccccdp+1", "0x0.0p+0")
        assertLinear("x+85000", "0x1.0000000000000p+0", "0x1.4c08000000000p+16")
        assertLinear("x/(1000*128)", "0x1.0624dd2f1a9fcp-17", "0x0.0p+0")
        assertLinear("2^-1*x", "0x1.0000000000000p-1", "0x0.0p+0")
        assertLinear("-(x)/4", "-0x1.0000000000000p-2", "-0x0.0p+0")
    }

    @Test
    fun rejectsWhatPythonRejects() {
        for (expression in listOf("x*x", "x/0", "+x", "sin(x)", "-x^2", "", "x)", "2 3")) {
            assertNull(linear(expression), expression)
        }
    }

    @Test
    fun formatsLikePython() {
        assertEquals("0.12", fixed(0.125, 2))
        assertEquals("0.38", fixed(0.375, 2))
        assertEquals("-0.0", fixed(-0.04, 1))
        assertEquals("-0.0", fixed(-0.0, 1))
        assertEquals("2", fixed(2.5, 0))
        assertEquals("0.0000001", fixed(1e-7, 7))
        assertEquals("52.1234568", fixed(52.123456789012, 7))
        assertEquals("1454.5", fixed(1454.45, 1))
    }

    @Test
    fun roundsAndSumsLikePython() {
        assertEquals(listOf(0.0, 2.0, 2.0, -0.0, -2.0), listOf(0.5, 1.5, 2.5, -0.5, -1.5).map { pyRound(it) })
        assertEquals(1.0, pySum(List(10) { 0.1 })) // naiv aufsummiert wäre es 0.9999999999999999
        assertNull(pyMean(emptyList()))
    }

    @Test
    fun local64CarriesTheUtcOffset() {
        // eine Ortszeit bei UTC+2 (8 Viertelstunden)
        val local = 1700090200832L + 2 * 3600 * 1000
        assertEquals(1700090200832L, decodeLocal64(local or (8L shl 56)))
        assertEquals(1700090200832L + 4 * 3600 * 1000, decodeLocal64(local or (0xF8L shl 56))) // UTC-2
    }

    @Test
    fun fitCrcMatchesKnownValue() {
        // Kopf einer FIT-Datei: 14, 0x20, Profil 2140, Länge 0, ".FIT" -> CRC wie crc16() in fit.py
        val header = byteArrayOf(14, 0x20) + le16(2140) + le32(0) + ".FIT".toByteArray()
        assertEquals(0x3B38, fitCrc16(header))
    }
}
