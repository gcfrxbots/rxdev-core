#include "icons.h"

// Reusable static GPath geometry buffers (zero malloc/free per animation frame!)
static GPoint s_diamond_pts[4];
static GPath *s_diamond_path = NULL;
static int16_t s_diamond_r = -1;

static GPoint s_heart_o_pts[3];
static GPoint s_heart_i_pts[3];
static GPath *s_heart_o_path = NULL;
static GPath *s_heart_i_path = NULL;
static int16_t s_heart_r = -1;

static GPoint s_bolt_pts[7];
static GPath *s_bolt_path = NULL;
static int16_t s_bolt_r = -1;

static const GPathInfo s_diamond_info = { .num_points = 4, .points = s_diamond_pts };
static const GPathInfo s_heart_o_info = { .num_points = 3, .points = s_heart_o_pts };
static const GPathInfo s_heart_i_info = { .num_points = 3, .points = s_heart_i_pts };
static const GPathInfo s_bolt_info    = { .num_points = 7, .points = s_bolt_pts };

void hl_icons_init(void) {
  if (!s_diamond_path) s_diamond_path = gpath_create(&s_diamond_info);
  if (!s_heart_o_path) s_heart_o_path = gpath_create(&s_heart_o_info);
  if (!s_heart_i_path) s_heart_i_path = gpath_create(&s_heart_i_info);
  if (!s_bolt_path)    s_bolt_path    = gpath_create(&s_bolt_info);
}

void hl_icons_deinit(void) {
  if (s_diamond_path) { gpath_destroy(s_diamond_path); s_diamond_path = NULL; }
  if (s_heart_o_path) { gpath_destroy(s_heart_o_path); s_heart_o_path = NULL; }
  if (s_heart_i_path) { gpath_destroy(s_heart_i_path); s_heart_i_path = NULL; }
  if (s_bolt_path)    { gpath_destroy(s_bolt_path);    s_bolt_path = NULL; }
  s_diamond_r = -1;
  s_heart_r = -1;
  s_bolt_r = -1;
}

