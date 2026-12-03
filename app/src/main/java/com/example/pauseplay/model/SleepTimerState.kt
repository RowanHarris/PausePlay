package com.example.pauseplay.model

import kotlin.math.ceil

enum class ManualOverride {
    /** Automatically follow Bedtime / Do Not Disturb mode. */
    NONE,

    /** User manually enabled the timer while Bedtime / DND is off. */
    FORCE_ON,

    /** User manually disabled the timer while Bedtime / DND is active. */
    FORCE_OFF,
}

enum class TimerActivationReason {
    AUTO_ENABLED_BEDTIME,
    AUTO_DISABLED_DAYTIME,
    MANUALLY_ENABLED_DAYTIME,
    MANUALLY_DISABLED_BEDTIME,
}

data class ActiveCountdown(
    val startElapsedMs: Long,
    val endElapsedMs: Long,
    val endWallMs: Long,
    val totalDurationMs: Long,
) {
    fun remainingMs(nowElapsedMs: Long): Long = (endElapsedMs - nowElapsedMs).coerceAtLeast(0L)

    fun progress(nowElapsedMs: Long): Float {
        if (totalDurationMs <= 0L) return 0f
        return (remainingMs(nowElapsedMs).toFloat() / totalDurationMs.toFloat()).coerceIn(0f, 1f)
    }
}

data class SleepTimerUiState(
    val isBedtimeActive: Boolean = false,
    val manualOverride: ManualOverride = ManualOverride.NONE,
    val durationMinutes: Int = SleepTimerPolicy.DEFAULT_DURATION_MINUTES,
    val showNotification: Boolean = true,
    val autoDisarmDaytimeOverride: Boolean = true,
    val countdown: ActiveCountdown? = null,
    val isServiceConnected: Boolean = false,
    val isMediaPlaying: Boolean = false,
) {
    val isTimerEnabled: Boolean
        get() = when (manualOverride) {
            ManualOverride.NONE -> isBedtimeActive
            ManualOverride.FORCE_ON -> true
            ManualOverride.FORCE_OFF -> false
        }

    val isManuallyOverridden: Boolean
        get() = manualOverride != ManualOverride.NONE

    val activationReason: TimerActivationReason
        get() = when {
            isBedtimeActive && manualOverride == ManualOverride.FORCE_OFF ->
                TimerActivationReason.MANUALLY_DISABLED_BEDTIME
            isBedtimeActive ->
                TimerActivationReason.AUTO_ENABLED_BEDTIME
            manualOverride == ManualOverride.FORCE_ON ->
                TimerActivationReason.MANUALLY_ENABLED_DAYTIME
            else ->
                TimerActivationReason.AUTO_DISABLED_DAYTIME
        }
}

object SleepTimerPolicy {
    const val MIN_DURATION_MINUTES = 1
    const val MAX_DURATION_MINUTES = 90
    const val DEFAULT_DURATION_MINUTES = 20
    const val EXTEND_MINUTES = 10

    val DURATION_PRESETS = listOf(10, 15, 20, 30, 45, 60)

    // Standard Android NotificationListenerService / NotificationManager interruption filter values.
    const val INTERRUPTION_FILTER_UNKNOWN = 0
    const val INTERRUPTION_FILTER_ALL = 1
    const val INTERRUPTION_FILTER_PRIORITY = 2
    const val INTERRUPTION_FILTER_NONE = 3
    const val INTERRUPTION_FILTER_ALARMS = 4

    /**
     * Maps an Android interruption filter integer to whether Bedtime / DND mode is active.
     * Returns null when the filter is UNKNOWN or unrecognized so callers ignore transient states.
     */
    fun isInterruptionFilterBedtime(interruptionFilter: Int): Boolean? = when (interruptionFilter) {
        INTERRUPTION_FILTER_ALL -> false
        INTERRUPTION_FILTER_PRIORITY,
        INTERRUPTION_FILTER_NONE,
        INTERRUPTION_FILTER_ALARMS,
        -> true
        else -> null
    }

