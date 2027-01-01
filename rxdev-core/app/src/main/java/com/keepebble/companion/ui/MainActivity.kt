package com.keepebble.companion.ui

import android.Manifest
import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FormatListBulleted
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.keepebble.companion.KeepebbleApplication
import com.keepebble.companion.R
import com.keepebble.companion.core.ClairvoyanceModule
import com.keepebble.companion.core.ClairvoyanceUiState
import com.keepebble.companion.core.FoodvisorModule
import com.keepebble.companion.core.FoodvisorUiState
import com.keepebble.companion.core.HealthLogModule
import com.keepebble.companion.core.KeepebbleModule
import com.keepebble.companion.core.LaunchpadModule
import com.keepebble.companion.core.ModuleStatus
import com.keepebble.companion.core.ObeliskModule
import com.keepebble.companion.core.PairedBluetoothDevice
import com.keepebble.companion.core.PebbleCoreRouter
import com.keepebble.companion.core.PebbleModuleSummary
import com.keepebble.companion.core.QuestLogModule
import com.keepebble.companion.core.QuestLogUiState
import com.keepebble.companion.core.ShutterbeamModule
import com.keepebble.companion.core.ShutterbeamUiState
import com.keepebble.companion.data.KeepRepository
import com.keepebble.companion.data.KeepUiState
import com.keepebble.companion.questlog.DeviceContextReader
import com.keepebble.companion.pebble.BackgroundReliabilityHelper
import com.keepebble.companion.pebble.EmulatorBridgeClient
import com.keepebble.companion.data.RxDevSettingsPusher
import com.keepebble.companion.pebble.KeepSyncForegroundService
import com.keepebble.companion.pebble.PebbleWatchdogManager
import com.keepebble.companion.pebble.PebbleWatchdogUiState
import com.keepebble.companion.pebble.WatchSyncDispatcher
import com.keepebble.companion.shutterbeam.RxShutterAccessibilityService
import com.keepebble.companion.shutterbeam.ShutterbeamMediaProjectionService
import com.keepebble.companion.update.DownloadProgressState
import com.keepebble.companion.update.UpdateManager
import com.keepebble.companion.update.UpdateUiState
import com.keepebble.core.keep.KeepChecklist
import com.keepebble.core.keep.KeepColor
import com.keepebble.core.keep.KeepSyncClient
import com.keepebble.core.keep.NewItemPlacement
import com.keepebble.core.protocol.PebbleProtocol
import com.keepebble.core.clairvoyance.ClairvoyanceProtocol
import com.keepebble.core.shutterbeam.ShutterbeamProtocol
import com.keepebble.core.update.CompanionAppReleaseArtifact
import com.keepebble.core.update.UpdateVersionComparator
import com.keepebble.core.update.WatchappReleaseArtifact
import io.rebble.pebblekit2.client.DefaultPebbleInfoRetriever
import io.rebble.pebblekit2.model.ConnectedWatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private val PUBLIC_MODULE_IDS = setOf(
    KeepebbleModule.MODULE_ID,
    LaunchpadModule.MODULE_ID,
)

private enum class CoreRoute {
    DASHBOARD,
    KEEPEBBLE,
    SHUTTERBEAM,
    LAUNCHPAD,
    HEALTHLOG,
    FOODVISOR,
    OBELISK,
    CLAIRVOYANCE,
    QUESTLOG,
    WATCH_CONNECTION,
    BACKGROUND_SETTINGS,
    UPDATES,
}

class MainActivity : ComponentActivity() {
    private var pendingRouteOverride by mutableStateOf<Pair<CoreRoute, Long?>?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as KeepebbleApplication
        val initialRoute = when {
            intent?.getStringExtra(EXTRA_OPEN_ROUTE) == ROUTE_UPDATES -> CoreRoute.UPDATES
            intent?.getStringExtra(EXTRA_OPEN_ROUTE) == ROUTE_OBELISK -> CoreRoute.OBELISK
            intent?.getStringExtra(QuestLogModule.EXTRA_ROUTE) == QuestLogModule.ROUTE_QUESTLOG -> CoreRoute.QUESTLOG
            else -> CoreRoute.DASHBOARD
        }
        val initialObeliskTurn = intent?.getLongExtra(EXTRA_OBELISK_TURN_ID, 0L)?.takeIf { it > 0L }
        if (initialObeliskTurn != null) {
            app.obeliskModule.setHighlightedTurn(initialObeliskTurn)
        }

        setContent {
            RxDevTheme {
                RxDevCoreApp(
                    initialRoute = initialRoute,
                    externalRouteOverride = pendingRouteOverride,
                    onConsumeExternalRoute = { pendingRouteOverride = null },
                    router = app.pebbleCoreRouter,
                    repository = app.keepRepository,
                    shutterbeamModule = app.shutterbeamModule,
                    launchpadModule = app.launchpadModule,
                    healthLogModule = app.healthLogModule,
                    foodvisorModule = app.foodvisorModule,
                    obeliskModule = app.obeliskModule,
                    clairvoyanceModule = app.clairvoyanceModule,
                    questLogModule = app.questLogModule,
                    dispatcher = app.watchSyncDispatcher,
                    bridgeClient = app.emulatorBridgeClient,
                    updateManager = app.updateManager,
                    watchdogManager = app.pebbleWatchdogManager,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        when (intent.getStringExtra(EXTRA_OPEN_ROUTE)) {
            ROUTE_UPDATES -> pendingRouteOverride = CoreRoute.UPDATES to null
            ROUTE_OBELISK -> {
                val turnId = intent.getLongExtra(EXTRA_OBELISK_TURN_ID, 0L).takeIf { it > 0L }
                pendingRouteOverride = CoreRoute.OBELISK to turnId
            }
        }
    }

    companion object {
        const val EXTRA_OPEN_ROUTE = "open_route"
        const val ROUTE_UPDATES = "updates"
        const val ROUTE_OBELISK = "obelisk"
        const val EXTRA_OBELISK_TURN_ID = "obelisk_turn_id"
    }
}

@Composable
private fun RxDevCoreApp(
    initialRoute: CoreRoute,
    externalRouteOverride: Pair<CoreRoute, Long?>?,
    onConsumeExternalRoute: () -> Unit,
    router: PebbleCoreRouter,
    repository: KeepRepository,
    shutterbeamModule: ShutterbeamModule,
    launchpadModule: LaunchpadModule,
    healthLogModule: HealthLogModule,
    foodvisorModule: FoodvisorModule,
    obeliskModule: ObeliskModule,
    clairvoyanceModule: ClairvoyanceModule,
    questLogModule: QuestLogModule,
    dispatcher: WatchSyncDispatcher,
    bridgeClient: EmulatorBridgeClient,
    updateManager: UpdateManager,
    watchdogManager: PebbleWatchdogManager,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var currentRoute by remember { mutableStateOf(initialRoute) }
    LaunchedEffect(externalRouteOverride) {
        val target = externalRouteOverride ?: return@LaunchedEffect
        if (target.first == CoreRoute.OBELISK && target.second != null) {
            obeliskModule.setHighlightedTurn(target.second)
        }
        currentRoute = target.first
        onConsumeExternalRoute()
    }
    BackHandler(enabled = currentRoute != CoreRoute.DASHBOARD) {
        currentRoute = CoreRoute.DASHBOARD
    }

    val modules by router.modulesFlow.collectAsStateWithLifecycle()
    val activeSessions by router.activeWatchSessions.collectAsStateWithLifecycle()
    val uiState by repository.uiState.collectAsStateWithLifecycle()
    val shutterState by shutterbeamModule.uiState.collectAsStateWithLifecycle()
    val launchpadState by launchpadModule.uiState.collectAsStateWithLifecycle()
    val healthLogState by healthLogModule.uiState.collectAsStateWithLifecycle()
    val foodvisorState by foodvisorModule.uiState.collectAsStateWithLifecycle()
    val obeliskState by obeliskModule.uiState.collectAsStateWithLifecycle()
    val clairvoyanceState by clairvoyanceModule.uiState.collectAsStateWithLifecycle()
    val questLogState by questLogModule.uiState.collectAsStateWithLifecycle()
    val a11yConnected by RxShutterAccessibilityService.isConnected.collectAsStateWithLifecycle()
    val projectionRunning by ShutterbeamMediaProjectionService.isRunning.collectAsStateWithLifecycle()
    val bridgeEnabled by bridgeClient.enabled.collectAsStateWithLifecycle()
    val bridgeUrl by bridgeClient.bridgeUrl.collectAsStateWithLifecycle()
    val bridgeWatchName by bridgeClient.connectedWatchName.collectAsStateWithLifecycle()
    val bridgeError by bridgeClient.lastBridgeError.collectAsStateWithLifecycle()
    val bleThrottleBps by bridgeClient.bleThrottleBytesPerSec.collectAsStateWithLifecycle()
    val updateState by updateManager.uiState.collectAsStateWithLifecycle()
    val watchdogState by watchdogManager.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        updateManager.checkIfStale()
    }

    val infoRetriever = remember(context) { DefaultPebbleInfoRetriever(context) }
    val connectedWatches by remember(infoRetriever) {
        infoRetriever.getConnectedWatches()
            .catch { emit(emptyList()) }
            .flowOn(Dispatchers.IO)
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, connectedWatches) {
        val watch = connectedWatches.firstOrNull() ?: return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            infoRetriever.getActiveApp(watch.id)
                .catch { /* ignore transient provider errors */ }
                .flowOn(Dispatchers.IO)
                .collect { activeApp ->
                    launchpadModule.recordObservedWatchapp(activeApp)
                }
        }
    }
    var batteryUnrestricted by remember {
        mutableStateOf(BackgroundReliabilityHelper.isIgnoringBatteryOptimizations(context))
    }
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                batteryUnrestricted = BackgroundReliabilityHelper.isIgnoringBatteryOptimizations(context)
                updateManager.refreshPermissionState()
                launchpadModule.refreshTheme()
                clairvoyanceModule.refreshStateFromPrefs()
                questLogModule.refreshStateFromPrefs()
                watchdogManager.refreshEnvironment()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val calendarPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {
        questLogModule.refreshStateFromPrefs()
    }

    LaunchedEffect(questLogState.pendingAssignQuest) {
        if (questLogState.pendingAssignQuest != null) {
            currentRoute = CoreRoute.QUESTLOG
        }
    }

    val notificationPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {
        if (uiState.preferences.keepAliveServiceEnabled) {
            KeepSyncForegroundService.startAlwaysOn(context)
        }
    }

