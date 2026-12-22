package com.keepebble.companion.core

import io.rebble.pebblekit2.common.model.PebbleDictionary
import io.rebble.pebblekit2.common.model.PebbleDictionaryItem
import io.rebble.pebblekit2.common.model.WatchIdentifier
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class PebbleCoreRouterTest {

    private class FakeModule(
        override val id: String,
        override val watchappUuid: UUID,
        initialStatus: ModuleStatus = ModuleStatus.ACTIVE,
        private val gateMessage: CompletableDeferred<Unit>? = null,
    ) : PebbleAppModule {
        private val _summary = MutableStateFlow(
            PebbleModuleSummary(
                id = id,
                name = id,
                subtitle = "Test module",
                watchappUuid = watchappUuid,
                status = initialStatus,
                statusLabel = initialStatus.name,
            ),
        )
        override val summaryFlow: StateFlow<PebbleModuleSummary> = _summary.asStateFlow()

        var openedCount = 0
        var closedCount = 0
        val receivedPayloads = mutableListOf<PebbleDictionary>()

        fun emitStatus(status: ModuleStatus) {
            _summary.value = _summary.value.copy(status = status, statusLabel = status.name)
        }

        override fun isReadyForWatch(): Boolean = true

        override suspend fun onWatchAppOpened(watch: WatchIdentifier) {
            openedCount++
        }

        override suspend fun onWatchAppClosed(watch: WatchIdentifier) {
            closedCount++
        }

        override suspend fun onWatchMessage(data: PebbleDictionary, watch: WatchIdentifier?) {
            gateMessage?.await()
            receivedPayloads.add(data)
        }
    }

    @Test
    fun `routes multiple watchapps concurrently without blocking slow modules`() = runTest(UnconfinedTestDispatcher()) {
        val router = PebbleCoreRouter(scope = backgroundScope)
        val slowGate = CompletableDeferred<Unit>()
        val uuidSlow = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val uuidFast = UUID.fromString("22222222-2222-2222-2222-222222222222")

        val modSlow = FakeModule("slow", uuidSlow, gateMessage = slowGate)
        val modFast = FakeModule("fast", uuidFast)

        router.registerModule(modSlow)
        router.registerModule(modFast)
        router.registerPlaceholder(
            PebbleModuleSummary(
                id = "future_slot",
                name = "Upcoming App",
                subtitle = "Reserved",
                watchappUuid = null,
                status = ModuleStatus.COMING_SOON,
                statusLabel = "Open Slot",
                isEnabled = false,
                isPlaceholder = true,
            ),
        )

        val slowMsg: PebbleDictionary = mapOf(1u to PebbleDictionaryItem.UInt8(10u))
        val fastMsg: PebbleDictionary = mapOf(1u to PebbleDictionaryItem.UInt8(20u))

        // Slow module pauses inside its coroutine; fast module must still receive & process immediately.
        router.onMessageReceived(uuidSlow, slowMsg, null)
        router.onMessageReceived(uuidFast, fastMsg, null)

        assertEquals(1, modFast.receivedPayloads.size)
        assertEquals(0, modSlow.receivedPayloads.size)

        slowGate.complete(Unit)
        assertEquals(1, modSlow.receivedPayloads.size)

        assertEquals(3, router.modulesFlow.value.size)
        modFast.emitStatus(ModuleStatus.PAUSED)
        assertEquals(ModuleStatus.PAUSED, router.modulesFlow.value.first { it.id == "fast" }.status)
    }

    @Test
    fun `activeWatchSessions tracks concurrent open watchapps until all close`() = runTest(UnconfinedTestDispatcher()) {
        var sessionStarts = 0
        var allClosedCount = 0
        val router = PebbleCoreRouter(
            scope = backgroundScope,
            onWatchSessionStarted = { sessionStarts++ },
            onAllWatchSessionsEnded = { allClosedCount++ },
        )

        val uuidA = UUID.fromString("aaaa0000-0000-0000-0000-000000000001")
        val uuidB = UUID.fromString("bbbb0000-0000-0000-0000-000000000002")
        val modA = FakeModule("appA", uuidA)
        val modB = FakeModule("appB", uuidB)
        router.registerModule(modA)
        router.registerModule(modB)

        val watch = WatchIdentifier("00:11:22:33:44:55")
        router.onAppOpened(uuidA, watch)
        router.onAppOpened(uuidB, watch)

        assertEquals(setOf(uuidA, uuidB), router.activeWatchSessions.value)
        assertEquals(2, sessionStarts)
        assertEquals(0, allClosedCount)

        router.onAppClosed(uuidA, watch)
        assertEquals(setOf(uuidB), router.activeWatchSessions.value)
        assertEquals(0, allClosedCount)

        router.onAppClosed(uuidB, watch)
        assertTrue(router.activeWatchSessions.value.isEmpty())
        assertEquals(1, allClosedCount)
        assertFalse(router.isRegisteredWatchapp(UUID.fromString("99999999-9999-9999-9999-999999999999")))
    }
}
