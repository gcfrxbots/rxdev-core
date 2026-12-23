package com.keepebble.core.questlog

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GeminiLocationClientTest {
    private val client = GeminiLocationClient()

    @Test
    fun parseInferredLocations_parsesFencedJsonArray() {
        val raw = """
            ```json
            [
              {
                "id": "q1",
                "kind": "PLACE",
                "label": "CVS Pharmacy",
                "queries": ["CVS Pharmacy", "pharmacy"]
              },
              {
                "id": "q2",
                "kind": "HOME",
                "label": "Home",
                "queries": []
              }
            ]
            ```
        """.trimIndent()

        val parsed = client.parseInferredLocations(raw)
        assertEquals(2, parsed.size)
        assertEquals("q1", parsed[0].id)
        assertEquals(GeminiLocationClient.InferredKind.PLACE, parsed[0].kind)
        assertEquals("CVS Pharmacy", parsed[0].label)
        assertEquals(listOf("CVS Pharmacy", "pharmacy"), parsed[0].queries)

        assertEquals("q2", parsed[1].id)
        assertEquals(GeminiLocationClient.InferredKind.HOME, parsed[1].kind)
    }

    @Test
    fun extractCandidateText_extractsGeminiParts() {
        val body = """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [
                      { "text": "[{\"id\":\"1\",\"kind\":\"HOME\",\"label\":\"Home\",\"queries\":[]}]" }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()
        val text = client.extractCandidateText(body)
        assertEquals(1, client.parseInferredLocations(text).size)
    }

    @Test
    fun extractSearchKeywords_stripsStopWords() {
        val kw = GeminiLocationClient.extractSearchKeywords("Pick up prescription from CVS Pharmacy!")
        assertTrue(kw.contains("prescription"))
        assertTrue(kw.contains("cvs"))
        assertTrue(kw.contains("pharmacy"))
    }

    @Test
    fun extractInteractionText_parsesStepsModelOutputAndSkipsThoughts() {
        val body = """
            {
              "object": "interaction",
              "id": "v1_abc",
              "status": "completed",
              "steps": [
                {
                  "type": "thought",
                  "content": [
                    { "type": "text", "text": "internal thinking" }
                  ]
                },
                {
                  "type": "model_output",
                  "content": [
                    { "type": "text", "text": "{\"status\":\"ok\",\"reply\":\"PONG\"}" }
                  ]
                }
              ]
            }
        """.trimIndent()
        val text = client.extractInteractionText(body)
        assertEquals("""{"status":"ok","reply":"PONG"}""", text)
    }

    @Test
    fun testConnection_verifiesExpectedPongReplyAndRejectsGarbage() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val testClient = GeminiLocationClient(
                interactionsUrl = server.url("/v1beta/interactions").toString(),
                geminiBaseUrl = server.url("/v1beta/models/gemini-3.5-flash-lite:generateContent").toString(),
                gmailBaseUrl = server.url("/gmail/v1/users/me").toString(),
            )

            // 1. Valid Interactions API reply (legacy outputs[])
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"outputs":[{"type":"text","text":"{\"status\":\"ok\",\"reply\":\"PONG\"}"}]}""",
                ),
            )
            val okRes = testClient.testConnection("AIza_test")
            assertTrue(okRes.isSuccess)
            assertTrue(okRes.getOrThrow().contains("Interactions API"))

            // 1b. Valid Interactions API reply (current steps[] model_output schema)
            server.takeRequest()
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"object":"interaction","status":"completed","steps":[{"type":"thought","signature":"abc"},{"type":"model_output","content":[{"type":"text","text":"{\"status\":\"ok\",\"reply\":\"PONG\"}"}]}]}""",
                ),
            )
            val stepsRes = testClient.testConnection("AQ_test_steps")
            assertTrue(stepsRes.isSuccess)
            assertTrue(stepsRes.getOrThrow().contains("Interactions API"))
            server.takeRequest()

            // 1c. Interactions API returns empty/unknown wrapper {} -> falls back to generateContent
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{}"""))
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"candidates":[{"content":{"parts":[{"text":"{\"status\":\"ok\",\"reply\":\"PONG\"}"}]}}]}""",
                ),
            )
            val emptyInterFallback = testClient.testConnection("AQ_empty_inter")
            assertTrue(emptyInterFallback.isSuccess)
            assertTrue(emptyInterFallback.getOrThrow().contains("generateContent"))
            server.takeRequest()
            server.takeRequest()

            // 2. Interactions returns 404, generateContent returns valid PONG (via x-goog-api-key header, never URL query)
            server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"message":"Not found"}}"""))
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"candidates":[{"content":{"parts":[{"text":"{\"status\":\"ok\",\"reply\":\"PONG\"}"}]}}]}""",
                ),
            )
            val fallbackRes = testClient.testConnection("AQ_test_header")
            assertTrue(fallbackRes.isSuccess)
            assertTrue(fallbackRes.getOrThrow().contains("generateContent"))
            val interReq = server.takeRequest()
            val genReq = server.takeRequest()
            assertEquals("AQ_test_header", interReq.getHeader("x-goog-api-key"))
            assertEquals("AQ_test_header", genReq.getHeader("x-goog-api-key"))
            assertTrue(!genReq.path.orEmpty().contains("key="))

            // 3. Interactions returns unexpected reply
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"outputs":[{"type":"text","text":"hello world"}]}""",
                ),
            )
            val badRes = testClient.testConnection("AIza_test")
            assertTrue(badRes.isFailure)
            assertTrue(badRes.exceptionOrNull()!!.message!!.contains("Unexpected reply"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun testGmailConnection_verifies200AndReports401And403() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val testClient = GeminiLocationClient(
                gmailBaseUrl = server.url("/gmail/v1/users/me").toString(),
            )

            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"messages":[{"id":"m1"}],"resultSizeEstimate":42}"""))
            val okRes = testClient.testGmailConnection("tok_ok")
            assertTrue(okRes.isSuccess)
            assertTrue(okRes.getOrThrow().contains("42"))

            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"code":401}}"""))
            val err401 = testClient.testGmailConnection("tok_expired")
            assertTrue(err401.isFailure)
            assertTrue(err401.exceptionOrNull()!!.message!!.contains("401"))

            server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"message":"Request had insufficient authentication scopes."}}"""))
            val err403 = testClient.testGmailConnection("tok_scope")
            assertTrue(err403.isFailure)
            assertTrue(err403.exceptionOrNull()!!.message!!.contains("gmail.readonly"))

            server.enqueue(
                MockResponse().setResponseCode(403).setBody(
                    """{"error":{"code":403,"message":"Gmail API has not been used in project 574127010639 before or it is disabled. Enable it by visiting https://console.developers.google.com/apis/api/gmail.googleapis.com/overview?project=574127010639 then retry.","status":"PERMISSION_DENIED","details":[{"reason":"SERVICE_DISABLED"}]}}""",
                ),
            )
            val errDisabled = testClient.testGmailConnection("tok_disabled")
            assertTrue(errDisabled.isFailure)
            val disabledEx = errDisabled.exceptionOrNull() as GoogleApiDisabledException
            assertEquals("574127010639", disabledEx.projectId)
            assertEquals(
                "https://console.developers.google.com/apis/api/gmail.googleapis.com/overview?project=574127010639",
                disabledEx.activationUrl,
            )
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun parseRecommendedQuests_handlesProseFencesWrapperAndAltKeys() {
        val raw = """
            Here are your quests:
            ```json
            {
              "quests": [
                {
                  "name": "Pick up dry cleaning",
                  "notes": "Text from Alex",
                  "importance": 3,
                  "due": "Tomorrow 5 PM",
                  "dueIso": "2026-12-23T17:00",
                  "kind": "PLACE",
                  "location": "Main St Cleaners",
                  "queries": ["Main St Cleaners"]
                }
              ]
            }
            ```
            Hope that helps!
        """.trimIndent()
        val parsed = client.parseRecommendedQuests(raw)
        assertEquals(1, parsed.size)
        assertEquals("Pick up dry cleaning", parsed[0].title)
        assertEquals("Text from Alex", parsed[0].reason)
        assertEquals("Main St Cleaners", parsed[0].locationLabel)
        assertEquals(3, parsed[0].importance)
    }

    @Test
    fun fetchRecentGmailSnippetsResult_fallsBackWhenPrimaryEmpty() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val testClient = GeminiLocationClient(
                gmailBaseUrl = server.url("/gmail/v1/users/me").toString(),
            )
            // 1st query (category:primary) returns empty
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"resultSizeEstimate":0}"""))
            // 2nd fallback query (in:inbox -promotions -social) returns 1 message
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"messages":[{"id":"m99"}]}"""))
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"snippet":"Your dentist appointment is tomorrow at 2pm","payload":{"headers":[{"name":"From","value":"Oakwood Dental <info@oakwood.example>"},{"name":"Subject","value":"Appointment Reminder"}]}}""",
                ),
            )
            val res = testClient.fetchRecentGmailSnippetsResult("tok_ok")
            assertTrue(res.isSuccess)
            val list = res.getOrThrow()
            assertEquals(1, list.size)
            assertTrue(list[0].contains("Oakwood Dental"))
            assertTrue(list[0].contains("Appointment Reminder"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun isSimilarToDismissed_catchesRewordingsAndAllowsDistinctQuests() {
        // Reworded duplicates should match
        assertTrue(
            GeminiLocationClient.isSimilarToDismissed(
                candidateTitle = "Pick up cheese at Food Lion",
                candidateReason = "Text from Sarah: grab cheese",
                dismissedTitle = "Buy cheese",
                dismissedReason = "Sarah asked for cheese",
            ),
        )
        assertTrue(
            GeminiLocationClient.isSimilarToDismissed(
                candidateTitle = "Grab some cheese",
                candidateReason = "",
                dismissedTitle = "Buy cheese",
                dismissedReason = "",
            ),
        )
        assertTrue(
            GeminiLocationClient.isSimilarToDismissed(
                candidateTitle = "Book dentist checkup",
                candidateReason = "",
                dismissedTitle = "Schedule dentist appointment",
                dismissedReason = "",
            ),
        )
        assertTrue(
            GeminiLocationClient.isSimilarToDismissed(
                candidateTitle = "Stop by pharmacy for meds",
                candidateReason = "Email from CVS Pharmacy: prescription ready for pickup",
                dismissedTitle = "Pick up CVS order",
                dismissedReason = "CVS Pharmacy email: your prescription is ready",
            ),
        )

        // Genuinely distinct quests must NOT match
        assertTrue(
            !GeminiLocationClient.isSimilarToDismissed(
                candidateTitle = "Buy milk",
                candidateReason = "Text from Sarah: we need milk",
                dismissedTitle = "Buy cheese",
                dismissedReason = "Text from Mom: grab cheese",
            ),
        )
        assertTrue(
            !GeminiLocationClient.isSimilarToDismissed(
                candidateTitle = "Pay water bill",
                candidateReason = "Utility email",
                dismissedTitle = "Pay electric bill",
                dismissedReason = "Power company email",
            ),
        )
        assertTrue(
            !GeminiLocationClient.isSimilarToDismissed(
                candidateTitle = "Email Dad",
                candidateReason = "Follow up on weekend",
                dismissedTitle = "Call Mom",
                dismissedReason = "Birthday check-in",
            ),
        )
    }

    @Test
    fun recommendQuests_sendsDismissedItemsAndMoreThan25Sms() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val testClient = GeminiLocationClient(
                interactionsUrl = server.url("/v1beta/interactions").toString(),
                geminiBaseUrl = server.url("/v1beta/models/gemini-3.5-flash-lite:generateContent").toString(),
            )
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"steps":[{"type":"model_output","content":[{"type":"text","text":"[]"}]}]}""",
                ),
            )
            val manySms = (1..45).map { "[Dec 10] Alex: message number $it" }
            val dismissed = listOf("Buy cheese (Text from Sarah: grab cheese)")
            val res = testClient.recommendQuests(
                apiKey = "test_key",
                existingTitles = listOf("Walk dog"),
                smsSnippets = manySms,
                gmailSnippets = emptyList(),
                calendarTitles = emptyList(),
                contactAddresses = emptyList(),
                homeLabel = "Home",
                nearLat = 37.5,
                nearLon = -77.4,
                learnedPlaceLabels = emptyList(),
                dismissedItems = dismissed,
            )
            assertTrue(res.isSuccess)
            val sentBody = server.takeRequest().body.readUtf8()
            assertTrue(sentBody.contains("message number 45"))
            assertTrue(sentBody.contains("Buy cheese (Text from Sarah: grab cheese)"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun parseQuestRefinements_parsesPartialUpdatesAndSkipsNoOps() {
        val raw = """
            ```json
            [
              {
                "id": "cal_123",
                "suggestedTitle": "Doctor Appointment w/ Dr. Patel",
                "suggestedNotes": "123 Oak St, Suite 204 — arrive 15 min early",
                "suggestedImportance": 4,
                "suggestedDue": "Dec 28 2:30 PM",
                "suggestedDueIso": "2026-12-28T14:30",
                "suggestedKind": "PLACE",
                "suggestedLocationLabel": "Oakwood Medical Center",
                "queries": ["123 Oak St, Richmond VA"],
                "reason": "Email from Oakwood Medical confirmed Dec 28 at 2:30 PM"
              },
              {
                "id": "cal_noop",
                "suggestedTitle": null,
                "suggestedImportance": null,
                "reason": "Already accurate"
              }
            ]
            ```
        """.trimIndent()
        val parsed = client.parseQuestRefinements(raw)
        assertEquals(1, parsed.size)
        val r = parsed[0]
        assertEquals("cal_123", r.id)
        assertEquals("Doctor Appointment w/ Dr. Patel", r.suggestedTitle)
        assertEquals("123 Oak St, Suite 204 — arrive 15 min early", r.suggestedNotes)
        assertEquals(4, r.suggestedImportance)
        assertEquals("Dec 28 2:30 PM", r.suggestedDueLabel)
        assertEquals(GeminiLocationClient.InferredKind.PLACE, r.suggestedKind)
        assertEquals("Oakwood Medical Center", r.suggestedLocationLabel)
        assertEquals(listOf("123 Oak St, Richmond VA"), r.suggestedQueries)
        assertTrue(r.suggestedDueEpochMs != null && r.suggestedDueEpochMs > 0L)
    }
}
