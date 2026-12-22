package com.keepebble.core.cli

import com.keepebble.core.auth.GpsOAuthClient
import com.keepebble.core.keep.KeepAccessTokenProvider
import com.keepebble.core.keep.KeepSyncClient
import com.keepebble.core.protocol.PebbleProtocol
import kotlinx.coroutines.runBlocking

/**
 * Interactive smoke-test runner for verifying Keepebble's exact Keep auth & sync code
 * from the command line without needing an Android phone.
 *
 * Environment variables:
 *   KEEP_EMAIL         - Google account email
 *   KEEP_MASTER_TOKEN  - Existing Master Token (aas_et/...)
 *   KEEP_OAUTH_COOKIE  - (Optional) oauth_token cookie (oauth2_4/...) to exchange into a Master Token
 */
fun main() = runBlocking {
    val email = System.getenv("KEEP_EMAIL")?.trim().orEmpty()
    val oauthCookie = System.getenv("KEEP_OAUTH_COOKIE")?.trim().orEmpty()
    var masterToken = System.getenv("KEEP_MASTER_TOKEN")?.trim().orEmpty()

    if (email.isBlank() || (masterToken.isBlank() && oauthCookie.isBlank())) {
        println("Keepebble Live Keep Smoke Test")
        println("Set KEEP_EMAIL and either KEEP_MASTER_TOKEN (aas_et/...) or KEEP_OAUTH_COOKIE (oauth2_4/...).")
        return@runBlocking
    }

    val oauth = GpsOAuthClient()
    val androidId = GpsOAuthClient.generateAndroidId()

    if (masterToken.isBlank() && oauthCookie.isNotBlank()) {
        println("Exchanging oauth_token cookie for Master Token...")
        val exchanged = oauth.exchangeToken(email, oauthCookie, androidId)
        masterToken = exchanged.masterToken
        println("Master Token obtained (prefix): ${masterToken.take(18)}...")
    }

    var cachedAccess: String? = null
    val tokenProvider = object : KeepAccessTokenProvider {
        override suspend fun getAccessToken(forceRefresh: Boolean): String {
            if (!forceRefresh && cachedAccess != null) return cachedAccess!!
            val res = oauth.performKeepOAuth(email, masterToken, androidId)
            cachedAccess = res.authToken
            return res.authToken
        }
    }

    println("Syncing Google Keep checklists for $email ...")
    val syncClient = KeepSyncClient(tokenProvider = tokenProvider)
    val checklists = syncClient.sync()

    println("Found ${checklists.size} active checklist(s):")
    checklists.forEachIndexed { idx, list ->
        println("  [$idx] ${list.displayTitle} (color=${list.color.wireValue}, hash=0x${list.idHash.toString(16)}, remaining=${list.uncheckedItems.size}, checked=${list.checkedItems.size})")
    }

    val defaultList = KeepSyncClient.findDefaultChecklist(checklists, null, "Shopping List")
    if (defaultList != null) {
        println("\nDefault watch list: ${defaultList.displayTitle}")
        defaultList.orderedForWatch(includeChecked = true).take(PebbleProtocol.MAX_ITEMS).forEach { item ->
            val mark = if (item.checked) "[x]" else "[ ]"
            val watchText = PebbleProtocol.truncateUtf8(item.text, PebbleProtocol.MAX_TEXT_BYTES)
            println("  $mark $watchText  (hash=0x${item.idHash.toString(16)})")
        }
    }
}
