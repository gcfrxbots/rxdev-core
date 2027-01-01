#include <pebble.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include "config.h"
#include "glyphs.h"
#include "highlight.h"
#include "rows.h"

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

// Per-column vertical slide animation state (0..1000)
static bool s_col_animating[4] = { false, false, false, false };
static int16_t s_col_dir[4] = { 1, 1, 1, 1 };
static int16_t s_anim_progress = 1000;
static Animation *s_slide_anim = NULL;

static bool s_showing_splash = false;
static bool s_showing_hints = false;
static AppTimer *s_mode_timer = NULL;
static bool s_is_focused = true;
static int s_last_hour = -1;
static uint32_t s_seed = 1337;
static int16_t s_last_weather_min = -999;
static int16_t s_last_hearts_min = -999;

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

static void compute_target_grid(const struct tm *t, time_t now_utc, SotRowContent out[5]) {
  s_seed = (uint32_t)(now_utc * 2654435761UL) ^ (uint32_t)(rand());
  for (int r = 0; r < 5; r++) {
    if (s_showing_splash) {
      sot_compute_splash_row(&s_cfg, r, s_seed, &out[r]);
    } else {
      sot_compute_row(&s_cfg, &s_cache, s_cfg.rows[r], r, t, now_utc, s_bat_pct, s_seed, &out[r]);
    }
  }
}

static void anim_update(Animation *anim, const AnimationProgress progress) {
  (void)anim;
  int16_t raw = (int16_t)((progress * 1000) / ANIMATION_NORMALIZED_MAX);
  s_anim_progress = apply_easing(raw, s_cfg.animation_type);
  if (s_layer && s_is_focused) {
    layer_mark_dirty(s_layer);
  }
}

static void anim_teardown(Animation *anim) {
  (void)anim;
  s_slide_anim = NULL;
  s_anim_progress = 1000;
  for (int r = 0; r < 5; r++) {
    s_cur_rows[r] = s_target_rows[r];
  }
  for (int c = 0; c < 4; c++) {
    s_col_animating[c] = false;
  }
  if (s_layer && s_is_focused) {
    layer_mark_dirty(s_layer);
  }
}

static const AnimationImplementation s_slide_impl = {
  .update = anim_update,
  .teardown = anim_teardown,
};

