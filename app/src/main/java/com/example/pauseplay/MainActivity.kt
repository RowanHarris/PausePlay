package com.example.pauseplay

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.example.pauseplay.data.SleepTimerRepository
import com.example.pauseplay.ecobee.data.EcobeeBridgeRepository
import com.example.pauseplay.ecobee.hap.HapDiscovery
import com.example.pauseplay.ecobee.hap.HapIpClient
import com.example.pauseplay.ecobee.model.BridgeProtocol
import com.example.pauseplay.ecobee.model.LastBridgeCommand
import com.example.pauseplay.ecobee.service.EcobeeBridgeService
import com.example.pauseplay.ecobee.service.EcobeeFanScheduler
import com.example.pauseplay.ecobee.ui.EcobeeBridgeScreen
import com.example.pauseplay.ecobee.ws.CloudflareBridgeClient
import com.example.pauseplay.model.SleepTimerPolicy
import com.example.pauseplay.ui.PausePlayIcons
import com.example.pauseplay.ui.PausePlayScreen
import com.example.pauseplay.ui.PermissionsUiState
import com.example.pauseplay.ui.theme.PausePlayTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class MainActivity : ComponentActivity() {

    private var selectedTab by mutableIntStateOf(TAB_SLEEP_TIMER)

    private var permissionsState by mutableStateOf(
        PermissionsUiState(
            isNotificationListenerEnabled = false,
            isPostNotificationsGranted = true,
        ),
    )

    private var isBatteryUnrestricted by mutableStateOf(false)
    private var canScheduleExactAlarms by mutableStateOf(true)
    private var ecobeeFeedbackMessage by mutableStateOf<String?>(null)
    private var hasRequestedNotificationPermission = false

    private val healthClient by lazy {
        CloudflareBridgeClient(
            scope = lifecycleScope,
            onStatusChange = { _, _ -> },
            onWorkerInfo = { _, _ -> },
            onCommand = { false to "unused" },
        )
    }

    private val requestNotificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            refreshPermissions()
        }

    private val pairingFilePickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) {
                importPairingFromUri(uri)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SleepTimerRepository.init(this)
        EcobeeBridgeRepository.init(this)
        enableEdgeToEdge()

        selectedTab = intent?.getIntExtra(EXTRA_INITIAL_TAB, TAB_SLEEP_TIMER) ?: TAB_SLEEP_TIMER
        refreshPermissions()

        setContent {
            val sleepState by SleepTimerRepository.state.collectAsStateWithLifecycle()
            val ecobeeState by EcobeeBridgeRepository.state.collectAsStateWithLifecycle()

            PausePlayTheme {
                val bottomNav: @Composable () -> Unit = {
                    NavigationBar {
                        NavigationBarItem(
                            selected = selectedTab == TAB_SLEEP_TIMER,
                            onClick = { selectedTab = TAB_SLEEP_TIMER },
                            icon = {
                                Icon(
                                    imageVector = PausePlayIcons.BedtimeMoon,
                                    contentDescription = "Sleep Timer",
                                )
                            },
                            label = { Text("Sleep Timer") },
                        )
                        NavigationBarItem(
                            selected = selectedTab == TAB_ECOBEE,
                            onClick = { selectedTab = TAB_ECOBEE },
                            icon = {
                                Icon(
                                    imageVector = PausePlayIcons.Fan,
                                    contentDescription = "Ecobee Fan",
                                )
                            },
                            label = { Text("Ecobee Fan") },
                        )
                    }
                }

                when (selectedTab) {
                    TAB_ECOBEE -> {
                        EcobeeBridgeScreen(
                            uiState = ecobeeState,
                            isBatteryUnrestricted = isBatteryUnrestricted,
                            canScheduleExactAlarms = canScheduleExactAlarms,
                            feedbackMessage = ecobeeFeedbackMessage,
                            onClearFeedbackMessage = { ecobeeFeedbackMessage = null },
                            onToggleBridge = { enabled ->
                                EcobeeBridgeRepository.setBridgeEnabled(enabled)
                                if (enabled) {
                                    EcobeeBridgeService.start(this)
                                } else {
                                    EcobeeBridgeService.stop(this)
                                }
                            },
                            onDirectFanOn = { triggerDirectFanAction(BridgeProtocol.ACTION_FAN_ON) },
                            onDirectFanOff = { triggerDirectFanAction(BridgeProtocol.ACTION_FAN_OFF) },
                            onToggleScheduledFan = { enabled ->
                                EcobeeBridgeRepository.setScheduledFanEnabled(enabled)
                                EcobeeFanScheduler.syncAlarms(this)
                                ecobeeFeedbackMessage = if (enabled) {
                                    "Scheduled daily fan run enabled"
                                } else {
                                    "Scheduled daily fan run disabled"
                                }
                            },
                            onSetScheduledFanWindow = { start, end ->
                                EcobeeBridgeRepository.setScheduledFanWindow(start, end)
                                EcobeeFanScheduler.syncAlarms(this)
                                ecobeeFeedbackMessage = "Updated scheduled fan times"
                            },
                            onRequestExactAlarmPermission = {
                                openExactAlarmSettings()
                            },
                            onSetActiveWindow = { start, end ->
                                EcobeeBridgeRepository.setActiveWindow(start, end)
                                ecobeeFeedbackMessage = "Updated bridge schedule"
                            },
                            onToggleAutoStartOnBoot = { autoStart ->
                                EcobeeBridgeRepository.setAutoStartOnBoot(autoStart)
                            },
                            onToggleClearHoldOnOff = { clearHold ->
                                EcobeeBridgeRepository.setClearHoldOnFanOff(clearHold)
                            },
                            onRequestBatteryUnrestricted = {
                                openBatteryOptimizationSettings()
                            },
                            onSaveWorkerConfig = { baseUrl, bridgeId, newToken ->
                                EcobeeBridgeRepository.saveWorkerConfig(baseUrl, bridgeId, newToken)
                                ecobeeFeedbackMessage = "Saved Cloudflare Worker config"
                                if (EcobeeBridgeRepository.state.value.isBridgeEnabled) {
                                    EcobeeBridgeService.reconnect(this)
                                }
                            },
                            onTestWorkerHealth = { runWorkerHealthCheck() },
                            onPickPairingFile = {
                                pairingFilePickerLauncher.launch(
                                    arrayOf("application/json", "text/plain", "*/*"),
                                )
                            },
                            onImportPairingJsonText = { rawJson ->
                                handlePairingJsonImport(rawJson)
                            },
                            onRediscoverMdns = { runManualMdnsDiscovery() },
                            onClearCredentials = {
                                EcobeeBridgeRepository.clearCredentials()
                                EcobeeFanScheduler.syncAlarms(this)
                                ecobeeFeedbackMessage = "Cleared stored credentials"
                            },
                            bottomBar = bottomNav,
                        )
                    }
                    else -> {
                        PausePlayScreen(
                            uiState = sleepState,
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
                            bottomBar = bottomNav,
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val requestedTab = intent.getIntExtra(EXTRA_INITIAL_TAB, -1)
        if (requestedTab == TAB_SLEEP_TIMER || requestedTab == TAB_ECOBEE) {
            selectedTab = requestedTab
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions()
        syncBedtimeFallbackIfServiceDisconnected()
        if (EcobeeBridgeRepository.state.value.isBridgeEnabled) {
            runCatching { EcobeeBridgeService.start(this) }
        }
        EcobeeFanScheduler.syncAlarms(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) {
            runCatching { healthClient.shutdown() }
        }
    }

    private fun triggerDirectFanAction(action: String) {
        lifecycleScope.launch {
            EcobeeBridgeRepository.setExecutingAction(true)
            try {
                val clearHold = EcobeeBridgeRepository.state.value.clearHoldOnFanOff
                val result = HapIpClient.executeFanAction(
                    context = this@MainActivity,
                    action = action,
                    clearHoldOnOff = clearHold,
                )
                EcobeeBridgeRepository.recordCommandResult(
                    LastBridgeCommand(
                        id = UUID.randomUUID().toString(),
                        action = action,
                        source = "Phone (Direct)",
                        replayed = false,
                        ok = result.ok,
                        detail = "${result.detail} @ ${result.endpointUsed}",
                        timestampMs = System.currentTimeMillis(),
                        latencyMs = result.latencyMs,
                    ),
                )
                val label = if (action == BridgeProtocol.ACTION_FAN_ON) "Fan ON" else "Fan OFF"
                ecobeeFeedbackMessage = if (result.ok) {
                    "$label sent (${result.latencyMs} ms)"
                } else {
                    "$label failed: ${result.detail}"
                }
            } finally {
                EcobeeBridgeRepository.setExecutingAction(false)
            }
        }
    }

    private fun runWorkerHealthCheck() {
        val state = EcobeeBridgeRepository.state.value
        val token = EcobeeBridgeRepository.currentSecrets().workerToken
        if (token.isBlank()) {
            ecobeeFeedbackMessage = "Save your Bearer token first"
            return
        }
        lifecycleScope.launch {
            EcobeeBridgeRepository.setLastHealthCheck("Checking…")
            val result = healthClient.checkHealth(state.workerBaseUrl, token)
            val summary = result.fold(
                onSuccess = { it },
                onFailure = { "Error: ${it.message}" },
            )
            EcobeeBridgeRepository.setLastHealthCheck(summary)
            ecobeeFeedbackMessage = summary
        }
    }

    private fun importPairingFromUri(uri: Uri) {
        lifecycleScope.launch {
            val content = withContext(Dispatchers.IO) {
                runCatching {
                    contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        ?: error("Could not open selected file")
                }
            }
            content.fold(
                onSuccess = { handlePairingJsonImport(it) },
                onFailure = { ecobeeFeedbackMessage = "Read failed: ${it.message}" },
            )
        }
    }

    private fun handlePairingJsonImport(rawJson: String) {
        val result = EcobeeBridgeRepository.importPairingJson(rawJson)
        result.fold(
            onSuccess = { summary ->
                ecobeeFeedbackMessage =
                    "Imported ${summary.alias} (${summary.accessoryIp}:${summary.accessoryPort})"
                EcobeeFanScheduler.syncAlarms(this)
                if (EcobeeBridgeRepository.state.value.isBridgeEnabled) {
                    EcobeeBridgeService.reconnect(this)
                }
            },
            onFailure = { error ->
                ecobeeFeedbackMessage = "Invalid pairing JSON: ${error.message}"
            },
        )
    }

    private fun runManualMdnsDiscovery() {
        val pairing = EcobeeBridgeRepository.currentSecrets().pairing
        if (pairing == null) {
            ecobeeFeedbackMessage = "Import pairing JSON first"
            return
        }
        lifecycleScope.launch {
            EcobeeBridgeRepository.setExecutingAction(true)
            try {
                val found = HapDiscovery.discoverByPairingId(
                    context = this@MainActivity,
                    targetPairingId = pairing.accessoryPairingId,
                    timeoutMs = 5_000L,
                )
                if (found != null) {
                    EcobeeBridgeRepository.updateCachedEndpoint(found.ip, found.port)
                    ecobeeFeedbackMessage = "Discovered ${found.serviceName} at ${found.ip}:${found.port}"
                } else {
                    ecobeeFeedbackMessage = "No matching _hap._tcp accessory found on Wi-Fi"
                }
            } finally {
                EcobeeBridgeRepository.setExecutingAction(false)
            }
        }
    }

    @SuppressLint("BatteryLife")
    private fun openBatteryOptimizationSettings() {
        val requestIntent = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            "package:$packageName".toUri(),
        )
        runCatching {
            startActivity(requestIntent)
        }.onFailure {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun openExactAlarmSettings() {
        val intent = Intent(
            Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
            "package:$packageName".toUri(),
        )
        runCatching { startActivity(intent) }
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

        val powerManager = getSystemService(PowerManager::class.java)
        isBatteryUnrestricted = powerManager?.isIgnoringBatteryOptimizations(packageName) == true

        val alarmManager = getSystemService(AlarmManager::class.java)
        canScheduleExactAlarms = alarmManager?.canScheduleExactAlarms() == true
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
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            }
            startActivity(intent)
        }
    }

    companion object {
        const val EXTRA_INITIAL_TAB = "extra_initial_tab"
        const val TAB_SLEEP_TIMER = 0
        const val TAB_ECOBEE = 1
    }
}
