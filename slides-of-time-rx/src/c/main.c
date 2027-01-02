#include <pebble.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include "config.h"
#include "glyphs.h"
#include "highlight.h"
#include "rows.h"

#define MAX_TAPE_STEPS 20
#define MAX_TAPE_LEN   (MAX_TAPE_STEPS + 5)

#if PBL_API_EXISTS(touch_service_subscribe)
#define SOT_HAS_TOUCH 1
#else
#define SOT_HAS_TOUCH 0
#endif

#define SOT_HOLD_THRESHOLD_MS   450
#define SOT_HOLD_MOVE_TOL_PX    50

typedef struct {
  bool animating;
  int8_t dir;              // +1 = slide down, -1 = slide up
  uint8_t steps;           // 8..12 normal/short/scramble/splash, 14..20 long
  char tape[MAX_TAPE_LEN]; // continuous Enigma strip of 5 + steps glyphs
  uint32_t start_ms;       // relative start offset
  uint32_t duration_ms;    // steps * animationspeed
  int16_t progress;        // eased 0..1000
} ColAnim;

static Window *s_window = NULL;
static Layer *s_layer = NULL;

static SotConfig s_cfg;
static SotRuntimeCache s_cache;

static bool s_bt_connected = true;
static uint8_t s_bat_pct = 100;
static bool s_charging = false;

static SotRowContent s_cur_rows[5];
static SotRowContent s_target_rows[5];
static SotRowContent s_from_rows[5];

static ColAnim s_col_anim[4];
static Animation *s_slide_anim = NULL;
static uint32_t s_master_dur_ms = 0;

static bool s_showing_splash = false;
static bool s_splash_from_tap = false;
static bool s_showing_hints = false;
static bool s_scrambled = false;
static bool s_pending_mode_timer = false;
static AppTimer *s_mode_timer = NULL;
static bool s_tap_cooldown = false;
static AppTimer *s_tap_cooldown_timer = NULL;
static bool s_is_focused = true;
static int s_last_hour = -1;
static uint32_t s_seed = 1337;
static int16_t s_last_weather_min = -999;
static int16_t s_last_hearts_min = -999;
static int16_t s_last_rxcore_min = -999;
static AppTimer *s_rxcore_init_timer = NULL;

#if SOT_HAS_TOUCH
static bool s_touch_down = false;
static bool s_hold_triggered = false;
static int16_t s_touch_start_x = 0;
static int16_t s_touch_start_y = 0;
static AppTimer *s_hold_timer = NULL;
#endif

static void mode_timer_cb(void *ctx);
static void tap_cooldown_cb(void *ctx);
static void trigger_update(bool is_startup, bool is_tap, bool force_all_cols,
                           bool scramble_all, uint8_t min_steps, uint8_t max_steps);

static uint32_t next_rand(void) {
  s_seed = s_seed * 1664525UL + 1013904223UL;
  return (s_seed >> 16) & 0x7FFF;
}

static char rand_digit(void) {
  return (char)('0' + (next_rand() % 10));
}

static int16_t apply_easing(int16_t t, uint8_t type) {
  if (t <= 0) return 0;
  if (t >= 1000) return 1000;
  switch (type) {
    case ANIM_LINEAR:
      return t;
    case ANIM_EASE_IN:
      return (int16_t)(((int32_t)t * t) / 1000);
    case ANIM_EASE_OUT: {
      int32_t inv = 1000 - t;
      return (int16_t)(1000 - (inv * inv) / 1000);
    }
    case ANIM_EASE_IN_OUT:
    default:
      if (t < 500) {
        return (int16_t)((2 * (int32_t)t * t) / 1000);
      } else {
        int32_t inv = 1000 - t;
        return (int16_t)(1000 - (2 * inv * inv) / 1000);
      }
  }
}

static void schedule_mode_end(uint32_t ms) {
  if (s_mode_timer) {
    app_timer_cancel(s_mode_timer);
    s_mode_timer = NULL;
  }
  s_mode_timer = app_timer_register(ms, mode_timer_cb, NULL);
}

static void cancel_mode_timer(void) {
  if (s_mode_timer) {
    app_timer_cancel(s_mode_timer);
    s_mode_timer = NULL;
  }
  s_pending_mode_timer = false;
}

static void tap_cooldown_cb(void *ctx) {
  (void)ctx;
  s_tap_cooldown_timer = NULL;
  s_tap_cooldown = false;
}

static void start_tap_cooldown(uint32_t ms) {
  if (s_tap_cooldown_timer) {
    app_timer_cancel(s_tap_cooldown_timer);
    s_tap_cooldown_timer = NULL;
  }
  s_tap_cooldown = true;
  s_tap_cooldown_timer = app_timer_register(ms, tap_cooldown_cb, NULL);
}

static void cancel_tap_cooldown(void) {
  if (s_tap_cooldown_timer) {
    app_timer_cancel(s_tap_cooldown_timer);
    s_tap_cooldown_timer = NULL;
  }
  s_tap_cooldown = false;
}

