#pragma once

#include <stdint.h>

typedef void (*QuestListSelectCb)(uint8_t quest_index);
typedef void (*QuestListRefreshCb)(void);
typedef void (*QuestListSuggestCb)(void);

void quest_list_init(QuestListSelectCb select_cb,
                     QuestListRefreshCb refresh_cb,
                     QuestListSuggestCb suggest_cb);
void quest_list_deinit(void);
void quest_list_mark_dirty(void);
void quest_list_on_appear(void);
