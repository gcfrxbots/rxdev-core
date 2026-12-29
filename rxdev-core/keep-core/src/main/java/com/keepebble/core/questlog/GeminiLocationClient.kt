package com.keepebble.core.questlog

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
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
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Uses Google Gemini (gemini-3.5-flash-lite via Interactions API with generateContent fallback)
 * to infer real-world locations or Home assignments for Quest Log tasks,
 * optionally enriched with recent Gmail confirmation/reservation snippets.
 */
class GeminiLocationClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build(),
    private val interactionsUrl: String = "https://generativelanguage.googleapis.com/v1beta/interactions",
    private val geminiBaseUrl: String = "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent",
    private val gmailBaseUrl: String = "https://gmail.googleapis.com/gmail/v1/users/me",
) {
    private val json = Json { ignoreUnknownKeys = true }

    enum class InferredKind { HOME, PLACE, UNKNOWN }

    data class QuestInput(
        val id: String,
        val title: String,
        val description: String = "",
        val dueLabel: String = "",
        val existingLocationHint: String = "",
        val gmailSnippets: List<String> = emptyList(),
    )

    data class InferredLocation(
        val id: String,
        val kind: InferredKind,
        val label: String,
        val queries: List<String>,
        val locationCategory: String = "",
        val needsLocationPrompt: Boolean = false,
        val locationPromptQuestion: String = "",
        val dueLabel: String = "",
        val dueEpochMs: Long? = null,
    )

    data class RecommendedQuest(
        val title: String,
        val reason: String,
        val dueLabel: String,
        val dueEpochMs: Long? = null,
        val kind: InferredKind,
        val locationLabel: String,
        val queries: List<String>,
        val locationCategory: String = "",
        val needsLocationPrompt: Boolean = false,
        val locationPromptQuestion: String = "",
        val importance: Int = 2,
    )

    data class QuestRefinement(
        val id: String,
        val currentTitle: String = "",
        val suggestedTitle: String? = null,
        val suggestedNotes: String? = null,
        val suggestedImportance: Int? = null,
        val suggestedDueLabel: String? = null,
        val suggestedDueEpochMs: Long? = null,
        val suggestedKind: InferredKind? = null,
        val suggestedLocationLabel: String? = null,
        val suggestedQueries: List<String> = emptyList(),
        val suggestedLocationCategory: String = "",
        val reason: String = "",
    )

    data class ResolvedUserPlace(
        val label: String,
        val queries: List<String>,
    )

    suspend fun fetchGmailSnippets(
        gmailBearerToken: String,
        queryText: String,
        maxMessages: Int = 3,
    ): List<String> = withContext(Dispatchers.IO) {
        val token = gmailBearerToken.trim()
        val keywords = extractSearchKeywords(queryText)
        if (token.isEmpty() || keywords.isEmpty()) return@withContext emptyList()

        val encodedQ = URLEncoder.encode(keywords, "UTF-8")
        val listReq = Request.Builder()
            .url("$gmailBaseUrl/messages?q=$encodedQ&maxResults=$maxMessages")
            .header("Authorization", "Bearer $token")
            .build()

        val ids = mutableListOf<String>()
        try {
            http.newCall(listReq).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext emptyList()
                val body = resp.body?.string().orEmpty()
                val arr = json.parseToJsonElement(body).jsonObject["messages"]?.jsonArray
                    ?: return@withContext emptyList()
                for (el in arr) {
                    val id = el.jsonObject["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (id.isNotBlank()) ids.add(id)
                }
            }
        } catch (_: Throwable) {
            return@withContext emptyList()
        }

        val snippets = mutableListOf<String>()
        for (id in ids.take(maxMessages)) {
            try {
                val msgReq = Request.Builder()
                    .url("$gmailBaseUrl/messages/$id?format=metadata&metadataHeaders=Subject&metadataHeaders=From")
                    .header("Authorization", "Bearer $token")
                    .build()
                http.newCall(msgReq).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val obj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                    val snippet = obj["snippet"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    var subject = ""
                    val headers = obj["payload"]?.jsonObject?.get("headers")?.jsonArray
                    if (headers != null) {
                        for (hEl in headers) {
                            val ho = hEl.jsonObject
                            if (ho["name"]?.jsonPrimitive?.contentOrNull.equals("Subject", ignoreCase = true)) {
                                subject = ho["value"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                                break
                            }
                        }
                    }
                    val combined = listOf(subject, snippet).filter { it.isNotBlank() }.joinToString(" — ")
                    if (combined.isNotBlank()) snippets.add(combined.take(260))
                }
            } catch (_: Throwable) {
            }
        }
        snippets
    }

    suspend fun fetchRecentGmailSnippets(
        gmailBearerToken: String,
        maxMessages: Int = 12,
    ): List<String> = fetchRecentGmailSnippetsResult(gmailBearerToken, maxMessages).getOrDefault(emptyList())

    suspend fun fetchRecentGmailSnippetsResult(
        gmailBearerToken: String,
        maxMessages: Int = 12,
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        val token = gmailBearerToken.trim()
        if (token.isEmpty()) return@withContext Result.success(emptyList())

        fun listIdsForQuery(query: String): Result<List<String>> {
            val encodedQuery = URLEncoder.encode(query, "UTF-8")
            val listReq = Request.Builder()
                .url("$gmailBaseUrl/messages?q=$encodedQuery&maxResults=$maxMessages")
                .header("Authorization", "Bearer $token")
                .build()
            return try {
                http.newCall(listReq).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        return when {
                            resp.code == 401 -> Result.failure(
                                IllegalStateException("Gmail HTTP 401: Token expired"),
                            )
                            resp.code == 403 -> {
                                parseGoogleServiceDisabledError(raw, "Gmail API", "gmail.googleapis.com")
                                    ?.let { return Result.failure(it) }
                                if (raw.contains("insufficient", ignoreCase = true)) {
                                    Result.failure(IllegalStateException("Missing gmail.readonly scope (HTTP 403)."))
                                } else {
                                    Result.failure(IllegalStateException("Gmail HTTP 403: ${raw.take(120)}"))
                                }
                            }
                            else -> Result.failure(IllegalStateException("Gmail HTTP ${resp.code}"))
                        }
                    }
                    val arr = json.parseToJsonElement(raw).jsonObject["messages"]?.jsonArray
                        ?: return Result.success(emptyList())
                    val found = mutableListOf<String>()
                    for (el in arr) {
                        val id = el.jsonObject["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        if (id.isNotBlank()) found.add(id)
                    }
                    Result.success(found)
                }
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }

        val primaryRes = listIdsForQuery("in:inbox category:primary -category:promotions -category:social")
        if (primaryRes.isFailure) return@withContext Result.failure(primaryRes.exceptionOrNull()!!)
        val ids = primaryRes.getOrDefault(emptyList()).toMutableList()
        if (ids.size < 5) {
            val fallbackRes = listIdsForQuery("in:inbox -category:promotions -category:social")
            if (fallbackRes.isSuccess) {
                for (id in fallbackRes.getOrDefault(emptyList())) {
                    if (id !in ids) ids.add(id)
                    if (ids.size >= maxMessages) break
                }
            }
        }
        if (ids.isEmpty()) return@withContext Result.success(emptyList())
        val snippets = mutableListOf<String>()
        for (id in ids.take(maxMessages)) {
            try {
                val msgReq = Request.Builder()
                    .url("$gmailBaseUrl/messages/$id?format=metadata&metadataHeaders=Subject&metadataHeaders=From")
                    .header("Authorization", "Bearer $token")
                    .build()
                http.newCall(msgReq).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val obj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                    val snippet = obj["snippet"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    var subject = ""
                    var from = ""
                    val headers = obj["payload"]?.jsonObject?.get("headers")?.jsonArray
                    if (headers != null) {
                        for (hEl in headers) {
                            val ho = hEl.jsonObject
                            when (ho["name"]?.jsonPrimitive?.contentOrNull?.lowercase()) {
                                "subject" -> subject = ho["value"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                                "from" -> from = ho["value"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                            }
                        }
                    }
                    val combined = listOf(from.substringBefore("<").trim(), subject, snippet)
                        .filter { it.isNotBlank() }
                        .joinToString(" — ")
                    if (combined.isNotBlank()) snippets.add(combined.take(240))
                }
            } catch (_: Throwable) {
            }
        }
        Result.success(snippets)
    }

    suspend fun inferLocations(
        apiKey: String,
        quests: List<QuestInput>,
        homeLabel: String?,
        nearLat: Double?,
        nearLon: Double?,
        learnedPlaceLabels: List<String> = emptyList(),
        smsSnippets: List<String> = emptyList(),
        contactAddresses: List<String> = emptyList(),
    ): Result<List<InferredLocation>> = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        if (key.isEmpty()) return@withContext Result.failure(IllegalArgumentException("Missing Gemini API key"))
        if (quests.isEmpty()) return@withContext Result.success(emptyList())

        val prompt = buildPrompt(
            quests = quests,
            homeLabel = homeLabel,
            nearLat = nearLat,
            nearLon = nearLon,
            learnedPlaceLabels = learnedPlaceLabels,
            smsSnippets = smsSnippets,
            contactAddresses = contactAddresses,
        )

        val rawRes = callGeminiWithParser(key, prompt) { parseInferredLocations(it) }
        rawRes
    }

    suspend fun recommendQuests(
        apiKey: String,
        existingTitles: List<String>,
        smsSnippets: List<String>,
        gmailSnippets: List<String>,
        calendarTitles: List<String>,
        contactAddresses: List<String>,
        homeLabel: String?,
        nearLat: Double?,
        nearLon: Double?,
        learnedPlaceLabels: List<String>,
        dismissedItems: List<String> = emptyList(),
    ): Result<List<RecommendedQuest>> = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        if (key.isEmpty()) return@withContext Result.failure(IllegalArgumentException("Missing Gemini API key"))
        if (smsSnippets.isEmpty() && gmailSnippets.isEmpty() && calendarTitles.isEmpty()) {
            return@withContext Result.success(emptyList())
        }

        val nowStr = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
            .format(java.util.Date())
        val prompt = """
            You are a proactive personal quest recommender for a smartwatch task list app.
            Current local date/time: $nowStr.
            Analyze the user's recent personal text messages, recent emails, calendar events, and contacts to suggest up to 8 of the MOST OBVIOUS, concrete, actionable NEW tasks, errands, appointments, replies, bills, or follow-ups they haven't added yet.

            PRIORITIZATION & FILTERING (CRITICAL):
            - Rank the most OBVIOUS, pressing, directly actionable requests FIRST (e.g. "Can you go buy cheese?" -> high priority; "Dentist appointment Dec 28 at 2pm" -> high priority; "Pay electric bill due Friday" -> high priority).
            - STRICTLY IGNORE spam, marketing, newsletters, OTP codes, generic promotional blasts, AND passive low-urgency informational alerts like "Package delivered", "Your order shipped", receipts, or FYI updates that do not require clear user action.

            IMPORTANCE RULES:
            - Assign "importance" from 1 to 5 (1 = tiny simple chore, 2 = routine errand, 3 = normal priority, 4 = important deadline/appointment, 5 = crucial/urgent).

            DATE & TIME RULES (CRITICAL):
            - EVERY recommended quest MUST have a concrete date/time in "due" and "dueIso" (yyyy-MM-ddTHH:mm). NEVER return "Anytime" or an empty "dueIso".
            - If a text or email mentions a specific date/time (e.g. "Dec 18 at 2pm", "Tomorrow at 5pm"), preserve it accurately.
            - If no exact time is given, logically infer urgency from the message/context (e.g. within 1 day for urgent errands/groceries, within 3 days, or within 1 week) and pick a sensible upcoming dueIso relative to $nowStr.

            LOCATION RULES (CRITICAL):
            - If the task happens at Home (chores, cleaning, calls, personal reminders, holidays), set "kind": "HOME", "needsLocationPrompt": false.
            - If the source message/email explicitly names a specific business or street address (e.g. "Haircut at Great Clips on Main St"), set "kind": "PLACE", "needsLocationPrompt": false, and provide "queries".
            - If the task is obviously away from Home AND the specific store/venue is NOT named (e.g. "Buy cheese" -> grocery store, "Get gas" -> gas station, "Pick up prescription" -> pharmacy), set "kind": "PLACE", "needsLocationPrompt": true, "locationCategory": "<short category like 'grocery store'>", and "locationPromptQuestion": "Which <category> do you prefer to go to?".

            Coordinates: ${if (nearLat != null && nearLon != null) "$nearLat, $nearLon" else "unknown"}
            Home label: ${homeLabel ?: "Home"}
            Known user places: ${learnedPlaceLabels.distinct().take(15).joinToString(", ")}
            Already on list (do NOT duplicate or paraphrase): ${existingTitles.take(80).joinToString(" | ")}
            DISMISSED / PREVIOUSLY HANDLED QUESTS (STRICT — NEVER suggest these again, nor any reworded/paraphrased version of the same underlying task, errand, appointment, or message!): ${JSONArrayString(dismissedItems.take(200))}
            Recent text messages (past 2-3 weeks): ${JSONArrayString(smsSnippets.take(250))}
            Recent Gmail emails: ${JSONArrayString(gmailSnippets.take(20))}
            Upcoming Calendar: ${JSONArrayString(calendarTitles.take(20))}
            Contacts with addresses: ${JSONArrayString(contactAddresses.take(20))}

            NOTES / REASON STYLE (RPG QUEST JOURNAL — CRITICAL):
            - Write "reason" like a natural, warm RPG quest journal entry in second/third person — NEVER copy/quote the raw message verbatim and NEVER prefix with "Text from X:" or "Email from X:".
            - Bad:  Amy said "Can you go to the store to buy cheese"
            - Good: Amy asked you to go to the store and get cheese.
            - Good: Mom mentioned she'd like you to call her later.
            - Good: Dr. Patel's office confirmed your checkup for Friday afternoon.

            Return ONLY a JSON array of up to 8 objects, ordered from MOST obvious/pressing to least:
            [
              {
                "title": "<short actionable task, e.g. 'Buy cheese'>",
                "reason": "<natural RPG quest journal note, e.g. 'Amy asked you to go to the store and get cheese.'>",
                "importance": 1..5,
                "due": "<human label, e.g. 'Today 6:00 PM' or 'Dec 22'>",
                "dueIso": "<REQUIRED ISO local datetime yyyy-MM-ddTHH:mm>",
                "kind": "HOME" | "PLACE" | "UNKNOWN",
                "locationLabel": "<short place name, e.g. 'Grocery Store' or 'Home'>",
                "locationCategory": "<short category if generic errand, e.g. 'grocery store', else ''>",
                "needsLocationPrompt": true | false,
                "locationPromptQuestion": "<e.g. 'Which grocery store do you prefer to go to?' if needsLocationPrompt is true, else ''>",
                "queries": ["<local OSM search query>", "<fallback query>"]
              }
            ]
        """.trimIndent()

        callGeminiWithParser(key, prompt) { parseRecommendedQuests(it) }
    }

    suspend fun reassessExistingQuests(
        apiKey: String,
        quests: List<QuestInput>,
        smsSnippets: List<String>,
        gmailSnippets: List<String>,
        contactAddresses: List<String>,
        homeLabel: String?,
        nearLat: Double?,
        nearLon: Double?,
        learnedPlaceLabels: List<String>,
    ): Result<List<QuestRefinement>> = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        if (key.isEmpty()) return@withContext Result.failure(IllegalArgumentException("Missing Gemini API key"))
        if (quests.isEmpty()) return@withContext Result.success(emptyList())

        val questsJson = buildJsonArray {
            for (q in quests.take(40)) {
                add(
                    buildJsonObject {
                        put("id", q.id)
                        put("title", q.title)
                        if (q.description.isNotBlank()) put("notes", q.description.take(200))
                        if (q.dueLabel.isNotBlank()) put("due", q.dueLabel)
                        if (q.existingLocationHint.isNotBlank()) put("location", q.existingLocationHint)
                        if (q.gmailSnippets.isNotEmpty()) {
                            put("matchedEmails", buildJsonArray { q.gmailSnippets.forEach { add(it) } })
                        }
                    },
                )
            }
        }
        val nowStr = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
            .format(java.util.Date())
        val prompt = """
            You are an RPG quest journal assistant reviewing EXISTING quests to enrich them with helpful real-world details pulled from the user's emails, texts, and contacts.
            Current local date/time: $nowStr.
            Coordinates: ${if (nearLat != null && nearLon != null) "$nearLat, $nearLon" else "unknown"}
            Home label: ${homeLabel ?: "Home"}
            Known user places: ${learnedPlaceLabels.distinct().take(15).joinToString(", ")}
            Recent text messages (past 2-3 weeks): ${JSONArrayString(smsSnippets.take(200))}
            Recent Gmail emails: ${JSONArrayString(gmailSnippets.take(20))}
            Contacts with addresses: ${JSONArrayString(contactAddresses.take(20))}

            Existing quests to review (each may include "matchedEmails" searched specifically for that quest):
            $questsJson

            For each quest, actively search its "matchedEmails", the recent text messages, recent emails, and contacts to find specific helpful info — especially for brief or vague entries like "Doctor", "Dentist", "Haircut", "Meeting", or "Dinner":
            - Pull out the doctor/clinic/business name, exact street address, suite/room, phone number, exact appointment date & time, and any prep instructions (fasting, bring ID, copay, check-in early).
            - Propose a clearer title (e.g. "Doctor" -> "Dr. Patel Checkup — Oakwood Medical"), rich concise "suggestedNotes", a more accurate importance (1-5), exact date/time if confirmed, and improved location/address queries.
            - SKIP quests ONLY if you truly found no helpful details and no meaningful improvement.
            Use null or omit any field that should NOT change.

            Return ONLY a JSON array of refinement objects:
            [
              {
                "id": "<exact quest id from input>",
                "suggestedTitle": "<cleaner descriptive title or null>",
                "suggestedNotes": "<helpful details: doctor/provider, address, phone, prep instructions, confirmation info — or null>",
                "suggestedImportance": 1..5 or null,
                "suggestedDue": "<human date label e.g. 'Dec 28 2:00 PM' or null>",
                "suggestedDueIso": "<ISO local datetime yyyy-MM-ddTHH:mm or null>",
                "suggestedKind": "HOME" | "PLACE" | null,
                "suggestedLocationLabel": "<specific business/place name or 'Home' or null>",
                "suggestedLocationCategory": "<short category or ''>",
                "queries": ["<exact street address or local OSM search query>"],
                "reason": "<brief explanation citing the matched email/text/contact>"
              }
            ]
        """.trimIndent()

        callGeminiWithParser(key, prompt) { parseQuestRefinements(it) }
    }

    suspend fun parseVoiceQuest(
        apiKey: String,
        dictatedText: String,
        homeLabel: String? = null,
        nearLat: Double? = null,
        nearLon: Double? = null,
        learnedPlaceLabels: List<String> = emptyList(),
    ): Result<RecommendedQuest> = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        val raw = dictatedText.trim()
        if (raw.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Empty voice dictation"))
        }
        if (key.isEmpty()) {
            return@withContext Result.success(
                RecommendedQuest(
                    title = raw.take(48),
                    reason = "Added by voice",
                    dueLabel = "Tomorrow",
                    dueEpochMs = System.currentTimeMillis() + 24L * 60L * 60L * 1000L,
                    kind = InferredKind.HOME,
                    locationLabel = homeLabel ?: "Home",
                    queries = emptyList(),
                    importance = 2,
                ),
            )
        }
        val nowStr = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
            .format(java.util.Date())
        val prompt = """
            Convert the user's voice dictation into a structured quest for a Skyrim-themed todo & compass app.
            Current local date/time: $nowStr.
            User dictation: "$raw"
            User approximate coordinates: ${if (nearLat != null && nearLon != null) "$nearLat, $nearLon" else "unknown"}
            Home label: ${homeLabel ?: "Home"}
            Known user places: ${learnedPlaceLabels.distinct().take(15).joinToString(", ")}

            Return ONLY a JSON array with 1 object:
            [
              {
                "title": "<clean concise quest title>",
                "reason": "Added by voice",
                "importance": 1..5,
                "due": "<human label e.g. 'Today 6:00 PM' or 'Tomorrow'>",
                "dueIso": "<REQUIRED ISO local datetime yyyy-MM-ddTHH:mm>",
                "kind": "HOME" | "PLACE" | "UNKNOWN",
                "locationLabel": "<short place name or 'Home'>",
                "locationCategory": "<short category if generic errand, else ''>",
                "needsLocationPrompt": true | false,
                "locationPromptQuestion": "<e.g. 'Which grocery store do you prefer to go to?' if needsLocationPrompt is true, else ''>",
                "queries": ["<local OSM search query>", "<fallback query>"]
              }
            ]
        """.trimIndent()
        val parsed = callGeminiWithParser(key, prompt) { parseRecommendedQuests(it) }
        parsed.map { list ->
            list.firstOrNull() ?: RecommendedQuest(
                title = raw.take(48),
                reason = "Added by voice",
                dueLabel = "Tomorrow",
                dueEpochMs = System.currentTimeMillis() + 24L * 60L * 60L * 1000L,
                kind = InferredKind.HOME,
                locationLabel = homeLabel ?: "Home",
                queries = emptyList(),
                importance = 2,
            )
        }
    }

    suspend fun resolveUserPlaceAnswer(
        apiKey: String,
        userAnswer: String,
        category: String,
        homeLabel: String? = null,
        nearLat: Double? = null,
        nearLon: Double? = null,
    ): Result<ResolvedUserPlace> = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        val answer = userAnswer.trim()
        if (key.isEmpty() || answer.isEmpty()) {
            return@withContext Result.success(ResolvedUserPlace(answer.ifEmpty { category }, listOf(answer)))
        }
        val prompt = """
            The user was asked: "Where is your preferred ${category.ifBlank { "place" }}?"
            They replied: "$answer"
            User approximate home coordinates: ${if (nearLat != null && nearLon != null) "$nearLat, $nearLon" else "unknown"} (${homeLabel ?: "Home"}).
            Convert their reply into a clean short display label and 2 local geocoding/OSM search queries so we can find the nearest matching place to their home.
            Return ONLY a JSON array with 1 object:
            [{"label": "<clean name e.g. 'Food Lion'>", "queries": ["<best search query>", "<fallback query>"]}]
        """.trimIndent()

        val res = callGeminiWithParser(key, prompt) { jsonText ->
            var cleaned = jsonText.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
            val firstBracket = cleaned.indexOf('[')
            val lastBracket = cleaned.lastIndexOf(']')
            if (firstBracket >= 0 && lastBracket > firstBracket && !cleaned.startsWith("{")) {
                cleaned = cleaned.substring(firstBracket, lastBracket + 1)
            }
            val arr = runCatching { json.parseToJsonElement(cleaned).jsonArray }.getOrNull() ?: return@callGeminiWithParser emptyList()
            arr.mapNotNull { el ->
                val obj = runCatching { el.jsonObject }.getOrNull() ?: return@mapNotNull null
                val lbl = obj["label"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { answer }
                val qs = obj["queries"]?.let { qEl -> runCatching { qEl.jsonArray }.getOrNull() }
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
                    ?: listOf(answer)
                ResolvedUserPlace(lbl, qs.ifEmpty { listOf(answer) })
            }
        }
        res.map { it.firstOrNull() ?: ResolvedUserPlace(answer, listOf(answer)) }
    }

    private fun JSONArrayString(items: List<String>): String =
        buildJsonArray { items.forEach { add(it) } }.toString()

    private fun <T> callGeminiWithParser(
        key: String,
        prompt: String,
        parser: (String) -> List<T>,
    ): Result<List<T>> {
        val interactionsRes = callInteractionsEndpoint(
            url = interactionsUrl,
            apiKey = key,
            model = "gemini-3.5-flash-lite",
            prompt = prompt,
        )
        var interactionsTxt = ""
        if (interactionsRes.isSuccess) {
            interactionsTxt = interactionsRes.getOrDefault("").trim()
            if (interactionsTxt.isNotEmpty()) {
                val parsed = parser(interactionsTxt)
                if (parsed.isNotEmpty()) return Result.success(parsed)
                if (interactionsTxt == "[]") return Result.success(emptyList())
            }
        }

        val primary = callGeminiEndpoint(
            url = geminiBaseUrl,
            apiKey = key,
            prompt = prompt,
        )
        if (primary.isSuccess) {
            val primaryTxt = primary.getOrDefault("").trim()
            val parsed = parser(primaryTxt)
            if (parsed.isNotEmpty() || primaryTxt == "[]") {
                return Result.success(parsed)
            }
            return Result.failure(
                IllegalStateException("Gemini returned unparseable quest JSON: ${primaryTxt.ifEmpty { "(empty)" }.take(120)}"),
            )
        }
        if (interactionsRes.isSuccess) {
            return if (interactionsTxt.isEmpty() || interactionsTxt == "[]") {
                Result.success(emptyList())
            } else {
                Result.failure(
                    IllegalStateException("Could not parse Gemini reply: ${interactionsTxt.take(120)}"),
                )
            }
        }
        return Result.failure(primary.exceptionOrNull() ?: interactionsRes.exceptionOrNull()!!)
    }

    /**
     * Performs a live round-trip Gemini request expecting a structured JSON reply
     * (`{"status":"ok","reply":"PONG"}`) to verify both the API key and model response.
     */
    suspend fun testConnection(
        apiKey: String,
        model: String = "gemini-3.5-flash-lite",
    ): Result<String> = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        if (key.isEmpty()) return@withContext Result.failure(IllegalArgumentException("Gemini API key is empty"))
        val prompt = """Reply with ONLY this exact JSON object and nothing else: {"status":"ok","reply":"PONG"}"""

        val interRes = callInteractionsEndpoint(
            url = interactionsUrl,
            apiKey = key,
            model = model,
            prompt = prompt,
        )
        if (interRes.isSuccess) {
            val txt = interRes.getOrDefault("").trim()
            if (txt.contains("PONG", ignoreCase = true) || txt.contains("\"ok\"", ignoreCase = true)) {
                return@withContext Result.success("Replied OK via Interactions API ($model)")
            }
            if (txt.isNotEmpty()) {
                return@withContext Result.failure(IllegalStateException("Unexpected reply from Interactions API: ${txt.take(120)}"))
            }
        }

        val genRes = callGeminiEndpoint(
            url = geminiBaseUrl,
            apiKey = key,
            prompt = prompt,
        )
        if (genRes.isSuccess) {
            val txt = genRes.getOrDefault("").trim()
            if (txt.contains("PONG", ignoreCase = true) || txt.contains("\"ok\"", ignoreCase = true)) {
                return@withContext Result.success("Replied OK via generateContent ($model)")
            }
            return@withContext Result.failure(IllegalStateException("Unexpected reply from Gemini: ${txt.ifEmpty { "(empty)" }.take(120)}"))
        }

        Result.failure(genRes.exceptionOrNull() ?: interRes.exceptionOrNull() ?: IllegalStateException("Gemini test failed"))
    }

    /**
     * Performs a live Gmail API call verifying token validity, scope, and JSON response shape.
     */
    suspend fun testGmailConnection(gmailBearerToken: String): Result<String> = withContext(Dispatchers.IO) {
        val token = gmailBearerToken.trim()
        if (token.isEmpty()) return@withContext Result.failure(IllegalArgumentException("Gmail token is empty"))
        val req = Request.Builder()
            .url("$gmailBaseUrl/messages?maxResults=1")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .get()
            .build()
        try {
            http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext when {
                        resp.code == 401 -> Result.failure(
                            IllegalStateException("Google session expired or invalid (HTTP 401). Tap Update Scopes in Settings → Keys."),
                        )
                        resp.code == 403 -> {
                            parseGoogleServiceDisabledError(raw, "Gmail API", "gmail.googleapis.com")
                                ?.let { return@withContext Result.failure(it) }
                            if (raw.contains("insufficient", ignoreCase = true)) {
                                Result.failure(IllegalStateException("Missing gmail.readonly scope (HTTP 403)."))
                            } else {
                                Result.failure(IllegalStateException("Gmail HTTP 403: ${raw.take(120)}"))
                            }
                        }
                        else -> Result.failure(IllegalStateException("Gmail HTTP ${resp.code}: ${raw.take(120)}"))
                    }
                }
                val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
                    ?: return@withContext Result.failure(IllegalStateException("Invalid JSON response from Gmail API"))
                val est = obj["resultSizeEstimate"]?.jsonPrimitive?.contentOrNull
                val hasMessages = obj.containsKey("messages") || est != null
                if (!hasMessages) {
                    return@withContext Result.failure(IllegalStateException("Unexpected Gmail JSON shape"))
                }
                Result.success("Connected (est. ${est ?: "0"} messages)")
            }
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private fun callInteractionsEndpoint(
        url: String,
        apiKey: String,
        model: String,
        prompt: String,
    ): Result<String> {
        val payload = buildJsonObject {
            put("model", model)
            put("input", prompt)
            put(
                "generation_config",
                buildJsonObject {
                    put("temperature", 0.1)
                },
            )
        }
        val req = Request.Builder()
            .url(url)
            .header("x-goog-api-key", apiKey)
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        return try {
            http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val errMsg = runCatching {
                        json.parseToJsonElement(body).jsonObject["error"]
                            ?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
                    }.getOrNull().orEmpty().ifBlank { "HTTP ${resp.code}" }
                    return Result.failure(IllegalStateException("Gemini error: $errMsg"))
                }
                val text = extractInteractionText(body)
                Result.success(text)
            }
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private fun callGeminiEndpoint(
        url: String,
        apiKey: String,
        prompt: String,
    ): Result<String> {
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
                    put("temperature", 0.1)
                    put("responseMimeType", "application/json")
                },
            )
        }

        val req = Request.Builder()
            .url(url)
            .header("x-goog-api-key", apiKey)
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        return try {
            http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val errMsg = runCatching {
                        json.parseToJsonElement(body).jsonObject["error"]
                            ?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
                    }.getOrNull().orEmpty().ifBlank { "HTTP ${resp.code}" }
                    return Result.failure(IllegalStateException("Gemini error: $errMsg"))
                }
                val text = extractCandidateText(body)
                Result.success(text)
            }
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    internal fun buildPrompt(
        quests: List<QuestInput>,
        homeLabel: String?,
        nearLat: Double?,
        nearLon: Double?,
        learnedPlaceLabels: List<String>,
        smsSnippets: List<String> = emptyList(),
        contactAddresses: List<String> = emptyList(),
    ): String {
        val questsJson = buildJsonArray {
            for (q in quests) {
                add(
                    buildJsonObject {
                        put("id", q.id)
                        put("title", q.title)
                        if (q.description.isNotBlank()) put("notes", q.description.take(200))
                        if (q.dueLabel.isNotBlank()) put("due", q.dueLabel)
                        if (q.existingLocationHint.isNotBlank()) put("hint", q.existingLocationHint)
                        if (q.gmailSnippets.isNotEmpty()) {
                            put("emails", buildJsonArray { q.gmailSnippets.forEach { add(it) } })
                        }
                    },
                )
            }
        }
        val coordsInfo = if (nearLat != null && nearLon != null) {
            "User approximate coordinates: $nearLat, $nearLon."
        } else {
            "User coordinates unavailable."
        }
        val learnedInfo = if (learnedPlaceLabels.isNotEmpty()) {
            "Known user places: ${learnedPlaceLabels.distinct().take(15).joinToString(", ")}."
        } else {
            ""
        }
        val smsInfo = if (smsSnippets.isNotEmpty()) {
            "Recent text messages (use if a task mentions a person/plan discussed by text): ${JSONArrayString(smsSnippets.take(150))}"
        } else {
            ""
        }
        val contactInfo = if (contactAddresses.isNotEmpty()) {
            "Contacts with addresses: ${JSONArrayString(contactAddresses.take(20))}"
        } else {
            ""
        }

        val nowStr = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
            .format(java.util.Date())
        return """
            Based on the user's current location and what you know about them (Home address, known places, texts from contacts, and primary emails), what physical location and logical due date would be most optimal for each task?
            Current local date/time: $nowStr.
            $coordsInfo
            Home location label: ${homeLabel ?: "Home"}.
            $learnedInfo
            $smsInfo
            $contactInfo

            Return ONLY a JSON array of objects, one per task:
            [
              {
                "id": "<task id>",
                "kind": "HOME" | "PLACE" | "UNKNOWN",
                "label": "<short clean display name, e.g. 'Grocery Store' or 'Home'>",
                "locationCategory": "<short category if generic errand like 'grocery store', else ''>",
                "needsLocationPrompt": true | false,
                "locationPromptQuestion": "<e.g. 'Where is your preferred grocery store?' if needsLocationPrompt is true, else ''>",
                "due": "<human date label e.g. 'Today 6:00 PM' or 'Dec 23'>",
                "dueIso": "<ISO local datetime yyyy-MM-ddTHH:mm>",
                "queries": ["<best geocoding/OSM search query or exact street address>", "<fallback query>"]
              }
            ]

            Rules:
            - Ask yourself: "Based on the user's current location and what I know about them, what location would be most optimal for this task?"
            - If a task has no due date, infer a logical due date relative to $nowStr (e.g. within 1 day for urgent errands, within 1 week for general tasks) and return both "due" and "dueIso".
            - For generic errands/shopping where no specific store is named (e.g. "Buy cheese"), set "kind": "PLACE", "needsLocationPrompt": true, "locationCategory": "grocery store", "locationPromptQuestion": "Where is your preferred grocery store?", and "queries": ["grocery store", "supermarket"].
            - For appointments/services (e.g. "Get hair cut"), check the texts, emails, and contacts FIRST for the user's specific barber shop/salon name or address; if not found, set "needsLocationPrompt": true, "locationCategory": "barber shop".
            - DEFAULT TO "HOME" for chores, cleaning, cooking, calling/emailing, personal reminders, holidays/observances (e.g. "New Year's Day"), or anything without a clear external destination ("needsLocationPrompt": false).
            - Prefer local places near the user's coordinates; never suggest a far-away landmark.

            Tasks:
            $questsJson
        """.trimIndent()
    }

    private fun extractStepOrItemText(obj: JsonObject): String {
        val type = runCatching { obj["type"]?.jsonPrimitive?.contentOrNull?.lowercase() }.getOrNull()
        if (type == "thought") return ""
        val sb = StringBuilder()
        val directText = runCatching { obj["text"]?.jsonPrimitive?.contentOrNull }.getOrNull()
        if (!directText.isNullOrBlank()) {
            sb.append(directText)
        }
        val contentEl = obj["content"]
        when (contentEl) {
            is JsonPrimitive -> {
                val t = contentEl.contentOrNull
                if (!t.isNullOrBlank()) sb.append(t)
            }
            is JsonArray -> {
                for (c in contentEl) {
                    val cObj = runCatching { c.jsonObject }.getOrNull()
                    if (cObj != null) {
                        val cType = runCatching { cObj["type"]?.jsonPrimitive?.contentOrNull?.lowercase() }.getOrNull()
                        if (cType == "thought") continue
                        val cText = runCatching { cObj["text"]?.jsonPrimitive?.contentOrNull }.getOrNull()
                        if (!cText.isNullOrEmpty()) sb.append(cText)
                    } else {
                        val cPrim = runCatching { c.jsonPrimitive.contentOrNull }.getOrNull()
                        if (!cPrim.isNullOrEmpty()) sb.append(cPrim)
                    }
                }
            }
            is JsonObject -> {
                val cText = runCatching { contentEl["text"]?.jsonPrimitive?.contentOrNull }.getOrNull()
                if (!cText.isNullOrBlank()) sb.append(cText)
                val parts = runCatching { contentEl["parts"]?.jsonArray }.getOrNull()
                if (parts != null) {
                    for (p in parts) {
                        val pObj = runCatching { p.jsonObject }.getOrNull() ?: continue
                        val isThought = runCatching { pObj["thought"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() }.getOrNull() == true
                        if (isThought) continue
                        val pText = runCatching { pObj["text"]?.jsonPrimitive?.contentOrNull }.getOrNull()
                        if (!pText.isNullOrEmpty()) sb.append(pText)
                    }
                }
            }
            null -> Unit
        }
        return sb.toString().trim()
    }

    internal fun extractInteractionText(rawResponse: String): String {
        val root = runCatching { json.parseToJsonElement(rawResponse).jsonObject }.getOrNull() ?: return ""

        // 1) Current Interactions API schema: steps[]
        val steps = runCatching { root["steps"]?.jsonArray }.getOrNull()
        if (steps != null && steps.isNotEmpty()) {
            val preferredTypes = setOf("model_output", "output", "model", "assistant")
            val skipTypes = setOf("thought", "user_input", "system_input", "function_call", "function_result", "tool_call", "tool_result")
            val preferredSb = StringBuilder()
            val fallbackSb = StringBuilder()
            for (step in steps) {
                val obj = runCatching { step.jsonObject }.getOrNull() ?: continue
                val type = runCatching { obj["type"]?.jsonPrimitive?.contentOrNull?.lowercase() }.getOrNull()
                val txt = extractStepOrItemText(obj)
                if (txt.isEmpty()) continue
                if (type in preferredTypes) {
                    preferredSb.append(txt)
                } else if (type !in skipTypes) {
                    fallbackSb.append(txt)
                }
            }
            val preferred = preferredSb.toString().trim()
            if (preferred.isNotEmpty()) return preferred
            val fallback = fallbackSb.toString().trim()
            if (fallback.isNotEmpty()) return fallback
        }

        // 2) Top-level output_text / output convenience fields
        val outputText = runCatching { root["output_text"]?.jsonPrimitive?.contentOrNull?.trim() }.getOrNull()
        if (!outputText.isNullOrEmpty()) return outputText
        when (val outputEl = root["output"]) {
            is JsonPrimitive -> {
                val t = outputEl.contentOrNull?.trim()
                if (!t.isNullOrEmpty()) return t
            }
            is JsonObject -> {
                val t = extractStepOrItemText(outputEl)
                if (t.isNotEmpty()) return t
            }
            is JsonArray -> {
                val sb = StringBuilder()
                for (item in outputEl) {
                    val obj = runCatching { item.jsonObject }.getOrNull() ?: continue
                    sb.append(extractStepOrItemText(obj))
                }
                val t = sb.toString().trim()
                if (t.isNotEmpty()) return t
            }
            null -> Unit
        }

        // 3) Legacy outputs[] schema (backward compatibility)
        val outputs = runCatching { root["outputs"]?.jsonArray }.getOrNull()
        if (outputs != null && outputs.isNotEmpty()) {
            val sb = StringBuilder()
            for (out in outputs) {
                val obj = runCatching { out.jsonObject }.getOrNull() ?: continue
                sb.append(extractStepOrItemText(obj))
            }
            val res = sb.toString().trim()
            if (res.isNotEmpty()) return res
        }

        // 4) Fallback to generateContent candidates[] shape
        return extractCandidateText(rawResponse)
    }

    internal fun extractCandidateText(rawResponse: String): String {
        val root = runCatching { json.parseToJsonElement(rawResponse).jsonObject }.getOrNull() ?: return ""
        val candidates = runCatching { root["candidates"]?.jsonArray }.getOrNull() ?: return ""
        val first = runCatching { candidates.firstOrNull()?.jsonObject }.getOrNull() ?: return ""
        val parts = runCatching { first["content"]?.jsonObject?.get("parts")?.jsonArray }.getOrNull() ?: return ""
        return parts.mapNotNull { part ->
            val pObj = runCatching { part.jsonObject }.getOrNull() ?: return@mapNotNull null
            val isThought = runCatching { pObj["thought"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() }.getOrNull() == true
            if (isThought) return@mapNotNull null
            runCatching { pObj["text"]?.jsonPrimitive?.contentOrNull }.getOrNull()
        }.joinToString("").trim()
    }

    internal fun parseInferredLocations(jsonText: String): List<InferredLocation> {
        var cleaned = jsonText
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val firstBracket = cleaned.indexOf('[')
        val lastBracket = cleaned.lastIndexOf(']')
        if (firstBracket >= 0 && lastBracket > firstBracket && !cleaned.startsWith("{")) {
            cleaned = cleaned.substring(firstBracket, lastBracket + 1)
        }
        val rootEl = runCatching { json.parseToJsonElement(cleaned) }.getOrNull() ?: return emptyList()
        val arr = when (rootEl) {
            is JsonArray -> rootEl
            else -> runCatching {
                rootEl.jsonObject.values.firstOrNull { it is JsonArray }?.jsonArray
            }.getOrNull()
        } ?: return emptyList()
        val out = mutableListOf<InferredLocation>()
        for (el in arr) {
            val obj = runCatching { el.jsonObject }.getOrNull() ?: continue
            val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (id.isEmpty()) continue
            val kind = when (obj["kind"]?.jsonPrimitive?.contentOrNull?.trim()?.uppercase()) {
                "HOME" -> InferredKind.HOME
                "PLACE" -> InferredKind.PLACE
                else -> InferredKind.UNKNOWN
            }
            val label = obj["label"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val locationCategory = obj["locationCategory"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val needsPrompt = obj["needsLocationPrompt"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase() == "true"
            val promptQ = obj["locationPromptQuestion"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val due = obj["due"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val dueIso = obj["dueIso"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val dueEpochMs = parseDueIso(dueIso)
            val queries = obj["queries"]?.let { qEl ->
                runCatching { qEl.jsonArray }.getOrNull()
            }?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
                ?: emptyList()
            out.add(
                InferredLocation(
                    id = id,
                    kind = kind,
                    label = label,
                    queries = queries,
                    locationCategory = locationCategory,
                    needsLocationPrompt = needsPrompt,
                    locationPromptQuestion = promptQ,
                    dueLabel = due,
                    dueEpochMs = dueEpochMs,
                ),
            )
        }
        return out
    }

    internal fun parseRecommendedQuests(jsonText: String): List<RecommendedQuest> {
        var cleaned = jsonText.trim()
        val fenceMatch = Regex("""```(?:json)?\s*([\s\S]*?)```""", RegexOption.IGNORE_CASE).find(cleaned)
        if (fenceMatch != null) {
            cleaned = fenceMatch.groupValues[1].trim()
        }
        val firstBracket = cleaned.indexOf('[')
        val lastBracket = cleaned.lastIndexOf(']')
        val firstBrace = cleaned.indexOf('{')
        val lastBrace = cleaned.lastIndexOf('}')
        cleaned = when {
            firstBracket >= 0 && lastBracket > firstBracket && (firstBrace < 0 || firstBracket < firstBrace) ->
                cleaned.substring(firstBracket, lastBracket + 1)
            firstBrace >= 0 && lastBrace > firstBrace ->
                cleaned.substring(firstBrace, lastBrace + 1)
            else -> cleaned
        }
        val rootEl = runCatching { json.parseToJsonElement(cleaned) }.getOrNull() ?: return emptyList()
        val arr = when (rootEl) {
            is JsonArray -> rootEl
            else -> runCatching {
                rootEl.jsonObject.values.firstOrNull { it is JsonArray }?.jsonArray
            }.getOrNull()
        } ?: return emptyList()
        val out = mutableListOf<RecommendedQuest>()
        for (el in arr) {
            val obj = runCatching { el.jsonObject }.getOrNull() ?: continue
            val title = (obj["title"] ?: obj["name"] ?: obj["task"])
                ?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (title.isEmpty()) continue
            val reason = (obj["reason"] ?: obj["notes"] ?: obj["source"])
                ?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val due = obj["due"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifEmpty { "Tomorrow" }
            val dueIso = obj["dueIso"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val dueEpochMs = parseDueIso(dueIso)
            val kind = when (obj["kind"]?.jsonPrimitive?.contentOrNull?.trim()?.uppercase()) {
                "HOME" -> InferredKind.HOME
                "PLACE" -> InferredKind.PLACE
                else -> InferredKind.UNKNOWN
            }
            val locLabel = (obj["locationLabel"] ?: obj["location"] ?: obj["label"])
                ?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val locationCategory = obj["locationCategory"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val needsPrompt = obj["needsLocationPrompt"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase() == "true"
            val locationPromptQuestion = obj["locationPromptQuestion"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val importance = (obj["importance"]?.jsonPrimitive?.contentOrNull?.trim()?.toIntOrNull() ?: 2).coerceIn(1, 5)
            val queries = obj["queries"]?.let { qEl ->
                runCatching { qEl.jsonArray }.getOrNull()
            }?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
                ?: emptyList()
            out.add(
                RecommendedQuest(
                    title = title,
                    reason = reason,
                    dueLabel = due,
                    dueEpochMs = dueEpochMs,
                    kind = kind,
                    locationLabel = locLabel,
                    queries = queries,
                    locationCategory = locationCategory,
                    needsLocationPrompt = needsPrompt,
                    locationPromptQuestion = locationPromptQuestion,
                    importance = importance,
                ),
            )
        }
        return out
    }

    internal fun parseQuestRefinements(jsonText: String): List<QuestRefinement> {
        var cleaned = jsonText.trim()
        val fenceMatch = Regex("""```(?:json)?\s*([\s\S]*?)```""", RegexOption.IGNORE_CASE).find(cleaned)
        if (fenceMatch != null) {
            cleaned = fenceMatch.groupValues[1].trim()
        }
        val firstBracket = cleaned.indexOf('[')
        val lastBracket = cleaned.lastIndexOf(']')
        val firstBrace = cleaned.indexOf('{')
        val lastBrace = cleaned.lastIndexOf('}')
        cleaned = when {
            firstBracket >= 0 && lastBracket > firstBracket && (firstBrace < 0 || firstBracket < firstBrace) ->
                cleaned.substring(firstBracket, lastBracket + 1)
            firstBrace >= 0 && lastBrace > firstBrace ->
                cleaned.substring(firstBrace, lastBrace + 1)
            else -> cleaned
        }
        val rootEl = runCatching { json.parseToJsonElement(cleaned) }.getOrNull() ?: return emptyList()
        val arr = when (rootEl) {
            is JsonArray -> rootEl
            else -> runCatching {
                rootEl.jsonObject.values.firstOrNull { it is JsonArray }?.jsonArray
            }.getOrNull()
        } ?: return emptyList()
        val out = mutableListOf<QuestRefinement>()
        for (el in arr) {
            val obj = runCatching { el.jsonObject }.getOrNull() ?: continue
            val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (id.isEmpty()) continue
            val title = obj["suggestedTitle"]?.jsonPrimitive?.contentOrNull?.trim()
                ?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
            val notes = obj["suggestedNotes"]?.jsonPrimitive?.contentOrNull?.trim()
                ?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
            val imp = obj["suggestedImportance"]?.jsonPrimitive?.contentOrNull?.trim()
                ?.takeIf { !it.equals("null", ignoreCase = true) }
                ?.toIntOrNull()?.coerceIn(1, 5)
            val due = obj["suggestedDue"]?.jsonPrimitive?.contentOrNull?.trim()
                ?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
            val dueIso = obj["suggestedDueIso"]?.jsonPrimitive?.contentOrNull?.trim()
                ?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }.orEmpty()
            val dueMs = parseDueIso(dueIso)
            val kind = when (obj["suggestedKind"]?.jsonPrimitive?.contentOrNull?.trim()?.uppercase()) {
                "HOME" -> InferredKind.HOME
                "PLACE" -> InferredKind.PLACE
                else -> null
            }
            val locLabel = obj["suggestedLocationLabel"]?.jsonPrimitive?.contentOrNull?.trim()
                ?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
            val locCat = obj["suggestedLocationCategory"]?.jsonPrimitive?.contentOrNull?.trim()
                ?.takeIf { !it.equals("null", ignoreCase = true) }.orEmpty()
            val reason = obj["reason"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val queries = obj["queries"]?.let { qEl ->
                runCatching { qEl.jsonArray }.getOrNull()
            }?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
                ?: emptyList()
            if (title == null && notes == null && imp == null && due == null && dueMs == null && kind == null && locLabel == null && queries.isEmpty()) {
                continue
            }
            out.add(
                QuestRefinement(
                    id = id,
                    suggestedTitle = title,
                    suggestedNotes = notes,
                    suggestedImportance = imp,
                    suggestedDueLabel = due,
                    suggestedDueEpochMs = dueMs,
                    suggestedKind = kind,
                    suggestedLocationLabel = locLabel,
                    suggestedQueries = queries,
                    suggestedLocationCategory = locCat,
                    reason = reason,
                ),
            )
        }
        return out
    }

    private fun parseDueIso(dueIso: String): Long? {
        if (dueIso.isBlank()) return null
        val patterns = listOf("yyyy-MM-dd'T'HH:mm", "yyyy-MM-dd HH:mm", "yyyy-MM-dd")
        for (p in patterns) {
            val ms = runCatching {
                java.text.SimpleDateFormat(p, java.util.Locale.US).parse(dueIso)?.time
            }.getOrNull()
            if (ms != null) return ms
        }
        return null
    }

    companion object {
        private val STOP_WORDS = setOf(
            "the", "and", "for", "with", "from", "that", "this", "your", "have",
            "about", "into", "pick", "take", "make", "get", "buy", "goto", "need",
        )

        private val DEDUPE_FILLER_WORDS = setOf(
            "the", "a", "an", "at", "to", "for", "from", "on", "in", "of", "by", "with",
            "and", "or", "my", "your", "our", "their", "his", "her", "is", "are", "be",
            "it", "that", "this", "some", "any", "up", "out", "go", "get", "buy", "pick",
            "grab", "take", "run", "need", "please", "make", "sure", "just", "also",
            "should", "could", "would", "can", "will", "today", "tomorrow", "tonight",
            "soon", "later", "asap", "now", "back", "over", "about", "into", "store",
            "shop", "place", "local", "remind", "reminder", "task", "quest", "remember",
            "text", "sms", "email", "gmail", "message", "msg", "sent", "asked", "ask",
            "says", "said", "want", "wants", "hey", "hi", "hello", "thanks", "note",
            "notes", "regarding", "re", "purchase", "order", "fetch", "bring",
        )

        private val GENERIC_SINGLE_VERBS = setOf(
            "call", "pay", "send", "book", "schedule", "visit", "meet", "fix",
            "clean", "wash", "drop", "check", "reply", "cancel", "return", "submit",
        )

        private fun normalizeRawPhrase(text: String): String =
            text.lowercase()
                .replace(Regex("[^a-z0-9\\s]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()

        private fun simpleStem(word: String): String {
            var w = word
            if (w.length > 5 && w.endsWith("ies")) {
                w = w.dropLast(3) + "y"
            } else if (w.length > 5 && w.endsWith("ing")) {
                w = w.dropLast(3)
            } else if (w.length > 4 && w.endsWith("ed")) {
                w = w.dropLast(2)
            } else if (w.length > 3 && w.endsWith("s") && !w.endsWith("ss")) {
                w = w.dropLast(1)
            }
            return w
        }

        private fun canonicalSynonym(token: String): String = when (token) {
            "grocer", "grocery", "supermarket", "market" -> "grocery"
            "checkup", "appt", "appointment" -> "appointment"
            "doctor", "dr", "doc", "physician" -> "doctor"
            "dentist", "dental" -> "dentist"
            "barber", "haircut", "salon" -> "haircut"
            "rx", "medication", "med", "medicine", "prescription" -> "prescription"
            "settle", "pay", "payment" -> "pay"
            "book", "schedule", "reserve" -> "schedule"
            "phone", "call", "ring" -> "call"
            "trash", "garbage", "rubbish" -> "trash"
            "fuel", "gas", "gasoline" -> "gas"
            else -> token
        }

        fun normalizeQuestTokens(text: String): Set<String> {
            return normalizeRawPhrase(text)
                .split(' ')
                .filter { it.length >= 2 && it !in DEDUPE_FILLER_WORDS }
                .map { canonicalSynonym(simpleStem(it)) }
                .filter { it.length >= 2 && it !in DEDUPE_FILLER_WORDS }
                .toSet()
        }

        /**
         * Returns true if a recommended quest duplicates or strongly paraphrases
         * a dismissed/existing quest (by normalized text, core tokens, or matching source reason).
         */
        fun isSimilarToDismissed(
            candidateTitle: String,
            candidateReason: String,
            dismissedTitle: String,
            dismissedReason: String = "",
        ): Boolean {
            val candNorm = normalizeRawPhrase(candidateTitle)
            val dismNorm = normalizeRawPhrase(dismissedTitle)
            if (candNorm.isEmpty() || dismNorm.isEmpty()) return false
            if (candNorm == dismNorm) return true
            if (candNorm.length >= 10 && dismNorm.length >= 10 &&
                (candNorm.contains(dismNorm) || dismNorm.contains(candNorm))
            ) {
                return true
            }

            val candTokens = normalizeQuestTokens(candidateTitle)
            val dismTokens = normalizeQuestTokens(dismissedTitle)
            if (candTokens.isNotEmpty() && dismTokens.isNotEmpty()) {
                val overlap = candTokens.intersect(dismTokens)
                val unionSize = candTokens.union(dismTokens).size
                val jaccard = if (unionSize > 0) overlap.size.toDouble() / unionSize.toDouble() else 0.0
                val minSize = minOf(candTokens.size, dismTokens.size)
                if (overlap.size == 1 && candTokens.size == 1 && dismTokens.size == 1) {
                    val only = overlap.first()
                    if (only.length >= 4 && only !in GENERIC_SINGLE_VERBS) return true
                }
                if (overlap.size >= 2 && (jaccard >= 0.6 || overlap.size == minSize)) {
                    return true
                }
            }

            val candR = candidateReason.trim()
            val dismR = dismissedReason.trim()
            val genericReasons = setOf("added by voice", "calendar event", "manual")
            if (candR.isNotEmpty() && dismR.isNotEmpty() &&
                candR.lowercase() !in genericReasons && dismR.lowercase() !in genericReasons
            ) {
                val candRTokens = normalizeQuestTokens(candR)
                val dismRTokens = normalizeQuestTokens(dismR)
                if (candRTokens.size >= 2 && dismRTokens.size >= 2) {
                    val rOverlap = candRTokens.intersect(dismRTokens)
                    val rUnion = candRTokens.union(dismRTokens).size
                    val rJaccard = if (rUnion > 0) rOverlap.size.toDouble() / rUnion.toDouble() else 0.0
                    if (rOverlap.size >= 2 && rJaccard >= 0.65) {
                        return true
                    }
                }
            }
            return false
        }

        internal fun extractSearchKeywords(text: String): String {
            return text.lowercase()
                .replace(Regex("[^a-z0-9\\s]"), " ")
                .split(Regex("\\s+"))
                .filter { it.length >= 3 && it !in STOP_WORDS }
                .distinct()
                .take(4)
                .joinToString(" ")
        }
    }
}
