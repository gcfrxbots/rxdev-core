#include "quest_list.h"
#include "protocol.h"
#include "quest_store.h"
#include <pebble.h>
#include <stdio.h>

#define EMERY_W       200
#define EMERY_H       228
#define HEADER_H      26
#define VIEW_TOP      28
#define VIEW_BOTTOM   228
#define VIEW_H        (VIEW_BOTTOM - VIEW_TOP)

#define SIDEBAR_W     38
#define SIDEBAR_X     (EMERY_W - SIDEBAR_W)
#define CONTENT_X     10
#define CONTENT_W     (SIDEBAR_X - CONTENT_X - 10)
#define ROW_STRIDE    78
#define CONTENT_PAD   6

// Pebble Timeline + Skyrim Parchment Palette
#define COL_PARCHMENT     GColorFromRGB(0xFF, 0xFC, 0xF0)
#define COL_SIDEBAR       GColorFromRGB(0x9E, 0x2A, 0x2B)
#define COL_SIDEBAR_DARK  GColorFromRGB(0x6E, 0x1A, 0x1B)
#define COL_GOLD          GColorFromRGB(0xD4, 0xA0, 0x24)
#define COL_INK           GColorBlack
#define COL_INK_MUTED     GColorFromRGB(0x78, 0x68, 0x58)
#define COL_DIVIDER       GColorFromRGB(0xE6, 0xDC, 0xC8)

static Window *s_win = NULL;
static Layer *s_layer = NULL;
static AppTimer *s_anim_timer = NULL;

static QuestListSelectCb s_select_cb = NULL;
static QuestListRefreshCb s_refresh_cb = NULL;

static int s_selected_idx = 0;
static int16_t s_scroll_y = 0;
static int16_t s_target_scroll_y = 0;
static int16_t s_notch_y = VIEW_TOP + 28;
static int16_t s_target_notch_y = VIEW_TOP + 28;
static uint8_t s_pulse_tick = 0;
static uint8_t s_intro_step = 0;
static uint8_t s_move_anim = 0;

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
  int16_t content_h = (int16_t)(rows * ROW_STRIDE + CONTENT_PAD * 2);
  int16_t m = (int16_t)(content_h - VIEW_H);
  return (m > 0) ? m : 0;
}

static void update_targets(void) {
  int rows = total_rows();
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
  if (s_intro_step < 14) {
    s_intro_step++;
  }
  if (s_move_anim > 0) {
    s_move_anim--;
  }

  s_scroll_y = ease_toward(s_scroll_y, s_target_scroll_y);
  s_notch_y = ease_toward(s_notch_y, s_target_notch_y);

  // Keep running at 30fps for smooth Skyrim pulse/twinkle animations
  s_anim_timer = app_timer_register(33, anim_timer_cb, NULL);
  if (s_layer) layer_mark_dirty(s_layer);
}

