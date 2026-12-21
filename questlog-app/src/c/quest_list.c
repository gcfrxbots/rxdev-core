#include "quest_list.h"
#include "protocol.h"
#include "quest_store.h"
#include <pebble.h>
#include <stdio.h>
#include <string.h>

#define EMERY_W       200
#define EMERY_H       228
#define HEADER_H      26
#define OVAL_TAB_W    54
#define OVAL_TAB_H    12
#define VIEW_TOP      (HEADER_H + OVAL_TAB_H + 2)
#define VIEW_BOTTOM   228
#define VIEW_H        (VIEW_BOTTOM - VIEW_TOP)

#define SIDEBAR_W     38
#define SIDEBAR_X     (EMERY_W - SIDEBAR_W)
#define CONTENT_X     12
#define CONTENT_W     (SIDEBAR_X - CONTENT_X - 10)
#define ROW_STRIDE    88
#define CONTENT_PAD   6
#define TOP_POPUP_H   34
#define MAX_SUG_ITEMS 3

#define COL_PARCHMENT     GColorFromRGB(0xFF, 0xFC, 0xF0)
#define COL_SIDEBAR       GColorFromRGB(0x9E, 0x2A, 0x2B)
#define COL_SIDEBAR_DARK  GColorFromRGB(0x6E, 0x1A, 0x1B)
#define COL_POPUP_DARK    GColorFromRGB(0x44, 0x14, 0x16)
#define COL_GOLD          GColorFromRGB(0xD4, 0xA0, 0x24)
#define COL_INK           GColorBlack
#define COL_INK_MUTED     GColorFromRGB(0x78, 0x68, 0x58)
#define COL_DIVIDER       GColorFromRGB(0xD8, 0xC8, 0xA8)

typedef struct {
  uint8_t server_idx;
  char title[48];
  char loc[32];
  char due[24];
  char reason[84];
} SugItem;

static Window *s_win = NULL;
static Layer *s_layer = NULL;
static AppTimer *s_anim_timer = NULL;

static QuestListSelectCb s_select_cb = NULL;
static QuestListRefreshCb s_refresh_cb = NULL;
static QuestListSuggestCb s_suggest_cb = NULL;
static QuestListSuggestActionCb s_suggest_action_cb = NULL;

static int s_selected_idx = 0;
static bool s_top_popup_selected = false;
static int16_t s_scroll_y = 0;
static int16_t s_target_scroll_y = 0;
static int16_t s_notch_y = VIEW_TOP + 38;
static int16_t s_target_notch_y = VIEW_TOP + 38;
static int16_t s_shutter_h = 0;
static int16_t s_target_shutter_h = 0;
static uint8_t s_pulse_tick = 0;
static uint8_t s_move_anim = 0;
static uint8_t s_ink_draw = 10;
static char s_toast_text[40] = "";
static uint8_t s_toast_ticks = 0;
static char s_last_status_seen[40] = "";

// 3-item Dark "New Quests" screen + detail sub-view
static bool s_sug_mode = false;
static bool s_sug_detail = false;
static uint8_t s_sug_count = 0;
static uint8_t s_sug_sel = 0;
static SugItem s_sug_items[MAX_SUG_ITEMS];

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
  if (st->quest_count == 0) return 0;
  return (int)st->quest_count + 1;
}

static int16_t max_scroll_y(void) {
  int rows = total_rows();
  if (rows == 0) return 0;
  int16_t content_h = (int16_t)(rows * ROW_STRIDE + CONTENT_PAD * 2);
  int16_t m = (int16_t)(content_h - VIEW_H);
  return (m > 0) ? m : 0;
}

static void update_targets(void) {
  int rows = total_rows();
  if (rows == 0) {
    s_selected_idx = 0;
    s_target_scroll_y = 0;
    s_target_notch_y = VIEW_TOP + 36;
    return;
  }

  if (s_top_popup_selected) {
    s_target_scroll_y = 0;
    s_target_shutter_h = TOP_POPUP_H;
    s_target_notch_y = HEADER_H + 17;
    return;
  }
  s_target_shutter_h = 0;

  if (s_selected_idx < 0) s_selected_idx = 0;
  if (s_selected_idx >= rows) s_selected_idx = rows - 1;

  int16_t item_top = (int16_t)(CONTENT_PAD + s_selected_idx * ROW_STRIDE);
  int16_t item_bottom = (int16_t)(item_top + ROW_STRIDE);
  int16_t desired = s_target_scroll_y;
  if (item_top - CONTENT_PAD < desired) {
    desired = (int16_t)(item_top - CONTENT_PAD);
  } else if (item_bottom + CONTENT_PAD > desired + VIEW_H) {
    desired = (int16_t)(item_bottom + CONTENT_PAD - VIEW_H);
  }
  int16_t max_s = max_scroll_y();
  if (desired < 0) desired = 0;
  if (desired > max_s) desired = max_s;
  s_target_scroll_y = desired;

  s_target_notch_y = (int16_t)(VIEW_TOP + item_top - desired + 36);
  if (s_target_notch_y < VIEW_TOP + 20) s_target_notch_y = VIEW_TOP + 20;
  if (s_target_notch_y > VIEW_BOTTOM - 20) s_target_notch_y = VIEW_BOTTOM - 20;
}

