package com.example.pauseplay.ecobee.service

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.pauseplay.MainActivity
import com.example.pauseplay.R
import com.example.pauseplay.ecobee.data.EcobeeBridgeRepository
import com.example.pauseplay.ecobee.hap.HapIpClient
import com.example.pauseplay.ecobee.model.BridgeConnectionStatus
import com.example.pauseplay.ecobee.model.BridgeScheduleMode
import com.example.pauseplay.ecobee.model.EcobeeScheduleLogic
import com.example.pauseplay.ecobee.model.IncomingBridgeMessage
import com.example.pauseplay.ecobee.model.LastBridgeCommand
import com.example.pauseplay.ecobee.ws.CloudflareBridgeClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.time.ZonedDateTime

/**
 * Foreground Service (`connectedDevice`) that keeps the outbound Cloudflare Worker WebSocket
 * connected on Wi-Fi (24/7 or during the configured overnight window) and dispatches incoming
 * `fan_on` / `fan_off` commands over local LAN HAP-IP to the paired ecobee thermostat.
 */
class EcobeeBridgeService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var bridgeClient: CloudflareBridgeClient
    private var connectivityManager: ConnectivityManager? = null
    private var isWifiCallbackRegistered = false
    private val activeWifiNetworks = LinkedHashSet<Network>()

    private var lastAppliedConfigSignature: String? = null

    private val wifiCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            Log.d(TAG, "Wi-Fi available")
            synchronized(activeWifiNetworks) { activeWifiNetworks.add(network) }
            EcobeeBridgeRepository.setWifiConnected(true)
            reconcileConnection(forceReconnect = true)
        }

        override fun onLost(network: Network) {
            val stillHasWifi = synchronized(activeWifiNetworks) {
                activeWifiNetworks.remove(network)
                activeWifiNetworks.isNotEmpty()
            } || checkCurrentWifiConnected()
            Log.d(TAG, "Wi-Fi lost (stillHasWifi=$stillHasWifi)")
            EcobeeBridgeRepository.setWifiConnected(stillHasWifi)
            if (!stillHasWifi) {
                reconcileConnection(forceReconnect = false)
            }
        }
    }

    private val windowAlarmReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_WINDOW_BOUNDARY) {
                Log.d(TAG, "Active-window boundary alarm fired")
                reconcileConnection(forceReconnect = false)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "EcobeeBridgeService onCreate")
        EcobeeBridgeRepository.init(this)
        createNotificationChannel()

        bridgeClient = CloudflareBridgeClient(
            scope = serviceScope,
            onStatusChange = { status, detail ->
                EcobeeBridgeRepository.updateConnectionStatus(status, detail)
                updateNotification(detail)
            },
            onWorkerInfo = { unit, fanState ->
                EcobeeBridgeRepository.updateWorkerInfo(unit, fanState)
            },
            onCommand = { command ->
                handleIncomingCommand(command)
            },
        )

        ContextCompat.registerReceiver(
            this,
            windowAlarmReceiver,
            IntentFilter(ACTION_WINDOW_BOUNDARY),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        registerWifiCallback()

        serviceScope.launch {
            EcobeeBridgeRepository.state
                .map { state ->
                    ConfigSnapshot(
                        enabled = state.isBridgeEnabled,
                        workerUrl = state.workerBaseUrl,
                        bridgeId = state.bridgeId,
                        hasToken = state.hasToken,
                        hasPairing = state.hasPairing,
                        scheduleMode = state.scheduleMode,
                        windowStart = state.windowStartMinute,
                        windowEnd = state.windowEndMinute,
                        configVersion = state.configVersion,
                    )
                }
                .distinctUntilChanged()
                .collect { snapshot ->
                    if (!snapshot.enabled) {
                        stopBridgeAndSelf()
                    } else {
                        val sig = "${snapshot.workerUrl}|${snapshot.bridgeId}|${snapshot.hasToken}|${snapshot.configVersion}"
                        val configChanged = lastAppliedConfigSignature != null && lastAppliedConfigSignature != sig
                        lastAppliedConfigSignature = sig
                        reconcileConnection(forceReconnect = configChanged)
                    }
                }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        EcobeeBridgeRepository.init(this)

        if (intent?.action == ACTION_STOP || !EcobeeBridgeRepository.state.value.isBridgeEnabled) {
            stopBridgeAndSelf()
            return START_NOT_STICKY
        }

        startForeground(
            NOTIFICATION_ID,
            buildNotification(EcobeeBridgeRepository.state.value.statusDetail),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )

        EcobeeBridgeRepository.setWifiConnected(checkCurrentWifiConnected())
        reconcileConnection(forceReconnect = intent?.action == ACTION_RECONNECT)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        Log.d(TAG, "EcobeeBridgeService onDestroy")
        cancelWindowAlarm()
        unregisterWifiCallback()
        runCatching { unregisterReceiver(windowAlarmReceiver) }
        bridgeClient.shutdown()
        serviceScope.cancel()
    }

    private fun stopBridgeAndSelf() {
        cancelWindowAlarm()
        bridgeClient.disconnect(BridgeConnectionStatus.STOPPED, "Bridge disabled")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun reconcileConnection(forceReconnect: Boolean) {
        val state = EcobeeBridgeRepository.state.value
        val secrets = EcobeeBridgeRepository.currentSecrets()

        if (!state.isBridgeEnabled) {
            stopBridgeAndSelf()
            return
        }

        if (!state.isConfigured || secrets.workerToken.isBlank() || secrets.pairing == null) {
            cancelWindowAlarm()
            bridgeClient.disconnect(
                BridgeConnectionStatus.CONFIG_INCOMPLETE,
                "Import pairing JSON & token to connect",
            )
            return
        }

        if (state.scheduleMode == BridgeScheduleMode.ACTIVE_WINDOW) {
            val now = ZonedDateTime.now()
            val minuteOfDay = now.hour * 60 + now.minute
            val inWindow = EcobeeScheduleLogic.isWithinWindow(
                currentMinuteOfDay = minuteOfDay,
                startMinuteOfDay = state.windowStartMinute,
                endMinuteOfDay = state.windowEndMinute,
            )
            scheduleNextWindowAlarm(now, state.windowStartMinute, state.windowEndMinute)
            if (!inWindow) {
                val startStr = EcobeeScheduleLogic.formatMinuteOfDay(state.windowStartMinute)
                bridgeClient.disconnect(
                    BridgeConnectionStatus.STANDBY_OUTSIDE_WINDOW,
                    "Standby — connects at $startStr",
                )
                return
            }
        } else {
            cancelWindowAlarm()
        }

        val wifiConnected = checkCurrentWifiConnected()
        EcobeeBridgeRepository.setWifiConnected(wifiConnected)
        if (!wifiConnected) {
            bridgeClient.disconnect(
                BridgeConnectionStatus.WAITING_FOR_WIFI,
                "Waiting for home Wi-Fi",
            )
            return
        }

        val alreadyActive = state.connectionStatus == BridgeConnectionStatus.CONNECTED ||
            state.connectionStatus == BridgeConnectionStatus.CONNECTING
        if (forceReconnect || !alreadyActive) {
            bridgeClient.connect(
                workerBaseUrl = state.workerBaseUrl,
                bridgeId = state.bridgeId,
                token = secrets.workerToken,
                resetBackoff = true,
            )
        }
    }

    private suspend fun handleIncomingCommand(
        command: IncomingBridgeMessage.Command,
    ): Pair<Boolean, String> {
        val powerManager = getSystemService(PowerManager::class.java)
        val wakeLock = powerManager?.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "PausePlay:EcobeeCommand",
        )?.apply {
            setReferenceCounted(false)
            acquire(COMMAND_WAKELOCK_TIMEOUT_MS)
        }

        return try {
            EcobeeBridgeRepository.setExecutingAction(true)
            val clearHold = EcobeeBridgeRepository.state.value.clearHoldOnFanOff
            val wifiNet = synchronized(activeWifiNetworks) { activeWifiNetworks.lastOrNull() }
            val result = HapIpClient.executeFanAction(
                context = this,
                action = command.action,
                clearHoldOnOff = clearHold,
                preferredWifiNetwork = wifiNet,
            )

            EcobeeBridgeRepository.recordCommandResult(
                LastBridgeCommand(
                    id = command.id,
                    action = command.action,
                    source = if (command.replayed) "Watch (replayed)" else "Watch / Worker",
                    replayed = command.replayed,
                    ok = result.ok,
                    detail = result.detail,
                    timestampMs = System.currentTimeMillis(),
                    latencyMs = result.latencyMs,
                ),
            )
            if (result.ok) {
                val nextFanState = if (command.action == "fan_on") "running" else "idle"
                EcobeeBridgeRepository.updateWorkerInfo(command.unit, nextFanState)
            }
            result.ok to result.detail
        } finally {
            EcobeeBridgeRepository.setExecutingAction(false)
            if (wakeLock?.isHeld == true) {
                runCatching { wakeLock.release() }
            }
        }
    }

    private fun registerWifiCallback() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        connectivityManager = cm
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        runCatching {
            cm.registerNetworkCallback(request, wifiCallback)
            isWifiCallbackRegistered = true
        }.onFailure { e ->
            Log.e(TAG, "Failed to register Wi-Fi NetworkCallback", e)
        }
    }

    private fun unregisterWifiCallback() {
        if (!isWifiCallbackRegistered) return
        runCatching { connectivityManager?.unregisterNetworkCallback(wifiCallback) }
        isWifiCallbackRegistered = false
    }

    private fun checkCurrentWifiConnected(): Boolean {
        if (synchronized(activeWifiNetworks) { activeWifiNetworks.isNotEmpty() }) return true
        val cm = getSystemService(ConnectivityManager::class.java) ?: return false
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun scheduleNextWindowAlarm(
        now: ZonedDateTime,
        startMinute: Int,
        endMinute: Int,
    ) {
        val triggerAtMillis = EcobeeScheduleLogic.nextTransitionEpochMillis(
            now = now,
            startMinuteOfDay = startMinute,
            endMinuteOfDay = endMinute,
        )
        val alarmManager = getSystemService(AlarmManager::class.java) ?: return
        alarmManager.setAndAllowWhileIdle(
            AlarmManager.RTC_WAKEUP,
            triggerAtMillis,
            createWindowAlarmPendingIntent(),
        )
    }

    private fun cancelWindowAlarm() {
        val alarmManager = getSystemService(AlarmManager::class.java) ?: return
        alarmManager.cancel(createWindowAlarmPendingIntent())
    }

    private fun createWindowAlarmPendingIntent(): PendingIntent =
        PendingIntent.getBroadcast(
            this,
            REQUEST_WINDOW_ALARM,
            Intent(ACTION_WINDOW_BOUNDARY).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.ecobee_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.ecobee_channel_description)
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(statusText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_INITIAL_TAB, MainActivity.TAB_ECOBEE)
        }
        val contentIntent = PendingIntent.getActivity(
            this,
            REQUEST_OPEN_ECOBEE_TAB,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_timer)
            .setContentTitle(getString(R.string.ecobee_notification_title))
            .setContentText(statusText)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(contentIntent)
            .build()
    }

    private fun updateNotification(statusText: String) {
        if (!EcobeeBridgeRepository.state.value.isBridgeEnabled) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification(statusText))
    }

    private data class ConfigSnapshot(
        val enabled: Boolean,
        val workerUrl: String,
        val bridgeId: String,
        val hasToken: Boolean,
        val hasPairing: Boolean,
        val scheduleMode: BridgeScheduleMode,
        val windowStart: Int,
        val windowEnd: Int,
        val configVersion: Long,
    )

    companion object {
        private const val TAG = "EcobeeBridgeService"
        private const val CHANNEL_ID = "ecobee_bridge_status"
        private const val NOTIFICATION_ID = 2001

        private const val ACTION_START = "com.example.pauseplay.ecobee.START"
        private const val ACTION_STOP = "com.example.pauseplay.ecobee.STOP"
        private const val ACTION_RECONNECT = "com.example.pauseplay.ecobee.RECONNECT"
        private const val ACTION_WINDOW_BOUNDARY = "com.example.pauseplay.ecobee.WINDOW_BOUNDARY"

        private const val REQUEST_OPEN_ECOBEE_TAB = 201
        private const val REQUEST_WINDOW_ALARM = 202
        private const val COMMAND_WAKELOCK_TIMEOUT_MS = 10_000L

        fun start(context: Context) {
            val intent = Intent(context, EcobeeBridgeService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        fun reconnect(context: Context) {
            if (!EcobeeBridgeRepository.state.value.isBridgeEnabled) return
            val intent = Intent(context, EcobeeBridgeService::class.java).setAction(ACTION_RECONNECT)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val stopIntent = Intent(context, EcobeeBridgeService::class.java)
            context.stopService(stopIntent)
        }
    }
}
