package com.example.pauseplay.ecobee.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.util.Log
import com.example.pauseplay.ecobee.data.EcobeeBridgeRepository
import com.example.pauseplay.ecobee.hap.HapIpClient
import com.example.pauseplay.ecobee.model.BridgeProtocol
import com.example.pauseplay.ecobee.model.LastBridgeCommand
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Executes daily scheduled local HomeKit (HAP-IP) Fan ON / Fan OFF commands directly from
 * PausePlay without requiring the Cloudflare Watch Bridge to be active.
 */
class EcobeeFanScheduleReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val fanAction = when (action) {
            EcobeeFanScheduler.ACTION_SCHEDULED_FAN_ON -> BridgeProtocol.ACTION_FAN_ON
            EcobeeFanScheduler.ACTION_SCHEDULED_FAN_OFF -> BridgeProtocol.ACTION_FAN_OFF
            else -> return
        }

        val appContext = context.applicationContext
        EcobeeBridgeRepository.init(appContext)
        val state = EcobeeBridgeRepository.state.value

        // Always re-schedule the next day's alarm (60s safety lead prevents same-day double fire).
        EcobeeFanScheduler.syncAlarms(
            context = appContext,
            onMinLeadSeconds = if (fanAction == BridgeProtocol.ACTION_FAN_ON) 60L else 1L,
            offMinLeadSeconds = if (fanAction == BridgeProtocol.ACTION_FAN_OFF) 60L else 1L,
        )

        if (!state.isScheduledFanEnabled || !state.hasPairing) {
            Log.d(TAG, "Skipping $fanAction (enabled=${state.isScheduledFanEnabled}, hasPairing=${state.hasPairing})")
            return
        }

        val pendingResult = goAsync()
        val powerManager = appContext.getSystemService(PowerManager::class.java)
        val wakeLock = powerManager?.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "PausePlay:ScheduledFanRun",
        )?.apply {
            setReferenceCounted(false)
            acquire(WAKELOCK_TIMEOUT_MS)
        }

        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                EcobeeBridgeRepository.setExecutingAction(true)
                val clearHold = EcobeeBridgeRepository.state.value.clearHoldOnFanOff
                var result = HapIpClient.executeFanAction(
                    context = appContext,
                    action = fanAction,
                    clearHoldOnOff = clearHold,
                )
                if (!result.ok) {
                    Log.w(TAG, "Scheduled $fanAction first attempt failed (${result.detail}); retrying in 2s")
                    delay(RETRY_DELAY_MS)
                    result = HapIpClient.executeFanAction(
                        context = appContext,
                        action = fanAction,
                        clearHoldOnOff = clearHold,
                    )
                }

                EcobeeBridgeRepository.recordCommandResult(
                    LastBridgeCommand(
                        id = UUID.randomUUID().toString(),
                        action = fanAction,
                        source = "Daily Schedule",
                        replayed = false,
                        ok = result.ok,
                        detail = "${result.detail} @ ${result.endpointUsed}",
                        timestampMs = System.currentTimeMillis(),
                        latencyMs = result.latencyMs,
                    ),
                )
                Log.d(TAG, "Scheduled $fanAction finished: ok=${result.ok}, detail=${result.detail}")
            } catch (e: Exception) {
                Log.e(TAG, "Unhandled error executing scheduled $fanAction", e)
            } finally {
                EcobeeBridgeRepository.setExecutingAction(false)
                if (wakeLock?.isHeld == true) {
                    runCatching { wakeLock.release() }
                }
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "EcobeeFanSchedule"
        private const val WAKELOCK_TIMEOUT_MS = 10_000L
        private const val RETRY_DELAY_MS = 2_000L
    }
}
