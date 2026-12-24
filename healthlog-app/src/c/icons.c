#include "icons.h"

// Fast 2x2 ordered parchment dither matching Launchpad/Clairvoyance (#F7E5CA warmth).
// Always pairs graphics_capture_frame_buffer with graphics_release_frame_buffer.
void hl_fill_parchment(GContext *ctx, GRect r) {
  GBitmap *fb = graphics_capture_frame_buffer(ctx);
  if (!fb) {
    graphics_context_set_fill_color(ctx, GColorWhite);
    graphics_fill_rect(ctx, r, 0, GCornerNone);
    return;
  }
  GRect fb_b = gbitmap_get_bounds(fb);
  int16_t x0 = (r.origin.x < 0) ? 0 : r.origin.x;
  int16_t y0 = (r.origin.y < 0) ? 0 : r.origin.y;
  int16_t x1 = (int16_t)(r.origin.x + r.size.w);
  int16_t y1 = (int16_t)(r.origin.y + r.size.h);
  if (x1 > fb_b.size.w) x1 = fb_b.size.w;
  if (y1 > fb_b.size.h) y1 = fb_b.size.h;
  if (x0 < x1 && y0 < y1) {
    uint8_t *fb_data = gbitmap_get_data(fb);
    uint16_t stride = gbitmap_get_bytes_per_row(fb);
    const uint8_t c_white = GColorWhite.argb;
    const uint8_t c_pyel  = GColorPastelYellow.argb;
    const uint8_t c_melon = GColorMelon.argb;

    const bool aligned_full = (x0 == 0 && x1 == fb_b.size.w &&
                               (fb_b.size.w & 3) == 0 && (stride & 3) == 0);
    if (aligned_full) {
      const uint32_t pat_even = (uint32_t)c_white | ((uint32_t)c_melon << 8) |
                                ((uint32_t)c_white << 16) | ((uint32_t)c_melon << 24);
      const uint32_t pat_odd  = (uint32_t)c_white | ((uint32_t)c_pyel << 8) |
                                ((uint32_t)c_white << 16) | ((uint32_t)c_pyel << 24);
      const int16_t words = (int16_t)(fb_b.size.w >> 2);
      for (int16_t y = y0; y < y1; y++) {
        uint32_t *wrow = (uint32_t *)&fb_data[y * stride];
        const uint32_t pat = ((y & 1) == 0) ? pat_even : pat_odd;
        for (int16_t w = 0; w < words; w++) {
          wrow[w] = pat;
        }
      }
    } else {
      for (int16_t y = y0; y < y1; y++) {
        uint8_t *row = &fb_data[y * stride];
        const uint8_t alt = ((y & 1) == 0) ? c_melon : c_pyel;
        for (int16_t x = x0; x < x1; x++) {
          row[x] = ((x & 1) == 0) ? c_white : alt;
        }
      }
    }
  }
  graphics_release_frame_buffer(ctx, fb);
}

void hl_draw_sparkle(GContext *ctx, int16_t x, int16_t y, int16_t arm, GColor col) {
  if (arm <= 0) return;
  if (arm <= 1) {
    graphics_context_set_fill_color(ctx, col);
    graphics_fill_circle(ctx, GPoint(x, y), 1);
    return;
  }
  graphics_context_set_stroke_color(ctx, col);
  graphics_context_set_stroke_width(ctx, 2);
  graphics_draw_line(ctx, GPoint(x - arm, y), GPoint(x + arm, y));
  graphics_draw_line(ctx, GPoint(x, y - arm), GPoint(x, y + arm));
}

static void draw_chunky_heart(GContext *ctx, int16_t cx, int16_t cy, int16_t r,
                              GColor stroke, GColor fill) {
  int16_t lobe = (r * 46) / 100;
  if (lobe < 3) lobe = 3;
  int16_t lx = cx - (r * 38) / 100;
  int16_t rx = cx + (r * 38) / 100;
  int16_t ly = cy - (r * 22) / 100;
  int16_t tip_y = cy + (r * 86) / 100;
  int16_t join_y = cy + (r * 12) / 100;
  int16_t ox = (int16_t)(rx - cx + lobe);
  int16_t ix = (int16_t)(rx - cx + lobe - 2);

  GPoint tri_outer[3] = {
    { (int16_t)(cx - ox + 1), join_y },
    { (int16_t)(cx + ox - 1), join_y },
    { cx, (int16_t)(tip_y + 2) },
  };
  GPathInfo oinfo = { .num_points = 3, .points = tri_outer };
  GPath *op = gpath_create(&oinfo);

  // Outer obsidian silhouette
  graphics_context_set_fill_color(ctx, stroke);
  graphics_fill_circle(ctx, GPoint(lx, ly), (uint16_t)(lobe + 2));
  graphics_fill_circle(ctx, GPoint(rx, ly), (uint16_t)(lobe + 2));
  if (op) { gpath_draw_filled(ctx, op); gpath_destroy(op); }

  // Crisp inner fill
  GPoint tri_inner[3] = {
    { (int16_t)(cx - ix + 1), (int16_t)(join_y - 1) },
    { (int16_t)(cx + ix - 1), (int16_t)(join_y - 1) },
    { cx, (int16_t)(tip_y - 1) },
  };
  GPathInfo iinfo = { .num_points = 3, .points = tri_inner };
  GPath *ip = gpath_create(&iinfo);
  graphics_context_set_fill_color(ctx, fill);
  graphics_fill_circle(ctx, GPoint(lx, ly), (uint16_t)lobe);
  graphics_fill_circle(ctx, GPoint(rx, ly), (uint16_t)lobe);
  if (ip) { gpath_draw_filled(ctx, ip); gpath_destroy(ip); }
}

