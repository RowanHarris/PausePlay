package com.example.pauseplay.ecobee.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.pauseplay.ecobee.data.EcobeeBridgeRepository
import com.example.pauseplay.ecobee.model.EcobeeScheduleLogic
import java.time.Instant
import java.time.ZonedDateTime

/**
 * Schedules daily AlarmManager triggers for standalone local HAP-IP Fan ON and Fan OFF runs
 * (default 5:35 AM -> 6:00 AM). Uses exact Doze-wakeup alarms when permitted, falling back to
 * `setAndAllowWhileIdle` otherwise.
 */
object EcobeeFanScheduler {
    private const val TAG = "EcobeeFanScheduler"

    const val ACTION_SCHEDULED_FAN_ON = "com.example.pauseplay.ecobee.SCHEDULED_FAN_ON"
    const val ACTION_SCHEDULED_FAN_OFF = "com.example.pauseplay.ecobee.SCHEDULED_FAN_OFF"

    private const val REQUEST_FAN_ON = 301
    private const val REQUEST_FAN_OFF = 302

    fun syncAlarms(
        context: Context,
        onMinLeadSeconds: Long = 1L,
        offMinLeadSeconds: Long = 1L,
    ) {
        EcobeeBridgeRepository.init(context)
        val state = EcobeeBridgeRepository.state.value
        val alarmManager = context.applicationContext.getSystemService(AlarmManager::class.java)
            ?: return

        if (
            !state.isScheduledFanEnabled ||
            !state.hasPairing ||
            state.scheduledFanStartMinute == state.scheduledFanEndMinute
        ) {
            cancelAlarms(context, alarmManager)
            return
        }

        val now = ZonedDateTime.now()
        val nextOnMillis = EcobeeScheduleLogic.nextTriggerEpochMillis(
            now = now,
            targetMinuteOfDay = state.scheduledFanStartMinute,
            minLeadSeconds = onMinLeadSeconds,
        )
        val nextOffMillis = EcobeeScheduleLogic.nextTriggerEpochMillis(
            now = now,
            targetMinuteOfDay = state.scheduledFanEndMinute,
            minLeadSeconds = offMinLeadSeconds,
        )

        scheduleSingleAlarm(
            alarmManager = alarmManager,
            triggerAtMillis = nextOnMillis,
            pendingIntent = createPendingIntent(context, ACTION_SCHEDULED_FAN_ON, REQUEST_FAN_ON),
            label = "FAN_ON",
        )
        scheduleSingleAlarm(
            alarmManager = alarmManager,
            triggerAtMillis = nextOffMillis,
            pendingIntent = createPendingIntent(context, ACTION_SCHEDULED_FAN_OFF, REQUEST_FAN_OFF),
            label = "FAN_OFF",
        )
    }

    private fun cancelAlarms(context: Context, alarmManager: AlarmManager) {
        alarmManager.cancel(createPendingIntent(context, ACTION_SCHEDULED_FAN_ON, REQUEST_FAN_ON))
        alarmManager.cancel(createPendingIntent(context, ACTION_SCHEDULED_FAN_OFF, REQUEST_FAN_OFF))
        Log.d(TAG, "Cancelled scheduled fan ON/OFF alarms")
    }

    private fun scheduleSingleAlarm(
        alarmManager: AlarmManager,
        triggerAtMillis: Long,
        pendingIntent: PendingIntent,
        label: String,
    ) {
        val exact = alarmManager.canScheduleExactAlarms()
        if (exact) {
            alarmManager.setExactAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerAtMillis,
                pendingIntent,
            )
        } else {
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerAtMillis,
                pendingIntent,
            )
        }
        val whenStr = Instant.ofEpochMilli(triggerAtMillis).atZone(ZonedDateTime.now().zone)
        Log.d(TAG, "Scheduled $label (exact=$exact) for $whenStr")
    }

    private fun createPendingIntent(
        context: Context,
        action: String,
        requestCode: Int,
    ): PendingIntent {
        val intent = Intent(context.applicationContext, EcobeeFanScheduleReceiver::class.java).apply {
            this.action = action
        }
        return PendingIntent.getBroadcast(
            context.applicationContext,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
