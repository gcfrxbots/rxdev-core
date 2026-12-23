package com.rxdev.clairvoyance

import android.accounts.Account
import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Security-hardened native Google Sign-In & Authorization manager backed by
 * Google Play Services [AuthorizationClient].
 *
 * Security properties:
 * - Zero client secrets bundled in the APK (bound by Play Services to package name + signing SHA-1).
 * - Strict least-privilege scopes (only Tasks, Gmail Read-Only, and userinfo.email as requested).
 * - Ephemeral in-memory access tokens only — never persisted to SharedPreferences or disk.
 * - Automatic silent token refresh + single clearToken retry on HTTP 401.
 * - True upstream revocation via [revokeAccess] on disconnect.
 */
class GoogleAuthManager(
    context: Context,
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build(),
) {
    private val appContext = context.applicationContext
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var cachedToken: String? = null

    @Volatile
    private var cachedScopes: Set<String> = emptySet()

    sealed class AuthOutcome {
        data class Authorized(
            val accessToken: String,
            val grantedScopes: Set<String>,
        ) : AuthOutcome()

        data class NeedsConsent(val pendingIntent: PendingIntent) : AuthOutcome()

        data class Error(
            val message: String,
            val isDeveloperConfigError: Boolean = false,
        ) : AuthOutcome()
    }

    fun buildRequestedScopes(includeTasks: Boolean, includeGmail: Boolean): List<Scope> {
        val wantTasks = includeTasks || (!includeTasks && !includeGmail)
        val wantGmail = includeGmail || (!includeTasks && !includeGmail)
        return buildList {
            add(Scope(SCOPE_EMAIL))
            if (wantTasks) add(Scope(SCOPE_TASKS))
            if (wantGmail) add(Scope(SCOPE_GMAIL_READONLY))
        }
    }

    suspend fun authorize(
        scopes: List<Scope>,
        accountEmail: String? = null,
    ): AuthOutcome = withContext(Dispatchers.IO) {
        try {
            val builder = AuthorizationRequest.builder()
                .setRequestedScopes(scopes)
            if (!accountEmail.isNullOrBlank()) {
                builder.setAccount(Account(accountEmail.trim(), GOOGLE_ACCOUNT_TYPE))
            }
            val result = Identity.getAuthorizationClient(appContext)
                .authorize(builder.build())
                .await()
            if (result.hasResolution()) {
                val pi = result.pendingIntent
                    ?: return@withContext AuthOutcome.Error("Google sign-in requires consent, but no prompt was returned.")
                return@withContext AuthOutcome.NeedsConsent(pi)
            }
            val token = result.accessToken?.takeIf { it.isNotBlank() }
                ?: return@withContext AuthOutcome.Error("Google Play Services did not return an access token.")
            val granted = result.grantedScopes.toSet()
            cachedToken = token
            cachedScopes = granted
            AuthOutcome.Authorized(token, granted)
        } catch (e: ApiException) {
            if (e.statusCode == CommonStatusCodes.DEVELOPER_ERROR) {
                AuthOutcome.Error(
                    message = "Google Cloud OAuth Client ID is not configured for this build's SHA-1 yet. Tap ⓘ in Google Account for setup.",
                    isDeveloperConfigError = true,
                )
            } else {
                AuthOutcome.Error("Google authorization failed (code ${e.statusCode}): ${e.localizedMessage ?: "Unknown error"}")
            }
        } catch (t: Throwable) {
            AuthOutcome.Error("Google authorization failed: ${t.localizedMessage ?: t.javaClass.simpleName}")
        }
    }

    suspend fun getSilentAccessToken(
        requiredScope: String,
        accountEmail: String?,
        includeTasks: Boolean,
        includeGmail: Boolean,
    ): String? {
        val current = cachedToken
        if (!current.isNullOrBlank() && (cachedScopes.isEmpty() || requiredScope in cachedScopes)) {
            return current
        }
        val outcome = authorize(
            scopes = buildRequestedScopes(includeTasks = includeTasks, includeGmail = includeGmail),
            accountEmail = accountEmail,
        )
        return when (outcome) {
            is AuthOutcome.Authorized -> {
                if (outcome.grantedScopes.isEmpty() || requiredScope in outcome.grantedScopes) {
                    outcome.accessToken
                } else {
                    null
                }
            }
            else -> null
        }
    }

    suspend fun clearAndRefreshToken(
        staleToken: String,
        requiredScope: String,
        accountEmail: String?,
        includeTasks: Boolean,
        includeGmail: Boolean,
    ): String? {
        cachedToken = null
        cachedScopes = emptySet()
        runCatching {
            Identity.getAuthorizationClient(appContext)
                .clearToken(ClearTokenRequest.builder().setToken(staleToken).build())
                .await()
        }
        return getSilentAccessToken(
            requiredScope = requiredScope,
            accountEmail = accountEmail,
            includeTasks = includeTasks,
            includeGmail = includeGmail,
        )
    }

    fun parseActivityResult(activity: Activity, data: Intent?, resultCode: Int = Activity.RESULT_OK): AuthOutcome {
        if (data == null && resultCode != Activity.RESULT_OK) {
            return AuthOutcome.Error(
                message = "Google sign-in returned RESULT_CANCELED (no intent data). Check Google Cloud Console: Android OAuth Client ID (com.rxdev.clairvoyance + SHA-1), Google Tasks & Gmail APIs enabled, and your email added under OAuth Test users.",
                isDeveloperConfigError = true,
            )
        }
        return try {
            val result = Identity.getAuthorizationClient(activity)
                .getAuthorizationResultFromIntent(data)
            val token = result.accessToken?.takeIf { it.isNotBlank() }
                ?: return AuthOutcome.Error("Google sign-in completed without an access token (resultCode=$resultCode).")
            val granted = result.grantedScopes.toSet()
            cachedToken = token
            cachedScopes = granted
            AuthOutcome.Authorized(token, granted)
        } catch (e: ApiException) {
            when (e.statusCode) {
                CommonStatusCodes.DEVELOPER_ERROR -> AuthOutcome.Error(
                    message = "Google OAuth config mismatch (code 10 / DEVELOPER_ERROR). Verify package com.rxdev.clairvoyance and SHA-1 in Google Cloud Console (tap ⓘ).",
                    isDeveloperConfigError = true,
                )
                CommonStatusCodes.CANCELED -> AuthOutcome.Error(
                    message = "Google sign-in cancelled (code 16). If you selected an account and didn't cancel, verify your email is in OAuth Test users and the Android Client ID SHA-1 matches (tap ⓘ).",
                    isDeveloperConfigError = true,
                )
                else -> AuthOutcome.Error(
                    "Google sign-in failed (code ${e.statusCode}, result=$resultCode): ${e.statusMessage ?: e.localizedMessage ?: "Unknown error"}",
                )
            }
        } catch (t: Throwable) {
            AuthOutcome.Error("Google sign-in failed (result=$resultCode): ${t.localizedMessage ?: t.javaClass.simpleName}")
        }
    }

    suspend fun fetchSignedInEmail(accessToken: String): String? = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("https://www.googleapis.com/oauth2/v2/userinfo")
            .header("Authorization", "Bearer ${accessToken.trim()}")
            .header("Accept", "application/json")
            .get()
            .build()
        runCatching {
            http.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return@use null
                val raw = res.body?.string().orEmpty()
                json.parseToJsonElement(raw).jsonObject["email"]?.jsonPrimitive?.contentOrNull?.trim()
                    ?.takeIf { it.isNotEmpty() }
            }
        }.getOrNull()
    }

    suspend fun revokeAndClear(accountEmail: String?, scopes: List<Scope>) = withContext(Dispatchers.IO) {
        val stale = cachedToken
        cachedToken = null
        cachedScopes = emptySet()
        if (!stale.isNullOrBlank()) {
            runCatching {
                Identity.getAuthorizationClient(appContext)
                    .clearToken(ClearTokenRequest.builder().setToken(stale).build())
                    .await()
            }
        }
        if (!accountEmail.isNullOrBlank() && scopes.isNotEmpty()) {
            runCatching {
                val revokeReq = RevokeAccessRequest.builder()
                    .setAccount(Account(accountEmail.trim(), GOOGLE_ACCOUNT_TYPE))
                    .setScopes(scopes)
                    .build()
                Identity.getAuthorizationClient(appContext)
                    .revokeAccess(revokeReq)
                    .await()
            }
        }
    }

    companion object {
        const val GOOGLE_ACCOUNT_TYPE = "com.google"
        const val SCOPE_EMAIL = "https://www.googleapis.com/auth/userinfo.email"
        const val SCOPE_TASKS = "https://www.googleapis.com/auth/tasks"
        const val SCOPE_GMAIL_READONLY = "https://www.googleapis.com/auth/gmail.readonly"

        @Suppress("DEPRECATION")
        fun getAppSigningSha1(context: Context): String {
            return runCatching {
                val pm = context.packageManager
                val pkg = context.packageName
                val sigBytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
                    val signingInfo = info.signingInfo ?: return@runCatching "Unavailable"
                    val signers = if (signingInfo.hasMultipleSigners()) {
                        signingInfo.apkContentsSigners
                    } else {
                        signingInfo.signingCertificateHistory
                    }
                    signers.firstOrNull()?.toByteArray()
                } else {
                    val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES)
                    info.signatures?.firstOrNull()?.toByteArray()
                } ?: return@runCatching "Unavailable"
                val digest = MessageDigest.getInstance("SHA-1").digest(sigBytes)
                digest.joinToString(":") { "%02X".format(it) }
            }.getOrDefault("Unavailable")
        }
    }
}
