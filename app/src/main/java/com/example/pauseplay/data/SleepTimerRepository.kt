package com.example.pauseplay.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.example.pauseplay.model.ActiveCountdown
import com.example.pauseplay.model.ManualOverride
import com.example.pauseplay.model.SleepTimerPolicy
import com.example.pauseplay.model.SleepTimerUiState
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

sealed interface TimerCommand {
    data class ExtendMinutes(val minutes: Int) : TimerCommand
    data object StopCountdown : TimerCommand
    data class UpdateRunningDuration(val minutes: Int) : TimerCommand
    data object RefreshNotification : TimerCommand
}

/**
 * Process-wide state holder shared directly between MainActivity and MediaMonitorService.
 * Replaces legacy exported BroadcastReceivers and SharedPreferences polling.
 */
object SleepTimerRepository {
    private const val PREFS_NAME = "PausePlayPrefs"
    private const val KEY_DURATION_MINUTES = "pref_timer_duration_minutes"
    private const val KEY_MANUAL_OVERRIDE = "pref_manual_override"
    private const val KEY_LAST_KNOWN_BEDTIME = "pref_last_known_bedtime"
    private const val KEY_SHOW_NOTIFICATION = "pref_show_notification"
    private const val KEY_AUTO_DISARM_DAYTIME = "pref_auto_disarm_daytime"

    private const val BEDTIME_UNKNOWN = -1
    private const val BEDTIME_OFF = 0
    private const val BEDTIME_ON = 1

    @Volatile
    private var initialized = false
    private lateinit var prefs: SharedPreferences

    private val _state = MutableStateFlow(SleepTimerUiState())
    val state: StateFlow<SleepTimerUiState> = _state.asStateFlow()

    private val _commands = MutableSharedFlow<TimerCommand>(
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val commands: SharedFlow<TimerCommand> = _commands.asSharedFlow()

    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val duration = SleepTimerPolicy.clampDurationMinutes(
            prefs.getInt(KEY_DURATION_MINUTES, SleepTimerPolicy.DEFAULT_DURATION_MINUTES),
        )
        val overrideName = prefs.getString(KEY_MANUAL_OVERRIDE, ManualOverride.NONE.name)
        val manualOverride = ManualOverride.entries.firstOrNull { it.name == overrideName }
            ?: ManualOverride.NONE
        val lastKnownBedtime = readLastKnownBedtime()
        val showNotification = prefs.getBoolean(KEY_SHOW_NOTIFICATION, true)
        val autoDisarmDaytime = prefs.getBoolean(KEY_AUTO_DISARM_DAYTIME, true)

        _state.value = SleepTimerUiState(
            isBedtimeActive = lastKnownBedtime ?: false,
            manualOverride = manualOverride,
            durationMinutes = duration,
            showNotification = showNotification,
            autoDisarmDaytimeOverride = autoDisarmDaytime,
        )
        initialized = true
    }

    fun syncInitialBedtimeState(bedtimeActive: Boolean) {
        val lastKnown = readLastKnownBedtime()
        _state.update { current ->
            SleepTimerPolicy.syncInitialBedtimeState(
                state = current,
                lastKnownBedtimeActive = lastKnown,
                currentBedtimeActive = bedtimeActive,
            )
        }
        persistBedtimeAndOverride(_state.value)
    }

    fun onBedtimeModeChanged(bedtimeActive: Boolean) {
        _state.update { current ->
            SleepTimerPolicy.onBedtimeModeChanged(current, bedtimeActive)
        }
        persistBedtimeAndOverride(_state.value)
    }

    fun setManualEnabled(enabled: Boolean) {
        _state.update { current ->
            SleepTimerPolicy.onManualToggle(current, enabled)
        }
        persistOverride(_state.value.manualOverride)
    }

    fun resetOverride() {
        _state.update { current ->
            SleepTimerPolicy.resetOverride(current)
        }
        persistOverride(_state.value.manualOverride)
    }

    fun setDurationMinutes(minutes: Int) {
        val clamped = SleepTimerPolicy.clampDurationMinutes(minutes)
        if (_state.value.durationMinutes == clamped) return
        _state.update { it.copy(durationMinutes = clamped) }
        if (initialized) {
            prefs.edit { putInt(KEY_DURATION_MINUTES, clamped) }
        }
        if (_state.value.countdown != null) {
            _commands.tryEmit(TimerCommand.UpdateRunningDuration(clamped))
        }
    }

    fun setShowNotification(show: Boolean) {
        if (_state.value.showNotification == show) return
        _state.update { it.copy(showNotification = show) }
        if (initialized) {
            prefs.edit { putBoolean(KEY_SHOW_NOTIFICATION, show) }
        }
        _commands.tryEmit(TimerCommand.RefreshNotification)
    }

    fun setAutoDisarmDaytimeOverride(enabled: Boolean) {
        if (_state.value.autoDisarmDaytimeOverride == enabled) return
        _state.update { it.copy(autoDisarmDaytimeOverride = enabled) }
        if (initialized) {
            prefs.edit { putBoolean(KEY_AUTO_DISARM_DAYTIME, enabled) }
        }
    }

    fun setServiceConnected(connected: Boolean) {
        _state.update { it.copy(isServiceConnected = connected) }
    }

    fun setMediaPlaying(playing: Boolean) {
        _state.update { it.copy(isMediaPlaying = playing) }
    }

    fun setCountdown(countdown: ActiveCountdown?) {
        _state.update { it.copy(countdown = countdown) }
    }

    fun onTimerExpired() {
        _state.update { current ->
            SleepTimerPolicy.onTimerExpired(current)
        }
        persistOverride(_state.value.manualOverride)
    }

    fun requestExtend(minutes: Int = SleepTimerPolicy.EXTEND_MINUTES) {
        _commands.tryEmit(TimerCommand.ExtendMinutes(minutes))
    }

    fun requestStopCountdown() {
        _commands.tryEmit(TimerCommand.StopCountdown)
    }

    private fun readLastKnownBedtime(): Boolean? {
        if (!initialized && !::prefs.isInitialized) return null
        return when (prefs.getInt(KEY_LAST_KNOWN_BEDTIME, BEDTIME_UNKNOWN)) {
            BEDTIME_ON -> true
            BEDTIME_OFF -> false
            else -> null
        }
    }

    private fun persistBedtimeAndOverride(state: SleepTimerUiState) {
        if (!::prefs.isInitialized) return
        prefs.edit {
            putInt(KEY_LAST_KNOWN_BEDTIME, if (state.isBedtimeActive) BEDTIME_ON else BEDTIME_OFF)
            putString(KEY_MANUAL_OVERRIDE, state.manualOverride.name)
        }
    }

    private fun persistOverride(override: ManualOverride) {
        if (!::prefs.isInitialized) return
        prefs.edit {
            putString(KEY_MANUAL_OVERRIDE, override.name)
        }
    }
}
