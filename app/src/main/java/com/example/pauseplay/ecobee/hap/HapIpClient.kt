package com.example.pauseplay.ecobee.hap

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import com.example.pauseplay.ecobee.crypto.HapCrypto
import com.example.pauseplay.ecobee.crypto.HapCryptoException
import com.example.pauseplay.ecobee.crypto.HapSessionCipher
import com.example.pauseplay.ecobee.crypto.Tlv8
import com.example.pauseplay.ecobee.data.EcobeeBridgeRepository
import com.example.pauseplay.ecobee.model.BridgeProtocol
import com.example.pauseplay.ecobee.model.HomeKitPairingRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

class HapProtocolException(message: String, cause: Throwable? = null) : IOException(message, cause)

data class HapActionResult(
    val ok: Boolean,
    val detail: String,
    val endpointUsed: String,
    val latencyMs: Long,
)

/**
 * Local HomeKit Accessory Protocol over IP (HAP-IP) client for an already-paired ecobee thermostat.
 * Opens a fresh TCP socket + Pair-Verify (M1-M4) per command so idle thermostat socket drops
 * never cause stale-connection failures.
 */
object HapIpClient {
    private const val TAG = "HapIpClient"

    // HomeKit ecobee thermostat characteristic IDs
    const val ECOBEE_AID = 1
    const val IID_TARGET_FAN_STATE = 75 // 0 = Manual / ON, 1 = Auto / OFF
    const val IID_CURRENT_FAN_STATE = 76 // 0 = Off, 2 = Blowing
    const val IID_ECOBEE_CLEAR_HOLD = 48 // bool: true

    private const val CONNECT_TIMEOUT_MS = 2_000
    private const val READ_TIMEOUT_MS = 4_000
    private const val CONTENT_TYPE_TLV8 = "application/pairing+tlv8"
    private const val CONTENT_TYPE_HAP_JSON = "application/hap+json"

    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun executeFanAction(
        context: Context,
        action: String,
        clearHoldOnOff: Boolean,
        preferredWifiNetwork: Network? = null,
    ): HapActionResult = mutex.withLock {
        val startMs = System.currentTimeMillis()
        val pairing = EcobeeBridgeRepository.currentSecrets().pairing
            ?: return@withLock HapActionResult(
                ok = false,
                detail = "Missing HomeKit pairing credentials",
                endpointUsed = "unconfigured",
                latencyMs = System.currentTimeMillis() - startMs,
            )

        if (action != BridgeProtocol.ACTION_FAN_ON && action != BridgeProtocol.ACTION_FAN_OFF) {
            return@withLock HapActionResult(
                ok = false,
                detail = "Unsupported action: $action",
                endpointUsed = pairing.endpointSummary,
                latencyMs = System.currentTimeMillis() - startMs,
            )
        }

        val wifiNetwork = preferredWifiNetwork ?: findActiveWifiNetwork(context)
        val cachedEndpoint = pairing.endpointSummary

        // 1. Try cached IP:Port first
        val firstAttempt = withContext(Dispatchers.IO) {
            runCatching {
                executeOverTcp(
                    ip = pairing.accessoryIp,
                    port = pairing.accessoryPort,
                    pairing = pairing,
                    action = action,
                    clearHoldOnOff = clearHoldOnOff,
                    wifiNetwork = wifiNetwork,
                )
            }
        }

        if (firstAttempt.isSuccess) {
            return@withLock HapActionResult(
                ok = true,
                detail = "homekit:$action",
                endpointUsed = cachedEndpoint,
                latencyMs = System.currentTimeMillis() - startMs,
            )
        }

        val firstError = firstAttempt.exceptionOrNull()
        Log.w(TAG, "Cached endpoint $cachedEndpoint failed (${firstError?.message}); attempting mDNS discovery")

        // 2. If network/connect failed, try resolving _hap._tcp. via NsdManager
        val discovered = HapDiscovery.discoverByPairingId(
            context = context,
            targetPairingId = pairing.accessoryPairingId,
            timeoutMs = 3_000L,
        )

        if (discovered != null &&
            (discovered.ip != pairing.accessoryIp || discovered.port != pairing.accessoryPort)
        ) {
            EcobeeBridgeRepository.updateCachedEndpoint(discovered.ip, discovered.port)
            val updatedPairing = pairing.copy(
                accessoryIp = discovered.ip,
                accessoryPort = discovered.port,
            )
            val secondAttempt = withContext(Dispatchers.IO) {
                runCatching {
                    executeOverTcp(
                        ip = discovered.ip,
                        port = discovered.port,
                        pairing = updatedPairing,
                        action = action,
                        clearHoldOnOff = clearHoldOnOff,
                        wifiNetwork = wifiNetwork,
                    )
                }
            }
            if (secondAttempt.isSuccess) {
                return@withLock HapActionResult(
                    ok = true,
                    detail = "homekit:$action",
                    endpointUsed = "${discovered.ip}:${discovered.port}",
                    latencyMs = System.currentTimeMillis() - startMs,
                )
            }
            val secondError = secondAttempt.exceptionOrNull()
            return@withLock HapActionResult(
                ok = false,
                detail = "homekit:$action failed (${discovered.ip}:${discovered.port}): ${secondError?.message ?: "unknown error"}",
                endpointUsed = "${discovered.ip}:${discovered.port}",
                latencyMs = System.currentTimeMillis() - startMs,
            )
        }

        return@withLock HapActionResult(
            ok = false,
            detail = "homekit:$action failed ($cachedEndpoint): ${firstError?.message ?: "unreachable"}",
            endpointUsed = cachedEndpoint,
            latencyMs = System.currentTimeMillis() - startMs,
        )
    }

