package com.keepebble.core.obelisk

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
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
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit

@Serializable
data class ObeliskTurn(
    val prompt: String,
    val reply: String,
)

data class ObeliskContextSnapshot(
    val nowFormatted: String,
    val homeLabel: String? = null,
    val weatherSummary: String? = null,
    val healthSummary: String? = null,
    val smsSnippets: List<String> = emptyList(),
    val gmailSnippets: List<String> = emptyList(),
    val contactNames: List<String> = emptyList(),
    val contactAddresses: List<String> = emptyList(),
    val calendarEvents: List<String> = emptyList(),
    val keepListsSummary: List<String> = emptyList(),
    val activeQuests: List<String> = emptyList(),
    val installedPebbleApps: List<String> = emptyList(),
)

data class ObeliskAction(
    val type: String,
    val seconds: Int? = null,
    val hour: Int? = null,
    val minute: Int? = null,
    val label: String? = null,
    val mode: String? = null,
    val volumePct: Int? = null,
    val enabled: Boolean? = null,
    val title: String? = null,
    val startIso: String? = null,
    val durationMin: Int? = null,
    val location: String? = null,
    val listName: String? = null,
    val itemText: String? = null,
    val appName: String? = null,
    val url: String? = null,
)

data class ObeliskQuestSuggestion(
    val title: String,
    val reason: String = "",
    val dueLabel: String = "",
    val dueEpochMs: Long? = null,
    val importance: Int = 2,
    val kind: String = "HOME",
    val locationLabel: String = "",
    val locationCategory: String = "",
    val needsLocationPrompt: Boolean = false,
    val locationPromptQuestion: String = "",
    val queries: List<String> = emptyList(),
)

data class ObeliskResponse(
    val watchReply: String,
    val phoneDetail: String = "",
    val openUrl: String? = null,
    val openSearch: String? = null,
    val openImageSearch: String? = null,
    val openOnPhone: Boolean = false,
    val actions: List<ObeliskAction> = emptyList(),
    val suggestedQuest: ObeliskQuestSuggestion? = null,
)

data class SelectedObeliskContext(
    val weatherSummary: String? = null,
    val healthSummary: String? = null,
    val smsSnippets: List<String>,
    val gmailSnippets: List<String>,
    val contactAddresses: List<String>,
    val calendarEvents: List<String>,
    val keepListsSummary: List<String>,
    val activeQuests: List<String>,
    val installedPebbleApps: List<String>,
    val includedPersonalContext: Boolean,
)

/**
 * Selects only the context relevant to the current utterance so trivial questions stay
 * tiny and blazing fast while personal-context questions ("What did Amy tell me...")
 * receive top-ranked SMS/Gmail matches first.
 */
object ObeliskContextSelector {
    private val personalCueWords = listOf(
        "text", "message", "sms", "email", "mail", "said", "told", "asked", "sent",
        "reply", "from", "when", "where", "my", "home", "tonight", "tomorrow",
        "schedule", "meeting", "appointment", "doctor", "dentist", "package", "order",
        "bill", "flight", "hotel", "address", "phone", "call", "remind", "task", "quest",
        "todo", "do", "need", "get", "pick up", "bring",
    )

    private val keepCueWords = listOf(
        "list", "grocery", "groceries", "shopping", "keep", "note", "buy", "add",
        "store", "item", "milk", "bread", "cheese", "eggs",
    )

    private val pebbleCueWords = listOf(
        "open", "launch", "start", "watch", "app", "timer", "alarm", "music",
        "weather", "health", "keepebble", "clairvoyance", "shutterbeam", "launchpad",
        "quiet time", "backlight", "notifications", "airplane", "camera", "photo",
    )

    private val weatherCueWords = listOf(
        "weather", "forecast", "temp", "temperature", "rain", "snow", "wind",
        "cold", "hot", "warm", "humid", "umbrella", "jacket", "outside",
        "degrees", "sunny", "cloudy", "storm",
    )

    private val healthCueWords = listOf(
        "stress", "heart", "hr", "bpm", "hrv", "health", "vitals",
        "resting", "steps", "activity",
    )

    private val stopWords = setOf(
        "the", "and", "for", "that", "this", "with", "from", "what", "when", "where",
        "which", "who", "whom", "whose", "why", "how", "did", "does", "have", "has",
        "had", "was", "were", "are", "is", "been", "being", "will", "would", "could",
        "should", "can", "may", "might", "about", "into", "onto", "over", "under",
        "after", "before", "tell", "told", "said", "asked", "ask", "get", "need", "you",
        "your", "they", "them", "their", "she", "her", "him", "his", "our", "out",
    )

