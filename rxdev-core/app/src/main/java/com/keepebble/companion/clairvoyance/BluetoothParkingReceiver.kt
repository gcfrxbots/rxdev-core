package com.keepebble.companion.clairvoyance

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.keepebble.companion.KeepebbleApplication
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Listens for Bluetooth ACL connect/disconnect events for the user's selected car device.
 * - On disconnect: actively samples high-accuracy GPS/fused updates to lock onto the exact spot.
 * - On reconnect: schedules [ParkingClearWorker] to clear parking if connected >= 2 minutes.
 */
class BluetoothParkingReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != BluetoothDevice.ACTION_ACL_CONNECTED &&
            action != BluetoothDevice.ACTION_ACL_DISCONNECTED
        ) {
            return
        }

        val appCtx = context.applicationContext
        val prefs = ClairvoyancePreferences(appCtx)
        val settings = prefs.load()
        if (!settings.enabled) return
        val targetAddr = settings.parkingBtAddress?.trim().orEmpty()
        if (targetAddr.isEmpty()) return

        val app = appCtx as? KeepebbleApplication
        val watchAppOpen = app?.pebbleCoreRouter?.activeWatchSessions?.value?.isNotEmpty() == true
        if (!watchAppOpen) {
            Log.d(TAG, "Ignoring BT event ($action): no Pebble watchapp open")
            return
        }

        val device = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            ?: return
        val deviceAddr = runCatching { device.address }.getOrNull().orEmpty()
        if (!deviceAddr.equals(targetAddr, ignoreCase = true)) return

        val module = app?.clairvoyanceModule
        val now = System.currentTimeMillis()

        when (action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                val updated = prefs.update { cur ->
                    val since = if (cur.parkingBtConnectedSinceMs > 0L) cur.parkingBtConnectedSinceMs else now
                    cur.copy(parkingBtConnectedSinceMs = since)
                }
                if (updated.hasSavedParking) {
                    ParkingClearWorker.schedule(appCtx, ParkingClearWorker.CLEAR_DELAY_MS)
                }
                module?.onParkingStateChanged()
            }

            BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                ParkingClearWorker.cancel(appCtx)
                prefs.update { cur -> cur.copy(parkingBtConnectedSinceMs = 0L) }

                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val loc = captureBestParkingLocation(
                            context = appCtx,
                            timeoutMs = 8_000L,
                            minSampleMs = 1_500L,
                        )
                        if (loc != null) {
                            val savedAt = System.currentTimeMillis()
                            prefs.update { cur ->
                                cur.copy(
                                    savedParkingLat = loc.latitude,
                                    savedParkingLon = loc.longitude,
                                    savedParkingAtMs = savedAt,
                                    parkingBtConnectedSinceMs = 0L,
                                )
                            }
                            Log.i(
                                TAG,
                                "Saved parking location on BT disconnect ($deviceAddr, acc=${loc.accuracy}m, prov=${loc.provider})",
                            )

                            val needsRefinement = loc.accuracy > 20f || (loc.hasSpeed() && loc.speed > 2.0f)
                            if (needsRefinement && app != null) {
                                val initialAcc = loc.accuracy
                                app.applicationScope.launch {
                                    val refined = captureBestParkingLocation(
                                        context = appCtx,
                                        timeoutMs = 12_000L,
                                        minSampleMs = 2_000L,
                                    ) ?: return@launch
                                    val curAfter = prefs.load()
                                    if (curAfter.parkingBtConnectedSinceMs != 0L) return@launch
                                    if (refined.accuracy < initialAcc) {
                                        prefs.update { cur ->
                                            cur.copy(
                                                savedParkingLat = refined.latitude,
                                                savedParkingLon = refined.longitude,
                                                savedParkingAtMs = System.currentTimeMillis(),
                                                parkingBtConnectedSinceMs = 0L,
                                            )
                                        }
                                        Log.i(
                                            TAG,
                                            "Refined parking location ($deviceAddr, acc=${refined.accuracy}m < ${initialAcc}m)",
                                        )
                                        module?.onParkingStateChanged()
                                    }
                                }
                            }
                        } else {
                            Log.w(TAG, "BT disconnected ($deviceAddr) but no location was available")
                        }
                        module?.onParkingStateChanged()
                    } catch (t: Throwable) {
                        Log.w(TAG, "Error handling BT parking disconnect", t)
                    } finally {
                        pending.finish()
                    }
                }
            }
        }
    }

    companion object {
        private const val TAG = "BtParkingReceiver"
        private const val MAX_FRESH_AGE_NANOS = 15_000_000_000L // 15s
        private const val MAX_FALLBACK_AGE_NANOS = 120_000_000_000L // 120s
        private const val TIGHT_ACCURACY_METERS = 15f
        private const val MAX_SETTLED_SPEED_MPS = 2.0f

        @SuppressLint("MissingPermission")
        suspend fun captureBestParkingLocation(
            context: Context,
            timeoutMs: Long = 10_000L,
            minSampleMs: Long = 1_500L,
        ): Location? {
            val appCtx = context.applicationContext
            val hasFine = ContextCompat.checkSelfPermission(
                appCtx,
                Manifest.permission.ACCESS_FINE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
            val hasCoarse = ContextCompat.checkSelfPermission(
                appCtx,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasFine && !hasCoarse) return null

            val lm = appCtx.getSystemService(LocationManager::class.java) ?: return null
            val startedElapsedMs = SystemClock.elapsedRealtime()
            val lock = Any()
            var bestFresh: Location? = null
            var bestNetwork: Location? = null
            val done = CompletableDeferred<Location?>()

            fun scoreFix(loc: Location): Float {
                val acc = if (loc.hasAccuracy()) loc.accuracy else 999f
                val isHighQuality = loc.provider == LocationManager.GPS_PROVIDER ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && loc.provider == LocationManager.FUSED_PROVIDER && acc <= 25f)
                return if (isHighQuality) acc - 3f else acc
            }

            fun isBetterFix(candidate: Location, current: Location?): Boolean {
                if (current == null) return true
                val candScore = scoreFix(candidate)
                val curScore = scoreFix(current)
                if (candScore < curScore) return true
                // Prefer fresher fix when accuracy is within 5 meters
                val candAcc = if (candidate.hasAccuracy()) candidate.accuracy else 999f
                val curAcc = if (current.hasAccuracy()) current.accuracy else 999f
                return candidate.elapsedRealtimeNanos > current.elapsedRealtimeNanos && candAcc <= curAcc + 5f
            }

            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    val ageNanos = SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos
                    if (ageNanos > MAX_FRESH_AGE_NANOS) return

                    var shouldComplete: Location? = null
                    synchronized(lock) {
                        if (location.provider == LocationManager.NETWORK_PROVIDER) {
                            if (isBetterFix(location, bestNetwork)) {
                                bestNetwork = location
                            }
                        } else {
                            if (isBetterFix(location, bestFresh)) {
                                bestFresh = location
                            }
                        }

                        val elapsedMs = SystemClock.elapsedRealtime() - startedElapsedMs
                        val curBest = bestFresh
                        if (curBest != null && elapsedMs >= minSampleMs) {
                            val acc = if (curBest.hasAccuracy()) curBest.accuracy else 999f
                            val settled = !curBest.hasSpeed() || curBest.speed <= MAX_SETTLED_SPEED_MPS
                            if (acc <= TIGHT_ACCURACY_METERS && settled) {
                                shouldComplete = curBest
                            }
                        }
                    }
                    if (shouldComplete != null && !done.isCompleted) {
                        done.complete(shouldComplete)
                    }
                }

                @Deprecated("Deprecated in Android API 29")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
            }

            try {
                val mainLooper = Looper.getMainLooper()
                val mainExecutor = ContextCompat.getMainExecutor(appCtx)

                if (hasFine && runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)) {
                    runCatching {
                        lm.requestLocationUpdates(
                            LocationManager.GPS_PROVIDER,
                            500L,
                            0f,
                            listener,
                            mainLooper,
                        )
                    }
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    runCatching { lm.isProviderEnabled(LocationManager.FUSED_PROVIDER) }.getOrDefault(false)
                ) {
                    runCatching {
                        val req = LocationRequest.Builder(500L)
                            .setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
                            .setMinUpdateDistanceMeters(0f)
                            .build()
                        lm.requestLocationUpdates(
                            LocationManager.FUSED_PROVIDER,
                            req,
                            mainExecutor,
                            listener,
                        )
                    }
                }

                if (runCatching { lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false)) {
                    runCatching {
                        lm.requestLocationUpdates(
                            LocationManager.NETWORK_PROVIDER,
                            1_000L,
                            0f,
                            listener,
                            mainLooper,
                        )
                    }
                }

                val earlyWinner = withTimeoutOrNull(timeoutMs) { done.await() }
                if (earlyWinner != null) return earlyWinner
            } finally {
                runCatching { lm.removeUpdates(listener) }
            }

            synchronized(lock) {
                if (bestFresh != null) return bestFresh
                if (bestNetwork != null) return bestNetwork
            }

            // Fallback: only accept a cached fix < 120s old, picking lowest (best) accuracy
            val nowNanos = SystemClock.elapsedRealtimeNanos()
            val candidates = buildList {
                runCatching { lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) }.getOrNull()?.let(::add)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    runCatching { lm.getLastKnownLocation(LocationManager.FUSED_PROVIDER) }.getOrNull()?.let(::add)
                }
                runCatching { lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) }.getOrNull()?.let(::add)
                runCatching { lm.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER) }.getOrNull()?.let(::add)
            }.filter { loc ->
                (nowNanos - loc.elapsedRealtimeNanos) in 0L..MAX_FALLBACK_AGE_NANOS
            }

            return candidates.minByOrNull { loc ->
                if (loc.hasAccuracy()) loc.accuracy else Float.MAX_VALUE
            }
        }
    }
}