static void cancel_anim_timer(void) {
  if (s_anim_timer) {
    app_timer_cancel(s_anim_timer);
    s_anim_timer = NULL;
  }
}

static int16_t ease_toward(int16_t cur, int16_t target) {
  int16_t diff = (int16_t)(target - cur);
  if (diff >= -2 && diff <= 2) return target;
  int16_t step = (int16_t)(diff / 2);
  if (step == 0) step = (diff > 0) ? 2 : -2;
  return (int16_t)(cur + step);
}

static void anim_timer_cb(void *ctx) {
  (void)ctx;
  s_anim_timer = NULL;
  s_pulse_tick = (uint8_t)((s_pulse_tick + 1) % 48);
  if (s_move_anim > 0) s_move_anim--;
  if (s_ink_draw < 10) s_ink_draw++;
  if (s_toast_ticks > 0) s_toast_ticks--;

  s_scroll_y = ease_toward(s_scroll_y, s_target_scroll_y);
  s_notch_y = ease_toward(s_notch_y, s_target_notch_y);
  s_shutter_h = ease_toward(s_shutter_h, s_target_shutter_h);

  s_anim_timer = app_timer_register(36, anim_timer_cb, NULL);
  if (s_layer) layer_mark_dirty(s_layer);
}

static void ensure_timer_running(void) {
  if (!s_anim_timer) {
    s_anim_timer = app_timer_register(36, anim_timer_cb, NULL);
  }
}

static void draw_diamond(GContext *ctx, int16_t cx, int16_t cy, int16_t rx, int16_t ry,
                         GColor fill, GColor stroke) {
  GPoint pts[4] = {
    { cx, (int16_t)(cy - ry) },
    { (int16_t)(cx + rx), cy },
    { cx, (int16_t)(cy + ry) },
    { (int16_t)(cx - rx), cy },
  };
  GPathInfo info = { .num_points = 4, .points = pts };
  GPath *p = gpath_create(&info);
  if (p) {
    graphics_context_set_fill_color(ctx, fill);
    gpath_draw_filled(ctx, p);
    if (!gcolor_equal(stroke, fill)) {
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_context_set_stroke_width(ctx, 1);
      gpath_draw_outline(ctx, p);
    }
    gpath_destroy(p);
  }
}

static void draw_quill_sketch(GContext *ctx, int16_t cx, int16_t cy, GColor ink, GColor quill_col) {
  uint8_t phase = (uint8_t)((s_pulse_tick / 5) % 4);
  graphics_context_set_stroke_color(ctx, ink);
  graphics_context_set_stroke_width(ctx, 2);
  graphics_draw_round_rect(ctx, GRect(cx - 6, cy - 5, 11, 11), 2);
  int16_t w = (phase == 0) ? 2 : (phase == 1) ? 4 : (phase == 2) ? 6 : 3;
  graphics_draw_line(ctx, GPoint(cx - 3, cy - 1), GPoint(cx - 3 + w, cy - 1));
  graphics_draw_line(ctx, GPoint(cx - 3, cy + 2), GPoint(cx + 1, cy + 2));
  int16_t qx = (int16_t)(cx - 2 + w);
  graphics_context_set_stroke_color(ctx, quill_col);
  graphics_draw_line(ctx, GPoint(qx, cy - 1), GPoint(qx + 4, cy - 8));
}