static void compute_target_grid(const struct tm *t, time_t now_utc,
                                const SotRowContent *prev_rows,
                                bool force_all_cols, bool scramble_all,
                                SotRowContent out[5]) {
  s_seed ^= (uint32_t)(now_utc * 2654435761UL) ^ (uint32_t)rand();

  if (scramble_all) {
    for (int r = 0; r < 5; r++) {
      memset(&out[r], 0, sizeof(out[r]));
      for (int c = 0; c < 4; c++) {
        out[r].chars[c] = rand_digit();
      }
    }
    return;
  }

  if (s_showing_splash) {
    for (int r = 0; r < 5; r++) {
      sot_compute_splash_row(&s_cfg, r, next_rand(), &out[r]);
    }
    return;
  }

  // First compute all non-ROW_RAND rows
  for (int r = 0; r < 5; r++) {
    if (s_cfg.rows[r] != ROW_RAND) {
      sot_compute_row(&s_cfg, &s_cache, s_cfg.rows[r], r, t, now_utc, s_bat_pct, next_rand(), &out[r]);
    } else {
      memset(&out[r], 0, sizeof(out[r]));
    }
  }

  // Determine which columns actually changed on non-RAND rows
  bool col_changed[4] = { force_all_cols || !prev_rows, force_all_cols || !prev_rows,
                          force_all_cols || !prev_rows, force_all_cols || !prev_rows };
  if (prev_rows && !force_all_cols) {
    for (int c = 0; c < 4; c++) {
      for (int r = 0; r < 5; r++) {
        if (s_cfg.rows[r] != ROW_RAND && out[r].chars[c] != prev_rows[r].chars[c]) {
          col_changed[c] = true;
          break;
        }
      }
    }
  }

  // Populate ROW_RAND rows: randomize only columns that changed; preserve untouched columns!
  for (int r = 0; r < 5; r++) {
    if (s_cfg.rows[r] == ROW_RAND) {
      for (int c = 0; c < 4; c++) {
        if (col_changed[c]) {
          out[r].chars[c] = rand_digit();
        } else {
          out[r].chars[c] = prev_rows[r].chars[c];
        }
      }
    }
  }
}

static void build_col_tape(int c, const SotRowContent from_rows[5], const SotRowContent to_rows[5],
                           uint32_t step_speed_ms, uint8_t min_steps, uint8_t max_steps) {
  ColAnim *ca = &s_col_anim[c];
  ca->animating = true;
  ca->dir = (next_rand() & 1) ? 1 : -1;
  uint8_t span = (max_steps >= min_steps) ? (uint8_t)(max_steps - min_steps + 1) : 1;
  uint8_t steps = (uint8_t)(min_steps + (next_rand() % span));
  if (steps < 6) steps = 6;
  if (steps > MAX_TAPE_STEPS) steps = MAX_TAPE_STEPS;
  ca->steps = steps;
  ca->start_ms = (uint32_t)((next_rand() % 4) * 35); // 0..105ms staggered start
  ca->duration_ms = (uint32_t)ca->steps * step_speed_ms;
  if (ca->duration_ms < 80) ca->duration_ms = 80;
  ca->progress = 0;

  if (ca->dir > 0) {
    // Sliding DOWN: target enters from top, filler in middle, from exits at bottom
    for (int r = 0; r < 5; r++) ca->tape[r] = to_rows[r].chars[c];
    for (int k = 5; k < ca->steps; k++) ca->tape[k] = rand_digit();
    for (int r = 0; r < 5; r++) ca->tape[ca->steps + r] = from_rows[r].chars[c];
  } else {
    // Sliding UP: from exits at top, filler in middle, target enters from bottom
    for (int r = 0; r < 5; r++) ca->tape[r] = from_rows[r].chars[c];
    for (int k = 5; k < ca->steps; k++) ca->tape[k] = rand_digit();
    for (int r = 0; r < 5; r++) ca->tape[ca->steps + r] = to_rows[r].chars[c];
  }
}

static void anim_update(Animation *anim, const AnimationProgress progress) {
  (void)anim;
  uint32_t elapsed_ms = (uint32_t)(((uint64_t)progress * s_master_dur_ms) / ANIMATION_NORMALIZED_MAX);
  for (int c = 0; c < 4; c++) {
    ColAnim *ca = &s_col_anim[c];
    if (!ca->animating) continue;
    if (elapsed_ms <= ca->start_ms) {
      ca->progress = 0;
    } else if (elapsed_ms >= ca->start_ms + ca->duration_ms) {
      ca->progress = 1000;
    } else {
      int16_t raw = (int16_t)(((uint64_t)(elapsed_ms - ca->start_ms) * 1000) / ca->duration_ms);
      ca->progress = apply_easing(raw, s_cfg.animation_type);
    }
  }
  if (s_layer && s_is_focused) {
    layer_mark_dirty(s_layer);
  }
}

