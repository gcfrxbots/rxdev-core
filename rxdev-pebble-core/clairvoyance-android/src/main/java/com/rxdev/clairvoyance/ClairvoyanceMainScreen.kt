package com.rxdev.clairvoyance

import android.Manifest
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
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
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.keepebble.core.clairvoyance.ClairvoyanceProtocol
import com.keepebble.core.clairvoyance.ClairvoyanceProtocol.PoiCategory
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

// TES Oblivion / Skyrim brass & parchment accents
private val CvBrass = Color(0xFFC8A054)
private val CvBrassDark = Color(0xFF8C6930)
private val CvScrollEdge = Color(0xFFE9DAC0)
private val CvWoodRoller = Color(0xFF4A2525)

private fun OblivionShape(bevelDp: Float = 8f) = GenericShape { size, _ ->
    val b = (bevelDp * 2.4f).coerceAtMost(minOf(size.width, size.height) / 3f)
    moveTo(b, 0f)
    lineTo(size.width - b, 0f)
    lineTo(size.width, b)
    lineTo(size.width, size.height - b)
    lineTo(size.width - b, size.height)
    lineTo(b, size.height)
    lineTo(0f, size.height - b)
    lineTo(0f, b)
    close()
}

private data class TokenGuide(
    val title: String,
    val steps: String,
    val url: String,
)

