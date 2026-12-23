package com.keepebble.core.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

@Serializable
data class ReleaseManifest(
    val schemaVersion: Int = 1,
    val repo: String,
    val branch: String = "main",
    val updatedAtUtc: String = "",
    val core: CoreReleaseArtifact? = null,
    val watchapps: List<WatchappReleaseArtifact> = emptyList(),
    val companionApps: List<CompanionAppReleaseArtifact> = emptyList(),
)

@Serializable
data class CompanionAppReleaseArtifact(
    val id: String,
    val name: String,
    val packageName: String,
    val versionCode: Int,
    val versionName: String,
    val file: String,
    val downloadUrl: String,
    val sha256: String,
    val sizeBytes: Long = 0L,
    val notes: String = "",
)

@Serializable
data class CoreReleaseArtifact(
    val versionCode: Int,
    val versionName: String,
    val file: String,
    val downloadUrl: String,
    val sha256: String,
    val sizeBytes: Long = 0L,
    val notes: String = "",
)

@Serializable
data class WatchappReleaseArtifact(
    val id: String,
    val name: String,
    val watchappUuid: String,
    val version: String,
    val platforms: List<String> = emptyList(),
    val file: String,
    val downloadUrl: String,
    val sha256: String,
    val sizeBytes: Long = 0L,
    val notes: String = "",
)

object UpdateVersionComparator {

    /**
     * Compares two semantic version strings (e.g., "1.2.0" vs "1.10.0", "v2.0" vs "1.9.9").
     * Returns > 0 when [a] > [b], < 0 when [a] < [b], and 0 when numerically equivalent.
     */
    fun compareSemVer(a: String, b: String): Int {
        val partsA = parseNumericSegments(a)
        val partsB = parseNumericSegments(b)
        val maxLen = maxOf(partsA.size, partsB.size)
        for (i in 0 until maxLen) {
            val segA = partsA.getOrElse(i) { 0 }
            val segB = partsB.getOrElse(i) { 0 }
            if (segA != segB) {
                return segA.compareTo(segB)
            }
        }
        return 0
    }

    fun isCoreUpdateAvailable(
        installedVersionCode: Long,
        installedVersionName: String,
        remote: CoreReleaseArtifact,
    ): Boolean {
        val remoteCode = remote.versionCode.toLong()
        if (remoteCode != installedVersionCode) return true
        return compareSemVer(remote.versionName, installedVersionName) != 0
    }

    fun isCoreDowngrade(
        installedVersionCode: Long,
        installedVersionName: String,
        remote: CoreReleaseArtifact,
    ): Boolean {
        val remoteCode = remote.versionCode.toLong()
        if (remoteCode < installedVersionCode) return true
        if (remoteCode > installedVersionCode) return false
        return compareSemVer(remote.versionName, installedVersionName) < 0
    }

    fun isWatchappUpdateAvailable(
        installedVersion: String?,
        installedSha256: String?,
        remote: WatchappReleaseArtifact,
    ): Boolean {
        if (installedVersion == null && installedSha256 == null) return false
        if (installedVersion != null && compareSemVer(remote.version, installedVersion) != 0) {
            return true
        }
        if (installedSha256 != null &&
            remote.sha256.isNotBlank() &&
            !installedSha256.equals(remote.sha256, ignoreCase = true)
        ) {
            return true
        }
        return false
    }

    private fun parseNumericSegments(raw: String): List<Int> {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
        val corePart = cleaned.substringBefore('+')
        return corePart.split('.', '-', '_')
            .mapNotNull { token ->
                val digits = token.takeWhile { it.isDigit() }
                if (digits.isNotEmpty()) digits.toIntOrNull() else null
            }
    }
}