    /**
     * Handles a live Bedtime / DND transition.
     * Whenever Bedtime turns on or off, any manual override is cleared to restore the default:
     * enabled during Bedtime, disabled during daytime.
     */
    fun onBedtimeModeChanged(
        state: SleepTimerUiState,
        bedtimeActive: Boolean,
    ): SleepTimerUiState {
        if (state.isBedtimeActive == bedtimeActive) {
            return state
        }
        return state.copy(
            isBedtimeActive = bedtimeActive,
            manualOverride = ManualOverride.NONE,
        )
    }

    /**
     * Reconciles the initial Bedtime / DND state when the service connects or the app opens.
     * If Bedtime state changed while disconnected (or on first launch), restores default behavior.
     * If Bedtime state is unchanged across a service restart, preserves any active manual override.
     */
    fun syncInitialBedtimeState(
        state: SleepTimerUiState,
        lastKnownBedtimeActive: Boolean?,
        currentBedtimeActive: Boolean,
    ): SleepTimerUiState {
        val stateChangedWhileAway = lastKnownBedtimeActive == null || lastKnownBedtimeActive != currentBedtimeActive
        val resolvedOverride = if (stateChangedWhileAway) {
            ManualOverride.NONE
        } else {
            // Normalize redundant overrides (e.g., FORCE_ON when bedtime is already active).
            normalizeOverride(state.manualOverride, currentBedtimeActive)
        }
        return state.copy(
            isBedtimeActive = currentBedtimeActive,
            manualOverride = resolvedOverride,
        )
    }

    /**
     * Applies a manual user toggle of the Sleep Timer switch.
     */
    fun onManualToggle(
        state: SleepTimerUiState,
        enabled: Boolean,
    ): SleepTimerUiState {
        val newOverride = when {
            enabled == state.isBedtimeActive -> ManualOverride.NONE
            enabled -> ManualOverride.FORCE_ON
            else -> ManualOverride.FORCE_OFF
        }
        return state.copy(manualOverride = newOverride)
    }

    /**
     * Clears any manual override and returns to automatic Bedtime / DND tracking.
     */
    fun resetOverride(state: SleepTimerUiState): SleepTimerUiState =
        state.copy(manualOverride = ManualOverride.NONE)

    /**
     * Updates state when a running sleep timer finishes and pauses media.
     * Optionally auto-disarms a daytime manual override (one-shot nap timer).
     */
    fun onTimerExpired(state: SleepTimerUiState): SleepTimerUiState {
        val newOverride = if (
            state.manualOverride == ManualOverride.FORCE_ON && state.autoDisarmDaytimeOverride
        ) {
            ManualOverride.NONE
        } else {
            state.manualOverride
        }
        return state.copy(
            countdown = null,
            manualOverride = newOverride,
        )
    }

    fun clampDurationMinutes(minutes: Int): Int =
        minutes.coerceIn(MIN_DURATION_MINUTES, MAX_DURATION_MINUTES)

    fun formatDurationMinutes(minutes: Int): String =
        if (minutes == 1) "1 minute" else "$minutes minutes"

    fun formatCountdown(remainingMs: Long): String {
        val totalSeconds = ceil(remainingMs.coerceAtLeast(0L) / 1000.0).toLong()
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) {
            "%d:%02d:%02d".format(hours, minutes, seconds)
        } else {
            "%02d:%02d".format(minutes, seconds)
        }
    }

    private fun normalizeOverride(
        override: ManualOverride,
        bedtimeActive: Boolean,
    ): ManualOverride = when {
        override == ManualOverride.FORCE_ON && bedtimeActive -> ManualOverride.NONE
        override == ManualOverride.FORCE_OFF && !bedtimeActive -> ManualOverride.NONE
        else -> override
    }
}
