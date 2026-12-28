package com.keepebble.companion.core

import android.content.Context
import android.util.Log
import com.keepebble.companion.data.CredentialStore
import com.keepebble.companion.data.KeepRepository
import com.keepebble.companion.data.RxDevSettingsPusher
import com.keepebble.companion.obelisk.ObeliskActionExecutor
import com.keepebble.companion.obelisk.ObeliskContextIndex
import com.keepebble.companion.obelisk.ObeliskHistoryEntry
import com.keepebble.companion.obelisk.ObeliskIntegrationStatus
import com.keepebble.companion.obelisk.ObeliskPreferences
import com.keepebble.companion.obelisk.ObeliskQuestForwardWorker
import com.keepebble.companion.obelisk.ObeliskSettings
import com.keepebble.companion.pebble.WatchMessageProcessor.Companion.getText
import com.keepebble.companion.pebble.WatchMessageProcessor.Companion.getUInt
import com.keepebble.companion.questlog.QuestLogPreferences
import com.keepebble.core.obelisk.ObeliskFastPathParser
import com.keepebble.core.obelisk.ObeliskGeminiClient
import com.keepebble.core.obelisk.ObeliskProtocol
import com.keepebble.core.obelisk.ObeliskQuestSuggestion
import com.keepebble.core.obelisk.ObeliskTurn
import io.rebble.pebblekit2.client.DefaultPebbleSender
import io.rebble.pebblekit2.common.model.PebbleDictionary
import io.rebble.pebblekit2.common.model.PebbleDictionaryItem
import io.rebble.pebblekit2.common.model.TransmissionResult
import io.rebble.pebblekit2.common.model.WatchIdentifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Calendar
import java.util.UUID

data class ObeliskUiState(
    val settings: ObeliskSettings = ObeliskSettings(),
    val status: ObeliskIntegrationStatus = ObeliskIntegrationStatus(),
    val history: List<ObeliskHistoryEntry> = emptyList(),
    val thinking: Boolean = false,
    val lastLatencyMs: Long = 0L,
    val lastStatusNote: String? = null,
    val highlightedTurnId: Long? = null,
)

/**
 * Voice-first Gemini assistant module hosted inside RxDev Core.
 * Executes ultra-fast local device/watch fast-paths, selective personal-context Gemini calls
 * (SMS, Gmail, Contacts, Calendar, Google Keep, Clairvoyance quests), Android handoffs for
 * large replies/links/images, and 30-second delayed Clairvoyance quest suggestions.
 */
