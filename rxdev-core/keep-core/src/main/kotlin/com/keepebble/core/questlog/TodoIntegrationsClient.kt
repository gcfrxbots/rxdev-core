package com.keepebble.core.questlog

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

class GoogleTasksScopeException(message: String) : IOException(message)

class GoogleTasksAuthException(message: String) : IOException(message)

class GoogleApiDisabledException(
    message: String,
    val activationUrl: String,
    val projectId: String? = null,
) : IOException(message)

internal fun parseGoogleServiceDisabledError(
    raw: String,
    apiDisplayName: String,
    defaultServiceHost: String,
): GoogleApiDisabledException? {
    val isDisabled = raw.contains("SERVICE_DISABLED", ignoreCase = true) ||
        raw.contains("has not been used in project", ignoreCase = true) ||
        raw.contains("it is disabled", ignoreCase = true)
    if (!isDisabled) return null

    val projectId = Regex("""(?:project\s+|projects/)(\d+)""", RegexOption.IGNORE_CASE)
        .find(raw)
        ?.groupValues
        ?.getOrNull(1)
    val extractedUrl = Regex("""https://console\.(?:developers|cloud)\.google\.com/apis/[^\s"\\]+""")
        .find(raw)
        ?.value
    val activationUrl = extractedUrl
        ?: if (projectId != null) {
            "https://console.developers.google.com/apis/api/$defaultServiceHost/overview?project=$projectId"
        } else {
            "https://console.cloud.google.com/apis/library/$defaultServiceHost"
        }
    val message = if (projectId != null) {
        "$apiDisplayName is not enabled in Google Cloud project $projectId. Tap 'Enable API in Google Cloud' below, wait ~1 minute, then retry."
    } else {
        "$apiDisplayName is not enabled in your Google Cloud project. Tap 'Enable API in Google Cloud' below, wait ~1 minute, then retry."
    }
    return GoogleApiDisabledException(
        message = message,
        activationUrl = activationUrl,
        projectId = projectId,
    )
}

/**
 * HTTP client for Todoist REST v2, TickTick Open API v1, and Google Tasks API v1.
 * All calls use direct user API/OAuth tokens stored encrypted on the phone.
 */
