package com.example.pauseplay.ecobee.hap

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream

data class HapHttpResponse(
    val statusCode: Int,
    val statusMessage: String,
    val headers: Map<String, String>,
    val body: ByteArray,
)

/**
 * Minimal HTTP/1.1 request builder and response parser for HAP-IP sockets
 * (works on both plaintext /pair-verify sockets and decrypted HAP session streams).
 */
object HapHttpCodec {
    private val HEADER_END = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())

    fun buildRequest(
        method: String,
        path: String,
        hostHeader: String,
        contentType: String? = null,
        body: ByteArray = ByteArray(0),
    ): ByteArray {
        val sb = StringBuilder()
        sb.append(method).append(' ').append(path).append(" HTTP/1.1\r\n")
        sb.append("Host: ").append(hostHeader).append("\r\n")
        if (contentType != null) {
            sb.append("Content-Type: ").append(contentType).append("\r\n")
        }
        sb.append("Content-Length: ").append(body.size).append("\r\n")
        sb.append("Connection: keep-alive\r\n")
        sb.append("\r\n")
        val headerBytes = sb.toString().toByteArray(Charsets.ISO_8859_1)
        return if (body.isEmpty()) headerBytes else headerBytes + body
    }

    fun readPlainResponse(input: InputStream): HapHttpResponse {
        val temp = ByteArray(4096)
        return readResponse {
            val n = input.read(temp)
            if (n == -1) null else temp.copyOf(n)
        }
    }

    /**
     * Reads a single HTTP/1.1 response from an arbitrary chunk producer (raw stream or
     * decrypted HAP-IP frames). Supports 204 No Content, Content-Length, and chunked bodies.
     */
    fun readResponse(readNextChunk: () -> ByteArray?): HapHttpResponse {
        val buffer = ByteArrayOutputStream()
        var headerEndIndex = -1

        while (headerEndIndex == -1) {
            val chunk = readNextChunk()
                ?: throw EOFException("Connection closed before HTTP response headers completed")
            buffer.write(chunk)
            headerEndIndex = indexOfSubArray(buffer.toByteArray(), HEADER_END)
        }

        val initialBytes = buffer.toByteArray()
        val headerText = String(initialBytes, 0, headerEndIndex, Charsets.ISO_8859_1)
        val lines = headerText.split("\r\n")
        if (lines.isEmpty()) {
            throw IOException("Empty HTTP response status line")
        }

        val statusParts = lines[0].split(" ", limit = 3)
        if (statusParts.size < 2) {
            throw IOException("Malformed HTTP status line: ${lines[0]}")
        }
        val statusCode = statusParts[1].toIntOrNull()
            ?: throw IOException("Invalid HTTP status code: ${lines[0]}")
        val statusMessage = statusParts.getOrElse(2) { "" }

        val headers = LinkedHashMap<String, String>()
        for (i in 1 until lines.size) {
            val line = lines[i]
            val colon = line.indexOf(':')
            if (colon > 0) {
                val key = line.substring(0, colon).trim().lowercase()
                val value = line.substring(colon + 1).trim()
                headers[key] = value
            }
        }

        val bodyStart = headerEndIndex + HEADER_END.size
        val bodyBuffer = ByteArrayOutputStream()
        if (bodyStart < initialBytes.size) {
            bodyBuffer.write(initialBytes, bodyStart, initialBytes.size - bodyStart)
        }

        if (statusCode == 204 || statusCode == 304) {
            return HapHttpResponse(statusCode, statusMessage, headers, ByteArray(0))
        }

        val transferEncoding = headers["transfer-encoding"]?.lowercase()
        val contentLength = headers["content-length"]?.toIntOrNull()

        val bodyBytes = when {
            transferEncoding?.contains("chunked") == true -> {
                readChunkedBody(bodyBuffer, readNextChunk)
            }
            contentLength != null -> {
                while (bodyBuffer.size() < contentLength) {
                    val chunk = readNextChunk()
                        ?: throw EOFException(
                            "Connection closed mid-body (got ${bodyBuffer.size()} of $contentLength bytes)",
                        )
                    bodyBuffer.write(chunk)
                }
                bodyBuffer.toByteArray().copyOf(contentLength)
            }
            else -> {
                bodyBuffer.toByteArray()
            }
        }

        return HapHttpResponse(
            statusCode = statusCode,
            statusMessage = statusMessage,
            headers = headers,
            body = bodyBytes,
        )
    }

    private fun readChunkedBody(
        rawBuffer: ByteArrayOutputStream,
        readNextChunk: () -> ByteArray?,
    ): ByteArray {
        var raw = rawBuffer.toByteArray()
        var pos = 0
        val decoded = ByteArrayOutputStream()

        fun ensureBytes(needed: Int) {
            while (raw.size - pos < needed) {
                val next = readNextChunk()
                    ?: throw EOFException("Unexpected EOF inside chunked HTTP body")
                raw = raw + next
            }
        }

        fun readLine(): String {
            while (true) {
                for (i in pos until raw.size - 1) {
                    if (raw[i] == '\r'.code.toByte() && raw[i + 1] == '\n'.code.toByte()) {
                        val line = String(raw, pos, i - pos, Charsets.ISO_8859_1)
                        pos = i + 2
                        return line
                    }
                }
                val next = readNextChunk()
                    ?: throw EOFException("Unexpected EOF reading chunked size line")
                raw = raw + next
            }
        }

        while (true) {
            val sizeLine = readLine().substringBefore(';').trim()
            val chunkSize = sizeLine.toIntOrNull(16)
                ?: throw IOException("Invalid HTTP chunk size: '$sizeLine'")
            if (chunkSize == 0) {
                // Consume optional trailing headers until blank line.
                while (readLine().isNotEmpty()) {
                    // skip trailers
                }
                break
            }
            ensureBytes(chunkSize + 2)
            decoded.write(raw, pos, chunkSize)
            pos += chunkSize + 2 // skip trailing CRLF
        }
        return decoded.toByteArray()
    }

    private fun indexOfSubArray(haystack: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..(haystack.size - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }
}
