#pragma once

#include <pebble.h>
#include <stdbool.h>
#include <stdint.h>
#include "config.h"

typedef struct {
  int16_t glyph_w;
  int16_t glyph_h;
  int16_t stroke;
  int16_t top_bar;
  int16_t mid_bar;
  int16_t bot_bar;
  int16_t mid_y;
} SotGlyphSize;

typedef struct {
  int16_t screen_w;
  int16_t screen_h;
  int16_t glyph_w;
  int16_t glyph_h;
  int16_t stroke;
  int16_t top_bar;
  int16_t mid_bar;
  int16_t bot_bar;
  int16_t mid_y;
  int16_t row_pitch;
  int16_t col_pitch;
  int16_t col_x[4];
  int16_t col_cx[4];
  int16_t row_y[5];
  int16_t row_cy[5];
  uint8_t row_tier[5]; // {2, 1, 0, 1, 2}
  SotGlyphSize tier[3]; // [0]=center (100% original), [1]=bordering, [2]=outer
  int16_t hl_y;
  int16_t hl_h;
  int16_t top_cut;
  int16_t bot_cut;
  int16_t scale_x_100; // 100 on 144x168
  int16_t scale_y_100;
} SotMetrics;

// Hint glyph types shown between columns (matching shot_4.png)
enum {
  HINT_NONE = 0,
  HINT_COLON = 1,
  HINT_SLASH = 2,
  HINT_PERCENT = 3,
  HINT_DEGREE = 4,
  HINT_TEMP_C = 5,
  HINT_TEMP_F = 6,
  HINT_WEEK = 7,
  HINT_PLUS = 8,
  HINT_HEART = 9,
  HINT_PIPE = 10,
  HINT_KM = 11,
  HINT_MI = 12,
  HINT_M = 13,
  HINT_YD = 14,
  HINT_STEPS = 15,
  HINT_HR = 16,
  HINT_STRESS = 17,
  HINT_ACTIVITY = 18,
  HINT_KCAL = 19
};

void sot_compute_metrics(int16_t w, int16_t h, const SotConfig *cfg, SotMetrics *out);

void sot_draw_glyph(GContext *ctx, const SotMetrics *m, char ch, int16_t x, int16_t y,
                    GColor fg, bool sans_serif_5, bool dither_50,
                    bool outline, GColor outline_color);

void sot_draw_glyph_banded(GContext *ctx, const SotMetrics *m, char ch, int16_t x, int16_t y,
                           GColor fg_main, GColor fg_dim, GColor fg_center,
                           bool sans_serif_5, bool dim_dither_50,
                           bool center_outline, GColor center_outline_color);

void sot_draw_glyph_sized_banded(GContext *ctx, const SotMetrics *m, const SotGlyphSize *gs,
                                 char ch, int16_t cx, int16_t cy,
                                 GColor fg_main, GColor fg_dim, GColor fg_center,
                                 bool sans_serif_5, bool dim_dither_50,
                                 bool center_outline, GColor center_outline_color);

void sot_draw_hint(GContext *ctx, const SotMetrics *m, uint8_t hint,
                   int16_t slot, int16_t row_y, int16_t row_h, GColor fg);

void sot_draw_bt_icon(GContext *ctx, int16_t x, int16_t y, GColor fg, GColor bg);
void sot_draw_low_bat_icon(GContext *ctx, int16_t x, int16_t y, GColor fg, GColor bg);

// Weekday 2-letter uppercase abbreviation across all 13 Slides of Time languages.
// wday: 0 = Sunday .. 6 = Saturday
void sot_weekday_abbrev(uint8_t lang, int wday, char out[2]);
