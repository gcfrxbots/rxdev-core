package com.keepebble.companion.pebble

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.util.Log
import com.keepebble.companion.shutterbeam.RxShutterAccessibilityService
import io.rebble.pebblekit2.client.DefaultPebbleInfoRetriever
import io.rebble.pebblekit2.client.DefaultPebbleSender
import io.rebble.pebblekit2.model.ConnectedWatch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull

data class InstalledPebbleApp(
    val packageName: String,
    val label: String,
)

/**
 * Low-level helpers to detect installed Pebble/Core companion apps, send lightweight
 * IPC keep-warm pings (preventing HyperOS Millet freezing), perform silent Stage 1
 * background wakes, and launch the Pebble Activity when Stage 2 escalation is required.
 */
object PebbleAppWakeHelper {
    private const val TAG = "PebbleAppWakeHelper"

    val KNOWN_PEBBLE_PACKAGES: List<String> = listOf(
        "coredevices.coreapp",
        "com.getpebble.android.basalt",
        "io.rebble.pebble",
        "com.getpebble.android",
        "nodomain.freeyourgadget.gadgetbridge",
        "coredevices.coreapp.debug",
    )

    private val SERVICE_NAME_HINTS = listOf(
        "pebble",
        "watch",
        "bluetooth",
        "connection",
        "sync",
    )

    fun detectInstalledPebbleApps(context: Context): List<InstalledPebbleApp> {
        val pm = context.packageManager
        return KNOWN_PEBBLE_PACKAGES.mapNotNull { pkg ->
            runCatching {
                val appInfo = pm.getApplicationInfo(pkg, 0)
                val label = pm.getApplicationLabel(appInfo).toString().ifBlank { pkg }
                InstalledPebbleApp(packageName = pkg, label = label)
            }.getOrNull()
        }
    }

    fun resolveTargetPackage(context: Context, configuredPackage: String): String? {
        val clean = configuredPackage.trim()
        if (clean.isNotEmpty()) {
            val installed = runCatching {
                context.packageManager.getApplicationInfo(clean, 0)
                true
            }.getOrDefault(false)
            if (installed) return clean
        }
        return detectInstalledPebbleApps(context).firstOrNull()?.packageName
    }

    /**
     * Lightweight local IPC ping against PebbleKit2's ContentProvider.
     * Causes zero watch radio traffic while keeping the Pebble companion process warm
     * against aggressive OEM app freezers such as HyperOS Millet.
     *
     * Returns null if the provider query threw or timed out.
     */
    suspend fun performKeepWarmPing(
        context: Context,
        targetPackage: String?,
    ): List<ConnectedWatch>? {
        val appCtx = context.applicationContext
        val result = runCatching {
            withTimeoutOrNull(2_500L) {
                val retriever = DefaultPebbleInfoRetriever(appCtx)
                retriever.getConnectedWatches().firstOrNull()
            }
        }.onFailure { err ->
            Log.d(TAG, "Keep-warm PebbleKit2 ping failed: ${err.message}")
        }.getOrNull()

        if (!targetPackage.isNullOrBlank() && result == null) {
            probePackageProviders(appCtx, targetPackage)
        }
        return result
    }

    /**
     * Stage 1 invisible background wake:
     * 1. Queries PebbleKit2 ContentProvider + any exported Pebble-related providers.
     * 2. Opens and closes a DefaultPebbleSender binder reference.
     * 3. Briefly binds (1.5s) to any exported, unprotected PebbleKit2/Pebble service.
     */
    suspend fun performSilentWake(
        context: Context,
        targetPackage: String?,
    ): Boolean {
        val appCtx = context.applicationContext
        var pokedSomething = false

        // 1. Touch PebbleKit2 ContentProvider
        val pkWatches = runCatching {
            withTimeoutOrNull(2_500L) {
                DefaultPebbleInfoRetriever(appCtx).getConnectedWatches().firstOrNull()
            }
        }.getOrNull()
        if (pkWatches != null) {
            pokedSomething = true
        }

        // 2. Touch DefaultPebbleSender binder
        runCatching {
            val sender = DefaultPebbleSender(appCtx)
            sender.close()
            pokedSomething = true
        }.onFailure { err ->
            Log.d(TAG, "DefaultPebbleSender poke ignored: ${err.message}")
        }

        if (targetPackage.isNullOrBlank()) {
            return pokedSomething
        }

        // 3. Probe exported ContentProviders on target Pebble package
        if (probePackageProviders(appCtx, targetPackage)) {
            pokedSomething = true
        }

        // 4. Briefly bind exported, non-permission-protected Pebble services
        val serviceComponents = findBindableServices(appCtx, targetPackage)
        for (component in serviceComponents.take(2)) {
            val bound = bindBriefly(appCtx, component, holdMs = 1_500L)
            if (bound) {
                pokedSomething = true
            }
        }

        Log.d(TAG, "Silent wake for $targetPackage completed (poked=$pokedSomething)")
        return pokedSomething
    }

