#include "quest_detail.h"
#include "protocol.h"
#include "quest_store.h"
#include <pebble.h>
#include <stdio.h>
#include <string.h>

#define EMERY_W       200
#define EMERY_H       228
#define SIDEBAR_W     36
#define SIDEBAR_X     (EMERY_W - SIDEBAR_W)
#define CONTENT_X     10
#define CONTENT_W     (SIDEBAR_X - CONTENT_X - 10)
#define FIND_BTN_Y    184
#define FIND_BTN_H    34
#define FIND_BTN_W    88
#define DEL_BTN_X     (CONTENT_X + FIND_BTN_W + 6)
#define DEL_BTN_W     (CONTENT_W - FIND_BTN_W - 6)
#define ICON_STRIDE   46
#define NOTCH_Y       58

#define COL_PARCHMENT     GColorFromRGB(0xFF, 0xFC, 0xF0)
#define COL_SIDEBAR       GColorFromRGB(0x9E, 0x2A, 0x2B)
#define COL_SIDEBAR_DARK  GColorFromRGB(0x6E, 0x1A, 0x1B)
#define COL_GOLD          GColorFromRGB(0xD4, 0xA0, 0x24)
#define COL_INK           GColorBlack
#define COL_INK_MUTED     GColorFromRGB(0x78, 0x68, 0x58)
#define COL_DIVIDER       GColorFromRGB(0xD8, 0xC8, 0xA8)

static Window *s_win = NULL;
static Layer *s_layer = NULL;
static AppTimer *s_anim_timer = NULL;

static uint8_t s_quest_idx = 0;
static QuestDetailActivateCb s_activate_cb = NULL;
static QuestDetailAssignLocCb s_assign_loc_cb = NULL;
static QuestDetailCompleteCb s_complete_cb = NULL;
static QuestDetailRequestCb s_request_cb = NULL;
static QuestDetailAiFindCb s_ai_find_cb = NULL;

static bool s_celebrating = false;
static uint8_t s_celeb_step = 0;
static uint8_t s_enter_step = 0;
static uint8_t s_pulse_tick = 0;
static int8_t s_slide_dir = 0; // 0 = open from right, -1 = prev (slide down), +1 = next (slide up)
static int16_t s_sidebar_scroll = 0;
static int16_t s_target_sidebar_scroll = 0;
static char s_toast[32] = "";
static uint8_t s_toast_ticks = 0;

static void cancel_anim_timer(void) {
  if (s_anim_timer) {
    app_timer_cancel(s_anim_timer);
    s_anim_timer = NULL;
  }
}

static void draw_diamond(GContext *ctx, int16_t cx, int16_t cy, int16_t rx, int16_t ry,
                         GColor fill, GColor stroke) {
  GPoint pts[4] = { { 0, -ry }, { rx, 0 }, { 0, ry }, { -rx, 0 } };
  GPathInfo info = { .num_points = 4, .points = pts };
  GPath *path = gpath_create(&info);
  if (path) {
    gpath_move_to(path, GPoint(cx, cy));
    graphics_context_set_fill_color(ctx, fill);
    gpath_draw_filled(ctx, path);
    if (!gcolor_equal(stroke, fill)) {
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_context_set_stroke_width(ctx, 1);
      gpath_draw_outline(ctx, path);
    }
    gpath_destroy(path);
  }
}

// Draw 4-point Gemini sparkle symbol
static void draw_gemini_sparkle(GContext *ctx, int16_t cx, int16_t cy, int16_t r, GColor fill) {
  int16_t inner = (int16_t)(r / 3);
  if (inner < 2) inner = 2;
  GPoint pts[8] = {
    { 0, -r },
    { inner, -inner },
    { r, 0 },
    { inner, inner },
    { 0, r },
    { -inner, inner },
    { -r, 0 },
    { -inner, -inner },
  };
  GPathInfo info = { .num_points = 8, .points = pts };
  GPath *path = gpath_create(&info);
  if (path) {
    gpath_move_to(path, GPoint(cx, cy));
    graphics_context_set_fill_color(ctx, fill);
    gpath_draw_filled(ctx, path);
    gpath_destroy(path);
  }
}