static void anim_teardown(Animation *anim) {
  (void)anim;
  s_slide_anim = NULL;
  for (int r = 0; r < 5; r++) {
    s_cur_rows[r] = s_target_rows[r];
  }
  for (int c = 0; c < 4; c++) {
    s_col_anim[c].animating = false;
    s_col_anim[c].progress = 1000;
  }
  if (s_pending_mode_timer && (s_scrambled || s_showing_splash)) {
    s_pending_mode_timer = false;
    uint32_t wait_ms = (s_showing_splash && !s_splash_from_tap) ? 850 : (uint32_t)s_cfg.tapping_timeout;
    if (wait_ms < 100) wait_ms = 100;
    schedule_mode_end(wait_ms);
  }
  if (s_layer && s_is_focused) {
    layer_mark_dirty(s_layer);
  }
}

static const AnimationImplementation s_slide_impl = {
  .update = anim_update,
  .teardown = anim_teardown,
};

static bool is_any_col_animating(void) {
  for (int c = 0; c < 4; c++) {
    if (s_col_anim[c].animating && s_col_anim[c].progress < 1000) return true;
  }
  return false;
}

static void trigger_update(bool is_startup, bool is_tap, bool force_all_cols,
                           bool scramble_all, uint8_t min_steps, uint8_t max_steps) {
  time_t now_utc = time(NULL);
  struct tm *lt = localtime(&now_utc);
  if (!lt) return;

  SotRowContent next_rows[5];
  compute_target_grid(lt, now_utc, s_cur_rows, force_all_cols, scramble_all, next_rows);

  bool col_diff[4] = { false, false, false, false };
  int changed_cols = 0;
  for (int c = 0; c < 4; c++) {
    bool diff = force_all_cols || scramble_all;
    if (!diff) {
      for (int r = 0; r < 5; r++) {
        if (next_rows[r].chars[c] != s_cur_rows[r].chars[c]) {
          diff = true;
          break;
        }
      }
    }
    col_diff[c] = diff;
    if (diff) changed_cols++;
  }

  bool allow_anim = sot_can_animate(&s_cfg, lt, s_bt_connected, s_bat_pct);
  if (allow_anim) {
    switch (s_cfg.animation_threshold) {
      case ANIM_MORE_THAN_1_COL: allow_anim = (changed_cols > 1); break;
      case ANIM_MORE_THAN_2_COLS: allow_anim = (changed_cols > 2); break;
      case ANIM_ALL_COLS: allow_anim = (changed_cols == 4); break;
      case ANIM_STARTUP_ONLY: allow_anim = is_startup; break;
      case ANIM_TAP_ONLY: allow_anim = is_tap; break;
      case ANIM_STARTUP_AND_TAP: allow_anim = (is_startup || is_tap); break;
      default: break;
    }
  }
  if (s_cfg.animation_threshold == ANIM_NONE) allow_anim = false;
  if (scramble_all && s_cfg.animation_threshold != ANIM_NONE) allow_anim = true;

  if (!allow_anim || changed_cols == 0 || !s_is_focused) {
    if (s_slide_anim) {
      animation_unschedule(s_slide_anim);
      s_slide_anim = NULL;
    }
    for (int r = 0; r < 5; r++) {
      s_cur_rows[r] = next_rows[r];
      s_target_rows[r] = next_rows[r];
    }
    for (int c = 0; c < 4; c++) {
      s_col_anim[c].animating = false;
      s_col_anim[c].progress = 1000;
    }
    if (s_pending_mode_timer && (s_scrambled || s_showing_splash)) {
      s_pending_mode_timer = false;
      uint32_t wait_ms = s_showing_splash ? 850 : (uint32_t)s_cfg.tapping_timeout;
      if (wait_ms < 100) wait_ms = 100;
      schedule_mode_end(wait_ms);
    }
    if (s_layer && s_is_focused) layer_mark_dirty(s_layer);
    return;
  }

  if (s_slide_anim) {
    animation_unschedule(s_slide_anim);
    s_slide_anim = NULL;
  }
  for (int r = 0; r < 5; r++) {
    s_from_rows[r] = s_cur_rows[r];
    s_target_rows[r] = next_rows[r];
  }

  uint32_t step_ms = (uint32_t)s_cfg.animation_speed;
  if (step_ms < 50) step_ms = 50;

  s_master_dur_ms = 0;
  for (int c = 0; c < 4; c++) {
    if (col_diff[c]) {
      build_col_tape(c, s_from_rows, s_target_rows, step_ms, min_steps, max_steps);
      uint32_t end_ms = s_col_anim[c].start_ms + s_col_anim[c].duration_ms;
      if (end_ms > s_master_dur_ms) s_master_dur_ms = end_ms;
    } else {
      s_col_anim[c].animating = false;
      s_col_anim[c].progress = 1000;
    }
  }
  if (s_master_dur_ms < 50) s_master_dur_ms = 50;

  s_slide_anim = animation_create();
  if (s_slide_anim) {
    animation_set_duration(s_slide_anim, s_master_dur_ms);
    animation_set_implementation(s_slide_anim, &s_slide_impl);
    animation_schedule(s_slide_anim);
  }
}