    fun select(
        prompt: String,
        history: List<ObeliskTurn>,
        snapshot: ObeliskContextSnapshot,
    ): SelectedObeliskContext {
        val recentTurnsText = history.takeLast(2).joinToString(" ") { "${it.prompt} ${it.reply}" }
        val combinedLower = "$prompt $recentTurnsText".lowercase(Locale.US)
        val promptLower = prompt.lowercase(Locale.US)

        val queryTokens = extractTokens(combinedLower)
        val matchedContactFirstNames = snapshot.contactNames
            .mapNotNull { full ->
                full.trim().split(Regex("\\s+")).firstOrNull()
                    ?.lowercase(Locale.US)
                    ?.takeIf { it.length >= 2 }
            }
            .distinct()
            .filter { first ->
                Regex("\\b${Regex.escape(first)}\\b").containsMatchIn(combinedLower)
            }

        val hasPersonalCue = matchedContactFirstNames.isNotEmpty() ||
            personalCueWords.any { cue ->
                if (cue.contains(' ')) {
                    combinedLower.contains(cue)
                } else {
                    Regex("\\b${Regex.escape(cue)}\\b").containsMatchIn(combinedLower)
                }
            }

        val selectedSms = if (hasPersonalCue && snapshot.smsSnippets.isNotEmpty()) {
            rankAndSelect(snapshot.smsSnippets, queryTokens, matchedContactFirstNames, maxRanked = 25, maxNewest = 15)
        } else {
            emptyList()
        }

        val selectedGmail = if (hasPersonalCue && snapshot.gmailSnippets.isNotEmpty()) {
            rankAndSelect(snapshot.gmailSnippets, queryTokens, matchedContactFirstNames, maxRanked = 15, maxNewest = 0)
        } else {
            emptyList()
        }

        val selectedContacts = if (hasPersonalCue && snapshot.contactAddresses.isNotEmpty()) {
            val ranked = snapshot.contactAddresses
                .map { it to scoreSnippet(it, queryTokens, matchedContactFirstNames) }
                .filter { it.second > 0 }
                .sortedByDescending { it.second }
                .take(8)
                .map { it.first }
            ranked.ifEmpty { snapshot.contactAddresses.take(5) }
        } else {
            emptyList()
        }

        val needsKeep = keepCueWords.any { cue ->
            Regex("\\b${Regex.escape(cue)}\\b").containsMatchIn(promptLower)
        }
        val selectedKeep = if (needsKeep) snapshot.keepListsSummary.take(10) else emptyList()

        val needsPebbleApps = pebbleCueWords.any { cue ->
            if (cue.contains(' ')) promptLower.contains(cue)
            else Regex("\\b${Regex.escape(cue)}\\b").containsMatchIn(promptLower)
        }
        val selectedApps = if (needsPebbleApps) snapshot.installedPebbleApps.take(24) else emptyList()

        val needsWeather = weatherCueWords.any { cue ->
            Regex("\\b${Regex.escape(cue)}\\b").containsMatchIn(promptLower)
        }
        val selectedWeather = if (needsWeather) snapshot.weatherSummary?.takeIf { it.isNotBlank() } else null

        val needsHealth = healthCueWords.any { cue ->
            Regex("\\b${Regex.escape(cue)}\\b").containsMatchIn(promptLower)
        }
        val selectedHealth = if (needsHealth) snapshot.healthSummary?.takeIf { it.isNotBlank() } else null

        return SelectedObeliskContext(
            weatherSummary = selectedWeather,
            healthSummary = selectedHealth,
            smsSnippets = selectedSms,
            gmailSnippets = selectedGmail,
            contactAddresses = selectedContacts,
            calendarEvents = snapshot.calendarEvents.take(5),
            keepListsSummary = selectedKeep,
            activeQuests = snapshot.activeQuests.take(5),
            installedPebbleApps = selectedApps,
            includedPersonalContext = hasPersonalCue,
        )
    }