static void trigger_update(bool is_startup, bool is_tap, uint32_t duration_override_ms) {
  time_t now_utc = time(NULL);
  struct tm *lt = localtime(&now_utc);
  if (!lt) return;

  SotRowContent next_rows[5];
  compute_target_grid(lt, now_utc, next_rows);

  int changed_cols = 0;
  for (int c = 0; c < 4; c++) {
    bool diff = false;
    for (int r = 0; r < 5; r++) {
      if (next_rows[r].chars[c] != s_cur_rows[r].chars[c]) {
        diff = true;
        break;
      }
    }
    s_col_animating[c] = diff;
    s_col_dir[c] = (c & 1) ? -1 : 1;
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

  if (!allow_anim || changed_cols == 0 || !s_is_focused) {
    for (int r = 0; r < 5; r++) {
      s_cur_rows[r] = next_rows[r];
      s_target_rows[r] = next_rows[r];
    }
    for (int c = 0; c < 4; c++) s_col_animating[c] = false;
    s_anim_progress = 1000;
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
  s_anim_progress = 0;
  s_slide_anim = animation_create();
  if (s_slide_anim) {
    uint32_t dur = duration_override_ms > 0 ? duration_override_ms : (uint32_t)s_cfg.animation_speed;
    if (dur < 50) dur = 50;
    animation_set_duration(s_slide_anim, dur);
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

static void mode_timer_cb(void *ctx) {
  (void)ctx;
  s_mode_timer = NULL;
  s_showing_splash = false;
  s_showing_hints = false;
  trigger_update(false, false, 0);
}

static void schedule_mode_end(uint32_t ms) {
  if (s_mode_timer) {
    app_timer_cancel(s_mode_timer);
  }
  s_mode_timer = app_timer_register(ms, mode_timer_cb, NULL);
}

static void draw_sliding_glyph(GContext *ctx, const SotMetrics *m, const SotPalette *pal,
                               char ch, int16_t x, int16_t y, int16_t screen_h) {
  if (ch == ' ' || ch == '\0') return;
  if (y + m->glyph_h < 0 || y >= screen_h) return;

  int16_t cy = (int16_t)(y + m->glyph_h / 2);
  bool in_hl = (cy >= m->hl_y && cy < (m->hl_y + m->hl_h));
  bool is_dim = (cy < (m->row_y[1] - m->row_pitch / 2) ||
                 cy > (m->row_y[3] + m->glyph_h + m->row_pitch / 2));

  GColor fg = in_hl ? pal->fg_center : (is_dim ? pal->fg_dim : pal->fg_main);
  bool dither_50 = !in_hl && is_dim && pal->dim_dither_50;
  bool outline = in_hl && pal->center_outline;
  sot_draw_glyph(ctx, m, ch, x, y, fg, s_cfg.sans_serif != 0, dither_50,
                 outline, pal->center_outline_color);
}

static void canvas_update_proc(Layer *layer, GContext *ctx) {
  GRect bounds = layer_get_unobstructed_bounds(layer);
  SotMetrics m;
  sot_compute_metrics(bounds.size.w, bounds.size.h, s_cfg.skin == SKIN_LARGE, &m);

  SotPalette pal;
  sot_resolve_palette(&s_cfg, s_bt_connected, &pal);

  // Full background
  graphics_context_set_fill_color(ctx, pal.bg);
  graphics_fill_rect(ctx, layer_get_bounds(layer), 0, GCornerNone);

  // Highlight band behind center row
  sot_draw_highlight(ctx, &s_cfg, &m, &pal, s_bt_connected);

  // Draw optional side decorative random columns on round watches (chalk/gabbro)
#if defined(PBL_ROUND)
  if (s_cfg.display_side_cols != SIDECOLS_OFF) {
    GColor side_fg = (s_cfg.display_side_cols == SIDECOLS_WHITE) ? pal.fg_main : pal.fg_dim;
    int16_t lx = (int16_t)(m.col_x[0] - m.col_pitch);
    int16_t rx = (int16_t)(m.col_x[3] + m.col_pitch);
    for (int r = 0; r < 5; r++) {
      GColor rfg = (r == 2) ? pal.fg_center : side_fg;
      char c1 = (char)('0' + ((r * 3 + 7 + (s_seed & 0xF)) % 10));
      char c2 = (char)('0' + ((r * 5 + 2 + ((s_seed >> 4) & 0xF)) % 10));
      sot_draw_glyph(ctx, &m, c1, lx, m.row_y[r], rfg, s_cfg.sans_serif != 0, false,
                     (r == 2) && pal.center_outline, pal.center_outline_color);
      sot_draw_glyph(ctx, &m, c2, rx, m.row_y[r], rfg, s_cfg.sans_serif != 0, false,
                     (r == 2) && pal.center_outline, pal.center_outline_color);
    }
  }
#endif

  // Draw the 5x4 grid (with continuous 5-row strip vertical slide animation per column)
  bool animating = (s_anim_progress < 1000);
  if (animating) {
    for (int c = 0; c < 4; c++) {
      if (s_col_animating[c]) {
        int16_t travel = (int16_t)(5 * m.row_pitch * s_col_dir[c]);
        int16_t off_out = (int16_t)((travel * s_anim_progress) / 1000);
        int16_t off_in = (int16_t)(off_out - travel);
        for (int r = 0; r < 5; r++) {
          draw_sliding_glyph(ctx, &m, &pal, s_from_rows[r].chars[c],
                             m.col_x[c], (int16_t)(m.row_y[r] + off_out), bounds.size.h);
          draw_sliding_glyph(ctx, &m, &pal, s_target_rows[r].chars[c],
                             m.col_x[c], (int16_t)(m.row_y[r] + off_in), bounds.size.h);
        }
      } else {
        for (int r = 0; r < 5; r++) {
          bool is_dim = (r == 0 || r == 4);
          bool is_center = (r == 2);
          GColor fg = is_center ? pal.fg_center : (is_dim ? pal.fg_dim : pal.fg_main);
          sot_draw_glyph(ctx, &m, s_target_rows[r].chars[c], m.col_x[c], m.row_y[r],
                         fg, s_cfg.sans_serif != 0, is_dim && pal.dim_dither_50,
                         is_center && pal.center_outline, pal.center_outline_color);
        }
      }
    }
  } else {
    for (int r = 0; r < 5; r++) {
      bool is_dim = (r == 0 || r == 4);
      bool is_center = (r == 2);
      GColor fg = is_center ? pal.fg_center : (is_dim ? pal.fg_dim : pal.fg_main);
      bool dither_50 = is_dim && pal.dim_dither_50;
      bool outline = is_center && pal.center_outline;

      for (int c = 0; c < 4; c++) {
        sot_draw_glyph(ctx, &m, s_target_rows[r].chars[c], m.col_x[c], m.row_y[r],
                       fg, s_cfg.sans_serif != 0, dither_50, outline, pal.center_outline_color);
      }

      // Hints (matching shot_4.png: :, /, %, °, etc.)
      if ((s_cfg.permanent_hints || s_showing_hints) && !s_showing_splash) {
        for (int slot = 0; slot < 4; slot++) {
          uint8_t h = s_target_rows[r].hints[slot];
          if (h != HINT_NONE) {
            sot_draw_hint(ctx, &m, h, slot, m.row_y[r], fg);
          }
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
    sot_draw_low_bat_icon(ctx, (int16_t)(bounds.size.w - 22), 4, pal.fg_main, pal.bg);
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

  if (!s_showing_splash) {
    trigger_update(false, false, 0);
  }
  request_weather_if_due(tick_time, false);
  request_hearts_if_due(tick_time, false);
}

static void resync_tick_units(void) {
  tick_timer_service_unsubscribe();
  TimeUnits unit = sot_has_seconds_row(&s_cfg) ? SECOND_UNIT : MINUTE_UNIT;
  tick_timer_service_subscribe(unit, tick_handler);
}

static void tap_handler(AccelAxisType axis, int32_t direction) {
  (void)axis;
  (void)direction;
  if (s_cfg.tapping_effect == TAP_NONE) return;
  switch (s_cfg.tapping_effect) {
    case TAP_SCRAMBLE:
      for (int c = 0; c < 4; c++) s_col_animating[c] = true;
      trigger_update(false, true, 0);
      break;
    case TAP_SHOW_HINTS:
      s_showing_hints = true;
      if (s_layer) layer_mark_dirty(s_layer);
      schedule_mode_end((uint32_t)s_cfg.tapping_timeout);
      break;
    case TAP_SHORT_ANIM:
      trigger_update(false, true, 120);
      break;
    case TAP_LONG_ANIM:
      trigger_update(false, true, 650);
      break;
    case TAP_SHOW_SPLASH:
      s_showing_splash = true;
      trigger_update(false, true, 0);
      schedule_mode_end((uint32_t)s_cfg.tapping_timeout);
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
    if (s_cfg.health_update == 1 && !s_showing_splash) {
      trigger_update(false, false, 0);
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
    }
    trigger_update(false, false, 0);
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

  if (!s_cfg.skip_splash) {
    s_showing_splash = true;
    compute_target_grid(lt, now, s_cur_rows);
    for (int r = 0; r < 5; r++) s_target_rows[r] = s_cur_rows[r];
    schedule_mode_end(1600);
  } else {
    s_showing_splash = false;
    compute_target_grid(lt, now, s_cur_rows);
    for (int r = 0; r < 5; r++) s_target_rows[r] = s_cur_rows[r];
    trigger_update(true, false, 0);
  }
}

static void window_unload(Window *window) {
  (void)window;
  if (s_mode_timer) {
    app_timer_cancel(s_mode_timer);
    s_mode_timer = NULL;
  }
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

  BatteryChargeState bs = battery_state_service_peek();
  s_bat_pct = bs.charge_percent;
  s_charging = bs.is_charging || bs.is_plugged;
  s_bt_connected = connection_service_peek_pebble_app_connection();

  s_window = window_create();
  window_set_window_handlers(s_window, (WindowHandlers) {
    .load = window_load,
    .unload = window_unload,
  });
  window_stack_push(s_window, true);

  app_message_register_inbox_received(inbox_received_cb);
  app_message_open(1024, 128);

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
