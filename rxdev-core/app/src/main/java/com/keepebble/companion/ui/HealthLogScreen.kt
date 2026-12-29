package com.keepebble.companion.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.keepebble.companion.core.HealthLogUiState
import com.keepebble.companion.core.PebbleModuleSummary
import com.keepebble.core.healthlog.HealthLogProtocol
import com.keepebble.core.launchpad.LaunchpadProtocol
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HealthLogScreen(
    summary: PebbleModuleSummary?,
    state: HealthLogUiState,
    onBack: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onAccentColorChange: (Int) -> Unit,
    onWindowHoursChange: (Int) -> Unit,
    onSensitivityChange: (Int) -> Unit,
    onRestingHrOverrideChange: (Int) -> Unit,
    onBaselineRmssdOverrideChange: (Int) -> Unit,
    onToggleBgWorker: (Boolean) -> Unit,
    onCooldownChange: (Int) -> Unit,
    onPushConfig: () -> Unit,
    onLaunchWatchapp: () -> Unit,
) {
    val s = state.settings
    val chosenAccent = Color(0xFF00AAAA) // Stress Teal signature color
    val chosenAccentFg = Color.White

    var restingSlider by remember(s.restingHrOverride) {
        mutableFloatStateOf(
            (if (s.restingHrOverride == 0) HealthLogProtocol.DEFAULT_RESTING_HR else s.restingHrOverride).toFloat(),
        )
    }
    var rmssdSlider by remember(s.baselineRmssdOverride) {
        mutableFloatStateOf(
            (if (s.baselineRmssdOverride == 0) HealthLogProtocol.DEFAULT_BASELINE_RMSSD else s.baselineRmssdOverride).toFloat(),
        )
    }

    Scaffold(
        containerColor = RxBgDark,
        topBar = {
            Column {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = RxCharcoal,
                        titleContentColor = RxTextPrimary,
                        navigationIconContentColor = RxTextPrimary,
                    ),
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    },
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(chosenAccent),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Icons.Default.Favorite,
                                    contentDescription = null,
                                    tint = chosenAccentFg,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text("HealthLog", fontWeight = FontWeight.Bold)
                                Text(
                                    text = summary?.detailMetric ?: "Watch-first stress & vitals",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = RxTextSecondary,
                                )
                            }
                        }
                    },
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .background(chosenAccent),
                )
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { Spacer(Modifier.height(4.dp)) }

            // Overview & Watch Controls
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = RxCharcoal,
                    border = BorderStroke(1.dp, RxBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Settings Bridge", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                                Text(
                                    text = "All tracking runs standalone on Pebble. Phone only syncs config.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = RxTextSecondary,
                                )
                            }
                            Switch(
                                checked = s.enabled,
                                onCheckedChange = onToggleEnabled,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = chosenAccentFg,
                                    checkedTrackColor = chosenAccent,
                                ),
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = onLaunchWatchapp,
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = chosenAccent,
                                    contentColor = chosenAccentFg,
                                ),
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Open on Watch", fontWeight = FontWeight.Bold)
                            }
                            OutlinedButton(
                                onClick = onPushConfig,
                                modifier = Modifier.weight(1f),
                                border = BorderStroke(1.dp, RxBorder),
                            ) {
                                Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Sync Settings")
                            }
                        }

                        // Watch-reported calibration chips
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            val rhrText = if (state.watchRestingHr > 0) "Rest ${state.watchRestingHr} bpm" else "Rest: auto"
                            val rmssdText = if (state.watchBaselineRmssd > 0) "HRV ${state.watchBaselineRmssd} ms" else "HRV: learning"
                            val stressText = if (state.watchLastStress > 0) "Last ${state.watchLastStress} (${HealthLogProtocol.stressLabel(state.watchLastStress)})" else "Last scan: none"
                            val workerText = if (state.watchWorkerRunning) "Worker: On" else "Worker: Off"
                            for (label in listOf(rhrText, rmssdText, stressText, workerText)) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = RxCharcoalElevated,
                                    border = BorderStroke(1.dp, RxBorder),
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = RxTextSecondary,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        }

                        state.lastStatusNote?.let { note ->
                            Text(
                                text = note,
                                style = MaterialTheme.typography.bodySmall,
                                color = RxActiveGreen,
                            )
                        }
                    }
                }
            }

            // Dedicated Graph Metric Colors
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = RxCharcoal,
                    border = BorderStroke(1.dp, RxBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text("Graph Colors", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                        Text(
                            text = "Each watch graph uses its dedicated signature color for instant readability.",
                            style = MaterialTheme.typography.bodySmall,
                            color = RxTextSecondary,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(
                                Triple("Stress", "Teal", Color(0xFF00AAAA)),
                                Triple("Heart Rate", "Red", Color(0xFFAA0000)),
                                Triple("Activity", "Forest Green", Color(0xFF005500)),
                            ).forEach { (metric, colorName, swatch) ->
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = RxCharcoalElevated,
                                    border = BorderStroke(1.dp, swatch),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(14.dp)
                                                .clip(CircleShape)
                                                .background(swatch),
                                        )
                                        Text(
                                            text = "$metric · $colorName",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = RxTextPrimary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Graph & Stress Engine Settings
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = RxCharcoal,
                    border = BorderStroke(1.dp, RxBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text("Graphs & Stress Scoring", fontWeight = FontWeight.Bold, color = RxTextPrimary)

                        Text("Default Time Window", style = MaterialTheme.typography.bodySmall, color = RxTextSecondary)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            HealthLogProtocol.VALID_WINDOWS_HRS.forEach { hrs ->
                                val sel = s.defaultWindowHours == hrs
                                FilterChip(
                                    selected = sel,
                                    onClick = { onWindowHoursChange(hrs) },
                                    label = { Text(HealthLogProtocol.windowLabel(hrs)) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = chosenAccent,
                                        selectedLabelColor = chosenAccentFg,
                                    ),
                                )
                            }
                        }

                        Text("Stress Sensitivity", style = MaterialTheme.typography.bodySmall, color = RxTextSecondary)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(
                                HealthLogProtocol.SENSITIVITY_CALM to "Calm",
                                HealthLogProtocol.SENSITIVITY_BALANCED to "Balanced",
                                HealthLogProtocol.SENSITIVITY_SENSITIVE to "Sensitive",
                            ).forEach { (lvl, label) ->
                                val sel = s.sensitivity == lvl
                                FilterChip(
                                    selected = sel,
                                    onClick = { onSensitivityChange(lvl) },
                                    label = { Text(label) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = chosenAccent,
                                        selectedLabelColor = chosenAccentFg,
                                    ),
                                )
                            }
                        }

                        HorizontalDivider(color = RxBorder)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Auto-Calibrate Resting HR", fontWeight = FontWeight.SemiBold, color = RxTextPrimary)
                                Text(
                                    text = if (s.restingHrOverride == 0) {
                                        "Uses 15th percentile of stationary HR on watch"
                                    } else {
                                        "Manual override: ${s.restingHrOverride} bpm"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = RxTextSecondary,
                                )
                            }
                            Switch(
                                checked = s.restingHrOverride == 0,
                                onCheckedChange = { auto ->
                                    onRestingHrOverrideChange(
                                        if (auto) 0 else restingSlider.roundToInt(),
                                    )
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = chosenAccentFg,
                                    checkedTrackColor = chosenAccent,
                                ),
                            )
                        }
                        if (s.restingHrOverride != 0) {
                            Slider(
                                value = restingSlider,
                                onValueChange = { restingSlider = it },
                                onValueChangeFinished = { onRestingHrOverrideChange(restingSlider.roundToInt()) },
                                valueRange = HealthLogProtocol.RESTING_HR_MIN.toFloat()..HealthLogProtocol.RESTING_HR_MAX.toFloat(),
                                steps = HealthLogProtocol.RESTING_HR_MAX - HealthLogProtocol.RESTING_HR_MIN - 1,
                                colors = SliderDefaults.colors(thumbColor = chosenAccent, activeTrackColor = chosenAccent),
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Auto-Calibrate HRV Baseline", fontWeight = FontWeight.SemiBold, color = RxTextPrimary)
                                Text(
                                    text = if (s.baselineRmssdOverride == 0) {
                                        "Rolling RMSSD baseline from calm watch scans"
                                    } else {
                                        "Manual override: ${s.baselineRmssdOverride} ms"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = RxTextSecondary,
                                )
                            }
                            Switch(
                                checked = s.baselineRmssdOverride == 0,
                                onCheckedChange = { auto ->
                                    onBaselineRmssdOverrideChange(
                                        if (auto) 0 else rmssdSlider.roundToInt(),
                                    )
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = chosenAccentFg,
                                    checkedTrackColor = chosenAccent,
                                ),
                            )
                        }
                        if (s.baselineRmssdOverride != 0) {
                            Slider(
                                value = rmssdSlider,
                                onValueChange = { rmssdSlider = it },
                                onValueChangeFinished = { onBaselineRmssdOverrideChange(rmssdSlider.roundToInt()) },
                                valueRange = HealthLogProtocol.RMSSD_MIN.toFloat()..HealthLogProtocol.RMSSD_MAX.toFloat(),
                                steps = (HealthLogProtocol.RMSSD_MAX - HealthLogProtocol.RMSSD_MIN) / 5 - 1,
                                colors = SliderDefaults.colors(thumbColor = chosenAccent, activeTrackColor = chosenAccent),
                            )
                        }
                    }
                }
            }

            // Optional Background HRV Worker
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = RxCharcoal,
                    border = BorderStroke(1.dp, RxBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Background HRV Anomaly Worker", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                                Text(
                                    text = "Runs a 60s VitalGauge HRV scan when HR rises while stationary.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = RxTextSecondary,
                                )
                            }
                            Switch(
                                checked = s.bgWorkerEnabled,
                                onCheckedChange = onToggleBgWorker,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = chosenAccentFg,
                                    checkedTrackColor = chosenAccent,
                                ),
                            )
                        }

                        Text("Minimum Scan Cooldown", style = MaterialTheme.typography.bodySmall, color = RxTextSecondary)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            HealthLogProtocol.VALID_COOLDOWNS_MIN.forEach { mins ->
                                val sel = s.hrvScanCooldownMin == mins
                                FilterChip(
                                    selected = sel,
                                    onClick = { onCooldownChange(mins) },
                                    label = { Text("${mins}m") },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = chosenAccent,
                                        selectedLabelColor = chosenAccentFg,
                                    ),
                                )
                            }
                        }

                        Text(
                            text = "Enabled by default so VitalGauge-style background profiling runs continuously and HealthLog opens instantaneously. PebbleOS allows one background worker at a time — toggle off only if another watchapp needs the worker slot.",
                            style = MaterialTheme.typography.bodySmall,
                            color = RxTextSecondary,
                        )
                    }
                }
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}
