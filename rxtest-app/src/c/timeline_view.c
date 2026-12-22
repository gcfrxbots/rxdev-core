#include "timeline_view.h"
#include "timeline_model.h"
#include "timeline_pin_window.h"
#include <pebble.h>
#include <stdio.h>
#include <string.h>

#define EMERY_W            200
#define EMERY_H            228

// Exact PebbleOS s_style_large constants for Emery (200x228)
#define SIDEBAR_W          34
#define SIDEBAR_X          (EMERY_W - SIDEBAR_W)
#define ARROW_W            14
#define ARROW_H            28
#define FAT_PIN_H          131
#define THIN_PIN_H         88
#define LEFT_MARGIN        9
#define RIGHT_MARGIN       14
#define ICON_OFFSET_Y      3
#define ICON_RIGHT_MARGIN  6
#define DAY_SEP_DOT_R      6
#define PAST_TOP_MARGIN    7
#define PAST_THIN_MARGIN   11
#define FUTURE_TOP_MARGIN  7

#define TIMELINE_FUTURE_COLOR GColorVividCerulean
#define TIMELINE_PAST_COLOR   GColorChromeYellow
#define TIMELINE_DOT_COLOR    GColorBlack

#define PEEK_SHOW_TIME_MS     660
#define SLIDE_STEP_MS         24

typedef enum {
  ViewStatePeek = 0,
  ViewStateHidePeek,
  ViewStateStationary,
  ViewStateDaySep,
} ViewState;

static Window *s_win = NULL;
static Layer *s_layer = NULL;
static AppTimer *s_timer = NULL;

static ViewState s_state = ViewStatePeek;
static TimelineIterDirection s_dir = TimelineIterDirectionFuture;
static int s_index = 0;

static int16_t s_peek_x = 0;
static int16_t s_slide_y = 0;
static int8_t s_slide_dir = 0; // +1 = down, -1 = up
static char s_day_sep_label[24] = "";
static uint8_t s_day_sep_ticks = 0;

static void cancel_timer(void) {
  if (s_timer) {
    app_timer_cancel(s_timer);
    s_timer = NULL;
  }
}

static void on_pin_dismissed(TimelineIterDirection dir, int visible_idx) {
  timeline_model_dismiss(dir, visible_idx);
  int cnt = timeline_model_count(dir);
  if (s_index >= cnt && s_index > 0) s_index = cnt - 1;
  if (s_layer) layer_mark_dirty(s_layer);
}

static void timer_cb(void *ctx) {
  (void)ctx;
  s_timer = NULL;

  if (s_state == ViewStatePeek) {
    s_state = ViewStateHidePeek;
    s_timer = app_timer_register(SLIDE_STEP_MS, timer_cb, NULL);
    if (s_layer) layer_mark_dirty(s_layer);
    return;
  }

  if (s_state == ViewStateHidePeek) {
    s_peek_x = (int16_t)(s_peek_x - 32);
    if (s_peek_x <= -EMERY_W) {
      s_peek_x = 0;
      s_state = ViewStateStationary;
      if (s_layer) layer_mark_dirty(s_layer);
      return;
    }
    s_timer = app_timer_register(SLIDE_STEP_MS, timer_cb, NULL);
    if (s_layer) layer_mark_dirty(s_layer);
    return;
  }

  if (s_state == ViewStateDaySep) {
    if (s_day_sep_ticks > 0) {
      s_day_sep_ticks--;
      s_timer = app_timer_register(35, timer_cb, NULL);
    } else {
      s_state = ViewStateStationary;
      s_slide_y = (s_slide_dir > 0) ? 42 : -42;
      s_timer = app_timer_register(SLIDE_STEP_MS, timer_cb, NULL);
    }
    if (s_layer) layer_mark_dirty(s_layer);
    return;
  }

  // Moook-soft settle for pin scroll
  if (s_slide_y != 0) {
    int16_t step = (int16_t)(-s_slide_y / 2);
    if (step == 0) step = -s_slide_y;
    s_slide_y = (int16_t)(s_slide_y + step);
    if (s_slide_y != 0) {
      s_timer = app_timer_register(SLIDE_STEP_MS, timer_cb, NULL);
    }
    if (s_layer) layer_mark_dirty(s_layer);
  }
}

