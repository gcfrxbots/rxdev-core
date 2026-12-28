package com.keepebble.companion.obelisk

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.keepebble.companion.core.LaunchpadModule
import com.keepebble.companion.data.KeepRepository
import com.keepebble.companion.ui.MainActivity
import com.keepebble.core.launchpad.LaunchpadProtocol
import com.keepebble.core.obelisk.FastPathIntent
import com.keepebble.core.obelisk.ObeliskAction
import com.keepebble.core.obelisk.ObeliskFastPathParser
import com.keepebble.core.obelisk.ObeliskProtocol
import com.keepebble.core.obelisk.ObeliskRingerMode
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

data class ActionExecutionSummary(
    val badges: List<String> = emptyList(),
    val timerSec: Int = 0,
    val alarmEpochSec: Long = 0L,
    val label: String = "",
    val openedOnPhone: Boolean = false,
    val resolvedUrl: String? = null,
)

/**
 * Executes structured device, Pebble, Calendar, Google Keep, and Android handoff actions
 * requested by either ObeliskFastPathParser or ObeliskGeminiClient.
 */
class ObeliskActionExecutor(
    context: Context,
    private val keepRepository: KeepRepository,
    private val launchpadModule: LaunchpadModule,
) {
    private val appContext = context.applicationContext

    suspend fun executeFastPath(intent: FastPathIntent): Pair<String, ActionExecutionSummary> {
        return when (intent) {
            is FastPathIntent.SetTimer -> {
                val ok = startAndroidTimer(intent.seconds, intent.label)
                val shortDur = ObeliskFastPathParser.formatDurationShort(intent.seconds)
                val badge = if (intent.label.isNotBlank()) {
                    "Timer $shortDur ${intent.label}".take(ObeliskProtocol.MAX_BADGE_BYTES)
                } else {
                    "Timer $shortDur"
                }
                val reply = buildString {
                    append("Timer set for $shortDur")
                    if (intent.label.isNotBlank()) append(" (${intent.label})")
                    append(if (ok) " on watch & phone." else " on watch.")
                }
                reply to ActionExecutionSummary(
                    badges = listOf(badge),
                    timerSec = intent.seconds,
                    label = intent.label,
                )
            }

            is FastPathIntent.SetAlarm -> {
                val ok = startAndroidAlarm(intent.hour24, intent.minute, intent.label)
                val epochSec = nextAlarmEpochSec(intent.hour24, intent.minute)
                val timeStr = ObeliskFastPathParser.formatTime12h(intent.hour24, intent.minute)
                val reply = buildString {
                    append("Alarm set for $timeStr")
                    if (intent.label.isNotBlank()) append(" (${intent.label})")
                    append(if (ok) " on watch & phone." else " on watch.")
                }
                reply to ActionExecutionSummary(
                    badges = listOf("Alarm $timeStr".take(ObeliskProtocol.MAX_BADGE_BYTES)),
                    alarmEpochSec = epochSec,
                    label = intent.label,
                )
            }

            is FastPathIntent.SetRinger -> {
                val (badge, reply) = applyRingerMode(intent.mode)
                reply to ActionExecutionSummary(badges = listOf(badge))
            }

            is FastPathIntent.ToggleFlashlight -> {
                val ok = setTorch(intent.enabled)
                val stateStr = if (intent.enabled) "on" else "off"
                val reply = if (ok) "Flashlight turned $stateStr." else "Could not toggle flashlight."
                val badge = if (intent.enabled) "Light On" else "Light Off"
                reply to ActionExecutionSummary(badges = listOf(badge))
            }

            is FastPathIntent.LaunchPebbleApp -> {
                val ok = launchPebbleAppByName(intent.appName)
                val reply = if (ok) "Opening ${intent.appName} on watch." else "Could not find ${intent.appName}."
                val badge = if (ok) "Open ${intent.appName}".take(ObeliskProtocol.MAX_BADGE_BYTES) else ""
                reply to ActionExecutionSummary(badges = listOfNotNull(badge.takeIf { it.isNotEmpty() }))
            }
        }
    }

    suspend fun executeActions(
        actions: List<ObeliskAction>,
        openUrl: String? = null,
        openSearch: String? = null,
        openImageSearch: String? = null,
        openOnPhoneDetail: Boolean = false,
        turnId: Long = 0L,
        detailTitle: String = "Obelisk",
        detailBody: String = "",
        allowAutoOpen: Boolean = true,
    ): ActionExecutionSummary {
        val badges = mutableListOf<String>()
        var timerSec = 0
        var alarmEpochSec = 0L
        var label = ""
        var openedOnPhone = false
        var finalUrl: String? = openUrl?.takeIf { it.isNotBlank() }

        for (act in actions) {
            when (act.type) {
                "SET_TIMER" -> {
                    val sec = act.seconds?.coerceIn(1, 86_400) ?: continue
                    val lbl = act.label.orEmpty().take(ObeliskProtocol.MAX_LABEL_BYTES)
                    startAndroidTimer(sec, lbl)
                    if (timerSec == 0) {
                        timerSec = sec
                        label = lbl
                    }
                    badges.add("Timer ${ObeliskFastPathParser.formatDurationShort(sec)}")
                }

                "SET_ALARM" -> {
                    val h = act.hour?.coerceIn(0, 23) ?: continue
                    val m = act.minute?.coerceIn(0, 59) ?: 0
                    val lbl = act.label.orEmpty().take(ObeliskProtocol.MAX_LABEL_BYTES)
                    startAndroidAlarm(h, m, lbl)
                    if (alarmEpochSec == 0L) {
                        alarmEpochSec = nextAlarmEpochSec(h, m)
                        if (label.isEmpty()) label = lbl
                    }
                    badges.add("Alarm ${ObeliskFastPathParser.formatTime12h(h, m)}")
                }

                "SET_RINGER" -> {
                    val mode = when (act.mode) {
                        "SILENT", "MUTE" -> ObeliskRingerMode.SILENT
                        "VIBRATE" -> ObeliskRingerMode.VIBRATE
                        "DND" -> ObeliskRingerMode.DND
                        else -> ObeliskRingerMode.NORMAL
                    }
                    val (badge, _) = applyRingerMode(mode)
                    badges.add(badge)
                }

                "SET_VOLUME" -> {
                    val pct = act.volumePct?.coerceIn(0, 100) ?: continue
                    if (setMediaVolumePct(pct)) {
                        badges.add("Vol $pct%")
                    }
                }

                "TOGGLE_FLASHLIGHT" -> {
                    val en = act.enabled ?: true
                    if (setTorch(en)) {
                        badges.add(if (en) "Light On" else "Light Off")
                    }
                }

                "ADD_CALENDAR_EVENT" -> {
                    val title = act.title ?: continue
                    if (addCalendarEvent(title, act.startIso, act.durationMin ?: 60, act.location)) {
                        badges.add("Cal Added")
                    }
                }

                "ADD_KEEP_ITEM" -> {
                    val text = act.itemText ?: continue
                    if (addKeepItem(act.listName, text)) {
                        badges.add("Keep Added")
                    }
                }

                "LAUNCH_PEBBLE_APP" -> {
                    val appName = act.appName ?: continue
                    if (launchPebbleAppByName(appName)) {
                        badges.add("Open $appName".take(ObeliskProtocol.MAX_BADGE_BYTES))
                    }
                }

                "OPEN_URL" -> {
                    val u = act.url?.takeIf {
                        it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true)
                    } ?: continue
                    finalUrl = u
                }
            }
        }

        if (finalUrl == null) {
            finalUrl = when {
                !openImageSearch.isNullOrBlank() ->
                    "https://www.google.com/search?tbm=isch&q=${URLEncoder.encode(openImageSearch, "UTF-8")}"
                !openSearch.isNullOrBlank() ->
                    "https://www.google.com/search?q=${URLEncoder.encode(openSearch, "UTF-8")}"
                else -> null
            }
        }

        if (allowAutoOpen) {
            if (finalUrl != null) {
                openedOnPhone = openUrlOnPhone(finalUrl, detailTitle)
                badges.add("Opened on Phone")
            } else if (openOnPhoneDetail && turnId > 0L) {
                openedOnPhone = openDetailOnPhone(turnId, detailTitle, detailBody)
                badges.add("Opened on Phone")
            }
        }

        return ActionExecutionSummary(
            badges = badges.distinct(),
            timerSec = timerSec,
            alarmEpochSec = alarmEpochSec,
            label = label,
            openedOnPhone = openedOnPhone,
            resolvedUrl = finalUrl,
        )
    }

    fun openDetailOnPhone(turnId: Long, title: String, preview: String): Boolean {
        val intent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_OPEN_ROUTE, MainActivity.ROUTE_OBELISK)
            putExtra(MainActivity.EXTRA_OBELISK_TURN_ID, turnId)
        }
        val launched = runCatching { appContext.startActivity(intent) }.isSuccess
        postHandoffNotification(
            notifId = 5301,
            title = title.ifBlank { "Obelisk reply ready" },
            text = preview.take(180).ifBlank { "Tap to read the full response." },
            intent = intent,
        )
        return launched
    }

    fun openUrlOnPhone(url: String, title: String): Boolean {
        val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launched = runCatching { appContext.startActivity(viewIntent) }.isSuccess
        postHandoffNotification(
            notifId = 5302,
            title = "Obelisk opened a link",
            text = title.ifBlank { url },
            intent = viewIntent,
        )
        return launched
    }

    private fun startAndroidTimer(seconds: Int, label: String): Boolean {
        val primary = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label)
        }
        if (runCatching { appContext.startActivity(primary) }.isSuccess) return true
        val fallback = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label)
        }
        return runCatching { appContext.startActivity(fallback) }.isSuccess
    }

    private fun startAndroidAlarm(hour24: Int, minute: Int, label: String): Boolean {
        val primary = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(AlarmClock.EXTRA_HOUR, hour24)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label)
        }
        if (runCatching { appContext.startActivity(primary) }.isSuccess) return true
        val fallback = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(AlarmClock.EXTRA_HOUR, hour24)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label)
        }
        return runCatching { appContext.startActivity(fallback) }.isSuccess
    }

    private fun nextAlarmEpochSec(hour24: Int, minute: Int): Long {
        val cal = Calendar.getInstance()
        val nowMs = cal.timeInMillis
        cal.set(Calendar.HOUR_OF_DAY, hour24)
        cal.set(Calendar.MINUTE, minute)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        if (cal.timeInMillis <= nowMs) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis / 1000L
    }

    private fun applyRingerMode(mode: ObeliskRingerMode): Pair<String, String> {
        val audio = appContext.getSystemService(AudioManager::class.java)
            ?: return "Audio Error" to "Audio service unavailable."
        val nm = appContext.getSystemService(NotificationManager::class.java)
        val hasDnd = nm?.isNotificationPolicyAccessGranted == true

        return runCatching {
            when (mode) {
                ObeliskRingerMode.SILENT -> {
                    if (hasDnd) {
                        audio.ringerMode = AudioManager.RINGER_MODE_SILENT
                        "Phone Muted" to "Phone silenced."
                    } else {
                        audio.ringerMode = AudioManager.RINGER_MODE_VIBRATE
                        runCatching {
                            audio.setStreamVolume(AudioManager.STREAM_RING, 0, 0)
                            audio.setStreamVolume(AudioManager.STREAM_NOTIFICATION, 0, 0)
                            audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
                        }
                        "Phone Muted" to "Phone set to vibrate & muted. Grant DND access for full silent."
                    }
                }

                ObeliskRingerMode.VIBRATE -> {
                    audio.ringerMode = AudioManager.RINGER_MODE_VIBRATE
                    "Vibrate On" to "Phone set to vibrate."
                }

                ObeliskRingerMode.NORMAL -> {
                    if (hasDnd && nm?.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL) {
                        nm?.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                    }
                    audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
                    val maxRing = audio.getStreamMaxVolume(AudioManager.STREAM_RING)
                    if (audio.getStreamVolume(AudioManager.STREAM_RING) == 0 && maxRing > 0) {
                        runCatching {
                            audio.setStreamVolume(AudioManager.STREAM_RING, (maxRing / 2).coerceAtLeast(1), 0)
                        }
                    }
                    "Sound On" to "Phone unmuted."
                }

                ObeliskRingerMode.DND -> {
                    if (hasDnd && nm != null) {
                        nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
                        "DND On" to "Do Not Disturb enabled."
                    } else {
                        audio.ringerMode = AudioManager.RINGER_MODE_VIBRATE
                        "Vibrate On" to "Set to vibrate. Grant DND access in Obelisk settings."
                    }
                }
            }
        }.getOrElse { err ->
            Log.w(TAG, "Ringer change failed", err)
            "Ringer Err" to "Could not change ringer mode."
        }
    }

    private fun setMediaVolumePct(pct: Int): Boolean {
        val audio = appContext.getSystemService(AudioManager::class.java) ?: return false
        return runCatching {
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val target = ((max * pct) / 100).coerceIn(0, max)
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
            true
        }.getOrDefault(false)
    }

    private fun setTorch(enabled: Boolean): Boolean {
        val cm = appContext.getSystemService(CameraManager::class.java) ?: return false
        return runCatching {
            val camId = cm.cameraIdList.firstOrNull { id ->
                val chars = cm.getCameraCharacteristics(id)
                val back = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                back && hasFlash
            } ?: cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return false
            cm.setTorchMode(camId, enabled)
            true
        }.getOrDefault(false)
    }

    private fun addCalendarEvent(
        title: String,
        startIso: String?,
        durationMin: Int,
        location: String?,
    ): Boolean {
        val startMs = parseIsoMs(startIso) ?: (System.currentTimeMillis() + 3_600_000L)
        val endMs = startMs + durationMin.coerceIn(5, 720) * 60_000L
        val canWrite = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.WRITE_CALENDAR,
        ) == PackageManager.PERMISSION_GRANTED

        if (canWrite) {
            val inserted = runCatching {
                val calId = findPrimaryCalendarId() ?: return@runCatching false
                val values = ContentValues().apply {
                    put(CalendarContract.Events.CALENDAR_ID, calId)
                    put(CalendarContract.Events.TITLE, title)
                    put(CalendarContract.Events.DTSTART, startMs)
                    put(CalendarContract.Events.DTEND, endMs)
                    put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
                    if (!location.isNullOrBlank()) {
                        put(CalendarContract.Events.EVENT_LOCATION, location)
                    }
                }
                val uri = appContext.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
                val eventId = uri?.lastPathSegment?.toLongOrNull()
                if (eventId != null) {
                    val rem = ContentValues().apply {
                        put(CalendarContract.Reminders.EVENT_ID, eventId)
                        put(CalendarContract.Reminders.MINUTES, 15)
                        put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
                    }
                    runCatching { appContext.contentResolver.insert(CalendarContract.Reminders.CONTENT_URI, rem) }
                    true
                } else {
                    false
                }
            }.getOrDefault(false)
            if (inserted) return true
        }

        val insertIntent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(CalendarContract.Events.TITLE, title)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMs)
            if (!location.isNullOrBlank()) {
                putExtra(CalendarContract.Events.EVENT_LOCATION, location)
            }
        }
        return runCatching { appContext.startActivity(insertIntent) }.isSuccess
    }

    private fun findPrimaryCalendarId(): Long? {
        appContext.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.IS_PRIMARY),
            "${CalendarContract.Calendars.VISIBLE} = 1 AND ${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ?",
            arrayOf(CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR.toString()),
            null,
        )?.use { c ->
            var fallbackId: Long? = null
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val isPrimary = c.getInt(1) == 1
                if (isPrimary) return id
                if (fallbackId == null) fallbackId = id
            }
            return fallbackId
        }
        return null
    }

    private suspend fun addKeepItem(listName: String?, itemText: String): Boolean {
        if (!keepRepository.isSignedIn()) return false
        val lists = keepRepository.getCachedChecklists()
        if (lists.isEmpty()) return false
        val target = if (!listName.isNullOrBlank()) {
            lists.firstOrNull { it.title.equals(listName, ignoreCase = true) }
                ?: lists.firstOrNull { it.title.contains(listName, ignoreCase = true) }
        } else {
            null
        } ?: lists.firstOrNull { it.title.contains("grocer", ignoreCase = true) }
            ?: lists.firstOrNull { it.title.contains("shop", ignoreCase = true) }
            ?: lists.first()
        return keepRepository.addItemById(target.id, itemText).isSuccess
    }

    private suspend fun launchPebbleAppByName(name: String): Boolean {
        val target = name.trim()
        val presetMatch = LaunchpadProtocol.PRESETS.firstOrNull {
            it.name.equals(target, ignoreCase = true)
        } ?: LaunchpadProtocol.PRESETS.firstOrNull {
            it.name.contains(target, ignoreCase = true)
        }
        if (presetMatch != null) {
            return launchpadModule.testLaunchUuid(presetMatch.name, presetMatch.uuid)
        }
        val savedMatch = launchpadModule.uiState.value.settings.savedApps.firstOrNull {
            it.name.equals(target, ignoreCase = true) || it.name.contains(target, ignoreCase = true)
        } ?: return false
        return launchpadModule.testLaunchUuid(savedMatch.name, savedMatch.uuid)
    }

    private fun parseIsoMs(iso: String?): Long? {
        if (iso.isNullOrBlank()) return null
        return runCatching {
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.US).apply { isLenient = false }
                .parse(iso.trim().take(16))?.time
        }.getOrNull()
    }

    private fun postHandoffNotification(
        notifId: Int,
        title: String,
        text: String,
        intent: Intent,
    ) {
        val nm = appContext.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Obelisk Handoff", NotificationManager.IMPORTANCE_HIGH),
            )
        }
        val pi = PendingIntent.getActivity(
            appContext,
            notifId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notif = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(notifId, notif) }
    }

    companion object {
        private const val TAG = "ObeliskActionExecutor"
        private const val CHANNEL_ID = "obelisk_handoff"
    }
}
