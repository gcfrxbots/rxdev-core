#pragma once

#include <stdint.h>

// Must match FoodvisorProtocol.kt exactly.

#define KEY_MSG_TYPE        1
#define KEY_REMAINING_KCAL  2   // Int32 (negative = over budget)
#define KEY_GOAL_KCAL       3   // UInt16 (0 if unknown)
#define KEY_EATEN_KCAL      4   // UInt16 (0 if unknown)
#define KEY_BURNED_KCAL     5   // UInt16 (0 if unknown)
#define KEY_UPDATED_MIN_AGO 6   // UInt16 (0xFFFF if never)
#define KEY_STATUS_FLAGS    7   // UInt8
#define KEY_STATUS_TEXT     8   // Text (max 40 bytes)

// Watch -> Phone opcodes
#define MSG_W2P_INIT        1
#define MSG_W2P_REFRESH     2

// Phone -> Watch opcodes
#define MSG_P2W_CALORIES    10

// Status bit flags
#define FLAG_HAS_DATA       1
#define FLAG_IS_TODAY       2
#define FLAG_SOURCE_WIDGET  4
#define FLAG_SOURCE_JOURNAL 8

#define UPDATED_NEVER       0xFFFF
#define MAX_STATUS_LEN      41

#define APPMESSAGE_INBOX_SIZE  256
#define APPMESSAGE_OUTBOX_SIZE 64
