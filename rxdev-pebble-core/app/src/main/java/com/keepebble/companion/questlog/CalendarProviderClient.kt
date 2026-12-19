package com.keepebble.companion.questlog

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import com.keepebble.core.questlog.QuestLogProtocol
import com.keepebble.core.questlog.TodoIntegrationsClient

/**
 * Reads upcoming Android Calendar events over the next 14 days via CalendarContract.Instances.
 * Requires runtime READ_CALENDAR permission.
 */
object CalendarProviderClient {

    fun hasCalendarPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CALENDAR,
        ) == PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    fun fetchUpcomingEvents(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        daysAhead: Int = 14,
        maxEvents: Int = 20,
    ): List<QuestLogProtocol.QuestItem> {
        if (!hasCalendarPermission(context)) return emptyList()

        val startMs = nowMs - 15 * 60_000L
        val endMs = nowMs + daysAhead * 24L * 60L * 60_000L
        val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(builder, startMs)
        ContentUris.appendId(builder, endMs)

        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.DESCRIPTION,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.ALL_DAY,
        )

        val out = ArrayList<QuestLogProtocol.QuestItem>(maxEvents)
        runCatching {
            context.contentResolver.query(
                builder.build(),
                projection,
                null,
                null,
                "${CalendarContract.Instances.BEGIN} ASC",
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(CalendarContract.Instances.EVENT_ID)
                val titleIdx = cursor.getColumnIndex(CalendarContract.Instances.TITLE)
                val descIdx = cursor.getColumnIndex(CalendarContract.Instances.DESCRIPTION)
                val beginIdx = cursor.getColumnIndex(CalendarContract.Instances.BEGIN)
                val locIdx = cursor.getColumnIndex(CalendarContract.Instances.EVENT_LOCATION)

                while (cursor.moveToNext() && out.size < maxEvents) {
                    val eventId = if (idIdx >= 0) cursor.getLong(idIdx) else 0L
                    val title = (if (titleIdx >= 0) cursor.getString(titleIdx) else null)?.trim().orEmpty()
                    if (title.isEmpty()) continue
                    val desc = (if (descIdx >= 0) cursor.getString(descIdx) else null)?.trim().orEmpty()
                    val begin = if (beginIdx >= 0) cursor.getLong(beginIdx) else nowMs
                    val rawLoc = (if (locIdx >= 0) cursor.getString(locIdx) else null)?.trim()?.takeIf { it.isNotEmpty() }
                    val (dueLabel, overdue) = TodoIntegrationsClient.formatDueLabel(begin, nowMs)

                    out.add(
                        QuestLogProtocol.QuestItem(
                            id = "cal_${eventId}_$begin",
                            title = title,
                            description = desc,
                            source = QuestLogProtocol.QuestSource.CALENDAR,
                            dueEpochMs = begin,
                            dueLabel = dueLabel,
                            isOverdue = overdue,
                            rawLocationHint = rawLoc,
                        ),
                    )
                }
            }
        }
        return out
    }
}