@Composable
fun ClairvoyanceMainScreen(
    state: CvUiState,
    arrivalPromptQuestId: String?,
    repo: ClairvoyanceRepository,
    onRequestPermission: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var manualPanDeg by remember { mutableFloatStateOf(0f) }
    var showNewQuestScroll by remember { mutableStateOf(false) }
    var showManualDialog by remember { mutableStateOf(false) }
    var showOracleDialog by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var activeTokenGuide by remember { mutableStateOf<TokenGuide?>(null) }
    var editingQuest by remember { mutableStateOf<CvQuest?>(null) }
    var pendingCompassDest by remember { mutableStateOf<ClairvoyanceProtocol.NearbyPoi?>(null) }
    var confirmOffLocQuest by remember {
        mutableStateOf(
            arrivalPromptQuestId?.let { id -> state.quests.firstOrNull { it.id == id } },
        )
    }
    var placePromptAnswer by remember { mutableStateOf("") }

    Scaffold(
        containerColor = CvParchment,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        floatingActionButton = {
            OblivionButton(
                onClick = { showNewQuestScroll = true },
                containerColor = CvCrimson,
                contentColor = CvParchmentLight,
                innerBorderColor = CvBrass.copy(alpha = 0.75f),
                bevelDp = 9f,
                modifier = Modifier.navigationBarsPadding(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ImportanceDiamondIcon(importance = 3, size = 20.dp, color = CvParchmentLight)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "New Quest",
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.6.sp,
                        fontSize = 15.sp,
                    )
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            // Seamless obsidian status bar + compact RPG header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(CvObsidian)
                    .statusBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SkyrimQuestMarker(size = 20.dp, fill = CvParchment, stroke = CvCrimson)
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "CLAIRVOYANCE",
                            fontFamily = FontFamily.Serif,
                            color = CvParchment,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 2.sp,
                            fontSize = 15.sp,
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { scope.launch { repo.refreshAll(pushToWatch = state.watchActive) } },
                        modifier = Modifier.size(36.dp),
                    ) {
                        if (state.syncing) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = CvBrass)
                        } else {
                            RpgRefreshIcon(size = 22.dp, color = CvParchment, accent = CvBrass)
                        }
                    }
                    IconButton(
                        onClick = { showSettingsDialog = true },
                        modifier = Modifier.size(36.dp),
                    ) {
                        RpgSettingsIcon(size = 22.dp, color = CvParchment, accent = CvBrass)
                    }
                }
            }

            // Thin antique brass trim below top bar
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(CvBrassDark),
            )

            // Live Skyrim Compass Header with Pebble-matched smoothing, scaling, tap-to-pause & POI tap
            ClairvoyanceCompassHeader(
                headingDeg = (state.headingDeg + manualPanDeg + 360f) % 360f,
                pois = state.pois,
                rangeMeters = state.rangeMeters,
                pauseHold = pendingCompassDest != null,
                onPanBy = { dx -> manualPanDeg = (manualPanDeg - dx * 0.25f) % 360f },
                onResetPan = { manualPanDeg = 0f },
                hasManualPan = abs(manualPanDeg) > 1f,
                onSelectPoi = { poi -> pendingCompassDest = poi },
            )

            // Experience Bar Dividing Line
            XpBarDivider(
                progress = state.xpProgress,
                lastXpGain = state.lastXpGain,
                leveledUpTo = state.leveledUpTo,
                onDismissBanner = { repo.clearXpBanner() },
            )

            // Section header with ornate diamond divider & Oblivion sort plaques
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ImportanceDiamondIcon(importance = 1, size = 12.dp, color = CvCrimson)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "QUEST LOG (${state.quests.size})",
                        fontFamily = FontFamily.Serif,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = CvObsidian,
                        letterSpacing = 1.2.sp,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OblivionSortTab(
                        label = "Soonest",
                        selected = state.settings.sortMode == QuestSortMode.CHRONOLOGICAL.name,
                        onClick = { repo.setSortMode(QuestSortMode.CHRONOLOGICAL) },
                    )
                    OblivionSortTab(
                        label = "Priority",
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
                        .padding(horizontal = 28.dp, vertical = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    OblivionCard(
                        borderColor = CvBrassDark,
                        containerColor = CvParchmentLight,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            ImportanceDiamondIcon(importance = 5, size = 48.dp, color = CvCrimson)
                            Spacer(Modifier.height(10.dp))
                            OrnateDividerLine(widthDp = 120.dp, color = CvBrassDark)
                            Spacer(Modifier.height(10.dp))
                            Text(
                                text = "Journal Empty",
                                fontFamily = FontFamily.Serif,
                                fontWeight = FontWeight.Bold,
                                color = CvObsidian,
                                fontSize = 20.sp,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "No quests await you, traveler. Unroll the New Quest scroll below to chart a task or consult the Oracle.",
                                style = MaterialTheme.typography.bodySmall,
                                color = CvMutedInk,
                                textAlign = TextAlign.Center,
                                lineHeight = 18.sp,
                            )
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 92.dp, top = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(state.quests, key = { it.id }) { q ->
                        val isActive = q.id == state.settings.activeQuestId
                        if (q.isTemporary) {
                            TempQuestRowCard(
                                quest = q,
                                onSelect = { editingQuest = q },
                                onComplete = {
                                    if (repo.isUserAtQuest(q)) {
                                        repo.completeQuest(q)
                                    } else {
                                        confirmOffLocQuest = q
                                    }
                                },
                            )
                        } else {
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
    }

    // Animated Unrolling Scroll for "New Quest"
    if (showNewQuestScroll) {
        UnrollingScrollDialog(
            onDismiss = { showNewQuestScroll = false },
            onAddManual = {
                showNewQuestScroll = false
                showManualDialog = true
            },
            onConsultOracle = {
                showNewQuestScroll = false
                repo.consultOracle(pushToWatch = false)
                showOracleDialog = true
            },
        )
    }

    // Off-location completion guard
    confirmOffLocQuest?.let { q ->
        AlertDialog(
            onDismissRequest = { confirmOffLocQuest = null },
            shape = OblivionShape(10f),
            containerColor = CvParchmentLight,
            title = {
                Text("Away From Quest Marker", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, color = CvObsidian)
            },
            text = {
                Text(
                    "You aren't at ${q.location?.label ?: "this quest's location"}. Are you certain you completed \"${q.title}\"?",
                    color = CvMutedInk,
                )
            },
            dismissButton = {
                TextButton(onClick = { confirmOffLocQuest = null }) {
                    Text("Cancel", fontFamily = FontFamily.Serif, color = CvMutedInk)
                }
            },
            confirmButton = {
                OblivionButton(
                    onClick = {
                        repo.completeQuest(q)
                        confirmOffLocQuest = null
                    },
                    containerColor = CvCrimson,
                    contentColor = CvParchmentLight,
                ) {
                    Text(
                        "Complete (+${if (q.isTemporary) 25 else ClairvoyanceProtocol.xpForImportance(q.importance)} XP)",
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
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
            shape = OblivionShape(10f),
            containerColor = CvParchmentLight,
            title = { Text("Inscribe New Quest", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, color = CvObsidian) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Quest Title") }, singleLine = true)
                    OutlinedTextField(value = notes, onValueChange = { notes = it }, label = { Text("Notes (optional)") })
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Importance: $importance", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, color = CvObsidian)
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
                TextButton(onClick = { showManualDialog = false }) { Text("Cancel", fontFamily = FontFamily.Serif, color = CvMutedInk) }
            },
            confirmButton = {
                OblivionButton(
                    onClick = {
                        if (title.isNotBlank()) {
                            repo.addManualQuest(title, notes, importance)
                            showManualDialog = false
                        }
                    },
                    containerColor = CvCrimson,
                    contentColor = CvParchmentLight,
                ) {
                    Text("Add Quest", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp))
                }
            },
        )
    }

    // Consult Oracle Dialog (up to 10 Gemini quests in Crimson Oblivion frame)
    if (showOracleDialog) {
        AlertDialog(
            onDismissRequest = { showOracleDialog = false },
            shape = OblivionShape(10f),
            containerColor = CvCrimson,
            titleContentColor = CvParchmentLight,
            textContentColor = CvParchment,
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = CvBrass)
                    Spacer(Modifier.width(8.dp))
                    Text("The Oracle (${state.oracleSuggestions.size})", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold)
                }
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (state.oracleLoading) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = CvBrass)
                            Spacer(Modifier.width(8.dp))
                            Text("Reading emails, texts & omens...")
                        }
                    } else if (state.oracleSuggestions.isEmpty()) {
                        Text("No visions found. Check your Gemini key and enabled sources in Settings.")
                    } else {
                        state.oracleSuggestions.forEach { sug ->
                            Surface(
                                color = CvObsidian.copy(alpha = 0.4f),
                                shape = OblivionShape(6f),
                                border = BorderStroke(1.dp, CvBrass.copy(alpha = 0.5f)),
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        ImportanceDiamondIcon(importance = sug.importance, size = 18.dp, color = CvBrass)
                                        Spacer(Modifier.width(6.dp))
                                        Text(sug.title, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, color = CvParchmentLight, modifier = Modifier.weight(1f))
                                    }
                                    Text("${sug.dueLabel} · ${sug.location?.label ?: if (sug.needsLocationPrompt) "Ask location" else "Home"}", style = MaterialTheme.typography.labelSmall, color = CvParchment)
                                    if (sug.reason.isNotBlank()) {
                                        Text(sug.reason, style = MaterialTheme.typography.bodySmall, color = CvParchment.copy(alpha = 0.85f))
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TextButton(onClick = { repo.acceptOracleSuggestion(sug) }) {
                                            Text("Accept", fontFamily = FontFamily.Serif, color = CvBrass, fontWeight = FontWeight.Bold)
                                        }
                                        TextButton(onClick = { repo.dismissOracleSuggestion(sug) }) {
                                            Text("Dismiss", fontFamily = FontFamily.Serif, color = CvParchment.copy(alpha = 0.7f))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showOracleDialog = false }) {
                    Text("Close", fontFamily = FontFamily.Serif, color = CvParchmentLight, fontWeight = FontWeight.Bold)
                }
            },
        )
    }

    // Preferred Place Prompt Dialog
    state.pendingPlacePrompt?.let { prompt ->
        AlertDialog(
            onDismissRequest = { repo.dismissPreferredPlacePrompt(false) },
            shape = OblivionShape(10f),
            containerColor = CvParchmentLight,
            title = { Text("Preferred Location", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, color = CvObsidian) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(prompt.question, color = CvObsidian, fontWeight = FontWeight.Medium)
                    OutlinedTextField(
                        value = placePromptAnswer,
                        onValueChange = { placePromptAnswer = it },
                        label = { Text("e.g. Food Lion or address") },
                        singleLine = true,
                    )
                    Text("Saved for all future ${prompt.category} quests near your Home.", style = MaterialTheme.typography.bodySmall, color = CvMutedInk)
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    placePromptAnswer = ""
                    repo.dismissPreferredPlacePrompt(true)
                }) { Text("Use Home", fontFamily = FontFamily.Serif, color = CvMutedInk) }
            },
            confirmButton = {
                OblivionButton(
                    onClick = {
                        repo.submitPreferredPlaceAnswer(prompt, placePromptAnswer)
                        placePromptAnswer = ""
                    },
                    enabled = placePromptAnswer.isNotBlank() && !state.resolvingPlace,
                    containerColor = CvCrimson,
                    contentColor = CvParchmentLight,
                ) {
                    Text(if (state.resolvingPlace) "Finding..." else "Save", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp))
                }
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
            shape = OblivionShape(10f),
            containerColor = CvParchmentLight,
            title = { Text("Edit Quest", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, color = CvObsidian) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Title") }, singleLine = true)
                    OutlinedTextField(value = notes, onValueChange = { notes = it }, label = { Text("Notes") })
                    OutlinedTextField(value = dueLbl, onValueChange = { dueLbl = it }, label = { Text("Due") }, singleLine = true)
                    OutlinedTextField(value = locLbl, onValueChange = { locLbl = it }, label = { Text("Location") }, singleLine = true)
                    Text("Importance: $importance (${ClairvoyanceProtocol.xpForImportance(importance)} XP)", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, color = CvObsidian)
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
                        Text("Abandon Quest", fontFamily = FontFamily.Serif, color = CvCrimson)
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { editingQuest = null }) { Text("Cancel", fontFamily = FontFamily.Serif, color = CvMutedInk) }
            },
            confirmButton = {
                OblivionButton(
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
                    containerColor = CvCrimson,
                    contentColor = CvParchmentLight,
                ) {
                    Text("Save", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp))
                }
            },
        )
    }

    // Compass Tap Destination Confirmation Dialog
    pendingCompassDest?.let { poi ->
        AlertDialog(
            onDismissRequest = { pendingCompassDest = null },
            shape = OblivionShape(10f),
            containerColor = CvParchmentLight,
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SkyrimQuestMarker(size = 22.dp, fill = CvCrimson, stroke = CvObsidian)
                    Spacer(Modifier.width(8.dp))
                    Text("Set Destination", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, color = CvObsidian)
                }
            },
            text = {
                Text(
                    "Set destination to ${poi.name}?\n\nAdds a temporary journey quest (+25 XP) to the top of your log and starts Google Maps navigation.",
                    color = CvObsidian,
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            dismissButton = {
                TextButton(onClick = { pendingCompassDest = null }) {
                    Text("Cancel", fontFamily = FontFamily.Serif, color = CvMutedInk)
                }
            },
            confirmButton = {
                OblivionButton(
                    onClick = {
                        repo.setDestinationFromCompass(poi)
                        pendingCompassDest = null
                    },
                    containerColor = CvCrimson,
                    contentColor = CvParchmentLight,
                ) {
                    Text("Navigate", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp))
                }
            },
        )
    }

    // Privacy & Integrations Settings Dialog with snappy local toggles, auto token guides & RxDev Core import
    if (showSettingsDialog) {
        val initialSt = remember(showSettingsDialog) { state.settings }
        var calOn by remember(showSettingsDialog) { mutableStateOf(initialSt.calendarEnabled) }
        var todoistOn by remember(showSettingsDialog) { mutableStateOf(initialSt.todoistEnabled) }
        var ticktickOn by remember(showSettingsDialog) { mutableStateOf(initialSt.ticktickEnabled) }
        var gtasksOn by remember(showSettingsDialog) { mutableStateOf(initialSt.googleTasksEnabled) }
        var gmailOn by remember(showSettingsDialog) { mutableStateOf(initialSt.gmailContextEnabled) }
        var smsOn by remember(showSettingsDialog) { mutableStateOf(initialSt.smsContextEnabled) }
        var contactsOn by remember(showSettingsDialog) { mutableStateOf(initialSt.contactsContextEnabled) }
        var arrivalOn by remember(showSettingsDialog) { mutableStateOf(initialSt.arrivalNotifyEnabled) }

        var geminiInput by remember(showSettingsDialog) { mutableStateOf(repo.store.getToken(ClairvoyanceStore.TOKEN_GEMINI).orEmpty()) }
        var todoistInput by remember(showSettingsDialog) { mutableStateOf(repo.store.getToken(ClairvoyanceStore.TOKEN_TODOIST).orEmpty()) }
        var ticktickInput by remember(showSettingsDialog) { mutableStateOf(repo.store.getToken(ClairvoyanceStore.TOKEN_TICKTICK).orEmpty()) }
        var gtasksInput by remember(showSettingsDialog) { mutableStateOf(repo.store.getToken(ClairvoyanceStore.TOKEN_GTASKS).orEmpty()) }
        var importStatus by remember(showSettingsDialog) { mutableStateOf<String?>(null) }

        val geminiGuide = TokenGuide(
            title = "Gemini API Key",
            steps = "1. Open Google AI Studio via the link below.\n2. Sign in with Google.\n3. Tap 'Create API key' and copy the key (starts with AIza...).\n4. Paste it here and tap Save.",
            url = "https://aistudio.google.com/apikey",
        )
        val todoistGuide = TokenGuide(
            title = "Todoist API Token",
            steps = "1. Open Todoist Settings → Integrations → Developer.\n2. Under 'API token', copy your personal token.\n3. Paste it here and tap Save.",
            url = "https://app.todoist.com/app/settings/integrations/developer",
        )
        val ticktickGuide = TokenGuide(
            title = "TickTick OAuth Token",
            steps = "1. Open the TickTick Developer Portal → Manage Apps.\n2. Create a personal app (redirect URL: https://localhost).\n3. Authorize your account to generate an OAuth access token.\n4. Paste it here and tap Save.",
            url = "https://developer.ticktick.com/manage",
        )
        val gtasksGuide = TokenGuide(
            title = "Google Tasks & Gmail Token",
            steps = "1. Open Google OAuth 2.0 Playground below.\n2. Select Google Tasks API v1 (tasks) and optionally Gmail API v1 (gmail.readonly).\n3. Click 'Authorize APIs' → 'Exchange authorization code for tokens'.\n4. Copy the Access token (powers both Tasks & Gmail!) and paste it here.",
            url = "https://developers.google.com/oauthplayground",
        )

        AlertDialog(
            onDismissRequest = { showSettingsDialog = false },
            shape = OblivionShape(10f),
            containerColor = CvParchmentLight,
            title = { Text("Privacy & Integrations", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, color = CvObsidian) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Toggle each data source individually. Sensors sleep when app & watch are closed.", style = MaterialTheme.typography.bodySmall, color = CvMutedInk)
                    OblivionButton(
                        onClick = { repo.setHomeFromCurrentLocation() },
                        containerColor = CvSage,
                        contentColor = Color.White,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Default.MyLocation, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(state.settings.homeLocation?.let { "Home: ${it.label}" } ?: "Set Home from GPS", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold)
                        }
                    }
                    ToggleRow("Android Calendar (read-only)", calOn) {
                        calOn = it
                        if (it) onRequestPermission(Manifest.permission.READ_CALENDAR)
                        repo.updateSettings { s -> s.copy(calendarEnabled = it) }
                    }
                    ToggleRow("Todoist Tasks", todoistOn) {
                        todoistOn = it
                        repo.updateSettings { s -> s.copy(todoistEnabled = it) }
                        if (it && todoistInput.isBlank()) activeTokenGuide = todoistGuide
                    }
                    ToggleRow("TickTick Tasks", ticktickOn) {
                        ticktickOn = it
                        repo.updateSettings { s -> s.copy(ticktickEnabled = it) }
                        if (it && ticktickInput.isBlank()) activeTokenGuide = ticktickGuide
                    }
                    ToggleRow("Google Tasks", gtasksOn) {
                        gtasksOn = it
                        repo.updateSettings { s -> s.copy(googleTasksEnabled = it) }
                        if (it && gtasksInput.isBlank()) activeTokenGuide = gtasksGuide
                    }
                    ToggleRow("Gmail Oracle Context", gmailOn) {
                        gmailOn = it
                        repo.updateSettings { s -> s.copy(gmailContextEnabled = it) }
                        if (it && gtasksInput.isBlank()) activeTokenGuide = gtasksGuide
                    }
                    ToggleRow("SMS Context (contacts only)", smsOn) {
                        smsOn = it
                        if (it) onRequestPermission(Manifest.permission.READ_SMS)
                        repo.updateSettings { s -> s.copy(smsContextEnabled = it) }
                    }
                    ToggleRow("Contact Addresses", contactsOn) {
                        contactsOn = it
                        if (it) onRequestPermission(Manifest.permission.READ_CONTACTS)
                        repo.updateSettings { s -> s.copy(contactsContextEnabled = it) }
                    }
                    ToggleRow("5-min Arrival Notification", arrivalOn) {
                        arrivalOn = it
                        repo.updateSettings { s -> s.copy(arrivalNotifyEnabled = it) }
                    }
                    HorizontalDivider(color = CvBrassDark.copy(alpha = 0.4f))
                    OblivionButton(
                        onClick = {
                            val imported = repo.importTokensFromRxDevCore()
                            if (imported >= 0) {
                                geminiInput = repo.store.getToken(ClairvoyanceStore.TOKEN_GEMINI).orEmpty()
                                todoistInput = repo.store.getToken(ClairvoyanceStore.TOKEN_TODOIST).orEmpty()
                                ticktickInput = repo.store.getToken(ClairvoyanceStore.TOKEN_TICKTICK).orEmpty()
                                gtasksInput = repo.store.getToken(ClairvoyanceStore.TOKEN_GTASKS).orEmpty()
                                importStatus = if (imported > 0) "Imported $imported key(s) from RxDev Core." else "No saved keys found in RxDev Core."
                            } else {
                                importStatus = "RxDev Core not found or update Core to v1.16.1+."
                            }
                        },
                        containerColor = CvCrimson,
                        contentColor = CvParchmentLight,
                        innerBorderColor = CvBrass,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "Import Keys from RxDev Core",
                            fontFamily = FontFamily.Serif,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(vertical = 9.dp),
                        )
                    }
                    importStatus?.let { msg ->
                        Text(msg, style = MaterialTheme.typography.bodySmall, color = CvSage, fontWeight = FontWeight.SemiBold)
                    }
                    Text("API Keys & Tokens (tap ⓘ for guide)", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, color = CvObsidian, fontSize = 13.sp)

                    TokenFieldWithInfo(
                        label = "Gemini API Key",
                        value = geminiInput,
                        onValueChange = { geminiInput = it },
                        onInfoClick = { activeTokenGuide = geminiGuide },
                    )
                    TokenFieldWithInfo(
                        label = "Todoist Token",
                        value = todoistInput,
                        onValueChange = { todoistInput = it },
                        onInfoClick = { activeTokenGuide = todoistGuide },
                    )
                    TokenFieldWithInfo(
                        label = "TickTick Token",
                        value = ticktickInput,
                        onValueChange = { ticktickInput = it },
                        onInfoClick = { activeTokenGuide = ticktickGuide },
                    )
                    TokenFieldWithInfo(
                        label = "Google Tasks / Gmail Token",
                        value = gtasksInput,
                        onValueChange = { gtasksInput = it },
                        onInfoClick = { activeTokenGuide = gtasksGuide },
                    )
                }
            },
            confirmButton = {
                OblivionButton(
                    onClick = {
                        repo.store.saveToken(ClairvoyanceStore.TOKEN_GEMINI, geminiInput)
                        repo.store.saveToken(ClairvoyanceStore.TOKEN_TODOIST, todoistInput)
                        repo.store.saveToken(ClairvoyanceStore.TOKEN_TICKTICK, ticktickInput)
                        repo.store.saveToken(ClairvoyanceStore.TOKEN_GTASKS, gtasksInput)
                        showSettingsDialog = false
                        scope.launch { repo.refreshAll(pushToWatch = state.watchActive) }
                    },
                    containerColor = CvCrimson,
                    contentColor = CvParchmentLight,
                ) {
                    Text("Save", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                }
            },
        )
    }

    // Token Instructions Popup
    activeTokenGuide?.let { guide ->
        AlertDialog(
            onDismissRequest = { activeTokenGuide = null },
            shape = OblivionShape(10f),
            containerColor = CvParchmentLight,
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Info, contentDescription = null, tint = CvCrimson)
                    Spacer(Modifier.width(8.dp))
                    Text(guide.title, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, color = CvObsidian)
                }
            },
            text = {
                Text(guide.steps, style = MaterialTheme.typography.bodyMedium, color = CvObsidian, lineHeight = 20.sp)
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(guide.url)))
                        }
                    },
                ) {
                    Text("Open Link", fontFamily = FontFamily.Serif, color = CvCrimson, fontWeight = FontWeight.Bold)
                }
            },
            confirmButton = {
                OblivionButton(
                    onClick = { activeTokenGuide = null },
                    containerColor = CvCrimson,
                    contentColor = CvParchmentLight,
                ) {
                    Text("Got It", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
                }
            },
        )
    }
}

