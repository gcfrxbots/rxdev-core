#pragma once

#include "timeline_model.h"
#include <pebble.h>

typedef void (*PinDismissCb)(TimelineIterDirection dir, int visible_idx);

void timeline_pin_window_push(TimelineIterDirection dir, int visible_idx, PinDismissCb on_dismiss);
void timeline_draw_pin_icon(GContext *ctx, int16_t cx, int16_t cy, TimelinePinIcon icon, GColor stroke, GColor accent);
