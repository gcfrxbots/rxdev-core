package com.keepebble.core.shutterbeam

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ShutterbeamFlashParserTest {

    @Test
    fun `parseFlashMode classifies TORCH and Flashlight strictly as TORCH never ON`() {
        assertEquals(FlashMode.TORCH, ShutterbeamFlashParser.parseFlashMode(listOf("Torch")))
        assertEquals(FlashMode.TORCH, ShutterbeamFlashParser.parseFlashMode(listOf("Flashlight")))
        assertEquals(FlashMode.TORCH, ShutterbeamFlashParser.parseFlashMode(listOf("Flashlight on")))
        assertEquals(FlashMode.TORCH, ShutterbeamFlashParser.parseFlashMode(listOf("Fill light")))
        assertEquals(FlashMode.TORCH, ShutterbeamFlashParser.parseFlashMode(listOf("Always on")))
        assertEquals(FlashMode.TORCH, ShutterbeamFlashParser.parseFlashMode(listOf("Stay on")))
        assertEquals(FlashMode.TORCH, ShutterbeamFlashParser.parseFlashMode(listOf("Soft light")))
        assertEquals(FlashMode.TORCH, ShutterbeamFlashParser.parseFlashMode(listOf("Constant light")))
        assertEquals(FlashMode.TORCH, ShutterbeamFlashParser.parseFlashMode(listOf("Continuous")))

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
    fun `HyperOS 4 labeled 4-button expanded tray picks On or Off and ignores Automatic, Flashlight, and HDR`() {
        val candidates = listOf(
            // Unrelated HDR row farther down
            FlashNodeCandidate(10, "hdr_off", listOf("HDR Off"), 200, 520, "hdr_bar", true),
            FlashNodeCandidate(11, "hdr_auto", listOf("HDR Auto"), 400, 520, "hdr_bar", true),
            FlashNodeCandidate(12, "hdr_on", listOf("HDR On"), 600, 520, "hdr_bar", true),
            // Non-flash controls & Close button in top bar
            FlashNodeCandidate(20, "close_btn", listOf("Close"), 980, 140, "top_bar", true),
            FlashNodeCandidate(21, "leica_btn", listOf("Leica Vibrant"), 860, 140, "top_bar", true),
            // Actual HyperOS 4 expanded flash tray: [Off, Automatic, On, Flashlight]
            FlashNodeCandidate(1, "item_0", listOf("Turn off flash"), 120, 210, "top_config_expand", true),
            FlashNodeCandidate(2, "item_1", listOf("Automatic"), 390, 210, "top_config_expand", true),
            FlashNodeCandidate(3, "item_2", listOf("Turn on flash"), 660, 210, "top_config_expand", true),
            FlashNodeCandidate(4, "item_3", listOf("Flashlight"), 930, 210, "top_config_expand", true),
        )

        val onSel = ShutterbeamFlashParser.selectExpandedTray(
            candidates = candidates,
            desiredOn = true,
            originX = 120,
            originY = 140,
            isXiaomiHyperOs = true,
        )
        assertNotNull(onSel)
        assertEquals(3, onSel.target.id)
        assertEquals(2, onSel.pickedIndex)
        assertEquals("semantic", onSel.source)

        val offSel = ShutterbeamFlashParser.selectExpandedTray(
            candidates = candidates,
            desiredOn = false,
            originX = 120,
            originY = 140,
            isXiaomiHyperOs = true,
        )
        assertNotNull(offSel)
        assertEquals(1, offSel.target.id)
        assertEquals(0, offSel.pickedIndex)
    }

    @Test
    fun `regression - in-place HyperOS 4 unlabeled tray where Off reuses closed rect still picks index 2 On and index 0 Off`() {
        // Exact v2.3.5 bug scenario: index 0 (Off) occupies the SAME rect as the collapsed button
        // so isNewAfterTap == false, while [1]=Auto, [2]=On, [3]=Torch are isNewAfterTap == true!
        val candidates = listOf(
            FlashNodeCandidate(1, "", emptyList(), 120, 140, "top_config_expand", true, isNewAfterTap = false),
            FlashNodeCandidate(2, "", emptyList(), 390, 140, "top_config_expand", true, isNewAfterTap = true),
            FlashNodeCandidate(3, "", emptyList(), 660, 140, "top_config_expand", true, isNewAfterTap = true),
            FlashNodeCandidate(4, "", emptyList(), 930, 140, "top_config_expand", true, isNewAfterTap = true),
        )

        val onSel = ShutterbeamFlashParser.selectExpandedTray(
            candidates = candidates,
            desiredOn = true,
            originX = 120,
            originY = 140,
            isXiaomiHyperOs = true,
        )
        assertNotNull(onSel)
        assertEquals(4, onSel.trayItems.size)
        assertEquals(3, onSel.target.id) // MUST be On (index 2), NOT Torch (id 4)!
        assertEquals(2, onSel.pickedIndex)

        val offSel = ShutterbeamFlashParser.selectExpandedTray(
            candidates = candidates,
            desiredOn = false,
            originX = 120,
            originY = 140,
            isXiaomiHyperOs = true,
        )
        assertNotNull(offSel)
        assertEquals(1, offSel.target.id) // MUST be Off (index 0), NOT Auto (id 2)!
        assertEquals(0, offSel.pickedIndex)
    }

    @Test
    fun `high-DPI dropdown tray 240px below originY is matched cleanly`() {
        val candidates = listOf(
            FlashNodeCandidate(1, "", listOf("Off"), 120, 380, "expand_menu", true, isNewAfterTap = true),
            FlashNodeCandidate(2, "", listOf("Automatic"), 390, 380, "expand_menu", true, isNewAfterTap = true),
            FlashNodeCandidate(3, "", listOf("On"), 660, 380, "expand_menu", true, isNewAfterTap = true),
            FlashNodeCandidate(4, "", listOf("Torch"), 930, 380, "expand_menu", true, isNewAfterTap = true),
        )

        val onSel = ShutterbeamFlashParser.selectExpandedTray(
            candidates = candidates,
            desiredOn = true,
            originX = 120,
            originY = 140,
            rowTolerancePx = 420,
            isXiaomiHyperOs = true,
        )
        assertNotNull(onSel)
        assertEquals(3, onSel.target.id)

        val offSel = ShutterbeamFlashParser.selectExpandedTray(
            candidates = candidates,
            desiredOn = false,
            originX = 120,
            originY = 140,
            rowTolerancePx = 420,
            isXiaomiHyperOs = true,
        )
        assertNotNull(offSel)
        assertEquals(1, offSel.target.id)
    }

    @Test
    fun `partial-label HyperOS tray deduces ambiguous Flash item as ON`() {
        val candidates = listOf(
            FlashNodeCandidate(1, "item_0", listOf("Flash off"), 120, 210, "top_config_expand", true),
            FlashNodeCandidate(2, "item_1", listOf("Automatic"), 390, 210, "top_config_expand", true),
            FlashNodeCandidate(3, "item_2", listOf("Flash"), 660, 210, "top_config_expand", true),
            FlashNodeCandidate(4, "item_3", listOf("Flashlight"), 930, 210, "top_config_expand", true),
        )

        val onSel = ShutterbeamFlashParser.selectExpandedTray(
            candidates = candidates,
            desiredOn = true,
            originX = 120,
            originY = 140,
            isXiaomiHyperOs = true,
        )
        assertNotNull(onSel)
        assertEquals(3, onSel.target.id) // Deduced as ON!
        assertEquals("semantic", onSel.source)

        val offSel = ShutterbeamFlashParser.selectExpandedTray(
            candidates = candidates,
            desiredOn = false,
            originX = 120,
            originY = 140,
            isXiaomiHyperOs = true,
        )
        assertNotNull(offSel)
        assertEquals(1, offSel.target.id)
    }

    @Test
    fun `corrective retry with avoidCenterX skips Torch and lands strictly on On or Off`() {
        val unlabeledTray = listOf(
            FlashNodeCandidate(1, "", emptyList(), 120, 210, "top_config_expand", true, isNewAfterTap = true),
            FlashNodeCandidate(2, "", emptyList(), 390, 210, "top_config_expand", true, isNewAfterTap = true),
            FlashNodeCandidate(3, "", emptyList(), 660, 210, "top_config_expand", true, isNewAfterTap = true),
            FlashNodeCandidate(4, "", emptyList(), 930, 210, "top_config_expand", true, isNewAfterTap = true),
        )

        val retryOn = ShutterbeamFlashParser.selectExpandedTray(
            candidates = unlabeledTray,
            desiredOn = true,
            originX = 120,
            originY = 140,
            isXiaomiHyperOs = true,
            avoidCenterX = 930, // Previously hit Torch!
        )
        assertNotNull(retryOn)
        assertEquals(3, retryOn.target.id) // Picks On (x=660)
        assertEquals("positional-retry", retryOn.source)

        val retryOff = ShutterbeamFlashParser.selectExpandedTray(
            candidates = unlabeledTray,
            desiredOn = false,
            originX = 120,
            originY = 140,
            isXiaomiHyperOs = true,
            avoidCenterX = 930,
        )
        assertNotNull(retryOff)
        assertEquals(1, retryOff.target.id) // Picks Off (x=120)
    }

    @Test
    fun `non-Xiaomi camera without container hint does not trigger positional fallback`() {
        val plain = listOf(
            FlashNodeCandidate(1, "", emptyList(), 150, 220, "row_1", true, isNewAfterTap = true),
            FlashNodeCandidate(2, "", emptyList(), 330, 220, "row_1", true, isNewAfterTap = true),
            FlashNodeCandidate(3, "", emptyList(), 510, 220, "row_1", true, isNewAfterTap = true),
        )
        assertNull(
            ShutterbeamFlashParser.selectExpandedTray(
                candidates = plain,
                desiredOn = true,
                originX = 150,
                originY = 150,
                isXiaomiHyperOs = false,
            ),
        )
    }

    @Test
    fun `single-button screen yields no expanded tray cluster`() {
        val single = listOf(
            FlashNodeCandidate(1, "com.android.camera:id/v9_top_config_flash", listOf("Flash: Automatic"), 180, 140, "top_bar", true),
            FlashNodeCandidate(2, "com.android.camera:id/hdr_btn", listOf("HDR Off"), 420, 140, "top_bar", true),
        )
        assertTrue(ShutterbeamFlashParser.findExpandedTrayCluster(single, originY = 140).isEmpty())
        assertNull(
            ShutterbeamFlashParser.selectExpandedTray(
                candidates = single,
                desiredOn = true,
                originX = 180,
                originY = 140,
                isXiaomiHyperOs = true,
            ),
        )
    }
}
