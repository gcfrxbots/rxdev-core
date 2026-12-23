package com.rxdev.clairvoyance

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.common.api.Scope
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import kotlin.math.abs
import kotlin.math.sqrt
import androidx.core.content.FileProvider
import com.keepebble.core.auth.GpsOAuthClient
import com.keepebble.core.clairvoyance.ClairvoyanceProtocol
import com.keepebble.core.clairvoyance.OsmPlacesClient
import com.keepebble.core.keep.KeepAccessTokenProvider
import com.keepebble.core.keep.KeepSyncClient
import com.keepebble.core.questlog.GeminiLocationClient
import com.keepebble.core.questlog.GoogleApiDisabledException
import com.keepebble.core.questlog.GoogleTasksAuthException
import com.keepebble.core.questlog.GoogleTasksScopeException
import com.keepebble.core.questlog.TodoIntegrationsClient
import com.keepebble.core.update.UpdateRepositoryClient
import com.keepebble.core.update.UpdateVersionComparator
import com.keepebble.core.update.WatchappReleaseArtifact
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID

data class PendingPlacePrompt(
    val questId: String,
    val questTitle: String,
    val category: String,
    val question: String,
)

enum class IntegrationTestStatus { IDLE, RUNNING, OK, WARN, FAIL }

data class IntegrationTestResult(
    val name: String,
    val status: IntegrationTestStatus,
    val detail: String,
    val latencyMs: Long = 0L,
    val actionUrl: String? = null,
    val actionLabel: String? = null,
)

data class QuestCompleteAnimEvent(
    val id: Long = System.currentTimeMillis(),
    val questTitle: String,
    val importance: Int,
    val xpGain: Int,
    val isTemporary: Boolean,
    val leveledUpTo: Int?,
    val newLevel: Int,
)

