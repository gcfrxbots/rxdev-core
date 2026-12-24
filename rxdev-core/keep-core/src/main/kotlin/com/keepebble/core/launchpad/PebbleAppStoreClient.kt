package com.keepebble.core.launchpad

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

data class StoreSearchHit(
    val title: String,
    val uuid: String,
    val author: String,
    val category: String,
    val isWatchface: Boolean,
    val storeLabel: String,
    val suggestedIconId: Int,
    val iconUrl: String = "",
)

data class StoreEndpoint(
    val label: String,
    val url: String,
    val appId: String,
    val apiKey: String,
)

/**
 * Searches and resolves exact watchapp/watchface UUIDs (including built-in icon PNG URLs)
 * against the public Core Devices Pebble App Store and Rebble App Store indices.
 */
class PebbleAppStoreClient(
    private val httpClient: OkHttpClient = defaultClient(),
    private val endpoints: List<StoreEndpoint> = DEFAULT_ENDPOINTS,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun search(query: String, limitPerStore: Int = 20): Result<List<StoreSearchHit>> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return Result.success(emptyList())

        val payload = buildJsonObject {
            put("query", trimmed)
            put("hitsPerPage", limitPerStore.coerceIn(1, 50))
        }.toString()

        val results = coroutineScope {
            endpoints.map { endpoint ->
                async(Dispatchers.IO) {
                    queryEndpoint(endpoint, payload)
                }
            }.awaitAll()
        }

        val successes = results.mapNotNull { it.getOrNull() }
        if (successes.isEmpty()) {
            val firstErr = results.firstNotNullOfOrNull { it.exceptionOrNull() }
                ?: IOException("Unable to reach Pebble or Rebble app store")
            return Result.failure(firstErr)
        }

        val seen = HashSet<String>()
        val deduped = ArrayList<StoreSearchHit>()
        for (list in successes) {
            for (hit in list) {
                val key = hit.uuid.lowercase()
                if (seen.add(key)) {
                    deduped.add(hit)
                }
            }
        }

        val watchapps = deduped.filter { !it.isWatchface }
        val watchfaces = deduped.filter { it.isWatchface }
        return Result.success((watchapps + watchfaces).take(MAX_RESULTS))
    }

    suspend fun lookupByUuid(uuid: String): Result<StoreSearchHit?> {
        val target = uuid.trim().lowercase()
        if (!LaunchpadProtocol.isValidLaunchableUuid(target)) return Result.success(null)

        val payload = buildJsonObject {
            put("query", target)
            put("hitsPerPage", 5)
        }.toString()

        val results = coroutineScope {
            endpoints.map { endpoint ->
                async(Dispatchers.IO) {
                    queryEndpoint(endpoint, payload)
                }
            }.awaitAll()
        }

        val successes = results.mapNotNull { it.getOrNull() }
        if (successes.isEmpty()) {
            val firstErr = results.firstNotNullOfOrNull { it.exceptionOrNull() }
                ?: IOException("Unable to reach Pebble or Rebble app store")
            return Result.failure(firstErr)
        }

        val matches = successes.flatten().filter { it.uuid.equals(target, ignoreCase = true) }
        val primary = matches.firstOrNull() ?: return Result.success(null)
        val iconUrl = primary.iconUrl.ifBlank {
            matches.firstNotNullOfOrNull { it.iconUrl.takeIf { u -> u.isNotBlank() } }.orEmpty()
        }
        return Result.success(primary.copy(iconUrl = iconUrl))
    }

    private suspend fun queryEndpoint(
        endpoint: StoreEndpoint,
        payload: String,
    ): Result<List<StoreSearchHit>> = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url(endpoint.url)
                .header("X-Algolia-Application-Id", endpoint.appId)
                .header("X-Algolia-API-Key", endpoint.apiKey)
                .header("Content-Type", "application/json")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()

            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(
                        IOException("${endpoint.label} store HTTP ${resp.code}"),
                    )
                }
                val body = resp.body?.string().orEmpty()
                val root = json.parseToJsonElement(body).jsonObject
                val hits = root["hits"]?.jsonArray ?: return@withContext Result.success(emptyList())
                val parsed = ArrayList<StoreSearchHit>(hits.size)
                for (elem in hits) {
                    val obj = runCatching { elem.jsonObject }.getOrNull() ?: continue
                    val type = obj["type"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (type.equals("plugin", ignoreCase = true)) continue
                    val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val uuid = obj["uuid"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (title.isBlank() || !LaunchpadProtocol.isValidLaunchableUuid(uuid)) continue
                    val author = obj["author"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val category = obj["category"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val isWatchface = type.equals("watchface", ignoreCase = true)
                    val iconUrl = extractIconUrl(obj)
                    parsed.add(
                        StoreSearchHit(
                            title = title,
                            uuid = uuid.lowercase(),
                            author = author,
                            category = category,
                            isWatchface = isWatchface,
                            storeLabel = endpoint.label,
                            suggestedIconId = LaunchpadProtocol.suggestIconId(title, category, isWatchface),
                            iconUrl = iconUrl,
                        ),
                    )
                }
                Result.success(parsed)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private fun extractIconUrl(obj: JsonObject): String {
        return extractImageField(obj["icon_image"], listOf("48x48", "28x28"))
            .ifBlank { extractImageField(obj["list_image"], listOf("144x144", "80x80")) }
    }

    private fun extractImageField(elem: JsonElement?, preferredKeys: List<String>): String {
        if (elem == null) return ""
        if (elem is JsonPrimitive && elem.isString) {
            return elem.contentOrNull?.trim().orEmpty()
        }
        val nested = runCatching { elem.jsonObject }.getOrNull() ?: return ""
        for (key in preferredKeys) {
            val s = (nested[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim().orEmpty()
            if (s.isNotBlank()) return s
        }
        return ""
    }

    companion object {
        private const val MAX_RESULTS = 30
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        val DEFAULT_ENDPOINTS: List<StoreEndpoint> = listOf(
            StoreEndpoint(
                label = "Pebble",
                url = "https://appsearch.cluster.repebble.com/1/indexes/apps/query",
                appId = "GM3S9TRYO4",
                apiKey = "0b83b4f8e4e8e9793d2f1f93c21894aa",
            ),
            StoreEndpoint(
                label = "Rebble",
                url = "https://7683ow76eq-dsn.algolia.net/1/indexes/rebble-appstore-production/query",
                appId = "7683OW76EQ",
                apiKey = "252f4938082b8693a8a9fc0157d1d24f",
            ),
        )

        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
    }
}
