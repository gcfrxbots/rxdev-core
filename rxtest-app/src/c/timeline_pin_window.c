#include "timeline_pin_window.h"
#include <stdio.h>
#include <string.h>

#define EMERY_W 200
#define EMERY_H 228
#define STATUS_BAR_H 20

static Window *s_win = NULL;
static Layer *s_layer = NULL;
static AppTimer *s_anim_timer = NULL;

static TimelineIterDirection s_dir = TimelineIterDirectionFuture;
static int s_idx = 0;
static PinDismissCb s_dismiss_cb = NULL;

static int16_t s_card_x = 18; // bounce-in from right (-TIMELINE_CARD_MARGIN feel)
static bool s_popping = false;
static bool s_menu_open = false;
static int s_menu_sel = 0;
static bool s_muted = false;

void timeline_draw_pin_icon(GContext *ctx, int16_t cx, int16_t cy, TimelinePinIcon icon, GColor stroke, GColor accent) {
  graphics_context_set_stroke_color(ctx, stroke);
  graphics_context_set_fill_color(ctx, accent);
  graphics_context_set_stroke_width(ctx, 2);

  switch (icon) {
    case TimelineIconSunrise:
    case TimelineIconSunset: {
      // PebbleOS horizon + half-sun + rays
      graphics_draw_line(ctx, GPoint(cx - 10, cy + 4), GPoint(cx + 10, cy + 4));
      graphics_draw_arc(ctx, GRect(cx - 6, cy - 2, 12, 12), GOvalScaleModeFitCircle,
                        DEG_TO_TRIGANGLE(270), DEG_TO_TRIGANGLE(90));
      graphics_draw_line(ctx, GPoint(cx, cy - 8), GPoint(cx, cy - 5));
      graphics_draw_line(ctx, GPoint(cx - 8, cy - 4), GPoint(cx - 5, cy - 2));
      graphics_draw_line(ctx, GPoint(cx + 8, cy - 4), GPoint(cx + 5, cy - 2));
      break;
    }
    case TimelineIconWeatherSun: {
      graphics_draw_circle(ctx, GPoint(cx, cy), 5);
      graphics_draw_line(ctx, GPoint(cx, cy - 9), GPoint(cx, cy - 7));
      graphics_draw_line(ctx, GPoint(cx, cy + 7), GPoint(cx, cy + 9));
      graphics_draw_line(ctx, GPoint(cx - 9, cy), GPoint(cx - 7, cy));
      graphics_draw_line(ctx, GPoint(cx + 7, cy), GPoint(cx + 9, cy));
      break;
    }
    case TimelineIconCalendar: {
      graphics_draw_round_rect(ctx, GRect(cx - 8, cy - 7, 16, 14), 2);
      graphics_draw_line(ctx, GPoint(cx - 8, cy - 2), GPoint(cx + 8, cy - 2));
      graphics_draw_line(ctx, GPoint(cx - 4, cy - 10), GPoint(cx - 4, cy - 6));
      graphics_draw_line(ctx, GPoint(cx + 4, cy - 10), GPoint(cx + 4, cy - 6));
      break;
    }
    case TimelineIconReminder: {
      graphics_draw_round_rect(ctx, GRect(cx - 7, cy - 7, 14, 14), 3);
      graphics_draw_line(ctx, GPoint(cx - 3, cy), GPoint(cx - 1, cy + 3));
      graphics_draw_line(ctx, GPoint(cx - 1, cy + 3), GPoint(cx + 4, cy - 3));
      break;
    }
    case TimelineIconSports: {
      graphics_draw_circle(ctx, GPoint(cx, cy), 8);
      graphics_draw_line(ctx, GPoint(cx - 6, cy - 4), GPoint(cx + 6, cy + 4));
      graphics_draw_line(ctx, GPoint(cx + 6, cy - 4), GPoint(cx - 6, cy + 4));
      break;
    }
    case TimelineIconAlarm:
    default: {
      graphics_draw_circle(ctx, GPoint(cx, cy + 1), 7);
      graphics_draw_line(ctx, GPoint(cx, cy + 1), GPoint(cx, cy - 3));
      graphics_draw_line(ctx, GPoint(cx, cy + 1), GPoint(cx + 3, cy + 1));
      break;
    }
  }
}

