package com.rxdev.clairvoyance

import android.Manifest
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

// TES Oblivion / Skyrim brass & parchment accents
internal val CvBrass = Color(0xFFC8A054)
internal val CvBrassDark = Color(0xFF8C6930)
private val CvScrollEdge = Color(0xFFE9DAC0)
private val CvWoodRoller = Color(0xFF4A2525)

internal fun OblivionShape(bevelDp: Float = 8f) = GenericShape { size, _ ->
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

internal data class TokenGuide(
    val title: String,
    val steps: String,
    val url: String,
)

@Composable
fun ClairvoyanceMainScreen(
    state: CvUiState,
    arrivalPromptQuestId: String?,
    openObeliskEvent: Int = 0,
    repo: ClairvoyanceRepository,
    onRequestPermission: (String) -> Unit,
    onStartGoogleSignIn: (includeTasks: Boolean?, includeGmail: Boolean?) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showNewQuestScroll by remember { mutableStateOf(false) }
    var showObeliskMenuScroll by remember { mutableStateOf(false) }
    var showManualDialog by remember { mutableStateOf(false) }
    var showOracleDialog by remember { mutableStateOf(openObeliskEvent > 0) }
    LaunchedEffect(openObeliskEvent) {
        if (openObeliskEvent > 0) {
            showOracleDialog = true
        }
    }
    var showRefinementsDialog by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var activeTokenGuide by remember { mutableStateOf<TokenGuide?>(null) }
    var editingQuest by remember { mutableStateOf<CvQuest?>(null) }
    var inspectedQuest by remember { mutableStateOf<CvQuest?>(null) }
    var activeQuestDetail by remember { mutableStateOf<CvQuest?>(null) }
    var activatingQuest by remember { mutableStateOf<CvQuest?>(null) }
    var compassAppearTick by remember { mutableIntStateOf(0) }
    val listState = rememberLazyListState()
    val activateQuestWithAnim: (CvQuest) -> Unit = { q ->
        activatingQuest = q
        repo.setActiveQuest(q.id)
        scope.launch {
            delay(320L)
            listState.animateScrollToItem(0)
            delay(380L)
            compassAppearTick++
        }
    }
    var pendingCompassDest by remember { mutableStateOf<ClairvoyanceProtocol.NearbyPoi?>(null) }
    var confirmOffLocQuest by remember {
        mutableStateOf(
            arrivalPromptQuestId?.let { id -> state.quests.firstOrNull { it.id == id } },
        )
    }
    var placePromptAnswer by remember { mutableStateOf("") }
    val compassCanvasBounds = remember { mutableStateOf(Rect.Zero) }
    val compassDisplayDeg = remember { mutableFloatStateOf(state.headingDeg) }
    var overlayRootOffset by remember { mutableStateOf(Offset.Zero) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { overlayRootOffset = it.positionInRoot() },
    ) {
    if (showSettingsDialog) {
        ClairvoyanceSettingsScreen(
            state = state,
            repo = repo,
            onBack = { showSettingsDialog = false },
            onRequestPermission = onRequestPermission,
            onShowTokenGuide = { activeTokenGuide = it },
            onStartGoogleSignIn = onStartGoogleSignIn,
        )
    } else Scaffold(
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
                        onClick = { showObeliskMenuScroll = true },
                        modifier = Modifier.size(36.dp),
                    ) {
                        if (state.syncing || state.oracleLoading || state.refinementsLoading) {
                            DiamondRefreshAnimation(size = 22.dp, color = CvParchment, accent = CvBrass)
                        } else {
                            RpgObeliskIcon(size = 22.dp, color = CvParchment, accent = CvBrass)
                        }
                    }
                    Spacer(Modifier.width(10.dp))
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

            // Live Skyrim Compass Header with Pebble-matched smoothing, scaling, tap-to-pause & direct POI tap
            ClairvoyanceCompassHeader(
                headingDeg = state.headingDeg,
                pois = state.pois,
                rangeMeters = state.rangeMeters,
                compassNeedsCalib = state.compassNeedsCalib,
                watchCompassNeedsCalib = state.watchCompassNeedsCalib,
                headingMode = state.settings.headingMode,
                watchActive = state.watchActive,
                activeQuestAppearKey = "${state.settings.activeQuestId.orEmpty()}_$compassAppearTick",
                onCompassCanvasBounds = { compassCanvasBounds.value = it },
                onDisplayHeadingChanged = { compassDisplayDeg.floatValue = it },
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
                                text = "No quests await you, traveler. Unroll the New Quest scroll below to chart a task or consult the Obelisk.",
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
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 92.dp, top = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    itemsIndexed(state.quests, key = { _, q -> q.id }) { index, q ->
                        val isActive = q.id == state.settings.activeQuestId
                        val onCompleteAction = {
                            if (repo.isUserAtQuest(q)) {
                                repo.completeQuest(q)
                            } else {
                                confirmOffLocQuest = q
                            }
                        }
                        if (isActive) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                ActiveQuestRowCard(
                                    quest = q,
                                    onSelect = { activeQuestDetail = q },
                                    onEdit = { editingQuest = q },
                                )
                                if (index == 0 && state.quests.size > 1) {
                                    AnimatedActiveQuestDivider(animKey = q.id)
                                }
                            }
                        } else if (q.isTemporary) {
                            TempQuestRowCard(
                                quest = q,
                                onSetActive = { inspectedQuest = q },
                                onEdit = { editingQuest = q },
                            )
                        } else {
                            QuestRowCard(
                                quest = q,
                                isActive = false,
                                onSetActive = { inspectedQuest = q },
                                onEdit = { editingQuest = q },
                            )
                        }
                    }
                }
            }
        }
    }

    // Animated Unrolling Scroll for inspecting any non-active quest
    inspectedQuest?.let { q ->
        QuestInfoScrollDialog(
            quest = q,
            onDismiss = { inspectedQuest = null },
            onSetActive = {
                inspectedQuest = null
                activateQuestWithAnim(q)
            },
            onEdit = {
                inspectedQuest = null
                editingQuest = q
            },
            onAbandon = {
                inspectedQuest = null
                repo.deleteQuest(q)
            },
        )
    }

    // Animated Unrolling Scroll for Active Quest details (Complete / Set Inactive)
    activeQuestDetail?.let { q ->
        ActiveQuestScrollDialog(
            quest = q,
            onDismiss = { activeQuestDetail = null },
            onComplete = {
                activeQuestDetail = null
                if (repo.isUserAtQuest(q)) {
                    repo.completeQuest(q)
                } else {
                    confirmOffLocQuest = q
                }
            },
            onSetInactive = {
                activeQuestDetail = null
                repo.clearActiveQuest()
            },
        )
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

    // Animated Unrolling Scroll for "Obelisk" top-bar menu (3 options)
    if (showObeliskMenuScroll) {
        ObeliskActionsScrollDialog(
            onDismiss = { showObeliskMenuScroll = false },
            onRefreshAll = {
                showObeliskMenuScroll = false
                scope.launch { repo.refreshAll(pushToWatch = state.watchActive) }
            },
            onConsultNewQuests = {
                showObeliskMenuScroll = false
                repo.consultOracle(pushToWatch = false)
                showOracleDialog = true
            },
            onConsultExistingQuests = {
                showObeliskMenuScroll = false
                repo.consultObeliskExistingQuests()
                showRefinementsDialog = true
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
                    "You aren't at ${q.location.displayLabel("this quest's location")}. Are you certain you completed \"${q.title}\"?",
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

    // Consult Obelisk Dialog (up to 10 Gemini quests in Crimson Oblivion frame)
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
                    Text("The Obelisk (${state.oracleSuggestions.size})", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold)
                }
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (state.oracleLoading) {
                        ObeliskCrystalAnimation(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                        )
                    } else if (state.oracleSuggestions.isEmpty()) {
                        Text(
                            text = state.oracleStatusText
                                ?: state.errorText
                                ?: "No visions found. Check your Gemini key and enabled sources in Settings.",
                            color = CvParchmentLight,
                        )
                    } else {
                        state.oracleStatusText?.let { summary ->
                            Text(
                                text = summary,
                                style = MaterialTheme.typography.labelSmall,
                                color = CvParchment.copy(alpha = 0.85f),
                            )
                        }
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
                                    Text("${sug.dueLabel} · ${if (sug.location == null && sug.needsLocationPrompt) "Ask location" else sug.location.displayLabel("Home")}", style = MaterialTheme.typography.labelSmall, color = CvParchment)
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

    // Existing Quest Refinements Dialog (approve/deny Obelisk improvements for non-Obelisk quests)
    if (showRefinementsDialog) {
        AlertDialog(
            onDismissRequest = { showRefinementsDialog = false },
            shape = OblivionShape(10f),
            containerColor = CvCrimson,
            titleContentColor = CvParchmentLight,
            textContentColor = CvParchment,
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RpgObeliskIcon(size = 20.dp, color = CvParchmentLight, accent = CvBrass)
                    Spacer(Modifier.width(8.dp))
                    Text("Refine Quests (${state.questRefinements.size})", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold)
                }
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (state.refinementsLoading) {
                        ObeliskCrystalAnimation(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                        )
                    } else if (state.questRefinements.isEmpty()) {
                        Text(
                            text = state.refinementsStatusText
                                ?: "All existing quests already look accurate.",
                            color = CvParchmentLight,
                        )
                    } else {
                        state.refinementsStatusText?.let { summary ->
                            Text(
                                text = summary,
                                style = MaterialTheme.typography.labelSmall,
                                color = CvParchment.copy(alpha = 0.85f),
                            )
                        }
                        state.questRefinements.forEach { ref ->
                            Surface(
                                color = CvObsidian.copy(alpha = 0.4f),
                                shape = OblivionShape(6f),
                                border = BorderStroke(1.dp, CvBrass.copy(alpha = 0.5f)),
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Text(
                                        text = ref.currentTitle,
                                        fontFamily = FontFamily.Serif,
                                        fontWeight = FontWeight.Bold,
                                        color = CvParchmentLight,
                                    )
                                    ref.suggestedTitle?.let {
                                        Text("Title → $it", style = MaterialTheme.typography.labelSmall, color = CvBrass, fontWeight = FontWeight.Bold)
                                    }
                                    ref.suggestedNotes?.let {
                                        Text("Notes → $it", style = MaterialTheme.typography.labelSmall, color = CvParchmentLight)
                                    }
                                    ref.suggestedImportance?.let {
                                        Text("Importance → Lv $it (was Lv ${ref.currentImportance})", style = MaterialTheme.typography.labelSmall, color = CvBrass)
                                    }
                                    ref.suggestedDueLabel?.let {
                                        Text("Due → $it (was ${ref.currentDueLabel})", style = MaterialTheme.typography.labelSmall, color = CvBrass)
                                    }
                                    ref.suggestedLocation?.let {
                                        Text("Location → ${it.label} (was ${ref.currentLocationLabel})", style = MaterialTheme.typography.labelSmall, color = CvBrass)
                                    }
                                    if (ref.reason.isNotBlank()) {
                                        Text(ref.reason, style = MaterialTheme.typography.bodySmall, color = CvParchment.copy(alpha = 0.85f))
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TextButton(onClick = { repo.approveQuestRefinement(ref) }) {
                                            Text("Approve", fontFamily = FontFamily.Serif, color = CvBrass, fontWeight = FontWeight.Bold)
                                        }
                                        TextButton(onClick = { repo.denyQuestRefinement(ref) }) {
                                            Text("Deny", fontFamily = FontFamily.Serif, color = CvParchment.copy(alpha = 0.7f))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showRefinementsDialog = false }) {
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
        var locLbl by remember(q.id) { mutableStateOf(if (q.location?.isHome == true) "Home" else q.location?.label.orEmpty()) }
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
                    OblivionButton(
                        onClick = {
                            editingQuest = null
                            repo.consultObeliskSingleQuest(q)
                            showRefinementsDialog = true
                        },
                        containerColor = CvCrimson,
                        contentColor = CvParchmentLight,
                        borderColor = CvObsidian,
                        innerBorderColor = CvBrass,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp), tint = CvBrass)
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "Ask Obelisk for more information",
                                fontFamily = FontFamily.Serif,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                            )
                        }
                    }
                    OblivionButton(
                        onClick = {
                            if (repo.isUserAtQuest(q)) {
                                repo.completeQuest(q)
                            } else {
                                confirmOffLocQuest = q
                            }
                            editingQuest = null
                        },
                        containerColor = CvSage,
                        contentColor = Color.White,
                        borderColor = CvObsidian,
                        innerBorderColor = CvBrass.copy(alpha = 0.6f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "Complete Quest (+${if (q.isTemporary) 25 else ClairvoyanceProtocol.xpForImportance(q.importance)} XP)",
                                fontFamily = FontFamily.Serif,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                            )
                        }
                    }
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

    if (!showSettingsDialog) {
        activatingQuest?.let { q ->
            ActiveQuestLaunchOverlay(
                quest = q,
                state = state,
                compassCanvasBounds = compassCanvasBounds.value,
                overlayRootOffset = overlayRootOffset,
                compassDisplayDegProvider = { compassDisplayDeg.floatValue },
                onFinished = { activatingQuest = null },
            )
        }
        state.lastCompleteAnim?.let { ev ->
            QuestCompleteChestOverlay(
                event = ev,
                onFinished = { repo.clearCompleteAnim() },
            )
        }
    }
    } // end root Box
}

@Composable
internal fun TokenFieldWithInfo(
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
                                    Text("Consult Obelisk (Gemini)", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 14.sp)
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
private fun ActiveQuestScrollDialog(
    quest: CvQuest,
    onDismiss: () -> Unit,
    onComplete: () -> Unit,
    onSetInactive: () -> Unit,
) {
    val unroll = remember(quest.id) { Animatable(0f) }
    LaunchedEffect(quest.id) {
        unroll.animateTo(1f, animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing))
    }
    val xpReward = if (quest.isTemporary) 25 else ClairvoyanceProtocol.xpForImportance(quest.importance)
    val locText = quest.location.displayLabel("Home")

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
                    .fillMaxWidth(0.88f)
                    .clickable(enabled = false) {},
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ScrollRollerBar()

                val targetHeightDp = if (quest.notes.isNotBlank()) 372.dp else 306.dp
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
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                SkyrimQuestMarker(size = 18.dp, fill = CvCrimson, stroke = CvObsidian)
                                Spacer(Modifier.width(7.dp))
                                Text(
                                    text = "ACTIVE QUEST",
                                    fontFamily = FontFamily.Serif,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 18.sp,
                                    letterSpacing = 1.8.sp,
                                    color = CvCrimson,
                                )
                            }
                            Spacer(Modifier.height(5.dp))
                            OrnateDividerLine(widthDp = 128.dp, color = CvBrassDark)
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = quest.title,
                                fontFamily = FontFamily.Serif,
                                fontWeight = FontWeight.Bold,
                                fontSize = 17.sp,
                                color = CvObsidian,
                                textAlign = TextAlign.Center,
                            )
                            Text(
                                text = "${quest.dueLabel} · $locText",
                                style = MaterialTheme.typography.bodySmall,
                                color = CvCrimson,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center,
                            )
                            Text(
                                text = "+$xpReward XP · Priority ${quest.importance}",
                                style = MaterialTheme.typography.labelSmall,
                                color = CvMutedInk,
                                fontWeight = FontWeight.Bold,
                            )
                            if (quest.notes.isNotBlank()) {
                                Text(
                                    text = quest.notes,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = CvObsidian.copy(alpha = 0.85f),
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(top = 2.dp),
                                )
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                            OblivionButton(
                                onClick = onComplete,
                                containerColor = CvCrimson,
                                contentColor = CvParchmentLight,
                                borderColor = CvObsidian,
                                innerBorderColor = CvBrass,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp), tint = CvBrass)
                                    Spacer(Modifier.width(8.dp))
                                    Text("Complete Quest", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                }
                            }
                            OblivionButton(
                                onClick = onSetInactive,
                                containerColor = CvParchment,
                                contentColor = CvObsidian,
                                borderColor = CvObsidian,
                                innerBorderColor = CvBrassDark,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    Text("Set Inactive", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 14.sp)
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

                ScrollRollerBar()
            }
        }
    }
}