    private fun executeOverTcp(
        ip: String,
        port: Int,
        pairing: HomeKitPairingRecord,
        action: String,
        clearHoldOnOff: Boolean,
        wifiNetwork: Network?,
    ) {
        val socket = createBoundSocket(wifiNetwork)
        socket.use { sock ->
            sock.tcpNoDelay = true
            sock.soTimeout = READ_TIMEOUT_MS
            sock.connect(InetSocketAddress(ip, port), CONNECT_TIMEOUT_MS)

            val hostHeader = "$ip:$port"
            executeOnConnectedSocket(
                socket = sock,
                hostHeader = hostHeader,
                pairing = pairing,
                action = action,
                clearHoldOnOff = clearHoldOnOff,
            )
        }
    }

    /**
     * Executes Pair-Verify (M1-M4) and encrypted PUT /characteristics writes over an already
     * connected TCP [socket]. Exposed internally for end-to-end loopback JVM unit testing.
     */
    internal fun executeOnConnectedSocket(
        socket: Socket,
        hostHeader: String,
        pairing: HomeKitPairingRecord,
        action: String,
        clearHoldOnOff: Boolean,
    ) {
        val cipher = performPairVerify(socket, hostHeader, pairing)

        when (action) {
            BridgeProtocol.ACTION_FAN_ON -> {
                val payload = """{"characteristics":[{"aid":$ECOBEE_AID,"iid":$IID_TARGET_FAN_STATE,"value":0}]}"""
                sendEncryptedCharacteristicsPut(socket, cipher, hostHeader, payload)
            }
            BridgeProtocol.ACTION_FAN_OFF -> {
                val fanAutoPayload = """{"characteristics":[{"aid":$ECOBEE_AID,"iid":$IID_TARGET_FAN_STATE,"value":1}]}"""
                sendEncryptedCharacteristicsPut(socket, cipher, hostHeader, fanAutoPayload)

                if (clearHoldOnOff) {
                    val clearHoldPayload = """{"characteristics":[{"aid":$ECOBEE_AID,"iid":$IID_ECOBEE_CLEAR_HOLD,"value":true}]}"""
                    sendEncryptedCharacteristicsPut(socket, cipher, hostHeader, clearHoldPayload)
                }
            }
            else -> throw HapProtocolException("Unsupported HAP fan action: $action")
        }
    }

