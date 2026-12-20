#pragma once

#include <stdbool.h>
#include <stdint.h>

typedef void (*QuestListSelectCb)(uint8_t quest_index);
typedef void (*QuestListRefreshCb)(void);
typedef void (*QuestListSuggestCb)(void);
typedef void (*QuestListSuggestActionCb)(uint8_t idx, bool accept);

void quest_list_init(QuestListSelectCb select_cb,
                     QuestListRefreshCb refresh_cb,
                     QuestListSuggestCb suggest_cb,
                     QuestListSuggestActionCb suggest_action_cb);
void quest_list_deinit(void);
void quest_list_mark_dirty(void);
void quest_list_on_appear(void);
void quest_list_show_suggestion(uint8_t idx, const char *title, const char *loc, const char *due, const char *reason);
