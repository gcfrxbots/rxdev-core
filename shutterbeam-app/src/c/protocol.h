#pragma once

#include <stdint.h>

// Must match ShutterbeamProtocol.kt exactly.

#define KEY_MSG_TYPE   1
#define KEY_FRAME_ID   2
#define KEY_PRESET     3
#define KEY_FLAGS      4
#define KEY_TILE_DATA  5
#define KEY_STATUS     6
#define KEY_TEXT       7
#define KEY_TIMER_SEC  8

// Watch -> Phone opcodes
#define MSG_W2P_START      1
#define MSG_W2P_SHUTTER    2
#define MSG_W2P_SET_PRESET 3
#define MSG_W2P_FRAME_ACK     4
#define MSG_W2P_STOP          5
#define MSG_W2P_SWITCH_CAMERA 6
#define MSG_W2P_TOGGLE_FLASH  7

// Phone -> Watch opcodes
#define MSG_P2W_TILE_CHUNK  10
#define MSG_P2W_STATUS      11
#define MSG_P2W_SHUTTER_ACK 12
#define MSG_P2W_ORIENTATION 13
#define MSG_P2W_FLASH_STATE 14

// Frame flags bitmask
#define FLAG_HI_RES         0x01
#define FLAG_GRAYSCALE_2BIT 0x02
#define FLAG_KEYFRAME       0x04
#define FLAG_LAST_CHUNK     0x08
#define FLAG_COLOR256       0x10
#define FLAG_KEEP_BACKLIGHT 0x20
#define FLAG_LANDSCAPE      0x40

// Orientation codes (KEY_STATUS payload for MSG_P2W_ORIENTATION)
#define ORIENT_PORTRAIT        0
#define ORIENT_LANDSCAPE_LEFT  1
#define ORIENT_LANDSCAPE_RIGHT 2

// Flash state codes (KEY_STATUS payload for MSG_P2W_FLASH_STATE)
#define FLASH_STATE_OFF         0
#define FLASH_STATE_ON          1
#define FLASH_STATE_UNAVAILABLE 2

// Status codes
#define STATUS_STREAMING      0
#define STATUS_STARTING       1
#define STATUS_SNAPPED        2
#define STATUS_SETUP_REQUIRED 3
#define STATUS_ERROR          4
#define STATUS_CAMERA_CLOSED  5

// Quality presets
#define PRESET_TURBO_GRAY     0
#define PRESET_SMOOTH_COLOR   1
#define PRESET_ADAPTIVE_CRISP 2
#define PRESET_MAX_DETAIL     3

// Emery display & tile dimensions
#define EMERY_WIDTH   200
#define EMERY_HEIGHT  228
#define HALF_WIDTH    100
#define HALF_HEIGHT   114

#define HALF_COLS     10
#define HALF_ROWS     6
#define HALF_TILE_W   10
#define HALF_TILE_H   19
#define HALF_TILE_CNT 60

#define HI_COLS       10
#define HI_ROWS       12
#define HI_TILE_W     20
#define HI_TILE_H     19
#define HI_TILE_CNT   120

#define CODEC_RAW      0
#define CODEC_PACKBITS 1
#define CODEC_SOLID    2
#define CODEC_PAL2     3
#define CODEC_PAL4     4
#define CODEC_PACK6    5
#define CODEC_PAL8     6

#define APPMESSAGE_INBOX_SIZE  2560
#define APPMESSAGE_OUTBOX_SIZE 256