    val locationPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        clairvoyanceModule.refreshStateFromPrefs()
    }

    val bluetoothPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {
        clairvoyanceModule.refreshStateFromPrefs()
        watchdogManager.refreshEnvironment()
    }

    val bgLocationPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {
        clairvoyanceModule.refreshStateFromPrefs()
    }

    val smsPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            questLogModule.updateSettings { it.copy(smsContextEnabled = true) }
        }
        questLogModule.refreshStateFromPrefs()
        obeliskModule.refreshStatusAndPrewarm()
    }

    val contactsPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            questLogModule.updateSettings { it.copy(contactsContextEnabled = true) }
        }
        questLogModule.refreshStateFromPrefs()
        obeliskModule.refreshStatusAndPrewarm()
    }

    val writeCalendarPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {
        obeliskModule.refreshStatusAndPrewarm()
    }

    var emailInput by remember { mutableStateOf(uiState.email.orEmpty()) }
    LaunchedEffect(uiState.email) {
        val resolved = uiState.email.orEmpty().trim()
        if (resolved.isNotEmpty() && emailInput.isBlank()) {
            emailInput = resolved
        }
    }
    var masterTokenInput by remember { mutableStateOf("") }
    var showAdvancedToken by remember { mutableStateOf(false) }
    var newItemText by remember { mutableStateOf("") }
    var watchStatusNote by remember { mutableStateOf<String?>(null) }
    var bridgeUrlInput by remember(bridgeUrl) { mutableStateOf(bridgeUrl) }

    val webSignInLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val token = result.data?.getStringExtra(GoogleSignInActivity.EXTRA_OAUTH_TOKEN)?.trim()
            val returnedEmail = result.data?.getStringExtra(GoogleSignInActivity.EXTRA_EMAIL)
                ?.trim()
                ?.ifBlank { emailInput.trim() }
                ?: emailInput.trim()
            if (!token.isNullOrBlank()) {
                if (returnedEmail.isNotBlank()) {
                    emailInput = returnedEmail
                }
                scope.launch {
                    repository.signInWithOAuthCookie(returnedEmail, token)
                }
            } else {
                repository.reportSignInError(
                    "Google sign-in finished without an OAuth token. Please try again.",
                )
            }
        }
    }

    val projectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            ShutterbeamMediaProjectionService.start(context, result.resultCode, data)
        }
    }

    val activeChecklist = remember(uiState.checklists, uiState.preferences.defaultListId) {
        KeepSyncClient.findDefaultChecklist(
            lists = uiState.checklists,
            preferredListId = uiState.preferences.defaultListId,
            defaultTitle = "Shopping List",
        )
    }

    val triggerManualSync: () -> Unit = {
        scope.launch {
            val res = repository.syncNow(forceFull = true)
            res.onSuccess { fresh ->
                if (connectedWatches.isNotEmpty() || bridgeEnabled) {
                    val visible = repository.getWatchVisibleLists(fresh)
                    val active = repository.resolveActiveList(visible, null)
                    val latestPrefs = repository.getWatchPreferences()
                    dispatcher.sendListsAndActiveItems(
                        visibleLists = visible,
                        activeList = active,
                        showChecked = latestPrefs.showCheckedOnWatch,
                    )
                }
            }
        }
    }

    val keepebbleSummary = modules.firstOrNull { it.id == KeepebbleModule.MODULE_ID }
    val shutterSummary = modules.firstOrNull { it.id == ShutterbeamModule.MODULE_ID }
    val launchpadSummary = modules.firstOrNull { it.id == LaunchpadModule.MODULE_ID }
    val healthLogSummary = modules.firstOrNull { it.id == HealthLogModule.MODULE_ID }
    val foodvisorSummary = modules.firstOrNull { it.id == FoodvisorModule.MODULE_ID }
    val obeliskSummary = modules.firstOrNull { it.id == ObeliskModule.MODULE_ID }
    val clairvoyanceSummary = modules.firstOrNull { it.id == ClairvoyanceModule.MODULE_ID }
    val questLogSummary = modules.firstOrNull { it.id == QuestLogModule.MODULE_ID }

    LaunchedEffect(updateState.developerModeEnabled, currentRoute) {
        val devOnlyRoute = currentRoute in setOf(
            CoreRoute.SHUTTERBEAM,
            CoreRoute.HEALTHLOG,
            CoreRoute.FOODVISOR,
            CoreRoute.OBELISK,
            CoreRoute.CLAIRVOYANCE,
            CoreRoute.QUESTLOG,
        )
        if (!updateState.developerModeEnabled && devOnlyRoute) {
            currentRoute = CoreRoute.DASHBOARD
        }
    }

    when (currentRoute) {
        CoreRoute.DASHBOARD -> {
            DashboardScreen(
                modules = modules,
                activeSessionCount = activeSessions.size,
                connectedWatches = connectedWatches,
                bridgeWatchName = bridgeWatchName,
                batteryUnrestricted = batteryUnrestricted,
                watchdogState = watchdogState,
                updateState = updateState,
                keepSignedIn = uiState.signedIn,
                keepEmail = uiState.email,
                keepSyncing = uiState.syncing,
                keepLastError = uiState.lastError,
                questLogState = questLogState,
                onGoogleSignIn = {
                    val intent = Intent(context, GoogleSignInActivity::class.java).apply {
                        putExtra(GoogleSignInActivity.EXTRA_EMAIL, emailInput.trim())
                    }
                    webSignInLauncher.launch(intent)
                },
                onGrantCalendar = {
                    calendarPermLauncher.launch(Manifest.permission.READ_CALENDAR)
                },
                onSaveGeminiKey = { key ->
                    questLogModule.saveSourceToken(QuestLogModule.TOKEN_GEMINI, key)
                },
                onSaveGoogleApiToken = { tok ->
                    questLogModule.saveSourceToken(QuestLogModule.TOKEN_GTASKS, tok)
                },
                onOpenModule = { summary ->
                    when (summary.id) {
                        KeepebbleModule.MODULE_ID -> currentRoute = CoreRoute.KEEPEBBLE
                        ShutterbeamModule.MODULE_ID -> currentRoute = CoreRoute.SHUTTERBEAM
                        LaunchpadModule.MODULE_ID -> currentRoute = CoreRoute.LAUNCHPAD
                        HealthLogModule.MODULE_ID -> currentRoute = CoreRoute.HEALTHLOG
                        FoodvisorModule.MODULE_ID -> currentRoute = CoreRoute.FOODVISOR
                        ObeliskModule.MODULE_ID -> currentRoute = CoreRoute.OBELISK
                        ClairvoyanceModule.MODULE_ID -> currentRoute = CoreRoute.CLAIRVOYANCE
                        QuestLogModule.MODULE_ID -> currentRoute = CoreRoute.QUESTLOG
                    }
                },
                onOpenWatchConnection = { currentRoute = CoreRoute.WATCH_CONNECTION },
                onOpenBackgroundSettings = { currentRoute = CoreRoute.BACKGROUND_SETTINGS },
                onOpenUpdates = { currentRoute = CoreRoute.UPDATES },
                onDisableDeveloperMode = {
                    updateManager.setDeveloperModeEnabled(false)
                    scope.launch { updateManager.checkForUpdates(silent = true) }
                },
            )
        }

        CoreRoute.KEEPEBBLE -> {
            KeepebbleModuleScreen(
                summary = keepebbleSummary,
                uiState = uiState,
                activeChecklist = activeChecklist,
                canPush = uiState.signedIn && uiState.checklists.isNotEmpty(),
                statusNote = watchStatusNote,
                emailInput = emailInput,
                masterTokenInput = masterTokenInput,
                showAdvancedToken = showAdvancedToken,
                newItemText = newItemText,
                onBack = { currentRoute = CoreRoute.DASHBOARD },
                onToggleModuleEnabled = { enabled -> repository.setKeepebbleModuleEnabled(enabled) },
                onLaunchWatch = {
                    scope.launch {
                        val ok = dispatcher.launchWatchapp()
                        watchStatusNote = if (ok) "Launched Keepebble on watch" else "Could not reach Pebble app"
                    }
                },
                onPushToWatch = {
                    scope.launch {
                        val visible = repository.getWatchVisibleLists(uiState.checklists)
                        dispatcher.sendListsAndActiveItems(
                            visibleLists = visible,
                            activeList = activeChecklist,
                            showChecked = uiState.preferences.showCheckedOnWatch,
                        )
                        watchStatusNote = "Pushed ${visible.size} list(s) to watch"
                    }
                },
                onEmailChange = { emailInput = it },
                onMasterTokenChange = { masterTokenInput = it },
                onToggleAdvanced = { showAdvancedToken = !showAdvancedToken },
                onStartWebSignIn = {
                    val intent = Intent(context, GoogleSignInActivity::class.java).apply {
                        putExtra(GoogleSignInActivity.EXTRA_EMAIL, emailInput.trim())
                    }
                    webSignInLauncher.launch(intent)
                },
                onManualTokenSignIn = {
                    scope.launch {
                        val res = repository.signInWithMasterToken(emailInput, masterTokenInput)
                        if (res.isSuccess) {
                            masterTokenInput = ""
                        }
                    }
                },
                onSyncNow = triggerManualSync,
                onSignOut = { scope.launch { repository.signOut() } },
                onShowCheckedChange = { repository.setShowCheckedOnWatch(it) },
                onPlacementChange = { repository.setNewItemPlacement(it) },
                onSyncIntervalChange = { sec ->
                    repository.setSyncIntervalSeconds(sec)
                    scope.launch { dispatcher.sendStatus(PebbleProtocol.STATUS_OK) }
                },
                onSetDefaultList = { repository.setDefaultList(it) },
                onToggleListEnabled = { id, allIds -> repository.toggleListEnabledOnWatch(id, allIds) },
                onNewItemTextChange = { newItemText = it },
                onAddItem = {
                    val target = activeChecklist ?: return@KeepebbleModuleScreen
                    val text = newItemText.trim()
                    if (text.isNotEmpty()) {
                        newItemText = ""
                        scope.launch { repository.addItemById(target.id, text) }
                    }
                },
                onToggleItem = { itemId, checked ->
                    val target = activeChecklist ?: return@KeepebbleModuleScreen
                    scope.launch { repository.toggleItemById(target.id, itemId, checked) }
                },
                onKittyChanceBpsChange = { bps ->
                    repository.setKittyChanceBps(bps)
                    scope.launch { dispatcher.sendStatus(PebbleProtocol.STATUS_OK) }
                },
                onScrollSpeedPctChange = { pct ->
                    repository.setScrollSpeedPct(pct)
                    scope.launch { dispatcher.sendStatus(PebbleProtocol.STATUS_OK) }
                },
            )
        }

        CoreRoute.SHUTTERBEAM -> {
            ShutterbeamScreen(
                summary = shutterSummary,
                state = shutterState,
                a11yConnected = a11yConnected,
                projectionRunning = projectionRunning,
                onBack = { currentRoute = CoreRoute.DASHBOARD },
                onToggleEnabled = { enabled ->
                    shutterbeamModule.updateSettings { it.copy(enabled = enabled) }
                },
                onLaunchWatch = { scope.launch { shutterbeamModule.launchWatchapp() } },
                onTestShutter = { shutterbeamModule.triggerShutterFromPhone() },
                onOpenAccessibilitySettings = {
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                },
                onCameraPackageChange = { pkg ->
                    shutterbeamModule.updateSettings { it.copy(cameraPackage = pkg) }
                },
                onTestLaunchCamera = { shutterbeamModule.testLaunchCamera() },
                onToggleAutoDetect = { auto ->
                    shutterbeamModule.updateSettings { it.copy(autoDetectShutter = auto) }
                },
                onCalibrateShutter = {
                    val a11y = RxShutterAccessibilityService.instance
                    if (a11y != null) {
                        shutterbeamModule.testLaunchCamera()
                        a11y.showCalibrationOverlay(
                            bannerText = "Tap the stock camera's Shutter button to save coordinates",
                            showShutterReticle = true,
                        ) { isLandscape, xFrac, yFrac ->
                            shutterbeamModule.updateSettings {
                                if (isLandscape) {
                                    it.copy(landscapeTapXFrac = xFrac, landscapeTapYFrac = yFrac)
                                } else {
                                    it.copy(portraitTapXFrac = xFrac, portraitTapYFrac = yFrac)
                                }
                            }
                        }
                    }
                },
                onCalibrateFlip = {
                    val a11y = RxShutterAccessibilityService.instance
                    if (a11y != null) {
                        shutterbeamModule.testLaunchCamera()
                        a11y.showCalibrationOverlay(
                            bannerText = "Tap the camera's Flip (front/back) button to save coordinates",
                            showShutterReticle = false,
                        ) { isLandscape, xFrac, yFrac ->
                            shutterbeamModule.updateSettings {
                                if (isLandscape) {
                                    it.copy(switchLandscapeTapXFrac = xFrac, switchLandscapeTapYFrac = yFrac)
                                } else {
                                    it.copy(switchPortraitTapXFrac = xFrac, switchPortraitTapYFrac = yFrac)
                                }
                            }
                        }
                    }
                },
                onPresetChange = { preset ->
                    shutterbeamModule.updateSettings { it.copy(preset = preset) }
                },
                onCropChange = { top, bottom ->
                    shutterbeamModule.updateSettings {
                        it.copy(cropTopFrac = top, cropBottomFrac = bottom)
                    }
                },
                onToggleKeepBacklight = { keepOn ->
                    shutterbeamModule.updateSettings { it.copy(keepBacklightOn = keepOn) }
                },
                onToggleAutoPromptHighFps = { autoPrompt ->
                    shutterbeamModule.updateSettings { it.copy(autoPromptHighFps = autoPrompt) }
                },
                onToggleHighFps = {
                    if (projectionRunning) {
                        ShutterbeamMediaProjectionService.stop(context)
                    } else {
                        val mpm = context.getSystemService(MediaProjectionManager::class.java)
                        if (mpm != null) {
                            projectionLauncher.launch(mpm.createScreenCaptureIntent())
                        }
                    }
                },
            )
        }

        CoreRoute.LAUNCHPAD -> {
            LaunchpadScreen(
                summary = launchpadSummary,
                state = launchpadState,
                connectedWatch = connectedWatches.firstOrNull(),
                onBack = { currentRoute = CoreRoute.DASHBOARD },
                onToggleEnabled = { enabled -> launchpadModule.setEnabled(enabled) },
                onAccentColorChange = { c8 -> launchpadModule.setAccentColor(c8) },
                onLaunchDelayChange = { ms -> launchpadModule.setLaunchDelayMs(ms) },
                onIconSizeChange = { pct -> launchpadModule.setIconSizePct(pct) },
                onUpdateSlot = { idx, slot, source, author, isWatchface, iconUrl ->
                    launchpadModule.updateSlot(idx, slot, source, author, isWatchface, iconUrl)
                },
                onUpdateCategoryName = { row, name -> launchpadModule.updateCategoryName(row, name) },
                onClearSlot = { idx -> launchpadModule.clearSlot(idx) },
                onResetDefaults = { launchpadModule.resetDefaults() },
                onPushConfig = { scope.launch { launchpadModule.pushConfigToWatch() } },
                onLaunchWatchapp = { scope.launch { launchpadModule.launchWatchapp() } },
                onTestLaunchSlot = { idx -> scope.launch { launchpadModule.testLaunchSlot(idx) } },
                onTestLaunchUuid = { name, uuid -> scope.launch { launchpadModule.testLaunchUuid(name, uuid) } },
                onCaptureActiveApp = { watch -> launchpadModule.captureOpenWatchapp(watch) },
                onClearCapturedApp = { launchpadModule.clearCapturedApp() },
                onSetLearnMode = { active -> launchpadModule.setLearnModeActive(active) },
                onResolveApps = { launchpadModule.resolvePendingApps() },
                onImportPbwUris = { uris, fillDialog -> launchpadModule.importPbwUris(uris, fillDialog) },
                onClearImportedApp = { launchpadModule.clearImportedApp() },
                onRemoveSavedApp = { uuid -> launchpadModule.removeSavedApp(uuid) },
                onStoreQueryChange = { q -> launchpadModule.searchStore(q) },
                onClearStoreSearch = { launchpadModule.clearStoreSearch() },
            )
        }

        CoreRoute.HEALTHLOG -> {
            HealthLogScreen(
                summary = healthLogSummary,
                state = healthLogState,
                onBack = { currentRoute = CoreRoute.DASHBOARD },
                onToggleEnabled = { enabled -> healthLogModule.setEnabled(enabled) },
                onAccentColorChange = { c8 -> healthLogModule.setAccentColor(c8) },
                onWindowHoursChange = { hrs -> healthLogModule.setDefaultWindowHours(hrs) },
                onSensitivityChange = { lvl -> healthLogModule.setSensitivity(lvl) },
                onRestingHrOverrideChange = { bpm -> healthLogModule.setRestingHrOverride(bpm) },
                onBaselineRmssdOverrideChange = { ms -> healthLogModule.setBaselineRmssdOverride(ms) },
                onToggleBgWorker = { enabled -> healthLogModule.setBgWorkerEnabled(enabled) },
                onCooldownChange = { mins -> healthLogModule.setHrvScanCooldownMin(mins) },
                onPushConfig = { scope.launch { healthLogModule.pushConfigToWatch() } },
                onLaunchWatchapp = { scope.launch { healthLogModule.launchWatchapp() } },
            )
        }

        CoreRoute.FOODVISOR -> {
            FoodvisorScreen(
                summary = foodvisorSummary,
                state = foodvisorState,
                module = foodvisorModule,
                onBack = { currentRoute = CoreRoute.DASHBOARD },
                onOpenAccessibility = {
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                },
            )
        }

        CoreRoute.OBELISK -> {
            ObeliskScreen(
                summary = obeliskSummary,
                state = obeliskState,
                onBack = { currentRoute = CoreRoute.DASHBOARD },
                onUpdateSettings = { tx -> obeliskModule.updateSettings(tx) },
                onLaunchWatchapp = { scope.launch { obeliskModule.launchWatchapp() } },
                onPrewarmContext = { obeliskModule.refreshStatusAndPrewarm() },
                onSubmitPrompt = { q -> obeliskModule.submitPhonePrompt(q) },
                onClearHistory = { obeliskModule.clearHistory() },
                onRequestWriteCalendar = { writeCalendarPermLauncher.launch(Manifest.permission.WRITE_CALENDAR) },
                onRequestSmsPerm = { smsPermLauncher.launch(Manifest.permission.READ_SMS) },
                onRequestContactsPerm = { contactsPermLauncher.launch(Manifest.permission.READ_CONTACTS) },
            )
        }

        CoreRoute.WATCH_CONNECTION -> {
            WatchConnectionScreen(
                watches = connectedWatches,
                modules = modules,
                bridgeEnabled = bridgeEnabled,
                bridgeUrl = bridgeUrlInput,
                bridgeWatchName = bridgeWatchName,
                bridgeError = bridgeError,
                bleThrottleBps = bleThrottleBps,
                watchdogState = watchdogState,
                onBack = { currentRoute = CoreRoute.DASHBOARD },
                onBridgeUrlChange = {
                    bridgeUrlInput = it
                    bridgeClient.setBridgeUrl(it)
                },
                onToggleBridge = { enabled ->
                    bridgeClient.setEnabled(enabled, bridgeUrlInput)
                },
                onBleThrottleChange = { bps ->
                    shutterbeamModule.updateSettings { it.copy(bleThrottleBytesPerSec = bps) }
                    bridgeClient.setBleThrottleBytesPerSec(bps)
                },
                onToggleWatchdog = { enabled ->
                    if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.POST_NOTIFICATIONS,
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    watchdogManager.updateConfig { it.copy(enabled = enabled) }
                },
                onUpdateWatchdogConfig = { transform -> watchdogManager.updateConfig(transform) },
                onTestSilentWake = { watchdogManager.triggerManualSilentWake() },
                onWakePebbleNow = { watchdogManager.triggerManualFullWake() },
                onClearWatchdogHistory = { watchdogManager.clearHistory() },
                onRequestBluetoothPerm = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        bluetoothPermLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                    }
                },
                onRequestCoreBattery = { BackgroundReliabilityHelper.requestIgnoreBatteryOptimizations(context) },
                onOpenPebbleBattery = { pkg -> BackgroundReliabilityHelper.openXiaomiBatterySettings(context, pkg) },
                onOpenXiaomiAutostart = { BackgroundReliabilityHelper.openXiaomiAutostartSettings(context) },
                onOpenXiaomiOtherPerms = { BackgroundReliabilityHelper.openXiaomiOtherPermissions(context) },
                onOpenOverlayPerm = { BackgroundReliabilityHelper.openOverlayPermissionSettings(context) },
                onOpenNotificationAccess = { BackgroundReliabilityHelper.openNotificationListenerSettings(context) },
                onOpenAccessibilitySettings = { BackgroundReliabilityHelper.openAccessibilitySettings(context) },
                onOpenPebbleAppInfo = { pkg -> BackgroundReliabilityHelper.openAppDetails(context, pkg) },
            )
        }

        CoreRoute.BACKGROUND_SETTINGS -> {
            BackgroundSettingsScreen(
                batteryUnrestricted = batteryUnrestricted,
                keepAliveEnabled = uiState.preferences.keepAliveServiceEnabled,
                watchdogState = watchdogState,
                onBack = { currentRoute = CoreRoute.DASHBOARD },
                onToggleKeepAlive = { enabled ->
                    repository.setKeepAliveServiceEnabled(enabled)
                    if (enabled) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.POST_NOTIFICATIONS,
                            ) != PackageManager.PERMISSION_GRANTED
                        ) {
                            notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                        KeepSyncForegroundService.startAlwaysOn(context)
                    } else if (!watchdogState.config.enabled) {
                        KeepSyncForegroundService.stop(context)
                    }
                },
                onOpenWatchConnection = { currentRoute = CoreRoute.WATCH_CONNECTION },
                onRequestBatteryExemption = {
                    BackgroundReliabilityHelper.requestIgnoreBatteryOptimizations(context)
                },
                onOpenXiaomiAutostart = { BackgroundReliabilityHelper.openXiaomiAutostartSettings(context) },
                onOpenAppSettings = { BackgroundReliabilityHelper.openAppDetails(context) },
            )
        }

        CoreRoute.UPDATES -> {
            SoftwareUpdatesScreen(
                state = updateState,
                onBack = { currentRoute = CoreRoute.DASHBOARD },
                onCheckNow = {
                    scope.launch { updateManager.checkForUpdates(silent = false) }
                },
                onSelectBranch = { branch ->
                    scope.launch { updateManager.setBranch(branch) }
                },
                onSetDeveloperMode = { enabled ->
                    updateManager.setDeveloperModeEnabled(enabled)
                    scope.launch { updateManager.checkForUpdates(silent = false) }
                },
                onToggleAutoCheck = { enabled -> updateManager.setAutoCheckEnabled(enabled) },
                onInstallCoreUpdate = {
                    scope.launch { updateManager.downloadAndInstallCoreUpdate(context) }
                },
                onOpenUnknownSourcesSettings = { updateManager.openUnknownSourcesSettings(context) },
                onInstallWatchapp = { watchapp ->
                    scope.launch { updateManager.downloadAndInstallWatchapp(context, watchapp) }
                },
                onInstallCompanionApp = { appArt ->
                    scope.launch { updateManager.downloadAndInstallCompanionApp(context, appArt) }
                },
                onMarkWatchappInstalled = { watchapp ->
                    updateManager.markWatchappInstalled(watchapp)
                },
            )
        }

        CoreRoute.CLAIRVOYANCE -> {
            ClairvoyanceScreen(
                summary = clairvoyanceSummary,
                state = clairvoyanceState,
                onBack = { currentRoute = CoreRoute.DASHBOARD },
                onToggleEnabled = { enabled ->
                    clairvoyanceModule.updateSettings { it.copy(enabled = enabled) }
                },
                onLaunchWatch = {
                    scope.launch { clairvoyanceModule.launchWatchapp() }
                },
                onRefreshNow = {
                    clairvoyanceModule.triggerManualRefresh()
                },
                onRequestLocationPermission = {
                    locationPermLauncher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION,
                        ),
                    )
                },
                onHeadingModeChange = { mode ->
                    clairvoyanceModule.updateSettings { it.copy(headingMode = mode) }
                },
                onToggleKeepBacklight = { keepOn ->
                    clairvoyanceModule.updateSettings { it.copy(keepBacklightOn = keepOn) }
                },
                onMaxPoisChange = { count ->
                    clairvoyanceModule.updateSettings { it.copy(maxPois = count.coerceIn(6, 64)) }
                },
                onOpenNavAccessSettings = {
                    context.startActivity(
                        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        },
                    )
                },
                onOpenAccessibilitySettings = {
                    context.startActivity(
                        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        },
                    )
                },
                onClearDestination = {
                    clairvoyanceModule.clearDestination()
                },
                onMovePriority = { idx, delta ->
                    clairvoyanceModule.movePriority(idx, delta)
                },
                onResetPriorities = {
                    clairvoyanceModule.resetPriorityOrder()
                },
                onRequestBluetoothPermission = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        bluetoothPermLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                    } else {
                        clairvoyanceModule.refreshStateFromPrefs()
                    }
                },
                onRequestBgLocationPermission = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        bgLocationPermLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                    } else {
                        clairvoyanceModule.refreshStateFromPrefs()
                    }
                },
                onRefreshBluetoothDevices = {
                    clairvoyanceModule.refreshPairedDevices()
                },
                onSelectParkingBluetooth = { dev ->
                    clairvoyanceModule.selectParkingBluetoothDevice(dev)
                },
                onSaveParkingNow = {
                    clairvoyanceModule.saveCurrentLocationAsParking()
                },
                onClearSavedParking = {
                    clairvoyanceModule.clearSavedParking()
                },
            )
        }

        CoreRoute.QUESTLOG -> {
            QuestLogScreen(
                summary = questLogSummary,
                state = questLogState,
                onBack = { currentRoute = CoreRoute.DASHBOARD },
                onToggleEnabled = { enabled ->
                    questLogModule.updateSettings { it.copy(enabled = enabled) }
                },
                onLaunchWatch = { scope.launch { questLogModule.launchWatchapp() } },
                onSyncNow = { questLogModule.triggerSyncNow() },
                onRequestCalendarPermission = {
                    calendarPermLauncher.launch(Manifest.permission.READ_CALENDAR)
                },
                onToggleSource = { cal, tod, tick, gtasks ->
                    questLogModule.updateSettings { cur ->
                        cur.copy(
                            calendarEnabled = cal ?: cur.calendarEnabled,
                            todoistEnabled = tod ?: cur.todoistEnabled,
                            ticktickEnabled = tick ?: cur.ticktickEnabled,
                            googleTasksEnabled = gtasks ?: cur.googleTasksEnabled,
                        )
                    }
                },
                onSaveSourceToken = { key, tok ->
                    questLogModule.saveSourceToken(key, tok)
                },
                onSetHomeLocation = { label, lat, lon ->
                    questLogModule.setHomeLocation(label, lat, lon)
                },
                onSetHomeFromGps = { questLogModule.setHomeFromCurrentGps() },
                onAddManualQuest = { title -> questLogModule.addManualQuest(title) },
                onActivateQuest = { q -> questLogModule.activateQuestFromPhone(q, launchWatchClairvoyance = true) },
                onOpenAssignLocation = { q -> questLogModule.openAssignLocationForQuest(q) },
                onDismissAssignLocation = { questLogModule.dismissAssignLocationPrompt() },
                onAssignLocation = { q, loc, learn -> questLogModule.assignLocationToQuest(q, loc, learn) },
                onRemoveLearnedRule = { key -> questLogModule.removeLearnedRule(key) },
                onAutoResolveLocations = { questLogModule.autoResolveLocationsNow() },
                onFindLocationWithAi = { q -> questLogModule.findLocationForQuestWithAi(q) },
                onToggleSmsContext = { enabled ->
                    if (enabled && !DeviceContextReader.hasSmsPermission(context)) {
                        smsPermLauncher.launch(Manifest.permission.READ_SMS)
                    } else {
                        questLogModule.updateSettings { it.copy(smsContextEnabled = enabled) }
                    }
                },
                onToggleContactsContext = { enabled ->
                    if (enabled && !DeviceContextReader.hasContactsPermission(context)) {
                        contactsPermLauncher.launch(Manifest.permission.READ_CONTACTS)
                    } else {
                        questLogModule.updateSettings { it.copy(contactsContextEnabled = enabled) }
                    }
                },
                onSuggestQuests = { questLogModule.suggestQuestsNow() },
                onAcceptRecommendation = { rec -> questLogModule.acceptRecommendedQuest(rec) },
                onDismissRecommendation = { rec -> questLogModule.dismissRecommendedQuest(rec) },
                onClearAllQuests = { questLogModule.clearAllQuests() },
                onDeleteQuest = { q -> questLogModule.deleteQuestFromPhone(q) },
                onSubmitLocationPrompt = { prompt, ans -> questLogModule.submitLocationPromptAnswer(prompt, ans) },
                onDismissLocationPrompt = { useHome -> questLogModule.dismissLocationPrompt(useHome) },
                onRemovePreferredPlace = { cat -> questLogModule.removePreferredCategoryPlace(cat) },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RxCoreTopBar(
    title: String,
    subtitle: String? = null,
    showBack: Boolean = false,
    onBack: () -> Unit = {},
    leadingLogo: Boolean = false,
    actions: @Composable () -> Unit = {},
) {
    Column {
        TopAppBar(
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = RxCharcoal,
                titleContentColor = RxTextPrimary,
                navigationIconContentColor = RxTextPrimary,
                actionIconContentColor = RxTextPrimary,
            ),
            navigationIcon = {
                if (showBack) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (leadingLogo) {
                        Image(
                            painter = painterResource(R.drawable.rx_logo),
                            contentDescription = "RxDev Logo",
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(8.dp)),
                        )
                        Spacer(Modifier.width(12.dp))
                    }
                    Column {
                        Text(
                            text = title,
                            fontWeight = FontWeight.Bold,
                            style = if (title.length > 18) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!subtitle.isNullOrBlank()) {
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = RxTextSecondary,
                                maxLines = 1,
                            )
                        }
                    }
                }
            },
            actions = { actions() },
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.dp)
                .background(RxRed),
        )
    }
}

