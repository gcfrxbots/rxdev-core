package com.rxdev.clairvoyance

import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import kotlin.math.abs
import androidx.core.content.FileProvider
import com.keepebble.core.clairvoyance.ClairvoyanceProtocol
import com.keepebble.core.clairvoyance.OsmPlacesClient
import com.keepebble.core.questlog.GeminiLocationClient
import com.keepebble.core.questlog.TodoIntegrationsClient
import com.keepebble.core.update.UpdateRepositoryClient
import com.keepebble.core.update.UpdateVersionComparator
import com.keepebble.core.update.WatchappReleaseArtifact
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

data class PendingPlacePrompt(
    val questId: String,
    val questTitle: String,
    val category: String,
    val question: String,
)

data class CvUiState(
    val settings: CvSettings = CvSettings(),
    val quests: List<CvQuest> = emptyList(),
    val pois: List<ClairvoyanceProtocol.NearbyPoi> = emptyList(),
    val oracleSuggestions: List<CvOracleSuggestion> = emptyList(),
    val pendingPlacePrompt: PendingPlacePrompt? = null,
    val pendingVoicePreview: CvOracleSuggestion? = null,
    val headingDeg: Float = 0f,
    val rangeMeters: Int = 1600,
    val userLat: Double? = null,
    val userLon: Double? = null,
    val xpProgress: ClairvoyanceProtocol.XpLevelProgress = ClairvoyanceProtocol.computeLevelProgress(0),
    val lastXpGain: Int = 0,
    val leveledUpTo: Int? = null,
    val syncing: Boolean = false,
    val oracleLoading: Boolean = false,
    val resolvingPlace: Boolean = false,
    val statusText: String = "Ready",
    val errorText: String? = null,
    val watchActive: Boolean = false,
    val storedTokenKeys: Set<String> = emptySet(),
    val latestWatchVersion: String? = null,
    val latestWatchNotes: String? = null,
    val latestWatchSha256: String? = null,
    val watchUpdateAvailable: Boolean = false,
    val watchUpdateChecking: Boolean = false,
    val watchUpdateInstalling: Boolean = false,
    val watchUpdateStatus: String? = null,
)

