package com.keepebble.core.shutterbeam

import java.util.UUID

/**
 * Shared AppMessage protocol definitions for Shutterbeam (targeting Pebble Time 2 / emery).
 */
object ShutterbeamProtocol {
    val WATCHAPP_UUID: UUID = UUID.fromString("9d5b3f21-8c4e-4a7b-8d6f-2e9b4a8c3f02")

    // AppMessage Keys (uint32)
    const val KEY_MSG_TYPE: UInt = 1u
    const val KEY_FRAME_ID: UInt = 2u
    const val KEY_PRESET: UInt = 3u
    const val KEY_FLAGS: UInt = 4u
    const val KEY_TILE_DATA: UInt = 5u
    const val KEY_STATUS: UInt = 6u
    const val KEY_TEXT: UInt = 7u
    const val KEY_TIMER_SEC: UInt = 8u

    // Watch -> Phone opcodes
    const val MSG_W2P_START: UByte = 1u
    const val MSG_W2P_SHUTTER: UByte = 2u
    const val MSG_W2P_SET_PRESET: UByte = 3u
    const val MSG_W2P_FRAME_ACK: UByte = 4u
    const val MSG_W2P_STOP: UByte = 5u
    const val MSG_W2P_SWITCH_CAMERA: UByte = 6u
    const val MSG_W2P_TOGGLE_FLASH: UByte = 7u

    // Phone -> Watch opcodes
    const val MSG_P2W_TILE_CHUNK: UByte = 10u
    const val MSG_P2W_STATUS: UByte = 11u
    const val MSG_P2W_SHUTTER_ACK: UByte = 12u
    const val MSG_P2W_ORIENTATION: UByte = 13u
    const val MSG_P2W_FLASH_STATE: UByte = 14u

    // Frame flags bitmask
    const val FLAG_HI_RES: UByte = 0x01u
    const val FLAG_GRAYSCALE_2BIT: UByte = 0x02u
    const val FLAG_KEYFRAME: UByte = 0x04u
    const val FLAG_LAST_CHUNK: UByte = 0x08u
    const val FLAG_COLOR256: UByte = 0x10u
    const val FLAG_KEEP_BACKLIGHT: UByte = 0x20u
    const val FLAG_LANDSCAPE: UByte = 0x40u

    // Orientation codes (KEY_STATUS payload for MSG_P2W_ORIENTATION)
    const val ORIENT_PORTRAIT: UByte = 0u
    const val ORIENT_LANDSCAPE_LEFT: UByte = 1u
    const val ORIENT_LANDSCAPE_RIGHT: UByte = 2u

    // Flash state codes (KEY_STATUS payload for MSG_P2W_FLASH_STATE)
    const val FLASH_STATE_OFF: UByte = 0u
    const val FLASH_STATE_ON: UByte = 1u
    const val FLASH_STATE_UNAVAILABLE: UByte = 2u

    // Status codes
    const val STATUS_STREAMING: UByte = 0u
    const val STATUS_STARTING: UByte = 1u
    const val STATUS_SNAPPED: UByte = 2u
    const val STATUS_SETUP_REQUIRED: UByte = 3u
    const val STATUS_ERROR: UByte = 4u
    const val STATUS_CAMERA_CLOSED: UByte = 5u

    // Quality presets
    const val PRESET_TURBO_GRAY: UByte = 0u
    const val PRESET_SMOOTH_COLOR: UByte = 1u
    const val PRESET_ADAPTIVE_CRISP: UByte = 2u
    const val PRESET_MAX_DETAIL: UByte = 3u

    // Emery display & tile geometry
    const val EMERY_WIDTH = 200
    const val EMERY_HEIGHT = 228
    const val HALF_WIDTH = 100
    const val HALF_HEIGHT = 114

    const val HALF_COLS = 10
    const val HALF_ROWS = 6
    const val HALF_TILE_W = 10
    const val HALF_TILE_H = 19
    const val HALF_TILE_COUNT = HALF_COLS * HALF_ROWS // 60

    const val HI_COLS = 10
    const val HI_ROWS = 12
    const val HI_TILE_W = 20
    const val HI_TILE_H = 19
    const val HI_TILE_COUNT = HI_COLS * HI_ROWS // 120

    const val CODEC_RAW = 0
    const val CODEC_PACKBITS = 1
    const val CODEC_SOLID = 2
    const val CODEC_PAL2 = 3
    const val CODEC_PAL4 = 4
    const val CODEC_PACK6 = 5
    const val CODEC_PAL8 = 6

    const val MAX_TILE_CHUNK_BYTES = 1800

    fun presetLabel(preset: UByte): String = when (preset) {
        PRESET_TURBO_GRAY -> "Turbo Gray"
        PRESET_SMOOTH_COLOR -> "Smooth Color"
        PRESET_ADAPTIVE_CRISP -> "Adaptive Crisp"
        PRESET_MAX_DETAIL -> "Max Detail"
        else -> "Adaptive Crisp"
    }
}