// Skyrim diamond-tipped divider line:  ---◆---
static void draw_skyrim_divider(GContext *ctx, int16_t x0, int16_t x1, int16_t y) {
  int16_t mid = (int16_t)((x0 + x1) / 2);
  graphics_context_set_stroke_color(ctx, COL_DIVIDER);
  graphics_context_set_stroke_width(ctx, 1);
  graphics_draw_line(ctx, GPoint(x0, y), GPoint(mid - 6, y));
  graphics_draw_line(ctx, GPoint(mid + 6, y), GPoint(x1, y));
  draw_diamond(ctx, mid, y, 3, 3, COL_GOLD, COL_SIDEBAR);
}

// Hand-drawn moving Skyrim quest sketches in the right sidebar
static void draw_sidebar_quest_icon(GContext *ctx, int16_t cx, int16_t cy,
                                    uint8_t flags, uint8_t source, bool is_current) {
  GColor ink = is_current ? GColorWhite : GColorFromRGB(0xF0, 0xD8, 0xD8);
  graphics_context_set_stroke_color(ctx, ink);
  graphics_context_set_fill_color(ctx, ink);
  graphics_context_set_stroke_width(ctx, 2);
  uint8_t phase = (uint8_t)((s_pulse_tick / 5) % 4);

  if (flags & FLAG_ACTIVE) {
    int16_t float_y = (is_current && phase == 1) ? -1 : (is_current && phase == 3) ? 1 : 0;
    draw_diamond(ctx, cx, (int16_t)(cy + float_y), 8, 10, COL_GOLD, ink);
    draw_diamond(ctx, cx, (int16_t)(cy + float_y), 3, 4, GColorWhite, GColorWhite);
    return;
  }

  if (flags & FLAG_IS_HOME) {
    graphics_draw_line(ctx, GPoint(cx - 8, cy + 1), GPoint(cx, cy - 7));
    graphics_draw_line(ctx, GPoint(cx, cy - 7), GPoint(cx + 8, cy + 1));
    graphics_draw_rect(ctx, GRect(cx - 6, cy + 1, 12, 8));
    graphics_draw_rect(ctx, GRect(cx - 2, cy + 4, 4, 5));
    graphics_draw_line(ctx, GPoint(cx + 4, cy - 3), GPoint(cx + 4, cy - 7));
    if (is_current) {
      graphics_draw_circle(ctx, GPoint(cx + 5 + (phase % 2), cy - 9 - phase), 1);
    }
    return;
  }

  if (source == SRC_CALENDAR) {
    graphics_draw_round_rect(ctx, GRect(cx - 7, cy - 6, 14, 13), 2);
    graphics_draw_line(ctx, GPoint(cx - 7, cy - 2), GPoint(cx + 7, cy - 2));
    graphics_draw_line(ctx, GPoint(cx - 4, cy - 9), GPoint(cx - 4, cy - 5));
    graphics_draw_line(ctx, GPoint(cx + 4, cy - 9), GPoint(cx + 4, cy - 5));
    if (is_current && (phase % 2 == 1)) {
      graphics_draw_line(ctx, GPoint(cx + 2, cy + 6), GPoint(cx + 6, cy + 2));
    }
    return;
  }

  int16_t tilt = (is_current && phase == 1) ? -1 : 0;
  graphics_draw_round_rect(ctx, GRect(cx - 7, cy - 7 + tilt, 14, 14), 3);
  graphics_draw_line(ctx, GPoint(cx - 3, cy + tilt), GPoint(cx - 1, cy + 3 + tilt));
  graphics_draw_line(ctx, GPoint(cx - 1, cy + 3 + tilt), GPoint(cx + 4, cy - 3 + tilt));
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

static void update_sidebar_target(void) {
  s_target_sidebar_scroll = (int16_t)((int)s_quest_idx * ICON_STRIDE);
}

static void anim_timer_cb(void *ctx) {
  (void)ctx;
  s_anim_timer = NULL;
  s_pulse_tick = (uint8_t)((s_pulse_tick + 1) % 40);

  if (s_enter_step < 6) {
    s_enter_step++;
  }

  int16_t sdiff = (int16_t)(s_target_sidebar_scroll - s_sidebar_scroll);
  if (sdiff >= -2 && sdiff <= 2) {
    s_sidebar_scroll = s_target_sidebar_scroll;
  } else {
    int16_t step = (int16_t)(sdiff / 2);
    if (step == 0) step = (sdiff > 0) ? 2 : -2;
    s_sidebar_scroll = (int16_t)(s_sidebar_scroll + step);
  }

  if (s_celebrating) {
    s_celeb_step++;
    if (s_celeb_step >= 18) {
      s_celebrating = false;
      if (s_win) {
        window_stack_remove(s_win, true);
      }
      return;
    }
  }

  if (s_toast_ticks > 0) {
    s_toast_ticks--;
  }

  s_anim_timer = app_timer_register(33, anim_timer_cb, NULL);
  if (s_layer) layer_mark_dirty(s_layer);
}

static void start_anim_timer(void) {
  if (!s_anim_timer) {
    s_anim_timer = app_timer_register(33, anim_timer_cb, NULL);
  }
}

static void show_toast(const char *msg) {
  strncpy(s_toast, msg, sizeof(s_toast) - 1);
  s_toast[sizeof(s_toast) - 1] = '\0';
  s_toast_ticks = 45;
  start_anim_timer();
  if (s_layer) layer_mark_dirty(s_layer);
}

static void trigger_activate(void) {
  if (s_celebrating) return;
  quest_store_set_active_local(s_quest_idx);
  s_celebrating = true;
  s_celeb_step = 0;
  vibes_double_pulse();
  if (s_activate_cb) s_activate_cb(s_quest_idx);
  start_anim_timer();
  if (s_layer) layer_mark_dirty(s_layer);
}

static void trigger_ai_find(void) {
  if (s_celebrating) return;
  vibes_short_pulse();
  show_toast("Asking Gemini...");
  if (s_ai_find_cb) {
    s_ai_find_cb(s_quest_idx);
  } else if (s_assign_loc_cb) {
    s_assign_loc_cb(s_quest_idx);
  }
}

static void trigger_delete(void) {
  if (s_celebrating) return;
  vibes_double_pulse();
  if (s_complete_cb) s_complete_cb(s_quest_idx);
  if (s_win) {
    window_stack_remove(s_win, true);
  }
}

static void detail_draw(Layer *layer, GContext *ctx) {
  (void)layer;
  graphics_context_set_fill_color(ctx, COL_PARCHMENT);
  graphics_fill_rect(ctx, GRect(0, 0, EMERY_W, EMERY_H), 0, GCornerNone);

  QuestLogState *st = quest_store_get();
  if (s_quest_idx >= st->quest_count) return;
  const QuestSummary *q = &st->quests[s_quest_idx];
  bool use_detail = st->detail.loaded && st->detail.index == s_quest_idx;

  const char *title = (use_detail && st->detail.title[0]) ? st->detail.title : q->title;
  const char *due   = (use_detail && st->detail.due[0])   ? st->detail.due   : q->due;
  const char *loc   = (use_detail && st->detail.loc[0])   ? st->detail.loc   : q->loc;
  const char *src   = (use_detail && st->detail.source[0])? st->detail.source: source_name_for(q->source);
  const char *notes = (use_detail && st->detail.notes[0]) ? st->detail.notes : "";
  uint8_t flags     = use_detail ? st->detail.flags : q->flags;

  int16_t x0 = CONTENT_X;
  int16_t y = 10;

  // 1. Top meta row: Skyrim mini-diamond + Date (if not Anytime) + Quest counter
  draw_diamond(ctx, (int16_t)(x0 + 4), (int16_t)(y + 10), 4, 5,
               (flags & FLAG_ACTIVE) ? COL_GOLD : COL_SIDEBAR, COL_SIDEBAR_DARK);
  char meta[48];
  bool show_due = due[0] && strcmp(due, "Anytime") != 0;
  if (show_due) {
    snprintf(meta, sizeof(meta), "%s · %u/%u",
             due, (unsigned)(s_quest_idx + 1), (unsigned)st->quest_count);
  } else {
    snprintf(meta, sizeof(meta), "%s · %u/%u",
             src, (unsigned)(s_quest_idx + 1), (unsigned)st->quest_count);
  }
  graphics_context_set_text_color(ctx, (flags & FLAG_IS_OVERDUE) ? COL_SIDEBAR : COL_INK_MUTED);
  graphics_draw_text(ctx, meta, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(x0 + 13, y + 2, CONTENT_W - 55, 18),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

  if (flags & FLAG_ACTIVE) {
    graphics_context_set_text_color(ctx, COL_GOLD);
    graphics_draw_text(ctx, "ACTIVE", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(x0 + CONTENT_W - 44, y + 3, 44, 18),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentRight, NULL);
  }
  y = (int16_t)(y + 24);

  // 2. Quest Title (big & bold)
  graphics_context_set_text_color(ctx, COL_INK);
  graphics_draw_text(ctx, title, fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                     GRect(x0, y, CONTENT_W, 56),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
  y = (int16_t)(y + 56);

  // 3. Location line
  const char *loc_txt = loc[0] ? loc : "No location yet";
  graphics_context_set_text_color(ctx, loc[0] ? COL_SIDEBAR : COL_INK_MUTED);
  graphics_draw_text(ctx, loc_txt, fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                     GRect(x0, y, CONTENT_W, 24),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
  y = (int16_t)(y + 28);

  // Skyrim diamond-tipped divider
  draw_skyrim_divider(ctx, x0, (int16_t)(x0 + CONTENT_W), y);
  y = (int16_t)(y + 6);

  // 4. Notes (flows cleanly in same view)
  const char *body_txt = notes[0] ? notes : "SEL: Start · HOLD DN: Delete";
  graphics_context_set_text_color(ctx, COL_INK_MUTED);
  graphics_draw_text(ctx, body_txt, fonts_get_system_font(FONT_KEY_GOTHIC_14),
                     GRect(x0, y, CONTENT_W, FIND_BTN_Y - y - 6),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

  // 5. Action row: "Find Loc" (Gemini sparkle) + "Delete"
  GRect find_btn = GRect(CONTENT_X, FIND_BTN_Y, FIND_BTN_W, FIND_BTN_H);
  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_fill_rect(ctx, find_btn, 6, GCornersAll);
  graphics_context_set_stroke_color(ctx, COL_SIDEBAR);
  graphics_context_set_stroke_width(ctx, 1);
  graphics_draw_round_rect(ctx, find_btn, 6);

  int16_t spark_r = (s_pulse_tick % 20 < 10) ? 7 : 6;
  draw_gemini_sparkle(ctx, (int16_t)(CONTENT_X + 13), (int16_t)(FIND_BTN_Y + FIND_BTN_H / 2), spark_r, COL_SIDEBAR);
  graphics_context_set_text_color(ctx, COL_SIDEBAR);
  graphics_draw_text(ctx, "Find Loc",
                     fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(CONTENT_X + 23, FIND_BTN_Y + 7, FIND_BTN_W - 25, 20),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

  GRect del_btn = GRect(DEL_BTN_X, FIND_BTN_Y, DEL_BTN_W, FIND_BTN_H);
  graphics_context_set_fill_color(ctx, COL_SIDEBAR);
  graphics_fill_rect(ctx, del_btn, 6, GCornersAll);
  graphics_context_set_text_color(ctx, GColorWhite);
  graphics_draw_text(ctx, "Delete",
                     fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(DEL_BTN_X, FIND_BTN_Y + 7, DEL_BTN_W, 20),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

  // 6. Pebble Timeline Right Sidebar showing ALL scrollable quest symbols!
  graphics_context_set_fill_color(ctx, COL_SIDEBAR);
  graphics_fill_rect(ctx, GRect(SIDEBAR_X, 0, SIDEBAR_W, EMERY_H), 0, GCornerNone);
  graphics_context_set_stroke_color(ctx, COL_SIDEBAR_DARK);
  graphics_context_set_stroke_width(ctx, 1);
  graphics_draw_line(ctx, GPoint(SIDEBAR_X, 0), GPoint(SIDEBAR_X, EMERY_H));

  // Triangular notch pointing at the active quest symbol
  GPoint notch_pts[3] = {
    { (int16_t)(SIDEBAR_X + 1), (int16_t)(NOTCH_Y - 8) },
    { (int16_t)(SIDEBAR_X - 8), NOTCH_Y },
    { (int16_t)(SIDEBAR_X + 1), (int16_t)(NOTCH_Y + 8) },
  };
  GPathInfo notch_info = { .num_points = 3, .points = notch_pts };
  GPath *notch = gpath_create(&notch_info);
  if (notch) {
    graphics_context_set_fill_color(ctx, COL_SIDEBAR);
    gpath_draw_filled(ctx, notch);
    gpath_destroy(notch);
  }

  // Render scrollable quest icons along the right sidebar
  int16_t icon_cx = (int16_t)(SIDEBAR_X + SIDEBAR_W / 2);
  for (uint8_t i = 0; i < st->quest_count; i++) {
    int16_t icon_cy = (int16_t)(NOTCH_Y + (int)i * ICON_STRIDE - s_sidebar_scroll);
    if (icon_cy < 16 || icon_cy > EMERY_H - 16) continue;
    bool cur = (i == s_quest_idx);
    int16_t pop_dy = (cur && s_enter_step < 5) ? (int16_t)((s_enter_step % 2 == 0) ? -2 : 0) : 0;
    draw_sidebar_quest_icon(ctx, icon_cx, (int16_t)(icon_cy + pop_dy),
                            st->quests[i].flags, st->quests[i].source, cur);
    if (cur && s_enter_step < 6) {
      graphics_context_set_stroke_color(ctx, COL_GOLD);
      graphics_context_set_stroke_width(ctx, 2);
      int16_t d = (int16_t)(10 + s_enter_step / 2);
      graphics_draw_line(ctx, GPoint(icon_cx - d, icon_cy - d), GPoint(icon_cx - d - 2, icon_cy - d - 2));
      graphics_draw_line(ctx, GPoint(icon_cx + d, icon_cy - d), GPoint(icon_cx + d + 2, icon_cy - d - 2));
      graphics_draw_line(ctx, GPoint(icon_cx - d, icon_cy + d), GPoint(icon_cx - d - 2, icon_cy + d + 2));
      graphics_draw_line(ctx, GPoint(icon_cx + d, icon_cy + d), GPoint(icon_cx + d + 2, icon_cy + d + 2));
    }
  }

  // Subtle top/bottom scroll indicators in the sidebar if more quests exist
  if (s_quest_idx > 0) {
    graphics_context_set_fill_color(ctx, COL_GOLD);
    graphics_fill_circle(ctx, GPoint(icon_cx, 10), 2);
  }
  if (s_quest_idx + 1 < st->quest_count) {
    graphics_context_set_fill_color(ctx, COL_GOLD);
    graphics_fill_circle(ctx, GPoint(icon_cx, EMERY_H - 10), 2);
  }

  // Toast overlay
  if (s_toast_ticks > 0 && s_toast[0]) {
    GRect toast_r = GRect(14, 8, SIDEBAR_X - 22, 24);
    graphics_context_set_fill_color(ctx, COL_INK);
    graphics_fill_rect(ctx, toast_r, 4, GCornersAll);
    graphics_context_set_text_color(ctx, GColorWhite);
    graphics_draw_text(ctx, s_toast, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       toast_r, GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
  }

  // Celebration overlay ("QUEST STARTED!")
  if (s_celebrating) {
    graphics_context_set_fill_color(ctx, COL_INK);
    graphics_fill_rect(ctx, GRect(10, 48, EMERY_W - 20, 128), 10, GCornersAll);
    graphics_context_set_stroke_color(ctx, COL_GOLD);
    graphics_context_set_stroke_width(ctx, 2);
    graphics_draw_round_rect(ctx, GRect(10, 48, EMERY_W - 20, 128), 10);

    int16_t cx = EMERY_W / 2;
    int16_t cy = 94;
    int16_t r = (int16_t)(12 + (s_celeb_step % 6) * 2);

    graphics_context_set_stroke_color(ctx, COL_GOLD);
    graphics_context_set_stroke_width(ctx, 2);
    int16_t ray_in = (int16_t)(r + 4);
    int16_t ray_out = (int16_t)(r + 9 + (s_celeb_step % 3) * 2);
    if ((s_celeb_step % 2) == 0) {
      graphics_draw_line(ctx, GPoint(cx, cy - ray_in), GPoint(cx, cy - ray_out));
      graphics_draw_line(ctx, GPoint(cx, cy + ray_in), GPoint(cx, cy + ray_out));
      graphics_draw_line(ctx, GPoint(cx - ray_in, cy), GPoint(cx - ray_out, cy));
      graphics_draw_line(ctx, GPoint(cx + ray_in, cy), GPoint(cx + ray_out, cy));
    } else {
      int16_t d_in = (int16_t)((ray_in * 7) / 10);
      int16_t d_out = (int16_t)((ray_out * 7) / 10);
      graphics_draw_line(ctx, GPoint(cx - d_in, cy - d_in), GPoint(cx - d_out, cy - d_out));
      graphics_draw_line(ctx, GPoint(cx + d_in, cy - d_in), GPoint(cx + d_out, cy - d_out));
      graphics_draw_line(ctx, GPoint(cx - d_in, cy + d_in), GPoint(cx - d_out, cy + d_out));
      graphics_draw_line(ctx, GPoint(cx + d_in, cy + d_in), GPoint(cx + d_out, cy + d_out));
    }

    draw_diamond(ctx, cx, cy, r, r, COL_GOLD, GColorWhite);
    draw_diamond(ctx, cx, cy, (int16_t)(r / 2), (int16_t)(r / 2), GColorWhite, GColorWhite);

    graphics_context_set_text_color(ctx, GColorWhite);
    graphics_draw_text(ctx, "QUEST STARTED!", fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                       GRect(14, 130, EMERY_W - 28, 30),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
  }
}

static void up_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  if (s_celebrating) return;
  if (s_quest_idx > 0) {
    s_quest_idx--;
    s_slide_dir = -1;
    s_enter_step = 0;
    update_sidebar_target();
    vibes_short_pulse();
    if (s_request_cb) s_request_cb(s_quest_idx);
    start_anim_timer();
    if (s_layer) layer_mark_dirty(s_layer);
  }
}

static void down_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  if (s_celebrating) return;
  const QuestLogState *st = quest_store_get();
  if (s_quest_idx + 1 < st->quest_count) {
    s_quest_idx++;
    s_slide_dir = 1;
    s_enter_step = 0;
    update_sidebar_target();
    vibes_short_pulse();
    if (s_request_cb) s_request_cb(s_quest_idx);
    start_anim_timer();
    if (s_layer) layer_mark_dirty(s_layer);
  }
}

static void select_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  trigger_activate();
}

static void select_long_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  trigger_ai_find();
}

static void down_long_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  trigger_delete();
}

static void click_config(void *ctx) {
  (void)ctx;
  window_single_click_subscribe(BUTTON_ID_UP, up_click);
  window_single_click_subscribe(BUTTON_ID_DOWN, down_click);
  window_single_click_subscribe(BUTTON_ID_SELECT, select_click);
  window_long_click_subscribe(BUTTON_ID_SELECT, 600, select_long_click, NULL);
  window_long_click_subscribe(BUTTON_ID_DOWN, 600, down_long_click, NULL);
}

#ifdef PBL_PLATFORM_EMERY
static void detail_touch_handler(const TouchEvent *event, void *context) {
  (void)context;
  if (!event || event->type != TouchEvent_Liftoff) return;
  if (s_celebrating) return;

  if (event->y >= FIND_BTN_Y - 4 && event->x < DEL_BTN_X) {
    trigger_ai_find();
  } else if (event->y >= FIND_BTN_Y - 4 && event->x < SIDEBAR_X) {
    trigger_delete();
  } else if (event->y < FIND_BTN_Y - 4 && event->x < SIDEBAR_X) {
    trigger_activate();
  }
}
#endif

static void win_load(Window *window) {
  Layer *root = window_get_root_layer(window);
  s_layer = layer_create(layer_get_bounds(root));
  layer_set_update_proc(s_layer, detail_draw);
  layer_add_child(root, s_layer);
  s_enter_step = 0;
  s_slide_dir = 0;
  update_sidebar_target();
  s_sidebar_scroll = s_target_sidebar_scroll;
  start_anim_timer();
}

static void win_appear(Window *window) {
  (void)window;
#ifdef PBL_PLATFORM_EMERY
  touch_service_subscribe(detail_touch_handler, NULL);
#endif
  start_anim_timer();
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

void quest_detail_show(uint8_t quest_index,
                       QuestDetailActivateCb activate_cb,
                       QuestDetailAssignLocCb assign_loc_cb,
                       QuestDetailCompleteCb complete_cb,
                       QuestDetailRequestCb request_cb,
                       QuestDetailAiFindCb ai_find_cb) {
  s_quest_idx = quest_index;
  s_activate_cb = activate_cb;
  s_assign_loc_cb = assign_loc_cb;
  s_complete_cb = complete_cb;
  s_request_cb = request_cb;
  s_ai_find_cb = ai_find_cb;
  s_celebrating = false;
  s_celeb_step = 0;
  s_toast_ticks = 0;
  s_toast[0] = '\0';

  if (s_win) {
    window_stack_remove(s_win, false);
  }
  s_win = window_create();
  window_set_background_color(s_win, COL_PARCHMENT);
  window_set_click_config_provider(s_win, click_config);
  window_set_window_handlers(s_win, (WindowHandlers){
    .load = win_load,
    .appear = win_appear,
    .unload = win_unload,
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
  s_request_cb = NULL;
  s_ai_find_cb = NULL;
}
