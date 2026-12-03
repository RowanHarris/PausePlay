package com.example.pauseplay.ui

import android.content.res.Configuration
import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.pauseplay.model.ActiveCountdown
import com.example.pauseplay.model.ManualOverride
import com.example.pauseplay.model.SleepTimerPolicy
import com.example.pauseplay.model.SleepTimerUiState
import com.example.pauseplay.model.TimerActivationReason
import com.example.pauseplay.ui.theme.PausePlayTheme
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

data class PermissionsUiState(
    val isNotificationListenerEnabled: Boolean,
    val isPostNotificationsGranted: Boolean,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PausePlayScreen(
    uiState: SleepTimerUiState,
    permissions: PermissionsUiState,
    onToggleTimer: (Boolean) -> Unit,
    onResetOverride: () -> Unit,
    onDurationSelected: (Int) -> Unit,
    onExtendTimer: () -> Unit,
    onStopTimer: () -> Unit,
    onToggleShowNotification: (Boolean) -> Unit,
    onToggleAutoDisarmDaytime: (Boolean) -> Unit,
    onOpenListenerSettings: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    bottomBar: @Composable () -> Unit = {},
    previewNowElapsedMs: Long? = null,
) {
    var nowElapsedMs by remember(previewNowElapsedMs) {
        mutableLongStateOf(previewNowElapsedMs ?: SystemClock.elapsedRealtime())
    }

    LaunchedEffect(uiState.countdown, previewNowElapsedMs) {
        if (previewNowElapsedMs != null) return@LaunchedEffect
        if (uiState.countdown != null) {
            while (true) {
                nowElapsedMs = SystemClock.elapsedRealtime()
                delay(500L)
            }
        }
    }

    val needsListenerAccess = !permissions.isNotificationListenerEnabled
    val needsNotificationPermission = uiState.showNotification && !permissions.isPostNotificationsGranted

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "PausePlay",
                        style = MaterialTheme.typography.headlineMedium,
                    )
                },
                actions = {
                    ServiceStatusBadge(
                        isListenerGranted = permissions.isNotificationListenerEnabled,
                        isServiceConnected = uiState.isServiceConnected,
                        modifier = Modifier.padding(end = 16.dp),
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        bottomBar = bottomBar,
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
            AnimatedVisibility(
                visible = needsListenerAccess || needsNotificationPermission,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                SetupCard(
                    needsListenerAccess = needsListenerAccess,
                    needsNotificationPermission = needsNotificationPermission,
                    onOpenListenerSettings = onOpenListenerSettings,
                    onRequestNotificationPermission = onRequestNotificationPermission,
                )
            }

            BedtimeTimerHeroCard(
                uiState = uiState,
                onToggleTimer = onToggleTimer,
                onResetOverride = onResetOverride,
            )

            AnimatedVisibility(
                visible = uiState.countdown != null,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                uiState.countdown?.let { countdown ->
                    ActiveCountdownCard(
                        countdown = countdown,
                        nowElapsedMs = nowElapsedMs,
                        onExtendTimer = onExtendTimer,
                        onStopTimer = onStopTimer,
                    )
                }
            }

            DurationPickerCard(
                durationMinutes = uiState.durationMinutes,
                onDurationSelected = onDurationSelected,
            )

            BehaviorOptionsCard(
                showNotification = uiState.showNotification,
                autoDisarmDaytimeOverride = uiState.autoDisarmDaytimeOverride,
                onToggleShowNotification = onToggleShowNotification,
                onToggleAutoDisarmDaytime = onToggleAutoDisarmDaytime,
            )

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun ServiceStatusBadge(
    isListenerGranted: Boolean,
    isServiceConnected: Boolean,
    modifier: Modifier = Modifier,
) {
    val (label, containerColor, contentColor) = when {
        !isListenerGranted -> Triple(
            "Setup needed",
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer,
        )
        isServiceConnected -> Triple(
            "Monitoring",
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
        )
        else -> Triple(
            "Connecting…",
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }

    Surface(
        modifier = modifier,
        color = containerColor,
        contentColor = contentColor,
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
private fun SetupCard(
    needsListenerAccess: Boolean,
    needsNotificationPermission: Boolean,
    onOpenListenerSettings: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = PausePlayIcons.Warning,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                )
                Text(
                    text = "Permissions Needed",
                    style = MaterialTheme.typography.titleLarge,
                )
            }

            if (needsListenerAccess) {
                Text(
                    text = "Grant Notification Access so PausePlay can detect active media sessions, pause playback, and track Bedtime / Do Not Disturb mode.",
                    style = MaterialTheme.typography.bodyLarge,
                )
                Button(
                    onClick = onOpenListenerSettings,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text("Enable Notification Access")
                }
            }

            if (needsNotificationPermission) {
                if (needsListenerAccess) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.2f),
                    )
                }
                Text(
                    text = "Allow notifications to display the silent live countdown and quick controls in your shade.",
                    style = MaterialTheme.typography.bodyLarge,
                )
                FilledTonalButton(
                    onClick = onRequestNotificationPermission,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text("Allow Silent Notifications")
                }
            }
        }
    }
}