@Composable
private fun TokenFieldWithInfo(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    onInfoClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text(label) },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(4.dp))
        IconButton(onClick = onInfoClick, modifier = Modifier.size(38.dp)) {
            Icon(
                imageVector = Icons.Outlined.Info,
                contentDescription = "How to get $label",
                tint = CvCrimson,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@Composable
private fun UnrollingScrollDialog(
    onDismiss: () -> Unit,
    onAddManual: () -> Unit,
    onConsultOracle: () -> Unit,
) {
    val unroll = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        unroll.animateTo(1f, animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing))
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(CvObsidian.copy(alpha = 0.55f))
                .clickable(onClick = onDismiss),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth(0.86f)
                    .clickable(enabled = false) {},
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Top wooden/crimson scroll roller with antique brass caps
                ScrollRollerBar()

                // Unrolling parchment sheet (pure Y clip reveal, zero fade!)
                val targetHeightDp = 240.dp
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.90f)
                        .height(targetHeightDp * unroll.value)
                        .clipToBounds()
                        .background(CvParchmentLight)
                        .border(width = 2.dp, color = CvBrassDark),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(targetHeightDp)
                            .background(CvParchmentLight)
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = "NEW QUEST",
                                fontFamily = FontFamily.Serif,
                                fontWeight = FontWeight.Bold,
                                fontSize = 19.sp,
                                letterSpacing = 2.sp,
                                color = CvObsidian,
                            )
                            Spacer(Modifier.height(4.dp))
                            OrnateDividerLine(widthDp = 110.dp, color = CvBrassDark)
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            OblivionButton(
                                onClick = onAddManual,
                                containerColor = CvParchment,
                                contentColor = CvObsidian,
                                borderColor = CvObsidian,
                                innerBorderColor = CvBrassDark,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp), tint = CvCrimson)
                                    Spacer(Modifier.width(8.dp))
                                    Text("Add Quest Manually", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                }
                            }
                            OblivionButton(
                                onClick = onConsultOracle,
                                containerColor = CvCrimson,
                                contentColor = CvParchmentLight,
                                borderColor = CvObsidian,
                                innerBorderColor = CvBrass,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp), tint = CvBrass)
                                    Spacer(Modifier.width(8.dp))
                                    Text("Consult Oracle (Gemini)", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                }
                            }
                        }

                        Text(
                            text = "Close Scroll",
                            fontFamily = FontFamily.Serif,
                            fontSize = 12.sp,
                            color = CvMutedInk,
                            modifier = Modifier
                                .clickable(onClick = onDismiss)
                                .padding(vertical = 2.dp),
                        )
                    }
                }

                // Bottom scroll roller moves down smoothly as the sheet unrolls
                ScrollRollerBar()
            }
        }
    }
}

