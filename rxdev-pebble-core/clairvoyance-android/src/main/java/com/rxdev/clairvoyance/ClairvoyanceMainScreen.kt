package com.rxdev.clairvoyance

import android.Manifest
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.keepebble.core.clairvoyance.ClairvoyanceProtocol
import kotlinx.coroutines.launch
import kotlin.math.abs

@Composable
fun ClairvoyanceMainScreen(
    state: CvUiState,
    arrivalPromptQuestId: String?,
    repo: ClairvoyanceRepository,
    onRequestPermission: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var manualPanDeg by remember { mutableFloatStateOf(0f) }
    var showNewQuestMenu by remember { mutableStateOf(false) }
    var showManualDialog by remember { mutableStateOf(false) }
    var showOracleDialog by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var editingQuest by remember { mutableStateOf<CvQuest?>(null) }
    var confirmOffLocQuest by remember {
        mutableStateOf(
            arrivalPromptQuestId?.let { id -> state.quests.firstOrNull { it.id == id } },
        )
    }
    var placePromptAnswer by remember { mutableStateOf("") }

    Scaffold(
        containerColor = CvParchment,
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showNewQuestMenu = true },
                containerColor = CvCrimson,
                contentColor = CvParchmentLight,
                shape = RoundedCornerShape(18.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ImportanceDiamondIcon(importance = 3, size = 20.dp, color = CvParchmentLight)
                    Spacer(Modifier.width(6.dp))
                    Text("New Quest", fontWeight = FontWeight.Bold)
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // Top bar inside compass area
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(CvObsidian)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SkyrimQuestMarker(size = 18.dp, fill = CvParchment, stroke = CvCrimson)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "CLAIRVOYANCE",
                        color = CvParchment,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.5.sp,
                        fontSize = 14.sp,
                    )
                }
                Row {
                    IconButton(onClick = { scope.launch { repo.refreshAll(pushToWatch = state.watchActive) } }) {
                        if (state.syncing) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = CvParchment)
                        } else {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh", tint = CvParchment)
                        }
                    }
                    IconButton(onClick = { showSettingsDialog = true }) {
                        Icon(Icons.Default.Settings, contentDescription = "Privacy & Integrations", tint = CvParchment)
                    }
                }
            }

            // Live Skyrim Compass Header
            ClairvoyanceCompassHeader(
                headingDeg = (state.headingDeg + manualPanDeg + 360f) % 360f,
                pois = state.pois,
                onPanBy = { dx -> manualPanDeg = (manualPanDeg - dx * 0.35f) % 360f },
                onResetPan = { manualPanDeg = 0f },
                hasManualPan = abs(manualPanDeg) > 1f,
            )

            // Experience Bar Dividing Line
            XpBarDivider(
                progress = state.xpProgress,
                lastXpGain = state.lastXpGain,
                leveledUpTo = state.leveledUpTo,
                onDismissBanner = { repo.clearXpBanner() },
            )

            // Sort toggle & status bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "QUESTS (${state.quests.size})",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = CvObsidian,
                    letterSpacing = 1.sp,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SortChip(
                        label = "Soonest",
                        selected = state.settings.sortMode == QuestSortMode.CHRONOLOGICAL.name,
                        onClick = { repo.setSortMode(QuestSortMode.CHRONOLOGICAL) },
                    )
                    SortChip(
                        label = "Importance",
                        selected = state.settings.sortMode == QuestSortMode.IMPORTANCE.name,
                        onClick = { repo.setSortMode(QuestSortMode.IMPORTANCE) },
                    )
                }
            }

            state.errorText?.let { err ->
                Text(
                    text = err,
                    color = CvCrimson,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp),
                )
            }

            // Quest List
            if (state.quests.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        ImportanceDiamondIcon(importance = 5, size = 44.dp, color = CvCrimson.copy(alpha = 0.7f))
                        Spacer(Modifier.height(12.dp))
                        Text("No Active Quests", fontWeight = FontWeight.Bold, color = CvObsidian, fontSize = 18.sp)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Tap 'New Quest' below to add a task or Consult the Oracle with Gemini.",
                            style = MaterialTheme.typography.bodySmall,
                            color = CvMutedInk,
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 88.dp, top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(state.quests, key = { it.id }) { q ->
                        val isActive = q.id == state.settings.activeQuestId
                        QuestRowCard(
                            quest = q,
                            isActive = isActive,
                            onSelect = { editingQuest = q },
                            onSetActive = { repo.setActiveQuest(q.id) },
                            onComplete = {
                                if (repo.isUserAtQuest(q)) {
                                    repo.completeQuest(q)
                                } else {
                                    confirmOffLocQuest = q
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    // Off-location completion guard
    confirmOffLocQuest?.let { q ->
        AlertDialog(
            onDismissRequest = { confirmOffLocQuest = null },
            containerColor = CvParchmentLight,
            title = { Text("Complete Quest Away from Location?", fontWeight = FontWeight.Bold, color = CvObsidian) },
            text = {
                Text(
                    "You aren't at ${q.location?.label ?: "this quest's location"}. Are you sure you completed \"${q.title}\"?",
                    color = CvMutedInk,
                )
            },
            dismissButton = {
                TextButton(onClick = { confirmOffLocQuest = null }) { Text("Cancel", color = CvMutedInk) }
            },
            confirmButton = {
                Button(
                    onClick = {
                        repo.completeQuest(q)
                        confirmOffLocQuest = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CvCrimson, contentColor = CvParchmentLight),
                ) {
                    Text("Yes, Complete (+${ClairvoyanceProtocol.xpForImportance(q.importance)} XP)")
                }
            },
        )
    }

    // New Quest Bubble Choice Popup
    if (showNewQuestMenu) {
        AlertDialog(
            onDismissRequest = { showNewQuestMenu = false },
            containerColor = CvCrimson,
            titleContentColor = CvParchmentLight,
            textContentColor = CvParchment,
            title = { Text("New Quest", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = {
                            showNewQuestMenu = false
                            showManualDialog = true
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = CvParchmentLight, contentColor = CvObsidian),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Add Quest Manually", fontWeight = FontWeight.Bold)
                    }
                    Button(
                        onClick = {
                            showNewQuestMenu = false
                            repo.consultOracle(pushToWatch = false)
                            showOracleDialog = true
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = CvObsidian, contentColor = CvParchment),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = CvParchment)
                        Spacer(Modifier.width(8.dp))
                        Text("Consult Oracle (Gemini)", fontWeight = FontWeight.Bold)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showNewQuestMenu = false }) { Text("Close", color = CvParchment) }
            },
        )
    }

    // Manual Add Quest Dialog
    if (showManualDialog) {
        var title by remember { mutableStateOf("") }
        var notes by remember { mutableStateOf("") }
        var importance by remember { mutableIntStateOf(2) }
        AlertDialog(
            onDismissRequest = { showManualDialog = false },
            containerColor = CvParchmentLight,
            title = { Text("Add Quest", fontWeight = FontWeight.Bold, color = CvObsidian) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Quest Title") }, singleLine = true)
                    OutlinedTextField(value = notes, onValueChange = { notes = it }, label = { Text("Notes (optional)") })
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Importance: $importance", fontWeight = FontWeight.Bold, color = CvObsidian)
                        Spacer(Modifier.width(8.dp))
                        ImportanceDiamondIcon(importance = importance, size = 22.dp, color = CvCrimson)
                    }
                    Slider(
                        value = importance.toFloat(),
                        onValueChange = { importance = it.toInt().coerceIn(1, 5) },
                        valueRange = 1f..5f,
                        steps = 3,
                        colors = SliderDefaults.colors(thumbColor = CvCrimson, activeTrackColor = CvCrimson),
                    )
                    Text("Reward: ${ClairvoyanceProtocol.xpForImportance(importance)} XP", style = MaterialTheme.typography.labelMedium, color = CvSage, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showManualDialog = false }) { Text("Cancel", color = CvMutedInk) }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (title.isNotBlank()) {
                            repo.addManualQuest(title, notes, importance)
                            showManualDialog = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CvCrimson, contentColor = CvParchmentLight),
                ) { Text("Add") }
            },
        )
    }

    // Consult Oracle Dialog (up to 10 Gemini quests in Crimson theme)
    if (showOracleDialog) {
        AlertDialog(
            onDismissRequest = { showOracleDialog = false },
            containerColor = CvCrimson,
            titleContentColor = CvParchmentLight,
            textContentColor = CvParchment,
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = CvParchment)
                    Spacer(Modifier.width(8.dp))
                    Text("The Oracle (${state.oracleSuggestions.size})", fontWeight = FontWeight.Bold)
                }
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (state.oracleLoading) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = CvParchment)
                            Spacer(Modifier.width(8.dp))
                            Text("Searching emails, texts & history...")
                        }
                    } else if (state.oracleSuggestions.isEmpty()) {
                        Text("No new quests found. Check your Gemini key and enabled context sources in Settings.")
                    } else {
                        state.oracleSuggestions.forEach { sug ->
                            Surface(
                                color = CvObsidian.copy(alpha = 0.35f),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, CvParchment.copy(alpha = 0.3f)),
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        ImportanceDiamondIcon(importance = sug.importance, size = 18.dp, color = CvParchment)
                                        Spacer(Modifier.width(6.dp))
                                        Text(sug.title, fontWeight = FontWeight.Bold, color = CvParchmentLight, modifier = Modifier.weight(1f))
                                    }
                                    Text("${sug.dueLabel} · ${sug.location?.label ?: if (sug.needsLocationPrompt) "Ask location" else "Home"}", style = MaterialTheme.typography.labelSmall, color = CvParchment)
                                    if (sug.reason.isNotBlank()) {
                                        Text(sug.reason, style = MaterialTheme.typography.bodySmall, color = CvParchment.copy(alpha = 0.85f))
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TextButton(onClick = { repo.acceptOracleSuggestion(sug) }) {
                                            Text("Accept", color = CvParchmentLight, fontWeight = FontWeight.Bold)
                                        }
                                        TextButton(onClick = { repo.dismissOracleSuggestion(sug) }) {
                                            Text("Dismiss", color = CvParchment.copy(alpha = 0.7f))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showOracleDialog = false }) { Text("Close", color = CvParchmentLight, fontWeight = FontWeight.Bold) }
            },
        )
    }

    // Preferred Place Prompt Dialog
    state.pendingPlacePrompt?.let { prompt ->
        AlertDialog(
            onDismissRequest = { repo.dismissPreferredPlacePrompt(false) },
            containerColor = CvParchmentLight,
            title = { Text("Preferred Location", fontWeight = FontWeight.Bold, color = CvObsidian) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(prompt.question, color = CvObsidian, fontWeight = FontWeight.Medium)
                    OutlinedTextField(
                        value = placePromptAnswer,
                        onValueChange = { placePromptAnswer = it },
                        label = { Text("e.g. Food Lion or address") },
                        singleLine = true,
                    )
                    Text(
                        "Saved for all future ${prompt.category} quests near your Home.",
                        style = MaterialTheme.typography.bodySmall,
                        color = CvMutedInk,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    placePromptAnswer = ""
                    repo.dismissPreferredPlacePrompt(true)
                }) { Text("Use Home", color = CvMutedInk) }
            },
            confirmButton = {
                Button(
                    onClick = {
                        repo.submitPreferredPlaceAnswer(prompt, placePromptAnswer)
                        placePromptAnswer = ""
                    },
                    enabled = placePromptAnswer.isNotBlank() && !state.resolvingPlace,
                    colors = ButtonDefaults.buttonColors(containerColor = CvCrimson, contentColor = CvParchmentLight),
                ) { Text(if (state.resolvingPlace) "Finding..." else "Save") }
            },
        )
    }

    // Edit Quest Dialog
    editingQuest?.let { q ->
        var title by remember(q.id) { mutableStateOf(q.title) }
        var notes by remember(q.id) { mutableStateOf(q.notes) }
        var dueLbl by remember(q.id) { mutableStateOf(q.dueLabel) }
        var locLbl by remember(q.id) { mutableStateOf(q.location?.label.orEmpty()) }
        var importance by remember(q.id) { mutableIntStateOf(q.importance) }
        AlertDialog(
            onDismissRequest = { editingQuest = null },
            containerColor = CvParchmentLight,
            title = { Text("Edit Quest", fontWeight = FontWeight.Bold, color = CvObsidian) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Title") }, singleLine = true)
                    OutlinedTextField(value = notes, onValueChange = { notes = it }, label = { Text("Notes") })
                    OutlinedTextField(value = dueLbl, onValueChange = { dueLbl = it }, label = { Text("Due") }, singleLine = true)
                    OutlinedTextField(value = locLbl, onValueChange = { locLbl = it }, label = { Text("Location") }, singleLine = true)
                    Text("Importance: $importance (${ClairvoyanceProtocol.xpForImportance(importance)} XP)", fontWeight = FontWeight.Bold, color = CvObsidian)
                    Slider(
                        value = importance.toFloat(),
                        onValueChange = { importance = it.toInt().coerceIn(1, 5) },
                        valueRange = 1f..5f,
                        steps = 3,
                        colors = SliderDefaults.colors(thumbColor = CvCrimson, activeTrackColor = CvCrimson),
                    )
                    TextButton(
                        onClick = {
                            repo.deleteQuest(q)
                            editingQuest = null
                        },
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = null, tint = CvCrimson)
                        Spacer(Modifier.width(4.dp))
                        Text("Delete Quest", color = CvCrimson)
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { editingQuest = null }) { Text("Cancel", color = CvMutedInk) }
            },
            confirmButton = {
                Button(
                    onClick = {
                        repo.updateQuest(
                            q.copy(
                                title = title.trim().ifEmpty { q.title },
                                notes = notes.trim(),
                                dueLabel = dueLbl.trim().ifEmpty { q.dueLabel },
                                importance = importance,
                                location = if (locLbl.isNotBlank()) {
                                    (q.location ?: CvPlace(locLbl, 0.0, 0.0)).copy(label = locLbl.trim())
                                } else null,
                            ),
                        )
                        editingQuest = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CvCrimson, contentColor = CvParchmentLight),
                ) { Text("Save") }
            },
        )
    }

    // Privacy & Integrations Settings Dialog
    if (showSettingsDialog) {
        var geminiInput by remember { mutableStateOf(repo.store.getToken(ClairvoyanceStore.TOKEN_GEMINI).orEmpty()) }
        var todoistInput by remember { mutableStateOf(repo.store.getToken(ClairvoyanceStore.TOKEN_TODOIST).orEmpty()) }
        var ticktickInput by remember { mutableStateOf(repo.store.getToken(ClairvoyanceStore.TOKEN_TICKTICK).orEmpty()) }
        var gtasksInput by remember { mutableStateOf(repo.store.getToken(ClairvoyanceStore.TOKEN_GTASKS).orEmpty()) }
        val st = state.settings
        AlertDialog(
            onDismissRequest = { showSettingsDialog = false },
            containerColor = CvParchmentLight,
            title = { Text("Privacy & Integrations", fontWeight = FontWeight.Bold, color = CvObsidian) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Toggle each data source individually. Sensors sleep when app & watch are closed.", style = MaterialTheme.typography.bodySmall, color = CvMutedInk)
                    Button(
                        onClick = { repo.setHomeFromCurrentLocation() },
                        colors = ButtonDefaults.buttonColors(containerColor = CvSage, contentColor = Color.White),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Default.MyLocation, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(st.homeLocation?.let { "Home: ${it.label}" } ?: "Set Home from GPS")
                    }
                    ToggleRow("Android Calendar (read-only)", st.calendarEnabled) {
                        if (it) onRequestPermission(Manifest.permission.READ_CALENDAR)
                        repo.store.update { s -> s.copy(calendarEnabled = it) }
                    }
                    ToggleRow("Todoist Tasks", st.todoistEnabled) { repo.store.update { s -> s.copy(todoistEnabled = it) } }
                    ToggleRow("TickTick Tasks", st.ticktickEnabled) { repo.store.update { s -> s.copy(ticktickEnabled = it) } }
                    ToggleRow("Google Tasks", st.googleTasksEnabled) { repo.store.update { s -> s.copy(googleTasksEnabled = it) } }
                    ToggleRow("Gmail Oracle Context", st.gmailContextEnabled) { repo.store.update { s -> s.copy(gmailContextEnabled = it) } }
                    ToggleRow("SMS Context (contacts only)", st.smsContextEnabled) {
                        if (it) onRequestPermission(Manifest.permission.READ_SMS)
                        repo.store.update { s -> s.copy(smsContextEnabled = it) }
                    }
                    ToggleRow("Contact Addresses", st.contactsContextEnabled) {
                        if (it) onRequestPermission(Manifest.permission.READ_CONTACTS)
                        repo.store.update { s -> s.copy(contactsContextEnabled = it) }
                    }
                    ToggleRow("5-min Arrival Notification", st.arrivalNotifyEnabled) { repo.store.update { s -> s.copy(arrivalNotifyEnabled = it) } }
                    HorizontalDivider(color = CvObsidian.copy(alpha = 0.15f))
                    OutlinedTextField(value = geminiInput, onValueChange = { geminiInput = it }, label = { Text("Gemini API Key") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
                    OutlinedTextField(value = todoistInput, onValueChange = { todoistInput = it }, label = { Text("Todoist Token") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
                    OutlinedTextField(value = ticktickInput, onValueChange = { ticktickInput = it }, label = { Text("TickTick Token") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
                    OutlinedTextField(value = gtasksInput, onValueChange = { gtasksInput = it }, label = { Text("Google Tasks / Gmail Token") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        repo.store.saveToken(ClairvoyanceStore.TOKEN_GEMINI, geminiInput)
                        repo.store.saveToken(ClairvoyanceStore.TOKEN_TODOIST, todoistInput)
                        repo.store.saveToken(ClairvoyanceStore.TOKEN_TICKTICK, ticktickInput)
                        repo.store.saveToken(ClairvoyanceStore.TOKEN_GTASKS, gtasksInput)
                        showSettingsDialog = false
                        scope.launch { repo.refreshAll(pushToWatch = state.watchActive) }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CvCrimson, contentColor = CvParchmentLight),
                ) { Text("Save") }
            },
        )
    }
}

@Composable
private fun ClairvoyanceCompassHeader(
    headingDeg: Float,
    pois: List<ClairvoyanceProtocol.NearbyPoi>,
    onPanBy: (Float) -> Unit,
    onResetPan: () -> Unit,
    hasManualPan: Boolean,
) {
    val fovDeg = 90f
    val focused = remember(headingDeg, pois) {
        pois.minByOrNull { p ->
            var d = abs(p.bearingDeg - headingDeg)
            if (d > 180f) d = 360f - d
            d
        }?.takeIf { p ->
            var d = abs(p.bearingDeg - headingDeg)
            if (d > 180f) d = 360f - d
            d <= 18f
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(CvParchment)
            .pointerInput(Unit) {
                detectHorizontalDragGestures { _, dragAmount -> onPanBy(dragAmount) }
            }
            .clickable(enabled = hasManualPan) { onResetPan() }
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = focused?.let { ClairvoyanceProtocol.formatDistanceImperial(it.distanceMeters) }
                ?: "${headingDeg.toInt()}°",
            style = MaterialTheme.typography.labelSmall,
            color = CvMutedInk,
            fontWeight = FontWeight.Bold,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(42.dp)
                .padding(horizontal = 16.dp),
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val cy = size.height / 2f
                // Compass bar
                drawLine(CvObsidian.copy(alpha = 0.25f), Offset(0f, cy), Offset(w, cy), strokeWidth = 2.5f, cap = StrokeCap.Round)
                drawLine(CvObsidian, Offset(w / 2f, 4f), Offset(w / 2f, size.height - 4f), strokeWidth = 2f)

                val cardinals = listOf(0 to "N", 90 to "E", 180 to "S", 270 to "W")
                for ((deg, _) in cardinals) {
                    var delta = deg - headingDeg
                    if (delta > 180f) delta -= 360f
                    if (delta < -180f) delta += 360f
                    if (abs(delta) <= fovDeg / 2f) {
                        val x = w / 2f + (delta / (fovDeg / 2f)) * (w / 2f)
                        drawLine(CvObsidian, Offset(x, cy - 8f), Offset(x, cy + 8f), strokeWidth = 3f)
                    }
                }

                for (p in pois.take(16)) {
                    var delta = p.bearingDeg - headingDeg
                    if (delta > 180f) delta -= 360f
                    if (delta < -180f) delta += 360f
                    if (abs(delta) <= fovDeg / 2f) {
                        val x = w / 2f + (delta / (fovDeg / 2f)) * (w / 2f)
                        val isDest = p.iconId == ClairvoyanceProtocol.ICON_QUEST_MARKER
                        if (isDest) {
                            val marker = Path().apply {
                                moveTo(x, cy - 15f)
                                lineTo(x + 9f, cy - 2f)
                                lineTo(x, cy + 14f)
                                lineTo(x - 9f, cy - 2f)
                                close()
                            }
                            drawPath(marker, CvCrimson)
                            drawPath(marker, CvObsidian, style = Stroke(width = 2.5f))
                        } else {
                            drawCircle(CvSage, radius = 6f, center = Offset(x, cy))
                            drawCircle(CvObsidian, radius = 6f, center = Offset(x, cy), style = Stroke(width = 2f))
                        }
                    }
                }
            }
        }
        Text(
            text = focused?.name ?: if (hasManualPan) "Tap compass to recenter" else "Face a direction to inspect POIs",
            style = MaterialTheme.typography.bodySmall,
            color = if (focused != null) CvObsidian else CvMutedInk,
            fontWeight = if (focused != null) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun XpBarDivider(
    progress: ClairvoyanceProtocol.XpLevelProgress,
    lastXpGain: Int,
    leveledUpTo: Int?,
    onDismissBanner: () -> Unit,
) {
    val frac = (progress.xpInLevel.toFloat() / progress.xpForNextLevel.coerceAtLeast(1)).coerceIn(0f, 1f)
    Column(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(10.dp)
                .background(CvObsidian),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(frac)
                    .height(10.dp)
                    .background(CvSage),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(CvObsidian)
                .padding(horizontal = 14.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("LVL ${progress.level}", color = CvParchment, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
            Text("${progress.xpInLevel} / ${progress.xpForNextLevel} XP", color = CvParchment.copy(alpha = 0.8f), style = MaterialTheme.typography.labelSmall)
        }
        AnimatedVisibility(visible = lastXpGain > 0) {
            Surface(
                color = CvCrimson,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onDismissBanner() },
            ) {
                Text(
                    text = if (leveledUpTo != null) "LEVEL UP! Level $leveledUpTo (+$lastXpGain XP)" else "Quest Complete! +$lastXpGain XP",
                    color = CvParchmentLight,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun QuestRowCard(
    quest: CvQuest,
    isActive: Boolean,
    onSelect: () -> Unit,
    onSetActive: () -> Unit,
    onComplete: () -> Unit,
) {
    Surface(
        color = if (isActive) Color(0xFFF0D9CF) else CvParchmentLight,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(if (isActive) 2.dp else 1.dp, if (isActive) CvCrimson else CvObsidian.copy(alpha = 0.16f)),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onSelect() },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clickable { onSetActive() },
                contentAlignment = Alignment.Center,
            ) {
                if (isActive) {
                    SkyrimQuestMarker(size = 26.dp, fill = CvCrimson, stroke = CvObsidian)
                } else {
                    ImportanceDiamondIcon(importance = quest.importance, size = 24.dp, color = CvCrimson)
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${quest.dueLabel} · ${quest.location?.label ?: "Home"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isActive) CvCrimson else CvMutedInk,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = quest.title,
                    fontWeight = FontWeight.Bold,
                    color = CvObsidian,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "+${ClairvoyanceProtocol.xpForImportance(quest.importance)} XP · Imp ${quest.importance}",
                    style = MaterialTheme.typography.labelSmall,
                    color = CvSage,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(CvSage.copy(alpha = 0.18f))
                    .border(1.5.dp, CvSage, CircleShape)
                    .clickable { onComplete() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Default.Check, contentDescription = "Complete Quest", tint = CvObsidian, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun SortChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        color = if (selected) CvCrimson else CvParchmentLight,
        shape = RoundedCornerShape(99.dp),
        border = BorderStroke(1.dp, if (selected) CvCrimson else CvObsidian.copy(alpha = 0.2f)),
        modifier = Modifier.clickable { onClick() },
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) CvParchmentLight else CvObsidian,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        )
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = CvObsidian, modifier = Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedThumbColor = CvParchmentLight, checkedTrackColor = CvCrimson),
        )
    }
}

@Composable
private fun SkyrimQuestMarker(size: Dp, fill: Color, stroke: Color) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val topDiamond = Path().apply {
            moveTo(w / 2f, h * 0.04f)
            lineTo(w * 0.66f, h * 0.26f)
            lineTo(w / 2f, h * 0.42f)
            lineTo(w * 0.34f, h * 0.26f)
            close()
        }
        val arrow = Path().apply {
            moveTo(w * 0.16f, h * 0.30f)
            lineTo(w / 2f, h * 0.50f)
            lineTo(w * 0.84f, h * 0.30f)
            lineTo(w / 2f, h * 0.96f)
            close()
        }
        drawPath(topDiamond, fill)
        drawPath(topDiamond, stroke, style = Stroke(width = 2f, join = StrokeJoin.Miter))
        drawPath(arrow, fill)
        drawPath(arrow, stroke, style = Stroke(width = 2f, join = StrokeJoin.Miter))
    }
}

@Composable
fun ImportanceDiamondIcon(importance: Int, size: Dp, color: Color) {
    val imp = importance.coerceIn(1, 5)
    Canvas(modifier = Modifier.size(size)) {
        val cx = this.size.width / 2f
        val cy = this.size.height / 2f
        val r = (this.size.minDimension / 2f) * (0.45f + imp * 0.09f)
        fun diamond(rad: Float): Path = Path().apply {
            moveTo(cx, cy - rad)
            lineTo(cx + rad * 0.85f, cy)
            lineTo(cx, cy + rad)
            lineTo(cx - rad * 0.85f, cy)
            close()
        }
        drawPath(diamond(r), color, style = Stroke(width = if (imp >= 4) 2.6f else 2f))
        if (imp >= 2) {
            drawCircle(color, radius = 2.2f, center = Offset(cx, cy))
        }
        if (imp >= 3) {
            drawPath(diamond(r * 0.52f), color)
        }
        if (imp >= 4) {
            drawLine(color, Offset(cx - r * 1.05f, cy), Offset(cx - r * 0.72f, cy), strokeWidth = 2f, cap = StrokeCap.Round)
            drawLine(color, Offset(cx + r * 0.72f, cy), Offset(cx + r * 1.05f, cy), strokeWidth = 2f, cap = StrokeCap.Round)
        }
        if (imp == 5) {
            drawLine(color, Offset(cx, cy - r * 1.15f), Offset(cx, cy - r * 0.88f), strokeWidth = 2f, cap = StrokeCap.Round)
            drawLine(color, Offset(cx, cy + r * 0.88f), Offset(cx, cy + r * 1.15f), strokeWidth = 2f, cap = StrokeCap.Round)
        }
    }
}
