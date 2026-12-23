package polkusync.core

import kotlin.test.Test
import kotlin.test.assertEquals

class BytesTest {
    @Test
    fun littleEndian() {
        val b = "0102030405060708".unhex()
        assertEquals(0x0201, u16(b, 0))
        assertEquals(0x04030201L, u32(b, 0))
        assertEquals(0x0807060504030201L, u64(b, 0))
        assertEquals("0102", le16(0x0201).hex())
        assertEquals("ffffffff", le32(0xFFFFFFFFL).hex())
    }
}
