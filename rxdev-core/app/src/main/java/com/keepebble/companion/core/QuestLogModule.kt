package com.keepebble.companion.core

import android.content.Context
import android.content.Intent
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.util.Log
import com.keepebble.companion.clairvoyance.BluetoothParkingReceiver
import com.keepebble.companion.data.CredentialStore
import com.keepebble.companion.pebble.EmulatorBridgeClient
import com.keepebble.companion.pebble.WatchMessageProcessor.Companion.getUInt
import com.keepebble.companion.questlog.CalendarProviderClient
import com.keepebble.companion.questlog.DeviceContextReader
import com.keepebble.companion.questlog.QuestLogPreferences
import com.keepebble.companion.questlog.QuestLogSettings
import com.keepebble.companion.questlog.StoredManualQuest
import com.keepebble.companion.ui.MainActivity
import com.keepebble.core.clairvoyance.ClairvoyanceProtocol
import com.keepebble.core.clairvoyance.OsmPlacesClient
import com.keepebble.core.questlog.GeminiLocationClient
import com.keepebble.core.questlog.LearnedLocationRule
import com.keepebble.core.questlog.QuestLocationMatcher
import com.keepebble.core.questlog.QuestLogProtocol
import com.keepebble.core.questlog.TodoIntegrationsClient
import io.rebble.pebblekit2.client.DefaultPebbleSender
import io.rebble.pebblekit2.common.model.PebbleDictionary
import io.rebble.pebblekit2.common.model.PebbleDictionaryItem
import io.rebble.pebblekit2.common.model.TransmissionResult
import io.rebble.pebblekit2.common.model.WatchIdentifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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

data class RecommendedQuestItem(
    val key: String,
    val title: String,
    val reason: String,
    val dueLabel: String,
    val dueEpochMs: Long? = null,
    val location: QuestLogProtocol.QuestLocation?,
    val locationCategory: String = "",
    val needsLocationPrompt: Boolean = false,
    val locationPromptQuestion: String = "",
)

data class PendingLocationPrompt(
    val questId: String,
    val questTitle: String,
    val category: String,
    val question: String,
)

data class QuestLogUiState(
    val settings: QuestLogSettings = QuestLogSettings(),
    val watchActive: Boolean = false,
    val syncing: Boolean = false,
    val hasCalendarPermission: Boolean = false,
    val hasSmsPermission: Boolean = false,
    val hasContactsPermission: Boolean = false,
    val hasTodoistToken: Boolean = false,
    val hasTickTickToken: Boolean = false,
    val hasGoogleTasksToken: Boolean = false,
    val hasGeminiKey: Boolean = false,
    val hasGmailToken: Boolean = false,
    val aiResolving: Boolean = false,
    val aiRecommending: Boolean = false,
    val resolvingPromptAnswer: Boolean = false,
    val resolvingQuestId: String? = null,
    val quests: List<QuestLogProtocol.QuestItem> = emptyList(),
    val recommendedQuests: List<RecommendedQuestItem> = emptyList(),
    val pendingAssignQuest: QuestLogProtocol.QuestItem? = null,
    val pendingLocationPrompt: PendingLocationPrompt? = null,
    val lastSyncStatus: String = "Ready",
    val lastError: String? = null,
)

/**
 * Quest Log module hosted inside RxDev Pebble Core.
 * Aggregates Android Calendar, Todoist, TickTick, Google Tasks, and custom quests
 * in chronological order, learns location assignments for similar future quests,
 * sets Google Maps destinations in Clairvoyance, and launches Clairvoyance on Pebble.
 */
