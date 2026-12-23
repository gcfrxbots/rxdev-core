#pragma once

#include <stdint.h>

// Must match ClairvoyanceProtocol.kt exactly.

#define KEY_MSG_TYPE      1
#define KEY_DECLINATION   2
#define KEY_RANGE_M       3
#define KEY_SPEED_TIER    4
#define KEY_HEADING_MODE  5
#define KEY_PHONE_HEADING 6
#define KEY_POI_BATCH     7
#define KEY_STATUS        8
#define KEY_TEXT          9
#define KEY_MAX_POIS      10
#define KEY_POI_INDEX      11
#define KEY_BATCH_APPEND     12
#define KEY_KEEP_BACKLIGHT   13
#define KEY_QUEST_BATCH      14
#define KEY_QUEST_INDEX      15
#define KEY_XP_TOTAL         16
#define KEY_XP_LEVEL         17
#define KEY_XP_GAIN          18
#define KEY_QUEST_IMPORTANCE 19
#define KEY_QUEST_FLAGS      20
#define KEY_QUEST_DUE        21
#define KEY_QUEST_LOC        22

// Watch -> Phone opcodes
#define MSG_W2P_START               1
#define MSG_W2P_REFRESH             2
#define MSG_W2P_STOP                3
#define MSG_W2P_SET_RANGE           4
#define MSG_W2P_SET_DEST            5
#define MSG_W2P_CLEAR_DEST          6
#define MSG_W2P_FIND_NEW            7
#define MSG_W2P_SET_MAX_POIS        8
#define MSG_W2P_SAVE_PARKING        9
#define MSG_W2P_SET_HEADING_MODE    10
#define MSG_W2P_SET_ACTIVE_QUEST    11
#define MSG_W2P_COMPLETE_QUEST      12
#define MSG_W2P_CONSULT_ORACLE      13
#define MSG_W2P_ACCEPT_ORACLE       14
#define MSG_W2P_VOICE_QUEST         15
#define MSG_W2P_CONFIRM_VOICE_QUEST 16
#define MSG_W2P_DISMISS_ORACLE      17
#define MSG_W2P_ABANDON_QUEST       18
#define MSG_W2P_COMPASS_CALIB       19

// Phone -> Watch opcodes
#define MSG_P2W_POI_BATCH     10
#define MSG_P2W_STATE         11
#define MSG_P2W_HEADING       12
#define MSG_P2W_STATUS        13
#define MSG_P2W_QUEST_BATCH   14
#define MSG_P2W_XP_STATE      15
#define MSG_P2W_XP_AWARDED    16
#define MSG_P2W_ORACLE_ITEM   17
#define MSG_P2W_VOICE_PREVIEW 18

// Quest summary bitmask flags
#define QUEST_FLAG_ACTIVE      0x01
#define QUEST_FLAG_HAS_LOC     0x02
#define QUEST_FLAG_AT_LOCATION 0x04
#define QUEST_FLAG_IS_HOME     0x08
#define QUEST_FLAG_OVERDUE     0x10
#define QUEST_FLAG_TEMP        0x20

#define MAX_QUESTS            24
#define MAX_QUEST_TITLE_BYTES 40
#define MAX_QUEST_DUE_BYTES   18
#define MAX_QUEST_LOC_BYTES   24
#define MAX_ORACLE_ITEMS      10

// Official RxDev Palette (ZERO yellow, ZERO green on Pebble 64-color!)
#define COL_PARCHMENT   GColorFromRGB(0xFF, 0xEA, 0xD4) // Lighter warm parchment (2x2 dithered on Pebble)
#define COL_CARD_BG     GColorWhite                     // Clean high-contrast card interior
#define COL_CRIMSON     GColorDarkCandyAppleRed         // Vibrant matching crimson #AA0000 on Pebble 64-color
#define COL_CRIMSON_LT  GColorDarkCandyAppleRed         // Identical red across compass, rail, XP, and accents
#define COL_BRONZE      GColorFromRGB(0xAA, 0x55, 0x00) // Subtle warm brown-bronze hairline trim
#define COL_SLATE       GColorDarkGray                  // 0x555555 neutral muted text & compass bar
#define COL_SLATE_LT    GColorLightGray                 // 0xAAAAAA subtle inactive trim
#define COL_OBSIDIAN    GColorFromRGB(0x0C, 0x09, 0x10) // Crisp obsidian black #0C0910
#define COL_DARK_RED    GColorBulgarianRose // Deep dark red #550000 for quest marker stroke

// Packed calibration flag in KEY_PHONE_HEADING bit 15
#define PHONE_HEADING_CALIB_FLAG 0x8000

// Heading source modes
#define HEADING_WATCH     0
#define HEADING_PHONE     2

// Status codes
#define STATUS_READY            0
#define STATUS_SEARCHING        1
#define STATUS_NEEDS_PERMISSION 2
#define STATUS_NEEDS_API_KEY    3
#define STATUS_ERROR            4

#define ICON_QUEST_MARKER     0
#define ICON_PARKING_CAR      1
#define ICON_HOME             24
#define ICON_DEFAULT_LANDMARK 63
#define POI_FLAG_DESTINATION  0x80
#define POI_FLAG_PARKING      0x40
#define POI_FLAG_HOME         0x20

#define MAX_POIS              64
#define MAX_POI_NAME_BYTES    36

#define APPMESSAGE_INBOX_SIZE  2048
#define APPMESSAGE_OUTBOX_SIZE 256