class TodoIntegrationsClient(
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val todoistBaseUrl: String = TODOIST_BASE_URL,
    private val ticktickBaseUrl: String = TICKTICK_BASE_URL,
    private val googleTasksBaseUrl: String = GOOGLE_TASKS_BASE_URL,
) {
    suspend fun fetchTodoistTasks(
        apiToken: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Result<List<QuestLogProtocol.QuestItem>> = withContext(Dispatchers.IO) {
        try {
            val clean = apiToken.trim()
            require(clean.isNotEmpty()) { "Todoist API token is required" }

            val req = Request.Builder()
                .url("$todoistBaseUrl/tasks")
                .header("Authorization", "Bearer $clean")
                .header("Accept", "application/json")
                .get()
                .build()

            val items = httpClient.newCall(req).execute().use { res ->
                val raw = res.body?.string().orEmpty()
                if (!res.isSuccessful) {
                    throw IOException("Todoist HTTP ${res.code}: ${raw.take(160)}")
                }
                val arr = json.parseToJsonElement(raw).jsonArray
                arr.mapNotNull { elem ->
                    val obj = elem as? JsonObject ?: return@mapNotNull null
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val title = obj["content"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (id.isEmpty() || title.isEmpty()) return@mapNotNull null
                    val desc = obj["description"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val dueObj = obj["due"] as? JsonObject
                    val dueRaw = dueObj?.get("datetime")?.jsonPrimitive?.contentOrNull
                        ?: dueObj?.get("date")?.jsonPrimitive?.contentOrNull
                    val dueMs = parseFlexibleDueMs(dueRaw)
                    val (dueLabel, overdue) = formatDueLabel(dueMs, nowMs)
                    QuestLogProtocol.QuestItem(
                        id = "todoist_$id",
                        title = title,
                        description = desc,
                        source = QuestLogProtocol.QuestSource.TODOIST,
                        dueEpochMs = dueMs,
                        dueLabel = dueLabel,
                        isOverdue = overdue,
                    )
                }
            }
            Result.success(items)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun completeTodoistTask(apiToken: String, rawTaskId: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val clean = apiToken.trim()
            val taskId = rawTaskId.removePrefix("todoist_")
            val req = Request.Builder()
                .url("$todoistBaseUrl/tasks/$taskId/close")
                .header("Authorization", "Bearer $clean")
                .post(ByteArray(0).toRequestBody(null))
                .build()
            httpClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) throw IOException("Todoist close HTTP ${res.code}")
            }
            Result.success(Unit)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun fetchTickTickTasks(
        accessToken: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Result<List<QuestLogProtocol.QuestItem>> = withContext(Dispatchers.IO) {
        try {
            val clean = accessToken.trim()
            require(clean.isNotEmpty()) { "TickTick token is required" }

            val projReq = Request.Builder()
                .url("$ticktickBaseUrl/project")
                .header("Authorization", "Bearer $clean")
                .header("Accept", "application/json")
                .get()
                .build()

            val projectIds = httpClient.newCall(projReq).execute().use { res ->
                val raw = res.body?.string().orEmpty()
                if (!res.isSuccessful) throw IOException("TickTick HTTP ${res.code}: ${raw.take(160)}")
                json.parseToJsonElement(raw).jsonArray.mapNotNull {
                    (it as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { id -> id.isNotEmpty() }
                }
            }

            val allTasks = ArrayList<QuestLogProtocol.QuestItem>()
            // Include inbox plus user projects (capped to 10 requests for responsiveness)
            val targets = (listOf("inbox") + projectIds).distinct().take(10)
            for (projId in targets) {
                val dataReq = Request.Builder()
                    .url("$ticktickBaseUrl/project/$projId/data")
                    .header("Authorization", "Bearer $clean")
                    .header("Accept", "application/json")
                    .get()
                    .build()

                runCatching {
                    httpClient.newCall(dataReq).execute().use { res ->
                        if (!res.isSuccessful) return@use
                        val raw = res.body?.string().orEmpty()
                        val root = json.parseToJsonElement(raw).jsonObject
                        val tasks = root["tasks"] as? JsonArray ?: return@use
                        for (elem in tasks) {
                            val obj = elem as? JsonObject ?: continue
                            val status = obj["status"]?.jsonPrimitive?.intOrNull ?: 0
                            if (status != 0) continue // 0 = active, 2 = completed
                            val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                            val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                            if (id.isEmpty() || title.isEmpty()) continue
                            val desc = obj["content"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                            val dueRaw = obj["dueDate"]?.jsonPrimitive?.contentOrNull
                            val dueMs = parseFlexibleDueMs(dueRaw)
                            val (dueLabel, overdue) = formatDueLabel(dueMs, nowMs)
                            allTasks.add(
                                QuestLogProtocol.QuestItem(
                                    id = "ticktick_${projId}_$id",
                                    title = title,
                                    description = desc,
                                    source = QuestLogProtocol.QuestSource.TICKTICK,
                                    dueEpochMs = dueMs,
                                    dueLabel = dueLabel,
                                    isOverdue = overdue,
                                    externalProjectId = projId,
                                ),
                            )
                        }
                    }
                }
            }
            Result.success(allTasks)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun completeTickTickTask(
        accessToken: String,
        projectId: String,
        rawTaskId: String,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val clean = accessToken.trim()
            val taskId = rawTaskId.removePrefix("ticktick_${projectId}_")
            val req = Request.Builder()
                .url("$ticktickBaseUrl/project/$projectId/task/$taskId/complete")
                .header("Authorization", "Bearer $clean")
                .post(ByteArray(0).toRequestBody(null))
                .build()
            httpClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) throw IOException("TickTick complete HTTP ${res.code}")
            }
            Result.success(Unit)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun fetchGoogleTasks(
        oauthAccessToken: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Result<List<QuestLogProtocol.QuestItem>> = withContext(Dispatchers.IO) {
        try {
            val clean = oauthAccessToken.trim()
            require(clean.isNotEmpty()) { "Google Tasks token is required" }

            val listsReq = Request.Builder()
                .url("$googleTasksBaseUrl/users/@me/lists")
                .header("Authorization", "Bearer $clean")
                .header("Accept", "application/json")
                .get()
                .build()

            val listIds = httpClient.newCall(listsReq).execute().use { res ->
                val raw = res.body?.string().orEmpty()
                if (!res.isSuccessful) {
                    parseGoogleServiceDisabledError(raw, "Google Tasks API", "tasks.googleapis.com")?.let { throw it }
                    if (res.code == 403 &&
                        (raw.contains("insufficient", ignoreCase = true) ||
                            raw.contains("ACCESS_TOKEN_SCOPE_INSUFFICIENT", ignoreCase = true))
                    ) {
                        throw GoogleTasksScopeException(
                            "Google Tasks token is missing the Tasks scope (https://www.googleapis.com/auth/tasks). " +
                                "Open Settings → Keys to add a valid Google Tasks OAuth token.",
                        )
                    }
                    if (res.code == 401 ||
                        raw.contains("UNAUTHENTICATED", ignoreCase = true) ||
                        raw.contains("invalid authentication credentials", ignoreCase = true)
                    ) {
                        throw GoogleTasksAuthException(
                            "Google Tasks token expired or invalid (HTTP ${res.code}). " +
                                "OAuth access tokens expire after 1 hour — paste a fresh token in Settings → Keys.",
                        )
                    }
                    throw IOException("Google Tasks HTTP ${res.code}: ${raw.take(160)}")
                }
                val root = json.parseToJsonElement(raw).jsonObject
                (root["items"] as? JsonArray)?.mapNotNull {
                    (it as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { id -> id.isNotEmpty() }
                }.orEmpty()
            }

            val allTasks = ArrayList<QuestLogProtocol.QuestItem>()
            for (listId in listIds.take(8)) {
                val tasksReq = Request.Builder()
                    .url("$googleTasksBaseUrl/lists/$listId/tasks?showCompleted=false&showHidden=false&maxResults=50")
                    .header("Authorization", "Bearer $clean")
                    .header("Accept", "application/json")
                    .get()
                    .build()

                httpClient.newCall(tasksReq).execute().use { res ->
                    if (!res.isSuccessful) return@use
                    val raw = res.body?.string().orEmpty()
                    val root = json.parseToJsonElement(raw).jsonObject
                    val items = root["items"] as? JsonArray ?: return@use
                    for (elem in items) {
                        val obj = elem as? JsonObject ?: continue
                        val status = obj["status"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        if (status.equals("completed", ignoreCase = true)) continue
                        val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        if (id.isEmpty() || title.isEmpty()) continue
                        val notes = obj["notes"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        val dueRaw = obj["due"]?.jsonPrimitive?.contentOrNull
                        val dueMs = parseFlexibleDueMs(dueRaw)
                        val (dueLabel, overdue) = formatDueLabel(dueMs, nowMs)
                        allTasks.add(
                            QuestLogProtocol.QuestItem(
                                id = "gtasks_${listId}_$id",
                                title = title,
                                description = notes,
                                source = QuestLogProtocol.QuestSource.GOOGLE_TASKS,
                                dueEpochMs = dueMs,
                                dueLabel = dueLabel,
                                isOverdue = overdue,
                                externalListId = listId,
                            ),
                        )
                    }
                }
            }
            Result.success(allTasks)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun completeGoogleTask(
        oauthAccessToken: String,
        listId: String,
        rawTaskId: String,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val clean = oauthAccessToken.trim()
            val taskId = rawTaskId.removePrefix("gtasks_${listId}_")
            val body = """{"status":"completed"}""".toRequestBody(JSON_MEDIA_TYPE)
            val req = Request.Builder()
                .url("$googleTasksBaseUrl/lists/$listId/tasks/$taskId")
                .header("Authorization", "Bearer $clean")
                .patch(body)
                .build()
            httpClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) {
                    val raw = res.body?.string().orEmpty()
                    parseGoogleServiceDisabledError(raw, "Google Tasks API", "tasks.googleapis.com")?.let { throw it }
                    throw IOException("Google Tasks patch HTTP ${res.code}")
                }
            }
            Result.success(Unit)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    companion object {
        const val TODOIST_BASE_URL = "https://api.todoist.com/rest/v2"
        const val TICKTICK_BASE_URL = "https://api.ticktick.com/open/v1"
        const val GOOGLE_TASKS_BASE_URL = "https://tasks.googleapis.com/tasks/v1"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun parseFlexibleDueMs(raw: String?): Long? {
            val s = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            runCatching { return Instant.parse(s).toEpochMilli() }
            runCatching {
                val normalized = s.replace(Regex("""([+-]\d{2})(\d{2})$"""), "$1:$2")
                return Instant.from(DateTimeFormatter.ISO_OFFSET_DATE_TIME.parse(normalized)).toEpochMilli()
            }
            runCatching {
                val ldt = LocalDateTime.parse(s, DateTimeFormatter.ISO_LOCAL_DATE_TIME)
                return ldt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            }
            runCatching {
                val ld = LocalDate.parse(s.take(10), DateTimeFormatter.ISO_LOCAL_DATE)
                return ld.atTime(17, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            }
            return null
        }

        fun formatDueLabel(dueMs: Long?, nowMs: Long = System.currentTimeMillis()): Pair<String, Boolean> {
            if (dueMs == null) return "Anytime" to false
            val diffMs = dueMs - nowMs
            val zone = ZoneId.systemDefault()
            val nowDate = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
            val dueZoned = Instant.ofEpochMilli(dueMs).atZone(zone)
            val dueDate = dueZoned.toLocalDate()

            if (diffMs < -60_000L) {
                return "Overdue" to true
            }
            if (diffMs <= 15 * 60_000L) {
                return "NOW" to false
            }
            if (diffMs < 60 * 60_000L) {
                val mins = (diffMs / 60_000L).coerceAtLeast(1)
                return "In ${mins}m" to false
            }
            return when {
                dueDate == nowDate -> dueZoned.format(DateTimeFormatter.ofPattern("h:mm a")) to false
                dueDate == nowDate.plusDays(1) -> "Tomorrow" to false
                else -> dueZoned.format(DateTimeFormatter.ofPattern("MMM d")) to false
            }
        }

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }
}