    fun launchPebbleApp(
        context: Context,
        targetPackage: String,
        useNoAnimation: Boolean = true,
    ): Boolean {
        // Prefer Accessibility Service context when connected (BAL-exempt on Android 15/16).
        if (RxShutterAccessibilityService.launchAppFromBackground(context, targetPackage, useNoAnimation)) {
            return true
        }

        val intent = context.packageManager.getLaunchIntentForPackage(targetPackage)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (useNoAnimation) {
                addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
            }
        } ?: return false

        return runCatching {
            context.applicationContext.startActivity(intent)
            true
        }.onFailure { err ->
            Log.w(TAG, "Failed to launch Pebble app $targetPackage: ${err.message}")
        }.getOrDefault(false)
    }

    private fun probePackageProviders(context: Context, targetPackage: String): Boolean {
        var probed = false
        val pkgInfo = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    targetPackage,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_PROVIDERS.toLong()),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(targetPackage, PackageManager.GET_PROVIDERS)
            }
        }.getOrNull() ?: return false

        val providers = pkgInfo.providers ?: return false
        for (provider in providers) {
            if (!provider.exported) continue
            if (!provider.readPermission.isNullOrBlank()) continue
            val authority = provider.authority?.split(';')?.firstOrNull()?.trim().orEmpty()
            if (authority.isEmpty()) continue
            val lower = "$authority ${provider.name}".lowercase()
            if (SERVICE_NAME_HINTS.none { lower.contains(it) }) continue
            runCatching {
                val uri = Uri.parse("content://$authority")
                context.contentResolver.query(uri, null, null, null, null)?.use { /* touch only */ }
                probed = true
            }.onFailure {
                // Provider process may still have been spun up by ContentResolver even if URI path is rejected.
                probed = true
            }
        }
        return probed
    }

    private fun findBindableServices(context: Context, targetPackage: String): List<ComponentName> {
        val out = LinkedHashSet<ComponentName>()
        val pm = context.packageManager

        // First: services answering PebbleKit2 SEND_DATA_TO_WATCH
        runCatching {
            val queryIntent = Intent("io.rebble.pebblekit2.SEND_DATA_TO_WATCH").setPackage(targetPackage)
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentServices(queryIntent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentServices(queryIntent, 0)
            }
            for (ri in resolved) {
                val si = ri.serviceInfo ?: continue
                if (si.exported && si.permission.isNullOrBlank()) {
                    out.add(ComponentName(si.packageName, si.name))
                }
            }
        }

        // Second: exported unprotected services matching Pebble hints
        runCatching {
            val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(
                    targetPackage,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SERVICES.toLong()),
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(targetPackage, PackageManager.GET_SERVICES)
            }
            pkgInfo.services?.forEach { si ->
                if (si.exported && si.permission.isNullOrBlank()) {
                    val lower = si.name.lowercase()
                    if (SERVICE_NAME_HINTS.any { lower.contains(it) }) {
                        out.add(ComponentName(si.packageName, si.name))
                    }
                }
            }
        }

        return out.toList()
    }

    private suspend fun bindBriefly(
        context: Context,
        component: ComponentName,
        holdMs: Long,
    ): Boolean {
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) = Unit
            override fun onServiceDisconnected(name: ComponentName?) = Unit
        }
        val bound = runCatching {
            val intent = Intent().setComponent(component)
            context.bindService(intent, conn, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (!bound) return false
        try {
            delay(holdMs)
        } finally {
            runCatching { context.unbindService(conn) }
        }
        return true
    }
}
