package com.keepebble.companion.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebStorage
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.keepebble.core.auth.GpsOAuthClient
import com.keepebble.core.keep.KeepStateSnapshot
import com.keepebble.core.keep.NewItemPlacement
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class StoredCredentials(
    val email: String,
    val masterToken: String,
    val androidId: String,
)

data class WatchPreferences(
    val defaultListId: String? = null,
    val enabledListIds: Set<String> = emptySet(), // empty = all active checklists visible
    val showCheckedOnWatch: Boolean = true,
    val newItemPlacement: NewItemPlacement = NewItemPlacement.TOP,
    val lastSyncEpochMs: Long = 0L,
    val recentListIds: List<String> = emptyList(),
    val keepAliveServiceEnabled: Boolean = false,
    val syncIntervalSeconds: Int = 15,
    val kittyChanceBps: Int = 200,
    val keepebbleModuleEnabled: Boolean = true,
)

class CredentialStore(context: Context) {
    private val appContext = context.applicationContext
    private val json = Json { ignoreUnknownKeys = true }
    private val prefsLock = Any()

    @Volatile
    private var cachedEncryptedPrefs: SharedPreferences? = null

    private fun buildEncryptedPrefs(): SharedPreferences {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            appContext,
            SECRETS_PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    private fun getEncryptedPrefsOrNull(): SharedPreferences? {
        cachedEncryptedPrefs?.let { return it }
        synchronized(prefsLock) {
            cachedEncryptedPrefs?.let { return it }

            // Clean up any legacy unencrypted fallback file from older builds.
            runCatching { appContext.deleteSharedPreferences("${SECRETS_PREFS_NAME}_fallback") }

            try {
                return buildEncryptedPrefs().also { cachedEncryptedPrefs = it }
            } catch (firstErr: Throwable) {
                Log.w(TAG, "EncryptedSharedPreferences init failed, retrying once", firstErr)
                // Retry once without deleting existing secrets to survive transient Keystore IPC glitches.
                try {
                    return buildEncryptedPrefs().also { cachedEncryptedPrefs = it }
                } catch (secondErr: Throwable) {
                    if (isPermanentCorruption(secondErr)) {
                        Log.w(TAG, "EncryptedSharedPreferences corrupted; resetting secrets store", secondErr)
                        runCatching { appContext.deleteSharedPreferences(SECRETS_PREFS_NAME) }
                        return runCatching { buildEncryptedPrefs().also { cachedEncryptedPrefs = it } }
                            .onFailure { thirdErr ->
                                Log.e(TAG, "EncryptedSharedPreferences unavailable after reset", thirdErr)
                            }
                            .getOrNull()
                    }
                    Log.e(TAG, "EncryptedSharedPreferences temporarily unavailable; failing closed", secondErr)
                    return null
                }
            }
        }
    }

    private fun isPermanentCorruption(err: Throwable): Boolean {
        var cur: Throwable? = err
        var depth = 0
        while (cur != null && depth < 12) {
            if (cur is AEADBadTagException || cur is GeneralSecurityException) {
                return true
            }
            if (cur.javaClass.simpleName == "InvalidProtocolBufferException") {
                return true
            }
            cur = cur.cause
            depth++
        }
        return false
    }

    private val settingsPrefs: SharedPreferences by lazy {
        appContext.getSharedPreferences("keepebble_settings", Context.MODE_PRIVATE)
    }

    private val encryptedCacheFile: File
        get() = File(appContext.filesDir, "keep_state_cache.enc")

    private val encryptedCacheTmpFile: File
        get() = File(appContext.filesDir, "keep_state_cache.enc.tmp")

    private val legacyPlaintextCacheFile: File
        get() = File(appContext.filesDir, "keep_state_cache.json")

    private val legacyPlaintextCacheTmpFile: File
        get() = File(appContext.filesDir, "keep_state_cache.json.tmp")

    fun getOrCreateAndroidId(): String {
        val prefs = getEncryptedPrefsOrNull()
            ?: return GpsOAuthClient.generateAndroidId()
        val existing = prefs.getString(KEY_ANDROID_ID, null)
        if (!existing.isNullOrBlank()) return existing
        val generated = GpsOAuthClient.generateAndroidId()
        prefs.edit().putString(KEY_ANDROID_ID, generated).apply()
        return generated
    }

    fun getCredentials(): StoredCredentials? {
        val prefs = getEncryptedPrefsOrNull() ?: return null
        val email = prefs.getString(KEY_EMAIL, null)
        val masterToken = prefs.getString(KEY_MASTER_TOKEN, null)
        if (email.isNullOrBlank() || masterToken.isNullOrBlank()) return null
        return StoredCredentials(
            email = email,
            masterToken = masterToken,
            androidId = getOrCreateAndroidId(),
        )
    }

    fun saveCredentials(email: String, masterToken: String) {
        val prefs = getEncryptedPrefsOrNull()
            ?: throw IllegalStateException("Secure credential storage is unavailable")
        val existingAndroidId = prefs.getString(KEY_ANDROID_ID, null)
        val androidId = if (!existingAndroidId.isNullOrBlank()) {
            existingAndroidId
        } else {
            GpsOAuthClient.generateAndroidId()
        }
        prefs.edit()
            .putString(KEY_EMAIL, email.trim())
            .putString(KEY_MASTER_TOKEN, masterToken.trim())
            .putString(KEY_ANDROID_ID, androidId)
            .apply()
    }

    fun getCachedAccessToken(): Pair<String, Long?>? {
        val prefs = getEncryptedPrefsOrNull() ?: return null
        val token = prefs.getString(KEY_ACCESS_TOKEN, null)
        if (token.isNullOrBlank()) return null
        val expiry = prefs.getLong(KEY_ACCESS_TOKEN_EXPIRY, 0L)
        return token to expiry.takeIf { it > 0L }
    }

    fun saveCachedAccessToken(token: String, expiresAtEpochSec: Long?) {
        val prefs = getEncryptedPrefsOrNull() ?: return
        prefs.edit()
            .putString(KEY_ACCESS_TOKEN, token)
            .putLong(KEY_ACCESS_TOKEN_EXPIRY, expiresAtEpochSec ?: 0L)
            .apply()
    }

    fun clearCachedAccessToken() {
        getEncryptedPrefsOrNull()?.edit()
            ?.remove(KEY_ACCESS_TOKEN)
            ?.remove(KEY_ACCESS_TOKEN_EXPIRY)
            ?.apply()
    }

    fun clearCredentials() {
        getEncryptedPrefsOrNull()?.edit()
            ?.remove(KEY_EMAIL)
            ?.remove(KEY_MASTER_TOKEN)
            ?.remove(KEY_ACCESS_TOKEN)
            ?.remove(KEY_ACCESS_TOKEN_EXPIRY)
            ?.apply()
        clearSnapshot()
        runCatching {
            val cm = CookieManager.getInstance()
            cm.removeAllCookies(null)
            cm.flush()
            WebStorage.getInstance().deleteAllData()
        }
    }

    fun getQuestSourceToken(sourceKey: String): String? {
        return getEncryptedPrefsOrNull()
            ?.getString("quest_token_$sourceKey", null)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    fun saveQuestSourceToken(sourceKey: String, token: String?) {
        val cleaned = token?.trim().orEmpty()
        val editor = getEncryptedPrefsOrNull()?.edit() ?: return
        if (cleaned.isEmpty()) {
            editor.remove("quest_token_$sourceKey").apply()
        } else {
            editor.putString("quest_token_$sourceKey", cleaned).apply()
        }
    }

    fun getWatchPreferences(): WatchPreferences {
        val placementName = settingsPrefs.getString(KEY_NEW_ITEM_PLACEMENT, NewItemPlacement.TOP.name)
        val placement = runCatching { NewItemPlacement.valueOf(placementName ?: "TOP") }
            .getOrDefault(NewItemPlacement.TOP)
        val recentIds = runCatching {
            val raw = settingsPrefs.getString(KEY_RECENT_LIST_IDS, null)
            if (raw.isNullOrBlank()) emptyList() else json.decodeFromString<List<String>>(raw)
        }.getOrDefault(emptyList())
        return WatchPreferences(
            defaultListId = settingsPrefs.getString(KEY_DEFAULT_LIST_ID, null),
            enabledListIds = settingsPrefs.getStringSet(KEY_ENABLED_LIST_IDS, emptySet()).orEmpty().toSet(),
            showCheckedOnWatch = settingsPrefs.getBoolean(KEY_SHOW_CHECKED, true),
            newItemPlacement = placement,
            lastSyncEpochMs = settingsPrefs.getLong(KEY_LAST_SYNC_MS, 0L),
            recentListIds = recentIds,
            keepAliveServiceEnabled = settingsPrefs.getBoolean(KEY_KEEP_ALIVE_SERVICE, false),
            syncIntervalSeconds = settingsPrefs.getInt(KEY_SYNC_INTERVAL_SEC, 15),
            kittyChanceBps = settingsPrefs.getInt(KEY_KITTY_CHANCE_BPS, 200).coerceIn(0, 10000),
            keepebbleModuleEnabled = settingsPrefs.getBoolean(KEY_KEEPEBBLE_ENABLED, true),
        )
    }

    fun updateWatchPreferences(transform: (WatchPreferences) -> WatchPreferences): WatchPreferences {
        val updated = transform(getWatchPreferences())
        settingsPrefs.edit()
            .putString(KEY_DEFAULT_LIST_ID, updated.defaultListId)
            .putStringSet(KEY_ENABLED_LIST_IDS, updated.enabledListIds)
            .putBoolean(KEY_SHOW_CHECKED, updated.showCheckedOnWatch)
            .putString(KEY_NEW_ITEM_PLACEMENT, updated.newItemPlacement.name)
            .putLong(KEY_LAST_SYNC_MS, updated.lastSyncEpochMs)
            .putString(KEY_RECENT_LIST_IDS, json.encodeToString(updated.recentListIds))
            .putBoolean(KEY_KEEP_ALIVE_SERVICE, updated.keepAliveServiceEnabled)
            .putInt(KEY_SYNC_INTERVAL_SEC, updated.syncIntervalSeconds)
            .putInt(KEY_KITTY_CHANCE_BPS, updated.kittyChanceBps.coerceIn(0, 10000))
            .putBoolean(KEY_KEEPEBBLE_ENABLED, updated.keepebbleModuleEnabled)
            .apply()
        return updated
    }

    fun saveSnapshot(snapshot: KeepStateSnapshot) {
        runCatching {
            val plaintext = json.encodeToString(snapshot).encodeToByteArray()
            val secretKey = getOrCreateCacheSecretKey()
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(plaintext)

            val output = ByteArrayOutputStream(2 + iv.size + ciphertext.size)
            output.write(CACHE_FILE_VERSION.toInt())
            output.write(iv.size)
            output.write(iv)
            output.write(ciphertext)

            val tmp = encryptedCacheTmpFile
            tmp.writeBytes(output.toByteArray())
            if (!tmp.renameTo(encryptedCacheFile)) {
                tmp.copyTo(encryptedCacheFile, overwrite = true)
                tmp.delete()
            }
            if (legacyPlaintextCacheFile.exists()) legacyPlaintextCacheFile.delete()
            if (legacyPlaintextCacheTmpFile.exists()) legacyPlaintextCacheTmpFile.delete()
        }.onFailure { err ->
            Log.w(TAG, "Failed to save encrypted Keep cache", err)
        }
    }

    fun loadSnapshot(): KeepStateSnapshot? {
        if (encryptedCacheFile.exists()) {
            return runCatching {
                val raw = encryptedCacheFile.readBytes()
                if (raw.size < 3 || raw[0] != CACHE_FILE_VERSION) {
                    throw GeneralSecurityException("Unsupported cache file format")
                }
                val ivLen = raw[1].toInt() and 0xFF
                if (ivLen !in 1..64 || raw.size < 2 + ivLen + 16) {
                    throw GeneralSecurityException("Invalid cache file header")
                }
                val iv = raw.copyOfRange(2, 2 + ivLen)
                val ciphertext = raw.copyOfRange(2 + ivLen, raw.size)

                val secretKey = getOrCreateCacheSecretKey()
                val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
                val plaintext = cipher.doFinal(ciphertext)
                json.decodeFromString<KeepStateSnapshot>(plaintext.decodeToString())
            }.onFailure { err ->
                Log.w(TAG, "Failed to decrypt Keep cache; clearing stale cache", err)
                runCatching { encryptedCacheFile.delete() }
            }.getOrNull()
        }

        if (legacyPlaintextCacheFile.exists()) {
            return runCatching {
                val migrated = json.decodeFromString<KeepStateSnapshot>(legacyPlaintextCacheFile.readText())
                saveSnapshot(migrated)
                if (legacyPlaintextCacheFile.exists()) legacyPlaintextCacheFile.delete()
                migrated
            }.onFailure { err ->
                Log.w(TAG, "Failed to migrate legacy Keep cache; deleting", err)
                runCatching { legacyPlaintextCacheFile.delete() }
            }.getOrNull()
        }

        return null
    }

    fun clearSnapshot() {
        runCatching {
            if (encryptedCacheFile.exists()) encryptedCacheFile.delete()
            if (encryptedCacheTmpFile.exists()) encryptedCacheTmpFile.delete()
            if (legacyPlaintextCacheFile.exists()) legacyPlaintextCacheFile.delete()
            if (legacyPlaintextCacheTmpFile.exists()) legacyPlaintextCacheTmpFile.delete()
        }
    }

    private fun getOrCreateCacheSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(CACHE_KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            CACHE_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val TAG = "CredentialStore"
        private const val SECRETS_PREFS_NAME = "keepebble_secrets"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val CACHE_KEY_ALIAS = "keepebble_cache_aes_key"
        private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val CACHE_FILE_VERSION: Byte = 1
        private const val GCM_TAG_BITS = 128
        private const val KEY_EMAIL = "google_email"
        private const val KEY_MASTER_TOKEN = "google_master_token"
        private const val KEY_ANDROID_ID = "android_id"
        private const val KEY_ACCESS_TOKEN = "google_access_token"
        private const val KEY_ACCESS_TOKEN_EXPIRY = "google_access_token_expiry"
        private const val KEY_DEFAULT_LIST_ID = "default_list_id"
        private const val KEY_ENABLED_LIST_IDS = "enabled_list_ids"
        private const val KEY_SHOW_CHECKED = "show_checked"
        private const val KEY_NEW_ITEM_PLACEMENT = "new_item_placement"
        private const val KEY_LAST_SYNC_MS = "last_sync_ms"
        private const val KEY_RECENT_LIST_IDS = "recent_list_ids"
        private const val KEY_KEEP_ALIVE_SERVICE = "keep_alive_service"
        private const val KEY_SYNC_INTERVAL_SEC = "sync_interval_sec"
        private const val KEY_KITTY_CHANCE_BPS = "kitty_chance_bps"
        private const val KEY_KEEPEBBLE_ENABLED = "keepebble_module_enabled"
    }
}