static void ensure_timer_running(void) {
  if (!s_anim_timer) {
    s_anim_timer = app_timer_register(33, anim_timer_cb, NULL);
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

// Draw crisp white Skyrim-themed icons inside the right Pebble Timeline sidebar
static void draw_sidebar_icon(GContext *ctx, int16_t cx, int16_t cy, uint8_t flags, uint8_t source, bool is_refresh, bool selected) {
  graphics_context_set_stroke_color(ctx, GColorWhite);
  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_context_set_stroke_width(ctx, 2);

  if (is_refresh) {
    // Rotating/pulsing Nordic compass star
    int16_t r = (s_pulse_tick % 24 < 12) ? 8 : 7;
    graphics_draw_circle(ctx, GPoint(cx, cy), r);
    graphics_draw_line(ctx, GPoint(cx, cy - r - 2), GPoint(cx, cy + r + 2));
    graphics_draw_line(ctx, GPoint(cx - r - 2, cy), GPoint(cx + r + 2, cy));
    draw_diamond(ctx, cx, cy, 3, 3, COL_GOLD, COL_GOLD);
    return;
  }

  if (flags & FLAG_ACTIVE) {
    // Pulsing Skyrim Quest Diamond
    int16_t pulse = (s_pulse_tick % 24 < 12) ? 1 : 0;
    draw_diamond(ctx, cx, cy, (int16_t)(8 + pulse), (int16_t)(10 + pulse), COL_GOLD, GColorWhite);
    draw_diamond(ctx, cx, cy, 3, 4, GColorWhite, GColorWhite);
    return;
  }

  if (flags & FLAG_IS_HOME) {
    // Nordic Hearth / House line icon
    graphics_draw_line(ctx, GPoint(cx - 8, cy), GPoint(cx, cy - 8));
    graphics_draw_line(ctx, GPoint(cx, cy - 8), GPoint(cx + 8, cy));
    graphics_draw_rect(ctx, GRect(cx - 6, cy, 12, 8));
    graphics_draw_rect(ctx, GRect(cx - 2, cy + 3, 4, 5));
    return;
  }

  if (source == SRC_CALENDAR) {
    // Scroll / Calendar icon
    graphics_draw_round_rect(ctx, GRect(cx - 7, cy - 6, 14, 13), 2);
    graphics_draw_line(ctx, GPoint(cx - 7, cy - 2), GPoint(cx + 7, cy - 2));
    graphics_draw_line(ctx, GPoint(cx - 4, cy - 9), GPoint(cx - 4, cy - 5));
    graphics_draw_line(ctx, GPoint(cx + 4, cy - 9), GPoint(cx + 4, cy - 5));
    return;
  }

  // Default Quest: Shield + checkmark
  graphics_draw_round_rect(ctx, GRect(cx - 7, cy - 7, 14, 14), 3);
  graphics_draw_line(ctx, GPoint(cx - 3, cy), GPoint(cx - 1, cy + 3));
  graphics_draw_line(ctx, GPoint(cx - 1, cy + 3), GPoint(cx + 4, cy - 3));
  if (selected) {
    graphics_fill_circle(ctx, GPoint(cx, cy - 11), 2);
  }
}

// Cute animated Skyrim Sun-Compass (nod to Pebble Timeline's smiling sun) for empty/loading state
static void draw_empty_timeline_mascot(GContext *ctx, int16_t cx, int16_t cy, const QuestLogState *st) {
  int16_t bob = (s_pulse_tick % 24 < 12) ? -1 : 1;
  int16_t y = (int16_t)(cy + bob);

  // Twinkling rays around a Skyrim diamond crest
  graphics_context_set_stroke_color(ctx, COL_SIDEBAR);
  graphics_context_set_stroke_width(ctx, 2);
  int16_t ray_len = (s_pulse_tick % 16 < 8) ? 5 : 3;
  graphics_draw_line(ctx, GPoint(cx, y - 22 - ray_len), GPoint(cx, y - 20));
  graphics_draw_line(ctx, GPoint(cx - 18 - ray_len, y - 8), GPoint(cx - 16, y - 6));
  graphics_draw_line(ctx, GPoint(cx + 18 + ray_len, y - 8), GPoint(cx + 16, y - 6));

  // Outer Skyrim diamond body
  draw_diamond(ctx, cx, y, 16, 18, COL_GOLD, COL_INK);
  // Cute Pebble-style eyes & smile
  graphics_context_set_stroke_color(ctx, COL_INK);
  graphics_context_set_stroke_width(ctx, 2);
  graphics_draw_line(ctx, GPoint(cx - 5, y - 3), GPoint(cx - 5, y));
  graphics_draw_line(ctx, GPoint(cx + 5, y - 3), GPoint(cx + 5, y));
  graphics_draw_line(ctx, GPoint(cx - 4, y + 4), GPoint(cx, y + 6));
  graphics_draw_line(ctx, GPoint(cx, y + 6), GPoint(cx + 4, y + 4));

  // Horizon line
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

static void list_draw(Layer *layer, GContext *ctx) {
  (void)layer;
  const QuestLogState *st = quest_store_get();

  // 1. Clean warm parchment background
  graphics_context_set_fill_color(ctx, COL_PARCHMENT);
  graphics_fill_rect(ctx, GRect(0, 0, EMERY_W, EMERY_H), 0, GCornerNone);

  // 2. Compact Skyrim Timeline header on the left
  int16_t h_pulse = (s_pulse_tick % 32 < 16) ? 1 : 0;
  draw_diamond(ctx, 16, 13, (int16_t)(4 + h_pulse), (int16_t)(5 + h_pulse), COL_SIDEBAR, COL_SIDEBAR_DARK);
  graphics_context_set_text_color(ctx, COL_INK);
  graphics_draw_text(ctx, "QUEST LOG", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(26, 4, 96, 18),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

  char count_buf[12];
  snprintf(count_buf, sizeof(count_buf), "%u", (unsigned)st->quest_count);
  graphics_context_set_text_color(ctx, COL_SIDEBAR);
  graphics_draw_text(ctx, count_buf, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(124, 4, 30, 18),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentRight, NULL);

  graphics_context_set_stroke_color(ctx, COL_DIVIDER);
  graphics_context_set_stroke_width(ctx, 1);
  int16_t hmid = (int16_t)((8 + SIDEBAR_X - 6) / 2);
  graphics_draw_line(ctx, GPoint(8, HEADER_H), GPoint(hmid - 5, HEADER_H));
  graphics_draw_line(ctx, GPoint(hmid + 5, HEADER_H), GPoint(SIDEBAR_X - 6, HEADER_H));
  draw_diamond(ctx, hmid, HEADER_H, 3, 3, COL_GOLD, COL_SIDEBAR_DARK);

  // 3. Empty/loading mascot OR Timeline items
  if (st->quest_count == 0) {
    draw_empty_timeline_mascot(ctx, (SIDEBAR_X - 8) / 2, 108, st);
  } else {
    int rows = total_rows();
    for (int i = 0; i < rows; i++) {
      int16_t item_y = (int16_t)(VIEW_TOP + CONTENT_PAD + i * ROW_STRIDE - s_scroll_y);
      if (item_y + ROW_STRIDE < VIEW_TOP || item_y > VIEW_BOTTOM) continue;

      // Staggered Timeline slide-in from bottom/right
      int16_t slide_x = 0;
      if (s_intro_step < 14) {
        int16_t lag = (int16_t)(i * 2);
        int16_t p = (int16_t)(s_intro_step - lag);
        if (p < 0) p = 0;
        if (p > 8) p = 8;
        slide_x = (int16_t)((8 - p) * 14);
      }

      bool selected = (i == s_selected_idx);
      bool is_refresh = (i == (int)st->quest_count);
      int16_t bounce_x = (selected && s_move_anim > 0) ? (int16_t)(s_move_anim / 2) : 0;
      int16_t hop_y = (selected && s_move_anim >= 4) ? -2 : 0;
      int16_t x0 = (int16_t)(CONTENT_X + slide_x + bounce_x);
      int16_t y_base = (int16_t)(item_y + hop_y);

      // Selected accent bar flashes gold -> crimson for RPG feel
      if (selected) {
        GColor bar_col = (s_move_anim >= 5) ? COL_GOLD : COL_SIDEBAR;
        graphics_context_set_fill_color(ctx, bar_col);
        graphics_fill_rect(ctx, GRect(3, item_y + 4, 4, ROW_STRIDE - 10), 2, GCornersAll);
      }

      if (is_refresh) {
        graphics_context_set_text_color(ctx, selected ? COL_SIDEBAR : COL_INK_MUTED);
        graphics_draw_text(ctx, "Refresh Quests",
                           fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                           GRect(x0, y_base + 20, CONTENT_W, 30),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
      } else {
        const QuestSummary *q = &st->quests[i];
        bool is_active = (q->flags & FLAG_ACTIVE) != 0;
        bool is_overdue = (q->flags & FLAG_IS_OVERDUE) != 0;

        // Line 1: Due / Time + ACTIVE / LATE tag (bigger GOTHIC_18_BOLD)
        const char *due_str = q->due[0] ? q->due : "Anytime";
        graphics_context_set_text_color(ctx, (is_active || is_overdue) ? COL_SIDEBAR : COL_INK);
        graphics_draw_text(ctx, due_str,
                           fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                           GRect(x0, y_base + 1, CONTENT_W - 48, 22),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

        if (is_active || is_overdue) {
          graphics_context_set_text_color(ctx, is_active ? COL_GOLD : COL_SIDEBAR);
          graphics_draw_text(ctx, is_active ? "ACTIVE" : "LATE",
                             fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                             GRect(x0 + CONTENT_W - 48, y_base + 4, 48, 18),
                             GTextOverflowModeTrailingEllipsis, GTextAlignmentRight, NULL);
        }

        // Line 2: Quest Title (bigger GOTHIC_24_BOLD / GOTHIC_24)
        graphics_context_set_text_color(ctx, selected ? COL_INK : GColorFromRGB(0x38, 0x2E, 0x24));
        graphics_draw_text(ctx, q->title,
                           fonts_get_system_font(selected ? FONT_KEY_GOTHIC_24_BOLD : FONT_KEY_GOTHIC_24),
                           GRect(x0, y_base + 20, CONTENT_W, 28),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

        // Line 3: Location / Subtitle (bigger GOTHIC_18)
        const char *loc_str = q->loc[0] ? q->loc : "Tap to find place";
        graphics_context_set_text_color(ctx, COL_INK_MUTED);
        graphics_draw_text(ctx, loc_str,
                           fonts_get_system_font(FONT_KEY_GOTHIC_18),
                           GRect(x0, y_base + 48, CONTENT_W, 22),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
      }

      // Skyrim diamond-tipped divider between Timeline items
      if (i + 1 < rows) {
        int16_t dy = (int16_t)(item_y + ROW_STRIDE - 2);
        int16_t dmid = (int16_t)((CONTENT_X + SIDEBAR_X - 8) / 2);
        graphics_context_set_stroke_color(ctx, COL_DIVIDER);
        graphics_context_set_stroke_width(ctx, 1);
        graphics_draw_line(ctx, GPoint(CONTENT_X, dy), GPoint(dmid - 5, dy));
        graphics_draw_line(ctx, GPoint(dmid + 5, dy), GPoint(SIDEBAR_X - 8, dy));
        draw_diamond(ctx, dmid, dy, 2, 2, COL_GOLD, COL_DIVIDER);
      }
    }
  }

  // 4. Full-height Pebble Timeline Right Sidebar (y = 0..228)
  graphics_context_set_fill_color(ctx, COL_SIDEBAR);
  graphics_fill_rect(ctx, GRect(SIDEBAR_X, 0, SIDEBAR_W, EMERY_H), 0, GCornerNone);
  graphics_context_set_stroke_color(ctx, COL_SIDEBAR_DARK);
  graphics_context_set_stroke_width(ctx, 1);
  graphics_draw_line(ctx, GPoint(SIDEBAR_X, 0), GPoint(SIDEBAR_X, EMERY_H));

  // Signature Pebble Timeline left-pointing triangular notch at s_notch_y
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

  // Draw sidebar icons aligned with each visible row (or a single active crest when empty)
  int16_t icon_cx = (int16_t)(SIDEBAR_X + SIDEBAR_W / 2);
  if (st->quest_count == 0) {
    draw_sidebar_icon(ctx, icon_cx, ny, FLAG_ACTIVE, SRC_MANUAL, false, true);
  } else {
    int rows = total_rows();
    for (int i = 0; i < rows; i++) {
      int16_t item_y = (int16_t)(VIEW_TOP + CONTENT_PAD + i * ROW_STRIDE - s_scroll_y);
      int16_t icon_cy = (int16_t)(item_y + 36);
      if (icon_cy < 14 || icon_cy > EMERY_H - 14) continue;
      bool is_refresh = (i == (int)st->quest_count);
      uint8_t flags = is_refresh ? 0 : st->quests[i].flags;
      uint8_t src = is_refresh ? SRC_MANUAL : st->quests[i].source;
      bool sel = (i == s_selected_idx);
      int16_t pop_dy = (sel && s_move_anim > 0) ? (int16_t)((s_move_anim % 4 < 2) ? -2 : 0) : 0;
      draw_sidebar_icon(ctx, icon_cx, (int16_t)(icon_cy + pop_dy), flags, src, is_refresh, sel);
      if (sel && s_move_anim > 0) {
        graphics_context_set_fill_color(ctx, COL_GOLD);
        graphics_fill_circle(ctx, GPoint(icon_cx - 11, icon_cy - 10), 2);
        graphics_fill_circle(ctx, GPoint(icon_cx + 11, icon_cy + 10), 2);
      }
    }
  }
}

static void activate_row(int idx) {
  const QuestLogState *st = quest_store_get();
  if (idx == (int)st->quest_count) {
    if (s_refresh_cb) s_refresh_cb();
  } else if (idx >= 0 && idx < (int)st->quest_count) {
    if (s_select_cb) s_select_cb((uint8_t)idx);
  }
}

static void up_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  if (s_selected_idx > 0) {
    s_selected_idx--;
    s_move_anim = 8;
    update_targets();
    soft_tick_vibe();
    ensure_timer_running();
    if (s_layer) layer_mark_dirty(s_layer);
  }
}

static void down_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  int rows = total_rows();
  if (s_selected_idx + 1 < rows) {
    s_selected_idx++;
    s_move_anim = 8;
    update_targets();
    soft_tick_vibe();
    ensure_timer_running();
    if (s_layer) layer_mark_dirty(s_layer);
  }
}

static void select_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  soft_tick_vibe();
  activate_row(s_selected_idx);
}

static void click_config(void *ctx) {
  (void)ctx;
  window_single_repeating_click_subscribe(BUTTON_ID_UP, 140, up_click);
  window_single_repeating_click_subscribe(BUTTON_ID_DOWN, 140, down_click);
  window_single_click_subscribe(BUTTON_ID_SELECT, select_click);
}

#ifdef PBL_PLATFORM_EMERY
static void list_touch_handler(const TouchEvent *event, void *context) {
  (void)context;
  if (!event) return;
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
      if (was_active && !was_dragging && event->y >= VIEW_TOP && event->y <= VIEW_BOTTOM) {
        int16_t content_y = (int16_t)((event->y - VIEW_TOP) + s_scroll_y - CONTENT_PAD);
        if (content_y >= 0) {
          int hit_row = content_y / ROW_STRIDE;
          if (hit_row >= 0 && hit_row < total_rows()) {
            s_selected_idx = hit_row;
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
  s_intro_step = 0;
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

void quest_list_init(QuestListSelectCb select_cb, QuestListRefreshCb refresh_cb) {
  s_select_cb = select_cb;
  s_refresh_cb = refresh_cb;
  s_selected_idx = 0;
  s_scroll_y = 0;
  s_target_scroll_y = 0;
  s_notch_y = VIEW_TOP + 28;
  s_target_notch_y = VIEW_TOP + 28;
  s_intro_step = 0;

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
}

void quest_list_mark_dirty(void) {
  update_targets();
  ensure_timer_running();
  if (s_layer) layer_mark_dirty(s_layer);
}

void quest_list_on_appear(void) {
  if (s_win && window_stack_get_top_window() == s_win) {
    win_appear(s_win);
  }
}
