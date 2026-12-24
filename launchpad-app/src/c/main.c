#include <pebble.h>
#include <stdio.h>
#include <string.h>
#include "comm.h"
#include "icons.h"
#include "protocol.h"
#include "store.h"

#define ANIM_MS        20  // 50 Hz silky crisp animations
#define RAIL_W         10
#define INTRO_TICKS    14  // ~280ms staggered 3-row entrance wake-up
#define POP_TICKS      9   // ~180ms dot-blink -> spring overshoot -> settle
#define MICRO_TICKS    14  // ~280ms staggered doodle micro-pop
#define LAUNCH_TICKS   26  // ~520ms 3-beat wipe + hero pop + rocket lift-off
#define LAUNCH_WAIT_TO 140 // ~2.8s safety fallback if phone doesn't switch app

typedef enum {
  ModeGrid = 0,
  ModeLaunching,
  ModeError,
} AppMode;

static Window *s_win = NULL;
static Layer *s_layer = NULL;
static AppTimer *s_anim_timer = NULL;
static AppTimer *s_launch_timer = NULL;

static AppMode s_mode = ModeGrid;
static int8_t s_sel_row = -1;       // -1 = idle, 0=UP, 1=SELECT, 2=DOWN
static uint8_t s_sel_nth = 0;       // index among active slots in s_sel_row
static int8_t s_launch_slot = -1;   // actual 0..8 slot being launched
static uint8_t s_launch_icon = 0;
static char s_launch_name[MAX_NAME_BYTES + 1];
static char s_error_msg[36];

static uint8_t s_intro_tick = 0;
static uint8_t s_pop_tick = POP_TICKS;
static uint8_t s_micro_tick = MICRO_TICKS;
static int16_t s_name_slide = 0;      // 100 -> 0 crisp slide-in from right rail
static int16_t s_rail_y = -1;         // sliding persistent right-rail anchor center Y
static uint16_t s_countdown_ms = 0;   // 0..LAUNCH_DELAY_MS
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

