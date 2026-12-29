#pragma once

#include <pebble.h>
#include <stdbool.h>
#include <stdint.h>

void ob_draw_diamond(GContext *ctx, int16_t cx, int16_t cy, int16_t rx, int16_t ry,
                     GColor fill, GColor stroke, uint8_t width);

void ob_draw_chamfered_rect(GContext *ctx, GRect r, int16_t bevel,
                            GColor fill, GColor stroke, uint8_t stroke_w);

void ob_draw_stone_tablet(GContext *ctx, GRect r, int16_t reveal_pct, uint8_t rune_tick);

void ob_draw_obelisk_hero(GContext *ctx, int16_t cx, int16_t cy,
                          int16_t scale_pct, uint8_t anim_tick, bool consulting);

void ob_draw_mini_obelisk(GContext *ctx, int16_t cx, int16_t cy, int8_t bounce_px);
