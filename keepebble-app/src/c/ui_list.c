#include "ui_list.h"
#include "comm.h"
#include "palette.h"
#include "protocol.h"
#include "store.h"
#include "ui_header.h"
#include "ui_loading.h"
#include "ui_picker.h"
#include "ui_pusheen.h"
#include <pebble.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

enum {
  SECTION_ACTIONS = 0,
  SECTION_UNCHECKED = 1,
  SECTION_CHECKED = 2,
};

static Window *s_window = NULL;
static Layer *s_header_layer = NULL;
static MenuLayer *s_menu_layer = NULL;
static Layer *s_pusheen_layer = NULL;

#define TOGGLE_ANIM_DURATION_MS 340
#define PUSHEEN_ANIM_DURATION_MS 3400
#define POP_ANIM_DURATION_MS 480
#define TOUCH_DRAG_SLOP_PX 10
#define TOUCH_HOLD_FEEDBACK_DELAY_MS 110
#define TOUCH_HOLD_ANIM_DURATION_MS 340

#define BACKLIGHT_EST_WINDOW_MS 4500
#define SHAKE_DEBOUNCE_MS 700
#define AS_SCROLL_TICK_MS 16
#define AS_SCROLL_BASE_PX_PER_SEC 87
#define AS_PAUSE_MS 380
#define AS_LOOP_TICK_MS 24
#define AS_LOOP_DURATION_MS 860
#define AS_LIGHT_PING_MS 2500

typedef enum {
  AS_IDLE = 0,
  AS_SCROLL_DOWN_TO_BOTTOM,
  AS_PAUSE_AT_BOTTOM,
  AS_LOOP_TO_TOP,
  AS_PAUSE_AT_TOP,
  AS_SCROLL_BACK_TO_SAVED,
} AutoScrollPhase;

static AutoScrollPhase s_as_phase = AS_IDLE;
static AppTimer *s_as_timer = NULL;
static int16_t s_as_saved_offset_y = 0;
static int16_t s_as_top_offset_y = 0;
static int16_t s_as_bottom_offset_y = 0;
static int16_t s_as_loop_start_offset_y = 0;
static int16_t s_as_loop_progress = 0; // 0..1000
static int32_t s_as_loop_start_ms = 0;
static int32_t s_as_last_light_ms = 0;
static int32_t s_as_last_step_ms = 0;
static int32_t s_as_px_accum = 0;
static int32_t s_backlight_est_until_ms = 0;
static int32_t s_last_tap_ms = 0;
#if PBL_API_EXISTS(touch_service_subscribe)
static bool s_as_swallow_touch = false;
#endif

static int32_t list_now_ms(void) {
  time_t s = 0;
  uint16_t ms = 0;
  time_ms(&s, &ms);
  return ((int32_t)(s & 0xFFFFF) * 1000) + (int32_t)ms;
}

static void mark_backlight_active(int32_t duration_ms) {
  int32_t until = list_now_ms() + duration_ms;
  if (until > s_backlight_est_until_ms) {
    s_backlight_est_until_ms = until;
  }
}

static uint8_t s_item_heights[MAX_ITEMS];
static int16_t s_cached_menu_w = 0;

static int s_anim_item_idx = -1;
static uint32_t s_anim_item_hash = 0;
static bool s_anim_checking = true;
static bool s_anim_pusheen = false;
static int16_t s_pusheen_last_bite_idx = -1;
static int16_t s_anim_progress = 0;
static Animation *s_toggle_anim = NULL;

static Animation *s_pop_anim = NULL;
static int16_t s_pop_progress = 1000;
static uint32_t s_last_pop_seq = 0;

static bool s_window_alive = false;
static uint32_t s_last_rendered_list_hash = 0;
static uint8_t s_last_rendered_item_count = 0;
static ClickConfigProvider s_menu_ccp = NULL;
static void *s_menu_ccp_ctx = NULL;

#if PBL_API_EXISTS(touch_service_subscribe)
static bool s_touch_active = false;
static bool s_touch_dragging = false;
static bool s_touch_hold_fired = false;
static bool s_touch_has_row = false;
static MenuIndex s_touch_row = { .section = 0, .row = 0 };
static int16_t s_touch_start_x = 0;
static int16_t s_touch_start_y = 0;
static int16_t s_touch_start_offset_y = 0;
static int16_t s_touch_min_offset_y = 0;
static int16_t s_touch_last_offset_y = 0;
static int16_t s_touch_prev_y = 0;
static int32_t s_touch_prev_ms = 0;
static int32_t s_touch_vel_px_s = 0;
static AppTimer *s_hold_delay_timer = NULL;
static Animation *s_hold_anim = NULL;
static int16_t s_hold_progress = 0;
static bool s_hold_anim_finished = false;
#endif

#ifdef PBL_MICROPHONE
static DictationSession *s_dictation_session = NULL;
#endif

static const uint32_t s_add_vibe_segments[] = { 35, 45, 35 };
static const VibePattern s_add_vibe_pattern = {
  .durations = s_add_vibe_segments,
  .num_segments = ARRAY_LENGTH(s_add_vibe_segments),
};

static const uint32_t s_check_vibe_segments[] = { 30 };
static const VibePattern s_check_vibe_pattern = {
  .durations = s_check_vibe_segments,
  .num_segments = ARRAY_LENGTH(s_check_vibe_segments),
};

static const uint32_t s_pusheen_vibe_segments[] = { 540 };
static const VibePattern s_pusheen_vibe_pattern = {
  .durations = s_pusheen_vibe_segments,
  .num_segments = ARRAY_LENGTH(s_pusheen_vibe_segments),
};

static const uint32_t s_pusheen_bite_segments[] = { 18 };
static const VibePattern s_pusheen_bite_pattern = {
  .durations = s_pusheen_bite_segments,
  .num_segments = ARRAY_LENGTH(s_pusheen_bite_segments),
};

static const uint32_t s_pop_vibe_segments[] = { 22 };
static const VibePattern s_pop_vibe_pattern = {
  .durations = s_pop_vibe_segments,
  .num_segments = ARRAY_LENGTH(s_pop_vibe_segments),
};

static const uint32_t s_as_done_vibe_segments[] = { 14, 40, 14 };
static const VibePattern s_as_done_vibe_pattern = {
  .durations = s_as_done_vibe_segments,
  .num_segments = ARRAY_LENGTH(s_as_done_vibe_segments),
};

static const uint32_t s_as_start_vibe_segments[] = { 18 };
static const VibePattern s_as_start_vibe_pattern = {
  .durations = s_as_start_vibe_segments,
  .num_segments = ARRAY_LENGTH(s_as_start_vibe_segments),
};

static void stop_autoscroll(bool haptic) {
  bool was_active = (s_as_phase != AS_IDLE || s_as_timer != NULL);
  if (s_as_timer) {
    app_timer_cancel(s_as_timer);
    s_as_timer = NULL;
  }
  s_as_phase = AS_IDLE;
  s_as_loop_progress = 0;
  s_as_px_accum = 0;
  if (was_active) {
    if (haptic) {
      vibes_enqueue_custom_pattern(s_pop_vibe_pattern);
    }
    if (s_pusheen_layer) {
      layer_mark_dirty(s_pusheen_layer);
    }
  }
}

static bool is_auth_or_empty_error_state(void);
static int16_t menu_cell_height(MenuLayer *menu_layer, MenuIndex *cell_index, void *context);

static bool compute_unchecked_scroll_bounds(int16_t *out_top_off, int16_t *out_bottom_off) {
  if (!s_menu_layer || !out_top_off || !out_bottom_off) return false;
  uint8_t unchecked = store_count_items(false);
  if (unchecked == 0) return false;

  MenuIndex act_idx = MenuIndex(SECTION_ACTIONS, 0);
  int16_t top_y = menu_cell_height(s_menu_layer, &act_idx, NULL);
  int16_t end_y = top_y;
  for (uint8_t r = 0; r < unchecked; r++) {
    MenuIndex idx = MenuIndex(SECTION_UNCHECKED, r);
    end_y = (int16_t)(end_y + menu_cell_height(s_menu_layer, &idx, NULL));
  }
  int16_t view_h = layer_get_bounds(menu_layer_get_layer(s_menu_layer)).size.h;
  int16_t top_off = (int16_t)(-top_y);
  int16_t bottom_off = (end_y > view_h) ? (int16_t)(view_h - end_y) : top_off;
  if (bottom_off > top_off) bottom_off = top_off;

  *out_top_off = top_off;
  *out_bottom_off = bottom_off;
  return (bottom_off < top_off - 4);
}

static int16_t as_ease_in_out(int16_t t) {
  if (t <= 0) return 0;
  if (t >= 1000) return 1000;
  if (t < 500) {
    return (int16_t)(((int32_t)2 * t * t) / 1000);
  }
  int32_t inv = 1000 - t;
  return (int16_t)(1000 - ((2 * inv * inv) / 1000));
}

static uint16_t autoscroll_px_per_sec(void) {
  KeepStore *st = store_get();
  uint16_t pct = (st && st->scroll_speed_pct >= MIN_SCROLL_SPEED_PCT &&
                  st->scroll_speed_pct <= MAX_SCROLL_SPEED_PCT)
                     ? st->scroll_speed_pct
                     : DEFAULT_SCROLL_SPEED_PCT;
  return (uint16_t)((AS_SCROLL_BASE_PX_PER_SEC * (uint32_t)pct + 50U) / 100U);
}

static int16_t autoscroll_next_step_px(int32_t now_ms) {
  int32_t dt = now_ms - s_as_last_step_ms;
  if (dt < 1) dt = AS_SCROLL_TICK_MS;
  if (dt > 100) dt = 100;
  s_as_last_step_ms = now_ms;
  s_as_px_accum += dt * (int32_t)autoscroll_px_per_sec();
  int16_t step = (int16_t)(s_as_px_accum / 1000);
  s_as_px_accum %= 1000;
  return step;
}

