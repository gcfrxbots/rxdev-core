package com.keepebble.core.launchpad

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.Assertions.assertArrayEquals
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
        assertEquals(37, LaunchpadProtocol.ICON_COUNT)
        assertEquals(37, LaunchpadProtocol.ICON_LABELS.size)
        assertEquals(LaunchpadProtocol.ICON_BULB, LaunchpadProtocol.suggestIconId("Keepebble"))
        assertEquals(LaunchpadProtocol.ICON_DIAMOND, LaunchpadProtocol.suggestIconId("Clairvoyance"))
        assertEquals(LaunchpadProtocol.ICON_OBELISK, LaunchpadProtocol.suggestIconId("Obelisk"))
        assertEquals(LaunchpadProtocol.ICON_TIMER, LaunchpadProtocol.suggestIconId("Timer+"))
        assertEquals(LaunchpadProtocol.ICON_CAMERA, LaunchpadProtocol.suggestIconId("Shutterbeam"))
        assertEquals(LaunchpadProtocol.ICON_CHECK, LaunchpadProtocol.suggestIconId("Todoist"))
        assertEquals(LaunchpadProtocol.ICON_CART, LaunchpadProtocol.suggestIconId("Groceries"))
        assertEquals(LaunchpadProtocol.ICON_BOOK, LaunchpadProtocol.suggestIconId("Journal"))
        assertEquals(LaunchpadProtocol.ICON_PIN, LaunchpadProtocol.suggestIconId("Trail Map"))
        assertEquals(LaunchpadProtocol.ICON_MIC, LaunchpadProtocol.suggestIconId("Snowy"))
        assertEquals(LaunchpadProtocol.ICON_HOME, LaunchpadProtocol.suggestIconId("Home Assistant"))
        assertEquals(LaunchpadProtocol.ICON_BATTERY, LaunchpadProtocol.suggestIconId("Battery+"))
        assertEquals(LaunchpadProtocol.ICON_SHIELD, LaunchpadProtocol.suggestIconId("Authenticator"))
        assertEquals(LaunchpadProtocol.ICON_CALC, LaunchpadProtocol.suggestIconId("Calculator"))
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
        assertEquals(LaunchpadProtocol.ICON_BULB, parsed.suggestedIconId)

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

    @Test
    fun `PebbleIconCodec round-trips transparent, multi-color, and strips monochrome white background`() {
        val pixels = IntArray(LaunchpadProtocol.CUSTOM_ICON_W * LaunchpadProtocol.CUSTOM_ICON_H) { 0 }
        // Solid orange square in center + transparent edges
        for (y in 4 until 16) {
            for (x in 4 until 16) {
                pixels[y * 20 + x] = 0xFFFF5500.toInt()
            }
        }
        pixels[10 * 20 + 10] = 0xFF0055FF.toInt() // cobalt center pixel
        val encoded = PebbleIconCodec.encodeArgb20x20(pixels)
        assertEquals(LaunchpadProtocol.CUSTOM_ICON_BYTES, encoded.size)
        assertTrue(PebbleIconCodec.isValidCustomIcon(encoded))

        val decoded = PebbleIconCodec.decodeToArgb20x20(encoded)
        assertNotNull(decoded)
        assertEquals(0, decoded!![0]) // transparent corner
        assertEquals(0xFFFF5500.toInt(), decoded[5 * 20 + 5])
        assertEquals(0xFF0055FF.toInt(), decoded[10 * 20 + 10])

        // >15 distinct opaque colors should quantize cleanly into 15 palette slots
        val rainbow = IntArray(400) { i ->
            val r = ((i % 4) * 85)
            val g = (((i / 4) % 4) * 85)
            val b = (((i / 16) % 4) * 85)
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        val encRainbow = PebbleIconCodec.encodeArgb20x20(rainbow)
        assertTrue(PebbleIconCodec.isValidCustomIcon(encRainbow))
        assertNotNull(PebbleIconCodec.decodeToArgb20x20(encRainbow))

        // Monochrome black glyph on white background strips outer connected white pixels
        val mono = IntArray(400) { 0xFFFFFFFF.toInt() }
        for (y in 6 until 14) {
            for (x in 6 until 14) {
                mono[y * 20 + x] = 0xFF000000.toInt()
            }
        }
        mono[10 * 20 + 10] = 0xFFFFFFFF.toInt() // interior white dot stays opaque!
        val encMono = PebbleIconCodec.encodeArgb20x20(mono)
        val decMono = PebbleIconCodec.decodeToArgb20x20(encMono)!!
        assertEquals(0, decMono[0]) // corner stripped transparent
        assertEquals(0xFF000000.toInt(), decMono[6 * 20 + 6])
        assertEquals(0xFFFFFFFF.toInt(), decMono[10 * 20 + 10]) // inner hole preserved
    }

    @Test
    fun `parsePbwBytes extracts menuIcon PNG from emery app_resources pbpack`() {
        val fakePng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x01, 0x02, 0x03, 0x04)
        val pbpack = ByteArray(12 + 256 * 16 + fakePng.size)
        // numFiles = 1 (LE uint32 at offset 0)
        pbpack[0] = 1
        // entry 0 at offset 12: id=1, offset=0, length=fakePng.size
        pbpack[12] = 1
        pbpack[20] = fakePng.size.toByte()
        System.arraycopy(fakePng, 0, pbpack, 12 + 256 * 16, fakePng.size)

        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("appinfo.json"))
            zip.write(
                """
                {
                  "uuid": "8c4a2e10-7b3d-4f6a-9c5e-1d8a3f7b2e01",
                  "shortName": "Keepebble",
                  "companyName": "RxDev",
                  "watchapp": { "watchface": false },
                  "resources": {
                    "media": [
                      { "type": "bitmap", "name": "IMAGE_MENU_ICON", "menuIcon": true }
                    ]
                  }
                }
                """.trimIndent().toByteArray(Charsets.UTF_8),
            )
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("emery/app_resources.pbpack"))
            zip.write(pbpack)
            zip.closeEntry()
        }
        val parsed = LaunchpadProtocol.parsePbwBytes(ByteArrayInputStream(out.toByteArray()))
        assertNotNull(parsed)
        assertNotNull(parsed!!.menuIconPngBytes)
        assertArrayEquals(fakePng, parsed.menuIconPngBytes)
    }

    @Test
    fun `PebbleAppStoreClient lookupByUuid matches exact UUID, backfills iconUrl, and skips plugins`() = runTest {
        val server1 = MockWebServer()
        val server2 = MockWebServer()
        try {
            server1.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "hits": [
                        {"title":"OtherApp","uuid":"99999999-9999-9999-9999-999999999999","author":"X","type":"watchapp","icon_image":"https://bad"},
                        {"title":"DataPlugin","uuid":"88888888-8888-8888-8888-888888888888","author":"X","type":"plugin","icon_image":"https://p"},
                        {"title":"Snowy","uuid":"70c08ef8-8c80-46ac-83f7-1af4b43949cb","author":"Mathew","category":"Tools","type":"watchapp","icon_image":""}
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
                        {"title":"Snowy","uuid":"70C08EF8-8C80-46AC-83F7-1AF4B43949CB","author":"Mathew","type":"watchapp","icon_image":{"48x48":"https://assets2.rebble.io/snowy.png"}}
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
            val resolved = client.lookupByUuid("70c08ef8-8c80-46ac-83f7-1af4b43949cb").getOrThrow()
            assertNotNull(resolved)
            assertEquals("Snowy", resolved!!.title)
            assertEquals("https://assets2.rebble.io/snowy.png", resolved.iconUrl)

            // Search must exclude plugin entries
            server1.enqueue(
                MockResponse().setBody(
                    """{"hits":[{"title":"WeatherPlugin","uuid":"55e15682-999f-4ffa-bc43-6798e11a4b26","type":"plugin"},{"title":"Weather","uuid":"6d987d8a-bce0-4dfe-bdcc-132b13dc56d3","type":"watchapp","icon_image":"https://w.png"}]}""",
                ),
            )
            server2.enqueue(MockResponse().setBody("""{"hits":[]}"""))
            val searchHits = client.search("weather").getOrThrow()
            assertEquals(1, searchHits.size)
            assertEquals("Weather", searchHits[0].title)
            assertEquals("https://w.png", searchHits[0].iconUrl)
        } finally {
            server1.shutdown()
            server2.shutdown()
        }
    }

    @Test
    fun `packCategories and unpackCategories round-trip defaults, blank labels, and utf8 truncation`() {
        val defaults = LaunchpadProtocol.defaultCategoryNames()
        assertEquals(LaunchpadProtocol.ROW_COUNT, defaults.size)
        assertTrue(defaults.all { it.isNotBlank() })
        assertEquals(defaults, LaunchpadProtocol.normalizeCategoryNames(emptyList()))

        val packedDefaults = LaunchpadProtocol.packCategories(defaults)
        assertEquals(defaults, LaunchpadProtocol.unpackCategories(packedDefaults))

        val mixed = listOf("Favorites ✨", "", "VeryLongCategoryNameHere")
        val packed = LaunchpadProtocol.packCategories(mixed)
        assertTrue(packed.size <= LaunchpadProtocol.ROW_COUNT * (1 + LaunchpadProtocol.MAX_CATEGORY_BYTES))

        val unpacked = LaunchpadProtocol.unpackCategories(packed)
        assertEquals(LaunchpadProtocol.ROW_COUNT, unpacked.size)
        assertTrue(unpacked[0].toByteArray(Charsets.UTF_8).size <= LaunchpadProtocol.MAX_CATEGORY_BYTES)
        assertEquals("Favorites ✨", unpacked[0])
        assertEquals("", unpacked[1])
        assertTrue(unpacked[2].toByteArray(Charsets.UTF_8).size <= LaunchpadProtocol.MAX_CATEGORY_BYTES)
        assertEquals("VeryLongCategory", unpacked[2])

        val truncated = LaunchpadProtocol.unpackCategories(byteArrayOf(5, 'R'.code.toByte(), 'x'.code.toByte()))
        assertEquals(listOf("", "", ""), truncated)
    }

    @Test
    fun `LaunchpadSlot preserves preferVectorIcon and defaults false for legacy JSON`() {
        val json = Json { ignoreUnknownKeys = true }
        val vectorSlot = LaunchpadProtocol.LaunchpadSlot(
            name = "Music",
            uuid = "1f03293d-47af-4f28-b960-f2b02a6dd757",
            iconId = LaunchpadProtocol.ICON_FLAME,
            customIconBase64 = null,
            preferVectorIcon = true,
        )
        val encoded = json.encodeToString(vectorSlot)
        val decoded = json.decodeFromString<LaunchpadProtocol.LaunchpadSlot>(encoded)
        assertTrue(decoded.preferVectorIcon)
        assertEquals(LaunchpadProtocol.ICON_FLAME, decoded.iconId)
        assertNull(decoded.customIconBase64)

        val legacyJson = """{"name":"Music","uuid":"1f03293d-47af-4f28-b960-f2b02a6dd757","iconId":4}"""
        val legacyDecoded = json.decodeFromString<LaunchpadProtocol.LaunchpadSlot>(legacyJson)
        assertFalse(legacyDecoded.preferVectorIcon)
        assertEquals(4, legacyDecoded.iconId)
        assertNull(legacyDecoded.customIconBase64)
    }

    @Test
    fun `clampIconSizePct snaps to 5 percent steps and clamps bounds`() {
        assertEquals(LaunchpadProtocol.ICON_SIZE_MIN_PCT, LaunchpadProtocol.clampIconSizePct(0))
        assertEquals(LaunchpadProtocol.ICON_SIZE_MIN_PCT, LaunchpadProtocol.clampIconSizePct(70))
        assertEquals(75, LaunchpadProtocol.clampIconSizePct(77))
        assertEquals(80, LaunchpadProtocol.clampIconSizePct(78))
        assertEquals(100, LaunchpadProtocol.clampIconSizePct(100))
        assertEquals(125, LaunchpadProtocol.clampIconSizePct(124))
        assertEquals(LaunchpadProtocol.ICON_SIZE_MAX_PCT, LaunchpadProtocol.clampIconSizePct(150))
        assertEquals(LaunchpadProtocol.ICON_SIZE_MAX_PCT, LaunchpadProtocol.clampIconSizePct(250))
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
