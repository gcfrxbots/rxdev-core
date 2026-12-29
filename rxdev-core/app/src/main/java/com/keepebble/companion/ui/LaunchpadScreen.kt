package com.keepebble.companion.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import com.keepebble.companion.core.LaunchpadAppOption
import com.keepebble.companion.core.LaunchpadUiState
import com.keepebble.companion.core.PebbleModuleSummary
import com.keepebble.companion.launchpad.AndroidIconLoader
import com.keepebble.companion.launchpad.LaunchpadPreferences
import com.keepebble.companion.launchpad.SavedWatchapp
import com.keepebble.core.launchpad.LaunchpadProtocol
import com.keepebble.core.launchpad.LaunchpadProtocol.LaunchpadSlot
import com.keepebble.core.launchpad.StoreSearchHit
import io.rebble.pebblekit2.model.ConnectedWatch
import io.rebble.pebblekit2.model.Watchapp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private enum class PickerTab(val label: String) {
    MY_APPS("My Apps"),
    STORE("Store"),
    SYSTEM("System"),
    CUSTOM("Custom"),
}

private fun contrastTextColor(bg: Color): Color {
    val lum = 0.299f * bg.red + 0.587f * bg.green + 0.114f * bg.blue
    return if (lum > 0.58f) Color(0xFF0C0910) else Color.White
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LaunchpadScreen(
    summary: PebbleModuleSummary?,
    state: LaunchpadUiState,
    connectedWatch: ConnectedWatch?,
    onBack: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onAccentColorChange: (Int) -> Unit,
    onLaunchDelayChange: (Int) -> Unit,
    onIconSizeChange: (Int) -> Unit,
    onUpdateSlot: (Int, LaunchpadSlot, String, String, Boolean, String) -> Unit,
    onUpdateCategoryName: (Int, String) -> Unit,
    onClearSlot: (Int) -> Unit,
    onResetDefaults: () -> Unit,
    onPushConfig: () -> Unit,
    onLaunchWatchapp: () -> Unit,
    onTestLaunchSlot: (Int) -> Unit,
    onTestLaunchUuid: (String, String) -> Unit,
    onCaptureActiveApp: (ConnectedWatch?) -> Unit,
    onClearCapturedApp: () -> Unit,
    onSetLearnMode: (Boolean) -> Unit,
    onResolveApps: () -> Unit,
    onImportPbwUris: (List<Uri>, Boolean) -> Unit,
    onClearImportedApp: () -> Unit,
    onRemoveSavedApp: (String) -> Unit,
    onStoreQueryChange: (String) -> Unit,
    onClearStoreSearch: () -> Unit,
) {
    var editingSlotIdx by remember { mutableStateOf<Int?>(null) }
    var editingCategoryRow by remember { mutableStateOf<Int?>(null) }
    val chosenAccent = Color(state.resolvedTheme.accentArgb)
    val chosenAccentFg = contrastTextColor(chosenAccent)
    var sliderDelay by remember(state.settings.launchDelayMs) {
        mutableFloatStateOf(state.settings.launchDelayMs.toFloat())
    }
    var sliderIconSize by remember(state.settings.iconSizePct) {
        mutableFloatStateOf(state.settings.iconSizePct.toFloat())
    }

    val multiPbwLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) onImportPbwUris(uris, false)
    }

    val singlePbwLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) onImportPbwUris(listOf(uri), true)
    }

    Scaffold(
        containerColor = RxBgDark,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Launchpad", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                        Text(
                            text = summary?.detailMetric ?: "3-button quick launcher",
                            style = MaterialTheme.typography.bodySmall,
                            color = RxTextSecondary,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = RxTextPrimary,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = RxCharcoal),
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { Spacer(Modifier.height(4.dp)) }

            // Module status & actions
            item {
                LaunchpadCard(borderColor = if (state.settings.enabled) chosenAccent.copy(alpha = 0.7f) else RxBorder) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(chosenAccent.copy(alpha = 0.22f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Default.RocketLaunch, contentDescription = null, tint = chosenAccent)
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Launchpad Bridge", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                                Text(
                                    text = "Press UP/SELECT/DOWN 1–3× (right → left), auto-launches after ${state.settings.launchDelayMs} ms",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = RxTextSecondary,
                                )
                            }
                            Switch(
                                checked = state.settings.enabled,
                                onCheckedChange = onToggleEnabled,
                                colors = SwitchDefaults.colors(
                                    checkedTrackColor = chosenAccent,
                                    checkedThumbColor = chosenAccentFg,
                                ),
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = onLaunchWatchapp,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = chosenAccent,
                                    contentColor = chosenAccentFg,
                                ),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Open on Watch", maxLines = 1)
                            }
                            OutlinedButton(
                                onClick = onPushConfig,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Push Sync", maxLines = 1)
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

            // Launch delay slider (250ms - 1500ms, 50ms steps)
            item {
                LaunchpadCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val previewMs = LaunchpadProtocol.clampLaunchDelayMs(sliderDelay.roundToInt())
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "LAUNCH DELAY",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = chosenAccent,
                            )
                            Text(
                                text = "$previewMs ms",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = RxTextPrimary,
                            )
                        }
                        Text(
                            text = "How long Launchpad waits after your last button press before swooshing into the app.",
                            style = MaterialTheme.typography.bodySmall,
                            color = RxTextSecondary,
                        )
                        Slider(
                            value = sliderDelay,
                            onValueChange = { sliderDelay = it },
                            onValueChangeFinished = {
                                onLaunchDelayChange(LaunchpadProtocol.clampLaunchDelayMs(sliderDelay.roundToInt()))
                            },
                            valueRange = LaunchpadProtocol.LAUNCH_DELAY_MIN_MS.toFloat()..LaunchpadProtocol.LAUNCH_DELAY_MAX_MS.toFloat(),
                            steps = ((LaunchpadProtocol.LAUNCH_DELAY_MAX_MS - LaunchpadProtocol.LAUNCH_DELAY_MIN_MS) / LaunchpadProtocol.LAUNCH_DELAY_STEP_MS) - 1,
                            colors = SliderDefaults.colors(
                                thumbColor = chosenAccent,
                                activeTrackColor = chosenAccent,
                                inactiveTrackColor = RxBorder,
                            ),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("${LaunchpadProtocol.LAUNCH_DELAY_MIN_MS} ms", style = MaterialTheme.typography.labelSmall, color = RxTextSecondary)
                            Text("Default 500 ms", style = MaterialTheme.typography.labelSmall, color = RxTextSecondary)
                            Text("${LaunchpadProtocol.LAUNCH_DELAY_MAX_MS} ms", style = MaterialTheme.typography.labelSmall, color = RxTextSecondary)
                        }
                    }
                }
            }

            // Icon size slider (75% - 150%, 5% steps)
            item {
                LaunchpadCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val previewPct = LaunchpadProtocol.clampIconSizePct(sliderIconSize.roundToInt())
                        val previewDp = (26f * (previewPct / 100f)).dp
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "ICON SIZE",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = chosenAccent,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier.size(40.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    LaunchpadPreviewIcon(
                                        iconId = LaunchpadProtocol.ICON_DIAMOND,
                                        size = previewDp,
                                        stroke = RxTextPrimary,
                                        accent = chosenAccent,
                                    )
                                }
                                Text(
                                    text = "$previewPct%",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = RxTextPrimary,
                                )
                            }
                        }
                        Text(
                            text = "Adjust how big app icons appear on your Pebble Launchpad grid.",
                            style = MaterialTheme.typography.bodySmall,
                            color = RxTextSecondary,
                        )
                        Slider(
                            value = sliderIconSize,
                            onValueChange = { sliderIconSize = it },
                            onValueChangeFinished = {
                                onIconSizeChange(LaunchpadProtocol.clampIconSizePct(sliderIconSize.roundToInt()))
                            },
                            valueRange = LaunchpadProtocol.ICON_SIZE_MIN_PCT.toFloat()..LaunchpadProtocol.ICON_SIZE_MAX_PCT.toFloat(),
                            steps = ((LaunchpadProtocol.ICON_SIZE_MAX_PCT - LaunchpadProtocol.ICON_SIZE_MIN_PCT) / LaunchpadProtocol.ICON_SIZE_STEP_PCT) - 1,
                            colors = SliderDefaults.colors(
                                thumbColor = chosenAccent,
                                activeTrackColor = chosenAccent,
                                inactiveTrackColor = RxBorder,
                            ),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("${LaunchpadProtocol.ICON_SIZE_MIN_PCT}%", style = MaterialTheme.typography.labelSmall, color = RxTextSecondary)
                            Text("Default ${LaunchpadProtocol.ICON_SIZE_DEFAULT_PCT}%", style = MaterialTheme.typography.labelSmall, color = RxTextSecondary)
                            Text("${LaunchpadProtocol.ICON_SIZE_MAX_PCT}%", style = MaterialTheme.typography.labelSmall, color = RxTextSecondary)
                        }
                    }
                }
            }

            // Accent Color Picker (keeps RxDev / Clairvoyance parchment + obsidian theme)
            item {
                LaunchpadCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "ACCENT COLOR",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = chosenAccent,
                        )
                        Text(
                            text = "PebbleOS doesn't expose your watch's Settings theme color to apps — pick your accent below to replace RxDev red (try Orange or Pebble Orange!).",
                            style = MaterialTheme.typography.bodySmall,
                            color = RxTextSecondary,
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            LaunchpadProtocol.ACCENT_PRESETS.chunked(4).forEach { rowPresets ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    rowPresets.forEach { preset ->
                                        val swatchColor = Color(preset.argb)
                                        val isSelected = state.settings.accentColor8 == preset.color8
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = if (isSelected) swatchColor.copy(alpha = 0.22f) else RxBgDark,
                                            border = BorderStroke(
                                                width = if (isSelected) 2.dp else 1.dp,
                                                color = if (isSelected) swatchColor else RxBorder,
                                            ),
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(RoundedCornerShape(10.dp))
                                                .clickable { onAccentColorChange(preset.color8) },
                                        ) {
                                            Column(
                                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(28.dp)
                                                        .clip(CircleShape)
                                                        .background(swatchColor)
                                                        .border(
                                                            width = if (isSelected) 2.dp else 1.dp,
                                                            color = if (isSelected) Color.White else RxBorder,
                                                            shape = CircleShape,
                                                        ),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    if (isSelected) {
                                                        Icon(
                                                            imageVector = Icons.Default.Check,
                                                            contentDescription = preset.name,
                                                            tint = contrastTextColor(swatchColor),
                                                            modifier = Modifier.size(16.dp),
                                                        )
                                                    }
                                                }
                                                Text(
                                                    text = preset.name,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = if (isSelected) RxTextPrimary else RxTextSecondary,
                                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    textAlign = TextAlign.Center,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ThemeSwatch("BG", Color(state.resolvedTheme.bgArgb))
                            ThemeSwatch("Ink", Color(state.resolvedTheme.fgArgb))
                            ThemeSwatch("Accent", chosenAccent)
                            Spacer(Modifier.weight(1f))
                            Text(
                                text = "Parchment · ${state.resolvedTheme.label}",
                                style = MaterialTheme.typography.labelSmall,
                                color = RxTextSecondary,
                            )
                        }
                    }
                }
            }

            // 3 Button Row Cards (UP, SELECT, DOWN — 3 slots each, right-to-left)
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "BUTTON SLOTS (9 APPS)",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = chosenAccent,
                        )
                        Text(
                            text = "Right → Left (1× is closest to the watch button)",
                            style = MaterialTheme.typography.labelSmall,
                            color = RxTextSecondary,
                        )
                    }
                    TextButton(onClick = onResetDefaults) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Reset Defaults")
                    }
                }
            }

            val rowLabels = listOf("UP Button (Top)", "SELECT Button (Middle)", "DOWN Button (Bottom)")
            items(3) { row ->
                val base = row * 3
                val categoryName = state.settings.categoryNames.getOrElse(row) { "" }
                LaunchpadCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { editingCategoryRow = row }
                                .padding(vertical = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = categoryName.ifBlank { "No category label" },
                                    fontWeight = FontWeight.Bold,
                                    color = if (categoryName.isNotBlank()) RxTextPrimary else RxTextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = rowLabels[row],
                                    style = MaterialTheme.typography.labelSmall,
                                    color = RxTextSecondary,
                                )
                            }
                            TextButton(onClick = { editingCategoryRow = row }) {
                                Icon(
                                    imageVector = Icons.Default.Edit,
                                    contentDescription = "Edit category name",
                                    tint = chosenAccent,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text("Rename", color = chosenAccent)
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // Right-to-left: left side shows 3×, middle 2×, rightmost 1× next to physical button
                            for (col in 2 downTo 0) {
                                val slotIdx = base + col
                                val slot = state.settings.slots.getOrNull(slotIdx) ?: LaunchpadSlot()
                                SlotTile(
                                    pressLabel = "${col + 1}×",
                                    slot = slot,
                                    accentColor = chosenAccent,
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        onClearCapturedApp()
                                        onClearImportedApp()
                                        onClearStoreSearch()
                                        editingSlotIdx = slotIdx
                                    },
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .width(6.dp)
                                    .height(52.dp)
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(chosenAccent),
                            )
                        }
                    }
                }
            }

            // Watchapp Library (installed & third-party apps)
            item {
                LaunchpadCard(
                    borderColor = if (state.learnModeActive) RxRedBright else RxBorder,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "WATCHAPP LIBRARY (INSTALLED & THIRD-PARTY)",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = RxRedBright,
                        )
                        Text(
                            text = "PebbleKit only reports the currently open watchapp, so installed third-party apps can be learned automatically as you open them on your watch, imported from .pbw files, or searched in the Pebble & Rebble App Store inside any slot.",
                            style = MaterialTheme.typography.bodySmall,
                            color = RxTextSecondary,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (state.learnModeActive) {
                                Button(
                                    onClick = { onSetLearnMode(false) },
                                    colors = ButtonDefaults.buttonColors(containerColor = RxRed, contentColor = Color.White),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Default.Watch, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Stop Learning", maxLines = 1)
                                }
                            } else {
                                OutlinedButton(
                                    onClick = { onSetLearnMode(true) },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Default.Watch, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Learn from Watch", maxLines = 1)
                                }
                            }
                            OutlinedButton(
                                onClick = { multiPbwLauncher.launch(arrayOf("*/*")) },
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Default.FileUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Import .pbw", maxLines = 1)
                            }
                        }

                        if (state.learnModeActive) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = chosenAccent.copy(alpha = 0.2f),
                                border = BorderStroke(1.dp, chosenAccent),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = chosenAccent,
                                    )
                                    Text(
                                        text = if (state.lastLearnedName != null) {
                                            "Listening up to 5 min even if you switch apps or lock your phone — open any app on your Pebble (${state.learnedCount} learned, last: ${state.lastLearnedName})"
                                        } else {
                                            "Listening up to 5 min even if you switch apps or lock your phone — open any app on your Pebble (${state.learnedCount} learned)"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = RxTextPrimary,
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(
                                onClick = onResolveApps,
                                enabled = !state.resolvingApps,
                            ) {
                                if (state.resolvingApps) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(14.dp),
                                        strokeWidth = 2.dp,
                                        color = chosenAccent,
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text("Resolving...")
                                } else {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Resolve Names & Icons")
                                }
                            }
                        }

                        if (state.settings.savedApps.isEmpty()) {
                            Text(
                                text = "No third-party apps saved yet. Open apps on your Pebble while RxDev Core is open, tap Learn from Watch, or import a .pbw file.",
                                style = MaterialTheme.typography.bodySmall,
                                color = RxTextSecondary,
                            )
                        } else {
                            HorizontalDivider(color = RxBorder)
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                state.settings.savedApps.forEach { app ->
                                    SavedAppLibraryRow(
                                        app = app,
                                        accentColor = Color(state.resolvedTheme.accentArgb),
                                        onRemove = { onRemoveSavedApp(app.uuid) },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    editingSlotIdx?.let { slotIdx ->
        val existing = state.settings.slots.getOrNull(slotIdx) ?: LaunchpadSlot()
        val rowName = when (slotIdx / 3) {
            0 -> "UP"
            1 -> "SELECT"
            else -> "DOWN"
        }
        EditSlotDialog(
            title = "$rowName Button · Press ${(slotIdx % 3) + 1}×",
            initial = existing,
            state = state,
            accentColor = Color(state.resolvedTheme.accentArgb),
            canCapture = connectedWatch != null,
            onCapture = { onCaptureActiveApp(connectedWatch) },
            onImportSinglePbw = { singlePbwLauncher.launch(arrayOf("*/*")) },
            onClearImportedApp = onClearImportedApp,
            onStoreQueryChange = onStoreQueryChange,
            onTestLaunchUuid = onTestLaunchUuid,
            onClear = {
                onClearSlot(slotIdx)
                onClearCapturedApp()
                onClearImportedApp()
                onClearStoreSearch()
                editingSlotIdx = null
            },
            onDismiss = {
                onClearCapturedApp()
                onClearImportedApp()
                onClearStoreSearch()
                editingSlotIdx = null
            },
            onSave = { updated, source, author, isWatchface, iconUrl ->
                onUpdateSlot(slotIdx, updated, source, author, isWatchface, iconUrl)
                onClearCapturedApp()
                onClearImportedApp()
                onClearStoreSearch()
                editingSlotIdx = null
            },
        )
    }

    editingCategoryRow?.let { row ->
        val buttonTitle = when (row) {
            0 -> "UP Button Category"
            1 -> "SELECT Button Category"
            else -> "DOWN Button Category"
        }
        EditCategoryDialog(
            title = buttonTitle,
            initialName = state.settings.categoryNames.getOrElse(row) { "" },
            accentColor = chosenAccent,
            onDismiss = { editingCategoryRow = null },
            onSave = { updated ->
                onUpdateCategoryName(row, updated)
                editingCategoryRow = null
            },
        )
    }
}

@Composable
private fun EditCategoryDialog(
    title: String,
    initialName: String,
    accentColor: Color,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var draft by remember(initialName) { mutableStateOf(initialName) }
    val byteCount = draft.toByteArray(Charsets.UTF_8).size

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = RxCharcoal,
        titleContentColor = RxTextPrimary,
        textContentColor = RxTextPrimary,
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { next ->
                        if (next.toByteArray(Charsets.UTF_8).size <= LaunchpadProtocol.MAX_CATEGORY_BYTES) {
                            draft = next
                        }
                    },
                    label = { Text("Category Name") },
                    placeholder = { Text("e.g. RxDev, Daily, Tools") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "$byteCount/${LaunchpadProtocol.MAX_CATEGORY_BYTES} bytes · shown at top of this row on watch (clear to hide label)",
                    style = MaterialTheme.typography.bodySmall,
                    color = RxTextSecondary,
                )
            }
        },
        dismissButton = {
            Row {
                if (draft.isNotEmpty()) {
                    TextButton(onClick = { onSave("") }) {
                        Text("Clear", color = RxErrorRed)
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text("Cancel", color = RxTextSecondary)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(draft) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = accentColor,
                    contentColor = contrastTextColor(accentColor),
                ),
            ) {
                Text("Save")
            }
        },
    )
}

