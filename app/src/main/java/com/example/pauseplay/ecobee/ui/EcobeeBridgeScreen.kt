package com.example.pauseplay.ecobee.ui

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.pauseplay.ecobee.model.BridgeConnectionStatus
import com.example.pauseplay.ecobee.model.BridgeScheduleMode
import com.example.pauseplay.ecobee.model.EcobeeBridgeUiState
import com.example.pauseplay.ecobee.model.EcobeeScheduleLogic
import com.example.pauseplay.ecobee.model.HomeKitPairingSummary
import com.example.pauseplay.ecobee.model.LastBridgeCommand
import com.example.pauseplay.ui.PausePlayIcons
import com.example.pauseplay.ui.theme.PausePlayTheme
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EcobeeBridgeScreen(
    uiState: EcobeeBridgeUiState,
    isBatteryUnrestricted: Boolean,
    feedbackMessage: String?,
    onClearFeedbackMessage: () -> Unit,
    onToggleBridge: (Boolean) -> Unit,
    onDirectFanOn: () -> Unit,
    onDirectFanOff: () -> Unit,
    onSetScheduleMode: (BridgeScheduleMode) -> Unit,
    onSetActiveWindow: (startMinute: Int, endMinute: Int) -> Unit,
    onToggleAutoStartOnBoot: (Boolean) -> Unit,
    onToggleClearHoldOnOff: (Boolean) -> Unit,
    onRequestBatteryUnrestricted: () -> Unit,
    onSaveWorkerConfig: (baseUrl: String, bridgeId: String, newToken: String?) -> Unit,
    onTestWorkerHealth: () -> Unit,
    onPickPairingFile: () -> Unit,
    onImportPairingJsonText: (String) -> Unit,
    onRediscoverMdns: () -> Unit,
    onClearCredentials: () -> Unit,
    bottomBar: @Composable () -> Unit = {},
) {
    val snackbarHostState = remember { SnackbarHostState() }
    var showPasteDialog by remember { mutableStateOf(false) }
    var showClearConfirmDialog by remember { mutableStateOf(false) }

    LaunchedEffect(feedbackMessage) {
        if (feedbackMessage != null) {
            snackbarHostState.showSnackbar(feedbackMessage)
            onClearFeedbackMessage()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Ecobee Fan",
                        style = MaterialTheme.typography.headlineMedium,
                    )
                },
                actions = {
                    ConnectionStatusBadge(
                        status = uiState.connectionStatus,
                        modifier = Modifier.padding(end = 16.dp),
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        bottomBar = bottomBar,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            BridgeHeroAndFanCard(
                uiState = uiState,
                onToggleBridge = onToggleBridge,
                onDirectFanOn = onDirectFanOn,
                onDirectFanOff = onDirectFanOff,
            )

            ScheduleAndReliabilityCard(
                uiState = uiState,
                isBatteryUnrestricted = isBatteryUnrestricted,
                onSetScheduleMode = onSetScheduleMode,
                onSetActiveWindow = onSetActiveWindow,
                onToggleAutoStartOnBoot = onToggleAutoStartOnBoot,
                onToggleClearHoldOnOff = onToggleClearHoldOnOff,
                onRequestBatteryUnrestricted = onRequestBatteryUnrestricted,
            )

            HomeKitPairingCard(
                pairing = uiState.pairingSummary,
                isBusy = uiState.isExecutingAction,
                onPickPairingFile = onPickPairingFile,
                onOpenPasteDialog = { showPasteDialog = true },
                onRediscoverMdns = onRediscoverMdns,
                onRequestClear = { showClearConfirmDialog = true },
            )

            CloudflareWorkerCard(
                uiState = uiState,
                onSaveWorkerConfig = onSaveWorkerConfig,
                onTestWorkerHealth = onTestWorkerHealth,
            )

            Spacer(modifier = Modifier.height(12.dp))
        }
    }

    if (showPasteDialog) {
        PastePairingJsonDialog(
            onDismiss = { showPasteDialog = false },
            onImport = { jsonText ->
                showPasteDialog = false
                onImportPairingJsonText(jsonText)
            },
        )
    }

    if (showClearConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showClearConfirmDialog = false },
            title = { Text("Clear stored credentials?") },
            text = {
                Text("This removes the saved HomeKit pairing keys and Cloudflare Bearer token from Android Keystore storage.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showClearConfirmDialog = false
                        onClearCredentials()
                    },
                ) {
                    Text("Clear")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirmDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun ConnectionStatusBadge(
    status: BridgeConnectionStatus,
    modifier: Modifier = Modifier,
) {
    val (label, bg, fg) = when (status) {
        BridgeConnectionStatus.CONNECTED -> Triple(
            "Connected",
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
        )
        BridgeConnectionStatus.CONNECTING,
        BridgeConnectionStatus.RECONNECTING,
        -> Triple(
            "Connecting…",
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer,
        )
        BridgeConnectionStatus.STANDBY_OUTSIDE_WINDOW -> Triple(
            "Standby",
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer,
        )
        BridgeConnectionStatus.WAITING_FOR_WIFI -> Triple(
            "No Wi-Fi",
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer,
        )
        BridgeConnectionStatus.AUTH_ERROR -> Triple(
            "Auth error",
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer,
        )
        BridgeConnectionStatus.CONFIG_INCOMPLETE -> Triple(
            "Setup needed",
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer,
        )
        BridgeConnectionStatus.STOPPED -> Triple(
            "Off",
            MaterialTheme.colorScheme.surfaceContainerHighest,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    Surface(
        modifier = modifier,
        color = bg,
        contentColor = fg,
        shape = RoundedCornerShape(50),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun BridgeHeroAndFanCard(
    uiState: EcobeeBridgeUiState,
    onToggleBridge: (Boolean) -> Unit,
    onDirectFanOn: () -> Unit,
    onDirectFanOff: () -> Unit,
) {
    val isConnected = uiState.connectionStatus == BridgeConnectionStatus.CONNECTED
    val cardBg = if (isConnected) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val cardFg = if (isConnected) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    Card(
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(
            containerColor = cardBg,
            contentColor = cardFg,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = if (uiState.isBridgeEnabled) "Watch Bridge On" else "Watch Bridge Off",
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    Text(
                        text = uiState.statusDetail,
                        style = MaterialTheme.typography.bodyLarge,
                        color = cardFg.copy(alpha = 0.85f),
                    )
                }

                Switch(
                    checked = uiState.isBridgeEnabled,
                    onCheckedChange = onToggleBridge,
                )
            }

            HorizontalDivider(color = cardFg.copy(alpha = 0.16f))

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = PausePlayIcons.Fan,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = "Direct Local Fan Control",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (uiState.isExecutingAction) {
                        Spacer(modifier = Modifier.width(4.dp))
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Button(
                        onClick = onDirectFanOn,
                        enabled = uiState.hasPairing && !uiState.isExecutingAction,
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp),
                    ) {
                        Text("Fan ON")
                    }

                    FilledTonalButton(
                        onClick = onDirectFanOff,
                        enabled = uiState.hasPairing && !uiState.isExecutingAction,
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp),
                    ) {
                        Text("Fan OFF")
                    }
                }

                Text(
                    text = if (uiState.hasPairing) {
                        "Sends direct HomeKit HAP-IP commands to ${uiState.pairingSummary?.endpointSummary} over Wi-Fi."
                    } else {
                        "Import .homekit_pairing.json below to enable direct fan control."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = cardFg.copy(alpha = 0.78f),
                )
            }

            uiState.lastCommand?.let { last ->
                LastCommandBanner(
                    command = last,
                    tintColor = cardFg,
                )
            }
        }
    }
}

@Composable
private fun LastCommandBanner(
    command: LastBridgeCommand,
    tintColor: androidx.compose.ui.graphics.Color,
) {
    val timeText = remember(command.timestampMs) {
        Instant.ofEpochMilli(command.timestampMs)
            .atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("HH:mm:ss"))
    }
    val statusPrefix = if (command.ok) "OK" else "FAILED"
    val actionLabel = if (command.action == "fan_on") "Fan ON" else "Fan OFF"

    Surface(
        color = tintColor.copy(alpha = 0.1f),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = "Last: $actionLabel ($statusPrefix • ${command.latencyMs} ms) at $timeText",
                style = MaterialTheme.typography.labelLarge,
                color = tintColor,
            )
            Text(
                text = "${command.source} — ${command.detail}",
                style = MaterialTheme.typography.bodyMedium,
                color = tintColor.copy(alpha = 0.85f),
            )
        }
    }
}

