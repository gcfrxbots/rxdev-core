package com.rxdev.clairvoyance

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import com.keepebble.core.clairvoyance.ClairvoyanceProtocol
import com.keepebble.core.clairvoyance.OsmPlacesClient
import com.keepebble.core.questlog.GeminiLocationClient
import com.keepebble.core.questlog.TodoIntegrationsClient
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
)

class ClairvoyanceRepository(
    context: Context,
    val store: ClairvoyanceStore,
    private val scope: CoroutineScope,
    private val osmClient: OsmPlacesClient = OsmPlacesClient(),
    private val todoClient: TodoIntegrationsClient = TodoIntegrationsClient(),
    private val geminiClient: GeminiLocationClient = GeminiLocationClient(),
) : SensorEventListener {

    private val appContext = context.applicationContext
    private val sensorManager = appContext.getSystemService(SensorManager::class.java)
    private var bridge: ClairvoyancePebbleBridge? = null
    private var foregroundActive = false
    private var watchActive = false
    private var lastSensorEmitMs = 0L

    private val _uiState = MutableStateFlow(
        store.load().let { st ->
            CvUiState(
                settings = st,
                xpProgress = ClairvoyanceProtocol.computeLevelProgress(st.totalXp),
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
                refreshAll(pushToWatch = watchActive)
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
        if (now - lastSensorEmitMs < 60L) return
        lastSensorEmitMs = now
        val rotMatrix = FloatArray(9)
        val orient = FloatArray(3)
        SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)
        SensorManager.getOrientation(rotMatrix, orient)
        val deg = ((Math.toDegrees(orient[0].toDouble()) + 360.0) % 360.0).toFloat()
        _uiState.update { it.copy(headingDeg = deg) }
        if (watchActive) {
            bridge?.sendHeading(deg.toInt())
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

        // External quests ALWAYS persist until explicitly completed or individually deleted!
        val combined = (st.manualQuests + fetchedExternal)
            .filter { !it.completed && !it.deleted && it.id !in st.deletedExternalIds && it.id !in st.completedExternalIds }
            .distinctBy { it.id }
            .map { q ->
                val ov = st.questOverrides[q.id]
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
                    st.preferredCategoryPlaces[merged.locationCategory.lowercase()]
                } else null
                merged.copy(location = merged.location ?: prefLoc)
            }

        val sorted = sortQuests(combined, st.activeQuestId, st.sortMode)

        // Fetch nearby POIs if we have a GPS fix or Home location
        val loc = updateLastKnownLocation()
        val anchorLat = loc?.latitude ?: st.homeLocation?.lat
        val anchorLon = loc?.longitude ?: st.homeLocation?.lon
        var pois = _uiState.value.pois
        if (anchorLat != null && anchorLon != null) {
            val activeQ = sorted.firstOrNull { it.id == st.activeQuestId }
            val rangeM = _uiState.value.rangeMeters
            val fetchedPois = osmClient.searchNearbyOpenStreetMap(anchorLat, anchorLon, rangeM, limit = 24)
                .getOrDefault(emptyList())
            val activeDest = activeQ?.location?.takeIf { it.lat != 0.0 || it.lon != 0.0 }?.let { d ->
                ClairvoyanceProtocol.NearbyPoi(
                    id = "quest_${activeQ.id}",
                    name = d.label.ifBlank { activeQ.title },
                    lat = d.lat,
                    lon = d.lon,
                    iconId = ClairvoyanceProtocol.ICON_QUEST_MARKER,
                    bearingDeg = ClairvoyanceProtocol.initialBearingDeg(anchorLat, anchorLon, d.lat, d.lon).toInt(),
                    distanceMeters = ClairvoyanceProtocol.haversineMeters(anchorLat, anchorLon, d.lat, d.lon).toInt(),
                    priorityRank = 0,
                )
            }
            pois = listOfNotNull(activeDest) + fetchedPois
        }

        _uiState.update {
            it.copy(
                settings = st,
                quests = sorted,
                pois = pois,
                xpProgress = ClairvoyanceProtocol.computeLevelProgress(st.totalXp),
                syncing = false,
                statusText = "${sorted.size} quest(s) · Lv ${ClairvoyanceProtocol.computeLevelProgress(st.totalXp).level}",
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
                compareByDescending<CvQuest> { it.id == activeId }
                    .thenByDescending { it.importance }
                    .thenBy { it.dueEpochMs },
            )
            else -> list.sortedWith(
                compareByDescending<CvQuest> { it.id == activeId }
                    .thenBy { it.dueEpochMs }
                    .thenByDescending { it.importance },
            )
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
            if (updated.source == "manual" || updated.source == "oracle" || updated.source == "voice") {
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
            if (quest.source == "manual" || quest.source == "oracle" || quest.source == "voice") {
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
        val xpGain = ClairvoyanceProtocol.xpForImportance(quest.importance)
        val beforeLvl = ClairvoyanceProtocol.computeLevelProgress(store.load().totalXp).level
        val next = store.update { st ->
            val newXp = st.totalXp + xpGain
            val nextActive = if (st.activeQuestId == quest.id) null else st.activeQuestId
            when (quest.source) {
                "manual", "oracle", "voice" -> st.copy(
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
        _uiState.update { it.copy(rangeMeters = rangeM.coerceIn(150, 12000)) }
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
        b.sendXpState(st.xpProgress)
        b.sendQuestBatches(summaries)
        b.sendPoiBatches(st.pois)
    }
}
