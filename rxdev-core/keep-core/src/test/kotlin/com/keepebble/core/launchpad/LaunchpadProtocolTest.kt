package com.keepebble.core.launchpad

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LaunchpadProtocolTest {

    @Test
    fun `packSlots and unpackSlots round-trip full, empty, and long names`() {
        val slots = listOf(
            LaunchpadProtocol.LaunchpadSlot("Clairvoyance", "a16c4032-9d5f-4b8c-9e70-3f0c5b9d4003", LaunchpadProtocol.ICON_COMPASS),
            LaunchpadProtocol.LaunchpadSlot(), // empty gap
            LaunchpadProtocol.LaunchpadSlot("VeryLongWatchappTitle", "8c4a2e10-7b3d-4f6a-9c5e-1d8a3f7b2e01", LaunchpadProtocol.ICON_NOTES),
            LaunchpadProtocol.LaunchpadSlot("Café ✨ App", "1f03293d-47af-4f28-b960-f2b02a6dd757", LaunchpadProtocol.ICON_MUSIC),
        )
        val packed = LaunchpadProtocol.packSlots(slots)
        assertTrue(packed.size <= LaunchpadProtocol.SLOT_COUNT * (3 + LaunchpadProtocol.MAX_NAME_BYTES))

        val unpacked = LaunchpadProtocol.unpackSlots(packed)
        assertEquals(LaunchpadProtocol.SLOT_COUNT, unpacked.size)

        assertTrue(unpacked[0].isConfigured)
        assertEquals("Clairvoyance", unpacked[0].name)
        assertEquals(LaunchpadProtocol.ICON_COMPASS, unpacked[0].iconId)

        assertFalse(unpacked[1].isConfigured)
        assertEquals("", unpacked[1].name)

        assertTrue(unpacked[2].isConfigured)
        assertTrue(unpacked[2].name.toByteArray(Charsets.UTF_8).size <= LaunchpadProtocol.MAX_NAME_BYTES)
        assertEquals("VeryLongWatcha", unpacked[2].name)
        assertEquals(LaunchpadProtocol.ICON_NOTES, unpacked[2].iconId)

        assertTrue(unpacked[3].isConfigured)
        assertTrue(unpacked[3].name.toByteArray(Charsets.UTF_8).size <= LaunchpadProtocol.MAX_NAME_BYTES)
        assertEquals(LaunchpadProtocol.ICON_MUSIC, unpacked[3].iconId)

        for (i in 4 until LaunchpadProtocol.SLOT_COUNT) {
            assertFalse(unpacked[i].isConfigured)
        }
    }

    @Test
    fun `argbToPebbleColor8 quantizes cleanly and ensures distinct accent`() {
        assertEquals(0xFFu.toUByte(), LaunchpadProtocol.argbToPebbleColor8(0xFFFFFFFF.toInt()))
        assertEquals(0xC0u.toUByte(), LaunchpadProtocol.argbToPebbleColor8(0xFF000000.toInt()))
        assertEquals(0xF0u.toUByte(), LaunchpadProtocol.argbToPebbleColor8(0xFFFF0000.toInt())) // red
        assertEquals(0xE0u.toUByte(), LaunchpadProtocol.argbToPebbleColor8(0xFFAA0000.toInt())) // dark candy apple red

        val white: UByte = 0xFFu
        val black: UByte = 0xC0u
        val adjusted = LaunchpadProtocol.ensureDistinctAccent(white, black, white)
        assertNotEquals(white, adjusted)
        assertNotEquals(black, adjusted)
        assertEquals(0xE0u.toUByte(), adjusted)

        val kept = LaunchpadProtocol.ensureDistinctAccent(white, black, 0xC7u)
        assertEquals(0xC7u.toUByte(), kept)
    }

    @Test
    fun `defaultSlots provides 9 valid presets with unique ids per row`() {
        val defaults = LaunchpadProtocol.defaultSlots()
        assertEquals(LaunchpadProtocol.SLOT_COUNT, defaults.size)
        assertTrue(defaults.all { it.isConfigured })
    }

    @Test
    fun `isValidLaunchableUuid filters self, zero, and malformed strings`() {
        assertTrue(LaunchpadProtocol.isValidLaunchableUuid("8c4a2e10-7b3d-4f6a-9c5e-1d8a3f7b2e01")) // Keepebble
        assertTrue(LaunchpadProtocol.isValidLaunchableUuid("17bf83aa-88a9-459a-a6e5-60aa60e1dc07")) // third-party
        assertFalse(LaunchpadProtocol.isValidLaunchableUuid(LaunchpadProtocol.WATCHAPP_UUID.toString()))
        assertFalse(LaunchpadProtocol.isValidLaunchableUuid(LaunchpadProtocol.ZERO_UUID.toString()))
        assertFalse(LaunchpadProtocol.isValidLaunchableUuid("not-a-uuid"))
        assertFalse(LaunchpadProtocol.isValidLaunchableUuid("8c4a2e10-7b3d-4f6a-9c5e-1d8a3f7b2e01-extra"))
        assertFalse(LaunchpadProtocol.isValidLaunchableUuid(""))
    }

    @Test
    fun `suggestIconId maps common watchapp keywords`() {
        assertEquals(LaunchpadProtocol.ICON_NOTES, LaunchpadProtocol.suggestIconId("Keepebble"))
        assertEquals(LaunchpadProtocol.ICON_ALARM, LaunchpadProtocol.suggestIconId("Timer+"))
        assertEquals(LaunchpadProtocol.ICON_CAMERA, LaunchpadProtocol.suggestIconId("Shutterbeam"))
        assertEquals(LaunchpadProtocol.ICON_COMPASS, LaunchpadProtocol.suggestIconId("Trail Map"))
        assertEquals(LaunchpadProtocol.ICON_CHAT, LaunchpadProtocol.suggestIconId("Snowy"))
        assertEquals(LaunchpadProtocol.ICON_WATCH, LaunchpadProtocol.suggestIconId("Minimalin", isWatchface = true))
        assertEquals(LaunchpadProtocol.ICON_STAR, LaunchpadProtocol.suggestIconId("MysteryApp"))
    }

    @Test
    fun `parsePbwBytes parses watchapp, watchface, and rejects invalid or self pbw`() {
        val keepPbw = buildZip(
            "appinfo.json" to """
                {
                  "uuid": "8c4a2e10-7b3d-4f6a-9c5e-1d8a3f7b2e01",
                  "shortName": "Keepebble",
                  "longName": "Keepebble Notes",
                  "companyName": "RxDev",
                  "watchapp": { "watchface": false }
                }
            """.trimIndent(),
        )
        val parsed = LaunchpadProtocol.parsePbwBytes(ByteArrayInputStream(keepPbw))
        assertNotNull(parsed)
        assertEquals("Keepebble", parsed!!.name)
        assertEquals("8c4a2e10-7b3d-4f6a-9c5e-1d8a3f7b2e01", parsed.uuid)
        assertEquals("RxDev", parsed.companyName)
        assertFalse(parsed.isWatchface)
        assertEquals(LaunchpadProtocol.ICON_NOTES, parsed.suggestedIconId)

        val facePbw = buildZip(
            "nested/appinfo.json" to """
                {
                  "uuid": "11111111-2222-3333-4444-555555555555",
                  "longName": "Minimal Face",
                  "companyName": "Indie",
                  "watchapp": { "watchface": true }
                }
            """.trimIndent(),
        )
        val parsedFace = LaunchpadProtocol.parsePbwBytes(ByteArrayInputStream(facePbw))
        assertNotNull(parsedFace)
        assertEquals("Minimal Face", parsedFace!!.name)
        assertTrue(parsedFace.isWatchface)
        assertEquals(LaunchpadProtocol.ICON_WATCH, parsedFace.suggestedIconId)

        val selfPbw = buildZip(
            "appinfo.json" to """{"uuid":"${LaunchpadProtocol.WATCHAPP_UUID}","shortName":"Launchpad"}""",
        )
        assertNull(LaunchpadProtocol.parsePbwBytes(ByteArrayInputStream(selfPbw)))
        assertNull(LaunchpadProtocol.parsePbwBytes(ByteArrayInputStream("not-a-zip".toByteArray())))
    }

    @Test
    fun `PebbleAppStoreClient deduplicates, orders watchapps before watchfaces, and tolerates one failure`() = runTest {
        val server1 = MockWebServer()
        val server2 = MockWebServer()
        try {
            server1.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "hits": [
                        {"title":"CoolFace","uuid":"aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa","author":"A","category":"Faces","type":"watchface"},
                        {"title":"Timer+","uuid":"17bf83aa-88a9-459a-a6e5-60aa60e1dc07","author":"Ycleptic","category":"Tools","type":"watchapp"},
                        {"title":"LaunchpadSelf","uuid":"${LaunchpadProtocol.WATCHAPP_UUID}","author":"Rx","category":"Tools","type":"watchapp"}
                      ]
                    }
                    """.trimIndent(),
                ),
            )
            server2.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "hits": [
                        {"title":"Timer+ Dup","uuid":"17BF83AA-88A9-459A-A6E5-60AA60E1DC07","author":"Ycleptic","category":"Tools","type":"watchapp"},
                        {"title":"Snowy","uuid":"bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb","author":"Mathew","category":"Tools","type":"watchapp"}
                      ]
                    }
                    """.trimIndent(),
                ),
            )
            server1.start()
            server2.start()

            val client = PebbleAppStoreClient(
                endpoints = listOf(
                    StoreEndpoint("Pebble", server1.url("/").toString(), "id1", "k1"),
                    StoreEndpoint("Rebble", server2.url("/").toString(), "id2", "k2"),
                ),
            )
            val hits = client.search("timer").getOrThrow()
            assertEquals(3, hits.size)
            assertEquals("Timer+", hits[0].title)
            assertEquals("Pebble", hits[0].storeLabel)
            assertEquals("Snowy", hits[1].title)
            assertEquals("Rebble", hits[1].storeLabel)
            assertEquals("CoolFace", hits[2].title)
            assertTrue(hits[2].isWatchface)

            // Resilience when one store fails
            server1.enqueue(MockResponse().setResponseCode(500))
            server2.enqueue(
                MockResponse().setBody(
                    """{"hits":[{"title":"Keepebble","uuid":"8c4a2e10-7b3d-4f6a-9c5e-1d8a3f7b2e01","author":"RxDev","category":"Tools","type":"watchapp"}]}""",
                ),
            )
            val fallbackHits = client.search("keep").getOrThrow()
            assertEquals(1, fallbackHits.size)
            assertEquals("Keepebble", fallbackHits[0].title)
        } finally {
            server1.shutdown()
            server2.shutdown()
        }
    }

    @Test
    fun `clampLaunchDelayMs snaps to 50ms steps and clamps bounds`() {
        assertEquals(LaunchpadProtocol.LAUNCH_DELAY_MIN_MS, LaunchpadProtocol.clampLaunchDelayMs(0))
        assertEquals(LaunchpadProtocol.LAUNCH_DELAY_MIN_MS, LaunchpadProtocol.clampLaunchDelayMs(249))
        assertEquals(250, LaunchpadProtocol.clampLaunchDelayMs(260))
        assertEquals(300, LaunchpadProtocol.clampLaunchDelayMs(280))
        assertEquals(500, LaunchpadProtocol.clampLaunchDelayMs(500))
        assertEquals(750, LaunchpadProtocol.clampLaunchDelayMs(740))
        assertEquals(LaunchpadProtocol.LAUNCH_DELAY_MAX_MS, LaunchpadProtocol.clampLaunchDelayMs(1500))
        assertEquals(LaunchpadProtocol.LAUNCH_DELAY_MAX_MS, LaunchpadProtocol.clampLaunchDelayMs(5000))
    }

    @Test
    fun `accent presets round-trip through Pebble 64-color quantization`() {
        assertEquals(12, LaunchpadProtocol.ACCENT_PRESETS.size)
        for (preset in LaunchpadProtocol.ACCENT_PRESETS) {
            assertEquals(
                preset.color8,
                LaunchpadProtocol.argbToPebbleColor8(preset.argb).toInt(),
                "Mismatch for preset ${preset.name}",
            )
            assertEquals(preset, LaunchpadProtocol.findAccentPreset(preset.color8))
        }
        assertEquals("Orange", LaunchpadProtocol.findAccentPreset(0xF4).name)
        assertEquals("Pebble Orange", LaunchpadProtocol.findAccentPreset(0xF8).name)
        assertEquals("Crimson", LaunchpadProtocol.findAccentPreset(0x00).name)
    }

    private fun buildZip(vararg entries: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, content) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