static void request_weather_if_due(const struct tm *lt, bool force) {
  if (!sot_has_temp_row(&s_cfg) || !s_bt_connected) return;
  int min_of_day = lt->tm_hour * 60 + lt->tm_min;
  int interval = s_cfg.temp_update_interval > 0 ? s_cfg.temp_update_interval : 30;
  if (!force && s_last_weather_min >= 0 && (min_of_day - s_last_weather_min + 1440) % 1440 < interval) return;
  s_last_weather_min = min_of_day;

  DictionaryIterator *iter = NULL;
  if (app_message_outbox_begin(&iter) == APP_MSG_OK && iter) {
    dict_write_uint8(iter, MESSAGE_KEY_APP_MSG_KEY_TEMPERATURE_VALUE, 1);
    app_message_outbox_send();
  }
}

static void request_hearts_if_due(const struct tm *lt, bool force) {
  if (!sot_has_hearts_row(&s_cfg) || !s_bt_connected) return;
  int min_of_day = lt->tm_hour * 60 + lt->tm_min;
  int interval = s_cfg.hearts_update_interval > 0 ? s_cfg.hearts_update_interval : 30;
  if (!force && s_last_hearts_min >= 0 && (min_of_day - s_last_hearts_min + 1440) % 1440 < interval) return;
  s_last_hearts_min = min_of_day;

  DictionaryIterator *iter = NULL;
  if (app_message_outbox_begin(&iter) == APP_MSG_OK && iter) {
    dict_write_uint8(iter, MESSAGE_KEY_APP_MSG_KEY_HEARTS_VALUE, 1);
    app_message_outbox_send();
  }
}

static void request_rxcore_sync_if_due(const struct tm *lt, bool force) {
  if (!(sot_has_foodvisor_row(&s_cfg) || sot_has_healthlog_row(&s_cfg)) || !s_bt_connected) return;
  int min_of_day = lt->tm_hour * 60 + lt->tm_min;
  if (!force && s_last_rxcore_min >= 0 && (min_of_day - s_last_rxcore_min + 1440) % 1440 < 15) return;

  DictionaryIterator *iter = NULL;
  if (app_message_outbox_begin(&iter) == APP_MSG_OK && iter) {
    dict_write_uint8(iter, MESSAGE_KEY_APP_MSG_KEY_FOODVISOR_KCAL, 1);
    if (app_message_outbox_send() == APP_MSG_OK) {
      s_last_rxcore_min = min_of_day;
    }
  }
}

static void rxcore_init_timer_cb(void *ctx) {
  (void)ctx;
  s_rxcore_init_timer = NULL;
  time_t now = time(NULL);
  struct tm *lt = localtime(&now);
  if (lt) {
    request_rxcore_sync_if_due(lt, true);
  }
}

#if SOT_HAS_TOUCH
static void cancel_hold_timer(void) {
  if (s_hold_timer) {
    app_timer_cancel(s_hold_timer);
    s_hold_timer = NULL;
  }
}

static void hold_timer_cb(void *ctx) {
  (void)ctx;
  s_hold_timer = NULL;
  if (!s_touch_down) return;
  s_hold_triggered = true;
  s_showing_hints = true;
  s_showing_splash = false;
  s_scrambled = false;
  vibes_short_pulse();
  if (s_layer) {
    layer_mark_dirty(s_layer);
  }
  schedule_mode_end(5000);
}

static void touch_handler(const TouchEvent *event, void *context) {
  (void)context;
  if (!event) return;
  switch (event->type) {
    case TouchEvent_Touchdown:
      s_touch_down = true;
      s_hold_triggered = false;
      s_touch_start_x = event->x;
      s_touch_start_y = event->y;
      cancel_hold_timer();
      s_hold_timer = app_timer_register(SOT_HOLD_THRESHOLD_MS, hold_timer_cb, NULL);
      break;
    case TouchEvent_PositionUpdate:
      if (!s_touch_down && !s_hold_triggered) {
        s_touch_down = true;
        s_touch_start_x = event->x;
        s_touch_start_y = event->y;
        cancel_hold_timer();
        s_hold_timer = app_timer_register(SOT_HOLD_THRESHOLD_MS, hold_timer_cb, NULL);
      } else if (s_touch_down && s_hold_timer) {
        int dx = (int)event->x - (int)s_touch_start_x;
        int dy = (int)event->y - (int)s_touch_start_y;
        if (dx < 0) dx = -dx;
        if (dy < 0) dy = -dy;
        if (dx > SOT_HOLD_MOVE_TOL_PX || dy > SOT_HOLD_MOVE_TOL_PX) {
          cancel_hold_timer();
        }
      }
      break;
    case TouchEvent_Liftoff:
    default:
      s_touch_down = false;
      s_hold_triggered = false;
      cancel_hold_timer();
      break;
  }
}
#endif

static void mode_timer_cb(void *ctx) {
  (void)ctx;
  s_mode_timer = NULL;
  s_pending_mode_timer = false;

  bool was_splash = s_showing_splash;
  bool was_scrambled = s_scrambled;
  s_showing_splash = false;
  s_splash_from_tap = false;
  s_showing_hints = false;
  s_scrambled = false;

  if (was_splash || was_scrambled) {
    trigger_update(was_splash, was_scrambled, true, false, 8, 12);
  } else if (s_layer) {
    layer_mark_dirty(s_layer);
  }
}

