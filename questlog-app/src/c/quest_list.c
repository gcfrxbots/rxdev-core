#include "quest_list.h"
#include "protocol.h"
#include "quest_store.h"
#include <pebble.h>
#include <stdio.h>

#define EMERY_W       200
#define EMERY_H       228
#define VIEW_TOP      38
#define VIEW_BOTTOM   218
#define VIEW_H        (VIEW_BOTTOM - VIEW_TOP)
#define GUTTER_X      21
#define CARD_X        42
#define CARD_W        148
#define CARD_H        52
#define CARD_STRIDE   58
#define CONTENT_PAD   8

static Window *s_win = NULL;
static Layer *s_layer = NULL;
static AppTimer *s_anim_timer = NULL;

static QuestListSelectCb s_select_cb = NULL;
static QuestListRefreshCb s_refresh_cb = NULL;

static int s_selected_idx = 0;
static int16_t s_scroll_y = 0;
static int16_t s_target_scroll_y = 0;
static uint8_t s_pulse_tick = 0;
static uint8_t s_intro_step = 0;

#ifdef PBL_PLATFORM_EMERY
#define TOUCH_DRAG_SLOP_PX 8
static bool s_touch_active = false;
static bool s_touch_dragging = false;
static int16_t s_touch_start_x = 0;
static int16_t s_touch_start_y = 0;
static int16_t s_touch_start_scroll = 0;
#endif

static void soft_tick_vibe(void) {
  static const uint32_t segs[] = { 15 };
  vibes_enqueue_custom_pattern((VibePattern){ .durations = segs, .num_segments = 1 });
}

static int total_rows(void) {
  const QuestLogState *st = quest_store_get();
  return (int)st->quest_count + 1;
}

static int16_t max_scroll_y(void) {
  int rows = total_rows();
  int16_t content_h = (int16_t)(rows * CARD_STRIDE - (CARD_STRIDE - CARD_H) + CONTENT_PAD * 2);
  int16_t m = (int16_t)(content_h - VIEW_H);
  return (m > 0) ? m : 0;
}

static void cancel_anim_timer(void) {
  if (s_anim_timer) {
    app_timer_cancel(s_anim_timer);
    s_anim_timer = NULL;
  }
}

static void anim_timer_cb(void *ctx) {
  (void)ctx;
  s_anim_timer = NULL;
  s_pulse_tick = (uint8_t)((s_pulse_tick + 1) % 36);
  if (s_intro_step < 12) {
    s_intro_step++;
  }

  int16_t diff = (int16_t)(s_target_scroll_y - s_scroll_y);
  if (diff >= -2 && diff <= 2) {
    s_scroll_y = s_target_scroll_y;
  } else {
    int16_t step = (int16_t)(diff / 2);
    if (step == 0) step = (diff > 0) ? 2 : -2;
    s_scroll_y = (int16_t)(s_scroll_y + step);
  }

  const QuestLogState *st = quest_store_get();
  bool has_active = false;
  for (uint8_t i = 0; i < st->quest_count; i++) {
    if (st->quests[i].flags & FLAG_ACTIVE) {
      has_active = true;
      break;
    }
  }
  if (s_intro_step < 12 || s_scroll_y != s_target_scroll_y ||
      st->status_code == STATUS_SYNCING || has_active) {
    s_anim_timer = app_timer_register(33, anim_timer_cb, NULL);
  }
  if (s_layer) layer_mark_dirty(s_layer);
}

static void ensure_timer_running(void) {
  if (!s_anim_timer) {
    s_anim_timer = app_timer_register(33, anim_timer_cb, NULL);
  }
}

static void ensure_selected_visible(bool animate) {
  int16_t top = (int16_t)(CONTENT_PAD + s_selected_idx * CARD_STRIDE);
  int16_t bot = (int16_t)(top + CARD_H + 2);
  int16_t max_s = max_scroll_y();
  int16_t next = s_target_scroll_y;

  if (top - CONTENT_PAD < next) {
    next = (int16_t)(top - CONTENT_PAD);
  } else if (bot + CONTENT_PAD > next + VIEW_H) {
    next = (int16_t)(bot + CONTENT_PAD - VIEW_H);
  }
  if (next < 0) next = 0;
  if (next > max_s) next = max_s;
  s_target_scroll_y = next;

  if (!animate) {
    s_scroll_y = next;
  } else {
    ensure_timer_running();
  }
}

