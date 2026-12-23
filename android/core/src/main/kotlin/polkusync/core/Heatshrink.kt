package polkusync.core

/**
 * Heatshrink-Dekompression (LZSS), Parameter der Uhr: window 2^7, lookahead 2^5.
 *
 * Eigenimplementierung des Formats von https://github.com/atomicobject/heatshrink
 * (ISC): Bitstrom MSB-zuerst; Tag 1 = Literal (8 Bit), Tag 0 = Rückverweis aus
 * Index (window Bits, Abstand-1) und Zähler (lookahead Bits, Länge-1).
 */
fun heatshrinkDecode(data: ByteArray, windowBits: Int = 7, lookaheadBits: Int = 5): ByteArray {
    var out = ByteArray(maxOf(64, data.size * 2))
    var length = 0
    var pos = 0L
    val total = data.size * 8L

    fun read(n: Int): Int {
        if (pos + n > total) return -1
        var value = 0
        repeat(n) {
            value = (value shl 1) or ((data[(pos shr 3).toInt()].toInt() shr (7 - (pos and 7).toInt())) and 1)
            pos++
        }
        return value
    }

    fun append(b: Byte) {
        if (length == out.size) out = out.copyOf(out.size * 2)
        out[length++] = b
    }

    while (true) {
        val tag = read(1)
        if (tag < 0) break
        if (tag == 1) {
            val literal = read(8)
            if (literal < 0) break
            append(literal.toByte())
        } else {
            val index = read(windowBits)
            val count = read(lookaheadBits)
            if (index < 0 || count < 0) break
            val distance = index + 1
            repeat(count + 1) { append(if (distance <= length) out[length - distance] else 0) }
        }
    }
    return out.copyOf(length)
}
