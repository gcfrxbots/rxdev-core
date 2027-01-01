package com.keepebble.companion.data

import com.keepebble.core.auth.GpsOAuthClient
import com.keepebble.core.auth.KeepAuthException
import com.keepebble.core.keep.KeepAccessTokenProvider
import com.keepebble.core.keep.KeepChecklist
import com.keepebble.core.keep.KeepStateSnapshot
import com.keepebble.core.keep.KeepSyncClient
import com.keepebble.core.keep.NewItemPlacement
import com.keepebble.core.protocol.PebbleProtocol
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class KeepUiState(
    val signedIn: Boolean = false,
    val email: String? = null,
    val syncing: Boolean = false,
    val checklists: List<KeepChecklist> = emptyList(),
    val preferences: WatchPreferences = WatchPreferences(),
    val lastError: String? = null,
)

class KeepRepository(
    private val store: CredentialStore,
    private val oauthClient: GpsOAuthClient = GpsOAuthClient(),
    externalScope: CoroutineScope? = null,
    private val onAuthStateChanged: (Boolean) -> Unit = {},
) : KeepAccessTokenProvider {

    private val scope = externalScope ?: CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tokenMutex = Mutex()
    private val syncMutex = Mutex()
    private val coalescingMutex = Mutex()
    private val snapshotSaveMutex = Mutex()
    private var inFlightSync: CompletableDeferred<Result<List<KeepChecklist>>>? = null
    private var inFlightSyncIsFull: Boolean = false
    @Volatile
    private var lastSnapshotSaveJob: Job? = null
    private var cachedAccessToken: String? = null
    private var cachedTokenExpirySec: Long? = null

    private val syncClient = KeepSyncClient(tokenProvider = this)

    private val _uiState = MutableStateFlow(
        KeepUiState(
            signedIn = store.getCredentials() != null,
            email = store.getCredentials()?.email,
            preferences = store.getWatchPreferences(),
        ),
    )
    val uiState: StateFlow<KeepUiState> = _uiState.asStateFlow()

    private val snapshotLoaded: Deferred<Unit> = scope.async {
        store.loadSnapshot()?.let { snapshot ->
            syncClient.loadSnapshot(snapshot)
            val cached = syncClient.getCachedChecklists()
            _uiState.update { it.copy(checklists = cached) }
        }
    }

    private suspend fun ensureSnapshotLoaded() {
        runCatching { snapshotLoaded.await() }
    }

    fun isSignedIn(): Boolean = store.getCredentials() != null

    override suspend fun getAccessToken(forceRefresh: Boolean): String = tokenMutex.withLock {
        val nowSec = System.currentTimeMillis() / 1000L
        if (!forceRefresh && cachedAccessToken == null) {
            store.getCachedAccessToken()?.let { (token, expiry) ->
                cachedAccessToken = token
                cachedTokenExpirySec = expiry
            }
        }
        val validCached = cachedAccessToken
        val expiry = cachedTokenExpirySec
        if (!forceRefresh && validCached != null && (expiry == null || nowSec < expiry - 120)) {
            return validCached
        }

        val creds = store.getCredentials()
            ?: throw KeepAuthException("NOT_SIGNED_IN", "Please sign in inside Keepebble")

        val result = oauthClient.performKeepOAuth(
            email = creds.email,
            masterToken = creds.masterToken,
            androidId = creds.androidId,
        )
        cachedAccessToken = result.authToken
        cachedTokenExpirySec = result.expiresAtEpochSec
        store.saveCachedAccessToken(result.authToken, result.expiresAtEpochSec)
        result.authToken
    }

    fun reportSignInError(message: String) {
        _uiState.update { it.copy(syncing = false, lastError = message) }
    }

    suspend fun signInWithOAuthCookie(email: String, oauthCookieToken: String): Result<List<KeepChecklist>> {
        _uiState.update { it.copy(syncing = true, lastError = null) }
        return runCatching {
            val androidId = store.getOrCreateAndroidId()
            val master = oauthClient.exchangeToken(
                email = email.trim(),
                oauthCookieToken = oauthCookieToken.trim(),
                androidId = androidId,
            )
            val resolvedEmail = master.email.trim()
            if (resolvedEmail.isEmpty()) {
                throw KeepAuthException(
                    errorCode = "MissingEmail",
                    detail = "Could not detect your Google email. Enter your email under Keepebble and try again.",
                )
            }
            store.saveCredentials(resolvedEmail, master.masterToken)
            invalidateCachedAccessToken()
            val lists = performSyncInternal(forceFull = true)
            _uiState.update {
                it.copy(
                    signedIn = true,
                    email = resolvedEmail,
                    syncing = false,
                    checklists = lists,
                    preferences = store.getWatchPreferences(),
                    lastError = null,
                )
            }
            onAuthStateChanged(true)
            lists
        }.onFailure { err ->
            _uiState.update { it.copy(syncing = false, lastError = err.message ?: "Sign-in failed") }
        }
    }

    suspend fun signInWithMasterToken(email: String, masterToken: String): Result<List<KeepChecklist>> {
        _uiState.update { it.copy(syncing = true, lastError = null) }
        return runCatching {
            val androidId = store.getOrCreateAndroidId()
            // Validate credentials immediately before persisting
            val tokenRes = oauthClient.performKeepOAuth(
                email = email.trim(),
                masterToken = masterToken.trim(),
                androidId = androidId,
            )
            store.saveCredentials(email.trim(), masterToken.trim())
            tokenMutex.withLock {
                cachedAccessToken = tokenRes.authToken
                cachedTokenExpirySec = tokenRes.expiresAtEpochSec
            }
            store.saveCachedAccessToken(tokenRes.authToken, tokenRes.expiresAtEpochSec)
            val lists = performSyncInternal(forceFull = true)
            _uiState.update {
                it.copy(
                    signedIn = true,
                    email = email.trim(),
                    syncing = false,
                    checklists = lists,
                    preferences = store.getWatchPreferences(),
                    lastError = null,
                )
            }
            onAuthStateChanged(true)
            lists
        }.onFailure { err ->
            _uiState.update { it.copy(syncing = false, lastError = err.message ?: "Auth failed") }
        }
    }

    suspend fun signOut() {
        ensureSnapshotLoaded()
        invalidateCachedAccessToken()
        store.clearCredentials()
        syncClient.clear()
        _uiState.update {
            KeepUiState(
                signedIn = false,
                email = null,
                syncing = false,
                checklists = emptyList(),
                preferences = store.getWatchPreferences(),
                lastError = null,
            )
        }
        onAuthStateChanged(false)
    }

    suspend fun syncNowAsync(
        forceFull: Boolean = false,
        silent: Boolean = false,
    ): Deferred<Result<List<KeepChecklist>>> {
        if (!isSignedIn()) {
            return CompletableDeferred(
                Result.failure(KeepAuthException("NOT_SIGNED_IN", "Not signed in")),
            )
        }
        if (!silent) {
            _uiState.update { it.copy(syncing = true, lastError = null) }
        }

        var created: CompletableDeferred<Result<List<KeepChecklist>>>? = null
        val target = coalescingMutex.withLock {
            val current = inFlightSync
            if (current != null && !current.isCompleted && (!forceFull || inFlightSyncIsFull)) {
                current
            } else {
                CompletableDeferred<Result<List<KeepChecklist>>>().also { fresh ->
                    inFlightSync = fresh
                    inFlightSyncIsFull = forceFull
                    created = fresh
                }
            }
        }

        val ownedDeferred = created
        if (ownedDeferred == null) {
            if (!silent) {
                scope.launch {
                    val joinedRes = runCatching { target.await() }
                        .getOrElse { Result.failure(it) }
                    joinedRes.onSuccess {
                        _uiState.update { it.copy(syncing = false) }
                    }.onFailure { err ->
                        _uiState.update { it.copy(syncing = false, lastError = err.message ?: "Sync failed") }
                    }
                }
            }
            return target
        }

        scope.launch {
            var res: Result<List<KeepChecklist>> = Result.failure(IllegalStateException("Sync cancelled"))
            try {
                ensureSnapshotLoaded()
                res = runCatching {
                    syncMutex.withLock {
                        performSyncInternal(forceFull = forceFull)
                    }
                }
                res.onSuccess { lists ->
                    _uiState.update {
                        it.copy(
                            syncing = if (silent) it.syncing else false,
                            checklists = lists,
                            preferences = store.getWatchPreferences(),
                            lastError = if (silent) it.lastError else null,
                        )
                    }
                }.onFailure { err ->
                    if (!silent) {
                        _uiState.update {
                            it.copy(syncing = false, lastError = err.message ?: "Sync failed")
                        }
                    }
                }
            } finally {
                coalescingMutex.withLock {
                    if (inFlightSync === ownedDeferred) {
                        inFlightSync = null
                        inFlightSyncIsFull = false
                    }
                }
                ownedDeferred.complete(res)
            }
        }
        return ownedDeferred
    }

    suspend fun syncNow(
        forceFull: Boolean = false,
        silent: Boolean = false,
    ): Result<List<KeepChecklist>> = syncNowAsync(forceFull = forceFull, silent = silent).await()

    suspend fun flushPendingSnapshotSave() {
        lastSnapshotSaveJob?.join()
    }

    private fun scheduleSnapshotSave(snapshot: KeepStateSnapshot) {
        lastSnapshotSaveJob = scope.launch(Dispatchers.IO) {
            snapshotSaveMutex.withLock {
                store.saveSnapshot(snapshot)
            }
        }
    }

    suspend fun getCachedChecklists(): List<KeepChecklist> {
        ensureSnapshotLoaded()
        val cached = syncClient.getCachedChecklists()
        if (cached.isNotEmpty()) return cached
        return _uiState.value.checklists
    }

    fun getWatchVisibleLists(allLists: List<KeepChecklist>): List<KeepChecklist> {
        val prefs = store.getWatchPreferences()
        val filtered = if (prefs.enabledListIds.isEmpty()) {
            allLists
        } else {
            val subset = allLists.filter { it.id in prefs.enabledListIds }
            subset.ifEmpty { allLists }
        }
        val orderIds = prefs.recentListIds.ifEmpty {
            listOfNotNull(prefs.defaultListId)
        }
        if (orderIds.isEmpty()) {
            return filtered.take(PebbleProtocol.MAX_LISTS)
        }
        val byId = filtered.associateBy { it.id }
        val ordered = mutableListOf<KeepChecklist>()
        val seen = HashSet<String>()
        for (id in orderIds) {
            val list = byId[id]
            if (list != null && seen.add(id)) {
                ordered.add(list)
            }
        }
        for (list in filtered) {
            if (seen.add(list.id)) {
                ordered.add(list)
            }
        }
        return ordered.take(PebbleProtocol.MAX_LISTS)
    }

    fun resolveActiveList(
        visibleLists: List<KeepChecklist>,
        requestedHash: UInt?,
    ): KeepChecklist? {
        if (visibleLists.isEmpty()) return null
        if (requestedHash != null && requestedHash != 0u) {
            visibleLists.firstOrNull { it.idHash == requestedHash }?.let { return it }
        }
        val prefs = store.getWatchPreferences()
        return KeepSyncClient.findDefaultChecklist(
            lists = visibleLists,
            preferredListId = prefs.defaultListId,
            defaultTitle = "Shopping List",
        )
    }

    suspend fun toggleItemByHash(
        listHash: UInt,
        itemHash: UInt,
        checked: Boolean,
    ): Result<KeepChecklist?> = runCatching {
        ensureSnapshotLoaded()
        syncMutex.withLock {
            val lists = getCachedChecklists()
            val list = resolveActiveList(lists, listHash)
                ?: throw IllegalStateException("List not found")
            val item = list.items.firstOrNull { it.idHash == itemHash }
                ?: throw IllegalStateException("Item not found in ${list.displayTitle}")

            val updated = syncClient.toggleItem(list.id, item.id, checked)
            persistSnapshotAndRefreshUi()
            updated
        }
    }

    suspend fun toggleItemById(listId: String, itemId: String, checked: Boolean): Result<KeepChecklist?> =
        runCatching {
            ensureSnapshotLoaded()
            syncMutex.withLock {
                val updated = syncClient.toggleItem(listId, itemId, checked)
                persistSnapshotAndRefreshUi()
                updated
            }
        }

    suspend fun addItemByListHash(listHash: UInt, text: String): Result<KeepChecklist?> = runCatching {
        ensureSnapshotLoaded()
        syncMutex.withLock {
            val lists = getCachedChecklists()
            val list = resolveActiveList(lists, listHash)
                ?: throw IllegalStateException("List not found")
            val placement = store.getWatchPreferences().newItemPlacement
            val updated = syncClient.addItem(list.id, text, placement)
            persistSnapshotAndRefreshUi()
            updated
        }
    }

    suspend fun addItemById(listId: String, text: String): Result<KeepChecklist?> = runCatching {
        ensureSnapshotLoaded()
        syncMutex.withLock {
            val placement = store.getWatchPreferences().newItemPlacement
            val updated = syncClient.addItem(listId, text, placement)
            persistSnapshotAndRefreshUi()
            updated
        }
    }

    fun recordListOpened(listId: String) {
        val updated = store.updateWatchPreferences { prefs ->
            val nextRecent = (listOf(listId) + prefs.recentListIds.filterNot { it == listId })
                .take(PebbleProtocol.MAX_LISTS)
            prefs.copy(
                defaultListId = listId,
                recentListIds = nextRecent,
            )
        }
        _uiState.update { it.copy(preferences = updated) }
    }

    fun setDefaultList(listId: String) {
        recordListOpened(listId)
    }

    fun toggleListEnabledOnWatch(listId: String, allListIds: List<String>) {
        val updated = store.updateWatchPreferences { prefs ->
            val current = if (prefs.enabledListIds.isEmpty()) allListIds.toSet() else prefs.enabledListIds
            val next = if (listId in current) {
                if (current.size <= 1) current else current - listId
            } else {
                current + listId
            }
            prefs.copy(enabledListIds = next)
        }
        _uiState.update { it.copy(preferences = updated) }
    }

    fun setShowCheckedOnWatch(show: Boolean) {
        val updated = store.updateWatchPreferences { it.copy(showCheckedOnWatch = show) }
        _uiState.update { it.copy(preferences = updated) }
    }

    fun setNewItemPlacement(placement: NewItemPlacement) {
        val updated = store.updateWatchPreferences { it.copy(newItemPlacement = placement) }
        _uiState.update { it.copy(preferences = updated) }
    }

    fun setKeepAliveServiceEnabled(enabled: Boolean) {
        val updated = store.updateWatchPreferences { it.copy(keepAliveServiceEnabled = enabled) }
        _uiState.update { it.copy(preferences = updated) }
    }

    fun setSyncIntervalSeconds(seconds: Int) {
        val normalized = when {
            seconds <= 0 -> 0
            seconds <= 15 -> 15
            seconds <= 30 -> 30
            else -> 60
        }
        val updated = store.updateWatchPreferences { it.copy(syncIntervalSeconds = normalized) }
        _uiState.update { it.copy(preferences = updated) }
    }

    fun setKittyChanceBps(bps: Int) {
        val normalized = bps.coerceIn(0, 10000)
        val updated = store.updateWatchPreferences { it.copy(kittyChanceBps = normalized) }
        _uiState.update { it.copy(preferences = updated) }
    }

    fun setScrollSpeedPct(pct: Int) {
        val normalized = pct.coerceIn(
            PebbleProtocol.MIN_SCROLL_SPEED_PCT,
            PebbleProtocol.MAX_SCROLL_SPEED_PCT,
        )
        val updated = store.updateWatchPreferences { it.copy(scrollSpeedPct = normalized) }
        _uiState.update { it.copy(preferences = updated) }
    }

    fun setKeepebbleModuleEnabled(enabled: Boolean) {
        val updated = store.updateWatchPreferences { it.copy(keepebbleModuleEnabled = enabled) }
        _uiState.update { it.copy(preferences = updated) }
    }

    fun getWatchPreferences(): WatchPreferences = store.getWatchPreferences()

    private suspend fun performSyncInternal(forceFull: Boolean): List<KeepChecklist> {
        val lists = syncClient.sync(resync = forceFull)
        scheduleSnapshotSave(syncClient.exportSnapshot())
        store.updateWatchPreferences { prefs ->
            val autoDefault = prefs.defaultListId
                ?: KeepSyncClient.findDefaultChecklist(lists, null, "Shopping List")?.id
            prefs.copy(
                defaultListId = autoDefault,
                lastSyncEpochMs = System.currentTimeMillis(),
            )
        }
        return lists
    }

    private suspend fun persistSnapshotAndRefreshUi() {
        scheduleSnapshotSave(syncClient.exportSnapshot())
        val refreshed = syncClient.getCachedChecklists()
        val prefs = store.updateWatchPreferences { it.copy(lastSyncEpochMs = System.currentTimeMillis()) }
        _uiState.update {
            it.copy(checklists = refreshed, preferences = prefs, lastError = null)
        }
    }

    private suspend fun invalidateCachedAccessToken() {
        tokenMutex.withLock {
            cachedAccessToken = null
            cachedTokenExpirySec = null
        }
        store.clearCachedAccessToken()
    }
}