static void draw_diamond(GContext *ctx, int16_t cx, int16_t cy, int16_t r, GColor fill) {
  GPoint pts[4] = { { 0, -r }, { r, 0 }, { 0, r }, { -r, 0 } };
  GPathInfo info = { .num_points = 4, .points = pts };
  GPath *path = gpath_create(&info);
  if (path) {
    gpath_move_to(path, GPoint(cx, cy));
    graphics_context_set_fill_color(ctx, fill);
    gpath_draw_filled(ctx, path);
    gpath_destroy(path);
  }
}

static void draw_timeline_badge(GContext *ctx, int16_t cx, int16_t cy,
                                uint8_t source, uint8_t flags, bool sel, uint8_t pulse_tick) {
  bool is_active = (flags & FLAG_ACTIVE) != 0;
  bool is_overdue = (flags & FLAG_IS_OVERDUE) != 0;
  bool is_home = (flags & FLAG_IS_HOME) != 0;

  GColor crimson = GColorFromRGB(0xAA, 0x00, 0x00);
  GColor gold = GColorFromRGB(0xAA, 0x55, 0x00);
  GColor teal = GColorFromRGB(0x00, 0x55, 0xAA);
  GColor bg = is_active ? crimson : (is_overdue ? crimson : (sel ? GColorBlack : GColorWhite));
  GColor stroke = is_active ? GColorBlack : (sel ? crimson : gold);

  int16_t r = is_active ? (int16_t)((pulse_tick % 16) < 8 ? 13 : 12) : 11;
  graphics_context_set_fill_color(ctx, bg);
  graphics_fill_circle(ctx, GPoint(cx, cy), r);
  graphics_context_set_stroke_color(ctx, stroke);
  graphics_context_set_stroke_width(ctx, is_active ? 2 : 1);
  graphics_draw_circle(ctx, GPoint(cx, cy), r);

  GColor fg = (is_active || is_overdue || sel) ? GColorWhite : teal;
  if (is_active) {
    // Skyrim quest diamond inside badge
    draw_diamond(ctx, cx, cy, 6, GColorWhite);
    draw_diamond(ctx, cx, cy, 3, crimson);
  } else if (is_home) {
    // Cute mini house silhouette
    graphics_context_set_fill_color(ctx, fg);
    graphics_fill_rect(ctx, GRect(cx - 4, cy - 1, 8, 5), 0, GCornerNone);
    graphics_fill_rect(ctx, GRect(cx - 5, cy - 3, 10, 2), 0, GCornerNone);
    graphics_fill_rect(ctx, GRect(cx - 3, cy - 5, 6, 2), 0, GCornerNone);
  } else if (source == SRC_CALENDAR) {
    // Mini calendar page
    graphics_context_set_stroke_color(ctx, fg);
    graphics_context_set_stroke_width(ctx, 1);
    graphics_draw_rect(ctx, GRect(cx - 5, cy - 5, 10, 10));
    graphics_context_set_fill_color(ctx, fg);
    graphics_fill_rect(ctx, GRect(cx - 5, cy - 5, 10, 3), 0, GCornerNone);
  } else {
    // Cute task checkmark
    graphics_context_set_stroke_color(ctx, fg);
    graphics_context_set_stroke_width(ctx, 2);
    graphics_draw_line(ctx, GPoint(cx - 4, cy), GPoint(cx - 1, cy + 3));
    graphics_draw_line(ctx, GPoint(cx - 1, cy + 3), GPoint(cx + 5, cy - 3));
  }
}

