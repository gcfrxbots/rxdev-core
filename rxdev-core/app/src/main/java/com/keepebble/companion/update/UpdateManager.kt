package com.keepebble.companion.update

import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.keepebble.core.update.CompanionAppReleaseArtifact
import com.keepebble.core.update.ReleaseManifest
import com.keepebble.core.update.UpdateRepositoryClient
import com.keepebble.core.update.UpdateVersionComparator
import com.keepebble.core.update.WatchappReleaseArtifact
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class InstalledWatchappRecord(
    val version: String,
    val sha256: String,
    val installedAtMs: Long,
)

data class DownloadProgressState(
    val targetId: String,
    val label: String,
    val downloadedBytes: Long,
    val totalBytes: Long,
)

data class UpdateUiState(
    val installedCoreVersionCode: Long,
    val installedCoreVersionName: String,
    val repo: String,
    val branch: String,
    val developerModeEnabled: Boolean = false,
    val autoCheckEnabled: Boolean,
    val checking: Boolean = false,
    val lastCheckedMs: Long? = null,
    val lastError: String? = null,
    val statusMessage: String? = null,
    val manifest: ReleaseManifest? = null,
    val installedWatchapps: Map<String, InstalledWatchappRecord> = emptyMap(),
    val installedCompanionVersions: Map<String, Pair<Long, String>> = emptyMap(),
    val downloadProgress: DownloadProgressState? = null,
    val coreUpdateAvailable: Boolean = false,
    val coreIsDowngrade: Boolean = false,
    val availableWatchappUpdateCount: Int = 0,
    val totalAvailableUpdates: Int = 0,
    val needsUnknownSourcesPermission: Boolean = false,
)

/**
 * Coordinates automatic update checks against the public GitHub Releases folder,
 * SHA-256 verified downloads, in-place Android APK self-updates, and Pebble .pbw installs.
 */