void hl_draw_graph_icon(GContext *ctx, HlGraphType graph, int16_t cx, int16_t cy,
                        int16_t r, GColor stroke, GColor fill, GColor accent,
                        uint8_t micro_pct, uint8_t stress_val) {
  // Playful Geometric Anticipation: collapse to chunky round dot seed
  if (r < 7) {
    graphics_context_set_fill_color(ctx, stroke);
    graphics_fill_circle(ctx, GPoint(cx, cy), (uint16_t)((r < 2) ? 2 : r));
    if (r >= 4) {
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_circle(ctx, GPoint(cx, cy), (uint16_t)(r - 2));
    }
    return;
  }

  graphics_context_set_antialiased(ctx, true);

  if (graph == HL_GRAPH_STRESS) {
    // Cute chunky faceted zen/stress crystal badge with inner pulse wave
    GPoint pts[4] = {
      { cx, (int16_t)(cy - r) },
      { (int16_t)(cx + (r * 86) / 100), cy },
      { cx, (int16_t)(cy + r) },
      { (int16_t)(cx - (r * 86) / 100), cy },
    };
    GPathInfo info = { .num_points = 4, .points = pts };
    GPath *p = gpath_create(&info);
    if (p) {
      graphics_context_set_fill_color(ctx, fill);
      gpath_draw_filled(ctx, p);
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_context_set_stroke_width(ctx, 2);
      gpath_draw_outline(ctx, p);
      gpath_destroy(p);
    }

    // Inner mood wave (smooth calm arc vs jagged tense wave)
    graphics_context_set_stroke_color(ctx, accent);
    graphics_context_set_stroke_width(ctx, 2);
    int16_t w = (r * 52) / 100;
    if (stress_val <= 45) {
      graphics_draw_line(ctx, GPoint(cx - w, cy + 2), GPoint(cx - w / 3, cy - 3));
      graphics_draw_line(ctx, GPoint(cx - w / 3, cy - 3), GPoint(cx + w / 3, cy + 3));
      graphics_draw_line(ctx, GPoint(cx + w / 3, cy + 3), GPoint(cx + w, cy - 2));
    } else {
      graphics_draw_line(ctx, GPoint(cx - w, cy + 1), GPoint(cx - w / 2, cy - 5));
      graphics_draw_line(ctx, GPoint(cx - w / 2, cy - 5), GPoint(cx, cy + 5));
      graphics_draw_line(ctx, GPoint(cx, cy + 5), GPoint(cx + w / 2, cy - 5));
      graphics_draw_line(ctx, GPoint(cx + w / 2, cy - 5), GPoint(cx + w, cy + 1));
    }

    // Staggered micro-pop sparkles
    if (micro_pct > 25) {
      int16_t arm = (micro_pct > 70) ? 3 : 2;
      hl_draw_sparkle(ctx, (int16_t)(cx + r - 1), (int16_t)(cy - r + 2), arm, fill);
      if (micro_pct > 55) {
        graphics_context_set_fill_color(ctx, fill);
        graphics_fill_circle(ctx, GPoint(cx - r + 1, cy + r - 3), 2);
      }
    }
  } else if (graph == HL_GRAPH_HR) {
    // Chunky beating heart + crisp ECG blip inside
    draw_chunky_heart(ctx, cx, cy, r, stroke, fill);

    graphics_context_set_stroke_color(ctx, accent);
    graphics_context_set_stroke_width(ctx, 2);
    int16_t w = (r * 64) / 100;
    graphics_draw_line(ctx, GPoint(cx - w, cy), GPoint(cx - w / 3, cy));
    graphics_draw_line(ctx, GPoint(cx - w / 3, cy), GPoint(cx - w / 8, cy - (r * 38) / 100));
    graphics_draw_line(ctx, GPoint(cx - w / 8, cy - (r * 38) / 100), GPoint(cx + w / 6, cy + (r * 34) / 100));
    graphics_draw_line(ctx, GPoint(cx + w / 6, cy + (r * 34) / 100), GPoint(cx + w / 3, cy));
    graphics_draw_line(ctx, GPoint(cx + w / 3, cy), GPoint(cx + w, cy));

    if (micro_pct > 30) {
      int16_t dot = (micro_pct > 70) ? 2 : 1;
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_circle(ctx, GPoint(cx + r, cy - r / 2), (uint16_t)dot);
      graphics_fill_circle(ctx, GPoint(cx - r, cy - r / 2), (uint16_t)dot);
    }
  } else {
    // HL_GRAPH_ACTIVITY: Chunky energetic lightning bolt + motion dashes
    GPoint bolt[7] = {
      { (int16_t)(cx + (r * 22) / 100), (int16_t)(cy - r) },
      { (int16_t)(cx - (r * 64) / 100), (int16_t)(cy + (r * 12) / 100) },
      { (int16_t)(cx - (r * 4) / 100),  (int16_t)(cy + (r * 12) / 100) },
      { (int16_t)(cx - (r * 24) / 100), (int16_t)(cy + r) },
      { (int16_t)(cx + (r * 66) / 100), (int16_t)(cy - (r * 16) / 100) },
      { (int16_t)(cx + (r * 6) / 100),  (int16_t)(cy - (r * 16) / 100) },
      { (int16_t)(cx + (r * 22) / 100), (int16_t)(cy - r) },
    };
    GPathInfo binfo = { .num_points = 7, .points = bolt };
    GPath *bp = gpath_create(&binfo);
    if (bp) {
      graphics_context_set_fill_color(ctx, fill);
      gpath_draw_filled(ctx, bp);
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_context_set_stroke_width(ctx, 2);
      gpath_draw_outline(ctx, bp);
      gpath_destroy(bp);
    }
    // Staggered speed dashes
    if (micro_pct > 25) {
      int16_t dash = (micro_pct > 65) ? 5 : 3;
      graphics_context_set_stroke_color(ctx, fill);
      graphics_context_set_stroke_width(ctx, 2);
      graphics_draw_line(ctx, GPoint(cx - r - 1, cy - 5), GPoint(cx - r - 1 + dash, cy - 5));
      graphics_draw_line(ctx, GPoint(cx - r + 1, cy + 4), GPoint(cx - r + 1 + dash, cy + 4));
    }
  }
}

