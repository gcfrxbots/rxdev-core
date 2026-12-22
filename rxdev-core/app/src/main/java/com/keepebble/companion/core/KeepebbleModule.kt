package com.keepebble.companion.core

import com.keepebble.companion.data.KeepRepository
import com.keepebble.companion.data.KeepUiState
import com.keepebble.companion.pebble.WatchMessageProcessor
import com.keepebble.companion.pebble.WatchMessageProcessor.Companion.getUInt
import com.keepebble.core.protocol.PebbleProtocol
import io.rebble.pebblekit2.common.model.PebbleDictionary
import io.rebble.pebblekit2.common.model.WatchIdentifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.text.DateFormat
import java.util.Date
import java.util.UUID

/**
 * Keepebble watchapp module hosted inside RxDev Pebble Core.
 */
class KeepebbleModule(
    private val repository: KeepRepository,
    private val processor: WatchMessageProcessor,
    scope: CoroutineScope,
) : PebbleAppModule {

    override val id: String = MODULE_ID
    override val watchappUuid: UUID = PebbleProtocol.WATCHAPP_UUID

    override val summaryFlow: StateFlow<PebbleModuleSummary> = repository.uiState
        .map(::buildSummary)
        .stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = buildSummary(repository.uiState.value),
        )

    override fun isReadyForWatch(): Boolean =
        repository.isSignedIn() && repository.getWatchPreferences().keepebbleModuleEnabled

    override suspend fun onWatchAppOpened(watch: WatchIdentifier) {
        if (!isReadyForWatch()) return
        repository.syncNow(silent = true)
    }

    override suspend fun onWatchMessage(data: PebbleDictionary, watch: WatchIdentifier?) {
        if (!repository.getWatchPreferences().keepebbleModuleEnabled) return
        val msgType = data.getUInt(PebbleProtocol.KEY_MSG_TYPE)?.toUByte() ?: return
        processor.handleMessage(msgType, data, watch)
    }

    private fun buildSummary(state: KeepUiState): PebbleModuleSummary {
        val enabled = state.preferences.keepebbleModuleEnabled
        val (status, statusLabel) = when {
            !enabled -> ModuleStatus.PAUSED to "Paused"
            !state.signedIn -> ModuleStatus.SETUP_REQUIRED to "Setup Required"
            state.syncing -> ModuleStatus.SYNCING to "Syncing..."
            else -> ModuleStatus.ACTIVE to "Active"
        }

        val metric = when {
            !enabled -> "Watch routing paused in Core"
            !state.signedIn -> "Sign in with Google to enable Keep sync"
            state.preferences.lastSyncEpochMs > 0L -> {
                val syncedAt = DateFormat.getTimeInstance(DateFormat.SHORT)
                    .format(Date(state.preferences.lastSyncEpochMs))
                "${state.checklists.size} lists · Synced $syncedAt"
            }
            else -> "${state.checklists.size} Google Keep lists"
        }

        return PebbleModuleSummary(
            id = MODULE_ID,
            name = "Keepebble",
            subtitle = "Google Keep Checklists",
            watchappUuid = watchappUuid,
            status = status,
            statusLabel = statusLabel,
            detailMetric = metric,
            isEnabled = enabled,
            isPlaceholder = false,
        )
    }

    companion object {
        const val MODULE_ID = "keepebble"
    }
}
