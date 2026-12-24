#pragma once

#include <pebble.h>
#include <stdbool.h>
#include <stdint.h>
#include "protocol.h"

typedef struct {
  bool active;
  uint8_t icon_id;
  char name[MAX_NAME_BYTES + 1];
} LaunchpadSlot;

typedef struct {
  uint8_t bg_argb;
  uint8_t fg_argb;
  uint8_t accent_argb;
  uint8_t accent2_argb;
  uint8_t mode;
} LaunchpadThemeRaw;

typedef struct {
  GColor bg;
  GColor fg;
  GColor accent;
  GColor accent2;
  GColor accent_fg;
  GColor muted;
  uint8_t mode;
} LaunchpadTheme;

typedef struct {
  LaunchpadSlot slots[SLOT_COUNT];
  char categories[ROW_COUNT][MAX_CATEGORY_BYTES + 1];
  LaunchpadTheme theme;
  uint16_t launch_delay_ms;
  uint8_t icon_size_pct;
  uint16_t custom_icon_mask;
  bool custom_icon_loaded[SLOT_COUNT];
  uint8_t custom_icons[SLOT_COUNT][CUSTOM_ICON_BYTES];
} LaunchpadState;

void store_init(void);
LaunchpadState *store_get(void);
void store_unpack_slots(const uint8_t *data, uint16_t len);
void store_unpack_categories(const uint8_t *data, uint16_t len);
void store_set_theme(uint8_t bg_argb, uint8_t fg_argb, uint8_t accent_argb,
                     uint8_t accent2_argb, uint8_t mode);
void store_set_launch_delay(uint16_t ms);
void store_set_icon_size(uint8_t pct);
void store_set_custom_icon_mask(uint16_t mask);
void store_set_custom_icon(uint8_t slot_idx, const uint8_t *data, uint16_t len);
bool store_has_custom_icon(uint8_t slot_idx);
const uint8_t *store_get_custom_icon(uint8_t slot_idx);
uint8_t store_row_count(uint8_t row);
int8_t store_row_nth_slot(uint8_t row, uint8_t nth);
