package com.keepebble.core.obelisk

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ObeliskGeminiClientTest {
    private lateinit var server: MockWebServer

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @AfterEach
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `context selector prioritizes Amy texts and skips SMS on trivia`() {
        val snapshot = ObeliskContextSnapshot(
            nowFormatted = "2026-12-27 23:10",
            homeLabel = "Home",
            smsSnippets = listOf(
                "[Dec 27] Bob: See you Monday",
                "[Dec 27] Amy: Please take out the trash when you get home",
                "[Dec 27] Store: Order shipped",
            ),
            gmailSnippets = listOf("Amy — Trash reminder"),
            contactNames = listOf("Amy Smith", "Bob Jones"),
            keepListsSummary = listOf("Grocery: milk, eggs"),
            installedPebbleApps = listOf("Clairvoyance", "Music"),
        )

        val personal = ObeliskContextSelector.select(
            prompt = "What did Amy tell me to do when I get home?",
            history = emptyList(),
            snapshot = snapshot,
        )
        assertTrue(personal.includedPersonalContext)
        assertTrue(personal.smsSnippets.first().contains("Amy: Please take out the trash"))
        assertTrue(personal.gmailSnippets.isNotEmpty())
        assertTrue(personal.keepListsSummary.isEmpty())

        val trivia = ObeliskContextSelector.select(
            prompt = "Capital of France",
            history = emptyList(),
            snapshot = snapshot,
        )
        assertTrue(!trivia.includedPersonalContext)
        assertTrue(trivia.smsSnippets.isEmpty())
        assertTrue(trivia.gmailSnippets.isEmpty())
        assertTrue(trivia.installedPebbleApps.isEmpty())
    }

    @Test
    fun `weather query attaches weatherSummary and stays on watch without opening phone`() = runTest {
        val snapshot = ObeliskContextSnapshot(
            nowFormatted = "2026-12-28 09:45",
            homeLabel = "Home",
            weatherSummary = "48F Partly cloudy. High 54F / Low 39F, 20% precip",
            healthSummary = "last stress 32 (Low), resting HR 58 bpm",
        )
        val sel = ObeliskContextSelector.select("What's the weather?", emptyList(), snapshot)
        assertEquals(snapshot.weatherSummary, sel.weatherSummary)
        assertEquals(null, sel.healthSummary)

        val modelJson = """
            {
              "reply": "48F and partly cloudy. High 54, low 39, 20% chance of rain.",
              "phone_detail": "Detailed hourly forecast that is under 600 characters.",
              "open_url": null,
              "open_search": null,
              "open_image_search": null,
              "open_on_phone": false,
              "actions": [],
              "suggested_quest": null
            }
        """.trimIndent()
        val wrapped = """{"outputs":[{"text":${kotlinx.serialization.json.JsonPrimitive(modelJson)}}]}"""
        server.enqueue(MockResponse().setResponseCode(200).setBody(wrapped))

        val client = ObeliskGeminiClient(
            http = OkHttpClient(),
            interactionsUrl = server.url("/interactions").toString(),
            geminiBaseUrl = server.url("/generateContent").toString(),
        )
        val res = client.askObelisk("test-key", "What's the weather?", emptyList(), snapshot).getOrThrow()
        assertEquals(false, res.openOnPhone)
        assertTrue(res.watchReply.contains("48F"))
    }

    @Test
    fun `long recipe request opens on phone and moderate phone_detail without flag stays on watch`() {
        val client = ObeliskGeminiClient(
            http = OkHttpClient(),
            interactionsUrl = server.url("/interactions").toString(),
            geminiBaseUrl = server.url("/generateContent").toString(),
        )
        val recipe = client.parseResponse(
            """{"reply":"Opened Beef Wellington recipe on your phone.","open_on_phone":true,"phone_detail":"Ingredients and steps..."}""",
        )
        assertTrue(recipe.openOnPhone)

        val midDetail = "A".repeat(350)
        val concise = client.parseResponse(
            """{"reply":"Short watch answer.","phone_detail":"$midDetail"}""",
        )
        assertEquals(false, concise.openOnPhone)
    }

    @Test
    fun `askObelisk parses reply actions handoff and suggested quest`() = runTest {
        val modelJson = """
            {
              "reply": "**Amy** asked you to take out the trash when you get home.",
              "phone_detail": "Full text from Amy: Please take out the trash when you get home tonight.",
              "open_url": "https://example.com/details",
              "open_search": null,
              "open_image_search": null,
              "open_on_phone": true,
              "actions": [
                {"type": "SET_TIMER", "seconds": 600, "label": "Trash"},
                {"type": "ADD_CALENDAR_EVENT", "title": "Trash Night", "startIso": "2026-12-28T20:00", "durationMin": 15},
                {"type": "ADD_KEEP_ITEM", "listName": "Grocery", "itemText": "Trash bags"},
                {"type": "LAUNCH_PEBBLE_APP", "appName": "Clairvoyance"}
              ],
              "suggested_quest": {
                "title": "Take out the trash",
                "reason": "Amy asked by text",
                "dueLabel": "Tonight",
                "dueIso": "2026-12-27T23:30",
                "importance": 3,
                "kind": "HOME",
                "locationLabel": "Home"
              }
            }
        """.trimIndent()

        val wrappedBody = """
            {
              "outputs": [
                {
                  "text": ${kotlinx.serialization.json.JsonPrimitive(modelJson)}
                }
              ]
            }
        """.trimIndent()

        server.enqueue(MockResponse().setResponseCode(200).setBody(wrappedBody))

        val client = ObeliskGeminiClient(
            http = OkHttpClient(),
            interactionsUrl = server.url("/interactions").toString(),
            geminiBaseUrl = server.url("/generateContent").toString(),
        )

        val res = client.askObelisk(
            apiKey = "test-key",
            prompt = "What did Amy tell me to do when I get home?",
            history = listOf(ObeliskTurn("Hey", "Ready.")),
            context = ObeliskContextSnapshot(
                nowFormatted = "2026-12-27 23:10",
                homeLabel = "Home",
                smsSnippets = listOf("[Dec 27] Amy: Please take out the trash when you get home"),
                contactNames = listOf("Amy Smith"),
            ),
        )

        assertTrue(res.isSuccess)
        val out = res.getOrThrow()
        assertEquals("Amy asked you to take out the trash when you get home.", out.watchReply)
        assertTrue(out.openOnPhone)
        assertEquals("https://example.com/details", out.openUrl)
        assertEquals(4, out.actions.size)
        assertEquals("SET_TIMER", out.actions[0].type)
        assertEquals(600, out.actions[0].seconds)
        assertEquals("ADD_CALENDAR_EVENT", out.actions[1].type)
        assertEquals("ADD_KEEP_ITEM", out.actions[2].type)
        assertEquals("LAUNCH_PEBBLE_APP", out.actions[3].type)
        val q = out.suggestedQuest
        assertNotNull(q)
        assertEquals("Take out the trash", q.title)
        assertEquals("HOME", q.kind)
        assertEquals(3, q.importance)

        val req = server.takeRequest()
        assertEquals("test-key", req.getHeader("x-goog-api-key"))
        assertTrue(req.body.readUtf8().contains("Amy: Please take out the trash"))
    }
}
