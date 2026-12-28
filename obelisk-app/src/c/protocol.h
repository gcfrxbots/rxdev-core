#pragma once

#include <pebble.h>

// AppMessage keys (matching ObeliskProtocol.kt)
#define OB_KEY_MSG_TYPE     1
#define OB_KEY_TURN_ID      2
#define OB_KEY_THREAD_ID    3
#define OB_KEY_PROMPT       4
#define OB_KEY_REPLY        5
#define OB_KEY_ACTION_BADGE 6
#define OB_KEY_FLAGS        7
#define OB_KEY_TIMER_SEC    8
#define OB_KEY_ALARM_EPOCH  9
#define OB_KEY_LABEL        10
#define OB_KEY_LATENCY_MS   11

// Watch -> Phone opcodes
#define OB_MSG_W2P_INIT          1
#define OB_MSG_W2P_PROMPT        2
#define OB_MSG_W2P_FOLLOWUP      3
#define OB_MSG_W2P_OPEN_ON_PHONE 4

// Phone -> Watch opcodes
#define OB_MSG_P2W_READY         10
#define OB_MSG_P2W_REPLY         11
#define OB_MSG_P2W_ERROR         12

// Flags bitmask
#define OB_FLAG_OPENED_ON_PHONE  (1 << 0)
#define OB_FLAG_QUEST_SCHEDULED  (1 << 1)
#define OB_FLAG_HAS_TIMER        (1 << 2)
#define OB_FLAG_HAS_ALARM        (1 << 3)
#define OB_FLAG_IS_ERROR         (1 << 4)
#define OB_FLAG_FAST_PATH        (1 << 5)

// Buffer caps
#define OB_MAX_PROMPT_LEN  192
#define OB_MAX_REPLY_LEN   300
#define OB_MAX_HIST_PROMPT 64
#define OB_MAX_HIST_REPLY  256
#define OB_MAX_BADGE_LEN   32
#define OB_MAX_LABEL_LEN   24
#define OB_MAX_HISTORY     12

// Display dimensions
#define OB_SCR_W PBL_DISPLAY_WIDTH
#define OB_SCR_H PBL_DISPLAY_HEIGHT

// Dark Teal Obelisk Palette (high-contrast B&W fallback for diorite/flint)
#define OB_COL_BG_TEAL      PBL_IF_COLOR_ELSE(GColorMidnightGreen, GColorBlack)
#define OB_COL_STONE_BG     GColorBlack
#define OB_COL_STONE_BEVEL  PBL_IF_COLOR_ELSE(GColorDarkGray, GColorWhite)
#define OB_COL_ACCENT       PBL_IF_COLOR_ELSE(GColorTiffanyBlue, GColorWhite)
#define OB_COL_ACCENT_DARK  PBL_IF_COLOR_ELSE(GColorCadetBlue, GColorBlack)
#define OB_COL_GLOW         PBL_IF_COLOR_ELSE(GColorCeleste, GColorWhite)
#define OB_COL_INK          GColorWhite
#define OB_COL_MUTED        PBL_IF_COLOR_ELSE(GColorLightGray, GColorWhite)
#define OB_COL_PUPIL        GColorBlack
#define OB_COL_BADGE_BG     PBL_IF_COLOR_ELSE(GColorDarkGreen, GColorWhite)
#define OB_COL_BADGE_FG     PBL_IF_COLOR_ELSE(GColorWhite, GColorBlack)
#define OB_COL_ERR_BG       PBL_IF_COLOR_ELSE(GColorDarkCandyAppleRed, GColorWhite)
#define OB_COL_ERR_FG       PBL_IF_COLOR_ELSE(GColorWhite, GColorBlack)

// Persistent storage keys
#define OB_PERSIST_META_KEY   1
#define OB_PERSIST_WAKEUP_KEY 2
#define OB_PERSIST_ITEM_BASE  100

#define OB_WAKEUP_COOKIE_TIMER 101
#define OB_WAKEUP_COOKIE_ALARM 102
