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
    fun testConnection_verifiesExpectedPongReplyAndRejectsGarbage() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val testClient = GeminiLocationClient(
                interactionsUrl = server.url("/v1beta/interactions").toString(),
                geminiBaseUrl = server.url("/v1beta/models/gemini-3.5-flash-lite:generateContent").toString(),
                gmailBaseUrl = server.url("/gmail/v1/users/me").toString(),
            )

            // 1. Valid Interactions API reply
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"outputs":[{"type":"text","text":"{\"status\":\"ok\",\"reply\":\"PONG\"}"}]}""",
                ),
            )
            val okRes = testClient.testConnection("AIza_test")
            assertTrue(okRes.isSuccess)
            assertTrue(okRes.getOrThrow().contains("Interactions API"))

            // 2. Interactions returns 404, generateContent returns valid PONG (via x-goog-api-key header, never URL query)
            server.takeRequest()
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
        } finally {
            server.shutdown()
        }
    }
}
