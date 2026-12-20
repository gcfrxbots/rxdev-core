#pragma once

#include <stdint.h>

typedef void (*QuestDetailActivateCb)(uint8_t quest_index);
typedef void (*QuestDetailAssignLocCb)(uint8_t quest_index);
typedef void (*QuestDetailCompleteCb)(uint8_t quest_index);
typedef void (*QuestDetailRequestCb)(uint8_t quest_index);
typedef void (*QuestDetailAiFindCb)(uint8_t quest_index);

void quest_detail_show(uint8_t quest_index,
                       QuestDetailActivateCb activate_cb,
                       QuestDetailAssignLocCb assign_loc_cb,
                       QuestDetailCompleteCb complete_cb,
                       QuestDetailRequestCb request_cb,
                       QuestDetailAiFindCb ai_find_cb);
void quest_detail_refresh(void);
void quest_detail_deinit(void);
