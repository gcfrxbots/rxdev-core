package com.keepebble.companion.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.BitmapFactory
import android.location.LocationManager
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.keepebble.companion.core.PebbleModuleSummary
import com.keepebble.companion.core.PendingLocationPrompt
import com.keepebble.companion.core.QuestLogModule
import com.keepebble.companion.core.QuestLogUiState
import com.keepebble.companion.core.RecommendedQuestItem
import com.keepebble.core.clairvoyance.ClairvoyanceProtocol
import com.keepebble.core.clairvoyance.OsmPlacesClient
import com.keepebble.core.questlog.QuestLocationMatcher
import com.keepebble.core.questlog.QuestLogProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.tan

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
    onAutoResolveLocations: () -> Unit = {},
    onFindLocationWithAi: (QuestLogProtocol.QuestItem) -> Unit = {},
    onToggleSmsContext: (Boolean) -> Unit = {},
    onToggleContactsContext: (Boolean) -> Unit = {},
    onSuggestQuests: () -> Unit = {},
    onAcceptRecommendation: (RecommendedQuestItem) -> Unit = {},
    onDismissRecommendation: (RecommendedQuestItem) -> Unit = {},
    onClearAllQuests: () -> Unit = {},
    onDeleteQuest: (QuestLogProtocol.QuestItem) -> Unit = {},
    onSubmitLocationPrompt: (PendingLocationPrompt, String) -> Unit = { _, _ -> },
    onDismissLocationPrompt: (Boolean) -> Unit = {},
    onRemovePreferredPlace: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val settings = state.settings
    var showHomeMapPicker by remember { mutableStateOf(false) }
    var showNewQuestsDialog by remember { mutableStateOf(false) }
    var showClearConfirmDialog by remember { mutableStateOf(false) }
    var setupExpanded by remember { mutableStateOf(false) }
    var moreTodoAppsExpanded by remember { mutableStateOf(false) }
    var promptAnswerInput by remember { mutableStateOf("") }
    var newQuestTitle by remember { mutableStateOf("") }
    var todoistTokenInput by remember { mutableStateOf("") }
    var ticktickTokenInput by remember { mutableStateOf("") }
    var gtasksTokenInput by remember { mutableStateOf("") }
    var geminiKeyInput by remember { mutableStateOf("") }
    var gmailTokenInput by remember { mutableStateOf("") }
    var tokenHelpTopic by remember { mutableStateOf<Triple<String, String, String?>?>(null) }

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

            // "New Quests" AI Recommendations Pop-up Banner at the top
            if (state.recommendedQuests.isNotEmpty()) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = RxRedContainer),
                        border = BorderStroke(1.dp, RxRedBright),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showNewQuestsDialog = true },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Default.AutoAwesome,
                                contentDescription = null,
                                tint = RxAmber,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "New Quests (${state.recommendedQuests.size})",
                                    fontWeight = FontWeight.Bold,
                                    color = RxTextPrimary,
                                )
                                Text(
                                    text = "Tap to review Gemini suggestions from your messages & calendar",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = RxTextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            TextButton(onClick = { showNewQuestsDialog = true }) {
                                Text("View", color = RxAmber, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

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
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Button(
                                onClick = onLaunchWatch,
                                enabled = settings.enabled,
                                colors = ButtonDefaults.buttonColors(containerColor = RxRed, contentColor = Color.White),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Watch", maxLines = 1)
                            }
                            OutlinedButton(
                                onClick = onSyncNow,
                                enabled = !state.syncing,
                                border = BorderStroke(1.dp, RxBorder),
                            ) {
                                Text("Sync", maxLines = 1)
                            }
                            OutlinedButton(
                                onClick = { showClearConfirmDialog = true },
                                enabled = state.quests.isNotEmpty() || state.recommendedQuests.isNotEmpty(),
                                border = BorderStroke(1.dp, RxErrorRed.copy(alpha = 0.6f)),
                            ) {
                                Icon(Icons.Default.Delete, contentDescription = "Clear All", tint = RxErrorRed, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Clear", color = RxErrorRed, maxLines = 1)
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = {
                                onSuggestQuests()
                                showNewQuestsDialog = true
                            },
                            enabled = state.hasGeminiKey && !state.aiRecommending,
                            border = BorderStroke(1.dp, RxAmber.copy(alpha = 0.8f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (state.aiRecommending) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = RxAmber)
                                Spacer(Modifier.width(8.dp))
                                Text("Scanning Texts & Emails...", color = RxAmber)
                            } else {
                                Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = RxAmber, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Find New Quests (Gemini)", color = RxAmber, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }

            // Collapsible Sources, Home & AI Setup Card (keeps main Quest Log clean & focused)
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = RxCharcoal),
                    border = BorderStroke(1.dp, RxBorder),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { setupExpanded = !setupExpanded },
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Sources, Home & Gemini Setup", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                                val summaryParts = buildList {
                                    if (settings.homeLocation != null) add("Home")
                                    if (state.hasCalendarPermission && settings.calendarEnabled) add("Calendar")
                                    if (state.hasGeminiKey) add("Gemini")
                                    if (state.hasTodoistToken) add("Todoist")
                                    if (state.hasTickTickToken) add("TickTick")
                                    if (state.hasGoogleTasksToken) add("Tasks")
                                }
                                Text(
                                    text = if (summaryParts.isEmpty()) "Tap to connect Calendar, Gemini & Home" else "Ready: ${summaryParts.joinToString(" · ")}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (summaryParts.isEmpty()) RxAmber else RxTextSecondary,
                                )
                            }
                            Text(
                                text = if (setupExpanded) "Hide" else "Edit",
                                color = RxRedBright,
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                        if (setupExpanded) {
                            Spacer(Modifier.height(12.dp))
                            HorizontalDivider(color = RxBorder)
                            Spacer(Modifier.height(12.dp))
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
                            Spacer(Modifier.height(8.dp))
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
                            Spacer(Modifier.height(12.dp))
                            HorizontalDivider(color = RxBorder)
                            Spacer(Modifier.height(12.dp))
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

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { moreTodoAppsExpanded = !moreTodoAppsExpanded }
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Todoist / TickTick / Google Tasks",
                                fontWeight = FontWeight.SemiBold,
                                color = RxTextPrimary,
                            )
                            Text(
                                text = if (moreTodoAppsExpanded) "Hide" else "Connect",
                                color = RxRedBright,
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }

                        if (moreTodoAppsExpanded) {
                        Spacer(Modifier.height(8.dp))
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
                            onHelpClick = {
                                tokenHelpTopic = Triple(
                                    "How to Get a Todoist Token",
                                    "1. Open Todoist Settings -> Integrations -> Developer.\n" +
                                        "2. Copy your API token and paste it here.",
                                    "https://app.todoist.com/app/settings/integrations/developer",
                                )
                            },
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
                            onHelpClick = {
                                tokenHelpTopic = Triple(
                                    "How to Get a TickTick OAuth Token",
                                    "1. Sign in at developer.ticktick.com -> Manage Apps.\n" +
                                        "2. Create a personal app (redirect URL: https://localhost).\n" +
                                        "3. Authorize your account to obtain an OAuth access token and paste it here.",
                                    "https://developer.ticktick.com/manage",
                                )
                            },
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
                            onHelpClick = {
                                tokenHelpTopic = Triple(
                                    "How to Get a Google Tasks (+ Gmail) Token",
                                    "1. Tap 'Open Link' below for OAuth Playground.\n" +
                                        "2. Check Google Tasks API v1 (tasks) AND optionally Gmail API v1 (gmail.readonly) in one shot.\n" +
                                        "3. Click Authorize APIs -> Exchange for tokens -> Copy Access token.\n\n" +
                                        "1 token powers both Google Tasks and Gmail!",
                                    "https://developers.google.com/oauthplayground",
                                )
                            },
                        )
                        }

                        HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp), color = RxBorder)

                        // Gemini AI + Optional Gmail Location Finder
                        Text(
                            "Gemini AI Location Finder",
                            fontWeight = FontWeight.Bold,
                            color = RxTextPrimary,
                        )
                        Text(
                            "Automatically figures out real-world addresses for tasks & errands (using your Home, GPS, Calendar, and optional Gmail emails).",
                            style = MaterialTheme.typography.bodySmall,
                            color = RxTextSecondary,
                        )
                        Spacer(Modifier.height(6.dp))

                        TokenSourceRow(
                            title = "Gemini API Key",
                            connected = state.hasGeminiKey,
                            enabled = state.hasGeminiKey,
                            tokenInput = geminiKeyInput,
                            onTokenChange = { geminiKeyInput = it },
                            onToggleEnabled = { },
                            onSaveToken = {
                                onSaveSourceToken(QuestLogModule.TOKEN_GEMINI, geminiKeyInput.trim())
                                geminiKeyInput = ""
                            },
                            onClearToken = { onSaveSourceToken(QuestLogModule.TOKEN_GEMINI, null) },
                            onHelpClick = {
                                tokenHelpTopic = Triple(
                                    "How to Get a Free Gemini API Key",
                                    "1. Tap 'Open Link' below for Google AI Studio.\n" +
                                        "2. Sign in with Google and tap 'Create API key'.\n" +
                                        "3. Copy the key (starts with AIza...) and paste it here.",
                                    "https://aistudio.google.com/apikey",
                                )
                            },
                        )

                        Spacer(Modifier.height(8.dp))

                        TokenSourceRow(
                            title = "Gmail Read-Only (Optional)",
                            connected = state.hasGmailToken,
                            enabled = state.hasGmailToken,
                            tokenInput = gmailTokenInput,
                            onTokenChange = { gmailTokenInput = it },
                            onToggleEnabled = { },
                            onSaveToken = {
                                onSaveSourceToken(QuestLogModule.TOKEN_GMAIL, gmailTokenInput.trim())
                                gmailTokenInput = ""
                            },
                            onClearToken = { onSaveSourceToken(QuestLogModule.TOKEN_GMAIL, null) },
                            onHelpClick = {
                                tokenHelpTopic = Triple(
                                    "How to Connect Gmail (Optional)",
                                    "Tip: If you already included gmail.readonly in your Google Tasks token, you don't need a separate token here!\n\n" +
                                        "Otherwise, tap 'Open Link' -> select Gmail API v1 (gmail.readonly) -> Authorize & copy the Access token.",
                                    "https://developers.google.com/oauthplayground",
                                )
                            },
                        )

                        Spacer(Modifier.height(8.dp))

                        // AI Context Sources (Opt-in toggles for SMS & Contacts)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("SMS Text Messages", fontWeight = FontWeight.SemiBold, color = RxTextPrimary)
                                Text(
                                    text = if (state.hasSmsPermission && settings.smsContextEnabled) {
                                        "Enabled (reads recent texts for plans & errands)"
                                    } else {
                                        "Off · Tap to grant SMS access for AI context"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = RxTextSecondary,
                                )
                            }
                            Switch(
                                checked = state.hasSmsPermission && settings.smsContextEnabled,
                                onCheckedChange = onToggleSmsContext,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = RxRed,
                                ),
                            )
                        }

                        Spacer(Modifier.height(6.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Contact Addresses", fontWeight = FontWeight.SemiBold, color = RxTextPrimary)
                                Text(
                                    text = if (state.hasContactsPermission && settings.contactsContextEnabled) {
                                        "Enabled (resolves 'Dad's house', etc.)"
                                    } else {
                                        "Off · Tap to grant Contacts access for addresses"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = RxTextSecondary,
                                )
                            }
                            Switch(
                                checked = state.hasContactsPermission && settings.contactsContextEnabled,
                                onCheckedChange = onToggleContactsContext,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = RxRed,
                                ),
                            )
                        }

                        Spacer(Modifier.height(8.dp))
                        Button(
                            onClick = onAutoResolveLocations,
                            enabled = state.hasGeminiKey && !state.aiResolving && !state.syncing,
                            colors = ButtonDefaults.buttonColors(containerColor = RxRed, contentColor = Color.White),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (state.aiResolving) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = Color.White,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("Finding Locations with Gemini...")
                            } else {
                                Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Auto-Find Missing Locations (Gemini)")
                            }
                        }

                        Spacer(Modifier.height(6.dp))
                        OutlinedButton(
                            onClick = {
                                onSuggestQuests()
                                showNewQuestsDialog = true
                            },
                            enabled = state.hasGeminiKey && !state.aiRecommending,
                            border = BorderStroke(1.dp, RxRedBright),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (state.aiRecommending) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = RxRedBright,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("Scanning Texts & Emails...")
                            } else {
                                Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = RxRedBright, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Suggest New Quests (Gemini)")
                            }
                        }
                        }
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
                            label = { Text("Add quick quest...") },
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
                            @OptIn(ExperimentalLayoutApi::class)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Button(
                                    onClick = { onActivateQuest(quest) },
                                    colors = ButtonDefaults.buttonColors(containerColor = RxRed, contentColor = Color.White),
                                ) {
                                    Icon(Icons.Default.Explore, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(if (quest.isActive) "Guide Again" else "Set Active")
                                }
                                OutlinedButton(
                                    onClick = { onFindLocationWithAi(quest) },
                                    enabled = state.resolvingQuestId != quest.id && !state.aiResolving,
                                    border = BorderStroke(1.dp, RxRedBright.copy(alpha = 0.7f)),
                                ) {
                                    if (state.resolvingQuestId == quest.id) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(14.dp),
                                            strokeWidth = 2.dp,
                                            color = RxRedBright,
                                        )
                                    } else {
                                        Icon(
                                            Icons.Default.AutoAwesome,
                                            contentDescription = "Gemini",
                                            tint = RxRedBright,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                    Spacer(Modifier.width(4.dp))
                                    Text("Find Location")
                                }
                                OutlinedButton(
                                    onClick = { onOpenAssignLocation(quest) },
                                    border = BorderStroke(1.dp, RxBorder),
                                ) {
                                    Icon(Icons.Default.LocationOn, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Pick on Map")
                                }
                                IconButton(onClick = { onDeleteQuest(quest) }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete Quest", tint = RxTextSecondary)
                                }
                            }
                        }
                    }
                }
            }

            // Preferred Places (Saved answers like "grocery store -> Food Lion")
            if (settings.preferredCategoryPlaces.isNotEmpty()) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = RxCharcoal),
                        border = BorderStroke(1.dp, RxBorder),
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text("Preferred Places", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                            Text(
                                "Saved from your answers — reused automatically for future errands",
                                style = MaterialTheme.typography.bodySmall,
                                color = RxTextSecondary,
                            )
                            Spacer(Modifier.height(8.dp))
                            settings.preferredCategoryPlaces.forEach { (cat, loc) ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "${cat.replaceFirstChar { it.uppercase() }} → ${loc.label}",
                                            color = RxTextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    IconButton(onClick = { onRemovePreferredPlace(cat) }) {
                                        Icon(Icons.Default.Delete, contentDescription = "Remove preferred place", tint = RxTextSecondary)
                                    }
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

    if (showClearConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showClearConfirmDialog = false },
            containerColor = RxCharcoal,
            titleContentColor = RxTextPrimary,
            textContentColor = RxTextSecondary,
            title = { Text("Start From Scratch?", fontWeight = FontWeight.Bold) },
            text = {
                Text("This will remove all current quests and clear the active quest on your watch. Your Home address and Preferred Places will be kept.")
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirmDialog = false }) {
                    Text("Cancel", color = RxTextSecondary)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showClearConfirmDialog = false
                        onClearAllQuests()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RxErrorRed, contentColor = Color.White),
                ) {
                    Text("Clear All Quests")
                }
            },
        )
    }

    state.pendingLocationPrompt?.let { prompt ->
        AlertDialog(
            onDismissRequest = { onDismissLocationPrompt(false) },
            containerColor = RxCharcoal,
            titleContentColor = RxTextPrimary,
            textContentColor = RxTextSecondary,
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.LocationOn, contentDescription = null, tint = RxAmber, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Set Preferred Place", fontWeight = FontWeight.Bold)
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Quest: ${prompt.questTitle}",
                        style = MaterialTheme.typography.labelMedium,
                        color = RxAmber,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(prompt.question, color = RxTextPrimary)
                    OutlinedTextField(
                        value = promptAnswerInput,
                        onValueChange = { promptAnswerInput = it },
                        label = { Text("e.g. Food Lion or 123 Main St") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = "Gemini will find the nearest match to your Home and remember it for all future ${prompt.category} quests.",
                        style = MaterialTheme.typography.bodySmall,
                        color = RxTextSecondary,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        promptAnswerInput = ""
                        onDismissLocationPrompt(true)
                    },
                    enabled = !state.resolvingPromptAnswer,
                ) {
                    Text("Use Home", color = RxTextSecondary)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val ans = promptAnswerInput.trim()
                        if (ans.isNotEmpty()) {
                            onSubmitLocationPrompt(prompt, ans)
                            promptAnswerInput = ""
                        }
                    },
                    enabled = promptAnswerInput.isNotBlank() && !state.resolvingPromptAnswer,
                    colors = ButtonDefaults.buttonColors(containerColor = RxRed, contentColor = Color.White),
                ) {
                    if (state.resolvingPromptAnswer) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                        Spacer(Modifier.width(6.dp))
                        Text("Finding...")
                    } else {
                        Text("Save & Route")
                    }
                }
            },
        )
    }

    if (showNewQuestsDialog) {
        AlertDialog(
            onDismissRequest = { showNewQuestsDialog = false },
            containerColor = RxCharcoal,
            titleContentColor = RxTextPrimary,
            textContentColor = RxTextSecondary,
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = RxAmber, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("New Quests", fontWeight = FontWeight.Bold)
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (state.aiRecommending) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = RxRedBright)
                            Spacer(Modifier.width(10.dp))
                            Text("Scanning your texts, emails & calendar...", style = MaterialTheme.typography.bodySmall)
                        }
                    } else if (state.recommendedQuests.isEmpty()) {
                        Text(
                            "No new quest suggestions right now. Enable SMS/Gmail/Calendar above and tap Suggest New Quests.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    } else {
                        state.recommendedQuests.forEach { rec ->
                            Card(
                                colors = CardDefaults.cardColors(containerColor = RxCharcoalElevated),
                                border = BorderStroke(1.dp, RxBorder),
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text(rec.title, fontWeight = FontWeight.Bold, color = RxTextPrimary)
                                    if (rec.reason.isNotBlank()) {
                                        Text(rec.reason, style = MaterialTheme.typography.bodySmall, color = RxTextSecondary)
                                    }
                                    Text(
                                        text = rec.location?.let { "Location: ${it.label}" } ?: "No location inferred",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (rec.location != null) RxActiveGreen else RxTextSecondary,
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(
                                            onClick = { onAcceptRecommendation(rec) },
                                            colors = ButtonDefaults.buttonColors(containerColor = RxRed, contentColor = Color.White),
                                        ) {
                                            Text("Add Quest")
                                        }
                                        TextButton(onClick = { onDismissRecommendation(rec) }) {
                                            Text("Dismiss", color = RxTextSecondary)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showNewQuestsDialog = false }) {
                    Text("Close", color = RxRedBright, fontWeight = FontWeight.Bold)
                }
            },
        )
    }

    tokenHelpTopic?.let { (helpTitle, helpBody, helpUrl) ->
        AlertDialog(
            onDismissRequest = { tokenHelpTopic = null },
            containerColor = RxCharcoal,
            titleContentColor = RxTextPrimary,
            textContentColor = RxTextSecondary,
            title = { Text(helpTitle, fontWeight = FontWeight.Bold) },
            text = { Text(helpBody, style = MaterialTheme.typography.bodyMedium) },
            dismissButton = if (helpUrl != null) {
                {
                    TextButton(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(helpUrl)))
                            }
                        },
                    ) {
                        Text("Open Link", color = RxTextPrimary)
                    }
                }
            } else {
                null
            },
            confirmButton = {
                TextButton(onClick = { tokenHelpTopic = null }) {
                    Text("Got it", color = RxRedBright, fontWeight = FontWeight.Bold)
                }
            },
        )
    }

    if (showHomeMapPicker) {
        val homeInit = settings.homeLocation
        OsmLocationPickerDialog(
            title = "Set Home Address",
            subtitle = "Tap or drag on the map, or search to set your Home location",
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
    onHelpClick: () -> Unit,
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(title, color = RxTextPrimary, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.width(4.dp))
                        IconButton(
                            onClick = onHelpClick,
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.HelpOutline,
                                contentDescription = "How to get $title token",
                                tint = RxAmber,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    Text(
                        if (connected) "Token saved (encrypted)" else "Tap ? for how to get OAuth / API key",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (connected) RxActiveGreen else RxTextSecondary,
                    )
                }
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
    val scrollState = rememberScrollState()

    var label by remember { mutableStateOf(initialLabel) }
    var pickedLat by remember { mutableDoubleStateOf(initialLat) }
    var pickedLon by remember { mutableDoubleStateOf(initialLon) }
    var centerLat by remember { mutableDoubleStateOf(initialLat) }
    var centerLon by remember { mutableDoubleStateOf(initialLon) }
    var zoom by remember { mutableIntStateOf(15) }
    var learnSimilar by remember { mutableStateOf(true) }
    var searchQuery by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var searchResults by remember { mutableStateOf<List<ClairvoyanceProtocol.NearbyPoi>>(emptyList()) }

    fun moveMapPin(lat: Double, lon: Double, newLabel: String? = null) {
        pickedLat = lat
        pickedLon = lon
        centerLat = lat
        centerLon = lon
        if (!newLabel.isNullOrBlank()) label = newLabel
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.90f)
                .padding(horizontal = 12.dp, vertical = 16.dp)
                .imePadding()
                .navigationBarsPadding(),
            shape = RoundedCornerShape(16.dp),
            color = RxCharcoal,
            border = BorderStroke(1.dp, RxBorder),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Scrollable content area so nothing ever gets cut off on any screen size
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(scrollState)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    Text(title, fontWeight = FontWeight.Bold, color = RxTextPrimary, style = MaterialTheme.typography.titleMedium)
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = RxTextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(8.dp))

                    // Search OpenStreetMap Photon
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            label = { Text("Search place or address") },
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

                    // Native Compose Slippy Tile Map (zero WebView quirks, reliable OkHttp tile loading)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF252525)),
                    ) {
                        NativeOsmTileMap(
                            centerLat = centerLat,
                            centerLon = centerLon,
                            pinLat = pickedLat,
                            pinLon = pickedLon,
                            zoom = zoom,
                            onPanCenter = { newLat, newLon ->
                                centerLat = newLat
                                centerLon = newLon
                            },
                            onTapPin = { lat, lon ->
                                pickedLat = lat
                                pickedLon = lon
                            },
                            modifier = Modifier.fillMaxSize(),
                        )

                        // Map Zoom Controls overlay
                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(8.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(RxCharcoal.copy(alpha = 0.88f)),
                        ) {
                            IconButton(
                                onClick = { zoom = (zoom + 1).coerceIn(3, 18) },
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(Icons.Default.Add, contentDescription = "Zoom in", tint = RxTextPrimary, modifier = Modifier.size(18.dp))
                            }
                            HorizontalDivider(color = RxBorder, modifier = Modifier.width(34.dp))
                            IconButton(
                                onClick = { zoom = (zoom - 1).coerceIn(3, 18) },
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(Icons.Default.Remove, contentDescription = "Zoom out", tint = RxTextPrimary, modifier = Modifier.size(18.dp))
                            }
                        }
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
                }

                // Fixed bottom action bar — always visible & tappable on every screen
                HorizontalDivider(color = RxBorder)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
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


