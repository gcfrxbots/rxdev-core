#pragma once

#include <stdbool.h>
#include <stdint.h>
#include "protocol.h"

#define MAX_POP_ITEMS 8

typedef struct {
  uint32_t hash;
  uint8_t color_id;
  uint8_t unchecked_count;
  char title[MAX_TITLE_LEN];
} KeepListMeta;

typedef struct {
  uint32_t hash;
  uint8_t checked;
  char text[MAX_TEXT_LEN];
} KeepItem;

typedef struct {
  KeepListMeta lists[MAX_LISTS];
  uint8_t list_count;

  uint32_t active_list_hash;
  uint8_t active_color_id;
  char active_title[MAX_TITLE_LEN];

  KeepItem items[MAX_ITEMS];
  uint8_t item_count;
  uint8_t expected_item_count;

  uint16_t list_seq;
  uint16_t item_seq;

  uint8_t sync_status;
  char status_message[MAX_STATUS_LEN];

  uint16_t sync_interval_sec;
  uint16_t kitty_chance_bps;
  uint16_t scroll_speed_pct;
  uint32_t last_sync_ts;
} KeepStore;

void store_init(void);
void store_deinit(void);
void store_save_cache(void);
void store_save_cache_if_dirty(void);
void store_schedule_save_cache(void);
KeepStore *store_get(void);
void store_set_sync_interval(uint16_t seconds);
void store_set_kitty_chance_bps(uint16_t bps);
void store_set_scroll_speed_pct(uint16_t pct);
void store_mark_initial_sync_done(void);
bool store_is_initial_sync_done(void);
bool store_is_cache_stale(uint32_t max_age_sec);
uint32_t store_compute_active_digest(void);
uint32_t store_compute_meta_digest(void);

// Live-sync pop animation helpers
bool store_is_item_popping(uint32_t item_hash);
uint8_t store_get_pop_count(void);
uint32_t store_get_pop_seq(void);
void store_clear_pop_items(void);

// Incoming phone updates (return true when an atomic batch commits to live store)
bool store_clear_lists(uint16_t seq);
bool store_apply_list_meta(uint16_t seq, uint8_t index, uint8_t total,
                           uint32_t list_hash, uint8_t color_id,
                           uint8_t unchecked_count, const char *title);
bool store_begin_items(uint16_t seq, uint32_t list_hash, uint8_t color_id,
                       uint8_t item_count, const char *title, bool is_preload);
bool store_apply_item(uint16_t seq, uint32_t list_hash, uint8_t index,
                      uint8_t total, uint32_t item_hash, bool checked,
                      const char *text);
bool store_flush_staging_if_any(void);
void store_set_status(uint8_t status, const char *message);

// Local queries & optimistic updates
uint8_t store_count_items(bool checked_filter);
int store_find_nth_item_index(bool checked_filter, uint8_t n);
void store_select_list_optimistic(uint8_t list_index);
bool store_toggle_item_at(int item_index);
void store_insert_optimistic_item(const char *text);
