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

    fun readUpcomingCalendar(context: Context, daysAhead: Int = 14): List<CvQuest> {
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
        )
        runCatching {
            context.contentResolver.query(
                uriBuilder.build(),
                proj,
                null,
                null,
                "${CalendarContract.Instances.BEGIN} ASC",
            )?.use { c ->
                while (c.moveToNext() && out.size < 30) {
                    val eid = c.getLong(0)
                    val title = c.getString(1)?.trim().orEmpty()
                    if (title.isEmpty()) continue
                    val desc = c.getString(2)?.trim().orEmpty()
                    val beginMs = c.getLong(3)
                    val locStr = c.getString(4)?.trim().orEmpty()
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
                        ),
                    )
                }
            }
        }
        return out
    }

    fun readRecentSavedContactSms(context: Context, daysBack: Int = 7, maxMessages: Int = 20): List<String> {
        if (!hasSmsPerm(context)) return emptyList()
        val cutoff = System.currentTimeMillis() - daysBack * 24L * 60L * 60L * 1000L
        val fmt = SimpleDateFormat("MMM d", Locale.US)
        val spamHints = Regex("(unsubscribe|promo|otp|verification code|your code is|bank alert|shipped|delivery update)", RegexOption.IGNORE_CASE)
        val out = mutableListOf<String>()
        runCatching {
            context.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
                "${Telephony.Sms.DATE} >= ?",
                arrayOf(cutoff.toString()),
                "${Telephony.Sms.DATE} DESC",
            )?.use { c ->
                while (c.moveToNext() && out.size < maxMessages) {
                    val addr = c.getString(0)?.trim().orEmpty()
                    val body = c.getString(1)?.trim().orEmpty()
                    val dateMs = c.getLong(2)
                    if (body.length < 4 || spamHints.containsMatchIn(body)) continue
                    val contactName = lookupContactName(context, addr) ?: continue
                    out.add("[${fmt.format(Date(dateMs))}] $contactName: ${body.take(180)}")
                }
            }
        }
        return out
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
