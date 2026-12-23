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

    private data class RawMessageEntry(
        val dateMs: Long,
        val senderKey: String,
        val formatted: String,
        val fromSavedContact: Boolean,
        val isSent: Boolean,
    )

    private val spamHints = Regex(
        "(unsubscribe|promo|otp|verification code|your code is|security code|one[- ]time|2fa|bank alert|shipped|delivery update|out for delivery|reply stop|txt stop|text stop|msg&data rates|automsg|do not reply|noreply)",
        RegexOption.IGNORE_CASE,
    )

    fun readRecentSavedContactSms(
        context: Context,
        daysBack: Int = 21,
        maxMessages: Int = 250,
    ): List<String> {
        if (!hasSmsPerm(context)) return emptyList()
        val cutoffMs = System.currentTimeMillis() - daysBack * 24L * 60L * 60L * 1000L
        val cutoffSec = cutoffMs / 1000L
        val fmt = SimpleDateFormat("MMM d", Locale.US)
        val hasContacts = hasContactsPerm(context)
        val contactCache = mutableMapOf<String, String?>()

        fun resolveContact(addr: String): String? {
            if (!hasContacts || addr.isBlank() || addr.equals("insert-address-token", ignoreCase = true)) {
                return null
            }
            val digits = addr.filter { it.isDigit() }
            val cacheKey = if (digits.length >= 7) digits.takeLast(10) else addr.lowercase(Locale.US)
            if (contactCache.containsKey(cacheKey)) return contactCache[cacheKey]
            val found = lookupContactName(context, addr)
            contactCache[cacheKey] = found
            return found
        }

        val contactMatched = mutableListOf<RawMessageEntry>()
        val personalFallback = mutableListOf<RawMessageEntry>()
        val seen = HashSet<String>()

        fun considerMessage(addrRaw: String, bodyRaw: String, dateMs: Long, isSent: Boolean) {
            if (dateMs < cutoffMs) return
            val addr = addrRaw.trim()
            val body = bodyRaw.replace(Regex("\\s+"), " ").trim()
            if (addr.isEmpty() || addr.equals("insert-address-token", ignoreCase = true)) return
            if (body.length < 4 || spamHints.containsMatchIn(body)) return

            val contactName = resolveContact(addr)
            val isPersonal = isPersonalPhoneNumber(addr)
            if (contactName == null && !isPersonal) return

            val digits = addr.filter { it.isDigit() }
            val senderKey = if (digits.length >= 7) digits.takeLast(10) else addr.lowercase(Locale.US)
            val dedupeKey = "${dateMs / 60_000L}|$isSent|$senderKey|${body.take(48).lowercase(Locale.US)}"
            if (!seen.add(dedupeKey)) return

            val label = contactName ?: addr
            val line = if (isSent) {
                "[${fmt.format(Date(dateMs))}] Me (to $label): ${body.take(240)}"
            } else {
                "[${fmt.format(Date(dateMs))}] $label: ${body.take(240)}"
            }
            val entry = RawMessageEntry(
                dateMs = dateMs,
                senderKey = senderKey,
                formatted = line,
                fromSavedContact = contactName != null,
                isSent = isSent,
            )
            if (contactName != null) {
                if (contactMatched.size < maxMessages * 2) contactMatched.add(entry)
            } else {
                if (personalFallback.size < maxMessages) personalFallback.add(entry)
            }
        }

        // 1) Read SMS inbox & sent messages from the past `daysBack` days (no tiny 250-row cutoff).
        runCatching {
            val smsUri = Telephony.Sms.CONTENT_URI
            context.contentResolver.query(
                smsUri,
                arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.TYPE),
                "${Telephony.Sms.DATE} >= ? AND ${Telephony.Sms.TYPE} IN (?, ?)",
                arrayOf(
                    cutoffMs.toString(),
                    Telephony.Sms.MESSAGE_TYPE_INBOX.toString(),
                    Telephony.Sms.MESSAGE_TYPE_SENT.toString(),
                ),
                "${Telephony.Sms.DATE} DESC",
            )?.use { c ->
                var scanned = 0
                while (c.moveToNext() && scanned < 5000) {
                    scanned++
                    val addr = c.getString(0).orEmpty()
                    val body = c.getString(1).orEmpty()
                    val dateMs = c.getLong(2)
                    val type = c.getInt(3)
                    considerMessage(
                        addrRaw = addr,
                        bodyRaw = body,
                        dateMs = dateMs,
                        isSent = (type == Telephony.Sms.MESSAGE_TYPE_SENT),
                    )
                }
            }
        }

        // 2) Read MMS / RCS text messages from the past `daysBack` days (date is stored in seconds).
        runCatching {
            val mmsUri = Telephony.Mms.CONTENT_URI
            context.contentResolver.query(
                mmsUri,
                arrayOf(Telephony.Mms._ID, Telephony.Mms.DATE, Telephony.Mms.MESSAGE_BOX),
                "${Telephony.Mms.DATE} >= ? AND ${Telephony.Mms.MESSAGE_BOX} IN (?, ?)",
                arrayOf(
                    cutoffSec.toString(),
                    Telephony.Mms.MESSAGE_BOX_INBOX.toString(),
                    Telephony.Mms.MESSAGE_BOX_SENT.toString(),
                ),
                "${Telephony.Mms.DATE} DESC",
            )?.use { c ->
                var scanned = 0
                while (c.moveToNext() && scanned < 2000) {
                    scanned++
                    val mmsId = c.getLong(0)
                    val dateMs = c.getLong(1) * 1000L
                    val msgBox = c.getInt(2)
                    val isSent = (msgBox == Telephony.Mms.MESSAGE_BOX_SENT)
                    val body = readMmsPlainText(context, mmsId)
                    if (body.length < 4 || spamHints.containsMatchIn(body)) continue
                    val addrs = readMmsAddresses(context, mmsId, isSent)
                    val bestAddr = if (isSent && hasContacts) {
                        addrs.firstOrNull { resolveContact(it) != null } ?: addrs.firstOrNull().orEmpty()
                    } else {
                        addrs.firstOrNull().orEmpty()
                    }
                    considerMessage(
                        addrRaw = bestAddr,
                        bodyRaw = body,
                        dateMs = dateMs,
                        isSent = isSent,
                    )
                }
            }
        }

        val chosen = if (contactMatched.isNotEmpty()) contactMatched else personalFallback
        return chosen
            .sortedByDescending { it.dateMs }
            .take(maxMessages)
            .map { it.formatted }
    }

    private fun readMmsAddresses(context: Context, mmsId: Long, isSent: Boolean): List<String> {
        val targetType = if (isSent) 151 else 137 // PduHeaders.TO = 151, FROM = 137
        val uri = Uri.parse("content://mms/$mmsId/addr")
        val out = mutableListOf<String>()
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(Telephony.Mms.Addr.ADDRESS, Telephony.Mms.Addr.TYPE),
                "${Telephony.Mms.Addr.TYPE} = ?",
                arrayOf(targetType.toString()),
                null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val addr = c.getString(0)?.trim().orEmpty()
                    if (addr.isNotEmpty() && !addr.equals("insert-address-token", ignoreCase = true)) {
                        out.add(addr)
                    }
                }
            }
        }
        return out
    }

    private fun readMmsPlainText(context: Context, mmsId: Long): String {
        val uri = Uri.parse("content://mms/$mmsId/part")
        val sb = StringBuilder()
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(Telephony.Mms.Part._ID, Telephony.Mms.Part.CONTENT_TYPE, Telephony.Mms.Part.TEXT, Telephony.Mms.Part._DATA),
                "${Telephony.Mms.Part.CONTENT_TYPE} = ?",
                arrayOf("text/plain"),
                null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val partId = c.getString(0)
                    val inlineText = c.getString(2)
                    val dataPath = c.getString(3)
                    val chunk = if (!dataPath.isNullOrBlank() && !partId.isNullOrBlank()) {
                        runCatching {
                            context.contentResolver.openInputStream(Uri.parse("content://mms/part/$partId"))
                                ?.bufferedReader(Charsets.UTF_8)
                                ?.use { it.readText() }
                        }.getOrNull().orEmpty()
                    } else {
                        inlineText.orEmpty()
                    }
                    if (chunk.isNotBlank()) {
                        if (sb.isNotEmpty()) sb.append(' ')
                        sb.append(chunk.trim())
                    }
                }
            }
        }
        return sb.toString()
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
