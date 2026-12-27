package com.keepebble.companion.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Non-deprecated Android Keystore AES-256-GCM key/value secret store backed by private SharedPreferences.
 * Replaces the deprecated androidx.security.crypto EncryptedSharedPreferences / MasterKey APIs.
 *
 * Each value is encrypted with a fresh random 12-byte IV and the preference key name bound as GCM AAD
 * so ciphertexts cannot be swapped across keys.
 */
class KeystoreSecretStore(
    context: Context,
    private val prefsName: String,
    private val keyAlias: String,
) {
    private val appContext = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    private val keyLock = Any()

    init {
        runCatching { appContext.deleteSharedPreferences("${prefsName}_fallback") }
    }

    fun getString(key: String, defaultValue: String? = null): String? {
        val encoded = prefs.getString(key, null) ?: return defaultValue
        return decrypt(key, encoded) ?: defaultValue
    }

    fun putString(key: String, value: String?) {
        if (value == null) {
            remove(key)
            return
        }
        val encoded = encrypt(key, value)
        prefs.edit().putString(key, encoded).apply()
    }

    fun getLong(key: String, defaultValue: Long = 0L): Long {
        val raw = getString(key, null) ?: return defaultValue
        return raw.toLongOrNull() ?: defaultValue
    }

    fun putLong(key: String, value: Long) {
        putString(key, value.toString())
    }

    fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }

    fun clear() {
        prefs.edit().clear().apply()
    }

    private fun encrypt(key: String, plaintext: String): String {
        val plainBytes = plaintext.toByteArray(Charsets.UTF_8)
        val aad = key.toByteArray(Charsets.UTF_8)
        val blob = try {
            doEncrypt(plainBytes, aad)
        } catch (firstErr: Throwable) {
            Log.w(TAG, "Keystore encrypt failed for $prefsName, retrying once", firstErr)
            doEncrypt(plainBytes, aad)
        }
        return Base64.encodeToString(blob, Base64.NO_WRAP)
    }

    private fun doEncrypt(plainBytes: ByteArray, aad: ByteArray): ByteArray {
        val secretKey = getOrCreateSecretKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        cipher.updateAAD(aad)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plainBytes)
        val out = ByteArray(2 + iv.size + ciphertext.size)
        out[0] = FORMAT_VERSION
        out[1] = iv.size.toByte()
        System.arraycopy(iv, 0, out, 2, iv.size)
        System.arraycopy(ciphertext, 0, out, 2 + iv.size, ciphertext.size)
        return out
    }

    private fun decrypt(key: String, encoded: String): String? {
        val aad = key.toByteArray(Charsets.UTF_8)
        return try {
            doDecrypt(encoded, aad)
        } catch (firstErr: Throwable) {
            if (isPermanentCorruption(firstErr)) {
                Log.w(TAG, "Corrupt/incompatible secret entry '$key' in $prefsName; clearing stale value")
                remove(key)
                return null
            }
            Log.w(TAG, "Keystore decrypt transient error for $prefsName, retrying once", firstErr)
            runCatching { doDecrypt(encoded, aad) }.onFailure { secondErr ->
                if (isPermanentCorruption(secondErr)) {
                    remove(key)
                } else {
                    Log.e(TAG, "Keystore decrypt unavailable for $prefsName", secondErr)
                }
            }.getOrNull()
        }
    }

    private fun doDecrypt(encoded: String, aad: ByteArray): String {
        val blob = try {
            Base64.decode(encoded, Base64.NO_WRAP)
        } catch (e: IllegalArgumentException) {
            throw GeneralSecurityException("Invalid base64 secret payload", e)
        }
        if (blob.size < 3 || blob[0] != FORMAT_VERSION) {
            throw GeneralSecurityException("Unsupported secret format version")
        }
        val ivLen = blob[1].toInt() and 0xFF
        if (ivLen !in 1..64 || blob.size < 2 + ivLen + 16) {
            throw GeneralSecurityException("Malformed secret payload")
        }
        val iv = blob.copyOfRange(2, 2 + ivLen)
        val ciphertext = blob.copyOfRange(2 + ivLen, blob.size)
        val secretKey = getOrCreateSecretKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aad)
        return cipher.doFinal(ciphertext).toString(Charsets.UTF_8)
    }

    private fun getOrCreateSecretKey(): SecretKey {
        synchronized(keyLock) {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = ks.getKey(keyAlias, null) as? SecretKey
            if (existing != null) return existing
            val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val spec = KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            gen.init(spec)
            return gen.generateKey()
        }
    }

    private fun isPermanentCorruption(err: Throwable): Boolean {
        var cur: Throwable? = err
        var depth = 0
        while (cur != null && depth < 12) {
            if (cur is AEADBadTagException || cur is GeneralSecurityException) return true
            cur = cur.cause
            depth++
        }
        return false
    }

    companion object {
        private const val TAG = "KeystoreSecretStore"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val FORMAT_VERSION: Byte = 1
        private const val GCM_TAG_BITS = 128
    }
}
