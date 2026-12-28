#pragma once

#include <stdint.h>

// Must match LaunchpadProtocol.kt exactly.
#define KEY_MSG_TYPE      1
#define KEY_SLOT_INDEX    2
#define KEY_SLOTS_PACKED  3
#define KEY_THEME_BG      4
#define KEY_THEME_FG      5
#define KEY_THEME_ACCENT  6
#define KEY_THEME_ACCENT2 7
#define KEY_THEME_MODE    8
#define KEY_LAUNCH_STATUS    9
#define KEY_TEXT             10
#define KEY_LAUNCH_DELAY_MS  11
#define KEY_CUSTOM_ICON_MASK 12
#define KEY_ICON_BYTES        13
#define KEY_CATEGORIES_PACKED 14
#define KEY_ICON_SIZE_PCT     15

// Watch -> Phone opcodes
#define MSG_W2P_INIT        1
#define MSG_W2P_LAUNCH_SLOT 2

// Phone -> Watch opcodes
#define MSG_P2W_CONFIG        10
#define MSG_P2W_LAUNCH_RESULT 11
#define MSG_P2W_SLOT_ICON     12

// Built-in icon binary format: [w(1), h(1), palette16(16), packedNibbles(200)] = 218 bytes
#define CUSTOM_ICON_W           20
#define CUSTOM_ICON_H           20
#define CUSTOM_ICON_PALETTE_LEN 16
#define CUSTOM_ICON_BYTES       218

// Theme modes
#define THEME_MODE_PHONE      0
#define THEME_MODE_WATCH_CASE 1

// Launch status codes
#define LAUNCH_OK  0
#define LAUNCH_ERR 1

#define SLOT_COUNT          9
#define SLOTS_PER_ROW       3
#define ROW_COUNT           3
#define MAX_NAME_BYTES      14
#define MAX_CATEGORY_BYTES  16
#define LAUNCH_DELAY_MS     500
#define LAUNCH_DELAY_MIN_MS   250
#define LAUNCH_DELAY_MAX_MS   1500
#define ICON_SIZE_DEFAULT_PCT 100
#define ICON_SIZE_MIN_PCT     75
#define ICON_SIZE_MAX_PCT     150

// 37 procedural vector icon IDs (0..36)
#define ICON_ROCKET   0
#define ICON_NOTES    1
#define ICON_CAMERA   2
#define ICON_COMPASS  3
#define ICON_MUSIC    4
#define ICON_ALARM    5
#define ICON_BELL     6
#define ICON_GEAR     7
#define ICON_SUN      8
#define ICON_HEART    9
#define ICON_BOLT     10
#define ICON_CALENDAR 11
#define ICON_CHAT     12
#define ICON_WATCH    13
#define ICON_MOON     14
#define ICON_STAR     15
#define ICON_TIMER    16
#define ICON_HOME     17
#define ICON_PIN      18
#define ICON_CAR      19
#define ICON_BULB     20
#define ICON_SHIELD   21
#define ICON_SWORD    22
#define ICON_PHONE    23
#define ICON_MIC      24
#define ICON_BATTERY  25
#define ICON_GAMEPAD  26
#define ICON_COFFEE   27
#define ICON_CLOUD    28
#define ICON_CALC     29
#define ICON_LOCK     30
#define ICON_FLAME    31
#define ICON_DIAMOND  32
#define ICON_BOOK     33
#define ICON_CART     34
#define ICON_CHECK    35
#define ICON_OBELISK  36
#define ICON_COUNT    37

#define APPMESSAGE_INBOX_SIZE  512
#define APPMESSAGE_OUTBOX_SIZE 128