@Composable
private fun ScrollRollerBar() {
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(20.dp),
    ) {
        val h = size.height
        val w = size.width
        val capW = 14.dp.toPx()
        // Brass end caps
        drawRoundRect(CvBrass, topLeft = Offset(0f, 1f), size = Size(capW, h - 2f), cornerRadius = CornerRadius(4f, 4f))
        drawRoundRect(CvObsidian, topLeft = Offset(0f, 1f), size = Size(capW, h - 2f), cornerRadius = CornerRadius(4f, 4f), style = Stroke(2f))
        drawRoundRect(CvBrass, topLeft = Offset(w - capW, 1f), size = Size(capW, h - 2f), cornerRadius = CornerRadius(4f, 4f))
        drawRoundRect(CvObsidian, topLeft = Offset(w - capW, 1f), size = Size(capW, h - 2f), cornerRadius = CornerRadius(4f, 4f), style = Stroke(2f))
        // Crimson wood cylinder
        drawRect(CvWoodRoller, topLeft = Offset(capW - 2f, 3f), size = Size(w - capW * 2 + 4f, h - 6f))
        drawLine(CvBrass.copy(alpha = 0.45f), Offset(capW, 6f), Offset(w - capW, 6f), strokeWidth = 2f)
        drawRect(CvObsidian, topLeft = Offset(capW - 2f, 3f), size = Size(w - capW * 2 + 4f, h - 6f), style = Stroke(2f))
    }
}

@Composable
private fun OblivionButton(
    onClick: () -> Unit,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    borderColor: Color = CvObsidian,
    innerBorderColor: Color = CvBrass.copy(alpha = 0.65f),
    bevelDp: Float = 7f,
    content: @Composable () -> Unit,
) {
    val shape = remember(bevelDp) { OblivionShape(bevelDp) }
    val innerShape = remember(bevelDp) { OblivionShape((bevelDp - 2f).coerceAtLeast(3f)) }
    val bg = if (enabled) containerColor else containerColor.copy(alpha = 0.45f)
    val fg = if (enabled) contentColor else contentColor.copy(alpha = 0.6f)
    Box(
        modifier = modifier
            .clip(shape)
            .background(bg)
            .border(1.5.dp, borderColor, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(2.5.dp)
            .border(1.dp, innerBorderColor, innerShape),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides fg,
        ) {
            content()
        }
    }
}

