package com.example.pauseplay.ecobee.crypto

import java.io.ByteArrayOutputStream

/**
 * HomeKit Accessory Protocol (HAP) TLV8 encoder/decoder (HAP Non-Commercial Spec Ch. 14.1).
 * Handles values longer than 255 bytes via consecutive identical-type fragment concatenation.
 */
object Tlv8 {
    const val TAG_METHOD = 0x00
    const val TAG_IDENTIFIER = 0x01
    const val TAG_SALT = 0x02
    const val TAG_PUBLIC_KEY = 0x03
    const val TAG_PROOF = 0x04
    const val TAG_ENCRYPTED_DATA = 0x05
    const val TAG_STATE = 0x06
    const val TAG_ERROR = 0x07
    const val TAG_RETRY_DELAY = 0x08
    const val TAG_CERTIFICATE = 0x09
    const val TAG_SIGNATURE = 0x0A
    const val TAG_PERMISSIONS = 0x0B
    const val TAG_FRAGMENT_DATA = 0x0C
    const val TAG_FRAGMENT_LAST = 0x0D
    const val TAG_SEPARATOR = 0xFF

    private const val MAX_CHUNK_SIZE = 255

    fun encode(items: List<Pair<Int, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        for ((tag, value) in items) {
            if (value.isEmpty()) {
                out.write(tag and 0xFF)
                out.write(0)
            } else {
                var offset = 0
                while (offset < value.size) {
                    val chunkLen = minOf(MAX_CHUNK_SIZE, value.size - offset)
                    out.write(tag and 0xFF)
                    out.write(chunkLen)
                    out.write(value, offset, chunkLen)
                    offset += chunkLen
                }
            }
        }
        return out.toByteArray()
    }

    fun encode(vararg items: Pair<Int, ByteArray>): ByteArray = encode(items.toList())

    fun decode(data: ByteArray): Map<Int, ByteArray> {
        val result = LinkedHashMap<Int, ByteArrayOutputStream>()
        var offset = 0
        while (offset < data.size) {
            if (offset + 2 > data.size) {
                throw IllegalArgumentException("Truncated TLV8 header at offset $offset")
            }
            val tag = data[offset].toInt() and 0xFF
            val len = data[offset + 1].toInt() and 0xFF
            offset += 2
            if (offset + len > data.size) {
                throw IllegalArgumentException(
                    "Truncated TLV8 value for tag 0x${tag.toString(16)}: expected $len bytes, remaining ${data.size - offset}",
                )
            }
            if (tag != TAG_SEPARATOR) {
                val stream = result.getOrPut(tag) { ByteArrayOutputStream() }
                stream.write(data, offset, len)
            }
            offset += len
        }
        return result.mapValues { (_, stream) -> stream.toByteArray() }
    }

    fun errorDescription(code: Int): String = when (code) {
        0x01 -> "Unknown (0x01)"
        0x02 -> "Authentication failed (0x02)"
        0x03 -> "Backoff required (0x03)"
        0x04 -> "Max peers reached (0x04)"
        0x05 -> "Max tries reached (0x05)"
        0x06 -> "Unavailable (0x06)"
        0x07 -> "Busy (0x07)"
        else -> "Error code 0x${code.toString(16)}"
    }
}