    /**
     * HAP-IP Pair-Verify 4-step handshake (HAP Spec Ch. 4.8).
     */
    internal fun performPairVerify(
        socket: Socket,
        hostHeader: String,
        pairing: HomeKitPairingRecord,
    ): HapSessionCipher {
        val input = socket.getInputStream()
        val output = socket.getOutputStream()

        // M1: Client -> Accessory
        val ephemeral = HapCrypto.generateX25519KeyPair()
        val m1Body = Tlv8.encode(
            Tlv8.TAG_STATE to byteArrayOf(0x01),
            Tlv8.TAG_PUBLIC_KEY to ephemeral.publicKey,
        )
        val m1Req = HapHttpCodec.buildRequest(
            method = "POST",
            path = "/pair-verify",
            hostHeader = hostHeader,
            contentType = CONTENT_TYPE_TLV8,
            body = m1Body,
        )
        output.write(m1Req)
        output.flush()

        // M2: Accessory -> Client
        val m2Resp = HapHttpCodec.readPlainResponse(input)
        if (m2Resp.statusCode != 200) {
            throw HapProtocolException("Pair-Verify M2 HTTP ${m2Resp.statusCode}")
        }
        val m2Tlv = Tlv8.decode(m2Resp.body)
        m2Tlv[Tlv8.TAG_ERROR]?.firstOrNull()?.let { errByte ->
            throw HapProtocolException("Pair-Verify M2 error: ${Tlv8.errorDescription(errByte.toInt() and 0xFF)}")
        }
        val m2State = m2Tlv[Tlv8.TAG_STATE]?.firstOrNull()?.toInt()?.and(0xFF)
        if (m2State != 2) {
            throw HapProtocolException("Pair-Verify M2 unexpected state: $m2State")
        }
        val accessoryPub = m2Tlv[Tlv8.TAG_PUBLIC_KEY]
            ?: throw HapProtocolException("Pair-Verify M2 missing accessory public key")
        val m2Encrypted = m2Tlv[Tlv8.TAG_ENCRYPTED_DATA]
            ?: throw HapProtocolException("Pair-Verify M2 missing encrypted data")

        val sharedSecret = HapCrypto.computeX25519SharedSecret(ephemeral.privateKey, accessoryPub)
        val verifyKey = HapCrypto.hkdfSha512(
            ikm = sharedSecret,
            salt = HapCrypto.PAIR_VERIFY_SALT,
            info = HapCrypto.PAIR_VERIFY_INFO,
        )
        val m2InnerBytes = HapCrypto.chacha20Poly1305Decrypt(
            key = verifyKey,
            nonce = HapCrypto.NONCE_PV_MSG02,
            ciphertextWithTag = m2Encrypted,
        )
        val m2Inner = Tlv8.decode(m2InnerBytes)
        val accessoryIdBytes = m2Inner[Tlv8.TAG_IDENTIFIER]
            ?: throw HapProtocolException("Pair-Verify M2 missing accessory identifier")
        val accessorySig = m2Inner[Tlv8.TAG_SIGNATURE]
            ?: throw HapProtocolException("Pair-Verify M2 missing accessory signature")

        val accessoryIdStr = accessoryIdBytes.toString(Charsets.UTF_8)
        if (!accessoryIdStr.equals(pairing.accessoryPairingId, ignoreCase = true)) {
            throw HapCryptoException(
                "AccessoryPairingID mismatch: expected ${pairing.accessoryPairingId}, got $accessoryIdStr",
            )
        }

        val accessoryInfo = accessoryPub + accessoryIdBytes + ephemeral.publicKey
        val accessoryLtpk = HapCrypto.hexToBytes(pairing.accessoryLtpkHex)
        if (!HapCrypto.ed25519Verify(accessoryLtpk, accessoryInfo, accessorySig)) {
            throw HapCryptoException("Accessory Ed25519 signature verification failed in Pair-Verify M2")
        }

        // M3: Client -> Accessory
        val iosPairingIdBytes = pairing.iosPairingId.toByteArray(Charsets.UTF_8)
        val deviceInfo = ephemeral.publicKey + iosPairingIdBytes + accessoryPub
        val iosLtsk = HapCrypto.hexToBytes(pairing.iosDeviceLtskHex)
        val deviceSig = HapCrypto.ed25519Sign(iosLtsk, deviceInfo)

        val m3Inner = Tlv8.encode(
            Tlv8.TAG_IDENTIFIER to iosPairingIdBytes,
            Tlv8.TAG_SIGNATURE to deviceSig,
        )
        val m3Encrypted = HapCrypto.chacha20Poly1305Encrypt(
            key = verifyKey,
            nonce = HapCrypto.NONCE_PV_MSG03,
            plaintext = m3Inner,
        )
        val m3Body = Tlv8.encode(
            Tlv8.TAG_STATE to byteArrayOf(0x03),
            Tlv8.TAG_ENCRYPTED_DATA to m3Encrypted,
        )
        val m3Req = HapHttpCodec.buildRequest(
            method = "POST",
            path = "/pair-verify",
            hostHeader = hostHeader,
            contentType = CONTENT_TYPE_TLV8,
            body = m3Body,
        )
        output.write(m3Req)
        output.flush()

        // M4: Accessory -> Client
        val m4Resp = HapHttpCodec.readPlainResponse(input)
        if (m4Resp.statusCode != 200) {
            throw HapProtocolException("Pair-Verify M4 HTTP ${m4Resp.statusCode}")
        }
        val m4Tlv = Tlv8.decode(m4Resp.body)
        m4Tlv[Tlv8.TAG_ERROR]?.firstOrNull()?.let { errByte ->
            throw HapProtocolException("Pair-Verify M4 error: ${Tlv8.errorDescription(errByte.toInt() and 0xFF)}")
        }
        val m4State = m4Tlv[Tlv8.TAG_STATE]?.firstOrNull()?.toInt()?.and(0xFF)
        if (m4State != 4) {
            throw HapProtocolException("Pair-Verify M4 unexpected state: $m4State")
        }

        // Derive per-direction HAP-IP control encryption keys
        val writeKey = HapCrypto.hkdfSha512(
            ikm = sharedSecret,
            salt = HapCrypto.CONTROL_SALT,
            info = HapCrypto.CONTROL_WRITE_INFO,
        )
        val readKey = HapCrypto.hkdfSha512(
            ikm = sharedSecret,
            salt = HapCrypto.CONTROL_SALT,
            info = HapCrypto.CONTROL_READ_INFO,
        )
        return HapSessionCipher(writeKey = writeKey, readKey = readKey)
    }

