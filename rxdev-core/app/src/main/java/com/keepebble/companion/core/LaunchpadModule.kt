package com.keepebble.companion.core

import android.content.Context
import android.net.Uri
import android.util.Log
import com.keepebble.companion.launchpad.LaunchpadPreferences
import com.keepebble.companion.launchpad.LaunchpadSettings
import com.keepebble.companion.launchpad.ResolvedWatchTheme
import com.keepebble.companion.launchpad.SavedWatchapp
import com.keepebble.companion.pebble.WatchMessageProcessor.Companion.getUInt
import com.keepebble.companion.update.UpdateManager
import com.keepebble.companion.update.UpdateUiState
import com.keepebble.core.launchpad.LaunchpadProtocol
import com.keepebble.core.launchpad.LaunchpadProtocol.LaunchpadSlot
import com.keepebble.core.launchpad.PebbleAppStoreClient
import com.keepebble.core.launchpad.StoreSearchHit
import io.rebble.pebblekit2.client.DefaultPebbleInfoRetriever
import io.rebble.pebblekit2.client.DefaultPebbleSender
import io.rebble.pebblekit2.common.model.PebbleDictionary
import io.rebble.pebblekit2.common.model.PebbleDictionaryItem
import io.rebble.pebblekit2.common.model.TransmissionResult
import io.rebble.pebblekit2.common.model.WatchIdentifier
import io.rebble.pebblekit2.model.ConnectedWatch
import io.rebble.pebblekit2.model.Watchapp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

data class LaunchpadAppOption(
    val name: String,
    val uuid: String,
    val iconId: Int,
    val subtitle: String,
    val badge: String?,
    val isWatchface: Boolean = false,
    val isInstalledOnWatch: Boolean = false,
)

data class LaunchpadUiState(
    val settings: LaunchpadSettings = LaunchpadSettings(),
    val resolvedTheme: ResolvedWatchTheme = ResolvedWatchTheme(0xFFu, 0xC0u, 0xE0u, 0xE8u, 0u, "System"),
    val rxdevApps: List<LaunchpadAppOption> = emptyList(),
    val lastLaunchedName: String? = null,
    val lastStatusNote: String? = null,
    val capturedApp: Watchapp? = null,
    val capturingActiveApp: Boolean = false,
    val learnModeActive: Boolean = false,
    val learnedCount: Int = 0,
    val lastLearnedName: String? = null,
    val importedApp: SavedWatchapp? = null,
    val storeQuery: String = "",
    val storeResults: List<StoreSearchHit> = emptyList(),
    val storeSearching: Boolean = false,
    val storeError: String? = null,
)

/**
 * Launchpad module hosted inside RxDev Core.
 * Configures 3 buttons × 3 slots (9 apps), maintains a persistent library of
 * installed/third-party watchapps (learned from watch, imported via .pbw,
 * searched from Pebble/Rebble App Store, RxDev manifest apps, system presets),
 * pushes layout + inherited system color theme to the watch, and launches target
 * watchapps on demand via PebbleKit Android 2.
 */
