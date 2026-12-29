#pragma once

#include <pebble.h>
#include "stress_engine.h"

void hl_icons_init(void);
void hl_icons_deinit(void);

void hl_fill_parchment(GContext *ctx, GRect r);
void hl_draw_sparkle(GContext *ctx, int16_t x, int16_t y, int16_t arm, GColor col);
void hl_draw_graph_icon(GContext *ctx, HlGraphType graph, int16_t cx, int16_t cy,
                        int16_t r, GColor stroke, GColor fill, GColor accent,
                        uint8_t micro_pct, uint8_t stress_val);
void hl_draw_page_icon(GContext *ctx, HlPageType page, int16_t cx, int16_t cy,
                       int16_t r, GColor stroke, GColor fill, GColor accent,
                       uint8_t micro_pct, uint8_t stress_val);
void hl_draw_scan_heart(GContext *ctx, int16_t cx, int16_t cy, int16_t r,
                        uint8_t beat_pct, GColor accent);
void hl_draw_empty_doodle(GContext *ctx, int16_t cx, int16_t cy, GColor accent);
