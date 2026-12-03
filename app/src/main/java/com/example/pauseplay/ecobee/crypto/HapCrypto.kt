package com.example.pauseplay.ecobee.crypto

import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.digests.SHA512Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.bouncycastle.math.ec.rfc7748.X25519
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.security.SecureRandom

class HapCryptoException(message: String, cause: Throwable? = null) : Exception(message, cause)

data class X25519KeyPair(
    val privateKey: ByteArray,
    val publicKey: ByteArray,
)

/**
 * Low-level cryptographic primitives required by HAP-IP Pair-Verify (Ch. 4.8)
 * and HAP-IP encrypted session transport (Ch. 6.5.2).
 */
object HapCrypto {
    private const val AEAD_TAG_BITS = 128
    const val AEAD_TAG_BYTES = 16
    const val KEY_BYTES = 32
    const val NONCE_BYTES = 12
    const val MAX_FRAME_PLAINTEXT_LEN = 1024

    val PAIR_VERIFY_SALT: ByteArray = "Pair-Verify-Encrypt-Salt".toByteArray(Charsets.US_ASCII)
    val PAIR_VERIFY_INFO: ByteArray = "Pair-Verify-Encrypt-Info".toByteArray(Charsets.US_ASCII)
    val CONTROL_SALT: ByteArray = "Control-Salt".toByteArray(Charsets.US_ASCII)
    val CONTROL_WRITE_INFO: ByteArray = "Control-Write-Encryption-Key".toByteArray(Charsets.US_ASCII)
    val CONTROL_READ_INFO: ByteArray = "Control-Read-Encryption-Key".toByteArray(Charsets.US_ASCII)

    val NONCE_PV_MSG02: ByteArray = fixedLabelNonce("PV-Msg02")
    val NONCE_PV_MSG03: ByteArray = fixedLabelNonce("PV-Msg03")

    fun generateX25519KeyPair(random: SecureRandom = SecureRandom()): X25519KeyPair {
        val priv = ByteArray(X25519.SCALAR_SIZE)
        X25519.generatePrivateKey(random, priv)
        val pub = ByteArray(X25519.POINT_SIZE)
        X25519.generatePublicKey(priv, 0, pub, 0)
        return X25519KeyPair(privateKey = priv, publicKey = pub)
    }

    fun computeX25519SharedSecret(
        privateKey: ByteArray,
        peerPublicKey: ByteArray,
    ): ByteArray {
        require(privateKey.size == X25519.SCALAR_SIZE) {
            "X25519 private key must be 32 bytes, got ${privateKey.size}"
        }
        require(peerPublicKey.size == X25519.POINT_SIZE) {
            "X25519 public key must be 32 bytes, got ${peerPublicKey.size}"
        }
        val shared = ByteArray(X25519.POINT_SIZE)
        X25519.scalarMult(privateKey, 0, peerPublicKey, 0, shared, 0)
        if (shared.all { it == 0.toByte() }) {
            throw HapCryptoException("X25519 produced an all-zero shared secret")
        }
        return shared
    }

    /**
     * Signs [message] with an Ed25519 private key.
     * Accepts either a 32-byte seed or a 64-byte expanded (seed || pubkey) representation.
     */
    fun ed25519Sign(privateKeyBytes: ByteArray, message: ByteArray): ByteArray {
        val seed = when (privateKeyBytes.size) {
            32 -> privateKeyBytes
            64 -> privateKeyBytes.copyOfRange(0, 32)
            else -> throw IllegalArgumentException(
                "Ed25519 private key must be 32 or 64 bytes, got ${privateKeyBytes.size}",
            )
        }
        val signer = Ed25519Signer()
        signer.init(true, Ed25519PrivateKeyParameters(seed, 0))
        signer.update(message, 0, message.size)
        return signer.generateSignature()
    }

    fun ed25519Verify(
        publicKey32: ByteArray,
        message: ByteArray,
        signature64: ByteArray,
    ): Boolean {
        if (publicKey32.size != 32 || signature64.size != 64) return false
        val verifier = Ed25519Signer()
        verifier.init(false, Ed25519PublicKeyParameters(publicKey32, 0))
        verifier.update(message, 0, message.size)
        return verifier.verifySignature(signature64)
    }

    fun hkdfSha512(
        ikm: ByteArray,
        salt: ByteArray,
        info: ByteArray,
        length: Int = KEY_BYTES,
    ): ByteArray {
        val generator = HKDFBytesGenerator(SHA512Digest())
        generator.init(HKDFParameters(ikm, salt, info))
        val out = ByteArray(length)
        generator.generateBytes(out, 0, length)
        return out
    }

    fun chacha20Poly1305Encrypt(
        key: ByteArray,
        nonce: ByteArray,
        plaintext: ByteArray,
        aad: ByteArray? = null,
    ): ByteArray {
        require(key.size == KEY_BYTES) { "ChaCha20 key must be 32 bytes" }
        require(nonce.size == NONCE_BYTES) { "ChaCha20 nonce must be 12 bytes" }
        val cipher = ChaCha20Poly1305()
        cipher.init(true, AEADParameters(KeyParameter(key), AEAD_TAG_BITS, nonce, aad))
        val out = ByteArray(cipher.getOutputSize(plaintext.size))
        val len = cipher.processBytes(plaintext, 0, plaintext.size, out, 0)
        val finalLen = cipher.doFinal(out, len)
        return out.copyOf(len + finalLen)
    }

