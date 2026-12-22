package com.keepebble.companion.clairvoyance

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Provides smoothed true-north heading from Android's TYPE_ROTATION_VECTOR (falling back to
 * accelerometer + magnetometer) and computes magnetic declination via GeomagneticField so the
 * watch compass stays calibrated to True North without manual user steps.
 */
class PhoneHeadingTracker(
    context: Context,
    private val onHeadingDeg: (Int) -> Unit,
) : SensorEventListener {

    private val sensorManager = context.applicationContext.getSystemService(SensorManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val rotMatrix = FloatArray(9)
    private val orientation = FloatArray(3)
    private val accelValues = FloatArray(3)
    private val magValues = FloatArray(3)
    private var hasAccel = false
    private var hasMag = false

    @Volatile
    private var started = false
    @Volatile
    private var declinationDeg = 0f
    private var lastEmittedDeg = -999
    private var lastEmitMs = 0L

    fun updateDeclination(lat: Double, lon: Double, altMeters: Double = 0.0): Int {
        val field = GeomagneticField(
            lat.toFloat(),
            lon.toFloat(),
            altMeters.toFloat(),
            System.currentTimeMillis(),
        )
        declinationDeg = field.declination
        return declinationDeg.roundToInt()
    }

    fun start() {
        val sm = sensorManager ?: return
        if (started) return
        started = true
        lastEmittedDeg = -999
        mainHandler.post {
            if (!started) return@post
            val rotVec = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            if (rotVec != null) {
                sm.registerListener(this, rotVec, SensorManager.SENSOR_DELAY_UI)
            } else {
                val acc = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
                val mag = sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
                if (acc != null) sm.registerListener(this, acc, SensorManager.SENSOR_DELAY_UI)
                if (mag != null) sm.registerListener(this, mag, SensorManager.SENSOR_DELAY_UI)
            }
        }
    }

    fun stop() {
        if (!started) return
        started = false
        mainHandler.post {
            sensorManager?.unregisterListener(this)
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (!started || event == null) return

        val azimuthDeg: Float = when (event.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)
                SensorManager.getOrientation(rotMatrix, orientation)
                ((orientation[0] * 180.0 / PI).toFloat() + declinationDeg)
            }
            Sensor.TYPE_ACCELEROMETER -> {
                System.arraycopy(event.values, 0, accelValues, 0, minOf(3, event.values.size))
                hasAccel = true
                if (!hasMag) return
                if (!SensorManager.getRotationMatrix(rotMatrix, null, accelValues, magValues)) return
                SensorManager.getOrientation(rotMatrix, orientation)
                ((orientation[0] * 180.0 / PI).toFloat() + declinationDeg)
            }
            Sensor.TYPE_MAGNETIC_FIELD -> {
                System.arraycopy(event.values, 0, magValues, 0, minOf(3, event.values.size))
                hasMag = true
                if (!hasAccel) return
                if (!SensorManager.getRotationMatrix(rotMatrix, null, accelValues, magValues)) return
                SensorManager.getOrientation(rotMatrix, orientation)
                ((orientation[0] * 180.0 / PI).toFloat() + declinationDeg)
            }
            else -> return
        }

        val normalized = (((azimuthDeg.roundToInt() % 360) + 360) % 360)
        val now = System.currentTimeMillis()
        var diff = abs(normalized - lastEmittedDeg)
        if (diff > 180) diff = 360 - diff

        if (lastEmittedDeg < 0 || (diff >= 2 && now - lastEmitMs >= 70L)) {
            lastEmittedDeg = normalized
            lastEmitMs = now
            onHeadingDeg(normalized)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