static void autoscroll_tick_cb(void *ctx) {
  (void)ctx;
  s_as_timer = NULL;
  if (!s_window_alive || !s_menu_layer || ui_loading_is_visible() || s_as_phase == AS_IDLE) {
    stop_autoscroll(false);
    return;
  }

  int32_t now_ms = list_now_ms();
  if (now_ms - s_as_last_light_ms >= AS_LIGHT_PING_MS) {
    s_as_last_light_ms = now_ms;
    light_enable_interaction();
    mark_backlight_active(BACKLIGHT_EST_WINDOW_MS);
  }

  ScrollLayer *sl = menu_layer_get_scroll_layer(s_menu_layer);
  int16_t cur_y = scroll_layer_get_content_offset(sl).y;

  switch (s_as_phase) {
    case AS_SCROLL_DOWN_TO_BOTTOM: {
      int16_t step = autoscroll_next_step_px(now_ms);
      if (step > 0) {
        int16_t next_y = (int16_t)(cur_y - step);
        if (next_y <= s_as_bottom_offset_y) {
          next_y = s_as_bottom_offset_y;
          scroll_layer_set_content_offset(sl, GPoint(0, next_y), false);
          s_as_phase = AS_PAUSE_AT_BOTTOM;
          s_as_px_accum = 0;
          s_as_timer = app_timer_register(AS_PAUSE_MS, autoscroll_tick_cb, NULL);
          break;
        }
        scroll_layer_set_content_offset(sl, GPoint(0, next_y), false);
      }
      s_as_timer = app_timer_register(AS_SCROLL_TICK_MS, autoscroll_tick_cb, NULL);
      break;
    }

    case AS_PAUSE_AT_BOTTOM: {
      s_as_phase = AS_LOOP_TO_TOP;
      s_as_loop_start_offset_y = cur_y;
      s_as_loop_start_ms = now_ms;
      s_as_loop_progress = 0;
      if (s_pusheen_layer) layer_mark_dirty(s_pusheen_layer);
      s_as_timer = app_timer_register(AS_LOOP_TICK_MS, autoscroll_tick_cb, NULL);
      break;
    }

    case AS_LOOP_TO_TOP: {
      int32_t elapsed = now_ms - s_as_loop_start_ms;
      int16_t t = (elapsed >= AS_LOOP_DURATION_MS)
                      ? 1000
                      : (int16_t)((elapsed * 1000) / AS_LOOP_DURATION_MS);
      if (t < 0) t = 0;
      s_as_loop_progress = t;
      int16_t e = as_ease_in_out(t);
      int16_t ny = (int16_t)(s_as_loop_start_offset_y +
                             (((int32_t)(s_as_top_offset_y - s_as_loop_start_offset_y) * e) / 1000));
      scroll_layer_set_content_offset(sl, GPoint(0, ny), false);
      if (s_pusheen_layer) layer_mark_dirty(s_pusheen_layer);

      if (t >= 1000) {
        s_as_phase = AS_PAUSE_AT_TOP;
        s_as_loop_progress = 0;
        if (s_pusheen_layer) layer_mark_dirty(s_pusheen_layer);
        s_as_timer = app_timer_register(AS_PAUSE_MS, autoscroll_tick_cb, NULL);
      } else {
        s_as_timer = app_timer_register(AS_LOOP_TICK_MS, autoscroll_tick_cb, NULL);
      }
      break;
    }

    case AS_PAUSE_AT_TOP: {
      if (s_as_saved_offset_y < s_as_top_offset_y - 4) {
        s_as_phase = AS_SCROLL_BACK_TO_SAVED;
        s_as_last_step_ms = now_ms;
        s_as_px_accum = 0;
        s_as_timer = app_timer_register(AS_SCROLL_TICK_MS, autoscroll_tick_cb, NULL);
      } else {
        vibes_enqueue_custom_pattern(s_as_done_vibe_pattern);
        stop_autoscroll(false);
      }
      break;
    }

    case AS_SCROLL_BACK_TO_SAVED: {
      int16_t step = autoscroll_next_step_px(now_ms);
      if (step > 0) {
        int16_t next_y = (int16_t)(cur_y - step);
        if (next_y <= s_as_saved_offset_y) {
          scroll_layer_set_content_offset(sl, GPoint(0, s_as_saved_offset_y), false);
          vibes_enqueue_custom_pattern(s_as_done_vibe_pattern);
          stop_autoscroll(false);
          break;
        }
        scroll_layer_set_content_offset(sl, GPoint(0, next_y), false);
      }
      s_as_timer = app_timer_register(AS_SCROLL_TICK_MS, autoscroll_tick_cb, NULL);
      break;
    }

    case AS_IDLE:
    default:
      break;
  }
}

static void start_autoscroll(void) {
  if (!s_window_alive || !s_menu_layer || ui_loading_is_visible()) return;
  if (is_auth_or_empty_error_state() || s_toggle_anim != NULL) return;
  if (s_as_phase != AS_IDLE) return;

  int16_t top_off = 0;
  int16_t bottom_off = 0;
  if (!compute_unchecked_scroll_bounds(&top_off, &bottom_off)) return;

  ScrollLayer *sl = menu_layer_get_scroll_layer(s_menu_layer);
  int16_t cur_y = scroll_layer_get_content_offset(sl).y;
  if (cur_y < bottom_off) cur_y = bottom_off;
  if (cur_y > 0) cur_y = 0;

  s_as_top_offset_y = top_off;
  s_as_bottom_offset_y = bottom_off;
  s_as_saved_offset_y = cur_y;
  s_as_last_light_ms = list_now_ms();
  light_enable_interaction();
  mark_backlight_active(BACKLIGHT_EST_WINDOW_MS);
  vibes_enqueue_custom_pattern(s_as_start_vibe_pattern);

  if (cur_y <= bottom_off + 4) {
    s_as_phase = AS_LOOP_TO_TOP;
    s_as_loop_start_offset_y = cur_y;
    s_as_loop_start_ms = s_as_last_light_ms;
    s_as_loop_progress = 0;
    if (s_pusheen_layer) layer_mark_dirty(s_pusheen_layer);
    s_as_timer = app_timer_register(AS_LOOP_TICK_MS, autoscroll_tick_cb, NULL);
  } else {
    s_as_phase = AS_SCROLL_DOWN_TO_BOTTOM;
    s_as_last_step_ms = s_as_last_light_ms;
    s_as_px_accum = 0;
    s_as_timer = app_timer_register(AS_SCROLL_TICK_MS, autoscroll_tick_cb, NULL);
  }
}

static void list_accel_tap_handler(AccelAxisType axis, int32_t direction) {
  (void)axis;
  (void)direction;
  if (!s_window_alive || !s_menu_layer || ui_loading_is_visible()) return;
  if (is_auth_or_empty_error_state() || s_toggle_anim != NULL) return;
  if (s_as_phase != AS_IDLE) return;

  int32_t now_ms = list_now_ms();
  if (now_ms - s_last_tap_ms < SHAKE_DEBOUNCE_MS) return;
  s_last_tap_ms = now_ms;

  if (now_ms <= s_backlight_est_until_ms) {
    start_autoscroll();
  } else {
    // First flick likely woke the backlight; remember it so the next flick starts scrolling.
    mark_backlight_active(BACKLIGHT_EST_WINDOW_MS);
  }
}

static bool is_auth_or_empty_error_state(void) {
  KeepStore *store = store_get();
  return (store->sync_status == STATUS_AUTH_REQUIRED) ||
         (store->sync_status == STATUS_ERROR && store->item_count == 0);
}

#ifdef PBL_MICROPHONE
static void sanitize_voice_text(char *buf) {
  if (!buf) return;
  size_t r = 0;
  size_t w = 0;
  bool prev_space = true;
  while (buf[r] != '\0') {
    unsigned char c = (unsigned char)buf[r++];
    if (c >= 0x80) {
      buf[w++] = (char)c;
      prev_space = false;
    } else if (c == '-' || c == '/' || c == ' ' || c == '\t' || c == '\r' || c == '\n') {
      if (!prev_space) {
        buf[w++] = ' ';
        prev_space = true;
      }
    } else if ((c >= 33 && c <= 47) || (c >= 58 && c <= 64) ||
               (c >= 91 && c <= 96) || (c >= 123 && c <= 126)) {
      // Strip ASCII punctuation
    } else {
      buf[w++] = (char)c;
      prev_space = false;
    }
  }
  if (w > 0 && buf[w - 1] == ' ') {
    w--;
  }
  buf[w] = '\0';
}

static void dictation_cb(DictationSession *session, DictationSessionStatus status,
                         char *transcription, void *context) {
  (void)session;
  (void)context;

  if (status == DictationSessionStatusSuccess && transcription && transcription[0] != '\0') {
    char clean[MAX_TEXT_LEN];
    strncpy(clean, transcription, sizeof(clean) - 1);
    clean[sizeof(clean) - 1] = '\0';
    sanitize_voice_text(clean);
    if (clean[0] != '\0') {
      KeepStore *store = store_get();
      store_insert_optimistic_item(clean);
      store_set_status(STATUS_SYNCING, "Adding...");
      comm_send_add_item(store->active_list_hash, clean);
      vibes_enqueue_custom_pattern(s_add_vibe_pattern);
      ui_list_refresh();
    }
  } else if (status != DictationSessionStatusFailureTranscriptionRejected &&
             status != DictationSessionStatusFailureSystemAborted) {
    vibes_double_pulse();
  }
}
#endif

static void start_voice_add(void) {
#ifdef PBL_MICROPHONE
  if (!s_dictation_session) {
    s_dictation_session = dictation_session_create(MAX_TEXT_LEN, dictation_cb, NULL);
    if (s_dictation_session) {
      dictation_session_enable_confirmation(s_dictation_session, true);
    }
  }
  if (s_dictation_session) {
    dictation_session_start(s_dictation_session);
  }
#else
  vibes_double_pulse();
#endif
}

