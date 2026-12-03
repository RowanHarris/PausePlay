package com.example.pauseplay.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepTimerPolicyTest {

    @Test
    fun defaultState_isDisabledDuringDaytime() {
        val state = SleepTimerUiState()
        assertFalse(state.isBedtimeActive)
        assertFalse(state.isTimerEnabled)
        assertFalse(state.isManuallyOverridden)
        assertEquals(TimerActivationReason.AUTO_DISABLED_DAYTIME, state.activationReason)
    }

    @Test
    fun bedtimeTurnsOn_enablesTimerAndClearsDaytimeOverride() {
        val daytimeOverride = SleepTimerPolicy.onManualToggle(SleepTimerUiState(), enabled = true)
        assertTrue(daytimeOverride.isTimerEnabled)
        assertEquals(ManualOverride.FORCE_ON, daytimeOverride.manualOverride)
        assertEquals(TimerActivationReason.MANUALLY_ENABLED_DAYTIME, daytimeOverride.activationReason)

        val bedtimeOn = SleepTimerPolicy.onBedtimeModeChanged(daytimeOverride, bedtimeActive = true)
        assertTrue(bedtimeOn.isBedtimeActive)
        assertTrue(bedtimeOn.isTimerEnabled)
        assertEquals(ManualOverride.NONE, bedtimeOn.manualOverride)
        assertEquals(TimerActivationReason.AUTO_ENABLED_BEDTIME, bedtimeOn.activationReason)
    }

    @Test
    fun bedtimeTurnsOff_disablesTimerAndClearsBedtimeOverride() {
        val bedtimeOn = SleepTimerPolicy.onBedtimeModeChanged(SleepTimerUiState(), bedtimeActive = true)
        val disabledForTonight = SleepTimerPolicy.onManualToggle(bedtimeOn, enabled = false)
        assertFalse(disabledForTonight.isTimerEnabled)
        assertEquals(ManualOverride.FORCE_OFF, disabledForTonight.manualOverride)
        assertEquals(
            TimerActivationReason.MANUALLY_DISABLED_BEDTIME,
            disabledForTonight.activationReason,
        )

        val morning = SleepTimerPolicy.onBedtimeModeChanged(disabledForTonight, bedtimeActive = false)
        assertFalse(morning.isBedtimeActive)
        assertFalse(morning.isTimerEnabled)
        assertEquals(ManualOverride.NONE, morning.manualOverride)
        assertEquals(TimerActivationReason.AUTO_DISABLED_DAYTIME, morning.activationReason)

        // Next night: restores default enabled automatically.
        val nextNight = SleepTimerPolicy.onBedtimeModeChanged(morning, bedtimeActive = true)
        assertTrue(nextNight.isTimerEnabled)
        assertEquals(ManualOverride.NONE, nextNight.manualOverride)
        assertEquals(TimerActivationReason.AUTO_ENABLED_BEDTIME, nextNight.activationReason)
    }

    @Test
    fun manualToggleBackToNaturalDefault_clearsOverride() {
        val bedtime = SleepTimerUiState(isBedtimeActive = true, manualOverride = ManualOverride.FORCE_OFF)
        val reEnabled = SleepTimerPolicy.onManualToggle(bedtime, enabled = true)
        assertTrue(reEnabled.isTimerEnabled)
        assertEquals(ManualOverride.NONE, reEnabled.manualOverride)

        val daytime = SleepTimerUiState(isBedtimeActive = false, manualOverride = ManualOverride.FORCE_ON)
        val reDisabled = SleepTimerPolicy.onManualToggle(daytime, enabled = false)
        assertFalse(reDisabled.isTimerEnabled)
        assertEquals(ManualOverride.NONE, reDisabled.manualOverride)
    }

    @Test
    fun syncInitialBedtimeState_preservesOverrideWhenUnchangedAcrossRestart() {
        val existing = SleepTimerUiState(isBedtimeActive = true, manualOverride = ManualOverride.FORCE_OFF)
        val synced = SleepTimerPolicy.syncInitialBedtimeState(
            state = existing,
            lastKnownBedtimeActive = true,
            currentBedtimeActive = true,
        )
        assertFalse(synced.isTimerEnabled)
        assertEquals(ManualOverride.FORCE_OFF, synced.manualOverride)
    }

    @Test
    fun syncInitialBedtimeState_resetsOverrideWhenBedtimeChangedWhileDisconnected() {
        val existing = SleepTimerUiState(isBedtimeActive = true, manualOverride = ManualOverride.FORCE_OFF)
        val synced = SleepTimerPolicy.syncInitialBedtimeState(
            state = existing,
            lastKnownBedtimeActive = true,
            currentBedtimeActive = false,
        )
        assertFalse(synced.isBedtimeActive)
        assertFalse(synced.isTimerEnabled)
        assertEquals(ManualOverride.NONE, synced.manualOverride)
    }

    @Test
    fun syncInitialBedtimeState_resetsOverrideOnFirstLaunch() {
        val existing = SleepTimerUiState(isBedtimeActive = false, manualOverride = ManualOverride.FORCE_ON)
        val synced = SleepTimerPolicy.syncInitialBedtimeState(
            state = existing,
            lastKnownBedtimeActive = null,
            currentBedtimeActive = false,
        )
        assertFalse(synced.isTimerEnabled)
        assertEquals(ManualOverride.NONE, synced.manualOverride)
    }

    @Test
    fun onTimerExpired_autoDisarmsDaytimeOverrideWhenConfigured() {
        val activeCountdown = ActiveCountdown(0L, 60_000L, 60_000L, 60_000L)
        val daytimeNap = SleepTimerUiState(
            isBedtimeActive = false,
            manualOverride = ManualOverride.FORCE_ON,
            autoDisarmDaytimeOverride = true,
            countdown = activeCountdown,
        )
        val expired = SleepTimerPolicy.onTimerExpired(daytimeNap)
        assertNull(expired.countdown)
        assertFalse(expired.isTimerEnabled)
        assertEquals(ManualOverride.NONE, expired.manualOverride)
    }

    @Test
    fun onTimerExpired_keepsDaytimeOverrideWhenAutoDisarmDisabled() {
        val activeCountdown = ActiveCountdown(0L, 60_000L, 60_000L, 60_000L)
        val daytime = SleepTimerUiState(
            isBedtimeActive = false,
            manualOverride = ManualOverride.FORCE_ON,
            autoDisarmDaytimeOverride = false,
            countdown = activeCountdown,
        )
        val expired = SleepTimerPolicy.onTimerExpired(daytime)
        assertNull(expired.countdown)
        assertTrue(expired.isTimerEnabled)
        assertEquals(ManualOverride.FORCE_ON, expired.manualOverride)
    }

    @Test
    fun onTimerExpired_staysArmedDuringBedtime() {
        val activeCountdown = ActiveCountdown(0L, 60_000L, 60_000L, 60_000L)
        val bedtime = SleepTimerUiState(
            isBedtimeActive = true,
            manualOverride = ManualOverride.NONE,
            countdown = activeCountdown,
        )
        val expired = SleepTimerPolicy.onTimerExpired(bedtime)
        assertNull(expired.countdown)
        assertTrue(expired.isTimerEnabled)
        assertEquals(ManualOverride.NONE, expired.manualOverride)
    }

    @Test
    fun interruptionFilterMapping_ignoresUnknownAndMapsDndCorrectly() {
        assertNull(SleepTimerPolicy.isInterruptionFilterBedtime(SleepTimerPolicy.INTERRUPTION_FILTER_UNKNOWN))
        assertNull(SleepTimerPolicy.isInterruptionFilterBedtime(-1))
        assertEquals(false, SleepTimerPolicy.isInterruptionFilterBedtime(SleepTimerPolicy.INTERRUPTION_FILTER_ALL))
        assertEquals(true, SleepTimerPolicy.isInterruptionFilterBedtime(SleepTimerPolicy.INTERRUPTION_FILTER_PRIORITY))
        assertEquals(true, SleepTimerPolicy.isInterruptionFilterBedtime(SleepTimerPolicy.INTERRUPTION_FILTER_NONE))
        assertEquals(true, SleepTimerPolicy.isInterruptionFilterBedtime(SleepTimerPolicy.INTERRUPTION_FILTER_ALARMS))
    }

    @Test
    fun formattingAndClamping_areAccurate() {
        assertEquals(1, SleepTimerPolicy.clampDurationMinutes(0))
        assertEquals(90, SleepTimerPolicy.clampDurationMinutes(150))
        assertEquals("1 minute", SleepTimerPolicy.formatDurationMinutes(1))
        assertEquals("20 minutes", SleepTimerPolicy.formatDurationMinutes(20))
        assertEquals("00:00", SleepTimerPolicy.formatCountdown(0L))
        assertEquals("01:00", SleepTimerPolicy.formatCountdown(59_500L))
        assertEquals("19:42", SleepTimerPolicy.formatCountdown(19 * 60_000L + 41_200L))
        assertEquals("1:05:02", SleepTimerPolicy.formatCountdown(3_901_500L))
    }
}
