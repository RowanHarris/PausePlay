package com.example.pauseplay

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.pauseplay.data.SleepTimerRepository
import com.example.pauseplay.data.TimerCommand
import com.example.pauseplay.model.ActiveCountdown
import com.example.pauseplay.model.PlaybackMonitorLogic
import com.example.pauseplay.model.SleepTimerPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class MediaMonitorService : NotificationListenerService() {

    private val handler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val activeCallbacks = HashMap<MediaSession.Token, MediaController.Callback>()
    private val activeControllers = HashMap<MediaSession.Token, MediaController>()

    private var mediaSessionManager: MediaSessionManager? = null
    private var isSessionsListenerRegistered = false

    private var currentCountdown: ActiveCountdown? = null
    private var isPauseGracePending = false
    private var pauseCooldownUntilElapsedMs = 0L

    private val activeSessionsListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            onActiveSessionsChanged(controllers)
        }

    private val expireRunnable = Runnable {
        onTimerExpired()
    }

    private val pauseGraceRunnable = Runnable {
        isPauseGracePending = false
        if (!isAnyMediaActive()) {
            Log.d(TAG, "Playback remained inactive past grace period; cancelling timer")
            cancelCountdown()
        }
    }

    private val audioFocusFallbackRunnable = Runnable {
        if (isAnyMediaActive()) {
            requestTemporaryAudioFocusFallback()
        }
    }

    private val internalActionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_TIMER_EXPIRED -> {
                    Log.d(TAG, "AlarmManager triggered timer expiration")
                    onTimerExpired()
                }
                ACTION_EXTEND_TIMER -> {
                    val minutes = intent.getIntExtra(EXTRA_EXTEND_MINUTES, SleepTimerPolicy.EXTEND_MINUTES)
                    extendCountdown(minutes)
                }
                ACTION_DISABLE_TIMER -> {
                    SleepTimerRepository.setManualEnabled(false)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "MediaMonitorService onCreate")
        SleepTimerRepository.init(this)
        setupNotificationChannels()

        val filter = IntentFilter().apply {
            addAction(ACTION_TIMER_EXPIRED)
            addAction(ACTION_EXTEND_TIMER)
            addAction(ACTION_DISABLE_TIMER)
        }
        ContextCompat.registerReceiver(
            this,
            internalActionReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        serviceScope.launch {
            SleepTimerRepository.state
                .map { it.isTimerEnabled }
                .distinctUntilChanged()
                .collect {
                    evaluatePlaybackState()
                }
        }

        serviceScope.launch {
            SleepTimerRepository.commands.collect { command ->
                when (command) {
                    is TimerCommand.ExtendMinutes -> extendCountdown(command.minutes)
                    TimerCommand.StopCountdown -> SleepTimerRepository.setManualEnabled(false)
                    is TimerCommand.UpdateRunningDuration -> updateRunningDuration(command.minutes)
                    TimerCommand.RefreshNotification -> refreshNotification()
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        Log.d(TAG, "MediaMonitorService onDestroy")
        serviceScope.cancel()
        runCatching { unregisterReceiver(internalActionReceiver) }
        detachMediaSessions()
        cancelCountdown()
        handler.removeCallbacks(audioFocusFallbackRunnable)
        SleepTimerRepository.setServiceConnected(false)
        SleepTimerRepository.setMediaPlaying(false)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        Log.d(TAG, "MediaMonitorService onListenerConnected")
        SleepTimerRepository.setServiceConnected(true)

        val initialBedtime = SleepTimerPolicy.isInterruptionFilterBedtime(currentInterruptionFilter)
        if (initialBedtime != null) {
            Log.d(TAG, "Initial interruption filter sync: bedtimeActive=$initialBedtime")
            SleepTimerRepository.syncInitialBedtimeState(initialBedtime)
        }

        attachMediaSessions()
        evaluatePlaybackState()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        Log.d(TAG, "MediaMonitorService onListenerDisconnected")
        SleepTimerRepository.setServiceConnected(false)
        SleepTimerRepository.setMediaPlaying(false)
        detachMediaSessions()
        cancelCountdown()
    }

    override fun onInterruptionFilterChanged(interruptionFilter: Int) {
        super.onInterruptionFilterChanged(interruptionFilter)
        val bedtimeActive = SleepTimerPolicy.isInterruptionFilterBedtime(interruptionFilter)
        if (bedtimeActive == null) {
            Log.d(TAG, "Ignoring transient interruption filter: $interruptionFilter")
            return
        }
        Log.d(TAG, "Interruption filter changed ($interruptionFilter): bedtimeActive=$bedtimeActive")
        SleepTimerRepository.onBedtimeModeChanged(bedtimeActive)
    }

    private fun attachMediaSessions() {
        try {
            val manager = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            mediaSessionManager = manager
            val componentName = ComponentName(this, MediaMonitorService::class.java)

            if (isSessionsListenerRegistered) {
                manager.removeOnActiveSessionsChangedListener(activeSessionsListener)
                isSessionsListenerRegistered = false
            }

            onActiveSessionsChanged(manager.getActiveSessions(componentName))
            manager.addOnActiveSessionsChangedListener(activeSessionsListener, componentName, handler)
            isSessionsListenerRegistered = true
        } catch (e: SecurityException) {
            Log.e(TAG, "SecurityException accessing media sessions", e)
        }
    }

    private fun detachMediaSessions() {
        if (isSessionsListenerRegistered) {
            runCatching {
                mediaSessionManager?.removeOnActiveSessionsChangedListener(activeSessionsListener)
            }
            isSessionsListenerRegistered = false
        }
        activeControllers.values.forEach { controller ->
            val callback = activeCallbacks[controller.sessionToken]
            if (callback != null) {
                runCatching { controller.unregisterCallback(callback) }
            }
        }
        activeControllers.clear()
        activeCallbacks.clear()
    }

    private fun onActiveSessionsChanged(controllers: List<MediaController>?) {
        if (controllers == null) return
        val newTokens = controllers.map { it.sessionToken }.toSet()

        val iterator = activeControllers.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key !in newTokens) {
                val callback = activeCallbacks.remove(entry.key)
                if (callback != null) {
                    runCatching { entry.value.unregisterCallback(callback) }
                }
                iterator.remove()
            }
        }

        controllers.forEach { controller ->
            if (!activeControllers.containsKey(controller.sessionToken)) {
                val callback = object : MediaController.Callback() {
                    override fun onPlaybackStateChanged(state: PlaybackState?) {
                        evaluatePlaybackState()
                    }

                    override fun onSessionDestroyed() {
                        activeCallbacks.remove(controller.sessionToken)
                        activeControllers.remove(controller.sessionToken)
                        evaluatePlaybackState()
                    }
                }
                controller.registerCallback(callback, handler)
                activeControllers[controller.sessionToken] = controller
                activeCallbacks[controller.sessionToken] = callback
            }
        }

        evaluatePlaybackState()
    }

    private fun isAnyMediaActive(): Boolean =
        activeControllers.values.any { controller ->
            PlaybackMonitorLogic.isActivePlaybackState(controller.playbackState?.state)
        }

    private fun evaluatePlaybackState() {
        val state = SleepTimerRepository.state.value
        val mediaActive = isAnyMediaActive()
        SleepTimerRepository.setMediaPlaying(mediaActive)

        val decision = PlaybackMonitorLogic.evaluate(
            isTimerEnabled = state.isTimerEnabled,
            isAnyMediaActive = mediaActive,
            isTimerRunning = currentCountdown != null,
            isPauseGracePending = isPauseGracePending,
            nowElapsedMs = SystemClock.elapsedRealtime(),
            pauseCooldownUntilElapsedMs = pauseCooldownUntilElapsedMs,
        )

        when (decision) {
            PlaybackMonitorLogic.Decision.StartTimer -> {
                val durationMs = state.durationMinutes * 60_000L
                Log.d(TAG, "Starting sleep timer for ${state.durationMinutes} min")
                startOrReplaceCountdown(durationMs)
            }
            PlaybackMonitorLogic.Decision.CancelGraceAndKeepRunning -> {
                Log.d(TAG, "Media resumed within grace period; keeping active timer")
                cancelPauseGrace()
            }
            is PlaybackMonitorLogic.Decision.SchedulePauseGrace -> {
                Log.d(TAG, "Media paused; waiting ${decision.delayMs}ms grace before cancelling timer")
                isPauseGracePending = true
                handler.removeCallbacks(pauseGraceRunnable)
                handler.postDelayed(pauseGraceRunnable, decision.delayMs)
            }
            PlaybackMonitorLogic.Decision.CancelImmediately -> {
                Log.d(TAG, "Timer disabled; cancelling active countdown immediately")
                cancelCountdown()
            }
            PlaybackMonitorLogic.Decision.NoOp -> Unit
        }
    }

    private fun startOrReplaceCountdown(durationMs: Long) {
        cancelPauseGrace()
        cancelScheduledExpiration()

        val nowElapsed = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        val countdown = ActiveCountdown(
            startElapsedMs = nowElapsed,
            endElapsedMs = nowElapsed + durationMs,
            endWallMs = nowWall + durationMs,
            totalDurationMs = durationMs,
        )
        currentCountdown = countdown
        SleepTimerRepository.setCountdown(countdown)

        scheduleExpiration(countdown.endElapsedMs, durationMs)
        refreshNotification()
    }

    private fun extendCountdown(extraMinutes: Int) {
        val existing = currentCountdown ?: return
        val extraMs = extraMinutes * 60_000L
        val nowElapsed = SystemClock.elapsedRealtime()
        val remainingMs = existing.remainingMs(nowElapsed) + extraMs
        val nowWall = System.currentTimeMillis()

        val updated = ActiveCountdown(
            startElapsedMs = existing.startElapsedMs,
            endElapsedMs = nowElapsed + remainingMs,
            endWallMs = nowWall + remainingMs,
            totalDurationMs = existing.totalDurationMs + extraMs,
        )
        currentCountdown = updated
        SleepTimerRepository.setCountdown(updated)

        cancelScheduledExpiration()
        scheduleExpiration(updated.endElapsedMs, remainingMs)
        refreshNotification()
        Log.d(TAG, "Extended sleep timer by $extraMinutes min")
    }

    private fun updateRunningDuration(newMinutes: Int) {
        if (currentCountdown == null) return
        Log.d(TAG, "Updating running timer duration to $newMinutes min")
        startOrReplaceCountdown(newMinutes * 60_000L)
    }

    private fun cancelCountdown() {
        cancelPauseGrace()
        cancelScheduledExpiration()
        currentCountdown = null
        SleepTimerRepository.setCountdown(null)
        cancelNotification()
    }

    private fun cancelPauseGrace() {
        isPauseGracePending = false
        handler.removeCallbacks(pauseGraceRunnable)
    }

    private fun scheduleExpiration(endElapsedMs: Long, delayMs: Long) {
        handler.postDelayed(expireRunnable, delayMs.coerceAtLeast(0L))
        val alarmManager = getSystemService(AlarmManager::class.java)
        alarmManager.setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            endElapsedMs,
            createAlarmPendingIntent(),
        )
    }

    private fun cancelScheduledExpiration() {
        handler.removeCallbacks(expireRunnable)
        val alarmManager = getSystemService(AlarmManager::class.java)
        alarmManager.cancel(createAlarmPendingIntent())
    }

    private fun onTimerExpired() {
        if (currentCountdown == null) return
        Log.d(TAG, "Sleep timer expired; pausing active media")
        cancelPauseGrace()
        cancelScheduledExpiration()
        currentCountdown = null
        cancelNotification()

        pauseCooldownUntilElapsedMs =
            SystemClock.elapsedRealtime() + PlaybackMonitorLogic.PAUSE_COOLDOWN_MS

        pauseMedia()
        SleepTimerRepository.onTimerExpired()
    }

    private fun pauseMedia() {
        try {
            val componentName = ComponentName(this, MediaMonitorService::class.java)
            val manager = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            val controllers = manager.getActiveSessions(componentName)
            controllers.forEach { controller ->
                if (PlaybackMonitorLogic.isActivePlaybackState(controller.playbackState?.state)) {
                    Log.d(TAG, "Sending pause to ${controller.packageName}")
                    controller.transportControls.pause()
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error pausing media controllers", e)
        }

        // Fallback: if a player ignores transportControls.pause(), briefly grab audio focus.
        handler.removeCallbacks(audioFocusFallbackRunnable)
        handler.postDelayed(audioFocusFallbackRunnable, 500L)
    }

    private fun requestTemporaryAudioFocusFallback() {
        val audioManager = getSystemService(AudioManager::class.java) ?: return
        val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setAcceptsDelayedFocusGain(false)
            .setOnAudioFocusChangeListener { }
            .build()

        val result = audioManager.requestAudioFocus(focusRequest)
        Log.d(TAG, "Audio focus fallback result=$result")
        handler.postDelayed({
            audioManager.abandonAudioFocusRequest(focusRequest)
        }, 600L)
    }

    private fun setupNotificationChannels() {
        val manager = getSystemService(NotificationManager::class.java)
        // Remove the old IMPORTANCE_HIGH channel so upgraded installs never beep or pop up.
        manager.deleteNotificationChannel(LEGACY_CHANNEL_ID)

        val silentChannel = NotificationChannel(
            CHANNEL_ID_SILENT,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notification_channel_description)
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        }
        manager.createNotificationChannel(silentChannel)
    }

    private fun refreshNotification() {
        val countdown = currentCountdown
        val showNotification = SleepTimerRepository.state.value.showNotification
        if (countdown == null || !showNotification || !canPostNotifications()) {
            cancelNotification()
            return
        }

        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            REQUEST_OPEN_APP,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val extendPendingIntent = PendingIntent.getBroadcast(
            this,
            REQUEST_EXTEND,
            Intent(ACTION_EXTEND_TIMER)
                .setPackage(packageName)
                .putExtra(EXTRA_EXTEND_MINUTES, SleepTimerPolicy.EXTEND_MINUTES),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val disablePendingIntent = PendingIntent.getBroadcast(
            this,
            REQUEST_DISABLE,
            Intent(ACTION_DISABLE_TIMER).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_ID_SILENT)
            .setSmallIcon(R.drawable.ic_notification_timer)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setWhen(countdown.endWallMs)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(contentPendingIntent)
            .addAction(
                0,
                getString(R.string.notification_action_extend),
                extendPendingIntent,
            )
            .addAction(
                0,
                getString(R.string.notification_action_disable),
                disablePendingIntent,
            )
            .build()

        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, notification)
    }

    private fun cancelNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.cancel(NOTIFICATION_ID)
    }

    private fun canPostNotifications(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        }
        return true
    }

    private fun createAlarmPendingIntent(): PendingIntent =
        PendingIntent.getBroadcast(
            this,
            REQUEST_ALARM_EXPIRE,
            Intent(ACTION_TIMER_EXPIRED).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    companion object {
        private const val TAG = "PausePlay"

        private const val LEGACY_CHANNEL_ID = "TimerNotification_High"
        private const val CHANNEL_ID_SILENT = "pauseplay_timer_silent"
        private const val NOTIFICATION_ID = 1

        private const val ACTION_TIMER_EXPIRED = "com.example.pauseplay.internal.TIMER_EXPIRED"
        private const val ACTION_EXTEND_TIMER = "com.example.pauseplay.internal.EXTEND_TIMER"
        private const val ACTION_DISABLE_TIMER = "com.example.pauseplay.internal.DISABLE_TIMER"
        private const val EXTRA_EXTEND_MINUTES = "extra_extend_minutes"

        private const val REQUEST_ALARM_EXPIRE = 100
        private const val REQUEST_OPEN_APP = 101
        private const val REQUEST_EXTEND = 102
        private const val REQUEST_DISABLE = 103
    }
}