@Composable
private fun QuestInfoScrollDialog(
    quest: CvQuest,
    onDismiss: () -> Unit,
    onSetActive: () -> Unit,
    onEdit: () -> Unit,
    onAbandon: () -> Unit,
) {
    val unroll = remember(quest.id) { Animatable(0f) }
    LaunchedEffect(quest.id) {
        unroll.animateTo(1f, animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing))
    }
    val xpReward = if (quest.isTemporary) 25 else ClairvoyanceProtocol.xpForImportance(quest.importance)
    val locText = quest.location.displayLabel(if (quest.isTemporary) "Waypoint" else "Home")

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
                    .fillMaxWidth(0.88f)
                    .clickable(enabled = false) {},
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ScrollRollerBar()

                val targetHeightDp = if (quest.notes.isNotBlank()) 436.dp else 356.dp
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
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                ImportanceDiamondIcon(importance = quest.importance, size = 16.dp, color = CvCrimson)
                                Spacer(Modifier.width(7.dp))
                                Text(
                                    text = if (quest.isTemporary) "TEMPORARY QUEST" else "QUEST",
                                    fontFamily = FontFamily.Serif,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 17.sp,
                                    letterSpacing = 1.8.sp,
                                    color = CvObsidian,
                                )
                            }
                            Spacer(Modifier.height(5.dp))
                            OrnateDividerLine(widthDp = 128.dp, color = CvBrassDark)
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = quest.title,
                                fontFamily = FontFamily.Serif,
                                fontWeight = FontWeight.Bold,
                                fontSize = 17.sp,
                                color = CvObsidian,
                                textAlign = TextAlign.Center,
                            )
                            Text(
                                text = "${quest.dueLabel} · $locText",
                                style = MaterialTheme.typography.bodySmall,
                                color = CvCrimson,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center,
                            )
                            Text(
                                text = "+$xpReward XP · Priority ${quest.importance}",
                                style = MaterialTheme.typography.labelSmall,
                                color = CvMutedInk,
                                fontWeight = FontWeight.Bold,
                            )
                            if (quest.notes.isNotBlank()) {
                                Text(
                                    text = quest.notes,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = CvObsidian.copy(alpha = 0.85f),
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(top = 2.dp),
                                )
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OblivionButton(
                                onClick = onSetActive,
                                containerColor = CvCrimson,
                                contentColor = CvParchmentLight,
                                borderColor = CvObsidian,
                                innerBorderColor = CvBrass,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    SkyrimQuestMarker(size = 16.dp)
                                    Spacer(Modifier.width(7.dp))
                                    Text("Set Active Quest", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                }
                            }
                            OblivionButton(
                                onClick = onEdit,
                                containerColor = CvParchment,
                                contentColor = CvObsidian,
                                borderColor = CvObsidian,
                                innerBorderColor = CvBrassDark,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    RpgQuillIcon(size = 16.dp, color = CvObsidian)
                                    Spacer(Modifier.width(7.dp))
                                    Text("Edit Quest", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                }
                            }
                            OblivionButton(
                                onClick = onAbandon,
                                containerColor = CvParchmentLight,
                                contentColor = CvCrimson,
                                borderColor = CvCrimson,
                                innerBorderColor = Color.Transparent,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(15.dp), tint = CvCrimson)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Abandon Quest", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 13.sp)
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

                ScrollRollerBar()
            }
        }
    }
}