@Composable
private fun RxCard(
    modifier: Modifier = Modifier,
    containerColor: Color = RxCharcoal,
    borderColor: Color = RxBorder,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        border = BorderStroke(1.dp, borderColor),
    ) {
        content()
    }
}

@Composable
private fun StatusPill(
    label: String,
    textColor: Color,
    containerColor: Color,
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = containerColor,
    ) {
        Text(
            text = label,
            color = textColor,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        color = RxRedBright,
        modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
    )
}

@Composable
private fun DashboardScreen(
    modules: List<PebbleModuleSummary>,
    activeSessionCount: Int,
    connectedWatches: List<ConnectedWatch>,
    bridgeWatchName: String?,
    batteryUnrestricted: Boolean,
    watchdogState: PebbleWatchdogUiState,
    updateState: UpdateUiState,
    keepSignedIn: Boolean,
    keepEmail: String?,
    keepSyncing: Boolean,
    keepLastError: String?,
    questLogState: QuestLogUiState,
    onGoogleSignIn: () -> Unit,
    onGrantCalendar: () -> Unit,
    onSaveGeminiKey: (String?) -> Unit,
    onSaveGoogleApiToken: (String?) -> Unit,
    onOpenModule: (PebbleModuleSummary) -> Unit,
    onOpenWatchConnection: () -> Unit,
    onOpenBackgroundSettings: () -> Unit,
    onOpenUpdates: () -> Unit,
    onDisableDeveloperMode: () -> Unit,
) {
    val context = LocalContext.current
    var googleHubExpanded by remember { mutableStateOf(false) }
    var geminiInput by remember { mutableStateOf("") }
    var googleTokenInput by remember { mutableStateOf("") }
    var syncStatusNote by remember { mutableStateOf<String?>(null) }
    val visibleModules = if (updateState.developerModeEnabled) {
        modules
    } else {
        modules.filter { it.id in PUBLIC_MODULE_IDS }
    }
    val liveModulesCount = visibleModules.count { !it.isPlaceholder && it.isEnabled }
    val baseWatchSummary = when {
        bridgeWatchName != null -> bridgeWatchName
        connectedWatches.isNotEmpty() -> connectedWatches.joinToString { "${it.name} (${it.platform})" }
        else -> "No Pebble connected"
    }
    val watchSummary = if (watchdogState.config.enabled) {
        "$baseWatchSummary • Watchdog active"
    } else {
        baseWatchSummary
    }
    val watchOnline = bridgeWatchName != null || connectedWatches.isNotEmpty()

    Scaffold(
        containerColor = RxBgDark,
        topBar = {
            RxCoreTopBar(
                title = if (updateState.developerModeEnabled) "RxDev Core Developer Mode" else "RxDev Core",
                subtitle = if (updateState.developerModeEnabled) "Developer Controls · All Apps & Dev Builds" else "Android & Pebble Control Center",
                leadingLogo = true,
                actions = {
                    Box(modifier = Modifier.padding(end = 12.dp)) {
                        StatusPill(
                            label = if (watchOnline) "Watch Ready" else "Offline",
                            textColor = if (watchOnline) RxActiveGreen else RxTextSecondary,
                            containerColor = if (watchOnline) RxActiveGreenBg else RxCharcoalElevated,
                        )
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

            if (updateState.developerModeEnabled) item {
                RxCard(borderColor = RxAmber) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Developer Mode Active",
                                fontWeight = FontWeight.Bold,
                                color = RxAmber,
                            )
                            Text(
                                text = "Hidden apps & dev branch unlocked",
                                style = MaterialTheme.typography.bodySmall,
                                color = RxTextSecondary,
                            )
                        }
                        OutlinedButton(
                            onClick = onDisableDeveloperMode,
                            border = BorderStroke(1.dp, RxAmber),
                        ) {
                            Text(
                                text = "Exit Dev Mode",
                                color = RxAmber,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            // Core status overview card
            item {
                RxCard(borderColor = RxRedDeep) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(RxRedContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Watch,
                                contentDescription = null,
                                tint = RxRedBright,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = watchSummary,
                                fontWeight = FontWeight.Bold,
                                color = RxTextPrimary,
                            )
                            Text(
                                text = buildString {
                                    append("$liveModulesCount active module(s)")
                                    if (activeSessionCount > 0) {
                                        append(" · $activeSessionCount open on watch")
                                    } else {
                                        append(" · v${updateState.installedCoreVersionName}")
                                    }
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = RxTextSecondary,
                            )
                        }
                    }
                }
            }

            // Push saved keys, home location & Maps nav state to standalone apps (Developer Mode)
            if (updateState.developerModeEnabled) item {
                RxCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = {
                                val app = context.applicationContext as KeepebbleApplication
                                val res = RxDevSettingsPusher.syncToClairvoyanceDetailed(
                                    context = context,
                                    credentialStore = app.credentialStore,
                                    questLogPrefs = app.questLogPreferences,
                                    clairvoyancePrefs = app.clairvoyancePreferences,
                                )
                                syncStatusNote = when {
                                    !res.installed -> "Clairvoyance app is not installed."
                                    !res.signatureOk -> "Signature mismatch: reinstall matching builds of both apps."
                                    res.keyLabels.isNotEmpty() ->
                                        "Synced ${res.keyLabels.size} key(s) (${res.keyLabels.joinToString(", ")}) & settings to Clairvoyance."
                                    else -> "Synced settings to Clairvoyance (0 keys stored in RxDev Core)."
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = RxRed, contentColor = Color.White),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Sync settings to Clairvoyance", fontWeight = FontWeight.Bold)
                        }
                        syncStatusNote?.let { note ->
                            Text(
                                text = note,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (note.startsWith("Synced")) RxActiveGreen else RxTextSecondary,
                            )
                        }
                    }
                }
            }

            // Unified Google & Gemini Hub across all RxDev apps (Developer Mode)
            if (updateState.developerModeEnabled) item {
                val connectedCount = listOf(
                    keepSignedIn,
                    questLogState.hasCalendarPermission,
                    questLogState.hasGoogleTasksToken,
                    questLogState.hasGeminiKey,
                ).count { it }
                RxCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { googleHubExpanded = !googleHubExpanded },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Google & Gemini Hub",
                                    fontWeight = FontWeight.Bold,
                                    color = RxTextPrimary,
                                )
                                Text(
                                    text = when {
                                        keepSyncing -> "Signing in to Google Keep..."
                                        !keepLastError.isNullOrBlank() && !googleHubExpanded -> "Keep sign-in error — tap to view"
                                        else -> "$connectedCount/4 connected (Keep · Calendar · Tasks/Gmail · Gemini)"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = when {
                                        keepSyncing -> RxAmber
                                        !keepLastError.isNullOrBlank() && !googleHubExpanded -> RxErrorRed
                                        connectedCount == 4 -> Color(0xFF66BB6A)
                                        else -> RxTextSecondary
                                    },
                                )
                            }
                            Icon(
                                imageVector = if (googleHubExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                contentDescription = "Expand Google & Gemini Hub",
                                tint = RxTextSecondary,
                            )
                        }

                        if (googleHubExpanded) {
                            HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp), color = RxBorder)

                            // 1. Google Account (Keep)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Google Keep Account", fontWeight = FontWeight.SemiBold, color = RxTextPrimary)
                                    Text(
                                        text = when {
                                            keepSyncing -> "Signing in & syncing..."
                                            keepSignedIn -> "Signed in: ${keepEmail ?: "Connected"}"
                                            else -> "Not signed in"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = when {
                                            keepSyncing -> RxAmber
                                            keepSignedIn -> Color(0xFF66BB6A)
                                            else -> RxTextSecondary
                                        },
                                    )
                                }
                                OutlinedButton(
                                    onClick = onGoogleSignIn,
                                    enabled = !keepSyncing,
                                ) {
                                    Text(
                                        when {
                                            keepSyncing -> "Signing in..."
                                            keepSignedIn -> "Switch"
                                            else -> "Sign In"
                                        },
                                    )
                                }
                            }
                            if (!keepLastError.isNullOrBlank()) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = keepLastError,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = RxErrorRed,
                                )
                            }

                            Spacer(Modifier.height(8.dp))

                            // 2. Calendar
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Google Calendar", fontWeight = FontWeight.SemiBold, color = RxTextPrimary)
                                    Text(
                                        text = if (questLogState.hasCalendarPermission) "Granted (automatic)" else "Tap to grant calendar access",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (questLogState.hasCalendarPermission) Color(0xFF66BB6A) else RxTextSecondary,
                                    )
                                }
                                if (!questLogState.hasCalendarPermission) {
                                    Button(
                                        onClick = onGrantCalendar,
                                        colors = ButtonDefaults.buttonColors(containerColor = RxRed, contentColor = Color.White),
                                    ) {
                                        Text("Grant")
                                    }
                                }
                            }

                            Spacer(Modifier.height(8.dp))

                            // 3. Gemini AI (1 key for all apps)
                            Text("Gemini AI Key", fontWeight = FontWeight.SemiBold, color = RxTextPrimary)
                            Text(
                                text = if (questLogState.hasGeminiKey) "Connected (auto-locating quests)" else "Free 30-second key from Google AI Studio",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (questLogState.hasGeminiKey) Color(0xFF66BB6A) else RxTextSecondary,
                            )
                            Spacer(Modifier.height(4.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(
                                    value = geminiInput,
                                    onValueChange = { geminiInput = it },
                                    label = { Text(if (questLogState.hasGeminiKey) "Replace Gemini key" else "Paste AIza... key") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(Modifier.width(6.dp))
                                TextButton(
                                    onClick = {
                                        runCatching {
                                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey")))
                                        }
                                    },
                                ) {
                                    Text("Get Key")
                                }
                                Button(
                                    enabled = geminiInput.isNotBlank(),
                                    onClick = {
                                        onSaveGeminiKey(geminiInput.trim())
                                        geminiInput = ""
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = RxRed, contentColor = Color.White),
                                ) {
                                    Text("Save")
                                }
                            }

                            Spacer(Modifier.height(8.dp))

                            // 4. Combined Google Tasks + Gmail OAuth Token
                            Text("Google Tasks + Gmail (1 Token)", fontWeight = FontWeight.SemiBold, color = RxTextPrimary)
                            Text(
                                text = if (questLogState.hasGoogleTasksToken) "Connected (shared by Tasks & Gmail)" else "1 OAuth token powers both Tasks & Gmail",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (questLogState.hasGoogleTasksToken) Color(0xFF66BB6A) else RxTextSecondary,
                            )
                            Spacer(Modifier.height(4.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(
                                    value = googleTokenInput,
                                    onValueChange = { googleTokenInput = it },
                                    label = { Text(if (questLogState.hasGoogleTasksToken) "Replace OAuth token" else "Paste OAuth token") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(Modifier.width(6.dp))
                                TextButton(
                                    onClick = {
                                        runCatching {
                                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://developers.google.com/oauthplayground")))
                                        }
                                    },
                                ) {
                                    Text("Get Token")
                                }
                                Button(
                                    enabled = googleTokenInput.isNotBlank(),
                                    onClick = {
                                        onSaveGoogleApiToken(googleTokenInput.trim())
                                        googleTokenInput = ""
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = RxRed, contentColor = Color.White),
                                ) {
                                    Text("Save")
                                }
                            }
                        }
                    }
                }
            }

            item { SectionHeader("PEBBLE APPS") }

            items(visibleModules, key = { it.id }) { summary ->
                ModuleMenuCard(
                    summary = summary,
                    onClick = { if (!summary.isPlaceholder) onOpenModule(summary) },
                )
            }

            item { SectionHeader("CORE SYSTEM") }

            item {
                SystemMenuCard(
                    icon = Icons.Default.Watch,
                    title = "Watch Connection",
                    subtitle = watchSummary,
                    badgeLabel = if (watchOnline) "Connected" else "Setup",
                    badgeTextColor = if (watchOnline) RxActiveGreen else RxTextSecondary,
                    badgeBgColor = if (watchOnline) RxActiveGreenBg else RxCharcoalElevated,
                    onClick = onOpenWatchConnection,
                )
            }

            item {
                SystemMenuCard(
                    icon = Icons.Default.Settings,
                    title = "Background Sync & Battery",
                    subtitle = "Hourly sync + OS background reliability",
                    badgeLabel = if (batteryUnrestricted) "Ready" else "Restricted",
                    badgeTextColor = if (batteryUnrestricted) RxActiveGreen else RxErrorRed,
                    badgeBgColor = if (batteryUnrestricted) RxActiveGreenBg else RxRedContainer,
                    onClick = onOpenBackgroundSettings,
                )
            }

            item {
                val updatesCount = updateState.totalAvailableUpdates
                val badgeLabel = when {
                    updateState.checking -> "Checking..."
                    updatesCount > 0 -> "$updatesCount Update(s)"
                    updateState.manifest != null -> "Up to date"
                    else -> "v${updateState.installedCoreVersionName}"
                }
                val (badgeTextColor, badgeBgColor) = when {
                    updatesCount > 0 -> RxErrorRed to RxRedContainer
                    updateState.manifest != null && !updateState.checking -> RxActiveGreen to RxActiveGreenBg
                    else -> RxTextSecondary to RxCharcoalElevated
                }
                SystemMenuCard(
                    icon = Icons.Default.SystemUpdate,
                    title = "Software Updates",
                    subtitle = "GitHub auto-updater (Core + Pebble apps)",
                    badgeLabel = badgeLabel,
                    badgeTextColor = badgeTextColor,
                    badgeBgColor = badgeBgColor,
                    onClick = onOpenUpdates,
                )
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun ModuleMenuCard(
    summary: PebbleModuleSummary,
    onClick: () -> Unit,
) {
    val (pillTextColor, pillBgColor) = when (summary.status) {
        ModuleStatus.ACTIVE -> RxActiveGreen to RxActiveGreenBg
        ModuleStatus.SYNCING -> RxAmber to RxAmberBg
        ModuleStatus.SETUP_REQUIRED -> RxRedBright to RxRedContainer
        ModuleStatus.PAUSED -> RxTextSecondary to RxCharcoalElevated
        ModuleStatus.COMING_SOON -> RxTextSecondary to RxCharcoalElevated
    }

    val container = if (summary.isPlaceholder) RxBgDark else RxCharcoal
    val cardModifier = if (summary.isPlaceholder) {
        Modifier
    } else {
        Modifier.clickable(onClick = onClick)
    }

    RxCard(
        containerColor = container,
        borderColor = if (summary.status == ModuleStatus.ACTIVE) RxRedDeep else RxBorder,
    ) {
        Row(
            modifier = cardModifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (summary.isPlaceholder) RxCharcoal else RxRedContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = when (summary.id) {
                        KeepebbleModule.MODULE_ID -> Icons.Default.Lightbulb
                        ShutterbeamModule.MODULE_ID -> Icons.Default.CameraAlt
                        HealthLogModule.MODULE_ID -> Icons.Default.Favorite
                        FoodvisorModule.MODULE_ID -> Icons.Default.Restaurant
                        ObeliskModule.MODULE_ID -> Icons.Default.AutoAwesome
                        ClairvoyanceModule.MODULE_ID -> Icons.Default.Explore
                        QuestLogModule.MODULE_ID -> Icons.Default.FormatListBulleted
                        else -> Icons.Default.Extension
                    },
                    contentDescription = null,
                    tint = if (summary.isPlaceholder) RxTextSecondary else RxRedBright,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${summary.name}: ${summary.statusLabel}",
                    fontWeight = FontWeight.Bold,
                    color = if (summary.isPlaceholder) RxTextSecondary else RxTextPrimary,
                )
                Text(
                    text = summary.detailMetric ?: summary.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = RxTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            StatusPill(
                label = summary.statusLabel,
                textColor = pillTextColor,
                containerColor = pillBgColor,
            )
            if (!summary.isPlaceholder) {
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = "Open ${summary.name}",
                    tint = RxTextSecondary,
                )
            }
        }
    }
}

@Composable
private fun SystemMenuCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    badgeLabel: String,
    badgeTextColor: Color,
    badgeBgColor: Color,
    onClick: () -> Unit,
) {
    RxCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(RxCharcoalElevated),
                contentAlignment = Alignment.Center,
            ) {
                Icon(imageVector = icon, contentDescription = null, tint = RxRedBright)
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, fontWeight = FontWeight.SemiBold, color = RxTextPrimary)
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = RxTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            StatusPill(label = badgeLabel, textColor = badgeTextColor, containerColor = badgeBgColor)
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = title,
                tint = RxTextSecondary,
            )
        }
    }
}

