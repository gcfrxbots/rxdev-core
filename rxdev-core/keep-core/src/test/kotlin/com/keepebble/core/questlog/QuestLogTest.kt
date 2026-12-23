package com.keepebble.core.questlog

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuestLogTest {

    @Test
    fun `packQuestBatches and unpackQuestBatch round-trip chronologically`() {
        val q1 = QuestLogProtocol.QuestItem(
            id = "1",
            title = "Go to the grocery store",
            source = QuestLogProtocol.QuestSource.TODOIST,
            dueEpochMs = 2_000_000L,
            dueLabel = "In 20m",
            isActive = true,
            location = QuestLogProtocol.QuestLocation("Food Lion", 35.12, -78.90, isHome = false),
        )
        val q2 = QuestLogProtocol.QuestItem(
            id = "2",
            title = "Dentist Appointment",
            source = QuestLogProtocol.QuestSource.CALENDAR,
            dueEpochMs = 1_000_000L,
            dueLabel = "Overdue",
            isOverdue = true,
            isActive = false,
            location = QuestLogProtocol.QuestLocation("Home", 35.10, -78.91, isHome = true),
        )

        val sorted = QuestLogProtocol.sortChronological(listOf(q1, q2))
        assertEquals("2", sorted[0].id) // Overdue & earlier due comes first
        assertEquals("1", sorted[1].id)

        val chunks = QuestLogProtocol.packQuestBatches(sorted)
        assertEquals(1, chunks.size)
        val unpacked = QuestLogProtocol.unpackQuestBatch(chunks[0])
        assertEquals(2, unpacked.size)
        assertTrue(unpacked[0].isOverdue)
        assertEquals(QuestLogProtocol.QuestSource.CALENDAR, unpacked[0].source)
        assertEquals("Home", unpacked[0].location?.label)
        assertTrue(unpacked[0].location?.isHome == true)

        assertTrue(unpacked[1].isActive)
        assertEquals(QuestLogProtocol.QuestSource.TODOIST, unpacked[1].source)
        assertEquals("Food Lion", unpacked[1].location?.label)
    }

    @Test
    fun `QuestLocationMatcher learns similar quest patterns and resolves home chores`() {
        val pattern = QuestLocationMatcher.extractPatternKey("Go to the grocery store")
        assertEquals("grocery store", pattern)

        val learned = listOf(
            LearnedLocationRule(
                patternKey = pattern,
                label = "Food Lion",
                lat = 35.12,
                lon = -78.90,
                isHome = false,
                updatedAtMs = 1000L,
            ),
        )
        val home = QuestLogProtocol.QuestLocation("Home", 35.0, -78.0, isHome = true)

        val futureGrocery = QuestLogProtocol.QuestItem(
            id = "future_1",
            title = "Pick up milk at grocery store",
        )
        val resolvedGrocery = QuestLocationMatcher.resolveQuestLocation(futureGrocery, null, learned, home)
        assertNotNull(resolvedGrocery)
        assertEquals("Food Lion", resolvedGrocery?.label)

        val homeChore = QuestLogProtocol.QuestItem(
            id = "chore_1",
            title = "Take out the trash and clean dishes",
        )
        val resolvedHome = QuestLocationMatcher.resolveQuestLocation(homeChore, null, learned, home)
        assertNotNull(resolvedHome)
        assertEquals("Home", resolvedHome?.label)
        assertTrue(resolvedHome?.isHome == true)

        val unknownQuest = QuestLogProtocol.QuestItem(
            id = "other_1",
            title = "Meet Alex at bowling alley",
        )
        assertNull(QuestLocationMatcher.resolveQuestLocation(unknownQuest, null, learned, home))
    }

    @Test
    fun `TodoIntegrationsClient fetches Todoist, TickTick, and Google Tasks cleanly`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            // Todoist /tasks
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """[{"id":"t1","content":"Buy coffee","description":"Whole bean","due":{"date":"2026-12-20"}}]""",
                ),
            )
            // TickTick /project then /project/p1/data
            server.enqueue(MockResponse().setResponseCode(200).setBody("""[{"id":"p1","name":"Inbox"}]"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"tasks":[]}"""))
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"tasks":[{"id":"tt1","title":"Oil change","content":"Synthetic","status":0}]}""",
                ),
            )
            // Google Tasks /users/@me/lists then /lists/l1/tasks
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"items":[{"id":"l1"}]}"""))
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"items":[{"id":"gt1","title":"Return library book","status":"needsAction"}]}""",
                ),
            )

            val client = TodoIntegrationsClient(
                todoistBaseUrl = server.url("").toString().trimEnd('/'),
                ticktickBaseUrl = server.url("").toString().trimEnd('/'),
                googleTasksBaseUrl = server.url("").toString().trimEnd('/'),
            )

            val tod = client.fetchTodoistTasks("tok_1", nowMs = 1_797_700_000_000L)
            assertTrue(tod.isSuccess)
            assertEquals("Buy coffee", tod.getOrThrow().single().title)

            val tick = client.fetchTickTickTasks("tok_2", nowMs = 1_797_700_000_000L)
            assertTrue(tick.isSuccess)
            assertEquals("Oil change", tick.getOrThrow().single().title)

            val gt = client.fetchGoogleTasks("tok_3", nowMs = 1_797_700_000_000L)
            assertTrue(gt.isSuccess)
            assertEquals("Return library book", gt.getOrThrow().single().title)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `TodoIntegrationsClient throws GoogleTasksScopeException on 403 insufficient scopes`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse().setResponseCode(403).setBody(
                    """{"error":{"code":403,"message":"Request had insufficient authentication scopes.","status":"PERMISSION_DENIED","details":[{"reason":"ACCESS_TOKEN_SCOPE_INSUFFICIENT"}]}}""",
                ),
            )
            val client = TodoIntegrationsClient(
                googleTasksBaseUrl = server.url("").toString().trimEnd('/'),
            )
            val res = client.fetchGoogleTasks("keep_only_token")
            assertTrue(res.isFailure)
            assertTrue(res.exceptionOrNull() is GoogleTasksScopeException)
            assertTrue(res.exceptionOrNull()!!.message!!.contains("auth/tasks"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `TodoIntegrationsClient throws GoogleTasksAuthException on 401 expired token`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse().setResponseCode(401).setBody(
                    """{"error":{"code":401,"message":"Request had invalid authentication credentials.","status":"UNAUTHENTICATED"}}""",
                ),
            )
            val client = TodoIntegrationsClient(
                googleTasksBaseUrl = server.url("").toString().trimEnd('/'),
            )
            val res = client.fetchGoogleTasks("expired_token")
            assertTrue(res.isFailure)
            assertTrue(res.exceptionOrNull() is GoogleTasksAuthException)
            assertTrue(res.exceptionOrNull()!!.message!!.contains("expired", ignoreCase = true))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `TodoIntegrationsClient throws GoogleApiDisabledException with activationUrl on 403 SERVICE_DISABLED`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse().setResponseCode(403).setBody(
                    """{"error":{"code":403,"message":"Google Tasks API has not been used in project 574127010639 before or it is disabled. Enable it by visiting https://console.developers.google.com/apis/api/tasks.googleapis.com/overview?project=574127010639 then retry.","status":"PERMISSION_DENIED","details":[{"reason":"SERVICE_DISABLED"}]}}""",
                ),
            )
            val client = TodoIntegrationsClient(
                googleTasksBaseUrl = server.url("").toString().trimEnd('/'),
            )
            val res = client.fetchGoogleTasks("valid_tok")
            assertTrue(res.isFailure)
            val ex = res.exceptionOrNull() as GoogleApiDisabledException
            assertEquals("574127010639", ex.projectId)
            assertEquals(
                "https://console.developers.google.com/apis/api/tasks.googleapis.com/overview?project=574127010639",
                ex.activationUrl,
            )
        } finally {
            server.shutdown()
        }
    }
}
