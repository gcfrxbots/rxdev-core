package com.keepebble.companion.data

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import com.keepebble.companion.clairvoyance.MapsNavigationTracker

/**
 * Signature-protected read-only ContentProvider that allows RxDev companion apps
 * (such as standalone Clairvoyance) to import saved API keys/tokens and read active
 * Google Maps navigation state without prompting the user to re-enter secrets.
 */
class RxDevTokenExportProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        val ctx = context ?: return null
        return when (uri.path) {
            "/keys" -> {
                val store = CredentialStore(ctx)
                val cursor = MatrixCursor(arrayOf("key", "value"))
                for (k in TOKEN_KEYS) {
                    val v = store.getQuestSourceToken(k)
                    if (!v.isNullOrBlank()) {
                        cursor.addRow(arrayOf(k, v))
                    }
                }
                cursor
            }
            "/maps_nav" -> {
                val snap = MapsNavigationTracker.state.value
                val cursor = MatrixCursor(arrayOf("nav_active", "dest_name", "dest_query"))
                cursor.addRow(
                    arrayOf<Any>(
                        if (snap.navActive) 1 else 0,
                        snap.destinationDisplayName.orEmpty(),
                        snap.destinationQuery.orEmpty(),
                    ),
                )
                cursor
            }
            else -> null
        }
    }

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
        const val AUTHORITY = "com.keepebble.companion.tokens"
        private val TOKEN_KEYS = listOf("gemini", "gmail", "gtasks", "todoist", "ticktick")
    }
}