private val mapTileClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()
}

private fun lonToTileX(lon: Double, zoom: Int): Double =
    (lon + 180.0) / 360.0 * 2.0.pow(zoom)

private fun latToTileY(lat: Double, zoom: Int): Double {
    val rad = Math.toRadians(lat.coerceIn(-85.0511, 85.0511))
    return (1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) / 2.0 * 2.0.pow(zoom)
}

private fun tileXToLon(x: Double, zoom: Int): Double =
    x / 2.0.pow(zoom) * 360.0 - 180.0

private fun tileYToLat(y: Double, zoom: Int): Double {
    val n = PI - 2.0 * PI * y / 2.0.pow(zoom)
    return Math.toDegrees(atan(0.5 * (exp(n) - exp(-n))))
}

private suspend fun fetchOsmTileBitmap(z: Int, x: Int, y: Int): ImageBitmap? = withContext(Dispatchers.IO) {
    val urls = listOf(
        "https://tile.openstreetmap.org/$z/$x/$y.png",
        "https://a.tile.openstreetmap.fr/hot/$z/$x/$y.png",
    )
    for (url in urls) {
        try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "RxDevPebbleCore/1.14 (https://github.com/gcfrxbots/rxdev-pebble-core)")
                .build()
            mapTileClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val bytes = resp.body?.bytes()
                    if (bytes != null && bytes.isNotEmpty()) {
                        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        if (bmp != null) return@withContext bmp.asImageBitmap()
                    }
                }
            }
        } catch (_: Throwable) {
        }
    }
    null
}

