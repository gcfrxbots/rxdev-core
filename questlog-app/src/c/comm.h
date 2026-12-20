#pragma once

#include <stdint.h>

typedef void (*QuestLogDataCb)(void);
typedef void (*QuestLogDetailCb)(void);
typedef void (*QuestLogActivatedCb)(const char *loc_label);
typedef void (*QuestLogSuggestRxCb)(uint8_t idx, const char *title, const char *loc, const char *due, const char *reason);

void comm_init(void);
void comm_deinit(void);
void comm_set_callbacks(QuestLogDataCb data_cb,
                        QuestLogDetailCb detail_cb,
                        QuestLogActivatedCb activated_cb,
                        QuestLogSuggestRxCb suggest_rx_cb);

void comm_send_start(void);
void comm_send_refresh(void);
void comm_send_stop(void);
void comm_send_request_detail(uint8_t quest_index);
void comm_send_set_active_quest(uint8_t quest_index);
void comm_send_assign_location(uint8_t quest_index);
void comm_send_complete_quest(uint8_t quest_index);
void comm_send_ai_find_location(uint8_t quest_index);
void comm_send_suggest_quests(void);
void comm_send_accept_suggestion(uint8_t idx);
void comm_send_dismiss_suggestion(uint8_t idx);
