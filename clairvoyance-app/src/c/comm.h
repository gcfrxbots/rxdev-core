#pragma once

#include <stdbool.h>
#include <stdint.h>

typedef void (*ClairvoyanceDataCb)(void);
typedef void (*ClairvoyanceHeadingCb)(uint16_t phone_heading_deg, bool phone_needs_calib);
typedef void (*ClairvoyanceXpCb)(uint16_t xp_gain, uint8_t new_level, uint8_t importance);
typedef void (*ClairvoyanceOracleCb)(void);
typedef void (*ClairvoyanceVoicePreviewCb)(void);
typedef void (*ClairvoyanceSendFailCb)(uint8_t msg_type);

void comm_init(void);
void comm_deinit(void);
void comm_set_callbacks(ClairvoyanceDataCb data_cb, ClairvoyanceHeadingCb heading_cb);
void comm_set_quest_callbacks(ClairvoyanceXpCb xp_cb, ClairvoyanceOracleCb oracle_cb, ClairvoyanceVoicePreviewCb voice_cb);
void comm_set_send_fail_cb(ClairvoyanceSendFailCb fail_cb);

void comm_send_start(void);
void comm_send_refresh(void);
void comm_send_stop(void);
void comm_send_set_range(uint16_t range_m);
void comm_send_set_dest(uint8_t poi_index);
void comm_send_clear_dest(void);
void comm_send_find_new(void);
void comm_send_set_max_pois(uint8_t max_pois);
void comm_send_save_parking(void);
void comm_send_set_heading_mode(uint8_t heading_mode);
void comm_send_set_active_quest(uint8_t quest_index);
void comm_send_complete_quest(uint8_t quest_index);
void comm_send_consult_oracle(void);
void comm_send_accept_oracle(uint8_t oracle_index);
void comm_send_dismiss_oracle(uint8_t oracle_index);
void comm_send_abandon_quest(uint8_t quest_index);
void comm_send_voice_quest(const char *text);
void comm_send_confirm_voice_quest(void);
void comm_send_compass_calib(bool needs_calib);