@Composable
private fun BedtimeTimerHeroCard(
    uiState: SleepTimerUiState,
    onToggleTimer: (Boolean) -> Unit,
    onResetOverride: () -> Unit,
) {
    val cardColor = if (uiState.isTimerEnabled) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val contentColor = if (uiState.isTimerEnabled) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    Card(
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(
            containerColor = cardColor,
            contentColor = contentColor,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Read-only Bedtime / DND status pill
            val badgeBg = if (uiState.isBedtimeActive) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.surfaceContainerHighest
            }
            val badgeFg = if (uiState.isBedtimeActive) {
                MaterialTheme.colorScheme.onPrimary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }

            Surface(
                color = badgeBg,
                contentColor = badgeFg,
                shape = RoundedCornerShape(50),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = if (uiState.isBedtimeActive) {
                            PausePlayIcons.BedtimeMoon
                        } else {
                            PausePlayIcons.DaytimeSun
                        },
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = if (uiState.isBedtimeActive) {
                            "Bedtime / DND Active"
                        } else {
                            "Daytime — Bedtime Off"
                        },
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }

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
                        text = if (uiState.isTimerEnabled) "Sleep Timer On" else "Sleep Timer Off",
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    Text(
                        text = activationReasonDescription(uiState),
                        style = MaterialTheme.typography.bodyLarge,
                        color = contentColor.copy(alpha = 0.85f),
                    )
                }

                Switch(
                    checked = uiState.isTimerEnabled,
                    onCheckedChange = onToggleTimer,
                )
            }

            if (uiState.isTimerEnabled && uiState.countdown == null) {
                Surface(
                    color = contentColor.copy(alpha = 0.1f),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Armed — countdown will begin automatically when media plays.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = contentColor,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            }

            if (uiState.isManuallyOverridden) {
                HorizontalDivider(color = contentColor.copy(alpha = 0.15f))
                OutlinedButton(
                    onClick = onResetOverride,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                ) {
                    Icon(
                        imageVector = PausePlayIcons.Restore,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Restore Bedtime Auto Default")
                }
            }
        }
    }
}