class ClairvoyanceRepository(
    context: Context,
    val store: ClairvoyanceStore,
    private val scope: CoroutineScope,
    private val osmClient: OsmPlacesClient = OsmPlacesClient(),
    private val todoClient: TodoIntegrationsClient = TodoIntegrationsClient(),
    private val geminiClient: GeminiLocationClient = GeminiLocationClient(),
    private val updateClient: UpdateRepositoryClient = UpdateRepositoryClient(),
) : SensorEventListener {

    private var cachedWatchArtifact: WatchappReleaseArtifact? = null

    private val appContext = context.applicationContext
    private val sensorManager = appContext.getSystemService(SensorManager::class.java)
    private var bridge: ClairvoyancePebbleBridge? = null
    private var foregroundActive = false
    private var watchActive = false
    private var lastSensorEmitMs = 0L
    private var smoothedHeadingDeg = 0f
    private var hasInitialHeading = false
    private var cachedMapsNavQuery: String? = null
    private var cachedMapsNavPlace: CvPlace? = null

    private val _uiState = MutableStateFlow(
        store.load().let { st ->
            CvUiState(
                settings = st,
                rangeMeters = st.rangeMeters.coerceIn(150, 12000),
                xpProgress = ClairvoyanceProtocol.computeLevelProgress(st.totalXp),
                storedTokenKeys = store.getStoredTokenKeys(),
            )
        },
    )
    val uiState: StateFlow<CvUiState> = _uiState.asStateFlow()

    fun attachPebbleBridge(b: ClairvoyancePebbleBridge) {
        bridge = b
    }

    fun setForegroundActive(active: Boolean) {
        foregroundActive = active
        updateSensorState()
        if (active) {
            scope.launch(Dispatchers.IO) {
                refreshAll(pushToWatch = true)
                checkForWatchappUpdate(silent = true)
            }
        }
    }

    fun onExternalSettingsApplied() {
        val next = store.load()
        _uiState.update {
            it.copy(
                settings = next,
                rangeMeters = next.rangeMeters.coerceIn(150, 12000),
                storedTokenKeys = store.getStoredTokenKeys(),
            )
        }
    }

    fun refreshStoredTokenKeys() {
        _uiState.update { it.copy(storedTokenKeys = store.getStoredTokenKeys()) }
    }

    fun setUpdateChannel(channel: String) {
        val norm = if (channel.trim().equals("dev", ignoreCase = true)) "dev" else "main"
        val next = store.update { it.copy(updateChannel = norm) }
        _uiState.update {
            it.copy(
                settings = next,
                watchUpdateStatus = "Switched to ${if (norm == "dev") "Dev (dev)" else "Main (stable)"} channel",
            )
        }
        scope.launch(Dispatchers.IO) { checkForWatchappUpdate(silent = false) }
    }

    suspend fun checkForWatchappUpdate(silent: Boolean = false) {
        val st = store.load()
        val channel = if (st.updateChannel == "dev") "dev" else "main"
        if (!silent) {
            _uiState.update { it.copy(watchUpdateChecking = true, watchUpdateStatus = "Checking $channel...") }
        } else {
            _uiState.update { it.copy(watchUpdateChecking = true) }
        }
        val url = UpdateRepositoryClient.manifestUrl(branch = channel)
        val res = updateClient.fetchManifest(url)
        res.onSuccess { manifest ->
            val artifact = manifest.watchapps.firstOrNull { it.id == "clairvoyance" }
            cachedWatchArtifact = artifact
            if (artifact != null) {
                val installedVer = st.installedWatchVersion.takeIf { it.isNotBlank() }
                val installedSha = st.installedWatchSha256.takeIf { it.isNotBlank() }
                val available = if (installedVer == null && installedSha == null) {
                    true
                } else {
                    UpdateVersionComparator.isWatchappUpdateAvailable(installedVer, installedSha, artifact)
                }
                _uiState.update {
                    it.copy(
                        watchUpdateChecking = false,
                        latestWatchVersion = artifact.version,
                        latestWatchNotes = artifact.notes,
                        latestWatchSha256 = artifact.sha256,
                        watchUpdateAvailable = available,
                        watchUpdateStatus = if (available) "Update available: v${artifact.version} ($channel)" else "Up to date: v${artifact.version} ($channel)",
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        watchUpdateChecking = false,
                        watchUpdateAvailable = false,
                        watchUpdateStatus = if (!silent) "No Clairvoyance watchapp found on $channel" else it.watchUpdateStatus,
                    )
                }
            }
        }.onFailure { err ->
            _uiState.update {
                it.copy(
                    watchUpdateChecking = false,
                    watchUpdateStatus = if (!silent) "Check failed: ${err.message}" else it.watchUpdateStatus,
                )
            }
        }
    }

    fun installLatestWatchapp(activityContext: Context) {
        scope.launch(Dispatchers.IO) {
            var artifact = cachedWatchArtifact
            if (artifact == null) {
                checkForWatchappUpdate(silent = false)
                artifact = cachedWatchArtifact
            }
            if (artifact == null) return@launch

            _uiState.update { it.copy(watchUpdateInstalling = true, watchUpdateStatus = "Downloading v${artifact.version}...") }
            val updatesDir = File(appContext.cacheDir, "updates").apply { mkdirs() }
            val destFile = File(updatesDir, "clairvoyance.pbw")
            val dlRes = updateClient.downloadVerifiedFile(
                downloadUrl = artifact.downloadUrl,
                expectedSha256 = artifact.sha256,
                destinationFile = destFile,
                expectedSizeBytes = artifact.sizeBytes,
            )
            dlRes.onFailure { err ->
                _uiState.update {
                    it.copy(
                        watchUpdateInstalling = false,
                        watchUpdateStatus = "Download failed: ${err.message}",
                    )
                }
                return@launch
            }

            runCatching {
                val uri = FileProvider.getUriForFile(
                    appContext,
                    "${appContext.packageName}.fileprovider",
                    destFile,
                )
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/octet-stream")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val resolved = appContext.packageManager.queryIntentActivities(intent, 0)
                if (resolved.isNotEmpty()) {
                    activityContext.startActivity(intent)
                } else {
                    val chooser = Intent.createChooser(intent, "Install Clairvoyance on Pebble").apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    activityContext.startActivity(chooser)
                }
                val next = store.update {
                    it.copy(
                        installedWatchVersion = artifact.version,
                        installedWatchSha256 = artifact.sha256,
                    )
                }
                _uiState.update {
                    it.copy(
                        settings = next,
                        watchUpdateInstalling = false,
                        watchUpdateAvailable = false,
                        watchUpdateStatus = "Sent v${artifact.version} to Pebble app.",
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        watchUpdateInstalling = false,
                        watchUpdateStatus = "Could not open .pbw: ${err.message}",
                    )
                }
            }
        }
    }

    fun setWatchActive(active: Boolean) {
        watchActive = active
        _uiState.update { it.copy(watchActive = active) }
        updateSensorState()
        if (active) {
            scope.launch(Dispatchers.IO) {
                refreshAll(pushToWatch = true)
            }
        }
    }

    private fun updateSensorState() {
        val want = foregroundActive || watchActive
        if (want) {
            val rot = sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            if (rot != null) {
                sensorManager?.registerListener(this, rot, SensorManager.SENSOR_DELAY_UI)
            }
            updateLastKnownLocation()
        } else {
            sensorManager?.unregisterListener(this)
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event?.sensor?.type != Sensor.TYPE_ROTATION_VECTOR) return
        val now = System.currentTimeMillis()
        if (now - lastSensorEmitMs < 40L) return
        lastSensorEmitMs = now
        val rotMatrix = FloatArray(9)
        val orient = FloatArray(3)
        SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)
        SensorManager.getOrientation(rotMatrix, orient)
        val rawDeg = ((Math.toDegrees(orient[0].toDouble()) + 360.0) % 360.0).toFloat()
        if (!hasInitialHeading) {
            smoothedHeadingDeg = rawDeg
            hasInitialHeading = true
        } else {
            var delta = rawDeg - smoothedHeadingDeg
            if (delta > 180f) delta -= 360f
            if (delta < -180f) delta += 360f
            // 2.5 deg deadband + heavy circular EMA to silence hand jitter
            if (abs(delta) > 2.5f) {
                smoothedHeadingDeg = (smoothedHeadingDeg + delta * 0.14f + 360f) % 360f
            } else {
                smoothedHeadingDeg = (smoothedHeadingDeg + delta * 0.03f + 360f) % 360f
            }
        }
        _uiState.update { it.copy(headingDeg = smoothedHeadingDeg) }
        if (watchActive && _uiState.value.settings.headingMode == 2) {
            bridge?.sendHeading(smoothedHeadingDeg.toInt())
        }
    }

    /** Instant UI state update for Settings toggles; persists asynchronously on IO. */
    fun updateSettings(transform: (CvSettings) -> CvSettings) {
        val next = transform(_uiState.value.settings)
        _uiState.update { it.copy(settings = next) }
        scope.launch(Dispatchers.IO) {
            store.update(transform)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun updateLastKnownLocation(): Location? {
        if (!ClairvoyanceDeviceReaders.hasLocationPerm(appContext)) return null
        val lm = appContext.getSystemService(LocationManager::class.java) ?: return null
        val best = runCatching {
            listOfNotNull(
                lm.getLastKnownLocation(LocationManager.GPS_PROVIDER),
                lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER),
                lm.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER),
            ).maxByOrNull { it.time }
        }.getOrNull()
        if (best != null) {
            _uiState.update { it.copy(userLat = best.latitude, userLon = best.longitude) }
            checkArrivalForActiveQuest(best.latitude, best.longitude)
        }
        return best
    }

    private fun checkArrivalForActiveQuest(lat: Double, lon: Double) {
        val st = _uiState.value.settings
        if (!st.arrivalNotifyEnabled) return
        val activeId = st.activeQuestId ?: return
        if (st.lastNotifiedQuestId == activeId) return
        val q = _uiState.value.quests.firstOrNull { it.id == activeId } ?: return
        val loc = q.location ?: return
        if (loc.lat == 0.0 && loc.lon == 0.0) return
        val distM = ClairvoyanceProtocol.haversineMeters(lat, lon, loc.lat, loc.lon)
        if (distM <= 150.0) {
            store.update { it.copy(lastNotifiedQuestId = activeId) }
            ArrivalCheckWorker.scheduleFiveMinPrompt(appContext, q.id, q.title, loc.label)
        }
    }

    fun isUserAtQuest(quest: CvQuest): Boolean {
        val loc = quest.location ?: return true
        if (loc.lat == 0.0 && loc.lon == 0.0) return true
        val uLat = _uiState.value.userLat ?: return true
        val uLon = _uiState.value.userLon ?: return true
        return ClairvoyanceProtocol.haversineMeters(uLat, uLon, loc.lat, loc.lon) <= 250.0
    }

    suspend fun refreshAll(pushToWatch: Boolean = watchActive) {
        _uiState.update { it.copy(syncing = true, errorText = null) }
        val st = store.load()
        val nowMs = System.currentTimeMillis()
        val errors = mutableListOf<String>()

        val todoistTok = store.getToken(ClairvoyanceStore.TOKEN_TODOIST)
        val tickTok = store.getToken(ClairvoyanceStore.TOKEN_TICKTICK)
        val gtasksTok = store.getToken(ClairvoyanceStore.TOKEN_GTASKS)

        val fetchedExternal = coroutineScope {
            val calJob = async {
                if (st.calendarEnabled) ClairvoyanceDeviceReaders.readUpcomingCalendar(appContext) else emptyList()
            }
            val todoJob = async {
                if (st.todoistEnabled && !todoistTok.isNullOrBlank()) {
                    val res = todoClient.fetchTodoistTasks(todoistTok, nowMs)
                    if (res.isFailure) errors.add("Todoist: ${res.exceptionOrNull()?.message}")
                    res.getOrDefault(emptyList()).map { item ->
                        val dueMs = item.dueEpochMs ?: (nowMs + 86_400_000L)
                        CvQuest(
                            id = item.id,
                            title = item.title,
                            notes = item.description,
                            source = "todoist",
                            dueEpochMs = dueMs,
                            dueLabel = TodoIntegrationsClient.formatDueLabel(dueMs, nowMs).first,
                            importance = 2,
                        )
                    }
                } else emptyList()
            }
            val tickJob = async {
                if (st.ticktickEnabled && !tickTok.isNullOrBlank()) {
                    val res = todoClient.fetchTickTickTasks(tickTok, nowMs)
                    if (res.isFailure) errors.add("TickTick: ${res.exceptionOrNull()?.message}")
                    res.getOrDefault(emptyList()).map { item ->
                        val dueMs = item.dueEpochMs ?: (nowMs + 86_400_000L)
                        CvQuest(
                            id = item.id,
                            title = item.title,
                            notes = item.description,
                            source = "ticktick",
                            dueEpochMs = dueMs,
                            dueLabel = TodoIntegrationsClient.formatDueLabel(dueMs, nowMs).first,
                            importance = 2,
                            externalProjectId = item.externalProjectId,
                        )
                    }
                } else emptyList()
            }
            val gtJob = async {
                if (st.googleTasksEnabled && !gtasksTok.isNullOrBlank()) {
                    val res = todoClient.fetchGoogleTasks(gtasksTok, nowMs)
                    if (res.isFailure) errors.add("Tasks: ${res.exceptionOrNull()?.message}")
                    res.getOrDefault(emptyList()).map { item ->
                        val dueMs = item.dueEpochMs ?: (nowMs + 86_400_000L)
                        CvQuest(
                            id = item.id,
                            title = item.title,
                            notes = item.description,
                            source = "gtasks",
                            dueEpochMs = dueMs,
                            dueLabel = TodoIntegrationsClient.formatDueLabel(dueMs, nowMs).first,
                            importance = 2,
                            externalListId = item.externalListId,
                        )
                    }
                } else emptyList()
            }
            calJob.await() + todoJob.await() + tickJob.await() + gtJob.await()
        }

        // Read active Google Maps navigation state stored locally (pushed via broadcast if connected)
        val mapsNav = if (st.mapsNavActive && st.mapsNavName.isNotBlank()) {
            st.mapsNavName to st.mapsNavQuery.ifBlank { st.mapsNavName }
        } else null
        var currentSt = st
        val mapsTempList = if (mapsNav != null) {
            val (destName, destQuery) = mapsNav
            val place = if (destQuery == cachedMapsNavQuery && cachedMapsNavPlace != null) {
                cachedMapsNavPlace
            } else {
                val anchor = updateLastKnownLocation()
                resolvePlace(destQuery, anchor?.latitude ?: st.homeLocation?.lat, anchor?.longitude ?: st.homeLocation?.lon)
                    ?.also {
                        cachedMapsNavQuery = destQuery
                        cachedMapsNavPlace = it
                    }
            }
            if (currentSt.activeQuestId == null) {
                currentSt = store.update { it.copy(activeQuestId = "temp_maps_nav") }
            }
            listOf(
                CvQuest(
                    id = "temp_maps_nav",
                    title = "Journey to $destName",
                    notes = "Active Google Maps navigation",
                    source = "temp",
                    dueEpochMs = nowMs,
                    dueLabel = "Active Journey",
                    importance = 1,
                    location = place ?: CvPlace(destName, 0.0, 0.0),
                    isTemporary = true,
                ),
            )
        } else {
            emptyList()
        }

        // External quests ALWAYS persist until explicitly completed or individually deleted!
        val combined = (mapsTempList + currentSt.manualQuests + fetchedExternal)
            .filter { !it.completed && !it.deleted && it.id !in currentSt.deletedExternalIds && it.id !in currentSt.completedExternalIds }
            .distinctBy { it.id }
            .map { q ->
                val ov = currentSt.questOverrides[q.id]
                val merged = if (ov != null) {
                    q.copy(
                        title = ov.title,
                        notes = ov.notes,
                        dueEpochMs = ov.dueEpochMs,
                        dueLabel = ov.dueLabel,
                        importance = ov.importance,
                        location = ov.location ?: q.location,
                        locationCategory = ov.locationCategory.ifBlank { q.locationCategory },
                    )
                } else q
                val prefLoc = if (merged.location == null && merged.locationCategory.isNotBlank()) {
                    currentSt.preferredCategoryPlaces[merged.locationCategory.lowercase()]
                } else null
                merged.copy(location = merged.location ?: prefLoc)
            }

        val sorted = sortQuests(combined, currentSt.activeQuestId, currentSt.sortMode)

        // Fetch nearby POIs if we have a GPS fix or Home location
        val loc = updateLastKnownLocation()
        val anchorLat = loc?.latitude ?: currentSt.homeLocation?.lat
        val anchorLon = loc?.longitude ?: currentSt.homeLocation?.lon
        var pois = _uiState.value.pois
        if (anchorLat != null && anchorLon != null) {
            val activeQ = sorted.firstOrNull { it.id == currentSt.activeQuestId }
            val rangeM = currentSt.rangeMeters.coerceIn(150, 12000)
            val fetchedPois = osmClient.searchNearbyOpenStreetMap(
                anchorLat,
                anchorLon,
                rangeM,
                limit = currentSt.maxPois.coerceIn(6, 64),
            ).getOrDefault(emptyList())
            val activeLoc = activeQ?.location?.takeIf { it.lat != 0.0 || it.lon != 0.0 }
            val matchedIdx = if (activeLoc != null) {
                fetchedPois.indexOfFirst { p ->
                    ClairvoyanceProtocol.haversineMeters(p.lat, p.lon, activeLoc.lat, activeLoc.lon) <= 65.0 ||
                        p.name.equals(activeLoc.label, ignoreCase = true)
                }
            } else -1
            val withDest = if (activeLoc != null) {
                if (matchedIdx >= 0) {
                    // Preserve real POI category icon and layer Skyrim quest marker on top!
                    fetchedPois.mapIndexed { idx, p ->
                        if (idx == matchedIdx) p.copy(iconId = ClairvoyanceProtocol.ICON_QUEST_MARKER, isDestination = true) else p
                    }
                } else {
                    val activeDest = ClairvoyanceProtocol.NearbyPoi(
                        id = "quest_${activeQ.id}",
                        name = activeLoc.label.ifBlank { activeQ.title },
                        lat = activeLoc.lat,
                        lon = activeLoc.lon,
                        iconId = ClairvoyanceProtocol.ICON_QUEST_MARKER,
                        bearingDeg = ClairvoyanceProtocol.initialBearingDeg(anchorLat, anchorLon, activeLoc.lat, activeLoc.lon).toInt(),
                        distanceMeters = ClairvoyanceProtocol.haversineMeters(anchorLat, anchorLon, activeLoc.lat, activeLoc.lon).toInt(),
                        priorityRank = 0,
                        category = ClairvoyanceProtocol.PoiCategory.CIVIC_OTHER,
                        isDestination = true,
                    )
                    listOf(activeDest) + fetchedPois
                }
            } else {
                fetchedPois
            }
            val parkingPoi = if (currentSt.hasSavedParking) {
                val pLat = currentSt.savedParkingLat!!
                val pLon = currentSt.savedParkingLon!!
                ClairvoyanceProtocol.NearbyPoi(
                    id = "saved_parking",
                    name = "Parked Car",
                    lat = pLat,
                    lon = pLon,
                    iconId = ClairvoyanceProtocol.ICON_PARKING_CAR,
                    bearingDeg = ClairvoyanceProtocol.initialBearingDeg(anchorLat, anchorLon, pLat, pLon).toInt(),
                    distanceMeters = ClairvoyanceProtocol.haversineMeters(anchorLat, anchorLon, pLat, pLon).toInt(),
                    priorityRank = 0,
                    category = ClairvoyanceProtocol.PoiCategory.CIVIC_OTHER,
                    isParking = true,
                )
            } else null
            pois = if (parkingPoi != null) listOf(parkingPoi) + withDest else withDest
        }

        _uiState.update {
            it.copy(
                settings = currentSt,
                rangeMeters = currentSt.rangeMeters.coerceIn(150, 12000),
                quests = sorted,
                pois = pois,
                xpProgress = ClairvoyanceProtocol.computeLevelProgress(currentSt.totalXp),
                syncing = false,
                statusText = "${sorted.size} quest(s) · Lv ${ClairvoyanceProtocol.computeLevelProgress(currentSt.totalXp).level}",
                errorText = errors.firstOrNull(),
            )
        }
        if (pushToWatch && watchActive) {
            pushWatchSnapshot()
        }
    }

    private fun sortQuests(list: List<CvQuest>, activeId: String?, sortMode: String): List<CvQuest> {
        return when (sortMode) {
            QuestSortMode.IMPORTANCE.name -> list.sortedWith(
                compareByDescending<CvQuest> { it.isTemporary }
                    .thenByDescending { it.id == activeId }
                    .thenByDescending { it.importance }
                    .thenBy { it.dueEpochMs },
            )
            else -> list.sortedWith(
                compareByDescending<CvQuest> { it.isTemporary }
                    .thenByDescending { it.id == activeId }
                    .thenBy { it.dueEpochMs }
                    .thenByDescending { it.importance },
            )
        }
    }

    /** Creates a temporary 25 XP journey quest, marks it active, and launches Google Maps navigation. */
    fun setDestinationFromCompass(poi: ClairvoyanceProtocol.NearbyPoi) {
        val tempQuest = CvQuest(
            id = "temp_dest",
            title = "Journey to ${poi.name}",
            notes = "Waypointed from compass",
            source = "temp",
            dueEpochMs = System.currentTimeMillis(),
            dueLabel = "Active Journey",
            importance = 1,
            location = CvPlace(poi.name, poi.lat, poi.lon),
            isTemporary = true,
        )
        val nextSettings = store.update { st ->
            val filtered = st.manualQuests.filterNot { it.id == "temp_dest" }
            st.copy(
                manualQuests = listOf(tempQuest) + filtered,
                activeQuestId = "temp_dest",
                lastNotifiedQuestId = null,
            )
        }
        // Immediately reflect temporary quest & quest marker on UI without waiting for network
        _uiState.update { cur ->
            val nextQuests = sortQuests(
                listOf(tempQuest) + cur.quests.filterNot { it.id == "temp_dest" },
                "temp_dest",
                nextSettings.sortMode,
            )
            val nextPois = cur.pois.map { p ->
                when {
                    p.id == poi.id || p.name.equals(poi.name, ignoreCase = true) ->
                        p.copy(iconId = ClairvoyanceProtocol.ICON_QUEST_MARKER)
                    p.iconId == ClairvoyanceProtocol.ICON_QUEST_MARKER ->
                        p.copy(iconId = ClairvoyanceProtocol.ICON_DEFAULT_LANDMARK)
                    else -> p
                }
            }
            cur.copy(
                settings = nextSettings,
                quests = nextQuests,
                pois = nextPois,
                statusText = "Destination: ${poi.name}",
            )
        }
        // Launch Google Maps turn-by-turn navigation
        runCatching {
            val navIntent = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${poi.lat},${poi.lon}")).apply {
                setPackage("com.google.android.apps.maps")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(navIntent)
        }.onFailure {
            runCatching {
                val geoIntent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:${poi.lat},${poi.lon}?q=${poi.lat},${poi.lon}(${Uri.encode(poi.name)})")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appContext.startActivity(geoIntent)
            }
        }
        if (watchActive) {
            scope.launch(Dispatchers.IO) { pushWatchSnapshot() }
        }
    }

    fun setSortMode(mode: QuestSortMode) {
        val next = store.update { it.copy(sortMode = mode.name) }
        _uiState.update {
            it.copy(
                settings = next,
                quests = sortQuests(it.quests, next.activeQuestId, next.sortMode),
            )
        }
    }

    fun setActiveQuest(questId: String) {
        val next = store.update { it.copy(activeQuestId = questId, lastNotifiedQuestId = null) }
        _uiState.update {
            it.copy(
                settings = next,
                quests = sortQuests(it.quests, questId, next.sortMode),
            )
        }
        scope.launch(Dispatchers.IO) {
            refreshAll(pushToWatch = watchActive)
        }
    }

    fun addManualQuest(title: String, notes: String = "", importance: Int = 2, dueEpochMs: Long = System.currentTimeMillis() + 86_400_000L, location: CvPlace? = null) {
        val clean = title.trim()
        if (clean.isEmpty()) return
        val q = CvQuest(
            id = "manual_${UUID.randomUUID().toString().take(8)}",
            title = clean,
            notes = notes.trim(),
            source = "manual",
            dueEpochMs = dueEpochMs,
            dueLabel = TodoIntegrationsClient.formatDueLabel(dueEpochMs).first,
            importance = importance.coerceIn(1, 5),
            location = location ?: store.load().homeLocation,
        )
        store.update { it.copy(manualQuests = listOf(q) + it.manualQuests) }
        scope.launch(Dispatchers.IO) { refreshAll(pushToWatch = watchActive) }
    }

    fun updateQuest(updated: CvQuest) {
        store.update { st ->
            if (updated.isTemporary || updated.source == "temp" || updated.source == "manual" || updated.source == "oracle" || updated.source == "voice") {
                st.copy(manualQuests = st.manualQuests.map { if (it.id == updated.id) updated else it })
            } else {
                st.copy(questOverrides = st.questOverrides + (updated.id to updated))
            }
        }
        scope.launch(Dispatchers.IO) { refreshAll(pushToWatch = watchActive) }
    }

    fun deleteQuest(quest: CvQuest) {
        store.update { st ->
            val nextActive = if (st.activeQuestId == quest.id) null else st.activeQuestId
            if (quest.isTemporary || quest.source == "temp" || quest.source == "manual" || quest.source == "oracle" || quest.source == "voice") {
                st.copy(
                    manualQuests = st.manualQuests.filterNot { it.id == quest.id },
                    activeQuestId = nextActive,
                )
            } else {
                st.copy(
                    deletedExternalIds = st.deletedExternalIds + quest.id,
                    activeQuestId = nextActive,
                )
            }
        }
        scope.launch(Dispatchers.IO) { refreshAll(pushToWatch = watchActive) }
    }

    fun completeQuest(quest: CvQuest) {
        val xpGain = if (quest.isTemporary) 25 else ClairvoyanceProtocol.xpForImportance(quest.importance)
        val beforeLvl = ClairvoyanceProtocol.computeLevelProgress(store.load().totalXp).level
        val next = store.update { st ->
            val newXp = st.totalXp + xpGain
            val nextActive = if (st.activeQuestId == quest.id) null else st.activeQuestId
            when (quest.source) {
                "temp", "manual", "oracle", "voice" -> st.copy(
                    manualQuests = st.manualQuests.filterNot { it.id == quest.id },
                    totalXp = newXp,
                    activeQuestId = nextActive,
                )
                "calendar" -> st.copy(
                    // Calendar entries are NEVER modified in Android Calendar
                    completedExternalIds = st.completedExternalIds + quest.id,
                    totalXp = newXp,
                    activeQuestId = nextActive,
                )
                else -> st.copy(
                    completedExternalIds = st.completedExternalIds + quest.id,
                    totalXp = newXp,
                    activeQuestId = nextActive,
                )
            }
        }
        val afterProg = ClairvoyanceProtocol.computeLevelProgress(next.totalXp)
        _uiState.update {
            it.copy(
                settings = next,
                xpProgress = afterProg,
                lastXpGain = xpGain,
                leveledUpTo = if (afterProg.level > beforeLvl) afterProg.level else null,
                statusText = "+$xpGain XP!",
            )
        }
        scope.launch(Dispatchers.IO) {
            when (quest.source) {
                "todoist" -> store.getToken(ClairvoyanceStore.TOKEN_TODOIST)?.let { todoClient.completeTodoistTask(it, quest.id) }
                "ticktick" -> {
                    val tok = store.getToken(ClairvoyanceStore.TOKEN_TICKTICK)
                    val pid = quest.externalProjectId
                    if (!tok.isNullOrBlank() && !pid.isNullOrBlank()) todoClient.completeTickTickTask(tok, pid, quest.id)
                }
                "gtasks" -> {
                    val tok = store.getToken(ClairvoyanceStore.TOKEN_GTASKS)
                    val lid = quest.externalListId
                    if (!tok.isNullOrBlank() && !lid.isNullOrBlank()) todoClient.completeGoogleTask(tok, lid, quest.id)
                }
            }
            if (watchActive) {
                bridge?.sendXpAwarded(xpGain, afterProg)
            }
            refreshAll(pushToWatch = watchActive)
        }
    }

    fun clearXpBanner() {
        _uiState.update { it.copy(lastXpGain = 0, leveledUpTo = null) }
    }

    fun consultOracle(pushToWatch: Boolean = false) {
        _uiState.update { it.copy(oracleLoading = true, errorText = null) }
        scope.launch(Dispatchers.IO) {
            val key = store.getToken(ClairvoyanceStore.TOKEN_GEMINI)
            if (key.isNullOrBlank()) {
                _uiState.update { it.copy(oracleLoading = false, errorText = "Add your Gemini API key in Privacy & Integrations.") }
                return@launch
            }
            val st = store.load()
            val sms = if (st.smsContextEnabled) ClairvoyanceDeviceReaders.readRecentSavedContactSms(appContext) else emptyList()
            val contacts = if (st.contactsContextEnabled) ClairvoyanceDeviceReaders.readContactAddresses(appContext) else emptyList()
            val gmailTok = store.getToken(ClairvoyanceStore.TOKEN_GMAIL)
                ?: store.getToken(ClairvoyanceStore.TOKEN_GTASKS)
            val gmail = if (st.gmailContextEnabled && !gmailTok.isNullOrBlank()) {
                geminiClient.fetchRecentGmailSnippets(gmailTok, maxMessages = 15)
            } else emptyList()
            val calTitles = _uiState.value.quests.filter { it.source == "calendar" }.map { "${it.title} (${it.dueLabel})" }
            val nearLat = _uiState.value.userLat ?: st.homeLocation?.lat
            val nearLon = _uiState.value.userLon ?: st.homeLocation?.lon
            val learned = st.preferredCategoryPlaces.values.map { it.label }

            val res = geminiClient.recommendQuests(
                apiKey = key,
                existingTitles = _uiState.value.quests.map { it.title },
                smsSnippets = sms,
                gmailSnippets = gmail,
                calendarTitles = calTitles,
                contactAddresses = contacts,
                homeLabel = st.homeLocation?.label,
                nearLat = nearLat,
                nearLon = nearLon,
                learnedPlaceLabels = learned,
            )
            if (res.isFailure) {
                _uiState.update { it.copy(oracleLoading = false, errorText = res.exceptionOrNull()?.message) }
                return@launch
            }
            val now = System.currentTimeMillis()
            val items = res.getOrDefault(emptyList()).take(10).mapNotNull { rec ->
                val k = rec.title.lowercase().trim()
                if (k in st.dismissedOracleKeys) return@mapNotNull null
                val catKey = rec.locationCategory.trim().lowercase()
                val saved = if (catKey.isNotBlank()) st.preferredCategoryPlaces[catKey] else null
                val loc = when {
                    saved != null -> saved
                    rec.needsLocationPrompt -> null
                    rec.kind == GeminiLocationClient.InferredKind.HOME -> st.homeLocation
                    else -> rec.queries.firstOrNull()?.let { resolvePlace(it, nearLat, nearLon) }?.copy(label = rec.locationLabel.ifBlank { rec.queries.first() })
                }
                val dueMs = rec.dueEpochMs ?: (now + 86_400_000L)
                CvOracleSuggestion(
                    key = k,
                    title = rec.title,
                    reason = rec.reason,
                    dueLabel = rec.dueLabel.ifBlank { TodoIntegrationsClient.formatDueLabel(dueMs, now).first },
                    dueEpochMs = dueMs,
                    importance = rec.importance.coerceIn(1, 5),
                    location = loc,
                    locationCategory = catKey,
                    needsLocationPrompt = rec.needsLocationPrompt && saved == null,
                    locationPromptQuestion = rec.locationPromptQuestion,
                )
            }
            _uiState.update { it.copy(oracleSuggestions = items, oracleLoading = false) }
            if (pushToWatch && watchActive) {
                items.take(5).forEachIndexed { i, s -> bridge?.sendOracleItem(i, s) }
            }
        }
    }

    fun acceptOracleSuggestion(sug: CvOracleSuggestion) {
        val st = store.load()
        val catKey = sug.locationCategory.lowercase().trim()
        val saved = if (catKey.isNotBlank()) st.preferredCategoryPlaces[catKey] else null
        val promptNeeded = sug.needsLocationPrompt && saved == null && catKey.isNotBlank()
        val id = "oracle_${UUID.randomUUID().toString().take(8)}"
        val q = CvQuest(
            id = id,
            title = sug.title,
            notes = sug.reason,
            source = "oracle",
            dueEpochMs = sug.dueEpochMs,
            dueLabel = sug.dueLabel,
            importance = sug.importance.coerceIn(1, 5),
            location = saved ?: if (promptNeeded) null else sug.location,
            locationCategory = catKey,
        )
        val next = store.update { cur ->
            cur.copy(
                manualQuests = listOf(q) + cur.manualQuests,
                dismissedOracleKeys = cur.dismissedOracleKeys + sug.key,
            )
        }
        _uiState.update {
            it.copy(
                settings = next,
                oracleSuggestions = it.oracleSuggestions.filterNot { o -> o.key == sug.key },
                pendingPlacePrompt = if (promptNeeded) {
                    PendingPlacePrompt(id, sug.title, catKey, sug.locationPromptQuestion.ifBlank { "Which $catKey do you prefer to go to?" })
                } else it.pendingPlacePrompt,
            )
        }
        scope.launch(Dispatchers.IO) { refreshAll(pushToWatch = watchActive) }
    }

    fun dismissOracleSuggestion(sug: CvOracleSuggestion) {
        val next = store.update { it.copy(dismissedOracleKeys = it.dismissedOracleKeys + sug.key) }
        _uiState.update {
            it.copy(settings = next, oracleSuggestions = it.oracleSuggestions.filterNot { o -> o.key == sug.key })
        }
    }

    fun submitPreferredPlaceAnswer(prompt: PendingPlacePrompt, answer: String) {
        val clean = answer.trim()
        if (clean.isEmpty()) return
        _uiState.update { it.copy(resolvingPlace = true) }
        scope.launch(Dispatchers.IO) {
            val st = store.load()
            val nearLat = st.homeLocation?.lat ?: _uiState.value.userLat
            val nearLon = st.homeLocation?.lon ?: _uiState.value.userLon
            val geminiKey = store.getToken(ClairvoyanceStore.TOKEN_GEMINI).orEmpty()
            val parsed = if (geminiKey.isNotBlank()) {
                geminiClient.resolveUserPlaceAnswer(geminiKey, clean, prompt.category, st.homeLocation?.label, nearLat, nearLon).getOrNull()
            } else null
            val query = parsed?.queries?.firstOrNull() ?: clean
            val place = (resolvePlace(query, nearLat, nearLon) ?: CvPlace(clean, nearLat ?: 0.0, nearLon ?: 0.0))
                .copy(label = parsed?.label ?: clean)
            val updated = store.update { cur ->
                val catKey = prompt.category.lowercase().trim()
                val nextManuals = cur.manualQuests.map { if (it.id == prompt.questId) it.copy(location = place) else it }
                cur.copy(
                    manualQuests = nextManuals,
                    preferredCategoryPlaces = if (catKey.isNotBlank()) cur.preferredCategoryPlaces + (catKey to place) else cur.preferredCategoryPlaces,
                )
            }
            _uiState.update {
                it.copy(settings = updated, pendingPlacePrompt = null, resolvingPlace = false)
            }
            refreshAll(pushToWatch = watchActive)
        }
    }

    fun dismissPreferredPlacePrompt(useHome: Boolean) {
        val p = _uiState.value.pendingPlacePrompt ?: return
        _uiState.update { it.copy(pendingPlacePrompt = null) }
        if (useHome) {
            val home = store.load().homeLocation ?: return
            store.update { cur ->
                cur.copy(manualQuests = cur.manualQuests.map { if (it.id == p.questId) it.copy(location = home) else it })
            }
            scope.launch(Dispatchers.IO) { refreshAll(pushToWatch = watchActive) }
        }
    }

    fun parseVoiceQuestForWatch(dictatedText: String) {
        scope.launch(Dispatchers.IO) {
            val st = store.load()
            val key = store.getToken(ClairvoyanceStore.TOKEN_GEMINI).orEmpty()
            val nearLat = _uiState.value.userLat ?: st.homeLocation?.lat
            val nearLon = _uiState.value.userLon ?: st.homeLocation?.lon
            val res = geminiClient.parseVoiceQuest(
                apiKey = key,
                dictatedText = dictatedText,
                homeLabel = st.homeLocation?.label,
                nearLat = nearLat,
                nearLon = nearLon,
                learnedPlaceLabels = st.preferredCategoryPlaces.values.map { it.label },
            )
            val rec = res.getOrNull() ?: return@launch
            val dueMs = rec.dueEpochMs ?: (System.currentTimeMillis() + 86_400_000L)
            val catKey = rec.locationCategory.lowercase().trim()
            val loc = st.preferredCategoryPlaces[catKey]
                ?: if (rec.kind == GeminiLocationClient.InferredKind.HOME) st.homeLocation else rec.queries.firstOrNull()?.let { resolvePlace(it, nearLat, nearLon) }
            val preview = CvOracleSuggestion(
                key = rec.title.lowercase().trim(),
                title = rec.title,
                reason = "Added by voice",
                dueLabel = rec.dueLabel.ifBlank { TodoIntegrationsClient.formatDueLabel(dueMs).first },
                dueEpochMs = dueMs,
                importance = rec.importance.coerceIn(1, 5),
                location = loc,
                locationCategory = catKey,
                needsLocationPrompt = rec.needsLocationPrompt && loc == null,
                locationPromptQuestion = rec.locationPromptQuestion,
            )
            _uiState.update { it.copy(pendingVoicePreview = preview) }
            bridge?.sendVoicePreview(preview)
        }
    }

    fun confirmVoiceQuest() {
        val preview = _uiState.value.pendingVoicePreview ?: return
        _uiState.update { it.copy(pendingVoicePreview = null) }
        acceptOracleSuggestion(preview)
    }

    fun setHomeFromCurrentLocation() {
        val loc = updateLastKnownLocation()
        if (loc != null) {
            store.update { it.copy(homeLocation = CvPlace("Home", loc.latitude, loc.longitude, isHome = true)) }
            scope.launch(Dispatchers.IO) { refreshAll(pushToWatch = watchActive) }
        }
    }

    fun adjustRange(rangeM: Int) {
        val clamped = rangeM.coerceIn(150, 12000)
        val next = store.update { it.copy(rangeMeters = clamped) }
        _uiState.update { it.copy(settings = next, rangeMeters = clamped) }
        scope.launch(Dispatchers.IO) {
            pushWatchSettingsNow()
            refreshAll(pushToWatch = watchActive)
        }
    }

    fun setMaxPois(maxPois: Int) {
        val clamped = maxPois.coerceIn(6, 64)
        val next = store.update { it.copy(maxPois = clamped) }
        _uiState.update { it.copy(settings = next) }
        scope.launch(Dispatchers.IO) {
            pushWatchSettingsNow()
            refreshAll(pushToWatch = watchActive)
        }
    }

    fun setHeadingMode(mode: Int) {
        val norm = if (mode == 2) 2 else 0
        val next = store.update { it.copy(headingMode = norm) }
        _uiState.update { it.copy(settings = next) }
        scope.launch(Dispatchers.IO) { pushWatchSettingsNow() }
    }

    fun pushWatchSettingsNow() {
        val st = store.load()
        scope.launch(Dispatchers.IO) {
            bridge?.sendWatchSettings(st)
        }
    }

    fun onParkingChanged() {
        val next = store.load()
        _uiState.update { it.copy(settings = next) }
        scope.launch(Dispatchers.IO) { refreshAll(pushToWatch = watchActive) }
    }

    fun saveParkingFromCurrentLocation() {
        scope.launch(Dispatchers.IO) {
            val fresh = CvParkingReceiver.captureBestParkingLocation(appContext, timeoutMs = 4_000L, minSampleMs = 800L)
            val fallback = updateLastKnownLocation()
            val chosen = fresh ?: fallback
            val lat = chosen?.latitude ?: _uiState.value.userLat ?: store.load().homeLocation?.lat
            val lon = chosen?.longitude ?: _uiState.value.userLon ?: store.load().homeLocation?.lon
            if (lat != null && lon != null) {
                val next = store.update {
                    it.copy(
                        savedParkingLat = lat,
                        savedParkingLon = lon,
                        savedParkingAtMs = System.currentTimeMillis(),
                        parkingBtConnectedSinceMs = 0L,
                    )
                }
                _uiState.update { it.copy(settings = next, statusText = "Parked car saved") }
                refreshAll(pushToWatch = watchActive)
            } else {
                _uiState.update { it.copy(statusText = "No GPS fix available to save parking") }
            }
        }
    }

    fun clearSavedParking() {
        CvParkingClearWorker.cancel(appContext)
        val next = store.update {
            it.copy(
                savedParkingLat = null,
                savedParkingLon = null,
                savedParkingAtMs = 0L,
            )
        }
        _uiState.update {
            it.copy(
                settings = next,
                pois = it.pois.filterNot { p -> p.isParking || p.id == "saved_parking" },
                statusText = "Parking cleared",
            )
        }
        if (watchActive) {
            scope.launch(Dispatchers.IO) { pushWatchSnapshot() }
        }
    }

    fun navigateToSavedParking() {
        val st = store.load()
        if (!st.hasSavedParking) return
        val lat = st.savedParkingLat!!
        val lon = st.savedParkingLon!!
        val uLat = _uiState.value.userLat ?: lat
        val uLon = _uiState.value.userLon ?: lon
        setDestinationFromCompass(
            ClairvoyanceProtocol.NearbyPoi(
                id = "saved_parking",
                name = "Parked Car",
                lat = lat,
                lon = lon,
                iconId = ClairvoyanceProtocol.ICON_PARKING_CAR,
                bearingDeg = ClairvoyanceProtocol.initialBearingDeg(uLat, uLon, lat, lon).toInt(),
                distanceMeters = ClairvoyanceProtocol.haversineMeters(uLat, uLon, lat, lon).toInt(),
                priorityRank = 0,
                category = ClairvoyanceProtocol.PoiCategory.CIVIC_OTHER,
                isParking = true,
            ),
        )
    }

    fun setDestinationByIndex(idx: Int) {
        val poi = _uiState.value.pois.getOrNull(idx) ?: return
        setDestinationFromCompass(poi)
    }

    fun clearTempDestination() {
        val nextSettings = store.update { st ->
            st.copy(
                manualQuests = st.manualQuests.filterNot { it.id == "temp_dest" },
                activeQuestId = if (st.activeQuestId == "temp_dest") null else st.activeQuestId,
            )
        }
        _uiState.update { it.copy(settings = nextSettings) }
        scope.launch(Dispatchers.IO) { refreshAll(pushToWatch = watchActive) }
    }

    private suspend fun resolvePlace(query: String, lat: Double?, lon: Double?): CvPlace? {
        if (lat != null && lon != null) {
            osmClient.searchTextPhotonOsm(query, lat, lon, limit = 1).getOrNull()?.firstOrNull()?.let {
                return CvPlace(it.name.ifBlank { query }, it.lat, it.lon)
            }
        }
        osmClient.searchTextNominatimOsm(query, lat, lon, limit = 1).getOrNull()?.firstOrNull()?.let {
            return CvPlace(it.name.ifBlank { query }, it.lat, it.lon)
        }
        if (Geocoder.isPresent()) {
            @Suppress("DEPRECATION")
            runCatching {
                Geocoder(appContext, Locale.getDefault()).getFromLocationName(query, 1)
            }.getOrNull()?.firstOrNull()?.let {
                return CvPlace(query, it.latitude, it.longitude)
            }
        }
        return null
    }

    suspend fun pushWatchSnapshot() {
        val b = bridge ?: return
        val st = _uiState.value
        val activeId = st.settings.activeQuestId
        val summaries = st.quests.take(ClairvoyanceProtocol.MAX_QUESTS_PROTOCOL).map { q ->
            ClairvoyanceProtocol.QuestSummary(
                id = q.id,
                title = q.title,
                dueLabel = q.dueLabel,
                locationLabel = q.location?.label ?: "Home",
                importance = q.importance,
                isActive = q.id == activeId,
                hasLocation = q.location != null,
                atLocation = isUserAtQuest(q),
                isHome = q.location?.isHome == true,
                isOverdue = q.dueEpochMs < System.currentTimeMillis(),
            )
        }
        b.sendWatchSettings(st.settings)
        b.sendXpState(st.xpProgress)
        b.sendQuestBatches(summaries)
        b.sendPoiBatches(st.pois, st.settings)
    }
}
