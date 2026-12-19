#include "quest_detail.h"
#include "protocol.h"
#include "quest_store.h"
#include <pebble.h>
#include <stdio.h>
#include <string.h>

#define EMERY_W 200
#define EMERY_H 228

static Window *s_win = NULL;
static Layer *s_layer = NULL;
static AppTimer *s_anim_timer = NULL;

static uint8_t s_quest_idx = 0;
static QuestDetailActivateCb s_activate_cb = NULL;
static QuestDetailAssignLocCb s_assign_loc_cb = NULL;
static QuestDetailCompleteCb s_complete_cb = NULL;

static bool s_celebrating = false;
static uint8_t s_celeb_step = 0;
static char s_toast[32] = "";
static uint8_t s_toast_ticks = 0;

static void cancel_anim_timer(void) {
  if (s_anim_timer) {
    app_timer_cancel(s_anim_timer);
    s_anim_timer = NULL;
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

static const char *source_name_for(uint8_t src) {
  switch (src) {
    case SRC_CALENDAR: return "Calendar";
    case SRC_TASKS:    return "Tasks";
    case SRC_TODOIST:  return "Todoist";
    case SRC_TICKTICK: return "TickTick";
    default:           return "Quest";
  }
}

static void anim_timer_cb(void *ctx) {
  (void)ctx;
  s_anim_timer = NULL;
  bool keep = false;

  if (s_celebrating) {
    s_celeb_step++;
    if (s_celeb_step >= 18) {
      s_celebrating = false;
      if (s_win) {
        window_stack_remove(s_win, true);
      }
      return;
    }
    keep = true;
  }

  if (s_toast_ticks > 0) {
    s_toast_ticks--;
    if (s_toast_ticks > 0) keep = true;
  }

  if (keep) {
    s_anim_timer = app_timer_register(33, anim_timer_cb, NULL);
  }
  if (s_layer) layer_mark_dirty(s_layer);
}

static void show_toast(const char *msg) {
  strncpy(s_toast, msg, sizeof(s_toast) - 1);
  s_toast[sizeof(s_toast) - 1] = '\0';
  s_toast_ticks = 45;
  if (!s_anim_timer) {
    s_anim_timer = app_timer_register(33, anim_timer_cb, NULL);
  }
  if (s_layer) layer_mark_dirty(s_layer);
}

static void trigger_activate(void) {
  if (s_celebrating) return;
  quest_store_set_active_local(s_quest_idx);
  s_celebrating = true;
  s_celeb_step = 0;
  vibes_double_pulse();
  if (s_activate_cb) s_activate_cb(s_quest_idx);
  if (!s_anim_timer) {
    s_anim_timer = app_timer_register(33, anim_timer_cb, NULL);
  }
  if (s_layer) layer_mark_dirty(s_layer);
}

static void detail_draw(Layer *layer, GContext *ctx) {
  (void)layer;
  GColor bg = GColorFromRGB(0xFF, 0xFF, 0xAA);
  GColor ink = GColorBlack;
  GColor gold = GColorFromRGB(0xAA, 0x55, 0x00);
  GColor crimson = GColorFromRGB(0xAA, 0x00, 0x00);
  GColor dim = GColorFromRGB(0xAA, 0xAA, 0x55);
  GColor muted = GColorFromRGB(0x55, 0x55, 0x55);

  graphics_context_set_fill_color(ctx, bg);
  graphics_fill_rect(ctx, GRect(0, 0, EMERY_W, EMERY_H), 0, GCornerNone);

  QuestLogState *st = quest_store_get();
  if (s_quest_idx >= st->quest_count) return;
  const QuestSummary *q = &st->quests[s_quest_idx];
  bool use_detail = st->detail.loaded && st->detail.index == s_quest_idx;
  uint8_t flags = use_detail ? st->detail.flags : q->flags;
  bool is_active = (flags & FLAG_ACTIVE) != 0;
  bool is_overdue = (flags & FLAG_IS_OVERDUE) != 0;
  const char *title = (use_detail && st->detail.title[0]) ? st->detail.title : q->title;
  const char *due = (use_detail && st->detail.due[0]) ? st->detail.due : q->due;
  const char *loc = (use_detail && st->detail.loc[0]) ? st->detail.loc : (q->loc[0] ? q->loc : "Unassigned");
  const char *src_lbl = (use_detail && st->detail.source[0]) ? st->detail.source : source_name_for(q->source);
  const char *notes = use_detail ? st->detail.notes : "";

  // Top Skyrim header bar
  graphics_context_set_fill_color(ctx, is_active ? crimson : ink);
  graphics_fill_rect(ctx, GRect(0, 0, EMERY_W, 34), 0, GCornerNone);
  graphics_context_set_fill_color(ctx, gold);
  graphics_fill_rect(ctx, GRect(0, 32, EMERY_W, 3), 0, GCornerNone);
  draw_diamond(ctx, 20, 16, 4, is_active ? GColorWhite : gold);
  draw_diamond(ctx, EMERY_W - 20, 16, 4, is_active ? GColorWhite : gold);
  graphics_context_set_text_color(ctx, GColorWhite);
  graphics_draw_text(ctx, is_active ? "CURRENT QUEST" : "QUEST INFO",
                     fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                     GRect(28, 4, EMERY_W - 56, 22),
                     GTextOverflowModeFill, GTextAlignmentCenter, NULL);

  // Source + Due pill row
  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_fill_rect(ctx, GRect(10, 41, EMERY_W - 20, 22), 5, GCornersAll);
  graphics_context_set_stroke_color(ctx, dim);
  graphics_context_set_stroke_width(ctx, 1);
  graphics_draw_round_rect(ctx, GRect(10, 41, EMERY_W - 20, 22), 5);

  graphics_context_set_text_color(ctx, gold);
  graphics_draw_text(ctx, src_lbl, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(16, 43, 80, 16),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
  graphics_context_set_text_color(ctx, is_overdue ? crimson : ink);
  graphics_draw_text(ctx, due, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(96, 43, EMERY_W - 112, 16),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentRight, NULL);

  // Quest Title card
  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_fill_rect(ctx, GRect(10, 68, EMERY_W - 20, 56), 6, GCornersAll);
  graphics_context_set_stroke_color(ctx, is_active ? crimson : dim);
  graphics_context_set_stroke_width(ctx, is_active ? 2 : 1);
  graphics_draw_round_rect(ctx, GRect(10, 68, EMERY_W - 20, 56), 6);

  size_t tlen = strlen(title);
  GFont tfont = fonts_get_system_font(tlen <= 28 ? FONT_KEY_GOTHIC_18_BOLD : FONT_KEY_GOTHIC_14_BOLD);
  graphics_context_set_text_color(ctx, ink);
  graphics_draw_text(ctx, title, tfont,
                     GRect(16, 71, EMERY_W - 32, 50),
                     GTextOverflowModeWordWrap, GTextAlignmentLeft, NULL);

  // Location & Notes
  graphics_context_set_text_color(ctx, gold);
  graphics_draw_text(ctx, "LOCATION", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(12, 128, 74, 16), GTextOverflowModeFill, GTextAlignmentLeft, NULL);
  graphics_context_set_text_color(ctx, ink);
  graphics_draw_text(ctx, loc, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(84, 128, EMERY_W - 96, 18),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentRight, NULL);

  if (notes[0] != '\0') {
    graphics_context_set_text_color(ctx, muted);
    graphics_draw_text(ctx, notes, fonts_get_system_font(FONT_KEY_GOTHIC_14),
                       GRect(12, 146, EMERY_W - 24, 32),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
  }

  // Action bar at bottom
  if (s_toast_ticks > 0 && s_toast[0] != '\0') {
    graphics_context_set_fill_color(ctx, ink);
    graphics_fill_rect(ctx, GRect(12, 184, EMERY_W - 24, 32), 6, GCornersAll);
    graphics_context_set_text_color(ctx, GColorWhite);
    graphics_draw_text(ctx, s_toast, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(16, 190, EMERY_W - 32, 20),
                       GTextOverflowModeFill, GTextAlignmentCenter, NULL);
  } else {
    // Primary action button: SELECT -> Set Active & Open Clairvoyance
    graphics_context_set_fill_color(ctx, crimson);
    graphics_fill_rect(ctx, GRect(10, 180, EMERY_W - 20, 26), 6, GCornersAll);
    graphics_context_set_stroke_color(ctx, ink);
    graphics_context_set_stroke_width(ctx, 1);
    graphics_draw_round_rect(ctx, GRect(10, 180, EMERY_W - 20, 26), 6);
    graphics_context_set_text_color(ctx, GColorWhite);
    graphics_draw_text(ctx, "SELECT: Set Active & Guide",
                       fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(14, 183, EMERY_W - 28, 18),
                       GTextOverflowModeFill, GTextAlignmentCenter, NULL);

    graphics_context_set_text_color(ctx, muted);
    graphics_draw_text(ctx, "UP: Assign Loc  |  DN: Complete",
                       fonts_get_system_font(FONT_KEY_GOTHIC_14),
                       GRect(6, 208, EMERY_W - 12, 16),
                       GTextOverflowModeFill, GTextAlignmentCenter, NULL);
  }

  // Cute Skyrim "QUEST STARTED!" celebration overlay with starburst rays
  if (s_celebrating) {
    int16_t box_h = (s_celeb_step < 5) ? (20 + s_celeb_step * 14) : 94;
    int16_t box_y = (EMERY_H - box_h) / 2;
    graphics_context_set_fill_color(ctx, ink);
    graphics_fill_rect(ctx, GRect(10, box_y, EMERY_W - 20, box_h), 8, GCornersAll);
    graphics_context_set_stroke_color(ctx, gold);
    graphics_context_set_stroke_width(ctx, 2);
    graphics_draw_round_rect(ctx, GRect(10, box_y, EMERY_W - 20, box_h), 8);

    if (box_h >= 64) {
      int16_t cx = EMERY_W / 2;
      int16_t cy = (int16_t)(box_y + 24);
      int16_t r = (int16_t)(8 + ((s_celeb_step % 6) < 3 ? (s_celeb_step % 3) * 2 : (5 - (s_celeb_step % 6)) * 2));
      // Quirky twinkling starburst rays around diamond
      graphics_context_set_stroke_color(ctx, gold);
      graphics_context_set_stroke_width(ctx, 1);
      int16_t ray = (int16_t)(12 + (s_celeb_step % 4) * 2);
      graphics_draw_line(ctx, GPoint(cx - ray, cy), GPoint(cx - ray + 4, cy));
      graphics_draw_line(ctx, GPoint(cx + ray - 4, cy), GPoint(cx + ray, cy));
      graphics_draw_line(ctx, GPoint(cx - ray + 2, cy - 6), GPoint(cx - ray + 5, cy - 3));
      graphics_draw_line(ctx, GPoint(cx + ray - 5, cy - 3), GPoint(cx + ray - 2, cy - 6));

      draw_diamond(ctx, cx, cy, r, crimson);
      draw_diamond(ctx, cx, cy, r / 2, GColorWhite);
      graphics_context_set_text_color(ctx, GColorWhite);
      graphics_draw_text(ctx, "QUEST STARTED!",
                         fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                         GRect(16, box_y + 40, EMERY_W - 32, 22),
                         GTextOverflowModeFill, GTextAlignmentCenter, NULL);
      graphics_context_set_text_color(ctx, bg);
      graphics_draw_text(ctx, "Opening Clairvoyance...",
                         fonts_get_system_font(FONT_KEY_GOTHIC_14),
                         GRect(16, box_y + 64, EMERY_W - 32, 18),
                         GTextOverflowModeFill, GTextAlignmentCenter, NULL);
    }
  }
}

static void detail_select_cb(ClickRecognizerRef recognizer, void *context) {
  (void)recognizer;
  (void)context;
  trigger_activate();
}

static void detail_up_cb(ClickRecognizerRef recognizer, void *context) {
  (void)recognizer;
  (void)context;
  if (s_celebrating) return;
  show_toast("Open map on phone...");
  if (s_assign_loc_cb) s_assign_loc_cb(s_quest_idx);
}

static void detail_down_cb(ClickRecognizerRef recognizer, void *context) {
  (void)recognizer;
  (void)context;
  if (s_celebrating) return;
  vibes_short_pulse();
  if (s_complete_cb) s_complete_cb(s_quest_idx);
  if (s_win) window_stack_remove(s_win, true);
}

static void detail_back_cb(ClickRecognizerRef recognizer, void *context) {
  (void)recognizer;
  (void)context;
  cancel_anim_timer();
  s_celebrating = false;
  if (s_win) window_stack_remove(s_win, true);
}

static void detail_click_config(void *context) {
  (void)context;
  window_single_click_subscribe(BUTTON_ID_SELECT, detail_select_cb);
  window_single_click_subscribe(BUTTON_ID_UP, detail_up_cb);
  window_single_click_subscribe(BUTTON_ID_DOWN, detail_down_cb);
  window_single_click_subscribe(BUTTON_ID_BACK, detail_back_cb);
}

#ifdef PBL_PLATFORM_EMERY
static void detail_touch_handler(const TouchEvent *event, void *context) {
  (void)context;
  if (!event || !s_win || window_stack_get_top_window() != s_win) return;
  if (event->type == TouchEvent_Liftoff && !event->non_navigational) {
    if (event->y >= 175 && event->y <= 212) {
      trigger_activate();
    }
  }
}
#endif

static void detail_win_load(Window *window) {
  Layer *root = window_get_root_layer(window);
  s_layer = layer_create(layer_get_bounds(root));
  layer_set_update_proc(s_layer, detail_draw);
  layer_add_child(root, s_layer);
#ifdef PBL_PLATFORM_EMERY
  touch_service_subscribe(detail_touch_handler, NULL);
#endif
}

static void detail_win_unload(Window *window) {
  (void)window;
  cancel_anim_timer();
  s_celebrating = false;
#ifdef PBL_PLATFORM_EMERY
  // Re-attach list touch handler when detail closes (done via quest_list_resume_touch in main/list)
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

void quest_detail_show(uint8_t quest_index,
                       QuestDetailActivateCb activate_cb,
                       QuestDetailAssignLocCb assign_loc_cb,
                       QuestDetailCompleteCb complete_cb) {
  s_quest_idx = quest_index;
  s_activate_cb = activate_cb;
  s_assign_loc_cb = assign_loc_cb;
  s_complete_cb = complete_cb;
  s_celebrating = false;
  s_toast_ticks = 0;

  if (s_win) {
    if (s_layer) layer_mark_dirty(s_layer);
    return;
  }
  s_win = window_create();
  window_set_background_color(s_win, GColorFromRGB(0xFF, 0xFF, 0xAA));
  window_set_click_config_provider(s_win, detail_click_config);
  window_set_window_handlers(s_win, (WindowHandlers){
    .load = detail_win_load,
    .unload = detail_win_unload,
  });
  window_stack_push(s_win, true);
}

void quest_detail_refresh(void) {
  if (s_layer) layer_mark_dirty(s_layer);
}

void quest_detail_deinit(void) {
  cancel_anim_timer();
  if (s_win) {
    window_stack_remove(s_win, false);
  }
  s_activate_cb = NULL;
  s_assign_loc_cb = NULL;
  s_complete_cb = NULL;
}
