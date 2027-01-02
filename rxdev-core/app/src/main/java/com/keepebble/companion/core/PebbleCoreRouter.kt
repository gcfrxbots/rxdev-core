package com.keepebble.companion.core

import android.util.Log
import io.rebble.pebblekit2.common.model.PebbleDictionary
import io.rebble.pebblekit2.common.model.WatchIdentifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Central concurrent AppMessage and lifecycle router for all watchapps managed by RxDev Pebble Core.
 * Routes events to each module by watchapp UUID in isolated coroutines so multiple watchapps can
 * communicate simultaneously without blocking one another.
 */
class PebbleCoreRouter(
    private val scope: CoroutineScope,
    private val onWatchSessionStarted: () -> Unit = {},
    private val onAllWatchSessionsEnded: () -> Unit = {},
) {
    private val registryLock = Any()
    private val modulesByUuid = ConcurrentHashMap<UUID, PebbleAppModule>()
    private val orderedIds = ArrayList<String>()
    private val latestSummaries = LinkedHashMap<String, PebbleModuleSummary>()

    private val _modulesFlow = MutableStateFlow<List<PebbleModuleSummary>>(emptyList())
    val modulesFlow: StateFlow<List<PebbleModuleSummary>> = _modulesFlow.asStateFlow()

    private val _activeWatchSessions = MutableStateFlow<Set<UUID>>(emptySet())
    val activeWatchSessions: StateFlow<Set<UUID>> = _activeWatchSessions.asStateFlow()

    fun registerModule(module: PebbleAppModule, showInDashboard: Boolean = true) {
        synchronized(registryLock) {
            modulesByUuid[module.watchappUuid] = module
            if (showInDashboard) {
                if (module.id !in orderedIds) {
                    orderedIds.add(module.id)
                }
                latestSummaries[module.id] = module.summaryFlow.value
                rebuildModulesSnapshotLocked()
            }
        }

        if (showInDashboard) {
            scope.launch {
                module.summaryFlow.collect { summary ->
                    synchronized(registryLock) {
                        latestSummaries[module.id] = summary
                        rebuildModulesSnapshotLocked()
                    }
                }
            }
        }
    }

    fun registerPlaceholder(summary: PebbleModuleSummary) {
        synchronized(registryLock) {
            if (summary.id !in orderedIds) {
                orderedIds.add(summary.id)
            }
            latestSummaries[summary.id] = summary
            rebuildModulesSnapshotLocked()
        }
    }

    fun isRegisteredWatchapp(watchappUuid: UUID): Boolean =
        modulesByUuid.containsKey(watchappUuid)

    fun registeredModules(): List<PebbleAppModule> =
        modulesByUuid.values.toList()

    fun onAppOpened(
        watchappUuid: UUID,
        watch: WatchIdentifier,
        acquireWakeLock: () -> (() -> Unit) = { {} },
    ) {
        val module = modulesByUuid[watchappUuid] ?: return
        if (!module.isReadyForWatch()) {
            Log.d(TAG, "Watchapp ${module.id} opened while paused or unconfigured")
            return
        }

        _activeWatchSessions.update { it + watchappUuid }
        onWatchSessionStarted()
        val releaseWakeLock = acquireWakeLock()
        scope.launch {
            try {
                module.onWatchAppOpened(watch)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e(TAG, "Error handling onWatchAppOpened for ${module.id}", t)
            } finally {
                releaseWakeLock()
            }
        }
    }

    fun onAppClosed(watchappUuid: UUID, watch: WatchIdentifier) {
        val module = modulesByUuid[watchappUuid] ?: return
        var anyRemaining = true
        _activeWatchSessions.update { current ->
            val next = current - watchappUuid
            anyRemaining = next.isNotEmpty()
            next
        }
        if (!anyRemaining) {
            onAllWatchSessionsEnded()
        }
        scope.launch {
            try {
                module.onWatchAppClosed(watch)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e(TAG, "Error handling onWatchAppClosed for ${module.id}", t)
            }
        }
    }

    fun onMessageReceived(
        watchappUuid: UUID,
        data: PebbleDictionary,
        watch: WatchIdentifier?,
        acquireWakeLock: () -> (() -> Unit) = { {} },
    ) {
        val module = modulesByUuid[watchappUuid] ?: return
        if (module.isReadyForWatch()) {
            onWatchSessionStarted()
        }

        val releaseWakeLock = acquireWakeLock()
        scope.launch {
            try {
                module.onWatchMessage(data, watch)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e(TAG, "Error routing watch message to ${module.id}", t)
            } finally {
                releaseWakeLock()
            }
        }
    }

    private fun rebuildModulesSnapshotLocked() {
        _modulesFlow.value = orderedIds.mapNotNull { latestSummaries[it] }
    }

    companion object {
        private const val TAG = "PebbleCoreRouter"
    }
}
