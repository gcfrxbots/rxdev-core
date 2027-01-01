#include <pebble.h>
#include <stdio.h>
#include <string.h>
#include "comm.h"
#include "icons.h"
#include "protocol.h"
#include "store.h"

#define ANIM_MS          20  // 50 Hz silky crisp animations
#define RAIL_W           10
#define INTRO_TICKS      16  // ~320ms staggered right-to-left wake-up
#define POP_TICKS        9   // ~180ms dot-blink -> spring overshoot -> settle
#define MICRO_TICKS      14  // ~280ms staggered doodle micro-pop
#define LAUNCH_TICKS     46  // ~920ms 4-beat wipe + medallion pop + wind-up + swoosh
#define LAUNCH_SEND_TICK 22  // ~440ms send BLE launch command during wind-up beat
#define LAUNCH_WAIT_TO   140 // ~2.8s safety fallback if phone doesn't switch app
#define IDLE_TIMEOUT_MS  20000 // 20s inactivity auto-close

typedef enum {
  ModeGrid = 0,
  ModeLaunching,
  ModeError,
} AppMode;

static Window *s_win = NULL;
static Layer *s_layer = NULL;
static AppTimer *s_anim_timer = NULL;
static AppTimer *s_launch_timer = NULL;
static AppTimer *s_idle_timer = NULL;

static AppMode s_mode = ModeGrid;
static int8_t s_sel_row = -1;       // -1 = idle, 0=UP, 1=SELECT, 2=DOWN
static uint8_t s_sel_nth = 0;       // index among active slots in s_sel_row (0=rightmost)
static int8_t s_launch_slot = -1;   // actual 0..8 slot being launched
static uint8_t s_launch_icon = 0;
static bool s_launch_sent = false;
static char s_launch_name[MAX_NAME_BYTES + 1];
static char s_error_msg[44];

static uint8_t s_intro_tick = 0;
static uint8_t s_pop_tick = POP_TICKS;
static uint8_t s_micro_tick = MICRO_TICKS;
static int16_t s_name_slide = 0;      // 100 -> 0 crisp slide-in from right rail
static int16_t s_rail_y = -1;         // sliding persistent right-rail anchor center Y
static uint16_t s_countdown_ms = 0;   // 0..store->launch_delay_ms
static uint8_t s_launch_tick = 0;
static uint16_t s_wait_after_launch = 0;
static int8_t s_empty_wiggle_row = -1;
static uint8_t s_empty_wiggle_tick = 0;
static int16_t s_launch_origin_x = 100;
static int16_t s_launch_origin_y = 114;

static int16_t ease_out_pct(int16_t t) {
  if (t <= 0) return 0;
  if (t >= 100) return 100;
  int32_t inv = 100 - t;
  return (int16_t)(100 - (inv * inv) / 100);
}

static int16_t ease_in_pct(int16_t t) {
  if (t <= 0) return 0;
  if (t >= 100) return 100;
  return (int16_t)(((int32_t)t * t) / 100);
}

static int16_t lerp16(int16_t a, int16_t b, int16_t pct) {
  return (int16_t)(a + ((int32_t)(b - a) * pct) / 100);
}

static void draw_slot_visual(GContext *ctx, int8_t slot_idx, uint8_t fallback_icon_id,
                             int16_t cx, int16_t cy, int16_t r,
                             GColor stroke, GColor fill, GColor accent, uint8_t mp) {
  if (r < 8) {
    graphics_context_set_fill_color(ctx, stroke);
    graphics_fill_circle(ctx, GPoint(cx, cy), (r < 2) ? 2 : r);
    return;
  }
  if (slot_idx >= 0 && store_has_custom_icon((uint8_t)slot_idx)) {
    int16_t draw_sz = (int16_t)((r * 16) / 10);
    if (draw_sz > 48) draw_sz = 48;
    launchpad_draw_custom_icon(ctx, store_get_custom_icon((uint8_t)slot_idx),
                               cx, cy, draw_sz);
    return;
  }
  launchpad_draw_icon(ctx, fallback_icon_id, cx, cy, r, stroke, fill, accent, mp);
}

static void draw_sparkle(GContext *ctx, int16_t x, int16_t y, int16_t arm, GColor col) {
  if (arm <= 0) return;
  if (arm <= 2) {
    graphics_context_set_fill_color(ctx, col);
    graphics_fill_circle(ctx, GPoint(x, y), arm);
    return;
  }
  graphics_context_set_stroke_color(ctx, col);
  graphics_context_set_stroke_width(ctx, 2);
  graphics_draw_line(ctx, GPoint(x - arm, y), GPoint(x + arm, y));
  graphics_draw_line(ctx, GPoint(x, y - arm), GPoint(x, y + arm));
}

static void draw_category_diamond(GContext *ctx, int16_t cx, int16_t cy,
                                  int16_t rad, GColor fill, GColor stroke) {
  GPoint pts[4] = {
    { 0, (int16_t)-rad },
    { rad, 0 },
    { 0, rad },
    { (int16_t)-rad, 0 },
  };
  GPathInfo info = { .num_points = 4, .points = pts };
  GPath *p = gpath_create(&info);
  if (!p) return;
  gpath_move_to(p, GPoint(cx, cy));
  graphics_context_set_fill_color(ctx, fill);
  gpath_draw_filled(ctx, p);
  graphics_context_set_stroke_color(ctx, stroke);
  graphics_context_set_stroke_width(ctx, 1);
  gpath_draw_outline(ctx, p);
  gpath_destroy(p);
}