    private fun sendEncryptedCharacteristicsPut(
        socket: Socket,
        cipher: HapSessionCipher,
        hostHeader: String,
        jsonPayload: String,
    ) {
        val httpReq = HapHttpCodec.buildRequest(
            method = "PUT",
            path = "/characteristics",
            hostHeader = hostHeader,
            contentType = CONTENT_TYPE_HAP_JSON,
            body = jsonPayload.toByteArray(Charsets.UTF_8),
        )
        val encryptedFrames = cipher.encryptFrames(httpReq)
        val output = socket.getOutputStream()
        output.write(encryptedFrames)
        output.flush()

        val input = socket.getInputStream()
        val response = HapHttpCodec.readResponse {
            cipher.decryptNextFrame(input)
        }

        when (response.statusCode) {
            204 -> return
            207 -> validateMultiStatusResponse(response.body)
            else -> {
                val bodyPreview = response.body.toString(Charsets.UTF_8).take(160)
                throw HapProtocolException("PUT /characteristics HTTP ${response.statusCode}: $bodyPreview")
            }
        }
    }

    private fun validateMultiStatusResponse(body: ByteArray) {
        val text = body.toString(Charsets.UTF_8)
        val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
            ?: throw HapProtocolException("PUT /characteristics HTTP 207 unparseable body: ${text.take(120)}")
        val chars = root["characteristics"]?.jsonArray ?: return
        for (item in chars) {
            val obj = item.jsonObject
            val status = obj["status"]?.jsonPrimitive?.intOrNull ?: 0
            if (status != 0) {
                val aid = obj["aid"]?.jsonPrimitive?.intOrNull
                val iid = obj["iid"]?.jsonPrimitive?.intOrNull
                throw HapProtocolException("HAP write error on aid=$aid iid=$iid: status=$status")
            }
        }
    }

    private fun createBoundSocket(wifiNetwork: Network?): Socket =
        try {
            wifiNetwork?.socketFactory?.createSocket() ?: Socket()
        } catch (e: Exception) {
            Log.w(TAG, "Falling back to default socket factory: ${e.message}")
            Socket()
        }

    private fun findActiveWifiNetwork(context: Context): Network? {
        val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)
            ?: return null
        val active = cm.activeNetwork ?: return null
        val caps = cm.getNetworkCapabilities(active) ?: return null
        return if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) active else null
    }
}
