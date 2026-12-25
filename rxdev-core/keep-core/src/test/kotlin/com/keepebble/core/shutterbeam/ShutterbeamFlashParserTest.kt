package com.keepebble.core.shutterbeam

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ShutterbeamFlashParserTest {

    @Test
    fun `parseFlashMode recognizes HyperOS 4 and OEM labels accurately`() {
        assertEquals(FlashMode.OFF, ShutterbeamFlashParser.parseFlashMode(listOf("Off")))
        assertEquals(FlashMode.OFF, ShutterbeamFlashParser.parseFlashMode(listOf("Flash off")))
        assertEquals(FlashMode.OFF, ShutterbeamFlashParser.parseFlashMode(listOf("Turn off flash")))
        assertEquals(FlashMode.OFF, ShutterbeamFlashParser.parseFlashMode(listOf("Flash, off")))
        assertEquals(FlashMode.OFF, ShutterbeamFlashParser.parseFlashMode(listOf("Flash: Off")))

        assertEquals(FlashMode.AUTO, ShutterbeamFlashParser.parseFlashMode(listOf("Auto")))
        assertEquals(FlashMode.AUTO, ShutterbeamFlashParser.parseFlashMode(listOf("Automatic")))
        assertEquals(FlashMode.AUTO, ShutterbeamFlashParser.parseFlashMode(listOf("Auto flash")))
        assertEquals(FlashMode.AUTO, ShutterbeamFlashParser.parseFlashMode(listOf("Flash: Automatic")))

        assertEquals(FlashMode.ON, ShutterbeamFlashParser.parseFlashMode(listOf("On")))
        assertEquals(FlashMode.ON, ShutterbeamFlashParser.parseFlashMode(listOf("Flash on")))
        assertEquals(FlashMode.ON, ShutterbeamFlashParser.parseFlashMode(listOf("Turn on flash")))
        assertEquals(FlashMode.ON, ShutterbeamFlashParser.parseFlashMode(listOf("Force flash")))

        assertEquals(FlashMode.TORCH, ShutterbeamFlashParser.parseFlashMode(listOf("Torch")))
        assertEquals(FlashMode.TORCH, ShutterbeamFlashParser.parseFlashMode(listOf("Fill light")))
        assertEquals(FlashMode.TORCH, ShutterbeamFlashParser.parseFlashMode(listOf("Always on")))

        assertEquals(FlashMode.UNKNOWN, ShutterbeamFlashParser.parseFlashMode(listOf("Flash")))
    }

    @Test
    fun `desiredFlashOn switches OFF and AUTO to ON and ON or TORCH to OFF`() {
        assertTrue(ShutterbeamFlashParser.desiredFlashOn(FlashMode.OFF, lastKnownFlashOn = false))
        assertTrue(ShutterbeamFlashParser.desiredFlashOn(FlashMode.AUTO, lastKnownFlashOn = true))
        assertEquals(false, ShutterbeamFlashParser.desiredFlashOn(FlashMode.ON, lastKnownFlashOn = false))
        assertEquals(false, ShutterbeamFlashParser.desiredFlashOn(FlashMode.TORCH, lastKnownFlashOn = false))
        assertTrue(ShutterbeamFlashParser.desiredFlashOn(FlashMode.UNKNOWN, lastKnownFlashOn = false))
        assertEquals(false, ShutterbeamFlashParser.desiredFlashOn(FlashMode.UNKNOWN, lastKnownFlashOn = true))
    }

    @Test
    fun `HyperOS 4 labeled 4-button expanded tray picks On or Off and ignores Automatic, Fill light, and HDR`() {
        val candidates = listOf(
            // Unrelated HDR row farther down
            FlashNodeCandidate(10, "hdr_off", listOf("HDR Off"), 200, 420, "hdr_bar", true),
            FlashNodeCandidate(11, "hdr_auto", listOf("HDR Auto"), 400, 420, "hdr_bar", true),
            FlashNodeCandidate(12, "hdr_on", listOf("HDR On"), 600, 420, "hdr_bar", true),
            // Actual HyperOS 4 expanded flash tray: [Off, Automatic, On, Fill light]
            FlashNodeCandidate(1, "item_0", listOf("Turn off flash"), 180, 210, "top_config_expand", true),
            FlashNodeCandidate(2, "item_1", listOf("Automatic"), 400, 210, "top_config_expand", true),
            FlashNodeCandidate(3, "item_2", listOf("Turn on flash"), 620, 210, "top_config_expand", true),
            FlashNodeCandidate(4, "item_3", listOf("Fill light"), 840, 210, "top_config_expand", true),
        )

        val onTarget = ShutterbeamFlashParser.selectExpandedTrayTarget(
            candidates = candidates,
            desiredOn = true,
            originY = 140,
            isXiaomiHyperOs = true,
        )
        assertNotNull(onTarget)
        assertEquals(3, onTarget.id)

        val offTarget = ShutterbeamFlashParser.selectExpandedTrayTarget(
            candidates = candidates,
            desiredOn = false,
            originY = 140,
            isXiaomiHyperOs = true,
        )
        assertNotNull(offTarget)
        assertEquals(1, offTarget.id)
    }

    @Test
    fun `HyperOS 4 unlabeled 4-icon and 3-icon newly-appeared trays select index 2 for On and index 0 for Off`() {
        val tray4 = listOf(
            FlashNodeCandidate(101, "", emptyList(), 700, 220, "expand_row", true, isNewAfterTap = true),
            FlashNodeCandidate(102, "", emptyList(), 150, 220, "expand_row", true, isNewAfterTap = true),
            FlashNodeCandidate(103, "", emptyList(), 510, 220, "expand_row", true, isNewAfterTap = true),
            FlashNodeCandidate(104, "", emptyList(), 330, 220, "expand_row", true, isNewAfterTap = true),
        )
        // Sorted left-to-right: 102(Off), 104(Auto), 103(On), 101(Torch)
        assertEquals(103, ShutterbeamFlashParser.selectExpandedTrayTarget(tray4, desiredOn = true, originY = 150, isXiaomiHyperOs = true)?.id)
        assertEquals(102, ShutterbeamFlashParser.selectExpandedTrayTarget(tray4, desiredOn = false, originY = 150, isXiaomiHyperOs = true)?.id)

        val tray3 = tray4.filter { it.id != 101 }
        // Sorted left-to-right: 102(Off), 104(Auto), 103(On)
        assertEquals(103, ShutterbeamFlashParser.selectExpandedTrayTarget(tray3, desiredOn = true, originY = 150, isXiaomiHyperOs = true)?.id)
        assertEquals(102, ShutterbeamFlashParser.selectExpandedTrayTarget(tray3, desiredOn = false, originY = 150, isXiaomiHyperOs = true)?.id)

        // Non-Xiaomi camera without container hint must NOT trigger blind positional fallback
        val plain = tray3.map { it.copy(parentKey = "row_1") }
        assertNull(ShutterbeamFlashParser.selectExpandedTrayTarget(plain, desiredOn = true, originY = 150, isXiaomiHyperOs = false))
    }

    @Test
    fun `single-button screen yields no expanded tray cluster`() {
        val single = listOf(
            FlashNodeCandidate(1, "com.android.camera:id/v9_top_config_flash", listOf("Flash: Automatic"), 180, 140, "top_bar", true),
            FlashNodeCandidate(2, "com.android.camera:id/hdr_btn", listOf("HDR Off"), 420, 140, "top_bar", true),
        )
        assertTrue(ShutterbeamFlashParser.findExpandedTrayCluster(single, originY = 140).isEmpty())
        assertNull(ShutterbeamFlashParser.selectExpandedTrayTarget(single, desiredOn = true, originY = 140, isXiaomiHyperOs = true))
    }
}