@Composable
private fun KeepebbleModuleScreen(
    summary: PebbleModuleSummary?,
    uiState: KeepUiState,
    activeChecklist: KeepChecklist?,
    canPush: Boolean,
    statusNote: String?,
    emailInput: String,
    masterTokenInput: String,
    showAdvancedToken: Boolean,
    newItemText: String,
    onBack: () -> Unit,
    onToggleModuleEnabled: (Boolean) -> Unit,
    onLaunchWatch: () -> Unit,
    onPushToWatch: () -> Unit,
    onEmailChange: (String) -> Unit,
    onMasterTokenChange: (String) -> Unit,
    onToggleAdvanced: () -> Unit,
    onStartWebSignIn: () -> Unit,
    onManualTokenSignIn: () -> Unit,
    onSyncNow: () -> Unit,
    onSignOut: () -> Unit,
    onShowCheckedChange: (Boolean) -> Unit,
    onPlacementChange: (NewItemPlacement) -> Unit,
    onSyncIntervalChange: (Int) -> Unit,
    onSetDefaultList: (String) -> Unit,
    onToggleListEnabled: (String, List<String>) -> Unit,
    onNewItemTextChange: (String) -> Unit,
    onAddItem: () -> Unit,
    onToggleItem: (String, Boolean) -> Unit,
    onKittyChanceBpsChange: (Int) -> Unit,
    onScrollSpeedPctChange: (Int) -> Unit,
) {
    Scaffold(
        containerColor = RxBgDark,
        topBar = {
            RxCoreTopBar(
                title = "Keepebble",
                subtitle = summary?.let { "Status: ${it.statusLabel}" },
                showBack = true,
                onBack = onBack,
                actions = {
                    if (uiState.signedIn) {
                        IconButton(onClick = onSyncNow, enabled = !uiState.syncing) {
                            if (uiState.syncing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                    color = RxRedBright,
                                )
                            } else {
                                Icon(Icons.Default.Refresh, contentDescription = "Sync Keep")
                            }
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

            item {
                ModuleActionsCard(
                    moduleEnabled = uiState.preferences.keepebbleModuleEnabled,
                    canPush = canPush,
                    statusNote = statusNote,
                    onToggleModuleEnabled = onToggleModuleEnabled,
                    onLaunchWatch = onLaunchWatch,
                    onPushToWatch = onPushToWatch,
                )
            }

            item {
                AccountCard(
                    uiState = uiState,
                    emailInput = emailInput,
                    onEmailChange = onEmailChange,
                    masterTokenInput = masterTokenInput,
                    onMasterTokenChange = onMasterTokenChange,
                    showAdvancedToken = showAdvancedToken,
                    onToggleAdvanced = onToggleAdvanced,
                    onStartWebSignIn = onStartWebSignIn,
                    onManualTokenSignIn = onManualTokenSignIn,
                    onSyncNow = onSyncNow,
                    onSignOut = onSignOut,
                )
            }

            if (uiState.signedIn) {
                item {
                    WatchSettingsCard(
                        showChecked = uiState.preferences.showCheckedOnWatch,
                        placement = uiState.preferences.newItemPlacement,
                        syncIntervalSeconds = uiState.preferences.syncIntervalSeconds,
                        scrollSpeedPct = uiState.preferences.scrollSpeedPct,
                        onShowCheckedChange = onShowCheckedChange,
                        onPlacementChange = onPlacementChange,
                        onSyncIntervalChange = onSyncIntervalChange,
                        onScrollSpeedPctChange = onScrollSpeedPctChange,
                    )
                }

                item {
                    Text(
                        text = "Your Google Keep Lists",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = RxTextPrimary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    Text(
                        text = "Tap the star for your instant-launch default list. Checked lists appear on your watch.",
                        style = MaterialTheme.typography.bodySmall,
                        color = RxTextSecondary,
                    )
                }

                if (uiState.checklists.isEmpty()) {
                    item {
                        RxCard {
                            Text(
                                text = if (uiState.syncing) "Syncing your Google Keep lists..." else "No checklists found in Google Keep.",
                                color = RxTextSecondary,
                                modifier = Modifier.padding(16.dp),
                            )
                        }
                    }
                } else {
                    items(uiState.checklists, key = { it.id }) { checklist ->
                        val allIds = uiState.checklists.map { it.id }
                        val enabledOnWatch = uiState.preferences.enabledListIds.isEmpty() ||
                            checklist.id in uiState.preferences.enabledListIds
                        val isDefault = activeChecklist?.id == checklist.id

                        ChecklistRowCard(
                            checklist = checklist,
                            isDefault = isDefault,
                            enabledOnWatch = enabledOnWatch,
                            onSetDefault = { onSetDefaultList(checklist.id) },
                            onToggleEnabled = { onToggleListEnabled(checklist.id, allIds) },
                        )
                    }
                }

                if (activeChecklist != null) {
                    item {
                        ActiveListPreviewCard(
                            checklist = activeChecklist,
                            newItemText = newItemText,
                            onNewItemTextChange = onNewItemTextChange,
                            onAddItem = onAddItem,
                            onToggleItem = onToggleItem,
                        )
                    }
                }
            }

            item {
                KittyIntrusionCard(
                    kittyChanceBps = uiState.preferences.kittyChanceBps,
                    onKittyChanceBpsChange = onKittyChanceBpsChange,
                )
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun ShutterbeamScreen(
    summary: PebbleModuleSummary?,
    state: ShutterbeamUiState,
    a11yConnected: Boolean,
    projectionRunning: Boolean,
    onBack: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onLaunchWatch: () -> Unit,
    onTestShutter: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onCameraPackageChange: (String) -> Unit,
    onTestLaunchCamera: () -> Unit,
    onToggleAutoDetect: (Boolean) -> Unit,
    onCalibrateShutter: () -> Unit,
    onCalibrateFlip: () -> Unit,
    onPresetChange: (Int) -> Unit,
    onCropChange: (Float, Float) -> Unit,
    onToggleKeepBacklight: (Boolean) -> Unit,
    onToggleAutoPromptHighFps: (Boolean) -> Unit,
    onToggleHighFps: () -> Unit,
) {
    val settings = state.settings
    val context = LocalContext.current
    val detectedCameraPkg = remember(context) {
        RxShutterAccessibilityService.resolveDefaultCameraPackage(context)
    }
    var cameraPkgInput by remember(settings.cameraPackage) { mutableStateOf(settings.cameraPackage) }
    val presets = remember {
        listOf(
            ShutterbeamProtocol.PRESET_TURBO_GRAY.toInt() to "Turbo",
            ShutterbeamProtocol.PRESET_SMOOTH_COLOR.toInt() to "Smooth",
            ShutterbeamProtocol.PRESET_ADAPTIVE_CRISP.toInt() to "Adaptive",
            ShutterbeamProtocol.PRESET_MAX_DETAIL.toInt() to "Max",
        )
    }

    Scaffold(
        containerColor = RxBgDark,
        topBar = {
            RxCoreTopBar(
                title = "Shutterbeam",
                subtitle = summary?.let { "Status: ${it.statusLabel}" },
                showBack = true,
                onBack = onBack,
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

            item {
                RxCard {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Shutterbeam Watch Link", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                                Text(
                                    text = "${state.captureSourceLabel} · ${"%.1f".format(state.fps)} FPS · ${state.shutterCount} snaps",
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

                        if (!state.lastStatusNote.isNullOrBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Text(state.lastStatusNote, style = MaterialTheme.typography.bodySmall, color = RxAmber)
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
                                onClick = onTestShutter,
                                enabled = settings.enabled,
                                border = BorderStroke(1.dp, RxBorder),
                            ) {
                                Text("Test Shutter")
                            }
                        }
                    }
                }
            }

            item {
                RxCard {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Seamless Capture & Shutter Service", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                                Text(
                                    text = if (a11yConnected) {
                                        "Zero-prompt Accessibility capture + shutter ready"
                                    } else {
                                        "Enable Accessibility so launching on Pebble works automatically"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (a11yConnected) RxActiveGreen else RxAmber,
                                )
                            }
                            StatusPill(
                                label = if (a11yConnected) "Enabled" else "Off",
                                textColor = if (a11yConnected) RxActiveGreen else RxErrorRed,
                                containerColor = if (a11yConnected) RxActiveGreenBg else RxRedContainer,
                            )
                        }

                        if (!a11yConnected) {
                            Spacer(Modifier.height(10.dp))
                            Button(
                                onClick = onOpenAccessibilitySettings,
                                colors = ButtonDefaults.buttonColors(containerColor = RxRed, contentColor = Color.White),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Enable RxDev Shutterbeam Accessibility")
                            }
                        }

                        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = RxBorder)

                        OutlinedTextField(
                            value = cameraPkgInput,
                            onValueChange = {
                                cameraPkgInput = it
                                onCameraPackageChange(it)
                            },
                            label = { Text("Camera Package (blank = Auto)") },
                            placeholder = { Text(detectedCameraPkg ?: "Auto-detect default camera") },
                            supportingText = {
                                Text(
                                    if (cameraPkgInput.isBlank()) {
                                        "Auto-detected: ${detectedCameraPkg ?: "System default camera"}"
                                    } else {
                                        "Custom package override (clear to auto-detect)"
                                    },
                                    color = RxTextSecondary,
                                )
                            },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = onTestLaunchCamera,
                            border = BorderStroke(1.dp, RxBorder),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Test Launch Camera")
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = onCalibrateShutter,
                                enabled = a11yConnected,
                                colors = ButtonDefaults.buttonColors(containerColor = RxRed, contentColor = Color.White),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Calibrate Shutter")
                            }
                            OutlinedButton(
                                onClick = onCalibrateFlip,
                                enabled = a11yConnected,
                                border = BorderStroke(1.dp, RxBorder),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Calibrate Flip")
                            }
                        }

                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Auto-detect camera buttons", color = RxTextPrimary)
                                Text(
                                    "Fallback taps: Shutter (${(settings.portraitTapXFrac * 100).roundToInt()}%, ${(settings.portraitTapYFrac * 100).roundToInt()}%) · Flip (${(settings.switchPortraitTapXFrac * 100).roundToInt()}%, ${(settings.switchPortraitTapYFrac * 100).roundToInt()}%)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = RxTextSecondary,
                                )
                            }
                            Switch(
                                checked = settings.autoDetectShutter,
                                onCheckedChange = onToggleAutoDetect,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = RxRed,
                                ),
                            )
                        }

                        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = RxBorder)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Auto-prompt High-FPS on camera open", color = RxTextPrimary, fontWeight = FontWeight.Medium)
                                Text(
                                    "Prompts when Camera opens; falls back to standard capture if dismissed",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = RxTextSecondary,
                                )
                            }
                            Switch(
                                checked = settings.autoPromptHighFps,
                                onCheckedChange = onToggleAutoPromptHighFps,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = RxRed,
                                ),
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = if (projectionRunning) {
                                "High-FPS Mode armed — stays ready across sessions and pauses automatically when Camera closes."
                            } else {
                                "High-FPS Mode (MediaProjection) captures full 60Hz frames whenever the phone camera is open and stays armed in standby between shots."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (projectionRunning) RxActiveGreen else RxTextSecondary,
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = onToggleHighFps,
                            border = BorderStroke(1.dp, if (projectionRunning) RxActiveGreen else RxBorder),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(if (projectionRunning) "Disarm High-FPS Mode (MediaProjection)" else "Arm High-FPS Mode (MediaProjection)")
                        }
                    }
                }
            }

            item {
                RxCard {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text("Stream Quality & Framing", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                        Spacer(Modifier.height(8.dp))
                        presets.chunked(2).forEach { rowPresets ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                rowPresets.forEach { (id, label) ->
                                    FilterChip(
                                        selected = settings.preset == id,
                                        onClick = { onPresetChange(id) },
                                        label = { Text(label, maxLines = 1) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = RxRed,
                                            selectedLabelColor = Color.White,
                                            containerColor = RxCharcoalElevated,
                                            labelColor = RxTextSecondary,
                                        ),
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.height(10.dp))
                        Text(
                            "Top Bar Crop: ${(settings.cropTopFrac * 100).roundToInt()}%",
                            style = MaterialTheme.typography.bodySmall,
                            color = RxTextSecondary,
                        )
                        Slider(
                            value = settings.cropTopFrac,
                            onValueChange = { top -> onCropChange(top.coerceAtMost(settings.cropBottomFrac - 0.3f), settings.cropBottomFrac) },
                            valueRange = 0f..0.40f,
                            colors = SliderDefaults.colors(thumbColor = RxRedBright, activeTrackColor = RxRed),
                        )
                        Text(
                            "Bottom UI Crop: ${(settings.cropBottomFrac * 100).roundToInt()}%",
                            style = MaterialTheme.typography.bodySmall,
                            color = RxTextSecondary,
                        )
                        Slider(
                            value = settings.cropBottomFrac,
                            onValueChange = { bot -> onCropChange(settings.cropTopFrac, bot.coerceAtLeast(settings.cropTopFrac + 0.3f)) },
                            valueRange = 0.55f..1.0f,
                            colors = SliderDefaults.colors(thumbColor = RxRedBright, activeTrackColor = RxRed),
                        )

                        HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp), color = RxBorder)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Keep watch backlight on", color = RxTextPrimary, fontWeight = FontWeight.Medium)
                                Text(
                                    "Holds Pebble backlight on while camera feed is actively streaming",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = RxTextSecondary,
                                )
                            }
                            Switch(
                                checked = settings.keepBacklightOn,
                                onCheckedChange = onToggleKeepBacklight,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = RxRed,
                                ),
                            )
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun WatchConnectionScreen(
    watches: List<ConnectedWatch>,
    modules: List<PebbleModuleSummary>,
    bridgeEnabled: Boolean,
    bridgeUrl: String,
    bridgeWatchName: String?,
    bridgeError: String?,
    bleThrottleBps: Int,
    watchdogState: PebbleWatchdogUiState,
    onBack: () -> Unit,
    onBridgeUrlChange: (String) -> Unit,
    onToggleBridge: (Boolean) -> Unit,
    onBleThrottleChange: (Int) -> Unit,
    onToggleWatchdog: (Boolean) -> Unit,
    onUpdateWatchdogConfig: ((com.keepebble.core.watchdog.WatchdogConfig) -> com.keepebble.core.watchdog.WatchdogConfig) -> Unit,
    onTestSilentWake: () -> Unit,
    onWakePebbleNow: () -> Unit,
    onClearWatchdogHistory: () -> Unit,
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
    val bleOptions = remember {
        listOf(
            4096 to "4 KB/s",
            8192 to "8 KB/s",
            12288 to "12 KB/s",
            0 to "Max",
        )
    }
    val context = LocalContext.current
    val isDebugBuild = remember(context) {
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }
    var showDevBridge by remember { mutableStateOf(bridgeEnabled) }
    Scaffold(
        containerColor = RxBgDark,
        topBar = {
            RxCoreTopBar(
                title = "Watch Connection",
                subtitle = "RxDev Core Hardware Link",
                showBack = true,
                onBack = onBack,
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

            item {
                RxCard {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Watch, contentDescription = null, tint = RxRedBright)
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Connected Pebble Watch", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                                val subtitle = when {
                                    bridgeWatchName != null -> bridgeWatchName
                                    bridgeEnabled -> bridgeError ?: "Connecting to emulator bridge..."
                                    watches.isEmpty() -> "No watch connected via Pebble app"
                                    else -> watches.joinToString { "${it.name} (${it.platform})" }
                                }
                                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = RxTextSecondary)
                            }
                        }

                        if (isDebugBuild) {
                            HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = RxBorder)

                            TextButton(
                                onClick = { showDevBridge = !showDevBridge },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = if (showDevBridge) "Hide Developer Bridge" else "Developer Bridge (Emulator Testing)",
                                    color = RxTextSecondary,
                                )
                            }

                            if (showDevBridge) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("Pebble Emulator Bridge (Dev)", fontWeight = FontWeight.Medium, color = RxTextPrimary)
                                        Text(
                                            "Connect directly to Docker emery emulator",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = RxTextSecondary,
                                        )
                                    }
                                    Switch(
                                        checked = bridgeEnabled,
                                        onCheckedChange = onToggleBridge,
                                        colors = SwitchDefaults.colors(
                                            checkedThumbColor = Color.White,
                                            checkedTrackColor = RxRed,
                                        ),
                                    )
                                }
                                if (bridgeEnabled) {
                                    Spacer(Modifier.height(8.dp))
                                    OutlinedTextField(
                                        value = bridgeUrl,
                                        onValueChange = onBridgeUrlChange,
                                        label = { Text("Bridge URL") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    Spacer(Modifier.height(10.dp))
                                    Text(
                                        "Simulated BLE Bitrate Cap (matches phone ↔ watch speed)",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = RxTextSecondary,
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        bleOptions.forEach { (bps, label) ->
                                            FilterChip(
                                                selected = bleThrottleBps == bps,
                                                onClick = { onBleThrottleChange(bps) },
                                                label = { Text(label) },
                                                colors = FilterChipDefaults.filterChipColors(
                                                    selectedContainerColor = RxRed,
                                                    selectedLabelColor = Color.White,
                                                    containerColor = RxCharcoalElevated,
                                                    labelColor = RxTextSecondary,
                                                ),
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item {
                PebbleWatchdogSection(
                    state = watchdogState,
                    onToggleEnabled = onToggleWatchdog,
                    onUpdateConfig = onUpdateWatchdogConfig,
                    onTestSilentWake = onTestSilentWake,
                    onWakePebbleNow = onWakePebbleNow,
                    onClearHistory = onClearWatchdogHistory,
                    onRequestBluetoothPerm = onRequestBluetoothPerm,
                    onRequestCoreBattery = onRequestCoreBattery,
                    onOpenPebbleBattery = onOpenPebbleBattery,
                    onOpenXiaomiAutostart = onOpenXiaomiAutostart,
                    onOpenXiaomiOtherPerms = onOpenXiaomiOtherPerms,
                    onOpenOverlayPerm = onOpenOverlayPerm,
                    onOpenNotificationAccess = onOpenNotificationAccess,
                    onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                    onOpenPebbleAppInfo = onOpenPebbleAppInfo,
                )
            }

            item {
                RxCard {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text("Registered Watchapp Routes", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                        Text(
                            "Concurrent AppMessage & lifecycle endpoints active in PebbleCoreRouter",
                            style = MaterialTheme.typography.bodySmall,
                            color = RxTextSecondary,
                        )
                        Spacer(Modifier.height(10.dp))
                        modules.filter { it.watchappUuid != null }.forEach { mod ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(mod.name, fontWeight = FontWeight.SemiBold, color = RxTextPrimary)
                                    Text(
                                        mod.watchappUuid.toString(),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = RxTextSecondary,
                                    )
                                }
                                StatusPill(
                                    label = mod.statusLabel,
                                    textColor = if (mod.isEnabled) RxActiveGreen else RxTextSecondary,
                                    containerColor = if (mod.isEnabled) RxActiveGreenBg else RxCharcoalElevated,
                                )
                            }
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun BackgroundSettingsScreen(
    batteryUnrestricted: Boolean,
    keepAliveEnabled: Boolean,
    watchdogState: PebbleWatchdogUiState,
    onBack: () -> Unit,
    onToggleKeepAlive: (Boolean) -> Unit,
    onOpenWatchConnection: () -> Unit,
    onRequestBatteryExemption: () -> Unit,
    onOpenXiaomiAutostart: () -> Unit,
    onOpenAppSettings: () -> Unit,
) {
    Scaffold(
        containerColor = RxBgDark,
        topBar = {
            RxCoreTopBar(
                title = "Background Sync & Battery",
                subtitle = "Core Reliability Settings",
                showBack = true,
                onBack = onBack,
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

            item {
                RxCard {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Settings, contentDescription = null, tint = RxRedBright)
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Android Battery Status", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                                Text(
                                    text = if (batteryUnrestricted) {
                                        "Battery optimization disabled (Ready)"
                                    } else {
                                        "Battery restricted — Android may delay watch wakeups"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (batteryUnrestricted) RxActiveGreen else RxErrorRed,
                                )
                            }
                        }

                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Refreshes enabled modules roughly once an hour in the background (battery-friendly) and streams live while open on your watch.",
                            style = MaterialTheme.typography.bodySmall,
                            color = RxTextSecondary,
                        )

                        Spacer(Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Keep Core Service Ready", fontWeight = FontWeight.Medium, color = RxTextPrimary)
                                Text(
                                    "Optional silent notification if Android blocks watch wakeups",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = RxTextSecondary,
                                )
                            }
                            Switch(
                                checked = keepAliveEnabled,
                                onCheckedChange = onToggleKeepAlive,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = RxRed,
                                ),
                            )
                        }

                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!batteryUnrestricted) {
                                Button(
                                    onClick = onRequestBatteryExemption,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = RxRed,
                                        contentColor = Color.White,
                                    ),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Disable Battery Optimization")
                                }
                            }
                            OutlinedButton(
                                onClick = onOpenAppSettings,
                                border = BorderStroke(1.dp, RxBorder),
                                modifier = if (batteryUnrestricted) Modifier.fillMaxWidth() else Modifier.weight(1f),
                            ) {
                                Text("App Battery Settings")
                            }
                        }
                    }
                }
            }

            item {
                RxCard {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Pebble Auto-Reconnect Watchdog", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                                Text(
                                    watchdogState.statusHeadline,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (watchdogState.config.enabled) RxActiveGreen else RxTextSecondary,
                                )
                            }
                            TextButton(onClick = onOpenWatchConnection) {
                                Text("Configure", color = RxRedBright)
                            }
                        }
                        if (watchdogState.env.isXiaomiHyperOs) {
                            Spacer(Modifier.height(6.dp))
                            OutlinedButton(
                                onClick = onOpenXiaomiAutostart,
                                border = BorderStroke(1.dp, RxBorder),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Open HyperOS Autostart Settings")
                            }
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun ModuleActionsCard(
    moduleEnabled: Boolean,
    canPush: Boolean,
    statusNote: String?,
    onToggleModuleEnabled: (Boolean) -> Unit,
    onLaunchWatch: () -> Unit,
    onPushToWatch: () -> Unit,
) {
    RxCard {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Keepebble Watch Sync", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                    Text(
                        if (moduleEnabled) "Active module in RxDev Core" else "Watch routing paused",
                        style = MaterialTheme.typography.bodySmall,
                        color = RxTextSecondary,
                    )
                }
                Switch(
                    checked = moduleEnabled,
                    onCheckedChange = onToggleModuleEnabled,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = RxRed,
                    ),
                )
            }

            if (!statusNote.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = statusNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = RxAmber,
                )
            }

            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onLaunchWatch,
                    enabled = moduleEnabled,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = RxRed,
                        contentColor = Color.White,
                    ),
                ) {
                    Text("Open on Watch")
                }
                OutlinedButton(
                    onClick = onPushToWatch,
                    enabled = moduleEnabled && canPush,
                    border = BorderStroke(1.dp, RxBorder),
                ) {
                    Text("Push Lists")
                }
            }
        }
    }
}