static void draw_checkbox(GContext *ctx, GRect box, bool checked, bool selected, KeepTheme theme) {
  if (checked) {
#ifdef PBL_COLOR
    graphics_context_set_fill_color(ctx, GColorJaegerGreen);
#else
    graphics_context_set_fill_color(ctx, selected ? GColorWhite : GColorBlack);
#endif
    graphics_fill_rect(ctx, box, 4, GCornersAll);

    // Crisp hand-drawn checkmark
#ifdef PBL_COLOR
    graphics_context_set_stroke_color(ctx, GColorWhite);
#else
    graphics_context_set_stroke_color(ctx, selected ? GColorBlack : GColorWhite);
#endif
    graphics_context_set_stroke_width(ctx, 2);
    GPoint p1 = GPoint(box.origin.x + 4, box.origin.y + box.size.h / 2);
    GPoint p2 = GPoint(box.origin.x + box.size.w / 2 - 1, box.origin.y + box.size.h - 5);
    GPoint p3 = GPoint(box.origin.x + box.size.w - 4, box.origin.y + 4);
    graphics_draw_line(ctx, p1, p2);
    graphics_draw_line(ctx, p2, p3);
  } else {
#ifdef PBL_COLOR
    GColor stroke = selected ? theme.header_bg : GColorDarkGray;
#else
    (void)theme;
    GColor stroke = selected ? GColorWhite : GColorBlack;
#endif
    graphics_context_set_stroke_color(ctx, stroke);
    graphics_context_set_stroke_width(ctx, 2);
    graphics_draw_round_rect(ctx, box, 4);
  }
}

static void draw_animated_checkbox(GContext *ctx, GRect box, bool checking, int16_t progress,
                                   bool selected, KeepTheme theme) {
  GRect anim_box = box;
  if (checking && progress < 220) {
    anim_box = GRect(box.origin.x - 1, box.origin.y - 1, box.size.w + 2, box.size.h + 2);
  } else if (!checking && progress >= 550 && progress < 780) {
    anim_box = GRect(box.origin.x - 1, box.origin.y - 1, box.size.w + 2, box.size.h + 2);
  }

  bool show_filled = checking ? (progress >= 150) : (progress < 550);
  if (!show_filled) {
    draw_checkbox(ctx, anim_box, false, selected, theme);
    return;
  }

#ifdef PBL_COLOR
  graphics_context_set_fill_color(ctx, GColorJaegerGreen);
#else
  graphics_context_set_fill_color(ctx, selected ? GColorWhite : GColorBlack);
#endif
  graphics_fill_rect(ctx, anim_box, 4, GCornersAll);

#ifdef PBL_COLOR
  graphics_context_set_stroke_color(ctx, GColorWhite);
#else
  graphics_context_set_stroke_color(ctx, selected ? GColorBlack : GColorWhite);
#endif
  graphics_context_set_stroke_width(ctx, 2);

  GPoint p1 = GPoint(anim_box.origin.x + 4, anim_box.origin.y + anim_box.size.h / 2);
  GPoint p2 = GPoint(anim_box.origin.x + anim_box.size.w / 2 - 1,
                     anim_box.origin.y + anim_box.size.h - 5);
  GPoint p3 = GPoint(anim_box.origin.x + anim_box.size.w - 4, anim_box.origin.y + 4);

  if (!checking || progress >= 620) {
    graphics_draw_line(ctx, p1, p2);
    graphics_draw_line(ctx, p2, p3);
  } else if (progress >= 380) {
    int32_t t = ((int32_t)(progress - 380) * 1000) / 240;
    GPoint cur = GPoint(p2.x + (int16_t)(((p3.x - p2.x) * t) / 1000),
                        p2.y + (int16_t)(((p3.y - p2.y) * t) / 1000));
    graphics_draw_line(ctx, p1, p2);
    graphics_draw_line(ctx, p2, cur);
  } else {
    int32_t t = ((int32_t)(progress - 150) * 1000) / 230;
    GPoint cur = GPoint(p1.x + (int16_t)(((p2.x - p1.x) * t) / 1000),
                        p1.y + (int16_t)(((p2.y - p1.y) * t) / 1000));
    graphics_draw_line(ctx, p1, cur);
  }
}

static void draw_plus_badge(GContext *ctx, GPoint center, bool selected, KeepTheme theme) {
#ifdef PBL_COLOR
  GColor bg = selected ? theme.header_bg : GColorOxfordBlue;
  GColor fg = selected ? theme.header_fg : GColorWhite;
#else
  (void)theme;
  GColor bg = selected ? GColorWhite : GColorBlack;
  GColor fg = selected ? GColorBlack : GColorWhite;
#endif
  graphics_context_set_fill_color(ctx, bg);
  graphics_fill_circle(ctx, center, 9);

  graphics_context_set_stroke_color(ctx, fg);
  graphics_context_set_stroke_width(ctx, 2);
  graphics_draw_line(ctx, GPoint(center.x - 4, center.y), GPoint(center.x + 4, center.y));
  graphics_draw_line(ctx, GPoint(center.x, center.y - 4), GPoint(center.x, center.y + 4));
}

static void header_update_proc(Layer *layer, GContext *ctx) {
  KeepStore *store = store_get();
  KeepTheme theme = palette_for_keep_color(store->active_color_id);
  GRect bounds = layer_get_bounds(layer);

  char badge[10];
  uint8_t remaining = store_count_items(false);
  if (store->sync_status == STATUS_AUTH_REQUIRED) {
    snprintf(badge, sizeof(badge), "!");
  } else {
    snprintf(badge, sizeof(badge), "%u", (unsigned)remaining);
  }

  ui_header_draw(ctx, bounds, theme.header_bg, theme.header_fg, store->active_title, badge);
}

static void draw_touch_hold_bar(GContext *ctx, GRect bounds, const MenuIndex *cell_index,
                                bool selected, KeepTheme theme) {
#if PBL_API_EXISTS(touch_service_subscribe)
  if (!s_hold_anim || !s_touch_has_row || !cell_index || s_hold_progress <= 0) return;
  if (cell_index->section != s_touch_row.section || cell_index->row != s_touch_row.row) return;

  int16_t bar_w = (int16_t)(((int32_t)bounds.size.w * s_hold_progress) / 1000);
  if (bar_w <= 0) return;
  if (bar_w > bounds.size.w) bar_w = bounds.size.w;

#ifdef PBL_COLOR
  GColor bar_color = selected ? theme.header_bg : theme.accent;
#else
  (void)theme;
  GColor bar_color = selected ? GColorWhite : GColorBlack;
#endif
  graphics_context_set_fill_color(ctx, bar_color);
  graphics_fill_rect(ctx, GRect(0, bounds.size.h - 3, bar_w, 3), 0, GCornerNone);
#else
  (void)ctx;
  (void)bounds;
  (void)cell_index;
  (void)selected;
  (void)theme;
#endif
}

static uint16_t menu_num_sections(MenuLayer *menu_layer, void *context) {
  (void)menu_layer;
  (void)context;
  if (is_auth_or_empty_error_state()) {
    return 1;
  }
  uint8_t checked_count = store_count_items(true);
  return checked_count > 0 ? 3 : 2;
}

static uint16_t menu_num_rows(MenuLayer *menu_layer, uint16_t section_index, void *context) {
  (void)menu_layer;
  (void)context;
  if (is_auth_or_empty_error_state()) {
    return 1;
  }
  switch (section_index) {
    case SECTION_ACTIONS:
      return 1;
    case SECTION_UNCHECKED: {
      uint8_t n = store_count_items(false);
      return n > 0 ? n : 1;  // Show friendly empty/done row when 0 unchecked
    }
    case SECTION_CHECKED:
      return store_count_items(true);
    default:
      return 0;
  }
}

static int16_t menu_header_height(MenuLayer *menu_layer, uint16_t section_index, void *context) {
  (void)menu_layer;
  (void)context;
  if (is_auth_or_empty_error_state()) return 0;
  if (section_index == SECTION_CHECKED && store_count_items(true) > 0) {
    return 22;
  }
  return 0;
}

static void menu_draw_header(GContext *ctx, const Layer *cell_layer, uint16_t section_index,
                             void *context) {
  (void)context;
  if (section_index != SECTION_CHECKED) return;

  GRect bounds = layer_get_bounds(cell_layer);
#ifdef PBL_COLOR
  graphics_context_set_fill_color(ctx, GColorLightGray);
  graphics_fill_rect(ctx, bounds, 0, GCornerNone);
  graphics_context_set_text_color(ctx, GColorBlack);
#else
  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_fill_rect(ctx, bounds, 0, GCornerNone);
  graphics_context_set_text_color(ctx, GColorBlack);
#endif

  char hdr[24];
  snprintf(hdr, sizeof(hdr), "Checked (%u)", (unsigned)store_count_items(true));
  graphics_draw_text(ctx, hdr, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(10, 2, bounds.size.w - 20, 18),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
}

static void recompute_item_heights(void) {
  KeepStore *store = store_get();
  int16_t w = PBL_DISPLAY_WIDTH;
  if (s_menu_layer) {
    int16_t layer_w = layer_get_bounds(menu_layer_get_layer(s_menu_layer)).size.w;
    if (layer_w > 0) w = layer_w;
  }
  s_cached_menu_w = w;
  int16_t text_w = w - 44;
  GFont bold_font = fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD);
  GFont reg_font = fonts_get_system_font(FONT_KEY_GOTHIC_18);

  for (uint8_t i = 0; i < store->item_count && i < MAX_ITEMS; i++) {
    KeepItem *item = &store->items[i];
    GFont font = item->checked ? reg_font : bold_font;
    GSize text_size = graphics_text_layout_get_content_size(
        item->text, font, GRect(0, 0, text_w, 60),
        GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft);
    int16_t h = text_size.h + 18;
    if (h < 40) h = 40;
    if (h > 62) h = 62;
    s_item_heights[i] = (uint8_t)h;
  }
}