    private fun extractTokens(text: String): List<String> {
        return text
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 3 && it !in stopWords }
            .distinct()
            .take(16)
    }

    private fun scoreSnippet(
        snippet: String,
        queryTokens: List<String>,
        contactNames: List<String>,
    ): Int {
        val lower = snippet.lowercase(Locale.US)
        var score = 0
        for (name in contactNames) {
            if (Regex("\\b${Regex.escape(name)}\\b").containsMatchIn(lower)) {
                score += 10
            }
        }
        for (tok in queryTokens) {
            if (lower.contains(tok)) {
                score += 3
            }
        }
        return score
    }

    private fun rankAndSelect(
        snippets: List<String>,
        queryTokens: List<String>,
        contactNames: List<String>,
        maxRanked: Int,
        maxNewest: Int,
    ): List<String> {
        val scored = snippets.mapIndexed { idx, s -> Triple(idx, s, scoreSnippet(s, queryTokens, contactNames)) }
        val topRanked = scored
            .filter { it.third > 0 }
            .sortedWith(compareByDescending<Triple<Int, String, Int>> { it.third }.thenBy { it.first })
            .take(maxRanked)
            .map { it.second }

        val out = LinkedHashSet<String>()
        out.addAll(topRanked)
        if (maxNewest > 0) {
            for (s in snippets.take(maxNewest)) {
                out.add(s)
            }
        }
        return out.toList()
    }
}

/**
 * Low-latency Gemini client for Obelisk using a pooled HTTP/2 OkHttpClient and
 * gemini-3.5-flash-lite (Interactions API primary with generateContent fallback).
 */