class LaunchpadModule(
    context: Context,
    private val prefs: LaunchpadPreferences,
    private val updateManager: UpdateManager,
    private val scope: CoroutineScope,
    private val storeClient: PebbleAppStoreClient = PebbleAppStoreClient(),
) : PebbleAppModule {

    private val appContext = context.applicationContext
    private val sendMutex = Mutex()
    private val sessionLearnedUuids = HashSet<String>()
    private var searchJob: Job? = null

    @Volatile
    private var activeWatch: WatchIdentifier? = null

    override val id: String = MODULE_ID
    override val watchappUuid: UUID = LaunchpadProtocol.WATCHAPP_UUID

    private val initialSettings = prefs.load()
    private val _uiState = MutableStateFlow(
        LaunchpadUiState(
            settings = initialSettings,
            resolvedTheme = LaunchpadPreferences.resolveWatchTheme(initialSettings.accentColor8),
            rxdevApps = buildRxDevApps(initialSettings, updateManager.uiState.value),
        ),
    )
    val uiState: StateFlow<LaunchpadUiState> = _uiState.asStateFlow()

    private val _summaryFlow = MutableStateFlow(buildSummary(_uiState.value))
    override val summaryFlow: StateFlow<PebbleModuleSummary> = _summaryFlow.asStateFlow()

    init {
        scope.launch {
            uiState.collect { st -> _summaryFlow.value = buildSummary(st) }
        }
        scope.launch {
            updateManager.uiState.collect { upd ->
                _uiState.update { cur ->
                    cur.copy(rxdevApps = buildRxDevApps(cur.settings, upd))
                }
            }
        }
    }

    override fun isReadyForWatch(): Boolean = prefs.load().enabled

    override suspend fun onWatchAppOpened(watch: WatchIdentifier) {
        activeWatch = watch
        if (!isReadyForWatch()) return
        refreshTheme()
        pushConfigToWatch(watch)
    }

    override suspend fun onWatchAppClosed(watch: WatchIdentifier) {
        if (activeWatch == watch) activeWatch = null
    }

    override suspend fun onWatchMessage(data: PebbleDictionary, watch: WatchIdentifier?) {
        if (watch != null) activeWatch = watch
        if (!prefs.load().enabled) return

        val msgType = data.getUInt(LaunchpadProtocol.KEY_MSG_TYPE)?.toUByte() ?: return
        when (msgType) {
            LaunchpadProtocol.MSG_W2P_INIT -> {
                refreshTheme()
                pushConfigToWatch(watch ?: activeWatch)
            }

            LaunchpadProtocol.MSG_W2P_LAUNCH_SLOT -> {
                val slotIdx = data.getUInt(LaunchpadProtocol.KEY_SLOT_INDEX)?.toInt() ?: return
                launchSlotInternal(slotIdx, watch ?: activeWatch, replyOnError = true)
            }
        }
    }

    fun refreshTheme() {
        val st = prefs.load()
        val resolved = LaunchpadPreferences.resolveWatchTheme(st.accentColor8)
        _uiState.update {
            it.copy(
                settings = st,
                resolvedTheme = resolved,
                rxdevApps = buildRxDevApps(st, updateManager.uiState.value),
            )
        }
    }

    fun setEnabled(enabled: Boolean) {
        val next = prefs.update { it.copy(enabled = enabled) }
        _uiState.update {
            it.copy(
                settings = next,
                lastStatusNote = if (enabled) "Launchpad enabled" else "Launchpad paused",
            )
        }
    }

    fun setAccentColor(color8: Int) {
        val preset = LaunchpadProtocol.findAccentPreset(color8)
        val next = prefs.update { it.copy(accentColor8 = preset.color8) }
        val resolved = LaunchpadPreferences.resolveWatchTheme(next.accentColor8)
        _uiState.update {
            it.copy(
                settings = next,
                resolvedTheme = resolved,
                lastStatusNote = "Accent set to ${resolved.label}",
            )
        }
        scope.launch(Dispatchers.IO) { pushConfigToWatch(activeWatch) }
    }

    fun setLaunchDelayMs(delayMs: Int) {
        val clamped = LaunchpadProtocol.clampLaunchDelayMs(delayMs)
        val next = prefs.update { it.copy(launchDelayMs = clamped) }
        _uiState.update {
            it.copy(
                settings = next,
                lastStatusNote = "Launch delay set to ${next.launchDelayMs} ms",
            )
        }
        scope.launch(Dispatchers.IO) { pushConfigToWatch(activeWatch) }
    }

    fun updateSlot(
        index: Int,
        slot: LaunchpadSlot,
        source: String = SavedWatchapp.SOURCE_CUSTOM,
        author: String = "",
        isWatchface: Boolean = false,
    ) {
        if (index !in 0 until LaunchpadProtocol.SLOT_COUNT) return
        val trimmedSlot = slot.copy(
            name = slot.name.trim(),
            uuid = slot.uuid.trim().lowercase(),
            iconId = slot.iconId.coerceIn(0, LaunchpadProtocol.ICON_COUNT - 1),
        )
        if (trimmedSlot.isConfigured && !LaunchpadProtocol.isValidLaunchableUuid(trimmedSlot.uuid)) {
            _uiState.update { it.copy(lastStatusNote = "Invalid watchapp UUID") }
            return
        }

        var next = prefs.update { cur ->
            val mutable = cur.slots.toMutableList()
            mutable[index] = trimmedSlot
            cur.copy(slots = mutable)
        }

        val isBuiltInPreset = trimmedSlot.isConfigured &&
            LaunchpadProtocol.PRESETS.any { it.uuid.equals(trimmedSlot.uuid, ignoreCase = true) }
        if (trimmedSlot.isConfigured && !isBuiltInPreset) {
            next = prefs.upsertSavedApp(
                SavedWatchapp(
                    name = trimmedSlot.name,
                    uuid = trimmedSlot.uuid,
                    iconId = trimmedSlot.iconId,
                    source = source,
                    author = author,
                    isWatchface = isWatchface,
                    lastSeenMs = System.currentTimeMillis(),
                ),
            )
        }

        _uiState.update {
            it.copy(
                settings = next,
                rxdevApps = buildRxDevApps(next, updateManager.uiState.value),
                lastStatusNote = "Updated slot ${index + 1} (${trimmedSlot.name.ifBlank { "Empty" }})",
            )
        }
        scope.launch(Dispatchers.IO) { pushConfigToWatch(activeWatch) }
    }

    fun clearSlot(index: Int) {
        updateSlot(index, LaunchpadSlot())
    }

    fun resetDefaults() {
        val next = prefs.update { it.copy(slots = LaunchpadProtocol.defaultSlots()) }
        _uiState.update {
            it.copy(
                settings = next,
                rxdevApps = buildRxDevApps(next, updateManager.uiState.value),
                lastStatusNote = "Restored 9 default Launchpad apps",
            )
        }
        scope.launch(Dispatchers.IO) { pushConfigToWatch(activeWatch) }
    }

    fun clearCapturedApp() {
        _uiState.update { it.copy(capturedApp = null) }
    }

    fun clearImportedApp() {
        _uiState.update { it.copy(importedApp = null) }
    }

    fun setLearnModeActive(active: Boolean) {
        if (active) {
            sessionLearnedUuids.clear()
        }
        _uiState.update {
            it.copy(
                learnModeActive = active,
                learnedCount = if (active) 0 else it.learnedCount,
                lastLearnedName = if (active) null else it.lastLearnedName,
                lastStatusNote = if (active) {
                    "Listening on watch — open any app on your Pebble"
                } else {
                    "Finished learning (${it.learnedCount} app(s) seen)"
                },
            )
        }
    }

    fun recordObservedWatchapp(watchapp: Watchapp?) {
        if (watchapp == null) return
        val uuidStr = watchapp.id.toString().lowercase()
        if (!LaunchpadProtocol.isValidLaunchableUuid(uuidStr)) return

        val currentSettings = prefs.load()
        val existing = currentSettings.savedApps.firstOrNull { it.uuid.equals(uuidStr, ignoreCase = true) }
        val presetMatch = LaunchpadProtocol.PRESETS.firstOrNull { it.uuid.equals(uuidStr, ignoreCase = true) }
        val manifestMatch = updateManager.uiState.value.manifest?.watchapps
            ?.firstOrNull { it.watchappUuid.equals(uuidStr, ignoreCase = true) }

        val resolvedName = watchapp.name?.takeIf { it.isNotBlank() }?.trim()
            ?: presetMatch?.name
            ?: manifestMatch?.name
            ?: existing?.name?.takeIf { it.isNotBlank() }
            ?: "App ${uuidStr.take(8)}"

        val isWatchface = watchapp.type == Watchapp.Type.WATCHFACE
        val resolvedIcon = existing?.iconId
            ?: presetMatch?.iconId
            ?: LaunchpadProtocol.suggestIconId(resolvedName, "", isWatchface)

        val next = prefs.upsertSavedApp(
            SavedWatchapp(
                name = resolvedName,
                uuid = uuidStr,
                iconId = resolvedIcon,
                source = SavedWatchapp.SOURCE_WATCH,
                author = existing?.author.orEmpty(),
                isWatchface = isWatchface,
                lastSeenMs = System.currentTimeMillis(),
            ),
        )

        _uiState.update { cur ->
            val addedInSession = cur.learnModeActive && sessionLearnedUuids.add(uuidStr)
            cur.copy(
                settings = next,
                rxdevApps = buildRxDevApps(next, updateManager.uiState.value),
                learnedCount = if (addedInSession) cur.learnedCount + 1 else cur.learnedCount,
                lastLearnedName = if (cur.learnModeActive) resolvedName else cur.lastLearnedName,
                lastStatusNote = if (cur.learnModeActive) {
                    "Learned from watch: $resolvedName"
                } else {
                    cur.lastStatusNote
                },
            )
        }
    }

    fun removeSavedApp(uuid: String) {
        val next = prefs.removeSavedApp(uuid)
        _uiState.update {
            it.copy(
                settings = next,
                rxdevApps = buildRxDevApps(next, updateManager.uiState.value),
                lastStatusNote = "Removed app from Watchapp Library",
            )
        }
    }

    fun importPbwUris(uris: List<Uri>, fillDialog: Boolean = false) {
        if (uris.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            var importedCount = 0
            var lastImported: SavedWatchapp? = null
            var latestSettings = prefs.load()

            for (uri in uris) {
                val parsed = runCatching {
                    appContext.contentResolver.openInputStream(uri)?.use { input ->
                        LaunchpadProtocol.parsePbwBytes(input)
                    }
                }.getOrNull() ?: continue

                val saved = SavedWatchapp(
                    name = parsed.name,
                    uuid = parsed.uuid,
                    iconId = parsed.suggestedIconId,
                    source = SavedWatchapp.SOURCE_PBW,
                    author = parsed.companyName,
                    isWatchface = parsed.isWatchface,
                    lastSeenMs = now,
                )
                latestSettings = prefs.upsertSavedApp(saved)
                lastImported = saved
                importedCount++
            }

            _uiState.update { cur ->
                cur.copy(
                    settings = latestSettings,
                    rxdevApps = buildRxDevApps(latestSettings, updateManager.uiState.value),
                    importedApp = if (fillDialog) lastImported else cur.importedApp,
                    lastStatusNote = when {
                        importedCount == 1 && lastImported != null -> "Imported ${lastImported.name} from .pbw"
                        importedCount > 1 -> "Imported $importedCount watchapps from .pbw"
                        else -> "No valid appinfo.json found in selected .pbw"
                    },
                )
            }
        }
    }

    fun searchStore(query: String) {
        searchJob?.cancel()
        val trimmed = query.trim()
        _uiState.update {
            it.copy(
                storeQuery = query,
                storeError = null,
                storeSearching = trimmed.length >= 2,
                storeResults = if (trimmed.length < 2) emptyList() else it.storeResults,
            )
        }
        if (trimmed.length < 2) return

        searchJob = scope.launch(Dispatchers.IO) {
            delay(300L)
            try {
                val result = storeClient.search(trimmed)
                result.onSuccess { hits ->
                    _uiState.update { cur ->
                        if (cur.storeQuery.trim() != trimmed) return@update cur
                        cur.copy(
                            storeResults = hits,
                            storeSearching = false,
                            storeError = if (hits.isEmpty()) "No apps found for \"$trimmed\"" else null,
                        )
                    }
                }.onFailure { err ->
                    _uiState.update { cur ->
                        if (cur.storeQuery.trim() != trimmed) return@update cur
                        cur.copy(
                            storeResults = emptyList(),
                            storeSearching = false,
                            storeError = err.message ?: "Store search failed",
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            }
        }
    }

    fun clearStoreSearch() {
        searchJob?.cancel()
        searchJob = null
        _uiState.update {
            it.copy(
                storeQuery = "",
                storeResults = emptyList(),
                storeSearching = false,
                storeError = null,
            )
        }
    }

    fun captureOpenWatchapp(watch: ConnectedWatch?) {
        if (watch == null) {
            _uiState.update { it.copy(lastStatusNote = "Connect a Pebble watch first") }
            return
        }
        _uiState.update { it.copy(capturingActiveApp = true, capturedApp = null) }
        scope.launch(Dispatchers.IO) {
            val found = runCatching {
                val retriever = DefaultPebbleInfoRetriever(appContext)
                withTimeoutOrNull(3_000L) {
                    retriever.getActiveApp(watch.id).firstOrNull()
                }
            }.getOrNull()

            if (found != null && found.id == LaunchpadProtocol.WATCHAPP_UUID) {
                _uiState.update {
                    it.copy(
                        capturingActiveApp = false,
                        capturedApp = null,
                        lastStatusNote = "Open another app on your Pebble, then tap Capture",
                    )
                }
                return@launch
            }

            if (found != null) {
                recordObservedWatchapp(found)
            }

            _uiState.update {
                it.copy(
                    capturingActiveApp = false,
                    capturedApp = found,
                    lastStatusNote = if (found != null) {
                        "Captured: ${found.name?.takeIf { n -> n.isNotBlank() } ?: found.id.toString().take(8)}"
                    } else {
                        "Could not read active watchapp"
                    },
                )
            }
        }
    }

    suspend fun pushConfigToWatch(targetWatch: WatchIdentifier? = activeWatch): Boolean {
        val st = prefs.load()
        val theme = LaunchpadPreferences.resolveWatchTheme(st.accentColor8)
        _uiState.update {
            it.copy(
                settings = st,
                resolvedTheme = theme,
                rxdevApps = buildRxDevApps(st, updateManager.uiState.value),
            )
        }
        val payload = mapOf<UInt, PebbleDictionaryItem>(
            LaunchpadProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(LaunchpadProtocol.MSG_P2W_CONFIG),
            LaunchpadProtocol.KEY_SLOTS_PACKED to PebbleDictionaryItem.Bytes(LaunchpadProtocol.packSlots(st.slots)),
            LaunchpadProtocol.KEY_THEME_BG to PebbleDictionaryItem.UInt8(theme.bg),
            LaunchpadProtocol.KEY_THEME_FG to PebbleDictionaryItem.UInt8(theme.fg),
            LaunchpadProtocol.KEY_THEME_ACCENT to PebbleDictionaryItem.UInt8(theme.accent),
            LaunchpadProtocol.KEY_THEME_ACCENT2 to PebbleDictionaryItem.UInt8(theme.accent2),
            LaunchpadProtocol.KEY_THEME_MODE to PebbleDictionaryItem.UInt8(theme.mode),
            LaunchpadProtocol.KEY_LAUNCH_DELAY_MS to PebbleDictionaryItem.UInt16(st.launchDelayMs.toUShort()),
        )
        val ok = sendDict(LaunchpadProtocol.WATCHAPP_UUID, payload, targetWatch)
        _uiState.update {
            it.copy(
                lastStatusNote = if (ok) {
                    "Synced ${st.slots.count { s -> s.isConfigured }} app(s) · ${st.launchDelayMs} ms · ${theme.label}"
                } else {
                    "Open Launchpad on watch to sync"
                },
            )
        }
        return ok
    }

    suspend fun launchWatchapp(): Boolean {
        val ok = startWatchUuid(LaunchpadProtocol.WATCHAPP_UUID, activeWatch)
        _uiState.update {
            it.copy(lastStatusNote = if (ok) "Launched Launchpad on watch" else "Could not reach Pebble app")
        }
        return ok
    }

    suspend fun testLaunchSlot(index: Int): Boolean {
        return launchSlotInternal(index, activeWatch, replyOnError = false)
    }

    suspend fun testLaunchUuid(name: String, uuid: String): Boolean {
        if (!LaunchpadProtocol.isValidLaunchableUuid(uuid)) {
            _uiState.update { it.copy(lastStatusNote = "Enter a valid watchapp UUID to test") }
            return false
        }
        val target = UUID.fromString(uuid.trim())
        val label = name.trim().ifBlank { uuid.trim().take(8) }
        val ok = startWatchUuid(target, activeWatch)
        _uiState.update {
            it.copy(
                lastLaunchedName = if (ok) label else it.lastLaunchedName,
                lastStatusNote = if (ok) "Launched $label" else "Failed to launch $label",
            )
        }
        return ok
    }

    private suspend fun launchSlotInternal(
        slotIdx: Int,
        targetWatch: WatchIdentifier?,
        replyOnError: Boolean,
    ): Boolean {
        val slot = prefs.load().slots.getOrNull(slotIdx)
        if (slot == null || !slot.isConfigured) {
            if (replyOnError) sendLaunchResult(false, "Empty slot", targetWatch)
            _uiState.update { it.copy(lastStatusNote = "Slot ${slotIdx + 1} is empty") }
            return false
        }
        val targetUuid = runCatching { UUID.fromString(slot.uuid.trim()) }.getOrNull()
        if (targetUuid == null || !LaunchpadProtocol.isValidLaunchableUuid(slot.uuid)) {
            if (replyOnError) sendLaunchResult(false, "Invalid UUID", targetWatch)
            _uiState.update { it.copy(lastStatusNote = "Invalid UUID for ${slot.name}") }
            return false
        }
        Log.i(TAG, "Launching slot=$slotIdx name=${slot.name} uuid=$targetUuid")
        val ok = startWatchUuid(targetUuid, targetWatch)
        _uiState.update {
            it.copy(
                lastLaunchedName = if (ok) slot.name else it.lastLaunchedName,
                lastStatusNote = if (ok) "Launched ${slot.name}" else "Failed to launch ${slot.name}",
            )
        }
        if (!ok && replyOnError) {
            sendLaunchResult(false, "Launch failed", targetWatch)
        }
        return ok
    }

    private suspend fun sendLaunchResult(ok: Boolean, msg: String, targetWatch: WatchIdentifier?) {
        val payload = mapOf<UInt, PebbleDictionaryItem>(
            LaunchpadProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(LaunchpadProtocol.MSG_P2W_LAUNCH_RESULT),
            LaunchpadProtocol.KEY_LAUNCH_STATUS to PebbleDictionaryItem.UInt8(
                if (ok) LaunchpadProtocol.LAUNCH_OK else LaunchpadProtocol.LAUNCH_ERR,
            ),
            LaunchpadProtocol.KEY_TEXT to PebbleDictionaryItem.Text(msg.take(30)),
        )
        sendDict(LaunchpadProtocol.WATCHAPP_UUID, payload, targetWatch)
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
        uuid: UUID,
        dict: PebbleDictionary,
        targetWatch: WatchIdentifier?,
    ): Boolean = sendMutex.withLock {
        val sender = runCatching { DefaultPebbleSender(appContext) }.getOrNull() ?: return@withLock false
        try {
            val res = sender.sendDataToPebble(uuid, dict, targetWatch?.let { listOf(it) })
            val primaryOk = res != null && res.values.any { it is TransmissionResult.Success }
            if (primaryOk) return@withLock true
            if (targetWatch != null) {
                val bcast = sender.sendDataToPebble(uuid, dict, null)
                return@withLock bcast != null && bcast.values.any { it is TransmissionResult.Success }
            }
            false
        } catch (t: Throwable) {
            Log.w(TAG, "sendDataToPebble failed for $uuid", t)
            false
        } finally {
            runCatching { sender.close() }
        }
    }

    private fun buildRxDevApps(
        settings: LaunchpadSettings,
        updateState: UpdateUiState,
    ): List<LaunchpadAppOption> {
        val seenOnWatch = settings.savedApps
            .filter { it.source == SavedWatchapp.SOURCE_WATCH }
            .map { it.uuid.lowercase() }
            .toSet()
        val manifestApps = updateState.manifest?.watchapps.orEmpty()
        val manifestByUuid = manifestApps.associateBy { it.watchappUuid.lowercase() }

        val merged = LinkedHashMap<String, LaunchpadAppOption>()
        for (preset in LaunchpadProtocol.PRESETS.filter { it.category == "RxDev" }) {
            val key = preset.uuid.lowercase()
            val art = manifestByUuid[key]
            val installed = (art != null && updateState.installedWatchapps.containsKey(art.id)) ||
                seenOnWatch.contains(key)
            merged[key] = LaunchpadAppOption(
                name = preset.name,
                uuid = key,
                iconId = preset.iconId,
                subtitle = art?.let { "RxDev · v${it.version}" } ?: "RxDev watchapp",
                badge = if (installed) "Installed" else null,
                isInstalledOnWatch = installed,
            )
        }
        for (art in manifestApps) {
            val key = art.watchappUuid.lowercase()
            if (!LaunchpadProtocol.isValidLaunchableUuid(key) || merged.containsKey(key)) continue
            val installed = updateState.installedWatchapps.containsKey(art.id) || seenOnWatch.contains(key)
            merged[key] = LaunchpadAppOption(
                name = art.name,
                uuid = key,
                iconId = LaunchpadProtocol.suggestIconId(art.name),
                subtitle = "RxDev · v${art.version}",
                badge = if (installed) "Installed" else null,
                isInstalledOnWatch = installed,
            )
        }
        return merged.values.toList()
    }

    private fun buildSummary(st: LaunchpadUiState): PebbleModuleSummary {
        val configured = st.settings.slots.count { it.isConfigured }
        return PebbleModuleSummary(
            id = MODULE_ID,
            name = "Launchpad",
            subtitle = "3-button quick launcher (up to 9 watchapps)",
            watchappUuid = watchappUuid,
            status = if (st.settings.enabled) ModuleStatus.ACTIVE else ModuleStatus.PAUSED,
            statusLabel = if (st.settings.enabled) "Active" else "Paused",
            detailMetric = "$configured/9 slots · ${st.settings.launchDelayMs}ms · ${st.resolvedTheme.label}",
            isEnabled = st.settings.enabled,
        )
    }

    companion object {
        const val MODULE_ID = "launchpad"
        private const val TAG = "LaunchpadModule"
    }
}
