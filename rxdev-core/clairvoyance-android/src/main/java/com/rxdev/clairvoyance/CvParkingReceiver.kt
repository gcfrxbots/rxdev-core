package com.rxdev.clairvoyance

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
import com.keepebble.core.clairvoyance.ClairvoyanceProtocol
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Listens for Bluetooth ACL connect/disconnect events matching the user's selected car device.
 * - On disconnect: captures high-accuracy GPS/Fused fix and saves the parked car location.
 * - On reconnect: schedules [CvParkingClearWorker] to clear parking after 2 minutes connected.
 */
class CvParkingReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != BluetoothDevice.ACTION_ACL_CONNECTED &&
            action != BluetoothDevice.ACTION_ACL_DISCONNECTED
        ) {
            return
        }

        val appCtx = context.applicationContext
        val app = appCtx as? ClairvoyanceApp
        val store = app?.store ?: ClairvoyanceStore(appCtx)
        val settings = store.load()
        val targetAddr = settings.parkingBtAddress?.trim().orEmpty()
        if (targetAddr.isEmpty()) return

        val device = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            ?: return
        val deviceAddr = runCatching { device.address }.getOrNull().orEmpty()
        if (!deviceAddr.equals(targetAddr, ignoreCase = true)) return

        val now = System.currentTimeMillis()
        when (action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                val updated = store.update { cur ->
                    val since = if (cur.parkingBtConnectedSinceMs > 0L) cur.parkingBtConnectedSinceMs else now
                    cur.copy(parkingBtConnectedSinceMs = since)
                }
                if (updated.hasSavedParking) {
                    CvParkingClearWorker.schedule(appCtx, CvParkingClearWorker.CLEAR_DELAY_MS)
                }
                app?.repository?.onParkingChanged()
            }

            BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                CvParkingClearWorker.cancel(appCtx)
                store.update { cur -> cur.copy(parkingBtConnectedSinceMs = 0L) }

                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val loc = captureBestParkingLocation(appCtx, timeoutMs = 8_000L, minSampleMs = 1_500L)
                        if (loc != null) {
                            val home = store.load().homeLocation
                            val nearHome = home != null && (home.lat != 0.0 || home.lon != 0.0) &&
                                ClairvoyanceProtocol.haversineMeters(loc.latitude, loc.longitude, home.lat, home.lon) <= HOME_PARKING_EXCLUSION_METERS
                            if (nearHome) {
                                Log.i(TAG, "Skipping parking save on BT disconnect: within 0.5 mi of Home")
                            } else {
                                store.update { cur ->
                                    cur.copy(
                                        savedParkingLat = loc.latitude,
                                        savedParkingLon = loc.longitude,
                                        savedParkingAtMs = System.currentTimeMillis(),
                                        parkingBtConnectedSinceMs = 0L,
                                    )
                                }
                                Log.i(TAG, "Saved parking location on BT disconnect ($deviceAddr, acc=${loc.accuracy}m)")

                                val needsRefine = loc.accuracy > 20f || (loc.hasSpeed() && loc.speed > 2.0f)
                                if (needsRefine && app != null) {
                                    val initAcc = loc.accuracy
                                    app.scope.launch(Dispatchers.IO) {
                                        val refined = captureBestParkingLocation(appCtx, timeoutMs = 12_000L, minSampleMs = 2_000L)
                                            ?: return@launch
                                        val curAfter = store.load()
                                        if (curAfter.parkingBtConnectedSinceMs != 0L) return@launch
                                        val homeAfter = curAfter.homeLocation
                                        val refinedNearHome = homeAfter != null && (homeAfter.lat != 0.0 || homeAfter.lon != 0.0) &&
                                            ClairvoyanceProtocol.haversineMeters(refined.latitude, refined.longitude, homeAfter.lat, homeAfter.lon) <= HOME_PARKING_EXCLUSION_METERS
                                        if (refinedNearHome) {
                                            Log.i(TAG, "Skipping refined parking save: within 0.5 mi of Home")
                                            return@launch
                                        }
                                        if (refined.accuracy < initAcc) {
                                            store.update { cur ->
                                                cur.copy(
                                                    savedParkingLat = refined.latitude,
                                                    savedParkingLon = refined.longitude,
                                                    savedParkingAtMs = System.currentTimeMillis(),
                                                    parkingBtConnectedSinceMs = 0L,
                                                )
                                            }
                                            app.repository.onParkingChanged()
                                        }
                                    }
                                }
                            }
                        } else {
                            Log.w(TAG, "BT disconnected ($deviceAddr) but no location fix was available")
                        }
                        app?.repository?.onParkingChanged()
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
        private const val TAG = "CvParkingReceiver"
        const val HOME_PARKING_EXCLUSION_METERS = 804.672 // 0.5 miles
        private const val MAX_FRESH_AGE_NANOS = 15_000_000_000L
        private const val MAX_FALLBACK_AGE_NANOS = 120_000_000_000L
        private const val TIGHT_ACCURACY_METERS = 15f
        private const val MAX_SETTLED_SPEED_MPS = 2.0f

        @SuppressLint("MissingPermission")
        suspend fun captureBestParkingLocation(
            context: Context,
            timeoutMs: Long = 10_000L,
            minSampleMs: Long = 1_500L,
        ): Location? {
            val appCtx = context.applicationContext
            val hasFine = ContextCompat.checkSelfPermission(appCtx, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
            val hasCoarse = ContextCompat.checkSelfPermission(appCtx, Manifest.permission.ACCESS_COARSE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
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

            fun isBetterFix(cand: Location, cur: Location?): Boolean {
                if (cur == null) return true
                if (scoreFix(cand) < scoreFix(cur)) return true
                val candAcc = if (cand.hasAccuracy()) cand.accuracy else 999f
                val curAcc = if (cur.hasAccuracy()) cur.accuracy else 999f
                return cand.elapsedRealtimeNanos > cur.elapsedRealtimeNanos && candAcc <= curAcc + 5f
            }

            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    val ageNanos = SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos
                    if (ageNanos > MAX_FRESH_AGE_NANOS) return

                    var winner: Location? = null
                    synchronized(lock) {
                        if (location.provider == LocationManager.NETWORK_PROVIDER) {
                            if (isBetterFix(location, bestNetwork)) bestNetwork = location
                        } else {
                            if (isBetterFix(location, bestFresh)) bestFresh = location
                        }
                        val elapsed = SystemClock.elapsedRealtime() - startedElapsedMs
                        val curBest = bestFresh
                        if (curBest != null && elapsed >= minSampleMs) {
                            val acc = if (curBest.hasAccuracy()) curBest.accuracy else 999f
                            val settled = !curBest.hasSpeed() || curBest.speed <= MAX_SETTLED_SPEED_MPS
                            if (acc <= TIGHT_ACCURACY_METERS && settled) winner = curBest
                        }
                    }
                    if (winner != null && !done.isCompleted) done.complete(winner)
                }

                @Deprecated("Deprecated in Android API 29")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
            }

            try {
                val mainLooper = Looper.getMainLooper()
                val mainExecutor = ContextCompat.getMainExecutor(appCtx)

                if (hasFine && runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)) {
                    runCatching { lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 500L, 0f, listener, mainLooper) }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    runCatching { lm.isProviderEnabled(LocationManager.FUSED_PROVIDER) }.getOrDefault(false)
                ) {
                    runCatching {
                        val req = LocationRequest.Builder(500L)
                            .setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
                            .setMinUpdateDistanceMeters(0f)
                            .build()
                        lm.requestLocationUpdates(LocationManager.FUSED_PROVIDER, req, mainExecutor, listener)
                    }
                }
                if (runCatching { lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false)) {
                    runCatching { lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 1_000L, 0f, listener, mainLooper) }
                }

                val early = withTimeoutOrNull(timeoutMs) { done.await() }
                if (early != null) return early
            } finally {
                runCatching { lm.removeUpdates(listener) }
            }

            synchronized(lock) {
                if (bestFresh != null) return bestFresh
                if (bestNetwork != null) return bestNetwork
            }

            val nowNanos = SystemClock.elapsedRealtimeNanos()
            val fallbacks = buildList {
                runCatching { lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) }.getOrNull()?.let(::add)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    runCatching { lm.getLastKnownLocation(LocationManager.FUSED_PROVIDER) }.getOrNull()?.let(::add)
                }
                runCatching { lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) }.getOrNull()?.let(::add)
                runCatching { lm.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER) }.getOrNull()?.let(::add)
            }.filter { (nowNanos - it.elapsedRealtimeNanos) in 0L..MAX_FALLBACK_AGE_NANOS }

            return fallbacks.minByOrNull { if (it.hasAccuracy()) it.accuracy else Float.MAX_VALUE }
        }
    }
}
