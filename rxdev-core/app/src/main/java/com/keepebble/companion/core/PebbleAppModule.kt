package com.keepebble.companion.core

import io.rebble.pebblekit2.common.model.PebbleDictionary
import io.rebble.pebblekit2.common.model.WatchIdentifier
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

enum class ModuleStatus {
    ACTIVE,
    SETUP_REQUIRED,
    SYNCING,
    PAUSED,
    COMING_SOON,
}

data class PebbleModuleSummary(
    val id: String,
    val name: String,
    val subtitle: String,
    val watchappUuid: UUID?,
    val status: ModuleStatus,
    val statusLabel: String,
    val detailMetric: String? = null,
    val isEnabled: Boolean = true,
    val isPlaceholder: Boolean = false,
)

/**
 * Contract for any RxDev Pebble companion app module hosted inside RxDev Pebble Core.
 * Each module owns a distinct watchapp UUID and runs concurrently inside the shared Core router.
 */
interface PebbleAppModule {
    val id: String
    val watchappUuid: UUID
    val summaryFlow: StateFlow<PebbleModuleSummary>

    fun isReadyForWatch(): Boolean
    suspend fun onWatchAppOpened(watch: WatchIdentifier)
    suspend fun onWatchAppClosed(watch: WatchIdentifier) {}
    suspend fun onWatchMessage(data: PebbleDictionary, watch: WatchIdentifier?)
}
