package com.keepebble.companion.core

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.keepebble.companion.clairvoyance.BluetoothParkingReceiver
import com.keepebble.companion.clairvoyance.ClairvoyanceNavNotificationService
import com.keepebble.companion.clairvoyance.ClairvoyancePreferences
import com.keepebble.companion.clairvoyance.ClairvoyanceSettings
import com.keepebble.companion.clairvoyance.MapsNavigationSnapshot
import com.keepebble.companion.clairvoyance.MapsNavigationTracker
import com.keepebble.companion.clairvoyance.ParkingClearWorker
import com.keepebble.companion.clairvoyance.PhoneHeadingTracker
import com.keepebble.companion.pebble.EmulatorBridgeClient
import com.keepebble.companion.pebble.WatchMessageProcessor.Companion.getUInt
import com.keepebble.companion.shutterbeam.RxShutterAccessibilityService
import com.keepebble.core.clairvoyance.ClairvoyanceProtocol
import com.keepebble.core.clairvoyance.DestinationHintConfidence
import com.keepebble.core.clairvoyance.MapsNavigationParser
import com.keepebble.core.clairvoyance.OsmPlacesClient
import io.rebble.pebblekit2.client.DefaultPebbleSender
import io.rebble.pebblekit2.common.model.PebbleDictionary
import io.rebble.pebblekit2.common.model.PebbleDictionaryItem
import io.rebble.pebblekit2.common.model.TransmissionResult
import io.rebble.pebblekit2.common.model.WatchIdentifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

data class PairedBluetoothDevice(
    val name: String,
    val address: String,
)

data class ActiveDestination(
    val name: String,
    val lat: Double,
    val lon: Double,
    val iconId: Int = ClairvoyanceProtocol.ICON_QUEST_MARKER,
    val sourcePoiId: String? = null,
    val isParking: Boolean = false,
    val fromWatch: Boolean = false,
    val startedAtMs: Long = System.currentTimeMillis(),
    val mapsConfirmedActive: Boolean = false,
    val externalQueryKey: String? = null,
    val externalConfidence: DestinationHintConfidence = DestinationHintConfidence.NONE,
)

data class ClairvoyanceUiState(
    val settings: ClairvoyanceSettings = ClairvoyanceSettings(),
    val watchActive: Boolean = false,
    val hasLocationPermission: Boolean = false,
    val hasBackgroundLocationPermission: Boolean = false,
    val hasBluetoothPermission: Boolean = false,
    val pairedBluetoothDevices: List<PairedBluetoothDevice> = emptyList(),
    val navListenerEnabled: Boolean = false,
    val mapsAccessibilityEnabled: Boolean = false,
    val mapsNavDetected: Boolean = false,
    val activeDestinationName: String? = null,
    val searchRadiusMeters: Int = ClairvoyanceProtocol.DEFAULT_SEARCH_RADIUS_M,
    val declinationDeg: Int = 0,
    val visiblePois: List<ClairvoyanceProtocol.NearbyPoi> = emptyList(),
    val lastFetchSource: String = "Standby",
    val lastError: String? = null,
)

/**
 * Clairvoyance module hosted inside RxDev Pebble Core.
 * Streams nearby OpenStreetMap POIs (Komoot Photon + Overpass), computes GeomagneticField
 * declination for Watch true-north accuracy, and optionally streams phone heading.
 */
