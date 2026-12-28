package com.keepebble.core.obelisk

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ObeliskFastPathParserTest {

    @Test
    fun `parses timers in minutes seconds hours and word numbers`() {
        assertEquals(
            FastPathIntent.SetTimer(600, ""),
            ObeliskFastPathParser.parse("Set a 10 minute timer"),
        )
        assertEquals(
            FastPathIntent.SetTimer(600, "Pasta"),
            ObeliskFastPathParser.parse("10 min pasta timer"),
        )
        assertEquals(
            FastPathIntent.SetTimer(45, ""),
            ObeliskFastPathParser.parse("timer for 45 seconds"),
        )
        assertEquals(
            FastPathIntent.SetTimer(5400, ""),
            ObeliskFastPathParser.parse("set timer for 1 hour 30 minutes"),
        )
        assertEquals(
            FastPathIntent.SetTimer(300, ""),
            ObeliskFastPathParser.parse("five minute timer"),
        )
        assertEquals(
            FastPathIntent.SetTimer(1800, ""),
            ObeliskFastPathParser.parse("set a half an hour timer"),
        )
    }

    @Test
    fun `parses alarms accurately with am pm and relative hour`() {
        assertEquals(
            FastPathIntent.SetAlarm(14, 0, ""),
            ObeliskFastPathParser.parse("Set an alarm for 2pm"),
        )
        assertEquals(
            FastPathIntent.SetAlarm(7, 30, ""),
            ObeliskFastPathParser.parse("alarm for 7:30 am"),
        )
        assertEquals(
            FastPathIntent.SetAlarm(18, 15, ""),
            ObeliskFastPathParser.parse("wake me up at 6:15", nowHour24 = 12, nowMinute = 0),
        )
        assertEquals(
            FastPathIntent.SetAlarm(6, 15, ""),
            ObeliskFastPathParser.parse("wake me up at 6:15", nowHour24 = 5, nowMinute = 0),
        )
    }

    @Test
    fun `parses ringer flashlight and pebble app launches`() {
        assertEquals(
            FastPathIntent.SetRinger(ObeliskRingerMode.SILENT),
            ObeliskFastPathParser.parse("Mute my phone"),
        )
        assertEquals(
            FastPathIntent.SetRinger(ObeliskRingerMode.VIBRATE),
            ObeliskFastPathParser.parse("put my phone on vibrate"),
        )
        assertEquals(
            FastPathIntent.SetRinger(ObeliskRingerMode.NORMAL),
            ObeliskFastPathParser.parse("unmute phone"),
        )
        assertEquals(
            FastPathIntent.SetRinger(ObeliskRingerMode.DND),
            ObeliskFastPathParser.parse("turn on do not disturb"),
        )
        assertEquals(
            FastPathIntent.ToggleFlashlight(true),
            ObeliskFastPathParser.parse("turn on flashlight"),
        )
        assertEquals(
            FastPathIntent.ToggleFlashlight(false),
            ObeliskFastPathParser.parse("flashlight off"),
        )
        assertEquals(
            FastPathIntent.LaunchPebbleApp("Clairvoyance"),
            ObeliskFastPathParser.parse("open clairvoyance", knownAppNames = listOf("Clairvoyance", "Keepebble")),
        )
        assertNull(
            ObeliskFastPathParser.parse("open sesame", knownAppNames = listOf("Clairvoyance", "Keepebble")),
        )
    }

    @Test
    fun `parses pebble quick toggles and watchapp aliases`() {
        assertEquals(
            FastPathIntent.LaunchPebbleApp("Quiet Time"),
            ObeliskFastPathParser.parse("turn on quiet time"),
        )
        assertEquals(
            FastPathIntent.LaunchPebbleApp("Clear Notifs"),
            ObeliskFastPathParser.parse("clear watch notifications"),
        )
        assertEquals(
            FastPathIntent.LaunchPebbleApp("Backlight"),
            ObeliskFastPathParser.parse("toggle backlight"),
        )
        assertEquals(
            FastPathIntent.LaunchPebbleApp("Shutterbeam"),
            ObeliskFastPathParser.parse("take a picture"),
        )
        assertEquals(
            FastPathIntent.LaunchPebbleApp("Timer+"),
            ObeliskFastPathParser.parse("open timer", knownAppNames = listOf("Timer+", "Keepebble")),
        )
        assertEquals(
            FastPathIntent.LaunchPebbleApp("Keepebble"),
            ObeliskFastPathParser.parse("open grocery list", knownAppNames = listOf("Keepebble", "Clairvoyance")),
        )
    }

    @Test
    fun `defers questions multi-intent and personal context commands to Gemini`() {
        assertNull(ObeliskFastPathParser.parse("What did Amy tell me to do when I get home?"))
        assertNull(ObeliskFastPathParser.parse("Set a 10 minute timer and mute my phone"))
        assertNull(ObeliskFastPathParser.parse("Remind me to buy milk in 10 minutes"))
        assertNull(ObeliskFastPathParser.parse("Text Amy I will be home soon"))
        assertNull(ObeliskFastPathParser.parse("How many minutes are in an hour"))
        assertTrue(ObeliskFastPathParser.formatDurationShort(5400) == "1h 30m")
        assertTrue(ObeliskFastPathParser.formatTime12h(14, 0) == "2:00 PM")
    }
}