static int16_t lerp_i16(int16_t a, int16_t b, int16_t t_1000) {
  return (int16_t)(a + ((int32_t)(b - a) * t_1000 + 500) / 1000);
}

static void interp_glyph_size(const SotGlyphSize *a, const SotGlyphSize *b, int16_t t_1000, SotGlyphSize *out) {
  if (t_1000 <= 0) { *out = *a; return; }
  if (t_1000 >= 1000) { *out = *b; return; }
  out->glyph_w = lerp_i16(a->glyph_w, b->glyph_w, t_1000);
  out->glyph_h = lerp_i16(a->glyph_h, b->glyph_h, t_1000);
  out->stroke  = lerp_i16(a->stroke,  b->stroke,  t_1000);
  out->top_bar = lerp_i16(a->top_bar, b->top_bar, t_1000);
  out->mid_bar = lerp_i16(a->mid_bar, b->mid_bar, t_1000);
  out->bot_bar = lerp_i16(a->bot_bar, b->bot_bar, t_1000);
  out->mid_y   = lerp_i16(a->mid_y,   b->mid_y,   t_1000);
  if (out->stroke < 2) out->stroke = 2;
  if (out->top_bar < 2) out->top_bar = 2;
  if (out->mid_bar < 2) out->mid_bar = 2;
  if (out->bot_bar < 2) out->bot_bar = 2;
}

static int16_t pos_to_cy(const SotMetrics *m, int32_t pos_1000) {
  int16_t step_outer = (int16_t)(m->row_cy[1] - m->row_cy[0]);
  if (pos_1000 < 0) {
    return (int16_t)(m->row_cy[0] + (pos_1000 * step_outer) / 1000);
  }
  if (pos_1000 >= 4000) {
    int16_t step_bot = (int16_t)(m->row_cy[4] - m->row_cy[3]);
    return (int16_t)(m->row_cy[4] + ((pos_1000 - 4000) * step_bot) / 1000);
  }
  int seg = (int)(pos_1000 / 1000);
  int16_t frac = (int16_t)(pos_1000 - seg * 1000);
  return lerp_i16(m->row_cy[seg], m->row_cy[seg + 1], frac);
}

static void pos_to_glyph_size(const SotMetrics *m, int32_t pos_1000, SotGlyphSize *out) {
  int32_t dist = pos_1000 - 2000;
  if (dist < 0) dist = -dist;
  if (dist <= 1000) {
    interp_glyph_size(&m->tier[0], &m->tier[1], (int16_t)dist, out);
  } else if (dist <= 2000) {
    interp_glyph_size(&m->tier[1], &m->tier[2], (int16_t)(dist - 1000), out);
  } else {
    *out = m->tier[2];
  }
}