static int16_t menu_cell_height(MenuLayer *menu_layer, MenuIndex *cell_index, void *context) {
  (void)context;
  GRect layer_bounds = layer_get_bounds(menu_layer_get_layer(menu_layer));

  if (is_auth_or_empty_error_state()) {
    return layer_bounds.size.h;
  }

  if (cell_index->section == SECTION_ACTIONS) {
    return (PBL_DISPLAY_WIDTH >= 200) ? 40 : 34;
  }

  if (cell_index->section == SECTION_UNCHECKED && store_count_items(false) == 0) {
    return 64;
  }

  bool checked_filter = (cell_index->section == SECTION_CHECKED);
  int idx = store_find_nth_item_index(checked_filter, (uint8_t)cell_index->row);
  if (idx < 0 || idx >= MAX_ITEMS) return 40;

  if (s_cached_menu_w != layer_bounds.size.w) {
    recompute_item_heights();
  }
  return (s_item_heights[idx] > 0) ? (int16_t)s_item_heights[idx] : 40;
}

static void menu_draw_row(GContext *ctx, const Layer *cell_layer, MenuIndex *cell_index,
                          void *context) {
  (void)context;
  KeepStore *store = store_get();
  KeepTheme theme = palette_for_keep_color(store->active_color_id);
  GRect bounds = layer_get_bounds(cell_layer);
  bool selected = menu_cell_layer_is_highlighted(cell_layer);

  if (is_auth_or_empty_error_state()) {
    graphics_context_set_fill_color(ctx, GColorWhite);
    graphics_fill_rect(ctx, bounds, 0, GCornerNone);
    graphics_context_set_text_color(ctx, GColorBlack);

    const char *headline = (store->sync_status == STATUS_AUTH_REQUIRED)
                               ? "Sign in on phone"
                               : "Sync error";
    const char *subline = (store->sync_status == STATUS_AUTH_REQUIRED)
                              ? "Open RxDev Core to connect Google Keep"
                              : (store->status_message[0] ? store->status_message
                                                          : "Press Select to retry");
    int16_t mid_y = bounds.size.h / 2 - 26;
    graphics_draw_text(ctx, headline, fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                       GRect(10, mid_y, bounds.size.w - 20, 28),
                       GTextOverflowModeWordWrap, GTextAlignmentCenter, NULL);
    graphics_draw_text(ctx, subline, fonts_get_system_font(FONT_KEY_GOTHIC_18),
                       GRect(12, mid_y + 32, bounds.size.w - 24, 54),
                       GTextOverflowModeWordWrap, GTextAlignmentCenter, NULL);
    return;
  }

  // Section 0: Voice Add
  if (cell_index->section == SECTION_ACTIONS) {
    int16_t cy = bounds.size.h / 2;
    draw_plus_badge(ctx, GPoint(20, cy), selected, theme);
    graphics_context_set_text_color(ctx, selected ? GColorWhite : GColorBlack);
    graphics_draw_text(ctx, "Add by voice", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(38, cy - 12, bounds.size.w - 46, 24),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
    draw_touch_hold_bar(ctx, bounds, cell_index, selected, theme);
    return;
  }

  // Empty Unchecked Section
  if (cell_index->section == SECTION_UNCHECKED && store_count_items(false) == 0) {
    int16_t cy = bounds.size.h / 2;
    const char *msg = (store->sync_status == STATUS_SYNCING && store->item_count == 0)
                          ? "Syncing Keep..."
                          : "All done!";
    const char *hint = (store->sync_status == STATUS_SYNCING && store->item_count == 0)
                           ? "Fetching your list"
                           : "Hold Select or tap-hold to add";
    graphics_context_set_text_color(ctx, selected ? GColorWhite : GColorBlack);
    graphics_draw_text(ctx, msg, fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                       GRect(10, cy - 22, bounds.size.w - 20, 26),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    graphics_context_set_text_color(
        ctx, selected ? PBL_IF_COLOR_ELSE(GColorLightGray, GColorWhite)
                      : PBL_IF_COLOR_ELSE(GColorDarkGray, GColorBlack));
    graphics_draw_text(ctx, hint, fonts_get_system_font(FONT_KEY_GOTHIC_14),
                       GRect(10, cy + 6, bounds.size.w - 20, 18),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    draw_touch_hold_bar(ctx, bounds, cell_index, selected, theme);
    return;
  }

  bool checked_filter = (cell_index->section == SECTION_CHECKED);
  int idx = store_find_nth_item_index(checked_filter, (uint8_t)cell_index->row);
  if (idx < 0) return;

  KeepItem *item = &store->items[idx];
  bool is_checked = item->checked != 0;
  bool is_animating = (s_anim_item_idx == idx && item->hash == s_anim_item_hash);
  bool is_popping = (!is_animating && s_pop_anim != NULL && store_is_item_popping(item->hash));
  bool is_pusheen = (is_animating && s_anim_pusheen);

  int16_t pusheen_mouth_x = bounds.size.w + 10;
  if (is_pusheen) {
    int16_t start_x = bounds.size.w + 10;
    int16_t end_x = -76;
    pusheen_mouth_x = start_x + (int16_t)(((int32_t)(end_x - start_x) * s_anim_progress) / 1000);
  }

#ifdef PBL_COLOR
  if (is_popping && !selected && s_pop_progress < 860) {
    int16_t inset = (s_pop_progress < 320)
                        ? (int16_t)(6 - (s_pop_progress * 5) / 320)
                        : (int16_t)(1 + ((s_pop_progress - 320) * 5) / 540);
    if (inset < 1) inset = 1;
    GRect pop_bg = GRect(inset, 2, bounds.size.w - (inset * 2), bounds.size.h - 4);
    graphics_context_set_fill_color(
        ctx, (s_pop_progress < 360) ? GColorYellow : GColorPastelYellow);
    graphics_fill_rect(ctx, pop_bg, 6, GCornersAll);
    if (s_pop_progress < 620) {
      graphics_context_set_stroke_color(ctx, GColorYellow);
      graphics_context_set_stroke_width(ctx, 1);
      graphics_draw_round_rect(ctx, pop_bg, 6);
    }
  }
#endif

  // Custom rounded checkbox on left (or pop-scaled during live-sync arrival)
  int16_t box_size = 18;
  GRect box = GRect(10, (bounds.size.h - box_size) / 2, box_size, box_size);
  if (is_pusheen) {
    draw_checkbox(ctx, box, pusheen_mouth_x <= 22, selected, theme);
  } else if (is_animating) {
    draw_animated_checkbox(ctx, box, s_anim_checking, s_anim_progress, selected, theme);
  } else if (is_popping) {
    int16_t pop_size = 18;
    if (s_pop_progress < 360) {
      pop_size = (int16_t)(4 + (20 * s_pop_progress) / 360);
    } else if (s_pop_progress < 720) {
      pop_size = (int16_t)(24 - (9 * (s_pop_progress - 360)) / 360);
    } else {
      pop_size = (int16_t)(15 + (3 * (s_pop_progress - 720)) / 280);
    }
    int16_t cx = box.origin.x + box.size.w / 2;
    int16_t cy = box.origin.y + box.size.h / 2;
    GRect pop_box = GRect(cx - pop_size / 2, cy - pop_size / 2, pop_size, pop_size);
    draw_checkbox(ctx, pop_box, is_checked, selected, theme);

    if (s_pop_progress >= 180 && s_pop_progress <= 760) {
      GColor dot_c = selected ? GColorWhite : PBL_IF_COLOR_ELSE(GColorYellow, GColorBlack);
      graphics_context_set_fill_color(ctx, dot_c);
      graphics_fill_circle(ctx, GPoint(cx - 12, cy - 11), 2);
      graphics_fill_circle(ctx, GPoint(cx + 12, cy - 10), 2);
      graphics_fill_circle(ctx, GPoint(cx + 11, cy + 11), 2);
      graphics_fill_circle(ctx, GPoint(cx - 11, cy + 10), 1);
      graphics_fill_circle(ctx, GPoint(cx + 2, cy - 13), 1);
    }
  } else {
    draw_checkbox(ctx, box, is_checked, selected, theme);
  }

  // Item text
  GFont font = fonts_get_system_font(
      is_checked ? FONT_KEY_GOTHIC_18 : FONT_KEY_GOTHIC_18_BOLD);
#ifdef PBL_COLOR
  GColor text_color = selected
                          ? (is_checked ? GColorLightGray : GColorWhite)
                          : (is_checked ? GColorDarkGray : GColorBlack);
#else
  GColor text_color = selected ? GColorWhite : GColorBlack;
#endif
  graphics_context_set_text_color(ctx, text_color);

  int16_t pop_dx = 0;
  if (is_popping) {
    if (s_pop_progress < 420) {
      pop_dx = (int16_t)(14 - (16 * s_pop_progress) / 420);
    } else {
      pop_dx = (int16_t)(-2 + (2 * (s_pop_progress - 420)) / 580);
    }
  }

  int16_t text_x = 36 + pop_dx;
  int16_t text_w = bounds.size.w - 36 - 8;
  int16_t text_y = (bounds.size.h - 24) / 2;
  int16_t strike_w = 0;

  if (is_pusheen || is_animating || is_checked || bounds.size.h > 42) {
    GSize text_size = graphics_text_layout_get_content_size(
        item->text, font, GRect(0, 0, text_w, bounds.size.h - 4),
        GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft);
    text_y = (bounds.size.h - text_size.h) / 2 - 2;
    if (text_y < 4) text_y = 4;
    strike_w = text_size.w < text_w ? text_size.w : text_w;
  }
  int16_t strike_y = text_y + 12;

  if (is_pusheen) {
    char eaten_buf[MAX_TEXT_LEN];
    strncpy(eaten_buf, item->text, sizeof(eaten_buf) - 1);
    eaten_buf[sizeof(eaten_buf) - 1] = '\0';

    if (pusheen_mouth_x <= text_x) {
      eaten_buf[0] = '\0';
    } else if (pusheen_mouth_x < text_x + strike_w) {
      int16_t remain_w = pusheen_mouth_x - text_x;
      size_t len = strlen(eaten_buf);
      while (len > 0) {
        GSize cur_sz = graphics_text_layout_get_content_size(
            eaten_buf, font, GRect(0, 0, text_w, bounds.size.h - 4),
            GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft);
        if (cur_sz.w <= remain_w) break;
        // Trim one UTF-8 character from the right
        len--;
        while (len > 0 && (((unsigned char)eaten_buf[len]) & 0xC0) == 0x80) {
          len--;
        }
        eaten_buf[len] = '\0';
      }
    }

    if (eaten_buf[0] != '\0') {
      graphics_draw_text(ctx, eaten_buf, font,
                         GRect(text_x, text_y, text_w, bounds.size.h - text_y - 2),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
    }

    bool chomping = (pusheen_mouth_x <= text_x + strike_w + 8) &&
                    (pusheen_mouth_x >= text_x - 6);
    if (chomping && (((s_anim_progress / 40) & 1) == 0)) {
      int16_t bite_idx = s_anim_progress / 80;
      if (bite_idx != s_pusheen_last_bite_idx) {
        s_pusheen_last_bite_idx = bite_idx;
        vibes_enqueue_custom_pattern(s_pusheen_bite_pattern);
      }
    }
  } else {
    graphics_draw_text(ctx, item->text, font,
                       GRect(text_x, text_y, text_w, bounds.size.h - text_y - 2),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

    if (is_animating) {
    if (s_anim_checking) {
      int32_t lp = (s_anim_progress <= 140)
                       ? 0
                       : ((s_anim_progress >= 860)
                              ? 1000
                              : (((int32_t)(s_anim_progress - 140) * 1000) / 720));
      int16_t cur_w = (int16_t)((strike_w * lp) / 1000);
#ifdef PBL_COLOR
      GColor strike_color = selected ? theme.header_bg : GColorJaegerGreen;
      GColor spark_color = selected ? GColorWhite : GColorYellow;
#else
      GColor strike_color = text_color;
      GColor spark_color = text_color;
#endif
      if (cur_w > 0) {
        graphics_context_set_stroke_color(ctx, strike_color);
        graphics_context_set_stroke_width(ctx, 2);
        graphics_draw_line(ctx, GPoint(text_x, strike_y), GPoint(text_x + cur_w, strike_y));
      }
      if (lp > 40 && lp < 980) {
        int16_t tip_x = text_x + cur_w;
        graphics_context_set_fill_color(ctx, spark_color);
        graphics_fill_circle(ctx, GPoint(tip_x, strike_y), 2);
        graphics_context_set_stroke_color(ctx, spark_color);
        graphics_context_set_stroke_width(ctx, 1);
        graphics_draw_line(ctx, GPoint(tip_x + 1, strike_y - 2), GPoint(tip_x + 3, strike_y - 4));
        graphics_draw_line(ctx, GPoint(tip_x + 1, strike_y + 2), GPoint(tip_x + 3, strike_y + 4));
      } else if (lp >= 950) {
        int16_t end_x = text_x + strike_w;
        graphics_context_set_fill_color(ctx, spark_color);
        graphics_fill_circle(ctx, GPoint(end_x + 2, strike_y), 1);
        graphics_fill_circle(ctx, GPoint(end_x - 1, strike_y - 4), 1);
        graphics_fill_circle(ctx, GPoint(end_x - 1, strike_y + 4), 1);
      }
    } else {
      int32_t lp = (s_anim_progress >= 800)
                       ? 0
                       : (1000 - (((int32_t)s_anim_progress * 1000) / 800));
      int16_t cur_w = (int16_t)((strike_w * lp) / 1000);
      if (cur_w > 0) {
        graphics_context_set_stroke_color(ctx, text_color);
        graphics_context_set_stroke_width(ctx, 2);
        graphics_draw_line(ctx, GPoint(text_x, strike_y), GPoint(text_x + cur_w, strike_y));
      }
      if (lp > 40 && lp < 960) {
        graphics_context_set_fill_color(ctx, PBL_IF_COLOR_ELSE(theme.header_bg, text_color));
        graphics_fill_circle(ctx, GPoint(text_x + cur_w, strike_y), 2);
      }
    }
  } else if (is_checked) {
    // Crisp strikethrough for checked items (first line)
    graphics_context_set_stroke_color(ctx, text_color);
    graphics_context_set_stroke_width(ctx, 1);
    graphics_draw_line(ctx, GPoint(text_x, strike_y), GPoint(text_x + strike_w, strike_y));
  }
  }

  draw_touch_hold_bar(ctx, bounds, cell_index, selected, theme);
}

static void commit_pending_toggle_anim(void) {
  if (s_anim_item_idx < 0) return;
  int idx = s_anim_item_idx;
  uint32_t hash = s_anim_item_hash;
  s_anim_item_idx = -1;
  s_anim_item_hash = 0;
  s_anim_pusheen = false;
  s_pusheen_last_bite_idx = -1;
  s_anim_progress = 0;

  KeepStore *store = store_get();
  if (idx >= 0 && idx < (int)store->item_count && store->items[idx].hash == hash) {
    bool now_checked = store_toggle_item_at(idx);
    comm_send_toggle_item(store->active_list_hash, hash, now_checked);
  }
  if (s_window_alive) {
    ui_list_refresh();
  }
}

static void toggle_anim_update(Animation *anim, AnimationProgress progress) {
  (void)anim;
  s_anim_progress = (int16_t)(((int32_t)progress * 1000) / ANIMATION_NORMALIZED_MAX);
  if (s_menu_layer) {
    layer_mark_dirty(menu_layer_get_layer(s_menu_layer));
  }
  if (s_anim_pusheen && s_pusheen_layer) {
    layer_mark_dirty(s_pusheen_layer);
  }
}

static void toggle_anim_teardown(Animation *anim) {
  animation_destroy(anim);
  s_toggle_anim = NULL;
  if (s_pusheen_layer) {
    layer_mark_dirty(s_pusheen_layer);
  }
  commit_pending_toggle_anim();
}

static void draw_plus_sparkle(GContext *ctx, int16_t x, int16_t y, int16_t arm, GColor col) {
  if (arm <= 0) return;
  if (arm == 1) {
    graphics_context_set_fill_color(ctx, col);
    graphics_fill_circle(ctx, GPoint(x, y), 1);
    return;
  }
  graphics_context_set_stroke_color(ctx, col);
  graphics_context_set_stroke_width(ctx, 2);
  graphics_draw_line(ctx, GPoint(x - arm, y), GPoint(x + arm, y));
  graphics_draw_line(ctx, GPoint(x, y - arm), GPoint(x, y + arm));
}

static void draw_autoscroll_loop_badge(GContext *ctx, GRect bounds) {
  KeepStore *store = store_get();
  KeepTheme theme = palette_for_keep_color(store->active_color_id);
  int16_t t = s_as_loop_progress; // 0..1000
  int16_t cx = (int16_t)(bounds.size.w / 2);
  int16_t start_y = (int16_t)(bounds.size.h - 26);
  int16_t end_y = 28;

#ifdef PBL_COLOR
  GColor fill = theme.header_bg;
  GColor fg = theme.header_fg;
  GColor wing_fill = GColorWhite;
  GColor outline = GColorBlack;
  GColor spark = theme.accent;
#else
  GColor fill = GColorBlack;
  GColor fg = GColorWhite;
  GColor wing_fill = GColorWhite;
  GColor outline = GColorBlack;
  GColor spark = GColorBlack;
#endif

  int16_t cy = start_y;
  int16_t r = 18;
  bool show_wings = false;
  bool flap_up = false;

  if (t < 180) {
    // Beat 1: Springy overshoot pop-in at bottom + cute wind-up crouch
    int16_t p = (int16_t)((t * 1000) / 180);
    if (p < 550) {
      r = (int16_t)(4 + (18 * p) / 550);
    } else {
      r = (int16_t)(22 - (4 * (p - 550)) / 450);
    }
    cy = (int16_t)(start_y + (p > 450 ? 3 : 0));

    // Little comic wind-up marks beside base before lifting off
    graphics_context_set_stroke_color(ctx, outline);
    graphics_context_set_stroke_width(ctx, 2);
    graphics_draw_line(ctx, GPoint(cx - r - 6, cy + 4), GPoint(cx - r - 2, cy + 8));
    graphics_draw_line(ctx, GPoint(cx + r + 6, cy + 4), GPoint(cx + r + 2, cy + 8));
  } else if (t <= 800) {
    // Beat 2: Cheerful winged medallion swooping up to the top!
    int16_t fly_t = (int16_t)(((t - 180) * 1000) / 620);
    int16_t e = as_ease_in_out(fly_t);
    cy = (int16_t)(start_y + (((int32_t)(end_y - start_y) * e) / 1000));
    r = 18;
    show_wings = true;
    flap_up = (((t / 90) & 1) == 0);

    // Staggered wavy/dashed wind ribbons + trailing dots underneath
    int16_t len_a = 18;
    int16_t len_b = 26;
    graphics_context_set_stroke_color(ctx, spark);
    graphics_context_set_stroke_width(ctx, 2);
    graphics_draw_line(ctx, GPoint(cx - 12, cy + r + 4), GPoint(cx - 12, cy + r + 4 + len_a));
    graphics_draw_line(ctx, GPoint(cx,      cy + r + 5), GPoint(cx,      cy + r + 5 + len_b));
    graphics_draw_line(ctx, GPoint(cx + 12, cy + r + 4), GPoint(cx + 12, cy + r + 4 + len_a));
    graphics_context_set_fill_color(ctx, spark);
    graphics_fill_circle(ctx, GPoint(cx - 12, cy + r + 4 + len_a + 6), 2);
    graphics_fill_circle(ctx, GPoint(cx,      cy + r + 5 + len_b + 7), 2);
    graphics_fill_circle(ctx, GPoint(cx + 12, cy + r + 4 + len_a + 6), 2);

    // Hand-drawn '+' sparkles popping along the wake
    int16_t arm = (fly_t < 500) ? 4 : 3;
    draw_plus_sparkle(ctx, (int16_t)(cx - 28), (int16_t)(cy + 14), arm, spark);
    draw_plus_sparkle(ctx, (int16_t)(cx + 28), (int16_t)(cy + 6), (int16_t)(arm > 2 ? arm - 1 : 2), spark);
    if (fly_t > 250) {
      draw_plus_sparkle(ctx, (int16_t)(cx - 20), (int16_t)(cy + 36), 2, spark);
    }
  } else {
    // Beat 3: Cheerful top bounce + expanding ring + 4-corner sparkle burst
    int16_t p = (int16_t)(((t - 800) * 1000) / 200);
    cy = end_y;
    r = (p < 400)
            ? (int16_t)(18 + (3 * p) / 400)
            : (int16_t)(21 - (15 * (p - 400)) / 600);
    if (r < 5) r = 5;

    // Expanding pop ring
    int16_t ring_r = (int16_t)(18 + (16 * p) / 1000);
    graphics_context_set_stroke_color(ctx, spark);
    graphics_context_set_stroke_width(ctx, 2);
    graphics_draw_circle(ctx, GPoint(cx, cy), ring_r);

    // 4-corner '+' sparkle burst
    int16_t off = (int16_t)(18 + (14 * p) / 1000);
    int16_t sarm = (p < 550) ? 4 : 2;
    draw_plus_sparkle(ctx, (int16_t)(cx - off), (int16_t)(cy - off / 2), sarm, spark);
    draw_plus_sparkle(ctx, (int16_t)(cx + off), (int16_t)(cy - off / 2), sarm, spark);
    draw_plus_sparkle(ctx, (int16_t)(cx - off), (int16_t)(cy + off / 2), (int16_t)(sarm > 2 ? sarm - 1 : 1), spark);
    draw_plus_sparkle(ctx, (int16_t)(cx + off), (int16_t)(cy + off / 2), (int16_t)(sarm > 2 ? sarm - 1 : 1), spark);
  }

  // Cute flapping side wings during flight
  if (show_wings) {
    int16_t dy_tip = flap_up ? -11 : 7;
    int16_t dy_mid = flap_up ? -4 : 5;
    GPoint lw[3] = {
      { (int16_t)(cx - r + 2), (int16_t)(cy - 2) },
      { (int16_t)(cx - r - 13), (int16_t)(cy + dy_tip) },
      { (int16_t)(cx - r - 6), (int16_t)(cy + dy_mid + 5) },
    };
    GPoint rw[3] = {
      { (int16_t)(cx + r - 2), (int16_t)(cy - 2) },
      { (int16_t)(cx + r + 13), (int16_t)(cy + dy_tip) },
      { (int16_t)(cx + r + 6), (int16_t)(cy + dy_mid + 5) },
    };
    GPathInfo linfo = { .num_points = 3, .points = lw };
    GPathInfo rinfo = { .num_points = 3, .points = rw };
    GPath *lp = gpath_create(&linfo);
    GPath *rp = gpath_create(&rinfo);
    if (lp) {
      graphics_context_set_fill_color(ctx, wing_fill);
      gpath_draw_filled(ctx, lp);
      graphics_context_set_stroke_color(ctx, outline);
      graphics_context_set_stroke_width(ctx, 2);
      gpath_draw_outline(ctx, lp);
      gpath_destroy(lp);
    }
    if (rp) {
      graphics_context_set_fill_color(ctx, wing_fill);
      gpath_draw_filled(ctx, rp);
      graphics_context_set_stroke_color(ctx, outline);
      graphics_context_set_stroke_width(ctx, 2);
      gpath_draw_outline(ctx, rp);
      gpath_destroy(rp);
    }
  }

  // Medallion circle (theme-filled, crisp dark outline)
  graphics_context_set_fill_color(ctx, fill);
  graphics_fill_circle(ctx, GPoint(cx, cy), r);
  graphics_context_set_stroke_color(ctx, outline);
  graphics_context_set_stroke_width(ctx, 2);
  graphics_draw_circle(ctx, GPoint(cx, cy), r);

  // Bold curved loop-to-top arrow inside medallion
  if (r >= 10) {
    int16_t ah = (int16_t)(r / 2);
    graphics_context_set_stroke_color(ctx, fg);
    graphics_context_set_stroke_width(ctx, 2);
    graphics_draw_line(ctx, GPoint(cx + 4, cy + ah - 2), GPoint(cx + 4, cy - ah + 1));
    graphics_draw_line(ctx, GPoint(cx - 5, cy + ah - 2), GPoint(cx + 4, cy + ah - 2));
    graphics_draw_line(ctx, GPoint(cx - 5, cy + ah - 2), GPoint(cx - 5, cy));
    graphics_draw_line(ctx, GPoint(cx + 4, cy - ah + 1), GPoint(cx - 1, cy - ah + 6));
    graphics_draw_line(ctx, GPoint(cx + 4, cy - ah + 1), GPoint(cx + 9, cy - ah + 6));
  }
}

static void pusheen_overlay_update_proc(Layer *layer, GContext *ctx) {
  GRect bounds = layer_get_bounds(layer);
  if (s_as_phase == AS_LOOP_TO_TOP) {
    draw_autoscroll_loop_badge(ctx, bounds);
  }
  if (!s_toggle_anim || !s_anim_pusheen || s_anim_item_idx < 0 || !s_menu_layer) {
    return;
  }
  KeepStore *store = store_get();
  if (s_anim_item_idx >= (int)store->item_count ||
      store->items[s_anim_item_idx].hash != s_anim_item_hash) {
    return;
  }
  int16_t y = 0;
  int16_t found_y = -1;
  int16_t found_h = 40;
  uint16_t found_section = 0;
  uint16_t found_row = 0;

  uint16_t sections = menu_num_sections(s_menu_layer, NULL);
  for (uint16_t s = 0; s < sections && found_y < 0; s++) {
    y += menu_header_height(s_menu_layer, s, NULL);
    uint16_t rows = menu_num_rows(s_menu_layer, s, NULL);
    for (uint16_t r = 0; r < rows; r++) {
      MenuIndex mi = MenuIndex(s, r);
      int16_t rh = menu_cell_height(s_menu_layer, &mi, NULL);
      if (s == SECTION_UNCHECKED || s == SECTION_CHECKED) {
        int item_idx = store_find_nth_item_index(s == SECTION_CHECKED, (uint8_t)r);
        if (item_idx == s_anim_item_idx) {
          found_y = y;
          found_h = rh;
          found_section = s;
          found_row = r;
          break;
        }
      }
      y += rh;
    }
  }
  if (found_y < 0) return;

  ScrollLayer *sl = menu_layer_get_scroll_layer(s_menu_layer);
  int16_t offset_y = scroll_layer_get_content_offset(sl).y;
  int16_t row_cy = found_y + offset_y + (found_h / 2);

  MenuIndex sel = menu_layer_get_selected_index(s_menu_layer);
  bool selected = (sel.section == found_section && sel.row == found_row);

  int16_t start_x = bounds.size.w + 10;
  int16_t end_x = -76;
  int16_t mouth_x = start_x + (int16_t)(((int32_t)(end_x - start_x) * s_anim_progress) / 1000);

  int16_t text_x = 36;
  int16_t text_w = bounds.size.w - 36 - 8;
  GFont font = fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD);
  GSize text_size = graphics_text_layout_get_content_size(
      store->items[s_anim_item_idx].text, font, GRect(0, 0, text_w, found_h - 4),
      GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft);
  int16_t strike_w = text_size.w < text_w ? text_size.w : text_w;
  bool chomping = (mouth_x <= text_x + strike_w + 8) && (mouth_x >= text_x - 6);

  ui_pusheen_draw(ctx, mouth_x, row_cy, s_anim_progress, chomping, selected);
}

static const AnimationImplementation s_toggle_anim_impl = {
  .update = toggle_anim_update,
  .teardown = toggle_anim_teardown,
};

static void pop_anim_update(Animation *anim, AnimationProgress progress) {
  (void)anim;
  s_pop_progress = (int16_t)(((int32_t)progress * 1000) / ANIMATION_NORMALIZED_MAX);
  if (s_menu_layer) {
    layer_mark_dirty(menu_layer_get_layer(s_menu_layer));
  }
}

static void pop_anim_teardown(Animation *anim) {
  animation_destroy(anim);
  s_pop_anim = NULL;
  s_pop_progress = 1000;
  store_clear_pop_items();
  if (s_menu_layer) {
    layer_mark_dirty(menu_layer_get_layer(s_menu_layer));
  }
}

static const AnimationImplementation s_pop_anim_impl = {
  .update = pop_anim_update,
  .teardown = pop_anim_teardown,
};

static void activate_list_row(MenuIndex cell_index) {
  KeepStore *store = store_get();

  if (is_auth_or_empty_error_state()) {
    store_set_status(STATUS_SYNCING, "Retrying...");
    comm_send_init(store->active_list_hash);
    ui_list_refresh();
    return;
  }

  if (cell_index.section == SECTION_ACTIONS) {
    start_voice_add();
    return;
  }

  if (cell_index.section == SECTION_UNCHECKED && store_count_items(false) == 0) {
    start_voice_add();
    return;
  }

  bool checked_filter = (cell_index.section == SECTION_CHECKED);
  int idx = store_find_nth_item_index(checked_filter, (uint8_t)cell_index.row);
  if (idx < 0) return;

  if (s_toggle_anim) {
    animation_unschedule(s_toggle_anim);
    idx = store_find_nth_item_index(checked_filter, (uint8_t)cell_index.row);
    if (idx < 0) return;
  }

  s_anim_item_idx = idx;
  s_anim_item_hash = store->items[idx].hash;
  s_anim_checking = (store->items[idx].checked == 0);
  uint16_t bps = store->kitty_chance_bps;
  s_anim_pusheen = (s_anim_checking && bps > 0 && ((uint16_t)(rand() % 10000) < bps));
  s_pusheen_last_bite_idx = -1;
  s_anim_progress = 0;

  if (s_anim_pusheen) {
    vibes_enqueue_custom_pattern(s_pusheen_vibe_pattern);
  } else if (s_anim_checking) {
    vibes_enqueue_custom_pattern(s_check_vibe_pattern);
  }

  s_toggle_anim = animation_create();
  if (s_toggle_anim) {
    animation_set_duration(s_toggle_anim,
                           s_anim_pusheen ? PUSHEEN_ANIM_DURATION_MS : TOGGLE_ANIM_DURATION_MS);
    animation_set_curve(s_toggle_anim,
                        s_anim_pusheen ? AnimationCurveLinear : AnimationCurveEaseInOut);
    animation_set_implementation(s_toggle_anim, &s_toggle_anim_impl);
    animation_schedule(s_toggle_anim);
  } else {
    commit_pending_toggle_anim();
  }
}

static void menu_selection_changed_cb(MenuLayer *menu_layer, MenuIndex new_index,
                                      MenuIndex old_index, void *context) {
  (void)menu_layer;
  (void)new_index;
  (void)old_index;
  (void)context;
  mark_backlight_active(BACKLIGHT_EST_WINDOW_MS);
  if (s_as_phase != AS_IDLE) {
    stop_autoscroll(false);
  }
}

static void menu_select_cb(MenuLayer *menu_layer, MenuIndex *cell_index, void *context) {
  (void)menu_layer;
  (void)context;
  mark_backlight_active(BACKLIGHT_EST_WINDOW_MS);
  if (s_as_phase != AS_IDLE) {
    stop_autoscroll(false);
    return;
  }
  if (!cell_index) return;
  activate_list_row(*cell_index);
}

static void menu_select_long_cb(MenuLayer *menu_layer, MenuIndex *cell_index, void *context) {
  (void)menu_layer;
  (void)cell_index;
  (void)context;
  mark_backlight_active(BACKLIGHT_EST_WINDOW_MS);
  if (s_as_phase != AS_IDLE) {
    stop_autoscroll(false);
    return;
  }
  start_voice_add();
}

#if PBL_API_EXISTS(touch_service_subscribe)
static int16_t list_total_content_height(void) {
  if (!s_menu_layer) return 0;
  int16_t y = 0;
  uint16_t sections = menu_num_sections(s_menu_layer, NULL);
  for (uint16_t s = 0; s < sections; s++) {
    y += menu_header_height(s_menu_layer, s, NULL);
    uint16_t rows = menu_num_rows(s_menu_layer, s, NULL);
    for (uint16_t r = 0; r < rows; r++) {
      MenuIndex idx = MenuIndex(s, r);
      y += menu_cell_height(s_menu_layer, &idx, NULL);
    }
  }
  return y;
}

static bool hit_test_list_row(int16_t content_y, MenuIndex *out_idx) {
  if (!s_menu_layer || !out_idx || content_y < 0) return false;
  int16_t y = 0;
  uint16_t sections = menu_num_sections(s_menu_layer, NULL);
  for (uint16_t s = 0; s < sections; s++) {
    int16_t hh = menu_header_height(s_menu_layer, s, NULL);
    if (content_y < y + hh) {
      return false;
    }
    y += hh;
    uint16_t rows = menu_num_rows(s_menu_layer, s, NULL);
    for (uint16_t r = 0; r < rows; r++) {
      MenuIndex idx = MenuIndex(s, r);
      int16_t rh = menu_cell_height(s_menu_layer, &idx, NULL);
      if (content_y < y + rh) {
        *out_idx = idx;
        return true;
      }
      y += rh;
    }
  }
  return false;
}

static void cancel_touch_hold(void) {
  bool was_drawing = (s_hold_anim != NULL);
  if (s_hold_delay_timer) {
    app_timer_cancel(s_hold_delay_timer);
    s_hold_delay_timer = NULL;
  }
  s_hold_anim_finished = false;
  if (s_hold_anim) {
    animation_unschedule(s_hold_anim);
  }
  s_hold_progress = 0;
  if (was_drawing && s_menu_layer) {
    layer_mark_dirty(menu_layer_get_layer(s_menu_layer));
  }
}

static void hold_anim_update(Animation *anim, AnimationProgress progress) {
  (void)anim;
  s_hold_anim_finished = (progress == ANIMATION_NORMALIZED_MAX);
  s_hold_progress = (int16_t)(((int32_t)progress * 1000) / ANIMATION_NORMALIZED_MAX);
  if (s_menu_layer) {
    layer_mark_dirty(menu_layer_get_layer(s_menu_layer));
  }
}

static void hold_anim_teardown(Animation *anim) {
  bool should_fire = (s_hold_anim_finished && s_touch_active && !s_touch_dragging &&
                      s_touch_has_row && !s_touch_hold_fired);
  MenuIndex target_row = s_touch_row;
  animation_destroy(anim);
  s_hold_anim = NULL;
  s_hold_progress = 0;
  s_hold_anim_finished = false;
  if (s_menu_layer) {
    layer_mark_dirty(menu_layer_get_layer(s_menu_layer));
  }

  if (should_fire && s_window_alive && s_menu_layer) {
    s_touch_hold_fired = true;
    menu_layer_set_selected_index(s_menu_layer, target_row, MenuRowAlignNone, false);
    activate_list_row(target_row);
  }
}

static const AnimationImplementation s_hold_anim_impl = {
  .update = hold_anim_update,
  .teardown = hold_anim_teardown,
};

static void hold_delay_timer_cb(void *context) {
  (void)context;
  s_hold_delay_timer = NULL;
  if (!s_window_alive || !s_touch_active || s_touch_dragging || !s_touch_has_row || !s_menu_layer) {
    return;
  }
  s_hold_progress = 0;
  s_hold_anim_finished = false;
  s_hold_anim = animation_create();
  if (s_hold_anim) {
    animation_set_duration(s_hold_anim, TOUCH_HOLD_ANIM_DURATION_MS);
    animation_set_curve(s_hold_anim, AnimationCurveLinear);
    animation_set_implementation(s_hold_anim, &s_hold_anim_impl);
    animation_schedule(s_hold_anim);
  } else {
    s_touch_hold_fired = true;
    menu_layer_set_selected_index(s_menu_layer, s_touch_row, MenuRowAlignNone, false);
    activate_list_row(s_touch_row);
  }
}

static void list_touch_handler(const TouchEvent *event, void *context) {
  (void)context;
  if (!event || !s_window_alive || !s_menu_layer || ui_loading_is_visible()) return;

  switch (event->type) {
    case TouchEvent_Touchdown: {
      mark_backlight_active(BACKLIGHT_EST_WINDOW_MS);
      if (s_as_phase != AS_IDLE) {
        stop_autoscroll(true);
        s_as_swallow_touch = true;
        return;
      }
      s_as_swallow_touch = false;
      cancel_touch_hold();
      s_touch_active = false;
      s_touch_dragging = false;
      s_touch_hold_fired = false;
      s_touch_has_row = false;

      if (event->non_navigational) return;
      int16_t hdr_h = ui_header_height();
      if (event->y < hdr_h) return;

      ScrollLayer *sl = menu_layer_get_scroll_layer(s_menu_layer);
      GRect bounds = layer_get_bounds(menu_layer_get_layer(s_menu_layer));
      int16_t total_h = scroll_layer_get_content_size(sl).h;
      if (total_h <= 0) {
        total_h = list_total_content_height();
      }
      s_touch_min_offset_y = (total_h > bounds.size.h) ? (bounds.size.h - total_h) : 0;

      s_touch_start_x = event->x;
      s_touch_start_y = event->y;
      s_touch_start_offset_y = scroll_layer_get_content_offset(sl).y;
      s_touch_last_offset_y = s_touch_start_offset_y;
      s_touch_prev_y = event->y;
      s_touch_prev_ms = list_now_ms();
      s_touch_vel_px_s = 0;

      int16_t content_y = (event->y - hdr_h) - s_touch_start_offset_y;
      s_touch_has_row = hit_test_list_row(content_y, &s_touch_row);
      s_touch_active = true;
      if (s_touch_has_row) {
        s_hold_delay_timer = app_timer_register(TOUCH_HOLD_FEEDBACK_DELAY_MS,
                                                hold_delay_timer_cb, NULL);
      }
      break;
    }
    case TouchEvent_PositionUpdate: {
      if (s_as_swallow_touch) return;
      if (!s_touch_active || s_touch_hold_fired) return;
      int32_t now_ms = list_now_ms();
      int32_t dt = now_ms - s_touch_prev_ms;
      if (dt >= 8 && dt <= 200) {
        int32_t inst_vel = ((int32_t)(event->y - s_touch_prev_y) * 1000) / dt;
        s_touch_vel_px_s = (s_touch_vel_px_s + (inst_vel * 2)) / 3;
      }
      s_touch_prev_y = event->y;
      s_touch_prev_ms = now_ms;

      int16_t dx = event->x - s_touch_start_x;
      int16_t dy = event->y - s_touch_start_y;
      int16_t abs_dx = dx < 0 ? -dx : dx;
      int16_t abs_dy = dy < 0 ? -dy : dy;

      if (!s_touch_dragging && (abs_dx >= TOUCH_DRAG_SLOP_PX || abs_dy >= TOUCH_DRAG_SLOP_PX)) {
        s_touch_dragging = true;
        cancel_touch_hold();
      }
      if (s_touch_dragging) {
        int16_t new_y = s_touch_start_offset_y + dy;
        if (new_y > 0) new_y = 0;
        if (new_y < s_touch_min_offset_y) new_y = s_touch_min_offset_y;
        if (new_y != s_touch_last_offset_y) {
          s_touch_last_offset_y = new_y;
          ScrollLayer *sl = menu_layer_get_scroll_layer(s_menu_layer);
          scroll_layer_set_content_offset(sl, GPoint(0, new_y), false);
        }
      }
      break;
    }
    case TouchEvent_Liftoff:
    default: {
      if (s_as_swallow_touch) {
        s_as_swallow_touch = false;
        return;
      }
      bool was_dragging = (s_touch_active && s_touch_dragging);
      // Clear s_touch_active before cancel_touch_hold so teardown never triggers on liftoff.
      s_touch_active = false;
      s_touch_dragging = false;
      s_touch_hold_fired = false;
      s_touch_has_row = false;
      cancel_touch_hold();

      if (was_dragging && s_menu_layer) {
        int32_t abs_vel = s_touch_vel_px_s < 0 ? -s_touch_vel_px_s : s_touch_vel_px_s;
        if ((list_now_ms() - s_touch_prev_ms) < 120 && abs_vel >= 120) {
          int32_t glide_dy = (s_touch_vel_px_s * 220) / 1000;
          if (glide_dy > 260) glide_dy = 260;
          if (glide_dy < -260) glide_dy = -260;
          int16_t target_y = (int16_t)(s_touch_last_offset_y + glide_dy);
          if (target_y > 0) target_y = 0;
          if (target_y < s_touch_min_offset_y) target_y = s_touch_min_offset_y;
          if (target_y != s_touch_last_offset_y) {
            ScrollLayer *sl = menu_layer_get_scroll_layer(s_menu_layer);
            scroll_layer_set_content_offset(sl, GPoint(0, target_y), true);
          }
        }
      }
      break;
    }
  }
}

static void list_reset_and_unsubscribe_touch(void) {
  s_touch_active = false;
  s_touch_dragging = false;
  s_touch_hold_fired = false;
  s_touch_has_row = false;
  cancel_touch_hold();
  touch_service_unsubscribe();
}
#endif

static void list_loading_noop_cb(ClickRecognizerRef recognizer, void *context) {
  (void)recognizer;
  (void)context;
}

static void list_back_click_cb(ClickRecognizerRef recognizer, void *context) {
  (void)recognizer;
  (void)context;
  mark_backlight_active(BACKLIGHT_EST_WINDOW_MS);
  if (s_as_phase != AS_IDLE) {
    stop_autoscroll(false);
    return;
  }
  if (ui_loading_is_visible()) {
    ui_loading_cancel();
    return;
  }
  window_stack_pop(true);
}

static void list_click_config_provider(void *context) {
  if (ui_loading_is_visible()) {
    window_single_click_subscribe(BUTTON_ID_UP, list_loading_noop_cb);
    window_single_click_subscribe(BUTTON_ID_DOWN, list_loading_noop_cb);
    window_single_click_subscribe(BUTTON_ID_SELECT, list_loading_noop_cb);
  } else if (s_menu_ccp) {
    s_menu_ccp(context);
  }
  window_single_click_subscribe(BUTTON_ID_BACK, list_back_click_cb);
}

static void window_load(Window *window) {
  window_set_background_color(window, GColorWhite);
  Layer *root = window_get_root_layer(window);
  GRect bounds = layer_get_bounds(root);
  int16_t hdr_h = ui_header_height();

  s_header_layer = layer_create(GRect(0, 0, bounds.size.w, hdr_h));
  layer_set_update_proc(s_header_layer, header_update_proc);
  layer_add_child(root, s_header_layer);
  ui_header_register_layer(s_header_layer);

  s_menu_layer = menu_layer_create(GRect(0, hdr_h, bounds.size.w, bounds.size.h - hdr_h));
  menu_layer_set_callbacks(s_menu_layer, NULL, (MenuLayerCallbacks){
    .get_num_sections = menu_num_sections,
    .get_num_rows = menu_num_rows,
    .get_header_height = menu_header_height,
    .draw_header = menu_draw_header,
    .get_cell_height = menu_cell_height,
    .draw_row = menu_draw_row,
    .select_click = menu_select_cb,
    .select_long_click = menu_select_long_cb,
    .selection_changed = menu_selection_changed_cb,
  });
#ifdef PBL_COLOR
  menu_layer_set_normal_colors(s_menu_layer, GColorWhite, GColorBlack);
  menu_layer_set_highlight_colors(s_menu_layer, GColorOxfordBlue, GColorWhite);
#endif

  menu_layer_set_click_config_onto_window(s_menu_layer, window);
  s_menu_ccp = window_get_click_config_provider(window);
  s_menu_ccp_ctx = window_get_click_config_context(window);
  window_set_click_config_provider_with_context(window, list_click_config_provider, s_menu_ccp_ctx);

  layer_add_child(root, menu_layer_get_layer(s_menu_layer));

  s_pusheen_layer = layer_create(GRect(0, hdr_h, bounds.size.w, bounds.size.h - hdr_h));
  layer_set_update_proc(s_pusheen_layer, pusheen_overlay_update_proc);
  layer_add_child(root, s_pusheen_layer);

  recompute_item_heights();
  menu_layer_reload_data(s_menu_layer);

  // If we already have cached unchecked items, jump cursor straight to the first item!
  if (store_count_items(false) > 0) {
    menu_layer_set_selected_index(s_menu_layer, MenuIndex(SECTION_UNCHECKED, 0),
                                  MenuRowAlignTop, false);
  }

#ifdef PBL_MICROPHONE
  s_dictation_session = dictation_session_create(MAX_TEXT_LEN, dictation_cb, NULL);
  if (s_dictation_session) {
    dictation_session_enable_confirmation(s_dictation_session, true);
  }
#endif
  s_window_alive = true;
  s_last_rendered_list_hash = store_get()->active_list_hash;
  s_last_rendered_item_count = store_get()->item_count;
  s_last_pop_seq = store_get_pop_seq();
  ui_header_update_sync_anim();
  ui_loading_attach_to_window(window);
}

static void window_appear(Window *window) {
  (void)window;
  mark_backlight_active(BACKLIGHT_EST_WINDOW_MS);
  accel_tap_service_subscribe(list_accel_tap_handler);
#if PBL_API_EXISTS(touch_service_subscribe)
  touch_service_subscribe(list_touch_handler, NULL);
#endif
}

static void window_disappear(Window *window) {
  (void)window;
  stop_autoscroll(false);
  accel_tap_service_unsubscribe();
#if PBL_API_EXISTS(touch_service_subscribe)
  s_as_swallow_touch = false;
  list_reset_and_unsubscribe_touch();
#endif
}

static void window_unload(Window *window) {
  (void)window;
  s_window_alive = false;
  stop_autoscroll(false);
  accel_tap_service_unsubscribe();
#if PBL_API_EXISTS(touch_service_subscribe)
  s_as_swallow_touch = false;
  list_reset_and_unsubscribe_touch();
#endif
  if (s_toggle_anim) {
    animation_unschedule(s_toggle_anim);
  }
  if (s_pop_anim) {
    animation_unschedule(s_pop_anim);
  }
  ui_loading_detach_from_window(window);
  s_menu_ccp = NULL;
  s_menu_ccp_ctx = NULL;
  ui_header_unregister_layer(s_header_layer);
#ifdef PBL_MICROPHONE
  if (s_dictation_session) {
    dictation_session_destroy(s_dictation_session);
    s_dictation_session = NULL;
  }
#endif
  if (s_pusheen_layer) {
    layer_destroy(s_pusheen_layer);
    s_pusheen_layer = NULL;
  }
  menu_layer_destroy(s_menu_layer);
  s_menu_layer = NULL;
  layer_destroy(s_header_layer);
  s_header_layer = NULL;
}

void ui_list_push(bool animated) {
  if (!s_window) {
    s_window = window_create();
#if PBL_API_EXISTS(window_set_touch_bridge_disabled)
    window_set_touch_bridge_disabled(s_window, true);
#endif
    window_set_window_handlers(s_window, (WindowHandlers){
      .load = window_load,
      .appear = window_appear,
      .disappear = window_disappear,
      .unload = window_unload,
    });
  }
  if (window_stack_contains_window(s_window)) {
    ui_list_refresh();
  } else {
    window_stack_push(s_window, animated);
  }
}

void ui_list_deinit(void) {
  if (s_window) {
    window_destroy(s_window);
    s_window = NULL;
  }
}

void ui_list_refresh(void) {
  ui_header_update_sync_anim();
  if (s_menu_layer && !s_toggle_anim) {
    KeepStore *store = store_get();
    MenuIndex prev = menu_layer_get_selected_index(s_menu_layer);
    bool list_changed = (store->active_list_hash != s_last_rendered_list_hash);
    bool loaded_first_items = (s_last_rendered_item_count == 0 && store->item_count > 0);
    if (list_changed) {
      stop_autoscroll(false);
    }
    recompute_item_heights();
    menu_layer_reload_data(s_menu_layer);
    if ((list_changed || (loaded_first_items && prev.section == SECTION_ACTIONS && prev.row == 0)) &&
        store_count_items(false) > 0) {
      menu_layer_set_selected_index(s_menu_layer, MenuIndex(SECTION_UNCHECKED, 0),
                                    MenuRowAlignTop, false);
    }

    uint32_t cur_pop_seq = store_get_pop_seq();
    if (list_changed || loaded_first_items) {
      if (s_pop_anim) {
        animation_unschedule(s_pop_anim);
      }
      store_clear_pop_items();
      s_last_pop_seq = cur_pop_seq;
    } else if (s_window_alive && cur_pop_seq != s_last_pop_seq && store_get_pop_count() > 0) {
      s_last_pop_seq = cur_pop_seq;
      if (s_pop_anim) {
        animation_unschedule(s_pop_anim);
      }
      s_pop_progress = 0;
      s_pop_anim = animation_create();
      if (s_pop_anim) {
        animation_set_duration(s_pop_anim, POP_ANIM_DURATION_MS);
        animation_set_curve(s_pop_anim, AnimationCurveEaseOut);
        animation_set_implementation(s_pop_anim, &s_pop_anim_impl);
        animation_schedule(s_pop_anim);
        vibes_enqueue_custom_pattern(s_pop_vibe_pattern);
      } else {
        s_pop_progress = 1000;
        store_clear_pop_items();
      }
    }

    s_last_rendered_list_hash = store->active_list_hash;
    s_last_rendered_item_count = store->item_count;
  }
  ui_picker_refresh();
}

void ui_list_restore_click_config(void) {
  if (s_window && s_menu_layer && s_window_alive) {
    window_set_click_config_provider_with_context(s_window, list_click_config_provider, s_menu_ccp_ctx);
    if (s_header_layer) {
      layer_mark_dirty(s_header_layer);
    }
  }
}
