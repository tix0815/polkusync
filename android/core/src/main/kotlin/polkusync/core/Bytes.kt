package polkusync.core

internal fun u8(b: ByteArray, at: Int): Int = b[at].toInt() and 0xFF

internal fun u16(b: ByteArray, at: Int): Int = u8(b, at) or (u8(b, at + 1) shl 8)

internal fun u32(b: ByteArray, at: Int): Long =
    u16(b, at).toLong() or (u16(b, at + 2).toLong() shl 16)

internal fun u64(b: ByteArray, at: Int): Long = u32(b, at) or (u32(b, at + 4) shl 32)

internal fun le16(value: Int): ByteArray = byteArrayOf(value.toByte(), (value shr 8).toByte())

internal fun i16(b: ByteArray, at: Int): Int = u16(b, at).toShort().toInt()

internal fun le24(value: Int): ByteArray = byteArrayOf(value.toByte(), (value shr 8).toByte(), (value shr 16).toByte())

internal fun le32(value: Long): ByteArray =
    byteArrayOf(value.toByte(), (value shr 8).toByte(), (value shr 16).toByte(), (value shr 24).toByte())

internal fun le64(value: Long): ByteArray = ByteArray(8) { (value shr (8 * it)).toByte() }

fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

fun String.unhex(): ByteArray = ByteArray(length / 2) { substring(2 * it, 2 * it + 2).toInt(16).toByte() }