class ObeliskModule(
    context: Context,
    private val prefs: ObeliskPreferences,
    private val credentialStore: CredentialStore,
    private val keepRepository: KeepRepository,
    private val launchpadModule: LaunchpadModule,
    private val questLogPrefs: QuestLogPreferences,
    private val scope: CoroutineScope,
    private val geminiClient: ObeliskGeminiClient = ObeliskGeminiClient(),
) : PebbleAppModule {

    private val appContext = context.applicationContext
    private val sendMutex = Mutex()
    private val contextIndex = ObeliskContextIndex(
        context = appContext,
        credentialStore = credentialStore,
        keepRepository = keepRepository,
        launchpadModule = launchpadModule,
        questLogPrefs = questLogPrefs,
    )
    private val actionExecutor = ObeliskActionExecutor(
        context = appContext,
        keepRepository = keepRepository,
        launchpadModule = launchpadModule,
    )

    @Volatile
    private var activeWatch: WatchIdentifier? = null

    override val id: String = MODULE_ID
    override val watchappUuid: UUID = ObeliskProtocol.WATCHAPP_UUID

    private val _uiState = MutableStateFlow(
        ObeliskUiState(
            settings = prefs.load(),
            status = contextIndex.getStatusSnapshot(),
            history = prefs.loadHistory(),
        ),
    )
    val uiState: StateFlow<ObeliskUiState> = _uiState.asStateFlow()

    private val _summaryFlow = MutableStateFlow(buildSummary(_uiState.value))
    override val summaryFlow: StateFlow<PebbleModuleSummary> = _summaryFlow.asStateFlow()

    init {
        scope.launch {
            uiState.collect { st -> _summaryFlow.value = buildSummary(st) }
        }
    }

    override fun isReadyForWatch(): Boolean = prefs.load().enabled

    override suspend fun onWatchAppOpened(watch: WatchIdentifier) {
        activeWatch = watch
        if (!isReadyForWatch()) return
        val st = prefs.load()
        scope.launch(Dispatchers.IO) { contextIndex.prewarm(st) }
        sendReady(watch)
    }

    override suspend fun onWatchAppClosed(watch: WatchIdentifier) {
        if (activeWatch == watch) activeWatch = null
    }

    override suspend fun onWatchMessage(data: PebbleDictionary, watch: WatchIdentifier?) {
        if (watch != null) activeWatch = watch
        val st = prefs.load()
        if (!st.enabled) return

        val msgType = data.getUInt(ObeliskProtocol.KEY_MSG_TYPE)?.toUByte() ?: return
        when (msgType) {
            ObeliskProtocol.MSG_W2P_INIT -> {
                scope.launch(Dispatchers.IO) { contextIndex.prewarm(st) }
                sendReady(watch ?: activeWatch)
            }

            ObeliskProtocol.MSG_W2P_PROMPT, ObeliskProtocol.MSG_W2P_FOLLOWUP -> {
                val prompt = data.getText(ObeliskProtocol.KEY_PROMPT)?.trim().orEmpty()
                val rawThread = data.getUInt(ObeliskProtocol.KEY_THREAD_ID)?.toLong() ?: 0L
                val isFollowUp = (msgType == ObeliskProtocol.MSG_W2P_FOLLOWUP && rawThread > 0L)
                val targetWatch = watch ?: activeWatch
                if (prompt.isEmpty()) {
                    sendError(0L, rawThread, "Didn't catch that. Try again.", targetWatch)
                    return
                }
                handlePrompt(
                    prompt = prompt,
                    threadId = if (isFollowUp) rawThread else 0L,
                    watch = targetWatch,
                    sendToWatch = true,
                )
            }

            ObeliskProtocol.MSG_W2P_OPEN_ON_PHONE -> {
                val turnId = data.getUInt(ObeliskProtocol.KEY_TURN_ID)?.toLong() ?: 0L
                val entry = _uiState.value.history.firstOrNull { it.turnId == turnId }
                if (entry != null) {
                    val url = entry.openUrl
                    if (!url.isNullOrBlank()) {
                        actionExecutor.openUrlOnPhone(url, entry.prompt)
                    } else {
                        actionExecutor.openDetailOnPhone(entry.turnId, entry.prompt, entry.phoneDetail.ifBlank { entry.watchReply })
                    }
                }
            }
        }
    }

    fun updateSettings(transform: (ObeliskSettings) -> ObeliskSettings) {
        val next = prefs.update(transform)
        _uiState.update {
            it.copy(
                settings = next,
                status = contextIndex.getStatusSnapshot(),
                lastStatusNote = "Settings updated",
            )
        }
    }

    fun refreshStatusAndPrewarm() {
        val st = prefs.load()
        scope.launch(Dispatchers.IO) {
            val resolved = contextIndex.buildContext(st, allowNetworkRefresh = true)
            _uiState.update {
                it.copy(
                    status = resolved.status,
                    lastStatusNote = "Prewarmed (${resolved.status.cachedSmsCount} SMS · ${resolved.status.cachedGmailCount} Gmail)",
                )
            }
        }
    }

    fun submitPhonePrompt(prompt: String, threadId: Long = 0L) {
        val clean = prompt.trim()
        if (clean.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            handlePrompt(
                prompt = clean,
                threadId = threadId,
                watch = activeWatch,
                sendToWatch = false,
            )
        }
    }

    fun setHighlightedTurn(turnId: Long?) {
        _uiState.update { it.copy(highlightedTurnId = turnId) }
    }

    fun clearHistory() {
        prefs.clearHistory()
        _uiState.update {
            it.copy(
                history = emptyList(),
                highlightedTurnId = null,
                lastStatusNote = "Conversation history cleared",
            )
        }
    }

    suspend fun launchWatchapp(): Boolean {
        val ok = startWatchUuid(ObeliskProtocol.WATCHAPP_UUID, activeWatch)
        _uiState.update {
            it.copy(lastStatusNote = if (ok) "Opened Obelisk on watch" else "Could not reach Pebble app")
        }
        return ok
    }

    private suspend fun handlePrompt(
        prompt: String,
        threadId: Long,
        watch: WatchIdentifier?,
        sendToWatch: Boolean,
    ) {
        val startMs = System.currentTimeMillis()
        val settings = prefs.load()
        val turnId = prefs.nextTurnId()
        val resolvedThreadId = if (threadId > 0L) threadId else prefs.nextThreadId()

        _uiState.update { it.copy(thinking = true, lastStatusNote = "Thinking...") }

        // 1) Sub-second local fast-path for unambiguous watch/phone commands
        if (settings.fastPathEnabled) {
            val cal = Calendar.getInstance()
            val fastIntent = ObeliskFastPathParser.parse(
                rawUtterance = prompt,
                knownAppNames = contextIndex.buildKnownPebbleAppNames(),
                nowHour24 = cal.get(Calendar.HOUR_OF_DAY),
                nowMinute = cal.get(Calendar.MINUTE),
            )
            if (fastIntent != null) {
                val (reply, exec) = actionExecutor.executeFastPath(fastIntent)
                val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                val badge = exec.badges.firstOrNull().orEmpty()
                var flags = ObeliskProtocol.FLAG_FAST_PATH
                if (exec.timerSec > 0) flags = flags or ObeliskProtocol.FLAG_HAS_TIMER
                if (exec.alarmEpochSec > 0L) flags = flags or ObeliskProtocol.FLAG_HAS_ALARM

                if (sendToWatch) {
                    sendReply(
                        turnId = turnId,
                        threadId = resolvedThreadId,
                        reply = ObeliskProtocol.sanitizeForWatch(reply),
                        badge = badge,
                        flags = flags,
                        timerSec = exec.timerSec,
                        alarmEpochSec = exec.alarmEpochSec,
                        label = exec.label,
                        latencyMs = latency,
                        targetWatch = watch,
                    )
                }

                val entry = ObeliskHistoryEntry(
                    turnId = turnId,
                    threadId = resolvedThreadId,
                    timestampMs = System.currentTimeMillis(),
                    prompt = prompt,
                    watchReply = ObeliskProtocol.sanitizeForWatch(reply),
                    actionBadge = badge,
                    latencyMs = latency,
                    usedFastPath = true,
                )
                val updated = prefs.appendHistory(entry)
                _uiState.update {
                    it.copy(
                        history = updated,
                        thinking = false,
                        lastLatencyMs = latency,
                        lastStatusNote = "Fast-path executed in ${latency}ms",
                    )
                }
                return
            }
        }

        // 2) Full Gemini path with selective personal context
        val resolvedCtx = contextIndex.buildContext(settings, allowNetworkRefresh = true)
        val apiKey = credentialStore.getQuestSourceToken(QuestLogModule.TOKEN_GEMINI)
            ?.takeIf { it.isNotBlank() }
            ?: resolvedCtx.fallbackGeminiKey
        if (apiKey.isNullOrBlank()) {
            val errMsg = "Add Gemini API key in RxDev Core (Quest Log / Hub)."
            if (sendToWatch) {
                sendError(turnId, resolvedThreadId, "Add Gemini key in RxDev Core.", watch)
            }
            _uiState.update {
                it.copy(
                    thinking = false,
                    status = resolvedCtx.status,
                    lastStatusNote = errMsg,
                )
            }
            return
        }

        val threadTurns = if (threadId > 0L) {
            _uiState.value.history
                .filter { it.threadId == threadId }
                .sortedBy { it.turnId }
                .takeLast(4)
                .map { ObeliskTurn(it.prompt, it.watchReply) }
        } else {
            emptyList()
        }

        val geminiRes = geminiClient.askObelisk(
            apiKey = apiKey,
            prompt = prompt,
            history = threadTurns,
            context = resolvedCtx.snapshot,
        )

        geminiRes.onSuccess { response ->
            val exec = actionExecutor.executeActions(
                actions = response.actions,
                openUrl = response.openUrl,
                openSearch = response.openSearch,
                openImageSearch = response.openImageSearch,
                openOnPhoneDetail = response.openOnPhone,
                turnId = turnId,
                detailTitle = prompt.take(48),
                detailBody = response.phoneDetail.ifBlank { response.watchReply },
                allowAutoOpen = settings.autoOpenOnPhone,
            )

            val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            val quest = response.suggestedQuest.takeIf { settings.clairvoyanceQuestPromptsEnabled }

            var flags = 0
            if (exec.openedOnPhone) flags = flags or ObeliskProtocol.FLAG_OPENED_ON_PHONE
            if (quest != null) flags = flags or ObeliskProtocol.FLAG_QUEST_SCHEDULED
            if (exec.timerSec > 0) flags = flags or ObeliskProtocol.FLAG_HAS_TIMER
            if (exec.alarmEpochSec > 0L) flags = flags or ObeliskProtocol.FLAG_HAS_ALARM

            val badge = when {
                exec.badges.isNotEmpty() -> exec.badges.first()
                quest != null -> "Quest +${settings.questDelaySeconds}s"
                else -> ""
            }.take(ObeliskProtocol.MAX_BADGE_BYTES)

            // Deliver response to watch IMMEDIATELY before scheduling the 30s quest prompt!
            if (sendToWatch) {
                sendReply(
                    turnId = turnId,
                    threadId = resolvedThreadId,
                    reply = response.watchReply,
                    badge = badge,
                    flags = flags,
                    timerSec = exec.timerSec,
                    alarmEpochSec = exec.alarmEpochSec,
                    label = exec.label,
                    latencyMs = latency,
                    targetWatch = watch,
                )
            }

            val entry = ObeliskHistoryEntry(
                turnId = turnId,
                threadId = resolvedThreadId,
                timestampMs = System.currentTimeMillis(),
                prompt = prompt,
                watchReply = response.watchReply,
                phoneDetail = response.phoneDetail,
                openUrl = exec.resolvedUrl ?: response.openUrl,
                actionBadge = badge,
                questTitle = quest?.title,
                latencyMs = latency,
                usedFastPath = false,
            )
            val updated = prefs.appendHistory(entry)
            _uiState.update {
                it.copy(
                    history = updated,
                    thinking = false,
                    status = resolvedCtx.status,
                    lastLatencyMs = latency,
                    lastStatusNote = if (quest != null) {
                        "Replied in ${latency}ms · Quest prompt queued (${settings.questDelaySeconds}s)"
                    } else {
                        "Replied in ${latency}ms"
                    },
                )
            }

            if (quest != null) {
                scheduleClairvoyanceQuestPrompt(turnId, quest, settings.questDelaySeconds)
            }
        }.onFailure { err ->
            val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            Log.w(TAG, "Obelisk Gemini error", err)
            val shortErr = ObeliskProtocol.sanitizeForWatch(
                err.message ?: "Obelisk could not reach Gemini.",
                maxBytes = 140,
            )
            if (sendToWatch) {
                sendError(turnId, resolvedThreadId, shortErr, watch)
            }
            _uiState.update {
                it.copy(
                    thinking = false,
                    status = resolvedCtx.status,
                    lastLatencyMs = latency,
                    lastStatusNote = "Error: ${err.message}",
                )
            }
        }
    }

    private fun scheduleClairvoyanceQuestPrompt(
        turnId: Long,
        quest: ObeliskQuestSuggestion,
        delaySeconds: Int,
    ) {
        val questKey = "${turnId}_${quest.title.lowercase().trim().take(48)}"
        // Durable safety-net worker (+2s buffer) in case the process dies while waiting
        ObeliskQuestForwardWorker.enqueue(
            context = appContext,
            questKey = questKey,
            quest = quest,
            delaySeconds = (delaySeconds + 2).toLong(),
        )
        // Primary accurate timer at exactly delaySeconds (default 30s)
        scope.launch(Dispatchers.IO) {
            delay(delaySeconds.coerceAtLeast(5) * 1000L)
            if (!prefs.load().clairvoyanceQuestPromptsEnabled) return@launch
            if (!prefs.markQuestDispatchedIfNew(questKey)) return@launch
            val ok = RxDevSettingsPusher.suggestQuestToClairvoyance(
                context = appContext,
                title = quest.title,
                reason = quest.reason,
                dueLabel = quest.dueLabel,
                dueEpochMs = quest.dueEpochMs,
                importance = quest.importance,
                kind = quest.kind,
                locationLabel = quest.locationLabel,
                locationCategory = quest.locationCategory,
                needsLocationPrompt = quest.needsLocationPrompt,
                locationPromptQuestion = quest.locationPromptQuestion,
                queries = quest.queries,
            )
            Log.i(TAG, "Forwarded quest '${quest.title}' to Clairvoyance after ${delaySeconds}s (ok=$ok)")
        }
    }

    private suspend fun sendReady(targetWatch: WatchIdentifier?) {
        val payload = mapOf<UInt, PebbleDictionaryItem>(
            ObeliskProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(ObeliskProtocol.MSG_P2W_READY),
            ObeliskProtocol.KEY_FLAGS to PebbleDictionaryItem.UInt16(0u),
        )
        sendDict(payload, targetWatch)
    }

    private suspend fun sendReply(
        turnId: Long,
        threadId: Long,
        reply: String,
        badge: String,
        flags: Int,
        timerSec: Int,
        alarmEpochSec: Long,
        label: String,
        latencyMs: Long,
        targetWatch: WatchIdentifier?,
    ) {
        val payload = mutableMapOf<UInt, PebbleDictionaryItem>(
            ObeliskProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(ObeliskProtocol.MSG_P2W_REPLY),
            ObeliskProtocol.KEY_TURN_ID to PebbleDictionaryItem.UInt32(turnId.toUInt()),
            ObeliskProtocol.KEY_THREAD_ID to PebbleDictionaryItem.UInt32(threadId.toUInt()),
            ObeliskProtocol.KEY_REPLY to PebbleDictionaryItem.Text(
                ObeliskProtocol.truncateUtf8(reply, ObeliskProtocol.MAX_REPLY_BYTES, addEllipsis = true),
            ),
            ObeliskProtocol.KEY_FLAGS to PebbleDictionaryItem.UInt16(flags.coerceIn(0, 65535).toUShort()),
            ObeliskProtocol.KEY_LATENCY_MS to PebbleDictionaryItem.UInt16(latencyMs.coerceIn(0L, 65535L).toUShort()),
        )
        if (badge.isNotBlank()) {
            payload[ObeliskProtocol.KEY_ACTION_BADGE] = PebbleDictionaryItem.Text(
                ObeliskProtocol.truncateUtf8(badge, ObeliskProtocol.MAX_BADGE_BYTES),
            )
        }
        if (timerSec > 0) {
            payload[ObeliskProtocol.KEY_TIMER_SEC] = PebbleDictionaryItem.UInt32(timerSec.toUInt())
        }
        if (alarmEpochSec > 0L) {
            payload[ObeliskProtocol.KEY_ALARM_EPOCH] = PebbleDictionaryItem.UInt32(alarmEpochSec.toUInt())
        }
        if (label.isNotBlank()) {
            payload[ObeliskProtocol.KEY_LABEL] = PebbleDictionaryItem.Text(
                ObeliskProtocol.truncateUtf8(label, ObeliskProtocol.MAX_LABEL_BYTES),
            )
        }
        sendDict(payload, targetWatch)
    }

    private suspend fun sendError(
        turnId: Long,
        threadId: Long,
        message: String,
        targetWatch: WatchIdentifier?,
    ) {
        val payload = mapOf<UInt, PebbleDictionaryItem>(
            ObeliskProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(ObeliskProtocol.MSG_P2W_ERROR),
            ObeliskProtocol.KEY_TURN_ID to PebbleDictionaryItem.UInt32(turnId.coerceAtLeast(0L).toUInt()),
            ObeliskProtocol.KEY_THREAD_ID to PebbleDictionaryItem.UInt32(threadId.coerceAtLeast(0L).toUInt()),
            ObeliskProtocol.KEY_REPLY to PebbleDictionaryItem.Text(
                ObeliskProtocol.truncateUtf8(message, 160, addEllipsis = true),
            ),
            ObeliskProtocol.KEY_FLAGS to PebbleDictionaryItem.UInt16(ObeliskProtocol.FLAG_IS_ERROR.toUShort()),
        )
        sendDict(payload, targetWatch)
    }

    private suspend fun startWatchUuid(uuid: UUID, targetWatch: WatchIdentifier?): Boolean = sendMutex.withLock {
        val sender = runCatching { DefaultPebbleSender(appContext) }.getOrNull() ?: return@withLock false
        try {
            val res = sender.startAppOnTheWatch(uuid, targetWatch?.let { listOf(it) })
            val primaryOk = res != null && res.values.any { it is TransmissionResult.Success }
            if (primaryOk) return@withLock true
            if (targetWatch != null) {
                val bcast = sender.startAppOnTheWatch(uuid, null)
                return@withLock bcast != null && bcast.values.any { it is TransmissionResult.Success }
            }
            false
        } catch (t: Throwable) {
            Log.w(TAG, "startAppOnTheWatch failed for $uuid", t)
            false
        } finally {
            runCatching { sender.close() }
        }
    }

    private suspend fun sendDict(
        dict: PebbleDictionary,
        targetWatch: WatchIdentifier?,
    ): Boolean = sendMutex.withLock {
        val sender = runCatching { DefaultPebbleSender(appContext) }.getOrNull() ?: return@withLock false
        try {
            val res = sender.sendDataToPebble(ObeliskProtocol.WATCHAPP_UUID, dict, targetWatch?.let { listOf(it) })
            val primaryOk = res != null && res.values.any { it is TransmissionResult.Success }
            if (primaryOk) return@withLock true
            if (targetWatch != null) {
                val bcast = sender.sendDataToPebble(ObeliskProtocol.WATCHAPP_UUID, dict, null)
                return@withLock bcast != null && bcast.values.any { it is TransmissionResult.Success }
            }
            false
        } catch (t: Throwable) {
            Log.w(TAG, "sendDataToPebble failed for Obelisk", t)
            false
        } finally {
            runCatching { sender.close() }
        }
    }

    private fun buildSummary(st: ObeliskUiState): PebbleModuleSummary {
        val speedNote = if (st.lastLatencyMs > 0L) " · ${st.lastLatencyMs}ms" else ""
        return PebbleModuleSummary(
            id = MODULE_ID,
            name = "Obelisk",
            subtitle = "Voice-first Gemini AI assistant & watch actions",
            watchappUuid = watchappUuid,
            status = when {
                !st.settings.enabled -> ModuleStatus.PAUSED
                !st.status.hasGeminiKey -> ModuleStatus.SETUP_REQUIRED
                st.thinking -> ModuleStatus.SYNCING
                else -> ModuleStatus.ACTIVE
            },
            statusLabel = when {
                !st.settings.enabled -> "Paused"
                !st.status.hasGeminiKey -> "Needs Gemini Key"
                st.thinking -> "Thinking"
                else -> "Active"
            },
            detailMetric = "${st.history.size} turn(s)$speedNote",
            isEnabled = st.settings.enabled,
        )
    }

    companion object {
        const val MODULE_ID = "obelisk"
        private const val TAG = "ObeliskModule"
    }
}