    fun chacha20Poly1305Decrypt(
        key: ByteArray,
        nonce: ByteArray,
        ciphertextWithTag: ByteArray,
        aad: ByteArray? = null,
    ): ByteArray {
        require(key.size == KEY_BYTES) { "ChaCha20 key must be 32 bytes" }
        require(nonce.size == NONCE_BYTES) { "ChaCha20 nonce must be 12 bytes" }
        if (ciphertextWithTag.size < AEAD_TAG_BYTES) {
            throw HapCryptoException("Ciphertext shorter than 16-byte Poly1305 tag")
        }
        val cipher = ChaCha20Poly1305()
        cipher.init(false, AEADParameters(KeyParameter(key), AEAD_TAG_BITS, nonce, aad))
        val out = ByteArray(cipher.getOutputSize(ciphertextWithTag.size))
        return try {
            val len = cipher.processBytes(ciphertextWithTag, 0, ciphertextWithTag.size, out, 0)
            val finalLen = cipher.doFinal(out, len)
            out.copyOf(len + finalLen)
        } catch (e: InvalidCipherTextException) {
            throw HapCryptoException("ChaCha20-Poly1305 authentication failed", e)
        }
    }

    /**
     * 12-byte HAP nonce: 4 zero bytes followed by 8-byte little-endian counter.
     */
    fun counterNonce(counter: Long): ByteArray {
        val nonce = ByteArray(NONCE_BYTES)
        for (i in 0 until 8) {
            nonce[4 + i] = ((counter ushr (i * 8)) and 0xFFL).toByte()
        }
        return nonce
    }

    fun fixedLabelNonce(label8: String): ByteArray {
        val labelBytes = label8.toByteArray(Charsets.US_ASCII)
        require(labelBytes.size == 8) { "HAP label nonce must be 8 ASCII bytes" }
        return byteArrayOf(0, 0, 0, 0) + labelBytes
    }

    fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim().replace(" ", "").replace(":", "")
        require(clean.length % 2 == 0) { "Hex string must have even length" }
        return ByteArray(clean.length / 2) { i ->
            clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    fun bytesToHex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }
}

/**
 * Stateful HAP-IP encrypted session framing cipher (HAP Spec Ch. 6.5.2).
 * Each frame is: [2-byte LE plaintext len] || ChaCha20-Poly1305(key, nonce, plaintext, aad=len_bytes)
 */
class HapSessionCipher(
    private val writeKey: ByteArray,
    private val readKey: ByteArray,
) {
    private var writeCounter: Long = 0L
    private var readCounter: Long = 0L

    fun encryptFrames(plaintext: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var offset = 0
        do {
            val chunkLen = minOf(HapCrypto.MAX_FRAME_PLAINTEXT_LEN, plaintext.size - offset)
            val chunk = plaintext.copyOfRange(offset, offset + chunkLen)
            val lenBytes = byteArrayOf(
                (chunkLen and 0xFF).toByte(),
                ((chunkLen ushr 8) and 0xFF).toByte(),
            )
            val nonce = HapCrypto.counterNonce(writeCounter++)
            val encrypted = HapCrypto.chacha20Poly1305Encrypt(
                key = writeKey,
                nonce = nonce,
                plaintext = chunk,
                aad = lenBytes,
            )
            out.write(lenBytes)
            out.write(encrypted)
            offset += chunkLen
        } while (offset < plaintext.size)
        return out.toByteArray()
    }

    /**
     * Reads and decrypts the next HAP-IP frame from [input].
     * Returns null if EOF is reached cleanly at the frame boundary.
     */
    fun decryptNextFrame(input: InputStream): ByteArray? {
        val firstByte = input.read()
        if (firstByte == -1) return null
        val secondByte = input.read()
        if (secondByte == -1) throw EOFException("Unexpected EOF reading HAP frame length")

        val lenBytes = byteArrayOf(firstByte.toByte(), secondByte.toByte())
        val plainLen = (firstByte and 0xFF) or ((secondByte and 0xFF) shl 8)
        if (plainLen > HapCrypto.MAX_FRAME_PLAINTEXT_LEN) {
            throw HapCryptoException("Invalid HAP frame plaintext length: $plainLen")
        }

        val ciphertextWithTag = readExactly(input, plainLen + HapCrypto.AEAD_TAG_BYTES)
        val nonce = HapCrypto.counterNonce(readCounter++)
        return HapCrypto.chacha20Poly1305Decrypt(
            key = readKey,
            nonce = nonce,
            ciphertextWithTag = ciphertextWithTag,
            aad = lenBytes,
        )
    }

    private fun readExactly(input: InputStream, count: Int): ByteArray {
        val buf = ByteArray(count)
        var read = 0
        while (read < count) {
            val n = input.read(buf, read, count - read)
            if (n == -1) {
                throw EOFException("Unexpected EOF in HAP frame (got $read of $count bytes)")
            }
            read += n
        }
        return buf
    }
}
