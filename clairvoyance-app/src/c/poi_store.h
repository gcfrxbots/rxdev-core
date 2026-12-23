#pragma once

#include <stdbool.h>
#include <stdint.h>
#include "protocol.h"

typedef struct {
  uint16_t bearing_deg;
  uint16_t dist_m;
  uint8_t icon_id;
  uint8_t priority_rank;
  bool is_destination;
  bool is_parking;
  bool is_home;
  char name[MAX_POI_NAME_BYTES + 1];
} ClairvoyancePoi;

typedef struct {
  uint8_t flags;
  uint8_t importance;
  char title[MAX_QUEST_TITLE_BYTES + 1];
  char due[MAX_QUEST_DUE_BYTES + 1];
  char loc[MAX_QUEST_LOC_BYTES + 1];
} ClairvoyanceQuest;

typedef struct {
  uint8_t index;
  uint8_t importance;
  char title[MAX_QUEST_TITLE_BYTES + 1];
  char due[MAX_QUEST_DUE_BYTES + 1];
  char loc[MAX_QUEST_LOC_BYTES + 1];
} OracleSuggestion;

typedef struct {
  ClairvoyancePoi pois[MAX_POIS];
  uint8_t poi_count;
  uint32_t poi_gen;
  ClairvoyanceQuest quests[MAX_QUESTS];
  uint8_t quest_count;
  uint32_t quest_gen;
  OracleSuggestion oracle[MAX_ORACLE_ITEMS];
  uint8_t oracle_count;
  bool oracle_done;
  char oracle_empty_msg[42];
  bool has_voice_preview;
  bool voice_failed;
  char voice_err_msg[42];
  OracleSuggestion voice_preview;
  uint8_t xp_level;
  uint16_t xp_in_level;
  uint16_t xp_for_next;
  int16_t declination_deg;
  uint16_t range_m;
  uint8_t speed_tier;
  uint8_t heading_mode;
  uint16_t phone_heading_deg;
  bool has_phone_heading;
  bool phone_compass_needs_calib;
  bool watch_compass_needs_calib;
  bool keep_backlight;
  uint8_t max_pois;
  uint8_t status_code;
  char status_text[36];
} ClairvoyanceState;

void poi_store_init(void);
ClairvoyanceState *poi_store_get(void);
void poi_store_unpack_batch(const uint8_t *data, uint16_t len);
void poi_store_append_batch(const uint8_t *data, uint16_t len);
void poi_store_unpack_quests(const uint8_t *data, uint16_t len, bool append);
void poi_store_remove_quest(uint8_t idx);
void poi_store_set_active_quest(uint8_t idx);
void poi_store_clear_active_quest(void);
void poi_store_set_xp(uint8_t level, uint16_t xp_in_level, uint16_t xp_for_next);
void poi_store_clear_oracle(void);
void poi_store_set_oracle_empty(const char *msg);
void poi_store_set_oracle_item(uint8_t idx, uint8_t importance, const char *title, const char *due, const char *loc);
void poi_store_remove_oracle_item(uint8_t list_idx);
void poi_store_set_voice_preview(uint8_t importance, const char *title, const char *due, const char *loc);
void poi_store_set_voice_error(const char *msg);
void poi_store_clear_voice_preview(void);
void poi_store_set_max_pois(uint8_t max_pois);
void poi_store_set_heading_mode(uint8_t heading_mode);
void poi_store_set_keep_backlight(bool enabled);
void poi_store_set_state(int16_t declination_deg, uint16_t range_m,
                         uint8_t speed_tier, uint8_t heading_mode);
void poi_store_set_phone_heading(uint16_t heading_deg, bool needs_calib);
void poi_store_set_watch_compass_calib(bool needs_calib);
void poi_store_set_status(uint8_t status_code, const char *text);