static void canvas_update_proc(Layer *layer, GContext *ctx) {
  GRect full_bounds = layer_get_bounds(layer);
  GRect ub = layer_get_unobstructed_bounds(layer);

  // Compute full-size metrics ALWAYS from full_bounds so Timeline Quick View NEVER squashes digits!
  SotMetrics m;
  sot_compute_metrics(full_bounds.size.w, full_bounds.size.h, &s_cfg, &m);

  // Shift vertically upward by half the obstructed height so rows 1-3 sit cleanly centered above Quick View.
  if (ub.size.h > 0 && ub.size.h < full_bounds.size.h) {
    int16_t shift_y = (int16_t)((full_bounds.size.h - ub.size.h) / 2);
    for (int r = 0; r < 5; r++) {
      m.row_y[r] = (int16_t)(m.row_y[r] - shift_y);
      m.row_cy[r] = (int16_t)(m.row_cy[r] - shift_y);
    }
    m.hl_y = (int16_t)(m.hl_y - shift_y);
    m.top_cut = (int16_t)(m.top_cut - shift_y);
    m.bot_cut = (int16_t)(m.bot_cut - shift_y);
    m.screen_h = ub.size.h;
  }

  SotPalette pal;
  sot_resolve_palette(&s_cfg, s_bt_connected, &pal);

  // Full background
  graphics_context_set_fill_color(ctx, pal.bg);
  graphics_fill_rect(ctx, full_bounds, 0, GCornerNone);

  // Highlight band behind center row
  sot_draw_highlight(ctx, &s_cfg, &m, &pal, s_bt_connected);

  // Draw optional side decorative random columns on round watches (chalk/gabbro)
#if defined(PBL_ROUND)
  if (s_cfg.display_side_cols != SIDECOLS_OFF) {
    GColor side_fg = (s_cfg.display_side_cols == SIDECOLS_WHITE) ? pal.fg_main : pal.fg_dim;
    int16_t lcx = (int16_t)(m.col_cx[0] - m.col_pitch);
    int16_t rcx = (int16_t)(m.col_cx[3] + m.col_pitch);
    for (int r = 0; r < 5; r++) {
      const SotGlyphSize *gs = &m.tier[m.row_tier[r]];
      char c1 = (char)('0' + ((r * 3 + 7 + (s_seed & 0xF)) % 10));
      char c2 = (char)('0' + ((r * 5 + 2 + ((s_seed >> 4) & 0xF)) % 10));
      sot_draw_glyph_sized_banded(ctx, &m, gs, c1, lcx, m.row_cy[r],
                                  side_fg, pal.fg_dim, pal.fg_center,
                                  s_cfg.sans_serif != 0, false,
                                  pal.center_outline, pal.center_outline_color);
      sot_draw_glyph_sized_banded(ctx, &m, gs, c2, rcx, m.row_cy[r],
                                  side_fg, pal.fg_dim, pal.fg_center,
                                  s_cfg.sans_serif != 0, false,
                                  pal.center_outline, pal.center_outline_color);
    }
  }
#endif

  bool any_anim = is_any_col_animating();

  // Draw each column with perspective-tiered scaling (center=100% original,
  // bordering rows slightly smaller, outer rows smaller still with ~8% edge crop)
  // and per-pixel banded shading across top/bottom gray & highlight cuts!
  for (int c = 0; c < 4; c++) {
    ColAnim *ca = &s_col_anim[c];
    if (ca->animating && ca->progress < 1000) {
      int32_t shift_1000 = (int32_t)ca->steps * (int32_t)ca->progress;
      int tape_len = ca->steps + 5;
      for (int s = 0; s < tape_len; s++) {
        int32_t pos_1000;
        if (ca->dir > 0) {
          pos_1000 = ((int32_t)s - (int32_t)ca->steps) * 1000 + shift_1000;
        } else {
          pos_1000 = (int32_t)s * 1000 - shift_1000;
        }
        if (pos_1000 < -1000 || pos_1000 > 5000) continue;
        int16_t cy = pos_to_cy(&m, pos_1000);
        SotGlyphSize gs;
        pos_to_glyph_size(&m, pos_1000, &gs);
        sot_draw_glyph_sized_banded(ctx, &m, &gs, ca->tape[s], m.col_cx[c], cy,
                                    pal.fg_main, pal.fg_dim, pal.fg_center,
                                    s_cfg.sans_serif != 0, pal.dim_dither_50,
                                    pal.center_outline, pal.center_outline_color);
      }
    } else {
      for (int r = 0; r < 5; r++) {
        const SotGlyphSize *gs = &m.tier[m.row_tier[r]];
        sot_draw_glyph_sized_banded(ctx, &m, gs, s_target_rows[r].chars[c], m.col_cx[c], m.row_cy[r],
                                    pal.fg_main, pal.fg_dim, pal.fg_center,
                                    s_cfg.sans_serif != 0, pal.dim_dither_50,
                                    pal.center_outline, pal.center_outline_color);
      }
    }
  }

  // Hints (matching shot_4.png: :, /, %, °, etc.)
  if ((s_cfg.permanent_hints || s_showing_hints) && !s_showing_splash && !s_scrambled && !any_anim) {
    for (int r = 0; r < 5; r++) {
      int16_t ry = m.row_y[r];
      int16_t rh = m.tier[m.row_tier[r]].glyph_h;
      if ((int16_t)(ry + rh) <= 0 || ry >= m.screen_h) continue;
      bool is_dim = (r == 0 || r == 4);
      bool is_center = (r == 2);
      GColor fg = is_center ? pal.fg_center : (is_dim ? pal.fg_dim : pal.fg_main);
      for (int slot = 0; slot < 4; slot++) {
        uint8_t h = s_target_rows[r].hints[slot];
        if (h != HINT_NONE) {
          sot_draw_hint(ctx, &m, h, slot, ry, rh, fg);
        }
      }
    }
  }

  // Bluetooth disconnected icon (top-left)
  if (!s_bt_connected && s_cfg.bt_icon == BT_ALERT_ICON) {
    sot_draw_bt_icon(ctx, 4, 4, pal.fg_main, pal.bg);
  }

  // Low battery icon (top-right)
  if (s_bat_pct <= 20 && s_cfg.bat_icon != 0) {
    sot_draw_low_bat_icon(ctx, (int16_t)(m.screen_w - 22), 4, pal.fg_main, pal.bg);
  }
}

static void tick_handler(struct tm *tick_time, TimeUnits units_changed) {
  (void)units_changed;
  if (!tick_time) return;

  if (s_last_hour >= 0 && tick_time->tm_hour != s_last_hour && s_cfg.vibrate_hourly != VIBE_NONE) {
    if (sot_can_vibrate(&s_cfg, tick_time, s_charging)) {
      sot_play_vibe(s_cfg.vibrate_hourly);
    }
  }
  s_last_hour = tick_time->tm_hour;

  if (!s_showing_splash && !s_scrambled) {
    trigger_update(false, false, false, false, 8, 12);
  }
  request_weather_if_due(tick_time, false);
  request_hearts_if_due(tick_time, false);
  request_rxcore_sync_if_due(tick_time, false);
}

