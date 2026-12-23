package com.rxdev.clairvoyance

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.keepebble.core.clairvoyance.ClairvoyanceProtocol
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

private data class PairedBtEntry(val name: String, val address: String)

@SuppressLint("MissingPermission")
@Composable
internal fun ClairvoyanceSettingsScreen(
    state: CvUiState,
    repo: ClairvoyanceRepository,
    onBack: () -> Unit,
    onRequestPermission: (String) -> Unit,
    onShowTokenGuide: (TokenGuide) -> Unit,
    onStartGoogleSignIn: (includeTasks: Boolean?, includeGmail: Boolean?) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selectedTab by remember { mutableIntStateOf(0) }
    var pebbleExpanded by remember { mutableStateOf(true) }
    var showGoogleSetupDialog by remember { mutableStateOf(false) }
    val appSha1 = remember { GoogleAuthManager.getAppSigningSha1(context) }
    val tabs = listOf("Watch", "Compass", "Parking", "Sources", "Keys")

    // Snappy local state for smooth toggles & sliders
    var backlightOn by remember { mutableStateOf(state.settings.keepBacklightOnWatch) }
    var headingMode by remember { mutableIntStateOf(state.settings.headingMode) }
    var rangeSlider by remember { mutableFloatStateOf(state.rangeMeters.toFloat().coerceIn(150f, 16094f)) }
    var maxPoisSlider by remember { mutableFloatStateOf(state.settings.maxPois.toFloat().coerceIn(8f, 64f)) }
    var arrivalOn by remember { mutableStateOf(state.settings.arrivalNotifyEnabled) }

    LaunchedEffect(state.rangeMeters) {
        rangeSlider = state.rangeMeters.toFloat().coerceIn(150f, 16094f)
    }

    var calOn by remember { mutableStateOf(state.settings.calendarEnabled) }
    var todoistOn by remember { mutableStateOf(state.settings.todoistEnabled) }
    var ticktickOn by remember { mutableStateOf(state.settings.ticktickEnabled) }
    var gtasksOn by remember { mutableStateOf(state.settings.googleTasksEnabled) }
    var keepOn by remember { mutableStateOf(state.settings.keepEnabled) }
    var keepListInput by remember { mutableStateOf(state.settings.keepGroceryListTitle) }
    var keepMinQty by remember { mutableIntStateOf(state.settings.keepMinItemsForQuest) }
    var gmailOn by remember { mutableStateOf(state.settings.gmailContextEnabled) }
    var smsOn by remember { mutableStateOf(state.settings.smsContextEnabled) }
    var contactsOn by remember { mutableStateOf(state.settings.contactsContextEnabled) }
    var autoObeliskOn by remember { mutableStateOf(state.settings.autoObeliskEnabled) }
    var autoObeliskHours by remember { mutableIntStateOf(state.settings.autoObeliskIntervalHours) }
    var importTasksOn by remember { mutableStateOf(state.settings.importTasksEnabled) }
    var importEventsOn by remember { mutableStateOf(state.settings.importEventsEnabled) }
    var importRemindersOn by remember { mutableStateOf(state.settings.importRemindersEnabled) }
    var importAllDayOn by remember { mutableStateOf(state.settings.importAllDayEnabled) }

    LaunchedEffect(state.settings.googleTasksEnabled, state.settings.gmailContextEnabled) {
        gtasksOn = state.settings.googleTasksEnabled
        gmailOn = state.settings.gmailContextEnabled
    }

    var geminiInput by remember { mutableStateOf(repo.store.getToken(ClairvoyanceStore.TOKEN_GEMINI).orEmpty()) }
    var todoistInput by remember { mutableStateOf(repo.store.getToken(ClairvoyanceStore.TOKEN_TODOIST).orEmpty()) }
    var ticktickInput by remember { mutableStateOf(repo.store.getToken(ClairvoyanceStore.TOKEN_TICKTICK).orEmpty()) }
    var keepEmailInput by remember { mutableStateOf(repo.store.getToken(ClairvoyanceStore.TOKEN_KEEP_EMAIL).orEmpty()) }
    var keepMasterInput by remember { mutableStateOf(repo.store.getToken(ClairvoyanceStore.TOKEN_KEEP_MASTER).orEmpty()) }
    var keysSavedNote by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(state.storedTokenKeys) {
        geminiInput = repo.store.getToken(ClairvoyanceStore.TOKEN_GEMINI).orEmpty()
        todoistInput = repo.store.getToken(ClairvoyanceStore.TOKEN_TODOIST).orEmpty()
        ticktickInput = repo.store.getToken(ClairvoyanceStore.TOKEN_TICKTICK).orEmpty()
        keepEmailInput = repo.store.getToken(ClairvoyanceStore.TOKEN_KEEP_EMAIL).orEmpty()
        keepMasterInput = repo.store.getToken(ClairvoyanceStore.TOKEN_KEEP_MASTER).orEmpty()
    }

    val geminiGuide = remember {
        TokenGuide(
            title = "Gemini API Key",
            steps = "1. Open Google AI Studio via the link below.\n2. Sign in with Google.\n3. Tap 'Create API key' and copy the key (starts with AQ. or AIza...).\n4. Paste it here and tap Save Keys. This key does not expire hourly.",
            url = "https://aistudio.google.com/apikey",
        )
    }
    val todoistGuide = remember {
        TokenGuide(
            title = "Todoist API Token",
            steps = "1. Open Todoist Settings → Integrations → Developer.\n2. Under 'API token', copy your personal token.\n3. Paste it here and tap Save Keys.",
            url = "https://app.todoist.com/app/settings/integrations/developer",
        )
    }
    val keepGuide = remember {
        TokenGuide(
            title = "Google Keep Credentials",
            steps = "If you already signed into Google Keep in RxDev Core, push settings from there. For standalone setup, enter your Google email and an Android OAuth master token (aas_et/...).",
            url = "https://github.com/simon-weber/gpsoauth",
        )
    }
    val ticktickGuide = remember {
        TokenGuide(
            title = "TickTick OAuth Token",
            steps = "1. Open the TickTick Developer Portal → Manage Apps.\n2. Create a personal app (redirect URL: https://localhost).\n3. Authorize your account to generate an OAuth access token.\n4. Paste it here and tap Save Keys.",
            url = "https://developer.ticktick.com/manage",
        )
    }

    BackHandler(onBack = onBack)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(CvParchment),
    ) {
        // Seamless obsidian header bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(CvObsidian)
                .statusBarsPadding()
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = CvParchment,
                )
            }
            Spacer(Modifier.width(4.dp))
            Text(
                text = "Settings",
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Bold,
                fontSize = 20.sp,
                color = CvParchment,
                letterSpacing = 0.6.sp,
            )
        }

        // Crisp RPG 5-tab bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(CvObsidian)
                .padding(horizontal = 6.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            tabs.forEachIndexed { idx, label ->
                val active = selectedTab == idx
                val shape = remember { OblivionShape(5f) }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .background(if (active) CvCrimson else Color(0xFF1F1A22), shape)
                        .border(
                            width = 1.dp,
                            color = if (active) CvBrass else CvBrassDark.copy(alpha = 0.45f),
                            shape = shape,
                        )
                        .clickable { selectedTab = idx }
                        .padding(horizontal = 2.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        fontFamily = FontFamily.Serif,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        fontSize = 11.sp,
                        color = if (active) CvParchmentLight else CvParchment.copy(alpha = 0.72f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        HorizontalDivider(color = CvBrassDark, thickness = 1.5.dp)

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(14.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (selectedTab) {
                // ── TAB 0: WATCH ────────────────────────────────────────────────
                0 -> {
                    val channel = state.settings.updateChannel
                    val isDev = channel == "dev"
                    val badgeShape = remember { OblivionShape(4f) }

                    OblivionCard(
                        containerColor = CvParchmentLight,
                        modifier = Modifier.fillMaxWidth(),
                        borderColor = if (state.watchActive) CvSage else CvBrassDark.copy(alpha = 0.7f),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            // Collapsible "Pebble" dropdown header
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { pebbleExpanded = !pebbleExpanded }
                                    .padding(horizontal = 12.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.Watch,
                                        contentDescription = null,
                                        tint = if (state.watchActive) CvSage else CvCrimson,
                                        modifier = Modifier.size(22.dp),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = "Pebble",
                                        fontFamily = FontFamily.Serif,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 16.sp,
                                        color = CvObsidian,
                                    )
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = if (state.watchActive) "Connected" else "Idle",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (state.watchActive) Color.White else CvMutedInk,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier
                                            .background(if (state.watchActive) CvSage else CvParchment, badgeShape)
                                            .border(0.8.dp, if (state.watchActive) CvSage else CvBrassDark.copy(alpha = 0.4f), badgeShape)
                                            .padding(horizontal = 8.dp, vertical = 2.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Icon(
                                        imageVector = if (pebbleExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                        contentDescription = if (pebbleExpanded) "Collapse Pebble settings" else "Expand Pebble settings",
                                        tint = CvObsidian,
                                        modifier = Modifier.size(22.dp),
                                    )
                                }
                            }

                            if (pebbleExpanded) {
                                HorizontalDivider(color = CvBrassDark.copy(alpha = 0.3f))
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Text(
                                        text = if (state.watchActive) {
                                            "Clairvoyance is active on your Pebble. Changes below sync directly to the watch."
                                        } else {
                                            "Open Clairvoyance on your Pebble to sync quests, compass data, and settings live."
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = CvMutedInk,
                                    )
                                    OblivionButton(
                                        onClick = { repo.syncWatchNow() },
                                        containerColor = CvCrimson,
                                        contentColor = CvParchmentLight,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Sync Watch Now", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                        }
                                    }
                                    state.watchSyncStatus?.let { syncMsg ->
                                        Text(
                                            text = syncMsg,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (syncMsg.startsWith("Synced")) CvSage else CvCrimson,
                                            fontWeight = FontWeight.Bold,
                                        )
                                    }

                                    HorizontalDivider(color = CvBrassDark.copy(alpha = 0.25f))
                                    Text("Display & Sensor", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = CvObsidian)
                                    ToggleRow("Keep Watch Backlight On", backlightOn) {
                                        backlightOn = it
                                        repo.updateSettings { s -> s.copy(keepBacklightOnWatch = it) }
                                        repo.pushWatchSettingsNow()
                                    }

                                    Text("Compass Sensor Source", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 13.sp, color = CvObsidian)
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        val watchSel = headingMode != 2
                                        OblivionButton(
                                            onClick = {
                                                headingMode = 0
                                                repo.setHeadingMode(0)
                                            },
                                            containerColor = if (watchSel) CvCrimson else CvParchment,
                                            contentColor = if (watchSel) CvParchmentLight else CvObsidian,
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Text("Watch Compass", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.padding(vertical = 8.dp))
                                        }
                                        OblivionButton(
                                            onClick = {
                                                headingMode = 2
                                                repo.setHeadingMode(2)
                                            },
                                            containerColor = if (!watchSel) CvCrimson else CvParchment,
                                            contentColor = if (!watchSel) CvParchmentLight else CvObsidian,
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Text("Phone Compass", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.padding(vertical = 8.dp))
                                        }
                                    }

                                    HorizontalDivider(color = CvBrassDark.copy(alpha = 0.25f))
                                    Text("Clairvoyance Watchapp", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = CvObsidian)
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        OblivionButton(
                                            onClick = { repo.setUpdateChannel("main") },
                                            containerColor = if (!isDev) CvCrimson else CvParchment,
                                            contentColor = if (!isDev) CvParchmentLight else CvObsidian,
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Text("Main (Stable)", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.padding(vertical = 7.dp))
                                        }
                                        OblivionButton(
                                            onClick = { repo.setUpdateChannel("dev") },
                                            containerColor = if (isDev) CvCrimson else CvParchment,
                                            contentColor = if (isDev) CvParchmentLight else CvObsidian,
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Text("Dev", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.padding(vertical = 7.dp))
                                        }
                                    }
                                    if (isDev) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(CvCrimson.copy(alpha = 0.12f), OblivionShape(5f))
                                                .border(1.dp, CvCrimson, OblivionShape(5f))
                                                .padding(horizontal = 10.dp, vertical = 7.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Icon(Icons.Default.Warning, contentDescription = null, tint = CvCrimson, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                text = "Only use this if you know what you're doing",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = CvCrimson,
                                                fontWeight = FontWeight.Bold,
                                            )
                                        }
                                    }
                                    val verLine = buildString {
                                        append("Installed: ")
                                        append(state.settings.installedWatchVersion.ifBlank { "Unknown" }.let { if (it.startsWith("v") || it == "Unknown") it else "v$it" })
                                        state.latestWatchVersion?.let { append(" · Latest ($channel): v$it") }
                                    }
                                    Text(verLine, style = MaterialTheme.typography.bodySmall, color = CvObsidian, fontWeight = FontWeight.SemiBold)
                                    state.latestWatchNotes?.takeIf { it.isNotBlank() }?.let { notes ->
                                        Text(notes, style = MaterialTheme.typography.bodySmall, color = CvMutedInk, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    }
                                    state.watchUpdateStatus?.let { status ->
                                        Text(status, style = MaterialTheme.typography.bodySmall, color = if (state.watchUpdateAvailable) CvCrimson else CvSage, fontWeight = FontWeight.Bold)
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        OblivionButton(
                                            onClick = { scope.launch { repo.checkForWatchappUpdate(silent = false) } },
                                            containerColor = CvParchment,
                                            contentColor = CvObsidian,
                                            enabled = !state.watchUpdateChecking && !state.watchUpdateInstalling,
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Text(if (state.watchUpdateChecking) "Checking..." else "Check Update", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.padding(vertical = 8.dp))
                                        }
                                        OblivionButton(
                                            onClick = { repo.installLatestWatchapp(context) },
                                            containerColor = CvCrimson,
                                            contentColor = CvParchmentLight,
                                            enabled = !state.watchUpdateInstalling,
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Row(modifier = Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(15.dp))
                                                Spacer(Modifier.width(5.dp))
                                                Text(if (state.watchUpdateInstalling) "Downloading..." else "Install on Pebble", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Text(
                        text = "Additional watch platforms can be added here later.",
                        style = MaterialTheme.typography.bodySmall,
                        color = CvMutedInk,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    )
                }

                // ── TAB 1: COMPASS (PHONE & WATCH) ──────────────────────────────
                1 -> {
                    OblivionCard(
                        containerColor = CvParchmentLight,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text("Shared Compass Settings", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = CvObsidian)
                            Text(
                                text = "Applies to both the phone and watch compasses. Home and Parked Car always stay visible regardless of range.",
                                style = MaterialTheme.typography.bodySmall,
                                color = CvMutedInk,
                            )

                            val activeRangeStr = ClairvoyanceProtocol.formatDistanceImperial(state.rangeMeters)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(CvParchment, OblivionShape(5f))
                                    .border(1.dp, CvBrassDark.copy(alpha = 0.45f), OblivionShape(5f))
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    text = "Active Range: $activeRangeStr · Auto-scales every 4s for 8–${maxPoisSlider.toInt()} POIs, max 10 mi",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = CvCrimson,
                                    fontWeight = FontWeight.Bold,
                                )
                            }

                            HorizontalDivider(color = CvBrassDark.copy(alpha = 0.25f))
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Max POIs (Phone & Watch)", style = MaterialTheme.typography.bodySmall, color = CvObsidian, fontWeight = FontWeight.Bold)
                                Text("${maxPoisSlider.toInt()}", style = MaterialTheme.typography.bodySmall, color = CvCrimson, fontWeight = FontWeight.Bold)
                            }
                            Slider(
                                value = maxPoisSlider,
                                onValueChange = { maxPoisSlider = it },
                                onValueChangeFinished = { repo.setMaxPois(maxPoisSlider.toInt()) },
                                valueRange = 8f..64f,
                                colors = SliderDefaults.colors(thumbColor = CvCrimson, activeTrackColor = CvCrimson),
                            )

                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Target Compass Range", style = MaterialTheme.typography.bodySmall, color = CvObsidian, fontWeight = FontWeight.Bold)
                                Text(ClairvoyanceProtocol.formatDistanceImperial(rangeSlider.toInt()), style = MaterialTheme.typography.bodySmall, color = CvCrimson, fontWeight = FontWeight.Bold)
                            }
                            Slider(
                                value = rangeSlider,
                                onValueChange = { rangeSlider = it },
                                onValueChangeFinished = { repo.adjustRange(rangeSlider.toInt()) },
                                valueRange = 150f..16094f,
                                colors = SliderDefaults.colors(thumbColor = CvCrimson, activeTrackColor = CvCrimson),
                            )

                            HorizontalDivider(color = CvBrassDark.copy(alpha = 0.25f))
                            ToggleRow("5-min Arrival Notification", arrivalOn) {
                                arrivalOn = it
                                repo.updateSettings { s -> s.copy(arrivalNotifyEnabled = it) }
                            }
                        }
                    }

                    // POI Priority Order card
                    val orderedCategories = remember(state.settings.poiPriorityOrder) {
                        val mapped = state.settings.poiPriorityOrder.mapNotNull { ClairvoyanceProtocol.PoiCategory.fromId(it) }.distinct()
                        val missing = ClairvoyanceProtocol.PoiCategory.DEFAULT_ORDER.filterNot { it in mapped }
                        mapped + missing
                    }
                    OblivionCard(
                        containerColor = CvParchmentLight,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("POI Priority Order", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = CvObsidian)
                            Text(
                                text = "Higher-priority categories appear farther away; lower-priority items only show closeby.",
                                style = MaterialTheme.typography.bodySmall,
                                color = CvMutedInk,
                            )
                            orderedCategories.forEachIndexed { idx, cat ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(CvParchment, OblivionShape(5f))
                                        .border(0.8.dp, CvBrassDark.copy(alpha = 0.35f), OblivionShape(5f))
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "${idx + 1}. ${cat.displayName}",
                                            fontFamily = FontFamily.Serif,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 13.sp,
                                            color = CvObsidian,
                                        )
                                        Text(
                                            text = cat.examples,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = CvMutedInk,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Row {
                                        IconButton(
                                            onClick = { repo.movePoiPriority(cat.id, -1) },
                                            enabled = idx > 0,
                                            modifier = Modifier.size(32.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.ArrowUpward,
                                                contentDescription = "Move up",
                                                tint = if (idx > 0) CvCrimson else CvMutedInk.copy(alpha = 0.35f),
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                        IconButton(
                                            onClick = { repo.movePoiPriority(cat.id, 1) },
                                            enabled = idx < orderedCategories.lastIndex,
                                            modifier = Modifier.size(32.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.ArrowDownward,
                                                contentDescription = "Move down",
                                                tint = if (idx < orderedCategories.lastIndex) CvCrimson else CvMutedInk.copy(alpha = 0.35f),
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // ── TAB 2: PARKING ──────────────────────────────────────────────
                2 -> {
                    val hasSaved = state.settings.hasSavedParking
                    val distText = remember(state.settings.savedParkingLat, state.settings.savedParkingLon, state.userLat, state.userLon) {
                        if (hasSaved && state.userLat != null && state.userLon != null) {
                            val m = ClairvoyanceProtocol.haversineMeters(
                                state.userLat,
                                state.userLon,
                                state.settings.savedParkingLat!!,
                                state.settings.savedParkingLon!!,
                            ).toInt()
                            ClairvoyanceProtocol.formatDistanceImperial(m) + " away"
                        } else null
                    }
                    val savedTimeText = remember(state.settings.savedParkingAtMs) {
                        if (state.settings.savedParkingAtMs > 0L) {
                            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                                .format(Date(state.settings.savedParkingAtMs))
                        } else null
                    }

                    OblivionCard(
                        containerColor = CvParchmentLight,
                        modifier = Modifier.fillMaxWidth(),
                        borderColor = if (hasSaved) CvCrimson else CvBrassDark.copy(alpha = 0.55f),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.DirectionsCar,
                                    contentDescription = null,
                                    tint = if (hasSaved) CvCrimson else CvMutedInk,
                                    modifier = Modifier.size(22.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = if (hasSaved) "Parked Car Saved" else "No Parked Car Saved",
                                    fontFamily = FontFamily.Serif,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                    color = CvObsidian,
                                )
                            }
                            if (hasSaved) {
                                Text(
                                    text = listOfNotNull(distText, savedTimeText?.let { "Saved $it" }).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = CvCrimson,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            } else {
                                Text(
                                    text = "Save manually below, or pick your car's Bluetooth device to save automatically when you park.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = CvMutedInk,
                                )
                            }

                            OblivionButton(
                                onClick = { repo.saveParkingFromCurrentLocation() },
                                containerColor = CvCrimson,
                                contentColor = CvParchmentLight,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(modifier = Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.MyLocation, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Save Current Spot", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                }
                            }
                            if (hasSaved) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OblivionButton(
                                        onClick = { repo.navigateToSavedParking() },
                                        containerColor = CvSage,
                                        contentColor = Color.White,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Row(modifier = Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Default.Navigation, contentDescription = null, modifier = Modifier.size(15.dp))
                                            Spacer(Modifier.width(5.dp))
                                            Text("Navigate to Car", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                        }
                                    }
                                    OblivionButton(
                                        onClick = { repo.clearSavedParking() },
                                        containerColor = CvParchment,
                                        contentColor = CvObsidian,
                                    ) {
                                        Text("Clear", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                                    }
                                }
                            }
                        }
                    }

                    // Car Bluetooth device picker
                    val needsBtPerm = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) !=
                        PackageManager.PERMISSION_GRANTED
                    val pairedDevices = remember(needsBtPerm) {
                        if (needsBtPerm) {
                            emptyList()
                        } else {
                            runCatching {
                                val bm = context.getSystemService(BluetoothManager::class.java)
                                bm?.adapter?.bondedDevices
                                    ?.map { PairedBtEntry(it.name ?: "Bluetooth Device", it.address) }
                                    ?.sortedBy { it.name.lowercase() }
                                    .orEmpty()
                            }.getOrDefault(emptyList())
                        }
                    }

                    OblivionCard(
                        containerColor = CvParchmentLight,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Bluetooth, contentDescription = null, tint = CvCrimson, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Car Bluetooth Trigger", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = CvObsidian)
                            }
                            Text(
                                text = "Saves parking on disconnect and clears it after 2 minutes reconnected.",
                                style = MaterialTheme.typography.bodySmall,
                                color = CvMutedInk,
                            )

                            val selectedAddr = state.settings.parkingBtAddress
                            OblivionButton(
                                onClick = {
                                    repo.updateSettings { s -> s.copy(parkingBtAddress = null, parkingBtName = null) }
                                },
                                containerColor = if (selectedAddr.isNullOrBlank()) CvCrimson else CvParchment,
                                contentColor = if (selectedAddr.isNullOrBlank()) CvParchmentLight else CvObsidian,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Manual Only (No Bluetooth)", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.padding(vertical = 7.dp))
                            }

                            if (needsBtPerm) {
                                OblivionButton(
                                    onClick = { onRequestPermission(Manifest.permission.BLUETOOTH_CONNECT) },
                                    containerColor = CvSage,
                                    contentColor = Color.White,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Grant Bluetooth Permission", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.padding(vertical = 8.dp))
                                }
                            } else if (pairedDevices.isEmpty()) {
                                Text(
                                    text = "No paired Bluetooth devices found. Pair your car stereo in Android settings first.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = CvMutedInk,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                )
                            } else {
                                pairedDevices.forEach { dev ->
                                    val isSel = selectedAddr.equals(dev.address, ignoreCase = true)
                                    OblivionButton(
                                        onClick = {
                                            repo.updateSettings { s -> s.copy(parkingBtAddress = dev.address, parkingBtName = dev.name) }
                                        },
                                        containerColor = if (isSel) CvCrimson else CvParchment,
                                        contentColor = if (isSel) CvParchmentLight else CvObsidian,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(dev.name, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                            Spacer(Modifier.width(8.dp))
                                            Text(if (isSel) "Selected" else dev.address.takeLast(5), fontSize = 11.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // ── TAB 3: SOURCES ──────────────────────────────────────────────
                3 -> {
                    OblivionCard(
                        containerColor = CvParchmentLight,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("Home Location", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = CvObsidian)
                            OblivionButton(
                                onClick = { repo.setHomeFromCurrentLocation() },
                                containerColor = CvSage,
                                contentColor = Color.White,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(modifier = Modifier.padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.MyLocation, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(state.settings.homeLocation?.let { "Home: ${it.label}" } ?: "Set Home from GPS", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                }
                            }
                        }
                    }

                    OblivionCard(
                        containerColor = CvParchmentLight,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text("Data Sources & Privacy", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = CvObsidian)
                            Text("Toggle each source individually. Sensors sleep when app & watch are closed.", style = MaterialTheme.typography.bodySmall, color = CvMutedInk)
                            HorizontalDivider(color = CvBrassDark.copy(alpha = 0.25f))
                            ToggleRow("Android Calendar (read-only)", calOn) {
                                calOn = it
                                if (it) onRequestPermission(Manifest.permission.READ_CALENDAR)
                                repo.updateImportFilters { s -> s.copy(calendarEnabled = it) }
                            }
                            ToggleRow("Todoist Tasks", todoistOn) {
                                todoistOn = it
                                repo.updateImportFilters { s -> s.copy(todoistEnabled = it) }
                                if (it && todoistInput.isBlank()) onShowTokenGuide(todoistGuide)
                            }
                            ToggleRow("TickTick Tasks", ticktickOn) {
                                ticktickOn = it
                                repo.updateImportFilters { s -> s.copy(ticktickEnabled = it) }
                                if (it && ticktickInput.isBlank()) onShowTokenGuide(ticktickGuide)
                            }
                            ToggleRow("Google Tasks", gtasksOn) {
                                gtasksOn = it
                                repo.updateImportFilters { s -> s.copy(googleTasksEnabled = it) }
                                if (it && (!state.settings.googleSignedIn || GoogleAuthManager.SCOPE_TASKS !in state.settings.googleGrantedScopes)) {
                                    onStartGoogleSignIn(true, state.settings.gmailContextEnabled)
                                }
                            }
                            ToggleRow("Google Keep (Grocery Quest)", keepOn) {
                                keepOn = it
                                repo.updateImportFilters { s -> s.copy(keepEnabled = it) }
                            }
                            if (keepOn) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(CvParchment, OblivionShape(5f))
                                        .border(0.8.dp, CvBrassDark.copy(alpha = 0.45f), OblivionShape(5f))
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OutlinedTextField(
                                        value = keepListInput,
                                        onValueChange = {
                                            keepListInput = it
                                            repo.updateSettings { s -> s.copy(keepGroceryListTitle = it) }
                                        },
                                        label = { Text("Grocery List Title") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "Minimum Quantity for Quest",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = CvObsidian,
                                            fontWeight = FontWeight.Bold,
                                        )
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            OblivionButton(
                                                onClick = {
                                                    val next = (keepMinQty - 1).coerceAtLeast(1)
                                                    keepMinQty = next
                                                    repo.updateSettings { s -> s.copy(keepMinItemsForQuest = next) }
                                                },
                                                containerColor = CvParchmentLight,
                                                contentColor = CvObsidian,
                                            ) {
                                                Text("−", fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                                            }
                                            Text(
                                                text = "$keepMinQty",
                                                fontFamily = FontFamily.Serif,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 14.sp,
                                                color = CvCrimson,
                                            )
                                            OblivionButton(
                                                onClick = {
                                                    val next = (keepMinQty + 1).coerceAtMost(50)
                                                    keepMinQty = next
                                                    repo.updateSettings { s -> s.copy(keepMinItemsForQuest = next) }
                                                },
                                                containerColor = CvParchmentLight,
                                                contentColor = CvObsidian,
                                            ) {
                                                Text("+", fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                                            }
                                        }
                                    }
                                    Text(
                                        text = "Automatically adds \"Go to the grocery store\" when your list has at least $keepMinQty unchecked item(s).",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = CvMutedInk,
                                    )
                                }
                            }
                            ToggleRow("Gmail Obelisk Context", gmailOn) {
                                gmailOn = it
                                repo.updateSettings { s -> s.copy(gmailContextEnabled = it) }
                                if (!it) repo.clearContextCacheForSource(gmail = true)
                                if (it && (!state.settings.googleSignedIn || GoogleAuthManager.SCOPE_GMAIL_READONLY !in state.settings.googleGrantedScopes)) {
                                    onStartGoogleSignIn(state.settings.googleTasksEnabled, true)
                                }
                            }
                            ToggleRow("SMS Context (contacts only)", smsOn) {
                                smsOn = it
                                if (it) onRequestPermission(Manifest.permission.READ_SMS) else repo.clearContextCacheForSource(sms = true)
                                repo.updateSettings { s -> s.copy(smsContextEnabled = it) }
                            }
                            ToggleRow("Contact Addresses", contactsOn) {
                                contactsOn = it
                                if (it) onRequestPermission(Manifest.permission.READ_CONTACTS)
                                repo.updateSettings { s -> s.copy(contactsContextEnabled = it) }
                            }
                        }
                    }

                    // Automatic Background Obelisk Quest Checking
                    OblivionCard(
                        containerColor = CvParchmentLight,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("Automatic Obelisk", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = CvObsidian)
                            Text(
                                text = "Periodically scan your enabled sources in the background and send a quiet notification (and watch popup if connected) when new quests are found.",
                                style = MaterialTheme.typography.bodySmall,
                                color = CvMutedInk,
                            )
                            ToggleRow("Obelisk finds quests automatically", autoObeliskOn) {
                                autoObeliskOn = it
                                repo.setAutoObelisk(it, autoObeliskHours)
                            }
                            if (autoObeliskOn) {
                                Text(
                                    text = "Check frequency",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = CvObsidian,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    AutoObeliskWorker.ALLOWED_HOURS.forEach { hrs ->
                                        val selected = autoObeliskHours == hrs
                                        OblivionButton(
                                            onClick = {
                                                autoObeliskHours = hrs
                                                repo.setAutoObelisk(true, hrs)
                                            },
                                            containerColor = if (selected) CvCrimson else CvParchment,
                                            contentColor = if (selected) CvParchmentLight else CvObsidian,
                                            borderColor = if (selected) CvObsidian else CvBrassDark,
                                            innerBorderColor = if (selected) CvBrass else Color.Transparent,
                                            bevelDp = 5f,
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Text(
                                                text = "${hrs}h",
                                                fontFamily = FontFamily.Serif,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 12.sp,
                                                modifier = Modifier.padding(vertical = 7.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Import Entry-Type & Per-Calendar Filters
                    OblivionCard(
                        containerColor = CvParchmentLight,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text("Import Filters", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = CvObsidian)
                            Text(
                                text = "Choose which entry types are imported as quests. Disabling a type immediately removes matching quests from your Quest Log.",
                                style = MaterialTheme.typography.bodySmall,
                                color = CvMutedInk,
                            )
                            HorizontalDivider(color = CvBrassDark.copy(alpha = 0.25f))
                            ToggleRow("Tasks (Todoist / TickTick / Google)", importTasksOn) {
                                importTasksOn = it
                                repo.updateImportFilters { s -> s.copy(importTasksEnabled = it) }
                            }
                            ToggleRow("Calendar Events", importEventsOn) {
                                importEventsOn = it
                                repo.updateImportFilters { s -> s.copy(importEventsEnabled = it) }
                            }
                            ToggleRow("Reminders", importRemindersOn) {
                                importRemindersOn = it
                                repo.updateImportFilters { s -> s.copy(importRemindersEnabled = it) }
                            }
                            ToggleRow("All-Day & Holidays", importAllDayOn) {
                                importAllDayOn = it
                                repo.updateImportFilters { s -> s.copy(importAllDayEnabled = it) }
                            }

                            if (calOn && ClairvoyanceDeviceReaders.hasCalendarPerm(context)) {
                                val calendars = remember(calOn) { ClairvoyanceDeviceReaders.readAvailableCalendars(context) }
                                if (calendars.isNotEmpty()) {
                                    HorizontalDivider(color = CvBrassDark.copy(alpha = 0.25f))
                                    Text(
                                        text = "Calendars to Import",
                                        fontFamily = FontFamily.Serif,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp,
                                        color = CvObsidian,
                                    )
                                    calendars.forEach { cal ->
                                        val isIncluded = cal.id !in state.settings.excludedCalendarIds
                                        val label = if (cal.accountName.isNotBlank()) "${cal.displayName} (${cal.accountName})" else cal.displayName
                                        ToggleRow(label, isIncluded) { checked ->
                                            repo.updateImportFilters { s ->
                                                val nextExcluded = if (checked) {
                                                    s.excludedCalendarIds - cal.id
                                                } else {
                                                    s.excludedCalendarIds + cal.id
                                                }
                                                s.copy(excludedCalendarIds = nextExcluded)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // ── TAB 4: KEYS ─────────────────────────────────────────────────
                4 -> {
                    // Native Google Sign-In Card (replaces manual expiring Google OAuth tokens)
                    val gSignedIn = state.settings.googleSignedIn
                    val badgeShape = remember { OblivionShape(4f) }
                    OblivionCard(
                        containerColor = CvParchmentLight,
                        modifier = Modifier.fillMaxWidth(),
                        borderColor = if (gSignedIn) CvSage else CvBrassDark.copy(alpha = 0.7f),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                    Icon(
                                        imageVector = Icons.Default.Security,
                                        contentDescription = null,
                                        tint = if (gSignedIn) CvSage else CvCrimson,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = "Google Account",
                                        fontFamily = FontFamily.Serif,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp,
                                        color = CvObsidian,
                                    )
                                    IconButton(
                                        onClick = { showGoogleSetupDialog = true },
                                        modifier = Modifier.size(28.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Info,
                                            contentDescription = "Google Sign-In Setup",
                                            tint = CvBrassDark,
                                            modifier = Modifier.size(17.dp),
                                        )
                                    }
                                }
                                Text(
                                    text = if (gSignedIn) "Connected ✓" else "Not signed in",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (gSignedIn) Color.White else CvMutedInk,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .background(if (gSignedIn) CvSage else CvParchment, badgeShape)
                                        .border(0.8.dp, if (gSignedIn) CvSage else CvBrassDark.copy(alpha = 0.4f), badgeShape)
                                        .padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                            Text(
                                text = "Replaces manual expiring OAuth tokens for Google Tasks & Gmail Obelisk. Play Services refreshes silently — zero Google OAuth tokens are stored on disk.",
                                style = MaterialTheme.typography.bodySmall,
                                color = CvMutedInk,
                            )
                            if (gSignedIn) {
                                val scopesLabel = buildList {
                                    if (GoogleAuthManager.SCOPE_TASKS in state.settings.googleGrantedScopes) add("Tasks")
                                    if (GoogleAuthManager.SCOPE_GMAIL_READONLY in state.settings.googleGrantedScopes) add("Gmail Read-Only")
                                }.ifEmpty { listOf("Active") }.joinToString(" · ")
                                Text(
                                    text = "${state.settings.googleAccountEmail ?: "Google Account"} ($scopesLabel)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = CvObsidian,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OblivionButton(
                                        onClick = { onStartGoogleSignIn(true, true) },
                                        containerColor = CvParchment,
                                        contentColor = CvObsidian,
                                        enabled = !state.googleAuthBusy,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text("Update Scopes", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.padding(vertical = 8.dp))
                                    }
                                    OblivionButton(
                                        onClick = { repo.disconnectGoogle() },
                                        containerColor = CvCrimson,
                                        contentColor = CvParchmentLight,
                                        enabled = !state.googleAuthBusy,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text("Disconnect", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.padding(vertical = 8.dp))
                                    }
                                }
                            } else {
                                OblivionButton(
                                    onClick = { onStartGoogleSignIn(true, true) },
                                    containerColor = CvCrimson,
                                    contentColor = CvParchmentLight,
                                    enabled = !state.googleAuthBusy,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(modifier = Modifier.padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                                        if (state.googleAuthBusy) {
                                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = CvBrass)
                                            Spacer(Modifier.width(8.dp))
                                            Text("Connecting...", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                        } else {
                                            Text("Sign in with Google", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                        }
                                    }
                                }
                            }
                            state.googleAuthStatus?.let { status ->
                                Text(
                                    text = status,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (status.startsWith("Connected")) CvSage else CvCrimson,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }

                    OblivionCard(
                        containerColor = CvParchmentLight,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text("API Keys & Tokens", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = CvObsidian)
                            Text("Tap ⓘ next to any field for step-by-step instructions. Keys are encrypted at rest via Android Keystore.", style = MaterialTheme.typography.bodySmall, color = CvMutedInk)

                            KeyStatusHeader("Gemini API Key (AQ. / AIza...)", ClairvoyanceStore.TOKEN_GEMINI in state.storedTokenKeys)
                            TokenFieldWithInfo("Gemini API Key", geminiInput, { geminiInput = it }, { onShowTokenGuide(geminiGuide) })

                            KeyStatusHeader("Todoist Token", ClairvoyanceStore.TOKEN_TODOIST in state.storedTokenKeys)
                            TokenFieldWithInfo("Todoist Token", todoistInput, { todoistInput = it }, { onShowTokenGuide(todoistGuide) })

                            KeyStatusHeader("TickTick Token", ClairvoyanceStore.TOKEN_TICKTICK in state.storedTokenKeys)
                            TokenFieldWithInfo("TickTick Token", ticktickInput, { ticktickInput = it }, { onShowTokenGuide(ticktickGuide) })

                            KeyStatusHeader("Google Keep (Standalone)", ClairvoyanceStore.TOKEN_KEEP_MASTER in state.storedTokenKeys)
                            OutlinedTextField(
                                value = keepEmailInput,
                                onValueChange = { keepEmailInput = it },
                                label = { Text("Google Keep Email") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            TokenFieldWithInfo("Google Keep Master Token", keepMasterInput, { keepMasterInput = it }, { onShowTokenGuide(keepGuide) })

                            Spacer(Modifier.height(2.dp))
                            OblivionButton(
                                onClick = {
                                    repo.store.saveToken(ClairvoyanceStore.TOKEN_GEMINI, geminiInput)
                                    repo.store.saveToken(ClairvoyanceStore.TOKEN_TODOIST, todoistInput)
                                    repo.store.saveToken(ClairvoyanceStore.TOKEN_TICKTICK, ticktickInput)
                                    repo.store.saveToken(ClairvoyanceStore.TOKEN_KEEP_EMAIL, keepEmailInput)
                                    repo.store.saveToken(ClairvoyanceStore.TOKEN_KEEP_MASTER, keepMasterInput)
                                    repo.refreshStoredTokenKeys()
                                    keysSavedNote = "Keys saved & syncing..."
                                    scope.launch {
                                        repo.refreshAll(pushToWatch = state.watchActive)
                                        keysSavedNote = "Keys saved."
                                    }
                                },
                                containerColor = CvCrimson,
                                contentColor = CvParchmentLight,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Save Keys", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 14.sp, modifier = Modifier.padding(vertical = 9.dp))
                            }
                            keysSavedNote?.let { note ->
                                Text(note, style = MaterialTheme.typography.bodySmall, color = CvSage, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    // Live Integration Diagnostics Card
                    OblivionCard(
                        containerColor = CvParchmentLight,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("Integration Diagnostics", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = CvObsidian)
                            Text(
                                text = "Makes real live requests to Gemini, Tasks, Gmail, Todoist, TickTick, OpenStreetMap, device sources, and your Pebble to confirm expected replies.",
                                style = MaterialTheme.typography.bodySmall,
                                color = CvMutedInk,
                            )
                            OblivionButton(
                                onClick = {
                                    // Save whatever is currently entered before running live tests
                                    repo.store.saveToken(ClairvoyanceStore.TOKEN_GEMINI, geminiInput)
                                    repo.store.saveToken(ClairvoyanceStore.TOKEN_TODOIST, todoistInput)
                                    repo.store.saveToken(ClairvoyanceStore.TOKEN_TICKTICK, ticktickInput)
                                    repo.refreshStoredTokenKeys()
                                    repo.runIntegrationTests()
                                },
                                containerColor = CvObsidian,
                                contentColor = CvParchmentLight,
                                enabled = !state.testingIntegrations,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    if (state.testingIntegrations) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = CvBrass,
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text("Testing Integrations...", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    } else {
                                        Icon(Icons.Default.Refresh, contentDescription = null, tint = CvBrass, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Test Integrations", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    }
                                }
                            }

                            if (state.integrationTestResults.isNotEmpty()) {
                                HorizontalDivider(color = CvBrassDark.copy(alpha = 0.25f))
                                val badgeShape = remember { OblivionShape(4f) }
                                state.integrationTestResults.forEach { res ->
                                    val (badgeText, badgeBg, badgeFg) = when (res.status) {
                                        IntegrationTestStatus.OK -> Triple("PASS", CvSage, Color.White)
                                        IntegrationTestStatus.FAIL -> Triple("FAIL", CvCrimson, CvParchmentLight)
                                        IntegrationTestStatus.WARN -> Triple("SKIP", CvBrassDark, CvParchmentLight)
                                        IntegrationTestStatus.RUNNING -> Triple("...", CvParchment, CvObsidian)
                                        IntegrationTestStatus.IDLE -> Triple("IDLE", CvParchment, CvMutedInk)
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(CvParchment, OblivionShape(5f))
                                            .border(0.8.dp, CvBrassDark.copy(alpha = 0.35f), OblivionShape(5f))
                                            .padding(horizontal = 9.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.Top,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = badgeText,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = badgeFg,
                                            modifier = Modifier
                                                .background(badgeBg, badgeShape)
                                                .padding(horizontal = 6.dp, vertical = 2.dp),
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                            ) {
                                                Text(
                                                    text = res.name,
                                                    fontFamily = FontFamily.Serif,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 12.sp,
                                                    color = CvObsidian,
                                                )
                                                if (res.latencyMs > 0L) {
                                                    Text(
                                                        text = "${res.latencyMs}ms",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = CvMutedInk,
                                                    )
                                                }
                                            }
                                            Text(
                                                text = res.detail,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (res.status == IntegrationTestStatus.FAIL) CvCrimson else CvMutedInk,
                                            )
                                            res.actionUrl?.takeIf { it.isNotBlank() }?.let { url ->
                                                Spacer(Modifier.height(6.dp))
                                                OblivionButton(
                                                    onClick = {
                                                        runCatching {
                                                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                                        }
                                                    },
                                                    containerColor = CvCrimson,
                                                    contentColor = CvParchmentLight,
                                                    modifier = Modifier.fillMaxWidth(),
                                                ) {
                                                    Text(
                                                        text = res.actionLabel ?: "Open in Browser",
                                                        fontFamily = FontFamily.Serif,
                                                        fontWeight = FontWeight.Bold,
                                                        fontSize = 11.sp,
                                                        modifier = Modifier.padding(vertical = 6.dp, horizontal = 8.dp),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showGoogleSetupDialog) {
        AlertDialog(
            onDismissRequest = { showGoogleSetupDialog = false },
            shape = OblivionShape(10f),
            containerColor = CvParchmentLight,
            title = {
                Text("Google Sign-In Setup", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, color = CvObsidian)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "One-time Google Cloud Console setup (no client secret stored in app):",
                        style = MaterialTheme.typography.bodySmall,
                        color = CvObsidian,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "1. Enable Google Tasks API & Gmail API.\n2. Under OAuth consent screen, add your Google account as a Test user.\n3. Under Credentials → Create OAuth client ID → Android, enter the package name and SHA-1 below:",
                        style = MaterialTheme.typography.bodySmall,
                        color = CvMutedInk,
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(CvParchment, OblivionShape(5f))
                            .border(1.dp, CvBrassDark.copy(alpha = 0.5f), OblivionShape(5f))
                            .padding(8.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Package: com.rxdev.clairvoyance", style = MaterialTheme.typography.labelSmall, color = CvObsidian, fontWeight = FontWeight.Bold)
                            Text("SHA-1: $appSha1", style = MaterialTheme.typography.labelSmall, color = CvCrimson, fontWeight = FontWeight.Bold)
                        }
                    }
                    OblivionButton(
                        onClick = {
                            val cm = context.getSystemService(ClipboardManager::class.java)
                            cm?.setPrimaryClip(ClipData.newPlainText("Clairvoyance SHA-1", appSha1))
                            Toast.makeText(context, "SHA-1 copied to clipboard", Toast.LENGTH_SHORT).show()
                        },
                        containerColor = CvParchment,
                        contentColor = CvObsidian,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Copy SHA-1", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.padding(vertical = 7.dp))
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OblivionButton(
                            onClick = {
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse("https://console.cloud.google.com/apis/library/tasks.googleapis.com")),
                                    )
                                }
                            },
                            containerColor = CvParchment,
                            contentColor = CvObsidian,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Enable Tasks API", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 11.sp, modifier = Modifier.padding(vertical = 7.dp))
                        }
                        OblivionButton(
                            onClick = {
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse("https://console.cloud.google.com/apis/library/gmail.googleapis.com")),
                                    )
                                }
                            },
                            containerColor = CvParchment,
                            contentColor = CvObsidian,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Enable Gmail API", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 11.sp, modifier = Modifier.padding(vertical = 7.dp))
                        }
                    }
                    OblivionButton(
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse("https://console.cloud.google.com/apis/credentials")),
                                )
                            }
                        },
                        containerColor = CvCrimson,
                        contentColor = CvParchmentLight,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Open APIs & Services", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.padding(vertical = 7.dp))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showGoogleSetupDialog = false }) {
                    Text("Close", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, color = CvCrimson)
                }
            },
        )
    }
}

@Composable
private fun KeyStatusHeader(label: String, isStored: Boolean) {
    val badgeShape = remember { OblivionShape(4f) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = CvObsidian,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = if (isStored) "Stored ✓" else "Not set",
            style = MaterialTheme.typography.labelSmall,
            color = if (isStored) Color.White else CvMutedInk,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .background(if (isStored) CvSage else CvParchment, badgeShape)
                .border(0.8.dp, if (isStored) CvSage else CvBrassDark.copy(alpha = 0.4f), badgeShape)
                .padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}
