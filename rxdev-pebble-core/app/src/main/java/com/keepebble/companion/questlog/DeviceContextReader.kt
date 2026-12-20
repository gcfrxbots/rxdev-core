package com.keepebble.companion.questlog

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.Telephony
import androidx.core.content.ContextCompat

/**
 * Reads opt-in on-device context (SMS messages and Contact postal addresses)
 * for Gemini location resolution and Quest recommendations.
 */
object DeviceContextReader {

    fun hasSmsPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) ==
            PackageManager.PERMISSION_GRANTED

    fun hasContactsPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) ==
            PackageManager.PERMISSION_GRANTED

    fun fetchRecentSmsSnippets(
        context: Context,
        daysBack: Int = 7,
        maxMessages: Int = 30,
    ): List<String> {
        if (!hasSmsPermission(context)) return emptyList()
        val cutoffMs = System.currentTimeMillis() - daysBack * 86_400_000L
        val canResolveNames = hasContactsPermission(context)
        val out = ArrayList<String>()

        runCatching {
            val uri = Telephony.Sms.CONTENT_URI
            val projection = arrayOf(
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.TYPE,
                Telephony.Sms.DATE,
            )
            context.contentResolver.query(
                uri,
                projection,
                "${Telephony.Sms.DATE} >= ?",
                arrayOf(cutoffMs.toString()),
                "${Telephony.Sms.DATE} DESC",
            )?.use { c ->
                val addrIdx = c.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
                val bodyIdx = c.getColumnIndexOrThrow(Telephony.Sms.BODY)
                val typeIdx = c.getColumnIndexOrThrow(Telephony.Sms.TYPE)
                while (c.moveToNext() && out.size < maxMessages) {
                    val rawAddr = c.getString(addrIdx)?.trim().orEmpty()
                    val body = c.getString(bodyIdx)?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
                    if (body.length < 4) continue
                    val isSent = c.getInt(typeIdx) == Telephony.Sms.MESSAGE_TYPE_SENT
                    val sender = when {
                        isSent -> "Me"
                        canResolveNames && rawAddr.isNotEmpty() ->
                            lookupContactName(context, rawAddr) ?: rawAddr
                        rawAddr.isNotEmpty() -> rawAddr
                        else -> "Text"
                    }
                    out.add("$sender: ${body.take(180)}")
                }
            }
            if (out.isEmpty()) {
                context.contentResolver.query(
                    uri,
                    projection,
                    null,
                    null,
                    "${Telephony.Sms.DATE} DESC",
                )?.use { c ->
                    val addrIdx = c.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
                    val bodyIdx = c.getColumnIndexOrThrow(Telephony.Sms.BODY)
                    val typeIdx = c.getColumnIndexOrThrow(Telephony.Sms.TYPE)
                    while (c.moveToNext() && out.size < maxMessages) {
                        val rawAddr = c.getString(addrIdx)?.trim().orEmpty()
                        val body = c.getString(bodyIdx)?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
                        if (body.length < 4) continue
                        val isSent = c.getInt(typeIdx) == Telephony.Sms.MESSAGE_TYPE_SENT
                        val sender = if (isSent) "Me" else (rawAddr.ifEmpty { "Text" })
                        out.add("$sender: ${body.take(180)}")
                    }
                }
            }
        }
        return out
    }

    fun searchSmsMatching(
        context: Context,
        keywords: List<String>,
        maxMessages: Int = 5,
    ): List<String> {
        if (!hasSmsPermission(context) || keywords.isEmpty()) return emptyList()
        val lowerKeys = keywords.map { it.lowercase() }.filter { it.length >= 3 }
        if (lowerKeys.isEmpty()) return emptyList()
        val out = ArrayList<String>()
        runCatching {
            val projection = arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.TYPE)
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                projection,
                null,
                null,
                "${Telephony.Sms.DATE} DESC",
            )?.use { c ->
                val addrIdx = c.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
                val bodyIdx = c.getColumnIndexOrThrow(Telephony.Sms.BODY)
                val typeIdx = c.getColumnIndexOrThrow(Telephony.Sms.TYPE)
                var scanned = 0
                while (c.moveToNext() && out.size < maxMessages && scanned < 200) {
                    scanned++
                    val body = c.getString(bodyIdx)?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
                    if (body.length < 4) continue
                    val lowerBody = body.lowercase()
                    if (lowerKeys.any { lowerBody.contains(it) }) {
                        val isSent = c.getInt(typeIdx) == Telephony.Sms.MESSAGE_TYPE_SENT
                        val addr = c.getString(addrIdx)?.trim().orEmpty()
                        val sender = if (isSent) "Me" else (addr.ifEmpty { "Text" })
                        out.add("$sender: ${body.take(180)}")
                    }
                }
            }
        }
        return out
    }

    fun fetchContactAddresses(
        context: Context,
        maxEntries: Int = 25,
    ): List<String> {
        if (!hasContactsPermission(context)) return emptyList()
        val out = ArrayList<String>()
        runCatching {
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.StructuredPostal.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.StructuredPostal.FORMATTED_ADDRESS,
            )
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.StructuredPostal.CONTENT_URI,
                projection,
                null,
                null,
                "${ContactsContract.CommonDataKinds.StructuredPostal.DISPLAY_NAME} ASC",
            )?.use { c ->
                val nameIdx = c.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.StructuredPostal.DISPLAY_NAME)
                val addrIdx = c.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.StructuredPostal.FORMATTED_ADDRESS)
                while (c.moveToNext() && out.size < maxEntries) {
                    val name = c.getString(nameIdx)?.trim().orEmpty()
                    val addr = c.getString(addrIdx)?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
                    if (name.isNotEmpty() && addr.isNotEmpty()) {
                        out.add("$name: ${addr.take(140)}")
                    }
                }
            }
        }
        return out
    }

    private fun lookupContactName(context: Context, phoneNumber: String): String? {
        return runCatching {
            val lookupUri = Uri.withAppendedPath(
                ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                Uri.encode(phoneNumber),
            )
            context.contentResolver.query(
                lookupUri,
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.trim()?.takeIf { it.isNotEmpty() } else null
            }
        }.getOrNull()
    }
}