static void draw_peek_screen(GContext *ctx) {
  int16_t ox = s_peek_x;
  GColor sidebar_col = (s_dir == TimelineIterDirectionPast) ? TIMELINE_PAST_COLOR : TIMELINE_FUTURE_COLOR;

  // Smiling sun/horizon mascot (matches PebbleOS PeekLayer)
  int16_t cx = (int16_t)(ox + SIDEBAR_X / 2);
  int16_t cy = 76;
  graphics_context_set_stroke_color(ctx, GColorBlack);
  graphics_context_set_stroke_width(ctx, 2);
  graphics_draw_arc(ctx, GRect(cx - 18, cy - 14, 36, 36), GOvalScaleModeFitCircle,
                    DEG_TO_TRIGANGLE(270), DEG_TO_TRIGANGLE(90));
  graphics_draw_line(ctx, GPoint(cx - 28, cy + 4), GPoint(cx + 28, cy + 4));
  // Rays
  graphics_draw_line(ctx, GPoint(cx, cy - 24), GPoint(cx, cy - 19));
  graphics_draw_line(ctx, GPoint(cx - 19, cy - 15), GPoint(cx - 15, cy - 11));
  graphics_draw_line(ctx, GPoint(cx + 19, cy - 15), GPoint(cx + 15, cy - 11));
  // Cute face inside sun
  graphics_draw_line(ctx, GPoint(cx - 6, cy - 5), GPoint(cx - 6, cy - 2));
  graphics_draw_line(ctx, GPoint(cx + 6, cy - 5), GPoint(cx + 6, cy - 2));
  graphics_draw_line(ctx, GPoint(cx - 4, cy + 1), GPoint(cx + 4, cy + 1));

  // Date & "Today"
  const TimelinePin *first = timeline_model_get(s_dir, 0);
  const char *date_txt = first ? first->date_header : "December 21";
  const char *day_txt = (s_dir == TimelineIterDirectionPast) ? "Past" : "Today";

  graphics_context_set_text_color(ctx, GColorDarkGray);
  graphics_draw_text(ctx, date_txt, fonts_get_system_font(FONT_KEY_GOTHIC_18),
                     GRect(ox + 8, cy + 20, SIDEBAR_X - 16, 22),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

  graphics_context_set_text_color(ctx, GColorBlack);
  graphics_draw_text(ctx, day_txt, fonts_get_system_font(FONT_KEY_GOTHIC_28_BOLD),
                     GRect(ox + 8, cy + 42, SIDEBAR_X - 16, 34),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

  // Sidebar + notch sliding in from right
  int16_t sx = (int16_t)(EMERY_W - SIDEBAR_W + (ox / 6));
  if (sx < SIDEBAR_X) sx = SIDEBAR_X;
  graphics_context_set_fill_color(ctx, sidebar_col);
  graphics_fill_rect(ctx, GRect(sx, 0, SIDEBAR_W + 8, EMERY_H), 0, GCornerNone);

  GPoint arrow_pts[3] = {
    { (int16_t)(sx + 1), 36 },
    { (int16_t)(sx - ARROW_W), 36 + ARROW_H / 2 },
    { (int16_t)(sx + 1), 36 + ARROW_H },
  };
  GPathInfo info = { .num_points = 3, .points = arrow_pts };
  GPath *p = gpath_create(&info);
  if (p) {
    graphics_context_set_fill_color(ctx, sidebar_col);
    gpath_draw_filled(ctx, p);
    gpath_destroy(p);
  }
}

static void draw_rel_bar(GContext *ctx, RelationshipBarType rel, int16_t y_top, int16_t y_bot) {
  if (rel == RelationshipBarTypeNone) return;
  int16_t line_x = (int16_t)(SIDEBAR_X + SIDEBAR_W / 2 - 1);
  int16_t start_y = (int16_t)(y_top + 14);
  int16_t end_y = (int16_t)(y_bot - 14);
  if (end_y <= start_y) return;

  graphics_context_set_fill_color(ctx, GColorWhite);
  if (rel == RelationshipBarTypeFreeTime) {
    for (int16_t y = start_y; y <= end_y; y += 6) {
      graphics_fill_rect(ctx, GRect(line_x, y, 2, 2), 0, GCornerNone);
    }
  } else if (rel == RelationshipBarTypeBackToBack) {
    int16_t mid = (int16_t)((start_y + end_y) / 2);
    graphics_fill_rect(ctx, GRect(line_x, start_y, 2, mid - start_y - 2), 0, GCornerNone);
    graphics_fill_rect(ctx, GRect(line_x - 3, mid - 3, 6, 2), 0, GCornerNone);
    graphics_fill_rect(ctx, GRect(line_x - 3, mid + 2, 6, 2), 0, GCornerNone);
    graphics_fill_rect(ctx, GRect(line_x, mid + 2, 2, end_y - mid - 2), 0, GCornerNone);
  } else {
    // Overlap
    graphics_fill_rect(ctx, GRect(line_x - 2, start_y, 2, end_y - start_y), 0, GCornerNone);
    graphics_fill_rect(ctx, GRect(line_x + 2, start_y + 4, 2, end_y - start_y - 8), 0, GCornerNone);
  }
}

static void draw_pin_slot(GContext *ctx, const TimelinePin *pin, int16_t y, int16_t h, bool is_fat) {
  if (!pin) return;
  int16_t text_w = (int16_t)(SIDEBAR_X - LEFT_MARGIN - RIGHT_MARGIN);

  char time_buf[24];
  snprintf(time_buf, sizeof(time_buf), "%s %s", pin->time_str, pin->ampm_str);

  if (is_fat) {
    graphics_context_set_text_color(ctx, GColorBlack);
    graphics_draw_text(ctx, time_buf, fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(LEFT_MARGIN, y + FUTURE_TOP_MARGIN, text_w, 22),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

    graphics_draw_text(ctx, pin->title, fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                       GRect(LEFT_MARGIN, y + FUTURE_TOP_MARGIN + 22, text_w, 56),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

    const char *sub = pin->location[0] ? pin->location : pin->subtitle;
    graphics_context_set_text_color(ctx, GColorDarkGray);
    graphics_draw_text(ctx, sub, fonts_get_system_font(FONT_KEY_GOTHIC_18),
                       GRect(LEFT_MARGIN, y + FUTURE_TOP_MARGIN + 80, text_w, 24),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
  } else {
    graphics_context_set_text_color(ctx, GColorDarkGray);
    graphics_draw_text(ctx, time_buf, fonts_get_system_font(FONT_KEY_GOTHIC_18),
                       GRect(LEFT_MARGIN, y + 6, text_w, 22),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

    graphics_context_set_text_color(ctx, GColorBlack);
    graphics_draw_text(ctx, pin->title, fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                       GRect(LEFT_MARGIN, y + 28, text_w, 52),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
  }
}

static void draw_timeline(Layer *layer, GContext *ctx) {
  (void)layer;
  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_fill_rect(ctx, GRect(0, 0, EMERY_W, EMERY_H), 0, GCornerNone);

  if (s_state == ViewStatePeek || s_state == ViewStateHidePeek) {
    draw_peek_screen(ctx);
    return;
  }

  GColor sidebar_col = (s_dir == TimelineIterDirectionPast) ? TIMELINE_PAST_COLOR : TIMELINE_FUTURE_COLOR;

  if (s_state == ViewStateDaySep) {
    int16_t cx = (int16_t)(SIDEBAR_X / 2);
    graphics_context_set_fill_color(ctx, TIMELINE_DOT_COLOR);
    graphics_fill_circle(ctx, GPoint(cx, 88), DAY_SEP_DOT_R);
    graphics_context_set_text_color(ctx, GColorBlack);
    graphics_draw_text(ctx, s_day_sep_label, fonts_get_system_font(FONT_KEY_GOTHIC_28_BOLD),
                       GRect(8, 106, SIDEBAR_X - 16, 36),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    graphics_context_set_fill_color(ctx, sidebar_col);
    graphics_fill_rect(ctx, GRect(SIDEBAR_X, 0, SIDEBAR_W, EMERY_H), 0, GCornerNone);
    return;
  }

  int count = timeline_model_count(s_dir);
  const TimelinePin *pin0 = timeline_model_get(s_dir, s_index);
  const TimelinePin *pin1 = timeline_model_get(s_dir, s_index + 1);

  if (count == 0 || !pin0) {
    int16_t cx = (int16_t)(SIDEBAR_X / 2);
    graphics_context_set_fill_color(ctx, TIMELINE_DOT_COLOR);
    graphics_fill_circle(ctx, GPoint(cx, 88), DAY_SEP_DOT_R);
    graphics_context_set_text_color(ctx, GColorBlack);
    graphics_draw_text(ctx, "No Events", fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                       GRect(8, 104, SIDEBAR_X - 16, 34),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
  } else {
    int16_t y0 = (int16_t)(0 + s_slide_y);
    int16_t y1 = (int16_t)(FAT_PIN_H + s_slide_y);

    draw_pin_slot(ctx, pin0, y0, FAT_PIN_H, true);

    if (pin1) {
      graphics_context_set_stroke_color(ctx, GColorLightGray);
      graphics_context_set_stroke_width(ctx, 1);
      graphics_draw_line(ctx, GPoint(LEFT_MARGIN, y1 - 1), GPoint(SIDEBAR_X - RIGHT_MARGIN, y1 - 1));
      draw_pin_slot(ctx, pin1, y1, THIN_PIN_H, false);
    } else {
      // End of timeline fin
      graphics_context_set_fill_color(ctx, TIMELINE_DOT_COLOR);
      graphics_fill_circle(ctx, GPoint(SIDEBAR_X / 2, y1 + 26), DAY_SEP_DOT_R);
      graphics_context_set_text_color(ctx, GColorDarkGray);
      graphics_draw_text(ctx, "No More Events", fonts_get_system_font(FONT_KEY_GOTHIC_18),
                         GRect(LEFT_MARGIN, y1 + 40, SIDEBAR_X - LEFT_MARGIN * 2, 24),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    }
  }

  // Colored Right Sidebar
  graphics_context_set_fill_color(ctx, sidebar_col);
  graphics_fill_rect(ctx, GRect(SIDEBAR_X, 0, SIDEBAR_W, EMERY_H), 0, GCornerNone);

  // Sidebar Triangular Arrow Notch (pointing into active Fat Pin)
  int16_t arrow_y = (s_dir == TimelineIterDirectionPast) ? (THIN_PIN_H + PAST_THIN_MARGIN) : 34;
  GPoint arrow_pts[3] = {
    { (int16_t)(SIDEBAR_X + 1), arrow_y },
    { (int16_t)(SIDEBAR_X - ARROW_W), (int16_t)(arrow_y + ARROW_H / 2) },
    { (int16_t)(SIDEBAR_X + 1), (int16_t)(arrow_y + ARROW_H) },
  };
  GPathInfo info = { .num_points = 3, .points = arrow_pts };
  GPath *p = gpath_create(&info);
  if (p) {
    graphics_context_set_fill_color(ctx, sidebar_col);
    gpath_draw_filled(ctx, p);
    gpath_destroy(p);
  }

  // Sidebar Icons + Relationship Bar
  int16_t icon_cx = (int16_t)(SIDEBAR_X + SIDEBAR_W / 2);
  int16_t icon0_cy = (int16_t)(48 + ICON_OFFSET_Y + s_slide_y);
  int16_t icon1_cy = (int16_t)(FAT_PIN_H + 34 + s_slide_y);

  if (pin0) {
    timeline_draw_pin_icon(ctx, icon_cx, icon0_cy, pin0->icon, GColorWhite, sidebar_col);
  }
  if (pin1) {
    timeline_draw_pin_icon(ctx, icon_cx, icon1_cy, pin1->icon, GColorWhite, sidebar_col);
    RelationshipBarType rel = timeline_model_get_rel(pin0, pin1);
    draw_rel_bar(ctx, rel, icon0_cy + 12, icon1_cy - 12);
  }
}

static void up_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  if (s_state != ViewStateStationary) return;

  if (s_dir == TimelineIterDirectionFuture && s_index == 0) {
    // Switch Future -> Past (just like PebbleOS!)
    s_dir = TimelineIterDirectionPast;
    s_index = 0;
    snprintf(s_day_sep_label, sizeof(s_day_sep_label), "Yesterday");
    s_state = ViewStateDaySep;
    s_day_sep_ticks = 14;
    s_slide_dir = -1;
    cancel_timer();
    s_timer = app_timer_register(35, timer_cb, NULL);
    if (s_layer) layer_mark_dirty(s_layer);
    return;
  }

  if (s_index > 0) {
    const TimelinePin *prev = timeline_model_get(s_dir, s_index - 1);
    const TimelinePin *curr = timeline_model_get(s_dir, s_index);
    s_index--;
    s_slide_dir = -1;
    if (prev && curr && prev->day_offset != curr->day_offset) {
      snprintf(s_day_sep_label, sizeof(s_day_sep_label), "%s", prev->day_label);
      s_state = ViewStateDaySep;
      s_day_sep_ticks = 14;
      cancel_timer();
      s_timer = app_timer_register(35, timer_cb, NULL);
    } else {
      s_slide_y = -48;
      cancel_timer();
      s_timer = app_timer_register(SLIDE_STEP_MS, timer_cb, NULL);
    }
    if (s_layer) layer_mark_dirty(s_layer);
  }
}

static void down_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  if (s_state != ViewStateStationary) return;

  if (s_dir == TimelineIterDirectionPast && s_index == 0) {
    // Switch Past -> Future (just like PebbleOS!)
    s_dir = TimelineIterDirectionFuture;
    s_index = 0;
    snprintf(s_day_sep_label, sizeof(s_day_sep_label), "Today");
    s_state = ViewStateDaySep;
    s_day_sep_ticks = 14;
    s_slide_dir = 1;
    cancel_timer();
    s_timer = app_timer_register(35, timer_cb, NULL);
    if (s_layer) layer_mark_dirty(s_layer);
    return;
  }

  int count = timeline_model_count(s_dir);
  if (s_index + 1 < count) {
    const TimelinePin *curr = timeline_model_get(s_dir, s_index);
    const TimelinePin *next = timeline_model_get(s_dir, s_index + 1);
    s_index++;
    s_slide_dir = 1;
    if (curr && next && curr->day_offset != next->day_offset) {
      snprintf(s_day_sep_label, sizeof(s_day_sep_label), "%s", next->day_label);
      s_state = ViewStateDaySep;
      s_day_sep_ticks = 14;
      cancel_timer();
      s_timer = app_timer_register(35, timer_cb, NULL);
    } else {
      s_slide_y = 48;
      cancel_timer();
      s_timer = app_timer_register(SLIDE_STEP_MS, timer_cb, NULL);
    }
    if (s_layer) layer_mark_dirty(s_layer);
  }
}

static void select_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  if (s_state == ViewStatePeek) {
    s_state = ViewStateHidePeek;
    cancel_timer();
    s_timer = app_timer_register(SLIDE_STEP_MS, timer_cb, NULL);
    return;
  }
  if (s_state != ViewStateStationary) return;
  if (timeline_model_get(s_dir, s_index)) {
    timeline_pin_window_push(s_dir, s_index, on_pin_dismissed);
  }
}

static void click_config(void *ctx) {
  (void)ctx;
  window_single_repeating_click_subscribe(BUTTON_ID_UP, 150, up_click);
  window_single_repeating_click_subscribe(BUTTON_ID_DOWN, 150, down_click);
  window_single_click_subscribe(BUTTON_ID_SELECT, select_click);
}

static void win_load(Window *window) {
  Layer *root = window_get_root_layer(window);
  s_layer = layer_create(layer_get_bounds(root));
  layer_set_update_proc(s_layer, draw_timeline);
  layer_add_child(root, s_layer);
  s_timer = app_timer_register(PEEK_SHOW_TIME_MS, timer_cb, NULL);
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

void timeline_view_init(void) {
  s_state = ViewStatePeek;
  s_dir = TimelineIterDirectionFuture;
  s_index = 0;
  s_peek_x = 0;
  s_slide_y = 0;

  s_win = window_create();
  window_set_background_color(s_win, GColorWhite);
  window_set_click_config_provider(s_win, click_config);
  window_set_window_handlers(s_win, (WindowHandlers){
    .load = win_load,
    .unload = win_unload,
  });
  window_stack_push(s_win, true);
}

void timeline_view_deinit(void) {
  cancel_timer();
  if (s_win) {
    window_stack_remove(s_win, false);
  }
}
