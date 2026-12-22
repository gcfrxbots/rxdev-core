package com.keepebble.core.questlog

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
}
