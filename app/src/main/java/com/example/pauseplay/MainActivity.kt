package com.example.pauseplay

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.pauseplay.data.SleepTimerRepository
import com.example.pauseplay.model.SleepTimerPolicy
import com.example.pauseplay.ui.PausePlayScreen
import com.example.pauseplay.ui.PermissionsUiState
import com.example.pauseplay.ui.theme.PausePlayTheme

class MainActivity : ComponentActivity() {

    private var permissionsState by mutableStateOf(
        PermissionsUiState(
            isNotificationListenerEnabled = false,
            isPostNotificationsGranted = true,
        ),
    )

    private var hasRequestedNotificationPermission = false

    private val requestNotificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            refreshPermissions()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SleepTimerRepository.init(this)
        enableEdgeToEdge()
        refreshPermissions()

        setContent {
            val uiState by SleepTimerRepository.state.collectAsStateWithLifecycle()

            PausePlayTheme {
                PausePlayScreen(
                    uiState = uiState,
                    permissions = permissionsState,
                    onToggleTimer = { enabled ->
                        SleepTimerRepository.setManualEnabled(enabled)
                    },
                    onResetOverride = {
                        SleepTimerRepository.resetOverride()
                    },
                    onDurationSelected = { minutes ->
                        SleepTimerRepository.setDurationMinutes(minutes)
                    },
                    onExtendTimer = {
                        SleepTimerRepository.requestExtend(SleepTimerPolicy.EXTEND_MINUTES)
                    },
                    onStopTimer = {
                        SleepTimerRepository.requestStopCountdown()
                    },
                    onToggleShowNotification = { show ->
                        SleepTimerRepository.setShowNotification(show)
                    },
                    onToggleAutoDisarmDaytime = { autoDisarm ->
                        SleepTimerRepository.setAutoDisarmDaytimeOverride(autoDisarm)
                    },
                    onOpenListenerSettings = {
                        startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    },
                    onRequestNotificationPermission = {
                        requestOrOpenNotificationPermission()
                    },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions()
        syncBedtimeFallbackIfServiceDisconnected()
    }

    private fun refreshPermissions() {
        val listenerEnabled = NotificationManagerCompat
            .getEnabledListenerPackages(this)
            .contains(packageName)

        val notificationsGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        permissionsState = PermissionsUiState(
            isNotificationListenerEnabled = listenerEnabled,
            isPostNotificationsGranted = notificationsGranted,
        )
    }

    private fun syncBedtimeFallbackIfServiceDisconnected() {
        if (SleepTimerRepository.state.value.isServiceConnected) return
        runCatching {
            val manager = getSystemService(NotificationManager::class.java)
            val bedtimeActive = SleepTimerPolicy.isInterruptionFilterBedtime(
                manager.currentInterruptionFilter,
            )
            if (bedtimeActive != null) {
                SleepTimerRepository.syncInitialBedtimeState(bedtimeActive)
            }
        }
    }

    private fun requestOrOpenNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return

        val shouldShowRationale = shouldShowRequestPermissionRationale(
            Manifest.permission.POST_NOTIFICATIONS,
        )
        if (!hasRequestedNotificationPermission || shouldShowRationale) {
            hasRequestedNotificationPermission = true
            requestNotificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            // User previously denied permanently; open app notification settings directly.
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            }
            startActivity(intent)
        }
    }
}