data class CvUiState(
    val settings: CvSettings = CvSettings(),
    val quests: List<CvQuest> = emptyList(),
    val pois: List<ClairvoyanceProtocol.NearbyPoi> = emptyList(),
    val oracleSuggestions: List<CvOracleSuggestion> = emptyList(),
    val questRefinements: List<CvQuestRefinement> = emptyList(),
    val pendingPlacePrompt: PendingPlacePrompt? = null,
    val pendingVoicePreview: CvOracleSuggestion? = null,
    val headingDeg: Float = 0f,
    val compassNeedsCalib: Boolean = false,
    val watchCompassNeedsCalib: Boolean = false,
    val rangeMeters: Int = 1600,
    val userLat: Double? = null,
    val userLon: Double? = null,
    val xpProgress: ClairvoyanceProtocol.XpLevelProgress = ClairvoyanceProtocol.computeLevelProgress(0),
    val lastXpGain: Int = 0,
    val leveledUpTo: Int? = null,
    val lastCompleteAnim: QuestCompleteAnimEvent? = null,
    val syncing: Boolean = false,
    val oracleLoading: Boolean = false,
    val oracleStatusText: String? = null,
    val refinementsLoading: Boolean = false,
    val refinementsStatusText: String? = null,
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
    val watchSyncStatus: String? = null,
    val testingIntegrations: Boolean = false,
    val integrationTestResults: List<IntegrationTestResult> = emptyList(),
    val googleAuthBusy: Boolean = false,
    val googleAuthStatus: String? = null,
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
    val googleAuth = GoogleAuthManager(appContext)
    private val contextCache = ClairvoyanceContextCache(appContext)
    private val keepOauthClient = GpsOAuthClient()
    private val keepTokenProvider = object : KeepAccessTokenProvider {
        override suspend fun getAccessToken(forceRefresh: Boolean): String {
            val nowSec = System.currentTimeMillis() / 1000L
            if (!forceRefresh) {
                val cachedTok = store.getToken(ClairvoyanceStore.TOKEN_KEEP_ACCESS)
                val exp = store.getToken(ClairvoyanceStore.TOKEN_KEEP_ACCESS_EXPIRY)?.toLongOrNull()
                if (!cachedTok.isNullOrBlank() && (exp == null || nowSec < exp - 120L)) {
                    return cachedTok
                }
            }
            val email = store.getToken(ClairvoyanceStore.TOKEN_KEEP_EMAIL)
                ?: throw IllegalStateException("Google Keep email not set")
            val master = store.getToken(ClairvoyanceStore.TOKEN_KEEP_MASTER)
                ?: throw IllegalStateException("Google Keep master token not set")
            val androidId = store.getToken(ClairvoyanceStore.TOKEN_KEEP_ANDROID_ID)
                ?: GpsOAuthClient.generateAndroidId().also {
                    store.saveToken(ClairvoyanceStore.TOKEN_KEEP_ANDROID_ID, it)
                }
            val res = keepOauthClient.performKeepOAuth(
                email = email,
                masterToken = master,
                androidId = androidId,
            )
            store.saveToken(ClairvoyanceStore.TOKEN_KEEP_ACCESS, res.authToken)
            res.expiresAtEpochSec?.let {
                store.saveToken(ClairvoyanceStore.TOKEN_KEEP_ACCESS_EXPIRY, it.toString())
            }
            return res.authToken
        }
    }
    private val keepSyncClient = KeepSyncClient(tokenProvider = keepTokenProvider)
    private val sensorManager = appContext.getSystemService(SensorManager::class.java)
    private var bridge: ClairvoyancePebbleBridge? = null
    private var foregroundActive = false
    private var watchActive = false
    private var lastSensorEmitMs = 0L
    private var smoothedHeadingDeg = 0f
    private var hasInitialHeading = false
    private var magAccuracy: Int = SensorManager.SENSOR_STATUS_ACCURACY_HIGH
    private var rotAccuracy: Int = SensorManager.SENSOR_STATUS_ACCURACY_HIGH
    private var magAnomalyStreak: Int = 0
    private var rotErrStreak: Int = 0
    private var lastSentWatchHeadingDeg: Int = -1
    private var lastSentWatchCalib: Boolean = false
    private var lastSentWatchHeadingMs: Long = 0L
    private var cachedMapsNavQuery: String? = null
    private var cachedMapsNavPlace: CvPlace? = null
    private var dynamicRangeJob: Job? = null
    private val osmMutex = Mutex()
    private var rawOsmCandidates: List<ClairvoyanceProtocol.NearbyPoi> = emptyList()
    private var lastOsmFetchLat: Double? = null
    private var lastOsmFetchLon: Double? = null
    private var lastOsmFetchRadiusM: Int = 0
    private var lastOsmFetchMs: Long = 0L
    private var rawExternalFingerprints: Map<String, String> = emptyMap()
    private var lastWatchOracleBatch: List<CvOracleSuggestion> = emptyList()

    private val _uiState = MutableStateFlow(
        store.load().let { st ->
            val initialQuests = buildInitialCachedQuests(st)
            val xpProg = ClairvoyanceProtocol.computeLevelProgress(st.totalXp)
            CvUiState(
                settings = st,
                quests = initialQuests,
                rangeMeters = st.rangeMeters.coerceIn(MIN_RANGE_METERS, MAX_RANGE_METERS),
                xpProgress = xpProg,
                oracleSuggestions = st.pendingOracleSuggestions,
                statusText = "${initialQuests.size} quest(s) · Lv ${xpProg.level}",
                storedTokenKeys = store.getStoredTokenKeys(),
            )
        },
    )
    val uiState: StateFlow<CvUiState> = _uiState.asStateFlow()

    private fun buildInitialCachedQuests(st: CvSettings): List<CvQuest> {
        val cached = store.loadCachedQuests()
        val merged = (cached + st.manualQuests)
            .filter {
                !it.completed && !it.deleted &&
                    (it.id == "temp_parked_car" || (it.id !in st.deletedExternalIds && it.id !in st.completedExternalIds)) &&
                    isQuestAllowedByFilters(it, st)
            }
            .distinctBy { it.id }
            .map { q ->
                val ov = st.questOverrides[q.id]
                val withOv = if (ov != null) {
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
                val prefLoc = if (withOv.location == null && withOv.locationCategory.isNotBlank()) {
                    st.preferredCategoryPlaces[withOv.locationCategory.lowercase()]
                } else null
                withOv.copy(location = withOv.location ?: prefLoc)
            }
        return sortQuests(merged, st.activeQuestId, st.sortMode)
    }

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
                rangeMeters = next.rangeMeters.coerceIn(MIN_RANGE_METERS, MAX_RANGE_METERS),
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

    fun markWatchActiveNoRefresh() {
        val wasActive = watchActive
        watchActive = true
        if (!wasActive) {
            _uiState.update { it.copy(watchActive = true) }
            updateSensorState()
        }
    }

    fun setWatchActive(active: Boolean) {
        watchActive = active
        _uiState.update {
            it.copy(
                watchActive = active,
                watchCompassNeedsCalib = if (active) it.watchCompassNeedsCalib else false,
            )
        }
        updateSensorState()
        if (active) {
            scope.launch(Dispatchers.IO) {
                refreshAll(pushToWatch = true)
            }
        }
    }

    fun onWatchCompassCalibChanged(needsCalib: Boolean) {
        _uiState.update { it.copy(watchCompassNeedsCalib = needsCalib) }
    }

    private fun updateSensorState() {
        val want = foregroundActive || watchActive
        if (want) {
            val rot = sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            if (rot != null) {
                sensorManager?.registerListener(this, rot, SensorManager.SENSOR_DELAY_UI)
            }
            val mag = sensorManager?.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
            if (mag != null) {
                sensorManager?.registerListener(this, mag, SensorManager.SENSOR_DELAY_UI)
            }
            updateLastKnownLocation()
            if (dynamicRangeJob?.isActive != true) {
                dynamicRangeJob = scope.launch(Dispatchers.IO) {
                    while (isActive && (foregroundActive || watchActive)) {
                        delay(RANGE_CHECK_INTERVAL_MS)
                        if (!foregroundActive && !watchActive) break
                        runCatching { evaluateDynamicCompassRange() }
                    }
                }
            }
        } else {
            sensorManager?.unregisterListener(this)
            dynamicRangeJob?.cancel()
            dynamicRangeJob = null
        }
    }

    private fun recomputeCompassCalibration() {
        val lowAcc = magAccuracy <= SensorManager.SENSOR_STATUS_ACCURACY_LOW ||
            rotAccuracy <= SensorManager.SENSOR_STATUS_ACCURACY_LOW
        val needsCalib = lowAcc || magAnomalyStreak >= 5 || rotErrStreak >= 4
        if (_uiState.value.compassNeedsCalib != needsCalib) {
            _uiState.update { it.copy(compassNeedsCalib = needsCalib) }
            if (watchActive && _uiState.value.settings.headingMode == 2) {
                val degInt = smoothedHeadingDeg.toInt()
                bridge?.sendHeading(degInt, needsCalib)
                lastSentWatchHeadingDeg = degInt
                lastSentWatchCalib = needsCalib
                lastSentWatchHeadingMs = System.currentTimeMillis()
            }
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null) return
        when (event.sensor.type) {
            Sensor.TYPE_MAGNETIC_FIELD -> {
                magAccuracy = event.accuracy
                val mx = event.values.getOrElse(0) { 0f }
                val my = event.values.getOrElse(1) { 0f }
                val mz = event.values.getOrElse(2) { 0f }
                val magUt = sqrt(mx * mx + my * my + mz * mz)
                if (magUt < 15f || magUt > 85f) {
                    magAnomalyStreak = (magAnomalyStreak + 1).coerceAtMost(10)
                } else {
                    magAnomalyStreak = (magAnomalyStreak - 1).coerceAtLeast(0)
                }
                recomputeCompassCalibration()
                return
            }
            Sensor.TYPE_ROTATION_VECTOR -> {
                rotAccuracy = event.accuracy
                if (event.values.size >= 5 && event.values[4] >= 0f) {
                    if (event.values[4] > 0.44f) {
                        rotErrStreak = (rotErrStreak + 1).coerceAtMost(8)
                    } else {
                        rotErrStreak = (rotErrStreak - 1).coerceAtLeast(0)
                    }
                }
                recomputeCompassCalibration()
            }
            else -> return
        }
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
            val degInt = smoothedHeadingDeg.toInt()
            val calib = _uiState.value.compassNeedsCalib
            if (degInt != lastSentWatchHeadingDeg || calib != lastSentWatchCalib || (now - lastSentWatchHeadingMs >= 1000L)) {
                bridge?.sendHeading(degInt, calib)
                lastSentWatchHeadingDeg = degInt
                lastSentWatchCalib = calib
                lastSentWatchHeadingMs = now
            }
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

    /** Updates import source/type/calendar filters and immediately removes filtered-out quests. */
    fun updateImportFilters(transform: (CvSettings) -> CvSettings) {
        val prev = _uiState.value
        val next = transform(prev.settings)
        val filteredQuests = prev.quests.filter { isQuestAllowedByFilters(it, next) }
        val activeStillValid = next.activeQuestId == null || filteredQuests.any { it.id == next.activeQuestId }
        val finalSettings = if (activeStillValid) next else next.copy(activeQuestId = null)
        val sortedFiltered = sortQuests(filteredQuests, finalSettings.activeQuestId, finalSettings.sortMode)
        _uiState.update {
            it.copy(
                settings = finalSettings,
                quests = sortedFiltered,
            )
        }
        store.saveCachedQuests(sortedFiltered)
        scope.launch(Dispatchers.IO) {
            store.update { cur ->
                val updated = transform(cur)
                if (activeStillValid) updated else updated.copy(activeQuestId = null)
            }
            refreshAll(pushToWatch = watchActive)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        when (sensor?.type) {
            Sensor.TYPE_MAGNETIC_FIELD -> {
                magAccuracy = accuracy
                recomputeCompassCalibration()
            }
            Sensor.TYPE_ROTATION_VECTOR -> {
                rotAccuracy = accuracy
                recomputeCompassCalibration()
            }
        }
    }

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
        if (loc.isHome) return
        if (loc.lat == 0.0 && loc.lon == 0.0) return
        val home = st.homeLocation
        if (home != null && (home.lat != 0.0 || home.lon != 0.0)) {
            if (ClairvoyanceProtocol.haversineMeters(loc.lat, loc.lon, home.lat, home.lon) <= HOME_PARKING_HIDE_METERS) {
                return
            }
            if (ClairvoyanceProtocol.haversineMeters(lat, lon, home.lat, home.lon) <= HOME_PARKING_HIDE_METERS) {
                return
            }
        }
        val distM = ClairvoyanceProtocol.haversineMeters(lat, lon, loc.lat, loc.lon)
        if (distM <= 150.0) {
            store.update { it.copy(lastNotifiedQuestId = activeId) }
            ArrivalCheckWorker.scheduleFiveMinPrompt(appContext, q.id, q.title, loc.label)
        }
    }

    private fun questContentFingerprint(q: CvQuest): String {
        val locPart = q.location?.let {
            val latR = kotlin.math.round(it.lat * 10000.0) / 10000.0
            val lonR = kotlin.math.round(it.lon * 10000.0) / 10000.0
            "${it.label.trim().lowercase()}|$latR|$lonR"
        }.orEmpty()
        return "${q.title.trim().lowercase()}|${q.notes.trim().lowercase()}|${q.dueEpochMs}|${q.dueLabel.trim().lowercase()}|$locPart|${q.importance}"
    }

    private fun questRawFingerprint(q: CvQuest): String {
        return "${q.title.trim().lowercase()}|${q.notes.trim().lowercase()}|${q.dueEpochMs}|${q.dueLabel.trim().lowercase()}|${q.location?.label.orEmpty().trim().lowercase()}"
    }

    private fun obeliskFingerprintFor(q: CvQuest): String {
        return "${questContentFingerprint(q)}##${rawExternalFingerprints[q.id].orEmpty()}"
    }

    fun isUserAtQuest(quest: CvQuest): Boolean {
        val loc = quest.location ?: return true
        if (loc.lat == 0.0 && loc.lon == 0.0) return true
        val uLat = _uiState.value.userLat ?: return true
        val uLon = _uiState.value.userLon ?: return true
        return ClairvoyanceProtocol.haversineMeters(uLat, uLon, loc.lat, loc.lon) <= 250.0
    }

    suspend fun refreshAll(pushToWatch: Boolean = watchActive, forcePushToWatch: Boolean = false) {
        _uiState.update { it.copy(syncing = true, errorText = null) }
        val st = store.load()
        val nowMs = System.currentTimeMillis()
        val errors = mutableListOf<String>()

        val todoistTok = store.getToken(ClairvoyanceStore.TOKEN_TODOIST)
        val tickTok = store.getToken(ClairvoyanceStore.TOKEN_TICKTICK)

        val fetchedExternal = coroutineScope {
            val calJob = async {
                if (st.calendarEnabled) {
                    ClairvoyanceDeviceReaders.readUpcomingCalendar(appContext, excludedCalendarIds = st.excludedCalendarIds)
                } else emptyList()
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
                            entryType = if (ClairvoyanceDeviceReaders.isReminderLikeTitle(item.title)) "reminder" else "task",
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
                            entryType = if (ClairvoyanceDeviceReaders.isReminderLikeTitle(item.title)) "reminder" else "task",
                        )
                    }
                } else emptyList()
            }
            val gtJob = async {
                if (st.googleTasksEnabled && st.googleSignedIn) {
                    val res = withGoogleAutoRefresh(
                        requiredScope = GoogleAuthManager.SCOPE_TASKS,
                        st = st,
                        call = { tok -> todoClient.fetchGoogleTasks(tok, nowMs) },
                        isAuthFailure = { err -> isGoogleAuthError(err) },
                    )
                    if (res == null) {
                        errors.add("Tasks: Sign in with Google in Settings → Keys to reconnect.")
                        emptyList()
                    } else {
                        if (res.isFailure) {
                            val err = res.exceptionOrNull()
                            val msg = err?.message.orEmpty()
                            if (err is GoogleApiDisabledException) {
                                errors.add("Tasks: ${err.message}")
                            } else if (err is GoogleTasksScopeException ||
                                msg.contains("insufficient authentication scopes", ignoreCase = true) ||
                                msg.contains("ACCESS_TOKEN_SCOPE_INSUFFICIENT", ignoreCase = true)
                            ) {
                                errors.add("Tasks: Missing Google Tasks permission — tap Update Scopes in Settings → Keys.")
                            } else if (err is GoogleTasksAuthException || isGoogleAuthError(err)) {
                                errors.add("Tasks: Google session expired — tap Sign in with Google in Settings → Keys.")
                            } else {
                                errors.add("Tasks: $msg")
                            }
                        }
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
                                entryType = if (ClairvoyanceDeviceReaders.isReminderLikeTitle(item.title)) "reminder" else "task",
                            )
                        }
                    }
                } else emptyList()
            }
            val keepJob = async {
                if (st.keepEnabled &&
                    !store.getToken(ClairvoyanceStore.TOKEN_KEEP_EMAIL).isNullOrBlank() &&
                    !store.getToken(ClairvoyanceStore.TOKEN_KEEP_MASTER).isNullOrBlank()
                ) {
                    runCatching {
                        val lists = keepSyncClient.sync(resync = false)
                        val targetName = st.keepGroceryListTitle.trim().ifBlank { "Grocery List" }
                        val matched = lists.firstOrNull { it.title.trim().equals(targetName, ignoreCase = true) }
                            ?: lists.firstOrNull { it.title.contains(targetName, ignoreCase = true) }
                        val count = matched?.uncheckedItems?.size ?: 0
                        val minQty = st.keepMinItemsForQuest.coerceAtLeast(1)
                        if (count >= minQty) {
                            val prefLoc = st.preferredCategoryPlaces["grocery store"]
                            val dueMs = nowMs + 86_400_000L
                            listOf(
                                CvQuest(
                                    id = "keep_grocery_quest",
                                    title = "Go to the grocery store",
                                    notes = "There are $count items on your grocery list",
                                    source = "keep",
                                    dueEpochMs = dueMs,
                                    dueLabel = TodoIntegrationsClient.formatDueLabel(dueMs, nowMs).first,
                                    importance = 3,
                                    location = prefLoc,
                                    locationCategory = "grocery store",
                                    entryType = "task",
                                ),
                            )
                        } else emptyList()
                    }.onFailure { err ->
                        errors.add("Keep: ${err.message ?: "Sync failed"}")
                    }.getOrDefault(emptyList())
                } else emptyList()
            }
            calJob.await() + todoJob.await() + tickJob.await() + gtJob.await() + keepJob.await()
        }
        rawExternalFingerprints = fetchedExternal.associate { it.id to questRawFingerprint(it) }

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

        val liveLoc = updateLastKnownLocation()
        val parkingHiddenNearHome = isParkingSuppressedNearHome(currentSt, liveLoc?.latitude, liveLoc?.longitude)
        if (parkingHiddenNearHome && currentSt.activeQuestId == "temp_parked_car") {
            currentSt = store.update { it.copy(activeQuestId = null) }
        }
        val parkingTempList = if (currentSt.hasSavedParking && !parkingHiddenNearHome) {
            listOf(
                CvQuest(
                    id = "temp_parked_car",
                    title = "Return to your car",
                    notes = "Saved parked car location",
                    source = "temp",
                    dueEpochMs = nowMs,
                    dueLabel = "Parked Car",
                    importance = 1,
                    location = CvPlace("Parked Car", currentSt.savedParkingLat!!, currentSt.savedParkingLon!!),
                    isTemporary = true,
                ),
            )
        } else {
            emptyList()
        }

        // External quests ALWAYS persist until explicitly completed or individually deleted!
        val combined = (mapsTempList + parkingTempList + currentSt.manualQuests + fetchedExternal)
            .filter {
                !it.completed && !it.deleted &&
                    (it.id == "temp_parked_car" || (it.id !in currentSt.deletedExternalIds && it.id !in currentSt.completedExternalIds)) &&
                    isQuestAllowedByFilters(it, currentSt)
            }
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
        if (currentSt.activeQuestId != null && sorted.none { it.id == currentSt.activeQuestId }) {
            currentSt = store.update { it.copy(activeQuestId = null) }
        }
        // Persist & display updated quests immediately before waiting on Overpass POIs
        store.saveCachedQuests(sorted)
        val earlyXp = ClairvoyanceProtocol.computeLevelProgress(currentSt.totalXp)
        _uiState.update {
            it.copy(
                settings = currentSt,
                quests = sorted,
                xpProgress = earlyXp,
                statusText = "${sorted.size} quest(s) · Lv ${earlyXp.level}",
            )
        }

        // Fetch nearby POIs (cached & auto-scaled) if we have a GPS fix or Home location
        val loc = updateLastKnownLocation()
        val anchorLat = loc?.latitude ?: currentSt.homeLocation?.lat
        val anchorLon = loc?.longitude ?: currentSt.homeLocation?.lon
        var pois = _uiState.value.pois
        var effectiveRangeM = currentSt.rangeMeters.coerceIn(MIN_RANGE_METERS, MAX_RANGE_METERS)
        if (anchorLat != null && anchorLon != null) {
            val (scaledRange, selectedPois) = refreshAndScalePois(
                anchorLat = anchorLat,
                anchorLon = anchorLon,
                settings = currentSt,
                quests = sorted,
                forceFetch = false,
            )
            effectiveRangeM = scaledRange
            pois = selectedPois
            if (scaledRange != currentSt.rangeMeters) {
                currentSt = store.update { it.copy(rangeMeters = scaledRange) }
            }
        }

        _uiState.update {
            it.copy(
                settings = currentSt,
                rangeMeters = effectiveRangeM,
                quests = sorted,
                pois = pois,
                xpProgress = ClairvoyanceProtocol.computeLevelProgress(currentSt.totalXp),
                syncing = false,
                statusText = "${sorted.size} quest(s) · Lv ${ClairvoyanceProtocol.computeLevelProgress(currentSt.totalXp).level}",
                errorText = errors.firstOrNull(),
                storedTokenKeys = store.getStoredTokenKeys(),
            )
        }
        if (forcePushToWatch || (pushToWatch && watchActive)) {
            pushWatchSnapshot()
        }
    }

    private fun resolvePriorityOrder(settings: CvSettings): List<ClairvoyanceProtocol.PoiCategory> {
        val mapped = settings.poiPriorityOrder.mapNotNull { ClairvoyanceProtocol.PoiCategory.fromId(it) }.distinct()
        val missing = ClairvoyanceProtocol.PoiCategory.DEFAULT_ORDER.filterNot { it in mapped }
        return mapped + missing
    }

    private suspend fun refreshAndScalePois(
        anchorLat: Double,
        anchorLon: Double,
        settings: CvSettings,
        quests: List<CvQuest>,
        forceFetch: Boolean,
    ): Pair<Int, List<ClairvoyanceProtocol.NearbyPoi>> {
        val targetMax = settings.maxPois.coerceIn(MIN_COMPASS_POIS, 64)
        val currentRange = settings.rangeMeters.coerceIn(MIN_RANGE_METERS, MAX_RANGE_METERS)
        val candidates = osmMutex.withLock {
            val now = System.currentTimeMillis()
            val movedDist = if (lastOsmFetchLat != null && lastOsmFetchLon != null) {
                ClairvoyanceProtocol.haversineMeters(lastOsmFetchLat!!, lastOsmFetchLon!!, anchorLat, anchorLon)
            } else Double.MAX_VALUE
            val cacheExpired = now - lastOsmFetchMs > OSM_CACHE_MAX_AGE_MS
            val needFetch = forceFetch ||
                rawOsmCandidates.isEmpty() ||
                movedDist > OSM_REFETCH_MOVE_M ||
                cacheExpired ||
                (rawOsmCandidates.size < targetMax && lastOsmFetchRadiusM < MAX_RANGE_METERS)
            if (needFetch) {
                // Start with current range (at least 1600m) and escalate up to 10 miles (16094m) until >= 8 POIs found
                val radii = buildList {
                    val start = maxOf(currentRange, 1600).coerceAtMost(MAX_RANGE_METERS)
                    add(start)
                    for (step in listOf(4000, 8047, MAX_RANGE_METERS)) {
                        if (step > start) add(step)
                    }
                }
                var merged = if (movedDist > OSM_REFETCH_MOVE_M) emptyList() else rawOsmCandidates
                var reachedRadius = if (movedDist > OSM_REFETCH_MOVE_M) 0 else lastOsmFetchRadiusM
                for (r in radii) {
                    if (merged.size >= maxOf(MIN_COMPASS_POIS, targetMax) && r > startRadiusFloor(currentRange)) break
                    val fetched = osmClient.searchNearbyOpenStreetMap(
                        anchorLat,
                        anchorLon,
                        r,
                        limit = maxOf(64, targetMax * 2).coerceAtMost(120),
                    ).getOrNull()
                    if (fetched != null) {
                        merged = (merged + fetched).distinctBy { it.id }
                        reachedRadius = maxOf(reachedRadius, r)
                    }
                    if (merged.size >= MIN_COMPASS_POIS && r >= currentRange) {
                        if (merged.size >= targetMax || r >= MAX_RANGE_METERS) break
                    }
                }
                if (merged.isNotEmpty() || rawOsmCandidates.isEmpty()) {
                    rawOsmCandidates = merged
                }
                lastOsmFetchLat = anchorLat
                lastOsmFetchLon = anchorLon
                lastOsmFetchRadiusM = maxOf(reachedRadius, radii.lastOrNull() ?: currentRange)
                lastOsmFetchMs = now
            }
            rawOsmCandidates
        }

        val relCandidates = ClairvoyanceProtocol.recalculateRelative(candidates, anchorLat, anchorLon)
        val activeQ = quests.firstOrNull { it.id == settings.activeQuestId }
        val activeLoc = activeQ?.location?.takeIf { it.lat != 0.0 || it.lon != 0.0 }
        val parkingVisible = settings.hasSavedParking && !isParkingSuppressedNearHome(settings, anchorLat, anchorLon)
        val baseParkingPoi = if (parkingVisible) {
            val pLat = settings.savedParkingLat!!
            val pLon = settings.savedParkingLon!!
            ClairvoyanceProtocol.NearbyPoi(
                id = ClairvoyanceProtocol.PARKING_POI_ID,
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

        val activeIsParking = baseParkingPoi != null && (
            activeQ?.id == "temp_parked_car" ||
                (activeLoc != null && ClairvoyanceProtocol.haversineMeters(
                    activeLoc.lat, activeLoc.lon, baseParkingPoi.lat, baseParkingPoi.lon,
                ) <= 25.0)
            )

        val activeIsHome = activeLoc != null && (
            activeLoc.isHome ||
                (settings.homeLocation != null &&
                    (settings.homeLocation.lat != 0.0 || settings.homeLocation.lon != 0.0) &&
                    ClairvoyanceProtocol.haversineMeters(
                        activeLoc.lat, activeLoc.lon, settings.homeLocation.lat, settings.homeLocation.lon,
                    ) <= 25.0)
            )

        val matched = if (!activeIsParking && !activeIsHome && activeLoc != null) {
            relCandidates.firstOrNull { p ->
                ClairvoyanceProtocol.haversineMeters(p.lat, p.lon, activeLoc.lat, activeLoc.lon) <= 65.0 ||
                    p.name.equals(activeLoc.label, ignoreCase = true)
            }
        } else null
        val destPoi = when {
            activeIsParking -> baseParkingPoi.copy(isDestination = true)
            activeIsHome -> ClairvoyanceProtocol.NearbyPoi(
                id = ClairvoyanceProtocol.HOME_POI_ID,
                name = "Home",
                lat = activeLoc.lat,
                lon = activeLoc.lon,
                iconId = ClairvoyanceProtocol.ICON_HOME,
                bearingDeg = ClairvoyanceProtocol.initialBearingDeg(anchorLat, anchorLon, activeLoc.lat, activeLoc.lon).toInt(),
                distanceMeters = ClairvoyanceProtocol.haversineMeters(anchorLat, anchorLon, activeLoc.lat, activeLoc.lon).toInt(),
                priorityRank = 0,
                category = ClairvoyanceProtocol.PoiCategory.CIVIC_OTHER,
                isDestination = true,
                isHome = true,
            )
            activeLoc != null && matched != null -> matched.copy(isDestination = true)
            activeLoc != null -> ClairvoyanceProtocol.NearbyPoi(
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
            else -> null
        }

        val parkingPoi = if (activeIsParking) null else baseParkingPoi

        val homePoi = if (activeIsHome) null else settings.homeLocation?.takeIf { it.lat != 0.0 || it.lon != 0.0 }?.let { h ->
            ClairvoyanceProtocol.NearbyPoi(
                id = ClairvoyanceProtocol.HOME_POI_ID,
                name = "Home",
                lat = h.lat,
                lon = h.lon,
                iconId = ClairvoyanceProtocol.ICON_HOME,
                bearingDeg = ClairvoyanceProtocol.initialBearingDeg(anchorLat, anchorLon, h.lat, h.lon).toInt(),
                distanceMeters = ClairvoyanceProtocol.haversineMeters(anchorLat, anchorLon, h.lat, h.lon).toInt(),
                priorityRank = 0,
                category = ClairvoyanceProtocol.PoiCategory.CIVIC_OTHER,
                isHome = true,
            )
        }

        val (scaledRange, selected) = computeDynamicRangeAndPois(
            candidates = relCandidates,
            currentRangeM = currentRange,
            targetMaxPois = targetMax,
            priorityOrder = resolvePriorityOrder(settings),
            destination = destPoi,
            parking = parkingPoi,
            home = homePoi,
        )
        return scaledRange to selected
    }

    private fun startRadiusFloor(currentRange: Int): Int = currentRange.coerceIn(MIN_RANGE_METERS, MAX_RANGE_METERS)

    private suspend fun evaluateDynamicCompassRange() {
        val loc = updateLastKnownLocation()
        val st = store.load()
        val anchorLat = loc?.latitude ?: st.homeLocation?.lat ?: return
        val anchorLon = loc?.longitude ?: st.homeLocation?.lon ?: return
        val prevState = _uiState.value
        val (scaledRange, selectedPois) = refreshAndScalePois(
            anchorLat = anchorLat,
            anchorLon = anchorLon,
            settings = st,
            quests = prevState.quests,
            forceFetch = false,
        )
        val rangeChanged = scaledRange != prevState.rangeMeters
        val poisChanged = selectedPois.map { "${it.id}:${it.distanceMeters / 10}:${it.bearingDeg / 2}:${it.isDestination}:${it.isHome}:${it.isParking}" } !=
            prevState.pois.map { "${it.id}:${it.distanceMeters / 10}:${it.bearingDeg / 2}:${it.isDestination}:${it.isHome}:${it.isParking}" }
        val nextSettings = if (scaledRange != st.rangeMeters) {
            store.update { it.copy(rangeMeters = scaledRange) }
        } else st
        if (rangeChanged || poisChanged) {
            _uiState.update {
                it.copy(
                    settings = nextSettings,
                    rangeMeters = scaledRange,
                    pois = selectedPois,
                )
            }
            if (watchActive) {
                bridge?.sendPoiBatches(selectedPois, nextSettings.copy(rangeMeters = scaledRange))
            }
        }
    }

    fun movePoiPriority(categoryId: String, delta: Int) {
        val next = store.update { cur ->
            val currentList = resolvePriorityOrder(cur).map { it.id }.toMutableList()
            val idx = currentList.indexOf(categoryId)
            val newIdx = (idx + delta).coerceIn(0, currentList.lastIndex)
            if (idx >= 0 && newIdx != idx) {
                val item = currentList.removeAt(idx)
                currentList.add(newIdx, item)
            }
            cur.copy(poiPriorityOrder = currentList)
        }
        _uiState.update { it.copy(settings = next) }
        scope.launch(Dispatchers.IO) {
            evaluateDynamicCompassRange()
            if (watchActive) pushWatchSnapshot()
        }
    }

    private fun sortQuests(list: List<CvQuest>, activeId: String?, sortMode: String): List<CvQuest> {
        return when (sortMode) {
            QuestSortMode.IMPORTANCE.name -> list.sortedWith(
                compareByDescending<CvQuest> { it.id == activeId }
                    .thenByDescending { it.isTemporary }
                    .thenByDescending { it.importance }
                    .thenBy { it.dueEpochMs },
            )
            else -> list.sortedWith(
                compareByDescending<CvQuest> { it.id == activeId }
                    .thenByDescending { it.isTemporary }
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
        val nextQuests = sortQuests(
            listOf(tempQuest) + _uiState.value.quests.filterNot { it.id == "temp_dest" },
            "temp_dest",
            nextSettings.sortMode,
        )
        store.saveCachedQuests(nextQuests)
        _uiState.update { cur ->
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
        val sorted = sortQuests(_uiState.value.quests, next.activeQuestId, next.sortMode)
        store.saveCachedQuests(sorted)
        _uiState.update {
            it.copy(
                settings = next,
                quests = sorted,
            )
        }
    }

    fun setActiveQuest(questId: String) {
        val next = store.update { it.copy(activeQuestId = questId, lastNotifiedQuestId = null) }
        val sorted = sortQuests(_uiState.value.quests, questId, next.sortMode)
        store.saveCachedQuests(sorted)
        _uiState.update {
            it.copy(
                settings = next,
                quests = sorted,
            )
        }
        scope.launch(Dispatchers.IO) {
            refreshAll(pushToWatch = watchActive)
        }
    }

    fun setActiveQuestFromWatch(idx: Int) {
        scope.launch(Dispatchers.IO) {
            if (_uiState.value.quests.isEmpty()) {
                refreshAll(pushToWatch = false)
            }
            val quest = _uiState.value.quests.getOrNull(idx) ?: return@launch
            val next = store.update { it.copy(activeQuestId = quest.id, lastNotifiedQuestId = null) }
            val sorted = sortQuests(_uiState.value.quests, quest.id, next.sortMode)
            store.saveCachedQuests(sorted)
            _uiState.update {
                it.copy(
                    settings = next,
                    quests = sorted,
                )
            }
            refreshAll(pushToWatch = true, forcePushToWatch = true)
        }
    }

    fun setAutoObelisk(enabled: Boolean, intervalHours: Int) {
        val hrs = if (intervalHours in AutoObeliskWorker.ALLOWED_HOURS) intervalHours else 6
        val next = store.update { it.copy(autoObeliskEnabled = enabled, autoObeliskIntervalHours = hrs) }
        _uiState.update { it.copy(settings = next) }
        AutoObeliskWorker.scheduleOrCancel(appContext, enabled, hrs)
    }

    fun clearActiveQuest() {
        val next = store.update { it.copy(activeQuestId = null, lastNotifiedQuestId = null) }
        val sorted = sortQuests(_uiState.value.quests, null, next.sortMode)
        store.saveCachedQuests(sorted)
        _uiState.update {
            it.copy(
                settings = next,
                quests = sorted,
            )
        }
        scope.launch(Dispatchers.IO) {
            refreshAll(pushToWatch = true, forcePushToWatch = true)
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
        val next = store.update { it.copy(manualQuests = listOf(q) + it.manualQuests) }
        val sorted = sortQuests(listOf(q) + _uiState.value.quests.filterNot { it.id == q.id }, next.activeQuestId, next.sortMode)
        store.saveCachedQuests(sorted)
        _uiState.update { it.copy(settings = next, quests = sorted) }
        scope.launch(Dispatchers.IO) { refreshAll(pushToWatch = watchActive) }
    }

    fun updateQuest(updated: CvQuest) {
        val next = store.update { st ->
            if (updated.isTemporary || updated.source == "temp" || updated.source == "manual" || updated.source == "oracle" || updated.source == "voice") {
                st.copy(manualQuests = st.manualQuests.map { if (it.id == updated.id) updated else it })
            } else {
                st.copy(questOverrides = st.questOverrides + (updated.id to updated))
            }
        }
        val sorted = sortQuests(_uiState.value.quests.map { if (it.id == updated.id) updated else it }, next.activeQuestId, next.sortMode)
        store.saveCachedQuests(sorted)
        _uiState.update { it.copy(settings = next, quests = sorted) }
        scope.launch(Dispatchers.IO) { refreshAll(pushToWatch = watchActive) }
    }

    fun deleteQuest(quest: CvQuest) {
        if (quest.id == "temp_parked_car") {
            CvParkingClearWorker.cancel(appContext)
            val next = store.update { st ->
                st.copy(
                    savedParkingLat = null,
                    savedParkingLon = null,
                    savedParkingAtMs = 0L,
                    activeQuestId = if (st.activeQuestId == quest.id) null else st.activeQuestId,
                )
            }
            val remaining = _uiState.value.quests.filterNot { it.id == quest.id }
            store.saveCachedQuests(remaining)
            _uiState.update { it.copy(settings = next, quests = remaining) }
            scope.launch(Dispatchers.IO) { refreshAll(pushToWatch = watchActive) }
            return
        }
        val next = store.update { st ->
            val nextActive = if (st.activeQuestId == quest.id) null else st.activeQuestId
            val delEntry = DismissedOracleEntry(
                key = quest.title.lowercase().trim(),
                title = quest.title,
                reason = quest.notes,
                locationLabel = quest.location?.label.orEmpty(),
                dismissedAtMs = System.currentTimeMillis(),
            )
            val nextHistory = if (quest.isTemporary || quest.source == "temp") {
                st.dismissedOracleHistory
            } else {
                (listOf(delEntry) + st.dismissedOracleHistory.filterNot { it.key == delEntry.key }).take(250)
            }
            if (quest.isTemporary || quest.source == "temp" || quest.source == "manual" || quest.source == "oracle" || quest.source == "voice") {
                st.copy(
                    manualQuests = st.manualQuests.filterNot { it.id == quest.id },
                    dismissedOracleKeys = if (quest.isTemporary || quest.source == "temp") st.dismissedOracleKeys else st.dismissedOracleKeys + delEntry.key,
                    dismissedOracleHistory = nextHistory,
                    activeQuestId = nextActive,
                )
            } else {
                st.copy(
                    deletedExternalIds = st.deletedExternalIds + quest.id,
                    dismissedOracleKeys = st.dismissedOracleKeys + delEntry.key,
                    dismissedOracleHistory = nextHistory,
                    activeQuestId = nextActive,
                )
            }
        }
        val remaining = _uiState.value.quests.filterNot { it.id == quest.id }
        store.saveCachedQuests(remaining)
        _uiState.update { it.copy(settings = next, quests = remaining) }
        scope.launch(Dispatchers.IO) { refreshAll(pushToWatch = watchActive) }
    }

    fun abandonQuestFromWatch(idx: Int) {
        scope.launch(Dispatchers.IO) {
            if (_uiState.value.quests.isEmpty()) {
                refreshAll(pushToWatch = false)
            }
            val quest = _uiState.value.quests.getOrNull(idx) ?: return@launch
            deleteQuest(quest)
            refreshAll(pushToWatch = true, forcePushToWatch = true)
        }
    }

    fun acceptOracleFromWatch(idx: Int) {
        val sug = lastWatchOracleBatch.getOrNull(idx)
            ?: _uiState.value.oracleSuggestions.getOrNull(idx)
            ?: return
        acceptOracleSuggestion(sug, forcePushToWatch = true)
    }

    fun dismissOracleFromWatch(idx: Int) {
        val sug = lastWatchOracleBatch.getOrNull(idx)
            ?: _uiState.value.oracleSuggestions.getOrNull(idx)
            ?: return
        dismissOracleSuggestion(sug)
    }

    fun completeQuestFromWatch(idx: Int) {
        scope.launch(Dispatchers.IO) {
            if (_uiState.value.quests.isEmpty()) {
                refreshAll(pushToWatch = false)
            }
            val quest = _uiState.value.quests.getOrNull(idx) ?: return@launch
            completeQuest(quest, forcePushToWatch = true)
        }
    }

    fun completeQuest(quest: CvQuest, forcePushToWatch: Boolean = false) {
        val xpGain = if (quest.isTemporary) 25 else ClairvoyanceProtocol.xpForImportance(quest.importance)
        val beforeLvl = ClairvoyanceProtocol.computeLevelProgress(store.load().totalXp).level
        val next = store.update { st ->
            val newXp = st.totalXp + xpGain
            val nextActive = if (st.activeQuestId == quest.id) null else st.activeQuestId
            if (quest.id == "temp_parked_car") {
                CvParkingClearWorker.cancel(appContext)
            }
            val clearMaps = (quest.id == "temp_maps_nav")
            val completedEntry = DismissedOracleEntry(
                key = quest.title.lowercase().trim(),
                title = quest.title,
                reason = quest.notes,
                locationLabel = quest.location?.label.orEmpty(),
                dismissedAtMs = System.currentTimeMillis(),
            )
            val nextCompletedHistory = if (quest.isTemporary || quest.source == "temp") {
                st.completedQuestHistory
            } else {
                (listOf(completedEntry) + st.completedQuestHistory.filterNot { it.key == completedEntry.key }).take(250)
            }
            when (quest.source) {
                "temp", "manual", "oracle", "voice" -> st.copy(
                    manualQuests = st.manualQuests.filterNot { it.id == quest.id },
                    mapsNavActive = if (clearMaps) false else st.mapsNavActive,
                    mapsNavName = if (clearMaps) "" else st.mapsNavName,
                    mapsNavQuery = if (clearMaps) "" else st.mapsNavQuery,
                    savedParkingLat = if (quest.id == "temp_parked_car") null else st.savedParkingLat,
                    savedParkingLon = if (quest.id == "temp_parked_car") null else st.savedParkingLon,
                    savedParkingAtMs = if (quest.id == "temp_parked_car") 0L else st.savedParkingAtMs,
                    totalXp = newXp,
                    activeQuestId = nextActive,
                    completedQuestHistory = nextCompletedHistory,
                )
                "calendar" -> st.copy(
                    // Calendar entries are NEVER modified in Android Calendar
                    completedExternalIds = st.completedExternalIds + quest.id,
                    totalXp = newXp,
                    activeQuestId = nextActive,
                    completedQuestHistory = nextCompletedHistory,
                )
                else -> st.copy(
                    completedExternalIds = st.completedExternalIds + quest.id,
                    totalXp = newXp,
                    activeQuestId = nextActive,
                    completedQuestHistory = nextCompletedHistory,
                )
            }
        }
        val afterProg = ClairvoyanceProtocol.computeLevelProgress(next.totalXp)
        val effImp = if (quest.isTemporary) 1 else quest.importance.coerceIn(1, 5)
        val leveledUpTo = if (afterProg.level > beforeLvl) afterProg.level else null
        val remaining = _uiState.value.quests.filterNot { q -> q.id == quest.id }
        store.saveCachedQuests(remaining)
        val animEv = if (foregroundActive) {
            QuestCompleteAnimEvent(
                questTitle = quest.title,
                importance = effImp,
                xpGain = xpGain,
                isTemporary = quest.isTemporary,
                leveledUpTo = leveledUpTo,
                newLevel = afterProg.level,
            )
        } else null
        _uiState.update {
            it.copy(
                settings = next,
                quests = remaining,
                xpProgress = afterProg,
                lastXpGain = xpGain,
                leveledUpTo = leveledUpTo,
                lastCompleteAnim = animEv ?: it.lastCompleteAnim,
                statusText = "+$xpGain XP!",
            )
        }
        val shouldPush = watchActive || forcePushToWatch
        scope.launch(Dispatchers.IO) {
            if (shouldPush) {
                bridge?.sendXpAwarded(xpGain, afterProg, effImp)
                pushWatchSnapshot()
            }
            when (quest.source) {
                "todoist" -> store.getToken(ClairvoyanceStore.TOKEN_TODOIST)?.let { todoClient.completeTodoistTask(it, quest.id) }
                "ticktick" -> {
                    val tok = store.getToken(ClairvoyanceStore.TOKEN_TICKTICK)
                    val pid = quest.externalProjectId
                    if (!tok.isNullOrBlank() && !pid.isNullOrBlank()) todoClient.completeTickTickTask(tok, pid, quest.id)
                }
                "gtasks" -> {
                    val stNow = store.load()
                    val lid = quest.externalListId
                    if (stNow.googleSignedIn && !lid.isNullOrBlank()) {
                        withGoogleAutoRefresh(
                            requiredScope = GoogleAuthManager.SCOPE_TASKS,
                            st = stNow,
                            call = { tok -> todoClient.completeGoogleTask(tok, lid, quest.id) },
                            isAuthFailure = { err -> isGoogleAuthError(err) },
                        )
                    }
                }
            }
            refreshAll(pushToWatch = shouldPush, forcePushToWatch = forcePushToWatch)
        }
    }

    fun clearXpBanner() {
        _uiState.update { it.copy(lastXpGain = 0, leveledUpTo = null) }
    }

    fun clearCompleteAnim() {
        _uiState.update { it.copy(lastCompleteAnim = null) }
    }

    private suspend fun getCachedSmsSnippets(st: CvSettings, forceFull: Boolean = false): List<String> {
        if (!st.smsContextEnabled || !ClairvoyanceDeviceReaders.hasSmsPerm(appContext)) return emptyList()
        val now = System.currentTimeMillis()
        val cutoffMs = now - 21L * 24L * 60L * 60L * 1000L
        val existing = contextCache.loadSmsCache()
        val needFull = forceFull || existing.entries.isEmpty() ||
            (now - existing.lastFullIndexMs > ClairvoyanceContextCache.SMS_FULL_REFRESH_TTL_MS)
        val delta = if (needFull) {
            ClairvoyanceDeviceReaders.readSavedContactMessagesIncremental(
                context = appContext,
                daysBack = 21,
                maxMessages = 250,
                sinceSmsMs = 0L,
                sinceMmsSec = 0L,
            )
        } else {
            ClairvoyanceDeviceReaders.readSavedContactMessagesIncremental(
                context = appContext,
                daysBack = 21,
                maxMessages = 100,
                sinceSmsMs = existing.lastSmsDateMs,
                sinceMmsSec = existing.lastMmsDateSec,
            )
        }
        val merged = (if (needFull) delta.entries else (delta.entries + existing.entries))
            .filter { it.dateMs >= cutoffMs }
            .distinctBy { "${it.dateMs / 60_000L}|${it.isSent}|${it.senderKey}|${it.formatted.take(48)}" }
            .sortedByDescending { it.dateMs }
            .take(250)
        contextCache.saveSmsCache(
            SmsContextCache(
                entries = merged,
                lastSmsDateMs = maxOf(existing.lastSmsDateMs, delta.maxSmsDateMs),
                lastMmsDateSec = maxOf(existing.lastMmsDateSec, delta.maxMmsDateSec),
                lastFullIndexMs = if (needFull) now else existing.lastFullIndexMs,
            ),
        )
        return merged.map { it.formatted }
    }

    private suspend fun getCachedGmailSnippets(
        st: CvSettings,
        forceRefresh: Boolean = false,
    ): Pair<List<String>, Throwable?> {
        if (!st.gmailContextEnabled || !st.googleSignedIn) return emptyList<String>() to null
        val now = System.currentTimeMillis()
        val existing = contextCache.loadGmailCache()
        if (!forceRefresh && existing.snippets.isNotEmpty() &&
            (now - existing.lastFetchMs < ClairvoyanceContextCache.GMAIL_CACHE_TTL_MS)
        ) {
            return existing.snippets to null
        }
        val gmailRes = withGoogleAutoRefresh(
            requiredScope = GoogleAuthManager.SCOPE_GMAIL_READONLY,
            st = st,
            call = { tok -> geminiClient.fetchRecentGmailSnippetsResult(tok, maxMessages = 20) },
            isAuthFailure = { err -> isGoogleAuthError(err) },
        )
        val fetched = gmailRes?.getOrNull()
        if (fetched != null) {
            contextCache.saveGmailCache(GmailContextCache(snippets = fetched, lastFetchMs = now))
            return fetched to null
        }
        return existing.snippets to gmailRes?.exceptionOrNull()
    }

    fun clearContextCacheForSource(sms: Boolean = false, gmail: Boolean = false) {
        scope.launch(Dispatchers.IO) {
            if (sms) contextCache.clearSmsCache()
            if (gmail) contextCache.clearGmailCache()
        }
    }

    suspend fun pushOracleSuggestionsToWatch(items: List<CvOracleSuggestion>) {
        lastWatchOracleBatch = items.take(5)
        val b = bridge ?: return
        if (items.isEmpty()) {
            b.sendOracleEmpty("No new quests found")
            return
        }
        items.take(5).forEachIndexed { i, s ->
            b.sendOracleItem(i, s)
            if (i + 1 < items.size.coerceAtMost(5)) delay(45L)
        }
    }

    fun consultOracle(pushToWatch: Boolean = false) {
        _uiState.update { it.copy(oracleLoading = true, oracleStatusText = null, errorText = null) }
        scope.launch(Dispatchers.IO) {
            executeOracleScan(pushToWatch = pushToWatch)
        }
    }

    suspend fun runAutoObeliskCheck(): List<CvOracleSuggestion> {
        return executeOracleScan(pushToWatch = false)
    }

    private suspend fun executeOracleScan(pushToWatch: Boolean): List<CvOracleSuggestion> {
        return try {
            executeOracleScanInner(pushToWatch)
        } catch (t: Throwable) {
            val msg = t.message?.take(80) ?: t.javaClass.simpleName
            _uiState.update { it.copy(oracleLoading = false, oracleStatusText = "Obelisk error: $msg", errorText = msg) }
            if (pushToWatch) {
                runCatching { bridge?.sendOracleEmpty("Obelisk error") }
            }
            emptyList()
        }
    }

    private suspend fun executeOracleScanInner(pushToWatch: Boolean): List<CvOracleSuggestion> {
        val key = store.getToken(ClairvoyanceStore.TOKEN_GEMINI)
        if (key.isNullOrBlank()) {
            val msg = "Add your Gemini API key in Settings → Keys."
            _uiState.update { it.copy(oracleLoading = false, oracleStatusText = msg, errorText = msg) }
            if (pushToWatch) bridge?.sendOracleEmpty("Add Gemini key in app")
            return emptyList()
        }
        val st = store.load()
        val sms = getCachedSmsSnippets(st, forceFull = false)
        val contacts = if (st.contactsContextEnabled) ClairvoyanceDeviceReaders.readContactAddresses(appContext) else emptyList()
        val (gmail, gmailErr) = withTimeoutOrNull(8_000L) {
            getCachedGmailSnippets(st, forceRefresh = false)
        } ?: (emptyList<String>() to IllegalStateException("Gmail timed out"))
        val calTitles = if (st.calendarEnabled) {
            val existingCal = _uiState.value.quests.filter { it.source == "calendar" }.map { "${it.title} (${it.dueLabel})" }
            if (existingCal.isNotEmpty()) {
                existingCal
            } else {
                ClairvoyanceDeviceReaders.readUpcomingCalendar(appContext, excludedCalendarIds = st.excludedCalendarIds)
                    .map { "${it.title} (${it.dueLabel})" }
            }
        } else emptyList()
        val nearLat = _uiState.value.userLat ?: st.homeLocation?.lat
        val nearLon = _uiState.value.userLon ?: st.homeLocation?.lon
        val learned = st.preferredCategoryPlaces.values.map { it.label }

        val scanSummary = "Scanned ${sms.size} text(s) (21d), ${gmail.size} email(s), ${calTitles.size} calendar event(s)."
        if (sms.isEmpty() && gmail.isEmpty() && calTitles.isEmpty()) {
            val reason = when {
                gmailErr != null -> gmailErr.message ?: "Gmail error"
                !st.smsContextEnabled && !st.gmailContextEnabled && !st.calendarEnabled ->
                    "All Obelisk sources are turned off. Enable SMS, Gmail, or Calendar in Settings → Sources."
                st.smsContextEnabled && !ClairvoyanceDeviceReaders.hasSmsPerm(appContext) ->
                    "SMS Context is on, but READ_SMS permission is not granted."
                st.gmailContextEnabled && !st.googleSignedIn ->
                    "Gmail Obelisk is on, but Google Account is not signed in (Settings → Keys)."
                else ->
                    "$scanSummary No recent texts, emails, or events found to analyze."
            }
            _uiState.update { it.copy(oracleLoading = false, oracleStatusText = reason, errorText = reason) }
            if (pushToWatch) bridge?.sendOracleEmpty("No sources to scan")
            return emptyList()
        }

        // Build complete history of dismissed / previously handled Obelisk suggestions
        // (including legacy key-only entries) so Gemini won't suggest paraphrased repeats.
        val historyKeys = st.dismissedOracleHistory.map { it.key }.toSet()
        val legacyEntries = st.dismissedOracleKeys
            .filterNot { it in historyKeys }
            .map { DismissedOracleEntry(key = it, title = it) }
        val allDismissed = (st.dismissedOracleHistory + st.completedQuestHistory + legacyEntries)
            .distinctBy { it.key }
        val dismissedForPrompt = allDismissed
            .take(200)
            .map { entry ->
                if (entry.reason.isNotBlank()) "${entry.title} (${entry.reason.take(90)})" else entry.title
            }
        val existingQuestList = _uiState.value.quests

        val res = geminiClient.recommendQuests(
            apiKey = key,
            existingTitles = existingQuestList.map { it.title },
            smsSnippets = sms,
            gmailSnippets = gmail,
            calendarTitles = calTitles,
            contactAddresses = contacts,
            homeLabel = st.homeLocation?.label,
            nearLat = nearLat,
            nearLon = nearLon,
            learnedPlaceLabels = learned,
            dismissedItems = dismissedForPrompt,
        )
        if (res.isFailure) {
            val errMsg = res.exceptionOrNull()?.message ?: "Gemini Obelisk request failed"
            _uiState.update { it.copy(oracleLoading = false, oracleStatusText = "$scanSummary $errMsg", errorText = errMsg) }
            if (pushToWatch) bridge?.sendOracleEmpty("Obelisk error")
            return emptyList()
        }
        val now = System.currentTimeMillis()
        val rawRecs = res.getOrDefault(emptyList()).take(8)
        val keptForBatch = mutableListOf<Pair<String, String>>()
        val keptRecs = mutableListOf<GeminiLocationClient.RecommendedQuest>()
        var filteredCount = 0
        for (rec in rawRecs) {
            val k = rec.title.lowercase().trim()
            val isDismissed = k in st.dismissedOracleKeys ||
                allDismissed.any { entry ->
                    GeminiLocationClient.isSimilarToDismissed(
                        candidateTitle = rec.title,
                        candidateReason = rec.reason,
                        dismissedTitle = entry.title,
                        dismissedReason = entry.reason,
                    )
                } ||
                existingQuestList.any { q ->
                    GeminiLocationClient.isSimilarToDismissed(
                        candidateTitle = rec.title,
                        candidateReason = rec.reason,
                        dismissedTitle = q.title,
                        dismissedReason = q.notes,
                    )
                } ||
                keptForBatch.any { (prevTitle, prevReason) ->
                    GeminiLocationClient.isSimilarToDismissed(
                        candidateTitle = rec.title,
                        candidateReason = rec.reason,
                        dismissedTitle = prevTitle,
                        dismissedReason = prevReason,
                    )
                }
            if (isDismissed) {
                filteredCount++
            } else {
                keptForBatch.add(rec.title to rec.reason)
                keptRecs.add(rec)
            }
        }

        // Resolve place geocoding concurrently with a 5s timeout each so Nominatim never stalls Obelisk!
        val items = coroutineScope {
            keptRecs.map { rec ->
                async {
                    val k = rec.title.lowercase().trim()
                    val catKey = rec.locationCategory.trim().lowercase()
                    val saved = if (catKey.isNotBlank()) st.preferredCategoryPlaces[catKey] else null
                    val loc = when {
                        saved != null -> saved
                        rec.needsLocationPrompt -> null
                        rec.kind == GeminiLocationClient.InferredKind.HOME -> st.homeLocation
                        else -> rec.queries.firstOrNull()?.let { q ->
                            withTimeoutOrNull(5_000L) { resolvePlace(q, nearLat, nearLon) }
                                ?.copy(label = rec.locationLabel.ifBlank { q })
                        }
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
            }.awaitAll()
        }

        val finalStatus = when {
            items.isNotEmpty() && filteredCount > 0 ->
                "$scanSummary Filtered $filteredCount duplicate/dismissed."
            items.isNotEmpty() -> scanSummary
            rawRecs.isNotEmpty() -> "$scanSummary All ${rawRecs.size} found quest(s) were already accepted or dismissed."
            else -> "$scanSummary Gemini found no new actionable tasks in these messages."
        }
        if (items.isNotEmpty()) {
            store.update { cur -> cur.copy(pendingOracleSuggestions = items) }
        }
        _uiState.update { it.copy(oracleSuggestions = items, oracleLoading = false, oracleStatusText = finalStatus) }
        if (pushToWatch) {
            pushOracleSuggestionsToWatch(items)
        }
        return items
    }

    fun acceptOracleSuggestion(sug: CvOracleSuggestion, forcePushToWatch: Boolean = false) {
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
        val entry = DismissedOracleEntry(
            key = sug.key,
            title = sug.title,
            reason = sug.reason,
            locationLabel = sug.location?.label.orEmpty(),
            dismissedAtMs = System.currentTimeMillis(),
        )
        val next = store.update { cur ->
            val nextHistory = (listOf(entry) + cur.dismissedOracleHistory.filterNot { it.key == sug.key }).take(250)
            cur.copy(
                manualQuests = listOf(q) + cur.manualQuests,
                dismissedOracleKeys = cur.dismissedOracleKeys + sug.key,
                dismissedOracleHistory = nextHistory,
                pendingOracleSuggestions = cur.pendingOracleSuggestions.filterNot { it.key == sug.key },
            )
        }
        val sortedWithNew = sortQuests(listOf(q) + _uiState.value.quests.filterNot { it.id == q.id }, next.activeQuestId, next.sortMode)
        store.saveCachedQuests(sortedWithNew)
        _uiState.update {
            it.copy(
                settings = next,
                quests = sortedWithNew,
                oracleSuggestions = it.oracleSuggestions.filterNot { o -> o.key == sug.key },
                pendingPlacePrompt = if (promptNeeded) {
                    PendingPlacePrompt(id, sug.title, catKey, sug.locationPromptQuestion.ifBlank { "Which $catKey do you prefer to go to?" })
                } else it.pendingPlacePrompt,
            )
        }
        scope.launch(Dispatchers.IO) { refreshAll(pushToWatch = watchActive || forcePushToWatch, forcePushToWatch = forcePushToWatch) }
    }

    fun consultObeliskExistingQuests() {
        _uiState.update {
            it.copy(
                refinementsLoading = true,
                refinementsStatusText = null,
                questRefinements = emptyList(),
                errorText = null,
            )
        }
        scope.launch(Dispatchers.IO) {
            val st = store.load()
            // Only reassess quests from other integrations / manual entry — never Obelisk-added or temp quests.
            val allNonObelisk = _uiState.value.quests.filter {
                it.source != "oracle" && !it.isTemporary && it.source != "temp"
            }
            if (allNonObelisk.isEmpty()) {
                _uiState.update {
                    it.copy(
                        refinementsLoading = false,
                        refinementsStatusText = "No non-Obelisk quests to review yet.",
                    )
                }
                return@launch
            }
            val targets = allNonObelisk.filter { q ->
                st.obeliskEditedFingerprints[q.id] != obeliskFingerprintFor(q)
            }
            if (targets.isEmpty()) {
                _uiState.update {
                    it.copy(
                        refinementsLoading = false,
                        refinementsStatusText = "All quests were already refined by the Obelisk (no changes detected since).",
                    )
                }
                return@launch
            }
            runObeliskReassessment(targets = targets, singleQuest = false)
        }
    }

    fun consultObeliskSingleQuest(quest: CvQuest) {
        _uiState.update {
            it.copy(
                refinementsLoading = true,
                refinementsStatusText = null,
                questRefinements = emptyList(),
                errorText = null,
            )
        }
        scope.launch(Dispatchers.IO) {
            runObeliskReassessment(targets = listOf(quest), singleQuest = true)
        }
    }

    private suspend fun runObeliskReassessment(targets: List<CvQuest>, singleQuest: Boolean) {
        val key = store.getToken(ClairvoyanceStore.TOKEN_GEMINI)
        if (key.isNullOrBlank()) {
            _uiState.update {
                it.copy(
                    refinementsLoading = false,
                    refinementsStatusText = "Add your Gemini API key in Settings → Keys.",
                )
            }
            return
        }
        val st = store.load()
        val sms = getCachedSmsSnippets(st, forceFull = false)
        val (gmail, _) = getCachedGmailSnippets(st, forceRefresh = false)
        val contacts = if (st.contactsContextEnabled) ClairvoyanceDeviceReaders.readContactAddresses(appContext) else emptyList()
        val nearLat = _uiState.value.userLat ?: st.homeLocation?.lat
        val nearLon = _uiState.value.userLon ?: st.homeLocation?.lon
        val learned = st.preferredCategoryPlaces.values.map { it.label }

        val targetedGmailById: Map<String, List<String>> = if (st.gmailContextEnabled && st.googleSignedIn) {
            val tok = resolveGoogleToken(GoogleAuthManager.SCOPE_GMAIL_READONLY, st)
            if (!tok.isNullOrBlank()) {
                coroutineScope {
                    targets.take(12).map { q ->
                        async {
                            q.id to geminiClient.fetchGmailSnippets(tok, q.title, maxMessages = if (singleQuest) 5 else 3)
                        }
                    }.associate { it.await() }
                }
            } else emptyMap()
        } else emptyMap()

        val inputs = targets.map { q ->
            GeminiLocationClient.QuestInput(
                id = q.id,
                title = q.title,
                description = q.notes,
                dueLabel = q.dueLabel,
                existingLocationHint = if (q.location?.isHome == true) "Home" else q.location?.label.orEmpty(),
                gmailSnippets = targetedGmailById[q.id].orEmpty(),
            )
        }
        val res = geminiClient.reassessExistingQuests(
            apiKey = key,
            quests = inputs,
            smsSnippets = sms,
            gmailSnippets = gmail,
            contactAddresses = contacts,
            homeLabel = st.homeLocation?.label,
            nearLat = nearLat,
            nearLon = nearLon,
            learnedPlaceLabels = learned,
        )
        if (res.isFailure) {
            val msg = res.exceptionOrNull()?.message ?: "Gemini reassessment failed"
            _uiState.update { it.copy(refinementsLoading = false, refinementsStatusText = msg, errorText = msg) }
            return
        }
        val byId = targets.associateBy { it.id }
        val proposed = res.getOrDefault(emptyList()).mapNotNull { r ->
            val orig = byId[r.id] ?: return@mapNotNull null
            val resolvedLoc = when {
                r.suggestedKind == GeminiLocationClient.InferredKind.HOME -> st.homeLocation
                r.suggestedQueries.isNotEmpty() -> {
                    val qStr = r.suggestedQueries.first()
                    resolvePlace(qStr, nearLat, nearLon)?.copy(label = r.suggestedLocationLabel?.ifBlank { qStr } ?: qStr)
                }
                !r.suggestedLocationLabel.isNullOrBlank() ->
                    resolvePlace(r.suggestedLocationLabel!!, nearLat, nearLon)?.copy(label = r.suggestedLocationLabel!!)
                else -> null
            }
            val currentLocLbl = if (orig.location == null || orig.location.isHome) "Home" else orig.location.label.ifBlank { "Home" }
            CvQuestRefinement(
                id = orig.id,
                currentTitle = orig.title,
                currentNotes = orig.notes,
                currentDueLabel = orig.dueLabel,
                currentImportance = orig.importance,
                currentLocationLabel = currentLocLbl,
                suggestedTitle = r.suggestedTitle?.takeIf { !it.equals(orig.title, ignoreCase = true) },
                suggestedNotes = r.suggestedNotes?.takeIf { !it.equals(orig.notes, ignoreCase = true) },
                suggestedImportance = r.suggestedImportance?.takeIf { it != orig.importance },
                suggestedDueLabel = r.suggestedDueLabel?.takeIf { !it.equals(orig.dueLabel, ignoreCase = true) },
                suggestedDueEpochMs = r.suggestedDueEpochMs,
                suggestedLocation = resolvedLoc,
                suggestedLocationCategory = r.suggestedLocationCategory,
                reason = r.reason,
            )
        }.filter {
            it.suggestedTitle != null || it.suggestedNotes != null || it.suggestedImportance != null ||
                it.suggestedDueLabel != null || it.suggestedDueEpochMs != null ||
                it.suggestedLocation != null
        }
        val summary = if (proposed.isNotEmpty()) {
            if (singleQuest) {
                "Found details for \"${targets.first().title}\" using ${sms.size} cached text(s) & ${gmail.size} email(s)."
            } else {
                "Reviewed ${targets.size} quest(s) using ${sms.size} cached text(s) & ${gmail.size} email(s)."
            }
        } else {
            if (singleQuest) {
                "No additional details found for \"${targets.first().title}\"."
            } else {
                "Reviewed ${targets.size} quest(s) — all already look accurate!"
            }
        }
        _uiState.update {
            it.copy(
                questRefinements = proposed,
                refinementsLoading = false,
                refinementsStatusText = summary,
            )
        }
    }

    fun approveQuestRefinement(ref: CvQuestRefinement) {
        val orig = _uiState.value.quests.firstOrNull { it.id == ref.id } ?: run {
            denyQuestRefinement(ref)
            return
        }
        val updated = orig.copy(
            title = ref.suggestedTitle ?: orig.title,
            notes = ref.suggestedNotes ?: orig.notes,
            importance = (ref.suggestedImportance ?: orig.importance).coerceIn(1, 5),
            dueLabel = ref.suggestedDueLabel ?: orig.dueLabel,
            dueEpochMs = ref.suggestedDueEpochMs ?: orig.dueEpochMs,
            location = ref.suggestedLocation ?: orig.location,
            locationCategory = ref.suggestedLocationCategory.ifBlank { orig.locationCategory },
        )
        store.update { st ->
            st.copy(obeliskEditedFingerprints = st.obeliskEditedFingerprints + (updated.id to obeliskFingerprintFor(updated)))
        }
        _uiState.update { cur ->
            cur.copy(questRefinements = cur.questRefinements.filterNot { it.id == ref.id })
        }
        updateQuest(updated)
    }

    fun denyQuestRefinement(ref: CvQuestRefinement) {
        _uiState.update { cur ->
            cur.copy(questRefinements = cur.questRefinements.filterNot { it.id == ref.id })
        }
    }

    fun dismissOracleSuggestion(sug: CvOracleSuggestion) {
        val entry = DismissedOracleEntry(
            key = sug.key,
            title = sug.title,
            reason = sug.reason,
            locationLabel = sug.location?.label.orEmpty(),
            dismissedAtMs = System.currentTimeMillis(),
        )
        val next = store.update { cur ->
            val nextHistory = (listOf(entry) + cur.dismissedOracleHistory.filterNot { it.key == sug.key }).take(250)
            cur.copy(
                dismissedOracleKeys = cur.dismissedOracleKeys + sug.key,
                dismissedOracleHistory = nextHistory,
                pendingOracleSuggestions = cur.pendingOracleSuggestions.filterNot { it.key == sug.key },
            )
        }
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
            val clean = dictatedText.trim()
            if (clean.isEmpty()) return@launch
            try {
                val st = store.load()
                val key = store.getToken(ClairvoyanceStore.TOKEN_GEMINI).orEmpty()
                val nearLat = _uiState.value.userLat ?: st.homeLocation?.lat
                val nearLon = _uiState.value.userLon ?: st.homeLocation?.lon
                val res = withTimeoutOrNull(15_000L) {
                    geminiClient.parseVoiceQuest(
                        apiKey = key,
                        dictatedText = clean,
                        homeLabel = st.homeLocation?.label,
                        nearLat = nearLat,
                        nearLon = nearLon,
                        learnedPlaceLabels = st.preferredCategoryPlaces.values.map { it.label },
                    )
                }
                val rec = res?.getOrNull() ?: GeminiLocationClient.RecommendedQuest(
                    title = clean.take(48),
                    reason = "Added by voice",
                    dueLabel = "Tomorrow",
                    dueEpochMs = System.currentTimeMillis() + 86_400_000L,
                    kind = GeminiLocationClient.InferredKind.HOME,
                    locationLabel = "Home",
                    queries = emptyList(),
                    importance = 2,
                )
                val dueMs = rec.dueEpochMs ?: (System.currentTimeMillis() + 86_400_000L)
                val catKey = rec.locationCategory.lowercase().trim()
                val loc = st.preferredCategoryPlaces[catKey]
                    ?: if (rec.kind == GeminiLocationClient.InferredKind.HOME) {
                        st.homeLocation
                    } else {
                        rec.queries.firstOrNull()?.let { q ->
                            withTimeoutOrNull(5_000L) { resolvePlace(q, nearLat, nearLon) }
                                ?.copy(label = rec.locationLabel.ifBlank { q })
                        }
                    }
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
            } catch (_: Throwable) {
                val dueMs = System.currentTimeMillis() + 86_400_000L
                val fallback = CvOracleSuggestion(
                    key = clean.lowercase().trim(),
                    title = clean.take(48),
                    reason = "Added by voice",
                    dueLabel = "Tomorrow",
                    dueEpochMs = dueMs,
                    importance = 2,
                    location = store.load().homeLocation,
                )
                _uiState.update { it.copy(pendingVoicePreview = fallback) }
                runCatching { bridge?.sendVoicePreview(fallback) }
            }
        }
    }

    fun confirmVoiceQuest() {
        val preview = _uiState.value.pendingVoicePreview ?: return
        _uiState.update { it.copy(pendingVoicePreview = null) }
        acceptOracleSuggestion(preview, forcePushToWatch = true)
    }

    fun setHomeFromCurrentLocation() {
        val loc = updateLastKnownLocation()
        if (loc != null) {
            store.update { it.copy(homeLocation = CvPlace("Home", loc.latitude, loc.longitude, isHome = true)) }
            scope.launch(Dispatchers.IO) { refreshAll(pushToWatch = watchActive) }
        }
    }

    fun adjustRange(rangeM: Int) {
        val clamped = rangeM.coerceIn(MIN_RANGE_METERS, MAX_RANGE_METERS)
        val next = store.update { it.copy(rangeMeters = clamped) }
        _uiState.update { it.copy(settings = next, rangeMeters = clamped) }
        scope.launch(Dispatchers.IO) {
            pushWatchSettingsNow()
            evaluateDynamicCompassRange()
        }
    }

    fun setMaxPois(maxPois: Int) {
        val clamped = maxPois.coerceIn(MIN_COMPASS_POIS, 64)
        val next = store.update { it.copy(maxPois = clamped) }
        _uiState.update { it.copy(settings = next) }
        scope.launch(Dispatchers.IO) {
            pushWatchSettingsNow()
            evaluateDynamicCompassRange()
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
            bridge?.sendWatchSettings(
                st,
                phoneHeadingDeg = if (hasInitialHeading) smoothedHeadingDeg.toInt() else null,
                phoneNeedsCalib = _uiState.value.compassNeedsCalib,
            )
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
                val home = store.load().homeLocation
                val nearHome = home != null && (home.lat != 0.0 || home.lon != 0.0) &&
                    ClairvoyanceProtocol.haversineMeters(lat, lon, home.lat, home.lon) <= CvParkingReceiver.HOME_PARKING_EXCLUSION_METERS
                if (nearHome) {
                    _uiState.update { it.copy(statusText = "Near Home — parking not saved (within 0.5 mi)") }
                    return@launch
                }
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

    fun syncWatchNow() {
        _uiState.update { it.copy(watchSyncStatus = "Syncing to Pebble...") }
        scope.launch(Dispatchers.IO) {
            refreshAll(pushToWatch = true, forcePushToWatch = true)
        }
    }

    fun runIntegrationTests() {
        if (_uiState.value.testingIntegrations) return
        val initial = listOf(
            "Gemini AI",
            "Google Tasks",
            "Gmail (Obelisk)",
            "Todoist",
            "TickTick",
            "Google Keep",
            "OpenStreetMap (POIs)",
            "Android Calendar",
            "SMS (Contacts)",
            "Contacts",
            "Pebble Watch",
        ).map { IntegrationTestResult(it, IntegrationTestStatus.RUNNING, "Testing...") }
        _uiState.update { it.copy(testingIntegrations = true, integrationTestResults = initial) }

        scope.launch(Dispatchers.IO) {
            val st = store.load()
            val geminiKey = store.getToken(ClairvoyanceStore.TOKEN_GEMINI).orEmpty()
            val todoistTok = store.getToken(ClairvoyanceStore.TOKEN_TODOIST).orEmpty()
            val tickTok = store.getToken(ClairvoyanceStore.TOKEN_TICKTICK).orEmpty()
            val loc = updateLastKnownLocation()
            val lat = loc?.latitude ?: st.homeLocation?.lat ?: 37.7749
            val lon = loc?.longitude ?: st.homeLocation?.lon ?: -122.4194

            data class IntegrationOutcome(
                val status: IntegrationTestStatus,
                val detail: String,
                val actionUrl: String? = null,
                val actionLabel: String? = null,
            )

            suspend fun timedOutcome(name: String, block: suspend () -> IntegrationOutcome): IntegrationTestResult {
                val t0 = System.currentTimeMillis()
                val outcome = runCatching { block() }.getOrElse { err ->
                    if (err is GoogleApiDisabledException) {
                        IntegrationOutcome(IntegrationTestStatus.FAIL, err.message ?: "API disabled", err.activationUrl, "Enable API in Google Cloud")
                    } else {
                        IntegrationOutcome(IntegrationTestStatus.FAIL, err.message ?: err.javaClass.simpleName)
                    }
                }
                return IntegrationTestResult(
                    name = name,
                    status = outcome.status,
                    detail = outcome.detail,
                    latencyMs = System.currentTimeMillis() - t0,
                    actionUrl = outcome.actionUrl,
                    actionLabel = outcome.actionLabel,
                )
            }

            suspend fun timed(name: String, block: suspend () -> Pair<IntegrationTestStatus, String>): IntegrationTestResult =
                timedOutcome(name) {
                    val (status, detail) = block()
                    IntegrationOutcome(status, detail)
                }

            fun publish(result: IntegrationTestResult) {
                _uiState.update { cur ->
                    cur.copy(
                        integrationTestResults = cur.integrationTestResults.map {
                            if (it.name == result.name) result else it
                        },
                    )
                }
            }

            coroutineScope {
                launch {
                    publish(
                        timed("Gemini AI") {
                            if (geminiKey.isBlank()) {
                                IntegrationTestStatus.WARN to "Not set"
                            } else {
                                val res = geminiClient.testConnection(geminiKey)
                                res.fold(
                                    onSuccess = { IntegrationTestStatus.OK to it },
                                    onFailure = { IntegrationTestStatus.FAIL to (it.message ?: "Failed") },
                                )
                            }
                        },
                    )
                }
                launch {
                    publish(
                        timedOutcome("Google Tasks") {
                            if (!st.googleSignedIn) {
                                IntegrationOutcome(IntegrationTestStatus.WARN, "Sign in with Google in Keys")
                            } else {
                                val res = withGoogleAutoRefresh(
                                    requiredScope = GoogleAuthManager.SCOPE_TASKS,
                                    st = st,
                                    call = { tok -> todoClient.fetchGoogleTasks(tok) },
                                    isAuthFailure = { err -> isGoogleAuthError(err) },
                                )
                                if (res == null) {
                                    IntegrationOutcome(IntegrationTestStatus.WARN, "Tasks scope not granted (tap Update Scopes)")
                                } else {
                                    res.fold(
                                        onSuccess = { IntegrationOutcome(IntegrationTestStatus.OK, "Returned ${it.size} active task(s)") },
                                        onFailure = { err ->
                                            if (err is GoogleApiDisabledException) {
                                                IntegrationOutcome(IntegrationTestStatus.FAIL, err.message ?: "API disabled", err.activationUrl, "Enable API in Google Cloud")
                                            } else {
                                                IntegrationOutcome(IntegrationTestStatus.FAIL, err.message ?: "Failed")
                                            }
                                        },
                                    )
                                }
                            }
                        },
                    )
                }
                launch {
                    publish(
                        timedOutcome("Gmail (Obelisk)") {
                            if (!st.googleSignedIn) {
                                IntegrationOutcome(IntegrationTestStatus.WARN, "Sign in with Google in Keys")
                            } else {
                                val res = withGoogleAutoRefresh(
                                    requiredScope = GoogleAuthManager.SCOPE_GMAIL_READONLY,
                                    st = st,
                                    call = { tok -> geminiClient.testGmailConnection(tok) },
                                    isAuthFailure = { err -> isGoogleAuthError(err) },
                                )
                                if (res == null) {
                                    IntegrationOutcome(IntegrationTestStatus.WARN, "Gmail scope not granted (tap Update Scopes)")
                                } else {
                                    res.fold(
                                        onSuccess = { IntegrationOutcome(IntegrationTestStatus.OK, it) },
                                        onFailure = { err ->
                                            if (err is GoogleApiDisabledException) {
                                                IntegrationOutcome(IntegrationTestStatus.FAIL, err.message ?: "API disabled", err.activationUrl, "Enable API in Google Cloud")
                                            } else {
                                                IntegrationOutcome(IntegrationTestStatus.FAIL, err.message ?: "Failed")
                                            }
                                        },
                                    )
                                }
                            }
                        },
                    )
                }
                launch {
                    publish(
                        timed("Todoist") {
                            if (todoistTok.isBlank()) {
                                IntegrationTestStatus.WARN to "Not set"
                            } else {
                                val res = todoClient.fetchTodoistTasks(todoistTok)
                                res.fold(
                                    onSuccess = { IntegrationTestStatus.OK to "Returned ${it.size} task(s)" },
                                    onFailure = { IntegrationTestStatus.FAIL to (it.message ?: "Failed") },
                                )
                            }
                        },
                    )
                }
                launch {
                    publish(
                        timed("TickTick") {
                            if (tickTok.isBlank()) {
                                IntegrationTestStatus.WARN to "Not set"
                            } else {
                                val res = todoClient.fetchTickTickTasks(tickTok)
                                res.fold(
                                    onSuccess = { IntegrationTestStatus.OK to "Returned ${it.size} task(s)" },
                                    onFailure = { IntegrationTestStatus.FAIL to (it.message ?: "Failed") },
                                )
                            }
                        },
                    )
                }
                launch {
                    publish(
                        timed("Google Keep") {
                            val kEmail = store.getToken(ClairvoyanceStore.TOKEN_KEEP_EMAIL).orEmpty()
                            val kMaster = store.getToken(ClairvoyanceStore.TOKEN_KEEP_MASTER).orEmpty()
                            when {
                                !st.keepEnabled -> IntegrationTestStatus.WARN to "Toggle off in Sources"
                                kEmail.isBlank() || kMaster.isBlank() -> IntegrationTestStatus.WARN to "Keep credentials not set"
                                else -> {
                                    val lists = keepSyncClient.sync(resync = false)
                                    val target = st.keepGroceryListTitle.trim().ifBlank { "Grocery List" }
                                    val match = lists.firstOrNull { it.title.trim().equals(target, ignoreCase = true) }
                                        ?: lists.firstOrNull { it.title.contains(target, ignoreCase = true) }
                                    if (match != null) {
                                        IntegrationTestStatus.OK to "Found '${match.title}' (${match.uncheckedItems.size} unchecked)"
                                    } else {
                                        IntegrationTestStatus.WARN to "Synced ${lists.size} list(s); '$target' not found"
                                    }
                                }
                            }
                        },
                    )
                }
                launch {
                    publish(
                        timed("OpenStreetMap (POIs)") {
                            val res = osmClient.searchNearbyOpenStreetMap(lat, lon, 1600, limit = 10)
                            res.fold(
                                onSuccess = { list ->
                                    if (list.isNotEmpty()) {
                                        IntegrationTestStatus.OK to "Returned ${list.size} POIs (e.g. ${list.first().name.take(24)})"
                                    } else {
                                        IntegrationTestStatus.WARN to "Responded OK, 0 POIs within 1 mi"
                                    }
                                },
                                onFailure = { IntegrationTestStatus.FAIL to (it.message ?: "Failed") },
                            )
                        },
                    )
                }
                launch {
                    publish(
                        timed("Android Calendar") {
                            when {
                                !st.calendarEnabled -> IntegrationTestStatus.WARN to "Toggle off in Sources"
                                !ClairvoyanceDeviceReaders.hasCalendarPerm(appContext) -> IntegrationTestStatus.FAIL to "Missing READ_CALENDAR permission"
                                else -> {
                                    val events = ClairvoyanceDeviceReaders.readUpcomingCalendar(appContext)
                                    IntegrationTestStatus.OK to "Read ${events.size} upcoming event(s)"
                                }
                            }
                        },
                    )
                }
                launch {
                    publish(
                        timed("SMS (Contacts)") {
                            when {
                                !st.smsContextEnabled -> IntegrationTestStatus.WARN to "Toggle off in Sources"
                                !ClairvoyanceDeviceReaders.hasSmsPerm(appContext) -> IntegrationTestStatus.FAIL to "Missing READ_SMS permission"
                                !ClairvoyanceDeviceReaders.hasContactsPerm(appContext) -> IntegrationTestStatus.FAIL to "Missing READ_CONTACTS permission"
                                else -> {
                                    val msgs = getCachedSmsSnippets(st, forceFull = false)
                                    IntegrationTestStatus.OK to "Cached ${msgs.size} text(s) (21d)"
                                }
                            }
                        },
                    )
                }
                launch {
                    publish(
                        timed("Contacts") {
                            when {
                                !st.contactsContextEnabled -> IntegrationTestStatus.WARN to "Toggle off in Sources"
                                !ClairvoyanceDeviceReaders.hasContactsPerm(appContext) -> IntegrationTestStatus.FAIL to "Missing READ_CONTACTS permission"
                                else -> {
                                    val addrs = ClairvoyanceDeviceReaders.readContactAddresses(appContext)
                                    IntegrationTestStatus.OK to "Read ${addrs.size} address(es)"
                                }
                            }
                        },
                    )
                }
                launch {
                    publish(
                        timed("Pebble Watch") {
                            val b = bridge
                            if (b == null) {
                                IntegrationTestStatus.FAIL to "Bridge unavailable"
                            } else {
                                val ok = b.sendWatchSettings(
                                    st.copy(rangeMeters = _uiState.value.rangeMeters),
                                    phoneHeadingDeg = if (hasInitialHeading) smoothedHeadingDeg.toInt() else null,
                                    phoneNeedsCalib = _uiState.value.compassNeedsCalib,
                                )
                                if (ok) {
                                    IntegrationTestStatus.OK to "Watch app acknowledged ping"
                                } else {
                                    IntegrationTestStatus.WARN to "No reply (open Clairvoyance on watch)"
                                }
                            }
                        },
                    )
                }
            }

            _uiState.update { it.copy(testingIntegrations = false) }
        }
    }

    private fun isGoogleAuthError(err: Throwable?): Boolean {
        if (err is GoogleTasksAuthException) return true
        val msg = err?.message.orEmpty()
        return msg.contains("HTTP 401", ignoreCase = true) ||
            msg.contains("UNAUTHENTICATED", ignoreCase = true) ||
            msg.contains("invalid authentication credentials", ignoreCase = true) ||
            msg.contains("Token expired", ignoreCase = true)
    }

    private suspend fun resolveGoogleToken(requiredScope: String, st: CvSettings): String? {
        if (!st.googleSignedIn) return null
        val includeTasks = st.googleTasksEnabled || GoogleAuthManager.SCOPE_TASKS in st.googleGrantedScopes
        val includeGmail = st.gmailContextEnabled || GoogleAuthManager.SCOPE_GMAIL_READONLY in st.googleGrantedScopes
        return googleAuth.getSilentAccessToken(
            requiredScope = requiredScope,
            accountEmail = st.googleAccountEmail,
            includeTasks = includeTasks || requiredScope == GoogleAuthManager.SCOPE_TASKS,
            includeGmail = includeGmail || requiredScope == GoogleAuthManager.SCOPE_GMAIL_READONLY,
        )
    }

    private suspend fun <T> withGoogleAutoRefresh(
        requiredScope: String,
        st: CvSettings,
        call: suspend (String) -> Result<T>,
        isAuthFailure: (Throwable?) -> Boolean,
    ): Result<T>? {
        val initialTok = resolveGoogleToken(requiredScope, st) ?: return null
        val firstRes = call(initialTok)
        if (firstRes.isSuccess || !isAuthFailure(firstRes.exceptionOrNull())) {
            return firstRes
        }
        val includeTasks = st.googleTasksEnabled || GoogleAuthManager.SCOPE_TASKS in st.googleGrantedScopes
        val includeGmail = st.gmailContextEnabled || GoogleAuthManager.SCOPE_GMAIL_READONLY in st.googleGrantedScopes
        val freshTok = googleAuth.clearAndRefreshToken(
            staleToken = initialTok,
            requiredScope = requiredScope,
            accountEmail = st.googleAccountEmail,
            includeTasks = includeTasks || requiredScope == GoogleAuthManager.SCOPE_TASKS,
            includeGmail = includeGmail || requiredScope == GoogleAuthManager.SCOPE_GMAIL_READONLY,
        ) ?: return firstRes
        return call(freshTok)
    }

    fun startGoogleSignIn(
        launchConsent: (PendingIntent) -> Unit,
        includeTasks: Boolean? = null,
        includeGmail: Boolean? = null,
    ) {
        if (_uiState.value.googleAuthBusy) return
        val cur = store.load()
        val reqTasks = includeTasks ?: if (cur.googleSignedIn) true else true
        val reqGmail = includeGmail ?: if (cur.googleSignedIn) true else true
        _uiState.update { it.copy(googleAuthBusy = true, googleAuthStatus = "Connecting to Google...") }
        scope.launch(Dispatchers.IO) {
            val scopes = googleAuth.buildRequestedScopes(includeTasks = reqTasks, includeGmail = reqGmail)
            when (val outcome = googleAuth.authorize(scopes, accountEmail = cur.googleAccountEmail)) {
                is GoogleAuthManager.AuthOutcome.Authorized -> {
                    completeGoogleSignIn(outcome.accessToken, outcome.grantedScopes)
                }
                is GoogleAuthManager.AuthOutcome.NeedsConsent -> {
                    kotlinx.coroutines.withContext(Dispatchers.Main) {
                        launchConsent(outcome.pendingIntent)
                    }
                }
                is GoogleAuthManager.AuthOutcome.Error -> {
                    _uiState.update { it.copy(googleAuthBusy = false, googleAuthStatus = outcome.message) }
                }
            }
        }
    }

    fun handleGoogleAuthResult(activity: Activity, data: Intent?, resultCode: Int = Activity.RESULT_OK) {
        scope.launch(Dispatchers.IO) {
            when (val outcome = googleAuth.parseActivityResult(activity, data, resultCode)) {
                is GoogleAuthManager.AuthOutcome.Authorized -> {
                    completeGoogleSignIn(outcome.accessToken, outcome.grantedScopes)
                }
                is GoogleAuthManager.AuthOutcome.Error -> {
                    _uiState.update { it.copy(googleAuthBusy = false, googleAuthStatus = outcome.message) }
                }
                is GoogleAuthManager.AuthOutcome.NeedsConsent -> {
                    _uiState.update { it.copy(googleAuthBusy = false, googleAuthStatus = "Additional consent required.") }
                }
            }
        }
    }

    fun onGoogleAuthCancelled() {
        _uiState.update { it.copy(googleAuthBusy = false, googleAuthStatus = "Google sign-in cancelled.") }
    }

    private suspend fun completeGoogleSignIn(accessToken: String, grantedScopes: Set<String>) {
        val fetchedEmail = googleAuth.fetchSignedInEmail(accessToken)
        // Purge any legacy manually-pasted Google OAuth tokens from disk immediately
        store.saveToken(ClairvoyanceStore.TOKEN_GTASKS, null)
        store.saveToken(ClairvoyanceStore.TOKEN_GMAIL, null)
        val hasTasks = GoogleAuthManager.SCOPE_TASKS in grantedScopes || grantedScopes.isEmpty()
        val hasGmail = GoogleAuthManager.SCOPE_GMAIL_READONLY in grantedScopes || grantedScopes.isEmpty()
        val next = store.update { cur ->
            val mergedScopes = if (grantedScopes.isNotEmpty()) grantedScopes else cur.googleGrantedScopes
            cur.copy(
                googleSignedIn = true,
                googleAccountEmail = fetchedEmail ?: cur.googleAccountEmail,
                googleGrantedScopes = mergedScopes,
                googleTasksEnabled = cur.googleTasksEnabled || hasTasks,
                gmailContextEnabled = cur.gmailContextEnabled || hasGmail,
            )
        }
        val label = next.googleAccountEmail ?: "Google account"
        _uiState.update {
            it.copy(
                settings = next,
                storedTokenKeys = store.getStoredTokenKeys(),
                googleAuthBusy = false,
                googleAuthStatus = "Connected as $label (auto-refresh active).",
            )
        }
        refreshAll(pushToWatch = watchActive)
    }

    fun disconnectGoogle() {
        _uiState.update { it.copy(googleAuthBusy = true, googleAuthStatus = "Revoking Google access...") }
        scope.launch(Dispatchers.IO) {
            val cur = store.load()
            val scopesToRevoke = (cur.googleGrantedScopes + setOf(
                GoogleAuthManager.SCOPE_EMAIL,
                GoogleAuthManager.SCOPE_TASKS,
                GoogleAuthManager.SCOPE_GMAIL_READONLY,
            )).map { Scope(it) }
            googleAuth.revokeAndClear(cur.googleAccountEmail, scopesToRevoke)
            store.saveToken(ClairvoyanceStore.TOKEN_GTASKS, null)
            store.saveToken(ClairvoyanceStore.TOKEN_GMAIL, null)
            val next = store.update {
                it.copy(
                    googleSignedIn = false,
                    googleAccountEmail = null,
                    googleGrantedScopes = emptySet(),
                    googleTasksEnabled = false,
                    gmailContextEnabled = false,
                )
            }
            _uiState.update {
                it.copy(
                    settings = next,
                    storedTokenKeys = store.getStoredTokenKeys(),
                    googleAuthBusy = false,
                    googleAuthStatus = "Disconnected and revoked Google access.",
                )
            }
            refreshAll(pushToWatch = watchActive)
        }
    }

    suspend fun pushWatchSnapshot(): Boolean {
        val b = bridge ?: run {
            _uiState.update { it.copy(watchSyncStatus = "Pebble bridge unavailable.") }
            return false
        }
        if (_uiState.value.userLat == null || _uiState.value.userLon == null) {
            updateLastKnownLocation()
        }
        val st = _uiState.value
        val activeId = st.settings.activeQuestId
        val summaries = st.quests.take(ClairvoyanceProtocol.MAX_QUESTS_PROTOCOL).map { q ->
            val isActive = q.id == activeId
            ClairvoyanceProtocol.QuestSummary(
                id = q.id,
                title = q.title,
                dueLabel = if (isActive) "Active Quest" else q.dueLabel,
                locationLabel = if (q.location == null || q.location.isHome) "Home" else q.location.label.ifBlank { "Home" },
                importance = q.importance,
                isActive = isActive,
                hasLocation = q.location != null,
                atLocation = isUserAtQuest(q),
                isHome = q.location?.isHome == true,
                isOverdue = q.dueEpochMs < System.currentTimeMillis(),
                isTemporary = q.isTemporary,
            )
        }
        val settingsOk = b.sendWatchSettings(
            st.settings.copy(rangeMeters = st.rangeMeters),
            phoneHeadingDeg = if (hasInitialHeading) smoothedHeadingDeg.toInt() else null,
            phoneNeedsCalib = st.compassNeedsCalib,
        )
        delay(50L)
        val poisOk = b.sendPoiBatches(st.pois, st.settings.copy(rangeMeters = st.rangeMeters))
        delay(50L)
        val xpOk = b.sendXpState(st.xpProgress)
        delay(50L)
        val questsOk = b.sendQuestBatches(summaries)
        val anyOk = settingsOk || poisOk || xpOk || questsOk
        _uiState.update {
            it.copy(
                watchSyncStatus = if (anyOk) {
                    "Synced ${summaries.size} quest(s) & ${st.pois.size} POI(s) to Pebble."
                } else {
                    "Could not reach Pebble. Open Clairvoyance on watch and verify Pebble app connection."
                },
            )
        }
        return anyOk
    }

    companion object {
        const val MIN_COMPASS_POIS = 8
        const val MIN_RANGE_METERS = 150
        const val MAX_RANGE_METERS = 16094 // 10.0 miles
        const val HOME_PARKING_HIDE_METERS = 402.34 // 0.25 miles
        const val RANGE_CHECK_INTERVAL_MS = 4_000L
        private const val OSM_CACHE_MAX_AGE_MS = 120_000L
        private const val OSM_REFETCH_MOVE_M = 150.0

        fun isParkingSuppressedNearHome(st: CvSettings, userLat: Double?, userLon: Double?): Boolean {
            val home = st.homeLocation ?: return false
            if (home.lat == 0.0 && home.lon == 0.0) return false
            if (userLat != null && userLon != null &&
                ClairvoyanceProtocol.haversineMeters(userLat, userLon, home.lat, home.lon) <= HOME_PARKING_HIDE_METERS
            ) {
                return true
            }
            val pLat = st.savedParkingLat
            val pLon = st.savedParkingLon
            if (pLat != null && pLon != null &&
                ClairvoyanceProtocol.haversineMeters(pLat, pLon, home.lat, home.lon) <= HOME_PARKING_HIDE_METERS
            ) {
                return true
            }
            return false
        }

        fun isQuestAllowedByFilters(q: CvQuest, st: CvSettings): Boolean {
            if (q.isTemporary || q.source == "manual" || q.source == "oracle" || q.source == "voice" || q.source == "temp") {
                return true
            }
            when (q.source) {
                "calendar" -> {
                    if (!st.calendarEnabled) return false
                    if (q.calendarId != null && q.calendarId in st.excludedCalendarIds) return false
                }
                "todoist" -> if (!st.todoistEnabled) return false
                "ticktick" -> if (!st.ticktickEnabled) return false
                "gtasks" -> if (!st.googleTasksEnabled) return false
                "keep" -> if (!st.keepEnabled) return false
            }
            return when (q.entryType) {
                "task" -> st.importTasksEnabled
                "event" -> st.importEventsEnabled
                "reminder" -> st.importRemindersEnabled
                "all_day" -> st.importAllDayEnabled
                else -> true
            }
        }

        /**
         * Dynamically scales the compass range (150m..10mi) so normal POIs (excluding Home,
         * Parking, and active Destination) stay between 8 and [targetMaxPois].
         */
        fun computeDynamicRangeAndPois(
            candidates: List<ClairvoyanceProtocol.NearbyPoi>,
            currentRangeM: Int,
            targetMaxPois: Int,
            priorityOrder: List<ClairvoyanceProtocol.PoiCategory> = ClairvoyanceProtocol.PoiCategory.DEFAULT_ORDER,
            destination: ClairvoyanceProtocol.NearbyPoi? = null,
            parking: ClairvoyanceProtocol.NearbyPoi? = null,
            home: ClairvoyanceProtocol.NearbyPoi? = null,
        ): Pair<Int, List<ClairvoyanceProtocol.NearbyPoi>> {
            val maxP = targetMaxPois.coerceIn(MIN_COMPASS_POIS, 64)
            var rangeM = currentRangeM.coerceIn(MIN_RANGE_METERS, MAX_RANGE_METERS)
            val normalWithinMax = candidates
                .asSequence()
                .filter { !it.isDestination && !it.isParking && !it.isHome }
                .filter { cand ->
                    if (destination != null && (destination.lat != 0.0 || destination.lon != 0.0) &&
                        ClairvoyanceProtocol.haversineMeters(cand.lat, cand.lon, destination.lat, destination.lon) <= 20.0
                    ) return@filter false
                    if (home != null && (home.lat != 0.0 || home.lon != 0.0) &&
                        ClairvoyanceProtocol.haversineMeters(cand.lat, cand.lon, home.lat, home.lon) <= 20.0
                    ) return@filter false
                    if (parking != null && (parking.lat != 0.0 || parking.lon != 0.0) &&
                        ClairvoyanceProtocol.haversineMeters(cand.lat, cand.lon, parking.lat, parking.lon) <= 20.0
                    ) return@filter false
                    true
                }
                .distinctBy { it.id.ifBlank { "${it.name}:${it.lat}:${it.lon}" } }
                .filter { it.distanceMeters <= MAX_RANGE_METERS }
                .sortedBy { it.distanceMeters }
                .toList()

            val countInRange = normalWithinMax.count { it.distanceMeters <= rangeM }
            rangeM = when {
                normalWithinMax.size < MIN_COMPASS_POIS -> MAX_RANGE_METERS
                countInRange < MIN_COMPASS_POIS ->
                    (normalWithinMax[MIN_COMPASS_POIS - 1].distanceMeters + 50).coerceIn(MIN_RANGE_METERS, MAX_RANGE_METERS)
                countInRange > maxP ->
                    normalWithinMax[maxP - 1].distanceMeters.coerceIn(MIN_RANGE_METERS, MAX_RANGE_METERS)
                else -> rangeM
            }

            val selected = ClairvoyanceProtocol.selectPrioritizedPois(
                candidates = candidates,
                maxPois = maxP,
                rangeMeters = rangeM,
                priorityOrder = priorityOrder,
                destination = destination,
                parking = parking,
                home = home,
            )
            return rangeM to selected
        }
    }
}
