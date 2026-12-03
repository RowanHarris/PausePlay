package com.example.pauseplay.ecobee

import com.example.pauseplay.ecobee.crypto.Tlv8
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class Tlv8Test {

    @Test
    fun encodeAndDecode_handlesShortValues() {
        val pubKey = ByteArray(32) { (it + 1).toByte() }
        val encoded = Tlv8.encode(
            Tlv8.TAG_STATE to byteArrayOf(0x01),
            Tlv8.TAG_PUBLIC_KEY to pubKey,
        )
        val decoded = Tlv8.decode(encoded)
        assertArrayEquals(byteArrayOf(0x01), decoded[Tlv8.TAG_STATE])
        assertArrayEquals(pubKey, decoded[Tlv8.TAG_PUBLIC_KEY])
    }

    @Test
    fun encodeAndDecode_fragmentsAndReassemblesValuesOver255Bytes() {
        val large = ByteArray(600) { (it * 7 and 0xFF).toByte() }
        val encoded = Tlv8.encode(
            Tlv8.TAG_STATE to byteArrayOf(0x02),
            Tlv8.TAG_ENCRYPTED_DATA to large,
        )
        // 3 bytes for state + (2+255) + (2+255) + (2+90) = 609 bytes total
        assertEquals(3 + 257 + 257 + 92, encoded.size)

        val decoded = Tlv8.decode(encoded)
        assertArrayEquals(byteArrayOf(0x02), decoded[Tlv8.TAG_STATE])
        assertArrayEquals(large, decoded[Tlv8.TAG_ENCRYPTED_DATA])
    }

    @Test(expected = IllegalArgumentException::class)
    fun decode_rejectsTruncatedPayload() {
        Tlv8.decode(byteArrayOf(0x03, 0x10, 0x01, 0x02))
    }
}