class QuestLogModule(
    context: Context,
    private val prefs: QuestLogPreferences,
    private val credentialStore: CredentialStore,
    private val clairvoyanceModule: ClairvoyanceModule,
    private val emulatorBridgeClient: EmulatorBridgeClient?,
    private val scope: CoroutineScope,
    private val integrationsClient: TodoIntegrationsClient = TodoIntegrationsClient(),
    private val osmClient: OsmPlacesClient = OsmPlacesClient(),
    private val geminiClient: GeminiLocationClient = GeminiLocationClient(),
) : PebbleAppModule {

    private val appContext = context.applicationContext
    private val sendMutex = Mutex()
    private val syncMutex = Mutex()

    override val id: String = MODULE_ID
    override val watchappUuid: UUID = QuestLogProtocol.WATCHAPP_UUID

    private val _uiState = MutableStateFlow(
        QuestLogUiState(
            settings = prefs.load(),
            hasCalendarPermission = CalendarProviderClient.hasCalendarPermission(appContext),
            hasSmsPermission = DeviceContextReader.hasSmsPermission(appContext),
            hasContactsPermission = DeviceContextReader.hasContactsPermission(appContext),
            hasTodoistToken = !credentialStore.getQuestSourceToken(TOKEN_TODOIST).isNullOrBlank(),
            hasTickTickToken = !credentialStore.getQuestSourceToken(TOKEN_TICKTICK).isNullOrBlank(),
            hasGoogleTasksToken = !credentialStore.getQuestSourceToken(TOKEN_GTASKS).isNullOrBlank(),
            hasGeminiKey = !credentialStore.getQuestSourceToken(TOKEN_GEMINI).isNullOrBlank(),
            hasGmailToken = !credentialStore.getQuestSourceToken(TOKEN_GMAIL).isNullOrBlank(),
        ),
    )
    val uiState: StateFlow<QuestLogUiState> = _uiState.asStateFlow()

    private val _summaryFlow = MutableStateFlow(buildSummary(_uiState.value))
    override val summaryFlow: StateFlow<PebbleModuleSummary> = _summaryFlow.asStateFlow()

    @Volatile
    private var activeWatch: WatchIdentifier? = null
    @Volatile
    private var watchOpen = false
    @Volatile
    private var lastStreamedQuests: List<QuestLogProtocol.QuestItem> = emptyList()
    private val aiAttemptedQuestIds = HashSet<String>()
    private var persistentSender: DefaultPebbleSender? = null

    init {
        scope.launch {
            uiState.collect { st ->
                _summaryFlow.value = buildSummary(st)
            }
        }
        scope.launch(Dispatchers.IO) {
            refreshQuests(pushToWatch = false, allowGps = false, allowAi = false)
        }
    }

    override fun isReadyForWatch(): Boolean = prefs.load().enabled

    fun refreshStateFromPrefs() {
        _uiState.update {
            it.copy(
                settings = prefs.load(),
                hasCalendarPermission = CalendarProviderClient.hasCalendarPermission(appContext),
                hasSmsPermission = DeviceContextReader.hasSmsPermission(appContext),
                hasContactsPermission = DeviceContextReader.hasContactsPermission(appContext),
                hasTodoistToken = !credentialStore.getQuestSourceToken(TOKEN_TODOIST).isNullOrBlank(),
                hasTickTickToken = !credentialStore.getQuestSourceToken(TOKEN_TICKTICK).isNullOrBlank(),
                hasGoogleTasksToken = !credentialStore.getQuestSourceToken(TOKEN_GTASKS).isNullOrBlank(),
                hasGeminiKey = !credentialStore.getQuestSourceToken(TOKEN_GEMINI).isNullOrBlank(),
                hasGmailToken = !credentialStore.getQuestSourceToken(TOKEN_GMAIL).isNullOrBlank(),
            )
        }
        scope.launch(Dispatchers.IO) {
            refreshQuests(pushToWatch = watchOpen)
        }
    }

    fun updateSettings(transform: (QuestLogSettings) -> QuestLogSettings) {
        val next = prefs.update(transform)
        _uiState.update { it.copy(settings = next) }
        scope.launch(Dispatchers.IO) {
            refreshQuests(pushToWatch = watchOpen)
        }
    }

    fun saveSourceToken(sourceKey: String, token: String?) {
        credentialStore.saveQuestSourceToken(sourceKey, token)
        if (sourceKey == TOKEN_GEMINI || sourceKey == TOKEN_GMAIL) {
            aiAttemptedQuestIds.clear()
        }
        refreshStateFromPrefs()
    }

    fun autoResolveLocationsNow() {
        aiAttemptedQuestIds.clear()
        _uiState.update { it.copy(aiResolving = true, lastError = null) }
        scope.launch(Dispatchers.IO) {
            refreshQuests(pushToWatch = watchOpen, allowGps = true, allowAi = true)
            _uiState.update { it.copy(aiResolving = false) }
        }
    }

    fun suggestQuestsNow() {
        _uiState.update { it.copy(aiRecommending = true, lastError = null) }
        scope.launch(Dispatchers.IO) {
            suggestQuestsInternal(allowGps = true)
            _uiState.update { it.copy(aiRecommending = false) }
        }
    }

    fun clearAllQuests() {
        val currentExternalIds = lastStreamedQuests
            .filter { it.source != QuestLogProtocol.QuestSource.MANUAL }
            .map { it.id }
            .toSet()
        aiAttemptedQuestIds.clear()
        val updated = prefs.update { st ->
            st.copy(
                manualQuests = emptyList(),
                explicitLocations = emptyMap(),
                activeQuestId = null,
                dismissedQuestIds = st.dismissedQuestIds + currentExternalIds,
                dismissedRecommendationKeys = emptySet(),
            )
        }
        lastStreamedQuests = emptyList()
        _uiState.update {
            it.copy(
                settings = updated,
                quests = emptyList(),
                recommendedQuests = emptyList(),
                pendingAssignQuest = null,
                pendingLocationPrompt = null,
                lastSyncStatus = "All quests cleared",
                lastError = null,
            )
        }
        scope.launch(Dispatchers.IO) {
            if (watchOpen) {
                sendQuestBatchToWatch(emptyList())
                sendStatus(QuestLogProtocol.STATUS_READY, "Quests cleared")
            }
        }
    }

    fun removePreferredCategoryPlace(category: String) {
        val key = category.trim().lowercase()
        updateSettings { st ->
            st.copy(preferredCategoryPlaces = st.preferredCategoryPlaces - key)
        }
    }

    fun dismissLocationPrompt(useHomeFallback: Boolean = false) {
        val prompt = _uiState.value.pendingLocationPrompt ?: return
        _uiState.update { it.copy(pendingLocationPrompt = null) }
        if (useHomeFallback) {
            val home = prefs.load().homeLocation ?: return
            prefs.update { st ->
                st.copy(explicitLocations = st.explicitLocations + (prompt.questId to home))
            }
            scope.launch(Dispatchers.IO) {
                refreshQuests(pushToWatch = watchOpen, allowGps = false, allowAi = false)
            }
        }
    }

    fun submitLocationPromptAnswer(prompt: PendingLocationPrompt, answerText: String) {
        val clean = answerText.trim()
        if (clean.isEmpty()) return
        _uiState.update { it.copy(resolvingPromptAnswer = true, lastError = null) }
        scope.launch(Dispatchers.IO) {
            val settings = prefs.load()
            val geminiKey = credentialStore.getQuestSourceToken(TOKEN_GEMINI)
            val nearLat = settings.homeLocation?.lat ?: getBestLastKnownLocation()?.latitude
            val nearLon = settings.homeLocation?.lon ?: getBestLastKnownLocation()?.longitude

            val resolvedPlace = if (!geminiKey.isNullOrBlank()) {
                geminiClient.resolveUserPlaceAnswer(
                    apiKey = geminiKey,
                    userAnswer = clean,
                    category = prompt.category,
                    homeLabel = settings.homeLocation?.label,
                    nearLat = nearLat,
                    nearLon = nearLon,
                ).getOrNull()
            } else {
                null
            }

            val queries = resolvedPlace?.queries ?: listOf(clean)
            var foundLoc: QuestLogProtocol.QuestLocation? = null
            for (q in queries) {
                foundLoc = resolveHintCoordinates(q, nearLat, nearLon, allowGps = true)
                if (foundLoc != null) break
            }
            val finalLoc = (foundLoc ?: QuestLogProtocol.QuestLocation(
                label = resolvedPlace?.label ?: clean,
                lat = nearLat ?: 0.0,
                lon = nearLon ?: 0.0,
                isHome = false,
            )).let { loc ->
                if (!resolvedPlace?.label.isNullOrBlank()) loc.copy(label = resolvedPlace!!.label) else loc
            }

            val catKey = prompt.category.trim().lowercase()
            val patternKey = QuestLocationMatcher.extractPatternKey(prompt.questTitle)
            val updated = prefs.update { st ->
                val nextExplicit = st.explicitLocations + (prompt.questId to finalLoc)
                val nextPreferred = if (catKey.isNotBlank()) {
                    st.preferredCategoryPlaces + (catKey to finalLoc)
                } else {
                    st.preferredCategoryPlaces
                }
                val nextRules = if (patternKey.length >= 3) {
                    val filtered = st.learnedRules.filterNot { it.patternKey == patternKey }
                    listOf(
                        LearnedLocationRule(
                            patternKey = patternKey,
                            label = finalLoc.label,
                            lat = finalLoc.lat,
                            lon = finalLoc.lon,
                            isHome = finalLoc.isHome,
                            updatedAtMs = System.currentTimeMillis(),
                        ),
                    ) + filtered
                } else {
                    st.learnedRules
                }
                st.copy(
                    explicitLocations = nextExplicit,
                    preferredCategoryPlaces = nextPreferred,
                    learnedRules = nextRules,
                )
            }
            _uiState.update {
                it.copy(
                    settings = updated,
                    pendingLocationPrompt = null,
                    resolvingPromptAnswer = false,
                    lastSyncStatus = "Saved ${finalLoc.label} for ${prompt.category.ifBlank { prompt.questTitle }}",
                )
            }
            refreshQuests(pushToWatch = watchOpen, allowGps = false, allowAi = false)
        }
    }

    fun acceptRecommendedQuest(rec: RecommendedQuestItem, fromWatch: Boolean = false) {
        val id = "manual:${UUID.randomUUID().toString().take(8)}"
        val now = System.currentTimeMillis()
        val guaranteedDueMs = rec.dueEpochMs ?: (now + 24L * 60L * 60L * 1000L)
        val guaranteedDueLabel = if (rec.dueLabel.isNotBlank() && !rec.dueLabel.equals("Anytime", ignoreCase = true)) {
            rec.dueLabel
        } else {
            TodoIntegrationsClient.formatDueLabel(guaranteedDueMs, now).first
        }

        val currentSettings = prefs.load()
        val catKey = rec.locationCategory.trim().lowercase()
        val savedPreferred = if (catKey.isNotBlank()) currentSettings.preferredCategoryPlaces[catKey] else null
        val shouldPrompt = rec.needsLocationPrompt && savedPreferred == null && catKey.isNotBlank()
        val effectiveLocation = savedPreferred ?: if (shouldPrompt) null else rec.location

        val updated = prefs.update { st ->
            val nextManuals = st.manualQuests + StoredManualQuest(
                id = id,
                title = rec.title,
                description = rec.reason,
                dueEpochMs = guaranteedDueMs,
                dueLabel = guaranteedDueLabel,
            )
            val nextExplicit = if (effectiveLocation != null) {
                st.explicitLocations + (id to effectiveLocation)
            } else {
                st.explicitLocations
            }
            st.copy(
                manualQuests = nextManuals,
                explicitLocations = nextExplicit,
                dismissedRecommendationKeys = st.dismissedRecommendationKeys + rec.key,
            )
        }

        val prompt = if (shouldPrompt) {
            PendingLocationPrompt(
                questId = id,
                questTitle = rec.title,
                category = catKey,
                question = rec.locationPromptQuestion.ifBlank { "Where is your preferred $catKey?" },
            )
        } else {
            null
        }

        _uiState.update { st ->
            st.copy(
                settings = updated,
                recommendedQuests = st.recommendedQuests.filterNot { it.key == rec.key },
                pendingLocationPrompt = prompt ?: st.pendingLocationPrompt,
                lastSyncStatus = "Added quest: ${rec.title}",
            )
        }

        if (shouldPrompt && fromWatch) {
            scope.launch(Dispatchers.IO) {
                sendStatus(QuestLogProtocol.STATUS_READY, "Set location on phone")
            }
            val launchIntent = Intent(appContext, MainActivity::class.java).apply {
                putExtra(EXTRA_ROUTE, ROUTE_QUESTLOG)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            runCatching { appContext.startActivity(launchIntent) }
        }

        scope.launch(Dispatchers.IO) {
            refreshQuests(pushToWatch = watchOpen, allowGps = false, allowAi = false)
        }
    }

    fun dismissRecommendedQuest(rec: RecommendedQuestItem) {
        val updated = prefs.update { st ->
            st.copy(dismissedRecommendationKeys = st.dismissedRecommendationKeys + rec.key)
        }
        _uiState.update { st ->
            st.copy(
                settings = updated,
                recommendedQuests = st.recommendedQuests.filterNot { it.key == rec.key },
            )
        }
    }

    private suspend fun suggestQuestsFromWatch(): Int {
        suggestQuestsInternal(allowGps = true)
        val recs = _uiState.value.recommendedQuests.take(3)
        if (recs.isEmpty()) return 0
        recs.forEach { acceptRecommendedQuest(it) }
        return recs.size
    }

    private suspend fun suggestQuestsInternal(allowGps: Boolean) {
        val geminiKey = credentialStore.getQuestSourceToken(TOKEN_GEMINI)
        if (geminiKey.isNullOrBlank()) {
            _uiState.update { it.copy(lastError = "Add a Gemini API key in Google & Gemini Hub first") }
            return
        }
        val settings = prefs.load()
        val gmailToken = credentialStore.getQuestSourceToken(TOKEN_GMAIL)
            ?.takeIf { it.isNotBlank() }
            ?: credentialStore.getQuestSourceToken(TOKEN_GTASKS)

        val sms = if (settings.smsContextEnabled || DeviceContextReader.hasSmsPermission(appContext)) {
            DeviceContextReader.fetchRecentSmsSnippets(appContext, daysBack = 7, maxMessages = 25)
        } else {
            emptyList()
        }
        val contacts = if (settings.contactsContextEnabled || DeviceContextReader.hasContactsPermission(appContext)) {
            DeviceContextReader.fetchContactAddresses(appContext, maxEntries = 20)
        } else {
            emptyList()
        }
        val gmail = if (!gmailToken.isNullOrBlank()) {
            geminiClient.fetchRecentGmailSnippets(gmailToken, maxMessages = 12)
        } else {
            emptyList()
        }
        val calTitles = lastStreamedQuests
            .filter { it.source == QuestLogProtocol.QuestSource.CALENDAR }
            .map { "${it.title} (${it.dueLabel})" }

        if (sms.isEmpty() && gmail.isEmpty() && calTitles.isEmpty()) {
            _uiState.update {
                it.copy(
                    recommendedQuests = emptyList(),
                    lastError = "No recent SMS, Gmail, or Calendar events found to scan",
                )
            }
            return
        }

        val nearLoc = if (allowGps) getBestLastKnownLocation() else null
        val nearLat = nearLoc?.latitude ?: settings.homeLocation?.lat
        val nearLon = nearLoc?.longitude ?: settings.homeLocation?.lon
        val learnedLabels = settings.learnedRules.map { it.label } +
            settings.explicitLocations.values.map { it.label }

        val recRes = geminiClient.recommendQuests(
            apiKey = geminiKey,
            existingTitles = _uiState.value.quests.map { it.title },
            smsSnippets = sms,
            gmailSnippets = gmail,
            calendarTitles = calTitles,
            contactAddresses = contacts,
            homeLabel = settings.homeLocation?.label,
            nearLat = nearLat,
            nearLon = nearLon,
            learnedPlaceLabels = learnedLabels,
        )
        if (recRes.isFailure) {
            _uiState.update { it.copy(lastError = recRes.exceptionOrNull()?.message) }
            return
        }

        val now = System.currentTimeMillis()
        val items = recRes.getOrDefault(emptyList()).mapNotNull { rec ->
            val key = rec.title.lowercase().trim()
            if (key in settings.dismissedRecommendationKeys) return@mapNotNull null
            val catKey = rec.locationCategory.trim().lowercase()
            val savedPref = if (catKey.isNotBlank()) settings.preferredCategoryPlaces[catKey] else null
            val resolvedLoc: QuestLogProtocol.QuestLocation? = when {
                savedPref != null -> savedPref
                rec.needsLocationPrompt -> null
                rec.kind == GeminiLocationClient.InferredKind.HOME -> settings.homeLocation
                rec.kind == GeminiLocationClient.InferredKind.PLACE -> {
                    var found: QuestLogProtocol.QuestLocation? = null
                    for (query in rec.queries.take(3)) {
                        found = resolveHintCoordinates(query, nearLat, nearLon, allowGps = allowGps)
                        if (found != null) break
                    }
                    if (found != null && nearLat != null && nearLon != null &&
                        ClairvoyanceProtocol.haversineMeters(nearLat, nearLon, found.lat, found.lon) > MAX_AUTO_PLACE_DISTANCE_M
                    ) {
                        found = null
                    }
                    if (found != null && rec.locationLabel.isNotBlank()) {
                        found.copy(label = rec.locationLabel)
                    } else {
                        found
                    }
                }
                else -> null
            }
            val guaranteedDueMs = rec.dueEpochMs ?: (now + 24L * 60L * 60L * 1000L)
            val guaranteedDueLabel = if (rec.dueLabel.isNotBlank() && !rec.dueLabel.equals("Anytime", ignoreCase = true)) {
                rec.dueLabel
            } else {
                TodoIntegrationsClient.formatDueLabel(guaranteedDueMs, now).first
            }
            RecommendedQuestItem(
                key = key,
                title = rec.title,
                reason = rec.reason,
                dueLabel = guaranteedDueLabel,
                dueEpochMs = guaranteedDueMs,
                location = resolvedLoc,
                locationCategory = catKey,
                needsLocationPrompt = rec.needsLocationPrompt && savedPref == null,
                locationPromptQuestion = rec.locationPromptQuestion,
            )
        }.toMutableList()

        // Local fallback if Gemini returned 0 items despite obvious action SMS ("buy/grab/pick up ...")
        if (items.isEmpty() && sms.isNotEmpty()) {
            val actionRegex = Regex("\\b(?:can you|please|could you|don't forget to|remember to)?\\s*(buy|grab|pick up|get)\\s+(?:some\\s+)?([a-z0-9\\s]{3,28})", RegexOption.IGNORE_CASE)
            for (line in sms.take(10)) {
                val m = actionRegex.find(line) ?: continue
                val verb = m.groupValues[1].trim().replaceFirstChar { it.uppercase() }
                val item = m.groupValues[2].trim().replace(Regex("\\s+(for|tonight|today|tomorrow|please).*$", RegexOption.IGNORE_CASE), "").trim()
                if (item.length < 3) continue
                val title = "$verb $item"
                val key = title.lowercase()
                if (key in settings.dismissedRecommendationKeys) continue
                val groceryQuery = if (title.contains(Regex("cheese|milk|bread|eggs|grocer", RegexOption.IGNORE_CASE))) "grocery store" else item
                val loc = resolveHintCoordinates(groceryQuery, nearLat, nearLon, allowGps = allowGps)
                items.add(
                    RecommendedQuestItem(
                        key = key,
                        title = title,
                        reason = "From text: ${line.take(60)}",
                        dueLabel = "Today",
                        location = loc,
                    ),
                )
                if (items.size >= 3) break
            }
        }
        _uiState.update { it.copy(recommendedQuests = items) }
    }

    fun findLocationForQuestWithAi(quest: QuestLogProtocol.QuestItem) {
        scope.launch(Dispatchers.IO) {
            findLocationForQuestWithAiInternal(quest, sendDetailBack = false, detailIndex = -1)
        }
    }

    private suspend fun findLocationForQuestWithAiInternal(
        quest: QuestLogProtocol.QuestItem,
        sendDetailBack: Boolean,
        detailIndex: Int,
    ) {
        val geminiKey = credentialStore.getQuestSourceToken(TOKEN_GEMINI)
        if (geminiKey.isNullOrBlank()) {
            _uiState.update { it.copy(lastError = "Add a Gemini API key in Google & Gemini Hub first") }
            if (sendDetailBack) sendStatus(QuestLogProtocol.STATUS_ERROR, "Set Gemini key on phone")
            return
        }
        val gmailToken = credentialStore.getQuestSourceToken(TOKEN_GMAIL)
            ?.takeIf { it.isNotBlank() }
            ?: credentialStore.getQuestSourceToken(TOKEN_GTASKS)
        val settings = prefs.load()
        _uiState.update { it.copy(resolvingQuestId = quest.id, lastError = null) }
        if (sendDetailBack) sendStatus(QuestLogProtocol.STATUS_SYNCING, "Asking Gemini...")

        val res = autoResolveWithGemini(
            quests = listOf(quest),
            settings = settings,
            geminiKey = geminiKey,
            gmailToken = gmailToken,
            ignoreAttemptCache = true,
            allowGps = true,
        )
        _uiState.update { it.copy(resolvingQuestId = null) }
        if (res.error != null) {
            _uiState.update { it.copy(lastError = res.error) }
            if (sendDetailBack) sendStatus(QuestLogProtocol.STATUS_ERROR, res.error)
            return
        }

        val updatedQuest = res.quests.firstOrNull()
        val foundLoc = updatedQuest?.location
        if (foundLoc == null) {
            _uiState.update { it.copy(lastSyncStatus = "Gemini couldn't infer a place for '${quest.title}'") }
            if (sendDetailBack) sendStatus(QuestLogProtocol.STATUS_READY, "No place found")
            return
        }

        _uiState.update { it.copy(lastSyncStatus = "Gemini found: ${foundLoc.label}") }
        refreshQuests(pushToWatch = watchOpen)
        if (sendDetailBack && detailIndex >= 0) {
            val fresh = lastStreamedQuests.getOrNull(detailIndex) ?: updatedQuest
            sendQuestDetailToWatch(detailIndex, fresh)
        }
    }

    fun addManualQuest(title: String, description: String = "", dueEpochMs: Long? = null) {
        val clean = title.trim()
        if (clean.isEmpty()) return
        val now = System.currentTimeMillis()
        val effectiveDueMs = dueEpochMs ?: (now + 24L * 60L * 60L * 1000L)
        val (dueLabel, _) = TodoIntegrationsClient.formatDueLabel(effectiveDueMs, now)
        val newItem = StoredManualQuest(
            id = "manual_${System.currentTimeMillis()}",
            title = clean,
            description = description.trim(),
            dueEpochMs = effectiveDueMs,
            dueLabel = dueLabel,
        )
        updateSettings { st -> st.copy(manualQuests = listOf(newItem) + st.manualQuests) }
    }

    fun setHomeLocation(label: String, lat: Double, lon: Double) {
        val loc = QuestLogProtocol.QuestLocation(
            label = label.trim().ifEmpty { "Home" },
            lat = lat,
            lon = lon,
            isHome = true,
        )
        updateSettings { it.copy(homeLocation = loc) }
    }

    fun setHomeFromCurrentGps() {
        scope.launch(Dispatchers.IO) {
            val loc = BluetoothParkingReceiver.captureBestParkingLocation(appContext, timeoutMs = 8_000L, minSampleMs = 1_000L)
                ?: getBestLastKnownLocation()
            if (loc != null) {
                setHomeLocation("Home", loc.latitude, loc.longitude)
            } else {
                _uiState.update { it.copy(lastError = "No GPS fix available to set Home") }
            }
        }
    }

    fun assignLocationToQuest(
        quest: QuestLogProtocol.QuestItem,
        location: QuestLogProtocol.QuestLocation,
        learnForSimilar: Boolean = true,
    ) {
        val patternKey = QuestLocationMatcher.extractPatternKey(quest.title)
        prefs.update { st ->
            val nextExplicit = st.explicitLocations.toMutableMap().apply {
                put(quest.id, location)
            }
            val nextRules = if (learnForSimilar && patternKey.length >= 3) {
                val filtered = st.learnedRules.filterNot { it.patternKey == patternKey }
                listOf(
                    LearnedLocationRule(
                        patternKey = patternKey,
                        label = location.label,
                        lat = location.lat,
                        lon = location.lon,
                        isHome = location.isHome,
                        updatedAtMs = System.currentTimeMillis(),
                    ),
                ) + filtered
            } else {
                st.learnedRules
            }
            st.copy(
                explicitLocations = nextExplicit,
                learnedRules = nextRules,
            )
        }
        _uiState.update { it.copy(pendingAssignQuest = null, settings = prefs.load()) }
        scope.launch(Dispatchers.IO) {
            refreshQuests(pushToWatch = watchOpen)
        }
    }

    fun removeLearnedRule(patternKey: String) {
        updateSettings { st ->
            st.copy(learnedRules = st.learnedRules.filterNot { it.patternKey == patternKey })
        }
    }

    fun dismissAssignLocationPrompt() {
        _uiState.update { it.copy(pendingAssignQuest = null) }
    }

    fun openAssignLocationForQuest(quest: QuestLogProtocol.QuestItem) {
        _uiState.update { it.copy(pendingAssignQuest = quest) }
    }

    fun triggerSyncNow() {
        scope.launch(Dispatchers.IO) {
            refreshQuests(pushToWatch = watchOpen)
        }
    }

    fun activateQuestFromPhone(quest: QuestLogProtocol.QuestItem, launchWatchClairvoyance: Boolean = true) {
        scope.launch(Dispatchers.IO) {
            activateQuestInternal(quest, launchWatchClairvoyance)
        }
    }

    fun deleteQuestFromPhone(quest: QuestLogProtocol.QuestItem) {
        scope.launch(Dispatchers.IO) {
            completeQuestInternal(quest)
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
            Log.w(TAG, "Failed to launch Quest Log on watch", t)
            false
        } finally {
            runCatching { sender.close() }
        }
    }

    override suspend fun onWatchAppOpened(watch: WatchIdentifier) {
        if (!isReadyForWatch()) return
        activeWatch = watch
        watchOpen = true
        _uiState.update { it.copy(watchActive = true) }
        if (lastStreamedQuests.isNotEmpty()) {
            sendQuestBatchToWatch(lastStreamedQuests)
        } else {
            sendStatus(QuestLogProtocol.STATUS_SYNCING, "Loading quests...")
        }
        refreshQuests(pushToWatch = true)
    }

    override suspend fun onWatchAppClosed(watch: WatchIdentifier) {
        watchOpen = false
        _uiState.update { it.copy(watchActive = false) }
    }

    override suspend fun onWatchMessage(data: PebbleDictionary, watch: WatchIdentifier?) {
        if (!isReadyForWatch()) return
        if (watch != null) activeWatch = watch

        val msgType = data.getUInt(QuestLogProtocol.KEY_MSG_TYPE)?.toUByte() ?: return
        if (msgType != QuestLogProtocol.MSG_W2P_STOP) {
            watchOpen = true
            _uiState.update { it.copy(watchActive = true) }
        }

        when (msgType) {
            QuestLogProtocol.MSG_W2P_START,
            QuestLogProtocol.MSG_W2P_REFRESH -> {
                if (lastStreamedQuests.isNotEmpty() && msgType == QuestLogProtocol.MSG_W2P_START) {
                    sendQuestBatchToWatch(lastStreamedQuests)
                } else {
                    sendStatus(QuestLogProtocol.STATUS_SYNCING, "Syncing quests...")
                }
                refreshQuests(pushToWatch = true)
                if (msgType == QuestLogProtocol.MSG_W2P_REFRESH) {
                    val cnt = _uiState.value.quests.size
                    sendStatus(QuestLogProtocol.STATUS_READY, "Refreshed ($cnt quests)")
                }
            }
            QuestLogProtocol.MSG_W2P_STOP -> {
                watchOpen = false
                _uiState.update { it.copy(watchActive = false) }
            }
            QuestLogProtocol.MSG_W2P_REQUEST_DETAIL -> {
                val idx = data.getUInt(QuestLogProtocol.KEY_QUEST_INDEX)?.toInt() ?: return
                val q = lastStreamedQuests.getOrNull(idx) ?: return
                sendQuestDetailToWatch(idx, q)
            }
            QuestLogProtocol.MSG_W2P_SET_ACTIVE_QUEST -> {
                val idx = data.getUInt(QuestLogProtocol.KEY_QUEST_INDEX)?.toInt() ?: return
                val q = lastStreamedQuests.getOrNull(idx) ?: return
                activateQuestInternal(q, launchWatchClairvoyance = true)
            }
            QuestLogProtocol.MSG_W2P_ASSIGN_LOCATION -> {
                val idx = data.getUInt(QuestLogProtocol.KEY_QUEST_INDEX)?.toInt() ?: return
                val q = lastStreamedQuests.getOrNull(idx) ?: return
                _uiState.update { it.copy(pendingAssignQuest = q) }
                val launchIntent = Intent(appContext, MainActivity::class.java).apply {
                    putExtra(EXTRA_ROUTE, ROUTE_QUESTLOG)
                    putExtra(EXTRA_ASSIGN_QUEST_ID, q.id)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                }
                runCatching { appContext.startActivity(launchIntent) }
            }
            QuestLogProtocol.MSG_W2P_COMPLETE_QUEST -> {
                val idx = data.getUInt(QuestLogProtocol.KEY_QUEST_INDEX)?.toInt() ?: return
                val q = lastStreamedQuests.getOrNull(idx) ?: return
                completeQuestInternal(q)
            }
            QuestLogProtocol.MSG_W2P_AI_FIND_LOCATION -> {
                val idx = data.getUInt(QuestLogProtocol.KEY_QUEST_INDEX)?.toInt() ?: return
                val q = lastStreamedQuests.getOrNull(idx) ?: return
                scope.launch(Dispatchers.IO) {
                    findLocationForQuestWithAiInternal(q, sendDetailBack = true, detailIndex = idx)
                }
            }
            QuestLogProtocol.MSG_W2P_SUGGEST_QUESTS -> {
                scope.launch(Dispatchers.IO) {
                    suggestQuestsInternal(allowGps = true)
                    val recs = _uiState.value.recommendedQuests.take(3)
                    if (recs.isNotEmpty()) {
                        for ((i, rec) in recs.withIndex()) {
                            sendSuggestionToWatch(i, rec)
                        }
                    } else {
                        sendStatus(QuestLogProtocol.STATUS_READY, "No new quests found")
                    }
                }
            }
            QuestLogProtocol.MSG_W2P_ACCEPT_SUGGESTION -> {
                val idx = data.getUInt(QuestLogProtocol.KEY_QUEST_INDEX)?.toInt() ?: 0
                val rec = _uiState.value.recommendedQuests.getOrNull(idx) ?: return
                acceptRecommendedQuest(rec, fromWatch = true)
            }
            QuestLogProtocol.MSG_W2P_DISMISS_SUGGESTION -> {
                val idx = data.getUInt(QuestLogProtocol.KEY_QUEST_INDEX)?.toInt() ?: 0
                val rec = _uiState.value.recommendedQuests.getOrNull(idx) ?: return
                dismissRecommendedQuest(rec)
            }
        }
    }

    private suspend fun refreshQuests(
        pushToWatch: Boolean,
        allowGps: Boolean = watchOpen,
        allowAi: Boolean = watchOpen,
    ) = syncMutex.withLock {
        _uiState.update { it.copy(syncing = true, lastError = null) }
        val st = prefs.load()
        val nowMs = System.currentTimeMillis()
        val errors = ArrayList<String>()

        val todoistToken = credentialStore.getQuestSourceToken(TOKEN_TODOIST)
        val ticktickToken = credentialStore.getQuestSourceToken(TOKEN_TICKTICK)
        val gtasksToken = credentialStore.getQuestSourceToken(TOKEN_GTASKS)

        val rawList = coroutineScope {
            val calJob = async {
                if (st.calendarEnabled && CalendarProviderClient.hasCalendarPermission(appContext)) {
                    CalendarProviderClient.fetchUpcomingEvents(appContext, nowMs = nowMs)
                } else {
                    emptyList()
                }
            }
            val todoistJob = async {
                if (st.todoistEnabled && !todoistToken.isNullOrBlank()) {
                    val res = integrationsClient.fetchTodoistTasks(todoistToken, nowMs)
                    if (res.isFailure) errors.add("Todoist: ${res.exceptionOrNull()?.message}")
                    res.getOrDefault(emptyList())
                } else {
                    emptyList()
                }
            }
            val tickJob = async {
                if (st.ticktickEnabled && !ticktickToken.isNullOrBlank()) {
                    val res = integrationsClient.fetchTickTickTasks(ticktickToken, nowMs)
                    if (res.isFailure) errors.add("TickTick: ${res.exceptionOrNull()?.message}")
                    res.getOrDefault(emptyList())
                } else {
                    emptyList()
                }
            }
            val gtasksJob = async {
                if (st.googleTasksEnabled && !gtasksToken.isNullOrBlank()) {
                    val res = integrationsClient.fetchGoogleTasks(gtasksToken, nowMs)
                    if (res.isFailure) errors.add("Tasks: ${res.exceptionOrNull()?.message}")
                    res.getOrDefault(emptyList())
                } else {
                    emptyList()
                }
            }
            val manualList = st.manualQuests.map { mq ->
                val (dueLabel, overdue) = if (mq.dueEpochMs != null) {
                    TodoIntegrationsClient.formatDueLabel(mq.dueEpochMs, nowMs)
                } else {
                    mq.dueLabel.ifBlank { "Anytime" } to false
                }
                QuestLogProtocol.QuestItem(
                    id = mq.id,
                    title = mq.title,
                    description = mq.description,
                    source = QuestLogProtocol.QuestSource.MANUAL,
                    dueEpochMs = mq.dueEpochMs,
                    dueLabel = dueLabel,
                    isOverdue = overdue,
                )
            }

            calJob.await() + todoistJob.await() + tickJob.await() + gtasksJob.await() + manualList
        }

        val resolved = rawList
            .filter { it.id !in st.dismissedQuestIds }
            .map { q ->
                val resolvedLoc = QuestLocationMatcher.resolveQuestLocation(
                    quest = q,
                    explicitOverride = st.explicitLocations[q.id],
                    learnedRules = st.learnedRules,
                    homeLocation = st.homeLocation,
                )
                q.copy(
                    isActive = (q.id == st.activeQuestId),
                    location = resolvedLoc,
                )
            }

        val geminiKey = credentialStore.getQuestSourceToken(TOKEN_GEMINI)
        val gmailToken = credentialStore.getQuestSourceToken(TOKEN_GMAIL)
            ?.takeIf { it.isNotBlank() }
            ?: gtasksToken
        val resolvedWithAi = if (allowAi && !geminiKey.isNullOrBlank()) {
            val aiRes = autoResolveWithGemini(resolved, st, geminiKey, gmailToken, allowGps = allowGps)
            if (aiRes.error != null) errors.add(aiRes.error)
            aiRes.quests
        } else {
            resolved
        }

        // Guarantee every quest has a concrete due date so nothing shows "Anytime" and everything sorts chronologically
        val dated = resolvedWithAi.map { q ->
            if (q.dueEpochMs != null && !q.dueLabel.equals("Anytime", ignoreCase = true)) {
                q
            } else {
                val fallbackMs = q.dueEpochMs ?: (nowMs + 24L * 60L * 60L * 1000L)
                val (lbl, over) = TodoIntegrationsClient.formatDueLabel(fallbackMs, nowMs)
                q.copy(
                    dueEpochMs = fallbackMs,
                    dueLabel = if (q.dueLabel.isNotBlank() && !q.dueLabel.equals("Anytime", ignoreCase = true)) q.dueLabel else lbl,
                    isOverdue = q.isOverdue || over,
                )
            }
        }

        val sorted = QuestLogProtocol.sortChronological(dated).take(QuestLogProtocol.MAX_QUESTS)
        lastStreamedQuests = sorted
        _uiState.update {
            it.copy(
                settings = st,
                syncing = false,
                quests = sorted,
                hasCalendarPermission = CalendarProviderClient.hasCalendarPermission(appContext),
                lastSyncStatus = "${sorted.size} quests synced",
                lastError = errors.firstOrNull(),
            )
        }

        if (pushToWatch && watchOpen) {
            sendQuestBatchToWatch(sorted)
        }
    }

    private suspend fun activateQuestInternal(
        quest: QuestLogProtocol.QuestItem,
        launchWatchClairvoyance: Boolean,
    ) {
        val updatedSettings = prefs.update { it.copy(activeQuestId = quest.id) }
        val updatedQuests = lastStreamedQuests.map { it.copy(isActive = (it.id == quest.id)) }
        lastStreamedQuests = updatedQuests
        _uiState.update {
            it.copy(
                settings = updatedSettings,
                quests = updatedQuests,
            )
        }

        // Resolve location coordinates if we only had a raw hint string (e.g., Calendar eventLocation)
        var targetLoc = quest.location
        val hint = quest.rawLocationHint
        if (targetLoc == null && !hint.isNullOrBlank()) {
            targetLoc = resolveHintCoordinates(hint)
            if (targetLoc != null) {
                assignLocationToQuest(quest, targetLoc, learnForSimilar = false)
            }
        }
        if (targetLoc == null) {
            targetLoc = updatedSettings.homeLocation
        }

        if (watchOpen) {
            sendActivatedAck(targetLoc?.label ?: quest.title)
        }

        if (targetLoc != null) {
            clairvoyanceModule.setDestination(
                name = targetLoc.label.ifBlank { quest.title },
                lat = targetLoc.lat,
                lon = targetLoc.lon,
                iconId = ClairvoyanceProtocol.ICON_QUEST_MARKER,
                sourcePoiId = "quest_${quest.id}",
                isParking = false,
                launchMaps = true,
            )
        }

        if (launchWatchClairvoyance) {
            delay(550L) // Brief beat so the watch's "QUEST STARTED!" animation completes before switching watchapps
            clairvoyanceModule.launchWatchapp()
        }
    }

    private suspend fun completeQuestInternal(quest: QuestLogProtocol.QuestItem) {
        when (quest.source) {
            QuestLogProtocol.QuestSource.TODOIST -> {
                credentialStore.getQuestSourceToken(TOKEN_TODOIST)?.let { tok ->
                    integrationsClient.completeTodoistTask(tok, quest.id)
                }
            }
            QuestLogProtocol.QuestSource.TICKTICK -> {
                val tok = credentialStore.getQuestSourceToken(TOKEN_TICKTICK)
                val projId = quest.externalProjectId
                if (!tok.isNullOrBlank() && !projId.isNullOrBlank()) {
                    integrationsClient.completeTickTickTask(tok, projId, quest.id)
                }
            }
            QuestLogProtocol.QuestSource.GOOGLE_TASKS -> {
                val tok = credentialStore.getQuestSourceToken(TOKEN_GTASKS)
                val listId = quest.externalListId
                if (!tok.isNullOrBlank() && !listId.isNullOrBlank()) {
                    integrationsClient.completeGoogleTask(tok, listId, quest.id)
                }
            }
            QuestLogProtocol.QuestSource.MANUAL -> {
                prefs.update { st ->
                    st.copy(
                        manualQuests = st.manualQuests.filterNot { it.id == quest.id },
                        activeQuestId = if (st.activeQuestId == quest.id) null else st.activeQuestId,
                    )
                }
            }
            QuestLogProtocol.QuestSource.CALENDAR -> {
                prefs.update { st ->
                    st.copy(
                        dismissedQuestIds = st.dismissedQuestIds + quest.id,
                        activeQuestId = if (st.activeQuestId == quest.id) null else st.activeQuestId,
                    )
                }
            }
        }
        prefs.update { st ->
            st.copy(
                dismissedQuestIds = st.dismissedQuestIds + quest.id,
                activeQuestId = if (st.activeQuestId == quest.id) null else st.activeQuestId,
            )
        }
        refreshQuests(pushToWatch = watchOpen)
    }

    private data class AiResolutionResult(
        val quests: List<QuestLogProtocol.QuestItem>,
        val error: String? = null,
    )

    private suspend fun autoResolveWithGemini(
        quests: List<QuestLogProtocol.QuestItem>,
        settings: QuestLogSettings,
        geminiKey: String,
        gmailToken: String?,
        ignoreAttemptCache: Boolean = false,
        allowGps: Boolean = watchOpen,
    ): AiResolutionResult {
        val candidates = quests.filter { q ->
            val loc = q.location
            (loc == null || (loc.lat == 0.0 && loc.lon == 0.0)) &&
                (ignoreAttemptCache || q.id !in aiAttemptedQuestIds)
        }.take(QuestLogProtocol.MAX_QUESTS)
        if (candidates.isEmpty()) return AiResolutionResult(quests)

        val nearLoc = if (allowGps) getBestLastKnownLocation() else null
        val nearLat = nearLoc?.latitude ?: settings.homeLocation?.lat
        val nearLon = nearLoc?.longitude ?: settings.homeLocation?.lon

        val inputs = coroutineScope {
            candidates.map { q ->
                async {
                    val snippets = if (!gmailToken.isNullOrBlank()) {
                        geminiClient.fetchGmailSnippets(gmailToken, q.title, maxMessages = 2)
                    } else {
                        emptyList()
                    }
                    GeminiLocationClient.QuestInput(
                        id = q.id,
                        title = q.title,
                        description = q.description,
                        dueLabel = q.dueLabel,
                        existingLocationHint = q.location?.label.orEmpty(),
                        gmailSnippets = snippets,
                    )
                }
            }.map { it.await() }
        }

        val learnedLabels = settings.learnedRules.map { it.label } +
            settings.explicitLocations.values.map { it.label }
        val smsEnabled = settings.smsContextEnabled || DeviceContextReader.hasSmsPermission(appContext)
        val smsSnippets = if (smsEnabled) {
            val recent = DeviceContextReader.fetchRecentSmsSnippets(appContext, daysBack = 14, maxMessages = 15)
            val kw = candidates.flatMap { it.title.split(Regex("\\s+")) }.distinct()
            val matched = DeviceContextReader.searchSmsMatching(appContext, kw, maxMessages = 10)
            (matched + recent).distinct().take(25)
        } else {
            emptyList()
        }
        val contactAddresses = if (settings.contactsContextEnabled || DeviceContextReader.hasContactsPermission(appContext)) {
            DeviceContextReader.fetchContactAddresses(appContext, maxEntries = 20)
        } else {
            emptyList()
        }

        val inferredRes = geminiClient.inferLocations(
            apiKey = geminiKey,
            quests = inputs,
            homeLabel = settings.homeLocation?.label,
            nearLat = nearLat,
            nearLon = nearLon,
            learnedPlaceLabels = learnedLabels,
            smsSnippets = smsSnippets,
            contactAddresses = contactAddresses,
        )
        if (inferredRes.isFailure) {
            return AiResolutionResult(quests, inferredRes.exceptionOrNull()?.message)
        }

        candidates.forEach { aiAttemptedQuestIds.add(it.id) }
        val inferredById = inferredRes.getOrDefault(emptyList()).associateBy { it.id }
        val newOverrides = HashMap(settings.explicitLocations)
        var changed = false

        val updated = quests.map { q ->
            val inf = inferredById[q.id]
            val catKey = inf?.locationCategory?.trim()?.lowercase().orEmpty()
            val savedPref = if (catKey.isNotBlank()) settings.preferredCategoryPlaces[catKey] else null
            val resolvedLoc: QuestLogProtocol.QuestLocation? = when {
                savedPref != null -> savedPref
                inf?.kind == GeminiLocationClient.InferredKind.HOME -> settings.homeLocation
                inf?.kind == GeminiLocationClient.InferredKind.PLACE -> {
                    var found: QuestLogProtocol.QuestLocation? = null
                    for (query in inf.queries.take(3)) {
                        found = resolveHintCoordinates(query, nearLat, nearLon, allowGps = allowGps)
                        if (found != null) break
                    }
                    if (found == null) {
                        extractLocalPlaceHint(q.title)?.let { hint ->
                            found = resolveHintCoordinates(hint, nearLat, nearLon, allowGps = allowGps)
                        }
                    }
                    if (found != null && nearLat != null && nearLon != null) {
                        val distM = ClairvoyanceProtocol.haversineMeters(nearLat, nearLon, found.lat, found.lon)
                        val isExplicitTravel = q.title.contains(Regex("\\b(flight|airport|hotel|trip|vacation)\\b", RegexOption.IGNORE_CASE))
                        if (!isExplicitTravel && distM > MAX_AUTO_PLACE_DISTANCE_M) {
                            found = null
                        }
                    }
                    if (found != null && inf.label.isNotBlank()) {
                        found.copy(label = inf.label)
                    } else {
                        found ?: settings.homeLocation
                    }
                }
                else -> {
                    val hintFound = extractLocalPlaceHint(q.title)?.let { hint ->
                        resolveHintCoordinates(hint, nearLat, nearLon, allowGps = allowGps)
                    }
                    if (hintFound != null && nearLat != null && nearLon != null &&
                        ClairvoyanceProtocol.haversineMeters(nearLat, nearLon, hintFound.lat, hintFound.lon) > MAX_AUTO_PLACE_DISTANCE_M
                    ) {
                        settings.homeLocation
                    } else {
                        hintFound ?: settings.homeLocation
                    }
                }
            }
            val inferredDueMs = if (q.dueEpochMs == null && inf?.dueEpochMs != null) inf.dueEpochMs else q.dueEpochMs
            val inferredDueLabel = if ((q.dueLabel.isBlank() || q.dueLabel.equals("Anytime", ignoreCase = true)) && !inf?.dueLabel.isNullOrBlank()) {
                inf!!.dueLabel
            } else {
                q.dueLabel
            }
            if (resolvedLoc != null && !(resolvedLoc.lat == 0.0 && resolvedLoc.lon == 0.0)) {
                newOverrides[q.id] = resolvedLoc
                changed = true
                q.copy(location = resolvedLoc, dueEpochMs = inferredDueMs, dueLabel = inferredDueLabel)
            } else {
                q.copy(dueEpochMs = inferredDueMs, dueLabel = inferredDueLabel)
            }
        }

        if (changed) {
            val saved = prefs.update { it.copy(explicitLocations = newOverrides) }
            _uiState.update { it.copy(settings = saved) }
        }
        return AiResolutionResult(updated)
    }

    private fun extractLocalPlaceHint(title: String): String? {
        val cleaned = title.trim()
            .replace(
                Regex("^(go to|visit|stop by|head to|drive to|walk to|shop at|eat at|pick up at|pick up from|meet at|at)\\s+(the\\s+)?", RegexOption.IGNORE_CASE),
                "",
            )
            .trim()
        return cleaned.takeIf { it.length >= 3 }
    }

    private suspend fun resolveHintCoordinates(
        hint: String,
        fallbackLat: Double? = null,
        fallbackLon: Double? = null,
        allowGps: Boolean = watchOpen,
    ): QuestLogProtocol.QuestLocation? {
        val loc = if (allowGps) getBestLastKnownLocation() else null
        val anchorLat = loc?.latitude ?: fallbackLat
        val anchorLon = loc?.longitude ?: fallbackLon
        if (anchorLat != null && anchorLon != null) {
            val photon = osmClient.searchTextPhotonOsm(hint, anchorLat, anchorLon, limit = 1)
                .getOrNull()?.firstOrNull()
            if (photon != null) {
                return QuestLogProtocol.QuestLocation(
                    label = photon.name.ifBlank { hint },
                    lat = photon.lat,
                    lon = photon.lon,
                    isHome = false,
                )
            }
        }
        val nominatim = osmClient.searchTextNominatimOsm(hint, anchorLat, anchorLon, limit = 1)
            .getOrNull()?.firstOrNull()
        if (nominatim != null) {
            return QuestLogProtocol.QuestLocation(
                label = nominatim.name.ifBlank { hint },
                lat = nominatim.lat,
                lon = nominatim.lon,
                isHome = false,
            )
        }
        if (Geocoder.isPresent()) {
            @Suppress("DEPRECATION")
            val match = runCatching {
                Geocoder(appContext, Locale.getDefault()).getFromLocationName(hint, 1)
            }.getOrNull()?.firstOrNull()
            if (match != null) {
                return QuestLogProtocol.QuestLocation(
                    label = hint,
                    lat = match.latitude,
                    lon = match.longitude,
                    isHome = false,
                )
            }
        }
        return null
    }

    private fun getBestLastKnownLocation(): Location? {
        val lm = appContext.getSystemService(LocationManager::class.java) ?: return null
        return runCatching {
            listOfNotNull(
                lm.getLastKnownLocation(LocationManager.GPS_PROVIDER),
                lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER),
                lm.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER),
            ).maxByOrNull { it.time }
        }.getOrNull()
    }

    private suspend fun sendQuestBatchToWatch(quests: List<QuestLogProtocol.QuestItem>) {
        lastStreamedQuests = quests
        val chunks = QuestLogProtocol.packQuestBatches(quests)
        for ((idx, bytes) in chunks.withIndex()) {
            val dict: PebbleDictionary = mapOf(
                QuestLogProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(QuestLogProtocol.MSG_P2W_QUEST_BATCH),
                QuestLogProtocol.KEY_BATCH_APPEND to PebbleDictionaryItem.UInt8(if (idx == 0) 0u else 1u),
                QuestLogProtocol.KEY_QUEST_BATCH to PebbleDictionaryItem.Bytes(bytes),
            )
            sendDictionary(dict)
            if (idx + 1 < chunks.size) delay(40L)
        }
    }

    private suspend fun sendQuestDetailToWatch(index: Int, q: QuestLogProtocol.QuestItem) {
        val flags = (if (q.isActive) QuestLogProtocol.FLAG_ACTIVE else 0) or
            (if (q.location != null) QuestLogProtocol.FLAG_HAS_LOCATION else 0) or
            (if (q.location?.isHome == true) QuestLogProtocol.FLAG_IS_HOME else 0) or
            (if (q.isOverdue) QuestLogProtocol.FLAG_IS_OVERDUE else 0)
        val locText = q.location?.label ?: q.rawLocationHint ?: "Unassigned"
        val notes = q.description.trim().ifEmpty { "Source: ${q.source.label}" }

        val dict: PebbleDictionary = mapOf(
            QuestLogProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(QuestLogProtocol.MSG_P2W_QUEST_DETAIL),
            QuestLogProtocol.KEY_QUEST_INDEX to PebbleDictionaryItem.UInt8(index.coerceIn(0, 255).toUByte()),
            QuestLogProtocol.KEY_QUEST_TITLE to PebbleDictionaryItem.Text(q.title.take(80)),
            QuestLogProtocol.KEY_QUEST_DUE to PebbleDictionaryItem.Text(q.dueLabel.take(28)),
            QuestLogProtocol.KEY_QUEST_LOC to PebbleDictionaryItem.Text(locText.take(40)),
            QuestLogProtocol.KEY_QUEST_SOURCE to PebbleDictionaryItem.Text(q.source.label),
            QuestLogProtocol.KEY_TEXT to PebbleDictionaryItem.Text(notes.take(140)),
            QuestLogProtocol.KEY_QUEST_FLAGS to PebbleDictionaryItem.UInt8(flags.toUByte()),
        )
        sendDictionary(dict)
    }

    private suspend fun sendActivatedAck(locationLabel: String) {
        val dict: PebbleDictionary = mapOf(
            QuestLogProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(QuestLogProtocol.MSG_P2W_ACTIVATED),
            QuestLogProtocol.KEY_QUEST_LOC to PebbleDictionaryItem.Text(locationLabel.take(36)),
        )
        sendDictionary(dict)
    }

    private suspend fun sendSuggestionToWatch(index: Int, rec: RecommendedQuestItem) {
        val dict: PebbleDictionary = mapOf(
            QuestLogProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(QuestLogProtocol.MSG_P2W_SUGGESTION),
            QuestLogProtocol.KEY_QUEST_INDEX to PebbleDictionaryItem.UInt8(index.toUByte()),
            QuestLogProtocol.KEY_QUEST_TITLE to PebbleDictionaryItem.Text(rec.title.take(44)),
            QuestLogProtocol.KEY_QUEST_LOC to PebbleDictionaryItem.Text((rec.location?.label ?: "Home").take(28)),
            QuestLogProtocol.KEY_QUEST_DUE to PebbleDictionaryItem.Text(rec.dueLabel.take(20)),
            QuestLogProtocol.KEY_TEXT to PebbleDictionaryItem.Text(rec.reason.take(80)),
        )
        sendDictionary(dict)
    }

    private suspend fun sendStatus(status: UByte, message: String) {
        val dict: PebbleDictionary = mapOf(
            QuestLogProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(QuestLogProtocol.MSG_P2W_STATUS),
            QuestLogProtocol.KEY_STATUS to PebbleDictionaryItem.UInt8(status),
            QuestLogProtocol.KEY_TEXT to PebbleDictionaryItem.Text(message.take(36)),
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
                Log.w(TAG, "QuestLog AppMessage send failed", t)
                runCatching { persistentSender?.close() }
                persistentSender = null
                false
            }
        }
    }

    private fun buildSummary(state: QuestLogUiState): PebbleModuleSummary {
        val hasAnySource = state.hasCalendarPermission ||
            state.hasTodoistToken ||
            state.hasTickTickToken ||
            state.hasGoogleTasksToken ||
            state.quests.isNotEmpty()

        val (status, label) = when {
            !state.settings.enabled -> ModuleStatus.PAUSED to "Paused"
            state.watchActive -> ModuleStatus.SYNCING to "On Watch"
            !hasAnySource -> ModuleStatus.SETUP_REQUIRED to "Setup Needed"
            else -> ModuleStatus.ACTIVE to "Active"
        }

        val activeTitle = state.quests.firstOrNull { it.isActive }?.title
        val metric = when {
            !state.settings.enabled -> "Watch sync paused in Core"
            !hasAnySource -> "Connect Calendar, Todoist, TickTick, or Tasks"
            activeTitle != null -> "Current: $activeTitle"
            else -> "${state.quests.size} active quest(s)"
        }

        return PebbleModuleSummary(
            id = MODULE_ID,
            name = "Quest Log",
            subtitle = "Skyrim Timeline for Tasks & Calendar",
            watchappUuid = watchappUuid,
            status = status,
            statusLabel = label,
            detailMetric = metric,
            isEnabled = state.settings.enabled,
            isPlaceholder = false,
        )
    }

    companion object {
        const val MODULE_ID = "questlog"
        private const val TAG = "QuestLogModule"
        private const val MAX_AUTO_PLACE_DISTANCE_M = 80_000.0 // ~50 miles
        const val TOKEN_TODOIST = "todoist"
        const val TOKEN_TICKTICK = "ticktick"
        const val TOKEN_GTASKS = "gtasks"
        const val TOKEN_GEMINI = "gemini"
        const val TOKEN_GMAIL = "gmail"
        const val EXTRA_ROUTE = "route"
        const val ROUTE_QUESTLOG = "questlog"
        const val EXTRA_ASSIGN_QUEST_ID = "assign_quest_id"
    }
}
