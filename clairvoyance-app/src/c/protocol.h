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

#define MAX_QUESTS            24
#define MAX_QUEST_TITLE_BYTES 40
#define MAX_QUEST_DUE_BYTES   18
#define MAX_QUEST_LOC_BYTES   24
#define MAX_ORACLE_ITEMS      10

// RxDev RPG Palette tuned for Pebble 64-color RGB222 (ZERO green!)
#define COL_SLATE       GColorDarkGray                  // 0x555555 (replaces green-quantized sage)
#define COL_SLATE_LIGHT GColorLightGray                 // 0xAAAAAA
#define COL_PARCHMENT   GColorFromRGB(0xFF, 0xFF, 0xAA) // Warm Skyrim parchment (matches classic Clairvoyance)
#define COL_CARD_BG     GColorWhite                     // High-contrast beveled card interior
#define COL_CRIMSON     GColorFromRGB(0xAA, 0x00, 0x00) // Skyrim crimson accent
#define COL_CRIMSON_DK  GColorFromRGB(0x55, 0x00, 0x00) // Deep burgundy shadow / active trim
#define COL_BRONZE      GColorFromRGB(0xAA, 0x55, 0x00) // Antique Oblivion brass/bronze trim
#define COL_GOLD        GColorFromRGB(0xFF, 0xAA, 0x00) // Gold chest sparkles & highlights
#define COL_OBSIDIAN    GColorBlack                     // Crisp obsidian ink & outlines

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
#define ICON_DEFAULT_LANDMARK 63
#define POI_FLAG_DESTINATION  0x80
#define POI_FLAG_PARKING      0x40

#define MAX_POIS              64
#define MAX_POI_NAME_BYTES    36

#define APPMESSAGE_INBOX_SIZE  2048
#define APPMESSAGE_OUTBOX_SIZE 128