class ObeliskGeminiClient(
    private val http: OkHttpClient = defaultHttpClient(),
    private val interactionsUrl: String = "https://generativelanguage.googleapis.com/v1beta/interactions",
    private val geminiBaseUrl: String = "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent",
    private val model: String = "gemini-3.5-flash-lite",
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun askObelisk(
        apiKey: String,
        prompt: String,
        history: List<ObeliskTurn>,
        context: ObeliskContextSnapshot,
    ): Result<ObeliskResponse> = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        val userPrompt = prompt.trim()
        if (key.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Missing Gemini API key"))
        }
        if (userPrompt.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Empty prompt"))
        }

        val selected = ObeliskContextSelector.select(userPrompt, history, context)
        val fullPrompt = buildPrompt(userPrompt, history.takeLast(4), context, selected)

        val interactionsRes = callInteractions(key, fullPrompt)
        if (interactionsRes.isSuccess) {
            val txt = interactionsRes.getOrDefault("").trim()
            if (txt.isNotEmpty()) {
                return@withContext Result.success(parseResponse(txt))
            }
        }

        val fallbackRes = callGenerateContent(key, fullPrompt)
        if (fallbackRes.isSuccess) {
            val txt = fallbackRes.getOrDefault("").trim()
            if (txt.isNotEmpty()) {
                return@withContext Result.success(parseResponse(txt))
            }
            return@withContext Result.failure(IllegalStateException("Gemini returned an empty reply"))
        }

        Result.failure(
            fallbackRes.exceptionOrNull()
                ?: interactionsRes.exceptionOrNull()
                ?: IllegalStateException("Gemini request failed"),
        )
    }

    internal fun buildPrompt(
        userPrompt: String,
        history: List<ObeliskTurn>,
        snapshot: ObeliskContextSnapshot,
        selected: SelectedObeliskContext,
    ): String {
        val historyBlock = if (history.isNotEmpty()) {
            "Recent conversation:\n" + history.joinToString("\n") { "User: ${it.prompt}\nObelisk: ${it.reply}" }
        } else {
            ""
        }
        val weatherBlock = selected.weatherSummary?.let { "Live local weather: $it" }.orEmpty()
        val healthBlock = selected.healthSummary?.let { "Pebble HealthLog vitals: $it" }.orEmpty()
        val activeQuestsBlock = if (selected.activeQuests.isNotEmpty()) {
            "Open quests: ${toJsonArray(selected.activeQuests)}"
        } else ""
        val calBlock = if (selected.calendarEvents.isNotEmpty()) {
            "Upcoming calendar: ${toJsonArray(selected.calendarEvents)}"
        } else ""
        val smsBlock = if (selected.smsSnippets.isNotEmpty()) {
            "Relevant recent texts: ${toJsonArray(selected.smsSnippets)}"
        } else ""
        val gmailBlock = if (selected.gmailSnippets.isNotEmpty()) {
            "Relevant recent emails: ${toJsonArray(selected.gmailSnippets)}"
        } else ""
        val contactBlock = if (selected.contactAddresses.isNotEmpty()) {
            "Contact addresses: ${toJsonArray(selected.contactAddresses)}"
        } else ""
        val keepBlock = if (selected.keepListsSummary.isNotEmpty()) {
            "Google Keep lists: ${toJsonArray(selected.keepListsSummary)}"
        } else ""
        val appsBlock = if (selected.installedPebbleApps.isNotEmpty()) {
            "Pebble watchapps available: ${toJsonArray(selected.installedPebbleApps)}"
        } else ""

        return listOf(
            """
            You are Obelisk, an ultra-fast, concise AI assistant engraved on a Pebble smartwatch screen.
            Current local time: ${snapshot.nowFormatted}.
            Home label: ${snapshot.homeLabel ?: "Home"}.

            OUTPUT FORMAT: Return ONLY a single valid JSON object (no markdown fences, no commentary).
            Schema:
            {
              "reply": "Plain text ONLY, NO markdown/bullets/emojis. Target <= 140 chars (hard max 240 chars) so it fits on one watch screen.",
              "phone_detail": "Optional longer plain-text answer when full details/recipes/steps won't fit on watch, else empty string.",
              "open_url": "Optional https URL to open automatically on Android, else null.",
              "open_search": "Optional web search query to open on Android when user wants links/info/maps, else null.",
              "open_image_search": "Optional image search query to open on Android when user asks to see pictures/photos, else null.",
              "open_on_phone": false,
              "actions": [
                {
                  "type": "SET_TIMER | SET_ALARM | SET_RINGER | SET_VOLUME | TOGGLE_FLASHLIGHT | ADD_CALENDAR_EVENT | ADD_KEEP_ITEM | LAUNCH_PEBBLE_APP | OPEN_URL",
                  "seconds": null,
                  "hour": null,
                  "minute": null,
                  "label": null,
                  "mode": "SILENT | VIBRATE | NORMAL | DND | null",
                  "volumePct": null,
                  "enabled": null,
                  "title": null,
                  "startIso": "yyyy-MM-ddTHH:mm or null",
                  "durationMin": null,
                  "location": null,
                  "listName": null,
                  "itemText": null,
                  "appName": null,
                  "url": null
                }
              ],
              "suggested_quest": null
            }

            QUEST RULE (IMPORTANT):
            Set "suggested_quest" to an object ONLY if the user mentions or uncovers a concrete real-world task/errand/chore/to-do they personally need to do (for example "I need to pick up dry cleaning" or answering "What did Amy tell me to do when I get home?" -> "Take out the trash").
            Format when non-null:
            {"title":"short title","reason":"natural RPG quest-journal note paraphrasing who asked and why — e.g. 'Amy asked you to go to the store and get cheese.' or 'Mom mentioned she'd like you to call her later.' (NEVER quote raw text verbatim or prefix 'Text from X:')","dueLabel":"e.g. Tonight or Tomorrow 5pm","dueIso":"yyyy-MM-ddTHH:mm","importance":1..5,"kind":"HOME"|"PLACE","locationLabel":"Home or place","locationCategory":"optional category like grocery store","needsLocationPrompt":false,"locationPromptQuestion":"","queries":[]}
            Do NOT emit suggested_quest for trivia, weather, timers, alarms, mute/volume/flashlight, calendar events already added, or items already in Open quests.

            WATCH-FIRST RULE (CRITICAL):
            Always answer directly in "reply" on the watch screen (short crisp blurb <= 180 chars) whenever the answer fits in a sentence or two — including weather, facts, quick lookups, math, conversions, definitions, texts, emails, calendar, quests, Keep lists, and health vitals.
            For ALL watch-answerable prompts, MUST set "open_on_phone": false, "open_url": null, "open_search": null, "open_image_search": null, and "phone_detail": "".
            ONLY set "open_on_phone": true, "open_url", "open_search", or "open_image_search" when the answer genuinely cannot fit or display on a tiny text-only watch (e.g., full recipes like Beef Wellington, long multi-step instructions, or explicit requests to show photos, images, videos, maps, or websites).

            PEBBLE APPS RULE:
            Use LAUNCH_PEBBLE_APP whenever the user asks to open or toggle a Pebble watchapp or quick toggle (e.g. Quiet Time, Backlight, Clear Notifs, Alarms, Music, Weather, Health, Workout, Keepebble, Clairvoyance, Shutterbeam, HealthLog, Launchpad, or any installed third-party app listed).

            USER PROMPT: "$userPrompt"
            """.trimIndent(),
            weatherBlock,
            healthBlock,
            historyBlock,
            activeQuestsBlock,
            calBlock,
            smsBlock,
            gmailBlock,
            contactBlock,
            keepBlock,
            appsBlock,
        ).filter { it.isNotBlank() }.joinToString("\n\n")
    }

    internal fun parseResponse(rawText: String): ObeliskResponse {
        val jsonStr = extractJsonObject(rawText)
        if (jsonStr != null) {
            val obj = runCatching { json.parseToJsonElement(jsonStr).jsonObject }.getOrNull()
            if (obj != null) {
                val rawReply = obj["reply"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val phoneDetail = obj["phone_detail"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val openUrl = obj["open_url"]?.jsonPrimitive?.contentOrNull?.trim()
                    ?.takeIf { it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true) }
                val openSearch = obj["open_search"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                val openImageSearch = obj["open_image_search"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                val explicitOpenFlag = obj["open_on_phone"]?.jsonPrimitive?.booleanOrNull
                val openOnPhone = when {
                    openUrl != null || openSearch != null || openImageSearch != null -> true
                    explicitOpenFlag != null -> explicitOpenFlag
                    else -> phoneDetail.length > 600
                }

                val actions = parseActions(obj["actions"])
                val suggestedQuest = parseSuggestedQuest(obj["suggested_quest"])

                val watchReply = ObeliskProtocol.sanitizeForWatch(
                    rawReply.ifBlank {
                        when {
                            openOnPhone -> "Opened full details on phone."
                            phoneDetail.isNotBlank() -> phoneDetail
                            else -> "Done."
                        }
                    },
                )
                return ObeliskResponse(
                    watchReply = watchReply.ifBlank { "Done." },
                    phoneDetail = phoneDetail,
                    openUrl = openUrl,
                    openSearch = openSearch,
                    openImageSearch = openImageSearch,
                    openOnPhone = openOnPhone,
                    actions = actions,
                    suggestedQuest = suggestedQuest,
                )
            }
        }

        val fallback = ObeliskProtocol.sanitizeForWatch(rawText)
        return ObeliskResponse(
            watchReply = fallback.ifBlank { "No answer." },
            phoneDetail = if (rawText.length > 240) rawText.trim() else "",
            openOnPhone = rawText.length > 280,
        )
    }

    private fun parseActions(el: kotlinx.serialization.json.JsonElement?): List<ObeliskAction> {
        val arr = (el as? JsonArray) ?: return emptyList()
        return arr.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val type = obj["type"]?.jsonPrimitive?.contentOrNull?.trim()?.uppercase(Locale.US)
                ?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            ObeliskAction(
                type = type,
                seconds = obj["seconds"]?.jsonPrimitive?.intOrNull,
                hour = obj["hour"]?.jsonPrimitive?.intOrNull,
                minute = obj["minute"]?.jsonPrimitive?.intOrNull,
                label = obj["label"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() },
                mode = obj["mode"]?.jsonPrimitive?.contentOrNull?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() },
                volumePct = obj["volumePct"]?.jsonPrimitive?.intOrNull,
                enabled = obj["enabled"]?.jsonPrimitive?.booleanOrNull,
                title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() },
                startIso = obj["startIso"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() },
                durationMin = obj["durationMin"]?.jsonPrimitive?.intOrNull,
                location = obj["location"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() },
                listName = obj["listName"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() },
                itemText = obj["itemText"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() },
                appName = obj["appName"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() },
                url = obj["url"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() },
            )
        }
    }

    private fun parseSuggestedQuest(el: kotlinx.serialization.json.JsonElement?): ObeliskQuestSuggestion? {
        val obj = el as? JsonObject ?: return null
        val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null
        val dueIso = obj["dueIso"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val dueEpochMs = obj["dueEpochMs"]?.jsonPrimitive?.longOrNull ?: parseIsoEpochMs(dueIso)
        val queries = (obj["queries"] as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
            ?: emptyList()
        return ObeliskQuestSuggestion(
            title = title,
            reason = obj["reason"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
            dueLabel = obj["dueLabel"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
            dueEpochMs = dueEpochMs,
            importance = (obj["importance"]?.jsonPrimitive?.intOrNull ?: 2).coerceIn(1, 5),
            kind = obj["kind"]?.jsonPrimitive?.contentOrNull?.trim()?.uppercase(Locale.US)
                ?.takeIf { it == "HOME" || it == "PLACE" } ?: "HOME",
            locationLabel = obj["locationLabel"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
            locationCategory = obj["locationCategory"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
            needsLocationPrompt = obj["needsLocationPrompt"]?.jsonPrimitive?.booleanOrNull == true,
            locationPromptQuestion = obj["locationPromptQuestion"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
            queries = queries,
        )
    }

    private fun parseIsoEpochMs(iso: String): Long? {
        if (iso.isBlank()) return null
        val clean = iso.trim().take(16)
        return runCatching {
            val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.US)
            fmt.isLenient = false
            fmt.parse(clean)?.time
        }.getOrNull()
    }

    private fun callInteractions(apiKey: String, prompt: String): Result<String> {
        val payload = buildJsonObject {
            put("model", model)
            put("input", prompt)
            put(
                "generation_config",
                buildJsonObject {
                    put("temperature", 0.2)
                },
            )
        }
        val req = Request.Builder()
            .url(interactionsUrl)
            .header("x-goog-api-key", apiKey)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return try {
            http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val errMsg = extractErrorMessage(body, resp.code)
                    return Result.failure(IllegalStateException("Gemini error: $errMsg"))
                }
                Result.success(extractInteractionText(body))
            }
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private fun callGenerateContent(apiKey: String, prompt: String): Result<String> {
        val payload = buildJsonObject {
            put(
                "contents",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put(
                                "parts",
                                buildJsonArray {
                                    add(buildJsonObject { put("text", prompt) })
                                },
                            )
                        },
                    )
                },
            )
            put(
                "generationConfig",
                buildJsonObject {
                    put("temperature", 0.2)
                    put("responseMimeType", "application/json")
                },
            )
        }
        val req = Request.Builder()
            .url(geminiBaseUrl)
            .header("x-goog-api-key", apiKey)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return try {
            http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val errMsg = extractErrorMessage(body, resp.code)
                    return Result.failure(IllegalStateException("Gemini error: $errMsg"))
                }
                Result.success(extractCandidateText(body))
            }
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private fun extractErrorMessage(body: String, code: Int): String =
        runCatching {
            json.parseToJsonElement(body).jsonObject["error"]
                ?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
        }.getOrNull().orEmpty().ifBlank { "HTTP $code" }

    private fun extractInteractionText(body: String): String {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return ""
        val outputs = root["outputs"]?.let { runCatching { it.jsonArray }.getOrNull() }
        if (outputs != null) {
            val sb = StringBuilder()
            for (el in outputs) {
                val obj = runCatching { el.jsonObject }.getOrNull() ?: continue
                val t = obj["text"]?.jsonPrimitive?.contentOrNull
                if (!t.isNullOrBlank()) {
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(t)
                }
                val content = obj["content"]?.let { runCatching { it.jsonArray }.getOrNull() }
                if (content != null) {
                    for (c in content) {
                        val ct = runCatching { c.jsonObject["text"]?.jsonPrimitive?.contentOrNull }.getOrNull()
                        if (!ct.isNullOrBlank()) {
                            if (sb.isNotEmpty()) sb.append('\n')
                            sb.append(ct)
                        }
                    }
                }
            }
            if (sb.isNotEmpty()) return sb.toString()
        }
        return root["output"]?.jsonPrimitive?.contentOrNull
            ?: root["text"]?.jsonPrimitive?.contentOrNull
            ?: extractCandidateText(body)
    }

    private fun extractCandidateText(body: String): String {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return ""
        val parts = root["candidates"]?.let { runCatching { it.jsonArray }.getOrNull() }
            ?.firstOrNull()?.let { runCatching { it.jsonObject["content"]?.jsonObject?.get("parts")?.jsonArray }.getOrNull() }
            ?: return ""
        return parts.mapNotNull { runCatching { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }.getOrNull() }
            .joinToString("\n")
    }

    private fun extractJsonObject(raw: String): String? {
        val cleaned = raw.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val first = cleaned.indexOf('{')
        val last = cleaned.lastIndexOf('}')
        if (first < 0 || last <= first) return null
        return cleaned.substring(first, last + 1)
    }

    private fun toJsonArray(items: List<String>): String =
        buildJsonArray { items.forEach { add(it) } }.toString()

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectionPool(ConnectionPool(5, 5, TimeUnit.MINUTES))
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(18, TimeUnit.SECONDS)
            .callTimeout(22, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
