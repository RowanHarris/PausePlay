package com.example.pauseplay.ecobee.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.example.pauseplay.ecobee.crypto.EcobeeSecrets
import com.example.pauseplay.ecobee.crypto.SecureCredentialStore
import com.example.pauseplay.ecobee.model.BridgeConnectionStatus
import com.example.pauseplay.ecobee.model.EcobeeBridgeUiState
import com.example.pauseplay.ecobee.model.HomeKitPairingParser
import com.example.pauseplay.ecobee.model.HomeKitPairingRecord
import com.example.pauseplay.ecobee.model.HomeKitPairingSummary
import com.example.pauseplay.ecobee.model.LastBridgeCommand
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Process-wide state & credential repository for the Ecobee HomeKit <-> Cloudflare bridge.
 */
object EcobeeBridgeRepository {
    private const val PREFS_NAME = "PausePlayEcobeePrefs"
    private const val KEY_BRIDGE_ENABLED = "ecobee_bridge_enabled"
    private const val KEY_WORKER_URL = "ecobee_worker_url"
    private const val KEY_BRIDGE_ID = "ecobee_bridge_id"
    private const val KEY_WINDOW_START = "ecobee_window_start_min"
    private const val KEY_WINDOW_END = "ecobee_window_end_min"
    private const val KEY_SCHEDULED_FAN_ENABLED = "ecobee_scheduled_fan_enabled"
    private const val KEY_SCHEDULED_FAN_START = "ecobee_scheduled_fan_start_min"
    private const val KEY_SCHEDULED_FAN_END = "ecobee_scheduled_fan_end_min"
    private const val KEY_AUTO_START_BOOT = "ecobee_auto_start_boot"
    private const val KEY_CLEAR_HOLD_ON_OFF = "ecobee_clear_hold_on_off"

    @Volatile
    private var initialized = false
    private lateinit var prefs: SharedPreferences
    private lateinit var credentialStore: SecureCredentialStore

    @Volatile
    private var secretsCache: EcobeeSecrets = EcobeeSecrets()

    private val _state = MutableStateFlow(EcobeeBridgeUiState())
    val state: StateFlow<EcobeeBridgeUiState> = _state.asStateFlow()

    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        val appContext = context.applicationContext
        prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        credentialStore = SecureCredentialStore(appContext)
        secretsCache = credentialStore.load()

        val enabled = prefs.getBoolean(KEY_BRIDGE_ENABLED, false)
        val workerUrl = prefs.getString(KEY_WORKER_URL, EcobeeBridgeUiState.DEFAULT_WORKER_URL)
            ?.ifBlank { EcobeeBridgeUiState.DEFAULT_WORKER_URL }
            ?: EcobeeBridgeUiState.DEFAULT_WORKER_URL
        val bridgeId = prefs.getString(KEY_BRIDGE_ID, EcobeeBridgeUiState.DEFAULT_BRIDGE_ID)
            ?.ifBlank { EcobeeBridgeUiState.DEFAULT_BRIDGE_ID }
            ?: EcobeeBridgeUiState.DEFAULT_BRIDGE_ID
        val windowStart = prefs.getInt(KEY_WINDOW_START, EcobeeBridgeUiState.DEFAULT_WINDOW_START_MINUTE)
        val windowEnd = prefs.getInt(KEY_WINDOW_END, EcobeeBridgeUiState.DEFAULT_WINDOW_END_MINUTE)
        val scheduledFanEnabled = prefs.getBoolean(KEY_SCHEDULED_FAN_ENABLED, false)
        val scheduledFanStart = prefs.getInt(
            KEY_SCHEDULED_FAN_START,
            EcobeeBridgeUiState.DEFAULT_SCHEDULED_FAN_START_MINUTE,
        )
        val scheduledFanEnd = prefs.getInt(
            KEY_SCHEDULED_FAN_END,
            EcobeeBridgeUiState.DEFAULT_SCHEDULED_FAN_END_MINUTE,
        )
        val autoStartBoot = prefs.getBoolean(KEY_AUTO_START_BOOT, true)
        val clearHoldOnOff = prefs.getBoolean(KEY_CLEAR_HOLD_ON_OFF, true)

