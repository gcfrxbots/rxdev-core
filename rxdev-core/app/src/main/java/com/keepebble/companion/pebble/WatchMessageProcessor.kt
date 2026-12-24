package com.keepebble.companion.pebble

import android.util.Log
import com.keepebble.companion.data.KeepRepository
import com.keepebble.core.auth.KeepAuthException
import com.keepebble.core.keep.KeepChecklist
import com.keepebble.core.protocol.PebbleProtocol
import io.rebble.pebblekit2.common.model.PebbleDictionary
import io.rebble.pebblekit2.common.model.PebbleDictionaryItem
import io.rebble.pebblekit2.common.model.WatchIdentifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Shared Watch -> Phone AppMessage handler used by both PebbleKitAndroid2 (KeepPebbleListenerService)
 * and the dev EmulatorBridgeClient.
 */
class WatchMessageProcessor(
    private val repository: KeepRepository,
    private val dispatcher: WatchSyncDispatcher,
    private val backgroundScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val stateMutex = Mutex()
    private val cachedListFingerprints = LinkedHashMap<String, String>()
    private val cachedListItemCaps = HashMap<String, Int>()
    private var lastSentMetaFingerprint: String? = null

    suspend fun handleMessage(
        msgType: UByte,
        data: PebbleDictionary,
        watch: WatchIdentifier?,
    ) {
        try {
            handleMessageInternal(msgType, data, watch)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.e(TAG, "Watch message handling failed ($msgType)", t)
        }
    }

    private suspend fun handleMessageInternal(
        msgType: UByte,
        data: PebbleDictionary,
        watch: WatchIdentifier?,
    ) {
        if (!repository.isSignedIn()) {
            dispatcher.sendStatus(
                status = PebbleProtocol.STATUS_AUTH_REQUIRED,
                message = "Sign in on phone",
                targetWatch = watch,
            )
            return
        }

        when (msgType) {
            PebbleProtocol.MSG_W2P_INIT -> {
                val preferredHash = data.getUInt(PebbleProtocol.KEY_LIST_HASH)
                val watchActiveDigest = data.getUInt(PebbleProtocol.KEY_CACHE_DIGEST) ?: 0u
                val watchMetaDigest = data.getUInt(PebbleProtocol.KEY_META_DIGEST) ?: 0u
                handleInit(preferredHash, watchActiveDigest, watchMetaDigest, watch)
            }
            PebbleProtocol.MSG_W2P_REFRESH -> {
                val listHash = data.getUInt(PebbleProtocol.KEY_LIST_HASH)
                handleManualRefresh(listHash, watch)
            }
            PebbleProtocol.MSG_W2P_SILENT_REFRESH -> {
                val listHash = data.getUInt(PebbleProtocol.KEY_LIST_HASH)
                handleSilentRefresh(listHash, watch)
            }
            PebbleProtocol.MSG_W2P_SELECT_LIST -> {
                val listHash = data.getUInt(PebbleProtocol.KEY_LIST_HASH)
                val cached = repository.getCachedChecklists()
                val initialVisible = repository.getWatchVisibleLists(cached)
                val chosen = repository.resolveActiveList(initialVisible, listHash)
                if (chosen != null) {
                    repository.recordListOpened(chosen.id)
                    val reorderedVisible = repository.getWatchVisibleLists(cached)
                    val showChecked = repository.getWatchPreferences().showCheckedOnWatch

                    val needsChosenStream = stateMutex.withLock {
                        val totalItems = chosen.orderedForWatch(includeChecked = showChecked).size
                        val prevCap = cachedListItemCaps[chosen.id] ?: 0
                        val expectedFp = computeListItemsFingerprint(
                            chosen,
                            showChecked,
                            minOf(PebbleProtocol.MAX_ITEMS, totalItems),
                        )
                        val hasFullChosen = cachedListFingerprints[chosen.id] == expectedFp &&
                            (totalItems <= prevCap || prevCap >= PebbleProtocol.MAX_ITEMS)
                        !hasFullChosen
                    }

                    val toStream = if (needsChosenStream) listOf(chosen) else emptyList()
                    dispatcher.sendListsAndPreloadedItems(
                        visibleLists = reorderedVisible,
                        activeList = chosen,
                        listsToStream = toStream,
                        includeListMeta = true,
                        showChecked = showChecked,
                        targetWatch = watch,
                    )
                    recordStreamedState(reorderedVisible, chosen, toStream, includeListMeta = true, showChecked)
                }
            }
            PebbleProtocol.MSG_W2P_TOGGLE_ITEM -> {
                val listHash = data.getUInt(PebbleProtocol.KEY_LIST_HASH) ?: 0u
                val itemHash = data.getUInt(PebbleProtocol.KEY_ITEM_HASH) ?: return
                val checked = (data.getUInt(PebbleProtocol.KEY_CHECKED) ?: 0u) != 0u

                repository.toggleItemByHash(listHash, itemHash, checked)
                    .onSuccess { updatedList ->
                        if (updatedList != null) {
                            val prefs = repository.getWatchPreferences()
                            val visible = repository.getWatchVisibleLists(repository.getCachedChecklists())
                            val active = repository.resolveActiveList(visible, listHash) ?: updatedList
                            recordStreamedState(visible, active, listOf(updatedList), includeListMeta = true, prefs.showCheckedOnWatch)
                            dispatcher.sendStatus(PebbleProtocol.STATUS_OK, null, watch)
                        }
                    }
                    .onFailure { err ->
                        Log.w(TAG, "Toggle item failed", err)
                        sendErrorToWatch(err, watch)
                    }
            }
            PebbleProtocol.MSG_W2P_ADD_ITEM -> {
                val listHash = data.getUInt(PebbleProtocol.KEY_LIST_HASH) ?: 0u
                val rawText = data.getText(PebbleProtocol.KEY_TEXT).orEmpty()
                val text = sanitizeVoiceText(rawText)
                if (text.isEmpty()) return

                repository.addItemByListHash(listHash, text)
                    .onSuccess { updatedList ->
                        if (updatedList != null) {
                            val prefs = repository.getWatchPreferences()
                            val visible = repository.getWatchVisibleLists(repository.getCachedChecklists())
                            dispatcher.sendListsAndPreloadedItems(
                                visibleLists = visible,
                                activeList = updatedList,
                                listsToStream = listOf(updatedList),
                                includeListMeta = true,
                                showChecked = prefs.showCheckedOnWatch,
                                targetWatch = watch,
                            )
                            recordStreamedState(visible, updatedList, listOf(updatedList), includeListMeta = true, prefs.showCheckedOnWatch)
                        }
                    }
                    .onFailure { err ->
                        Log.w(TAG, "Add item failed", err)
                        sendErrorToWatch(err, watch)
                    }
            }
        }
    }

    private suspend fun handleInit(
        requestedListHash: UInt?,
        watchActiveDigest: UInt,
        watchMetaDigest: UInt,
        watch: WatchIdentifier?,
    ) {
        stateMutex.withLock {
            lastSentMetaFingerprint = null
            cachedListFingerprints.clear()
            cachedListItemCaps.clear()
        }

        // Acknowledge INIT immediately so the watch knows Keep sync is underway
        // and resets its response timeout before the HTTP request returns.
        dispatcher.sendStatus(PebbleProtocol.STATUS_SYNCING, "Syncing...", watch)

        // Start or join an already-in-flight Keep sync (triggered immediately on onAppOpened).
        // Do not stream stale cache first so the watch never flashes old items before replacing them.
        val syncDeferred = repository.syncNowAsync(forceFull = false, silent = false)
        val freshResult = withTimeoutOrNull(INIT_SYNC_TIMEOUT_MS) { syncDeferred.await() }

        if (freshResult != null) {
            freshResult
                .onSuccess { fresh ->
                    deliverInitState(
                        allLists = fresh,
                        requestedListHash = requestedListHash,
                        watchActiveDigest = watchActiveDigest,
                        watchMetaDigest = watchMetaDigest,
                        watch = watch,
                    )
                }
                .onFailure { err ->
                    val cached = repository.getCachedChecklists()
                    if (err !is KeepAuthException && cached.isNotEmpty()) {
                        Log.w(TAG, "Keep sync failed on init; serving hourly cached lists", err)
                        deliverInitState(
                            allLists = cached,
                            requestedListHash = requestedListHash,
                            watchActiveDigest = watchActiveDigest,
                            watchMetaDigest = watchMetaDigest,
                            watch = watch,
                        )
                    } else {
                        Log.w(TAG, "Keep sync failed on init", err)
                        sendErrorToWatch(err, watch)
                    }
                }
            return
        }

        // Network exceeded bounded startup window: serve cached snapshot cleanly now so the
        // loading popup dismisses, then push any delta quietly once the HTTP sync finishes.
        val cached = repository.getCachedChecklists()
        var servedDigestActive = watchActiveDigest
        var servedDigestMeta = watchMetaDigest
        if (cached.isNotEmpty()) {
            val prefsSnapshot = repository.getWatchPreferences()
            val visibleCached = repository.getWatchVisibleLists(cached)
            val activeCached = repository.resolveActiveList(visibleCached, requestedListHash)
            servedDigestActive = PebbleProtocol.computeActiveListDigest(activeCached, prefsSnapshot.showCheckedOnWatch)
            servedDigestMeta = PebbleProtocol.computeMetaDigest(visibleCached)
            deliverInitState(
                allLists = cached,
                requestedListHash = requestedListHash,
                watchActiveDigest = watchActiveDigest,
                watchMetaDigest = watchMetaDigest,
                watch = watch,
            )
        }

        backgroundScope.launch {
            val delayedRes = runCatching { syncDeferred.await() }
                .getOrElse { Result.failure(it) }
            delayedRes
                .onSuccess { fresh ->
                    var latestPrefs = repository.getWatchPreferences()
                    val initialVisible = repository.getWatchVisibleLists(fresh)
                    val active = repository.resolveActiveList(initialVisible, requestedListHash)
                    if (active != null && latestPrefs.recentListIds.isEmpty()) {
                        repository.recordListOpened(active.id)
                        latestPrefs = repository.getWatchPreferences()
                    }
                    val visible = repository.getWatchVisibleLists(fresh)
                    if (cached.isEmpty()) {
                        deliverInitState(
                            allLists = fresh,
                            requestedListHash = requestedListHash,
                            watchActiveDigest = servedDigestActive,
                            watchMetaDigest = servedDigestMeta,
                            watch = watch,
                        )
                    } else {
                        val (metaChanged, changedLists) = diffAgainstCache(
                            visible,
                            active,
                            latestPrefs.showCheckedOnWatch,
                        )
                        if (metaChanged || changedLists.isNotEmpty()) {
                            dispatcher.sendListsAndPreloadedItems(
                                visibleLists = visible,
                                activeList = active,
                                listsToStream = changedLists,
                                includeListMeta = metaChanged,
                                showChecked = latestPrefs.showCheckedOnWatch,
                                targetWatch = watch,
                            )
                            recordStreamedState(
                                visible,
                                active,
                                changedLists,
                                metaChanged,
                                latestPrefs.showCheckedOnWatch,
                            )
                        }
                    }
                }
                .onFailure { err ->
                    if (err is KeepAuthException) {
                        sendErrorToWatch(err, watch)
                    } else {
                        Log.w(TAG, "Delayed initial Keep sync failed", err)
                        if (cached.isEmpty()) {
                            sendErrorToWatch(err, watch)
                        }
                    }
                }
        }
    }

    private suspend fun deliverInitState(
        allLists: List<KeepChecklist>,
        requestedListHash: UInt?,
        watchActiveDigest: UInt,
        watchMetaDigest: UInt,
        watch: WatchIdentifier?,
    ) {
        var latestPrefs = repository.getWatchPreferences()
        val initialVisible = repository.getWatchVisibleLists(allLists)
        val active = repository.resolveActiveList(initialVisible, requestedListHash)
        if (active != null && latestPrefs.recentListIds.isEmpty()) {
            repository.recordListOpened(active.id)
            latestPrefs = repository.getWatchPreferences()
        }
        val visible = repository.getWatchVisibleLists(allLists)
        val showChecked = latestPrefs.showCheckedOnWatch

        val activeDigest = PebbleProtocol.computeActiveListDigest(active, showChecked)
        val metaDigest = PebbleProtocol.computeMetaDigest(visible)
        val activeNeedsStream = (active != null) && (watchActiveDigest == 0u || watchActiveDigest != activeDigest)
        val metaNeedsStream = (watchMetaDigest == 0u || watchMetaDigest != metaDigest)
        val secondaryLists = visible.filter { it.id != active?.id }
        val listsToStream = buildList {
            if (active != null && activeNeedsStream) add(active)
            addAll(secondaryLists)
        }

        if (!activeNeedsStream && !metaNeedsStream && secondaryLists.isEmpty()) {
            dispatcher.sendStatus(
                status = PebbleProtocol.STATUS_OK,
                message = if (active == null && visible.isEmpty()) "No lists found" else null,
                targetWatch = watch,
            )
        } else {
            dispatcher.sendListsAndPreloadedItems(
                visibleLists = visible,
                activeList = active,
                listsToStream = listsToStream,
                includeListMeta = metaNeedsStream,
                showChecked = showChecked,
                targetWatch = watch,
            )
        }
        recordStreamedState(
            visibleLists = visible,
            activeList = active,
            streamedLists = visible,
            includeListMeta = true,
            showChecked = showChecked,
        )
    }

    private suspend fun handleManualRefresh(
        requestedListHash: UInt?,
        watch: WatchIdentifier?,
    ) {
        dispatcher.sendStatus(PebbleProtocol.STATUS_SYNCING, "Syncing...", watch)

        repository.syncNow()
            .onSuccess { fresh ->
                var latestPrefs = repository.getWatchPreferences()
                val initialVisible = repository.getWatchVisibleLists(fresh)
                val active = repository.resolveActiveList(initialVisible, requestedListHash)
                if (active != null && latestPrefs.recentListIds.isEmpty()) {
                    repository.recordListOpened(active.id)
                    latestPrefs = repository.getWatchPreferences()
                }
                val visible = repository.getWatchVisibleLists(fresh)
                dispatcher.sendListsAndPreloadedItems(
                    visibleLists = visible,
                    activeList = active,
                    listsToStream = visible,
                    includeListMeta = true,
                    showChecked = latestPrefs.showCheckedOnWatch,
                    targetWatch = watch,
                )
                recordStreamedState(visible, active, visible, includeListMeta = true, latestPrefs.showCheckedOnWatch)
            }
            .onFailure { err ->
                Log.w(TAG, "Keep manual refresh failed", err)
                sendErrorToWatch(err, watch)
            }
    }

    private suspend fun handleSilentRefresh(
        requestedListHash: UInt?,
        watch: WatchIdentifier?,
    ) {
        repository.syncNow(silent = true)
            .onSuccess { fresh ->
                val latestPrefs = repository.getWatchPreferences()
                val visible = repository.getWatchVisibleLists(fresh)
                val active = repository.resolveActiveList(visible, requestedListHash)
                val (metaChanged, changedLists) = diffAgainstCache(
                    visible,
                    active,
                    latestPrefs.showCheckedOnWatch,
                )
                if (metaChanged || changedLists.isNotEmpty()) {
                    dispatcher.sendListsAndPreloadedItems(
                        visibleLists = visible,
                        activeList = active,
                        listsToStream = changedLists,
                        includeListMeta = metaChanged,
                        showChecked = latestPrefs.showCheckedOnWatch,
                        targetWatch = watch,
                    )
                    recordStreamedState(visible, active, changedLists, metaChanged, latestPrefs.showCheckedOnWatch)
                }
            }
            .onFailure { err ->
                if (err is KeepAuthException) {
                    Log.w(TAG, "Silent sync auth expired", err)
                    sendErrorToWatch(err, watch)
                } else {
                    Log.d(TAG, "Silent Keep sync failed cleanly: ${err.message}")
                }
            }
    }

    private suspend fun diffAgainstCache(
        visibleLists: List<KeepChecklist>,
        activeList: KeepChecklist?,
        showChecked: Boolean,
    ): Pair<Boolean, List<KeepChecklist>> = stateMutex.withLock {
        val metaFp = computeMetaFingerprint(visibleLists)
        val metaChanged = metaFp != lastSentMetaFingerprint
        val changedLists = mutableListOf<KeepChecklist>()
        for (list in visibleLists) {
            val defaultCap = if (list.id == activeList?.id) {
                PebbleProtocol.MAX_ITEMS
            } else {
                WatchSyncDispatcher.MAX_PRELOAD_ITEMS_PER_LIST
            }
            val cap = if (list.id == activeList?.id) {
                PebbleProtocol.MAX_ITEMS
            } else {
                cachedListItemCaps[list.id] ?: defaultCap
            }
            val fp = computeListItemsFingerprint(list, showChecked, cap)
            if (cachedListFingerprints[list.id] != fp) {
                changedLists.add(list)
            }
        }
        metaChanged to changedLists
    }

    private suspend fun recordStreamedState(
        visibleLists: List<KeepChecklist>,
        activeList: KeepChecklist?,
        streamedLists: List<KeepChecklist>,
        includeListMeta: Boolean,
        showChecked: Boolean,
    ) = stateMutex.withLock {
        if (includeListMeta) {
            lastSentMetaFingerprint = computeMetaFingerprint(visibleLists)
        }
        for (list in streamedLists) {
            val cap = if (list.id == activeList?.id) {
                PebbleProtocol.MAX_ITEMS
            } else {
                WatchSyncDispatcher.MAX_PRELOAD_ITEMS_PER_LIST
            }
            cachedListFingerprints[list.id] = computeListItemsFingerprint(list, showChecked, cap)
            cachedListItemCaps[list.id] = cap
        }
    }

    private fun computeMetaFingerprint(visibleLists: List<KeepChecklist>): String = buildString {
        visibleLists.take(PebbleProtocol.MAX_LISTS).forEach { list ->
            append(list.id).append(':').append(list.displayTitle).append(':')
            append(list.color.protocolId).append(':').append(list.uncheckedItems.size).append(';')
        }
    }

    private fun computeListItemsFingerprint(
        list: KeepChecklist,
        showChecked: Boolean,
        maxItems: Int,
    ): String = buildString {
        append(list.id).append(':').append(list.displayTitle).append(':')
        append(list.color.protocolId).append(':')
        list.orderedForWatch(includeChecked = showChecked)
            .take(maxItems.coerceAtLeast(0))
            .forEach { item ->
                append(item.id).append('=').append(item.checked).append(':').append(item.text).append(';')
            }
    }

    private suspend fun sendErrorToWatch(err: Throwable, watch: WatchIdentifier?) {
        val status = if (err is KeepAuthException) {
            PebbleProtocol.STATUS_AUTH_REQUIRED
        } else {
            PebbleProtocol.STATUS_ERROR
        }
        dispatcher.sendStatus(
            status = status,
            message = err.message ?: "Sync error",
            targetWatch = watch,
        )
    }

    companion object {
        private const val TAG = "WatchMessageProcessor"
        private const val INIT_SYNC_TIMEOUT_MS = 8000L
        private val PUNCTUATION_REGEX = Regex("\\p{P}")
        private val WHITESPACE_REGEX = Regex("\\s+")

        fun sanitizeVoiceText(raw: String): String = raw
            .replace('-', ' ')
            .replace('/', ' ')
            .replace(PUNCTUATION_REGEX, "")
            .replace(WHITESPACE_REGEX, " ")
            .trim()

        fun PebbleDictionary.getUInt(key: UInt): UInt? = when (val item = this[key]) {
            is PebbleDictionaryItem.UInt8 -> item.value.toUInt()
            is PebbleDictionaryItem.UInt16 -> item.value.toUInt()
            is PebbleDictionaryItem.UInt32 -> item.value
            is PebbleDictionaryItem.Int8 -> item.value.toUInt()
            is PebbleDictionaryItem.Int16 -> item.value.toUInt()
            is PebbleDictionaryItem.Int32 -> item.value.toUInt()
            else -> null
        }

        fun PebbleDictionary.getText(key: UInt): String? =
            (this[key] as? PebbleDictionaryItem.Text)?.value
    }
}