class ClairvoyanceModule(
    context: Context,
    private val prefs: ClairvoyancePreferences,
    private val emulatorBridgeClient: EmulatorBridgeClient?,
    private val scope: CoroutineScope,
    private val placesClient: OsmPlacesClient = OsmPlacesClient(),
) : PebbleAppModule {

    private val appContext = context.applicationContext
    private val locationManager = appContext.getSystemService(LocationManager::class.java)
    private val sendMutex = Mutex()
    private val batchSendMutex = Mutex()
    private val sessionMutex = Mutex()
    private val fetchMutex = Mutex()
    private val navResolveMutex = Mutex()
    private val headingTracker = PhoneHeadingTracker(appContext) { deg ->
        scope.launch {
            sendPhoneHeadingIfNeeded(deg)
        }
    }

    override val id: String = MODULE_ID
    override val watchappUuid: UUID = ClairvoyanceProtocol.WATCHAPP_UUID

    private val _uiState = MutableStateFlow(
        ClairvoyanceUiState(
            settings = prefs.load(),
            hasLocationPermission = checkLocationPermission(),
            hasBackgroundLocationPermission = checkBackgroundLocationPermission(),
            hasBluetoothPermission = checkBluetoothPermission(),
            pairedBluetoothDevices = loadPairedBluetoothDevices(),
            navListenerEnabled = ClairvoyanceNavNotificationService.isServiceEnabled(appContext),
            mapsAccessibilityEnabled = RxShutterAccessibilityService.isConnected.value,
        ),
    )
    val uiState: StateFlow<ClairvoyanceUiState> = _uiState.asStateFlow()

    private val _summaryFlow = MutableStateFlow(buildSummary(_uiState.value))
    override val summaryFlow: StateFlow<PebbleModuleSummary> = _summaryFlow.asStateFlow()

    @Volatile
    private var activeWatch: WatchIdentifier? = null
    @Volatile
    private var watchOpen = false
    @Volatile
    private var sessionStartedAtMs = 0L
    @Volatile
    private var autoExpandOnLaunch = false
    @Volatile
    private var lastFetchLocation: Location? = null
    @Volatile
    private var lastFetchTimeMs = 0L
    @Volatile
    private var cachedCandidates: List<ClairvoyanceProtocol.NearbyPoi> = emptyList()
    @Volatile
    private var selectedPois: List<ClairvoyanceProtocol.NearbyPoi> = emptyList()
    @Volatile
    private var lastSentPois: List<ClairvoyanceProtocol.NearbyPoi> = emptyList()
    @Volatile
    private var activeDestination: ActiveDestination? = null
    @Volatile
    private var activeRadiusMeters: Int = ClairvoyanceProtocol.DEFAULT_SEARCH_RADIUS_M
    @Volatile
    private var lastFetchedRadiusMeters: Int = 0
    private var persistentSender: DefaultPebbleSender? = null
    private var fetchJob: Job? = null
    private var zoomDebounceJob: Job? = null
    private val excludedPoiIds = LinkedHashSet<String>()
    @Volatile
    private var pendingMapsLaunch: ActiveDestination? = null
    private var unlockReceiver: BroadcastReceiver? = null
    @Volatile
    private var lastFailedNavKey: String? = null
    @Volatile
    private var lastFailedNavAtMs: Long = 0L
    @Volatile
    private var pendingExternalNavRetry: Boolean = false

    private fun effectiveRadiusMeters(): Int = activeRadiusMeters

    private val locationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            if (!watchOpen) {
                stopCompassSession()
                return
            }
            scope.launch {
                handleLocationUpdate(location, forceFetch = false)
            }
        }

        @Deprecated("Deprecated in Android API 29")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }

    init {
        scope.launch {
            uiState.collect { st ->
                _summaryFlow.value = buildSummary(st)
            }
        }
        scope.launch(Dispatchers.IO) {
            MapsNavigationTracker.state.collect { snap ->
                handleMapsNavSnapshot(snap, forceRetry = false)
            }
        }
        scope.launch {
            RxShutterAccessibilityService.isConnected.collect { connected ->
                _uiState.update { it.copy(mapsAccessibilityEnabled = connected) }
            }
        }
    }

    override fun isReadyForWatch(): Boolean = prefs.load().enabled

    fun refreshStateFromPrefs() {
        val freshSettings = enforceTwoMinuteParkingClearIfElapsed()
        _uiState.update {
            it.copy(
                settings = freshSettings,
                hasLocationPermission = checkLocationPermission(),
                hasBackgroundLocationPermission = checkBackgroundLocationPermission(),
                hasBluetoothPermission = checkBluetoothPermission(),
                pairedBluetoothDevices = loadPairedBluetoothDevices(),
                navListenerEnabled = ClairvoyanceNavNotificationService.isServiceEnabled(appContext),
                mapsAccessibilityEnabled = RxShutterAccessibilityService.isConnected.value,
                mapsNavDetected = MapsNavigationTracker.state.value.navActive,
                activeDestinationName = activeDestination?.name,
            )
        }
    }

    fun refreshPairedDevices() {
        _uiState.update {
            it.copy(
                hasBluetoothPermission = checkBluetoothPermission(),
                pairedBluetoothDevices = loadPairedBluetoothDevices(),
            )
        }
    }

    fun selectParkingBluetoothDevice(device: PairedBluetoothDevice?) {
        ParkingClearWorker.cancel(appContext)
        val next = prefs.update { st ->
            st.copy(
                parkingBtAddress = device?.address,
                parkingBtName = device?.name,
                parkingBtConnectedSinceMs = 0L,
            )
        }
        _uiState.update { it.copy(settings = next) }
    }

    fun saveCurrentLocationAsParking() {
        scope.launch {
            val loc = BluetoothParkingReceiver.captureBestParkingLocation(
                context = appContext,
                timeoutMs = 10_000L,
                minSampleMs = 1_000L,
            ) ?: getBestLastKnownLocation()
            if (loc != null) {
                ParkingClearWorker.cancel(appContext)
                val next = prefs.update { st ->
                    st.copy(
                        savedParkingLat = loc.latitude,
                        savedParkingLon = loc.longitude,
                        savedParkingAtMs = System.currentTimeMillis(),
                        parkingBtConnectedSinceMs = 0L,
                    )
                }
                _uiState.update { it.copy(settings = next, lastError = null) }
                applyCurrentSelectionAndSend(locationOverride = loc)
            } else {
                _uiState.update { it.copy(lastError = "No GPS fix available to save parking") }
            }
        }
    }

    fun clearSavedParking() {
        ParkingClearWorker.cancel(appContext)
        val next = prefs.update { st ->
            st.copy(
                savedParkingLat = null,
                savedParkingLon = null,
                savedParkingAtMs = 0L,
            )
        }
        val clearDestToo = activeDestination?.isParking == true
        if (clearDestToo) {
            activeDestination = null
            ClairvoyanceNavNotificationService.exitMapsNavigation()
        }
        _uiState.update {
            it.copy(
                settings = next,
                activeDestinationName = if (clearDestToo) null else it.activeDestinationName,
            )
        }
        scope.launch {
            applyCurrentSelectionAndSend()
        }
    }

    fun onParkingStateChanged() {
        val next = enforceTwoMinuteParkingClearIfElapsed()
        _uiState.update { it.copy(settings = next) }
        scope.launch {
            applyCurrentSelectionAndSend()
        }
    }

    fun movePriority(index: Int, delta: Int) {
        updateSettings { st ->
            val list = st.priorityOrderIds.toMutableList()
            val targetIdx = index + delta
            if (index !in list.indices || targetIdx !in list.indices) return@updateSettings st
            val moved = list.removeAt(index)
            list.add(targetIdx, moved)
            st.copy(priorityOrderIds = list)
        }
    }

    fun resetPriorityOrder() {
        updateSettings { st ->
            st.copy(priorityOrderIds = ClairvoyanceProtocol.PoiCategory.DEFAULT_ORDER.map { it.id })
        }
    }

    fun clearDestination(exitMaps: Boolean = true) {
        val hadDest = activeDestination != null
        activeDestination = null
        pendingExternalNavRetry = false
        lastFailedNavKey = null
        cancelPendingMapsPrompt()
        MapsNavigationTracker.onManualClear()
        if (exitMaps) {
            ClairvoyanceNavNotificationService.exitMapsNavigation()
        }
        if (!hadDest) return
        _uiState.update { it.copy(activeDestinationName = null) }
        scope.launch {
            applyCurrentSelectionAndSend()
        }
    }

    fun updateSettings(transform: (ClairvoyanceSettings) -> ClairvoyanceSettings) {
        val next = prefs.update(transform)
        _uiState.update { it.copy(settings = next) }
        if (watchOpen) {
            syncHeadingTrackerState(next)
            scope.launch {
                applyCurrentSelectionAndSend()
            }
        }
    }

    fun triggerManualRefresh() {
        val loc = getBestLastKnownLocation()
        if (loc != null) {
            scope.launch {
                handleLocationUpdate(loc, forceFetch = true)
            }
        } else {
            refreshStateFromPrefs()
        }
    }

    override suspend fun onWatchAppOpened(watch: WatchIdentifier) {
        if (!isReadyForWatch()) return
        activeWatch = watch
        startCompassSession()
    }

    override suspend fun onWatchAppClosed(watch: WatchIdentifier) {
        stopCompassSession()
    }

    override suspend fun onWatchMessage(data: PebbleDictionary, watch: WatchIdentifier?) {
        if (!isReadyForWatch()) return
        if (watch != null) activeWatch = watch

        val msgType = data.getUInt(ClairvoyanceProtocol.KEY_MSG_TYPE)?.toUByte() ?: return
        if (msgType != ClairvoyanceProtocol.MSG_W2P_STOP) {
            watchOpen = true
        }
        when (msgType) {
            ClairvoyanceProtocol.MSG_W2P_START -> startCompassSession()
            ClairvoyanceProtocol.MSG_W2P_REFRESH -> {
                excludedPoiIds.clear()
                autoExpandOnLaunch = false
                val loc = getBestLastKnownLocation()
                if (loc != null) {
                    handleLocationUpdate(loc, forceFetch = true)
                } else {
                    startCompassSession()
                }
            }
            ClairvoyanceProtocol.MSG_W2P_STOP -> stopCompassSession()
            ClairvoyanceProtocol.MSG_W2P_SET_RANGE -> {
                autoExpandOnLaunch = false
                val requested = data.getUInt(ClairvoyanceProtocol.KEY_RANGE_M)?.toInt() ?: return
                activeRadiusMeters = if (requested <= 0) {
                    ClairvoyanceProtocol.DEFAULT_SEARCH_RADIUS_M
                } else {
                    requested.coerceIn(100, 15_000)
                }
                applyRangeChange(effectiveRadiusMeters())
            }
            ClairvoyanceProtocol.MSG_W2P_FIND_NEW -> handleFindNewPois()
            ClairvoyanceProtocol.MSG_W2P_SET_MAX_POIS -> {
                val requestedMax = data.getUInt(ClairvoyanceProtocol.KEY_MAX_POIS)?.toInt() ?: return
                val clamped = requestedMax.coerceIn(6, ClairvoyanceProtocol.MAX_POIS_PROTOCOL)
                val updated = prefs.update { it.copy(maxPois = clamped) }
                _uiState.update { it.copy(settings = updated) }
                val loc = getBestLastKnownLocation() ?: lastFetchLocation
                if (clamped > cachedCandidates.size && loc != null) {
                    handleLocationUpdate(loc, forceFetch = true)
                } else {
                    applyCurrentSelectionAndSend(locationOverride = loc)
                }
            }
            ClairvoyanceProtocol.MSG_W2P_SET_DEST -> {
                val idx = data.getUInt(ClairvoyanceProtocol.KEY_POI_INDEX)?.toInt() ?: return
                val target = lastSentPois.getOrNull(idx) ?: return
                if (!target.isDestination && target.lat != 0.0 && target.lon != 0.0) {
                    setDestination(
                        name = target.name,
                        lat = target.lat,
                        lon = target.lon,
                        iconId = target.iconId,
                        sourcePoiId = target.id,
                        isParking = target.isParking,
                        launchMaps = true,
                    )
                }
            }
            ClairvoyanceProtocol.MSG_W2P_CLEAR_DEST -> clearDestination(exitMaps = true)
            ClairvoyanceProtocol.MSG_W2P_SAVE_PARKING -> saveCurrentLocationAsParking()
            ClairvoyanceProtocol.MSG_W2P_SET_HEADING_MODE -> {
                val rawMode = data.getUInt(ClairvoyanceProtocol.KEY_HEADING_MODE)?.toInt() ?: return
                val normalized = if (rawMode == ClairvoyanceProtocol.HEADING_PHONE.toInt()) {
                    ClairvoyanceProtocol.HEADING_PHONE.toInt()
                } else {
                    ClairvoyanceProtocol.HEADING_WATCH.toInt()
                }
                val updated = prefs.update { it.copy(headingMode = normalized) }
                _uiState.update { it.copy(settings = updated) }
                syncHeadingTrackerState(updated)
                applyCurrentSelectionAndSend()
            }
        }
    }

    suspend fun launchWatchapp(): Boolean {
        if (emulatorBridgeClient?.isEnabled == true) {
            return emulatorBridgeClient.connectedWatchName.value != null
        }
        val sender = runCatching { DefaultPebbleSender(appContext) }.getOrNull() ?: return false
        return try {
            val res = sender.startAppOnTheWatch(watchappUuid, null)
            res != null && res.values.any { it is TransmissionResult.Success }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to launch Clairvoyance on watch", t)
            false
        } finally {
            runCatching { sender.close() }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun startCompassSession() = sessionMutex.withLock {
        val now = System.currentTimeMillis()
        if (watchOpen && (now - sessionStartedAtMs) < 3_000L) {
            if (selectedPois.isNotEmpty() || activeDestination != null || prefs.load().hasSavedParking) {
                applyCurrentSelectionAndSend()
            } else if (fetchJob?.isActive == true) {
                sendStatus(ClairvoyanceProtocol.STATUS_SEARCHING, "Scanning map...")
            }
            return@withLock
        }

        watchOpen = true
        sessionStartedAtMs = now
        autoExpandOnLaunch = true
        excludedPoiIds.clear()
        val st = enforceTwoMinuteParkingClearIfElapsed()
        val hasPerm = checkLocationPermission()
        _uiState.update {
            it.copy(
                watchActive = true,
                settings = st,
                hasLocationPermission = hasPerm,
                lastError = null,
            )
        }

        if (!hasPerm) {
            sendStatus(ClairvoyanceProtocol.STATUS_NEEDS_PERMISSION, "Grant Location in Core")
            _uiState.update { it.copy(lastError = "Location permission required") }
            return@withLock
        }

        locationManager?.let { lm ->
            runCatching {
                lm.removeUpdates(locationListener)
                if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                    lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 2000L, 5f, locationListener, Looper.getMainLooper())
                }
                if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                    lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 4000L, 10f, locationListener, Looper.getMainLooper())
                }
            }.onFailure { err ->
                Log.w(TAG, "Failed registering location updates", err)
            }
        }

        syncHeadingTrackerState(st)

        val initialLoc = getBestLastKnownLocation()
        ClairvoyanceNavNotificationService.refreshNow()
        RxShutterAccessibilityService.instance?.inspectMapsWindowNow()
        scope.launch(Dispatchers.IO) {
            handleMapsNavSnapshot(
                snap = MapsNavigationTracker.state.value,
                forceRetry = true,
                locationOverride = initialLoc,
            )
        }

        if (cachedCandidates.isNotEmpty() || activeDestination != null || st.hasSavedParking) {
            applyCurrentSelectionAndSend(locationOverride = initialLoc)
        } else {
            sendStatus(ClairvoyanceProtocol.STATUS_SEARCHING, "Scanning map...")
        }

        if (initialLoc != null) {
            handleLocationUpdate(initialLoc, forceFetch = true)
        } else if (cachedCandidates.isEmpty()) {
            sendStatus(ClairvoyanceProtocol.STATUS_SEARCHING, "Waiting for GPS...")
        }
    }

    private fun stopCompassSession() {
        watchOpen = false
        sessionStartedAtMs = 0L
        autoExpandOnLaunch = false
        excludedPoiIds.clear()
        activeRadiusMeters = ClairvoyanceProtocol.DEFAULT_SEARCH_RADIUS_M
        lastFetchedRadiusMeters = 0
        zoomDebounceJob?.cancel()
        zoomDebounceJob = null
        fetchJob?.cancel()
        fetchJob = null
        headingTracker.stop()
        runCatching { locationManager?.removeUpdates(locationListener) }
        runCatching { persistentSender?.close() }
        persistentSender = null
        _uiState.update { it.copy(watchActive = false) }
    }

    private fun syncHeadingTrackerState(settings: ClairvoyanceSettings) {
        val mode = settings.headingMode.toUByte()
        if (watchOpen && mode == ClairvoyanceProtocol.HEADING_PHONE) {
            headingTracker.start()
        } else {
            headingTracker.stop()
        }
    }

    private suspend fun handleLocationUpdate(location: Location, forceFetch: Boolean) {
        val decl = headingTracker.updateDeclination(location.latitude, location.longitude, location.altitude)
        val now = System.currentTimeMillis()
        val settings = prefs.load()
        syncHeadingTrackerState(settings)

        val activeRadius = effectiveRadiusMeters()
        val prevLoc = lastFetchLocation
        val movedMeters = if (prevLoc != null) prevLoc.distanceTo(location) else Float.MAX_VALUE
        val minRefetchDist = (activeRadius * 0.30f).coerceAtLeast(60f)
        val elapsedMs = now - lastFetchTimeMs
        val shouldFetch = forceFetch ||
            cachedCandidates.isEmpty() ||
            movedMeters >= minRefetchDist ||
            elapsedMs >= 45_000L

        var launchedFetch = false
        if (shouldFetch) {
            fetchMutex.withLock {
                if (fetchJob?.isActive != true) {
                    lastFetchLocation = location
                    lastFetchTimeMs = now
                    fetchJob = scope.launch(Dispatchers.IO) {
                        fetchAndDispatchPois(location, decl, settings)
                    }
                    launchedFetch = true
                }
            }
        }
        if (!launchedFetch && (selectedPois.isNotEmpty() || activeDestination != null || settings.hasSavedParking) && watchOpen) {
            applyCurrentSelectionAndSend(locationOverride = location, declOverride = decl)
        }
        val navSnap = MapsNavigationTracker.state.value
        if (navSnap.navActive && (activeDestination == null || pendingExternalNavRetry)) {
            scope.launch(Dispatchers.IO) {
                handleMapsNavSnapshot(
                    snap = navSnap,
                    forceRetry = false,
                    locationOverride = location,
                )
            }
        }
    }

    private suspend fun applyRangeChange(targetRadius: Int) {
        val loc = getBestLastKnownLocation() ?: lastFetchLocation
        val decl = _uiState.value.declinationDeg
        val settings = prefs.load()
        if (loc != null && (cachedCandidates.isNotEmpty() || activeDestination != null || settings.hasSavedParking)) {
            applyCurrentSelectionAndSend(locationOverride = loc, declOverride = decl)
        }
        if (loc == null || (cachedCandidates.isNotEmpty() && targetRadius <= lastFetchedRadiusMeters)) {
            return
        }

        zoomDebounceJob?.cancel()
        zoomDebounceJob = scope.launch(Dispatchers.IO) {
            delay(400L)
            fetchMutex.withLock {
                fetchJob?.cancel()
                lastFetchLocation = loc
                lastFetchTimeMs = System.currentTimeMillis()
                fetchJob = scope.launch(Dispatchers.IO) {
                    fetchAndDispatchPois(loc, decl, settings, radiusOverride = targetRadius)
                }
            }
        }
    }

    private suspend fun applyCurrentSelectionAndSend(
        locationOverride: Location? = null,
        declOverride: Int? = null,
    ) {
        if (!watchOpen) return
        val loc = locationOverride ?: getBestLastKnownLocation() ?: lastFetchLocation ?: return
        val decl = declOverride ?: _uiState.value.declinationDeg
        val settings = prefs.load()
        val radius = effectiveRadiusMeters()
        val relativeCandidates = ClairvoyanceProtocol.recalculateRelative(
            cachedCandidates,
            loc.latitude,
            loc.longitude,
        )
        val destPoi = buildDestinationPoi(loc.latitude, loc.longitude)
        val parkingPoi = buildParkingPoi(loc.latitude, loc.longitude)
        val chosen = ClairvoyanceProtocol.selectPrioritizedPois(
            candidates = relativeCandidates,
            maxPois = settings.maxPois,
            rangeMeters = radius,
            priorityOrder = settings.resolvedPriorityOrder(),
            destination = destPoi,
            parking = parkingPoi,
            excludedIds = excludedPoiIds,
        )
        selectedPois = chosen
        _uiState.update {
            it.copy(
                declinationDeg = decl,
                searchRadiusMeters = radius,
                activeDestinationName = activeDestination?.name,
                visiblePois = chosen,
                lastError = null,
            )
        }
        if (watchOpen) {
            sendStateAndPoisToWatch(
                declinationDeg = decl,
                rangeMeters = radius,
                headingMode = settings.headingMode.toUByte(),
                pois = chosen,
            )
        }
    }

    private fun buildDestinationPoi(userLat: Double, userLon: Double): ClairvoyanceProtocol.NearbyPoi? {
        val dest = activeDestination ?: return null
        val dist = ClairvoyanceProtocol.haversineMeters(userLat, userLon, dest.lat, dest.lon)
            .roundToInt()
            .coerceIn(0, 65535)
        val bearing = ClairvoyanceProtocol.initialBearingDeg(userLat, userLon, dest.lat, dest.lon)
            .roundToInt()
            .mod(360)
        return ClairvoyanceProtocol.NearbyPoi(
            id = dest.sourcePoiId ?: "active_destination",
            name = dest.name.ifBlank { "Destination" },
            lat = dest.lat,
            lon = dest.lon,
            iconId = if (dest.isParking) ClairvoyanceProtocol.ICON_PARKING_CAR else dest.iconId,
            bearingDeg = bearing,
            distanceMeters = dist,
            primaryType = if (dest.isParking) "parking" else "destination",
            category = ClairvoyanceProtocol.PoiCategory.FOOD,
            priorityRank = 0,
            isDestination = true,
            isParking = dest.isParking,
        )
    }

    private fun buildParkingPoi(userLat: Double, userLon: Double): ClairvoyanceProtocol.NearbyPoi? {
        val st = enforceTwoMinuteParkingClearIfElapsed()
        val lat = st.savedParkingLat ?: return null
        val lon = st.savedParkingLon ?: return null
        val dist = ClairvoyanceProtocol.haversineMeters(userLat, userLon, lat, lon)
            .roundToInt()
            .coerceIn(0, 65535)
        val bearing = ClairvoyanceProtocol.initialBearingDeg(userLat, userLon, lat, lon)
            .roundToInt()
            .mod(360)
        return ClairvoyanceProtocol.NearbyPoi(
            id = ClairvoyanceProtocol.PARKING_POI_ID,
            name = "Parked Car",
            lat = lat,
            lon = lon,
            iconId = ClairvoyanceProtocol.ICON_PARKING_CAR,
            bearingDeg = bearing,
            distanceMeters = dist,
            primaryType = "parking",
            category = ClairvoyanceProtocol.PoiCategory.SERVICES,
            priorityRank = 0,
            isDestination = false,
            isParking = true,
        )
    }

    private fun enforceTwoMinuteParkingClearIfElapsed(): ClairvoyanceSettings {
        val cur = prefs.load()
        val since = cur.parkingBtConnectedSinceMs
        if (cur.hasSavedParking && since > 0L && (System.currentTimeMillis() - since) >= ParkingClearWorker.CLEAR_DELAY_MS) {
            ParkingClearWorker.cancel(appContext)
            return prefs.update {
                it.copy(
                    savedParkingLat = null,
                    savedParkingLon = null,
                    savedParkingAtMs = 0L,
                )
            }
        }
        return cur
    }

    fun setDestination(
        name: String,
        lat: Double,
        lon: Double,
        iconId: Int = ClairvoyanceProtocol.ICON_QUEST_MARKER,
        sourcePoiId: String? = null,
        isParking: Boolean = false,
        launchMaps: Boolean,
    ) {
        val dest = ActiveDestination(
            name = name.ifBlank { "Destination" },
            lat = lat,
            lon = lon,
            iconId = if (isParking) ClairvoyanceProtocol.ICON_PARKING_CAR else iconId,
            sourcePoiId = sourcePoiId,
            isParking = isParking,
            fromWatch = launchMaps,
            startedAtMs = System.currentTimeMillis(),
            mapsConfirmedActive = false,
        )
        activeDestination = dest
        pendingExternalNavRetry = false
        lastFailedNavKey = null
        if (launchMaps) {
            MapsNavigationTracker.onWatchLaunchedDestination(dest.name, dest.startedAtMs)
        }
        _uiState.update { it.copy(activeDestinationName = dest.name) }
        scope.launch {
            applyCurrentSelectionAndSend()
        }
        if (launchMaps) {
            scope.launch {
                launchGoogleMapsNavigationAsync(dest)
            }
        }
    }

    private fun buildMapsIntents(lat: Double, lon: Double, label: String): Pair<Intent, Intent> {
        val navUri = Uri.parse("google.navigation:q=$lat,$lon")
        val mapsIntent = Intent(Intent.ACTION_VIEW, navUri).apply {
            setPackage(ClairvoyanceNavNotificationService.MAPS_PACKAGE)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
        }
        val encoded = Uri.encode(label.ifBlank { "Destination" })
        val geoIntent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lon?q=$lat,$lon($encoded)")).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
        }
        return mapsIntent to geoIntent
    }

    private fun tryStartMapsActivity(dest: ActiveDestination): Boolean {
        val (mapsIntent, geoIntent) = buildMapsIntents(dest.lat, dest.lon, dest.name)
        val launchCtx: Context = RxShutterAccessibilityService.instance ?: appContext
        val launched = runCatching {
            launchCtx.startActivity(mapsIntent)
            true
        }.getOrDefault(false)
        if (launched) return true

        return runCatching {
            launchCtx.startActivity(geoIntent)
            true
        }.onFailure { err ->
            Log.w(TAG, "Unable to launch Google Maps for navigation", err)
        }.getOrDefault(false)
    }

    @Suppress("DEPRECATION")
    private suspend fun launchGoogleMapsNavigationAsync(dest: ActiveDestination) {
        val pm = appContext.getSystemService(PowerManager::class.java)
        val wasOff = pm != null && !pm.isInteractive
        runCatching {
            pm?.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                "RxDevPebbleCore:ClairvoyanceNavWake",
            )?.acquire(4000L)
        }.onFailure { err ->
            Log.w(TAG, "Destination WakeLock failed", err)
        }
        if (wasOff) {
            delay(250L)
        }

        val km = appContext.getSystemService(KeyguardManager::class.java)
        val isLocked = km?.isKeyguardLocked == true
        val hasA11y = RxShutterAccessibilityService.instance != null
        val launched = tryStartMapsActivity(dest)

        if (isLocked || !launched || !hasA11y) {
            pendingMapsLaunch = dest
            registerUnlockReceiver()
            postMapsFallbackNotification(dest)
        }
    }

    private fun registerUnlockReceiver() {
        if (unlockReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action != Intent.ACTION_USER_PRESENT) return
                val pending = pendingMapsLaunch
                unregisterUnlockReceiver()
                if (pending != null &&
                    System.currentTimeMillis() - pending.startedAtMs <= 10 * 60_000L
                ) {
                    val activeCur = activeDestination
                    if (activeCur != null && !activeCur.mapsConfirmedActive && activeCur.lat == pending.lat && activeCur.lon == pending.lon) {
                        tryStartMapsActivity(pending)
                    }
                }
                pendingMapsLaunch = null
                cancelMapsFallbackNotification()
            }
        }
        runCatching {
            ContextCompat.registerReceiver(
                appContext,
                receiver,
                IntentFilter(Intent.ACTION_USER_PRESENT),
                ContextCompat.RECEIVER_EXPORTED,
            )
            unlockReceiver = receiver
        }.onFailure { err ->
            Log.w(TAG, "Failed registering unlock receiver", err)
        }
    }

    private fun unregisterUnlockReceiver() {
        val receiver = unlockReceiver ?: return
        unlockReceiver = null
        runCatching { appContext.unregisterReceiver(receiver) }
    }

    private fun postMapsFallbackNotification(dest: ActiveDestination) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val nm = appContext.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(NAV_NOTIF_CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                NAV_NOTIF_CHANNEL_ID,
                "Clairvoyance Navigation",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "Tap to start Google Maps navigation set from Pebble"
            }
            nm.createNotificationChannel(channel)
        }

        val (mapsIntent, _) = buildMapsIntents(dest.lat, dest.lon, dest.name)
        val pi = PendingIntent.getActivity(
            appContext,
            NAV_NOTIF_ID,
            mapsIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(appContext, NAV_NOTIF_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_map)
            .setContentTitle("Navigate to ${dest.name}")
            .setContentText("Tap to open Google Maps navigation")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .build()
        runCatching { nm.notify(NAV_NOTIF_ID, notification) }
    }

    private fun cancelMapsFallbackNotification() {
        runCatching {
            appContext.getSystemService(NotificationManager::class.java)?.cancel(NAV_NOTIF_ID)
        }
    }

    private fun cancelPendingMapsPrompt() {
        pendingMapsLaunch = null
        unregisterUnlockReceiver()
        cancelMapsFallbackNotification()
    }

    private suspend fun handleMapsNavSnapshot(
        snap: MapsNavigationSnapshot,
        forceRetry: Boolean,
        locationOverride: Location? = null,
    ) = navResolveMutex.withLock {
        if (!watchOpen) return@withLock
        _uiState.update { it.copy(mapsNavDetected = snap.navActive) }

        val currentDest = activeDestination
        if (!snap.navActive) {
            pendingExternalNavRetry = false
            lastFailedNavKey = null
            if (currentDest != null) {
                val graceOk = !currentDest.fromWatch ||
                    (currentDest.mapsConfirmedActive && System.currentTimeMillis() - currentDest.startedAtMs > 5_000L)
                val canAutoClear = ClairvoyanceNavNotificationService.isServiceEnabled(appContext) ||
                    RxShutterAccessibilityService.isConnected.value
                if (graceOk && canAutoClear) {
                    activeDestination = null
                    cancelPendingMapsPrompt()
                    _uiState.update { it.copy(activeDestinationName = null) }
                    if (watchOpen) {
                        applyCurrentSelectionAndSend(locationOverride = locationOverride)
                    }
                }
            }
            return@withLock
        }

        if (currentDest != null && !currentDest.mapsConfirmedActive) {
            activeDestination = currentDest.copy(mapsConfirmedActive = true)
            cancelPendingMapsPrompt()
        }

        val query = snap.destinationQuery?.trim()?.takeIf { it.isNotEmpty() } ?: return@withLock
        val displayName = snap.destinationDisplayName?.trim()?.takeIf { it.isNotEmpty() } ?: query
        val normQuery = normalizePlaceQuery(query)
        val queryKey = "$normQuery|${snap.navSessionId}"

        val curAfterConfirm = activeDestination
        val shouldResolve = when {
            curAfterConfirm == null -> true
            curAfterConfirm.fromWatch -> {
                snap.destinationConfidence == DestinationHintConfidence.HIGH &&
                    snap.destinationUpdatedAtMs > curAfterConfirm.startedAtMs + 4_000L &&
                    normalizePlaceQuery(displayName) != normalizePlaceQuery(curAfterConfirm.name)
            }
            else -> {
                normQuery != curAfterConfirm.externalQueryKey &&
                    (
                        snap.destinationConfidence.ordinal >= curAfterConfirm.externalConfidence.ordinal ||
                            snap.destinationUpdatedAtMs > curAfterConfirm.startedAtMs + 3_000L
                        )
            }
        }
        if (!shouldResolve) {
            return@withLock
        }

        val now = System.currentTimeMillis()
        if (!forceRetry && queryKey == lastFailedNavKey && (now - lastFailedNavAtMs) < 10_000L) {
            return@withLock
        }

        val loc = locationOverride ?: getBestLastKnownLocation() ?: lastFetchLocation
        if (loc == null) {
            pendingExternalNavRetry = true
            return@withLock
        }

        val resolved = resolveDestinationPlace(
            query = query,
            displayName = displayName,
            loc = loc,
            expectedRouteDistanceMeters = snap.remainingDistanceMeters,
        )
        if (resolved != null) {
            val resolvedIcon = if (resolved.iconId in 2..62) {
                resolved.iconId
            } else {
                ClairvoyanceProtocol.ICON_QUEST_MARKER
            }
            val nextDest = ActiveDestination(
                name = displayName.ifBlank { resolved.name },
                lat = resolved.lat,
                lon = resolved.lon,
                iconId = resolvedIcon,
                sourcePoiId = resolved.id.takeIf { it.isNotBlank() },
                isParking = false,
                fromWatch = false,
                startedAtMs = System.currentTimeMillis(),
                mapsConfirmedActive = true,
                externalQueryKey = normQuery,
                externalConfidence = snap.destinationConfidence,
            )
            activeDestination = nextDest
            pendingExternalNavRetry = false
            lastFailedNavKey = null
            _uiState.update { it.copy(activeDestinationName = nextDest.name) }
            applyCurrentSelectionAndSend(locationOverride = loc)
        } else {
            lastFailedNavKey = queryKey
            lastFailedNavAtMs = now
            pendingExternalNavRetry = true
        }
    }

    private suspend fun resolveDestinationPlace(
        query: String,
        displayName: String,
        loc: Location,
        expectedRouteDistanceMeters: Int?,
    ): ClairvoyanceProtocol.NearbyPoi? {
        val normDisplay = normalizePlaceQuery(displayName)
        val normQuery = normalizePlaceQuery(query)
        if (normQuery == "home" || normQuery == "work") {
            return null
        }

        // 1) Fast exact/strong local cache match
        if (cachedCandidates.isNotEmpty()) {
            val relCached = ClairvoyanceProtocol.recalculateRelative(cachedCandidates, loc.latitude, loc.longitude)
            val cacheMatches = relCached.filter { cand ->
                val normCand = normalizePlaceQuery(cand.name)
                val nameHit = normCand.isNotEmpty() && (
                    normCand == normDisplay ||
                        normCand == normQuery ||
                        (normDisplay.length >= 4 && (normCand.contains(normDisplay) || normDisplay.contains(normCand)))
                    )
                if (!nameHit) return@filter false
                if (expectedRouteDistanceMeters != null && expectedRouteDistanceMeters > 800) {
                    val minDist = (expectedRouteDistanceMeters * 0.25).toInt()
                    val maxDist = (expectedRouteDistanceMeters * 1.35 + 600.0).toInt()
                    cand.distanceMeters in minDist..maxDist
                } else {
                    true
                }
            }
            if (cacheMatches.isNotEmpty()) {
                val pick = MapsNavigationParser.pickBestDestinationCandidate(
                    cacheMatches,
                    displayName,
                    expectedRouteDistanceMeters,
                )
                if (pick != null) return pick
            }
        }

        // 2) Komoot Photon text search (free OpenStreetMap search)
        val pRes = placesClient.searchTextPhotonOsm(
            query = query,
            lat = loc.latitude,
            lon = loc.longitude,
            limit = 5,
        )
        val pPick = MapsNavigationParser.pickBestDestinationCandidate(
            pRes.getOrDefault(emptyList()),
            displayName,
            expectedRouteDistanceMeters,
        )
        if (pPick != null) return pPick

        // 3) Android Geocoder final fallback (good for raw street addresses)
        if (Geocoder.isPresent()) {
            @Suppress("DEPRECATION")
            val geoAddresses = runCatching {
                Geocoder(appContext, Locale.getDefault()).getFromLocationName(
                    query,
                    5,
                    (loc.latitude - 1.5).coerceAtLeast(-89.9),
                    (loc.longitude - 1.5).coerceAtLeast(-179.9),
                    (loc.latitude + 1.5).coerceAtMost(89.9),
                    (loc.longitude + 1.5).coerceAtMost(179.9),
                )
            }.getOrNull().orEmpty()

            if (geoAddresses.isNotEmpty()) {
                val geoPois = geoAddresses.mapIndexed { idx, addr ->
                    val dist = ClairvoyanceProtocol.haversineMeters(loc.latitude, loc.longitude, addr.latitude, addr.longitude)
                        .roundToInt()
                        .coerceIn(0, 65535)
                    val bearing = ClairvoyanceProtocol.initialBearingDeg(loc.latitude, loc.longitude, addr.latitude, addr.longitude)
                        .roundToInt()
                        .mod(360)
                    val label = addr.featureName?.takeIf { it.isNotBlank() } ?: displayName
                    ClairvoyanceProtocol.NearbyPoi(
                        id = "geo_$idx",
                        name = label,
                        lat = addr.latitude,
                        lon = addr.longitude,
                        iconId = ClairvoyanceProtocol.ICON_QUEST_MARKER,
                        bearingDeg = bearing,
                        distanceMeters = dist,
                    )
                }
                val geoPick = MapsNavigationParser.pickBestDestinationCandidate(
                    geoPois,
                    displayName,
                    expectedRouteDistanceMeters,
                )
                if (geoPick != null) return geoPick
            }
        }
        return null
    }

    private fun normalizePlaceQuery(raw: String): String {
        return raw.lowercase(Locale.US)
            .replace(Regex("""[^a-z0-9]+"""), " ")
            .trim()
    }

    private suspend fun handleFindNewPois() {
        val loc = getBestLastKnownLocation() ?: lastFetchLocation ?: return
        val radius = effectiveRadiusMeters()
        val decl = headingTracker.updateDeclination(loc.latitude, loc.longitude, loc.altitude)
        val settings = prefs.load()

        for (poi in lastSentPois + selectedPois) {
            if (!poi.isDestination && !poi.isParking && poi.id.isNotBlank()) {
                excludedPoiIds.add(poi.id)
            }
        }

        val unseenCount = ClairvoyanceProtocol.recalculateRelative(cachedCandidates, loc.latitude, loc.longitude)
            .count { !it.isDestination && !it.isParking && it.id !in excludedPoiIds && it.distanceMeters <= radius }

        if (unseenCount < 5) {
            val extraRes = placesClient.searchNearbyOsmOverpass(
                lat = loc.latitude,
                lon = loc.longitude,
                radiusMeters = radius,
                limit = 160,
            )
            extraRes.onSuccess { fresh ->
                val relFresh = ClairvoyanceProtocol.recalculateRelative(fresh, loc.latitude, loc.longitude)
                val relExisting = ClairvoyanceProtocol.recalculateRelative(cachedCandidates, loc.latitude, loc.longitude)
                    .filter { it.distanceMeters <= 15_000 }
                cachedCandidates = (relFresh + relExisting)
                    .distinctBy { it.id.ifBlank { "${it.name}:${it.lat}:${it.lon}" } }
                    .take(200)
            }
        }

        val remainingUnseen = ClairvoyanceProtocol.recalculateRelative(cachedCandidates, loc.latitude, loc.longitude)
            .count { !it.isDestination && !it.isParking && it.id !in excludedPoiIds && it.distanceMeters <= radius }
        if (remainingUnseen == 0) {
            excludedPoiIds.clear()
        }
        applyCurrentSelectionAndSend(locationOverride = loc, declOverride = decl)
    }

    private suspend fun fetchAndDispatchPois(
        location: Location,
        decl: Int,
        settings: ClairvoyanceSettings,
        radiusOverride: Int? = null,
    ) {
        var radius = radiusOverride ?: effectiveRadiusMeters()
        var expandAttempts = 0

        while (true) {
            val sourceLabel = "OpenStreetMap"
            val result = placesClient.searchNearbyOpenStreetMap(
                lat = location.latitude,
                lon = location.longitude,
                radiusMeters = radius,
                limit = 160,
            )

            if (result.isSuccess) {
                val candidates = result.getOrThrow()
                lastFetchedRadiusMeters = radius
                val existingRel = ClairvoyanceProtocol.recalculateRelative(cachedCandidates, location.latitude, location.longitude)
                    .filter { it.distanceMeters <= 15_000 }
                val newRel = ClairvoyanceProtocol.recalculateRelative(candidates, location.latitude, location.longitude)
                val relativeCandidates = (newRel + existingRel)
                    .distinctBy { it.id.ifBlank { "${it.name}:${it.lat}:${it.lon}" } }
                    .take(200)
                cachedCandidates = relativeCandidates
                val destPoi = buildDestinationPoi(location.latitude, location.longitude)
                val parkingPoi = buildParkingPoi(location.latitude, location.longitude)
                val chosen = ClairvoyanceProtocol.selectPrioritizedPois(
                    candidates = relativeCandidates,
                    maxPois = settings.maxPois,
                    rangeMeters = radius,
                    priorityOrder = settings.resolvedPriorityOrder(),
                    destination = destPoi,
                    parking = parkingPoi,
                    excludedIds = excludedPoiIds,
                )

                val shouldContinueExpand = autoExpandOnLaunch &&
                    radius < AUTO_EXPAND_STEPS.last() &&
                    expandAttempts < 4 &&
                    ((expandAttempts == 0 && chosen.size < 5) || (expandAttempts > 0 && chosen.size <= 5))
                if (shouldContinueExpand) {
                    val nextRadius = AUTO_EXPAND_STEPS.firstOrNull { it > radius }
                    if (nextRadius != null) {
                        activeRadiusMeters = nextRadius
                        radius = nextRadius
                        expandAttempts++
                        delay(150L)
                        continue
                    }
                }

                autoExpandOnLaunch = false
                selectedPois = chosen

                _uiState.update {
                    it.copy(
                        declinationDeg = decl,
                        searchRadiusMeters = radius,
                        activeDestinationName = activeDestination?.name,
                        visiblePois = chosen,
                        lastFetchSource = "$sourceLabel (${ClairvoyanceProtocol.formatDistanceImperial(radius)})",
                        lastError = null,
                    )
                }

                if (watchOpen) {
                    sendStateAndPoisToWatch(
                        declinationDeg = decl,
                        rangeMeters = radius,
                        headingMode = settings.headingMode.toUByte(),
                        pois = chosen,
                    )
                    if (chosen.isEmpty()) {
                        sendStatus(ClairvoyanceProtocol.STATUS_READY, "No places in range")
                    }
                }
                return
            } else {
                autoExpandOnLaunch = false
                val err = result.exceptionOrNull() ?: java.io.IOException("Map lookup failed")
                if (err is CancellationException) throw err
                Log.w(TAG, "Nearby POI fetch failed via $sourceLabel", err)
                _uiState.update {
                    it.copy(
                        lastFetchSource = "$sourceLabel failed",
                        lastError = err.message ?: "Map lookup failed",
                    )
                }
                if (watchOpen) {
                    if (cachedCandidates.isNotEmpty() || activeDestination != null || settings.hasSavedParking) {
                        applyCurrentSelectionAndSend(locationOverride = location, declOverride = decl)
                    } else {
                        sendStatus(ClairvoyanceProtocol.STATUS_ERROR, formatShortWatchError(err))
                    }
                }
                return
            }
        }
    }

    private fun formatShortWatchError(err: Throwable): String {
        val msg = err.message.orEmpty()
        return when {
            msg.contains("HTTP 429", ignoreCase = true) -> "Map busy, tap Select"
            err is java.net.UnknownHostException -> "No internet"
            err is java.net.SocketTimeoutException -> "Map timeout, tap Select"
            else -> "Map lookup failed"
        }
    }

    @SuppressLint("MissingPermission")
    private fun getBestLastKnownLocation(): Location? {
        if (!checkLocationPermission()) return null
        val lm = locationManager ?: return null
        val gps = runCatching { lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) }.getOrNull()
        val net = runCatching { lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) }.getOrNull()
        val passive = runCatching { lm.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER) }.getOrNull()
        return listOfNotNull(gps, net, passive).maxByOrNull { it.time }
    }

    private fun checkLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    private fun checkBackgroundLocationPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return true
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun checkBluetoothPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.BLUETOOTH_CONNECT,
        ) == PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    private fun loadPairedBluetoothDevices(): List<PairedBluetoothDevice> {
        if (!checkBluetoothPermission()) return emptyList()
        val adapter = runCatching {
            appContext.getSystemService(BluetoothManager::class.java)?.adapter
        }.getOrNull() ?: return emptyList()
        return runCatching {
            adapter.bondedDevices.orEmpty()
                .mapNotNull { dev ->
                    val addr = runCatching { dev.address }.getOrNull()?.trim().orEmpty()
                    if (addr.isEmpty()) return@mapNotNull null
                    val devName = runCatching { dev.name }.getOrNull()?.trim()
                        ?.takeIf { it.isNotEmpty() } ?: addr
                    PairedBluetoothDevice(name = devName, address = addr)
                }
                .sortedBy { it.name.lowercase(Locale.getDefault()) }
        }.getOrDefault(emptyList())
    }

    private suspend fun sendStateAndPoisToWatch(
        declinationDeg: Int,
        rangeMeters: Int,
        headingMode: UByte,
        pois: List<ClairvoyanceProtocol.NearbyPoi>,
    ) = batchSendMutex.withLock {
        val currentSettings = prefs.load()
        val currentMaxPois = currentSettings.maxPois.coerceIn(6, ClairvoyanceProtocol.MAX_POIS_PROTOCOL)
        val keepBacklightByte: UByte = if (currentSettings.keepBacklightOn) 1u else 0u
        lastSentPois = pois.take(ClairvoyanceProtocol.MAX_POIS_PROTOCOL)
        val chunks = ClairvoyanceProtocol.packPoiBatches(lastSentPois, maxBytesPerChunk = ClairvoyanceProtocol.MAX_BATCH_BYTES)
        for ((idx, chunkBytes) in chunks.withIndex()) {
            val dict: PebbleDictionary = mapOf(
                ClairvoyanceProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(ClairvoyanceProtocol.MSG_P2W_POI_BATCH),
                ClairvoyanceProtocol.KEY_DECLINATION to PebbleDictionaryItem.Int16(declinationDeg.toShort()),
                ClairvoyanceProtocol.KEY_RANGE_M to PebbleDictionaryItem.UInt16(rangeMeters.coerceIn(50, 65535).toUShort()),
                ClairvoyanceProtocol.KEY_SPEED_TIER to PebbleDictionaryItem.UInt8(0u),
                ClairvoyanceProtocol.KEY_HEADING_MODE to PebbleDictionaryItem.UInt8(headingMode),
                ClairvoyanceProtocol.KEY_MAX_POIS to PebbleDictionaryItem.UInt8(currentMaxPois.toUByte()),
                ClairvoyanceProtocol.KEY_KEEP_BACKLIGHT to PebbleDictionaryItem.UInt8(keepBacklightByte),
                ClairvoyanceProtocol.KEY_BATCH_APPEND to PebbleDictionaryItem.UInt8(if (idx == 0) 0u else 1u),
                ClairvoyanceProtocol.KEY_POI_BATCH to PebbleDictionaryItem.Bytes(chunkBytes),
            )
            sendDictionary(dict)
            if (idx + 1 < chunks.size) {
                delay(40L)
            }
        }
    }

    private suspend fun sendPhoneHeadingIfNeeded(headingDeg: Int) {
        if (!watchOpen) return
        val mode = prefs.load().headingMode.toUByte()
        if (mode != ClairvoyanceProtocol.HEADING_PHONE) return

        val dict: PebbleDictionary = mapOf(
            ClairvoyanceProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(ClairvoyanceProtocol.MSG_P2W_HEADING),
            ClairvoyanceProtocol.KEY_PHONE_HEADING to PebbleDictionaryItem.UInt16(headingDeg.mod(360).toUShort()),
        )
        sendDictionary(dict)
    }

    private suspend fun sendStatus(status: UByte, message: String) {
        val dict: PebbleDictionary = mapOf(
            ClairvoyanceProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(ClairvoyanceProtocol.MSG_P2W_STATUS),
            ClairvoyanceProtocol.KEY_STATUS to PebbleDictionaryItem.UInt8(status),
            ClairvoyanceProtocol.KEY_TEXT to PebbleDictionaryItem.Text(message.take(35)),
        )
        sendDictionary(dict)
    }

    private suspend fun sendDictionary(data: PebbleDictionary): Boolean {
        if (emulatorBridgeClient?.isEnabled == true) {
            return emulatorBridgeClient.sendDictionary(watchappUuid, data)
        }
        return sendMutex.withLock {
            val sender = persistentSender ?: runCatching { DefaultPebbleSender(appContext) }.getOrNull()
                ?.also { persistentSender = it } ?: return@withLock false
            val watches = activeWatch?.let { listOf(it) }
            try {
                val res = sender.sendDataToPebble(watchappUuid, data, watches)
                res != null && res.values.any { it is TransmissionResult.Success }
            } catch (t: Throwable) {
                Log.w(TAG, "Clairvoyance AppMessage send failed", t)
                runCatching { persistentSender?.close() }
                persistentSender = null
                false
            }
        }
    }

    private fun buildSummary(state: ClairvoyanceUiState): PebbleModuleSummary {
        val ready = state.hasLocationPermission

        val (status, label) = when {
            !state.settings.enabled -> ModuleStatus.PAUSED to "Paused"
            state.watchActive -> ModuleStatus.SYNCING to "Guiding"
            !ready -> ModuleStatus.SETUP_REQUIRED to "Setup Required"
            else -> ModuleStatus.ACTIVE to "Active"
        }

        val metric = when {
            !state.settings.enabled -> "Watch routing paused in Core"
            !state.hasLocationPermission -> "Grant Location permission in Core"
            state.watchActive -> "${state.visiblePois.size} POIs · ${ClairvoyanceProtocol.formatDistanceImperial(state.searchRadiusMeters)}"
            else -> "OpenStreetMap · Ready"
        }

        return PebbleModuleSummary(
            id = MODULE_ID,
            name = "Clairvoyance",
            subtitle = "Skyrim HUD Compass & Map Radar",
            watchappUuid = watchappUuid,
            status = status,
            statusLabel = label,
            detailMetric = metric,
            isEnabled = state.settings.enabled,
            isPlaceholder = false,
        )
    }

    companion object {
        const val MODULE_ID = "clairvoyance"
        private const val TAG = "ClairvoyanceModule"
        private const val NAV_NOTIF_CHANNEL_ID = "clairvoyance_nav_launch"
        private const val NAV_NOTIF_ID = 4208
        private val AUTO_EXPAND_STEPS = intArrayOf(500, 1600, 3200, 6400, 12000)
    }
}
