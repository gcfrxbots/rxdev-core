#pragma once

#include <pebble.h>
#include <stdint.h>

// Draws one of 16 chunky, minimalist vector icons (0..15) centered at (cx, cy)
// with radius r (~12..36 px). micro_pop_pct (0..100) animates staggered doodle details.
void launchpad_draw_icon(GContext *ctx, uint8_t icon_id, int16_t cx, int16_t cy,
                         int16_t r, GColor stroke, GColor fill, GColor accent,
                         uint8_t micro_pop_pct);