static void resync_tick_units(void) {
  tick_timer_service_unsubscribe();
  TimeUnits unit = sot_has_seconds_row(&s_cfg) ? SECOND_UNIT : MINUTE_UNIT;
  tick_timer_service_subscribe(unit, tick_handler);
}

static void tap_handler(AccelAxisType axis, int32_t direction) {
  (void)axis;
  (void)direction;
  if (s_showing_hints) return;
#if SOT_HAS_TOUCH
  if (s_touch_down) return;
#endif
  if (s_cfg.tapping_effect == TAP_NONE) return;
  if (is_any_col_animating() || s_tap_cooldown) return;
  start_tap_cooldown(650);

  switch (s_cfg.tapping_effect) {
    case TAP_SCRAMBLE:
      cancel_mode_timer();
      s_showing_splash = false;
      s_splash_from_tap = false;
      if (!s_scrambled) {
        s_scrambled = true;
        s_pending_mode_timer = true;
        trigger_update(false, true, true, true, 8, 12);
      } else {
        s_scrambled = false;
        trigger_update(false, true, true, false, 8, 12);
      }
      break;
    case TAP_SHOW_HINTS:
      cancel_mode_timer();
      s_showing_hints = true;
      if (s_layer) layer_mark_dirty(s_layer);
      schedule_mode_end((uint32_t)(s_cfg.tapping_timeout > 0 ? s_cfg.tapping_timeout : 5000));
      break;
    case TAP_SHORT_ANIM:
      cancel_mode_timer();
      s_scrambled = false;
      s_showing_splash = false;
      s_splash_from_tap = false;
      trigger_update(false, true, true, false, 8, 12);
      break;
    case TAP_LONG_ANIM:
      cancel_mode_timer();
      s_scrambled = false;
      s_showing_splash = false;
      s_splash_from_tap = false;
      trigger_update(false, true, true, false, 14, 20);
      break;
    case TAP_SHOW_SPLASH:
      cancel_mode_timer();
      s_scrambled = false;
      s_showing_splash = true;
      s_splash_from_tap = true;
      s_pending_mode_timer = true;
      trigger_update(false, true, true, false, 8, 12);
      break;
    default:
      break;
  }
}

static void battery_handler(BatteryChargeState state) {
  bool dropped_low = (s_bat_pct > 20 && state.charge_percent <= 20);
  s_bat_pct = state.charge_percent;
  s_charging = state.is_charging || state.is_plugged;

  if (dropped_low && s_cfg.bat_vibe != VIBE_NONE) {
    time_t now = time(NULL);
    struct tm *lt = localtime(&now);
    if (lt && sot_can_vibrate(&s_cfg, lt, s_charging)) {
      sot_play_vibe(s_cfg.bat_vibe);
    }
  }
  if (s_layer && s_is_focused) layer_mark_dirty(s_layer);
}

static void bt_handler(bool connected) {
  bool was = s_bt_connected;
  s_bt_connected = connected;
  time_t now = time(NULL);
  struct tm *lt = localtime(&now);
  if (lt && sot_can_vibrate(&s_cfg, lt, s_charging)) {
    if (was && !connected && s_cfg.bt_vibe != VIBE_NONE) {
      sot_play_vibe(s_cfg.bt_vibe);
    } else if (!was && connected && s_cfg.bt_reconnect_vibe != VIBE_NONE) {
      sot_play_vibe(s_cfg.bt_reconnect_vibe);
    }
  }
  if (s_layer && s_is_focused) layer_mark_dirty(s_layer);
}

#if defined(PBL_HEALTH)
static void health_handler(HealthEventType event, void *context) {
  (void)context;
  if (event == HealthEventSignificantUpdate || event == HealthEventMovementUpdate) {
    if (s_cfg.health_update == 1 && !s_showing_splash && !s_scrambled) {
      trigger_update(false, false, false, false, 8, 12);
    }
  }
}
#endif

static void focus_handler(bool in_focus) {
  s_is_focused = in_focus;
  if (in_focus && s_layer) layer_mark_dirty(s_layer);
}

static void unobstructed_change(AnimationProgress progress, void *context) {
  (void)progress;
  (void)context;
  if (s_layer) layer_mark_dirty(s_layer);
}

static void inbox_received_cb(DictionaryIterator *iter, void *context) {
  (void)context;
  bool hearts_changed = false;
  bool needs_weather = false;
  if (sot_config_apply_inbox(iter, &s_cfg, &s_cache, &hearts_changed, &needs_weather)) {
    resync_tick_units();
    if (hearts_changed && s_cfg.hearts_vibe != VIBE_NONE) {
      time_t now = time(NULL);
      struct tm *lt = localtime(&now);
      if (lt && sot_can_vibrate(&s_cfg, lt, s_charging)) {
        sot_play_vibe(s_cfg.hearts_vibe);
      }
    }
    time_t now = time(NULL);
    struct tm *lt = localtime(&now);
    if (lt) {
      if (needs_weather) request_weather_if_due(lt, true);
      request_hearts_if_due(lt, false);
      if (dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_ROWS_CONFIG) != NULL &&
          (sot_has_foodvisor_row(&s_cfg) || sot_has_healthlog_row(&s_cfg))) {
        if (s_rxcore_init_timer) {
          app_timer_cancel(s_rxcore_init_timer);
        }
        s_rxcore_init_timer = app_timer_register(800, rxcore_init_timer_cb, NULL);
      }
    }
    if (!s_showing_splash && !s_scrambled) {
      trigger_update(false, false, false, false, 8, 12);
    } else if (s_layer) {
      layer_mark_dirty(s_layer);
    }
  }
}