@Composable
private fun OblivionCard(
    containerColor: Color,
    modifier: Modifier = Modifier,
    borderColor: Color = CvObsidian.copy(alpha = 0.35f),
    innerBorderColor: Color = CvBrassDark.copy(alpha = 0.45f),
    borderWidth: Dp = 1.5.dp,
    bevelDp: Float = 7f,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = remember(bevelDp) { OblivionShape(bevelDp) }
    val innerShape = remember(bevelDp) { OblivionShape((bevelDp - 2.5f).coerceAtLeast(2f)) }
    Box(
        modifier = modifier
            .clip(shape)
            .background(containerColor)
            .border(borderWidth, borderColor, shape)
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(3.dp)
            .border(0.8.dp, innerBorderColor, innerShape),
    ) {
        Column(content = content)
    }
}

@Composable
private fun OrnateDividerLine(widthDp: Dp, color: Color) {
    Canvas(modifier = Modifier.width(widthDp).height(10.dp)) {
        val cy = size.height / 2f
        val mid = size.width / 2f
        drawLine(color, Offset(0f, cy), Offset(mid - 8f, cy), strokeWidth = 1.8f)
        drawLine(color, Offset(mid + 8f, cy), Offset(size.width, cy), strokeWidth = 1.8f)
        val d = Path().apply {
            moveTo(mid, cy - 4.5f)
            lineTo(mid + 4.5f, cy)
            lineTo(mid, cy + 4.5f)
            lineTo(mid - 4.5f, cy)
            close()
        }
        drawPath(d, color)
    }
}

@Composable
private fun ClairvoyanceCompassHeader(
    headingDeg: Float,
    pois: List<ClairvoyanceProtocol.NearbyPoi>,
    rangeMeters: Int,
    pauseHold: Boolean,
    onPanBy: (Float) -> Unit,
    onResetPan: () -> Unit,
    hasManualPan: Boolean,
    onSelectPoi: (ClairvoyanceProtocol.NearbyPoi) -> Unit,
) {
    val fovDeg = 92f
    val density = LocalDensity.current
    val targetHeadingState = rememberUpdatedState(headingDeg)
    val pauseHoldState = rememberUpdatedState(pauseHold)

    var midDeg by remember { mutableFloatStateOf(headingDeg) }
    var displayDeg by remember { mutableFloatStateOf(headingDeg) }
    var isPaused by remember { mutableStateOf(false) }
    var pauseRemainingMs by remember { mutableFloatStateOf(0f) }
    var speedFactor by remember { mutableFloatStateOf(1f) }
    var canvasWidthPx by remember { mutableFloatStateOf(1f) }
    val lastRenderedPois = remember { mutableListOf<Pair<Float, ClairvoyanceProtocol.NearbyPoi>>() }

    // 60fps two-stage circular EMA glide + smooth 1s tap-to-pause ramp
    LaunchedEffect(Unit) {
        var lastNs = 0L
        while (true) {
            withFrameNanos { ns ->
                val dtMs = if (lastNs == 0L) 16f else ((ns - lastNs) / 1_000_000f).coerceIn(1f, 50f)
                lastNs = ns

                val wantPause = pauseRemainingMs > 0f || pauseHoldState.value
                if (pauseRemainingMs > 0f) {
                    pauseRemainingMs = (pauseRemainingMs - dtMs).coerceAtLeast(0f)
                }
                val targetSpeed = if (wantPause) 0f else 1f
                val rampStep = dtMs / 260f
                speedFactor = if (speedFactor < targetSpeed) {
                    (speedFactor + rampStep).coerceAtMost(1f)
                } else {
                    (speedFactor - rampStep).coerceAtLeast(0f)
                }
                isPaused = wantPause || speedFactor < 0.85f

                // Heavy two-stage circular smoothing scaled by speedFactor
                val alpha = (0.08f * (dtMs / 16f) * speedFactor).coerceIn(0f, 0.28f)
                if (alpha > 0.0005f) {
                    var d1 = targetHeadingState.value - midDeg
                    if (d1 > 180f) d1 -= 360f
                    if (d1 < -180f) d1 += 360f
                    midDeg = (midDeg + d1 * alpha + 360f) % 360f

                    var d2 = midDeg - displayDeg
                    if (d2 > 180f) d2 -= 360f
                    if (d2 < -180f) d2 += 360f
                    displayDeg = (displayDeg + d2 * alpha + 360f) % 360f
                }
            }
        }
    }

    val focused = remember(displayDeg.toInt(), pois) {
        pois.minByOrNull { p ->
            var d = abs(p.bearingDeg - displayDeg)
            if (d > 180f) d = 360f - d
            d
        }?.takeIf { p ->
            var d = abs(p.bearingDeg - displayDeg)
            if (d > 180f) d = 360f - d
            d <= 18f
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(CvParchment)
            .pointerInput(Unit) {
                detectHorizontalDragGestures { _, dragAmount ->
                    if (!pauseHoldState.value) {
                        onPanBy(dragAmount)
                    }
                }
            }
            .pointerInput(Unit) {
                detectTapGestures { tapOffset ->
                    val hitRadiusPx = with(density) { 26.dp.toPx() }
                    if (isPaused || speedFactor < 0.6f) {
                        val hit = lastRenderedPois.minByOrNull { (px, _) -> abs(px - tapOffset.x) }
                            ?.takeIf { (px, _) -> abs(px - tapOffset.x) <= hitRadiusPx }
                        if (hit != null) {
                            pauseRemainingMs = 1500f
                            onSelectPoi(hit.second)
                            return@detectTapGestures
                        }
                    }
                    if (!isPaused && hasManualPan) {
                        onResetPan()
                    } else {
                        // Smooth 1s tap-to-pause (decelerates 260ms -> holds ~1.1s -> accelerates 260ms)
                        pauseRemainingMs = 1360f
                        isPaused = true
                    }
                }
            }
            .padding(top = 6.dp, bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = focused?.let { ClairvoyanceProtocol.formatDistanceImperial(it.distanceMeters) }
                ?: "${displayDeg.toInt()}°",
            fontFamily = FontFamily.Serif,
            style = MaterialTheme.typography.labelSmall,
            color = if (isPaused) CvCrimson else CvObsidian,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.8.sp,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(60.dp)
                .padding(horizontal = 14.dp)
                .onSizeChanged { canvasWidthPx = it.width.toFloat().coerceAtLeast(1f) },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val u = 1.dp.toPx()
                val w = size.width
                val cy = size.height / 2f + 4f * u
                val edgeZone = 36f * u
                val rangeF = rangeMeters.coerceAtLeast(100).toFloat()

                // Outer brass & obsidian compass rule
                drawLine(CvBrassDark.copy(alpha = 0.35f), Offset(0f, cy - 16f * u), Offset(w, cy - 16f * u), strokeWidth = 1f * u)
                drawLine(
                    (if (isPaused) CvCrimson else CvObsidian).copy(alpha = 0.65f),
                    Offset(0f, cy),
                    Offset(w, cy),
                    strokeWidth = 1.5f * u,
                    cap = StrokeCap.Round,
                )
                drawLine(CvBrassDark.copy(alpha = 0.35f), Offset(0f, cy + 16f * u), Offset(w, cy + 16f * u), strokeWidth = 1f * u)

                // Center sighting reticle
                drawLine(CvCrimson, Offset(w / 2f, 2f * u), Offset(w / 2f, size.height - 2f * u), strokeWidth = 1.2f * u)
                val pip = Path().apply {
                    moveTo(w / 2f, 0f)
                    lineTo(w / 2f + 4f * u, 5f * u)
                    lineTo(w / 2f - 4f * u, 5f * u)
                    close()
                }
                drawPath(pip, CvCrimson)

                // Cardinal & intercardinal tick marks
                val cardinals = listOf(0, 45, 90, 135, 180, 225, 270, 315)
                for (deg in cardinals) {
                    var delta = deg - displayDeg
                    if (delta > 180f) delta -= 360f
                    if (delta < -180f) delta += 360f
                    if (abs(delta) <= fovDeg / 2f) {
                        val x = w / 2f + (delta / (fovDeg / 2f)) * (w / 2f)
                        val major = deg % 90 == 0
                        val tickH = if (major) 9f * u else 5f * u
                        drawLine(
                            color = if (major) CvObsidian else CvObsidian.copy(alpha = 0.45f),
                            start = Offset(x, cy - tickH),
                            end = Offset(x, cy + tickH),
                            strokeWidth = if (major) 1.6f * u else 1.1f * u,
                        )
                    }
                }

                // Render farthest-to-nearest so closer POIs & destination marker sit cleanly on top
                val drawList = pois.take(24).sortedWith(
                    compareBy<ClairvoyanceProtocol.NearbyPoi> { it.iconId == ClairvoyanceProtocol.ICON_QUEST_MARKER }
                        .thenByDescending { it.distanceMeters },
                )
                lastRenderedPois.clear()
                for (p in drawList) {
                    var delta = p.bearingDeg - displayDeg
                    if (delta > 180f) delta -= 360f
                    if (delta < -180f) delta += 360f
                    val isDest = p.iconId == ClairvoyanceProtocol.ICON_QUEST_MARKER
                    val closeness = (1f - (p.distanceMeters.toFloat() / rangeF)).coerceIn(0f, 1f)
                    val baseR = (8.5f + closeness * 5.5f) * u
                    val baseAlpha = 0.45f + closeness * 0.55f

                    val x: Float
                    val drawR: Float
                    val alpha: Float
                    if (isDest) {
                        x = when {
                            delta < -fovDeg / 2f -> 16f * u
                            delta > fovDeg / 2f -> w - 16f * u
                            else -> w / 2f + (delta / (fovDeg / 2f)) * (w / 2f)
                        }
                        drawR = baseR.coerceAtLeast(11f * u)
                        alpha = 1f
                    } else {
                        if (abs(delta) > fovDeg / 2f) continue
                        x = w / 2f + (delta / (fovDeg / 2f)) * (w / 2f)
                        val edgeDist = minOf(x, w - x)
                        if (edgeDist <= 0f) continue
                        val edgePct = (edgeDist / edgeZone).coerceIn(0f, 1f)
                        drawR = baseR * (0.45f + 0.55f * edgePct)
                        alpha = (baseAlpha * edgePct).coerceIn(0f, 1f)
                        if (alpha < 0.08f) continue
                    }

                    lastRenderedPois.add((x + 14f * u) to p)
                    drawRpgPoiIcon(x, cy, p.category, drawR, alpha)
                    if (isDest) {
                        // Layer Skyrim quest marker ON TOP of the real POI icon (just like Pebble!)
                        drawSkyrimMarkerCanvas(x, cy - drawR - 4f * u, 16f * u, CvCrimson, CvObsidian)
                    }
                }
            }
        }
        // Focused label or pause/cardinal hint
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isPaused) {
                Text(
                    text = "PAUSED · Tap an icon to set destination",
                    fontFamily = FontFamily.Serif,
                    style = MaterialTheme.typography.labelSmall,
                    color = CvCrimson,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.6.sp,
                )
            } else if (focused != null) {
                ImportanceDiamondIcon(importance = 2, size = 11.dp, color = CvCrimson)
                Spacer(Modifier.width(5.dp))
                Text(
                    text = focused.name,
                    fontFamily = FontFamily.Serif,
                    style = MaterialTheme.typography.bodySmall,
                    color = CvObsidian,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                val cardName = when (((displayDeg + 22.5f).toInt() / 45) % 8) {
                    0 -> "NORTH"
                    1 -> "NORTHEAST"
                    2 -> "EAST"
                    3 -> "SOUTHEAST"
                    4 -> "SOUTH"
                    5 -> "SOUTHWEST"
                    6 -> "WEST"
                    else -> "NORTHWEST"
                }
                Text(
                    text = if (hasManualPan) "$cardName · Tap to recenter" else "$cardName · Tap to pause",
                    fontFamily = FontFamily.Serif,
                    style = MaterialTheme.typography.labelSmall,
                    color = CvMutedInk,
                    letterSpacing = 1.sp,
                )
            }
        }
    }
}

