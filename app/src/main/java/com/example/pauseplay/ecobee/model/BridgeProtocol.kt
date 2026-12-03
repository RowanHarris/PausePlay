package com.example.pauseplay.ecobee.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URLEncoder
import kotlin.math.min

sealed interface IncomingBridgeMessage {
    data object Pong : IncomingBridgeMessage

    data class Welcome(
        val bridgeId: String?,
        val unit: String?,
        val state: String?,
        val serverTime: Long?,
    ) : IncomingBridgeMessage

    data class HelloAck(
        val bridgeId: String?,
        val state: String?,
    ) : IncomingBridgeMessage

    data class Command(
        val id: String,
        val action: String,
        val unit: String?,
        val durationSec: Int?,
        val replayed: Boolean,
        val triggeredAt: String?,
    ) : IncomingBridgeMessage

    data class Unknown(val rawText: String) : IncomingBridgeMessage
}

@Serializable
private data class HelloPayload(
    val type: String = "hello",
    @SerialName("bridge_id") val bridgeId: String,
)

@Serializable
private data class AckPayload(
    val type: String = "ack",
    val id: String,
    val ok: Boolean,
    val detail: String,
)

@Serializable
private data class WelcomeDto(
    @SerialName("bridge_id") val bridgeId: String? = null,
    val unit: String? = null,
    val state: String? = null,
    @SerialName("server_time") val serverTime: Long? = null,
)

@Serializable
private data class HelloAckDto(
    @SerialName("bridge_id") val bridgeId: String? = null,
    val state: String? = null,
)

@Serializable
private data class CommandDto(
    val id: String,
    val action: String,
    val unit: String? = null,
    @SerialName("duration_sec") val durationSec: Int? = null,
    val replayed: Boolean = false,
    @SerialName("triggered_at") val triggeredAt: String? = null,
)

object BridgeProtocol {
    const val PING_TEXT = "ping"
    const val PONG_TEXT = "pong"
    const val ACTION_FAN_ON = "fan_on"
    const val ACTION_FAN_OFF = "fan_off"

    const val INITIAL_BACKOFF_MS = 2_000L
    const val MAX_BACKOFF_MS = 30_000L
    const val PING_INTERVAL_MS = 25_000L
    const val PONG_TIMEOUT_MS = 65_000L

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun buildHelloJson(bridgeId: String): String =
        json.encodeToString(HelloPayload(bridgeId = bridgeId))

    fun buildAckJson(
        commandId: String,
        ok: Boolean,
        detail: String,
    ): String = json.encodeToString(
        AckPayload(
            id = commandId,
            ok = ok,
            detail = detail,
        ),
    )

    fun parseIncoming(text: String): IncomingBridgeMessage {
        val trimmed = text.trim()
        if (trimmed.equals(PONG_TEXT, ignoreCase = true)) {
            return IncomingBridgeMessage.Pong
        }
        return try {
            val obj = json.parseToJsonElement(trimmed).jsonObject
            when (obj["type"]?.jsonPrimitive?.contentOrNull) {
                "welcome" -> {
                    val dto = json.decodeFromString<WelcomeDto>(trimmed)
                    IncomingBridgeMessage.Welcome(
                        bridgeId = dto.bridgeId,
                        unit = dto.unit,
                        state = dto.state,
                        serverTime = dto.serverTime,
                    )
                }
                "hello_ack" -> {
                    val dto = json.decodeFromString<HelloAckDto>(trimmed)
                    IncomingBridgeMessage.HelloAck(
                        bridgeId = dto.bridgeId,
                        state = dto.state,
                    )
                }
                "command" -> {
                    val dto = json.decodeFromString<CommandDto>(trimmed)
                    IncomingBridgeMessage.Command(
                        id = dto.id,
                        action = dto.action,
                        unit = dto.unit,
                        durationSec = dto.durationSec,
                        replayed = dto.replayed,
                        triggeredAt = dto.triggeredAt,
                    )
                }
                else -> IncomingBridgeMessage.Unknown(trimmed)
            }
        } catch (_: Exception) {
            IncomingBridgeMessage.Unknown(trimmed)
        }
    }

    fun buildWebSocketUrl(baseUrl: String, bridgeId: String): String {
        val normalized = normalizeBaseUrl(baseUrl)
        val wsBase = when {
            normalized.startsWith("https://") -> "wss://" + normalized.removePrefix("https://")
            normalized.startsWith("http://") -> "ws://" + normalized.removePrefix("http://")
            normalized.startsWith("wss://") || normalized.startsWith("ws://") -> normalized
            else -> "wss://$normalized"
        }
        val cleanBase = wsBase.substringBefore("/v1/bridge/ws").trimEnd('/')
        val encodedBridgeId = URLEncoder.encode(bridgeId.ifBlank { EcobeeBridgeUiState.DEFAULT_BRIDGE_ID }, "UTF-8")
        return "$cleanBase/v1/bridge/ws?bridge_id=$encodedBridgeId"
    }

    fun buildHealthUrl(baseUrl: String): String {
        val normalized = normalizeBaseUrl(baseUrl)
        val httpBase = when {
            normalized.startsWith("wss://") -> "https://" + normalized.removePrefix("wss://")
            normalized.startsWith("ws://") -> "http://" + normalized.removePrefix("ws://")
            normalized.startsWith("https://") || normalized.startsWith("http://") -> normalized
            else -> "https://$normalized"
        }
        val cleanBase = httpBase.substringBefore("/v1/").trimEnd('/')
        return "$cleanBase/v1/health"
    }

    fun backoffDelayMs(attempt: Int): Long {
        if (attempt <= 0) return INITIAL_BACKOFF_MS
        val shift = min(attempt, 10)
        val delay = INITIAL_BACKOFF_MS shl shift
        return min(delay, MAX_BACKOFF_MS)
    }

    private fun normalizeBaseUrl(url: String): String =
        url.trim().trimEnd('/')
}