@Composable
private fun ScheduleAndReliabilityCard(
    uiState: EcobeeBridgeUiState,
    isBatteryUnrestricted: Boolean,
    onSetScheduleMode: (BridgeScheduleMode) -> Unit,
    onSetActiveWindow: (startMinute: Int, endMinute: Int) -> Unit,
    onToggleAutoStartOnBoot: (Boolean) -> Unit,
    onToggleClearHoldOnOff: (Boolean) -> Unit,
    onRequestBatteryUnrestricted: () -> Unit,
) {
    var startText by remember(uiState.windowStartMinute) {
        mutableStateOf(EcobeeScheduleLogic.formatMinuteOfDay(uiState.windowStartMinute))
    }
    var endText by remember(uiState.windowEndMinute) {
        mutableStateOf(EcobeeScheduleLogic.formatMinuteOfDay(uiState.windowEndMinute))
    }
    var windowError by remember { mutableStateOf<String?>(null) }

    Card(
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "Schedule & Reliability",
                style = MaterialTheme.typography.titleLarge,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                FilterChip(
                    selected = uiState.scheduleMode == BridgeScheduleMode.ALWAYS_ON,
                    onClick = { onSetScheduleMode(BridgeScheduleMode.ALWAYS_ON) },
                    label = { Text("24/7 on Wi-Fi") },
                )
                FilterChip(
                    selected = uiState.scheduleMode == BridgeScheduleMode.ACTIVE_WINDOW,
                    onClick = { onSetScheduleMode(BridgeScheduleMode.ACTIVE_WINDOW) },
                    label = { Text("Overnight Window") },
                )
            }

            if (uiState.scheduleMode == BridgeScheduleMode.ACTIVE_WINDOW) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = startText,
                        onValueChange = {
                            startText = it
                            windowError = null
                        },
                        label = { Text("Start (HH:MM)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = endText,
                        onValueChange = {
                            endText = it
                            windowError = null
                        },
                        label = { Text("End (HH:MM)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalButton(
                        onClick = {
                            val s = EcobeeScheduleLogic.parseTimeOrNull(startText)
                            val e = EcobeeScheduleLogic.parseTimeOrNull(endText)
                            if (s == null || e == null) {
                                windowError = "Use 24h HH:MM format (e.g. 04:00 and 06:30)"
                            } else {
                                windowError = null
                                onSetActiveWindow(s, e)
                            }
                        },
                        modifier = Modifier.height(52.dp),
                    ) {
                        Text("Apply")
                    }
                }
                if (windowError != null) {
                    Text(
                        text = windowError!!,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                } else {
                    Text(
                        text = "WebSocket stays closed outside ${EcobeeScheduleLogic.formatMinuteOfDay(uiState.windowStartMinute)}–${EcobeeScheduleLogic.formatMinuteOfDay(uiState.windowEndMinute)}.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            BridgeSwitchRow(
                title = "Clear hold on Fan OFF",
                subtitle = "Also writes ecobee clear-hold (iid 48) after returning fan to Auto.",
                checked = uiState.clearHoldOnFanOff,
                onCheckedChange = onToggleClearHoldOnOff,
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            BridgeSwitchRow(
                title = "Auto-start on reboot",
                subtitle = "Restart the Watch Bridge automatically after phone restarts.",
                checked = uiState.autoStartOnBoot,
                onCheckedChange = onToggleAutoStartOnBoot,
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "Battery Optimization",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = if (isBatteryUnrestricted) {
                            "Unrestricted — ready for overnight Doze."
                        } else {
                            "Set to Unrestricted so Doze doesn't delay 4 AM watch pings."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (isBatteryUnrestricted) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        shape = RoundedCornerShape(50),
                    ) {
                        Text(
                            text = "Unrestricted",
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                } else {
                    FilledTonalButton(onClick = onRequestBatteryUnrestricted) {
                        Text("Allow")
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeKitPairingCard(
    pairing: HomeKitPairingSummary?,
    isBusy: Boolean,
    onPickPairingFile: () -> Unit,
    onOpenPasteDialog: () -> Unit,
    onRediscoverMdns: () -> Unit,
    onRequestClear: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = PausePlayIcons.Key,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "HomeKit Pairing (HAP-IP)",
                    style = MaterialTheme.typography.titleLarge,
                )
            }

            if (pairing != null) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "Paired: ${pairing.alias} (${pairing.accessoryPairingId})",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = "Cached LAN endpoint: ${pairing.accessoryIp}:${pairing.accessoryPort}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "Ed25519 keys encrypted via Android Keystore",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            } else {
                Text(
                    text = "Import your .homekit_pairing.json file or paste its contents. Keys stay encrypted on this phone and are excluded from backups.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                FilledTonalButton(
                    onClick = onPickPairingFile,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                ) {
                    Text("Import File")
                }

                OutlinedButton(
                    onClick = onOpenPasteDialog,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                ) {
                    Text("Paste JSON")
                }
            }

            if (pairing != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = onRediscoverMdns,
                        enabled = !isBusy,
                    ) {
                        Icon(
                            imageVector = PausePlayIcons.Wifi,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Re-discover mDNS")
                    }

                    TextButton(onClick = onRequestClear) {
                        Text(
                            text = "Clear Credentials",
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CloudflareWorkerCard(
    uiState: EcobeeBridgeUiState,
    onSaveWorkerConfig: (baseUrl: String, bridgeId: String, newToken: String?) -> Unit,
    onTestWorkerHealth: () -> Unit,
) {
    var workerUrl by remember(uiState.workerBaseUrl) { mutableStateOf(uiState.workerBaseUrl) }
    var bridgeId by remember(uiState.bridgeId) { mutableStateOf(uiState.bridgeId) }
    var tokenInput by remember { mutableStateOf("") }

    Card(
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = "Cloudflare Worker",
                style = MaterialTheme.typography.titleLarge,
            )

            OutlinedTextField(
                value = workerUrl,
                onValueChange = { workerUrl = it },
                label = { Text("Worker Base URL") },
                placeholder = { Text("https://your-worker.workers.dev") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = bridgeId,
                onValueChange = { bridgeId = it },
                label = { Text("Bridge ID") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = tokenInput,
                onValueChange = { tokenInput = it },
                label = {
                    Text(
                        if (uiState.hasToken) {
                            "Bearer Token (saved — enter to replace)"
                        } else {
                            "Bearer Token (WATCH_TOKEN / BRIDGE_TOKEN)"
                        },
                    )
                },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = {
                        onSaveWorkerConfig(
                            workerUrl,
                            bridgeId,
                            tokenInput.takeIf { it.isNotBlank() },
                        )
                        tokenInput = ""
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                ) {
                    Text("Save Config")
                }

                OutlinedButton(
                    onClick = onTestWorkerHealth,
                    enabled = uiState.hasToken && workerUrl.isNotBlank(),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                ) {
                    Text("Test Health")
                }
            }

            uiState.lastHealthCheck?.let { health ->
                Text(
                    text = "Health: $health",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun BridgeSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}

@Composable
private fun PastePairingJsonDialog(
    onDismiss: () -> Unit,
    onImport: (String) -> Unit,
) {
    var text by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Paste .homekit_pairing.json") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text("Pairing JSON") },
                minLines = 6,
                maxLines = 10,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            Button(
                onClick = { onImport(text) },
                enabled = text.isNotBlank(),
            ) {
                Text("Import")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

@Preview(name = "Ecobee Connected (Dark)", uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true)
@Composable
private fun PreviewEcobeeConnected() {
    PausePlayTheme(darkTheme = true, dynamicColor = false) {
        EcobeeBridgeScreen(
            uiState = EcobeeBridgeUiState(
                isBridgeEnabled = true,
                connectionStatus = BridgeConnectionStatus.CONNECTED,
                statusDetail = "Connected (Thermostat • idle)",
                workerBaseUrl = "https://example-bridge.workers.dev",
                hasToken = true,
                pairingSummary = HomeKitPairingSummary(
                    alias = "ecobee",
                    accessoryPairingId = "AA:BB:CC:DD:EE:FF",
                    accessoryIp = "192.0.2.10",
                    accessoryPort = 51826,
                ),
                lastCommand = LastBridgeCommand(
                    id = "abc-123",
                    action = "fan_on",
                    source = "Watch / Worker",
                    replayed = false,
                    ok = true,
                    detail = "homekit:fan_on",
                    timestampMs = 1_764_780_000_000L,
                    latencyMs = 285L,
                ),
            ),
            isBatteryUnrestricted = true,
            feedbackMessage = null,
            onClearFeedbackMessage = {},
            onToggleBridge = {},
            onDirectFanOn = {},
            onDirectFanOff = {},
            onSetScheduleMode = {},
            onSetActiveWindow = { _, _ -> },
            onToggleAutoStartOnBoot = {},
            onToggleClearHoldOnOff = {},
            onRequestBatteryUnrestricted = {},
            onSaveWorkerConfig = { _, _, _ -> },
            onTestWorkerHealth = {},
            onPickPairingFile = {},
            onImportPairingJsonText = {},
            onRediscoverMdns = {},
            onClearCredentials = {},
        )
    }
}
