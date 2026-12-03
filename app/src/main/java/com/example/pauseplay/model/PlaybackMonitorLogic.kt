package com.example.pauseplay.model

/**
 * Pure playback monitoring decision logic so debouncing, track-transition grace periods,
 * and post-pause cooldown behavior can be thoroughly unit-tested without Android framework dependencies.
 */
object PlaybackMonitorLogic {
    /** Grace period before cancelling an active timer when media pauses/transitions between tracks. */
    const val PAUSE_GRACE_MS = 10_000L

    /** Cooldown after timer-triggered pause so delayed PlaybackState callbacks don't immediately re-arm. */
    const val PAUSE_COOLDOWN_MS = 5_000L

    // Android PlaybackState constants mirrored here to keep this file pure JVM-testable.
    const val STATE_NONE = 0
    const val STATE_STOPPED = 1
    const val STATE_PAUSED = 2
    const val STATE_PLAYING = 3
    const val STATE_FAST_FORWARDING = 4
    const val STATE_REWINDING = 5
    const val STATE_BUFFERING = 6
    const val STATE_ERROR = 7
    const val STATE_CONNECTING = 8
    const val STATE_SKIPPING_TO_PREVIOUS = 9
    const val STATE_SKIPPING_TO_NEXT = 10
    const val STATE_SKIPPING_TO_QUEUE_ITEM = 11

    fun isActivePlaybackState(state: Int?): Boolean = when (state) {
        STATE_PLAYING,
        STATE_BUFFERING,
        STATE_CONNECTING,
        STATE_FAST_FORWARDING,
        STATE_REWINDING,
        STATE_SKIPPING_TO_PREVIOUS,
        STATE_SKIPPING_TO_NEXT,
        STATE_SKIPPING_TO_QUEUE_ITEM,
        -> true
        else -> false
    }

    sealed interface Decision {
        data object StartTimer : Decision
        data object CancelGraceAndKeepRunning : Decision
        data class SchedulePauseGrace(val delayMs: Long) : Decision
        data object CancelImmediately : Decision
        data object NoOp : Decision
    }

    fun evaluate(
        isTimerEnabled: Boolean,
        isAnyMediaActive: Boolean,
        isTimerRunning: Boolean,
        isPauseGracePending: Boolean,
        nowElapsedMs: Long,
        pauseCooldownUntilElapsedMs: Long,
    ): Decision {
        if (!isTimerEnabled) {
            return if (isTimerRunning || isPauseGracePending) {
                Decision.CancelImmediately
            } else {
                Decision.NoOp
            }
        }

        if (isAnyMediaActive) {
            if (isTimerRunning) {
                return if (isPauseGracePending) {
                    Decision.CancelGraceAndKeepRunning
                } else {
                    Decision.NoOp
                }
            }
            if (nowElapsedMs < pauseCooldownUntilElapsedMs) {
                return Decision.NoOp
            }
            return Decision.StartTimer
        }

        // Media is not active, timer is enabled.
        return if (isTimerRunning && !isPauseGracePending) {
            Decision.SchedulePauseGrace(PAUSE_GRACE_MS)
        } else {
            Decision.NoOp
        }
    }
}