class UpdateManager(
    context: Context,
    private val client: UpdateRepositoryClient = UpdateRepositoryClient(),
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val checkMutex = Mutex()
    private val downloadMutex = Mutex()

    private val _uiState: MutableStateFlow<UpdateUiState>

    val uiState: StateFlow<UpdateUiState>
        get() = _uiState.asStateFlow()

    init {
        val (code, name) = readInstalledCoreVersion()
        val repo = prefs.getString(KEY_REPO, UpdateRepositoryClient.DEFAULT_REPO)
            ?.takeIf { it.isNotBlank() } ?: UpdateRepositoryClient.DEFAULT_REPO
        val devMode = prefs.getBoolean(KEY_DEVELOPER_MODE, false)
        val savedBranch = prefs.getString(KEY_BRANCH, UpdateRepositoryClient.DEFAULT_BRANCH)
            ?.takeIf { it.isNotBlank() } ?: UpdateRepositoryClient.DEFAULT_BRANCH
        val branch = if (devMode) savedBranch else "main"
        val autoCheck = prefs.getBoolean(KEY_AUTO_CHECK, true)
        val lastChecked = prefs.getLong(KEY_LAST_CHECKED_MS, 0L).takeIf { it > 0L }
        val installedWatchapps = loadInstalledWatchapps()
        val cachedManifest = loadCachedManifest()

        _uiState = MutableStateFlow(
            recomputeFlags(
                UpdateUiState(
                    installedCoreVersionCode = code,
                    installedCoreVersionName = name,
                    repo = repo,
                    branch = branch,
                    developerModeEnabled = devMode,
                    autoCheckEnabled = autoCheck,
                    lastCheckedMs = lastChecked,
                    manifest = cachedManifest,
                    installedWatchapps = installedWatchapps,
                    needsUnknownSourcesPermission = !canInstallPackages(),
                ),
            ),
        )
    }

    fun setDeveloperModeEnabled(enabled: Boolean) {
        val prevBranch = _uiState.value.branch
        val nextBranch = if (enabled) prevBranch else "main"
        prefs.edit()
            .putBoolean(KEY_DEVELOPER_MODE, enabled)
            .putString(KEY_BRANCH, nextBranch)
            .apply()
        if (!enabled && prevBranch == "dev") {
            prefs.edit().remove(KEY_CACHED_MANIFEST).apply()
        }
        _uiState.update { state ->
            recomputeFlags(
                state.copy(
                    developerModeEnabled = enabled,
                    branch = nextBranch,
                    manifest = if (!enabled && prevBranch == "dev") null else state.manifest,
                    statusMessage = if (enabled) "Developer Mode enabled" else "Developer Mode disabled (Production only)",
                    lastError = null,
                ),
            )
        }
    }

    fun refreshPermissionState() {
        _uiState.update { it.copy(needsUnknownSourcesPermission = !canInstallPackages()) }
    }

    fun canInstallPackages(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            appContext.packageManager.canRequestPackageInstalls()
    }

    fun openUnknownSourcesSettings(context: Context = appContext) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${appContext.packageName}"),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun setAutoCheckEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_CHECK, enabled).apply()
        _uiState.update { it.copy(autoCheckEnabled = enabled) }
        if (enabled) {
            UpdateCheckWorker.schedule(appContext)
        } else {
            UpdateCheckWorker.cancel(appContext)
        }
    }

    suspend fun setBranch(branch: String): Result<ReleaseManifest> {
        val devMode = _uiState.value.developerModeEnabled
        val normalized = if (devMode && branch.trim().equals("dev", ignoreCase = true)) "dev" else "main"
        prefs.edit().putString(KEY_BRANCH, normalized).apply()
        _uiState.update {
            it.copy(
                branch = normalized,
                lastError = null,
                statusMessage = "Switched channel to ${if (normalized == "dev") "Dev (dev)" else "Production (main)"}",
            )
        }
        return checkForUpdates(silent = false)
    }

    suspend fun checkIfStale(minIntervalMs: Long = DEFAULT_STALE_INTERVAL_MS) {
        val current = _uiState.value
        if (!current.autoCheckEnabled) return
        val elapsed = System.currentTimeMillis() - (current.lastCheckedMs ?: 0L)
        if (current.lastCheckedMs == null || elapsed >= minIntervalMs) {
            checkForUpdates(silent = true)
        }
    }

    suspend fun checkForUpdates(silent: Boolean = false): Result<ReleaseManifest> = checkMutex.withLock {
        _uiState.update {
            it.copy(
                checking = true,
                lastError = if (silent) it.lastError else null,
                statusMessage = if (silent) it.statusMessage else null,
            )
        }

        val current = _uiState.value
        val url = UpdateRepositoryClient.manifestUrl(current.repo, current.branch)
        val result = client.fetchManifest(url)

        val mergedResult = result.map { primary ->
            var mergedWatch = primary.watchapps.associateBy { it.id }.toMutableMap()
            var mergedCompanions = primary.companionApps.associateBy { it.id }.toMutableMap()
            if (current.developerModeEnabled) {
                for (extRepo in EXTERNAL_REPOS) {
                    val extUrl = UpdateRepositoryClient.manifestUrl(extRepo, current.branch)
                    client.fetchManifest(extUrl).onSuccess { extManifest ->
                        extManifest.watchapps.forEach { mergedWatch[it.id] = it }
                        extManifest.companionApps.forEach { mergedCompanions[it.id] = it }
                    }.onFailure { extErr ->
                        Log.w(TAG, "Optional external manifest fetch failed for $extUrl", extErr)
                    }
                }
            }
            primary.copy(
                watchapps = mergedWatch.values.toList(),
                companionApps = mergedCompanions.values.toList(),
            )
        }

        mergedResult.onSuccess { manifest ->
            val now = System.currentTimeMillis()
            saveCachedManifest(manifest)
            prefs.edit().putLong(KEY_LAST_CHECKED_MS, now).apply()

            _uiState.update { state ->
                val updated = recomputeFlags(
                    state.copy(
                        checking = false,
                        lastCheckedMs = now,
                        lastError = null,
                        manifest = manifest,
                        needsUnknownSourcesPermission = !canInstallPackages(),
                    ),
                )
                if (!silent) {
                    val note = if (updated.totalAvailableUpdates > 0) {
                        "Found ${updated.totalAvailableUpdates} update(s) on GitHub"
                    } else {
                        "Everything is up to date"
                    }
                    updated.copy(statusMessage = note)
                } else {
                    updated
                }
            }
        }.onFailure { err ->
            Log.w(TAG, "Update check failed for $url", err)
            val friendly = if (!silent) {
                if (err.message?.contains("404") == true) {
                    "No Releases/manifest.json found yet on ${current.repo} (${current.branch}). Commit Releases/ first."
                } else {
                    err.message ?: "Failed to check GitHub updates"
                }
            } else {
                _uiState.value.lastError
            }
            _uiState.update { state ->
                state.copy(
                    checking = false,
                    lastError = friendly,
                )
            }
        }

        return mergedResult
    }

    suspend fun downloadAndInstallCoreUpdate(activityContext: Context): Result<Unit> = downloadMutex.withLock {
        val manifest = _uiState.value.manifest
            ?: return Result.failure(IllegalStateException("Check for updates first"))

        if (!canInstallPackages()) {
            _uiState.update {
                it.copy(
                    needsUnknownSourcesPermission = true,
                    statusMessage = "Allow 'Install unknown apps' for RxDev Core, then tap Install again.",
                )
            }
            openUnknownSourcesSettings(activityContext)
            return Result.failure(SecurityException("Install unknown apps permission required"))
        }

        val core = manifest.core
            ?: return Result.failure(IllegalStateException("No RxDev Core release found in manifest"))
        val stateSnapshot = _uiState.value
        val isDowngrade = UpdateVersionComparator.isCoreDowngrade(
            installedVersionCode = stateSnapshot.installedCoreVersionCode,
            installedVersionName = stateSnapshot.installedCoreVersionName,
            remote = core,
        )
        val effectiveUrl = resolveBranchUrl(core.downloadUrl, stateSnapshot.branch)
        val sanitizedName = sanitizeFilename(core.file, "rxdev-core.apk")
        val destFile = File(File(appContext.cacheDir, UPDATES_DIR_NAME), sanitizedName)

        _uiState.update {
            it.copy(
                lastError = null,
                statusMessage = "Downloading RxDev Core v${core.versionName}...",
                downloadProgress = DownloadProgressState(
                    targetId = CORE_TARGET_ID,
                    label = "RxDev Core v${core.versionName}",
                    downloadedBytes = 0L,
                    totalBytes = core.sizeBytes,
                ),
            )
        }

        val dlResult = client.downloadVerifiedFile(
            downloadUrl = effectiveUrl,
            expectedSha256 = core.sha256,
            destinationFile = destFile,
            expectedSizeBytes = core.sizeBytes,
            onProgress = { dl, total ->
                _uiState.update { state ->
                    state.copy(
                        downloadProgress = state.downloadProgress?.copy(
                            downloadedBytes = dl,
                            totalBytes = total,
                        ),
                    )
                }
            },
        )

        dlResult.onFailure { err ->
            Log.e(TAG, "Core APK download failed", err)
            _uiState.update {
                it.copy(
                    downloadProgress = null,
                    lastError = err.message ?: "Download failed",
                    statusMessage = null,
                )
            }
            return Result.failure(err)
        }

        if (isDowngrade) {
            return handleApkDowngrade(activityContext, destFile, core.versionName)
        }

        return try {
            withContext(Dispatchers.Main) {
                val contentUri = FileProvider.getUriForFile(
                    appContext,
                    "${appContext.packageName}.fileprovider",
                    destFile,
                )
                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(contentUri, APK_MIME_TYPE)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                activityContext.startActivity(installIntent)
            }
            _uiState.update {
                it.copy(
                    downloadProgress = null,
                    needsUnknownSourcesPermission = false,
                    statusMessage = "Installer opened for RxDev Core v${core.versionName}.",
                )
            }
            Result.success(Unit)
        } catch (t: Throwable) {
            Log.e(TAG, "Unable to open APK installer", t)
            _uiState.update {
                it.copy(
                    downloadProgress = null,
                    lastError = "Unable to launch Android installer: ${t.message}",
                )
            }
            Result.failure(t)
        }
    }

    suspend fun downloadAndInstallWatchapp(
        activityContext: Context,
        watchapp: WatchappReleaseArtifact,
    ): Result<Unit> = downloadMutex.withLock {
        val sanitizedName = sanitizeFilename(watchapp.file, "${watchapp.id}.pbw")
        val destFile = File(File(appContext.cacheDir, UPDATES_DIR_NAME), sanitizedName)

        _uiState.update {
            it.copy(
                lastError = null,
                statusMessage = "Downloading ${watchapp.name} v${watchapp.version}...",
                downloadProgress = DownloadProgressState(
                    targetId = watchapp.id,
                    label = "${watchapp.name} v${watchapp.version}",
                    downloadedBytes = 0L,
                    totalBytes = watchapp.sizeBytes,
                ),
            )
        }

        val effectiveUrl = resolveBranchUrl(watchapp.downloadUrl, _uiState.value.branch)
        val dlResult = client.downloadVerifiedFile(
            downloadUrl = effectiveUrl,
            expectedSha256 = watchapp.sha256,
            destinationFile = destFile,
            expectedSizeBytes = watchapp.sizeBytes,
            onProgress = { dl, total ->
                _uiState.update { state ->
                    state.copy(
                        downloadProgress = state.downloadProgress?.copy(
                            downloadedBytes = dl,
                            totalBytes = total,
                        ),
                    )
                }
            },
        )

        dlResult.onFailure { err ->
            Log.e(TAG, "Watchapp download failed for ${watchapp.id}", err)
            _uiState.update {
                it.copy(
                    downloadProgress = null,
                    lastError = err.message ?: "Download failed",
                    statusMessage = null,
                )
            }
            return Result.failure(err)
        }

        return try {
            withContext(Dispatchers.Main) {
                val contentUri = FileProvider.getUriForFile(
                    appContext,
                    "${appContext.packageName}.fileprovider",
                    destFile,
                )
                val baseIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(contentUri, PBW_MIME_TYPE)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val resolved = appContext.packageManager.queryIntentActivities(baseIntent, 0)
                if (resolved.isNotEmpty()) {
                    activityContext.startActivity(baseIntent)
                } else {
                    val chooser = Intent.createChooser(baseIntent, "Install ${watchapp.name} on Pebble").apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    activityContext.startActivity(chooser)
                }
            }

            markWatchappInstalled(watchapp)
            _uiState.update {
                it.copy(
                    downloadProgress = null,
                    statusMessage = "Sent ${watchapp.name} v${watchapp.version} to Pebble app.",
                )
            }
            Result.success(Unit)
        } catch (_: ActivityNotFoundException) {
            _uiState.update {
                it.copy(
                    downloadProgress = null,
                    lastError = "No Pebble / Core Devices app found to install .pbw files.",
                )
            }
            Result.failure(ActivityNotFoundException("No handler for .pbw"))
        } catch (t: Throwable) {
            Log.e(TAG, "Unable to launch .pbw installer for ${watchapp.id}", t)
            _uiState.update {
                it.copy(
                    downloadProgress = null,
                    lastError = "Could not open .pbw in Pebble app: ${t.message}",
                )
            }
            Result.failure(t)
        }
    }

    fun markWatchappInstalled(watchapp: WatchappReleaseArtifact) {
        val currentMap = _uiState.value.installedWatchapps.toMutableMap()
        currentMap[watchapp.id] = InstalledWatchappRecord(
            version = watchapp.version,
            sha256 = watchapp.sha256,
            installedAtMs = System.currentTimeMillis(),
        )
        saveInstalledWatchapps(currentMap)
        _uiState.update { state ->
            recomputeFlags(
                state.copy(
                    installedWatchapps = currentMap,
                    statusMessage = "Marked ${watchapp.name} v${watchapp.version} as installed on watch.",
                ),
            )
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null, lastError = null) }
    }

    fun shouldNotifyForManifest(manifest: ReleaseManifest): Boolean {
        val signature = buildManifestSignature(manifest)
        val lastNotified = prefs.getString(KEY_LAST_NOTIFIED_SIGNATURE, null)
        return lastNotified != signature
    }

    fun recordNotifiedManifest(manifest: ReleaseManifest) {
        prefs.edit().putString(KEY_LAST_NOTIFIED_SIGNATURE, buildManifestSignature(manifest)).apply()
    }

    private fun buildManifestSignature(manifest: ReleaseManifest): String {
        val corePart = manifest.core?.let { "${it.versionCode}:${it.versionName}" } ?: "none"
        val watchPart = manifest.watchapps.joinToString(",") { "${it.id}:${it.version}:${it.sha256.take(8)}" }
        val compPart = manifest.companionApps.joinToString(",") { "${it.id}:${it.versionCode}:${it.sha256.take(8)}" }
        return "$corePart|$watchPart|$compPart"
    }

    private fun recomputeFlags(state: UpdateUiState): UpdateUiState {
        val manifest = state.manifest
        if (manifest == null) {
            return state.copy(
                coreUpdateAvailable = false,
                availableWatchappUpdateCount = 0,
                totalAvailableUpdates = 0,
            )
        }
        val coreUpdate = manifest.core?.let {
            UpdateVersionComparator.isCoreUpdateAvailable(
                installedVersionCode = state.installedCoreVersionCode,
                installedVersionName = state.installedCoreVersionName,
                remote = it,
            )
        } ?: false
        val coreDowngrade = manifest.core?.let {
            UpdateVersionComparator.isCoreDowngrade(
                installedVersionCode = state.installedCoreVersionCode,
                installedVersionName = state.installedCoreVersionName,
                remote = it,
            )
        } ?: false
        val visibleWatchapps = if (state.developerModeEnabled) {
            manifest.watchapps
        } else {
            manifest.watchapps.filter { it.id in PUBLIC_WATCHAPP_IDS }
        }
        val watchappUpdates = visibleWatchapps.count { remote ->
            val installed = state.installedWatchapps[remote.id]
            UpdateVersionComparator.isWatchappUpdateAvailable(
                installedVersion = installed?.version,
                installedSha256 = installed?.sha256,
                remote = remote,
            )
        }
        return state.copy(
            coreUpdateAvailable = coreUpdate,
            coreIsDowngrade = coreDowngrade,
            installedCompanionVersions = if (state.developerModeEnabled) {
                readInstalledCompanionVersions(manifest.companionApps)
            } else {
                emptyMap()
            },
            availableWatchappUpdateCount = watchappUpdates,
            totalAvailableUpdates = (if (coreUpdate) 1 else 0) + watchappUpdates,
        )
    }

    private fun readInstalledCompanionVersions(apps: List<CompanionAppReleaseArtifact>): Map<String, Pair<Long, String>> {
        val out = mutableMapOf<String, Pair<Long, String>>()
        for (a in apps) {
            runCatching {
                val info = appContext.packageManager.getPackageInfo(a.packageName, 0)
                val code = PackageInfoCompat.getLongVersionCode(info)
                val name = info.versionName ?: "1.0.0"
                out[a.id] = code to name
            }
        }
        return out
    }

    suspend fun downloadAndInstallCompanionApp(
        activityContext: Context,
        artifact: CompanionAppReleaseArtifact,
    ): Result<Unit> = downloadMutex.withLock {
        if (!canInstallPackages()) {
            openUnknownSourcesSettings(activityContext)
            return Result.failure(SecurityException("Install unknown apps permission required"))
        }
        val effectiveUrl = resolveBranchUrl(artifact.downloadUrl, _uiState.value.branch)
        val sanitizedName = sanitizeFilename(artifact.file, "${artifact.id}.apk")
        val destFile = File(File(appContext.cacheDir, UPDATES_DIR_NAME), sanitizedName)
        _uiState.update {
            it.copy(
                lastError = null,
                statusMessage = "Downloading ${artifact.name} v${artifact.versionName}...",
                downloadProgress = DownloadProgressState(
                    targetId = artifact.id,
                    label = "${artifact.name} v${artifact.versionName}",
                    downloadedBytes = 0L,
                    totalBytes = artifact.sizeBytes,
                ),
            )
        }
        val dl = client.downloadVerifiedFile(
            downloadUrl = effectiveUrl,
            expectedSha256 = artifact.sha256,
            destinationFile = destFile,
            expectedSizeBytes = artifact.sizeBytes,
            onProgress = { d, t ->
                _uiState.update { st -> st.copy(downloadProgress = st.downloadProgress?.copy(downloadedBytes = d, totalBytes = t)) }
            },
        )
        dl.onFailure { err ->
            _uiState.update { it.copy(downloadProgress = null, lastError = err.message ?: "Download failed") }
            return Result.failure(err)
        }
        return try {
            withContext(Dispatchers.Main) {
                val uri = FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", destFile)
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, APK_MIME_TYPE)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                activityContext.startActivity(intent)
            }
            _uiState.update {
                it.copy(downloadProgress = null, statusMessage = "Installer opened for ${artifact.name} v${artifact.versionName}.")
            }
            Result.success(Unit)
        } catch (t: Throwable) {
            _uiState.update { it.copy(downloadProgress = null, lastError = "Unable to open APK installer: ${t.message}") }
            Result.failure(t)
        }
    }

    private fun resolveBranchUrl(url: String, branch: String): String {
        val targetBranch = if (branch == "dev") "dev" else "main"
        return url.replace(Regex("/(main|dev)/Releases/"), "/$targetBranch/Releases/")
    }

    private suspend fun handleApkDowngrade(
        activityContext: Context,
        verifiedApk: File,
        targetVersionName: String,
    ): Result<Unit> {
        val savedName = "rxdev-core-v$targetVersionName.apk"
        val savedToDownloads = withContext(Dispatchers.IO) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, savedName)
                        put(MediaStore.Downloads.MIME_TYPE, APK_MIME_TYPE)
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val resolver = appContext.contentResolver
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: error("Unable to create Downloads entry")
                    resolver.openOutputStream(uri)?.use { out ->
                        verifiedApk.inputStream().use { inp -> inp.copyTo(out) }
                    }
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                } else {
                    @Suppress("DEPRECATION")
                    val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    if (!dir.exists()) dir.mkdirs()
                    verifiedApk.copyTo(File(dir, savedName), overwrite = true)
                }
            }.isSuccess
        }

        if (!savedToDownloads) {
            _uiState.update {
                it.copy(
                    downloadProgress = null,
                    lastError = "Unable to save v$targetVersionName APK to Downloads for downgrade.",
                )
            }
            return Result.failure(IllegalStateException("Downgrade save failed"))
        }

        return try {
            withContext(Dispatchers.Main) {
                val uninstallIntent = Intent(Intent.ACTION_DELETE, Uri.parse("package:${appContext.packageName}")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                activityContext.startActivity(uninstallIntent)
            }
            _uiState.update {
                it.copy(
                    downloadProgress = null,
                    statusMessage = "Saved $savedName to Downloads. Uninstall current version, then open $savedName in Downloads to finish downgrading.",
                )
            }
            Result.success(Unit)
        } catch (t: Throwable) {
            _uiState.update {
                it.copy(
                    downloadProgress = null,
                    lastError = "Saved $savedName to Downloads, but could not launch uninstaller: ${t.message}",
                )
            }
            Result.failure(t)
        }
    }

    private fun readInstalledCoreVersion(): Pair<Long, String> {
        return try {
            val info = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
            val code = PackageInfoCompat.getLongVersionCode(info)
            val name = info.versionName ?: "1.0.0"
            code to name
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to read PackageInfo version", t)
            1L to "1.0.0"
        }
    }

    private fun loadInstalledWatchapps(): Map<String, InstalledWatchappRecord> {
        val raw = prefs.getString(KEY_INSTALLED_WATCHAPPS, null) ?: return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, InstalledWatchappRecord>>(raw)
        }.getOrDefault(emptyMap())
    }

    private fun saveInstalledWatchapps(map: Map<String, InstalledWatchappRecord>) {
        prefs.edit().putString(KEY_INSTALLED_WATCHAPPS, json.encodeToString(map)).apply()
    }

    private fun loadCachedManifest(): ReleaseManifest? {
        val raw = prefs.getString(KEY_CACHED_MANIFEST, null) ?: return null
        return runCatching {
            json.decodeFromString(ReleaseManifest.serializer(), raw)
        }.getOrNull()
    }

    private fun saveCachedManifest(manifest: ReleaseManifest) {
        prefs.edit().putString(KEY_CACHED_MANIFEST, json.encodeToString(manifest)).apply()
    }

    private fun sanitizeFilename(raw: String, fallback: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\').trim()
        return base.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { fallback }
    }

    companion object {
        private const val TAG = "RxUpdateManager"
        val PUBLIC_WATCHAPP_IDS = setOf("keepebble", "launchpad")
        private val EXTERNAL_REPOS = listOf(UpdateRepositoryClient.CLAIRVOYANCE_REPO)
        private const val PREFS_NAME = "rxdev_update_prefs"
        private const val KEY_REPO = "repo"
        private const val KEY_BRANCH = "branch"
        private const val KEY_DEVELOPER_MODE = "developer_mode_enabled"
        private const val KEY_AUTO_CHECK = "auto_check_enabled"
        private const val KEY_LAST_CHECKED_MS = "last_checked_ms"
        private const val KEY_INSTALLED_WATCHAPPS = "installed_watchapps_json"
        private const val KEY_CACHED_MANIFEST = "cached_manifest_json"
        private const val KEY_LAST_NOTIFIED_SIGNATURE = "last_notified_signature"

        private const val UPDATES_DIR_NAME = "updates"
        private const val CORE_TARGET_ID = "rxdev_core"
        private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
        private const val PBW_MIME_TYPE = "application/octet-stream"
        private const val DEFAULT_STALE_INTERVAL_MS = 6L * 60L * 60L * 1000L
    }
}