@Composable
private fun NativeOsmTileMap(
    centerLat: Double,
    centerLon: Double,
    pinLat: Double,
    pinLon: Double,
    zoom: Int,
    onPanCenter: (Double, Double) -> Unit,
    onTapPin: (Double, Double) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val tilePx = with(density) { 256.dp.toPx() }
    val tiles = remember { mutableStateMapOf<String, ImageBitmap>() }
    val inFlight = remember { mutableStateOf(emptySet<String>()) }
    var failedTiles by remember { mutableIntStateOf(0) }
    var boxW by remember { mutableIntStateOf(0) }
    var boxH by remember { mutableIntStateOf(0) }
    val latestCenterLat by rememberUpdatedState(centerLat)
    val latestCenterLon by rememberUpdatedState(centerLon)
    val scope = rememberCoroutineScope()

    val cx = lonToTileX(centerLon, zoom)
    val cy = latToTileY(centerLat, zoom)
    val halfW = boxW / 2f
    val halfH = boxH / 2f
    val minTx = floor(cx - halfW / tilePx).toInt() - 1
    val maxTx = floor(cx + halfW / tilePx).toInt() + 1
    val minTy = floor(cy - halfH / tilePx).toInt() - 1
    val maxTy = floor(cy + halfH / tilePx).toInt() + 1
    val n = 1 shl zoom

    LaunchedEffect(zoom, minTx, maxTx, minTy, maxTy, boxW, boxH) {
        if (boxW <= 0 || boxH <= 0) return@LaunchedEffect
        for (tx in minTx..maxTx) {
            for (ty in minTy..maxTy) {
                if (ty < 0 || ty >= n) continue
                val wrapTx = ((tx % n) + n) % n
                val key = "$zoom/$wrapTx/$ty"
                if (tiles.containsKey(key) || inFlight.value.contains(key)) continue
                inFlight.value = inFlight.value + key
                scope.launch {
                    val bmp = fetchOsmTileBitmap(zoom, wrapTx, ty)
                    if (bmp != null) {
                        if (tiles.size > 96) {
                            tiles.keys.firstOrNull()?.let { tiles.remove(it) }
                        }
                        tiles[key] = bmp
                    } else {
                        failedTiles++
                    }
                    inFlight.value = inFlight.value - key
                }
            }
        }
    }

    Box(modifier = modifier.clipToBounds()) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(zoom, centerLat, centerLon, tilePx) {
                    detectTapGestures { offset ->
                        val dx = (offset.x - size.width / 2f) / tilePx
                        val dy = (offset.y - size.height / 2f) / tilePx
                        val tapLon = tileXToLon(lonToTileX(centerLon, zoom) + dx, zoom)
                        val tapLat = tileYToLat(latToTileY(centerLat, zoom) + dy, zoom).coerceIn(-85.0, 85.0)
                        onTapPin(tapLat, tapLon)
                    }
                }
                .pointerInput(zoom, tilePx) {
                    var curLat = latestCenterLat
                    var curLon = latestCenterLon
                    detectDragGestures(
                        onDragStart = {
                            curLat = latestCenterLat
                            curLon = latestCenterLon
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            val nextLon = tileXToLon(lonToTileX(curLon, zoom) - dragAmount.x / tilePx, zoom)
                            val nextLat = tileYToLat(latToTileY(curLat, zoom) - dragAmount.y / tilePx, zoom).coerceIn(-85.0, 85.0)
                            curLat = nextLat
                            curLon = nextLon
                            onPanCenter(nextLat, nextLon)
                        },
                    )
                },
        ) {
            boxW = size.width.roundToInt()
            boxH = size.height.roundToInt()
            val cX = lonToTileX(centerLon, zoom)
            val cY = latToTileY(centerLat, zoom)
            val hW = size.width / 2f
            val hH = size.height / 2f
            val tSize = tilePx.roundToInt() + 1

            drawRect(color = Color(0xFF2B2B2B))

            for (tx in minTx..maxTx) {
                for (ty in minTy..maxTy) {
                    if (ty < 0 || ty >= n) continue
                    val wrapTx = ((tx % n) + n) % n
                    val dx = (hW + (tx - cX) * tilePx).roundToInt()
                    val dy = (hH + (ty - cY) * tilePx).roundToInt()
                    val bmp = tiles["$zoom/$wrapTx/$ty"]
                    if (bmp != null) {
                        drawImage(
                            image = bmp,
                            dstOffset = IntOffset(dx, dy),
                            dstSize = IntSize(tSize, tSize),
                        )
                    } else {
                        drawRect(
                            color = Color(0xFF3A3A3A),
                            topLeft = Offset(dx.toFloat(), dy.toFloat()),
                            size = Size(tilePx, tilePx),
                            style = Stroke(width = 1f),
                        )
                    }
                }
            }

            // Draw red map pin at (pinLat, pinLon)
            val px = (hW + (lonToTileX(pinLon, zoom) - cX) * tilePx).toFloat()
            val py = (hH + (latToTileY(pinLat, zoom) - cY) * tilePx).toFloat()
            val pinRadius = 9.dp.toPx()
            val pinLift = 14.dp.toPx()
            drawOval(
                color = Color.Black.copy(alpha = 0.35f),
                topLeft = Offset(px - 7.dp.toPx(), py - 1.dp.toPx()),
                size = Size(14.dp.toPx(), 6.dp.toPx()),
            )
            val tipPath = Path().apply {
                moveTo(px - 5.dp.toPx(), py - 9.dp.toPx())
                lineTo(px, py)
                lineTo(px + 5.dp.toPx(), py - 9.dp.toPx())
                close()
            }
            drawPath(path = tipPath, color = Color(0xFFC62828))
            drawCircle(
                color = Color(0xFFC62828),
                radius = pinRadius,
                center = Offset(px, py - pinLift),
            )
            drawCircle(
                color = Color.White,
                radius = pinRadius,
                center = Offset(px, py - pinLift),
                style = Stroke(width = 2.5.dp.toPx()),
            )
        }

        if (tiles.isEmpty() && inFlight.value.isNotEmpty()) {
            Text(
                text = "Loading map tiles...",
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.85f),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        } else if (tiles.isEmpty() && failedTiles > 0) {
            Text(
                text = "Map tiles unavailable (tap to pin)",
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFFFFB4AB),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.Black.copy(alpha = 0.65f))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
    }
}