static void window_load(Window *window) {
  Layer *root = window_get_root_layer(window);
  s_layer = layer_create(layer_get_bounds(root));
  layer_set_update_proc(s_layer, canvas_update_proc);
  layer_add_child(root, s_layer);

  time_t now = time(NULL);
  struct tm *lt = localtime(&now);
  if (lt) s_last_hour = lt->tm_hour;

  for (int c = 0; c < 4; c++) {
    s_col_anim[c].animating = false;
    s_col_anim[c].progress = 1000;
  }

  if (!s_cfg.skip_splash) {
    s_showing_splash = true;
    s_splash_from_tap = false;
    compute_target_grid(lt, now, NULL, true, false, s_cur_rows);
    for (int r = 0; r < 5; r++) s_target_rows[r] = s_cur_rows[r];
    schedule_mode_end(850);
  } else {
    s_showing_splash = false;
    s_splash_from_tap = false;
    compute_target_grid(lt, now, NULL, true, false, s_cur_rows);
    for (int r = 0; r < 5; r++) s_target_rows[r] = s_cur_rows[r];
    trigger_update(true, false, true, false, 8, 12);
  }

  if (sot_has_foodvisor_row(&s_cfg) || sot_has_healthlog_row(&s_cfg)) {
    if (s_rxcore_init_timer) {
      app_timer_cancel(s_rxcore_init_timer);
    }
    s_rxcore_init_timer = app_timer_register(1200, rxcore_init_timer_cb, NULL);
  }
}

static void window_appear(Window *window) {
  (void)window;
#if SOT_HAS_TOUCH
  touch_service_subscribe(touch_handler, NULL);
#if PBL_API_EXISTS(app_touch_navigation_enable)
  app_touch_navigation_enable(false);
#endif
#endif
}

static void window_disappear(Window *window) {
  (void)window;
#if SOT_HAS_TOUCH
  s_touch_down = false;
  s_hold_triggered = false;
  cancel_hold_timer();
  touch_service_unsubscribe();
#endif
}

static void window_unload(Window *window) {
  (void)window;
  cancel_mode_timer();
  cancel_tap_cooldown();
  if (s_rxcore_init_timer) {
    app_timer_cancel(s_rxcore_init_timer);
    s_rxcore_init_timer = NULL;
  }
#if SOT_HAS_TOUCH
  cancel_hold_timer();
  s_touch_down = false;
  s_hold_triggered = false;
#endif
  if (s_slide_anim) {
    animation_unschedule(s_slide_anim);
    s_slide_anim = NULL;
  }
  if (s_layer) {
    layer_destroy(s_layer);
    s_layer = NULL;
  }
}

static void init(void) {
  sot_config_init(&s_cfg, &s_cache);
  s_seed = (uint32_t)time(NULL) ^ 0xA5A55A5AUL;

  BatteryChargeState bs = battery_state_service_peek();
  s_bat_pct = bs.charge_percent;
  s_charging = bs.is_charging || bs.is_plugged;
  s_bt_connected = connection_service_peek_pebble_app_connection();

  s_window = window_create();
  window_set_window_handlers(s_window, (WindowHandlers) {
    .load = window_load,
    .appear = window_appear,
    .disappear = window_disappear,
    .unload = window_unload,
  });
  window_stack_push(s_window, true);

  app_message_register_inbox_received(inbox_received_cb);
  app_message_open(1536, 128);

  resync_tick_units();
  accel_tap_service_subscribe(tap_handler);
  battery_state_service_subscribe(battery_handler);
  connection_service_subscribe((ConnectionHandlers) {
    .pebble_app_connection_handler = bt_handler,
  });
  app_focus_service_subscribe_handlers((AppFocusHandlers) {
    .will_focus = focus_handler,
  });
  UnobstructedAreaHandlers uah = {
    .change = unobstructed_change,
  };
  unobstructed_area_service_subscribe(uah, NULL);
#if defined(PBL_HEALTH)
  health_service_events_subscribe(health_handler, NULL);
#endif
}

static void deinit(void) {
  tick_timer_service_unsubscribe();
  accel_tap_service_unsubscribe();
#if SOT_HAS_TOUCH
  cancel_hold_timer();
  touch_service_unsubscribe();
#endif
  battery_state_service_unsubscribe();
  connection_service_unsubscribe();
  app_focus_service_unsubscribe();
  unobstructed_area_service_unsubscribe();
#if defined(PBL_HEALTH)
  health_service_events_unsubscribe();
#endif
  if (s_window) {
    window_destroy(s_window);
    s_window = NULL;
  }
}

int main(void) {
  init();
  app_event_loop();
  deinit();
}
