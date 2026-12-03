package com.example.pauseplay.ecobee.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.pauseplay.ecobee.data.EcobeeBridgeRepository

/**
 * Restarts the Ecobee HomeKit <-> Cloudflare bridge foreground service and re-registers daily
 * scheduled fan alarms after reboot, app upgrade, or clock/timezone adjustments.
 */
class EcobeeBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (
            action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            action != Intent.ACTION_TIME_CHANGED &&
            action != Intent.ACTION_TIMEZONE_CHANGED
        ) {
            return
        }

        EcobeeBridgeRepository.init(context)
        val state = EcobeeBridgeRepository.state.value

        // Always keep daily scheduled Fan ON/OFF alarms aligned with the clock & reboot state.
        EcobeeFanScheduler.syncAlarms(context)

        if (
            (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) &&
            state.isBridgeEnabled &&
            state.autoStartOnBoot
        ) {
            Log.d(TAG, "Auto-starting EcobeeBridgeService on $action")
            runCatching {
                EcobeeBridgeService.start(context)
            }.onFailure { error ->
                Log.e(TAG, "Failed to auto-start EcobeeBridgeService on $action", error)
            }
        }
    }

    companion object {
        private const val TAG = "EcobeeBootReceiver"
    }
}