static void draw_sidebar_sketch(GContext *ctx, int16_t cx, int16_t cy,
                                uint8_t flags, uint8_t source,
                                bool is_refresh, bool selected) {
  graphics_context_set_stroke_color(ctx, GColorWhite);
  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_context_set_stroke_width(ctx, 2);

  uint8_t phase = (uint8_t)((s_pulse_tick / 6) % 4);

  if (is_refresh) {
    graphics_draw_circle(ctx, GPoint(cx, cy), 8);
    graphics_context_set_stroke_color(ctx, COL_GOLD);
    if (phase == 0 || phase == 2) {
      graphics_draw_line(ctx, GPoint(cx, cy - 6), GPoint(cx, cy + 6));
    } else {
      graphics_draw_line(ctx, GPoint(cx - 5, cy - 4), GPoint(cx + 5, cy + 4));
    }
    graphics_fill_circle(ctx, GPoint(cx, cy), 2);
    return;
  }

  if (flags & FLAG_ACTIVE) {
    int16_t float_y = (phase == 1) ? -1 : (phase == 3) ? 1 : 0;
    draw_diamond(ctx, cx, (int16_t)(cy + float_y), 8, 10, COL_GOLD, GColorWhite);
    draw_diamond(ctx, cx, (int16_t)(cy + float_y), 3, 4, GColorWhite, GColorWhite);
    if (phase % 2 == 0) {
      graphics_draw_pixel(ctx, GPoint(cx - 11, cy - 9));
      graphics_draw_pixel(ctx, GPoint(cx + 11, cy + 9));
    } else {
      graphics_draw_pixel(ctx, GPoint(cx + 11, cy - 9));
      graphics_draw_pixel(ctx, GPoint(cx - 11, cy + 9));
    }
    return;
  }

  if (flags & FLAG_IS_HOME) {
    graphics_draw_line(ctx, GPoint(cx - 8, cy + 1), GPoint(cx, cy - 7));
    graphics_draw_line(ctx, GPoint(cx, cy - 7), GPoint(cx + 8, cy + 1));
    graphics_draw_rect(ctx, GRect(cx - 6, cy + 1, 12, 8));
    graphics_draw_rect(ctx, GRect(cx - 2, cy + 4, 4, 5));
    graphics_draw_line(ctx, GPoint(cx + 4, cy - 3), GPoint(cx + 4, cy - 7));
    graphics_draw_circle(ctx, GPoint(cx + 5 + (phase % 2), cy - 9 - phase), 1);
    return;
  }

  if (source == SRC_CALENDAR) {
    graphics_draw_round_rect(ctx, GRect(cx - 7, cy - 6, 14, 13), 2);
    graphics_draw_line(ctx, GPoint(cx - 7, cy - 2), GPoint(cx + 7, cy - 2));
    graphics_draw_line(ctx, GPoint(cx - 4, cy - 9), GPoint(cx - 4, cy - 5));
    graphics_draw_line(ctx, GPoint(cx + 4, cy - 9), GPoint(cx + 4, cy - 5));
    if (selected && (phase % 2 == 1)) {
      graphics_draw_line(ctx, GPoint(cx + 2, cy + 6), GPoint(cx + 6, cy + 2));
    }
    return;
  }

  int16_t tilt = (selected && phase == 1) ? -1 : 0;
  graphics_draw_round_rect(ctx, GRect(cx - 7, cy - 7 + tilt, 14, 14), 3);
  graphics_draw_line(ctx, GPoint(cx - 3, cy + tilt), GPoint(cx - 1, cy + 3 + tilt));
  graphics_draw_line(ctx, GPoint(cx - 1, cy + 3 + tilt), GPoint(cx + 4, cy - 3 + tilt));
}