static void list_draw(Layer *layer, GContext *ctx) {
  (void)layer;
  GColor bg = GColorFromRGB(0xFF, 0xFF, 0xAA);
  GColor ink = GColorBlack;
  GColor gold = GColorFromRGB(0xAA, 0x55, 0x00);
  GColor crimson = GColorFromRGB(0xAA, 0x00, 0x00);
  GColor dim = GColorFromRGB(0xAA, 0xAA, 0x55);
  GColor muted = GColorFromRGB(0x55, 0x55, 0x55);
  GColor teal = GColorFromRGB(0x00, 0x55, 0xAA);

  graphics_context_set_fill_color(ctx, bg);
  graphics_fill_rect(ctx, GRect(0, 0, EMERY_W, EMERY_H), 0, GCornerNone);

  const QuestLogState *st = quest_store_get();
  int rows = total_rows();
  if (s_selected_idx >= rows) s_selected_idx = rows - 1;
  if (s_selected_idx < 0) s_selected_idx = 0;

  // Pebble Timeline dotted/solid vertical spine in the left gutter
  for (int16_t ty = VIEW_TOP + 2; ty < VIEW_BOTTOM; ty += 8) {
    graphics_context_set_fill_color(ctx, dim);
    graphics_fill_rect(ctx, GRect(GUTTER_X - 1, ty, 3, 5), 1, GCornersAll);
  }

  for (int i = 0; i < rows; i++) {
    int16_t slide_off = 0;
    if (s_intro_step < 12) {
      int16_t delay = (int16_t)(i * 2);
      int16_t prog = (int16_t)(s_intro_step - delay);
      if (prog < 0) prog = 0;
      if (prog > 6) prog = 6;
      slide_off = (int16_t)((6 - prog) * 14);
    }

    int16_t y = (int16_t)(VIEW_TOP + CONTENT_PAD + i * CARD_STRIDE - s_scroll_y);
    if (y + CARD_H + 2 < VIEW_TOP || y > VIEW_BOTTOM) continue;

    bool sel = (i == s_selected_idx);
    bool is_refresh = (i == (int)st->quest_count);
    int16_t cx = (int16_t)(CARD_X + slide_off);
    int16_t badge_y = (int16_t)(y + CARD_H / 2);

    if (is_refresh) {
      graphics_context_set_fill_color(ctx, sel ? crimson : GColorWhite);
      graphics_fill_circle(ctx, GPoint(GUTTER_X, badge_y), 10);
      graphics_context_set_stroke_color(ctx, sel ? ink : dim);
      graphics_context_set_stroke_width(ctx, 1);
      graphics_draw_circle(ctx, GPoint(GUTTER_X, badge_y), 10);
      draw_diamond(ctx, GUTTER_X, badge_y, 4, sel ? GColorWhite : gold);

      graphics_context_set_fill_color(ctx, sel ? ink : dim);
      graphics_fill_rect(ctx, GRect(cx + 2, y + 2, CARD_W, CARD_H), 6, GCornersAll);
      graphics_context_set_fill_color(ctx, sel ? crimson : GColorWhite);
      graphics_fill_rect(ctx, GRect(cx, y, CARD_W, CARD_H), 6, GCornersAll);
      graphics_context_set_stroke_color(ctx, sel ? ink : dim);
      graphics_context_set_stroke_width(ctx, sel ? 2 : 1);
      graphics_draw_round_rect(ctx, GRect(cx, y, CARD_W, CARD_H), 6);

      graphics_context_set_text_color(ctx, sel ? GColorWhite : ink);
      graphics_draw_text(ctx, "Refresh Quests", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                         GRect(cx + 6, y + 12, CARD_W - 12, 24),
                         GTextOverflowModeFill, GTextAlignmentCenter, NULL);
      continue;
    }

    const QuestSummary *q = &st->quests[i];
    bool is_active = (q->flags & FLAG_ACTIVE) != 0;
    bool is_overdue = (q->flags & FLAG_IS_OVERDUE) != 0;

    draw_timeline_badge(ctx, GUTTER_X, badge_y, q->source, q->flags, sel, s_pulse_tick);

    // Connector tick from timeline badge into the card
    graphics_context_set_stroke_color(ctx, sel ? ink : (is_active ? crimson : dim));
    graphics_context_set_stroke_width(ctx, 2);
    graphics_draw_line(ctx, GPoint(GUTTER_X + 11, badge_y), GPoint(cx, badge_y));

    // Card drop shadow + Pebble Timeline card body
    graphics_context_set_fill_color(ctx, sel ? ink : dim);
    graphics_fill_rect(ctx, GRect(cx + 2, y + 2, CARD_W, CARD_H), 6, GCornersAll);

    GColor card_bg = sel ? crimson : (is_active ? GColorFromRGB(0xFF, 0xEE, 0x88) : GColorWhite);
    graphics_context_set_fill_color(ctx, card_bg);
    graphics_fill_rect(ctx, GRect(cx, y, CARD_W, CARD_H), 6, GCornersAll);

    // Color accent stripe along left edge of card (Pebble Timeline signature)
    GColor stripe = is_active ? gold : (is_overdue ? crimson : teal);
    graphics_context_set_fill_color(ctx, sel ? GColorWhite : stripe);
    graphics_fill_rect(ctx, GRect(cx + 1, y + 3, 4, CARD_H - 6), 2, GCornersAll);

    graphics_context_set_stroke_color(ctx, sel ? ink : (is_active ? crimson : dim));
    graphics_context_set_stroke_width(ctx, (sel || is_active) ? 2 : 1);
    graphics_draw_round_rect(ctx, GRect(cx, y, CARD_W, CARD_H), 6);

    // Top metadata line: Due + Location / ACTIVE
    graphics_context_set_text_color(ctx, sel ? bg : (is_overdue ? crimson : gold));
    graphics_draw_text(ctx, q->due, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(cx + 8, y + 2, 62, 16),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

    if (is_active) {
      graphics_context_set_text_color(ctx, sel ? GColorWhite : crimson);
      graphics_draw_text(ctx, "ACTIVE", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                         GRect(cx + 72, y + 2, CARD_W - 78, 16),
                         GTextOverflowModeFill, GTextAlignmentRight, NULL);
    } else if (q->loc[0] != '\0') {
      graphics_context_set_text_color(ctx, sel ? bg : muted);
      graphics_draw_text(ctx, q->loc, fonts_get_system_font(FONT_KEY_GOTHIC_14),
                         GRect(cx + 70, y + 2, CARD_W - 76, 16),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentRight, NULL);
    }

    // Quest Title
    graphics_context_set_text_color(ctx, sel ? GColorWhite : ink);
    graphics_draw_text(ctx, q->title, fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(cx + 8, y + 18, CARD_W - 14, 24),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
  }

  if (st->quest_count == 0 && st->status_text[0] != '\0') {
    graphics_context_set_text_color(ctx, muted);
    graphics_draw_text(ctx, st->status_text, fonts_get_system_font(FONT_KEY_GOTHIC_14),
                       GRect(42, 108, EMERY_W - 54, 40),
                       GTextOverflowModeWordWrap, GTextAlignmentCenter, NULL);
  }

  // Right-edge scrollbar
  int16_t max_s = max_scroll_y();
  if (max_s > 0) {
    int16_t track_y0 = VIEW_TOP + 6;
    int16_t track_h = VIEW_H - 12;
    int16_t thumb_h = (int16_t)((track_h * VIEW_H) / (VIEW_H + max_s));
    if (thumb_h < 20) thumb_h = 20;
    int16_t thumb_y = (int16_t)(track_y0 + ((track_h - thumb_h) * s_scroll_y) / max_s);
    graphics_context_set_fill_color(ctx, dim);
    graphics_fill_rect(ctx, GRect(194, track_y0, 2, track_h), 1, GCornersAll);
    graphics_context_set_fill_color(ctx, gold);
    graphics_fill_rect(ctx, GRect(193, thumb_y, 4, thumb_h), 2, GCornersAll);
  }

  // Fixed Skyrim + Timeline top header drawn ON TOP
  graphics_context_set_fill_color(ctx, ink);
  graphics_fill_rect(ctx, GRect(0, 0, EMERY_W, 35), 0, GCornerNone);
  graphics_context_set_fill_color(ctx, gold);
  graphics_fill_rect(ctx, GRect(0, 34, EMERY_W, 3), 0, GCornerNone);

  // Quirky bobbing Skyrim quest diamond in header
  int16_t bob_y = (int16_t)(17 + ((s_pulse_tick % 12) < 6 ? -1 : 1));
  int16_t hdr_r = (st->status_code == STATUS_SYNCING)
      ? (int16_t)(3 + ((s_pulse_tick % 8) < 4 ? (s_pulse_tick % 4) : (7 - (s_pulse_tick % 8))))
      : 5;
  draw_diamond(ctx, GUTTER_X, bob_y, hdr_r, crimson);
  draw_diamond(ctx, GUTTER_X, bob_y, 2, GColorWhite);

  graphics_context_set_text_color(ctx, GColorWhite);
  graphics_draw_text(ctx, "QUEST LOG", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                     GRect(34, 6, EMERY_W - 76, 22),
                     GTextOverflowModeFill, GTextAlignmentLeft, NULL);

  char count_buf[8];
  snprintf(count_buf, sizeof(count_buf), "%u", (unsigned)st->quest_count);
  graphics_context_set_stroke_color(ctx, gold);
  graphics_context_set_stroke_width(ctx, 1);
  graphics_draw_round_rect(ctx, GRect(EMERY_W - 34, 7, 26, 20), 4);
  graphics_draw_text(ctx, count_buf, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(EMERY_W - 34, 8, 26, 16),
                     GTextOverflowModeFill, GTextAlignmentCenter, NULL);

  // Fixed bottom ornate footer strip
  graphics_context_set_fill_color(ctx, bg);
  graphics_fill_rect(ctx, GRect(0, VIEW_BOTTOM, EMERY_W, EMERY_H - VIEW_BOTTOM), 0, GCornerNone);
  graphics_context_set_stroke_color(ctx, dim);
  graphics_context_set_stroke_width(ctx, 1);
  graphics_draw_line(ctx, GPoint(14, EMERY_H - 5), GPoint((EMERY_W / 2) - 8, EMERY_H - 5));
  graphics_draw_line(ctx, GPoint((EMERY_W / 2) + 8, EMERY_H - 5), GPoint(EMERY_W - 14, EMERY_H - 5));
  draw_diamond(ctx, EMERY_W / 2, EMERY_H - 5, 3, gold);
}

static void activate_row(int idx) {
  const QuestLogState *st = quest_store_get();
  if (idx == (int)st->quest_count) {
    if (s_refresh_cb) s_refresh_cb();
    return;
  }
  if (idx >= 0 && idx < (int)st->quest_count) {
    if (s_select_cb) s_select_cb((uint8_t)idx);
  }
}

static void up_click_cb(ClickRecognizerRef recognizer, void *context) {
  (void)recognizer;
  (void)context;
  soft_tick_vibe();
  int rows = total_rows();
  s_selected_idx = (s_selected_idx + rows - 1) % rows;
  ensure_selected_visible(true);
  if (s_layer) layer_mark_dirty(s_layer);
}

static void down_click_cb(ClickRecognizerRef recognizer, void *context) {
  (void)recognizer;
  (void)context;
  soft_tick_vibe();
  int rows = total_rows();
  s_selected_idx = (s_selected_idx + 1) % rows;
  ensure_selected_visible(true);
  if (s_layer) layer_mark_dirty(s_layer);
}

static void select_click_cb(ClickRecognizerRef recognizer, void *context) {
  (void)recognizer;
  (void)context;
  soft_tick_vibe();
  activate_row(s_selected_idx);
}

static void click_config(void *context) {
  (void)context;
  window_single_click_subscribe(BUTTON_ID_UP, up_click_cb);
  window_single_click_subscribe(BUTTON_ID_DOWN, down_click_cb);
  window_single_click_subscribe(BUTTON_ID_SELECT, select_click_cb);
}

#ifdef PBL_PLATFORM_EMERY
static void list_touch_handler(const TouchEvent *event, void *context) {
  (void)context;
  if (!event || !s_win || window_stack_get_top_window() != s_win) return;

  switch (event->type) {
    case TouchEvent_Touchdown:
      if (event->non_navigational) return;
      s_touch_active = true;
      s_touch_dragging = false;
      s_touch_start_x = event->x;
      s_touch_start_y = event->y;
      s_touch_start_scroll = s_scroll_y;
      break;

    case TouchEvent_PositionUpdate: {
      if (!s_touch_active) return;
      int16_t dy = event->y - s_touch_start_y;
      int16_t dx = event->x - s_touch_start_x;
      int16_t abs_dy = dy < 0 ? -dy : dy;
      int16_t abs_dx = dx < 0 ? -dx : dx;
      if (!s_touch_dragging && (abs_dy >= TOUCH_DRAG_SLOP_PX || abs_dx >= TOUCH_DRAG_SLOP_PX)) {
        s_touch_dragging = true;
      }
      if (s_touch_dragging) {
        int16_t next = (int16_t)(s_touch_start_scroll - dy);
        int16_t max_s = max_scroll_y();
        if (next < 0) next = 0;
        if (next > max_s) next = max_s;
        s_scroll_y = next;
        s_target_scroll_y = next;
        if (s_layer) layer_mark_dirty(s_layer);
      }
      break;
    }

    case TouchEvent_Liftoff:
    default: {
      bool was_active = s_touch_active;
      bool was_dragging = s_touch_dragging;
      s_touch_active = false;
      s_touch_dragging = false;
      if (was_active && !was_dragging && event->y >= VIEW_TOP && event->y <= VIEW_BOTTOM) {
        int16_t content_y = (int16_t)((event->y - VIEW_TOP) + s_scroll_y - CONTENT_PAD);
        if (content_y >= 0) {
          int hit_row = content_y / CARD_STRIDE;
          if (hit_row >= 0 && hit_row < total_rows()) {
            s_selected_idx = hit_row;
            soft_tick_vibe();
            if (s_layer) layer_mark_dirty(s_layer);
            activate_row(hit_row);
          }
        }
      }
      break;
    }
  }
}
#endif

static void win_load(Window *window) {
  Layer *root = window_get_root_layer(window);
  s_layer = layer_create(layer_get_bounds(root));
  layer_set_update_proc(s_layer, list_draw);
  layer_add_child(root, s_layer);
  s_intro_step = 0;
  ensure_timer_running();
}

static void win_appear(Window *window) {
  (void)window;
#ifdef PBL_PLATFORM_EMERY
  touch_service_subscribe(list_touch_handler, NULL);
#endif
  ensure_timer_running();
  if (s_layer) layer_mark_dirty(s_layer);
}

static void win_unload(Window *window) {
  (void)window;
  cancel_anim_timer();
#ifdef PBL_PLATFORM_EMERY
  touch_service_unsubscribe();
#endif
  if (s_layer) {
    layer_destroy(s_layer);
    s_layer = NULL;
  }
  if (s_win) {
    window_destroy(s_win);
    s_win = NULL;
  }
}

void quest_list_init(QuestListSelectCb select_cb, QuestListRefreshCb refresh_cb) {
  s_select_cb = select_cb;
  s_refresh_cb = refresh_cb;
  s_selected_idx = 0;
  s_scroll_y = 0;
  s_target_scroll_y = 0;
  s_intro_step = 0;

  s_win = window_create();
  window_set_background_color(s_win, GColorFromRGB(0xFF, 0xFF, 0xAA));
  window_set_click_config_provider(s_win, click_config);
  window_set_window_handlers(s_win, (WindowHandlers){
    .load = win_load,
    .appear = win_appear,
    .unload = win_unload,
  });
  window_stack_push(s_win, true);
}

void quest_list_deinit(void) {
  cancel_anim_timer();
  if (s_win) {
    window_stack_remove(s_win, false);
  }
  s_select_cb = NULL;
  s_refresh_cb = NULL;
}

void quest_list_mark_dirty(void) {
  ensure_timer_running();
  if (s_layer) layer_mark_dirty(s_layer);
}

void quest_list_on_appear(void) {
  if (s_win && window_stack_get_top_window() == s_win) {
    win_appear(s_win);
  }
}