static void cancel_timer(void) {
  if (s_anim_timer) {
    app_timer_cancel(s_anim_timer);
    s_anim_timer = NULL;
  }
}

static void anim_cb(void *ctx) {
  (void)ctx;
  s_anim_timer = NULL;
  if (s_popping) {
    s_card_x = (int16_t)(s_card_x + 38);
    if (s_card_x >= EMERY_W) {
      if (s_win) window_stack_remove(s_win, false);
      return;
    }
    s_anim_timer = app_timer_register(25, anim_cb, NULL);
  } else if (s_card_x != 0) {
    int16_t step = (int16_t)(-s_card_x / 2);
    if (step == 0) step = -s_card_x;
    s_card_x = (int16_t)(s_card_x + step);
    if (s_card_x != 0) {
      s_anim_timer = app_timer_register(25, anim_cb, NULL);
    }
  }
  if (s_layer) layer_mark_dirty(s_layer);
}

static void draw_card(Layer *layer, GContext *ctx) {
  (void)layer;
  const TimelinePin *pin = timeline_model_get(s_dir, s_idx);
  if (!pin) return;

  int16_t ox = s_card_x;

  // Background white card
  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_fill_rect(ctx, GRect(ox, 0, EMERY_W, EMERY_H), 0, GCornerNone);

  // PebbleOS StatusBarLayer-style colored top bar
  graphics_context_set_fill_color(ctx, pin->primary_color);
  graphics_fill_rect(ctx, GRect(ox, 0, EMERY_W, STATUS_BAR_H + 36), 0, GCornerNone);

  // Current time / pin time in status bar
  char time_buf[24];
  snprintf(time_buf, sizeof(time_buf), "%s %s", pin->time_str, pin->ampm_str);
  graphics_context_set_text_color(ctx, GColorWhite);
  graphics_draw_text(ctx, pin->day_label, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(ox + 10, 2, EMERY_W - 20, 16),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

  // Pin icon in colored header
  timeline_draw_pin_icon(ctx, (int16_t)(ox + EMERY_W - 26), 34, pin->icon, GColorWhite, pin->primary_color);

  graphics_draw_text(ctx, time_buf, fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                     GRect(ox + 12, 22, EMERY_W - 60, 24),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

  // Pin Title
  graphics_context_set_text_color(ctx, GColorBlack);
  graphics_draw_text(ctx, pin->title, fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                     GRect(ox + 12, 62, EMERY_W - 28, 54),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

  // Subtitle + Location
  char sub_buf[80];
  if (pin->location[0]) {
    snprintf(sub_buf, sizeof(sub_buf), "%s · %s", pin->subtitle, pin->location);
  } else {
    snprintf(sub_buf, sizeof(sub_buf), "%s", pin->subtitle);
  }
  graphics_context_set_text_color(ctx, GColorDarkGray);
  graphics_draw_text(ctx, sub_buf, fonts_get_system_font(FONT_KEY_GOTHIC_18),
                     GRect(ox + 12, 116, EMERY_W - 28, 24),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

  // Subtle divider
  graphics_context_set_stroke_color(ctx, GColorLightGray);
  graphics_context_set_stroke_width(ctx, 1);
  graphics_draw_line(ctx, GPoint(ox + 12, 144), GPoint(ox + EMERY_W - 16, 144));

  // Notes body
  graphics_context_set_text_color(ctx, GColorBlack);
  graphics_draw_text(ctx, pin->notes, fonts_get_system_font(FONT_KEY_GOTHIC_18),
                     GRect(ox + 12, 150, EMERY_W - 28, 70),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

  // PebbleOS right-edge action dot
  graphics_context_set_fill_color(ctx, GColorBlack);
  graphics_fill_circle(ctx, GPoint(ox + EMERY_W - 5, EMERY_H / 2), 3);

  // Action menu overlay (when SELECT pressed)
  if (s_menu_open) {
    graphics_context_set_fill_color(ctx, GColorBlack);
    graphics_fill_rect(ctx, GRect(16, 54, EMERY_W - 32, 120), 6, GCornersAll);
    const char *opts[3] = {
      s_muted ? "Unmute Alerts" : "Mute Alerts",
      "Dismiss Pin",
      "Close",
    };
    for (int i = 0; i < 3; i++) {
      GRect r = GRect(22, 64 + i * 34, EMERY_W - 44, 30);
      if (i == s_menu_sel) {
        graphics_context_set_fill_color(ctx, pin->primary_color);
        graphics_fill_rect(ctx, r, 4, GCornersAll);
      }
      graphics_context_set_text_color(ctx, GColorWhite);
      graphics_draw_text(ctx, opts[i], fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                         GRect(r.origin.x + 8, r.origin.y + 3, r.size.w - 16, 24),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
    }
  }
}

static void up_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  if (s_menu_open && s_menu_sel > 0) {
    s_menu_sel--;
    if (s_layer) layer_mark_dirty(s_layer);
  }
}

static void down_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  if (s_menu_open && s_menu_sel < 2) {
    s_menu_sel++;
    if (s_layer) layer_mark_dirty(s_layer);
  }
}

static void select_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  if (!s_menu_open) {
    s_menu_open = true;
    s_menu_sel = 0;
    if (s_layer) layer_mark_dirty(s_layer);
    return;
  }
  if (s_menu_sel == 0) {
    s_muted = !s_muted;
    s_menu_open = false;
  } else if (s_menu_sel == 1) {
    s_menu_open = false;
    if (s_dismiss_cb) s_dismiss_cb(s_dir, s_idx);
    s_popping = true;
    s_anim_timer = app_timer_register(25, anim_cb, NULL);
  } else {
    s_menu_open = false;
  }
  if (s_layer) layer_mark_dirty(s_layer);
}

static void back_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  if (s_menu_open) {
    s_menu_open = false;
    if (s_layer) layer_mark_dirty(s_layer);
    return;
  }
  if (!s_popping) {
    s_popping = true;
    cancel_timer();
    s_anim_timer = app_timer_register(25, anim_cb, NULL);
  }
}

static void click_config(void *ctx) {
  (void)ctx;
  window_single_click_subscribe(BUTTON_ID_UP, up_click);
  window_single_click_subscribe(BUTTON_ID_DOWN, down_click);
  window_single_click_subscribe(BUTTON_ID_SELECT, select_click);
  window_single_click_subscribe(BUTTON_ID_BACK, back_click);
}

static void win_load(Window *window) {
  Layer *root = window_get_root_layer(window);
  s_layer = layer_create(layer_get_bounds(root));
  layer_set_update_proc(s_layer, draw_card);
  layer_add_child(root, s_layer);
  s_anim_timer = app_timer_register(25, anim_cb, NULL);
}

static void win_unload(Window *window) {
  (void)window;
  cancel_timer();
  if (s_layer) {
    layer_destroy(s_layer);
    s_layer = NULL;
  }
  if (s_win) {
    window_destroy(s_win);
    s_win = NULL;
  }
}

void timeline_pin_window_push(TimelineIterDirection dir, int visible_idx, PinDismissCb on_dismiss) {
  s_dir = dir;
  s_idx = visible_idx;
  s_dismiss_cb = on_dismiss;
  s_card_x = 24;
  s_popping = false;
  s_menu_open = false;
  s_menu_sel = 0;

  s_win = window_create();
  window_set_background_color(s_win, GColorWhite);
  window_set_click_config_provider(s_win, click_config);
  window_set_window_handlers(s_win, (WindowHandlers){
    .load = win_load,
    .unload = win_unload,
  });
  window_stack_push(s_win, false);
}