@Composable
private fun AccountCard(
    uiState: KeepUiState,
    emailInput: String,
    onEmailChange: (String) -> Unit,
    masterTokenInput: String,
    onMasterTokenChange: (String) -> Unit,
    showAdvancedToken: Boolean,
    onToggleAdvanced: () -> Unit,
    onStartWebSignIn: () -> Unit,
    onManualTokenSignIn: () -> Unit,
    onSyncNow: () -> Unit,
    onSignOut: () -> Unit,
) {
    RxCard {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("Google Keep Account", fontWeight = FontWeight.Bold, color = RxTextPrimary)
            Spacer(Modifier.height(6.dp))

            if (uiState.signedIn) {
                Text(uiState.email ?: "Signed in", style = MaterialTheme.typography.bodyMedium, color = RxTextPrimary)
                if (uiState.preferences.lastSyncEpochMs > 0L) {
                    val formatted = remember(uiState.preferences.lastSyncEpochMs) {
                        DateFormat.getTimeInstance(DateFormat.MEDIUM)
                            .format(Date(uiState.preferences.lastSyncEpochMs))
                    }
                    Text(
                        "Last synced at $formatted",
                        style = MaterialTheme.typography.bodySmall,
                        color = RxTextSecondary,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onSyncNow,
                        enabled = !uiState.syncing,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = RxRed,
                            contentColor = Color.White,
                        ),
                    ) {
                        Text(if (uiState.syncing) "Syncing..." else "Sync Now")
                    }
                    OutlinedButton(
                        onClick = onSignOut,
                        border = BorderStroke(1.dp, RxBorder),
                    ) {
                        Text("Sign Out")
                    }
                }
            } else {
                Text(
                    "Connect directly to Google Keep from your phone (no external server). Tap Sign in with Google below (email is optional to pre-fill).",
                    style = MaterialTheme.typography.bodySmall,
                    color = RxTextSecondary,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = emailInput,
                    onValueChange = onEmailChange,
                    label = { Text("Google email (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = onStartWebSignIn,
                    enabled = !uiState.syncing,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = RxRed,
                        contentColor = Color.White,
                    ),
                ) {
                    Text(if (uiState.syncing) "Signing in..." else "Sign in with Google", fontWeight = FontWeight.Bold)
                }

                TextButton(onClick = onToggleAdvanced) {
                    Text(if (showAdvancedToken) "Hide manual Master Token" else "Advanced: Paste Master Token (aas_et/...)")
                }

                if (showAdvancedToken) {
                    OutlinedTextField(
                        value = masterTokenInput,
                        onValueChange = onMasterTokenChange,
                        label = { Text("Master Token (aas_et/...)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            autoCorrectEnabled = false,
                            keyboardType = KeyboardType.Password,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onManualTokenSignIn,
                        enabled = emailInput.contains("@") && masterTokenInput.isNotBlank() && !uiState.syncing,
                        border = BorderStroke(1.dp, RxBorder),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Connect with Master Token")
                    }
                }
            }

            if (!uiState.lastError.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = uiState.lastError,
                    color = RxErrorRed,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun WatchSettingsCard(
    showChecked: Boolean,
    placement: NewItemPlacement,
    syncIntervalSeconds: Int,
    scrollSpeedPct: Int,
    onShowCheckedChange: (Boolean) -> Unit,
    onPlacementChange: (NewItemPlacement) -> Unit,
    onSyncIntervalChange: (Int) -> Unit,
    onScrollSpeedPctChange: (Int) -> Unit,
) {
    val syncOptions = remember {
        listOf(
            15 to "15s",
            30 to "30s",
            60 to "60s",
            0 to "Off",
        )
    }

    RxCard {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("Watch Behavior", fontWeight = FontWeight.Bold, color = RxTextPrimary)
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Show checked items", color = RxTextPrimary)
                    Text(
                        "Display completed items in a Checked section on watch",
                        style = MaterialTheme.typography.bodySmall,
                        color = RxTextSecondary,
                    )
                }
                Switch(
                    checked = showChecked,
                    onCheckedChange = onShowCheckedChange,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = RxRed,
                    ),
                )
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), color = RxBorder)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Voice-added items go to top", color = RxTextPrimary)
                    Text(
                        if (placement == NewItemPlacement.TOP) "New items appear first" else "New items append at bottom",
                        style = MaterialTheme.typography.bodySmall,
                        color = RxTextSecondary,
                    )
                }
                Switch(
                    checked = placement == NewItemPlacement.TOP,
                    onCheckedChange = { top ->
                        onPlacementChange(if (top) NewItemPlacement.TOP else NewItemPlacement.BOTTOM)
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = RxRed,
                    ),
                )
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), color = RxBorder)
            Text("Watch sync frequency", fontWeight = FontWeight.Medium, color = RxTextPrimary)
            Text(
                "Only runs while Keepebble is open on your watch",
                style = MaterialTheme.typography.bodySmall,
                color = RxTextSecondary,
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                syncOptions.forEach { (sec, label) ->
                    FilterChip(
                        selected = syncIntervalSeconds == sec,
                        onClick = { onSyncIntervalChange(sec) },
                        label = { Text(label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = RxRed,
                            selectedLabelColor = Color.White,
                            containerColor = RxCharcoalElevated,
                            labelColor = RxTextSecondary,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), color = RxBorder)
            var scrollSlider by remember(scrollSpeedPct) { mutableFloatStateOf(scrollSpeedPct.toFloat()) }
            val displayPct = ((scrollSlider / 5f).roundToInt() * 5).coerceIn(
                PebbleProtocol.MIN_SCROLL_SPEED_PCT,
                PebbleProtocol.MAX_SCROLL_SPEED_PCT,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Wrist-shake scroll speed", fontWeight = FontWeight.Medium, color = RxTextPrimary)
                Text(
                    text = "${displayPct}%${if (displayPct == 100) " (Default)" else ""}",
                    fontWeight = FontWeight.SemiBold,
                    color = RxRedBright,
                )
            }
            Text(
                "Auto-scroll speed when you flick your wrist with the backlight on",
                style = MaterialTheme.typography.bodySmall,
                color = RxTextSecondary,
            )
            Slider(
                value = scrollSlider,
                onValueChange = { scrollSlider = it },
                onValueChangeFinished = {
                    val snapped = ((scrollSlider / 5f).roundToInt() * 5).coerceIn(
                        PebbleProtocol.MIN_SCROLL_SPEED_PCT,
                        PebbleProtocol.MAX_SCROLL_SPEED_PCT,
                    )
                    scrollSlider = snapped.toFloat()
                    if (snapped != scrollSpeedPct) {
                        onScrollSpeedPctChange(snapped)
                    }
                },
                valueRange = PebbleProtocol.MIN_SCROLL_SPEED_PCT.toFloat()..PebbleProtocol.MAX_SCROLL_SPEED_PCT.toFloat(),
                modifier = Modifier.fillMaxWidth(),
                colors = SliderDefaults.colors(
                    thumbColor = RxRedBright,
                    activeTrackColor = RxRed,
                    inactiveTrackColor = RxCharcoalElevated,
                    activeTickColor = Color.Transparent,
                    inactiveTickColor = Color.Transparent,
                ),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("50% (Slow)", style = MaterialTheme.typography.bodySmall, color = RxTextSecondary)
                Text("200% (Fast)", style = MaterialTheme.typography.bodySmall, color = RxTextSecondary)
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(50, 100, 150, 200).forEach { pct ->
                    FilterChip(
                        selected = displayPct == pct,
                        onClick = {
                            scrollSlider = pct.toFloat()
                            if (pct != scrollSpeedPct) {
                                onScrollSpeedPctChange(pct)
                            }
                        },
                        label = { Text("$pct%") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = RxRed,
                            selectedLabelColor = Color.White,
                            containerColor = RxCharcoalElevated,
                            labelColor = RxTextSecondary,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun ChecklistRowCard(
    checklist: KeepChecklist,
    isDefault: Boolean,
    enabledOnWatch: Boolean,
    onSetDefault: () -> Unit,
    onToggleEnabled: () -> Unit,
) {
    RxCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = enabledOnWatch,
                onCheckedChange = { onToggleEnabled() },
                colors = CheckboxDefaults.colors(
                    checkedColor = RxRed,
                    checkmarkColor = Color.White,
                ),
            )
            Box(
                modifier = Modifier
                    .size(12.dp)
                    .clip(CircleShape)
                    .background(keepColorToCompose(checklist.color)),
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(checklist.displayTitle, fontWeight = FontWeight.SemiBold, color = RxTextPrimary)
                Text(
                    "${checklist.uncheckedItems.size} remaining · ${checklist.checkedItems.size} checked",
                    style = MaterialTheme.typography.bodySmall,
                    color = RxTextSecondary,
                )
            }
            IconButton(onClick = onSetDefault) {
                Icon(
                    imageVector = if (isDefault) Icons.Default.Star else Icons.Default.StarBorder,
                    contentDescription = "Set default watch list",
                    tint = if (isDefault) RxAmber else RxTextSecondary,
                )
            }
        }
    }
}

@Composable
private fun ActiveListPreviewCard(
    checklist: KeepChecklist,
    newItemText: String,
    onNewItemTextChange: (String) -> Unit,
    onAddItem: () -> Unit,
    onToggleItem: (String, Boolean) -> Unit,
) {
    RxCard {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(keepColorToCompose(checklist.color)),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "Preview: ${checklist.displayTitle}",
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleMedium,
                    color = RxTextPrimary,
                )
            }
            Spacer(Modifier.height(10.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = newItemText,
                    onValueChange = onNewItemTextChange,
                    label = { Text("Quick add item") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                IconButton(onClick = onAddItem) {
                    Icon(Icons.Default.Add, contentDescription = "Add item", tint = RxRedBright)
                }
            }
            Spacer(Modifier.height(8.dp))

            val ordered = checklist.orderedForWatch(includeChecked = true)
            if (ordered.isEmpty()) {
                Text("List is empty.", style = MaterialTheme.typography.bodySmall, color = RxTextSecondary)
            } else {
                ordered.take(20).forEach { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onToggleItem(item.id, !item.checked) }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = if (item.checked) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                            contentDescription = null,
                            tint = if (item.checked) RxActiveGreen else RxTextSecondary,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = item.text,
                            textDecoration = if (item.checked) TextDecoration.LineThrough else TextDecoration.None,
                            color = if (item.checked) RxTextSecondary else RxTextPrimary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun KittyIntrusionCard(
    kittyChanceBps: Int,
    onKittyChanceBpsChange: (Int) -> Unit,
) {
    fun formatPercent(bps: Int): String = when {
        bps <= 0 -> "0"
        bps % 100 == 0 -> (bps / 100).toString()
        bps % 10 == 0 -> String.format(Locale.US, "%.1f", bps / 100.0)
        else -> String.format(Locale.US, "%.2f", bps / 100.0)
    }

    var textValue by remember { mutableStateOf(formatPercent(kittyChanceBps)) }

    val subtitle = if (kittyChanceBps <= 0) {
        "Off (0%)"
    } else {
        "${formatPercent(kittyChanceBps)}% chance when marking items off"
    }

    RxCard {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("Kitty Intrusion", fontWeight = FontWeight.Bold, color = RxTextPrimary)
            Spacer(Modifier.height(4.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = RxTextSecondary,
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = textValue,
                onValueChange = { raw ->
                    val filtered = buildString {
                        var seenDot = false
                        for (ch in raw) {
                            if (ch.isDigit()) {
                                append(ch)
                            } else if (ch == '.' && !seenDot) {
                                seenDot = true
                                append(ch)
                            }
                        }
                    }
                    textValue = filtered
                    val pct = filtered.toDoubleOrNull()
                    if (pct != null) {
                        val clamped = pct.coerceIn(0.0, 100.0)
                        if (pct > 100.0) {
                            textValue = "100"
                        }
                        val newBps = (clamped * 100.0).roundToInt().coerceIn(0, 10000)
                        if (newBps != kittyChanceBps) {
                            onKittyChanceBpsChange(newBps)
                        }
                    } else if (filtered.isEmpty()) {
                        if (kittyChanceBps != 0) {
                            onKittyChanceBpsChange(0)
                        }
                    }
                },
                label = { Text("Chance (0 – 100%)") },
                suffix = { Text("%") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

private fun keepColorToCompose(color: KeepColor): Color = when (color) {
    KeepColor.RED -> Color(0xFFE57B73)
    KeepColor.ORANGE -> Color(0xFFEDAA1C)
    KeepColor.YELLOW -> Color(0xFFF2DF52)
    KeepColor.GREEN -> Color(0xFFB2E673)
    KeepColor.TEAL -> Color(0xFF85E8D4)
    KeepColor.BLUE -> Color(0xFFA6DCF0)
    KeepColor.CERULEAN -> Color(0xFF93B8F2)
    KeepColor.PURPLE -> Color(0xFFC698F2)
    KeepColor.PINK -> Color(0xFFF2B3D6)
    KeepColor.BROWN -> Color(0xFFD6B591)
    KeepColor.GRAY -> Color(0xFFD3D7DC)
    KeepColor.DEFAULT -> RxAmber
}

@Composable
private fun SoftwareUpdatesScreen(
    state: UpdateUiState,
    onBack: () -> Unit,
    onCheckNow: () -> Unit,
    onSelectBranch: (String) -> Unit,
    onSetDeveloperMode: (Boolean) -> Unit,
    onToggleAutoCheck: (Boolean) -> Unit,
    onInstallCoreUpdate: () -> Unit,
    onOpenUnknownSourcesSettings: () -> Unit,
    onInstallWatchapp: (WatchappReleaseArtifact) -> Unit,
    onInstallCompanionApp: (CompanionAppReleaseArtifact) -> Unit,
    onMarkWatchappInstalled: (WatchappReleaseArtifact) -> Unit,
) {
    val activeDownload = state.downloadProgress
    val busy = state.checking || activeDownload != null
    var devTapCount by remember { mutableStateOf(0) }
    var lastDevTapMs by remember { mutableStateOf(0L) }
    var devTapMessage by remember { mutableStateOf<String?>(null) }

    val onVersionTapped: () -> Unit = {
        if (state.developerModeEnabled) {
            devTapMessage = "Developer Mode is active. Tap 'Exit Developer Mode' to leave."
        } else {
            val now = System.currentTimeMillis()
            val next = if (now - lastDevTapMs > 2500L) 1 else devTapCount + 1
            lastDevTapMs = now
            if (next >= 5) {
                devTapCount = 0
                devTapMessage = "Developer Mode enabled!"
                onSetDeveloperMode(true)
            } else {
                devTapCount = next
                val remaining = 5 - next
                devTapMessage = if (next >= 2) "$remaining more tap(s) to enable Developer Mode" else null
            }
        }
    }

    Scaffold(
        containerColor = RxBgDark,
        topBar = {
            RxCoreTopBar(
                title = "Software Updates",
                subtitle = if (state.developerModeEnabled) {
                    "GitHub · ${state.repo} (${state.branch}) · Dev Mode"
                } else {
                    "GitHub · Production"
                },
                showBack = true,
                onBack = onBack,
                actions = {
                    IconButton(onClick = onCheckNow, enabled = !busy) {
                        Icon(Icons.Default.Refresh, contentDescription = "Check for updates")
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

            item {
                RxCard(borderColor = RxRedDeep) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "GitHub Release Feed",
                                    fontWeight = FontWeight.Bold,
                                    color = RxTextPrimary,
                                )
                                Text(
                                    text = state.lastCheckedMs?.let {
                                        "Last checked: ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it))}"
                                    } ?: "Not checked yet",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = RxTextSecondary,
                                )
                            }
                            StatusPill(
                                label = when {
                                    state.checking -> "Checking"
                                    state.totalAvailableUpdates > 0 -> "${state.totalAvailableUpdates} Available"
                                    state.manifest != null -> "Up to Date"
                                    else -> "Ready"
                                },
                                textColor = when {
                                    state.totalAvailableUpdates > 0 -> RxErrorRed
                                    state.manifest != null && !state.checking -> RxActiveGreen
                                    else -> RxTextSecondary
                                },
                                containerColor = when {
                                    state.totalAvailableUpdates > 0 -> RxRedContainer
                                    state.manifest != null && !state.checking -> RxActiveGreenBg
                                    else -> RxCharcoalElevated
                                },
                            )
                        }

                        if (state.developerModeEnabled) {
                            Spacer(Modifier.height(10.dp))

                            Text(
                                text = "Release Channel (Developer Mode)",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = RxTextSecondary,
                            )
                            Spacer(Modifier.height(6.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                val isProd = state.branch != "dev"
                                Button(
                                    onClick = { if (!isProd) onSelectBranch("main") },
                                    enabled = !busy,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (isProd) RxRed else RxCharcoalElevated,
                                        contentColor = Color.White,
                                    ),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Production (main)", maxLines = 1)
                                }
                                Button(
                                    onClick = { if (isProd) onSelectBranch("dev") },
                                    enabled = !busy,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (!isProd) RxAmber else RxCharcoalElevated,
                                        contentColor = if (!isProd) Color.Black else Color.White,
                                    ),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Dev (dev)", maxLines = 1)
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            OutlinedButton(
                                onClick = {
                                    devTapCount = 0
                                    devTapMessage = null
                                    onSetDeveloperMode(false)
                                },
                                enabled = activeDownload == null,
                                border = BorderStroke(1.dp, RxAmber),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Exit Developer Mode", color = RxAmber, fontWeight = FontWeight.SemiBold)
                            }
                        }

                        Spacer(Modifier.height(10.dp))

                        Button(
                            onClick = onCheckNow,
                            enabled = !busy,
                            colors = ButtonDefaults.buttonColors(containerColor = RxRed, contentColor = Color.White),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (state.checking) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = Color.White,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("Checking GitHub...")
                            } else {
                                Text("Check Now")
                            }
                        }

                        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = RxBorder)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Auto-check for updates", color = RxTextPrimary, fontWeight = FontWeight.Medium)
                                Text(
                                    "Checks on launch (6h cooldown) + 12h background check",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = RxTextSecondary,
                                )
                            }
                            Switch(
                                checked = state.autoCheckEnabled,
                                onCheckedChange = onToggleAutoCheck,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = RxRed,
                                ),
                            )
                        }

                        if (activeDownload != null) {
                            Spacer(Modifier.height(12.dp))
                            DownloadProgressBanner(activeDownload)
                        }
                        if (!state.statusMessage.isNullOrBlank()) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = state.statusMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = RxAmber,
                            )
                        }
                        if (!state.lastError.isNullOrBlank()) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = state.lastError,
                                style = MaterialTheme.typography.bodySmall,
                                color = RxErrorRed,
                            )
                        }
                    }
                }
            }

            item { SectionHeader("ANDROID COMPANION (.APK)") }

            item {
                val remoteCore = state.manifest?.core
                RxCard(borderColor = if (state.coreUpdateAvailable) RxRed else RxBorder) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { onVersionTapped() },
                            ) {
                                Text("RxDev Core", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                                Text(
                                    text = buildString {
                                        append("Installed: v${state.installedCoreVersionName} (${state.installedCoreVersionCode})")
                                        if (remoteCore != null) {
                                            append(" · GitHub: v${remoteCore.versionName} (${remoteCore.versionCode})")
                                        }
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = RxTextSecondary,
                                )
                                devTapMessage?.let { msg ->
                                    Text(
                                        text = msg,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (state.developerModeEnabled) RxActiveGreen else RxAmber,
                                    )
                                }
                            }
                            Box(modifier = Modifier.clickable { onVersionTapped() }) {
                                StatusPill(
                                    label = when {
                                        state.coreUpdateAvailable -> "Update Available"
                                        remoteCore != null -> "Current"
                                        else -> "v${state.installedCoreVersionName}"
                                    },
                                    textColor = when {
                                        state.coreUpdateAvailable -> RxErrorRed
                                        remoteCore != null -> RxActiveGreen
                                        else -> RxTextSecondary
                                    },
                                    containerColor = when {
                                        state.coreUpdateAvailable -> RxRedContainer
                                        remoteCore != null -> RxActiveGreenBg
                                        else -> RxCharcoalElevated
                                    },
                                )
                            }
                        }

                        if (remoteCore != null) {
                            if (remoteCore.notes.isNotBlank()) {
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = remoteCore.notes,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = RxTextPrimary,
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.VerifiedUser,
                                    contentDescription = null,
                                    tint = RxActiveGreen,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "SHA-256: ${remoteCore.sha256.take(12)}… · ${formatByteSize(remoteCore.sizeBytes)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = RxTextSecondary,
                                )
                            }

                            Spacer(Modifier.height(12.dp))
                            if (state.needsUnknownSourcesPermission) {
                                OutlinedButton(
                                    onClick = onOpenUnknownSourcesSettings,
                                    border = BorderStroke(1.dp, RxAmber),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Allow 'Install Unknown Apps' Permission", color = RxAmber)
                                }
                                Spacer(Modifier.height(8.dp))
                            }
                            Button(
                                onClick = onInstallCoreUpdate,
                                enabled = !busy,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (state.coreUpdateAvailable) RxRed else RxCharcoalElevated,
                                    contentColor = Color.White,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    when {
                                        state.coreIsDowngrade -> "Downgrade to v${remoteCore.versionName} (${state.branch})"
                                        state.coreUpdateAvailable -> "Download & Install Update"
                                        else -> "Reinstall Latest APK"
                                    },
                                )
                            }
                        } else {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = "Tap Check Now to fetch Releases/manifest.json from GitHub.",
                                style = MaterialTheme.typography.bodySmall,
                                color = RxTextSecondary,
                            )
                        }
                    }
                }
            }

            val companionApps = if (state.developerModeEnabled) state.manifest?.companionApps.orEmpty() else emptyList()
            if (companionApps.isNotEmpty()) {
                item { SectionHeader("COMPANION APPS (.APK)") }
                items(companionApps, key = { "comp_${it.id}" }) { appArt ->
                    val installed = state.installedCompanionVersions[appArt.id]
                    val mismatch = installed != null && (installed.first != appArt.versionCode.toLong() || installed.second != appArt.versionName)
                    RxCard(borderColor = if (mismatch || installed == null) RxRed else RxBorder) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text("${appArt.name} (${appArt.packageName})", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                            Text(
                                text = buildString {
                                    append(if (installed != null) "Installed: v${installed.second} (${installed.first})" else "Not installed")
                                    append(" · GitHub: v${appArt.versionName} (${appArt.versionCode})")
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = RxTextSecondary,
                            )
                            if (appArt.notes.isNotBlank()) {
                                Spacer(Modifier.height(6.dp))
                                Text(appArt.notes, style = MaterialTheme.typography.bodySmall, color = RxTextPrimary)
                            }
                            Spacer(Modifier.height(10.dp))
                            Button(
                                onClick = { onInstallCompanionApp(appArt) },
                                enabled = !busy,
                                colors = ButtonDefaults.buttonColors(containerColor = RxRed, contentColor = Color.White),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    when {
                                        installed == null -> "Download & Install ${appArt.name}"
                                        mismatch -> "Update ${appArt.name} to v${appArt.versionName}"
                                        else -> "Reinstall ${appArt.name} v${appArt.versionName}"
                                    },
                                )
                            }
                        }
                    }
                }
            }

            item { SectionHeader("PEBBLE WATCHAPPS (.PBW)") }

            val watchapps = if (state.developerModeEnabled) {
                state.manifest?.watchapps.orEmpty()
            } else {
                state.manifest?.watchapps.orEmpty().filter { it.id in UpdateManager.PUBLIC_WATCHAPP_IDS }
            }
            if (watchapps.isEmpty()) {
                item {
                    RxCard {
                        Text(
                            text = if (state.manifest == null) {
                                if (state.developerModeEnabled) {
                                    "Check for updates to load all RxDev watchapp releases from GitHub."
                                } else {
                                    "Check for updates to load Keepebble and Launchpad watchapp releases from GitHub."
                                }
                            } else {
                                "No watchapps listed in Releases/manifest.json."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = RxTextSecondary,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
            } else {
                items(watchapps, key = { it.id }) { appArtifact ->
                    val installedRecord = state.installedWatchapps[appArtifact.id]
                    val updateAvailable = UpdateVersionComparator.isWatchappUpdateAvailable(
                        installedVersion = installedRecord?.version,
                        installedSha256 = installedRecord?.sha256,
                        remote = appArtifact,
                    )

                    RxCard(borderColor = if (updateAvailable) RxRed else RxBorder) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(appArtifact.name, fontWeight = FontWeight.Bold, color = RxTextPrimary)
                                    Text(
                                        text = buildString {
                                            append("GitHub: v${appArtifact.version}")
                                            if (installedRecord != null) {
                                                append(" · Watch: v${installedRecord.version}")
                                            }
                                            if (appArtifact.platforms.isNotEmpty()) {
                                                append(" · ${appArtifact.platforms.joinToString(", ")}")
                                            }
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = RxTextSecondary,
                                    )
                                }
                                StatusPill(
                                    label = when {
                                        updateAvailable -> "Update"
                                        installedRecord != null -> "Current"
                                        else -> "Available"
                                    },
                                    textColor = when {
                                        updateAvailable -> RxErrorRed
                                        installedRecord != null -> RxActiveGreen
                                        else -> RxAmber
                                    },
                                    containerColor = when {
                                        updateAvailable -> RxRedContainer
                                        installedRecord != null -> RxActiveGreenBg
                                        else -> RxAmberBg
                                    },
                                )
                            }

                            if (appArtifact.notes.isNotBlank()) {
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = appArtifact.notes,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = RxTextPrimary,
                                )
                            }

                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "SHA-256: ${appArtifact.sha256.take(12)}… · ${formatByteSize(appArtifact.sizeBytes)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = RxTextSecondary,
                            )

                            Spacer(Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Button(
                                    onClick = { onInstallWatchapp(appArtifact) },
                                    enabled = !busy,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (updateAvailable || installedRecord == null) RxRed else RxCharcoalElevated,
                                        contentColor = Color.White,
                                    ),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(
                                        when {
                                            updateAvailable -> "Update on Watch"
                                            installedRecord == null -> "Install on Watch"
                                            else -> "Reinstall .pbw"
                                        },
                                    )
                                }
                                if (installedRecord == null || updateAvailable) {
                                    TextButton(
                                        onClick = { onMarkWatchappInstalled(appArtifact) },
                                        enabled = !busy,
                                    ) {
                                        Text("Mark Installed", color = RxTextSecondary)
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
}

@Composable
private fun DownloadProgressBanner(progress: DownloadProgressState) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "Downloading ${progress.label} (${formatByteSize(progress.downloadedBytes)} / ${
                if (progress.totalBytes > 0L) formatByteSize(progress.totalBytes) else "?"
            })",
            style = MaterialTheme.typography.labelSmall,
            color = RxTextPrimary,
        )
        Spacer(Modifier.height(6.dp))
        if (progress.totalBytes > 0L) {
            val fraction = (progress.downloadedBytes.toFloat() / progress.totalBytes.toFloat()).coerceIn(0f, 1f)
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth(),
                color = RxRedBright,
                trackColor = RxCharcoalElevated,
            )
        } else {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = RxRedBright,
                trackColor = RxCharcoalElevated,
            )
        }
    }
}

