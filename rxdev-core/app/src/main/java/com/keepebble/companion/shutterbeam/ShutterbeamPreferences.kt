package com.keepebble.companion.shutterbeam

import android.content.Context
import android.content.SharedPreferences
import com.keepebble.core.shutterbeam.ShutterbeamProtocol

data class ShutterbeamSettings(
    val enabled: Boolean = true,
    val cameraPackage: String = "",
    val preset: Int = ShutterbeamProtocol.PRESET_ADAPTIVE_CRISP.toInt(),
    val autoDetectShutter: Boolean = true,
    val portraitTapXFrac: Float = 0.50f,
    val portraitTapYFrac: Float = 0.87f,
    val landscapeTapXFrac: Float = 0.89f,
    val landscapeTapYFrac: Float = 0.50f,
    val switchPortraitTapXFrac: Float = 0.82f,
    val switchPortraitTapYFrac: Float = 0.87f,
    val switchLandscapeTapXFrac: Float = 0.89f,
    val switchLandscapeTapYFrac: Float = 0.18f,
    val flashPortraitTapXFrac: Float = -1f,
    val flashPortraitTapYFrac: Float = -1f,
    val flashLandscapeTapXFrac: Float = -1f,
    val flashLandscapeTapYFrac: Float = -1f,
    val cropTopFrac: Float = 0.14f,
    val cropBottomFrac: Float = 0.78f,
    val autoPromptHighFps: Boolean = true,
    val keepBacklightOn: Boolean = true,
    val bleThrottleBytesPerSec: Int = ShutterbeamPreferences.DEFAULT_BLE_BYTES_PER_SEC,
)

class ShutterbeamPreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): ShutterbeamSettings = ShutterbeamSettings(
        enabled = prefs.getBoolean(KEY_ENABLED, true),
        cameraPackage = prefs.getString(KEY_CAMERA_PKG, "").orEmpty().trim(),
        preset = prefs.getInt(KEY_PRESET, ShutterbeamProtocol.PRESET_ADAPTIVE_CRISP.toInt())
            .coerceIn(0, 3),
        autoDetectShutter = prefs.getBoolean(KEY_AUTO_DETECT_SHUTTER, true),
        portraitTapXFrac = prefs.getFloat(KEY_PORTRAIT_X, 0.50f).coerceIn(0.05f, 0.95f),
        portraitTapYFrac = prefs.getFloat(KEY_PORTRAIT_Y, 0.87f).coerceIn(0.05f, 0.95f),
        landscapeTapXFrac = prefs.getFloat(KEY_LANDSCAPE_X, 0.89f).coerceIn(0.05f, 0.95f),
        landscapeTapYFrac = prefs.getFloat(KEY_LANDSCAPE_Y, 0.50f).coerceIn(0.05f, 0.95f),
        switchPortraitTapXFrac = prefs.getFloat(KEY_SWITCH_PORTRAIT_X, 0.82f).coerceIn(0.05f, 0.95f),
        switchPortraitTapYFrac = prefs.getFloat(KEY_SWITCH_PORTRAIT_Y, 0.87f).coerceIn(0.05f, 0.95f),
        switchLandscapeTapXFrac = prefs.getFloat(KEY_SWITCH_LANDSCAPE_X, 0.89f).coerceIn(0.05f, 0.95f),
        switchLandscapeTapYFrac = prefs.getFloat(KEY_SWITCH_LANDSCAPE_Y, 0.18f).coerceIn(0.05f, 0.95f),
        flashPortraitTapXFrac = loadOptionalCoord(KEY_FLASH_PORTRAIT_X),
        flashPortraitTapYFrac = loadOptionalCoord(KEY_FLASH_PORTRAIT_Y),
        flashLandscapeTapXFrac = loadOptionalCoord(KEY_FLASH_LANDSCAPE_X),
        flashLandscapeTapYFrac = loadOptionalCoord(KEY_FLASH_LANDSCAPE_Y),
        cropTopFrac = prefs.getFloat(KEY_CROP_TOP, 0.14f).coerceIn(0.0f, 0.45f),
        cropBottomFrac = prefs.getFloat(KEY_CROP_BOTTOM, 0.78f).coerceIn(0.50f, 1.0f),
        autoPromptHighFps = prefs.getBoolean(KEY_AUTO_PROMPT_HIGH_FPS, true),
        keepBacklightOn = prefs.getBoolean(KEY_KEEP_BACKLIGHT, true),
        bleThrottleBytesPerSec = prefs.getInt(KEY_BLE_THROTTLE, DEFAULT_BLE_BYTES_PER_SEC),
    )

    fun update(transform: (ShutterbeamSettings) -> ShutterbeamSettings): ShutterbeamSettings {
        val next = transform(load())
        prefs.edit()
            .putBoolean(KEY_ENABLED, next.enabled)
            .putString(KEY_CAMERA_PKG, next.cameraPackage.trim())
            .putInt(KEY_PRESET, next.preset.coerceIn(0, 3))
            .putBoolean(KEY_AUTO_DETECT_SHUTTER, next.autoDetectShutter)
            .putFloat(KEY_PORTRAIT_X, next.portraitTapXFrac.coerceIn(0.05f, 0.95f))
            .putFloat(KEY_PORTRAIT_Y, next.portraitTapYFrac.coerceIn(0.05f, 0.95f))
            .putFloat(KEY_LANDSCAPE_X, next.landscapeTapXFrac.coerceIn(0.05f, 0.95f))
            .putFloat(KEY_LANDSCAPE_Y, next.landscapeTapYFrac.coerceIn(0.05f, 0.95f))
            .putFloat(KEY_SWITCH_PORTRAIT_X, next.switchPortraitTapXFrac.coerceIn(0.05f, 0.95f))
            .putFloat(KEY_SWITCH_PORTRAIT_Y, next.switchPortraitTapYFrac.coerceIn(0.05f, 0.95f))
            .putFloat(KEY_SWITCH_LANDSCAPE_X, next.switchLandscapeTapXFrac.coerceIn(0.05f, 0.95f))
            .putFloat(KEY_SWITCH_LANDSCAPE_Y, next.switchLandscapeTapYFrac.coerceIn(0.05f, 0.95f))
            .putFloat(KEY_FLASH_PORTRAIT_X, clampOptionalCoord(next.flashPortraitTapXFrac))
            .putFloat(KEY_FLASH_PORTRAIT_Y, clampOptionalCoord(next.flashPortraitTapYFrac))
            .putFloat(KEY_FLASH_LANDSCAPE_X, clampOptionalCoord(next.flashLandscapeTapXFrac))
            .putFloat(KEY_FLASH_LANDSCAPE_Y, clampOptionalCoord(next.flashLandscapeTapYFrac))
            .putFloat(KEY_CROP_TOP, next.cropTopFrac.coerceIn(0.0f, 0.45f))
            .putFloat(KEY_CROP_BOTTOM, next.cropBottomFrac.coerceIn(0.50f, 1.0f))
            .putBoolean(KEY_AUTO_PROMPT_HIGH_FPS, next.autoPromptHighFps)
            .putBoolean(KEY_KEEP_BACKLIGHT, next.keepBacklightOn)
            .putInt(KEY_BLE_THROTTLE, next.bleThrottleBytesPerSec)
            .apply()
        return next
    }

    private fun loadOptionalCoord(key: String): Float {
        val raw = prefs.getFloat(key, -1f)
        return if (raw < 0f) -1f else raw.coerceIn(0.02f, 0.98f)
    }

    private fun clampOptionalCoord(value: Float): Float =
        if (value < 0f) -1f else value.coerceIn(0.02f, 0.98f)

    companion object {
        const val DEFAULT_BLE_BYTES_PER_SEC = 8192
        private const val PREFS_NAME = "rxdev_shutterbeam_prefs"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_CAMERA_PKG = "camera_pkg"
        private const val KEY_PRESET = "preset"
        private const val KEY_AUTO_DETECT_SHUTTER = "auto_detect_shutter"
        private const val KEY_PORTRAIT_X = "portrait_x"
        private const val KEY_PORTRAIT_Y = "portrait_y"
        private const val KEY_LANDSCAPE_X = "landscape_x"
        private const val KEY_LANDSCAPE_Y = "landscape_y"
        private const val KEY_SWITCH_PORTRAIT_X = "switch_portrait_x"
        private const val KEY_SWITCH_PORTRAIT_Y = "switch_portrait_y"
        private const val KEY_SWITCH_LANDSCAPE_X = "switch_landscape_x"
        private const val KEY_SWITCH_LANDSCAPE_Y = "switch_landscape_y"
        private const val KEY_FLASH_PORTRAIT_X = "flash_portrait_x"
        private const val KEY_FLASH_PORTRAIT_Y = "flash_portrait_y"
        private const val KEY_FLASH_LANDSCAPE_X = "flash_landscape_x"
        private const val KEY_FLASH_LANDSCAPE_Y = "flash_landscape_y"
        private const val KEY_CROP_TOP = "crop_top"
        private const val KEY_CROP_BOTTOM = "crop_bottom"
        private const val KEY_AUTO_PROMPT_HIGH_FPS = "auto_prompt_high_fps"
        private const val KEY_KEEP_BACKLIGHT = "keep_backlight_on"
        private const val KEY_BLE_THROTTLE = "ble_throttle_bps"
    }
}