private fun DrawScope.drawSkyrimMarkerCanvas(cx: Float, cy: Float, h: Float, fill: Color, stroke: Color) {
    val top = Path().apply {
        moveTo(cx, cy - h * 0.56f)
        lineTo(cx + h * 0.16f, cy - h * 0.34f)
        lineTo(cx, cy - h * 0.18f)
        lineTo(cx - h * 0.16f, cy - h * 0.34f)
        close()
    }
    val body = Path().apply {
        moveTo(cx - h * 0.30f, cy - h * 0.24f)
        lineTo(cx, cy - h * 0.04f)
        lineTo(cx + h * 0.30f, cy - h * 0.24f)
        lineTo(cx, cy + h * 0.52f)
        close()
    }
    drawPath(top, fill)
    drawPath(top, stroke, style = Stroke(width = 2f, join = StrokeJoin.Miter))
    drawPath(body, fill)
    drawPath(body, stroke, style = Stroke(width = 2f, join = StrokeJoin.Miter))
}

private fun DrawScope.drawRpgPoiIcon(cx: Float, cy: Float, category: PoiCategory, bgR: Float, alpha: Float) {
    val u = bgR / 11.5f
    val ink = CvObsidian.copy(alpha = alpha)
    val crim = CvCrimson.copy(alpha = alpha)
    val sage = CvSage.copy(alpha = alpha)
    val brass = CvBrass.copy(alpha = alpha)
    val parch = CvParchment.copy(alpha = alpha)
    val parchL = CvParchmentLight.copy(alpha = alpha)

    drawCircle(parchL, radius = bgR, center = Offset(cx, cy))
    drawCircle(ink, radius = bgR, center = Offset(cx, cy), style = Stroke(width = (1.3f * u).coerceAtLeast(1f)))
    when (category) {
        PoiCategory.FOOD -> {
            val fx = cx - 3.2f * u
            drawLine(ink, Offset(fx, cy - 1f * u), Offset(fx, cy + 5.8f * u), strokeWidth = 1.5f * u, cap = StrokeCap.Round)
            drawLine(ink, Offset(fx - 2.1f * u, cy - 1.4f * u), Offset(fx + 2.1f * u, cy - 1.4f * u), strokeWidth = 1.3f * u, cap = StrokeCap.Round)
            drawLine(ink, Offset(fx - 2f * u, cy - 5.6f * u), Offset(fx - 2f * u, cy - 1.4f * u), strokeWidth = 1.1f * u, cap = StrokeCap.Round)
            drawLine(ink, Offset(fx, cy - 5.8f * u), Offset(fx, cy - 1.4f * u), strokeWidth = 1.1f * u, cap = StrokeCap.Round)
            drawLine(ink, Offset(fx + 2f * u, cy - 5.6f * u), Offset(fx + 2f * u, cy - 1.4f * u), strokeWidth = 1.1f * u, cap = StrokeCap.Round)
            val kx = cx + 3.2f * u
            val blade = Path().apply {
                moveTo(kx - 0.5f * u, cy + 0.5f * u)
                lineTo(kx - 0.5f * u, cy - 5.8f * u)
                lineTo(kx + 2.3f * u, cy - 2.2f * u)
                lineTo(kx + 1.4f * u, cy + 0.5f * u)
                close()
            }
            drawPath(blade, crim)
            drawPath(blade, ink, style = Stroke(1f * u, join = StrokeJoin.Round))
            drawLine(ink, Offset(kx, cy + 0.5f * u), Offset(kx, cy + 5.8f * u), strokeWidth = 1.5f * u, cap = StrokeCap.Round)
        }
        PoiCategory.FUEL -> {
            drawRect(sage, topLeft = Offset(cx - 4.8f * u, cy - 5.5f * u), size = Size(7.6f * u, 11f * u))
            drawRect(ink, topLeft = Offset(cx - 4.8f * u, cy - 5.5f * u), size = Size(7.6f * u, 11f * u), style = Stroke(1.2f * u))
            drawRect(parchL, topLeft = Offset(cx - 3.3f * u, cy - 3.8f * u), size = Size(4.6f * u, 3.2f * u))
            drawLine(ink, Offset(cx + 2.8f * u, cy - 2f * u), Offset(cx + 5.2f * u, cy - 2f * u), strokeWidth = 1.2f * u, cap = StrokeCap.Round)
            drawLine(ink, Offset(cx + 5.2f * u, cy - 2f * u), Offset(cx + 5.2f * u, cy + 4f * u), strokeWidth = 1.2f * u, cap = StrokeCap.Round)
        }
        PoiCategory.STORES -> {
            drawRect(brass, topLeft = Offset(cx - 5f * u, cy - 2f * u), size = Size(10f * u, 7.5f * u))
            drawRect(ink, topLeft = Offset(cx - 5f * u, cy - 2f * u), size = Size(10f * u, 7.5f * u), style = Stroke(1.2f * u))
            drawArc(
                color = ink,
                startAngle = 180f,
                sweepAngle = 180f,
                useCenter = false,
                topLeft = Offset(cx - 2.8f * u, cy - 5.6f * u),
                size = Size(5.6f * u, 6.2f * u),
                style = Stroke(1.3f * u, cap = StrokeCap.Round),
            )
        }
        PoiCategory.LODGING -> {
            val roof = Path().apply {
                moveTo(cx - 6f * u, cy + 0.5f * u)
                lineTo(cx, cy - 5.8f * u)
                lineTo(cx + 6f * u, cy + 0.5f * u)
                close()
            }
            drawPath(roof, crim)
            drawPath(roof, ink, style = Stroke(1.1f * u, join = StrokeJoin.Round))
            drawRect(parch, topLeft = Offset(cx - 4f * u, cy + 0.5f * u), size = Size(8f * u, 5f * u))
            drawRect(ink, topLeft = Offset(cx - 4f * u, cy + 0.5f * u), size = Size(8f * u, 5f * u), style = Stroke(1.1f * u))
            drawRect(ink, topLeft = Offset(cx - 1.2f * u, cy + 2.4f * u), size = Size(2.4f * u, 3.1f * u))
        }
        PoiCategory.ENTERTAINMENT -> {
            val top = Path().apply {
                moveTo(cx, cy - 6.4f * u)
                lineTo(cx + 4.2f * u, cy - 0.5f * u)
                lineTo(cx - 4.2f * u, cy - 0.5f * u)
                close()
            }
            val bot = Path().apply {
                moveTo(cx, cy - 2.6f * u)
                lineTo(cx + 5.6f * u, cy + 3.4f * u)
                lineTo(cx - 5.6f * u, cy + 3.4f * u)
                close()
            }
            drawPath(bot, sage)
            drawPath(bot, ink, style = Stroke(1.1f * u, join = StrokeJoin.Round))
            drawPath(top, sage)
            drawPath(top, ink, style = Stroke(1.1f * u, join = StrokeJoin.Round))
            drawLine(ink, Offset(cx, cy + 3.4f * u), Offset(cx, cy + 6.2f * u), strokeWidth = 1.6f * u, cap = StrokeCap.Round)
        }
        else -> {
            val d = Path().apply {
                moveTo(cx, cy - 5.6f * u)
                lineTo(cx + 4.6f * u, cy)
                lineTo(cx, cy + 5.6f * u)
                lineTo(cx - 4.6f * u, cy)
                close()
            }
            drawPath(d, sage)
            drawPath(d, ink, style = Stroke(1.2f * u))
            drawCircle(parchL, radius = 1.5f * u, center = Offset(cx, cy))
        }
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
    val trackShape = remember { OblivionShape(3f) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(CvParchment),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(CvBrassDark.copy(alpha = 0.35f)),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "LVL ${progress.level}",
                fontFamily = FontFamily.Serif,
                color = CvCrimson,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp,
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(10.dp)
                    .clip(trackShape)
                    .background(Color(0xFFEDE1CC))
                    .border(1.dp, CvBrassDark, trackShape),
            ) {
                if (frac > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(frac)
                            .height(10.dp)
                            .background(CvSage),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(2.5.dp)
                                .align(Alignment.TopCenter)
                                .background(CvBrass.copy(alpha = 0.4f)),
                        )
                    }
                }
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val stroke = 0.9.dp.toPx()
                    for (t in listOf(0.25f, 0.5f, 0.75f)) {
                        val x = size.width * t
                        drawLine(
                            color = CvBrassDark.copy(alpha = 0.55f),
                            start = Offset(x, 0f),
                            end = Offset(x, size.height),
                            strokeWidth = stroke,
                        )
                    }
                }
            }
            Text(
                text = "${progress.xpInLevel} / ${progress.xpForNextLevel} XP",
                fontFamily = FontFamily.Serif,
                color = CvMutedInk,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(CvBrassDark.copy(alpha = 0.35f)),
        )
        AnimatedVisibility(visible = lastXpGain > 0) {
            Surface(
                color = CvCrimson,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onDismissBanner() },
            ) {
                Text(
                    text = if (leveledUpTo != null) "LEVEL UP! Level $leveledUpTo (+$lastXpGain XP)" else "Quest Complete! +$lastXpGain XP",
                    fontFamily = FontFamily.Serif,
                    color = CvParchmentLight,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun RpgRefreshIcon(size: Dp, color: Color, accent: Color) {
    Canvas(modifier = Modifier.size(size)) {
        val u = 1.dp.toPx()
        val cx = this.size.width / 2f
        val cy = this.size.height / 2f
        val r = 6.8f * u
        val arcRect = Size(r * 2f, r * 2f)
        val topLeft = Offset(cx - r, cy - r)
        val strokeW = 1.6f * u

        // Upper-right ornate arc sweeping clockwise
        drawArc(
            color = color,
            startAngle = -140f,
            sweepAngle = 128f,
            useCenter = false,
            topLeft = topLeft,
            size = arcRect,
            style = Stroke(width = strokeW, cap = StrokeCap.Round),
        )
        // Lower-left ornate arc sweeping clockwise
        drawArc(
            color = color,
            startAngle = 40f,
            sweepAngle = 128f,
            useCenter = false,
            topLeft = topLeft,
            size = arcRect,
            style = Stroke(width = strokeW, cap = StrokeCap.Round),
        )

        // Sharp arrowhead at end of top arc (~ -12 deg)
        val a1 = (-12.0 * PI / 180.0)
        val ax1 = cx + (r * cos(a1)).toFloat()
        val ay1 = cy + (r * sin(a1)).toFloat()
        val tip1 = Path().apply {
            moveTo(ax1 + 0.6f * u, ay1 + 2.4f * u)
            lineTo(ax1 - 3.2f * u, ay1 - 1.6f * u)
            lineTo(ax1 + 2.8f * u, ay1 - 2.2f * u)
            close()
        }
        drawPath(tip1, color)

        // Sharp arrowhead at end of bottom arc (~ 168 deg)
        val a2 = (168.0 * PI / 180.0)
        val ax2 = cx + (r * cos(a2)).toFloat()
        val ay2 = cy + (r * sin(a2)).toFloat()
        val tip2 = Path().apply {
            moveTo(ax2 - 0.6f * u, ay2 - 2.4f * u)
            lineTo(ax2 + 3.2f * u, ay2 + 1.6f * u)
            lineTo(ax2 - 2.8f * u, ay2 + 2.2f * u)
            close()
        }
        drawPath(tip2, color)

        // Tiny center brass diamond pip
        val d = 2.0f * u
        val pip = Path().apply {
            moveTo(cx, cy - d)
            lineTo(cx + d, cy)
            lineTo(cx, cy + d)
            lineTo(cx - d, cy)
            close()
        }
        drawPath(pip, accent)
    }
}

@Composable
private fun RpgSettingsIcon(size: Dp, color: Color, accent: Color) {
    Canvas(modifier = Modifier.size(size)) {
        val u = 1.dp.toPx()
        val cx = this.size.width / 2f
        val cy = this.size.height / 2f
        val rOuter = 8.4f * u
        val rInner = 6.0f * u
        val teeth = 8
        val step = (2.0 * PI) / teeth

        // Dwemer/Oblivion octagonal notched cogwheel
        val gear = Path()
        for (i in 0 until teeth) {
            val base = i * step
            val a0 = base - step * 0.24
            val a1 = base - step * 0.14
            val a2 = base + step * 0.14
            val a3 = base + step * 0.24
            val p0x = cx + (rInner * cos(a0)).toFloat()
            val p0y = cy + (rInner * sin(a0)).toFloat()
            if (i == 0) gear.moveTo(p0x, p0y) else gear.lineTo(p0x, p0y)
            gear.lineTo(cx + (rOuter * cos(a1)).toFloat(), cy + (rOuter * sin(a1)).toFloat())
            gear.lineTo(cx + (rOuter * cos(a2)).toFloat(), cy + (rOuter * sin(a2)).toFloat())
            gear.lineTo(cx + (rInner * cos(a3)).toFloat(), cy + (rInner * sin(a3)).toFloat())
        }
        gear.close()
        drawPath(gear, color, style = Stroke(width = 1.45f * u, join = StrokeJoin.Miter))

        // Inner antique brass ring
        drawCircle(
            color = accent,
            radius = 3.8f * u,
            center = Offset(cx, cy),
            style = Stroke(width = 1.25f * u),
        )

        // Center diamond eyelet
        val d = 1.8f * u
        val eyelet = Path().apply {
            moveTo(cx, cy - d)
            lineTo(cx + d, cy)
            lineTo(cx, cy + d)
            lineTo(cx - d, cy)
            close()
        }
        drawPath(eyelet, color)
    }
}

@Composable
private fun TempWaypointIcon(size: Dp, fill: Color, stroke: Color) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val cx = w / 2f
        val cy = h / 2f
        val star = Path().apply {
            moveTo(cx, h * 0.05f)
            lineTo(cx + w * 0.14f, cy - h * 0.14f)
            lineTo(w * 0.95f, cy)
            lineTo(cx + w * 0.14f, cy + h * 0.14f)
            lineTo(cx, h * 0.95f)
            lineTo(cx - w * 0.14f, cy + h * 0.14f)
            lineTo(w * 0.05f, cy)
            lineTo(cx - w * 0.14f, cy - h * 0.14f)
            close()
        }
        drawPath(star, fill)
        drawPath(star, stroke, style = Stroke(width = 1.4f, join = StrokeJoin.Miter))
        drawCircle(stroke, radius = w * 0.08f, center = Offset(cx, cy))
    }
}