        _state.value = EcobeeBridgeUiState(
            isBridgeEnabled = enabled,
            connectionStatus = if (enabled) BridgeConnectionStatus.CONNECTING else BridgeConnectionStatus.STOPPED,
            statusDetail = if (enabled) "Starting bridge…" else "Bridge disabled",
            workerBaseUrl = workerUrl,
            bridgeId = bridgeId,
            hasToken = secretsCache.workerToken.isNotBlank(),
            pairingSummary = secretsCache.pairing?.toSummary(),
            windowStartMinute = windowStart,
            windowEndMinute = windowEnd,
            isScheduledFanEnabled = scheduledFanEnabled,
            scheduledFanStartMinute = scheduledFanStart,
            scheduledFanEndMinute = scheduledFanEnd,
            autoStartOnBoot = autoStartBoot,
            clearHoldOnFanOff = clearHoldOnOff,
        )
        initialized = true
    }

    fun currentSecrets(): EcobeeSecrets = secretsCache

    fun setBridgeEnabled(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_BRIDGE_ENABLED, enabled) }
        _state.update { current ->
            current.copy(
                isBridgeEnabled = enabled,
                connectionStatus = if (enabled) {
                    if (current.isConfigured) BridgeConnectionStatus.CONNECTING else BridgeConnectionStatus.CONFIG_INCOMPLETE
                } else {
                    BridgeConnectionStatus.STOPPED
                },
                statusDetail = when {
                    !enabled -> "Bridge disabled"
                    !current.isConfigured -> "Import pairing JSON & token to connect"
                    else -> "Starting bridge…"
                },
            )
        }
    }

    fun saveWorkerConfig(
        workerBaseUrl: String,
        bridgeId: String,
        newToken: String?,
    ) {
        val cleanUrl = workerBaseUrl.trim().ifBlank { EcobeeBridgeUiState.DEFAULT_WORKER_URL }
        val cleanBridgeId = bridgeId.trim().ifBlank { EcobeeBridgeUiState.DEFAULT_BRIDGE_ID }
        prefs.edit {
            putString(KEY_WORKER_URL, cleanUrl)
            putString(KEY_BRIDGE_ID, cleanBridgeId)
        }

        if (newToken != null && newToken.isNotBlank()) {
            val updatedSecrets = secretsCache.copy(workerToken = newToken.trim())
            credentialStore.save(updatedSecrets)
            secretsCache = updatedSecrets
        }

        _state.update { current ->
            current.copy(
                workerBaseUrl = cleanUrl,
                bridgeId = cleanBridgeId,
                hasToken = secretsCache.workerToken.isNotBlank(),
                configVersion = current.configVersion + 1L,
            )
        }
    }

    fun importPairingJson(rawJson: String): Result<HomeKitPairingSummary> = runCatching {
        val parsed = HomeKitPairingParser.parse(rawJson)
        val updatedSecrets = secretsCache.copy(pairing = parsed)
        credentialStore.save(updatedSecrets)
        secretsCache = updatedSecrets
        val summary = parsed.toSummary()
        _state.update { it.copy(pairingSummary = summary, configVersion = it.configVersion + 1L) }
        summary
    }

    fun updateCachedEndpoint(ip: String, port: Int) {
        val existing = secretsCache.pairing ?: return
        if (existing.accessoryIp == ip && existing.accessoryPort == port) return
        val updatedPairing = existing.copy(accessoryIp = ip, accessoryPort = port)
        val updatedSecrets = secretsCache.copy(pairing = updatedPairing)
        credentialStore.save(updatedSecrets)
        secretsCache = updatedSecrets
        _state.update { it.copy(pairingSummary = updatedPairing.toSummary()) }
    }

    fun clearCredentials() {
        credentialStore.clear()
        secretsCache = EcobeeSecrets()
        _state.update {
            it.copy(
                hasToken = false,
                pairingSummary = null,
                lastHealthCheck = null,
                configVersion = it.configVersion + 1L,
            )
        }
    }

    fun setActiveWindow(startMinute: Int, endMinute: Int) {
        prefs.edit {
            putInt(KEY_WINDOW_START, startMinute)
            putInt(KEY_WINDOW_END, endMinute)
        }
        _state.update {
            it.copy(
                windowStartMinute = startMinute,
                windowEndMinute = endMinute,
            )
        }
    }

    fun setScheduledFanEnabled(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_SCHEDULED_FAN_ENABLED, enabled) }
        _state.update { it.copy(isScheduledFanEnabled = enabled) }
    }

    fun setScheduledFanWindow(startMinute: Int, endMinute: Int) {
        prefs.edit {
            putInt(KEY_SCHEDULED_FAN_START, startMinute)
            putInt(KEY_SCHEDULED_FAN_END, endMinute)
        }
        _state.update {
            it.copy(
                scheduledFanStartMinute = startMinute,
                scheduledFanEndMinute = endMinute,
            )
        }
    }

    fun setAutoStartOnBoot(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_AUTO_START_BOOT, enabled) }
        _state.update { it.copy(autoStartOnBoot = enabled) }
    }

    fun setClearHoldOnFanOff(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_CLEAR_HOLD_ON_OFF, enabled) }
        _state.update { it.copy(clearHoldOnFanOff = enabled) }
    }

    fun updateConnectionStatus(
        status: BridgeConnectionStatus,
        detail: String,
    ) {
        _state.update {
            it.copy(
                connectionStatus = status,
                statusDetail = detail,
            )
        }
    }

    fun updateWorkerInfo(unit: String?, fanState: String?) {
        _state.update { current ->
            current.copy(
                workerUnit = unit ?: current.workerUnit,
                workerFanState = fanState ?: current.workerFanState,
            )
        }
    }

    fun setWifiConnected(connected: Boolean) {
        _state.update { it.copy(isWifiConnected = connected) }
    }

    fun setExecutingAction(executing: Boolean) {
        _state.update { it.copy(isExecutingAction = executing) }
    }

    fun recordCommandResult(command: LastBridgeCommand) {
        _state.update { it.copy(lastCommand = command) }
    }

    fun setLastHealthCheck(summary: String?) {
        _state.update { it.copy(lastHealthCheck = summary) }
    }

    private fun HomeKitPairingRecord.toSummary(): HomeKitPairingSummary =
        HomeKitPairingSummary(
            alias = alias,
            accessoryPairingId = accessoryPairingId,
            accessoryIp = accessoryIp,
            accessoryPort = accessoryPort,
        )
}
