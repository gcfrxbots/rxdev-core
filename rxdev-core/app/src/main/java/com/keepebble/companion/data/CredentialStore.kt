package com.keepebble.companion.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebStorage
import com.keepebble.core.auth.GpsOAuthClient
import com.keepebble.core.keep.KeepStateSnapshot
import com.keepebble.core.keep.NewItemPlacement
import com.keepebble.core.protocol.PebbleProtocol
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.GeneralSecurityException
import java.security.KeyStore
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
    val scrollSpeedPct: Int = PebbleProtocol.DEFAULT_SCROLL_SPEED_PCT,
    val keepebbleModuleEnabled: Boolean = true,
)

class CredentialStore(context: Context) {
    private val appContext = context.applicationContext
    private val json = Json { ignoreUnknownKeys = true }
    private val secretStore = KeystoreSecretStore(
        context = appContext,
        prefsName = SECRETS_PREFS_NAME,
        keyAlias = SECRETS_KEY_ALIAS,
    )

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
        val existing = secretStore.getString(KEY_ANDROID_ID, null)
        if (!existing.isNullOrBlank()) return existing
        val generated = GpsOAuthClient.generateAndroidId()
        runCatching { secretStore.putString(KEY_ANDROID_ID, generated) }
        return generated
    }

    fun getCredentials(): StoredCredentials? {
        val email = secretStore.getString(KEY_EMAIL, null)
        val masterToken = secretStore.getString(KEY_MASTER_TOKEN, null)
        if (email.isNullOrBlank() || masterToken.isNullOrBlank()) return null
        return StoredCredentials(
            email = email,
            masterToken = masterToken,
            androidId = getOrCreateAndroidId(),
        )
    }

    fun saveCredentials(email: String, masterToken: String) {
        val existingAndroidId = secretStore.getString(KEY_ANDROID_ID, null)
        val androidId = if (!existingAndroidId.isNullOrBlank()) {
            existingAndroidId
        } else {
            GpsOAuthClient.generateAndroidId()
        }
        secretStore.putString(KEY_EMAIL, email.trim())
        secretStore.putString(KEY_MASTER_TOKEN, masterToken.trim())
        secretStore.putString(KEY_ANDROID_ID, androidId)
    }

    fun getCachedAccessToken(): Pair<String, Long?>? {
        val token = secretStore.getString(KEY_ACCESS_TOKEN, null)
        if (token.isNullOrBlank()) return null
        val expiry = secretStore.getLong(KEY_ACCESS_TOKEN_EXPIRY, 0L)
        return token to expiry.takeIf { it > 0L }
    }

    fun saveCachedAccessToken(token: String, expiresAtEpochSec: Long?) {
        runCatching {
            secretStore.putString(KEY_ACCESS_TOKEN, token)
            secretStore.putLong(KEY_ACCESS_TOKEN_EXPIRY, expiresAtEpochSec ?: 0L)
        }
    }

    fun clearCachedAccessToken() {
        secretStore.remove(KEY_ACCESS_TOKEN)
        secretStore.remove(KEY_ACCESS_TOKEN_EXPIRY)
    }

    fun clearCredentials() {
        secretStore.remove(KEY_EMAIL)
        secretStore.remove(KEY_MASTER_TOKEN)
        secretStore.remove(KEY_ACCESS_TOKEN)
        secretStore.remove(KEY_ACCESS_TOKEN_EXPIRY)
        clearSnapshot()
        runCatching {
            val cm = CookieManager.getInstance()
            cm.removeAllCookies(null)
            cm.flush()
            WebStorage.getInstance().deleteAllData()
        }
    }

    fun getQuestSourceToken(sourceKey: String): String? {
        return secretStore.getString("quest_token_$sourceKey", null)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    fun saveQuestSourceToken(sourceKey: String, token: String?) {
        val cleaned = token?.trim().orEmpty()
        if (cleaned.isEmpty()) {
            secretStore.remove("quest_token_$sourceKey")
        } else {
            runCatching { secretStore.putString("quest_token_$sourceKey", cleaned) }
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
            scrollSpeedPct = settingsPrefs.getInt(
                KEY_SCROLL_SPEED_PCT,
                PebbleProtocol.DEFAULT_SCROLL_SPEED_PCT,
            ).coerceIn(PebbleProtocol.MIN_SCROLL_SPEED_PCT, PebbleProtocol.MAX_SCROLL_SPEED_PCT),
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
            .putInt(
                KEY_SCROLL_SPEED_PCT,
                updated.scrollSpeedPct.coerceIn(
                    PebbleProtocol.MIN_SCROLL_SPEED_PCT,
                    PebbleProtocol.MAX_SCROLL_SPEED_PCT,
                ),
            )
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
        private const val SECRETS_PREFS_NAME = "rxdev_secrets_v2"
        private const val SECRETS_KEY_ALIAS = "rxdev_secrets_aes_gcm_key"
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
        private const val KEY_SCROLL_SPEED_PCT = "scroll_speed_pct"
        private const val KEY_KEEPEBBLE_ENABLED = "keepebble_module_enabled"
    }
}