@Composable
private fun ObeliskActionsScrollDialog(
    onDismiss: () -> Unit,
    onRefreshAll: () -> Unit,
    onConsultNewQuests: () -> Unit,
    onConsultExistingQuests: () -> Unit,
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
                    .fillMaxWidth(0.88f)
                    .clickable(enabled = false) {},
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ScrollRollerBar()
                val targetHeightDp = 300.dp
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.92f)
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
                                text = "THE OBELISK",
                                fontFamily = FontFamily.Serif,
                                fontWeight = FontWeight.Bold,
                                fontSize = 19.sp,
                                letterSpacing = 2.sp,
                                color = CvObsidian,
                            )
                            Spacer(Modifier.height(4.dp))
                            OrnateDividerLine(widthDp = 120.dp, color = CvBrassDark)
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            OblivionButton(
                                onClick = onRefreshAll,
                                containerColor = CvParchment,
                                contentColor = CvObsidian,
                                borderColor = CvObsidian,
                                innerBorderColor = CvBrassDark,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    "Refresh All Quests",
                                    fontFamily = FontFamily.Serif,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(vertical = 11.dp),
                                )
                            }
                            OblivionButton(
                                onClick = onConsultNewQuests,
                                containerColor = CvCrimson,
                                contentColor = CvParchmentLight,
                                borderColor = CvObsidian,
                                innerBorderColor = CvBrass,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    "Consult Obelisk for New Quests",
                                    fontFamily = FontFamily.Serif,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(vertical = 11.dp),
                                )
                            }
                            OblivionButton(
                                onClick = onConsultExistingQuests,
                                containerColor = CvObsidian,
                                contentColor = CvParchmentLight,
                                borderColor = CvBrassDark,
                                innerBorderColor = CvBrass,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    "Consult Obelisk About Existing Quests",
                                    fontFamily = FontFamily.Serif,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 11.dp),
                                )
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
internal fun OblivionButton(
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
internal fun OblivionCard(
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
    compassNeedsCalib: Boolean = false,
    watchCompassNeedsCalib: Boolean = false,
    headingMode: Int = 0,
    watchActive: Boolean = false,
    activeQuestAppearKey: String = "",
    onCompassCanvasBounds: (Rect) -> Unit = {},
    onDisplayHeadingChanged: (Float) -> Unit = {},
    onSelectPoi: (ClairvoyanceProtocol.NearbyPoi) -> Unit,
) {
    val calibMessage: String? = when {
        headingMode == 0 && watchActive && watchCompassNeedsCalib && !compassNeedsCalib ->
            "Watch compass inaccurate · Wave watch in figure-8"
        compassNeedsCalib ->
            "Compass inaccurate · Wave phone in figure-8"
        headingMode == 0 && watchActive && watchCompassNeedsCalib ->
            "Watch compass inaccurate · Wave watch in figure-8"
        else -> null
    }
    val fovDeg = 90f
    val density = LocalDensity.current
    val targetHeadingState = rememberUpdatedState(headingDeg)
    val markerAppearScale = remember { Animatable(1f) }
    val markerBeaconProg = remember { Animatable(1f) }
    var lastAppearKey by remember { mutableStateOf(activeQuestAppearKey) }

    LaunchedEffect(activeQuestAppearKey) {
        if (activeQuestAppearKey != lastAppearKey) {
            lastAppearKey = activeQuestAppearKey
            if (activeQuestAppearKey.substringBefore('_').isNotBlank()) {
                launch {
                    markerAppearScale.snapTo(0.15f)
                    markerAppearScale.animateTo(1.24f, animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing))
                    markerAppearScale.animateTo(1f, animationSpec = tween(durationMillis = 140, easing = FastOutSlowInEasing))
                }
                launch {
                    markerBeaconProg.snapTo(0f)
                    markerBeaconProg.animateTo(1f, animationSpec = tween(durationMillis = 480, easing = FastOutSlowInEasing))
                }
            }
        }
    }

    var manualPanDeg by remember { mutableFloatStateOf(0f) }
    var isDragging by remember { mutableStateOf(false) }
    var recenterDelayMs by remember { mutableFloatStateOf(0f) }
    var midDeg by remember { mutableFloatStateOf(headingDeg) }
    var displayDeg by remember { mutableFloatStateOf(headingDeg) }
    var isPaused by remember { mutableStateOf(false) }
    var pauseRemainingMs by remember { mutableFloatStateOf(0f) }
    var speedFactor by remember { mutableFloatStateOf(1f) }
    var canvasWidthPx by remember { mutableFloatStateOf(1f) }
    val lastRenderedPois = remember { mutableListOf<Pair<Float, ClairvoyanceProtocol.NearbyPoi>>() }

    val onDisplayHeadingCb = rememberUpdatedState(onDisplayHeadingChanged)

    // 60fps two-stage circular EMA glide + smooth 1s tap-to-pause ramp + 2s auto-recenter
    LaunchedEffect(Unit) {
        var lastNs = 0L
        var lastReportedDeg = -1000f
        onDisplayHeadingCb.value(displayDeg)
        while (true) {
            withFrameNanos { ns ->
                val dtMs = if (lastNs == 0L) 16f else ((ns - lastNs) / 1_000_000f).coerceIn(1f, 50f)
                lastNs = ns

                if (!isDragging && abs(manualPanDeg) > 0.05f) {
                    if (recenterDelayMs > 0f) {
                        recenterDelayMs = (recenterDelayMs - dtMs).coerceAtLeast(0f)
                    } else {
                        val step = (0.14f * (dtMs / 16f)).coerceIn(0f, 0.35f)
                        var diff = -manualPanDeg
                        if (diff > 180f) diff -= 360f
                        if (diff < -180f) diff += 360f
                        manualPanDeg = if (abs(diff) <= 0.15f) 0f else (manualPanDeg + diff * step)
                    }
                }

                val wantPause = pauseRemainingMs > 0f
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
                    val effectiveTarget = (targetHeadingState.value + manualPanDeg + 360f) % 360f
                    var d1 = effectiveTarget - midDeg
                    if (d1 > 180f) d1 -= 360f
                    if (d1 < -180f) d1 += 360f
                    midDeg = (midDeg + d1 * alpha + 360f) % 360f

                    var d2 = midDeg - displayDeg
                    if (d2 > 180f) d2 -= 360f
                    if (d2 < -180f) d2 += 360f
                    displayDeg = (displayDeg + d2 * alpha + 360f) % 360f
                    var deltaRep = abs(displayDeg - lastReportedDeg)
                    if (deltaRep > 180f) deltaRep = 360f - deltaRep
                    if (deltaRep >= 0.15f) {
                        lastReportedDeg = displayDeg
                        onDisplayHeadingCb.value(displayDeg)
                    }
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
                detectHorizontalDragGestures(
                    onDragStart = {
                        isDragging = true
                        recenterDelayMs = 2000f
                    },
                    onDragEnd = {
                        isDragging = false
                        recenterDelayMs = 2000f
                    },
                    onDragCancel = {
                        isDragging = false
                        recenterDelayMs = 2000f
                    },
                ) { _, dragAmount ->
                    manualPanDeg = (manualPanDeg - dragAmount * 0.25f) % 360f
                    recenterDelayMs = 2000f
                }
            }
            .pointerInput(Unit) {
                detectTapGestures { tapOffset ->
                    val hitRadiusPx = with(density) { 26.dp.toPx() }
                    val hit = lastRenderedPois.minByOrNull { (px, _) -> abs(px - tapOffset.x) }
                        ?.takeIf { (px, _) -> abs(px - tapOffset.x) <= hitRadiusPx }
                    if (hit != null) {
                        onSelectPoi(hit.second)
                        return@detectTapGestures
                    }
                    // Tapped outside any icon: smooth 1s pause
                    pauseRemainingMs = 1360f
                    isPaused = true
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
                .onGloballyPositioned { coords -> onCompassCanvasBounds(coords.boundsInRoot()) }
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
                    (if (isPaused || calibMessage != null) CvCrimson else CvObsidian).copy(alpha = if (calibMessage != null) 0.85f else 0.65f),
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

                // Heading-independent full-360 anti-overlap matching Pebble compass_ui.c (<=15% overlap)
                // Priority order: Destination -> Parking -> Home -> Priority Rank -> Closest Distance
                val orderedCandidates = pois.sortedWith(
                    compareByDescending<ClairvoyanceProtocol.NearbyPoi> { it.isDestination || it.iconId == ClairvoyanceProtocol.ICON_QUEST_MARKER }
                        .thenByDescending { it.isParking }
                        .thenByDescending { it.isHome }
                        .thenBy { it.priorityRank }
                        .thenBy { it.distanceMeters },
                )
                val admitted = ArrayList<ClairvoyanceProtocol.NearbyPoi>(orderedCandidates.size)
                val admittedAngWidth = ArrayList<Float>(orderedCandidates.size)
                for (cand in orderedCandidates) {
                    val isSpecial = cand.isDestination || cand.iconId == ClairvoyanceProtocol.ICON_QUEST_MARKER || cand.isParking || cand.isHome
                    val closeness = (1f - (cand.distanceMeters.toFloat() / rangeF)).coerceIn(0f, 1f)
                    // Match Pebble band_mode angular icon footprint (16..28px on 200px / 90deg = ~7.2..12.6 deg)
                    val angFootprint = 7.2f + closeness * 5.4f
                    var collides = false
                    if (!isSpecial) {
                        for (i in admitted.indices) {
                            var sep = abs(cand.bearingDeg - admitted[i].bearingDeg).toFloat()
                            if (sep > 180f) sep = 360f - sep
                            val minSep = (angFootprint + admittedAngWidth[i]) * 0.425f // <= 15% overlap
                            if (sep < minSep) {
                                collides = true
                                break
                            }
                        }
                    }
                    if (!collides) {
                        admitted.add(cand)
                        admittedAngWidth.add(angFootprint)
                    }
                }

                // Render farthest-to-nearest so closer POIs, Home, parking car, & destination marker sit cleanly on top
                val drawList = admitted.sortedWith(
                    compareBy<ClairvoyanceProtocol.NearbyPoi> { it.isDestination || it.iconId == ClairvoyanceProtocol.ICON_QUEST_MARKER }
                        .thenBy { it.isParking }
                        .thenBy { it.isHome }
                        .thenByDescending { it.distanceMeters },
                )
                lastRenderedPois.clear()
                for (p in drawList) {
                    var delta = p.bearingDeg - displayDeg
                    if (delta > 180f) delta -= 360f
                    if (delta < -180f) delta += 360f
                    val isDest = p.isDestination || p.iconId == ClairvoyanceProtocol.ICON_QUEST_MARKER
                    val isPark = p.isParking
                    val isHome = p.isHome
                    val closeness = (1f - (p.distanceMeters.toFloat() / rangeF)).coerceIn(0f, 1f)
                    val baseR = (8.5f + closeness * 5.5f) * u
                    val baseAlpha = 0.45f + closeness * 0.55f

                    val x: Float
                    val drawR: Float
                    val alpha: Float
                    var offCenterScale = 1f
                    if (isDest || isPark || isHome) {
                        if (isDest) {
                            val centerProximity = (1f - (abs(delta) / (fovDeg / 2f)).coerceIn(0f, 1f))
                            offCenterScale = 0.56f + 0.44f * centerProximity
                            x = when {
                                delta < -fovDeg / 2f -> 16f * u
                                delta > fovDeg / 2f -> w - 16f * u
                                else -> w / 2f + (delta / (fovDeg / 2f)) * (w / 2f)
                            }
                            drawR = baseR.coerceAtLeast(11f * u) * offCenterScale * markerAppearScale.value
                        } else {
                            if (abs(delta) > fovDeg / 2f) continue
                            x = w / 2f + (delta / (fovDeg / 2f)) * (w / 2f)
                            drawR = baseR.coerceAtLeast(11f * u)
                        }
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
                    if (isDest && markerBeaconProg.value in 0.01f..0.99f) {
                        val bp = markerBeaconProg.value
                        val bRad = (10f + 22f * bp) * u
                        val bAlpha = (1f - bp).coerceIn(0f, 1f)
                        val diamond = Path().apply {
                            moveTo(x, cy - bRad)
                            lineTo(x + bRad * 0.72f, cy)
                            lineTo(x, cy + bRad)
                            lineTo(x - bRad * 0.72f, cy)
                            close()
                        }
                        drawPath(diamond, CvCrimson.copy(alpha = bAlpha * 0.8f), style = Stroke(width = 2.4f * u))
                        val innerRad = bRad * 0.62f
                        val innerDiamond = Path().apply {
                            moveTo(x, cy - innerRad)
                            lineTo(x + innerRad * 0.72f, cy)
                            lineTo(x, cy + innerRad)
                            lineTo(x - innerRad * 0.72f, cy)
                            close()
                        }
                        drawPath(innerDiamond, CvBrass.copy(alpha = bAlpha * 0.9f), style = Stroke(width = 1.6f * u))
                    }
                    when {
                        isPark -> drawParkingCarIcon(x, cy, drawR, alpha)
                        isHome -> drawHomeIcon(x, cy, drawR, alpha)
                        else -> drawRpgPoiIcon(x, cy, p.category, drawR, alpha)
                    }
                    if (isDest) {
                        // Layer Skyrim quest marker ON TOP of the real POI icon, scaled by center proximity & appear anim
                        val markerH = 16f * u * offCenterScale * markerAppearScale.value
                        drawSkyrimMarkerCanvas(x, cy - drawR - 4f * u, markerH, CvCrimson, CvObsidian)
                    }
                }

                // Short expanding bottom-middle timer bar showing the 1s pause countdown
                if (pauseRemainingMs > 0f) {
                    val prog = ((1360f - pauseRemainingMs) / 1360f).coerceIn(0f, 1f)
                    val halfW = (w * 0.28f) * prog
                    val barY = size.height - 2.5f * u
                    drawLine(
                        color = CvCrimson,
                        start = Offset(w / 2f - halfW, barY),
                        end = Offset(w / 2f + halfW, barY),
                        strokeWidth = 3f * u,
                        cap = StrokeCap.Round,
                    )
                    drawCircle(CvBrass, radius = 2f * u, center = Offset(w / 2f, barY))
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
            } else if (calibMessage != null) {
                FigureEightCalibIcon(size = 18.dp, color = CvCrimson, accent = CvBrassDark)
                Spacer(Modifier.width(6.dp))
                Text(
                    text = calibMessage,
                    fontFamily = FontFamily.Serif,
                    style = MaterialTheme.typography.labelSmall,
                    color = CvCrimson,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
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
                    text = "$cardName · Tap to pause",
                    fontFamily = FontFamily.Serif,
                    style = MaterialTheme.typography.labelSmall,
                    color = CvMutedInk,
                    letterSpacing = 1.sp,
                )
            }
        }
    }
}

private fun CvPlace?.displayLabel(fallback: String = "Home"): String = when {
    this == null -> fallback
    isHome -> "Home"
    else -> label.ifBlank { fallback }
}

private fun DrawScope.drawSkyrimMarkerCanvas(cx: Float, cy: Float, h: Float, fill: Color = Color.White, stroke: Color = CvCrimson) {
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
    val outerW = (h * 0.17f).coerceIn(2.6f, 4.6f)
    val innerW = (h * 0.095f).coerceIn(1.4f, 2.6f)
    // Pass 1: thin black outer stroke
    drawPath(top, CvObsidian, style = Stroke(width = outerW, join = StrokeJoin.Miter))
    drawPath(body, CvObsidian, style = Stroke(width = outerW, join = StrokeJoin.Miter))
    // Pass 2: thin red inner stroke
    drawPath(top, CvCrimson, style = Stroke(width = innerW, join = StrokeJoin.Miter))
    drawPath(body, CvCrimson, style = Stroke(width = innerW, join = StrokeJoin.Miter))
    // Pass 3: crisp white fill
    drawPath(top, Color.White)
    drawPath(body, Color.White)
}

private fun DrawScope.drawHomeIcon(cx: Float, cy: Float, bgR: Float, alpha: Float) {
    val u = bgR / 11.5f
    val ink = CvObsidian.copy(alpha = alpha)
    val crim = CvCrimson.copy(alpha = alpha)
    val parch = CvParchment.copy(alpha = alpha)
    val parchL = CvParchmentLight.copy(alpha = alpha)
    val brass = CvBrass.copy(alpha = alpha)

    drawCircle(parchL, radius = bgR, center = Offset(cx, cy))
    drawCircle(brass, radius = bgR, center = Offset(cx, cy), style = Stroke(width = (1.6f * u).coerceAtLeast(1.2f)))
    // House body
    drawRect(parch, topLeft = Offset(cx - 4.4f * u, cy - 0.2f * u), size = Size(8.8f * u, 5.8f * u))
    drawRect(ink, topLeft = Offset(cx - 4.4f * u, cy - 0.2f * u), size = Size(8.8f * u, 5.8f * u), style = Stroke(1.1f * u))
    // Crimson pitched roof
    val roof = Path().apply {
        moveTo(cx - 6.2f * u, cy + 0.4f * u)
        lineTo(cx, cy - 6.0f * u)
        lineTo(cx + 6.2f * u, cy + 0.4f * u)
        close()
    }
    drawPath(roof, crim)
    drawPath(roof, ink, style = Stroke(1.1f * u, join = StrokeJoin.Round))
    // Door
    drawRect(ink, topLeft = Offset(cx - 1.4f * u, cy + 2.2f * u), size = Size(2.8f * u, 3.4f * u))
}

private fun DrawScope.drawParkingCarIcon(cx: Float, cy: Float, bgR: Float, alpha: Float) {
    val u = bgR / 11.5f
    val ink = CvObsidian.copy(alpha = alpha)
    val crim = CvCrimson.copy(alpha = alpha)
    val parchL = CvParchmentLight.copy(alpha = alpha)

    drawCircle(parchL, radius = bgR, center = Offset(cx, cy))
    drawCircle(crim, radius = bgR, center = Offset(cx, cy), style = Stroke(width = (1.6f * u).coerceAtLeast(1.2f)))
    // Roof / cabin trapezoid
    val roof = Path().apply {
        moveTo(cx - 4.5f * u, cy - 0.5f * u)
        lineTo(cx - 3.0f * u, cy - 4.2f * u)
        lineTo(cx + 3.0f * u, cy - 4.2f * u)
        lineTo(cx + 4.5f * u, cy - 0.5f * u)
        close()
    }
    drawPath(roof, crim)
    drawPath(roof, ink, style = Stroke(1.0f * u, join = StrokeJoin.Round))
    // Lower body
    drawRoundRect(
        color = crim,
        topLeft = Offset(cx - 6.2f * u, cy - 0.6f * u),
        size = Size(12.4f * u, 4.4f * u),
        cornerRadius = CornerRadius(1.2f * u, 1.2f * u),
    )
    drawRoundRect(
        color = ink,
        topLeft = Offset(cx - 6.2f * u, cy - 0.6f * u),
        size = Size(12.4f * u, 4.4f * u),
        cornerRadius = CornerRadius(1.2f * u, 1.2f * u),
        style = Stroke(1.0f * u),
    )
    // Wheels
    drawCircle(ink, radius = 1.9f * u, center = Offset(cx - 3.4f * u, cy + 4.0f * u))
    drawCircle(ink, radius = 1.9f * u, center = Offset(cx + 3.4f * u, cy + 4.0f * u))
    drawCircle(parchL, radius = 0.7f * u, center = Offset(cx - 3.4f * u, cy + 4.0f * u))
    drawCircle(parchL, radius = 0.7f * u, center = Offset(cx + 3.4f * u, cy + 4.0f * u))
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
private fun DiamondRefreshAnimation(size: Dp, color: Color, accent: Color) {
    val inf = rememberInfiniteTransition(label = "diamondRefresh")
    val phase by inf.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "phase",
    )
    Canvas(modifier = Modifier.size(size)) {
        val u = 1.dp.toPx()
        val cx = this.size.width / 2f
        val cy = this.size.height / 2f
        val bob = sin(phase * 2f * PI).toFloat() * 1.6f * u
        val spinW = (abs(cos(phase * 2f * PI).toFloat()).coerceAtLeast(0.28f)) * 6.5f * u
        val halfH = 7.6f * u

        val d = Path().apply {
            moveTo(cx, cy - halfH + bob)
            lineTo(cx + spinW, cy + bob)
            lineTo(cx, cy + halfH + bob)
            lineTo(cx - spinW, cy + bob)
            close()
        }
        drawPath(d, color = accent.copy(alpha = 0.35f))
        drawPath(d, color = color, style = Stroke(width = 1.5f * u, join = StrokeJoin.Round))

        // Orbiting glint dot circling the spinning diamond
        val ang = phase * 2f * PI
        val gx = cx + (cos(ang).toFloat() * 8.6f * u)
        val gy = cy + (sin(ang).toFloat() * 4.5f * u)
        drawCircle(color = accent, radius = 1.7f * u, center = Offset(gx, gy))
    }
}

@Composable
private fun RpgQuillIcon(size: Dp, color: Color) {
    Canvas(modifier = Modifier.size(size)) {
        val u = 1.dp.toPx()
        val w = this.size.width
        val h = this.size.height
        // Curved feather body from bottom-left nib up to top-right tip
        val feather = Path().apply {
            moveTo(w * 0.22f, h * 0.78f)
            cubicTo(w * 0.22f, h * 0.38f, w * 0.48f, h * 0.14f, w * 0.84f, h * 0.14f)
            cubicTo(w * 0.84f, h * 0.42f, w * 0.64f, h * 0.68f, w * 0.28f, h * 0.72f)
            close()
        }
        drawPath(feather, color = color.copy(alpha = 0.22f))
        drawPath(feather, color = color, style = Stroke(width = 1.35f * u, join = StrokeJoin.Round, cap = StrokeCap.Round))
        // Quill shaft & nib tip
        drawLine(
            color = color,
            start = Offset(w * 0.14f, h * 0.86f),
            end = Offset(w * 0.78f, h * 0.20f),
            strokeWidth = 1.45f * u,
            cap = StrokeCap.Round,
        )
        // Small feather notch
        drawLine(
            color = color,
            start = Offset(w * 0.56f, h * 0.42f),
            end = Offset(w * 0.68f, h * 0.46f),
            strokeWidth = 1.1f * u,
            cap = StrokeCap.Round,
        )
    }
}

@Composable
private fun RpgObeliskIcon(size: Dp, color: Color, accent: Color) {
    Canvas(modifier = Modifier.size(size)) {
        val u = 1.dp.toPx()
        val cx = this.size.width / 2f
        val cy = this.size.height / 2f
        val diamond = Path().apply {
            moveTo(cx, cy - 8.5f * u)
            lineTo(cx + 5.2f * u, cy)
            lineTo(cx, cy + 8.5f * u)
            lineTo(cx - 5.2f * u, cy)
            close()
        }
        drawPath(diamond, color = color, style = Stroke(width = 1.5f * u, join = StrokeJoin.Round))
        // Subtle inner facet / mystical eye matching the Obelisk theme
        drawLine(color = accent, start = Offset(cx, cy - 7.0f * u), end = Offset(cx, cy + 7.0f * u), strokeWidth = 1.0f * u)
        drawCircle(color = accent, radius = 1.7f * u, center = Offset(cx, cy))
        drawCircle(color = color, radius = 0.7f * u, center = Offset(cx, cy))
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
private fun ActiveQuestRowCard(
    quest: CvQuest,
    onSelect: () -> Unit,
    onEdit: () -> Unit,
) {
    val popScale = remember(quest.id) { Animatable(0.94f) }
    LaunchedEffect(quest.id) {
        popScale.animateTo(1.02f, animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing))
        popScale.animateTo(1f, animationSpec = tween(durationMillis = 140, easing = FastOutSlowInEasing))
    }
    val xpText = if (quest.isTemporary) "+25 XP · Temporary" else "+${ClairvoyanceProtocol.xpForImportance(quest.importance)} XP · Active Quest"
    OblivionCard(
        containerColor = CvCrimson,
        borderColor = CvBrass,
        innerBorderColor = CvBrass.copy(alpha = 0.6f),
        borderWidth = 2.dp,
        bevelDp = 7f,
        onClick = onSelect,
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = popScale.value
                scaleY = popScale.value
            },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SkyrimQuestMarker(size = 26.dp, fill = CvParchmentLight, stroke = CvObsidian)
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${quest.dueLabel} · ${quest.location.displayLabel("Home")}",
                    style = MaterialTheme.typography.labelSmall,
                    color = CvBrass,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = quest.title,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    color = CvParchmentLight,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = xpText,
                    style = MaterialTheme.typography.labelSmall,
                    color = CvParchment.copy(alpha = 0.9f),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            OblivionButton(
                onClick = onEdit,
                containerColor = CvObsidian.copy(alpha = 0.35f),
                contentColor = CvParchmentLight,
                borderColor = CvBrass,
                innerBorderColor = Color.Transparent,
                bevelDp = 5f,
                modifier = Modifier.size(34.dp),
            ) {
                RpgQuillIcon(size = 19.dp, color = CvParchmentLight)
            }
        }
    }
}

@Composable
private fun AnimatedActiveQuestDivider(animKey: String) {
    val prog = remember(animKey) { Animatable(0f) }
    LaunchedEffect(animKey) {
        prog.animateTo(1f, animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing))
    }
    val p = prog.value
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Beat 1: crimson diamond seed pops in at left
        val dScale = (p / 0.33f).coerceIn(0f, 1.12f).let { if (it > 1f) 1f + (1.12f - it) else it }
        Canvas(modifier = Modifier.size(14.dp)) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val r = (size.minDimension / 2f) * dScale
            if (r > 0.5f) {
                val d = Path().apply {
                    moveTo(cx, cy - r)
                    lineTo(cx + r * 0.8f, cy)
                    lineTo(cx, cy + r)
                    lineTo(cx - r * 0.8f, cy)
                    close()
                }
                drawPath(d, CvCrimson)
            }
        }
        if (p > 0.5f) {
            val slidePx = ((1f - ((p - 0.5f) / 0.5f).coerceIn(0f, 1f)) * 10f)
            Spacer(Modifier.width((6 + slidePx).dp))
            Text(
                text = "UP NEXT",
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Bold,
                fontSize = 10.sp,
                letterSpacing = 1.2.sp,
                color = CvCrimson,
            )
            Spacer(Modifier.width(8.dp))
        } else {
            Spacer(Modifier.width(6.dp))
        }
        // Beat 2: dark-gold / brass horizontal line wipes cleanly rightward
        val lineFrac = ((p - 0.25f) / 0.55f).coerceIn(0f, 1f)
        Canvas(
            modifier = Modifier
                .weight(1f)
                .height(8.dp),
        ) {
            val cy = size.height / 2f
            if (lineFrac > 0f) {
                drawLine(
                    color = CvBrassDark,
                    start = Offset(0f, cy),
                    end = Offset(size.width * lineFrac, cy),
                    strokeWidth = 1.4.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}

@Composable
private fun TempQuestRowCard(
    quest: CvQuest,
    onSetActive: () -> Unit,
    onEdit: () -> Unit,
) {
    OblivionCard(
        containerColor = Color(0xFFF3E6D4),
        borderColor = CvBrassDark,
        innerBorderColor = CvCrimson.copy(alpha = 0.45f),
        borderWidth = 1.5.dp,
        bevelDp = 6f,
        onClick = onSetActive,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(30.dp)
                    .background(CvCrimson.copy(alpha = 0.72f)),
            )
            Spacer(Modifier.width(7.dp))
            Box(
                modifier = Modifier.size(28.dp),
                contentAlignment = Alignment.Center,
            ) {
                TempWaypointIcon(size = 20.dp, fill = CvCrimson, stroke = CvObsidian)
            }
            Spacer(Modifier.width(7.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = quest.title,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    color = CvObsidian,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "+25 XP · Temporary · ${quest.location.displayLabel("Waypoint")}",
                    style = MaterialTheme.typography.labelSmall,
                    color = CvCrimson,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(6.dp))
            OblivionButton(
                onClick = onEdit,
                containerColor = CvBrass.copy(alpha = 0.25f),
                contentColor = CvObsidian,
                borderColor = CvBrassDark,
                innerBorderColor = Color.Transparent,
                bevelDp = 4f,
                modifier = Modifier.size(28.dp),
            ) {
                RpgQuillIcon(size = 16.dp, color = CvObsidian)
            }
        }
    }
}

@Composable
private fun QuestRowCard(
    quest: CvQuest,
    isActive: Boolean,
    onSetActive: () -> Unit,
    onEdit: () -> Unit,
) {
    val isSynced = quest.source in setOf("calendar", "todoist", "ticktick", "gtasks", "keep")
    val sourceLabel = when (quest.source) {
        "calendar" -> "Calendar"
        "todoist" -> "Todoist"
        "ticktick" -> "TickTick"
        "gtasks" -> "Google Tasks"
        "keep" -> "Keep"
        "oracle" -> "Obelisk"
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
        onClick = onSetActive,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.size(34.dp),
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
                    text = "${quest.dueLabel} · ${quest.location.displayLabel("Home")}",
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
                onClick = onEdit,
                containerColor = CvBrass.copy(alpha = 0.22f),
                contentColor = CvObsidian,
                borderColor = CvBrassDark,
                innerBorderColor = Color.Transparent,
                bevelDp = 5f,
                modifier = Modifier.size(34.dp),
            ) {
                RpgQuillIcon(size = 19.dp, color = CvObsidian)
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
internal fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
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
private fun ObeliskCrystalAnimation(modifier: Modifier = Modifier) {
    var tick by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        var lastNs = 0L
        while (true) {
            withFrameNanos { ns ->
                val dt = if (lastNs == 0L) 0.016f else ((ns - lastNs) / 1_000_000_000f).coerceIn(0f, 0.05f)
                lastNs = ns
                tick = (tick + dt) % 2.4f
            }
        }
    }
    val phaseNorm = tick / 2.4f
    val dotCount = ((tick * 2.5f).toInt() % 4)
    val label = "Consulting Obelisk" + ".".repeat(dotCount)
    val shape = remember { OblivionShape(6f) }

    Column(
        modifier = modifier
            .clip(shape)
            .background(CvParchmentLight)
            .border(1.5.dp, CvBrassDark, shape)
            .padding(horizontal = 12.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(104.dp),
        ) {
            val u = 1.dp.toPx()
            val cx = size.width / 2f
            val centerY = size.height / 2f
            val bob = sin(phaseNorm * 2f * PI.toFloat()) * 4.5f * u
            val cy = centerY + bob

            fun diamondPath(px: Float, py: Float, rx: Float, ry: Float): Path = Path().apply {
                moveTo(px, py - ry)
                lineTo(px + rx, py)
                lineTo(px, py + ry)
                lineTo(px - rx, py)
                close()
            }

            // Expanding crisp geometric pulse ring behind diamond
            val pulseP = (phaseNorm * 2f) % 1f
            val prx = (18f + pulseP * 22f) * u
            val pry = (24f + pulseP * 16f) * u
            drawPath(
                path = diamondPath(cx, centerY, prx, pry),
                color = if (pulseP < 0.6f) CvBrassDark else CvBrassDark.copy(alpha = 0.35f),
                style = Stroke(width = 1.2f * u),
            )

            // 4 orbiting rune-dots on a slanted ellipse around the diamond
            for (i in 0 until 4) {
                val angle = (phaseNorm + i * 0.25f) * 2f * PI.toFloat()
                val rx = cx + cos(angle) * 42f * u
                val ry = centerY + sin(angle) * 18f * u
                val front = sin(angle) >= 0f
                drawCircle(
                    color = if ((i and 1) == 1) CvBrass else CvCrimson,
                    radius = (if (front) 3.6f else 2.4f) * u,
                    center = Offset(rx, ry),
                )
            }

            // Bobbing crimson Obelisk diamond with blinking inner eye-diamond
            val mainDiamond = diamondPath(cx, cy, 15f * u, 24f * u)
            drawPath(mainDiamond, CvCrimson)
            drawPath(mainDiamond, CvObsidian, style = Stroke(width = 2.2f * u, join = StrokeJoin.Round))

            val eyeStep = ((phaseNorm * 6f).toInt() % 6)
            val eyeRy = (if (eyeStep == 5) 2.2f else 8f) * u
            val eyeDiamond = diamondPath(cx, cy, 7f * u, eyeRy)
            drawPath(eyeDiamond, CvParchmentLight)
            drawPath(eyeDiamond, CvObsidian, style = Stroke(width = 1.3f * u, join = StrokeJoin.Round))
            if (eyeStep != 5) {
                drawCircle(CvObsidian, radius = 2.4f * u, center = Offset(cx, cy))
            }

            // Staggered micro-pop corner sparkles
            val sp = (phaseNorm * 2f) % 1f
            val sparkColor = if (sp < 0.5f) CvCrimson else CvBrassDark
            if (sp < 0.65f) {
                val r0 = (2.5f + sp * 4f) * u
                val sx = cx - 32f * u
                val sy = cy - 24f * u
                drawLine(sparkColor, Offset(sx - r0, sy), Offset(sx + r0, sy), strokeWidth = 1.4f * u, cap = StrokeCap.Round)
                drawLine(sparkColor, Offset(sx, sy - r0), Offset(sx, sy + r0), strokeWidth = 1.4f * u, cap = StrokeCap.Round)
            }
            if (sp >= 0.35f) {
                val r1 = (2.5f + (sp - 0.35f) * 4f) * u
                val sx = cx + 32f * u
                val sy = cy - 20f * u
                drawLine(sparkColor, Offset(sx - r1, sy), Offset(sx + r1, sy), strokeWidth = 1.4f * u, cap = StrokeCap.Round)
                drawLine(sparkColor, Offset(sx, sy - r1), Offset(sx, sy + r1), strokeWidth = 1.4f * u, cap = StrokeCap.Round)
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = label,
            fontFamily = FontFamily.Serif,
            fontWeight = FontWeight.Bold,
            fontSize = 15.sp,
            color = CvObsidian,
        )
        Text(
            text = "Reading omens...",
            style = MaterialTheme.typography.bodySmall,
            color = CvMutedInk,
        )
    }
}

@Composable
private fun SkyrimQuestMarker(size: Dp, fill: Color = Color.White, stroke: Color = CvCrimson) {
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
        val outerW = (w * 0.17f).coerceIn(3.2f, 5.2f)
        val innerW = (w * 0.095f).coerceIn(1.8f, 3.0f)
        // Pass 1: thin black outer stroke
        drawPath(topDiamond, CvObsidian, style = Stroke(width = outerW, join = StrokeJoin.Miter))
        drawPath(arrow, CvObsidian, style = Stroke(width = outerW, join = StrokeJoin.Miter))
        // Pass 2: thin red inner stroke
        drawPath(topDiamond, CvCrimson, style = Stroke(width = innerW, join = StrokeJoin.Miter))
        drawPath(arrow, CvCrimson, style = Stroke(width = innerW, join = StrokeJoin.Miter))
        // Pass 3: crisp white fill
        drawPath(topDiamond, Color.White)
        drawPath(arrow, Color.White)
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

@Composable
private fun FigureEightCalibIcon(size: Dp, color: Color, accent: Color) {
    val inf = rememberInfiniteTransition(label = "fig8")
    val phase by inf.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(1500, easing = LinearEasing)),
        label = "fig8Phase",
    )
    Canvas(modifier = Modifier.size(size)) {
        val cx = this.size.width / 2f
        val cy = this.size.height / 2f
        val ax = this.size.width * 0.42f
        val ay = this.size.height * 0.34f
        val path = Path()
        val steps = 28
        for (i in 0..steps) {
            val t = (i.toFloat() / steps) * (2.0 * PI).toFloat()
            val x = cx + ax * sin(t)
            val y = cy + ay * sin(2f * t) * 0.68f
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, accent, style = Stroke(width = 1.6f.dp.toPx(), cap = StrokeCap.Round))
        val bx = cx + ax * sin(phase)
        val by = cy + ay * sin(2f * phase) * 0.68f
        drawCircle(color, radius = 2.6f.dp.toPx(), center = Offset(bx, by))
    }
}

@Composable
private fun ActiveQuestLaunchOverlay(
    quest: CvQuest,
    state: CvUiState,
    compassCanvasBounds: Rect,
    overlayRootOffset: Offset,
    compassDisplayDegProvider: () -> Float,
    onFinished: () -> Unit,
) {
    val prog = remember(quest.id) { Animatable(0f) }
    val density = LocalDensity.current
    LaunchedEffect(quest.id) {
        prog.animateTo(1f, animationSpec = tween(durationMillis = 1080, easing = LinearEasing))
        onFinished()
    }
    val t = prog.value
    fun easeOutCubic(x: Float): Float {
        val inv = (1f - x).coerceIn(0f, 1f)
        return 1f - inv * inv * inv
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(quest.id) {
                detectTapGestures { onFinished() }
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val u = with(density) { 1.dp.toPx() }
            val cx = size.width / 2f
            val centerY = size.height * 0.47f

            // Use the exact measured bounds of the compass Canvas relative to this overlay
            val left: Float
            val top: Float
            val w: Float
            val h: Float
            if (compassCanvasBounds != Rect.Zero) {
                left = compassCanvasBounds.left - overlayRootOffset.x
                top = compassCanvasBounds.top - overlayRootOffset.y
                w = compassCanvasBounds.width
                h = compassCanvasBounds.height
            } else {
                left = 14f * u
                top = 92f * u
                w = size.width - 28f * u
                h = 60f * u
            }

            // Compute exact destination bearing/distance matching ClairvoyanceCompassHeader
            val questLoc = when {
                quest.location != null && (quest.location.lat != 0.0 || quest.location.lon != 0.0) -> quest.location
                quest.location?.isHome == true && state.settings.homeLocation != null -> state.settings.homeLocation
                else -> null
            }
            val matchedDestPoi = state.pois.firstOrNull { p ->
                (p.isDestination || p.iconId == ClairvoyanceProtocol.ICON_QUEST_MARKER) && (
                    p.id == "quest_${quest.id}" ||
                        (quest.id == "temp_parked_car" && p.isParking) ||
                        (questLoc != null && (
                            (questLoc.isHome && p.isHome) ||
                                ClairvoyanceProtocol.haversineMeters(p.lat, p.lon, questLoc.lat, questLoc.lon) <= 65.0 ||
                                p.name.equals(questLoc.label, ignoreCase = true)
                            ))
                    )
            }
            val anchorLat = state.userLat ?: state.settings.homeLocation?.lat
            val anchorLon = state.userLon ?: state.settings.homeLocation?.lon
            val bearingDist: Pair<Float, Float>? = when {
                matchedDestPoi != null -> matchedDestPoi.bearingDeg.toFloat() to matchedDestPoi.distanceMeters.toFloat()
                questLoc != null && anchorLat != null && anchorLon != null -> {
                    ClairvoyanceProtocol.initialBearingDeg(anchorLat, anchorLon, questLoc.lat, questLoc.lon).toFloat() to
                        ClairvoyanceProtocol.haversineMeters(anchorLat, anchorLon, questLoc.lat, questLoc.lon).toFloat()
                }
                else -> null
            }

            val targetX: Float
            val targetY: Float
            val targetMarkerH: Float
            if (bearingDist != null) {
                val (bearingDeg, distMeters) = bearingDist
                val displayDeg = compassDisplayDegProvider()
                val fovDeg = 90f
                val halfFov = fovDeg / 2f
                var delta = bearingDeg - displayDeg
                if (delta > 180f) delta -= 360f
                if (delta < -180f) delta += 360f
                val xInCanvas = when {
                    delta < -halfFov -> 16f * u
                    delta > halfFov -> w - 16f * u
                    else -> w / 2f + (delta / halfFov) * (w / 2f)
                }
                val rangeF = state.rangeMeters.coerceAtLeast(100).toFloat()
                val closeness = (1f - (distMeters / rangeF)).coerceIn(0f, 1f)
                val baseR = (8.5f + closeness * 5.5f) * u
                val centerProximity = (1f - (abs(delta) / halfFov).coerceIn(0f, 1f))
                val offCenterScale = 0.56f + 0.44f * centerProximity
                val drawR = baseR.coerceAtLeast(11f * u) * offCenterScale
                val cy = h / 2f + 4f * u
                targetX = left + xInCanvas
                targetY = top + cy - drawR - 4f * u
                targetMarkerH = 16f * u * offCenterScale
            } else {
                // No compass coordinates: fly to the Active Quest row's left marker slot
                targetX = left + 22f * u
                targetY = top + h + 86f * u
                targetMarkerH = 22f * u
            }

            if (t < 0.34f) {
                if (t < 0.12f) {
                    // Beat 1a: Obelisk diamond with eye shrinks into an anticipation dot
                    val p = (t / 0.12f).coerceIn(0f, 1f)
                    val rx = (18f + (4f - 18f) * p) * u
                    val ry = (28f + (4f - 28f) * p) * u
                    val ob = Path().apply {
                        moveTo(cx, centerY - ry)
                        lineTo(cx + rx, centerY)
                        lineTo(cx, centerY + ry)
                        lineTo(cx - rx, centerY)
                        close()
                    }
                    drawPath(ob, CvCrimson)
                    drawPath(ob, CvObsidian, style = Stroke(width = 2.2f * u))
                    if (p < 0.65f) {
                        val eye = Path().apply {
                            moveTo(cx, centerY - ry * 0.36f)
                            lineTo(cx + rx * 0.44f, centerY)
                            lineTo(cx, centerY + ry * 0.36f)
                            lineTo(cx - rx * 0.44f, centerY)
                            close()
                        }
                        drawPath(eye, Color.White)
                    }
                } else {
                    // Beat 1b: Pops with spring overshoot into Skyrim Active Quest marker + sparkles
                    val p = ((t - 0.12f) / 0.22f).coerceIn(0f, 1f)
                    val markerH = when {
                        p < 0.65f -> (16f + (78f - 16f) * easeOutCubic(p / 0.65f)) * u
                        else -> (78f + (64f - 78f) * ((p - 0.65f) / 0.35f)) * u
                    }
                    drawSkyrimMarkerCanvas(cx, centerY, markerH)
                    val sp = (26f + 34f * p) * u
                    val rayLen = 8f * u
                    drawLine(CvCrimson, Offset(cx - sp, centerY - sp), Offset(cx - sp - rayLen, centerY - sp - rayLen), strokeWidth = 2.4f * u, cap = StrokeCap.Round)
                    drawLine(CvCrimson, Offset(cx + sp, centerY - sp), Offset(cx + sp + rayLen, centerY - sp - rayLen), strokeWidth = 2.4f * u, cap = StrokeCap.Round)
                    drawLine(CvBrassDark, Offset(cx - sp, centerY + sp), Offset(cx - sp - rayLen, centerY + sp + rayLen), strokeWidth = 2.4f * u, cap = StrokeCap.Round)
                    drawLine(CvBrassDark, Offset(cx + sp, centerY + sp), Offset(cx + sp + rayLen, centerY + sp + rayLen), strokeWidth = 2.4f * u, cap = StrokeCap.Round)
                }
            } else if (t < 0.68f) {
                // Beat 2: Marker flies smoothly along exact diagonal path to compass destination (or quest row)
                val p = easeOutCubic(((t - 0.34f) / 0.34f).coerceIn(0f, 1f))
                val dx = targetX - cx
                val dy = targetY - centerY
                val dist = hypot(dx, dy).coerceAtLeast(1f)
                val ux = dx / dist
                val uy = dy / dist
                val px = -uy
                val py = ux
                val mx = cx + dx * p
                val my = centerY + dy * p
                val mh = (64f * u) + (targetMarkerH - 64f * u) * p

                val trailStart = 24f * u
                val sideOffsets = floatArrayOf(-14f * u, 0f, 14f * u)
                val trailLengths = floatArrayOf(24f * u, 34f * u, 24f * u)
                val trailColors = arrayOf(CvCrimson, CvBrass, CvCrimson)
                for (i in 0..2) {
                    val sx = mx - ux * trailStart + px * sideOffsets[i]
                    val sy = my - uy * trailStart + py * sideOffsets[i]
                    val ex = sx - ux * trailLengths[i]
                    val ey = sy - uy * trailLengths[i]
                    drawLine(trailColors[i], Offset(sx, sy), Offset(ex, ey), strokeWidth = 2.2f * u, cap = StrokeCap.Round)
                }
                drawSkyrimMarkerCanvas(mx, my, mh)
            } else {
                // Beat 3: Double diamond shockwave burst landing at exact destination coordinates
                val p = ((t - 0.68f) / 0.32f).coerceIn(0f, 1f)
                val outerR = (12f + 44f * easeOutCubic(p)) * u
                val innerR = outerR * 0.62f
                val alpha = (1f - p).coerceIn(0f, 1f)
                val outer = Path().apply {
                    moveTo(targetX, targetY - outerR)
                    lineTo(targetX + outerR * 0.72f, targetY)
                    lineTo(targetX, targetY + outerR)
                    lineTo(targetX - outerR * 0.72f, targetY)
                    close()
                }
                val inner = Path().apply {
                    moveTo(targetX, targetY - innerR)
                    lineTo(targetX + innerR * 0.72f, targetY)
                    lineTo(targetX, targetY + innerR)
                    lineTo(targetX - innerR * 0.72f, targetY)
                    close()
                }
                drawPath(outer, CvCrimson.copy(alpha = alpha), style = Stroke(width = 3f * u))
                drawPath(inner, CvBrass.copy(alpha = alpha), style = Stroke(width = 2f * u))
                if (p < 0.7f) {
                    drawSkyrimMarkerCanvas(targetX, targetY, targetMarkerH * (1f - p * 0.25f))
                }
            }
        }

        // Plaque shown cleanly during Beat 1, collapsing horizontally into a brass line in early Beat 2
        if (t in 0.12f..0.46f) {
            val scaleX = if (t < 0.34f) 1f else (1f - ((t - 0.34f) / 0.12f)).coerceIn(0f, 1f)
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(top = 128.dp)
                    .graphicsLayer { this.scaleX = scaleX },
            ) {
                Surface(
                    shape = OblivionShape(6f),
                    color = CvCrimson,
                    border = BorderStroke(1.5.dp, CvBrass),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = "ACTIVE QUEST",
                            fontFamily = FontFamily.Serif,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            letterSpacing = 1.6.sp,
                            color = CvBrass,
                        )
                        Text(
                            text = quest.title,
                            fontFamily = FontFamily.Serif,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            color = CvParchmentLight,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

private data class ChestGemSpec(val vx: Float, val vy: Float, val delayMs: Float, val rxDp: Float, val ryDp: Float)

private val CHEST_GEM_SPECS: List<ChestGemSpec> = listOf(
    ChestGemSpec(0f, 152f, 0f, 6.5f, 9f),
    ChestGemSpec(-42f, 138f, 25f, 5.5f, 7.5f),
    ChestGemSpec(42f, 138f, 45f, 5.5f, 7.5f),
    ChestGemSpec(-20f, 146f, 65f, 5.5f, 7.5f),
    ChestGemSpec(20f, 146f, 85f, 5.5f, 7.5f),
    ChestGemSpec(-62f, 122f, 105f, 5f, 7f),
    ChestGemSpec(62f, 122f, 110f, 5f, 7f),
    ChestGemSpec(-32f, 120f, 130f, 4.5f, 6.5f),
    ChestGemSpec(32f, 120f, 145f, 4.5f, 6.5f),
    ChestGemSpec(-10f, 134f, 165f, 5.5f, 7.5f),
    ChestGemSpec(10f, 134f, 180f, 5.5f, 7.5f),
    ChestGemSpec(-54f, 144f, 195f, 5.5f, 7.5f),
    ChestGemSpec(54f, 144f, 200f, 5.5f, 7.5f),
    ChestGemSpec(-72f, 106f, 225f, 4.5f, 6.5f),
    ChestGemSpec(72f, 106f, 230f, 4.5f, 6.5f),
)

@Composable
private fun QuestCompleteChestOverlay(
    event: QuestCompleteAnimEvent,
    onFinished: () -> Unit,
) {
    val totalMs = 2350f
    val elapsedMs = remember(event.id) { Animatable(0f) }
    val density = LocalDensity.current
    LaunchedEffect(event.id) {
        elapsedMs.animateTo(totalMs, animationSpec = tween(durationMillis = totalMs.toInt(), easing = LinearEasing))
        onFinished()
    }
    val ms = elapsedMs.value
    val imp = event.importance.coerceIn(1, 5)
    val gemCount = imp * 3

    fun easeOutCubic(x: Float): Float {
        val inv = (1f - x).coerceIn(0f, 1f)
        return 1f - inv * inv * inv
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CvObsidian.copy(alpha = 0.42f))
            .pointerInput(event.id) {
                detectTapGestures { onFinished() }
            },
        contentAlignment = Alignment.Center,
    ) {
        OblivionCard(
            borderColor = CvBrassDark,
            containerColor = CvParchmentLight,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 28.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Canvas(
                    modifier = Modifier
                        .width(240.dp)
                        .height(170.dp),
                ) {
                    val u = with(density) { 1.dp.toPx() }
                    val cx = size.width / 2f
                    val chestY = size.height * 0.68f
                    val bw = (76f + imp * 8f) * u
                    val bh = (36f + imp * 3f) * u

                    if (ms < 240f) {
                        val p = (ms / 240f).coerceIn(0f, 1f)
                        drawCircle(CvCrimson, radius = (6f + 22f * easeOutCubic(p)) * u, center = Offset(cx, chestY))
                        return@Canvas
                    }

                    val shake = if (ms in 240f..420f) {
                        if (((ms / 36f).toInt() % 2) == 0) -3.5f * u else 3.5f * u
                    } else 0f
                    val chx = cx + shake

                    val lidOpenPct = when {
                        ms < 420f -> 0f
                        ms < 620f -> easeOutCubic((ms - 420f) / 200f) * 1.12f
                        ms < 720f -> 1.12f - 0.12f * ((ms - 620f) / 100f)
                        else -> 1f
                    }
                    val lidLift = 32f * u * lidOpenPct

                    // Geometric burst rays behind open lid & flying diamonds
                    if (ms in 460f..1180f) {
                        val rayCycle = (((ms - 460f) % 260f) / 260f)
                        val rayLen = (14f + 16f * rayCycle) * u
                        val ry0 = chestY - lidLift * 0.55f
                        drawLine(CvBrass, Offset(chx, ry0), Offset(chx, ry0 - rayLen - 12f * u), strokeWidth = 2.8f * u, cap = StrokeCap.Round)
                        drawLine(CvCrimson, Offset(chx - 24f * u, ry0), Offset(chx - 34f * u - rayLen * 0.5f, ry0 - rayLen), strokeWidth = 2.4f * u, cap = StrokeCap.Round)
                        drawLine(CvCrimson, Offset(chx + 24f * u, ry0), Offset(chx + 34f * u + rayLen * 0.5f, ry0 - rayLen), strokeWidth = 2.4f * u, cap = StrokeCap.Round)
                    }

                    // Open lid hinged behind chest mouth
                    val lidPath = Path().apply {
                        val lx = chx - bw / 2f
                        val ly = chestY - 22f * u - lidLift
                        val b = 5f * u
                        moveTo(lx + b, ly)
                        lineTo(lx + bw - b, ly)
                        lineTo(lx + bw, ly + b)
                        lineTo(lx + bw, ly + 22f * u - b)
                        lineTo(lx + bw - b, ly + 22f * u)
                        lineTo(lx + b, ly + 22f * u)
                        lineTo(lx, ly + 22f * u - b)
                        lineTo(lx, ly + b)
                        close()
                    }
                    drawPath(lidPath, CvObsidian)
                    drawPath(lidPath, CvCrimson, style = Stroke(width = 2.2f * u))

                    // Dark cavity mouth when open
                    if (lidLift > 2f * u) {
                        val openH = lidLift.coerceAtMost(16f * u)
                        drawRect(
                            color = CvObsidian,
                            topLeft = Offset(chx - bw / 2f + 2f * u, chestY - openH),
                            size = Size(bw - 4f * u, openH + 3f * u),
                        )
                    }

                    // 3 x importance red diamonds erupting from chest along parabolic arcs
                    if (ms >= 500f) {
                        for (i in 0 until minOf(gemCount, CHEST_GEM_SPECS.size)) {
                            val spec = CHEST_GEM_SPECS[i]
                            val dtSec = (ms - 500f - spec.delayMs) / 1000f
                            if (dtSec < 0f) continue
                            val gx = cx + spec.vx * dtSec * u
                            val gy = (chestY - 12f * u) - (spec.vy * dtSec - 135f * dtSec * dtSec) * u
                            if (gx < 10f * u || gx > size.width - 10f * u || gy < 8f * u || gy > size.height - 6f * u) continue
                            val rx = spec.rxDp * u
                            val ry = spec.ryDp * u
                            val dPath = Path().apply {
                                moveTo(gx, gy - ry)
                                lineTo(gx + rx, gy)
                                lineTo(gx, gy + ry)
                                lineTo(gx - rx, gy)
                                close()
                            }
                            drawPath(dPath, CvCrimson)
                            drawPath(dPath, Color(0xFF550000), style = Stroke(width = 1.6f * u, join = StrokeJoin.Miter))
                            drawCircle(Color.White, radius = (rx * 0.24f).coerceAtLeast(1.2f * u), center = Offset(gx - rx * 0.22f, gy - ry * 0.22f))
                        }
                    }

                    // Chest front body with brass vertical straps & lock clasp
                    val bodyTop = chestY
                    val bodyLeft = chx - bw / 2f
                    drawRoundRect(
                        color = CvCrimson,
                        topLeft = Offset(bodyLeft, bodyTop),
                        size = Size(bw, bh),
                        cornerRadius = CornerRadius(4f * u, 4f * u),
                    )
                    drawRoundRect(
                        color = CvObsidian,
                        topLeft = Offset(bodyLeft, bodyTop),
                        size = Size(bw, bh),
                        cornerRadius = CornerRadius(4f * u, 4f * u),
                        style = Stroke(width = 2.4f * u),
                    )
                    drawRect(CvBrassDark, topLeft = Offset(chx - bw * 0.30f, bodyTop + 1.5f * u), size = Size(6f * u, bh - 3f * u))
                    drawRect(CvBrassDark, topLeft = Offset(chx + bw * 0.30f - 6f * u, bodyTop + 1.5f * u), size = Size(6f * u, bh - 3f * u))
                    drawRoundRect(
                        color = CvBrass,
                        topLeft = Offset(chx - 9f * u, bodyTop - 4f * u),
                        size = Size(18f * u, 16f * u),
                        cornerRadius = CornerRadius(2.5f * u, 2.5f * u),
                    )
                    drawRoundRect(
                        color = CvObsidian,
                        topLeft = Offset(chx - 9f * u, bodyTop - 4f * u),
                        size = Size(18f * u, 16f * u),
                        cornerRadius = CornerRadius(2.5f * u, 2.5f * u),
                        style = Stroke(width = 1.8f * u),
                    )
                }

                Spacer(Modifier.height(4.dp))
                Text(
                    text = "QUEST COMPLETED",
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    letterSpacing = 1.6.sp,
                    color = CvBrassDark,
                )
                Text(
                    text = event.questTitle,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    color = CvObsidian,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                val xpScale = if (ms < 620f) 0f else if (ms < 760f) {
                    val p = (ms - 620f) / 140f
                    0.4f + 0.72f * easeOutCubic(p)
                } else if (ms < 860f) {
                    1.12f - 0.12f * ((ms - 760f) / 100f)
                } else 1f
                Text(
                    text = "+${event.xpGain} XP",
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    fontSize = 28.sp,
                    color = CvCrimson,
                    modifier = Modifier.graphicsLayer {
                        scaleX = xpScale
                        scaleY = xpScale
                    },
                )
                event.leveledUpTo?.let { newLvl ->
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        shape = OblivionShape(6f),
                        color = CvCrimson,
                        border = BorderStroke(1.5.dp, CvBrass),
                    ) {
                        Text(
                            text = "LEVEL UP! LEVEL $newLvl",
                            fontFamily = FontFamily.Serif,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            letterSpacing = 1.2.sp,
                            color = CvParchmentLight,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 5.dp),
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Tap to dismiss",
                    style = MaterialTheme.typography.labelSmall,
                    color = CvMutedInk,
                )
            }
        }
    }
}