class UpdateRepositoryClient(
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val json: Json = defaultJson,
) {
    suspend fun fetchManifest(url: String = manifestUrl()): Result<ReleaseManifest> = withContext(Dispatchers.IO) {
        val primary = fetchManifestOnce(url)
        if (primary.isSuccess) return@withContext primary
        val errMsg = primary.exceptionOrNull()?.message.orEmpty()
        if (errMsg.contains("HTTP 404") && url.contains(DEFAULT_REPO)) {
            val fallbackUrl = url.replace(DEFAULT_REPO, LEGACY_REPO)
            val fallback = fetchManifestOnce(fallbackUrl)
            if (fallback.isSuccess) return@withContext fallback
        }
        primary
    }

    private fun fetchManifestOnce(url: String): Result<ReleaseManifest> = runCatching {
        val bustUrl = if (url.contains('?')) {
            "$url&_t=${System.currentTimeMillis()}"
        } else {
            "$url?_t=${System.currentTimeMillis()}"
        }
        val request = Request.Builder()
            .url(bustUrl)
            .header("Cache-Control", "no-cache")
            .header("Accept", "application/json")
            .get()
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code} fetching update manifest from $url")
            }
            val body = response.body?.string()
                ?: throw IOException("Empty update manifest response from $url")
            json.decodeFromString(ReleaseManifest.serializer(), body)
        }
    }

    suspend fun downloadVerifiedFile(
        downloadUrl: String,
        expectedSha256: String,
        destinationFile: File,
        expectedSizeBytes: Long = 0L,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): Result<File> = withContext(Dispatchers.IO) {
        val parent = destinationFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tempFile = File(parent ?: File("."), "${destinationFile.name}.tmp")
        if (tempFile.exists()) {
            tempFile.delete()
        }

        try {
            val normalizedExpected = expectedSha256.trim().lowercase()
            if (normalizedExpected.isBlank()) {
                return@withContext Result.failure(
                    IllegalStateException("Missing expected SHA-256 checksum for $downloadUrl"),
                )
            }

            val request = Request.Builder()
                .url(downloadUrl)
                .header("Cache-Control", "no-cache")
                .get()
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("HTTP ${response.code} downloading $downloadUrl")
                }
                val body = response.body ?: throw IOException("Empty body downloading $downloadUrl")
                val headerLen = body.contentLength().takeIf { it > 0L } ?: 0L
                val totalBytes = if (headerLen > 0L) headerLen else expectedSizeBytes

                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var downloaded = 0L

                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            downloaded += read
                            onProgress(downloaded, totalBytes)
                        }
                        output.fd.sync()
                    }
                }

                val actualSha256 = digest.digest().toHexLower()
                if (!actualSha256.equals(normalizedExpected, ignoreCase = true)) {
                    tempFile.delete()
                    return@withContext Result.failure(
                        IllegalStateException(
                            "SHA-256 mismatch for ${destinationFile.name}: expected $normalizedExpected, got $actualSha256",
                        ),
                    )
                }
            }

            if (destinationFile.exists()) {
                destinationFile.delete()
            }
            if (!tempFile.renameTo(destinationFile)) {
                tempFile.copyTo(destinationFile, overwrite = true)
                tempFile.delete()
            }
            Result.success(destinationFile)
        } catch (t: Throwable) {
            tempFile.delete()
            Result.failure(t)
        }
    }

    companion object {
        const val DEFAULT_REPO = "gcfrxbots/rxdev-core"
        const val LEGACY_REPO = "gcfrxbots/rxdev-pebble-core"
        const val CLAIRVOYANCE_REPO = "gcfrxbots/clairvoyance"
        const val DEFAULT_BRANCH = "main"

        fun manifestUrl(
            repo: String = DEFAULT_REPO,
            branch: String = DEFAULT_BRANCH,
        ): String = "https://raw.githubusercontent.com/$repo/$branch/Releases/manifest.json"

        fun computeSha256Hex(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            FileInputStream(file).use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().toHexLower()
        }

        private val defaultJson = Json {
            ignoreUnknownKeys = true
            prettyPrint = false
        }

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .build()
    }
}

private fun ByteArray.toHexLower(): String {
    val chars = CharArray(size * 2)
    val hex = "0123456789abcdef"
    for (i in indices) {
        val v = this[i].toInt() and 0xFF
        chars[i * 2] = hex[v ushr 4]
        chars[i * 2 + 1] = hex[v and 0x0F]
    }
    return String(chars)
}