// Fast 2x2 ordered dither matching Clairvoyance's warm parchment (#F7E5CA / #FFEAD4)
static void fill_parchment(GContext *ctx, GRect r) {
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

    const bool aligned_full = (x0 == 0 && x1 == fb_b.size.w && (fb_b.size.w & 3) == 0 && (stride & 3) == 0);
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

static void stop_launch_timer(void) {
  if (s_launch_timer) {
    app_timer_cancel(s_launch_timer);
    s_launch_timer = NULL;
  }
}

static void stop_anim_timer(void) {
  if (s_anim_timer) {
    app_timer_cancel(s_anim_timer);
    s_anim_timer = NULL;
  }
}

static void stop_idle_timer(void) {
  if (s_idle_timer) {
    app_timer_cancel(s_idle_timer);
    s_idle_timer = NULL;
  }
}

static void idle_timeout_cb(void *ctx) {
  (void)ctx;
  s_idle_timer = NULL;
  if (s_mode == ModeLaunching) return;
  stop_launch_timer();
  stop_anim_timer();
  window_stack_pop_all(true);
}

static void reset_idle_timer(void) {
  stop_idle_timer();
  s_idle_timer = app_timer_register(IDLE_TIMEOUT_MS, idle_timeout_cb, NULL);
}

static void kick_anim(void);

// Right-to-left layout: nth 0 (1x press) sits closest to the right watch button.
static int16_t slot_center_x_ex(uint8_t active_idx, uint8_t active_count, int16_t start_x, int16_t span_w) {
  if (active_count <= 1) return (int16_t)(start_x + span_w / 2);
  if (active_count == 2) {
    return (active_idx == 0)
        ? (int16_t)(start_x + (span_w * 68) / 100)
        : (int16_t)(start_x + (span_w * 32) / 100);
  }
  int16_t rtl_idx = (int16_t)(2 - active_idx);
  return (int16_t)(start_x + ((rtl_idx * 2 + 1) * span_w) / 6);
}

static int16_t slot_center_x(uint8_t active_idx, uint8_t active_count, int16_t usable_w) {
  return slot_center_x_ex(active_idx, active_count, 0, usable_w);
}

static void row_bounds(int16_t full_h, uint8_t row, int16_t *out_y0, int16_t *out_h) {
#ifdef PBL_ROUND
  int16_t pad_y = (full_h >= 240) ? 18 : 14;
  int16_t avail = (int16_t)(full_h - pad_y * 2);
  int16_t base_h = (int16_t)(avail / 3);
  int16_t rem = (int16_t)(avail - base_h * 3);
  int16_t y0 = (int16_t)(pad_y + row * base_h + (row < rem ? row : rem));
  int16_t h = (int16_t)(base_h + (row < rem ? 1 : 0));
#else
  int16_t base_h = (int16_t)(full_h / 3);
  int16_t rem = (int16_t)(full_h - base_h * 3);
  int16_t y0 = (int16_t)(row * base_h + (row < rem ? row : rem));
  int16_t h = (int16_t)(base_h + (row < rem ? 1 : 0));
#endif
  if (out_y0) *out_y0 = y0;
  if (out_h) *out_h = h;
}

static int16_t round_row_left_pad(int16_t w, uint8_t row) {
#ifdef PBL_ROUND
  if (row == 1) return (w >= 240) ? 14 : 10;
  return (w >= 240) ? 44 : 30;
#else
  (void)w;
  (void)row;
  return 0;
#endif
}

static int16_t round_row_right_pad(int16_t w, uint8_t row) {
#ifdef PBL_ROUND
  if (row == 1) return (w >= 240) ? 14 : 10;
  return (w >= 240) ? 44 : 30;
#else
  (void)w;
  (void)row;
  return 0;
#endif
}

static void play_micro_tick(void) {
  static const uint32_t k_seg[] = { 12 };
  VibePattern pat = { .durations = k_seg, .num_segments = 1 };
  vibes_enqueue_custom_pattern(pat);
}

static void launch_timer_cb(void *ctx) {
  (void)ctx;
  s_launch_timer = NULL;
  if (s_mode != ModeGrid || s_sel_row < 0) return;

  int8_t slot_idx = store_row_nth_slot((uint8_t)s_sel_row, s_sel_nth);
  if (slot_idx < 0 || slot_idx >= SLOT_COUNT) return;

  const LaunchpadSlot *slot = &store_get()->slots[slot_idx];
  if (!slot->active) return;

  s_launch_slot = slot_idx;
  s_launch_icon = slot->icon_id;
  strncpy(s_launch_name, slot->name, MAX_NAME_BYTES);
  s_launch_name[MAX_NAME_BYTES] = '\0';

  if (s_layer) {
    GRect b = layer_get_bounds(s_layer);
    int16_t usable_w = (int16_t)(b.size.w - RAIL_W - 6);
    uint8_t cnt = store_row_count((uint8_t)s_sel_row);
    int16_t ry = 0, rh = 0;
    row_bounds(b.size.h, (uint8_t)s_sel_row, &ry, &rh);
    s_launch_origin_x = slot_center_x(s_sel_nth, cnt, usable_w);
    s_launch_origin_y = (int16_t)(ry + 34);
  }

  s_mode = ModeLaunching;
  s_launch_tick = 0;
  s_launch_sent = false;
  s_wait_after_launch = 0;
  s_countdown_ms = store_get()->launch_delay_ms;
  stop_idle_timer();
  vibes_double_pulse();
  kick_anim();
}

static void anim_cb(void *ctx) {
  (void)ctx;
  s_anim_timer = NULL;
  bool keep = false;

  if (s_intro_tick < INTRO_TICKS) {
    s_intro_tick++;
    keep = true;
  }

  if (s_mode == ModeGrid) {
    if (s_pop_tick < POP_TICKS) {
      s_pop_tick++;
      keep = true;
    }
    if (s_micro_tick < MICRO_TICKS) {
      s_micro_tick++;
      keep = true;
    }
    if (s_name_slide > 0) {
      int16_t step = (int16_t)((s_name_slide * 4) / 9);
      if (step < 8) step = s_name_slide;
      s_name_slide = (int16_t)(s_name_slide - step);
      if (s_name_slide < 0) s_name_slide = 0;
      keep = true;
    }
    if (s_empty_wiggle_tick > 0) {
      s_empty_wiggle_tick--;
      keep = true;
    }
    if (s_sel_row >= 0 && s_layer) {
      GRect b = layer_get_bounds(s_layer);
      int16_t ry = 0, rh = 0;
      row_bounds(b.size.h, (uint8_t)s_sel_row, &ry, &rh);
      int16_t target_y = (int16_t)(ry + (rh * 56) / 100);
      if (s_rail_y < 0) {
        s_rail_y = target_y;
      } else if (s_rail_y != target_y) {
        int16_t diff = (int16_t)(target_y - s_rail_y);
        int16_t step = (int16_t)((diff * 4) / 8);
        if (step == 0) step = (diff > 0) ? 1 : -1;
        s_rail_y = (int16_t)(s_rail_y + step);
        keep = true;
      }
    }
    uint16_t delay_ms = store_get()->launch_delay_ms;
    if (s_launch_timer && s_countdown_ms < delay_ms) {
      s_countdown_ms = (uint16_t)(s_countdown_ms + ANIM_MS);
      if (s_countdown_ms > delay_ms) s_countdown_ms = delay_ms;
      keep = true;
    }
  } else if (s_mode == ModeLaunching) {
    if (!s_launch_sent && s_launch_tick >= LAUNCH_SEND_TICK && s_launch_slot >= 0) {
      s_launch_sent = true;
      comm_send_launch_slot((uint8_t)s_launch_slot);
    }
    if (s_launch_tick < LAUNCH_TICKS) {
      s_launch_tick++;
      keep = true;
    } else {
      s_wait_after_launch++;
      if (s_wait_after_launch >= LAUNCH_WAIT_TO) {
        strncpy(s_error_msg,
                connection_service_peek_pebble_app_connection()
                    ? "Install & open RxDev Core\non Android"
                    : "Phone disconnected",
                sizeof(s_error_msg) - 1);
        s_error_msg[sizeof(s_error_msg) - 1] = '\0';
        s_mode = ModeError;
        s_launch_tick = 0;
        s_launch_sent = false;
        s_wait_after_launch = 0;
        reset_idle_timer();
        vibes_short_pulse();
      } else {
        keep = true;
      }
    }
  }

  if (s_layer) layer_mark_dirty(s_layer);
  if (keep) {
    s_anim_timer = app_timer_register(ANIM_MS, anim_cb, NULL);
  }
}

static void kick_anim(void) {
  if (!s_anim_timer) {
    s_anim_timer = app_timer_register(ANIM_MS, anim_cb, NULL);
  }
}

static void select_row_slot(uint8_t row, int8_t forced_nth) {
  if (row >= 3) return;
  reset_idle_timer();
  s_intro_tick = INTRO_TICKS;

  if (s_mode != ModeGrid) {
    s_mode = ModeGrid;
    s_launch_tick = 0;
    s_launch_sent = false;
    s_wait_after_launch = 0;
  }

  uint8_t count = store_row_count(row);
  if (count == 0) {
    s_empty_wiggle_row = (int8_t)row;
    s_empty_wiggle_tick = 8;
    vibes_short_pulse();
    kick_anim();
    return;
  }

  if (forced_nth >= 0 && forced_nth < (int8_t)count) {
    s_sel_row = (int8_t)row;
    s_sel_nth = (uint8_t)forced_nth;
  } else if (s_sel_row == (int8_t)row) {
    s_sel_nth = (uint8_t)((s_sel_nth + 1) % count);
  } else {
    s_sel_row = (int8_t)row;
    s_sel_nth = 0;
  }

  s_pop_tick = 0;
  s_micro_tick = 0;
  s_name_slide = 100;
  s_countdown_ms = 0;
  play_micro_tick();

  stop_launch_timer();
  s_launch_timer = app_timer_register(store_get()->launch_delay_ms, launch_timer_cb, NULL);
  kick_anim();
}

static int16_t grid_idle_r_for_h(uint8_t size_pct, int16_t screen_h) {
  int32_t pct = size_pct;
  if (pct < ICON_SIZE_MIN_PCT) pct = ICON_SIZE_MIN_PCT;
  if (pct > ICON_SIZE_MAX_PCT) pct = ICON_SIZE_MAX_PCT;
  int16_t base = (int16_t)(13 + (((pct - 75) * 11) + 37) / 75);
  int16_t scaled = (int16_t)((base * screen_h) / 228);
  int16_t max_r = (screen_h <= 180) ? 16 : (screen_h >= 245 ? 25 : 23);
  if (scaled < 9) scaled = 9;
  if (scaled > max_r) scaled = max_r;
  return scaled;
}

static void draw_grid(GContext *ctx, GRect b) {
  const LaunchpadState *st = store_get();
  const LaunchpadTheme *th = &st->theme;
  int16_t w = b.size.w;
  int16_t h = b.size.h;
#ifdef PBL_ROUND
  int16_t rail_x = w;
  int16_t usable_w = w;
#else
  int16_t rail_x = (int16_t)(w - RAIL_W);
  int16_t usable_w = (int16_t)(rail_x - 6);
#endif
  uint16_t delay_ms = (st->launch_delay_ms > 0) ? st->launch_delay_ms : LAUNCH_DELAY_MS;
  int16_t idle_base = grid_idle_r_for_h(st->icon_size_pct, h);

  // Exact RxDev / Clairvoyance warm parchment dither background
  fill_parchment(ctx, b);

#ifndef PBL_ROUND
  // Persistent right-side accent rail
  graphics_context_set_fill_color(ctx, th->accent);
  graphics_fill_rect(ctx, GRect(rail_x, 0, RAIL_W, h), 0, GCornerNone);
#endif

  // Row divider hairlines + up to 3 cute button-aligned icons per row (right-to-left)
  for (uint8_t row = 0; row < 3; row++) {
    int16_t ry = 0, rh = 0;
    row_bounds(h, row, &ry, &rh);
    int16_t lpad = round_row_left_pad(w, row);
    int16_t rpad = round_row_right_pad(w, row);
    int16_t row_x0 = lpad;
    int16_t row_x1 = (int16_t)(rail_x - rpad);
    int16_t row_span = (int16_t)(row_x1 - row_x0 - 4);
    if (row_span < 40) row_span = 40;

    // Integrated top-of-category header: diamond pip + obsidian label + right-rail hairline
    int16_t mid_y = (int16_t)(ry + (rh * 56) / 100);
    bool row_active = (s_sel_row == (int8_t)row);
    const char *cat = st->categories[row];
    int16_t row_intro = (int16_t)(s_intro_tick - row * 2);

    if (cat[0] != '\0') {
      GFont cat_font = fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD);
      int16_t hy = (int16_t)(ry + 6);
      int16_t pip_r = row_active ? 4 : 3;
      int16_t hdr_x = (int16_t)(row_x0 + 12);
      draw_category_diamond(ctx, hdr_x, hy, pip_r, th->accent, th->fg);
      graphics_context_set_text_color(ctx, th->fg);
      graphics_draw_text(ctx, cat, cat_font,
                         GRect(hdr_x + 7, (int16_t)(ry - 2), (int16_t)(row_span - 22), 16),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
      GSize sz = graphics_text_layout_get_content_size(
          cat, cat_font,
          GRect(0, 0, (int16_t)(row_span - 22), 16),
          GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft);
      int16_t line_x0 = (int16_t)(hdr_x + 7 + sz.w + 6);
      int16_t line_x1 = (int16_t)(row_x1 - 8);
      if (line_x0 < line_x1 && row_intro >= 0) {
        int16_t draw_x0 = line_x0;
        if (row_intro < 6) {
          int16_t p = ease_out_pct((int16_t)((row_intro * 100) / 6));
          draw_x0 = lerp16(line_x1, line_x0, p);
        }
        graphics_context_set_stroke_color(ctx, th->muted);
        graphics_context_set_stroke_width(ctx, 1);
        graphics_draw_line(ctx, GPoint(draw_x0, hy), GPoint(line_x1, hy));
        if (row_active) {
          int16_t active_p = (int16_t)(100 - ease_out_pct(s_name_slide));
          int16_t ax0 = lerp16(line_x1, draw_x0, active_p);
          if (ax0 < line_x1) {
            graphics_context_set_fill_color(ctx, th->accent);
            graphics_fill_rect(ctx, GRect(ax0, (int16_t)(hy - 1), (int16_t)(line_x1 - ax0), 2), 0, GCornerNone);
          }
        }
      }
    } else if (row > 0) {
      graphics_context_set_stroke_color(ctx, th->muted);
      graphics_context_set_stroke_width(ctx, 1);
      graphics_draw_line(ctx, GPoint(row_x0 + 8, ry), GPoint((int16_t)(row_x1 - 8), ry));
    }

#ifndef PBL_ROUND
    // Subtle button alignment notch on right rail
    if (!row_active) {
      graphics_context_set_fill_color(ctx, th->accent_fg);
      graphics_fill_rect(ctx, GRect(rail_x + 3, mid_y - 4, 4, 8), 2, GCornersAll);
    }
#endif

    int16_t wiggle_dx = 0;
    if (s_empty_wiggle_row == (int8_t)row && s_empty_wiggle_tick > 0) {
      wiggle_dx = (s_empty_wiggle_tick & 1) ? -5 : 5;
    }

    uint8_t active_cnt = store_row_count(row);
    if (active_cnt == 0) {
      int16_t px = (int16_t)(row_x0 + row_span / 2 + wiggle_dx);
      graphics_context_set_fill_color(ctx, GColorWhite);
      graphics_fill_rect(ctx, GRect(px - 24, mid_y - 12, 48, 24), 6, GCornersAll);
      graphics_context_set_stroke_color(ctx, th->muted);
      graphics_context_set_stroke_width(ctx, 1);
      graphics_draw_round_rect(ctx, GRect(px - 24, mid_y - 12, 48, 24), 6);
      graphics_context_set_text_color(ctx, th->muted);
      graphics_draw_text(ctx, "Empty", fonts_get_system_font(FONT_KEY_GOTHIC_14),
                         GRect(px - 24, mid_y - 9, 48, 18),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
      continue;
    }

    int16_t icon_cy = row_active ? (int16_t)(ry + (rh * 45) / 100) : mid_y;
    for (uint8_t nth = 0; nth < active_cnt; nth++) {
      int8_t slot_idx = store_row_nth_slot(row, nth);
      if (slot_idx < 0) continue;
      const LaunchpadSlot *slot = &st->slots[slot_idx];
      int16_t ix = (int16_t)(slot_center_x_ex(nth, active_cnt, row_x0, row_span) + wiggle_dx);
      bool is_sel = (row_active && s_sel_nth == nth);

      // Staggered right-to-left intro wake-up curve per icon (nth 0 wakes up first!)
      int16_t icon_intro = (int16_t)(s_intro_tick - (row * 2 + nth));
      int16_t intro_r_pct = 100;
      if (icon_intro < 0) {
        intro_r_pct = 0;
      } else if (icon_intro < 3) {
        intro_r_pct = (int16_t)(25 + icon_intro * 25);
      } else if (icon_intro < 6) {
        intro_r_pct = 114; // springy +14% wake-up pop!
      } else if (icon_intro < 8) {
        intro_r_pct = 100;
      }

      if (intro_r_pct == 0) continue;

      if (is_sel) {
        // Geometric dot anticipation -> spring overshoot scaled to icon_size_pct
        int16_t sel_base = (idle_base + 2 <= 21) ? (int16_t)(idle_base + 2) : 21;
        int16_t sel_over = (sel_base + 2 <= 22) ? (int16_t)(sel_base + 2) : 22;
        int16_t sel_reb = (int16_t)(sel_base - 1);
        int16_t r = sel_base;
        uint8_t mp = 0;
        if (s_pop_tick <= 1) {
          r = 5; // playful dot blink!
        } else if (s_pop_tick <= 4) {
          r = sel_over; // mechanical spring overshoot
        } else if (s_pop_tick <= 6) {
          r = sel_reb; // tiny rebound
        } else {
          r = sel_base;
        }
        if (s_micro_tick >= 4) {
          int16_t mp_i = (int16_t)(((s_micro_tick - 4) * 100) / (MICRO_TICKS - 4));
          mp = (mp_i > 100) ? 100 : (uint8_t)mp_i;
        }

        // Crisp high-contrast selection tile (clamped <= 44x44 so headers & labels never clip)
        int16_t box_r = (r + 3 <= 22) ? (int16_t)(r + 3) : 22;
        GRect sel_box = GRect(ix - box_r, icon_cy - box_r, box_r * 2, box_r * 2);
        GRect shadow = GRect(sel_box.origin.x + 2, sel_box.origin.y + 2,
                             sel_box.size.w, sel_box.size.h);
        graphics_context_set_fill_color(ctx, th->accent);
        graphics_fill_rect(ctx, shadow, 8, GCornersAll);
        graphics_context_set_fill_color(ctx, GColorWhite);
        graphics_fill_rect(ctx, sel_box, 8, GCornersAll);
        graphics_context_set_stroke_color(ctx, th->accent);
        graphics_context_set_stroke_width(ctx, 2);
        graphics_draw_round_rect(ctx, sel_box, 8);
        graphics_context_set_stroke_color(ctx, th->fg);
        graphics_context_set_stroke_width(ctx, 1);
        graphics_draw_round_rect(ctx, sel_box, 8);

        draw_slot_visual(ctx, slot_idx, slot->icon_id, ix, icon_cy, r,
                         th->fg, GColorWhite, th->accent, mp);

        // Staggered corner micro-pop ticks when settled
        if (s_micro_tick >= 6 && s_micro_tick <= 12) {
          int16_t sp = (int16_t)(box_r + 2 + ((s_micro_tick - 6) / 2));
          graphics_context_set_stroke_color(ctx, th->accent);
          graphics_context_set_stroke_width(ctx, 2);
          graphics_draw_line(ctx, GPoint(ix - sp, icon_cy - sp), GPoint(ix - sp - 3, icon_cy - sp - 3));
          graphics_draw_line(ctx, GPoint(ix + sp, icon_cy - sp), GPoint(ix + sp + 3, icon_cy - sp - 3));
          graphics_draw_line(ctx, GPoint(ix - sp, icon_cy + sp), GPoint(ix - sp - 3, icon_cy + sp + 3));
          graphics_draw_line(ctx, GPoint(ix + sp, icon_cy + sp), GPoint(ix + sp + 3, icon_cy + sp + 3));
        }

        // Crisp app name sliding cleanly right-to-left out from the right rail
        int16_t slide_dx = (int16_t)((ease_out_pct(s_name_slide) * 28) / 100);
        int16_t label_y = (int16_t)(ry + rh - 22);
        graphics_context_set_text_color(ctx, th->fg);
        graphics_draw_text(ctx, slot->name, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                           GRect(row_x0 + 6 + slide_dx, label_y, row_span - 4, 17),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

        // Solid hard-edged right-to-left countdown fuse bar scaled to launch_delay_ms
        int16_t bar_max_w = (int16_t)(row_span - 12);
        int16_t bar_w = (int16_t)(((int32_t)s_countdown_ms * bar_max_w) / delay_ms);
        if (bar_w > bar_max_w) bar_w = bar_max_w;
        int16_t bar_y = (int16_t)(ry + rh - 4);
        int16_t bar_right = (int16_t)(row_x0 + 6 + bar_max_w);
        graphics_context_set_fill_color(ctx, th->muted);
        graphics_fill_rect(ctx, GRect(row_x0 + 6, bar_y, bar_max_w, 3), 0, GCornerNone);
        if (bar_w > 0) {
          graphics_context_set_fill_color(ctx, th->accent);
          graphics_fill_rect(ctx, GRect((int16_t)(bar_right - bar_w), bar_y, bar_w, 3), 0, GCornerNone);
        }
      } else {
        int16_t r = (int16_t)((idle_base * intro_r_pct) / 100);
        draw_slot_visual(ctx, slot_idx, slot->icon_id, ix, icon_cy, r,
                         th->fg, GColorWhite, th->accent, 0);
      }
    }
  }

#ifndef PBL_ROUND
  // Sliding persistent accent anchor notch on right rail for active row
  if (s_sel_row >= 0) {
    int16_t ny = (s_rail_y >= 0) ? s_rail_y : (h / 2);
    GRect notch = GRect(rail_x - 6, ny - 14, 16, 28);
    graphics_context_set_fill_color(ctx, th->accent);
    graphics_fill_rect(ctx, notch, 5, GCornersLeft);
    graphics_context_set_fill_color(ctx, th->accent_fg);
    graphics_fill_rect(ctx, GRect(rail_x, ny - 7, 5, 14), 2, GCornersAll);
  }
#else
  (void)usable_w;
#endif
}

static void draw_swoosh_arc(GContext *ctx, int16_t x0, int16_t y0,
                            int16_t x1, int16_t y1, int16_t bend, GColor col) {
  int16_t xm = (int16_t)((x0 + x1) / 2);
  int16_t ym = (int16_t)((y0 + y1) / 2 + bend);
  graphics_context_set_stroke_color(ctx, col);
  graphics_context_set_stroke_width(ctx, 2);
  graphics_draw_line(ctx, GPoint(x0, y0), GPoint(xm, ym));
  graphics_draw_line(ctx, GPoint(xm, ym), GPoint(x1, y1));
}

static void draw_launching(GContext *ctx, GRect b) {
  const LaunchpadTheme *th = &store_get()->theme;
  int16_t w = b.size.w;
  int16_t h = b.size.h;
  int16_t cx = (int16_t)(w / 2);
  int16_t cy = (int16_t)(h / 2 - 16);
  GColor ink = th->accent_fg;

  if (s_launch_tick <= 8) {
    // Beat 1: Hard-edged persistent right accent rail wipes left across screen
    // with a bright swoosh rib and 3 drawn speed lines leading the edge.
    draw_grid(ctx, b);
    int16_t p = (int16_t)((s_launch_tick * 100) / 8);
    int16_t e = ease_out_pct(p);
    int16_t wipe_x = lerp16((int16_t)(w - RAIL_W), 0, e);

    graphics_context_set_fill_color(ctx, th->accent);
    graphics_fill_rect(ctx, GRect(wipe_x, 0, (int16_t)(w - wipe_x), h), 0, GCornerNone);

    // Leading swoosh edge rib + 3 short drawn motion lines streaking left
    graphics_context_set_stroke_color(ctx, ink);
    graphics_context_set_stroke_width(ctx, 3);
    graphics_draw_line(ctx, GPoint(wipe_x + 2, 0), GPoint(wipe_x + 2, h));
    if (wipe_x > 10 && s_launch_tick < 8) {
      graphics_context_set_stroke_color(ctx, th->accent);
      graphics_context_set_stroke_width(ctx, 2);
      graphics_draw_line(ctx, GPoint(wipe_x - 24, cy - 36), GPoint(wipe_x - 4, cy - 36));
      graphics_draw_line(ctx, GPoint(wipe_x - 36, cy + 4),  GPoint(wipe_x - 6, cy + 4));
      graphics_draw_line(ctx, GPoint(wipe_x - 20, cy + 42), GPoint(wipe_x - 3, cy + 42));
    }

    // Selected icon glides to center while shrinking into a geometric dot seed
    int16_t ix = lerp16(s_launch_origin_x, cx, e);
    int16_t iy = lerp16(s_launch_origin_y, cy, e);
    int16_t r = lerp16(16, 4, e);
    draw_slot_visual(ctx, s_launch_slot, s_launch_icon, ix, iy, r,
                     ink, th->accent, ink, 0);
    return;
  }

  // Full solid accent backdrop (zero fades!)
  graphics_context_set_fill_color(ctx, th->accent);
  graphics_fill_rect(ctx, b, 0, GCornerNone);

  // Beat 2 (9..20): Springy white medallion pop + hero icon + staggered sparkles
  if (s_launch_tick <= 20) {
    int16_t t = (int16_t)(s_launch_tick - 9); // 0..11
    int16_t med_r;
    int16_t icon_r;
    if (t <= 4) {
      int16_t e = ease_out_pct((int16_t)((t * 100) / 4));
      med_r = lerp16(6, 49, e);
      icon_r = lerp16(5, 36, e);
    } else if (t <= 7) {
      int16_t p2 = (int16_t)(((t - 4) * 100) / 3);
      med_r = lerp16(49, 41, p2);
      icon_r = lerp16(36, 30, p2);
    } else {
      int16_t p3 = (int16_t)(((t - 7) * 100) / 4);
      med_r = lerp16(41, 44, p3);
      icon_r = lerp16(30, 32, p3);
    }

    // Staggered hand-drawn '+' sparkles & dots bursting outward around medallion
    if (s_launch_tick >= 12) {
      int16_t sp = (int16_t)(((s_launch_tick - 12) * 100) / 8);
      int16_t dist = (int16_t)(46 + (sp * 16) / 100);
      int16_t arm = (sp < 60) ? (int16_t)(2 + sp / 20) : (int16_t)(5 - (sp - 60) / 12);
      if (arm < 1) arm = 1;
      draw_sparkle(ctx, (int16_t)(cx - dist), (int16_t)(cy - 28), arm, ink);
      draw_sparkle(ctx, (int16_t)(cx + dist), (int16_t)(cy - 22), (int16_t)(arm > 1 ? arm - 1 : 1), ink);
      draw_sparkle(ctx, (int16_t)(cx - dist + 8), (int16_t)(cy + 30), (int16_t)(arm > 1 ? arm - 1 : 1), ink);
      draw_sparkle(ctx, (int16_t)(cx + dist - 4), (int16_t)(cy + 26), arm, ink);
      graphics_context_set_fill_color(ctx, ink);
      graphics_fill_circle(ctx, GPoint(cx, (int16_t)(cy - dist - 2)), 2);
    }

    graphics_context_set_fill_color(ctx, GColorWhite);
    graphics_fill_circle(ctx, GPoint(cx, cy), med_r);
    graphics_context_set_stroke_color(ctx, GColorBlack);
    graphics_context_set_stroke_width(ctx, 2);
    graphics_draw_circle(ctx, GPoint(cx, cy), med_r);

    uint8_t mp = (uint8_t)((t * 100) / 11);
    draw_slot_visual(ctx, s_launch_slot, s_launch_icon, cx, cy, icon_r,
                     GColorBlack, GColorWhite, th->accent, mp);

    // Bold app name slides crisply right-to-left underneath
    int16_t name_p = ease_out_pct((int16_t)((t * 100) / 7));
    int16_t name_dx = lerp16(64, 0, name_p);
    graphics_context_set_text_color(ctx, ink);
    graphics_draw_text(ctx, s_launch_name, fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                       GRect(12 + name_dx, cy + 54, w - 24, 30),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    return;
  }

  // Beat 3 (21..26): Cute cartoon wind-up lean-back to the right before swoosh!
  if (s_launch_tick <= 26) {
    int16_t p = (int16_t)(((s_launch_tick - 21) * 100) / 5);
    int16_t e = ease_out_pct(p);
    int16_t mx = (int16_t)(cx + lerp16(0, 16, e));
    int16_t med_r = lerp16(44, 41, e);
    int16_t icon_r = lerp16(32, 30, e);

    // Hand-drawn comic tension marks beside right edge of leaning medallion
    graphics_context_set_stroke_color(ctx, ink);
    graphics_context_set_stroke_width(ctx, 2);
    int16_t tx = (int16_t)(mx + med_r + 6);
    graphics_draw_line(ctx, GPoint(tx, cy - 18), GPoint(tx + 6, cy - 10));
    graphics_draw_line(ctx, GPoint(tx + 6, cy - 10), GPoint(tx + 6, cy + 10));
    graphics_draw_line(ctx, GPoint(tx + 6, cy + 10), GPoint(tx, cy + 18));
    if (p > 40) {
      graphics_draw_line(ctx, GPoint(tx + 12, cy - 10), GPoint(tx + 15, cy));
      graphics_draw_line(ctx, GPoint(tx + 15, cy), GPoint(tx + 12, cy + 10));
    }

    graphics_context_set_fill_color(ctx, GColorWhite);
    graphics_fill_circle(ctx, GPoint(mx, cy), med_r);
    graphics_context_set_stroke_color(ctx, GColorBlack);
    graphics_context_set_stroke_width(ctx, 2);
    graphics_draw_circle(ctx, GPoint(mx, cy), med_r);

    draw_slot_visual(ctx, s_launch_slot, s_launch_icon, mx, cy, icon_r,
                     GColorBlack, GColorWhite, th->accent, 100);

    graphics_context_set_text_color(ctx, ink);
    graphics_draw_text(ctx, s_launch_name, fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                       GRect(12, cy + 54, w - 24, 30),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    return;
  }

  // Beat 4 (27..46): Big right-to-left SWOOSH with drawn motion lines & wind arcs!
  int16_t sp = (int16_t)(((s_launch_tick - 27) * 100) / (LAUNCH_TICKS - 27));
  if (sp > 100) sp = 100;
  int16_t se = ease_in_pct(sp);
  int16_t mx = lerp16((int16_t)(cx + 16), -54, se);
  int16_t my = lerp16(cy, (int16_t)(cy - 12), ease_out_pct(sp));

  // 5 staggered horizontal hand-drawn speed ribbons streaming across the wake
  static const int16_t k_dy[5] = { -32, -16, 0, 16, 28 };
  static const int16_t k_len[5] = { 56, 86, 108, 76, 48 };
  static const uint8_t k_sw[5] = { 2, 2, 3, 2, 2 };
  for (int i = 0; i < 5; i++) {
    int16_t ly = (int16_t)(my + k_dy[i]);
    int16_t tail_x0 = (int16_t)(mx + 26 + ((i & 1) ? 8 : 0));
    int16_t grow = (int16_t)((k_len[i] * ease_out_pct(sp)) / 100);
    int16_t tail_x1 = (int16_t)(tail_x0 + grow);
    if (tail_x0 < w && tail_x1 > 0) {
      int16_t cx0 = (tail_x0 < 4) ? 4 : tail_x0;
      int16_t cx1 = (tail_x1 > w - 4) ? (int16_t)(w - 4) : tail_x1;
      if (cx1 > cx0) {
        graphics_context_set_stroke_color(ctx, ink);
        graphics_context_set_stroke_width(ctx, k_sw[i]);
        graphics_draw_line(ctx, GPoint(cx0, ly), GPoint(cx1, ly));
      }
      // Small comic trailing dash + dot behind the main ribbon
      int16_t dx0 = (int16_t)(tail_x1 + 8);
      int16_t dx1 = (int16_t)(dx0 + 14);
      if (dx0 > 0 && dx1 < w - 4) {
        graphics_context_set_stroke_width(ctx, 2);
        graphics_draw_line(ctx, GPoint(dx0, ly), GPoint(dx1, ly));
      }
      int16_t dot_x = (int16_t)(dx1 + 7);
      if (dot_x > 2 && dot_x < w - 2) {
        graphics_context_set_fill_color(ctx, ink);
        graphics_fill_circle(ctx, GPoint(dot_x, ly), 2);
      }
    }
  }

  // 2 sweeping curved wind-curl arcs above and below the swoosh trail
  int16_t arc_x0 = (int16_t)(mx + 44);
  int16_t arc_x1 = (int16_t)(arc_x0 + 88);
  if (arc_x0 < w) {
    draw_swoosh_arc(ctx, arc_x0, (int16_t)(my - 28),
                    (int16_t)(arc_x1 > w - 4 ? w - 4 : arc_x1), (int16_t)(my - 38),
                    -10, ink);
    draw_swoosh_arc(ctx, (int16_t)(arc_x0 + 6), (int16_t)(my + 28),
                    (int16_t)(arc_x1 + 4 > w - 4 ? w - 4 : arc_x1 + 4), (int16_t)(my + 36),
                    10, ink);
  }

  // 3 staggered sparkle stars popping & shrinking in the swoosh wake
  int16_t sk_x0 = (int16_t)(mx + 64);
  int16_t sk_arm = (sp < 50) ? 4 : (sp < 80 ? 3 : 2);
  if (sk_x0 > 8 && sk_x0 < w - 8) {
    draw_sparkle(ctx, sk_x0, (int16_t)(my - 22), sk_arm, ink);
  }
  if (sk_x0 + 38 > 8 && sk_x0 + 38 < w - 8) {
    draw_sparkle(ctx, (int16_t)(sk_x0 + 38), (int16_t)(my + 20), (int16_t)(sk_arm > 1 ? sk_arm - 1 : 1), ink);
  }
  if (sk_x0 + 66 > 8 && sk_x0 + 66 < w - 8 && sp > 25) {
    draw_sparkle(ctx, (int16_t)(sk_x0 + 66), (int16_t)(my - 6), 2, ink);
  }

  // Swooshing white medallion + hero icon
  if (mx > -48) {
    graphics_context_set_fill_color(ctx, GColorWhite);
    graphics_fill_circle(ctx, GPoint(mx, my), 39);
    graphics_context_set_stroke_color(ctx, GColorBlack);
    graphics_context_set_stroke_width(ctx, 2);
    graphics_draw_circle(ctx, GPoint(mx, my), 39);
    draw_slot_visual(ctx, s_launch_slot, s_launch_icon, mx, my, 29,
                     GColorBlack, GColorWhite, th->accent, 100);
  }

  // Crisp locked app name + sharp right-to-left swoosh underline + stepping dots
  graphics_context_set_text_color(ctx, ink);
  graphics_draw_text(ctx, s_launch_name, fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                     GRect(12, cy + 54, w - 24, 30),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

  int16_t ul_p = ease_out_pct((int16_t)(((s_launch_tick - 27) * 100) / 11));
  int16_t ul_max = (int16_t)(w - 56);
  int16_t ul_w = (int16_t)((ul_max * ul_p) / 100);
  int16_t ul_right = (int16_t)(w - 28);
  if (ul_w > 0) {
    graphics_context_set_fill_color(ctx, ink);
    graphics_fill_rect(ctx, GRect((int16_t)(ul_right - ul_w), cy + 86, ul_w, 3), 1, GCornersAll);
  }

  uint8_t step = (uint8_t)((s_launch_tick / 5) % 4);
  const char *sub = (step == 0) ? "Launching" : (step == 1) ? "Launching." :
                    (step == 2) ? "Launching.." : "Launching...";
  graphics_draw_text(ctx, sub, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(12, cy + 94, w - 24, 18),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
}

static void draw_error(GContext *ctx, GRect b) {
  const LaunchpadTheme *th = &store_get()->theme;
  draw_grid(ctx, b);
  int16_t pad_x = (b.size.w <= 150) ? 8 : PBL_IF_ROUND_ELSE(22, 16);
  int16_t card_h = (b.size.h <= 170) ? 94 : 102;
  GRect card = GRect(pad_x, b.size.h / 2 - card_h / 2, b.size.w - pad_x * 2, card_h);
  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_fill_rect(ctx, card, 8, GCornersAll);
  graphics_context_set_stroke_color(ctx, th->accent);
  graphics_context_set_stroke_width(ctx, 3);
  graphics_draw_round_rect(ctx, card, 8);
  graphics_context_set_text_color(ctx, th->accent);
  graphics_draw_text(ctx, "RxDev Core Needed",
                     fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(card.origin.x + 6, card.origin.y + 8, card.size.w - 12, 18),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
  graphics_context_set_text_color(ctx, th->fg);
  graphics_draw_text(ctx, s_error_msg[0] ? s_error_msg : "Open RxDev Core",
                     fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(card.origin.x + 6, card.origin.y + 28, card.size.w - 12, 40),
                     GTextOverflowModeWordWrap, GTextAlignmentCenter, NULL);
  graphics_context_set_text_color(ctx, th->muted);
  graphics_draw_text(ctx, "Press button to retry",
                     fonts_get_system_font(FONT_KEY_GOTHIC_14),
                     GRect(card.origin.x + 6, card.origin.y + card_h - 24, card.size.w - 12, 18),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
}

static void layer_update_proc(Layer *layer, GContext *ctx) {
  GRect b = layer_get_bounds(layer);
  if (s_mode == ModeLaunching) {
    draw_launching(ctx, b);
  } else if (s_mode == ModeError) {
    draw_error(ctx, b);
  } else {
    draw_grid(ctx, b);
  }
}

static void up_click(ClickRecognizerRef rec, void *ctx) {
  (void)rec; (void)ctx;
  select_row_slot(0, -1);
}

static void select_click(ClickRecognizerRef rec, void *ctx) {
  (void)rec; (void)ctx;
  select_row_slot(1, -1);
}

static void down_click(ClickRecognizerRef rec, void *ctx) {
  (void)rec; (void)ctx;
  select_row_slot(2, -1);
}

static void back_click(ClickRecognizerRef rec, void *ctx) {
  (void)rec; (void)ctx;
  stop_idle_timer();
  stop_launch_timer();
  stop_anim_timer();
  window_stack_pop_all(true);
}

static void click_config(void *ctx) {
  (void)ctx;
  window_single_click_subscribe(BUTTON_ID_UP, up_click);
  window_single_click_subscribe(BUTTON_ID_SELECT, select_click);
  window_single_click_subscribe(BUTTON_ID_DOWN, down_click);
  window_single_click_subscribe(BUTTON_ID_BACK, back_click);
}

#pragma GCC diagnostic push
#pragma GCC diagnostic ignored "-Wexpansion-to-defined"
#if PBL_API_EXISTS(touch_service_subscribe)
#define LP_HAS_TOUCH 1
#else
#define LP_HAS_TOUCH 0
#endif
#pragma GCC diagnostic pop

#if LP_HAS_TOUCH
static void touch_handler(const TouchEvent *ev, void *ctx) {
  (void)ctx;
  if (!ev || ev->type != TouchEvent_Liftoff || !s_layer) return;
  GRect b = layer_get_bounds(s_layer);
  int16_t row_h = (int16_t)(b.size.h / 3);
  uint8_t row = (ev->y < row_h) ? 0 : (ev->y < row_h * 2 ? 1 : 2);
  uint8_t cnt = store_row_count(row);
  if (cnt == 0) {
    select_row_slot(row, -1);
    return;
  }
  int16_t lpad = round_row_left_pad(b.size.w, row);
  int16_t rpad = round_row_right_pad(b.size.w, row);
#ifdef PBL_ROUND
  int16_t span_w = (int16_t)(b.size.w - lpad - rpad - 4);
#else
  int16_t span_w = (int16_t)(b.size.w - RAIL_W - 6 - lpad - rpad);
#endif
  int8_t best = 0;
  int16_t best_d = 9999;
  for (uint8_t nth = 0; nth < cnt; nth++) {
    int16_t dx = (int16_t)(ev->x - slot_center_x_ex(nth, cnt, lpad, span_w));
    if (dx < 0) dx = -dx;
    if (dx < best_d) {
      best_d = dx;
      best = (int8_t)nth;
    }
  }
  select_row_slot(row, best);
}
#endif

static void on_config_updated(void) {
  if (s_win) {
    window_set_background_color(s_win, store_get()->theme.bg);
  }
  if (s_layer) layer_mark_dirty(s_layer);
}

static void on_launch_result(bool ok, const char *msg) {
  if (ok) return;
  strncpy(s_error_msg, (msg && msg[0]) ? msg : "Launch failed", sizeof(s_error_msg) - 1);
  s_error_msg[sizeof(s_error_msg) - 1] = '\0';
  s_mode = ModeError;
  s_launch_tick = 0;
  s_launch_sent = false;
  s_wait_after_launch = 0;
  reset_idle_timer();
  vibes_long_pulse();
  if (s_layer) layer_mark_dirty(s_layer);
}

static void win_load(Window *w) {
  Layer *root = window_get_root_layer(w);
  s_layer = layer_create(layer_get_bounds(root));
  layer_set_update_proc(s_layer, layer_update_proc);
  layer_add_child(root, s_layer);
  s_intro_tick = 0;
  reset_idle_timer();
  kick_anim();
#if LP_HAS_TOUCH
  touch_service_subscribe(touch_handler, NULL);
#endif
}

static void win_unload(Window *w) {
  (void)w;
  stop_idle_timer();
  stop_launch_timer();
  stop_anim_timer();
#if LP_HAS_TOUCH
  touch_service_unsubscribe();
#endif
  if (s_layer) {
    layer_destroy(s_layer);
    s_layer = NULL;
  }
}

static void init(void) {
  store_init();
  comm_init();
  comm_set_callbacks(on_config_updated, on_launch_result);

  s_win = window_create();
  window_set_background_color(s_win, store_get()->theme.bg);
  window_set_click_config_provider(s_win, click_config);
  window_set_window_handlers(s_win, (WindowHandlers){
    .load = win_load,
    .unload = win_unload,
  });
  window_stack_push(s_win, false);
  comm_send_init();
}

static void deinit(void) {
  stop_idle_timer();
  stop_launch_timer();
  stop_anim_timer();
  comm_deinit();
  if (s_win) {
    window_destroy(s_win);
    s_win = NULL;
  }
}

int main(void) {
  init();
  app_event_loop();
  deinit();
  return 0;
}
