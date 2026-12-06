package io.glimpse.extractor.douyin.sign

import kotlin.test.Test
import kotlin.test.assertEquals

class Sm3Test {
    @Test
    fun `sm3 matches official GM_T 0004-2012 test vectors`() {
        assertEquals(
            "1ab21d8355cfa17f8e61194831e81a8f22bec8c728fefb747ed035eb5082aa2b",
            Sm3.digestHex(ByteArray(0))
        )
        assertEquals(
            "66c7f0f462eeedd9d1f2d46bdc10e4e24167c4875cf2f7a2297da02b8f4ba8e0",
            Sm3.digestHex("abc".encodeToByteArray())
        )
        assertEquals(
            "debe9ff92275b8a138604889c18e5a4d6fdb70e5387e5765293dcba39c0c5732",
            Sm3.digestHex("abcd".repeat(16).encodeToByteArray())
        )
    }
}