void hl_draw_scan_heart(GContext *ctx, int16_t cx, int16_t cy, int16_t r,
                        uint8_t beat_pct, GColor accent) {
  GColor ink = GColorFromRGB(0x0C, 0x09, 0x10);
  // Crisp expanding geometric pulse ring
  if (beat_pct > 15 && beat_pct < 92) {
    int16_t rr = (int16_t)(r + ((int16_t)(beat_pct - 15) * 18) / 77);
    graphics_context_set_stroke_color(ctx, accent);
    graphics_context_set_stroke_width(ctx, (beat_pct < 55) ? 2 : 1);
    graphics_draw_circle(ctx, GPoint(cx, cy), (uint16_t)rr);
  }
  int16_t hr = r;
  if (beat_pct < 25) {
    hr = (int16_t)(r + (beat_pct * 4) / 25);
  } else if (beat_pct < 50) {
    hr = (int16_t)(r + 4 - ((beat_pct - 25) * 4) / 25);
  }
  draw_chunky_heart(ctx, cx, cy, hr, ink, accent);
  // Cute white specular dot
  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_fill_circle(ctx, GPoint(cx - hr / 3, cy - hr / 3), 2);
}

void hl_draw_empty_doodle(GContext *ctx, int16_t cx, int16_t cy, GColor accent) {
  GColor ink = GColorFromRGB(0x0C, 0x09, 0x10);
  // Rounded minimalist pulse line floating between two chunky dots
  graphics_context_set_stroke_color(ctx, ink);
  graphics_context_set_stroke_width(ctx, 2);
  graphics_draw_line(ctx, GPoint(cx - 26, cy), GPoint(cx - 12, cy));
  graphics_draw_line(ctx, GPoint(cx - 12, cy), GPoint(cx - 5, cy - 11));
  graphics_draw_line(ctx, GPoint(cx - 5, cy - 11), GPoint(cx + 3, cy + 11));
  graphics_draw_line(ctx, GPoint(cx + 3, cy + 11), GPoint(cx + 10, cy - 5));
  graphics_draw_line(ctx, GPoint(cx + 10, cy - 5), GPoint(cx + 14, cy));
  graphics_draw_line(ctx, GPoint(cx + 14, cy), GPoint(cx + 26, cy));
  graphics_context_set_fill_color(ctx, accent);
  graphics_fill_circle(ctx, GPoint(cx - 27, cy), 3);
  graphics_fill_circle(ctx, GPoint(cx + 27, cy), 3);
}