static int16_t lerp16(int16_t a, int16_t b, int16_t pct) {
  return (int16_t)(a + ((int32_t)(b - a) * pct) / 100);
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

static void kick_anim(void);

static int16_t slot_center_x(uint8_t active_idx, uint8_t active_count, int16_t usable_w) {
  if (active_count <= 1) return (int16_t)(usable_w / 2);
  if (active_count == 2) {
    return (active_idx == 0) ? (int16_t)((usable_w * 32) / 100) : (int16_t)((usable_w * 68) / 100);
  }
  return (int16_t)(((active_idx * 2 + 1) * usable_w) / 6);
}

static void row_bounds(int16_t full_h, uint8_t row, int16_t *out_y0, int16_t *out_h) {
  int16_t base_h = (int16_t)(full_h / 3);
  int16_t rem = (int16_t)(full_h - base_h * 3);
  int16_t y0 = (int16_t)(row * base_h + (row < rem ? row : rem));
  int16_t h = (int16_t)(base_h + (row < rem ? 1 : 0));
  if (out_y0) *out_y0 = y0;
  if (out_h) *out_h = h;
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
    s_launch_origin_y = (int16_t)(ry + rh / 2 - 7);
  }

  s_mode = ModeLaunching;
  s_launch_tick = 0;
  s_wait_after_launch = 0;
  s_countdown_ms = LAUNCH_DELAY_MS;
  vibes_double_pulse();

  // Transmit launch command immediately so BLE latency overlaps with our 3-beat animation!
  comm_send_launch_slot((uint8_t)slot_idx);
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
      int16_t target_y = (int16_t)(ry + rh / 2);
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
    if (s_launch_timer && s_countdown_ms < LAUNCH_DELAY_MS) {
      s_countdown_ms = (uint16_t)(s_countdown_ms + ANIM_MS);
      if (s_countdown_ms > LAUNCH_DELAY_MS) s_countdown_ms = LAUNCH_DELAY_MS;
      keep = true;
    }
  } else if (s_mode == ModeLaunching) {
    if (s_launch_tick < LAUNCH_TICKS) {
      s_launch_tick++;
      keep = true;
    } else {
      s_wait_after_launch++;
      if (s_wait_after_launch >= LAUNCH_WAIT_TO) {
        s_mode = ModeGrid;
        s_sel_row = -1;
        s_launch_tick = 0;
        s_wait_after_launch = 0;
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
  s_intro_tick = INTRO_TICKS;

  if (s_mode != ModeGrid) {
    s_mode = ModeGrid;
    s_launch_tick = 0;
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
  s_launch_timer = app_timer_register(LAUNCH_DELAY_MS, launch_timer_cb, NULL);
  kick_anim();
}

static void draw_grid(GContext *ctx, GRect b) {
  const LaunchpadState *st = store_get();
  const LaunchpadTheme *th = &st->theme;
  int16_t w = b.size.w;
  int16_t h = b.size.h;
  int16_t rail_x = (int16_t)(w - RAIL_W);
  int16_t usable_w = (int16_t)(rail_x - 6);

  // Clean high-contrast system-theme background
  graphics_context_set_fill_color(ctx, th->bg);
  graphics_fill_rect(ctx, b, 0, GCornerNone);

  // Persistent right-side accent rail
  graphics_context_set_fill_color(ctx, th->accent);
  graphics_fill_rect(ctx, GRect(rail_x, 0, RAIL_W, h), 0, GCornerNone);

  // Row divider hairlines + up to 3 cute button-aligned icons per row
  for (uint8_t row = 0; row < 3; row++) {
    int16_t ry = 0, rh = 0;
    row_bounds(h, row, &ry, &rh);

    // Subtle crisp divider below rows 0 & 1
    if (row < 2) {
      graphics_context_set_stroke_color(ctx, th->muted);
      graphics_context_set_stroke_width(ctx, 1);
      graphics_draw_line(ctx, GPoint(8, (int16_t)(ry + rh - 1)),
                         GPoint((int16_t)(rail_x - 8), (int16_t)(ry + rh - 1)));
    }

    // Subtle button alignment notch on right rail
    int16_t mid_y = (int16_t)(ry + rh / 2);
    bool row_active = (s_sel_row == (int8_t)row);
    if (!row_active) {
      graphics_context_set_fill_color(ctx, th->accent_fg);
      graphics_fill_rect(ctx, GRect(rail_x + 3, mid_y - 4, 4, 8), 2, GCornersAll);
    }

    // Staggered intro wake-up curve per row (Rule 7 & 9)
    int16_t row_intro = (int16_t)(s_intro_tick - row * 2);
    int16_t intro_r_pct = 100;
    if (row_intro < 0) {
      intro_r_pct = 0;
    } else if (row_intro < 3) {
      intro_r_pct = (int16_t)(25 + row_intro * 25);
    } else if (row_intro < 6) {
      intro_r_pct = 112; // springy +12% wake-up pop!
    } else if (row_intro < 8) {
      intro_r_pct = 100;
    }

    int16_t wiggle_dx = 0;
    if (s_empty_wiggle_row == (int8_t)row && s_empty_wiggle_tick > 0) {
      wiggle_dx = (s_empty_wiggle_tick & 1) ? -5 : 5;
    }

    uint8_t active_cnt = store_row_count(row);
    if (active_cnt == 0) {
      int16_t px = (int16_t)(usable_w / 2 + wiggle_dx);
      graphics_context_set_stroke_color(ctx, th->muted);
      graphics_context_set_stroke_width(ctx, 1);
      graphics_draw_round_rect(ctx, GRect(px - 22, mid_y - 12, 44, 24), 6);
      graphics_context_set_text_color(ctx, th->muted);
      graphics_draw_text(ctx, "Empty", fonts_get_system_font(FONT_KEY_GOTHIC_14),
                         GRect(px - 24, mid_y - 9, 48, 18),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
      continue;
    }

    int16_t icon_cy = row_active ? (int16_t)(ry + rh / 2 - 7) : mid_y;
    for (uint8_t nth = 0; nth < active_cnt; nth++) {
      int8_t slot_idx = store_row_nth_slot(row, nth);
      if (slot_idx < 0) continue;
      const LaunchpadSlot *slot = &st->slots[slot_idx];
      int16_t ix = (int16_t)(slot_center_x(nth, active_cnt, usable_w) + wiggle_dx);
      bool is_sel = (row_active && s_sel_nth == nth);

      if (intro_r_pct == 0) continue;

      if (is_sel) {
        // Geometric dot anticipation -> spring overshoot (+18%) -> settled hero r=16
        int16_t r = 16;
        uint8_t mp = 0;
        if (s_pop_tick <= 1) {
          r = 5; // playful dot blink!
        } else if (s_pop_tick <= 4) {
          r = 19; // +18% mechanical spring overshoot
        } else if (s_pop_tick <= 6) {
          r = 15; // tiny rebound
        } else {
          r = 16;
        }
        if (s_micro_tick >= 4) {
          int16_t mp_i = (int16_t)(((s_micro_tick - 4) * 100) / (MICRO_TICKS - 4));
          mp = (mp_i > 100) ? 100 : (uint8_t)mp_i;
        }

        // Bold high-contrast selection tile behind active icon
        int16_t box_r = (int16_t)(r + 6);
        GRect sel_box = GRect(ix - box_r, icon_cy - box_r, box_r * 2, box_r * 2);
        graphics_context_set_fill_color(ctx, th->accent);
        graphics_fill_rect(ctx, sel_box, 8, GCornersAll);
        graphics_context_set_stroke_color(ctx, th->fg);
        graphics_context_set_stroke_width(ctx, 2);
        graphics_draw_round_rect(ctx, sel_box, 8);

        launchpad_draw_icon(ctx, slot->icon_id, ix, icon_cy, r,
                            th->fg, th->bg, th->accent_fg, mp);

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

        // Crisp app name sliding cleanly in from the right rail + 500ms launch progress fuse bar
        int16_t slide_dx = (int16_t)((ease_out_pct(s_name_slide) * 28) / 100);
        int16_t label_y = (int16_t)(ry + rh - 21);
        graphics_context_set_text_color(ctx, th->fg);
        graphics_draw_text(ctx, slot->name, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                           GRect(8 + slide_dx, label_y, usable_w - 8, 17),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

        // Solid hard-edged 500ms auto-launch fuse bar across bottom of active row
        int16_t bar_max_w = (int16_t)(rail_x - 16);
        int16_t bar_w = (int16_t)(((int32_t)s_countdown_ms * bar_max_w) / LAUNCH_DELAY_MS);
        if (bar_w > bar_max_w) bar_w = bar_max_w;
        int16_t bar_y = (int16_t)(ry + rh - 4);
        graphics_context_set_fill_color(ctx, th->muted);
        graphics_fill_rect(ctx, GRect(8, bar_y, bar_max_w, 3), 0, GCornerNone);
        if (bar_w > 0) {
          graphics_context_set_fill_color(ctx, th->accent);
          graphics_fill_rect(ctx, GRect(8, bar_y, bar_w, 3), 0, GCornerNone);
        }
      } else {
        int16_t r = (int16_t)((12 * intro_r_pct) / 100);
        launchpad_draw_icon(ctx, slot->icon_id, ix, icon_cy, r,
                            th->fg, th->bg, th->accent, 0);
      }
    }
  }

  // Sliding persistent accent anchor notch on right rail for active row
  if (s_sel_row >= 0) {
    int16_t ny = (s_rail_y >= 0) ? s_rail_y : (h / 2);
    GRect notch = GRect(rail_x - 6, ny - 14, 16, 28);
    graphics_context_set_fill_color(ctx, th->accent);
    graphics_fill_rect(ctx, notch, 5, GCornersLeft);
    graphics_context_set_fill_color(ctx, th->accent_fg);
    graphics_fill_rect(ctx, GRect(rail_x, ny - 7, 5, 14), 2, GCornersAll);
  }
}

static void draw_launching(GContext *ctx, GRect b) {
  const LaunchpadTheme *th = &store_get()->theme;
  int16_t w = b.size.w;
  int16_t h = b.size.h;
  int16_t cx = (int16_t)(w / 2);
  int16_t cy = (int16_t)(h / 2 - 12);

  if (s_launch_tick <= 6) {
    // Beat 1: Hard-edged persistent right accent rail wipes left across entire screen!
    draw_grid(ctx, b);
    int16_t p = (int16_t)((s_launch_tick * 100) / 6);
    int16_t e = ease_out_pct(p);
    int16_t wipe_x = lerp16((int16_t)(w - RAIL_W), 0, e);
    graphics_context_set_fill_color(ctx, th->accent);
    graphics_fill_rect(ctx, GRect(wipe_x, 0, (int16_t)(w - wipe_x), h), 0, GCornerNone);

    // Selected icon zooms to center and shrinks into a crisp geometric dot seed
    int16_t ix = lerp16(s_launch_origin_x, cx, e);
    int16_t iy = lerp16(s_launch_origin_y, cy, e);
    int16_t r = lerp16(18, 4, e);
    launchpad_draw_icon(ctx, s_launch_icon, ix, iy, r,
                        th->accent_fg, th->accent, th->accent_fg, 0);
    return;
  }

  // Full solid accent backdrop (zero fade!)
  graphics_context_set_fill_color(ctx, th->accent);
  graphics_fill_rect(ctx, b, 0, GCornerNone);

  if (s_launch_tick <= 15) {
    // Beat 2: Dot bursts into HUGE hero icon with spring overshoot + 8 radial burst rays!
    int16_t p = (int16_t)(((s_launch_tick - 7) * 100) / 8);
    int16_t e = ease_out_pct(p);
    int16_t r = lerp16(6, 36, e);
    if (s_launch_tick >= 12) r = 32; // snap back from +4px overshoot

    int16_t r0 = 38;
    int16_t r1 = (int16_t)(42 + (p * 18) / 100);
    graphics_context_set_stroke_color(ctx, th->accent_fg);
    graphics_context_set_stroke_width(ctx, 2);
    for (int i = 0; i < 8; i++) {
      int32_t a = (TRIG_MAX_ANGLE * i) / 8;
      int16_t x0 = (int16_t)(cx + (cos_lookup(a) * r0) / TRIG_MAX_RATIO);
      int16_t y0 = (int16_t)(cy + (sin_lookup(a) * r0) / TRIG_MAX_RATIO);
      int16_t x1 = (int16_t)(cx + (cos_lookup(a) * r1) / TRIG_MAX_RATIO);
      int16_t y1 = (int16_t)(cy + (sin_lookup(a) * r1) / TRIG_MAX_RATIO);
      graphics_draw_line(ctx, GPoint(x0, y0), GPoint(x1, y1));
    }

    uint8_t mp = (uint8_t)((p > 100) ? 100 : p);
    launchpad_draw_icon(ctx, s_launch_icon, cx, cy, r,
                        th->accent_fg, th->accent, th->accent_fg, mp);
  } else {
    // Beat 3: Playful rocket-style lift-off upward with 3 trailing speed streaks!
    int16_t p = (int16_t)(((s_launch_tick - 16) * 100) / (LAUNCH_TICKS - 16));
    if (p > 100) p = 100;
    int16_t e = ease_out_pct(p);
    int16_t lift = (int16_t)((e * 28) / 100);
    int16_t iy = (int16_t)(cy - lift);

    // 3 crisp trailing speed streaks below hero icon
    graphics_context_set_stroke_color(ctx, th->accent_fg);
    graphics_context_set_stroke_width(ctx, 2);
    graphics_draw_line(ctx, GPoint(cx - 20, iy + 32), GPoint(cx - 20, iy + 48));
    graphics_draw_line(ctx, GPoint(cx,      iy + 36), GPoint(cx,      iy + 58));
    graphics_draw_line(ctx, GPoint(cx + 20, iy + 32), GPoint(cx + 20, iy + 48));

    launchpad_draw_icon(ctx, s_launch_icon, cx, iy, 32,
                        th->accent_fg, th->accent, th->accent_fg, 100);
  }

  // Crisp app name below hero icon
  graphics_context_set_text_color(ctx, th->accent_fg);
  graphics_draw_text(ctx, s_launch_name, fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                     GRect(12, cy + 46, w - 24, 30),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
  graphics_draw_text(ctx, "Launching...", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(12, cy + 78, w - 24, 18),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
}

static void draw_error(GContext *ctx, GRect b) {
  const LaunchpadTheme *th = &store_get()->theme;
  draw_grid(ctx, b);
  GRect card = GRect(18, b.size.h / 2 - 42, b.size.w - 36, 84);
  graphics_context_set_fill_color(ctx, th->bg);
  graphics_fill_rect(ctx, card, 8, GCornersAll);
  graphics_context_set_stroke_color(ctx, th->accent);
  graphics_context_set_stroke_width(ctx, 3);
  graphics_draw_round_rect(ctx, card, 8);
  graphics_context_set_text_color(ctx, th->fg);
  graphics_draw_text(ctx, s_error_msg[0] ? s_error_msg : "Open RxDev Core",
                     fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                     GRect(card.origin.x + 8, card.origin.y + 14, card.size.w - 16, 42),
                     GTextOverflowModeWordWrap, GTextAlignmentCenter, NULL);
  graphics_context_set_text_color(ctx, th->muted);
  graphics_draw_text(ctx, "Press button to retry",
                     fonts_get_system_font(FONT_KEY_GOTHIC_14),
                     GRect(card.origin.x + 8, card.origin.y + 56, card.size.w - 16, 18),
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

#ifdef PBL_PLATFORM_EMERY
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
  int16_t usable_w = (int16_t)(b.size.w - RAIL_W - 6);
  int8_t best = 0;
  int16_t best_d = 9999;
  for (uint8_t nth = 0; nth < cnt; nth++) {
    int16_t dx = (int16_t)(ev->x - slot_center_x(nth, cnt, usable_w));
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
  s_wait_after_launch = 0;
  vibes_long_pulse();
  if (s_layer) layer_mark_dirty(s_layer);
}

static void win_load(Window *w) {
  Layer *root = window_get_root_layer(w);
  s_layer = layer_create(layer_get_bounds(root));
  layer_set_update_proc(s_layer, layer_update_proc);
  layer_add_child(root, s_layer);
  s_intro_tick = 0;
  kick_anim();
#ifdef PBL_PLATFORM_EMERY
  touch_service_subscribe(touch_handler, NULL);
#endif
}

static void win_unload(Window *w) {
  (void)w;
  stop_launch_timer();
  stop_anim_timer();
#ifdef PBL_PLATFORM_EMERY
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