@Composable
private fun TempQuestRowCard(
    quest: CvQuest,
    onSelect: () -> Unit,
    onComplete: () -> Unit,
) {
    OblivionCard(
        containerColor = CvCrimson,
        borderColor = CvBrass,
        innerBorderColor = CvBrass.copy(alpha = 0.55f),
        borderWidth = 1.5.dp,
        bevelDp = 6f,
        onClick = onSelect,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TempWaypointIcon(size = 22.dp, fill = CvBrass, stroke = CvObsidian)
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = quest.title,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    color = CvParchmentLight,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "+25 XP · Temporary · ${quest.location?.label ?: "Active Journey"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = CvBrass,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(6.dp))
            OblivionButton(
                onClick = onComplete,
                containerColor = CvObsidian.copy(alpha = 0.35f),
                contentColor = CvParchmentLight,
                borderColor = CvBrass,
                innerBorderColor = Color.Transparent,
                bevelDp = 4f,
                modifier = Modifier.size(28.dp),
            ) {
                Icon(Icons.Default.Check, contentDescription = "Complete Journey", tint = CvParchmentLight, modifier = Modifier.size(15.dp))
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
    val isSynced = quest.source in setOf("calendar", "todoist", "ticktick", "gtasks")
    val sourceLabel = when (quest.source) {
        "calendar" -> "Calendar"
        "todoist" -> "Todoist"
        "ticktick" -> "TickTick"
        "gtasks" -> "Google Tasks"
        "oracle" -> "Oracle"
        "voice" -> "Voice"
        else -> null
    }
    OblivionCard(
        containerColor = when {
            isActive -> Color(0xFFF3DDD4)
            isSynced -> Color(0xFFF7FAF7)
            else -> CvParchmentLight
        },
        borderColor = when {
            isActive -> CvCrimson
            isSynced -> CvSage
            else -> CvBrassDark.copy(alpha = 0.7f)
        },
        innerBorderColor = when {
            isActive -> CvBrassDark.copy(alpha = 0.45f)
            isSynced -> CvSage.copy(alpha = 0.45f)
            else -> CvBrassDark.copy(alpha = 0.45f)
        },
        borderWidth = when {
            isActive -> 2.dp
            isSynced -> 1.8.dp
            else -> 1.5.dp
        },
        bevelDp = 7f,
        onClick = onSelect,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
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
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    color = CvObsidian,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "+${ClairvoyanceProtocol.xpForImportance(quest.importance)} XP · Priority ${quest.importance}",
                        style = MaterialTheme.typography.labelSmall,
                        color = CvSage,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (sourceLabel != null) {
                        Text(
                            text = " · $sourceLabel",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Serif,
                            color = if (isSynced) CvSage else CvCrimson,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            OblivionButton(
                onClick = onComplete,
                containerColor = CvSage.copy(alpha = 0.22f),
                contentColor = CvObsidian,
                borderColor = CvSage,
                innerBorderColor = Color.Transparent,
                bevelDp = 5f,
                modifier = Modifier.size(34.dp),
            ) {
                Icon(Icons.Default.Check, contentDescription = "Complete Quest", tint = CvObsidian, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun OblivionSortTab(label: String, selected: Boolean, onClick: () -> Unit) {
    OblivionButton(
        onClick = onClick,
        containerColor = if (selected) CvCrimson else CvParchmentLight,
        contentColor = if (selected) CvParchmentLight else CvObsidian,
        borderColor = if (selected) CvObsidian else CvObsidian.copy(alpha = 0.35f),
        innerBorderColor = if (selected) CvBrass.copy(alpha = 0.65f) else Color.Transparent,
        bevelDp = 5f,
    ) {
        Text(
            text = label,
            fontFamily = FontFamily.Serif,
            style = MaterialTheme.typography.labelSmall,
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
