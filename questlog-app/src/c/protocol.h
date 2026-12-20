#pragma once

#include <stdint.h>

// Must match QuestLogProtocol.kt exactly.

#define KEY_MSG_TYPE      1
#define KEY_QUEST_BATCH   2
#define KEY_BATCH_APPEND  3
#define KEY_QUEST_INDEX   4
#define KEY_STATUS        5
#define KEY_TEXT          6
#define KEY_QUEST_TITLE   7
#define KEY_QUEST_DUE     8
#define KEY_QUEST_LOC     9
#define KEY_QUEST_FLAGS   10
#define KEY_QUEST_SOURCE  11

// Watch -> Phone opcodes
#define MSG_W2P_START            1
#define MSG_W2P_REFRESH          2
#define MSG_W2P_STOP             3
#define MSG_W2P_REQUEST_DETAIL   4
#define MSG_W2P_SET_ACTIVE_QUEST 5
#define MSG_W2P_ASSIGN_LOCATION  6
#define MSG_W2P_COMPLETE_QUEST   7
#define MSG_W2P_AI_FIND_LOCATION 8
#define MSG_W2P_SUGGEST_QUESTS   9
#define MSG_W2P_ACCEPT_SUGGESTION 10
#define MSG_W2P_DISMISS_SUGGESTION 11

// Phone -> Watch opcodes
#define MSG_P2W_QUEST_BATCH   10
#define MSG_P2W_QUEST_DETAIL  11
#define MSG_P2W_STATUS        12
#define MSG_P2W_ACTIVATED     13
#define MSG_P2W_SUGGESTION    14

// Status codes
#define STATUS_READY    0
#define STATUS_SYNCING  1
#define STATUS_ERROR    2

// Quest flags
#define FLAG_ACTIVE        0x01
#define FLAG_HAS_LOCATION  0x02
#define FLAG_IS_HOME       0x04
#define FLAG_IS_OVERDUE    0x08

// Sources
#define SRC_MANUAL    0
#define SRC_CALENDAR  1
#define SRC_TASKS     2
#define SRC_TODOIST   3
#define SRC_TICKTICK  4

#define MAX_QUESTS       32
#define MAX_TITLE_BYTES  44
#define MAX_DUE_BYTES    20
#define MAX_LOC_BYTES    28

#define APPMESSAGE_INBOX_SIZE  2048
#define APPMESSAGE_OUTBOX_SIZE 128
