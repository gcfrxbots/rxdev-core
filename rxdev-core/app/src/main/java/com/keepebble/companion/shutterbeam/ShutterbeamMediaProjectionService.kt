package com.keepebble.companion.shutterbeam

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.keepebble.companion.ui.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * High-FPS capture backend using a VirtualDisplay + zero-copy ImageReader ByteBuffer sampling.
 */
class ShutterbeamMediaProjectionService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var reusablePixels: IntArray? = null
    private var lastCachedCropKey: String = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureNotificationChannel()
        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to start MediaProjection FGS", t)
            stopSelf()
            return START_NOT_STICKY
        }

        when (intent?.action) {
            ACTION_STOP -> {
                stopCaptureInternal()
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                if (resultCode == Activity.RESULT_OK && data != null) {
                    startProjection(resultCode, data)
                } else {
                    stopCaptureInternal()
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun startProjection(resultCode: Int, data: Intent) {
        stopCaptureInternal()
        val mpm = getSystemService(MediaProjectionManager::class.java) ?: return
        val projection = mpm.getMediaProjection(resultCode, data) ?: return
        projection.registerCallback(
            object : MediaProjection.Callback() {
                override fun onStop() {
                    stopCaptureInternal()
                    stopSelf()
                }
            },
            mainHandler,
        )

        val metrics = resources.displayMetrics
        val captureW = 320
        val aspect = metrics.heightPixels.toFloat() / metrics.widthPixels.toFloat().coerceAtLeast(1f)
        val captureH = (captureW * aspect).toInt().coerceIn(320, 720)

        val reader = ImageReader.newInstance(captureW, captureH, PixelFormat.RGBA_8888, 2)
        val vDisplay = projection.createVirtualDisplay(
            "ShutterbeamViewfinder",
            captureW,
            captureH,
            metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            mainHandler,
        )

        mediaProjection = projection
        imageReader = reader
        virtualDisplay = vDisplay
        instance = this
        _isRunning.value = true
    }

    /**
     * Samples the latest ImageReader RGBA_8888 ByteBuffer directly into an ARGB IntArray
     * without allocating or copying intermediate Bitmaps.
     */
    @Synchronized
    fun captureLatestPixels(
        targetWidth: Int,
        targetHeight: Int,
        cropTopFrac: Float,
        cropBottomFrac: Float,
    ): IntArray? {
        val reader = imageReader ?: return null
        val cropKey = "$targetWidth:$targetHeight:$cropTopFrac:$cropBottomFrac"
        val image = reader.acquireLatestImage()
        if (image == null) {
            return if (lastCachedCropKey == cropKey) reusablePixels else null
        }
        return try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val srcW = image.width
            val srcH = image.height

            val topPx = (srcH * cropTopFrac).toInt().coerceIn(0, (srcH - 16).coerceAtLeast(0))
            val botPx = (srcH * cropBottomFrac).toInt().coerceIn(topPx + 16, srcH)
            val cropH = (botPx - topPx).coerceAtLeast(1)
            val targetAspect = targetWidth.toFloat() / targetHeight.toFloat()
            val desiredW = (cropH * targetAspect).toInt().coerceIn(16, srcW)
            val leftPx = ((srcW - desiredW) / 2).coerceAtLeast(0)

            val needed = targetWidth * targetHeight
            var out = reusablePixels
            if (out == null || out.size != needed) {
                out = IntArray(needed)
                reusablePixels = out
            }

            // 16.16 fixed-point 2x2 box-filter downsampling across cropped source region
            val stepXFp = (desiredW shl 16) / targetWidth
            val stepYFp = (cropH shl 16) / targetHeight
            var syFp = (topPx shl 16) + (stepYFp ushr 2)

            for (dy in 0 until targetHeight) {
                val sy0 = (syFp ushr 16).coerceIn(0, srcH - 1)
                val sy1 = (sy0 + 1).coerceAtMost(srcH - 1)
                val rowBase0 = sy0 * rowStride
                val rowBase1 = sy1 * rowStride
                var sxFp = (leftPx shl 16) + (stepXFp ushr 2)
                val outRowOffset = dy * targetWidth
                for (dx in 0 until targetWidth) {
                    val sx0 = (sxFp ushr 16).coerceIn(0, srcW - 1)
                    val sx1 = (sx0 + 1).coerceAtMost(srcW - 1)
                    val offX0 = sx0 * pixelStride
                    val offX1 = sx1 * pixelStride

                    val i00 = rowBase0 + offX0
                    val i10 = rowBase0 + offX1
                    val i01 = rowBase1 + offX0
                    val i11 = rowBase1 + offX1

                    val r = ((buffer.get(i00).toInt() and 0xFF) +
                        (buffer.get(i10).toInt() and 0xFF) +
                        (buffer.get(i01).toInt() and 0xFF) +
                        (buffer.get(i11).toInt() and 0xFF)) ushr 2
                    val g = ((buffer.get(i00 + 1).toInt() and 0xFF) +
                        (buffer.get(i10 + 1).toInt() and 0xFF) +
                        (buffer.get(i01 + 1).toInt() and 0xFF) +
                        (buffer.get(i11 + 1).toInt() and 0xFF)) ushr 2
                    val b = ((buffer.get(i00 + 2).toInt() and 0xFF) +
                        (buffer.get(i10 + 2).toInt() and 0xFF) +
                        (buffer.get(i01 + 2).toInt() and 0xFF) +
                        (buffer.get(i11 + 2).toInt() and 0xFF)) ushr 2

                    out[outRowOffset + dx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    sxFp += stepXFp
                }
                syFp += stepYFp
            }

            lastCachedCropKey = cropKey
            out
        } catch (t: Throwable) {
            Log.w(TAG, "Failed reading VirtualDisplay frame", t)
            null
        } finally {
            image.close()
        }
    }

    private fun stopCaptureInternal() {
        _isRunning.value = false
        if (instance === this) {
            instance = null
        }
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { mediaProjection?.stop() }
        mediaProjection = null
        reusablePixels = null
        lastCachedCropKey = ""
    }

    override fun onDestroy() {
        stopCaptureInternal()
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Shutterbeam Live Capture",
                NotificationManager.IMPORTANCE_LOW,
            )
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("Shutterbeam High-FPS Armed")
            .setContentText("Streams live when phone camera is open; pauses in standby")
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    companion object {
        private const val TAG = "ShutterbeamProjection"
        private const val CHANNEL_ID = "shutterbeam_projection_channel"
        private const val NOTIFICATION_ID = 4190

        const val ACTION_START = "com.keepebble.companion.shutterbeam.START"
        const val ACTION_STOP = "com.keepebble.companion.shutterbeam.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        @Volatile
        var instance: ShutterbeamMediaProjectionService? = null
            private set

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        fun start(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, ShutterbeamMediaProjectionService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, ShutterbeamMediaProjectionService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }
    }
}
