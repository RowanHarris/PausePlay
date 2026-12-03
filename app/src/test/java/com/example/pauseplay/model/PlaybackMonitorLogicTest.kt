package com.example.pauseplay.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackMonitorLogicTest {

    @Test
    fun activePlaybackStates_includeBufferingAndTrackSkipping() {
        assertTrue(PlaybackMonitorLogic.isActivePlaybackState(PlaybackMonitorLogic.STATE_PLAYING))
        assertTrue(PlaybackMonitorLogic.isActivePlaybackState(PlaybackMonitorLogic.STATE_BUFFERING))
        assertTrue(PlaybackMonitorLogic.isActivePlaybackState(PlaybackMonitorLogic.STATE_CONNECTING))
        assertTrue(PlaybackMonitorLogic.isActivePlaybackState(PlaybackMonitorLogic.STATE_SKIPPING_TO_NEXT))
        assertTrue(PlaybackMonitorLogic.isActivePlaybackState(PlaybackMonitorLogic.STATE_FAST_FORWARDING))

        assertFalse(PlaybackMonitorLogic.isActivePlaybackState(PlaybackMonitorLogic.STATE_PAUSED))
        assertFalse(PlaybackMonitorLogic.isActivePlaybackState(PlaybackMonitorLogic.STATE_STOPPED))
        assertFalse(PlaybackMonitorLogic.isActivePlaybackState(PlaybackMonitorLogic.STATE_NONE))
        assertFalse(PlaybackMonitorLogic.isActivePlaybackState(PlaybackMonitorLogic.STATE_ERROR))
        assertFalse(PlaybackMonitorLogic.isActivePlaybackState(null))
    }

    @Test
    fun evaluate_startsTimerWhenEnabledAndMediaPlaying() {
        val decision = PlaybackMonitorLogic.evaluate(
            isTimerEnabled = true,
            isAnyMediaActive = true,
            isTimerRunning = false,
            isPauseGracePending = false,
            nowElapsedMs = 10_000L,
            pauseCooldownUntilElapsedMs = 0L,
        )
        assertEquals(PlaybackMonitorLogic.Decision.StartTimer, decision)
    }

    @Test
    fun evaluate_doesNotStartTimerWhenDisabled() {
        val decision = PlaybackMonitorLogic.evaluate(
            isTimerEnabled = false,
            isAnyMediaActive = true,
            isTimerRunning = false,
            isPauseGracePending = false,
            nowElapsedMs = 10_000L,
            pauseCooldownUntilElapsedMs = 0L,
        )
        assertEquals(PlaybackMonitorLogic.Decision.NoOp, decision)
    }

    @Test
    fun evaluate_cancelsImmediatelyWhenDisabledWhileRunning() {
        val decision = PlaybackMonitorLogic.evaluate(
            isTimerEnabled = false,
            isAnyMediaActive = true,
            isTimerRunning = true,
            isPauseGracePending = false,
            nowElapsedMs = 10_000L,
            pauseCooldownUntilElapsedMs = 0L,
        )
        assertEquals(PlaybackMonitorLogic.Decision.CancelImmediately, decision)
    }

    @Test
    fun evaluate_schedulesPauseGraceWhenMediaPausesDuringCountdown() {
        val decision = PlaybackMonitorLogic.evaluate(
            isTimerEnabled = true,
            isAnyMediaActive = false,
            isTimerRunning = true,
            isPauseGracePending = false,
            nowElapsedMs = 10_000L,
            pauseCooldownUntilElapsedMs = 0L,
        )
        assertEquals(
            PlaybackMonitorLogic.Decision.SchedulePauseGrace(PlaybackMonitorLogic.PAUSE_GRACE_MS),
            decision,
        )
    }

    @Test
    fun evaluate_cancelsGraceAndKeepsTimerRunningWhenNextVideoStarts() {
        val decision = PlaybackMonitorLogic.evaluate(
            isTimerEnabled = true,
            isAnyMediaActive = true,
            isTimerRunning = true,
            isPauseGracePending = true,
            nowElapsedMs = 12_000L,
            pauseCooldownUntilElapsedMs = 0L,
        )
        assertEquals(PlaybackMonitorLogic.Decision.CancelGraceAndKeepRunning, decision)
    }

    @Test
    fun evaluate_suppressesImmediateRearmDuringPostPauseCooldown() {
        val duringCooldown = PlaybackMonitorLogic.evaluate(
            isTimerEnabled = true,
            isAnyMediaActive = true,
            isTimerRunning = false,
            isPauseGracePending = false,
            nowElapsedMs = 12_000L,
            pauseCooldownUntilElapsedMs = 15_000L,
        )
        assertEquals(PlaybackMonitorLogic.Decision.NoOp, duringCooldown)

        val afterCooldown = PlaybackMonitorLogic.evaluate(
            isTimerEnabled = true,
            isAnyMediaActive = true,
            isTimerRunning = false,
            isPauseGracePending = false,
            nowElapsedMs = 15_000L,
            pauseCooldownUntilElapsedMs = 15_000L,
        )
        assertEquals(PlaybackMonitorLogic.Decision.StartTimer, afterCooldown)
    }
}