// Fast 2x2 ordered parchment dither matching Launchpad/Clairvoyance (#F7E5CA warmth).
// Always pairs graphics_capture_frame_buffer with graphics_release_frame_buffer.
void hl_fill_parchment(GContext *ctx, GRect r) {
#ifdef PBL_COLOR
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
#else
  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_fill_rect(ctx, r, 0, GCornerNone);
#endif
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

static void ensure_heart_paths(int16_t r) {
  if (s_heart_r == r) return;
  s_heart_r = r;
  int16_t lobe = (r * 46) / 100;
  if (lobe < 3) lobe = 3;
  int16_t rx_off = (r * 38) / 100;
  int16_t tip_y = (r * 86) / 100;
  int16_t join_y = (r * 12) / 100;
  int16_t ox = (int16_t)(rx_off + lobe);
  int16_t ix = (int16_t)(rx_off + lobe - 2);

  s_heart_o_pts[0] = GPoint((int16_t)(-ox + 1), join_y);
  s_heart_o_pts[1] = GPoint((int16_t)(ox - 1), join_y);
  s_heart_o_pts[2] = GPoint(0, (int16_t)(tip_y + 2));

  s_heart_i_pts[0] = GPoint((int16_t)(-ix + 1), (int16_t)(join_y - 1));
  s_heart_i_pts[1] = GPoint((int16_t)(ix - 1), (int16_t)(join_y - 1));
  s_heart_i_pts[2] = GPoint(0, (int16_t)(tip_y - 1));
}

static void draw_chunky_heart(GContext *ctx, int16_t cx, int16_t cy, int16_t r,
                              GColor stroke, GColor fill) {
  hl_icons_init();
  ensure_heart_paths(r);
  int16_t lobe = (r * 46) / 100;
  if (lobe < 3) lobe = 3;
  int16_t lx = (int16_t)(cx - (r * 38) / 100);
  int16_t rx = (int16_t)(cx + (r * 38) / 100);
  int16_t ly = (int16_t)(cy - (r * 22) / 100);

  // Outer obsidian silhouette
  graphics_context_set_fill_color(ctx, stroke);
  graphics_fill_circle(ctx, GPoint(lx, ly), (uint16_t)(lobe + 2));
  graphics_fill_circle(ctx, GPoint(rx, ly), (uint16_t)(lobe + 2));
  if (s_heart_o_path) {
    gpath_move_to(s_heart_o_path, GPoint(cx, cy));
    gpath_draw_filled(ctx, s_heart_o_path);
  }

  // Crisp inner fill
  graphics_context_set_fill_color(ctx, fill);
  graphics_fill_circle(ctx, GPoint(lx, ly), (uint16_t)lobe);
  graphics_fill_circle(ctx, GPoint(rx, ly), (uint16_t)lobe);
  if (s_heart_i_path) {
    gpath_move_to(s_heart_i_path, GPoint(cx, cy));
    gpath_draw_filled(ctx, s_heart_i_path);
  }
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

  hl_icons_init();
  graphics_context_set_antialiased(ctx, true);

  if (graph == HL_GRAPH_STRESS) {
    if (s_diamond_r != r) {
      s_diamond_r = r;
      int16_t hw = (int16_t)((r * 86) / 100);
      s_diamond_pts[0] = GPoint(0, (int16_t)-r);
      s_diamond_pts[1] = GPoint(hw, 0);
      s_diamond_pts[2] = GPoint(0, r);
      s_diamond_pts[3] = GPoint((int16_t)-hw, 0);
    }
    if (s_diamond_path) {
      gpath_move_to(s_diamond_path, GPoint(cx, cy));
      graphics_context_set_fill_color(ctx, fill);
      gpath_draw_filled(ctx, s_diamond_path);
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_context_set_stroke_width(ctx, 2);
      gpath_draw_outline(ctx, s_diamond_path);
    }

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

    if (micro_pct > 25) {
      int16_t arm = (micro_pct > 70) ? 3 : 2;
      hl_draw_sparkle(ctx, (int16_t)(cx + r - 1), (int16_t)(cy - r + 2), arm, fill);
      if (micro_pct > 55) {
        graphics_context_set_fill_color(ctx, fill);
        graphics_fill_circle(ctx, GPoint(cx - r + 1, cy + r - 3), 2);
      }
    }
  } else if (graph == HL_GRAPH_HR) {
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
    if (s_bolt_r != r) {
      s_bolt_r = r;
      s_bolt_pts[0] = GPoint((int16_t)((r * 22) / 100), (int16_t)-r);
      s_bolt_pts[1] = GPoint((int16_t)(-(r * 64) / 100), (int16_t)((r * 12) / 100));
      s_bolt_pts[2] = GPoint((int16_t)(-(r * 4) / 100),  (int16_t)((r * 12) / 100));
      s_bolt_pts[3] = GPoint((int16_t)(-(r * 24) / 100), r);
      s_bolt_pts[4] = GPoint((int16_t)((r * 66) / 100),  (int16_t)(-(r * 16) / 100));
      s_bolt_pts[5] = GPoint((int16_t)((r * 6) / 100),   (int16_t)(-(r * 16) / 100));
      s_bolt_pts[6] = s_bolt_pts[0];
    }
    if (s_bolt_path) {
      gpath_move_to(s_bolt_path, GPoint(cx, cy));
      graphics_context_set_fill_color(ctx, fill);
      gpath_draw_filled(ctx, s_bolt_path);
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_context_set_stroke_width(ctx, 2);
      gpath_draw_outline(ctx, s_bolt_path);
    }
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
  GColor ink = HL_INK;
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
  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_fill_circle(ctx, GPoint(cx - hr / 3, cy - hr / 3), 2);
}

void hl_draw_empty_doodle(GContext *ctx, int16_t cx, int16_t cy, GColor accent) {
  GColor ink = HL_INK;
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

void hl_draw_page_icon(GContext *ctx, HlPageType page, int16_t cx, int16_t cy,
                       int16_t r, GColor stroke, GColor fill, GColor accent,
                       uint8_t micro_pct, uint8_t stress_val) {
  if (page <= HL_PAGE_ACTIVITY) {
    hl_draw_graph_icon(ctx, (HlGraphType)page, cx, cy, r, stroke, fill, accent,
                       micro_pct, stress_val);
    return;
  }

  // Playful Geometric Anticipation dot seed
  if (r < 6) {
    graphics_context_set_fill_color(ctx, stroke);
    graphics_fill_circle(ctx, GPoint(cx, cy), (uint16_t)((r < 2) ? 2 : r));
    if (r >= 4) {
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_circle(ctx, GPoint(cx, cy), (uint16_t)(r - 2));
    }
    return;
  }

  graphics_context_set_antialiased(ctx, true);

  if (page == HL_PAGE_DAILY) {
    // Chunky minimalist sun/day medallion + staggered ray micro-pops
    int16_t core = (int16_t)((r * 62) / 100);
    if (core < 4) core = 4;
    if (micro_pct > 25) {
      int16_t r0 = (int16_t)(core + 2);
      int16_t r1 = (int16_t)(core + ((micro_pct > 65) ? 5 : 3));
      graphics_context_set_stroke_color(ctx, fill);
      graphics_context_set_stroke_width(ctx, 2);
      graphics_draw_line(ctx, GPoint(cx, cy - r0), GPoint(cx, cy - r1));
      graphics_draw_line(ctx, GPoint(cx, cy + r0), GPoint(cx, cy + r1));
      graphics_draw_line(ctx, GPoint(cx - r0, cy), GPoint(cx - r1, cy));
      graphics_draw_line(ctx, GPoint(cx + r0, cy), GPoint(cx + r1, cy));
      if (micro_pct > 60) {
        int16_t d0 = (int16_t)((r0 * 72) / 100);
        int16_t d1 = (int16_t)((r1 * 72) / 100);
        graphics_draw_line(ctx, GPoint(cx - d0, cy - d0), GPoint(cx - d1, cy - d1));
        graphics_draw_line(ctx, GPoint(cx + d0, cy - d0), GPoint(cx + d1, cy - d1));
        graphics_draw_line(ctx, GPoint(cx - d0, cy + d0), GPoint(cx - d1, cy + d1));
        graphics_draw_line(ctx, GPoint(cx + d0, cy + d0), GPoint(cx + d1, cy + d1));
      }
    }
    graphics_context_set_fill_color(ctx, stroke);
    graphics_fill_circle(ctx, GPoint(cx, cy), (uint16_t)(core + 2));
    graphics_context_set_fill_color(ctx, fill);
    graphics_fill_circle(ctx, GPoint(cx, cy), (uint16_t)core);
    graphics_context_set_fill_color(ctx, accent);
    graphics_fill_circle(ctx, GPoint(cx, cy), (uint16_t)((core > 4) ? 3 : 2));
  } else {
    // HL_PAGE_WEEKLY: Chunky 3-bar chart doodle + sparkle micro-pop
    int16_t bw = (int16_t)((r * 46) / 100);
    if (bw < 4) bw = 4;
    int16_t gap = 2;
    int16_t total_w = (int16_t)(bw * 3 + gap * 2);
    int16_t x0 = (int16_t)(cx - total_w / 2);
    int16_t bot = (int16_t)(cy + (r * 78) / 100);
    int16_t hs[3] = {
      (int16_t)((r * 72) / 100),
      (int16_t)((r * 145) / 100),
      (int16_t)((r * 108) / 100),
    };
    for (int i = 0; i < 3; i++) {
      GRect bar = GRect(x0 + i * (bw + gap), bot - hs[i], bw, hs[i]);
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_rect(ctx, bar, 2, GCornersTop);
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_context_set_stroke_width(ctx, 2);
      graphics_draw_round_rect(ctx, bar, 2);
    }
    if (micro_pct > 35) {
      hl_draw_sparkle(ctx, (int16_t)(cx + r - 1), (int16_t)(cy - r + 3), (micro_pct > 75) ? 2 : 1, fill);
    }
  }
}
