package com.example.pauseplay.ecobee.model

import com.example.pauseplay.ecobee.crypto.HapCrypto
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

@Serializable
data class HomeKitPairingRecord(
    val alias: String = "ecobee",
    val accessoryPairingId: String,
    val accessoryLtpkHex: String,
    val iosPairingId: String,
    val iosDeviceLtskHex: String,
    val iosDeviceLtpkHex: String = "",
    val accessoryIp: String,
    val accessoryPort: Int,
) {
    val endpointSummary: String
        get() = "$accessoryIp:$accessoryPort"
}

data class HomeKitPairingSummary(
    val alias: String,
    val accessoryPairingId: String,
    val accessoryIp: String,
    val accessoryPort: Int,
) {
    val endpointSummary: String
        get() = "$accessoryIp:$accessoryPort"
}

object HomeKitPairingParser {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Parses `.homekit_pairing.json` in either wrapped format (`{"ecobee": { ... }}`)
     * or flat object format (`{"AccessoryPairingID": ...}`).
     */
    fun parse(rawJson: String): HomeKitPairingRecord {
        val root = json.parseToJsonElement(rawJson.trim()).jsonObject
        val (alias, obj) = unwrapPairingObject(root)

        val accessoryPairingId = obj.requireString("AccessoryPairingID")
        val accessoryLtpkHex = obj.requireString("AccessoryLTPK").trim()
        val iosPairingId = obj.requireString("iOSPairingId")
        val iosDeviceLtskHex = obj.requireString("iOSDeviceLTSK").trim()
        val iosDeviceLtpkHex = obj["iOSDeviceLTPK"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

        val accessoryIp = obj["AccessoryIP"]?.jsonPrimitive?.contentOrNull?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: obj["AccessoryIPs"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.contentOrNull?.trim()
            ?: throw IllegalArgumentException("Missing AccessoryIP in pairing JSON")

        val accessoryPort = obj["AccessoryPort"]?.jsonPrimitive?.intOrNull
            ?: throw IllegalArgumentException("Missing or invalid AccessoryPort in pairing JSON")
        require(accessoryPort in 1..65535) { "AccessoryPort out of range: $accessoryPort" }

        val ltpkBytes = HapCrypto.hexToBytes(accessoryLtpkHex)
        require(ltpkBytes.size == 32) {
            "AccessoryLTPK must be 32 bytes (64 hex chars), got ${ltpkBytes.size} bytes"
        }

        val ltskBytes = HapCrypto.hexToBytes(iosDeviceLtskHex)
        require(ltskBytes.size == 32 || ltskBytes.size == 64) {
            "iOSDeviceLTSK must be 32 or 64 bytes (64 or 128 hex chars), got ${ltskBytes.size} bytes"
        }

        return HomeKitPairingRecord(
            alias = alias,
            accessoryPairingId = accessoryPairingId.trim(),
            accessoryLtpkHex = HapCrypto.bytesToHex(ltpkBytes),
            iosPairingId = iosPairingId.trim(),
            iosDeviceLtskHex = HapCrypto.bytesToHex(ltskBytes),
            iosDeviceLtpkHex = iosDeviceLtpkHex,
            accessoryIp = accessoryIp,
            accessoryPort = accessoryPort,
        )
    }

    private fun unwrapPairingObject(root: JsonObject): Pair<String, JsonObject> {
        if ("AccessoryPairingID" in root) {
            return "ecobee" to root
        }
        val nestedEntry = root.entries.firstOrNull { (_, value) ->
            value is JsonObject && "AccessoryPairingID" in value
        } ?: throw IllegalArgumentException(
            "JSON does not contain an AccessoryPairingID entry",
        )
        return nestedEntry.key to nestedEntry.value.jsonObject
    }

    private fun JsonObject.requireString(key: String): String =
        this[key]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw IllegalArgumentException("Missing required field '$key' in pairing JSON")
}

enum class BridgeConnectionStatus {
    STOPPED,
    CONFIG_INCOMPLETE,
    WAITING_FOR_WIFI,
    STANDBY_OUTSIDE_WINDOW,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    AUTH_ERROR,
}

data class LastBridgeCommand(
    val id: String,
    val action: String,
    val source: String,
    val replayed: Boolean,
    val ok: Boolean,
    val detail: String,
    val timestampMs: Long,
    val latencyMs: Long,
)

data class EcobeeBridgeUiState(
    val isBridgeEnabled: Boolean = false,
    val connectionStatus: BridgeConnectionStatus = BridgeConnectionStatus.STOPPED,
    val statusDetail: String = "Bridge disabled",
    val workerUnit: String? = null,
    val workerFanState: String? = null,
    val workerBaseUrl: String = DEFAULT_WORKER_URL,
    val bridgeId: String = DEFAULT_BRIDGE_ID,
    val hasToken: Boolean = false,
    val pairingSummary: HomeKitPairingSummary? = null,
    val windowStartMinute: Int = DEFAULT_WINDOW_START_MINUTE, // 04:00
    val windowEndMinute: Int = DEFAULT_WINDOW_END_MINUTE,     // 06:30
    val isScheduledFanEnabled: Boolean = false,
    val scheduledFanStartMinute: Int = DEFAULT_SCHEDULED_FAN_START_MINUTE, // 05:35
    val scheduledFanEndMinute: Int = DEFAULT_SCHEDULED_FAN_END_MINUTE,     // 06:00
    val autoStartOnBoot: Boolean = true,
    val clearHoldOnFanOff: Boolean = true,
    val isWifiConnected: Boolean = false,
    val isExecutingAction: Boolean = false,
    val lastCommand: LastBridgeCommand? = null,
    val lastHealthCheck: String? = null,
    val configVersion: Long = 0L,
) {
    val isConfigured: Boolean
        get() = workerBaseUrl.isNotBlank() && hasToken && pairingSummary != null

    val hasPairing: Boolean
        get() = pairingSummary != null

    companion object {
        const val DEFAULT_WORKER_URL = ""
        const val DEFAULT_BRIDGE_ID = "android-bridge"
        const val DEFAULT_WINDOW_START_MINUTE = 4 * 60            // 04:00
        const val DEFAULT_WINDOW_END_MINUTE = 6 * 60 + 30         // 06:30
        const val DEFAULT_SCHEDULED_FAN_START_MINUTE = 5 * 60 + 35 // 05:35
        const val DEFAULT_SCHEDULED_FAN_END_MINUTE = 6 * 60        // 06:00
    }
}

object EcobeeScheduleLogic {
    const val MINUTES_PER_DAY = 24 * 60

    fun isWithinWindow(
        currentMinuteOfDay: Int,
        startMinuteOfDay: Int,
        endMinuteOfDay: Int,
    ): Boolean {
        val current = currentMinuteOfDay.floorMod(MINUTES_PER_DAY)
        val start = startMinuteOfDay.floorMod(MINUTES_PER_DAY)
        val end = endMinuteOfDay.floorMod(MINUTES_PER_DAY)
        if (start == end) return true
        return if (start < end) {
            current in start until end
        } else {
            // Crosses midnight, e.g. 23:30 -> 06:30
            current >= start || current < end
        }
    }

    /**
     * Returns the epoch millis of the next window transition (either start or end),
     * always strictly in the future relative to [now].
     */
    fun nextTransitionEpochMillis(
        now: ZonedDateTime,
        startMinuteOfDay: Int,
        endMinuteOfDay: Int,
    ): Long {
        val zone = now.zone
        val startTime = LocalTime.of(
            startMinuteOfDay.floorMod(MINUTES_PER_DAY) / 60,
            startMinuteOfDay.floorMod(MINUTES_PER_DAY) % 60,
        )
        val endTime = LocalTime.of(
            endMinuteOfDay.floorMod(MINUTES_PER_DAY) / 60,
            endMinuteOfDay.floorMod(MINUTES_PER_DAY) % 60,
        )

        val candidates = listOf(
            nextOccurrence(now, startTime, zone),
            nextOccurrence(now, endTime, zone),
        )
        return candidates.minOf { it.toInstant().toEpochMilli() }
    }

    /**
     * Returns the next epoch millis when [targetMinuteOfDay] occurs at least [minLeadSeconds]
     * in the future relative to [now]. Using a safety lead (e.g. 60s) when rescheduling after
     * an alarm fires prevents accidental same-day double triggers.
     */
    fun nextTriggerEpochMillis(
        now: ZonedDateTime,
        targetMinuteOfDay: Int,
        minLeadSeconds: Long = 1L,
    ): Long {
        val m = targetMinuteOfDay.floorMod(MINUTES_PER_DAY)
        val targetTime = LocalTime.of(m / 60, m % 60)
        val earliest = now.plusSeconds(minLeadSeconds.coerceAtLeast(0L))
        val candidateToday = ZonedDateTime.of(earliest.toLocalDate(), targetTime, now.zone)
        val chosen = if (!candidateToday.isBefore(earliest)) {
            candidateToday
        } else {
            ZonedDateTime.of(earliest.toLocalDate().plusDays(1), targetTime, now.zone)
        }
        return chosen.toInstant().toEpochMilli()
    }

    fun formatMinuteOfDay(minuteOfDay: Int): String {
        val m = minuteOfDay.floorMod(MINUTES_PER_DAY)
        return "%02d:%02d".format(m / 60, m % 60)
    }

    fun formatDisplayTime(minuteOfDay: Int, is24Hour: Boolean): String {
        val m = minuteOfDay.floorMod(MINUTES_PER_DAY)
        val hour24 = m / 60
        val minute = m % 60
        if (is24Hour) {
            return "%02d:%02d".format(hour24, minute)
        }
        val amPm = if (hour24 < 12) "AM" else "PM"
        val hour12 = when {
            hour24 == 0 -> 12
            hour24 > 12 -> hour24 - 12
            else -> hour24
        }
        return "%d:%02d %s".format(hour12, minute, amPm)
    }

    fun parseTimeOrNull(text: String): Int? {
        val parts = text.trim().split(":")
        if (parts.size != 2) return null
        val hour = parts[0].toIntOrNull() ?: return null
        val minute = parts[1].toIntOrNull() ?: return null
        if (hour !in 0..23 || minute !in 0..59) return null
        return hour * 60 + minute
    }

    private fun nextOccurrence(
        now: ZonedDateTime,
        time: LocalTime,
        zone: ZoneId,
    ): ZonedDateTime {
        val today: LocalDate = now.toLocalDate()
        val candidateToday = ZonedDateTime.of(today, time, zone)
        return if (candidateToday.isAfter(now)) {
            candidateToday
        } else {
            ZonedDateTime.of(today.plusDays(1), time, zone)
        }
    }

    private fun Int.floorMod(mod: Int): Int = ((this % mod) + mod) % mod
}
