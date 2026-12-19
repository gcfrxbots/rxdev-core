package com.keepebble.companion.ui

import android.annotation.SuppressLint
import android.location.LocationManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.keepebble.companion.core.PebbleModuleSummary
import com.keepebble.companion.core.QuestLogModule
import com.keepebble.companion.core.QuestLogUiState
import com.keepebble.core.clairvoyance.ClairvoyanceProtocol
import com.keepebble.core.clairvoyance.OsmPlacesClient
import com.keepebble.core.questlog.QuestLocationMatcher
import com.keepebble.core.questlog.QuestLogProtocol
import kotlinx.coroutines.launch
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuestLogScreen(
    summary: PebbleModuleSummary?,
    state: QuestLogUiState,
    onBack: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onLaunchWatch: () -> Unit,
    onSyncNow: () -> Unit,
    onRequestCalendarPermission: () -> Unit,
    onToggleSource: (calendar: Boolean?, todoist: Boolean?, ticktick: Boolean?, gtasks: Boolean?) -> Unit,
    onSaveSourceToken: (sourceKey: String, token: String?) -> Unit,
    onSetHomeLocation: (label: String, lat: Double, lon: Double) -> Unit,
    onSetHomeFromGps: () -> Unit,
    onAddManualQuest: (title: String) -> Unit,
    onActivateQuest: (QuestLogProtocol.QuestItem) -> Unit,
    onOpenAssignLocation: (QuestLogProtocol.QuestItem) -> Unit,
    onDismissAssignLocation: () -> Unit,
    onAssignLocation: (QuestLogProtocol.QuestItem, QuestLogProtocol.QuestLocation, Boolean) -> Unit,
    onRemoveLearnedRule: (String) -> Unit,
) {
    val settings = state.settings
    var showHomeMapPicker by remember { mutableStateOf(false) }
    var newQuestTitle by remember { mutableStateOf("") }
    var todoistTokenInput by remember { mutableStateOf("") }
    var ticktickTokenInput by remember { mutableStateOf("") }
    var gtasksTokenInput by remember { mutableStateOf("") }

    Scaffold(
        containerColor = RxBgDark,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = RxCharcoal,
                    titleContentColor = RxTextPrimary,
                    navigationIconContentColor = RxTextPrimary,
                    actionIconContentColor = RxTextPrimary,
                ),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                title = {
                    Column {
                        Text("Quest Log", fontWeight = FontWeight.Bold)
                        summary?.let {
                            Text(
                                text = "Status: ${it.statusLabel}",
                                style = MaterialTheme.typography.bodySmall,
                                color = RxTextSecondary,
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = onSyncNow, enabled = !state.syncing) {
                        if (state.syncing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = RxRedBright,
                            )
                        } else {
                            Icon(Icons.Default.Refresh, contentDescription = "Sync Quests")
                        }
                    }
                },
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

            // Header Watch Link Card
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = RxCharcoal),
                    border = BorderStroke(1.dp, RxBorder),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Quest Log HUD", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                                Text(
                                    text = "${state.lastSyncStatus} · Chronological Skyrim timeline",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = RxTextSecondary,
                                )
                            }
                            Switch(
                                checked = settings.enabled,
                                onCheckedChange = onToggleEnabled,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = RxRed,
                                ),
                            )
                        }

                        if (!state.lastError.isNullOrBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Text(state.lastError, style = MaterialTheme.typography.bodySmall, color = RxAmber)
                        }

                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = onLaunchWatch,
                                enabled = settings.enabled,
                                colors = ButtonDefaults.buttonColors(containerColor = RxRed, contentColor = Color.White),
                            ) {
                                Text("Open on Watch")
                            }
                            OutlinedButton(
                                onClick = onSyncNow,
                                enabled = !state.syncing,
                                border = BorderStroke(1.dp, RxBorder),
                            ) {
                                Text("Sync All")
                            }
                        }
                    }
                }
            }

            // Home Address Card
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = RxCharcoal),
                    border = BorderStroke(1.dp, if (settings.homeLocation != null) RxBorder else RxRedDeep),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Home, contentDescription = null, tint = RxRedBright)
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Home Base Location", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                                Text(
                                    text = settings.homeLocation?.let {
                                        "${it.label} (${String.format(Locale.US, "%.4f, %.4f", it.lat, it.lon)})"
                                    } ?: "Used automatically for home chores & errands",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = RxTextSecondary,
                                )
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { showHomeMapPicker = true },
                                colors = ButtonDefaults.buttonColors(containerColor = RxRed, contentColor = Color.White),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Default.LocationOn, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Pick Home on Map")
                            }
                            OutlinedButton(
                                onClick = onSetHomeFromGps,
                                border = BorderStroke(1.dp, RxBorder),
                            ) {
                                Icon(Icons.Default.MyLocation, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("GPS")
                            }
                        }
                    }
                }
            }

            // Quest Sources Card (Calendar + Todoist + TickTick + Google Tasks)
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = RxCharcoal),
                    border = BorderStroke(1.dp, RxBorder),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text("Quest Sources", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                        Spacer(Modifier.height(8.dp))

                        // Android Calendar
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Android Calendar", color = RxTextPrimary, fontWeight = FontWeight.SemiBold)
                                Text(
                                    if (state.hasCalendarPermission) "Reading next 14 days" else "Grant Calendar access",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (state.hasCalendarPermission) RxActiveGreen else RxAmber,
                                )
                            }
                            if (!state.hasCalendarPermission) {
                                Button(
                                    onClick = onRequestCalendarPermission,
                                    colors = ButtonDefaults.buttonColors(containerColor = RxRed, contentColor = Color.White),
                                ) {
                                    Text("Allow")
                                }
                            } else {
                                Switch(
                                    checked = settings.calendarEnabled,
                                    onCheckedChange = { onToggleSource(it, null, null, null) },
                                    colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = RxRed),
                                )
                            }
                        }

                        HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp), color = RxBorder)

                        TokenSourceRow(
                            title = "Todoist",
                            connected = state.hasTodoistToken,
                            enabled = settings.todoistEnabled,
                            tokenInput = todoistTokenInput,
                            onTokenChange = { todoistTokenInput = it },
                            onToggleEnabled = { onToggleSource(null, it, null, null) },
                            onSaveToken = {
                                onSaveSourceToken(QuestLogModule.TOKEN_TODOIST, todoistTokenInput.trim())
                                todoistTokenInput = ""
                            },
                            onClearToken = { onSaveSourceToken(QuestLogModule.TOKEN_TODOIST, null) },
                        )

                        HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp), color = RxBorder)

                        TokenSourceRow(
                            title = "TickTick",
                            connected = state.hasTickTickToken,
                            enabled = settings.ticktickEnabled,
                            tokenInput = ticktickTokenInput,
                            onTokenChange = { ticktickTokenInput = it },
                            onToggleEnabled = { onToggleSource(null, null, it, null) },
                            onSaveToken = {
                                onSaveSourceToken(QuestLogModule.TOKEN_TICKTICK, ticktickTokenInput.trim())
                                ticktickTokenInput = ""
                            },
                            onClearToken = { onSaveSourceToken(QuestLogModule.TOKEN_TICKTICK, null) },
                        )

                        HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp), color = RxBorder)

                        TokenSourceRow(
                            title = "Google Tasks",
                            connected = state.hasGoogleTasksToken,
                            enabled = settings.googleTasksEnabled,
                            tokenInput = gtasksTokenInput,
                            onTokenChange = { gtasksTokenInput = it },
                            onToggleEnabled = { onToggleSource(null, null, null, it) },
                            onSaveToken = {
                                onSaveSourceToken(QuestLogModule.TOKEN_GTASKS, gtasksTokenInput.trim())
                                gtasksTokenInput = ""
                            },
                            onClearToken = { onSaveSourceToken(QuestLogModule.TOKEN_GTASKS, null) },
                        )
                    }
                }
            }

            // Quick Add Quest
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = RxCharcoal),
                    border = BorderStroke(1.dp, RxBorder),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = newQuestTitle,
                            onValueChange = { newQuestTitle = it },
                            label = { Text("Add quick quest (e.g. Go to grocery store)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        IconButton(
                            onClick = {
                                if (newQuestTitle.isNotBlank()) {
                                    onAddManualQuest(newQuestTitle.trim())
                                    newQuestTitle = ""
                                }
                            },
                        ) {
                            Icon(Icons.Default.Add, contentDescription = "Add Quest", tint = RxRedBright)
                        }
                    }
                }
            }

            // Chronological Quests
            item {
                Text(
                    text = "ACTIVE QUESTS (${state.quests.size})",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = RxTextSecondary,
                )
            }

            if (state.quests.isEmpty()) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = RxCharcoal),
                        border = BorderStroke(1.dp, RxBorder),
                    ) {
                        Text(
                            text = "No quests yet. Enable Calendar, connect Todoist/TickTick/Tasks, or add a quest above.",
                            color = RxTextSecondary,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
            } else {
                items(state.quests, key = { it.id }) { quest ->
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = if (quest.isActive) RxRedContainer else RxCharcoal,
                        ),
                        border = BorderStroke(1.dp, if (quest.isActive) RxRedBright else RxBorder),
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "${quest.source.label} · ${quest.dueLabel}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (quest.isOverdue) RxErrorRed else RxAmber,
                                    fontWeight = FontWeight.Bold,
                                )
                                if (quest.isActive) {
                                    Surface(
                                        color = RxRed,
                                        shape = RoundedCornerShape(99.dp),
                                    ) {
                                        Text(
                                            text = "CURRENT QUEST",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color.White,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = quest.title,
                                fontWeight = FontWeight.Bold,
                                color = RxTextPrimary,
                            )
                            Text(
                                text = quest.location?.let {
                                    if (it.isHome) "Home: ${it.label}" else "Location: ${it.label}"
                                } ?: (quest.rawLocationHint?.let { "Hint: $it" } ?: "No location assigned"),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (quest.location != null) RxActiveGreen else RxTextSecondary,
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { onActivateQuest(quest) },
                                    colors = ButtonDefaults.buttonColors(containerColor = RxRed, contentColor = Color.White),
                                ) {
                                    Icon(Icons.Default.Explore, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(if (quest.isActive) "Guide Again" else "Set Active")
                                }
                                OutlinedButton(
                                    onClick = { onOpenAssignLocation(quest) },
                                    border = BorderStroke(1.dp, RxBorder),
                                ) {
                                    Icon(Icons.Default.LocationOn, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Assign Location")
                                }
                            }
                        }
                    }
                }
            }

            // Learned Location Rules
            if (settings.learnedRules.isNotEmpty()) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = RxCharcoal),
                        border = BorderStroke(1.dp, RxBorder),
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text("Learned Quest Locations", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                            Text(
                                "Future quests matching these keywords automatically route here",
                                style = MaterialTheme.typography.bodySmall,
                                color = RxTextSecondary,
                            )
                            Spacer(Modifier.height(8.dp))
                            settings.learnedRules.forEach { rule ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("\"${rule.patternKey}\" -> ${rule.label}", color = RxTextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    IconButton(onClick = { onRemoveLearnedRule(rule.patternKey) }) {
                                        Icon(Icons.Default.Delete, contentDescription = "Remove rule", tint = RxTextSecondary)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    if (showHomeMapPicker) {
        val homeInit = settings.homeLocation
        OsmLocationPickerDialog(
            title = "Set Home Address",
            subtitle = "Tap anywhere on the map or search to set your Home location",
            initialLabel = homeInit?.label ?: "Home",
            initialLat = homeInit?.lat ?: 37.7749,
            initialLon = homeInit?.lon ?: -122.4194,
            homeLocation = null,
            showLearnToggle = false,
            onDismiss = { showHomeMapPicker = false },
            onConfirm = { label, lat, lon, _ ->
                showHomeMapPicker = false
                onSetHomeLocation(label.ifBlank { "Home" }, lat, lon)
            },
        )
    }

    val assignQuest = state.pendingAssignQuest
    if (assignQuest != null) {
        val initLoc = assignQuest.location ?: settings.homeLocation
        val pattern = QuestLocationMatcher.extractPatternKey(assignQuest.title)
        OsmLocationPickerDialog(
            title = "Assign Quest Location",
            subtitle = "${assignQuest.title} (auto-learns \"$pattern\")",
            initialLabel = assignQuest.location?.label ?: assignQuest.rawLocationHint ?: "",
            initialLat = initLoc?.lat ?: 37.7749,
            initialLon = initLoc?.lon ?: -122.4194,
            homeLocation = settings.homeLocation,
            showLearnToggle = true,
            onDismiss = onDismissAssignLocation,
            onConfirm = { label, lat, lon, learn ->
                val isHome = settings.homeLocation != null &&
                    label.equals(settings.homeLocation.label, ignoreCase = true) &&
                    kotlin.math.abs(lat - settings.homeLocation.lat) < 0.0005 &&
                    kotlin.math.abs(lon - settings.homeLocation.lon) < 0.0005
                onAssignLocation(
                    assignQuest,
                    QuestLogProtocol.QuestLocation(
                        label = label.ifBlank { "Assigned Spot" },
                        lat = lat,
                        lon = lon,
                        isHome = isHome,
                    ),
                    learn,
                )
            },
        )
    }
}

@Composable
private fun TokenSourceRow(
    title: String,
    connected: Boolean,
    enabled: Boolean,
    tokenInput: String,
    onTokenChange: (String) -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onSaveToken: () -> Unit,
    onClearToken: () -> Unit,
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, color = RxTextPrimary, fontWeight = FontWeight.SemiBold)
                Text(
                    if (connected) "Token saved (encrypted)" else "Paste API / OAuth token",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (connected) RxActiveGreen else RxTextSecondary,
                )
            }
            if (connected) {
                Switch(
                    checked = enabled,
                    onCheckedChange = onToggleEnabled,
                    colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = RxRed),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = tokenInput,
                onValueChange = onTokenChange,
                label = { Text(if (connected) "Replace $title token" else "$title token") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = onSaveToken,
                enabled = tokenInput.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = RxRed, contentColor = Color.White),
            ) {
                Text("Save")
            }
            if (connected) {
                Spacer(Modifier.width(4.dp))
                TextButton(onClick = onClearToken) {
                    Text("Clear", color = RxTextSecondary)
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled", "MissingPermission")
@Composable
fun OsmLocationPickerDialog(
    title: String,
    subtitle: String,
    initialLabel: String,
    initialLat: Double,
    initialLon: Double,
    homeLocation: QuestLogProtocol.QuestLocation?,
    showLearnToggle: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (label: String, lat: Double, lon: Double, learnSimilar: Boolean) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val osmClient = remember { OsmPlacesClient() }

    var label by remember { mutableStateOf(initialLabel) }
    var pickedLat by remember { mutableDoubleStateOf(initialLat) }
    var pickedLon by remember { mutableDoubleStateOf(initialLon) }
    var learnSimilar by remember { mutableStateOf(true) }
    var searchQuery by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var searchResults by remember { mutableStateOf<List<ClairvoyanceProtocol.NearbyPoi>>(emptyList()) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    fun moveMapPin(lat: Double, lon: Double, newLabel: String? = null) {
        pickedLat = lat
        pickedLon = lon
        if (!newLabel.isNullOrBlank()) label = newLabel
        webViewRef?.evaluateJavascript("setPin($lat, $lon);", null)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp),
            shape = RoundedCornerShape(16.dp),
            color = RxCharcoal,
            border = BorderStroke(1.dp, RxBorder),
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Text(title, fontWeight = FontWeight.Bold, color = RxTextPrimary, style = MaterialTheme.typography.titleMedium)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = RxTextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(8.dp))

                // Search OpenStreetMap Photon
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        label = { Text("Search place or address (e.g. Food Lion)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(6.dp))
                    IconButton(
                        enabled = searchQuery.isNotBlank() && !searching,
                        onClick = {
                            searching = true
                            scope.launch {
                                val res = osmClient.searchTextPhotonOsm(searchQuery, pickedLat, pickedLon, limit = 5)
                                searchResults = res.getOrDefault(emptyList())
                                searching = false
                                searchResults.firstOrNull()?.let { first ->
                                    moveMapPin(first.lat, first.lon, first.name)
                                }
                            }
                        },
                    ) {
                        if (searching) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = RxRedBright)
                        } else {
                            Icon(Icons.Default.Search, contentDescription = "Search", tint = RxRedBright)
                        }
                    }
                }

                if (searchResults.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(RxCharcoalElevated)
                            .padding(6.dp),
                    ) {
                        searchResults.take(3).forEach { poi ->
                            Text(
                                text = "${poi.name} (${ClairvoyanceProtocol.formatDistanceImperial(poi.distanceMeters)})",
                                style = MaterialTheme.typography.bodySmall,
                                color = RxTextPrimary,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        moveMapPin(poi.lat, poi.lon, poi.name)
                                        searchResults = emptyList()
                                    }
                                    .padding(vertical = 4.dp, horizontal = 6.dp),
                            )
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))

                // Interactive OpenStreetMap Leaflet Pin-Drop WebView
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp)),
                ) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                webViewRef = this
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                webViewClient = WebViewClient()
                                addJavascriptInterface(
                                    object {
                                        @JavascriptInterface
                                        fun onMapTap(lat: Double, lon: Double) {
                                            post {
                                                pickedLat = lat
                                                pickedLon = lon
                                            }
                                        }
                                    },
                                    "AndroidBridge",
                                )
                                val html = """
                                    <!doctype html>
                                    <html>
                                    <head>
                                      <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
                                      <link rel="stylesheet" href="https://unpkg.com/leaflet@1.9.4/dist/leaflet.css" />
                                      <script src="https://unpkg.com/leaflet@1.9.4/dist/leaflet.js"></script>
                                      <style>html,body,#map{height:100%;width:100%;margin:0;padding:0;background:#1e1e1e;}</style>
                                    </head>
                                    <body>
                                      <div id="map"></div>
                                      <script>
                                        var map = L.map('map').setView([$initialLat, $initialLon], 15);
                                        L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', { maxZoom: 19 }).addTo(map);
                                        var marker = L.marker([$initialLat, $initialLon], {draggable: true}).addTo(map);
                                        marker.on('dragend', function() {
                                          var p = marker.getLatLng();
                                          AndroidBridge.onMapTap(p.lat, p.lng);
                                        });
                                        map.on('click', function(e) {
                                          marker.setLatLng(e.latlng);
                                          AndroidBridge.onMapTap(e.latlng.lat, e.latlng.lng);
                                        });
                                        function setPin(lat, lon) {
                                          marker.setLatLng([lat, lon]);
                                          map.setView([lat, lon], Math.max(map.getZoom(), 15));
                                        }
                                      </script>
                                    </body>
                                    </html>
                                """.trimIndent()
                                loadDataWithBaseURL("https://openstreetmap.org/", html, "text/html", "UTF-8", null)
                            }
                        },
                    )
                }

                Spacer(Modifier.height(8.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            val lm = context.getSystemService(LocationManager::class.java)
                            val gps = runCatching { lm?.getLastKnownLocation(LocationManager.GPS_PROVIDER) }.getOrNull()
                                ?: runCatching { lm?.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) }.getOrNull()
                            if (gps != null) {
                                moveMapPin(gps.latitude, gps.longitude)
                            }
                        },
                        border = BorderStroke(1.dp, RxBorder),
                    ) {
                        Icon(Icons.Default.MyLocation, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Current GPS")
                    }
                    if (homeLocation != null) {
                        OutlinedButton(
                            onClick = { moveMapPin(homeLocation.lat, homeLocation.lon, homeLocation.label) },
                            border = BorderStroke(1.dp, RxBorder),
                        ) {
                            Icon(Icons.Default.Home, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Use Home")
                        }
                    }
                }

                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("Location Name (e.g. Food Lion)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "Pin: ${String.format(Locale.US, "%.5f, %.5f", pickedLat, pickedLon)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = RxTextSecondary,
                )

                if (showLearnToggle) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = learnSimilar,
                            onCheckedChange = { learnSimilar = it },
                            colors = CheckboxDefaults.colors(checkedColor = RxRed, checkmarkColor = Color.White),
                        )
                        Text(
                            "Remember for future similar quests",
                            style = MaterialTheme.typography.bodySmall,
                            color = RxTextPrimary,
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Cancel", color = RxTextSecondary)
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { onConfirm(label, pickedLat, pickedLon, learnSimilar) },
                        colors = ButtonDefaults.buttonColors(containerColor = RxRed, contentColor = Color.White),
                    ) {
                        Text("Save Location")
                    }
                }
            }
        }
    }
}