static void draw_empty_timeline_mascot(GContext *ctx, int16_t cx, int16_t cy, const QuestLogState *st) {
  uint8_t phase = (uint8_t)((s_pulse_tick / 6) % 4);
  int16_t bob = (phase == 1) ? -2 : (phase == 3) ? 1 : 0;
  int16_t y = (int16_t)(cy + bob);

  graphics_context_set_stroke_color(ctx, COL_SIDEBAR);
  graphics_context_set_stroke_width(ctx, 2);
  int16_t ray = (phase % 2 == 0) ? 6 : 3;
  graphics_draw_line(ctx, GPoint(cx, y - 22 - ray), GPoint(cx, y - 19));
  graphics_draw_line(ctx, GPoint(cx - 18 - ray, y - 7), GPoint(cx - 15, y - 5));
  graphics_draw_line(ctx, GPoint(cx + 18 + ray, y - 7), GPoint(cx + 15, y - 5));

  draw_diamond(ctx, cx, y, 16, 18, COL_GOLD, COL_INK);
  graphics_context_set_stroke_color(ctx, COL_INK);
  graphics_context_set_stroke_width(ctx, 2);
  if (phase == 3) {
    graphics_draw_line(ctx, GPoint(cx - 7, y - 2), GPoint(cx - 3, y - 2));
    graphics_draw_line(ctx, GPoint(cx + 3, y - 2), GPoint(cx + 7, y - 2));
  } else {
    graphics_draw_line(ctx, GPoint(cx - 5, y - 4), GPoint(cx - 5, y));
    graphics_draw_line(ctx, GPoint(cx + 5, y - 4), GPoint(cx + 5, y));
  }
  graphics_draw_line(ctx, GPoint(cx - 4, y + 4), GPoint(cx, y + 6));
  graphics_draw_line(ctx, GPoint(cx, y + 6), GPoint(cx + 4, y + 4));
  graphics_draw_line(ctx, GPoint(cx - 24, y + 18), GPoint(cx + 24, y + 18));

  const char *sub = (st->status_code == STATUS_ERROR) ? "Sync Error" : "Today";
  const char *main_txt = (st->status_code == STATUS_SYNCING) ? "Loading Quests..." :
                         (st->status_code == STATUS_ERROR && st->status_text[0]) ? st->status_text :
                         "No Quests";

  graphics_context_set_text_color(ctx, COL_INK_MUTED);
  graphics_draw_text(ctx, sub, fonts_get_system_font(FONT_KEY_GOTHIC_14),
                     GRect(8, cy + 24, SIDEBAR_X - 16, 18),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

  graphics_context_set_text_color(ctx, COL_INK);
  graphics_draw_text(ctx, main_txt, fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                     GRect(8, cy + 42, SIDEBAR_X - 16, 26),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
}

static void draw_suggestions_screen(GContext *ctx) {
  graphics_context_set_fill_color(ctx, COL_POPUP_DARK);
  graphics_fill_rect(ctx, GRect(0, 0, EMERY_W, EMERY_H), 0, GCornerNone);

  // Header
  draw_quill_sketch(ctx, 20, 15, GColorWhite, COL_GOLD);
  char hdr[28];
  snprintf(hdr, sizeof(hdr), "NEW QUESTS (%u)", (unsigned)s_sug_count);
  graphics_context_set_text_color(ctx, COL_GOLD);
  graphics_draw_text(ctx, hdr, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(34, 6, EMERY_W - 44, 18),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
  graphics_context_set_stroke_color(ctx, COL_SIDEBAR);
  graphics_context_set_stroke_width(ctx, 1);
  graphics_draw_line(ctx, GPoint(8, 28), GPoint(EMERY_W - 8, 28));

  if (s_sug_detail && s_sug_sel < s_sug_count) {
    const SugItem *it = &s_sug_items[s_sug_sel];
    graphics_context_set_text_color(ctx, GColorWhite);
    graphics_draw_text(ctx, it->title, fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                       GRect(12, 36, EMERY_W - 24, 58),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

    graphics_context_set_text_color(ctx, COL_GOLD);
    graphics_draw_text(ctx, it->loc[0] ? it->loc : "Home",
                       fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(12, 98, EMERY_W - 24, 24),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

    graphics_context_set_text_color(ctx, GColorFromRGB(0xE0, 0xD0, 0xC0));
    graphics_draw_text(ctx, it->reason, fonts_get_system_font(FONT_KEY_GOTHIC_14),
                       GRect(12, 128, EMERY_W - 24, 56),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

    GRect btn = GRect(16, 188, EMERY_W - 32, 30);
    graphics_context_set_fill_color(ctx, COL_SIDEBAR);
    graphics_fill_rect(ctx, btn, 6, GCornersAll);
    graphics_context_set_stroke_color(ctx, COL_GOLD);
    graphics_draw_round_rect(ctx, btn, 6);
    graphics_context_set_text_color(ctx, GColorWhite);
    graphics_draw_text(ctx, "SEL: Accept Quest", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(16, 193, EMERY_W - 32, 20),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    return;
  }

  // Show up to 3 new quests on the dark background
  int16_t stride = 60;
  for (uint8_t i = 0; i < s_sug_count && i < MAX_SUG_ITEMS; i++) {
    int16_t ry = (int16_t)(34 + i * stride);
    bool sel = (i == s_sug_sel);
    if (sel) {
      graphics_context_set_fill_color(ctx, COL_SIDEBAR);
      graphics_fill_rect(ctx, GRect(8, ry, EMERY_W - 16, stride - 6), 6, GCornersAll);
      graphics_context_set_stroke_color(ctx, COL_GOLD);
      graphics_context_set_stroke_width(ctx, 1);
      graphics_draw_round_rect(ctx, GRect(8, ry, EMERY_W - 16, stride - 6), 6);
    }
    graphics_context_set_text_color(ctx, GColorWhite);
    graphics_draw_text(ctx, s_sug_items[i].title, fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(14, ry + 4, EMERY_W - 28, 24),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
    graphics_context_set_text_color(ctx, COL_GOLD);
    graphics_draw_text(ctx, s_sug_items[i].loc[0] ? s_sug_items[i].loc : "Home",
                       fonts_get_system_font(FONT_KEY_GOTHIC_14),
                       GRect(14, ry + 29, EMERY_W - 28, 18),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
  }
}

static void list_draw(Layer *layer, GContext *ctx) {
  (void)layer;
  if (s_sug_mode) {
    draw_suggestions_screen(ctx);
    return;
  }

  const QuestLogState *st = quest_store_get();

  graphics_context_set_fill_color(ctx, COL_PARCHMENT);
  graphics_fill_rect(ctx, GRect(0, 0, EMERY_W, EMERY_H), 0, GCornerNone);

  int16_t list_top_offset = s_shutter_h;

  if (st->quest_count == 0) {
    draw_empty_timeline_mascot(ctx, (SIDEBAR_X - 8) / 2, 118, st);
  } else {
    int rows = total_rows();
    for (int i = 0; i < rows; i++) {
      int16_t item_y = (int16_t)(VIEW_TOP + CONTENT_PAD + list_top_offset + i * ROW_STRIDE - s_scroll_y);
      if (item_y + ROW_STRIDE < VIEW_TOP || item_y > VIEW_BOTTOM) continue;

      bool selected = (!s_top_popup_selected && i == s_selected_idx);
      bool is_refresh = (i == rows - 1);

      // Hand-drawn flowy ink flourish along the selected quest (no clutter between items)
      if (selected) {
        int16_t prog = (int16_t)((s_ink_draw * (ROW_STRIDE - 22)) / 10);
        graphics_context_set_stroke_color(ctx, (s_move_anim >= 4) ? COL_GOLD : COL_SIDEBAR);
        graphics_context_set_stroke_width(ctx, 2);
        // Flowing hand-drawn vertical ink stroke with gentle curve at top & bottom
        graphics_draw_line(ctx, GPoint(5, item_y + 8), GPoint(5, item_y + 8 + prog));
        if (s_ink_draw >= 4) {
          graphics_draw_line(ctx, GPoint(5, item_y + 8), GPoint(8, item_y + 5));
        }
        if (s_ink_draw >= 8) {
          int16_t by = (int16_t)(item_y + 8 + prog);
          graphics_draw_line(ctx, GPoint(5, by), GPoint(9, by + 3));
        }
      }

      if (is_refresh) {
        graphics_context_set_text_color(ctx, selected ? COL_SIDEBAR : COL_INK_MUTED);
        graphics_draw_text(ctx, "Refresh Quests",
                           fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                           GRect(CONTENT_X, item_y + 24, CONTENT_W, 26),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
      } else {
        const QuestSummary *q = &st->quests[i];
        bool is_active = (q->flags & FLAG_ACTIVE) != 0;
        bool is_overdue = (q->flags & FLAG_IS_OVERDUE) != 0;
        bool has_due = q->due[0] != '\0';

        if (has_due) {
          graphics_context_set_text_color(ctx, (is_active || is_overdue) ? COL_SIDEBAR : COL_INK_MUTED);
          graphics_draw_text(ctx, q->due,
                             fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                             GRect(CONTENT_X, item_y + 2, CONTENT_W - 46, 16),
                             GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
        }

        if (is_active || is_overdue) {
          graphics_context_set_text_color(ctx, is_active ? COL_GOLD : COL_SIDEBAR);
          graphics_draw_text(ctx, is_active ? "ACTIVE" : "LATE",
                             fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                             GRect(CONTENT_X + CONTENT_W - 46, item_y + 2, 46, 16),
                             GTextOverflowModeTrailingEllipsis, GTextAlignmentRight, NULL);
        }

        // Clean, readable wrapped title with generous white space
        int16_t title_y = has_due ? (int16_t)(item_y + 19) : (int16_t)(item_y + 6);
        int16_t title_h = 42;
        graphics_context_set_text_color(ctx, selected ? COL_INK : GColorFromRGB(0x3C, 0x32, 0x28));
        graphics_draw_text(ctx, q->title,
                           fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                           GRect(CONTENT_X, title_y, CONTENT_W, title_h),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

        const char *loc_str = q->loc[0] ? q->loc : "Home";
        graphics_context_set_text_color(ctx, COL_INK_MUTED);
        graphics_draw_text(ctx, loc_str,
                           fonts_get_system_font(FONT_KEY_GOTHIC_14),
                           GRect(CONTENT_X, item_y + 63, CONTENT_W, 18),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
      }
    }
  }

  // Full-width Dark Red Header + Top-Left Diamond App Icon
  graphics_context_set_fill_color(ctx, COL_SIDEBAR_DARK);
  graphics_fill_rect(ctx, GRect(0, 0, SIDEBAR_X, HEADER_H), 0, GCornerNone);

  // App Diamond Icon in top-left corner with subtle hand-drawn glint
  int16_t glint_y = ((s_pulse_tick / 12) % 2 == 0) ? 13 : 12;
  draw_diamond(ctx, 16, glint_y, 6, 8, COL_GOLD, GColorWhite);
  draw_diamond(ctx, 16, glint_y, 2, 3, GColorWhite, GColorWhite);

  graphics_context_set_text_color(ctx, GColorWhite);
  graphics_draw_text(ctx, "QUEST LOG", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(28, 4, 96, 18),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

  char count_buf[12];
  snprintf(count_buf, sizeof(count_buf), "%u", (unsigned)st->quest_count);
  graphics_context_set_text_color(ctx, COL_GOLD);
  graphics_draw_text(ctx, count_buf, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(126, 4, 28, 18),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentRight, NULL);

  // Smoothly animated Ovular Pulldown Tab & Unrolling "New Quests" Shutter
  if (s_shutter_h > 2) {
    GRect pop = GRect(0, HEADER_H, SIDEBAR_X, s_shutter_h);
    graphics_context_set_fill_color(ctx, COL_POPUP_DARK);
    graphics_fill_rect(ctx, pop, 0, GCornerNone);
    graphics_context_set_stroke_color(ctx, COL_GOLD);
    graphics_context_set_stroke_width(ctx, 1);
    graphics_draw_line(ctx, GPoint(0, HEADER_H + s_shutter_h - 1), GPoint(SIDEBAR_X, HEADER_H + s_shutter_h - 1));
    if (s_shutter_h >= 18) {
      draw_quill_sketch(ctx, 20, (int16_t)(HEADER_H + s_shutter_h / 2), GColorWhite, COL_GOLD);
      // Hand-drawn wavy ink flourish under "New Quests"
      uint8_t wave_phase = (uint8_t)((s_pulse_tick / 4) % 4);
      int16_t wy = (int16_t)(HEADER_H + s_shutter_h - 5);
      graphics_context_set_stroke_color(ctx, COL_GOLD);
      graphics_draw_line(ctx, GPoint(34, wy), GPoint(52 + wave_phase * 3, wy));
      graphics_context_set_text_color(ctx, GColorWhite);
      graphics_draw_text(ctx, "New Quests",
                         fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                         GRect(34, HEADER_H + 3, SIDEBAR_X - 40, 22),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
    }
  }

  // Ovular Pulldown Tab hanging from the bottom of the top bar (or bottom of open shutter)
  int16_t tab_y = (int16_t)(HEADER_H + s_shutter_h - 1);
  int16_t tab_x = (int16_t)((SIDEBAR_X - OVAL_TAB_W) / 2);
  GRect oval_tab = GRect(tab_x, tab_y, OVAL_TAB_W, OVAL_TAB_H);
  graphics_context_set_fill_color(ctx, COL_POPUP_DARK);
  graphics_fill_rect(ctx, oval_tab, 6, GCornersBottom);
  graphics_context_set_stroke_color(ctx, COL_GOLD);
  graphics_context_set_stroke_width(ctx, 1);
  graphics_draw_round_rect(ctx, GRect(tab_x, tab_y - 2, OVAL_TAB_W, OVAL_TAB_H + 2), 6);
  // Hand-drawn grip bar + chevron inside the oval tab (down when closed, up when open)
  int16_t grip_bob = ((s_pulse_tick / 10) % 2 == 0) ? 0 : 1;
  int16_t tab_cx = (int16_t)(tab_x + OVAL_TAB_W / 2);
  graphics_draw_line(ctx, GPoint(tab_cx - 10, tab_y + 4 + grip_bob), GPoint(tab_cx + 10, tab_y + 4 + grip_bob));
  if (s_top_popup_selected) {
    graphics_draw_line(ctx, GPoint(tab_cx - 3, tab_y + 9 + grip_bob), GPoint(tab_cx, tab_y + 7 + grip_bob));
    graphics_draw_line(ctx, GPoint(tab_cx, tab_y + 7 + grip_bob), GPoint(tab_cx + 3, tab_y + 9 + grip_bob));
  } else {
    graphics_draw_line(ctx, GPoint(tab_cx - 3, tab_y + 7 + grip_bob), GPoint(tab_cx, tab_y + 9 + grip_bob));
    graphics_draw_line(ctx, GPoint(tab_cx, tab_y + 9 + grip_bob), GPoint(tab_cx + 3, tab_y + 7 + grip_bob));
  }

  // Right Sidebar
  graphics_context_set_fill_color(ctx, COL_SIDEBAR);
  graphics_fill_rect(ctx, GRect(SIDEBAR_X, 0, SIDEBAR_W, EMERY_H), 0, GCornerNone);
  graphics_context_set_stroke_color(ctx, COL_SIDEBAR_DARK);
  graphics_context_set_stroke_width(ctx, 1);
  graphics_draw_line(ctx, GPoint(SIDEBAR_X, 0), GPoint(SIDEBAR_X, EMERY_H));

  int16_t ny = s_notch_y;
  GPoint notch_pts[3] = {
    { (int16_t)(SIDEBAR_X + 1), (int16_t)(ny - 8) },
    { (int16_t)(SIDEBAR_X - 8), ny },
    { (int16_t)(SIDEBAR_X + 1), (int16_t)(ny + 8) },
  };
  GPathInfo notch_info = { .num_points = 3, .points = notch_pts };
  GPath *notch = gpath_create(&notch_info);
  if (notch) {
    graphics_context_set_fill_color(ctx, COL_SIDEBAR);
    gpath_draw_filled(ctx, notch);
    gpath_destroy(notch);
  }

  int16_t icon_cx = (int16_t)(SIDEBAR_X + SIDEBAR_W / 2);
  if (s_top_popup_selected) {
    draw_quill_sketch(ctx, icon_cx, ny, GColorWhite, COL_GOLD);
  }
  if (st->quest_count == 0) {
    if (!s_top_popup_selected) {
      draw_sidebar_sketch(ctx, icon_cx, ny, FLAG_ACTIVE, SRC_MANUAL, false, true);
    }
  } else {
    int rows = total_rows();
    for (int i = 0; i < rows; i++) {
      int16_t item_y = (int16_t)(VIEW_TOP + CONTENT_PAD + list_top_offset + i * ROW_STRIDE - s_scroll_y);
      int16_t icon_cy = (int16_t)(item_y + 36);
      if (icon_cy < 14 || icon_cy > EMERY_H - 14) continue;
      bool is_ref = (i == rows - 1);
      uint8_t flags = is_ref ? 0 : st->quests[i].flags;
      uint8_t src = is_ref ? SRC_MANUAL : st->quests[i].source;
      bool sel = (!s_top_popup_selected && i == s_selected_idx);
      draw_sidebar_sketch(ctx, icon_cx, icon_cy, flags, src, is_ref, sel);

      if (sel && s_move_anim > 0) {
        graphics_context_set_stroke_color(ctx, COL_GOLD);
        graphics_context_set_stroke_width(ctx, 2);
        int16_t d = (int16_t)(10 + (8 - s_move_anim) / 2);
        graphics_draw_line(ctx, GPoint(icon_cx - d, icon_cy - d), GPoint(icon_cx - d - 2, icon_cy - d - 2));
        graphics_draw_line(ctx, GPoint(icon_cx + d, icon_cy - d), GPoint(icon_cx + d + 2, icon_cy - d - 2));
        graphics_draw_line(ctx, GPoint(icon_cx - d, icon_cy + d), GPoint(icon_cx - d - 2, icon_cy + d + 2));
        graphics_draw_line(ctx, GPoint(icon_cx + d, icon_cy + d), GPoint(icon_cx + d + 2, icon_cy + d + 2));
      }
    }
  }

  // Status Toast Popup (Refresh complete / No new quests found / etc.)
  if (s_toast_ticks > 0 && s_toast_text[0]) {
    GRect toast = GRect(10, 192, SIDEBAR_X - 20, 26);
    graphics_context_set_fill_color(ctx, COL_POPUP_DARK);
    graphics_fill_rect(ctx, toast, 6, GCornersAll);
    graphics_context_set_stroke_color(ctx, COL_GOLD);
    graphics_context_set_stroke_width(ctx, 1);
    graphics_draw_round_rect(ctx, toast, 6);
    graphics_context_set_text_color(ctx, GColorWhite);
    graphics_draw_text(ctx, s_toast_text, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(toast.origin.x + 4, toast.origin.y + 4, toast.size.w - 8, 18),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
  }
}

static void activate_row(int idx) {
  const QuestLogState *st = quest_store_get();
  int rows = total_rows();
  if (rows == 0) {
    if (s_refresh_cb) s_refresh_cb();
    return;
  }
  if (idx == rows - 1) {
    if (s_refresh_cb) s_refresh_cb();
  } else if (idx >= 0 && idx < (int)st->quest_count) {
    if (s_select_cb) s_select_cb((uint8_t)idx);
  }
}

static void up_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  if (s_sug_mode) {
    if (!s_sug_detail && s_sug_sel > 0) {
      s_sug_sel--;
      soft_tick_vibe();
      if (s_layer) layer_mark_dirty(s_layer);
    }
    return;
  }
  if (s_top_popup_selected) return;
  if (s_selected_idx == 0) {
    s_top_popup_selected = true;
    s_move_anim = 8;
    s_ink_draw = 0;
    update_targets();
    soft_tick_vibe();
    ensure_timer_running();
    if (s_layer) layer_mark_dirty(s_layer);
  } else if (s_selected_idx > 0) {
    s_selected_idx--;
    s_move_anim = 8;
    s_ink_draw = 0;
    update_targets();
    soft_tick_vibe();
    ensure_timer_running();
    if (s_layer) layer_mark_dirty(s_layer);
  }
}

static void down_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  if (s_sug_mode) {
    if (!s_sug_detail && s_sug_sel + 1 < s_sug_count) {
      s_sug_sel++;
      soft_tick_vibe();
      if (s_layer) layer_mark_dirty(s_layer);
    }
    return;
  }
  if (s_top_popup_selected) {
    s_top_popup_selected = false;
    s_selected_idx = 0;
    s_move_anim = 8;
    s_ink_draw = 0;
    update_targets();
    soft_tick_vibe();
    ensure_timer_running();
    if (s_layer) layer_mark_dirty(s_layer);
    return;
  }
  int rows = total_rows();
  if (s_selected_idx + 1 < rows) {
    s_selected_idx++;
    s_move_anim = 8;
    s_ink_draw = 0;
    update_targets();
    soft_tick_vibe();
    ensure_timer_running();
    if (s_layer) layer_mark_dirty(s_layer);
  }
}

static void accept_current_suggestion(void) {
  if (s_sug_sel >= s_sug_count) return;
  uint8_t srv_idx = s_sug_items[s_sug_sel].server_idx;
  vibes_double_pulse();
  if (s_suggest_action_cb) s_suggest_action_cb(srv_idx, true);
  for (uint8_t i = s_sug_sel; i + 1 < s_sug_count; i++) {
    s_sug_items[i] = s_sug_items[i + 1];
  }
  s_sug_count--;
  if (s_sug_sel >= s_sug_count && s_sug_sel > 0) s_sug_sel--;
  s_sug_detail = false;
  if (s_sug_count == 0) s_sug_mode = false;
  if (s_layer) layer_mark_dirty(s_layer);
}

static void select_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  if (s_sug_mode) {
    if (!s_sug_detail) {
      s_sug_detail = true;
      soft_tick_vibe();
      if (s_layer) layer_mark_dirty(s_layer);
    } else {
      accept_current_suggestion();
    }
    return;
  }
  soft_tick_vibe();
  if (s_top_popup_selected) {
    s_top_popup_selected = false;
    update_targets();
    if (s_suggest_cb) s_suggest_cb();
    if (s_layer) layer_mark_dirty(s_layer);
    return;
  }
  activate_row(s_selected_idx);
}

static void back_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  if (s_sug_mode) {
    if (s_sug_detail) {
      s_sug_detail = false;
    } else {
      s_sug_mode = false;
    }
    if (s_layer) layer_mark_dirty(s_layer);
    return;
  }
  window_stack_pop(true);
}

static void click_config(void *ctx) {
  (void)ctx;
  window_single_repeating_click_subscribe(BUTTON_ID_UP, 140, up_click);
  window_single_repeating_click_subscribe(BUTTON_ID_DOWN, 140, down_click);
  window_single_click_subscribe(BUTTON_ID_SELECT, select_click);
  window_single_click_subscribe(BUTTON_ID_BACK, back_click);
}

#ifdef PBL_PLATFORM_EMERY
static void list_touch_handler(const TouchEvent *event, void *context) {
  (void)context;
  if (!event) return;
  if (s_sug_mode) {
    if (event->type == TouchEvent_Liftoff) {
      if (!s_sug_detail) {
        if (event->y >= 34) {
          int hit = (event->y - 34) / 60;
          if (hit >= 0 && hit < (int)s_sug_count) {
            s_sug_sel = (uint8_t)hit;
            s_sug_detail = true;
            if (s_layer) layer_mark_dirty(s_layer);
          }
        }
      } else {
        accept_current_suggestion();
      }
    }
    return;
  }
  switch (event->type) {
    case TouchEvent_Touchdown:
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
      if (was_active && !was_dragging && event->y >= HEADER_H && event->y <= VIEW_BOTTOM) {
        if (event->y <= VIEW_TOP + (s_top_popup_selected ? TOP_POPUP_H : 0)) {
          s_top_popup_selected = false;
          update_targets();
          if (s_suggest_cb) s_suggest_cb();
          if (s_layer) layer_mark_dirty(s_layer);
          return;
        }
        int16_t top_off = s_top_popup_selected ? (TOP_POPUP_H + 2) : 0;
        int16_t content_y = (int16_t)((event->y - VIEW_TOP - top_off) + s_scroll_y - CONTENT_PAD);
        if (content_y >= 0) {
          int hit_row = content_y / ROW_STRIDE;
          if (hit_row >= 0 && hit_row < total_rows()) {
            s_top_popup_selected = false;
            s_selected_idx = hit_row;
            s_move_anim = 8;
            update_targets();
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
  update_targets();
  ensure_timer_running();
}

static void win_appear(Window *window) {
  (void)window;
#ifdef PBL_PLATFORM_EMERY
  touch_service_subscribe(list_touch_handler, NULL);
#endif
  update_targets();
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

void quest_list_init(QuestListSelectCb select_cb,
                     QuestListRefreshCb refresh_cb,
                     QuestListSuggestCb suggest_cb,
                     QuestListSuggestActionCb suggest_action_cb) {
  s_select_cb = select_cb;
  s_refresh_cb = refresh_cb;
  s_suggest_cb = suggest_cb;
  s_suggest_action_cb = suggest_action_cb;
  s_selected_idx = 0;
  s_top_popup_selected = false;
  s_sug_mode = false;
  s_sug_detail = false;
  s_sug_count = 0;
  s_scroll_y = 0;
  s_target_scroll_y = 0;
  s_notch_y = VIEW_TOP + 36;
  s_target_notch_y = VIEW_TOP + 36;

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

void quest_list_deinit(void) {
  cancel_anim_timer();
  if (s_win) {
    window_stack_remove(s_win, false);
  }
  s_select_cb = NULL;
  s_refresh_cb = NULL;
  s_suggest_cb = NULL;
  s_suggest_action_cb = NULL;
}

void quest_list_mark_dirty(void) {
  const QuestLogState *st = quest_store_get();
  if (st->status_text[0] && strcmp(st->status_text, s_last_status_seen) != 0) {
    strncpy(s_last_status_seen, st->status_text, sizeof(s_last_status_seen) - 1);
    s_last_status_seen[sizeof(s_last_status_seen) - 1] = '\0';
    strncpy(s_toast_text, st->status_text, sizeof(s_toast_text) - 1);
    s_toast_text[sizeof(s_toast_text) - 1] = '\0';
    s_toast_ticks = 50;
  }
  update_targets();
  ensure_timer_running();
  if (s_layer) layer_mark_dirty(s_layer);
}

void quest_list_on_appear(void) {
  if (s_win && window_stack_get_top_window() == s_win) {
    win_appear(s_win);
  }
}

void quest_list_show_suggestion(uint8_t idx, const char *title, const char *loc, const char *due, const char *reason) {
  if (idx == 0) {
    s_sug_count = 0;
    s_sug_sel = 0;
    s_sug_detail = false;
  }
  if (!title || !title[0] || s_sug_count >= MAX_SUG_ITEMS) return;

  SugItem *it = &s_sug_items[s_sug_count++];
  it->server_idx = idx;
  strncpy(it->title, title, sizeof(it->title) - 1);
  it->title[sizeof(it->title) - 1] = '\0';
  strncpy(it->loc, loc ? loc : "", sizeof(it->loc) - 1);
  it->loc[sizeof(it->loc) - 1] = '\0';
  strncpy(it->due, due ? due : "", sizeof(it->due) - 1);
  it->due[sizeof(it->due) - 1] = '\0';
  strncpy(it->reason, reason ? reason : "", sizeof(it->reason) - 1);
  it->reason[sizeof(it->reason) - 1] = '\0';

  s_sug_mode = true;
  if (idx == 0) vibes_short_pulse();
  ensure_timer_running();
  if (s_layer) layer_mark_dirty(s_layer);
}
