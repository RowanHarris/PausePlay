package com.example.pauseplay.ecobee

import com.example.pauseplay.ecobee.crypto.HapCrypto
import com.example.pauseplay.ecobee.crypto.HapCryptoException
import com.example.pauseplay.ecobee.crypto.HapSessionCipher
import com.example.pauseplay.ecobee.crypto.Tlv8
import com.example.pauseplay.ecobee.hap.HapHttpCodec
import com.example.pauseplay.ecobee.hap.HapIpClient
import com.example.pauseplay.ecobee.hap.HapProtocolException
import com.example.pauseplay.ecobee.model.BridgeProtocol
import com.example.pauseplay.ecobee.model.HomeKitPairingRecord
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class HapCryptoAndLoopbackTest {

    @Test
    fun x25519SharedSecret_isSymmetric() {
        val alice = HapCrypto.generateX25519KeyPair()
        val bob = HapCrypto.generateX25519KeyPair()
        val s1 = HapCrypto.computeX25519SharedSecret(alice.privateKey, bob.publicKey)
        val s2 = HapCrypto.computeX25519SharedSecret(bob.privateKey, alice.publicKey)
        assertEquals(32, s1.size)
        assertArrayEquals(s1, s2)
    }

    @Test
    fun ed25519SignAndVerify_accepts32And64BytePrivateKeys() {
        val seed = ByteArray(32) { (it + 11).toByte() }
        val pub = Ed25519PrivateKeyParameters(seed, 0).generatePublicKey().encoded
        val message = "hello-homekit".toByteArray(Charsets.UTF_8)

        val sig32 = HapCrypto.ed25519Sign(seed, message)
        val sig64 = HapCrypto.ed25519Sign(seed + pub, message)
        assertArrayEquals(sig32, sig64)
        assertTrue(HapCrypto.ed25519Verify(pub, message, sig32))
        assertFalse(HapCrypto.ed25519Verify(pub, "tampered".toByteArray(Charsets.UTF_8), sig32))
    }

    @Test
    fun sessionCipher_handlesMultiFrameChunkingAndValidatesLengthAad() {
        val keyA = ByteArray(32) { (it + 1).toByte() }
        val keyB = ByteArray(32) { (it + 40).toByte() }
        val sender = HapSessionCipher(writeKey = keyA, readKey = keyB)
        val receiver = HapSessionCipher(writeKey = keyB, readKey = keyA)

        // > 2 full 1024-byte HAP frames
        val payload = ByteArray(2500) { (it * 13 and 0xFF).toByte() }
        val wire = sender.encryptFrames(payload)

        val input = ByteArrayInputStream(wire)
        val f1 = receiver.decryptNextFrame(input)!!
        val f2 = receiver.decryptNextFrame(input)!!
        val f3 = receiver.decryptNextFrame(input)!!
        assertEquals(1024, f1.size)
        assertEquals(1024, f2.size)
        assertEquals(452, f3.size)
        assertArrayEquals(payload, f1 + f2 + f3)

        // Tamper with ciphertext byte -> Poly1305 tag verification must fail
        val tampered = wire.copyOf()
        tampered[10] = (tampered[10].toInt() xor 0xFF).toByte()
        val receiver2 = HapSessionCipher(writeKey = keyB, readKey = keyA)
        var failed = false
        try {
            receiver2.decryptNextFrame(ByteArrayInputStream(tampered))
        } catch (_: HapCryptoException) {
            failed = true
        }
        assertTrue("Expected ChaCha20-Poly1305 failure on tampered frame", failed)
    }

    @Test
    fun loopbackPairVerifyAndFanCommands_succeedEndToEnd() {
        val random = SecureRandom()
        val accessorySeed = ByteArray(32).also { random.nextBytes(it) }
        val accessoryLtpk = Ed25519PrivateKeyParameters(accessorySeed, 0).generatePublicKey().encoded
        val iosSeed = ByteArray(32).also { random.nextBytes(it) }
        val iosLtpk = Ed25519PrivateKeyParameters(iosSeed, 0).generatePublicKey().encoded

        val accessoryId = "AA:BB:CC:DD:EE:FF"
        val iosPairingId = "11111111-2222-3333-4444-555555555555"

        // Test 1: fan_on (1 PUT write)
        val receivedOnPayloads = runLoopbackSession(
            accessorySeed = accessorySeed,
            accessoryLtpk = accessoryLtpk,
            accessoryId = accessoryId,
            iosSeed = iosSeed,
            iosLtpk = iosLtpk,
            iosPairingId = iosPairingId,
            action = BridgeProtocol.ACTION_FAN_ON,
            clearHoldOnOff = true,
            expectedWrites = 1,
            characteristicResponseStatus = 204,
            characteristicResponseBody = "",
        )
        assertEquals(
            listOf("""{"characteristics":[{"aid":1,"iid":75,"value":0}]}"""),
            receivedOnPayloads,
        )

        // Test 2: fan_off with clearHoldOnOff = true (2 PUT writes: iid=75 -> 1, then iid=48 -> true)
        val receivedOffPayloads = runLoopbackSession(
            accessorySeed = accessorySeed,
            accessoryLtpk = accessoryLtpk,
            accessoryId = accessoryId,
            iosSeed = iosSeed,
            iosLtpk = iosLtpk,
            iosPairingId = iosPairingId,
            action = BridgeProtocol.ACTION_FAN_OFF,
            clearHoldOnOff = true,
            expectedWrites = 2,
            characteristicResponseStatus = 204,
            characteristicResponseBody = "",
        )
        assertEquals(
            listOf(
                """{"characteristics":[{"aid":1,"iid":75,"value":1}]}""",
                """{"characteristics":[{"aid":1,"iid":48,"value":true}]}""",
            ),
            receivedOffPayloads,
        )

        // Test 3: 207 Multi-Status error surfaces HapProtocolException
        var threw207Error = false
        try {
            runLoopbackSession(
                accessorySeed = accessorySeed,
                accessoryLtpk = accessoryLtpk,
                accessoryId = accessoryId,
                iosSeed = iosSeed,
                iosLtpk = iosLtpk,
                iosPairingId = iosPairingId,
                action = BridgeProtocol.ACTION_FAN_ON,
                clearHoldOnOff = false,
                expectedWrites = 1,
                characteristicResponseStatus = 207,
                characteristicResponseBody = """{"characteristics":[{"aid":1,"iid":75,"status":-70402}]}""",
            )
        } catch (e: HapProtocolException) {
            threw207Error = e.message?.contains("-70402") == true
        }
        assertTrue("Expected HapProtocolException containing -70402", threw207Error)
    }

    private fun runLoopbackSession(
        accessorySeed: ByteArray,
        accessoryLtpk: ByteArray,
        accessoryId: String,
        iosSeed: ByteArray,
        iosLtpk: ByteArray,
        iosPairingId: String,
        action: String,
        clearHoldOnOff: Boolean,
        expectedWrites: Int,
        characteristicResponseStatus: Int,
        characteristicResponseBody: String,
    ): List<String> {
        val capturedBodies = CopyOnWriteArrayList<String>()
        val serverSocket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val port = serverSocket.localPort
        val executor = Executors.newSingleThreadExecutor()

        val serverFuture = executor.submit {
            serverSocket.use { ss ->
                ss.soTimeout = 5_000
                ss.accept().use { client ->
                    client.soTimeout = 5_000
                    val inp = client.getInputStream()
                    val out = client.getOutputStream()

                    // Read M1 HTTP request
                    val m1Req = readHttpRequest(inp)
                    val m1Tlv = Tlv8.decode(m1Req.second)
                    assertEquals(1, m1Tlv[Tlv8.TAG_STATE]!![0].toInt() and 0xFF)
                    val clientPub = m1Tlv[Tlv8.TAG_PUBLIC_KEY]!!

                    // Build M2
                    val accEph = HapCrypto.generateX25519KeyPair()
                    val sharedSecret = HapCrypto.computeX25519SharedSecret(accEph.privateKey, clientPub)
                    val verifyKey = HapCrypto.hkdfSha512(
                        sharedSecret,
                        HapCrypto.PAIR_VERIFY_SALT,
                        HapCrypto.PAIR_VERIFY_INFO,
                    )
                    val accIdBytes = accessoryId.toByteArray(Charsets.UTF_8)
                    val accSig = HapCrypto.ed25519Sign(accessorySeed, accEph.publicKey + accIdBytes + clientPub)
                    val m2Inner = Tlv8.encode(
                        Tlv8.TAG_IDENTIFIER to accIdBytes,
                        Tlv8.TAG_SIGNATURE to accSig,
                    )
                    val m2Enc = HapCrypto.chacha20Poly1305Encrypt(verifyKey, HapCrypto.NONCE_PV_MSG02, m2Inner)
                    val m2Body = Tlv8.encode(
                        Tlv8.TAG_STATE to byteArrayOf(0x02),
                        Tlv8.TAG_PUBLIC_KEY to accEph.publicKey,
                        Tlv8.TAG_ENCRYPTED_DATA to m2Enc,
                    )
                    out.write(buildHttp200("application/pairing+tlv8", m2Body))
                    out.flush()

                    // Read M3 and verify client's Ed25519 signature
                    val m3Req = readHttpRequest(inp)
                    val m3Tlv = Tlv8.decode(m3Req.second)
                    assertEquals(3, m3Tlv[Tlv8.TAG_STATE]!![0].toInt() and 0xFF)
                    val m3Inner = HapCrypto.chacha20Poly1305Decrypt(
                        verifyKey,
                        HapCrypto.NONCE_PV_MSG03,
                        m3Tlv[Tlv8.TAG_ENCRYPTED_DATA]!!,
                    )
                    val m3InnerTlv = Tlv8.decode(m3Inner)
                    val gotIosId = m3InnerTlv[Tlv8.TAG_IDENTIFIER]!!
                    val gotIosSig = m3InnerTlv[Tlv8.TAG_SIGNATURE]!!
                    assertEquals(iosPairingId, gotIosId.toString(Charsets.UTF_8))
                    assertTrue(
                        HapCrypto.ed25519Verify(iosLtpk, clientPub + gotIosId + accEph.publicKey, gotIosSig),
                    )

                    // Send M4
                    val m4Body = Tlv8.encode(Tlv8.TAG_STATE to byteArrayOf(0x04))
                    out.write(buildHttp200("application/pairing+tlv8", m4Body))
                    out.flush()

                    // Accessory side swaps read/write keys!
                    val accReadKey = HapCrypto.hkdfSha512(
                        sharedSecret,
                        HapCrypto.CONTROL_SALT,
                        HapCrypto.CONTROL_WRITE_INFO,
                    )
                    val accWriteKey = HapCrypto.hkdfSha512(
                        sharedSecret,
                        HapCrypto.CONTROL_SALT,
                        HapCrypto.CONTROL_READ_INFO,
                    )
                    val accCipher = HapSessionCipher(writeKey = accWriteKey, readKey = accReadKey)

                    repeat(expectedWrites) {
                        val reqPlain = accCipher.decryptNextFrame(inp)!!
                        val reqText = reqPlain.toString(Charsets.UTF_8)
                        val body = reqText.substringAfter("\r\n\r\n")
                        capturedBodies.add(body)

                        val respBytes = if (characteristicResponseStatus == 204) {
                            "HTTP/1.1 204 No Content\r\n\r\n".toByteArray(Charsets.ISO_8859_1)
                        } else {
                            val b = characteristicResponseBody.toByteArray(Charsets.UTF_8)
                            ("HTTP/1.1 $characteristicResponseStatus Multi-Status\r\n" +
                                "Content-Type: application/hap+json\r\n" +
                                "Content-Length: ${b.size}\r\n\r\n").toByteArray(Charsets.ISO_8859_1) + b
                        }
                        out.write(accCipher.encryptFrames(respBytes))
                        out.flush()
                    }
                }
            }
        }

        try {
            val pairing = HomeKitPairingRecord(
                alias = "ecobee",
                accessoryPairingId = accessoryId,
                accessoryLtpkHex = HapCrypto.bytesToHex(accessoryLtpk),
                iosPairingId = iosPairingId,
                iosDeviceLtskHex = HapCrypto.bytesToHex(iosSeed),
                iosDeviceLtpkHex = HapCrypto.bytesToHex(iosLtpk),
                accessoryIp = "127.0.0.1",
                accessoryPort = port,
            )
            Socket("127.0.0.1", port).use { sock ->
                sock.soTimeout = 5_000
                HapIpClient.executeOnConnectedSocket(
                    socket = sock,
                    hostHeader = "127.0.0.1:$port",
                    pairing = pairing,
                    action = action,
                    clearHoldOnOff = clearHoldOnOff,
                )
            }
            serverFuture.get(5, TimeUnit.SECONDS)
            return capturedBodies.toList()
        } finally {
            executor.shutdownNow()
        }
    }

    private fun readHttpRequest(input: java.io.InputStream): Pair<String, ByteArray> {
        val headerBuf = java.io.ByteArrayOutputStream()
        var matched = 0
        val marker = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
        while (matched < 4) {
            val b = input.read()
            if (b == -1) throw java.io.EOFException("EOF reading mock request header")
            headerBuf.write(b)
            matched = if (b.toByte() == marker[matched]) matched + 1 else if (b.toByte() == marker[0]) 1 else 0
        }
        val headerStr = headerBuf.toByteArray().toString(Charsets.ISO_8859_1)
        val lines = headerStr.trim().split("\r\n")
        val contentLength = lines.drop(1)
            .firstOrNull { it.lowercase().startsWith("content-length:") }
            ?.substringAfter(":")
            ?.trim()
            ?.toInt() ?: 0
        val body = ByteArray(contentLength)
        var read = 0
        while (read < contentLength) {
            val n = input.read(body, read, contentLength - read)
            if (n == -1) throw java.io.EOFException("EOF reading mock request body")
            read += n
        }
        return lines.first() to body
    }

    private fun buildHttp200(contentType: String, body: ByteArray): ByteArray =
        ("HTTP/1.1 200 OK\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${body.size}\r\n\r\n").toByteArray(Charsets.ISO_8859_1) + body
}
