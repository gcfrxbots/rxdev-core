package com.keepebble.core.keep

import com.keepebble.core.auth.KeepAuthException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.security.SecureRandom
import java.time.Instant
import java.util.concurrent.TimeUnit

interface KeepAccessTokenProvider {
    suspend fun getAccessToken(forceRefresh: Boolean = false): String
}

class KeepApiException(
    val code: Int,
    message: String,
) : Exception("Keep API error ($code): $message")

/**
 * Clean Kotlin port of kiwiz/gkeepapi's checklist sync and mutation engine.
 *
 * Preserves full server JSON nodes so shared lists (collaborators, labels, annotations)
 * are never stripped when toggling checkboxes or adding new checklist items.
 */
class KeepSyncClient(
    private val tokenProvider: KeepAccessTokenProvider,
    private val baseUrl: String = KEEP_API_URL,
    private val httpClient: OkHttpClient = defaultHttpClient(),
) {
    private val mutex = Mutex()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val random = SecureRandom()
    private val sessionId = generateSessionId()

    private var toVersion: String? = null
    private val rawNodes = LinkedHashMap<String, JsonObject>()

    suspend fun loadSnapshot(snapshot: KeepStateSnapshot) = mutex.withLock {
        toVersion = snapshot.toVersion
        rawNodes.clear()
        rawNodes.putAll(snapshot.rawNodes)
    }

    suspend fun exportSnapshot(): KeepStateSnapshot = mutex.withLock {
        KeepStateSnapshot(
            toVersion = toVersion,
            rawNodes = LinkedHashMap(rawNodes),
        )
    }

    suspend fun clear() = mutex.withLock {
        toVersion = null
        rawNodes.clear()
    }

    /**
     * Synchronizes local state with Google Keep. Loops while responses are truncated
     * and recovers automatically if Google requests forceFullResync.
     */
    suspend fun sync(resync: Boolean = false): List<KeepChecklist> = mutex.withLock {
        if (resync) {
            toVersion = null
            rawNodes.clear()
        }
        syncLocked(outgoingNodes = emptyList())
        buildChecklistsLocked(includeArchived = false)
    }

    /**
     * Returns checklists from the current cached node tree without hitting the network.
     */
    suspend fun getCachedChecklists(includeArchived: Boolean = false): List<KeepChecklist> =
        mutex.withLock {
            buildChecklistsLocked(includeArchived = includeArchived)
        }

    /**
     * Toggles an item's checked state and pushes the mutation to Google Keep immediately.
     */
    suspend fun toggleItem(listId: String, itemId: String, checked: Boolean): KeepChecklist? =
        mutex.withLock {
            val existingItem = rawNodes[itemId]
                ?: throw IllegalArgumentException("Checklist item not found: $itemId")
            val now = KeepTimestamp.formatUtc(Instant.now())

            val updatedItem = patchNode(existingItem) { map ->
                map["checked"] = JsonPrimitive(checked)
                map["timestamps"] = patchTimestamps(existingItem["timestamps"]?.jsonObject, now, edited = true)
            }

            rawNodes[itemId] = updatedItem
            try {
                syncLocked(outgoingNodes = listOf(updatedItem))
            } catch (t: Throwable) {
                rawNodes[itemId] = existingItem
                throw t
            }
            buildChecklistsLocked(includeArchived = true).firstOrNull { it.id == listId }
        }

    /**
     * Adds a new checklist item (e.g. from Pebble voice dictation) to the target Keep list
     * and syncs it immediately.
     */
    suspend fun addItem(
        listId: String,
        text: String,
        placement: NewItemPlacement = NewItemPlacement.TOP,
    ): KeepChecklist? = mutex.withLock {
        val cleanText = text.trim()
        require(cleanText.isNotEmpty()) { "Item text must not be blank" }

        val parentNode = rawNodes[listId]
            ?: throw IllegalArgumentException("Checklist not found: $listId")
        val parentServerId = parentNode["serverId"]?.jsonPrimitive?.contentOrNull

        val existingItems = buildChecklistsLocked(includeArchived = true)
            .firstOrNull { it.id == listId }
            ?.items
            .orEmpty()

        val sortValue = computeSortValue(existingItems, placement)
        val nowInstant = Instant.now()
        val now = KeepTimestamp.formatUtc(nowInstant)
        val newId = generateNodeId(nowInstant.toEpochMilli())

        val newItemNode = buildJsonObject {
            put("id", newId)
            put("kind", "notes#node")
            put("type", "LIST_ITEM")
            put("parentId", listId)
            if (parentServerId != null) {
                put("parentServerId", parentServerId)
            }
            put("sortValue", sortValue)
            put("text", cleanText)
            put("checked", false)
            put("timestamps", buildJsonObject {
                put("kind", "notes#timestamps")
                put("created", now)
                put("updated", now)
                put("userEdited", now)
            })
            put("nodeSettings", buildJsonObject {
                put("newListItemPlacement", "BOTTOM")
                put("graveyardState", "COLLAPSED")
                put("checkedListItemsPolicy", "GRAVEYARD")
            })
            put("annotationsGroup", buildJsonObject {
                put("kind", "notes#annotationsGroup")
            })
        }

        val touchedParent = patchNode(parentNode) { map ->
            map["timestamps"] = patchTimestamps(parentNode["timestamps"]?.jsonObject, now, edited = true)
        }

        rawNodes[newId] = newItemNode
        rawNodes[listId] = touchedParent

        try {
            syncLocked(outgoingNodes = listOf(touchedParent, newItemNode))
        } catch (t: Throwable) {
            rawNodes.remove(newId)
            rawNodes[listId] = parentNode
            throw t
        }
        buildChecklistsLocked(includeArchived = true).firstOrNull { it.id == listId }
    }

    private suspend fun syncLocked(outgoingNodes: List<JsonObject>) {
        var pendingOutgoing = outgoingNodes
        var fullResyncAttempted = false

        while (true) {
            val response = postChanges(
                targetVersion = toVersion,
                nodes = pendingOutgoing,
            )

            if (response["forceFullResync"]?.jsonPrimitive?.booleanOrNull == true) {
                if (fullResyncAttempted) {
                    throw KeepApiException(500, "Repeated forceFullResync from Google Keep")
                }
                fullResyncAttempted = true
                toVersion = null
                rawNodes.clear()
                // Re-send outgoing mutations on the clean resync if we had any.
                continue
            }

            // Once sent successfully, don't resend the same outgoing nodes on continuation pages.
            pendingOutgoing = emptyList()

            val responseNodes = response["nodes"]?.jsonArray
            if (responseNodes != null) {
                mergeNodesLocked(responseNodes)
            }

            response["toVersion"]?.jsonPrimitive?.contentOrNull?.let { version ->
                toVersion = version
            }

            val truncated = response["truncated"]?.jsonPrimitive?.booleanOrNull ?: false
            if (!truncated) {
                break
            }
        }
    }

    private fun mergeNodesLocked(nodes: JsonArray) {
        for (element in nodes) {
            val obj = element.jsonObject
            val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: continue
            val hasParent = obj.containsKey("parentId")
            if (!hasParent) {
                // Google Keep signals hard-deleted nodes by omitting parentId.
                rawNodes.remove(id)
            } else {
                rawNodes[id] = obj
            }
        }
    }

    private suspend fun postChanges(
        targetVersion: String?,
        nodes: List<JsonObject>,
    ): JsonObject = withContext<JsonObject>(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("nodes", JsonArray(nodes))
            put("clientTimestamp", KeepTimestamp.formatUtc(Instant.now()))
            put("requestHeader", buildJsonObject {
                put("clientSessionId", sessionId)
                put("clientPlatform", "ANDROID")
                put("clientVersion", buildJsonObject {
                    put("major", "9")
                    put("minor", "9")
                    put("build", "9")
                    put("revision", "9")
                })
                put("capabilities", buildJsonArray {
                    CAPABILITIES.forEach { cap ->
                        add(buildJsonObject { put("type", cap) })
                    }
                })
            })
            if (targetVersion != null) {
                put("targetVersion", targetVersion)
            }
        }

        val bodyString = json.encodeToString(JsonObject.serializer(), payload)
        var authRetries = 0
        var rateLimitRetries = 0
        var ioRetries = 0
        var backoffMs = 1500L

        while (true) {
            val accessToken = tokenProvider.getAccessToken(forceRefresh = authRetries > 0)
            val request = Request.Builder()
                .url(baseUrl.trimEnd('/') + "/changes")
                .header("Authorization", "OAuth $accessToken")
                .header("User-Agent", USER_AGENT)
                .post(bodyString.toRequestBody(JSON_MEDIA_TYPE))
                .build()

            val (httpCode, responseBody) = try {
                httpClient.newCall(request).execute().use { res ->
                    res.code to res.body?.string().orEmpty()
                }
            } catch (ioe: IOException) {
                if (ioRetries < MAX_IO_RETRIES) {
                    ioRetries++
                    delay(600L)
                    continue
                }
                throw ioe
            }

            if (httpCode == 401 && authRetries < MAX_AUTH_RETRIES) {
                authRetries++
                continue
            }
            if (httpCode == 429 && rateLimitRetries < MAX_RATE_LIMIT_RETRIES) {
                rateLimitRetries++
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
                continue
            }

            val parsed = try {
                json.parseToJsonElement(responseBody).jsonObject
            } catch (e: Exception) {
                throw KeepApiException(httpCode, "Invalid JSON response: ${responseBody.take(180)}")
            }

            val errorObj = parsed["error"]?.jsonObject
            if (errorObj != null) {
                val errCode = errorObj["code"]?.jsonPrimitive?.intOrNull ?: httpCode
                val errMsg = errorObj["message"]?.jsonPrimitive?.contentOrNull ?: "Unknown error"
                if (errCode == 401 && authRetries < MAX_AUTH_RETRIES) {
                    authRetries++
                    continue
                }
                if (errCode == 429 && rateLimitRetries < MAX_RATE_LIMIT_RETRIES) {
                    rateLimitRetries++
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
                    continue
                }
                if (errCode == 401) {
                    throw KeepAuthException("UNAUTHORIZED", errMsg)
                }
                throw KeepApiException(errCode, errMsg)
            }

            if (httpCode !in 200..299) {
                throw KeepApiException(httpCode, responseBody.take(200))
            }

            return@withContext parsed
        }
        error("Unreachable")
    }

    private fun buildChecklistsLocked(includeArchived: Boolean): List<KeepChecklist> {
        val listNodes = mutableListOf<JsonObject>()
        val itemsByParent = LinkedHashMap<String, MutableList<KeepListItem>>()

        for (node in rawNodes.values) {
            val type = node["type"]?.jsonPrimitive?.contentOrNull ?: continue
            val timestamps = node["timestamps"]?.jsonObject
            val deleted = KeepTimestamp.isAfterEpoch(timestamps?.get("deleted")?.jsonPrimitive?.contentOrNull)
            val trashed = KeepTimestamp.isAfterEpoch(timestamps?.get("trashed")?.jsonPrimitive?.contentOrNull)

            when (type) {
                "LIST" -> {
                    val parentId = node["parentId"]?.jsonPrimitive?.contentOrNull
                    if (parentId == "root" && !deleted && !trashed) {
                        val archived = node["isArchived"]?.jsonPrimitive?.booleanOrNull ?: false
                        if (includeArchived || !archived) {
                            listNodes.add(node)
                        }
                    }
                }
                "LIST_ITEM" -> {
                    if (!deleted && !trashed) {
                        val id = node["id"]?.jsonPrimitive?.contentOrNull ?: continue
                        val parentId = node["parentId"]?.jsonPrimitive?.contentOrNull ?: continue
                        val text = node["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        // Skip completely empty placeholder items Keep sometimes creates
                        if (text.isBlank()) continue
                        val item = KeepListItem(
                            id = id,
                            serverId = node["serverId"]?.jsonPrimitive?.contentOrNull,
                            parentId = parentId,
                            text = text,
                            checked = node["checked"]?.jsonPrimitive?.booleanOrNull ?: false,
                            sortValue = parseSortValue(node["sortValue"]),
                            superListItemId = node["superListItemId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
                            deleted = false,
                        )
                        itemsByParent.getOrPut(parentId) { mutableListOf() }.add(item)
                    }
                }
            }
        }

        return listNodes
            .map { node ->
                val id = node["id"]!!.jsonPrimitive.content
                val rawItems = itemsByParent[id].orEmpty()
                val sortedItems = sortListItems(rawItems)
                KeepChecklist(
                    id = id,
                    serverId = node["serverId"]?.jsonPrimitive?.contentOrNull,
                    title = node["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    color = KeepColor.fromNode(node),
                    pinned = node["isPinned"]?.jsonPrimitive?.booleanOrNull ?: false,
                    archived = node["isArchived"]?.jsonPrimitive?.booleanOrNull ?: false,
                    trashed = false,
                    deleted = false,
                    sortValue = parseSortValue(node["sortValue"]),
                    items = sortedItems,
                )
            }
            .sortedWith(
                compareByDescending<KeepChecklist> { it.pinned }
                    .thenByDescending { it.sortValue }
                    .thenBy { it.displayTitle.lowercase() },
            )
    }

    private fun sortListItems(items: List<KeepListItem>): List<KeepListItem> {
        val byId = items.associateBy { it.id }
        return items.sortedWith(
            Comparator { a, b ->
                val parentA = a.superListItemId?.let { byId[it] }
                val parentB = b.superListItemId?.let { byId[it] }
                val primaryA = parentA?.sortValue ?: a.sortValue
                val primaryB = parentB?.sortValue ?: b.sortValue
                val primaryCmp = primaryB.compareTo(primaryA)
                if (primaryCmp != 0) return@Comparator primaryCmp

                // Parent comes before its indented children
                if (parentA == null && parentB != null) return@Comparator -1
                if (parentA != null && parentB == null) return@Comparator 1
                b.sortValue.compareTo(a.sortValue)
            },
        )
    }

    private fun computeSortValue(items: List<KeepListItem>, placement: NewItemPlacement): Long {
        if (items.isEmpty()) {
            return 1_000_000_000L + (random.nextInt(900_000_000).toLong())
        }
        return when (placement) {
            NewItemPlacement.TOP -> items.maxOf { it.sortValue } + SORT_DELTA
            NewItemPlacement.BOTTOM -> items.minOf { it.sortValue } - SORT_DELTA
        }
    }

    private fun patchNode(
        original: JsonObject,
        mutate: (MutableMap<String, JsonElement>) -> Unit,
    ): JsonObject {
        val copy = LinkedHashMap<String, JsonElement>(original)
        mutate(copy)
        return JsonObject(copy)
    }

    private fun patchTimestamps(
        original: JsonObject?,
        nowIso: String,
        edited: Boolean,
    ): JsonObject {
        val copy = LinkedHashMap<String, JsonElement>()
        if (original != null) {
            copy.putAll(original)
        }
        copy["kind"] = JsonPrimitive("notes#timestamps")
        if (!copy.containsKey("created")) {
            copy["created"] = JsonPrimitive(nowIso)
        }
        copy["updated"] = JsonPrimitive(nowIso)
        if (edited) {
            copy["userEdited"] = JsonPrimitive(nowIso)
        }
        return JsonObject(copy)
    }

    private fun parseSortValue(element: JsonElement?): Long {
        val primitive = element as? JsonPrimitive ?: return 0L
        return primitive.longOrNull ?: primitive.contentOrNull?.toLongOrNull() ?: 0L
    }

    private fun generateSessionId(): String {
        val ms = System.currentTimeMillis()
        val rand = 1_000_000_000L + ((random.nextLong() and Long.MAX_VALUE) % 9_000_000_000L)
        return "s--$ms--$rand"
    }

    private fun generateNodeId(epochMs: Long): String {
        val rand = random.nextLong()
        return "%x.%016x".format(epochMs, rand)
    }

    companion object {
        const val KEEP_API_URL = "https://www.googleapis.com/notes/v1/"
        private const val USER_AGENT = "x-keepebble/1.0 (gkeepapi-compatible)"
        private const val SORT_DELTA = 10_000L
        private const val MAX_AUTH_RETRIES = 2
        private const val MAX_RATE_LIMIT_RETRIES = 3
        private const val MAX_IO_RETRIES = 1
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val CAPABILITIES = listOf(
            "NC", "PI", "LB", "AN", "SH", "DR", "TR", "IN", "SNB", "MI", "CO",
        )

        fun findDefaultChecklist(
            lists: List<KeepChecklist>,
            preferredListId: String?,
            defaultTitle: String = "Shopping List",
        ): KeepChecklist? {
            if (lists.isEmpty()) return null
            if (!preferredListId.isNullOrBlank()) {
                lists.firstOrNull { it.id == preferredListId }?.let { return it }
            }
            lists.firstOrNull { it.title.trim().equals(defaultTitle, ignoreCase = true) }?.let { return it }
            lists.firstOrNull { it.title.contains(defaultTitle, ignoreCase = true) }?.let { return it }
            return lists.first()
        }

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(18, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
