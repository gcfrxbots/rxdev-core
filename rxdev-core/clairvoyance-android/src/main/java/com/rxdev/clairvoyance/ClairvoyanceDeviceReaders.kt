package com.rxdev.clairvoyance

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.Telephony
import androidx.core.content.ContextCompat
import com.keepebble.core.questlog.TodoIntegrationsClient
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object ClairvoyanceDeviceReaders {

    fun hasPerm(context: Context, perm: String): Boolean =
        ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED

    fun hasCalendarPerm(context: Context): Boolean = hasPerm(context, Manifest.permission.READ_CALENDAR)
    fun hasSmsPerm(context: Context): Boolean = hasPerm(context, Manifest.permission.READ_SMS)
    fun hasContactsPerm(context: Context): Boolean = hasPerm(context, Manifest.permission.READ_CONTACTS)
    fun hasLocationPerm(context: Context): Boolean =
        hasPerm(context, Manifest.permission.ACCESS_FINE_LOCATION) ||
            hasPerm(context, Manifest.permission.ACCESS_COARSE_LOCATION)

    data class DeviceCalendarInfo(
        val id: Long,
        val displayName: String,
        val accountName: String,
    )

    private val reminderTitleRegex = Regex(
        """^(\s*reminder\s*[:\-]|\s*remind(\s+me)?\b)|\[reminder]""",
        RegexOption.IGNORE_CASE,
    )

    fun isReminderLikeTitle(title: String): Boolean = reminderTitleRegex.containsMatchIn(title)

    fun readAvailableCalendars(context: Context): List<DeviceCalendarInfo> {
        if (!hasCalendarPerm(context)) return emptyList()
        val out = mutableListOf<DeviceCalendarInfo>()
        runCatching {
            context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                arrayOf(
                    CalendarContract.Calendars._ID,
                    CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
                    CalendarContract.Calendars.ACCOUNT_NAME,
                ),
                "${CalendarContract.Calendars.VISIBLE} = 1",
                null,
                "${CalendarContract.Calendars.CALENDAR_DISPLAY_NAME} ASC",
            )?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val name = c.getString(1)?.trim().orEmpty().ifBlank { "Calendar $id" }
                    val acct = c.getString(2)?.trim().orEmpty()
                    out.add(DeviceCalendarInfo(id = id, displayName = name, accountName = acct))
                }
            }
        }
        return out
    }

    fun readUpcomingCalendar(
        context: Context,
        daysAhead: Int = 14,
        excludedCalendarIds: Set<Long> = emptySet(),
    ): List<CvQuest> {
        if (!hasCalendarPerm(context)) return emptyList()
        val now = System.currentTimeMillis()
        val end = now + daysAhead * 24L * 60L * 60L * 1000L
        val out = mutableListOf<CvQuest>()
        val uriBuilder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        android.content.ContentUris.appendId(uriBuilder, now)
        android.content.ContentUris.appendId(uriBuilder, end)
        val proj = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.DESCRIPTION,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.CALENDAR_ID,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.CALENDAR_DISPLAY_NAME,
        )
        runCatching {
            context.contentResolver.query(
                uriBuilder.build(),
                proj,
                null,
                null,
                "${CalendarContract.Instances.BEGIN} ASC",
            )?.use { c ->
                while (c.moveToNext() && out.size < 40) {
                    val eid = c.getLong(0)
                    val title = c.getString(1)?.trim().orEmpty()
                    if (title.isEmpty()) continue
                    val desc = c.getString(2)?.trim().orEmpty()
                    val beginMs = c.getLong(3)
                    val locStr = c.getString(4)?.trim().orEmpty()
                    val calId = c.getLong(5)
                    if (calId in excludedCalendarIds) continue
                    val allDay = c.getInt(6) == 1
                    val calName = c.getString(7)?.trim().orEmpty()
                    val entryType = when {
                        calName.contains("reminder", ignoreCase = true) || isReminderLikeTitle(title) -> "reminder"
                        calName.contains("task", ignoreCase = true) -> "task"
                        allDay || calName.contains("holiday", ignoreCase = true) || calName.contains("birthday", ignoreCase = true) -> "all_day"
                        else -> "event"
                    }
                    val (dueLabel, _) = TodoIntegrationsClient.formatDueLabel(beginMs, now)
                    out.add(
                        CvQuest(
                            id = "cal_${eid}_$beginMs",
                            title = title,
                            notes = desc.take(200),
                            source = "calendar",
                            dueEpochMs = beginMs,
                            dueLabel = dueLabel,
                            importance = 3,
                            location = if (locStr.isNotBlank()) CvPlace(locStr.take(40), 0.0, 0.0) else null,
                            entryType = entryType,
                            calendarId = calId,
                        ),
                    )
                }
            }
        }
        return out
    }

    fun readRecentSavedContactSms(context: Context, daysBack: Int = 14, maxMessages: Int = 30): List<String> {
        if (!hasSmsPerm(context)) return emptyList()
        val cutoff = System.currentTimeMillis() - daysBack * 24L * 60L * 60L * 1000L
        val fmt = SimpleDateFormat("MMM d", Locale.US)
        val spamHints = Regex("(unsubscribe|promo|otp|verification code|your code is|bank alert|shipped|delivery update|reply stop)", RegexOption.IGNORE_CASE)
        val hasContacts = hasContactsPerm(context)
        val contactMatched = mutableListOf<String>()
        val personalFallback = mutableListOf<String>()
        runCatching {
            context.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
                "${Telephony.Sms.DATE} >= ?",
                arrayOf(cutoff.toString()),
                "${Telephony.Sms.DATE} DESC",
            )?.use { c ->
                var scanned = 0
                while (c.moveToNext() && contactMatched.size < maxMessages && scanned < 250) {
                    scanned++
                    val addr = c.getString(0)?.trim().orEmpty()
                    val body = c.getString(1)?.trim().orEmpty()
                    val dateMs = c.getLong(2)
                    if (body.length < 4 || spamHints.containsMatchIn(body)) continue
                    val contactName = if (hasContacts) lookupContactName(context, addr) else null
                    if (contactName != null) {
                        contactMatched.add("[${fmt.format(Date(dateMs))}] $contactName: ${body.take(180)}")
                    } else if (personalFallback.size < maxMessages && isPersonalPhoneNumber(addr)) {
                        personalFallback.add("[${fmt.format(Date(dateMs))}] $addr: ${body.take(180)}")
                    }
                }
            }
        }
        return if (contactMatched.isNotEmpty()) contactMatched else personalFallback
    }

    private fun isPersonalPhoneNumber(addr: String): Boolean {
        if (addr.any { it.isLetter() }) return false
        val digits = addr.filter { it.isDigit() }
        return digits.length in 10..15
    }

    private fun lookupContactName(context: Context, phone: String): String? {
        if (!hasContactsPerm(context) || phone.isBlank()) return null
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(phone))
        return runCatching {
            context.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0)?.trim()?.takeIf { it.isNotEmpty() } else null }
        }.getOrNull()
    }

    fun readContactAddresses(context: Context, maxEntries: Int = 20): List<String> {
        if (!hasContactsPerm(context)) return emptyList()
        val out = mutableListOf<String>()
        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.StructuredPostal.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.StructuredPostal.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.StructuredPostal.FORMATTED_ADDRESS,
                ),
                null,
                null,
                null,
            )?.use { c ->
                while (c.moveToNext() && out.size < maxEntries) {
                    val name = c.getString(0)?.trim().orEmpty()
                    val addr = c.getString(1)?.trim().orEmpty()
                    if (name.isNotEmpty() && addr.isNotEmpty()) {
                        out.add("$name: ${addr.replace("\n", ", ")}")
                    }
                }
            }
        }
        return out
    }
}
