package com.keepebble.companion.core

import android.content.Context
import android.net.Uri
import android.util.Log
import com.keepebble.companion.launchpad.AndroidIconLoader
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
import com.keepebble.core.launchpad.PebbleIconCodec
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections
import java.util.UUID

data class LaunchpadAppOption(
    val name: String,
    val uuid: String,
    val iconId: Int,
    val subtitle: String,
    val badge: String?,
    val isWatchface: Boolean = false,
    val isInstalledOnWatch: Boolean = false,
    val customIconBase64: String? = null,
)

data class LaunchpadUiState(
    val settings: LaunchpadSettings = LaunchpadSettings(),
    val resolvedTheme: ResolvedWatchTheme = ResolvedWatchTheme(0xFFu, 0xC0u, 0xE0u, 0xE4u, 0u, "Crimson", 0xFFF7E5CA.toInt(), 0xFF0C0910.toInt()),
    val rxdevApps: List<LaunchpadAppOption> = emptyList(),
    val lastLaunchedName: String? = null,
    val lastStatusNote: String? = null,
    val capturedApp: Watchapp? = null,
    val capturingActiveApp: Boolean = false,
    val learnModeActive: Boolean = false,
    val learnedCount: Int = 0,
    val lastLearnedName: String? = null,
    val resolvingApps: Boolean = false,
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
 * resolves missing watchapp names & built-in 20×20 16-color icons, and syncs
 * layout + accent color + launch delay + icons to the watch via PebbleKit 2.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LaunchpadModule(
    context: Context,
    private val prefs: LaunchpadPreferences,
    private val updateManager: UpdateManager,
    private val scope: CoroutineScope,
    private val storeClient: PebbleAppStoreClient = PebbleAppStoreClient(),
) : PebbleAppModule {

    private val appContext = context.applicationContext
    private val sendMutex = Mutex()
    private val sessionLearnedUuids = Collections.synchronizedSet(HashSet<String>())
    private val resolvingUuids = Collections.synchronizedSet(HashSet<String>())
    private var searchJob: Job? = null
    private var learnJob: Job? = null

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
        scope.launch(Dispatchers.IO) {
            resolvePendingApps()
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

    fun setIconSizePct(pct: Int) {
        val clamped = LaunchpadProtocol.clampIconSizePct(pct)
        val next = prefs.update { it.copy(iconSizePct = clamped) }
        _uiState.update {
            it.copy(
                settings = next,
                lastStatusNote = "Icon size set to ${next.iconSizePct}%",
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
        iconUrl: String = "",
    ) {
        if (index !in 0 until LaunchpadProtocol.SLOT_COUNT) return
        val trimmedUuid = slot.uuid.trim().lowercase()
        val trimmedSlot = slot.copy(
            name = slot.name.trim(),
            uuid = trimmedUuid,
            iconId = slot.iconId.coerceIn(0, LaunchpadProtocol.ICON_COUNT - 1),
            customIconBase64 = slot.customIconBase64?.takeIf { it.isNotBlank() },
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
        if (trimmedSlot.isConfigured && (!isBuiltInPreset || trimmedSlot.customIconBase64 != null)) {
            next = prefs.upsertSavedApp(
                SavedWatchapp(
                    name = trimmedSlot.name,
                    uuid = trimmedSlot.uuid,
                    iconId = trimmedSlot.iconId,
                    source = source,
                    author = author,
                    isWatchface = isWatchface,
                    lastSeenMs = System.currentTimeMillis(),
                    iconUrl = iconUrl,
                    customIconBase64 = trimmedSlot.customIconBase64,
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

        val shouldFetchSlotIcon = !trimmedSlot.preferVectorIcon &&
            trimmedSlot.customIconBase64 == null &&
            iconUrl.isNotBlank()
        if (trimmedSlot.isConfigured && (trimmedSlot.name.startsWith("App ") || shouldFetchSlotIcon)) {
            scope.launch(Dispatchers.IO) {
                enrichSavedApp(
                    uuidStr = trimmedSlot.uuid,
                    forceIconUrl = iconUrl,
                    allowAttachSlotIcon = shouldFetchSlotIcon,
                )
            }
        }
    }

    fun updateCategoryName(row: Int, name: String) {
        if (row !in 0 until LaunchpadProtocol.ROW_COUNT) return
        val clean = LaunchpadProtocol.truncateCategoryName(name)
        val next = prefs.update { cur ->
            val mutable = LaunchpadProtocol.normalizeCategoryNames(cur.categoryNames).toMutableList()
            mutable[row] = clean
            cur.copy(categoryNames = mutable)
        }
        _uiState.update {
            it.copy(
                settings = next,
                lastStatusNote = if (clean.isNotBlank()) {
                    "Category ${row + 1} set to $clean"
                } else {
                    "Cleared category ${row + 1} label"
                },
            )
        }
        scope.launch(Dispatchers.IO) { pushConfigToWatch(activeWatch) }
    }

    fun clearSlot(index: Int) {
        updateSlot(index, LaunchpadSlot())
    }

    fun resetDefaults() {
        val next = prefs.update { cur ->
            cur.copy(
                slots = LaunchpadProtocol.defaultSlots(),
                categoryNames = LaunchpadProtocol.defaultCategoryNames(),
            )
        }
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
        learnJob?.cancel()
        learnJob = null
        if (active) {
            sessionLearnedUuids.clear()
            _uiState.update {
                it.copy(
                    learnModeActive = true,
                    learnedCount = 0,
                    lastLearnedName = null,
                    lastStatusNote = "Listening on watch (5 min) — open any app on your Pebble",
                )
            }
            learnJob = scope.launch(Dispatchers.IO) {
                try {
                    val retriever = DefaultPebbleInfoRetriever(appContext)
                    withTimeoutOrNull(LEARN_MODE_TIMEOUT_MS) {
                        retriever.getConnectedWatches()
                            .flatMapLatest { watches ->
                                val w = watches.firstOrNull()
                                if (w == null) flowOf(null) else retriever.getActiveApp(w.id)
                            }
                            .catch { }
                            .collect { activeApp ->
                                recordObservedWatchapp(activeApp)
                            }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } finally {
                    _uiState.update { cur ->
                        if (cur.learnModeActive) {
                            cur.copy(
                                learnModeActive = false,
                                lastStatusNote = "Finished learning (${cur.learnedCount} app(s) seen)",
                            )
                        } else {
                            cur
                        }
                    }
                }
            }
        } else {
            _uiState.update {
                it.copy(
                    learnModeActive = false,
                    lastStatusNote = "Finished learning (${it.learnedCount} app(s) seen)",
                )
            }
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
        val knownSystemName = LaunchpadProtocol.KNOWN_SYSTEM_NAMES[uuidStr]

        val resolvedName = watchapp.name?.takeIf { it.isNotBlank() }?.trim()
            ?: knownSystemName
            ?: presetMatch?.name
            ?: manifestMatch?.name
            ?: existing?.name?.takeIf { it.isNotBlank() }
            ?: "App ${uuidStr.take(8)}"

        val isWatchface = watchapp.type == Watchapp.Type.WATCHFACE
        val rxDevVectorIcon = RXDEV_VECTOR_DEFAULTS[uuidStr]
        val resolvedIcon = rxDevVectorIcon
            ?: existing?.iconId
            ?: presetMatch?.iconId
            ?: LaunchpadProtocol.suggestIconId(resolvedName, "", isWatchface)

        val bundledB64 = if (rxDevVectorIcon != null) {
            null
        } else {
            existing?.customIconBase64?.takeIf { it.isNotBlank() }
        }

        val next = prefs.upsertSavedApp(
            SavedWatchapp(
                name = resolvedName,
                uuid = uuidStr,
                iconId = resolvedIcon,
                source = SavedWatchapp.SOURCE_WATCH,
                author = existing?.author.orEmpty(),
                isWatchface = isWatchface,
                lastSeenMs = System.currentTimeMillis(),
                iconUrl = existing?.iconUrl.orEmpty(),
                customIconBase64 = bundledB64,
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

        val isSystemKnown = knownSystemName != null && presetMatch != null
        if (resolvedName.startsWith("App ") || (rxDevVectorIcon == null && bundledB64 == null && !isSystemKnown)) {
            scope.launch(Dispatchers.IO) {
                enrichSavedApp(uuidStr)
            }
        }
    }

    fun resolvePendingApps() {
        scope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(resolvingApps = true) }
            try {
                // 1) Migrate RxDev apps off old pixel-art bitmaps to unified bold line-art vectors
                var refreshedBundled = false
                var updated = prefs.update { cur ->
                    val forceMigrate = cur.bundledIconsVersion < BUNDLED_ICONS_VERSION
                    val nextSlots = cur.slots.map { slot ->
                        if (!slot.isConfigured) return@map slot
                        val rxDevIcon = RXDEV_VECTOR_DEFAULTS[slot.uuid.lowercase()]
                        if (rxDevIcon != null && forceMigrate && (slot.customIconBase64 != null || (slot.uuid.equals(OBELISK_UUID, ignoreCase = true) && slot.iconId == LaunchpadProtocol.ICON_DIAMOND))) {
                            refreshedBundled = true
                            slot.copy(iconId = rxDevIcon, customIconBase64 = null)
                        } else {
                            slot
                        }
                    }
                    val nextSaved = cur.savedApps.map { saved ->
                        val rxDevIcon = RXDEV_VECTOR_DEFAULTS[saved.uuid.lowercase()]
                        if (rxDevIcon != null && forceMigrate && (saved.customIconBase64 != null || (saved.uuid.equals(OBELISK_UUID, ignoreCase = true) && saved.iconId == LaunchpadProtocol.ICON_DIAMOND))) {
                            refreshedBundled = true
                            saved.copy(iconId = rxDevIcon, customIconBase64 = null)
                        } else {
                            saved
                        }
                    }
                    cur.copy(
                        bundledIconsVersion = BUNDLED_ICONS_VERSION,
                        slots = nextSlots,
                        savedApps = nextSaved,
                    )
                }

                // 2) Resolve any known system names that were previously saved as "App xxxxxxxx"
                for (saved in updated.savedApps) {
                    val sysName = LaunchpadProtocol.KNOWN_SYSTEM_NAMES[saved.uuid.lowercase()]
                    if (sysName != null && saved.name.startsWith("App ")) {
                        updated = prefs.upsertSavedApp(saved.copy(name = sysName))
                    }
                }
                _uiState.update {
                    it.copy(
                        settings = updated,
                        rxdevApps = buildRxDevApps(updated, updateManager.uiState.value),
                    )
                }

                // 3) Query Pebble & Rebble stores for unresolved names or missing built-in icons
                val candidates = LinkedHashSet<String>()
                for (saved in updated.savedApps) {
                    val key = saved.uuid.lowercase()
                    val skipIcon = LaunchpadProtocol.KNOWN_SYSTEM_NAMES.containsKey(key) ||
                        RXDEV_VECTOR_DEFAULTS.containsKey(key)
                    if (saved.name.startsWith("App ") ||
                        (!skipIcon && saved.iconUrl.isNotBlank() && saved.customIconBase64 == null) ||
                        (!skipIcon && saved.customIconBase64 == null)
                    ) {
                        candidates.add(key)
                    }
                }
                for (slot in updated.slots) {
                    if (!slot.isConfigured) continue
                    val key = slot.uuid.lowercase()
                    if (slot.name.startsWith("App ")) {
                        candidates.add(key)
                    }
                }

                var enrichedAny = false
                for (uuid in candidates.take(25)) {
                    if (enrichSavedApp(uuid)) enrichedAny = true
                }
                val latest = prefs.load()
                _uiState.update {
                    it.copy(
                        settings = latest,
                        rxdevApps = buildRxDevApps(latest, updateManager.uiState.value),
                        lastStatusNote = if (enrichedAny) "Updated watchapp names & icons" else it.lastStatusNote,
                    )
                }
                if ((enrichedAny || refreshedBundled) && activeWatch != null) {
                    pushConfigToWatch(activeWatch)
                }
            } finally {
                _uiState.update { it.copy(resolvingApps = false) }
            }
        }
    }

    private suspend fun enrichSavedApp(
        uuidStr: String,
        forceIconUrl: String = "",
        allowAttachSlotIcon: Boolean = false,
    ): Boolean {
        val key = uuidStr.trim().lowercase()
        if (!LaunchpadProtocol.isValidLaunchableUuid(key)) return false
        if (!resolvingUuids.add(key)) return false
        return try {
            val cur = prefs.load()
            val existing = cur.savedApps.firstOrNull { it.uuid.equals(key, ignoreCase = true) }
            val hit = storeClient.lookupByUuid(key).getOrNull()
            val rxDevVectorIcon = RXDEV_VECTOR_DEFAULTS[key]
            val iconUrl = if (rxDevVectorIcon != null) {
                ""
            } else {
                forceIconUrl.ifBlank { hit?.iconUrl.orEmpty() }.ifBlank { existing?.iconUrl.orEmpty() }
            }
            val fetchedB64 = when {
                rxDevVectorIcon != null -> null
                existing?.customIconBase64 == null && iconUrl.isNotBlank() -> {
                    AndroidIconLoader.toBase64(AndroidIconLoader.downloadIconFromUrl(iconUrl))
                }
                else -> existing?.customIconBase64
            }

            if (hit == null && fetchedB64 == null) return false

            val knownName = LaunchpadProtocol.KNOWN_SYSTEM_NAMES[key]
            val resolvedName = hit?.title?.takeIf { it.isNotBlank() }
                ?: knownName
                ?: existing?.name
                ?: "App ${key.take(8)}"
            val resolvedIconId = rxDevVectorIcon
                ?: hit?.suggestedIconId
                ?: existing?.iconId
                ?: LaunchpadProtocol.suggestIconId(resolvedName)
            val resolvedAuthor = hit?.author?.ifBlank { existing?.author.orEmpty() } ?: existing?.author.orEmpty()
            val resolvedWatchface = hit?.isWatchface ?: existing?.isWatchface ?: false

            var next = prefs.upsertSavedApp(
                SavedWatchapp(
                    name = resolvedName,
                    uuid = key,
                    iconId = resolvedIconId,
                    source = existing?.source ?: SavedWatchapp.SOURCE_STORE,
                    author = resolvedAuthor,
                    isWatchface = resolvedWatchface,
                    lastSeenMs = existing?.lastSeenMs ?: System.currentTimeMillis(),
                    iconUrl = iconUrl,
                    customIconBase64 = fetchedB64,
                ),
            )

            // Also update any configured slot referencing this UUID if name was placeholder or icon was missing
            var slotChanged = false
            next = prefs.update { st ->
                val mapped = st.slots.map { slot ->
                    if (!slot.uuid.equals(key, ignoreCase = true)) {
                        slot
                    } else {
                        val newName = if (slot.name.startsWith("App ") && !resolvedName.startsWith("App ")) {
                            resolvedName.take(LaunchpadProtocol.MAX_NAME_BYTES)
                        } else {
                            slot.name
                        }
                        val newIconB64 = if (
                            slot.customIconBase64 == null &&
                            !slot.preferVectorIcon &&
                            (allowAttachSlotIcon || slot.name.startsWith("App "))
                        ) {
                            fetchedB64
                        } else {
                            slot.customIconBase64
                        }
                        val newIconId = if (slot.name.startsWith("App ")) resolvedIconId else slot.iconId
                        if (newName != slot.name || newIconB64 != slot.customIconBase64 || newIconId != slot.iconId) {
                            slotChanged = true
                            slot.copy(name = newName, iconId = newIconId, customIconBase64 = newIconB64)
                        } else {
                            slot
                        }
                    }
                }
                st.copy(slots = mapped)
            }

            _uiState.update { st ->
                val upgradedLearned = if (st.learnModeActive && st.lastLearnedName == "App ${key.take(8)}") {
                    resolvedName
                } else {
                    st.lastLearnedName
                }
                st.copy(
                    settings = next,
                    rxdevApps = buildRxDevApps(next, updateManager.uiState.value),
                    lastLearnedName = upgradedLearned,
                )
            }
            if (slotChanged && activeWatch != null) {
                pushConfigToWatch(activeWatch)
            }
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "Failed enriching watchapp $key", t)
            false
        } finally {
            resolvingUuids.remove(key)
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
            var iconCount = 0
            var lastImported: SavedWatchapp? = null
            var latestSettings = prefs.load()

            for (uri in uris) {
                val parsed = runCatching {
                    appContext.contentResolver.openInputStream(uri)?.use { input ->
                        LaunchpadProtocol.parsePbwBytes(input)
                    }
                }.getOrNull() ?: continue

                val iconB64 = parsed.menuIconPngBytes?.let { png ->
                    AndroidIconLoader.toBase64(AndroidIconLoader.decodePngToCustomIcon(png))
                }
                if (iconB64 != null) iconCount++

                val saved = SavedWatchapp(
                    name = parsed.name,
                    uuid = parsed.uuid,
                    iconId = parsed.suggestedIconId,
                    source = SavedWatchapp.SOURCE_PBW,
                    author = parsed.companyName,
                    isWatchface = parsed.isWatchface,
                    lastSeenMs = now,
                    customIconBase64 = iconB64,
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
                        importedCount == 1 && lastImported != null -> {
                            val iconNote = if (iconCount > 0) " (with built-in icon)" else ""
                            "Imported ${lastImported.name} from .pbw$iconNote"
                        }
                        importedCount > 1 -> "Imported $importedCount watchapps ($iconCount with icons)"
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
                        val uuid = found.id.toString().lowercase()
                        val display = found.name?.takeIf { n -> n.isNotBlank() }
                            ?: LaunchpadProtocol.KNOWN_SYSTEM_NAMES[uuid]
                            ?: uuid.take(8)
                        "Captured: $display"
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

        val iconPayloads = ArrayList<Pair<Int, ByteArray>>()
        var customMask = 0
        st.slots.forEachIndexed { idx, slot ->
            if (slot.isConfigured) {
                val iconBytes = AndroidIconLoader.fromBase64(slot.customIconBase64)
                if (iconBytes != null && PebbleIconCodec.isValidCustomIcon(iconBytes)) {
                    customMask = customMask or (1 shl idx)
                    iconPayloads.add(idx to iconBytes)
                }
            }
        }

        val payload = mapOf<UInt, PebbleDictionaryItem>(
            LaunchpadProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(LaunchpadProtocol.MSG_P2W_CONFIG),
            LaunchpadProtocol.KEY_SLOTS_PACKED to PebbleDictionaryItem.Bytes(LaunchpadProtocol.packSlots(st.slots)),
            LaunchpadProtocol.KEY_CATEGORIES_PACKED to PebbleDictionaryItem.Bytes(LaunchpadProtocol.packCategories(st.categoryNames)),
            LaunchpadProtocol.KEY_THEME_BG to PebbleDictionaryItem.UInt8(theme.bg),
            LaunchpadProtocol.KEY_THEME_FG to PebbleDictionaryItem.UInt8(theme.fg),
            LaunchpadProtocol.KEY_THEME_ACCENT to PebbleDictionaryItem.UInt8(theme.accent),
            LaunchpadProtocol.KEY_THEME_ACCENT2 to PebbleDictionaryItem.UInt8(theme.accent2),
            LaunchpadProtocol.KEY_THEME_MODE to PebbleDictionaryItem.UInt8(theme.mode),
            LaunchpadProtocol.KEY_LAUNCH_DELAY_MS to PebbleDictionaryItem.UInt16(st.launchDelayMs.toUShort()),
            LaunchpadProtocol.KEY_ICON_SIZE_PCT to PebbleDictionaryItem.UInt8(st.iconSizePct.toUByte()),
            LaunchpadProtocol.KEY_CUSTOM_ICON_MASK to PebbleDictionaryItem.UInt16(customMask.toUShort()),
        )
        val ok = sendDict(LaunchpadProtocol.WATCHAPP_UUID, payload, targetWatch)
        if (ok) {
            for ((slotIdx, iconBytes) in iconPayloads) {
                delay(40L)
                val iconDict = mapOf<UInt, PebbleDictionaryItem>(
                    LaunchpadProtocol.KEY_MSG_TYPE to PebbleDictionaryItem.UInt8(LaunchpadProtocol.MSG_P2W_SLOT_ICON),
                    LaunchpadProtocol.KEY_SLOT_INDEX to PebbleDictionaryItem.UInt8(slotIdx.toUByte()),
                    LaunchpadProtocol.KEY_ICON_BYTES to PebbleDictionaryItem.Bytes(iconBytes),
                )
                sendDict(LaunchpadProtocol.WATCHAPP_UUID, iconDict, targetWatch)
            }
        }
        _uiState.update {
            it.copy(
                lastStatusNote = if (ok) {
                    val iconNote = if (iconPayloads.isNotEmpty()) " · ${iconPayloads.size} icon(s)" else ""
                    "Synced ${st.slots.count { s -> s.isConfigured }} app(s)$iconNote · ${st.launchDelayMs} ms · ${theme.label}"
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
        val savedByUuid = settings.savedApps.associateBy { it.uuid.lowercase() }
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
            val rxDevIcon = RXDEV_VECTOR_DEFAULTS[key]
            val iconB64 = if (rxDevIcon != null) null else savedByUuid[key]?.customIconBase64
            merged[key] = LaunchpadAppOption(
                name = preset.name,
                uuid = key,
                iconId = rxDevIcon ?: preset.iconId,
                subtitle = art?.let { "RxDev · v${it.version}" } ?: "RxDev watchapp",
                badge = if (installed) "Installed" else null,
                isInstalledOnWatch = installed,
                customIconBase64 = iconB64,
            )
        }
        for (art in manifestApps) {
            val key = art.watchappUuid.lowercase()
            if (!LaunchpadProtocol.isValidLaunchableUuid(key) || merged.containsKey(key)) continue
            val installed = updateState.installedWatchapps.containsKey(art.id) || seenOnWatch.contains(key)
            val rxDevIcon = RXDEV_VECTOR_DEFAULTS[key]
            val iconB64 = if (rxDevIcon != null) null else savedByUuid[key]?.customIconBase64
            merged[key] = LaunchpadAppOption(
                name = art.name,
                uuid = key,
                iconId = rxDevIcon ?: LaunchpadProtocol.suggestIconId(art.name),
                subtitle = "RxDev · v${art.version}",
                badge = if (installed) "Installed" else null,
                isInstalledOnWatch = installed,
                customIconBase64 = iconB64,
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
        private const val LEARN_MODE_TIMEOUT_MS = 5L * 60L * 1000L
        private const val BUNDLED_ICONS_VERSION = 4
        private const val OBELISK_UUID = "d49f7365-cf82-4e1f-ab03-6c3f8e2a7006"
        private val RXDEV_VECTOR_DEFAULTS: Map<String, Int> = mapOf(
            "a16c4032-9d5f-4b8c-9e70-3f0c5b9d4003" to LaunchpadProtocol.ICON_DIAMOND, // Clairvoyance
            OBELISK_UUID to LaunchpadProtocol.ICON_OBELISK,                           // Obelisk
            "8c4a2e10-7b3d-4f6a-9c5e-1d8a3f7b2e01" to LaunchpadProtocol.ICON_BULB,    // Keepebble
            "9d5b3f21-8c4e-4a7b-8d6f-2e9b4a8c3f02" to LaunchpadProtocol.ICON_CAMERA,  // Shutterbeam
            "c38e6254-bf71-4d0e-9a92-5b2e7d1f6005" to LaunchpadProtocol.ICON_HEART,   // HealthLog
        )
    }
}
