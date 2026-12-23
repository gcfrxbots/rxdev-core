package com.keepebble.companion.shutterbeam

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference

/**
 * Translucent prompt trampoline that asks Android's system MediaProjection dialog when the
 * camera opens for Shutterbeam. If the user cancels or presses Shutter on the watch, it
 * finishes cleanly so Shutterbeam falls back to standard Accessibility capture.
 */
class MediaProjectionPromptActivity : ComponentActivity() {
    private var handledResult = false

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        handledResult = true
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            ShutterbeamMediaProjectionService.start(this, result.resultCode, data)
        } else {
            onDismissedCallback?.invoke()
        }
        finishWithoutAnimation()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        activeInstance = WeakReference(this)
        _isShowing.value = true

        val mpm = getSystemService(MediaProjectionManager::class.java)
        if (mpm == null) {
            onDismissedCallback?.invoke()
            finishWithoutAnimation()
            return
        }
        projectionLauncher.launch(mpm.createScreenCaptureIntent())
    }

    override fun onDestroy() {
        _isShowing.value = false
        lastPromptClosedMs = System.currentTimeMillis()
        if (activeInstance?.get() === this) {
            activeInstance = null
        }
        if (!handledResult && isFinishing) {
            onDismissedCallback?.invoke()
        }
        super.onDestroy()
    }

    private fun finishWithoutAnimation() {
        _isShowing.value = false
        lastPromptClosedMs = System.currentTimeMillis()
        finish()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    companion object {
        private val _isShowing = MutableStateFlow(false)
        val isShowing: StateFlow<Boolean> = _isShowing.asStateFlow()

        @Volatile
        var lastPromptClosedMs: Long = 0L
            private set

        @Volatile
        var onDismissedCallback: (() -> Unit)? = null

        @Volatile
        private var activeInstance: WeakReference<MediaProjectionPromptActivity>? = null

        fun launch(context: Context): Boolean {
            val intent = Intent(context.applicationContext, MediaProjectionPromptActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS,
                )
            }
            return runCatching {
                context.applicationContext.startActivity(intent)
                true
            }.getOrDefault(false)
        }

        /**
         * Cancels and closes an open MediaProjection consent popup without approving it
         * (e.g., when the user presses Shutter on the watch before answering the prompt).
         */
        fun dismissIfShowing(a11yService: RxShutterAccessibilityService?): Boolean {
            val wasShowing = _isShowing.value || activeInstance?.get() != null
            if (!wasShowing) return false

            _isShowing.value = false
            lastPromptClosedMs = System.currentTimeMillis()
            onDismissedCallback?.invoke()

            a11yService?.dismissSystemDialogIfOpen()
            activeInstance?.get()?.let { act ->
                act.runOnUiThread { act.finishWithoutAnimation() }
            }
            return true
        }
    }
}
