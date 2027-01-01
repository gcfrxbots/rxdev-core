#pragma once

#include <stdint.h>

// Must match docs/protocol.md and PebbleProtocol.kt exactly.

// AppMessage Keys (uint32)
#define KEY_MSG_TYPE        1
#define KEY_LIST_INDEX      2
#define KEY_LIST_COUNT      3
#define KEY_ITEM_INDEX      4
#define KEY_ITEM_COUNT      5
#define KEY_ITEM_HASH       6
#define KEY_CHECKED         7
#define KEY_COLOR_ID        8
#define KEY_UNCHECKED_COUNT 9
#define KEY_TEXT            10
#define KEY_STATUS          11
#define KEY_SEQ             12
#define KEY_LIST_HASH       13
#define KEY_SYNC_INTERVAL   14
#define KEY_KITTY_ODDS      15
#define KEY_CACHE_DIGEST    16
#define KEY_BATCH_DATA      17
#define KEY_META_DIGEST     18
#define KEY_SCROLL_SPEED    19

#define DEFAULT_SCROLL_SPEED_PCT 100
#define MIN_SCROLL_SPEED_PCT     50
#define MAX_SCROLL_SPEED_PCT     200

// Watch -> Phone opcodes
#define MSG_W2P_INIT        1
#define MSG_W2P_SELECT_LIST 2
#define MSG_W2P_TOGGLE_ITEM 3
#define MSG_W2P_ADD_ITEM       4
#define MSG_W2P_REFRESH        5
#define MSG_W2P_SILENT_REFRESH 6

// Phone -> Watch opcodes
#define MSG_P2W_LIST_META       10
#define MSG_P2W_LIST_BEGIN      11
#define MSG_P2W_ITEM_DATA       12
#define MSG_P2W_SYNC_STATUS     13
#define MSG_P2W_ITEM_BATCH      14
#define MSG_P2W_LIST_META_BATCH 15

// Sync status codes
#define STATUS_OK            0
#define STATUS_SYNCING       1
#define STATUS_AUTH_REQUIRED 2
#define STATUS_ERROR         3

// Sizing limits
#define MAX_LISTS       12
#define MAX_ITEMS       48
#define MAX_TITLE_LEN   37  // 36 UTF-8 bytes + NUL
#define MAX_TEXT_LEN    81  // 80 UTF-8 bytes + NUL
#define MAX_STATUS_LEN  49

// AppMessage buffer sizes (emery has generous RAM)
#define APPMESSAGE_INBOX_SIZE  1024
#define APPMESSAGE_OUTBOX_SIZE 512

// Keep color IDs (0..11)
#define KEEP_COLOR_DEFAULT  0
#define KEEP_COLOR_RED      1
#define KEEP_COLOR_ORANGE   2
#define KEEP_COLOR_YELLOW   3
#define KEEP_COLOR_GREEN    4
#define KEEP_COLOR_TEAL     5
#define KEEP_COLOR_BLUE     6
#define KEEP_COLOR_CERULEAN 7
#define KEEP_COLOR_PURPLE   8
#define KEEP_COLOR_PINK     9
#define KEEP_COLOR_BROWN    10
#define KEEP_COLOR_GRAY     11