@Composable
private fun ActiveCountdownCard(
    countdown: ActiveCountdown,
    nowElapsedMs: Long,
    onExtendTimer: () -> Unit,
    onStopTimer: () -> Unit,
) {
    val remainingMs = countdown.remainingMs(nowElapsedMs)
    val progress = countdown.progress(nowElapsedMs)

    Card(
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = PausePlayIcons.Timer,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = "Pausing media in",
                    style = MaterialTheme.typography.titleMedium,
                )
            }

            Text(
                text = SleepTimerPolicy.formatCountdown(remainingMs),
                style = MaterialTheme.typography.displayMedium.copy(
                    fontFeatureSettings = "tnum",
                ),
            )

            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(10.dp)
                    .clip(RoundedCornerShape(5.dp)),
                strokeCap = StrokeCap.Round,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(
                    onClick = onExtendTimer,
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp),
                ) {
                    Icon(
                        imageVector = PausePlayIcons.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("+${SleepTimerPolicy.EXTEND_MINUTES} min")
                }

                OutlinedButton(
                    onClick = onStopTimer,
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp),
                ) {
                    Icon(
                        imageVector = PausePlayIcons.Stop,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Turn off")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun DurationPickerCard(
    durationMinutes: Int,
    onDurationSelected: (Int) -> Unit,
) {
    var sliderValue by remember(durationMinutes) {
        mutableFloatStateOf(durationMinutes.toFloat())
    }
    val displayedMinutes = sliderValue.roundToInt()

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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                Text(
                    text = "Timer Duration",
                    style = MaterialTheme.typography.titleLarge,
                )
                Text(
                    text = SleepTimerPolicy.formatDurationMinutes(displayedMinutes),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold,
                )
            }

            // Large, thick, easy-to-grab custom Material 3 Slider
            val minVal = SleepTimerPolicy.MIN_DURATION_MINUTES.toFloat()
            val maxVal = SleepTimerPolicy.MAX_DURATION_MINUTES.toFloat()

            Slider(
                value = sliderValue,
                onValueChange = { sliderValue = it },
                onValueChangeFinished = {
                    onDurationSelected(sliderValue.roundToInt())
                },
                valueRange = minVal..maxVal,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                thumb = {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .shadow(4.dp, CircleShape)
                            .background(MaterialTheme.colorScheme.primary, CircleShape)
                            .border(3.dp, MaterialTheme.colorScheme.onPrimary, CircleShape),
                    )
                },
                track = { sliderState ->
                    val fraction = ((sliderState.value - minVal) / (maxVal - minVal)).coerceIn(0f, 1f)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(14.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(fraction)
                                .height(14.dp)
                                .clip(RoundedCornerShape(7.dp))
                                .background(MaterialTheme.colorScheme.primary),
                        )
                    }
                },
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "${SleepTimerPolicy.MIN_DURATION_MINUTES} min",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "${SleepTimerPolicy.MAX_DURATION_MINUTES} min",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SleepTimerPolicy.DURATION_PRESETS.forEach { preset ->
                    val isSelected = displayedMinutes == preset
                    FilterChip(
                        selected = isSelected,
                        onClick = {
                            sliderValue = preset.toFloat()
                            onDurationSelected(preset)
                        },
                        label = {
                            Text(
                                text = "${preset}m",
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.padding(vertical = 4.dp),
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun BehaviorOptionsCard(
    showNotification: Boolean,
    autoDisarmDaytimeOverride: Boolean,
    onToggleShowNotification: (Boolean) -> Unit,
    onToggleAutoDisarmDaytime: (Boolean) -> Unit,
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
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "Behavior",
                style = MaterialTheme.typography.titleLarge,
            )

            PreferenceSwitchRow(
                title = "Silent countdown notification",
                subtitle = "Shows live countdown & +10 min / Turn off controls in the shade. Never beeps or pops up.",
                checked = showNotification,
                onCheckedChange = onToggleShowNotification,
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            PreferenceSwitchRow(
                title = "Auto-disarm daytime timer",
                subtitle = "If manually enabled during the day, turn off automatically after pausing media once.",
                checked = autoDisarmDaytimeOverride,
                onCheckedChange = onToggleAutoDisarmDaytime,
            )
        }
    }
}

@Composable
private fun PreferenceSwitchRow(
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

private fun activationReasonDescription(uiState: SleepTimerUiState): String =
    when (uiState.activationReason) {
        TimerActivationReason.AUTO_ENABLED_BEDTIME ->
            "Auto-enabled by Bedtime / DND mode"
        TimerActivationReason.AUTO_DISABLED_DAYTIME ->
            "Off during daytime (auto-enables at Bedtime)"
        TimerActivationReason.MANUALLY_ENABLED_DAYTIME ->
            if (uiState.autoDisarmDaytimeOverride) {
                "Manually enabled — turns off after pausing once"
            } else {
                "Manually enabled (daytime override)"
            }
        TimerActivationReason.MANUALLY_DISABLED_BEDTIME ->
            "Manually disabled until Bedtime changes"
    }

@Preview(name = "Bedtime Active + Countdown (Dark)", uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true)
@Composable
private fun PreviewBedtimeActiveCountdown() {
    PausePlayTheme(darkTheme = true, dynamicColor = false) {
        PausePlayScreen(
            uiState = SleepTimerUiState(
                isBedtimeActive = true,
                manualOverride = ManualOverride.NONE,
                durationMinutes = 20,
                isServiceConnected = true,
                isMediaPlaying = true,
                countdown = ActiveCountdown(
                    startElapsedMs = 0L,
                    endElapsedMs = 20 * 60_000L,
                    endWallMs = 20 * 60_000L,
                    totalDurationMs = 20 * 60_000L,
                ),
            ),
            permissions = PermissionsUiState(
                isNotificationListenerEnabled = true,
                isPostNotificationsGranted = true,
            ),
            onToggleTimer = {},
            onResetOverride = {},
            onDurationSelected = {},
            onExtendTimer = {},
            onStopTimer = {},
            onToggleShowNotification = {},
            onToggleAutoDisarmDaytime = {},
            onOpenListenerSettings = {},
            onRequestNotificationPermission = {},
            previewNowElapsedMs = 6 * 60_000L + 18_000L,
        )
    }
}

@Preview(name = "Daytime Off (Light)", uiMode = Configuration.UI_MODE_NIGHT_NO, showBackground = true)
@Composable
private fun PreviewDaytimeOff() {
    PausePlayTheme(darkTheme = false, dynamicColor = false) {
        PausePlayScreen(
            uiState = SleepTimerUiState(
                isBedtimeActive = false,
                manualOverride = ManualOverride.NONE,
                durationMinutes = 30,
                isServiceConnected = true,
            ),
            permissions = PermissionsUiState(
                isNotificationListenerEnabled = true,
                isPostNotificationsGranted = true,
            ),
            onToggleTimer = {},
            onResetOverride = {},
            onDurationSelected = {},
            onExtendTimer = {},
            onStopTimer = {},
            onToggleShowNotification = {},
            onToggleAutoDisarmDaytime = {},
            onOpenListenerSettings = {},
            onRequestNotificationPermission = {},
            previewNowElapsedMs = 0L,
        )
    }
}

@Preview(name = "Daytime Manual Override (Dark)", uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true)
@Composable
private fun PreviewDaytimeOverride() {
    PausePlayTheme(darkTheme = true, dynamicColor = false) {
        PausePlayScreen(
            uiState = SleepTimerUiState(
                isBedtimeActive = false,
                manualOverride = ManualOverride.FORCE_ON,
                durationMinutes = 15,
                isServiceConnected = true,
            ),
            permissions = PermissionsUiState(
                isNotificationListenerEnabled = true,
                isPostNotificationsGranted = true,
            ),
            onToggleTimer = {},
            onResetOverride = {},
            onDurationSelected = {},
            onExtendTimer = {},
            onStopTimer = {},
            onToggleShowNotification = {},
            onToggleAutoDisarmDaytime = {},
            onOpenListenerSettings = {},
            onRequestNotificationPermission = {},
            previewNowElapsedMs = 0L,
        )
    }
}
