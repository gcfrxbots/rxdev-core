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
import android.view.Display
import android.view.Surface
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.keepebble.companion.ui.MainActivity
import com.keepebble.core.shutterbeam.PhoneOrientation
import com.keepebble.core.shutterbeam.ShutterbeamOrientationTransform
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
    private var captureW: Int = 320
    private var captureH: Int = 640
    private var captureLandscape: Boolean = false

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
        val isDispLandscape = metrics.widthPixels > metrics.heightPixels
        val shortSide = 320
        val aspect = if (isDispLandscape) {
            metrics.widthPixels.toFloat() / metrics.heightPixels.toFloat().coerceAtLeast(1f)
        } else {
            metrics.heightPixels.toFloat() / metrics.widthPixels.toFloat().coerceAtLeast(1f)
        }
        val longSide = (shortSide * aspect).toInt().coerceIn(320, 720)
        val initW = if (isDispLandscape) longSide else shortSide
        val initH = if (isDispLandscape) shortSide else longSide

        val reader = ImageReader.newInstance(initW, initH, PixelFormat.RGBA_8888, 2)
        val vDisplay = projection.createVirtualDisplay(
            "ShutterbeamViewfinder",
            initW,
            initH,
            metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            mainHandler,
        )

        mediaProjection = projection
        imageReader = reader
        virtualDisplay = vDisplay
        captureW = initW
        captureH = initH
        captureLandscape = isDispLandscape
        instance = this
        _isRunning.value = true
    }

    private fun resizeProjectionForDisplay(isDispLandscape: Boolean) {
        val vDisplay = virtualDisplay ?: return
        val metrics = resources.displayMetrics
        val shortSide = 320
        val aspect = if (isDispLandscape) {
            metrics.widthPixels.toFloat() / metrics.heightPixels.toFloat().coerceAtLeast(1f)
        } else {
            metrics.heightPixels.toFloat() / metrics.widthPixels.toFloat().coerceAtLeast(1f)
        }
        val longSide = (shortSide * aspect).toInt().coerceIn(320, 720)
        val newW = if (isDispLandscape) longSide else shortSide
        val newH = if (isDispLandscape) shortSide else longSide
        if (newW == captureW && newH == captureH && isDispLandscape == captureLandscape) return

        val oldReader = imageReader
        val newReader = ImageReader.newInstance(newW, newH, PixelFormat.RGBA_8888, 2)
        runCatching {
            vDisplay.resize(newW, newH, metrics.densityDpi)
            vDisplay.surface = newReader.surface
            imageReader = newReader
            captureW = newW
            captureH = newH
            captureLandscape = isDispLandscape
            lastCachedCropKey = ""
            oldReader?.close()
        }.onFailure { err ->
            Log.w(TAG, "Failed resizing VirtualDisplay for orientation change", err)
            runCatching { newReader.close() }
        }
    }

    /**
     * Samples the latest ImageReader RGBA_8888 ByteBuffer directly into an ARGB IntArray
     * without allocating or copying intermediate Bitmaps. Rotates and letterboxes upright
     * when the phone is held in landscape mode.
     */
    @Synchronized
    fun captureLatestPixels(
        targetWidth: Int,
        targetHeight: Int,
        cropTopFrac: Float,
        cropBottomFrac: Float,
        phoneOrientation: PhoneOrientation = PhoneOrientation.PORTRAIT,
    ): IntArray? {
        val metrics = resources.displayMetrics
        val dispLandscape = metrics.widthPixels > metrics.heightPixels
        if (dispLandscape != captureLandscape) {
            resizeProjectionForDisplay(dispLandscape)
        }

        val reader = imageReader ?: return null
        val dm = getSystemService(DisplayManager::class.java)
        val surfaceRotation = dm?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        val displayRotCw = ShutterbeamOrientationTransform.displayRotationToCwDegrees(surfaceRotation)
        val cropKey = "$targetWidth:$targetHeight:$cropTopFrac:$cropBottomFrac:${phoneOrientation.wireCode}:$displayRotCw"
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

            val plan = ShutterbeamOrientationTransform.computeSamplingPlan(
                srcW = srcW,
                srcH = srcH,
                targetW = targetWidth,
                targetH = targetHeight,
                cropTopFrac = cropTopFrac,
                cropBottomFrac = cropBottomFrac,
                phoneOrientation = phoneOrientation,
                displayRotationCw = displayRotCw,
            )

            val needed = targetWidth * targetHeight
            var out = reusablePixels
            if (out == null || out.size != needed) {
                out = IntArray(needed)
                reusablePixels = out
            }

            // Fill top/bottom letterbox bars with solid black for CODEC_SOLID compression
            val black = 0xFF000000.toInt()
            val boxTop = plan.dstBoxTop.coerceIn(0, targetHeight)
            val boxEnd = (boxTop + plan.dstBoxH).coerceIn(boxTop, targetHeight)
            for (y in 0 until boxTop) {
                val off = y * targetWidth
                for (x in 0 until targetWidth) out[off + x] = black
            }
            for (y in boxEnd until targetHeight) {
                val off = y * targetWidth
                for (x in 0 until targetWidth) out[off + x] = black
            }

            val boxH = (boxEnd - boxTop).coerceAtLeast(1)
            val srcRight = (plan.srcLeft + plan.srcSpanW).coerceAtMost(srcW)
            val srcBot = (plan.srcTop + plan.srcSpanH).coerceAtMost(srcH)
            val safeSpanW = (srcRight - plan.srcLeft).coerceAtLeast(1)
            val safeSpanH = (srcBot - plan.srcTop).coerceAtLeast(1)

            when (plan.extraRotateCw) {
                270 -> {
                    // 90° CCW (Landscape-Left): watch top-left samples portrait top-right
                    val stepSyPerDx = (safeSpanH shl 16) / targetWidth
                    val stepSxPerDy = (safeSpanW shl 16) / boxH
                    var sxFp = ((srcRight - 1) shl 16) - (stepSxPerDy ushr 2)
                    for (dy in boxTop until boxEnd) {
                        val sx0 = (sxFp ushr 16).coerceIn(0, srcW - 1)
                        val sx1 = (sx0 - 1).coerceAtLeast(0)
                        val offX0 = sx0 * pixelStride
                        val offX1 = sx1 * pixelStride
                        var syFp = (plan.srcTop shl 16) + (stepSyPerDx ushr 2)
                        val outRowOffset = dy * targetWidth
                        for (dx in 0 until targetWidth) {
                            val sy0 = (syFp ushr 16).coerceIn(0, srcH - 1)
                            val sy1 = (sy0 + 1).coerceAtMost(srcH - 1)
                            val rb0 = sy0 * rowStride
                            val rb1 = sy1 * rowStride
                            val i00 = rb0 + offX0
                            val i10 = rb0 + offX1
                            val i01 = rb1 + offX0
                            val i11 = rb1 + offX1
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
                            syFp += stepSyPerDx
                        }
                        sxFp -= stepSxPerDy
                    }
                }
                90 -> {
                    // 90° CW (Landscape-Right): watch top-left samples portrait bottom-left
                    val stepSyPerDx = (safeSpanH shl 16) / targetWidth
                    val stepSxPerDy = (safeSpanW shl 16) / boxH
                    var sxFp = (plan.srcLeft shl 16) + (stepSxPerDy ushr 2)
                    for (dy in boxTop until boxEnd) {
                        val sx0 = (sxFp ushr 16).coerceIn(0, srcW - 1)
                        val sx1 = (sx0 + 1).coerceAtMost(srcW - 1)
                        val offX0 = sx0 * pixelStride
                        val offX1 = sx1 * pixelStride
                        var syFp = ((srcBot - 1) shl 16) - (stepSyPerDx ushr 2)
                        val outRowOffset = dy * targetWidth
                        for (dx in 0 until targetWidth) {
                            val sy0 = (syFp ushr 16).coerceIn(0, srcH - 1)
                            val sy1 = (sy0 - 1).coerceAtLeast(0)
                            val rb0 = sy0 * rowStride
                            val rb1 = sy1 * rowStride
                            val i00 = rb0 + offX0
                            val i10 = rb0 + offX1
                            val i01 = rb1 + offX0
                            val i11 = rb1 + offX1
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
                            syFp -= stepSyPerDx
                        }
                        sxFp += stepSxPerDy
                    }
                }
                else -> {
                    val stepXFp = (safeSpanW shl 16) / targetWidth
                    val stepYFp = (safeSpanH shl 16) / boxH
                    var syFp = (plan.srcTop shl 16) + (stepYFp ushr 2)
                    for (dy in boxTop until boxEnd) {
                        val sy0 = (syFp ushr 16).coerceIn(0, srcH - 1)
                        val sy1 = (sy0 + 1).coerceAtMost(srcH - 1)
                        val rowBase0 = sy0 * rowStride
                        val rowBase1 = sy1 * rowStride
                        var sxFp = (plan.srcLeft shl 16) + (stepXFp ushr 2)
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
                }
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
