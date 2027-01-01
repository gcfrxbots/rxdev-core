#pragma once

#include <pebble.h>
#include <stdbool.h>
#include <stdint.h>
#include "config.h"
#include "glyphs.h"

typedef struct {
  GColor bg;
  GColor fg_main;      // Rows 1 & 3
  GColor fg_dim;       // Rows 0 & 4
  bool dim_dither_50;  // B&W 50% dither outer rows
  GColor fg_center;    // Row 2 (highlight row)
  bool center_outline; // B&W 1px black outline around center digits
  GColor center_outline_color;
} SotPalette;

void sot_resolve_palette(const SotConfig *cfg, bool bt_connected, SotPalette *out);

void sot_draw_highlight(GContext *ctx, const SotConfig *cfg, const SotMetrics *m,
                        const SotPalette *pal, bool bt_connected);
