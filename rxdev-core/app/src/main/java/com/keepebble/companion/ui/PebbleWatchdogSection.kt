package com.keepebble.companion.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.keepebble.companion.pebble.PebbleWatchdogUiState
import com.keepebble.core.watchdog.WatchdogConfig
import com.keepebble.core.watchdog.WatchdogRecoveryMode
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PebbleWatchdogSection(
    state: PebbleWatchdogUiState,
    onToggleEnabled: (Boolean) -> Unit,
    onUpdateConfig: ((WatchdogConfig) -> WatchdogConfig) -> Unit,
    onTestSilentWake: () -> Unit,
    onWakePebbleNow: () -> Unit,
    onClearHistory: () -> Unit,
    onRequestBluetoothPerm: () -> Unit,
    onRequestCoreBattery: () -> Unit,
    onOpenPebbleBattery: (String) -> Unit,
    onOpenXiaomiAutostart: () -> Unit,
    onOpenXiaomiOtherPerms: () -> Unit,
    onOpenOverlayPerm: () -> Unit,
    onOpenNotificationAccess: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenPebbleAppInfo: (String) -> Unit,
) {
    val cfg = state.config
    val env = state.env
    var historyExpanded by remember { mutableStateOf(false) }

    val statusColor = when {
        !cfg.enabled -> RxTextSecondary
        state.state.isConnected -> RxActiveGreen
        state.recoveryInProgress -> RxAmber
        state.state.disconnectedSinceMs > 0L -> RxErrorRed
        else -> RxActiveGreen
    }
    val statusBg = when {
        !cfg.enabled -> RxCharcoalElevated
        state.state.isConnected -> RxActiveGreenBg
        state.recoveryInProgress -> RxAmberBg
        state.state.disconnectedSinceMs > 0L -> RxRedContainer
        else -> RxActiveGreenBg
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 1. Auto-Reconnect Watchdog Card
        WatchdogCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Default.Autorenew, contentDescription = null, tint = RxRedBright)
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text("Auto-Reconnect Watchdog", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                        Text(
                            state.statusHeadline,
                            style = MaterialTheme.typography.bodySmall,
                            color = statusColor,
                        )
                    }
                }
                Switch(
                    checked = cfg.enabled,
                    onCheckedChange = onToggleEnabled,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = RxRed,
                    ),
                )
            }

            Spacer(Modifier.height(8.dp))
            Text(
                "Detects disconnects via PebbleKit2, Bluetooth ACL, and Pebble's notification. Tries a silent background wake first, then wakes the Pebble app automatically if needed.",
                style = MaterialTheme.typography.bodySmall,
                color = RxTextSecondary,
            )

            if (state.stats.totalRecoveries > 0 || !state.lastActionNote.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (state.stats.totalRecoveries > 0) {
                        WatchdogPill(
                            label = "${state.stats.totalRecoveries} recoveries (${state.stats.silentRecoveries} silent)",
                            textColor = RxActiveGreen,
                            bgColor = RxActiveGreenBg,
                        )
                    }
                    WatchdogPill(
                        label = if (state.monitoringActive) "Active" else "Idle",
                        textColor = statusColor,
                        bgColor = statusBg,
                    )
                }
                if (!state.lastActionNote.isNullOrBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        state.lastActionNote,
                        style = MaterialTheme.typography.labelSmall,
                        color = RxAmber,
                    )
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = RxBorder)

            // Keep-Warm anti-freeze toggle + interval chips
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Anti-Freeze Keep-Warm Ping", fontWeight = FontWeight.Medium, color = RxTextPrimary)
                    Text(
                        "Lightweight local IPC touch to keep HyperOS from freezing the Pebble app (zero watch radio traffic).",
                        style = MaterialTheme.typography.bodySmall,
                        color = RxTextSecondary,
                    )
                }
                Switch(
                    checked = cfg.keepWarmEnabled,
                    onCheckedChange = { enabled -> onUpdateConfig { it.copy(keepWarmEnabled = enabled) } },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = RxRed,
                    ),
                )
            }

            if (cfg.keepWarmEnabled) {
                Spacer(Modifier.height(6.dp))
                val intervals = listOf(60 to "1m", 180 to "3m", 300 to "5m", 600 to "10m")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    intervals.forEach { (sec, label) ->
                        FilterChip(
                            selected = cfg.keepWarmIntervalSec == sec,
                            onClick = { onUpdateConfig { it.copy(keepWarmIntervalSec = sec) } },
                            label = { Text(label) },
                            colors = watchdogChipColors(),
                        )
                    }
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = RxBorder)

            // Recovery Mode
            Text("Recovery Mode", fontWeight = FontWeight.Medium, color = RxTextPrimary)
            Spacer(Modifier.height(4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val modes = listOf(
                    WatchdogRecoveryMode.SILENT_ONLY to "Silent Only",
                    WatchdogRecoveryMode.SMART_AUTO_LAUNCH to "Smart (Screen Off)",
                    WatchdogRecoveryMode.IMMEDIATE_AUTO_LAUNCH to "Immediate",
                )
                modes.forEach { (mode, label) ->
                    FilterChip(
                        selected = cfg.recoveryMode == mode,
                        onClick = { onUpdateConfig { it.copy(recoveryMode = mode) } },
                        label = { Text(label) },
                        colors = watchdogChipColors(),
                    )
                }
            }
            Text(
                when (cfg.recoveryMode) {
                    WatchdogRecoveryMode.SILENT_ONLY ->
                        "Never pops up the Pebble app; posts a tap-to-open alert if silent wake fails."
                    WatchdogRecoveryMode.SMART_AUTO_LAUNCH ->
                        "Recommended: wakes Pebble immediately when screen is off; if you're using the phone, notifies you and auto-wakes as soon as the screen locks."
                    WatchdogRecoveryMode.IMMEDIATE_AUTO_LAUNCH ->
                        "Always opens the Pebble app right after silent wake fails, even while the screen is on."
                },
                style = MaterialTheme.typography.bodySmall,
                color = RxTextSecondary,
            )

            Spacer(Modifier.height(10.dp))
            Text("Disconnect Grace Period", fontWeight = FontWeight.Medium, color = RxTextPrimary)
            Spacer(Modifier.height(4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(10, 15, 30, 60).forEach { sec ->
                    FilterChip(
                        selected = cfg.gracePeriodSec == sec,
                        onClick = { onUpdateConfig { it.copy(gracePeriodSec = sec) } },
                        label = { Text("${sec}s") },
                        colors = watchdogChipColors(),
                    )
                }
            }

            if (cfg.recoveryMode != WatchdogRecoveryMode.SILENT_ONLY) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Auto-return to background", fontWeight = FontWeight.Medium, color = RxTextPrimary)
                        Text(
                            "Returns Home/Back after waking Pebble (requires Accessibility Service).",
                            style = MaterialTheme.typography.bodySmall,
                            color = RxTextSecondary,
                        )
                    }
                    Switch(
                        checked = cfg.autoReturnToBackground,
                        onCheckedChange = { enabled -> onUpdateConfig { it.copy(autoReturnToBackground = enabled) } },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = RxRed,
                        ),
                    )
                }
            }

            // Target Pebble App Selector
            if (env.installedPebbleApps.size > 1 || env.resolvedPebblePackage != null) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = RxBorder)
                Text("Target Pebble App", fontWeight = FontWeight.Medium, color = RxTextPrimary)
                Spacer(Modifier.height(4.dp))
                if (env.installedPebbleApps.size > 1) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = cfg.targetPebblePackage.isBlank(),
                            onClick = { onUpdateConfig { it.copy(targetPebblePackage = "") } },
                            label = { Text("Auto") },
                            colors = watchdogChipColors(),
                        )
                        env.installedPebbleApps.forEach { app ->
                            FilterChip(
                                selected = cfg.targetPebblePackage == app.packageName,
                                onClick = { onUpdateConfig { it.copy(targetPebblePackage = app.packageName) } },
                                label = { Text(app.label) },
                                colors = watchdogChipColors(),
                            )
                        }
                    }
                } else {
                    Text(
                        "${env.resolvedPebbleLabel ?: "Pebble"} (${env.resolvedPebblePackage})",
                        style = MaterialTheme.typography.bodySmall,
                        color = RxTextSecondary,
                    )
                }
            }

            // Target Bluetooth Watch Selector
            HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = RxBorder)
            Text("Target Watch Bluetooth Device", fontWeight = FontWeight.Medium, color = RxTextPrimary)
            if (!env.hasBluetoothConnectPermission) {
                Spacer(Modifier.height(6.dp))
                OutlinedButton(
                    onClick = onRequestBluetoothPerm,
                    border = BorderStroke(1.dp, RxBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Grant Nearby Devices (Bluetooth) Permission")
                }
            } else {
                Spacer(Modifier.height(4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = cfg.targetWatchBtAddress.isBlank(),
                        onClick = { onUpdateConfig { it.copy(targetWatchBtAddress = "") } },
                        label = { Text("Auto-detect") },
                        colors = watchdogChipColors(),
                    )
                    env.pairedDevices.forEach { dev ->
                        FilterChip(
                            selected = cfg.targetWatchBtAddress.equals(dev.address, ignoreCase = true),
                            onClick = { onUpdateConfig { it.copy(targetWatchBtAddress = dev.address) } },
                            label = { Text(dev.name) },
                            colors = watchdogChipColors(),
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    enabled = !state.manualBusy,
                    onClick = onTestSilentWake,
                    border = BorderStroke(1.dp, RxBorder),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Test Silent Wake")
                }
                Button(
                    enabled = !state.manualBusy && env.resolvedPebblePackage != null,
                    onClick = onWakePebbleNow,
                    colors = ButtonDefaults.buttonColors(containerColor = RxRed, contentColor = Color.White),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Wake Pebble Now")
                }
            }

            if (state.stats.recentEvents.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                TextButton(
                    onClick = { historyExpanded = !historyExpanded },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        "Recent Activity (${state.stats.recentEvents.size})",
                        color = RxTextSecondary,
                    )
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        if (historyExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = null,
                        tint = RxTextSecondary,
                    )
                }
                if (historyExpanded) {
                    val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM) }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        state.stats.recentEvents.forEach { evt ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(RxCharcoalElevated)
                                    .padding(8.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(evt.stage, style = MaterialTheme.typography.labelMedium, color = RxTextPrimary)
                                    Text(fmt.format(Date(evt.timestampMs)), style = MaterialTheme.typography.labelSmall, color = RxTextSecondary)
                                }
                                Text(evt.outcome, style = MaterialTheme.typography.bodySmall, color = RxTextSecondary)
                            }
                        }
                        TextButton(onClick = onClearHistory, modifier = Modifier.align(Alignment.End)) {
                            Text("Clear Log", color = RxRedBright)
                        }
                    }
                }
            }
        }

        // 2. HyperOS 4 / Xiaomi 17 Anti-Disconnect Checklist Card
        WatchdogCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Security, contentDescription = null, tint = RxRedBright)
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        if (env.isXiaomiHyperOs) "HyperOS 4 / Xiaomi 17 Anti-Disconnect Checklist"
                        else "Android Anti-Disconnect Checklist",
                        fontWeight = FontWeight.Bold,
                        color = RxTextPrimary,
                    )
                    Text(
                        "Eliminates most disconnects by stopping the OS from freezing RxDev Core or the Pebble app.",
                        style = MaterialTheme.typography.bodySmall,
                        color = RxTextSecondary,
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            ChecklistRow(
                title = "RxDev Core Battery → Unrestricted",
                badge = if (env.coreBatteryUnrestricted) "OK" else "Set Now",
                ok = env.coreBatteryUnrestricted,
                onClick = onRequestCoreBattery,
            )

            env.resolvedPebblePackage?.let { pebblePkg ->
                ChecklistRow(
                    title = "${env.resolvedPebbleLabel ?: "Pebble App"} Battery → No Restrictions",
                    badge = if (env.pebbleBatteryUnrestricted) "OK" else "Open",
                    ok = env.pebbleBatteryUnrestricted,
                    onClick = { onOpenPebbleBattery(pebblePkg) },
                )
            }

            if (env.isXiaomiHyperOs) {
                ChecklistRow(
                    title = "HyperOS Background Autostart",
                    subtitle = "Enable for both RxDev Core & Pebble app",
                    badge = "Open",
                    ok = null,
                    onClick = onOpenXiaomiAutostart,
                )
                ChecklistRow(
                    title = "HyperOS Background Pop-up Windows",
                    subtitle = "Allow 'Display pop-up windows while running in background'",
                    badge = "Open",
                    ok = null,
                    onClick = onOpenXiaomiOtherPerms,
                )
            }

            ChecklistRow(
                title = "Display Over Other Apps (BAL fallback)",
                badge = if (env.canDrawOverlays) "OK" else "Optional",
                ok = env.canDrawOverlays,
                onClick = onOpenOverlayPerm,
            )

            ChecklistRow(
                title = "Notification Access (Kill Detection)",
                subtitle = "Detects instantly when Pebble's ongoing notification drops",
                badge = if (env.notificationListenerEnabled) "OK" else "Enable",
                ok = env.notificationListenerEnabled,
                onClick = onOpenNotificationAccess,
            )

            ChecklistRow(
                title = "Accessibility Service (Stealth Wake + Auto-Return)",
                subtitle = "Lets RxDev Core launch Pebble cleanly & return Home/Back",
                badge = if (env.accessibilityConnected) "OK" else "Optional",
                ok = env.accessibilityConnected,
                onClick = onOpenAccessibilitySettings,
            )

            env.resolvedPebblePackage?.let { pebblePkg ->
                ChecklistRow(
                    title = "${env.resolvedPebbleLabel ?: "Pebble App"} App Info",
                    subtitle = "Turn OFF 'Pause app activity if unused'",
                    badge = "Open",
                    ok = null,
                    onClick = { onOpenPebbleAppInfo(pebblePkg) },
                )
            }

            Spacer(Modifier.height(6.dp))
            Text(
                "Tip: In HyperOS Recents, long-press the Pebble app card and tap the Lock icon so 'Clear All' never force-stops it. Also check Pebble app settings → Companion Device Manager if drops persist.",
                style = MaterialTheme.typography.bodySmall,
                color = RxTextSecondary,
            )
        }
    }
}

@Composable
private fun ChecklistRow(
    title: String,
    subtitle: String? = null,
    badge: String,
    ok: Boolean?,
    onClick: () -> Unit,
) {
    val (textColor, bgColor) = when (ok) {
        true -> RxActiveGreen to RxActiveGreenBg
        false -> RxAmber to RxAmberBg
        null -> RxTextSecondary to RxCharcoalElevated
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = RxTextPrimary)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = RxTextSecondary)
            }
        }
        TextButton(onClick = onClick) {
            WatchdogPill(label = badge, textColor = textColor, bgColor = bgColor)
        }
    }
}

@Composable
private fun WatchdogCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = RxCharcoal),
        border = BorderStroke(1.dp, RxBorder),
    ) {
        Column(modifier = Modifier.padding(16.dp), content = content)
    }
}

@Composable
private fun WatchdogPill(label: String, textColor: Color, bgColor: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(bgColor)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = textColor)
    }
}

@Composable
private fun watchdogChipColors() = FilterChipDefaults.filterChipColors(
    selectedContainerColor = RxRed,
    selectedLabelColor = Color.White,
    containerColor = RxCharcoalElevated,
    labelColor = RxTextSecondary,
)
