package com.example.pauseplay.ecobee.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.pauseplay.ecobee.data.EcobeeBridgeRepository

/**
 * Restarts the Ecobee HomeKit <-> Cloudflare bridge foreground service after device reboot
 * or app upgrade when enabled by the user.
 */
class EcobeeBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }

        EcobeeBridgeRepository.init(context)
        val state = EcobeeBridgeRepository.state.value
        if (state.isBridgeEnabled && state.autoStartOnBoot) {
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
