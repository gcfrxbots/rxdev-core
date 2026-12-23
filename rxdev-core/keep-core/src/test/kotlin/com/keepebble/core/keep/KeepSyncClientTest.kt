package com.keepebble.core.keep

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class KeepSyncClientTest {
    private lateinit var server: MockWebServer
    private var tokenRefreshCount = 0

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start()
        tokenRefreshCount = 0
    }

    @AfterEach
    fun tearDown() {
        server.shutdown()
    }

    private fun newClient(): KeepSyncClient = KeepSyncClient(
        tokenProvider = object : KeepAccessTokenProvider {
            override suspend fun getAccessToken(forceRefresh: Boolean): String {
                if (forceRefresh) tokenRefreshCount++
                return "ya29.token.$tokenRefreshCount"
            }
        },
        baseUrl = server.url("/notes/v1/").toString(),
        httpClient = OkHttpClient(),
    )

    @Test
    fun `sync parses checklists, sorts items, excludes trashed and archived, and supports toggle and add`() = runTest {
        val initialResponse = """
            {
              "toVersion": "v100",
              "truncated": false,
              "nodes": [
                {
                  "id": "list-shopping",
                  "serverId": "srv-list-shopping",
                  "parentId": "root",
                  "kind": "notes#node",
                  "type": "LIST",
                  "title": "Shopping List",
                  "color": "YELLOW",
                  "isPinned": true,
                  "isArchived": false,
                  "sortValue": "5000000",
                  "baseVersion": "12",
                  "timestamps": {
                    "kind": "notes#timestamps",
                    "created": "2026-01-01T00:00:00.000Z",
                    "updated": "2026-01-02T00:00:00.000Z",
                    "trashed": "1970-01-01T00:00:00.000Z"
                  },
                  "roleInfo": [{"email": "partner@gmail.com", "role": "W"}]
                },
                {
                  "id": "item-milk",
                  "serverId": "srv-milk",
                  "parentId": "list-shopping",
                  "parentServerId": "srv-list-shopping",
                  "kind": "notes#node",
                  "type": "LIST_ITEM",
                  "text": "Milk",
                  "checked": false,
                  "sortValue": "200000",
                  "baseVersion": "3",
                  "timestamps": {
                    "kind": "notes#timestamps",
                    "created": "2026-01-01T00:00:00.000Z",
                    "updated": "2026-01-01T00:00:00.000Z"
                  }
                },
                {
                  "id": "item-eggs",
                  "serverId": "srv-eggs",
                  "parentId": "list-shopping",
                  "parentServerId": "srv-list-shopping",
                  "kind": "notes#node",
                  "type": "LIST_ITEM",
                  "text": "Eggs",
                  "checked": true,
                  "sortValue": "300000",
                  "baseVersion": "4",
                  "timestamps": {
                    "kind": "notes#timestamps",
                    "created": "2026-01-01T00:00:00.000Z",
                    "updated": "2026-01-01T00:00:00.000Z"
                  }
                },
                {
                  "id": "list-trashed",
                  "parentId": "root",
                  "kind": "notes#node",
                  "type": "LIST",
                  "title": "Old List",
                  "timestamps": {
                    "created": "2026-01-01T00:00:00.000Z",
                    "updated": "2026-01-01T00:00:00.000Z",
                    "trashed": "2026-02-01T00:00:00.000Z"
                  }
                }
              ]
            }
        """.trimIndent()

        server.enqueue(MockResponse().setResponseCode(200).setBody(initialResponse))

        val client = newClient()
        val lists = client.sync()
        assertEquals(1, lists.size)

        val shopping = lists.first()
        assertEquals("Shopping List", shopping.title)
        assertEquals(KeepColor.YELLOW, shopping.color)
        assertEquals(listOf("Milk"), shopping.uncheckedItems.map { it.text })
        assertEquals(listOf("Eggs"), shopping.checkedItems.map { it.text })
        assertEquals(listOf("Milk", "Eggs"), shopping.orderedForWatch(true).map { it.text })

        // Toggle Milk -> checked
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"toVersion":"v101","truncated":false,"nodes":[]}""",
            ),
        )
        val afterToggle = client.toggleItem("list-shopping", "item-milk", checked = true)
        assertNotNull(afterToggle)
        assertTrue(afterToggle.items.first { it.id == "item-milk" }.checked)

        val toggleReq = server.takeRequest() // initial sync
        assertEquals("OAuth ya29.token.0", toggleReq.getHeader("Authorization"))
        val toggleMutationReq = server.takeRequest()
        val togglePayload = Json.parseToJsonElement(toggleMutationReq.body.readUtf8()).jsonObject
        assertEquals("v100", togglePayload["targetVersion"]?.jsonPrimitive?.content)
        val mutatedNode = togglePayload["nodes"]!!.jsonArray.first().jsonObject
        assertEquals("item-milk", mutatedNode["id"]?.jsonPrimitive?.content)
        assertTrue(mutatedNode["checked"]!!.jsonPrimitive.boolean)
        assertEquals("3", mutatedNode["baseVersion"]?.jsonPrimitive?.content)

        // Add new item via dictation
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"toVersion":"v102","truncated":false,"nodes":[]}""",
            ),
        )
        val afterAdd = client.addItem("list-shopping", "Sourdough bread", NewItemPlacement.TOP)
        assertNotNull(afterAdd)
        assertTrue(afterAdd.uncheckedItems.any { it.text == "Sourdough bread" })

        val addMutationReq = server.takeRequest()
        val addPayload = Json.parseToJsonElement(addMutationReq.body.readUtf8()).jsonObject
        val sentNodes = addPayload["nodes"]!!.jsonArray
        assertEquals(2, sentNodes.size) // touched parent list + new item
        val parentSent = sentNodes[0].jsonObject
        assertTrue(parentSent.containsKey("roleInfo")) // preserves collaborator metadata!
        val newItemSent = sentNodes[1].jsonObject
        assertEquals("LIST_ITEM", newItemSent["type"]?.jsonPrimitive?.content)
        assertEquals("Sourdough bread", newItemSent["text"]?.jsonPrimitive?.content)
        assertFalse(newItemSent["checked"]!!.jsonPrimitive.boolean)
        assertEquals("srv-list-shopping", newItemSent["parentServerId"]?.jsonPrimitive?.content)
    }

    @Test
    fun `sync retries once after 401 token expiry`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(401).setBody("""{"error":{"code":401,"message":"Invalid Credentials"}}"""),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"toVersion":"v1","truncated":false,"nodes":[]}"""),
        )

        val client = newClient()
        val lists = client.sync()
        assertEquals(0, lists.size)
        assertEquals(1, tokenRefreshCount)
        assertEquals("OAuth ya29.token.0", server.takeRequest().getHeader("Authorization"))
        assertEquals("OAuth ya29.token.1", server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun `toggleItem rolls back local state when Keep request fails`() = runTest {
        val initialResponse = """
            {
              "toVersion": "v100",
              "truncated": false,
              "nodes": [
                {
                  "id": "list-shopping",
                  "serverId": "srv-list",
                  "parentId": "root",
                  "kind": "notes#node",
                  "type": "LIST",
                  "title": "Shopping List"
                },
                {
                  "id": "item-milk",
                  "serverId": "srv-milk",
                  "parentId": "list-shopping",
                  "parentServerId": "srv-list",
                  "kind": "notes#node",
                  "type": "LIST_ITEM",
                  "text": "Milk",
                  "checked": false,
                  "sortValue": "200000"
                }
              ]
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(initialResponse))
        server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":{"code":500,"message":"Server Error"}}"""))

        val client = newClient()
        client.sync()

        var failed = false
        try {
            client.toggleItem("list-shopping", "item-milk", checked = true)
        } catch (_: KeepApiException) {
            failed = true
        }
        assertTrue(failed)

        val cachedItem = client.getCachedChecklists().first().items.first { it.id == "item-milk" }
        assertFalse(cachedItem.checked)
    }

    @Test
    fun `KeepColor maps classic Material 3 dark blue and background themes`() {
        assertEquals(KeepColor.DEFAULT, KeepColor.fromWire("WHITE"))
        assertEquals(KeepColor.RED, KeepColor.fromWire("CORAL"))
        assertEquals(KeepColor.ORANGE, KeepColor.fromWire("PEACH"))
        assertEquals(KeepColor.YELLOW, KeepColor.fromWire("SAND"))
        assertEquals(KeepColor.GREEN, KeepColor.fromWire("MINT"))
        assertEquals(KeepColor.TEAL, KeepColor.fromWire("SAGE"))
        assertEquals(KeepColor.BLUE, KeepColor.fromWire("FOG"))
        assertEquals(KeepColor.CERULEAN, KeepColor.fromWire("DARK_BLUE"))
        assertEquals(KeepColor.CERULEAN, KeepColor.fromWire("STORM"))
        assertEquals(KeepColor.PURPLE, KeepColor.fromWire("DUSK"))
        assertEquals(KeepColor.PINK, KeepColor.fromWire("BLOSSOM"))
        assertEquals(KeepColor.BROWN, KeepColor.fromWire("CLAY"))
        assertEquals(KeepColor.GRAY, KeepColor.fromWire("CHALK"))

        val bgNode = Json.parseToJsonElement(
            """{"id":"n1","background":{"name":"GROCERY"}}""",
        ).jsonObject
        assertEquals(KeepColor.GREEN, KeepColor.fromNode(bgNode))
    }
}