@Composable
private fun SavedAppLibraryRow(
    app: SavedWatchapp,
    accentColor: Color,
    onRemove: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = RxBgDark,
        border = BorderStroke(1.dp, RxBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SlotOrAppIcon(
                iconId = app.iconId,
                customIconBase64 = app.customIconBase64,
                size = 24.dp,
                stroke = RxTextPrimary,
                accent = accentColor,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = app.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = RxTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val badge = sourceLabel(app.source) + if (app.isWatchface) " · Watchface" else ""
                val detail = if (app.author.isNotBlank()) "$badge · ${app.author}" else badge
                Text(
                    text = detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = RxTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                onClick = onRemove,
                modifier = Modifier.size(28.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Remove ${app.name}",
                    tint = RxTextSecondary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

private fun sourceLabel(source: String): String = when (source) {
    SavedWatchapp.SOURCE_WATCH -> "On Watch"
    SavedWatchapp.SOURCE_PBW -> ".pbw"
    SavedWatchapp.SOURCE_STORE -> "Store"
    else -> "Custom"
}

@Composable
private fun LaunchpadCard(
    modifier: Modifier = Modifier,
    borderColor: Color = RxBorder,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = RxCharcoal,
        border = BorderStroke(1.dp, borderColor),
        content = content,
    )
}

@Composable
private fun ThemeSwatch(label: String, color: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(color)
                .border(1.dp, RxBorder, CircleShape),
        )
        Text(label, style = MaterialTheme.typography.labelSmall, color = RxTextSecondary)
    }
}

@Composable
private fun SlotTile(
    pressLabel: String,
    slot: LaunchpadSlot,
    accentColor: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = if (slot.isConfigured) RxCharcoalElevated else RxBgDark,
        border = BorderStroke(1.dp, if (slot.isConfigured) accentColor.copy(alpha = 0.65f) else RxBorder),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = pressLabel,
                style = MaterialTheme.typography.labelSmall,
                color = if (slot.isConfigured) accentColor else RxTextSecondary,
                fontWeight = FontWeight.Bold,
            )
            if (slot.isConfigured) {
                SlotOrAppIcon(
                    iconId = slot.iconId,
                    customIconBase64 = slot.customIconBase64,
                    size = 28.dp,
                    stroke = RxTextPrimary,
                    accent = accentColor,
                )
                Text(
                    text = slot.name,
                    style = MaterialTheme.typography.bodySmall,
                    color = RxTextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                Box(
                    modifier = Modifier.size(28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Empty slot", tint = RxTextSecondary)
                }
                Text(
                    text = "Empty",
                    style = MaterialTheme.typography.bodySmall,
                    color = RxTextSecondary,
                    maxLines = 1,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditSlotDialog(
    title: String,
    initial: LaunchpadSlot,
    state: LaunchpadUiState,
    accentColor: Color,
    canCapture: Boolean,
    onCapture: () -> Unit,
    onImportSinglePbw: () -> Unit,
    onClearImportedApp: () -> Unit,
    onStoreQueryChange: (String) -> Unit,
    onTestLaunchUuid: (String, String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (LaunchpadSlot, String, String, Boolean, String) -> Unit,
) {
    var activeTab by remember { mutableStateOf(PickerTab.MY_APPS) }
    var name by remember(initial) { mutableStateOf(initial.name) }
    var uuid by remember(initial) { mutableStateOf(initial.uuid) }
    var iconId by remember(initial) { mutableIntStateOf(initial.iconId.coerceIn(0, LaunchpadProtocol.ICON_COUNT - 1)) }
    var availableAppIconB64 by remember(initial) {
        mutableStateOf(
            initial.customIconBase64
                ?: state.settings.savedApps.firstOrNull { it.uuid.equals(initial.uuid, ignoreCase = true) }?.customIconBase64,
        )
    }
    var useAppIcon by remember(initial) { mutableStateOf(!initial.customIconBase64.isNullOrBlank()) }
    var selectedIconUrl by remember(initial) { mutableStateOf("") }
    var selectedSource by remember(initial) { mutableStateOf(SavedWatchapp.SOURCE_CUSTOM) }
    var selectedAuthor by remember(initial) { mutableStateOf("") }
    var selectedWatchface by remember(initial) { mutableStateOf(false) }

    val capturedApp = state.capturedApp
    LaunchedEffect(capturedApp) {
        if (capturedApp != null) {
            val capturedUuid = capturedApp.id.toString().lowercase()
            val savedMatch = state.settings.savedApps.firstOrNull { it.uuid.equals(capturedUuid, ignoreCase = true) }
            val capturedName = capturedApp.name.orEmpty().trim()
            val resolvedName = capturedName
                .ifBlank { LaunchpadProtocol.KNOWN_SYSTEM_NAMES[capturedUuid].orEmpty() }
                .ifBlank { savedMatch?.name.orEmpty() }
                .ifBlank { "App ${capturedUuid.take(8)}" }
            name = resolvedName.take(LaunchpadProtocol.MAX_NAME_BYTES)
            uuid = capturedUuid
            selectedSource = SavedWatchapp.SOURCE_WATCH
            selectedAuthor = savedMatch?.author.orEmpty()
            selectedWatchface = capturedApp.type == Watchapp.Type.WATCHFACE
            iconId = LaunchpadProtocol.suggestIconId(resolvedName, "", selectedWatchface)
            availableAppIconB64 = savedMatch?.customIconBase64
            selectedIconUrl = savedMatch?.iconUrl.orEmpty()
            useAppIcon = !availableAppIconB64.isNullOrBlank()
        }
    }

    val importedApp = state.importedApp
    LaunchedEffect(importedApp) {
        if (importedApp != null) {
            name = importedApp.name.take(LaunchpadProtocol.MAX_NAME_BYTES)
            uuid = importedApp.uuid.lowercase()
            iconId = importedApp.iconId.coerceIn(0, LaunchpadProtocol.ICON_COUNT - 1)
            availableAppIconB64 = importedApp.customIconBase64
            selectedIconUrl = importedApp.iconUrl
            useAppIcon = !importedApp.customIconBase64.isNullOrBlank()
            selectedSource = SavedWatchapp.SOURCE_PBW
            selectedAuthor = importedApp.author
            selectedWatchface = importedApp.isWatchface
            onClearImportedApp()
        }
    }

    val isLaunchableUuid = LaunchpadProtocol.isValidLaunchableUuid(uuid)

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = RxCharcoal,
        titleContentColor = RxTextPrimary,
        textContentColor = RxTextPrimary,
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    PickerTab.entries.forEach { tab ->
                        FilterChip(
                            selected = activeTab == tab,
                            onClick = { activeTab = tab },
                            label = { Text(tab.label, maxLines = 1) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = RxRedContainer,
                                selectedLabelColor = RxTextPrimary,
                            ),
                        )
                    }
                }

                when (activeTab) {
                    PickerTab.MY_APPS -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = onCapture,
                                enabled = canCapture && !state.capturingActiveApp,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(
                                    text = if (state.capturingActiveApp) "Reading..." else "Capture Open",
                                    maxLines = 1,
                                )
                            }
                            OutlinedButton(
                                onClick = onImportSinglePbw,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Import .pbw", maxLines = 1)
                            }
                        }

                        Text(
                            text = "On Your Watch & Saved",
                            style = MaterialTheme.typography.labelMedium,
                            color = RxRedBright,
                            fontWeight = FontWeight.Bold,
                        )
                        if (state.settings.savedApps.isEmpty()) {
                            Text(
                                text = "Open any app on your Pebble or import a .pbw file to see it here.",
                                style = MaterialTheme.typography.bodySmall,
                                color = RxTextSecondary,
                            )
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                state.settings.savedApps.forEach { app ->
                                    val badge = sourceLabel(app.source) + if (app.isWatchface) " · Face" else ""
                                    val sub = if (app.author.isNotBlank()) app.author else app.uuid.take(13)
                                    PickerAppRow(
                                        name = app.name,
                                        subtitle = sub,
                                        badge = badge,
                                        iconId = app.iconId,
                                        customIconBase64 = app.customIconBase64,
                                        accentColor = accentColor,
                                        selected = uuid.equals(app.uuid, ignoreCase = true),
                                        onClick = {
                                            name = app.name.take(LaunchpadProtocol.MAX_NAME_BYTES)
                                            uuid = app.uuid.lowercase()
                                            iconId = app.iconId.coerceIn(0, LaunchpadProtocol.ICON_COUNT - 1)
                                            availableAppIconB64 = app.customIconBase64
                                            selectedIconUrl = app.iconUrl
                                            useAppIcon = !app.customIconBase64.isNullOrBlank()
                                            selectedSource = app.source
                                            selectedAuthor = app.author
                                            selectedWatchface = app.isWatchface
                                        },
                                    )
                                }
                            }
                        }

                        Text(
                            text = "RxDev Apps",
                            style = MaterialTheme.typography.labelMedium,
                            color = RxRedBright,
                            fontWeight = FontWeight.Bold,
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            state.rxdevApps.forEach { opt ->
                                RxDevOptionRow(
                                    opt = opt,
                                    accentColor = accentColor,
                                    selected = uuid.equals(opt.uuid, ignoreCase = true),
                                    onClick = {
                                        name = opt.name.take(LaunchpadProtocol.MAX_NAME_BYTES)
                                        uuid = opt.uuid.lowercase()
                                        iconId = opt.iconId.coerceIn(0, LaunchpadProtocol.ICON_COUNT - 1)
                                        availableAppIconB64 = opt.customIconBase64
                                        selectedIconUrl = ""
                                        useAppIcon = !opt.customIconBase64.isNullOrBlank()
                                        selectedSource = SavedWatchapp.SOURCE_CUSTOM
                                        selectedAuthor = "RxDev"
                                        selectedWatchface = opt.isWatchface
                                    },
                                )
                            }
                        }
                    }

                    PickerTab.STORE -> {
                        OutlinedTextField(
                            value = state.storeQuery,
                            onValueChange = onStoreQueryChange,
                            label = { Text("Search Pebble & Rebble Store") },
                            placeholder = { Text("e.g. Timer+, Snowy, Battery...") },
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (state.storeSearching) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = RxRedBright,
                                )
                                Text("Searching Pebble & Rebble stores...", style = MaterialTheme.typography.bodySmall, color = RxTextSecondary)
                            }
                        }
                        state.storeError?.let { err ->
                            Text(err, style = MaterialTheme.typography.bodySmall, color = RxErrorRed)
                        }
                        if (state.storeResults.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                state.storeResults.forEach { hit ->
                                    StoreResultRow(
                                        hit = hit,
                                        accentColor = accentColor,
                                        selected = uuid.equals(hit.uuid, ignoreCase = true),
                                        onClick = {
                                            name = hit.title.take(LaunchpadProtocol.MAX_NAME_BYTES)
                                            uuid = hit.uuid.lowercase()
                                            iconId = hit.suggestedIconId.coerceIn(0, LaunchpadProtocol.ICON_COUNT - 1)
                                            val savedMatch = state.settings.savedApps.firstOrNull {
                                                it.uuid.equals(hit.uuid, ignoreCase = true)
                                            }
                                            availableAppIconB64 = savedMatch?.customIconBase64
                                            selectedIconUrl = hit.iconUrl
                                            useAppIcon = !availableAppIconB64.isNullOrBlank() || hit.iconUrl.isNotBlank()
                                            selectedSource = SavedWatchapp.SOURCE_STORE
                                            selectedAuthor = hit.author
                                            selectedWatchface = hit.isWatchface
                                        },
                                    )
                                }
                            }
                        } else if (!state.storeSearching && state.storeError == null && state.storeQuery.trim().length < 2) {
                            Text(
                                text = "Type at least 2 characters to search public Pebble and Rebble third-party watchapps & watchfaces.",
                                style = MaterialTheme.typography.bodySmall,
                                color = RxTextSecondary,
                            )
                        }
                    }

                    PickerTab.SYSTEM -> {
                        listOf("System Apps", "Quick Toggles").forEach { cat ->
                            Text(
                                text = cat,
                                style = MaterialTheme.typography.labelMedium,
                                color = RxRedBright,
                                fontWeight = FontWeight.Bold,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                LaunchpadProtocol.PRESETS.filter { it.category == cat }.forEach { preset ->
                                    FilterChip(
                                        selected = uuid.equals(preset.uuid, ignoreCase = true),
                                        onClick = {
                                            name = preset.name.take(LaunchpadProtocol.MAX_NAME_BYTES)
                                            uuid = preset.uuid.lowercase()
                                            iconId = preset.iconId
                                            availableAppIconB64 = null
                                            selectedIconUrl = ""
                                            useAppIcon = false
                                            selectedSource = SavedWatchapp.SOURCE_CUSTOM
                                            selectedAuthor = "PebbleOS"
                                            selectedWatchface = false
                                        },
                                        label = { Text(preset.name, maxLines = 1) },
                                    )
                                }
                            }
                        }
                    }

                    PickerTab.CUSTOM -> {
                        OutlinedTextField(
                            value = uuid,
                            onValueChange = {
                                uuid = it.trim()
                                selectedSource = SavedWatchapp.SOURCE_CUSTOM
                            },
                            label = { Text("Watchapp UUID") },
                            placeholder = { Text("xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        val helperText = when {
                            uuid.isBlank() -> "Enter a 36-character Pebble watchapp or watchface UUID."
                            uuid.equals(LaunchpadProtocol.WATCHAPP_UUID.toString(), ignoreCase = true) ->
                                "Cannot launch Launchpad from inside itself."
                            uuid.equals(LaunchpadProtocol.ZERO_UUID.toString(), ignoreCase = true) ->
                                "Zero UUID is reserved by PebbleOS."
                            isLaunchableUuid -> "Valid watchapp UUID"
                            else -> "Invalid UUID format (expected 36 characters)."
                        }
                        Text(
                            text = helperText,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isLaunchableUuid) RxActiveGreen else if (uuid.isBlank()) RxTextSecondary else RxErrorRed,
                        )
                    }
                }

                HorizontalDivider(color = RxBorder)

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(LaunchpadProtocol.MAX_NAME_BYTES) },
                    label = { Text("Display Name (max ${LaunchpadProtocol.MAX_NAME_BYTES})") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (activeTab != PickerTab.CUSTOM && uuid.isNotBlank()) {
                    Text(
                        text = "UUID: ${uuid.lowercase()}",
                        style = MaterialTheme.typography.labelSmall,
                        color = RxTextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Text("Icon", style = MaterialTheme.typography.labelMedium, color = accentColor, fontWeight = FontWeight.Bold)
                if (!availableAppIconB64.isNullOrBlank() || selectedIconUrl.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (useAppIcon) accentColor.copy(alpha = 0.22f) else RxBgDark,
                        border = BorderStroke(1.dp, if (useAppIcon) accentColor else RxBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { useAppIcon = true },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SlotOrAppIcon(
                                iconId = iconId,
                                customIconBase64 = availableAppIconB64,
                                size = 24.dp,
                                stroke = RxTextPrimary,
                                accent = accentColor,
                            )
                            Text(
                                text = if (!availableAppIconB64.isNullOrBlank()) {
                                    "Use Built-In App Icon"
                                } else {
                                    "Fetch Built-In Icon on Save"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = RxTextPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            if (useAppIcon) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "Selected",
                                    tint = accentColor,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
                Text(
                    text = "Pre-Made Icons (${LaunchpadProtocol.ICON_COUNT})",
                    style = MaterialTheme.typography.labelMedium,
                    color = accentColor,
                    fontWeight = FontWeight.Bold,
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val cols = 4
                    val rows = (LaunchpadProtocol.ICON_COUNT + cols - 1) / cols
                    for (r in 0 until rows) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            for (c in 0 until cols) {
                                val id = r * cols + c
                                if (id >= LaunchpadProtocol.ICON_COUNT) {
                                    Spacer(Modifier.weight(1f))
                                } else {
                                    val sel = !useAppIcon && iconId == id
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (sel) accentColor.copy(alpha = 0.22f) else RxBgDark)
                                            .border(1.dp, if (sel) accentColor else RxBorder, RoundedCornerShape(8.dp))
                                            .clickable {
                                                useAppIcon = false
                                                iconId = id
                                            }
                                            .padding(vertical = 6.dp, horizontal = 2.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        LaunchpadPreviewIcon(
                                            iconId = id,
                                            size = 24.dp,
                                            stroke = RxTextPrimary,
                                            accent = if (sel) accentColor else accentColor.copy(alpha = 0.85f),
                                        )
                                        Text(
                                            text = LaunchpadProtocol.ICON_LABELS.getOrElse(id) { "" },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (sel) RxTextPrimary else RxTextSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                TextButton(
                    onClick = { onTestLaunchUuid(name, uuid) },
                    enabled = isLaunchableUuid,
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Test Launch on Watch")
                }
            }
        },
        dismissButton = {
            Row {
                if (initial.isConfigured) {
                    TextButton(onClick = onClear) {
                        Text("Clear", color = RxErrorRed)
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text("Cancel", color = RxTextSecondary)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val chosenB64 = if (useAppIcon) availableAppIconB64 else null
                    val chosenUrl = if (useAppIcon) selectedIconUrl else ""
                    onSave(
                        LaunchpadSlot(
                            name = name,
                            uuid = uuid.lowercase(),
                            iconId = iconId,
                            customIconBase64 = chosenB64,
                            preferVectorIcon = !useAppIcon,
                        ),
                        selectedSource,
                        selectedAuthor,
                        selectedWatchface,
                        chosenUrl,
                    )
                },
                enabled = name.isNotBlank() && isLaunchableUuid,
                colors = ButtonDefaults.buttonColors(
                    containerColor = accentColor,
                    contentColor = contrastTextColor(accentColor),
                ),
            ) {
                Text("Save")
            }
        },
    )
}

@Composable
private fun RxDevOptionRow(
    opt: LaunchpadAppOption,
    accentColor: Color,
    selected: Boolean,
    onClick: () -> Unit,
) {
    PickerAppRow(
        name = opt.name,
        subtitle = opt.subtitle,
        badge = opt.badge,
        iconId = opt.iconId,
        customIconBase64 = opt.customIconBase64,
        accentColor = accentColor,
        selected = selected,
        onClick = onClick,
    )
}

@Composable
private fun StoreResultRow(
    hit: StoreSearchHit,
    accentColor: Color,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val details = buildList {
        if (hit.author.isNotBlank()) add(hit.author)
        if (hit.category.isNotBlank()) add(hit.category)
    }.joinToString(" · ")
    val badge = if (hit.isWatchface) "${hit.storeLabel} · Watchface" else hit.storeLabel
    PickerAppRow(
        name = hit.title,
        subtitle = details.ifBlank { hit.uuid.take(13) },
        badge = badge,
        iconId = hit.suggestedIconId,
        accentColor = accentColor,
        selected = selected,
        onClick = onClick,
    )
}

@Composable
private fun PickerAppRow(
    name: String,
    subtitle: String,
    badge: String?,
    iconId: Int,
    accentColor: Color,
    selected: Boolean,
    customIconBase64: String? = null,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) accentColor.copy(alpha = 0.2f) else RxBgDark,
        border = BorderStroke(1.dp, if (selected) accentColor else RxBorder),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SlotOrAppIcon(
                iconId = iconId,
                customIconBase64 = customIconBase64,
                size = 24.dp,
                stroke = RxTextPrimary,
                accent = if (selected) accentColor else accentColor.copy(alpha = 0.85f),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = RxTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = RxTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!badge.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = RxCharcoalElevated,
                    border = BorderStroke(1.dp, RxBorder),
                ) {
                    Text(
                        text = badge,
                        style = MaterialTheme.typography.labelSmall,
                        color = RxTextSecondary,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        maxLines = 1,
                    )
                }
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = "Selected",
                    tint = RxRedBright,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun SlotOrAppIcon(
    iconId: Int,
    customIconBase64: String?,
    size: Dp,
    stroke: Color,
    accent: Color,
) {
    val bmp = remember(customIconBase64) {
        AndroidIconLoader.decodeCustomIconBitmap(customIconBase64)
    }
    if (bmp != null) {
        Image(
            bitmap = bmp,
            contentDescription = null,
            modifier = Modifier.size(size),
            contentScale = ContentScale.Fit,
            filterQuality = FilterQuality.None,
        )
    } else {
        LaunchpadPreviewIcon(
            iconId = iconId,
            size = size,
            stroke = stroke,
            accent = accent,
        )
    }
}

@Composable
private fun LaunchpadPreviewIcon(
    iconId: Int,
    size: Dp,
    stroke: Color,
    accent: Color,
) {
    Canvas(modifier = Modifier.size(size)) {
        val cx = this.size.width / 2f
        val cy = this.size.height / 2f
        val r = this.size.minDimension * 0.42f
        val sw = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
        when (iconId) {
            LaunchpadProtocol.ICON_ROCKET -> {
                val p = Path().apply {
                    moveTo(cx, cy - r)
                    lineTo(cx + r * 0.55f, cy + r * 0.45f)
                    lineTo(cx - r * 0.55f, cy + r * 0.45f)
                    close()
                }
                drawPath(p, accent)
                drawPath(p, stroke, style = sw)
                drawCircle(stroke, radius = r * 0.16f, center = Offset(cx, cy - r * 0.15f))
            }
            LaunchpadProtocol.ICON_NOTES -> {
                drawRoundRect(stroke, Offset(cx - r * 0.7f, cy - r * 0.85f), Size(r * 1.4f, r * 1.7f), CornerRadius(3f), style = sw)
                drawLine(accent, Offset(cx - r * 0.35f, cy - r * 0.25f), Offset(cx + r * 0.4f, cy - r * 0.25f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                drawLine(stroke, Offset(cx - r * 0.35f, cy + r * 0.15f), Offset(cx + r * 0.4f, cy + r * 0.15f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                drawLine(stroke, Offset(cx - r * 0.35f, cy + r * 0.5f), Offset(cx + r * 0.2f, cy + r * 0.5f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            }
            LaunchpadProtocol.ICON_CAMERA -> {
                drawRoundRect(stroke, Offset(cx - r * 0.85f, cy - r * 0.55f), Size(r * 1.7f, r * 1.2f), CornerRadius(4f), style = sw)
                drawCircle(accent, radius = r * 0.38f, center = Offset(cx, cy + r * 0.05f))
                drawCircle(stroke, radius = r * 0.38f, center = Offset(cx, cy + r * 0.05f), style = sw)
            }
            LaunchpadProtocol.ICON_COMPASS -> {
                drawCircle(stroke, radius = r * 0.85f, center = Offset(cx, cy), style = sw)
                val up = Path().apply {
                    moveTo(cx, cy - r * 0.65f); lineTo(cx + r * 0.25f, cy); lineTo(cx - r * 0.25f, cy); close()
                }
                val dn = Path().apply {
                    moveTo(cx, cy + r * 0.65f); lineTo(cx + r * 0.25f, cy); lineTo(cx - r * 0.25f, cy); close()
                }
                drawPath(up, accent)
                drawPath(dn, stroke, style = sw)
            }
            LaunchpadProtocol.ICON_MUSIC -> {
                drawCircle(stroke, radius = r * 0.28f, center = Offset(cx - r * 0.38f, cy + r * 0.45f))
                drawCircle(stroke, radius = r * 0.28f, center = Offset(cx + r * 0.38f, cy + r * 0.25f))
                drawLine(stroke, Offset(cx - r * 0.16f, cy + r * 0.45f), Offset(cx - r * 0.16f, cy - r * 0.65f), strokeWidth = 2.dp.toPx())
                drawLine(stroke, Offset(cx + r * 0.6f, cy + r * 0.25f), Offset(cx + r * 0.6f, cy - r * 0.8f), strokeWidth = 2.dp.toPx())
                drawLine(accent, Offset(cx - r * 0.16f, cy - r * 0.65f), Offset(cx + r * 0.6f, cy - r * 0.8f), strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
            }
            LaunchpadProtocol.ICON_ALARM -> {
                drawCircle(accent, radius = r * 0.26f, center = Offset(cx - r * 0.55f, cy - r * 0.6f))
                drawCircle(accent, radius = r * 0.26f, center = Offset(cx + r * 0.55f, cy - r * 0.6f))
                drawCircle(stroke, radius = r * 0.72f, center = Offset(cx, cy), style = sw)
                drawLine(stroke, Offset(cx, cy), Offset(cx, cy - r * 0.42f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                drawLine(stroke, Offset(cx, cy), Offset(cx + r * 0.35f, cy + r * 0.1f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            }
            LaunchpadProtocol.ICON_BELL -> {
                val p = Path().apply {
                    moveTo(cx, cy - r * 0.8f); lineTo(cx + r * 0.55f, cy - r * 0.1f); lineTo(cx + r * 0.75f, cy + r * 0.45f)
                    lineTo(cx - r * 0.75f, cy + r * 0.45f); lineTo(cx - r * 0.55f, cy - r * 0.1f); close()
                }
                drawPath(p, stroke, style = sw)
                drawCircle(accent, radius = r * 0.22f, center = Offset(cx, cy + r * 0.62f))
            }
            LaunchpadProtocol.ICON_GEAR -> {
                drawCircle(stroke, radius = r * 0.65f, center = Offset(cx, cy), style = sw)
                drawCircle(accent, radius = r * 0.28f, center = Offset(cx, cy))
                for (i in 0 until 8) {
                    val a = i * PI / 4.0
                    drawLine(
                        stroke,
                        Offset(cx + (cos(a) * r * 0.65f).toFloat(), cy + (sin(a) * r * 0.65f).toFloat()),
                        Offset(cx + (cos(a) * r * 0.92f).toFloat(), cy + (sin(a) * r * 0.92f).toFloat()),
                        strokeWidth = 2.2.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }
            }
            LaunchpadProtocol.ICON_SUN -> {
                drawCircle(accent, radius = r * 0.46f, center = Offset(cx, cy))
                drawCircle(stroke, radius = r * 0.46f, center = Offset(cx, cy), style = sw)
                for (i in 0 until 8) {
                    val a = i * PI / 4.0
                    drawLine(
                        accent,
                        Offset(cx + (cos(a) * r * 0.66f).toFloat(), cy + (sin(a) * r * 0.66f).toFloat()),
                        Offset(cx + (cos(a) * r * 0.95f).toFloat(), cy + (sin(a) * r * 0.95f).toFloat()),
                        strokeWidth = 2.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }
            }
            LaunchpadProtocol.ICON_HEART -> {
                drawCircle(accent, radius = r * 0.36f, center = Offset(cx - r * 0.32f, cy - r * 0.2f))
                drawCircle(accent, radius = r * 0.36f, center = Offset(cx + r * 0.32f, cy - r * 0.2f))
                val tri = Path().apply {
                    moveTo(cx - r * 0.66f, cy - r * 0.02f); lineTo(cx + r * 0.66f, cy - r * 0.02f); lineTo(cx, cy + r * 0.72f); close()
                }
                drawPath(tri, accent)
            }
            LaunchpadProtocol.ICON_BOLT -> {
                val p = Path().apply {
                    moveTo(cx + r * 0.15f, cy - r * 0.85f); lineTo(cx - r * 0.55f, cy + r * 0.1f)
                    lineTo(cx, cy + r * 0.1f); lineTo(cx - r * 0.15f, cy + r * 0.85f)
                    lineTo(cx + r * 0.55f, cy - r * 0.12f); lineTo(cx, cy - r * 0.12f); close()
                }
                drawPath(p, accent)
                drawPath(p, stroke, style = sw)
            }
            LaunchpadProtocol.ICON_CALENDAR -> {
                drawRoundRect(stroke, Offset(cx - r * 0.78f, cy - r * 0.68f), Size(r * 1.56f, r * 1.44f), CornerRadius(3f), style = sw)
                drawRect(accent, Offset(cx - r * 0.78f, cy - r * 0.68f), Size(r * 1.56f, r * 0.42f))
            }
            LaunchpadProtocol.ICON_CHAT -> {
                drawRoundRect(stroke, Offset(cx - r * 0.8f, cy - r * 0.65f), Size(r * 1.6f, r * 1.15f), CornerRadius(6f), style = sw)
                drawCircle(accent, radius = r * 0.12f, center = Offset(cx - r * 0.35f, cy - r * 0.08f))
                drawCircle(accent, radius = r * 0.12f, center = Offset(cx, cy - r * 0.08f))
                drawCircle(accent, radius = r * 0.12f, center = Offset(cx + r * 0.35f, cy - r * 0.08f))
            }
            LaunchpadProtocol.ICON_WATCH -> {
                drawRoundRect(accent, Offset(cx - r * 0.32f, cy - r * 0.9f), Size(r * 0.64f, r * 1.8f), CornerRadius(2f))
                drawRoundRect(stroke, Offset(cx - r * 0.58f, cy - r * 0.58f), Size(r * 1.16f, r * 1.16f), CornerRadius(6f), style = sw)
            }
            LaunchpadProtocol.ICON_MOON -> {
                drawCircle(accent, radius = r * 0.72f, center = Offset(cx - r * 0.08f, cy))
                drawCircle(RxCharcoal, radius = r * 0.58f, center = Offset(cx + r * 0.25f, cy - r * 0.22f))
            }
            LaunchpadProtocol.ICON_TIMER -> {
                drawRoundRect(accent, Offset(cx - r * 0.26f, cy - r * 0.9f), Size(r * 0.52f, r * 0.22f), CornerRadius(2f))
                drawCircle(stroke, radius = r * 0.72f, center = Offset(cx, cy + r * 0.08f), style = sw)
                drawLine(accent, Offset(cx, cy + r * 0.08f), Offset(cx + r * 0.42f, cy - r * 0.22f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            }
            LaunchpadProtocol.ICON_HOME -> {
                drawRoundRect(stroke, Offset(cx - r * 0.58f, cy - r * 0.05f), Size(r * 1.16f, r * 0.85f), CornerRadius(2f), style = sw)
                val roof = Path().apply {
                    moveTo(cx, cy - r * 0.82f); lineTo(cx + r * 0.85f, cy - r * 0.04f); lineTo(cx - r * 0.85f, cy - r * 0.04f); close()
                }
                drawPath(roof, accent)
                drawPath(roof, stroke, style = sw)
                drawRoundRect(accent, Offset(cx - r * 0.18f, cy + r * 0.3f), Size(r * 0.36f, r * 0.5f), CornerRadius(2f))
            }
            LaunchpadProtocol.ICON_PIN -> {
                val tail = Path().apply {
                    moveTo(cx - r * 0.52f, cy + r * 0.06f); lineTo(cx + r * 0.52f, cy + r * 0.06f); lineTo(cx, cy + r * 0.86f); close()
                }
                drawPath(tail, accent)
                drawCircle(accent, radius = r * 0.56f, center = Offset(cx, cy - r * 0.16f))
                drawCircle(stroke, radius = r * 0.56f, center = Offset(cx, cy - r * 0.16f), style = sw)
                drawCircle(RxCharcoal, radius = r * 0.24f, center = Offset(cx, cy - r * 0.16f))
            }
            LaunchpadProtocol.ICON_CAR -> {
                val cab = Path().apply {
                    moveTo(cx - r * 0.52f, cy - r * 0.04f); lineTo(cx - r * 0.36f, cy - r * 0.56f)
                    lineTo(cx + r * 0.36f, cy - r * 0.56f); lineTo(cx + r * 0.52f, cy - r * 0.04f); close()
                }
                drawPath(cab, stroke, style = sw)
                drawRoundRect(stroke, Offset(cx - r * 0.68f, cy + r * 0.36f), Size(r * 0.32f, r * 0.32f), CornerRadius(2f))
                drawRoundRect(stroke, Offset(cx + r * 0.36f, cy + r * 0.36f), Size(r * 0.32f, r * 0.32f), CornerRadius(2f))
                drawRoundRect(accent, Offset(cx - r * 0.78f, cy - r * 0.08f), Size(r * 1.56f, r * 0.52f), CornerRadius(4f))
                drawRoundRect(stroke, Offset(cx - r * 0.78f, cy - r * 0.08f), Size(r * 1.56f, r * 0.52f), CornerRadius(4f), style = sw)
                drawCircle(stroke, radius = r * 0.14f, center = Offset(cx - r * 0.44f, cy + r * 0.18f))
                drawCircle(stroke, radius = r * 0.14f, center = Offset(cx + r * 0.44f, cy + r * 0.18f))
            }
            LaunchpadProtocol.ICON_BULB -> {
                val bcy = cy - r * 0.18f
                drawLine(accent, Offset(cx, bcy - r * 0.78f), Offset(cx, bcy - r * 0.98f), strokeWidth = 1.6.dp.toPx(), cap = StrokeCap.Round)
                drawLine(accent, Offset(cx - r * 0.78f, bcy), Offset(cx - r * 0.98f, bcy), strokeWidth = 1.6.dp.toPx(), cap = StrokeCap.Round)
                drawLine(accent, Offset(cx + r * 0.78f, bcy), Offset(cx + r * 0.98f, bcy), strokeWidth = 1.6.dp.toPx(), cap = StrokeCap.Round)
                drawCircle(stroke, radius = r * 0.52f, center = Offset(cx, bcy), style = sw)
                val fx = r * 0.18f
                val fyTop = bcy - r * 0.02f
                val fyMid = bcy + r * 0.18f
                val fyBot = cy + r * 0.32f
                drawLine(accent, Offset(cx - fx, fyTop), Offset(cx, fyMid), strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round)
                drawLine(accent, Offset(cx + fx, fyTop), Offset(cx, fyMid), strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round)
                drawLine(accent, Offset(cx, fyMid), Offset(cx, fyBot), strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round)
                drawRoundRect(RxCharcoal, Offset(cx - r * 0.22f, cy + r * 0.32f), Size(r * 0.44f, r * 0.36f), CornerRadius(3f))
                drawRoundRect(stroke, Offset(cx - r * 0.22f, cy + r * 0.32f), Size(r * 0.44f, r * 0.36f), CornerRadius(3f), style = Stroke(width = 1.6.dp.toPx()))
                drawLine(stroke, Offset(cx - r * 0.14f, cy + r * 0.50f), Offset(cx + r * 0.14f, cy + r * 0.50f), strokeWidth = 1.2.dp.toPx(), cap = StrokeCap.Round)
            }
            LaunchpadProtocol.ICON_SHIELD -> {
                val sh = Path().apply {
                    moveTo(cx, cy - r * 0.82f); lineTo(cx + r * 0.66f, cy - r * 0.58f)
                    lineTo(cx + r * 0.54f, cy + r * 0.2f); lineTo(cx, cy + r * 0.82f)
                    lineTo(cx - r * 0.54f, cy + r * 0.2f); lineTo(cx - r * 0.66f, cy - r * 0.58f); close()
                }
                drawPath(sh, accent)
                drawPath(sh, stroke, style = sw)
                drawLine(stroke, Offset(cx - r * 0.26f, cy + r * 0.04f), Offset(cx - r * 0.04f, cy + r * 0.28f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                drawLine(stroke, Offset(cx - r * 0.04f, cy + r * 0.28f), Offset(cx + r * 0.32f, cy - r * 0.2f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            }
            LaunchpadProtocol.ICON_SWORD -> {
                val blade = Path().apply {
                    moveTo(cx + r * 0.7f, cy - r * 0.74f); lineTo(cx + r * 0.76f, cy - r * 0.44f)
                    lineTo(cx - r * 0.2f, cy + r * 0.38f); lineTo(cx - r * 0.38f, cy + r * 0.2f); close()
                }
                drawPath(blade, stroke, style = sw)
                drawLine(accent, Offset(cx - r * 0.52f, cy + r * 0.02f), Offset(cx - r * 0.02f, cy + r * 0.52f), strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
                drawLine(stroke, Offset(cx - r * 0.28f, cy + r * 0.28f), Offset(cx - r * 0.64f, cy + r * 0.64f), strokeWidth = 2.5.dp.toPx(), cap = StrokeCap.Round)
            }
            LaunchpadProtocol.ICON_PHONE -> {
                drawLine(stroke, Offset(cx - r * 0.46f, cy - r * 0.32f), Offset(cx + r * 0.32f, cy + r * 0.46f), strokeWidth = 3.5.dp.toPx(), cap = StrokeCap.Round)
                drawCircle(accent, radius = r * 0.26f, center = Offset(cx - r * 0.48f, cy - r * 0.42f))
                drawCircle(accent, radius = r * 0.26f, center = Offset(cx + r * 0.42f, cy + r * 0.48f))
                drawLine(accent, Offset(cx + r * 0.24f, cy - r * 0.52f), Offset(cx + r * 0.56f, cy - r * 0.2f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            }
            LaunchpadProtocol.ICON_MIC -> {
                drawRoundRect(accent, Offset(cx - r * 0.3f, cy - r * 0.8f), Size(r * 0.6f, r * 0.9f), CornerRadius(r * 0.3f))
                drawRoundRect(stroke, Offset(cx - r * 0.3f, cy - r * 0.8f), Size(r * 0.6f, r * 0.9f), CornerRadius(r * 0.3f), style = sw)
                drawLine(stroke, Offset(cx - r * 0.52f, cy - r * 0.1f), Offset(cx - r * 0.52f, cy + r * 0.26f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                drawLine(stroke, Offset(cx + r * 0.52f, cy - r * 0.1f), Offset(cx + r * 0.52f, cy + r * 0.26f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                drawLine(stroke, Offset(cx - r * 0.52f, cy + r * 0.26f), Offset(cx + r * 0.52f, cy + r * 0.26f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                drawLine(stroke, Offset(cx, cy + r * 0.26f), Offset(cx, cy + r * 0.7f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                drawLine(stroke, Offset(cx - r * 0.34f, cy + r * 0.7f), Offset(cx + r * 0.34f, cy + r * 0.7f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            }
            LaunchpadProtocol.ICON_BATTERY -> {
                drawRoundRect(stroke, Offset(cx - r * 0.84f, cy - r * 0.46f), Size(r * 1.48f, r * 0.92f), CornerRadius(3f), style = sw)
                drawRoundRect(stroke, Offset(cx + r * 0.64f, cy - r * 0.2f), Size(r * 0.2f, r * 0.4f), CornerRadius(2f))
                for (i in 0 until 3) {
                    drawRoundRect(accent, Offset(cx - r * 0.68f + i * r * 0.42f, cy - r * 0.28f), Size(r * 0.3f, r * 0.56f), CornerRadius(1f))
                }
            }
            LaunchpadProtocol.ICON_GAMEPAD -> {
                drawRoundRect(stroke, Offset(cx - r * 0.88f, cy - r * 0.44f), Size(r * 1.76f, r * 0.92f), CornerRadius(r * 0.34f), style = sw)
                drawLine(stroke, Offset(cx - r * 0.52f, cy + r * 0.02f), Offset(cx - r * 0.18f, cy + r * 0.02f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                drawLine(stroke, Offset(cx - r * 0.35f, cy - r * 0.15f), Offset(cx - r * 0.35f, cy + r * 0.19f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                drawCircle(accent, radius = r * 0.14f, center = Offset(cx + r * 0.3f, cy + r * 0.12f))
                drawCircle(accent, radius = r * 0.14f, center = Offset(cx + r * 0.54f, cy - r * 0.1f))
            }
            LaunchpadProtocol.ICON_COFFEE -> {
                drawRoundRect(stroke, Offset(cx + r * 0.3f, cy - r * 0.1f), Size(r * 0.46f, r * 0.52f), CornerRadius(4f), style = sw)
                drawRoundRect(stroke, Offset(cx - r * 0.62f, cy - r * 0.2f), Size(r * 1.04f, r * 0.88f), CornerRadius(3f), style = sw)
                drawRect(accent, Offset(cx - r * 0.6f, cy + r * 0.14f), Size(r * 1.0f, r * 0.24f))
                drawLine(accent, Offset(cx - r * 0.26f, cy - r * 0.38f), Offset(cx - r * 0.14f, cy - r * 0.72f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                drawLine(accent, Offset(cx + r * 0.12f, cy - r * 0.38f), Offset(cx + r * 0.24f, cy - r * 0.72f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            }
            LaunchpadProtocol.ICON_CLOUD -> {
                drawCircle(stroke, radius = r * 0.34f, center = Offset(cx - r * 0.38f, cy + r * 0.08f), style = sw)
                drawCircle(stroke, radius = r * 0.32f, center = Offset(cx + r * 0.38f, cy + r * 0.08f), style = sw)
                drawCircle(stroke, radius = r * 0.44f, center = Offset(cx, cy - r * 0.14f), style = sw)
                drawLine(accent, Offset(cx - r * 0.3f, cy + r * 0.56f), Offset(cx - r * 0.4f, cy + r * 0.8f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                drawLine(accent, Offset(cx, cy + r * 0.6f), Offset(cx, cy + r * 0.84f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                drawLine(accent, Offset(cx + r * 0.3f, cy + r * 0.56f), Offset(cx + r * 0.2f, cy + r * 0.8f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            }
            LaunchpadProtocol.ICON_CALC -> {
                drawRoundRect(stroke, Offset(cx - r * 0.62f, cy - r * 0.8f), Size(r * 1.24f, r * 1.6f), CornerRadius(3f), style = sw)
                drawRoundRect(accent, Offset(cx - r * 0.42f, cy - r * 0.62f), Size(r * 0.84f, r * 0.42f), CornerRadius(2f))
                drawCircle(stroke, radius = r * 0.12f, center = Offset(cx - r * 0.22f, cy + r * 0.12f))
                drawCircle(stroke, radius = r * 0.12f, center = Offset(cx + r * 0.22f, cy + r * 0.12f))
                drawCircle(stroke, radius = r * 0.12f, center = Offset(cx - r * 0.22f, cy + r * 0.5f))
                drawCircle(accent, radius = r * 0.12f, center = Offset(cx + r * 0.22f, cy + r * 0.5f))
            }
            LaunchpadProtocol.ICON_LOCK -> {
                drawRoundRect(stroke, Offset(cx - r * 0.36f, cy - r * 0.8f), Size(r * 0.72f, r * 0.78f), CornerRadius(r * 0.32f), style = sw)
                drawRoundRect(accent, Offset(cx - r * 0.62f, cy - r * 0.14f), Size(r * 1.24f, r * 0.94f), CornerRadius(4f))
                drawRoundRect(stroke, Offset(cx - r * 0.62f, cy - r * 0.14f), Size(r * 1.24f, r * 0.94f), CornerRadius(4f), style = sw)
                drawCircle(stroke, radius = r * 0.14f, center = Offset(cx, cy + r * 0.24f))
            }
            LaunchpadProtocol.ICON_FLAME -> {
                val outer = Path().apply {
                    moveTo(cx, cy - r * 0.88f); lineTo(cx + r * 0.52f, cy - r * 0.12f)
                    lineTo(cx + r * 0.62f, cy + r * 0.36f); lineTo(cx, cy + r * 0.84f)
                    lineTo(cx - r * 0.62f, cy + r * 0.36f); lineTo(cx - r * 0.52f, cy - r * 0.12f); close()
                }
                drawPath(outer, accent)
                drawPath(outer, stroke, style = sw)
                val inner = Path().apply {
                    moveTo(cx, cy - r * 0.18f); lineTo(cx + r * 0.26f, cy + r * 0.28f)
                    lineTo(cx, cy + r * 0.62f); lineTo(cx - r * 0.26f, cy + r * 0.28f); close()
                }
                drawPath(inner, stroke)
            }
            LaunchpadProtocol.ICON_DIAMOND -> {
                val outer = Path().apply {
                    moveTo(cx, cy - r * 0.76f)
                    lineTo(cx + r * 0.62f, cy)
                    lineTo(cx, cy + r * 0.76f)
                    lineTo(cx - r * 0.62f, cy)
                    close()
                }
                drawPath(outer, stroke, style = sw)
                val inner = Path().apply {
                    moveTo(cx, cy - r * 0.38f)
                    lineTo(cx + r * 0.30f, cy)
                    lineTo(cx, cy + r * 0.38f)
                    lineTo(cx - r * 0.30f, cy)
                    close()
                }
                drawPath(inner, accent)
                drawPath(inner, stroke, style = Stroke(width = 1.5.dp.toPx()))
                drawCircle(RxCharcoal, radius = r * 0.08f, center = Offset(cx, cy))
                drawLine(stroke, Offset(cx, cy - r * 0.82f), Offset(cx, cy - r * 0.96f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
                drawLine(stroke, Offset(cx, cy + r * 0.82f), Offset(cx, cy + r * 0.96f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
                drawLine(stroke, Offset(cx - r * 0.68f, cy), Offset(cx - r * 0.86f, cy), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
                drawLine(stroke, Offset(cx + r * 0.68f, cy), Offset(cx + r * 0.86f, cy), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
            }
            LaunchpadProtocol.ICON_BOOK -> {
                val bx = cx - r * 0.56f
                val by = cy - r * 0.70f
                val bw = r * 1.12f
                val bh = r * 1.36f
                drawRoundRect(accent, Offset(bx, by), Size(r * 0.30f, bh), CornerRadius(3f))
                drawRoundRect(stroke, Offset(bx, by), Size(bw, bh), CornerRadius(3f), style = sw)
                drawLine(stroke, Offset(bx + r * 0.30f, by), Offset(bx + r * 0.30f, by + bh), strokeWidth = 2.dp.toPx())
                drawLine(stroke, Offset(bx + r * 0.46f, by + r * 0.40f), Offset(bx + bw - r * 0.18f, by + r * 0.40f), strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round)
                drawLine(stroke, Offset(bx + r * 0.46f, by + r * 0.68f), Offset(bx + bw - r * 0.24f, by + r * 0.68f), strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round)
                drawRect(accent, Offset(bx + bw - r * 0.38f, by + bh - 2f), Size(r * 0.22f, r * 0.22f))
                drawRect(stroke, Offset(bx + bw - r * 0.38f, by + bh - 2f), Size(r * 0.22f, r * 0.22f), style = Stroke(width = 1.2.dp.toPx()))
            }
            LaunchpadProtocol.ICON_CART -> {
                drawRoundRect(accent, Offset(cx - r * 0.08f, cy - r * 0.64f), Size(r * 0.44f, r * 0.36f), CornerRadius(2f))
                drawLine(stroke, Offset(cx - r * 0.78f, cy - r * 0.54f), Offset(cx - r * 0.56f, cy - r * 0.54f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                drawLine(stroke, Offset(cx - r * 0.56f, cy - r * 0.54f), Offset(cx - r * 0.48f, cy - r * 0.34f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                val basket = Path().apply {
                    moveTo(cx - r * 0.50f, cy - r * 0.34f)
                    lineTo(cx + r * 0.68f, cy - r * 0.34f)
                    lineTo(cx + r * 0.50f, cy + r * 0.22f)
                    lineTo(cx - r * 0.34f, cy + r * 0.22f)
                    close()
                }
                drawPath(basket, stroke, style = sw)
                drawLine(stroke, Offset(cx - r * 0.34f, cy + r * 0.22f), Offset(cx - r * 0.30f, cy + r * 0.40f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                drawLine(stroke, Offset(cx - r * 0.30f, cy + r * 0.40f), Offset(cx + r * 0.46f, cy + r * 0.40f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                drawCircle(accent, radius = r * 0.16f, center = Offset(cx - r * 0.20f, cy + r * 0.58f))
                drawCircle(stroke, radius = r * 0.16f, center = Offset(cx - r * 0.20f, cy + r * 0.58f), style = sw)
                drawCircle(accent, radius = r * 0.16f, center = Offset(cx + r * 0.38f, cy + r * 0.58f))
                drawCircle(stroke, radius = r * 0.16f, center = Offset(cx + r * 0.38f, cy + r * 0.58f), style = sw)
            }
            LaunchpadProtocol.ICON_CHECK -> {
                drawRoundRect(stroke, Offset(cx - r * 0.62f, cy - r * 0.60f), Size(r * 1.24f, r * 1.24f), CornerRadius(5f), style = sw)
                drawLine(accent, Offset(cx - r * 0.34f, cy + r * 0.04f), Offset(cx - r * 0.06f, cy + r * 0.34f), strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
                drawLine(accent, Offset(cx - r * 0.06f, cy + r * 0.34f), Offset(cx + r * 0.54f, cy - r * 0.36f), strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
            }
            LaunchpadProtocol.ICON_OBELISK -> {
                val mono = Path().apply {
                    moveTo(cx, cy - r * 0.86f)
                    lineTo(cx + r * 0.60f, cy)
                    lineTo(cx, cy + r * 0.86f)
                    lineTo(cx - r * 0.60f, cy)
                    close()
                }
                drawPath(mono, accent)
                drawPath(mono, stroke, style = sw)
                val eye = Path().apply {
                    moveTo(cx, cy - r * 0.24f)
                    lineTo(cx + r * 0.34f, cy)
                    lineTo(cx, cy + r * 0.24f)
                    lineTo(cx - r * 0.34f, cy)
                    close()
                }
                drawPath(eye, Color.White)
                drawPath(eye, stroke, style = Stroke(width = 1.6.dp.toPx()))
                drawCircle(stroke, radius = r * 0.13f, center = Offset(cx, cy))
                drawLine(stroke, Offset(cx - r * 0.72f, cy), Offset(cx - r * 0.88f, cy), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
                drawLine(stroke, Offset(cx + r * 0.72f, cy), Offset(cx + r * 0.88f, cy), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
            }
            else -> {
                val p = Path()
                for (i in 0 until 10) {
                    val a = -PI / 2.0 + i * PI / 5.0
                    val rad = if (i % 2 == 0) r * 0.88f else r * 0.38f
                    val px = cx + (cos(a) * rad).toFloat()
                    val py = cy + (sin(a) * rad).toFloat()
                    if (i == 0) p.moveTo(px, py) else p.lineTo(px, py)
                }
                p.close()
                drawPath(p, accent)
                drawPath(p, stroke, style = sw)
            }
        }
    }
}