private fun formatByteSize(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    return when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    }
}

@Composable
private fun ClairvoyanceScreen(
    summary: PebbleModuleSummary?,
    state: ClairvoyanceUiState,
    onBack: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onLaunchWatch: () -> Unit,
    onRefreshNow: () -> Unit,
    onRequestLocationPermission: () -> Unit,
    onHeadingModeChange: (Int) -> Unit,
    onToggleKeepBacklight: (Boolean) -> Unit,
    onMaxPoisChange: (Int) -> Unit,
    onOpenNavAccessSettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onClearDestination: () -> Unit,
    onMovePriority: (Int, Int) -> Unit,
    onResetPriorities: () -> Unit,
    onRequestBluetoothPermission: () -> Unit,
    onRequestBgLocationPermission: () -> Unit,
    onRefreshBluetoothDevices: () -> Unit,
    onSelectParkingBluetooth: (PairedBluetoothDevice?) -> Unit,
    onSaveParkingNow: () -> Unit,
    onClearSavedParking: () -> Unit,
) {
    val settings = state.settings
    var maxPoisSlider by remember(settings.maxPois) { mutableStateOf(settings.maxPois.toFloat()) }
    var btPickerExpanded by remember { mutableStateOf(false) }

    val headingModes = remember {
        listOf(
            ClairvoyanceProtocol.HEADING_WATCH.toInt() to "Watch",
            ClairvoyanceProtocol.HEADING_PHONE.toInt() to "Phone",
        )
    }

    Scaffold(
        containerColor = RxBgDark,
        topBar = {
            RxCoreTopBar(
                title = "Clairvoyance",
                subtitle = summary?.let { "Status: ${it.statusLabel}" },
                showBack = true,
                onBack = onBack,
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

            item {
                RxCard {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Clairvoyance HUD", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                                Text(
                                    text = "${
                                        ClairvoyanceProtocol.formatDistanceImperial(state.searchRadiusMeters)
                                    } range · ${state.visiblePois.size} POIs",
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

                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Source: ${state.lastFetchSource} · Magnetic Declination: ${
                                if (state.declinationDeg >= 0) "+${state.declinationDeg}" else "${state.declinationDeg}"
                            }°",
                            style = MaterialTheme.typography.labelSmall,
                            color = RxTextSecondary,
                        )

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
                                onClick = onRefreshNow,
                                enabled = settings.enabled && state.hasLocationPermission,
                                border = BorderStroke(1.dp, RxBorder),
                            ) {
                                Text("Refresh POIs")
                            }
                        }
                    }
                }
            }

            item {
                RxCard(borderColor = if (state.hasLocationPermission) RxBorder else RxRedDeep) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Location & Compass", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                            StatusPill(
                                label = if (state.hasLocationPermission) "GPS Ready" else "Needs GPS",
                                textColor = if (state.hasLocationPermission) RxActiveGreen else RxRedBright,
                                containerColor = if (state.hasLocationPermission) RxActiveGreenBg else RxRedContainer,
                            )
                        }

                        if (!state.hasLocationPermission) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "Precise GPS permission is needed to find nearby landmarks and save parking locations.",
                                style = MaterialTheme.typography.bodySmall,
                                color = RxTextSecondary,
                            )
                            Spacer(Modifier.height(10.dp))
                            Button(
                                onClick = onRequestLocationPermission,
                                colors = ButtonDefaults.buttonColors(containerColor = RxRed, contentColor = Color.White),
                            ) {
                                Text("Grant Location Access")
                            }
                            Spacer(Modifier.height(12.dp))
                        } else {
                            Spacer(Modifier.height(6.dp))
                        }

                        Text("Compass Mode", style = MaterialTheme.typography.labelMedium, color = RxTextSecondary)
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            headingModes.forEach { (modeId, label) ->
                                val selected = settings.headingMode == modeId
                                FilterChip(
                                    selected = selected,
                                    onClick = { onHeadingModeChange(modeId) },
                                    label = { Text(label) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = RxRed,
                                        selectedLabelColor = Color.White,
                                        labelColor = RxTextSecondary,
                                    ),
                                )
                            }
                        }
                        Text(
                            text = if (settings.headingMode == ClairvoyanceProtocol.HEADING_WATCH.toInt()) {
                                "Uses your watch compass (60 Hz fused) with true-north declination and soft auto-recalibration."
                            } else {
                                "Streams stabilized phone rotation-vector heading to the watch."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = RxTextSecondary,
                        )

                        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = RxBorder)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Keep Watch Backlight On", color = RxTextPrimary)
                                Text(
                                    "Keeps your Pebble screen lit while Clairvoyance is open",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = RxTextSecondary,
                                )
                            }
                            Switch(
                                checked = settings.keepBacklightOn,
                                onCheckedChange = onToggleKeepBacklight,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = RxRed,
                                ),
                            )
                        }

                        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = RxBorder)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Max Compass Icons", style = MaterialTheme.typography.bodyMedium, color = RxTextPrimary)
                            Text("${maxPoisSlider.roundToInt()} POIs", fontWeight = FontWeight.SemiBold, color = RxRedBright)
                        }
                        Slider(
                            value = maxPoisSlider,
                            onValueChange = { maxPoisSlider = it },
                            onValueChangeFinished = { onMaxPoisChange(maxPoisSlider.roundToInt()) },
                            valueRange = 6f..64f,
                            steps = 57,
                            colors = SliderDefaults.colors(
                                thumbColor = RxRedBright,
                                activeTrackColor = RxRed,
                                inactiveTrackColor = RxCharcoalElevated,
                            ),
                        )
                    }
                }
            }

            item {
                val syncReady = state.navListenerEnabled || state.mapsAccessibilityEnabled
                val bothSyncOn = state.navListenerEnabled && state.mapsAccessibilityEnabled
                RxCard(borderColor = if (bothSyncOn) RxBorder else RxRedDeep) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Google Maps Destination", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                            StatusPill(
                                label = when {
                                    state.activeDestinationName != null -> "Active"
                                    state.mapsNavDetected -> "Maps Active"
                                    syncReady -> "Live Sync Ready"
                                    else -> "Setup Needed"
                                },
                                textColor = when {
                                    state.activeDestinationName != null || syncReady -> RxActiveGreen
                                    state.mapsNavDetected -> RxAmber
                                    else -> RxRedBright
                                },
                                containerColor = when {
                                    state.activeDestinationName != null || syncReady -> RxActiveGreenBg
                                    state.mapsNavDetected -> RxAmberBg
                                    else -> RxRedContainer
                                },
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "Notification Access: ${if (state.navListenerEnabled) "On" else "Off"} · Maps UI Reader: ${if (state.mapsAccessibilityEnabled) "On" else "Off"}",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (bothSyncOn) RxActiveGreen else RxAmber,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Hold SELECT for 2 seconds on any centered location on your watch to navigate in Google Maps, or hold SELECT on Destination to cancel navigation. Enable both Notification Access and Accessibility so destinations set directly in Google Maps appear automatically on the watch (even live while Clairvoyance is open).",
                            style = MaterialTheme.typography.bodySmall,
                            color = RxTextSecondary,
                        )
                        if (!state.activeDestinationName.isNullOrBlank()) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = "Current Destination: ${state.activeDestinationName}",
                                fontWeight = FontWeight.SemiBold,
                                color = RxRedBright,
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!state.navListenerEnabled) {
                                Button(
                                    onClick = onOpenNavAccessSettings,
                                    colors = ButtonDefaults.buttonColors(containerColor = RxRed, contentColor = Color.White),
                                ) {
                                    Text("Notification Access")
                                }
                            } else {
                                OutlinedButton(
                                    onClick = onOpenNavAccessSettings,
                                    border = BorderStroke(1.dp, RxBorder),
                                ) {
                                    Text("Notification Settings")
                                }
                            }
                            if (!state.mapsAccessibilityEnabled) {
                                Button(
                                    onClick = onOpenAccessibilitySettings,
                                    colors = ButtonDefaults.buttonColors(containerColor = RxRed, contentColor = Color.White),
                                ) {
                                    Text("Maps UI Reader")
                                }
                            }
                        }
                        if (!state.activeDestinationName.isNullOrBlank()) {
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = onClearDestination,
                                border = BorderStroke(1.dp, RxBorder),
                            ) {
                                Text("Clear Destination")
                            }
                        }
                    }
                }
            }

            item {
                val hasParked = settings.hasSavedParking
                val monitoringBt = !settings.parkingBtAddress.isNullOrBlank()
                val parkingPillLabel = when {
                    hasParked -> "Parked"
                    monitoringBt -> "Monitoring"
                    else -> "Off"
                }
                RxCard(borderColor = if (hasParked) RxRed else RxBorder) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.DirectionsCar, contentDescription = null, tint = RxRedBright)
                                Spacer(Modifier.width(8.dp))
                                Text("Bluetooth Parking Saver", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                            }
                            StatusPill(
                                label = parkingPillLabel,
                                textColor = when {
                                    hasParked -> RxRedBright
                                    monitoringBt -> RxActiveGreen
                                    else -> RxTextSecondary
                                },
                                containerColor = when {
                                    hasParked -> RxRedContainer
                                    monitoringBt -> RxActiveGreenBg
                                    else -> RxCharcoalElevated
                                },
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Select your car's Bluetooth device. Disconnecting saves your parking spot on the compass with the Car icon; reconnecting for 2+ minutes clears it automatically.",
                            style = MaterialTheme.typography.bodySmall,
                            color = RxTextSecondary,
                        )

                        if (!state.hasBluetoothPermission) {
                            Spacer(Modifier.height(10.dp))
                            Button(
                                onClick = onRequestBluetoothPermission,
                                colors = ButtonDefaults.buttonColors(containerColor = RxRed, contentColor = Color.White),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Grant Nearby Bluetooth Permission")
                            }
                        } else if (state.hasLocationPermission && !state.hasBackgroundLocationPermission) {
                            Spacer(Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = onRequestBgLocationPermission,
                                border = BorderStroke(1.dp, RxAmber),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Allow Background Location (Recommended)", color = RxAmber)
                            }
                        }

                        if (state.hasBluetoothPermission) {
                            Spacer(Modifier.height(10.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(RxCharcoalElevated)
                                    .clickable {
                                        onRefreshBluetoothDevices()
                                        btPickerExpanded = !btPickerExpanded
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Default.Bluetooth, contentDescription = null, tint = RxRedBright)
                                    Spacer(Modifier.width(8.dp))
                                    Column {
                                        Text(
                                            text = settings.parkingBtName ?: "Select Car Bluetooth Device",
                                            fontWeight = FontWeight.Medium,
                                            color = RxTextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = settings.parkingBtAddress ?: "Tap to choose from paired devices",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = RxTextSecondary,
                                        )
                                    }
                                }
                                Icon(
                                    imageVector = if (btPickerExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                    contentDescription = null,
                                    tint = RxTextSecondary,
                                )
                            }

                            if (btPickerExpanded) {
                                Spacer(Modifier.height(8.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        "Paired Bluetooth Devices",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = RxTextSecondary,
                                    )
                                    TextButton(onClick = onRefreshBluetoothDevices) {
                                        Text("Refresh", color = RxRedBright)
                                    }
                                }

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            onSelectParkingBluetooth(null)
                                            btPickerExpanded = false
                                        }
                                        .padding(vertical = 8.dp, horizontal = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text("None (Disabled)", color = RxTextSecondary)
                                    if (settings.parkingBtAddress == null) {
                                        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = RxActiveGreen)
                                    }
                                }

                                if (state.pairedBluetoothDevices.isEmpty()) {
                                    Text(
                                        "No paired Bluetooth devices found. Pair your car stereo in Android Bluetooth settings first.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = RxTextSecondary,
                                        modifier = Modifier.padding(vertical = 6.dp),
                                    )
                                } else {
                                    state.pairedBluetoothDevices.forEach { dev ->
                                        val isSelected = dev.address.equals(settings.parkingBtAddress, ignoreCase = true)
                                        HorizontalDivider(color = RxBorder)
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable {
                                                    onSelectParkingBluetooth(dev)
                                                    btPickerExpanded = false
                                                }
                                                .padding(vertical = 8.dp, horizontal = 4.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(dev.name, color = RxTextPrimary, fontWeight = FontWeight.Medium)
                                                Text(dev.address, style = MaterialTheme.typography.labelSmall, color = RxTextSecondary)
                                            }
                                            if (isSelected) {
                                                Icon(Icons.Default.CheckCircle, contentDescription = null, tint = RxActiveGreen)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (hasParked) {
                            Spacer(Modifier.height(10.dp))
                            val savedTime = if (settings.savedParkingAtMs > 0L) {
                                DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(settings.savedParkingAtMs))
                            } else {
                                "Saved"
                            }
                            Text(
                                text = "Saved at $savedTime (${
                                    String.format(Locale.US, "%.5f, %.5f", settings.savedParkingLat, settings.savedParkingLon)
                                })",
                                fontWeight = FontWeight.SemiBold,
                                style = MaterialTheme.typography.bodySmall,
                                color = RxRedBright,
                            )
                        }

                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = onSaveParkingNow,
                                enabled = state.hasLocationPermission,
                                border = BorderStroke(1.dp, RxBorder),
                            ) {
                                Text("Save Here Now")
                            }
                            if (hasParked) {
                                OutlinedButton(
                                    onClick = onClearSavedParking,
                                    border = BorderStroke(1.dp, RxRed),
                                ) {
                                    Text("Clear Parking", color = RxRedBright)
                                }
                            }
                        }
                    }
                }
            }

            item {
                val orderedCats = settings.resolvedPriorityOrder()
                RxCard {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("POI Priority Order", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                            TextButton(onClick = onResetPriorities) {
                                Text("Reset", color = RxRedBright)
                            }
                        }
                        Text(
                            "Top categories appear even at long range. Lower categories stay hidden until you are closeby to keep your compass uncluttered.",
                            style = MaterialTheme.typography.bodySmall,
                            color = RxTextSecondary,
                        )
                        Spacer(Modifier.height(10.dp))
                        orderedCats.forEachIndexed { idx, cat ->
                            if (idx > 0) {
                                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = RxBorder)
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${idx + 1}. ${cat.displayName}",
                                        fontWeight = if (idx < 3) FontWeight.SemiBold else FontWeight.Normal,
                                        color = RxTextPrimary,
                                    )
                                    Text(
                                        text = "${cat.examples} (${(ClairvoyanceProtocol.maxRangeFractionForRank(idx) * 100).roundToInt()}% range)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = RxTextSecondary,
                                    )
                                }
                                Row {
                                    IconButton(
                                        onClick = { onMovePriority(idx, -1) },
                                        enabled = idx > 0,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.KeyboardArrowUp,
                                            contentDescription = "Move up",
                                            tint = if (idx > 0) RxTextPrimary else RxBorder,
                                        )
                                    }
                                    IconButton(
                                        onClick = { onMovePriority(idx, 1) },
                                        enabled = idx < orderedCats.lastIndex,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.KeyboardArrowDown,
                                            contentDescription = "Move down",
                                            tint = if (idx < orderedCats.lastIndex) RxTextPrimary else RxBorder,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item {
                RxCard {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            "Speed-Scaled Radius & Active POIs",
                            fontWeight = FontWeight.Bold,
                            color = RxTextPrimary,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Foot: 500m (~0.3 mi) · Bike: 1.6 km (1 mi) · Car: 4.8 km (3 mi) · Highway: 12 km (7.5 mi)",
                            style = MaterialTheme.typography.labelSmall,
                            color = RxTextSecondary,
                        )
                        Spacer(Modifier.height(10.dp))

                        if (state.visiblePois.isEmpty()) {
                            Text(
                                "Open Clairvoyance on your Pebble or tap Refresh POIs to populate nearby landmarks.",
                                style = MaterialTheme.typography.bodySmall,
                                color = RxTextSecondary,
                            )
                        } else {
                            state.visiblePois.forEachIndexed { idx, poi ->
                                if (idx > 0) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(vertical = 8.dp),
                                        color = RxBorder,
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = poi.name,
                                            color = RxTextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "Bearing ${poi.bearingDeg}° · Icon #${poi.iconId}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = RxTextSecondary,
                                        )
                                    }
                                    Text(
                                        text = ClairvoyanceProtocol.formatDistanceImperial(poi.distanceMeters),
                                        fontWeight = FontWeight.SemiBold,
                                        color = RxRedBright,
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
}

@Composable
private fun FoodvisorScreen(
    summary: PebbleModuleSummary?,
    state: FoodvisorUiState,
    module: FoodvisorModule,
    onBack: () -> Unit,
    onOpenAccessibility: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val cfg = state.config
    var pendingBindWidgetId by remember { mutableStateOf<Int?>(null) }
    var pendingBindProvider by remember { mutableStateOf<String?>(null) }
    var goalInput by remember(cfg.goalOverrideKcal) {
        mutableStateOf(if (cfg.goalOverrideKcal > 0) cfg.goalOverrideKcal.toString() else "")
    }
    var manualInput by remember { mutableStateOf("") }

    val bindLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val widgetId = pendingBindWidgetId
        val provider = pendingBindProvider
        pendingBindWidgetId = null
        pendingBindProvider = null
        if (result.resultCode == Activity.RESULT_OK && widgetId != null && provider != null) {
            module.onWidgetBound(widgetId, provider)
        } else if (widgetId != null) {
            module.widgetBridge.deleteWidgetId(widgetId)
        }
    }

    LaunchedEffect(Unit) {
        module.refreshUiMetadata()
    }

    val linkWidget: () -> Unit = {
        val providers = module.widgetBridge.listFoodvisorWidgetProviders()
        val chosen = providers.firstOrNull()
        if (chosen != null) {
            val newId = module.widgetBridge.allocateWidgetId()
            val flatten = chosen.provider.flattenToString()
            if (module.widgetBridge.tryBindSilently(newId, chosen.provider)) {
                module.onWidgetBound(newId, flatten)
            } else {
                pendingBindWidgetId = newId
                pendingBindProvider = flatten
                bindLauncher.launch(module.widgetBridge.buildBindIntent(newId, chosen.provider))
            }
        }
    }

    Scaffold(
        containerColor = RxBgDark,
        topBar = {
            RxCoreTopBar(
                title = "Foodvisor",
                subtitle = summary?.statusLabel ?: "Calories",
                showBack = true,
                onBack = onBack,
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

            item {
                RxCard(borderColor = if (cfg.enabled) RxRed else RxBorder) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Remaining Calories", style = MaterialTheme.typography.labelSmall, color = RxTextSecondary)
                                Text(
                                    text = cfg.remainingKcal?.let { "$it kcal" } ?: "--",
                                    style = MaterialTheme.typography.headlineMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = if ((cfg.remainingKcal ?: 1) <= 0) RxRedBright else RxTextPrimary,
                                )
                                val meta = buildString {
                                    if (cfg.source.isNotBlank()) append("Source: ${cfg.source}")
                                    if (cfg.goalKcal > 0) {
                                        if (isNotEmpty()) append(" · ")
                                        append("Goal ${cfg.goalKcal}")
                                    }
                                    if (cfg.eatenKcal > 0) {
                                        if (isNotEmpty()) append(" · ")
                                        append("Eaten ${cfg.eatenKcal}")
                                    }
                                }
                                if (meta.isNotBlank()) {
                                    Text(meta, style = MaterialTheme.typography.bodySmall, color = RxTextSecondary)
                                }
                            }
                            Switch(
                                checked = cfg.enabled,
                                onCheckedChange = { module.setEnabled(it) },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = RxRed,
                                ),
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { scope.launch { module.pushCaloriesToWatch() } },
                                colors = ButtonDefaults.buttonColors(containerColor = RxRed, contentColor = Color.White),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Push to Watch")
                            }
                            OutlinedButton(
                                onClick = { scope.launch { module.launchWatchapp() } },
                                border = BorderStroke(1.dp, RxBorder),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Open on Watch", color = RxTextPrimary)
                            }
                        }
                        if (!state.statusNote.isNullOrBlank()) {
                            Spacer(Modifier.height(8.dp))
                            Text(state.statusNote, style = MaterialTheme.typography.bodySmall, color = RxAmber)
                        }
                    }
                }
            }

            item {
                RxCard {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text("Screen-Off Widget Sync", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Hosts Foodvisor's home-screen widget silently inside RxDev Core so remaining calories update on Pebble even with your phone screen off.",
                            style = MaterialTheme.typography.bodySmall,
                            color = RxTextSecondary,
                        )
                        Spacer(Modifier.height(10.dp))
                        when {
                            cfg.boundWidgetId >= 0 -> {
                                Text(
                                    "Linked (widget #${cfg.boundWidgetId})",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = RxActiveGreen,
                                )
                                Spacer(Modifier.height(8.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = { module.widgetBridge.requestWidgetRefresh() },
                                        colors = ButtonDefaults.buttonColors(containerColor = RxRed, contentColor = Color.White),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text("Refresh Widget")
                                    }
                                    OutlinedButton(
                                        onClick = { module.unlinkWidget() },
                                        border = BorderStroke(1.dp, RxBorder),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text("Unlink", color = RxTextSecondary)
                                    }
                                }
                            }
                            state.providerCount > 0 -> {
                                Text(
                                    "Found ${state.providerCount} Foodvisor widget(s) on your phone.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = RxTextSecondary,
                                )
                                Spacer(Modifier.height(8.dp))
                                Button(
                                    onClick = linkWidget,
                                    colors = ButtonDefaults.buttonColors(containerColor = RxRed, contentColor = Color.White),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Link Foodvisor Widget")
                                }
                            }
                            else -> {
                                Text(
                                    "No Foodvisor widget reported yet. Make sure Foodvisor is installed, or use Journal Auto-Capture below.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = RxTextSecondary,
                                )
                            }
                        }
                    }
                }
            }

            item {
                RxCard {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text("Journal Auto-Capture (Backup)", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Whenever you open Foodvisor to log food, RxDev Core automatically reads the top-center remaining calories on the Journal screen.",
                            style = MaterialTheme.typography.bodySmall,
                            color = RxTextSecondary,
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = if (state.accessibilityConnected) "Accessibility: Connected" else "Accessibility: Not connected",
                                color = if (state.accessibilityConnected) RxActiveGreen else RxAmber,
                                fontWeight = FontWeight.Medium,
                            )
                            OutlinedButton(
                                onClick = onOpenAccessibility,
                                border = BorderStroke(1.dp, RxBorder),
                            ) {
                                Text(if (state.accessibilityConnected) "Settings" else "Enable", color = RxTextPrimary)
                            }
                        }
                    }
                }
            }

            item {
                RxCard {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text("Daily Goal & Quick Override", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                value = goalInput,
                                onValueChange = { goalInput = it.filter(Char::isDigit).take(4) },
                                label = { Text("Goal kcal (optional)") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f),
                            )
                            Button(
                                onClick = { module.setGoalOverride(goalInput.toIntOrNull() ?: 0) },
                                colors = ButtonDefaults.buttonColors(containerColor = RxRed, contentColor = Color.White),
                            ) {
                                Text("Save")
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Reset to goal at midnight", color = RxTextPrimary)
                            Switch(
                                checked = cfg.autoResetAtMidnight,
                                onCheckedChange = { module.setAutoResetAtMidnight(it) },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = RxRed,
                                ),
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                value = manualInput,
                                onValueChange = { raw ->
                                    manualInput = raw.filter { it.isDigit() || it == '-' }.take(5)
                                },
                                label = { Text("Manual remaining kcal") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedButton(
                                onClick = {
                                    manualInput.toIntOrNull()?.let { v ->
                                        module.setManualRemaining(v)
                                        manualInput = ""
                                    }
                                },
                                border = BorderStroke(1.dp, RxBorder),
                            ) {
                                Text("Set", color = RxTextPrimary)
                            }
                        }
                    }
                }
            }

            if (cfg.lastRawTokens.isNotBlank()) {
                item {
                    RxCard {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text("Last Captured Tokens", fontWeight = FontWeight.Bold, color = RxTextPrimary)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                cfg.lastRawTokens,
                                style = MaterialTheme.typography.bodySmall,
                                color = RxTextSecondary,
                            )
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}
