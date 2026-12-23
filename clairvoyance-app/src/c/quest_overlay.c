#include "quest_overlay.h"
#include "comm.h"
#include "compass_ui.h"
#include "poi_store.h"
#include "protocol.h"
#include <pebble.h>
#include <stdio.h>
#include <string.h>

#define EMERY_W       200
#define EMERY_H       228
#define COMPASS_H     58
#define XP_BAR_H      13
#define HEADER_TOTAL  (COMPASS_H + XP_BAR_H) // 71px compact top header
#define RAIL_W        6
#define RAIL_X        (EMERY_W - RAIL_W)     // 194
#define CARD_X        10
#define CARD_W        (EMERY_W - 34)         // 166
#define ROW_H         68
#define ROW_H_2LINE   92
#define DIV_H         28
#define SHUTTER_H     74
#define DETAIL_HDR_H  62
#define DETAIL_MAX_SY 96
#define ANIM_MS       20                     // 50 Hz silky smooth animations

typedef enum {
  ModeList = 0,
  ModeDetail,
  ModeConfirmOffLoc,
  ModeOracle,
  ModeOracleDetail,
  ModeVoicePreview,
  ModeChestAnim,
  ModeActivateAnim,
  ModeConfirmDest,
} OverlayMode;

static Window *s_win = NULL;
static Layer *s_layer = NULL;
static AppTimer *s_timer = NULL;

static OverlayMode s_mode = ModeList;
static bool s_leaving_detail = false;
static int s_sel_idx = 0;
static bool s_shutter_open = false;
static int s_shutter_sel = 0; // 0 = Oracle, 1 = Voice
static int16_t s_shutter_y = 0;
static int16_t s_scroll_y = 0;
static int16_t s_target_scroll_y = 0;

// Persistent Accent Anchor morph (0 = borderless side rail, 100 = detail top header band)
static int16_t s_morph_t = 0;
static int16_t s_hero_tick = 0;
static int16_t s_detail_scroll_y = 0;
static int16_t s_detail_target_sy = 0;
static int s_detail_btn_sel = 0; // 0 = Set Active Quest, 1 = Complete Quest

// Damped springy overshoot on icons ONLY (+2 -> -1 -> 0)
static int8_t s_bounce_step = 0;

// Small inline 3-beat day-divider animation (never interrupts full screen!)
static int8_t s_inline_div_idx = -1;
static int16_t s_inline_div_tick = 0; // 0 = settled, 1..16 = animating

// Oracle & Voice preview state
static uint8_t s_oracle_sel = 0;
static uint8_t s_oracle_btn_sel = 0; // 0 = Accept Quest, 1 = Dismiss
static uint8_t s_oracle_anim_tick = 0;
static uint16_t s_wait_ticks = 0;
static uint8_t s_voice_btn_sel = 0;
static uint8_t s_act_tick = 0; // 0..47 Set Active Quest choreography
static bool s_top_bump_armed = false;
static int16_t s_pending_dest_poi_idx = -1;
#ifdef PBL_MICROPHONE
static DictationSession *s_dictation = NULL;
static char s_voice_buf[96];
#endif

// 3-Tier Treasure Chest XP Animation (ZERO yellow, ZERO green)
static uint16_t s_chest_xp = 0;
static uint8_t s_chest_level = 1;
static uint8_t s_chest_imp = 1;
static bool s_chest_level_up = false;
static uint8_t s_chest_tick = 0;

#ifdef PBL_PLATFORM_EMERY
static bool s_touch_active = false;
static bool s_touch_in_compass = false;
static bool s_touch_dragging = false;
static bool s_touch_started_at_home = false;
static bool s_touch_hit_top_this_gesture = false;
static bool s_touch_started_shutter_open = false;
static int16_t s_touch_start_x = 0;
static int16_t s_touch_start_y = 0;
static int16_t s_touch_drag_origin_y = 0;
static int16_t s_touch_start_scroll = 0;
static int16_t s_touch_prev_x = 0;
static int16_t s_touch_prev_y = 0;
static int16_t s_touch_vel_y = 0;
static bool s_touch_inertia = false;
#endif

static void stop_timer(void) {
  if (s_timer) {
    app_timer_cancel(s_timer);
    s_timer = NULL;
  }
}

static void kick_anim(void);

// Steep ease-out curve (t in 0..100 -> 0..100)
static int16_t ease_out_pct(int16_t t) {
  if (t <= 0) return 0;
  if (t >= 100) return 100;
  int32_t inv = 100 - t;
  return (int16_t)(100 - (inv * inv) / 100);
}

static int16_t lerp16(int16_t a, int16_t b, int16_t pct) {
  return (int16_t)(a + ((int32_t)(b - a) * pct) / 100);
}

static int16_t smooth_step(int16_t diff) {
  if (diff == 0) return 0;
  int16_t step = (int16_t)((diff * 4) / 9);
  if (step == 0) step = (diff > 0) ? 1 : -1;
  return step;
}

static int8_t current_icon_bounce(void) {
  static const int8_t k_curve[6] = { 0, 0, -1, 1, 2, 2 };
  if (s_bounce_step <= 0 || s_bounce_step > 5) return 0;
  return k_curve[s_bounce_step];
}

// Extract day bucket; map "Tonight" -> "Today" so only true day changes trigger inline dividers
static void extract_day_bucket(const char *due, char *out, size_t out_sz) {
  if (!out || out_sz == 0) return;
  out[0] = '\0';
  if (!due || !due[0]) {
    strncpy(out, "Today", out_sz - 1);
    out[out_sz - 1] = '\0';
    return;
  }
  size_t i = 0;
  while (due[i] && due[i] != ' ' && i + 1 < out_sz) {
    out[i] = due[i];
    i++;
  }
  out[i] = '\0';
  if (strcmp(out, "Tonight") == 0 || strcmp(out, "Afternoon") == 0 || strcmp(out, "Morning") == 0) {
    strncpy(out, "Today", out_sz - 1);
    out[out_sz - 1] = '\0';
  }
}

static bool quest_has_divider_before(const ClairvoyanceState *st, uint8_t idx) {
  if (!st || idx == 0 || idx >= st->quest_count) return false;
  if (idx == 1 && (st->quests[0].flags & QUEST_FLAG_ACTIVE)) return true;
  char d0[16], d1[16];
  extract_day_bucket(st->quests[idx - 1].due, d0, sizeof(d0));
  extract_day_bucket(st->quests[idx].due, d1, sizeof(d1));
  return strcmp(d0, d1) != 0;
}

static void divider_label_for_index(const ClairvoyanceState *st, uint8_t idx, char *out, size_t out_sz) {
  if (!out || out_sz == 0) return;
  if (st && idx == 1 && (st->quests[0].flags & QUEST_FLAG_ACTIVE)) {
    strncpy(out, "Up Next", out_sz - 1);
    out[out_sz - 1] = '\0';
    return;
  }
  extract_day_bucket(st ? st->quests[idx].due : "", out, out_sz);
}

// Split quest title cleanly into 1 or 2 tight-spaced lines for GOTHIC_24_BOLD
static bool split_title_lines(const char *title, int16_t max_w,
                              char *l1, size_t l1_sz, char *l2, size_t l2_sz) {
  l1[0] = '\0';
  l2[0] = '\0';
  if (!title || !title[0]) return false;
  GFont font = fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD);
  GSize full = graphics_text_layout_get_content_size(
      title, font, GRect(0, 0, max_w, 64), GTextOverflowModeWordWrap, GTextAlignmentLeft);
  if (full.h <= 28) {
    strncpy(l1, title, l1_sz - 1);
    l1[l1_sz - 1] = '\0';
    return false;
  }
  size_t len = strlen(title);
  size_t best_split = 0;
  char probe[64];
  for (size_t i = 1; i < len && i < sizeof(probe) - 1; i++) {
    if (title[i] != ' ') continue;
    memcpy(probe, title, i);
    probe[i] = '\0';
    GSize sz = graphics_text_layout_get_content_size(
        probe, font, GRect(0, 0, max_w, 64), GTextOverflowModeWordWrap, GTextAlignmentLeft);
    if (sz.h <= 28) {
      best_split = i;
    } else {
      break;
    }
  }
  if (best_split == 0) {
    for (size_t i = 1; i < len && i < sizeof(probe) - 1; i++) {
      memcpy(probe, title, i);
      probe[i] = '\0';
      GSize sz = graphics_text_layout_get_content_size(
          probe, font, GRect(0, 0, max_w, 64), GTextOverflowModeWordWrap, GTextAlignmentLeft);
      if (sz.h <= 28) best_split = i; else break;
    }
    if (best_split == 0) best_split = (len > 10) ? 10 : len;
  }
  size_t copy1 = (best_split < l1_sz - 1) ? best_split : (l1_sz - 1);
  memcpy(l1, title, copy1);
  l1[copy1] = '\0';
  const char *rest = title + best_split;
  while (*rest == ' ') rest++;
  strncpy(l2, rest, l2_sz - 1);
  l2[l2_sz - 1] = '\0';
  return (l2[0] != '\0');
}

// Cached quest layout so scrolling/rendering does ZERO text measurement per frame!
static uint32_t s_layout_gen = 0;
static uint8_t s_layout_count = 0;
static int16_t s_row_y[MAX_QUESTS];
static int16_t s_row_h[MAX_QUESTS];
static bool s_row_has_div[MAX_QUESTS];
static bool s_row_two_line[MAX_QUESTS];
static char s_row_l1[MAX_QUESTS][48];
static char s_row_l2[MAX_QUESTS][48];
static int16_t s_total_content_h = 0;

static void ensure_quest_layout_cache(const ClairvoyanceState *st) {
  if (!st) return;
  if (s_layout_gen == st->quest_gen && s_layout_count == st->quest_count) return;
  s_layout_gen = st->quest_gen;
  s_layout_count = st->quest_count;

  GFont font = fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD);
  int16_t y = (int16_t)(HEADER_TOTAL + 4);
  for (uint8_t i = 0; i < st->quest_count && i < MAX_QUESTS; i++) {
    bool has_div = quest_has_divider_before(st, i);
    s_row_has_div[i] = has_div;
    if (has_div) {
      y = (int16_t)(y + DIV_H);
    }
    s_row_y[i] = y;
    const ClairvoyanceQuest *q = &st->quests[i];
    bool is_act = (q->flags & QUEST_FLAG_ACTIVE) != 0;
    bool is_temp = (q->flags & QUEST_FLAG_TEMP) != 0;
    int16_t title_w = is_act ? (CARD_W - 6) : (is_temp ? (CARD_W - 10) : CARD_W);
    GSize sz = graphics_text_layout_get_content_size(
        q->title, font, GRect(0, 0, title_w, 64), GTextOverflowModeWordWrap, GTextAlignmentLeft);
    bool two = (sz.h > 28);
    s_row_two_line[i] = two;
    s_row_h[i] = two ? ROW_H_2LINE : ROW_H;
    if (two) {
      split_title_lines(q->title, title_w, s_row_l1[i], sizeof(s_row_l1[i]), s_row_l2[i], sizeof(s_row_l2[i]));
    } else {
      strncpy(s_row_l1[i], q->title, sizeof(s_row_l1[i]) - 1);
      s_row_l1[i][sizeof(s_row_l1[i]) - 1] = '\0';
      s_row_l2[i][0] = '\0';
    }
    y = (int16_t)(y + s_row_h[i]);
  }
  s_total_content_h = (int16_t)(y + 12);
}

static void draw_cached_title(GContext *ctx, uint8_t idx, int16_t x, int16_t y, int16_t w) {
  GFont font = fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD);
  graphics_draw_text(ctx, s_row_l1[idx], font, GRect(x, y, w, 28),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
  if (s_row_two_line[idx] && s_row_l2[idx][0]) {
    graphics_draw_text(ctx, s_row_l2[idx], font, GRect(x, (int16_t)(y + 20), w, 28),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
  }
}

static int16_t quest_row_height(const ClairvoyanceState *st, uint8_t idx) {
  ensure_quest_layout_cache(st);
  if (!st || idx >= st->quest_count) return ROW_H;
  return s_row_h[idx];
}

static int16_t quest_row_y(const ClairvoyanceState *st, uint8_t idx) {
  ensure_quest_layout_cache(st);
  if (!st || idx >= st->quest_count) return (int16_t)(HEADER_TOTAL + 4);
  return s_row_y[idx];
}

static int16_t max_scroll_px(void) {
  const ClairvoyanceState *st = poi_store_get();
  ensure_quest_layout_cache(st);
  int16_t m = (int16_t)(s_total_content_h - EMERY_H);
  return (m > 0) ? m : 0;
}

static void update_scroll_target(void) {
  if (s_shutter_open) {
    s_target_scroll_y = 0;
    return;
  }
  const ClairvoyanceState *st = poi_store_get();
  if (s_sel_idx == 0 || st->quest_count == 0) {
    s_target_scroll_y = 0;
    return;
  }
  int16_t row_top = quest_row_y(st, (uint8_t)s_sel_idx);
  if (quest_has_divider_before(st, (uint8_t)s_sel_idx)) {
    row_top = (int16_t)(row_top - DIV_H);
  }
  int16_t row_bot = (int16_t)(quest_row_y(st, (uint8_t)s_sel_idx) + quest_row_height(st, (uint8_t)s_sel_idx));
  if (row_top < s_target_scroll_y + 8) {
    s_target_scroll_y = (int16_t)(row_top - 8);
  } else if (row_bot > s_target_scroll_y + EMERY_H - 6) {
    s_target_scroll_y = (int16_t)(row_bot - EMERY_H + 6);
  }
  int16_t ms = max_scroll_px();
  if (s_target_scroll_y < 0) s_target_scroll_y = 0;
  if (s_target_scroll_y > ms) s_target_scroll_y = ms;
}

// Smooth chamfered Oblivion button/frame (used for buttons, detail card, shutter pills, chest)
static void draw_oblivion_rect(GContext *ctx, GRect r, int16_t bevel,
                               GColor fill, GColor outer) {
  if (r.size.w < 6 || r.size.h < 6) return;
  int16_t b = bevel;
  int16_t max_b = (r.size.w < r.size.h ? r.size.w : r.size.h) / 3;
  if (b > max_b) b = max_b;
  if (b < 1) b = 1;

  int16_t x0 = r.origin.x;
  int16_t y0 = r.origin.y;
  int16_t x1 = (int16_t)(x0 + r.size.w - 1);
  int16_t y1 = (int16_t)(y0 + r.size.h - 1);

  GPoint pts[8] = {
    { (int16_t)(x0 + b), y0 },
    { (int16_t)(x1 - b), y0 },
    { x1, (int16_t)(y0 + b) },
    { x1, (int16_t)(y1 - b) },
    { (int16_t)(x1 - b), y1 },
    { (int16_t)(x0 + b), y1 },
    { x0, (int16_t)(y1 - b) },
    { x0, (int16_t)(y0 + b) },
  };
  GPathInfo info = { .num_points = 8, .points = pts };
  GPath *p = gpath_create(&info);
  if (!p) return;

  if (!gcolor_equal(fill, GColorClear)) {
    graphics_context_set_fill_color(ctx, fill);
    gpath_draw_filled(ctx, p);
  }
  if (!gcolor_equal(outer, GColorClear)) {
    graphics_context_set_stroke_color(ctx, outer);
    graphics_context_set_stroke_width(ctx, 1);
    gpath_draw_outline(ctx, p);
  }
  gpath_destroy(p);
}

static void draw_diamond(GContext *ctx, int16_t cx, int16_t cy, int16_t rx, int16_t ry,
                         GColor fill, GColor stroke, uint8_t width) {
  GPoint pts[4] = { { 0, -ry }, { rx, 0 }, { 0, ry }, { -rx, 0 } };
  GPathInfo info = { .num_points = 4, .points = pts };
  GPath *p = gpath_create(&info);
  if (!p) return;
  gpath_move_to(p, GPoint(cx, cy));
  if (!gcolor_equal(fill, GColorClear)) {
    graphics_context_set_fill_color(ctx, fill);
    gpath_draw_filled(ctx, p);
  }
  graphics_context_set_stroke_color(ctx, stroke);
  graphics_context_set_stroke_width(ctx, width);
  gpath_draw_outline(ctx, p);
  gpath_destroy(p);
}

static void draw_skyrim_marker(GContext *ctx, int16_t cx, int16_t cy, int16_t h,
                               GColor fill, GColor stroke) {
  (void)fill;
  (void)stroke;
  if (h < 8) {
    graphics_context_set_fill_color(ctx, COL_DARK_RED);
    graphics_fill_circle(ctx, GPoint(cx, cy), 3);
    graphics_context_set_fill_color(ctx, GColorWhite);
    graphics_fill_circle(ctx, GPoint(cx, cy), 2);
    return;
  }
  GPoint top_pts[4] = {
    { 0, (int16_t)((-56 * h) / 100) },
    { (int16_t)((16 * h) / 100), (int16_t)((-34 * h) / 100) },
    { 0, (int16_t)((-18 * h) / 100) },
    { (int16_t)((-16 * h) / 100), (int16_t)((-34 * h) / 100) },
  };
  GPoint body_pts[4] = {
    { (int16_t)((-30 * h) / 100), (int16_t)((-24 * h) / 100) },
    { 0, (int16_t)((-4 * h) / 100) },
    { (int16_t)((30 * h) / 100), (int16_t)((-24 * h) / 100) },
    { 0, (int16_t)((52 * h) / 100) },
  };
  GPathInfo top_info = { .num_points = 4, .points = top_pts };
  GPathInfo body_info = { .num_points = 4, .points = body_pts };
  GPath *top_p = gpath_create(&top_info);
  GPath *body_p = gpath_create(&body_info);
  int16_t stroke_w = (h >= 18) ? 3 : 2;
  if (top_p) gpath_move_to(top_p, GPoint(cx, cy));
  if (body_p) gpath_move_to(body_p, GPoint(cx, cy));

  // Pass 1: dark red outer stroke only (no black outline)
  graphics_context_set_stroke_color(ctx, COL_DARK_RED);
  graphics_context_set_stroke_width(ctx, stroke_w);
  if (top_p) gpath_draw_outline(ctx, top_p);
  if (body_p) gpath_draw_outline(ctx, body_p);

  // Pass 2: crisp white fill
  graphics_context_set_fill_color(ctx, GColorWhite);
  if (top_p) gpath_draw_filled(ctx, top_p);
  if (body_p) gpath_draw_filled(ctx, body_p);

  if (top_p) gpath_destroy(top_p);
  if (body_p) gpath_destroy(body_p);
}

static void draw_importance_icon(GContext *ctx, int16_t cx, int16_t cy, uint8_t imp,
                                 GColor col, int16_t scale_bonus, int16_t max_r) {
  uint8_t clamped = (imp >= 1 && imp <= 5) ? imp : 2;
  int16_t r = (int16_t)(5 + clamped + scale_bonus);
  if (max_r > 0 && r > max_r) r = max_r;
  if (r < 3) r = 3;
  draw_diamond(ctx, cx, cy, (int16_t)((r * 8) / 10), r, GColorClear, col, (clamped >= 4) ? 2 : 1);
  if (clamped >= 2) {
    graphics_context_set_fill_color(ctx, col);
    graphics_fill_circle(ctx, GPoint(cx, cy), (r > 9) ? 2 : 1);
  }
  if (clamped >= 3) {
    draw_diamond(ctx, cx, cy, (int16_t)(r / 3), (int16_t)(r / 2), col, col, 1);
  }
  if (clamped >= 4) {
    graphics_context_set_stroke_color(ctx, col);
    graphics_context_set_stroke_width(ctx, 1);
    graphics_draw_line(ctx, GPoint(cx - r - 1, cy), GPoint(cx - r + 1, cy));
    graphics_draw_line(ctx, GPoint(cx + r - 1, cy), GPoint(cx + r + 1, cy));
  }
  if (clamped == 5) {
    graphics_draw_line(ctx, GPoint(cx, cy - r - 2), GPoint(cx, cy - r));
    graphics_draw_line(ctx, GPoint(cx, cy + r), GPoint(cx, cy + r + 2));
  }
}

// Enlarged soft-tipped crimson diamond (~20% taller, ~10% wider) fused into the 6px right rail
static void draw_smooth_rail_lump_at(GContext *ctx, int16_t rail_x, int16_t cy, int16_t extra_pop) {
  static const int8_t k_diamond[18] = {
    14, 14, 13, 12, 11, 10, 10, 9, 8, 7, 6, 5, 4, 3, 2, 2, 1, 1
  };
  if (rail_x >= EMERY_W + 14) return;
  graphics_context_set_fill_color(ctx, COL_CRIMSON);
  for (int16_t dy = -17; dy <= 17; dy++) {
    int16_t py = (int16_t)(cy + dy);
    if (py < 0 || py >= EMERY_H) continue;
    int16_t ady = (dy < 0) ? -dy : dy;
    int16_t w = k_diamond[ady];
    if (w > 0 && extra_pop > 0) {
      w = (int16_t)(w + (extra_pop * w + 6) / 12);
    }
    if (w <= 0) continue;
    int16_t x0 = (int16_t)(rail_x - w);
    if (x0 < EMERY_W) {
      graphics_fill_rect(ctx, GRect(x0, py, (int16_t)(EMERY_W - x0), 1), 0, GCornerNone);
    }
  }
}

// Small inline 3-beat day-divider strip inside the scrolling list
static void draw_inline_day_divider(GContext *ctx, int16_t y, const char *label, int16_t tick) {
  int16_t cy = (int16_t)(y + DIV_H / 2);
  int16_t cx = 16;

  // tick == 0 means settled state (already finished animating)
  if (tick > 0 && tick <= 5) {
    // Beat 1: crimson dot seed
    graphics_context_set_fill_color(ctx, COL_CRIMSON);
    graphics_fill_circle(ctx, GPoint(cx, cy), (int16_t)(1 + tick));
    return;
  }

  // Beat 2 (6..10): diamond outline morph + line wipe rightward
  int16_t p2 = (tick == 0) ? 5 : (tick <= 10 ? (tick - 5) : 5);
  int16_t ry = (int16_t)(2 + p2);
  int16_t rx = (int16_t)((ry * 8) / 10);
  draw_diamond(ctx, cx, cy, rx, ry, (tick == 0 || tick > 10) ? COL_CRIMSON : GColorClear, COL_CRIMSON, 1);

  int16_t line_end = (int16_t)(cx + 8 + (p2 * (RAIL_X - 30 - cx)) / 5);
  if (line_end > cx + 8) {
    graphics_context_set_stroke_color(ctx, COL_BRONZE);
    graphics_context_set_stroke_width(ctx, 1);
    int16_t label_gap = (tick == 0 || tick > 10) ? (int16_t)(cx + 88) : (int16_t)(cx + 8);
    if (label_gap < line_end) {
      graphics_draw_line(ctx, GPoint(label_gap, cy), GPoint(line_end, cy));
    }
  }

  // Beat 3 (11..16 or settled): slide day label cleanly in with tiny accent ticks
  if (tick == 0 || tick > 10) {
    int16_t p3 = (tick == 0) ? 6 : (tick - 10);
    int16_t slide = (int16_t)((6 - p3) * 2);
    graphics_context_set_text_color(ctx, COL_CRIMSON_LT);
    graphics_draw_text(ctx, label, fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(cx + 10 + slide, cy - 11, 82, 20),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
    if (tick > 10 && tick < 15) {
      // Staggered micro-pop ticks flanking the diamond
      graphics_context_set_stroke_color(ctx, COL_CRIMSON_LT);
      graphics_draw_line(ctx, GPoint(cx, cy - 10), GPoint(cx, cy - 8));
      graphics_draw_line(ctx, GPoint(cx, cy + 8), GPoint(cx, cy + 10));
    }
  }
}

// 3-Beat Hero Icon (anticipation dot -> vector morph + overshoot -> staggered micro-pops)
static void draw_hero_icon_animated(GContext *ctx, int16_t cx, int16_t cy,
                                    const ClairvoyanceQuest *q, int16_t tick) {
  bool is_act = q && ((q->flags & QUEST_FLAG_ACTIVE) != 0);
  uint8_t imp = q ? q->importance : 2;

  if (tick < 22) {
    int16_t dot_r = (int16_t)(5 - (tick / 9));
    if (dot_r < 2) dot_r = 2;
    graphics_context_set_fill_color(ctx, COL_CARD_BG);
    graphics_fill_circle(ctx, GPoint(cx, cy), dot_r);
    return;
  }

  int16_t bonus = 0;
  int16_t marker_h = 26;
  if (tick < 55) {
    int16_t p = (int16_t)(((tick - 22) * 100) / 33);
    bonus = (int16_t)((10 * p) / 100);
    marker_h = (int16_t)(8 + (22 * p) / 100);
  } else if (tick < 75) {
    int16_t p = (int16_t)(((tick - 55) * 100) / 20);
    bonus = (int16_t)(10 - (2 * p) / 100);
    marker_h = (int16_t)(30 - (4 * p) / 100);
  } else {
    bonus = 8;
    marker_h = 26;
  }

  if (is_act) {
    draw_skyrim_marker(ctx, cx, cy, marker_h, COL_CARD_BG, COL_OBSIDIAN);
  } else {
    draw_importance_icon(ctx, cx, cy, imp, COL_CARD_BG, bonus, 0);
  }

  if (tick >= 75) {
    int16_t sp = (int16_t)((tick - 75) / 6);
    if (sp > 4) sp = 4;
    int16_t d0 = 15;
    int16_t d1 = (int16_t)(d0 + sp + 1);
    graphics_context_set_stroke_color(ctx, COL_CARD_BG);
    graphics_context_set_stroke_width(ctx, 2);
    graphics_draw_line(ctx, GPoint(cx - d0, cy - d0), GPoint(cx - d1, cy - d1));
    graphics_draw_line(ctx, GPoint(cx + d0, cy - d0), GPoint(cx + d1, cy - d1));
    graphics_draw_line(ctx, GPoint(cx - d0, cy + d0), GPoint(cx - d1, cy + d1));
    graphics_draw_line(ctx, GPoint(cx + d0, cy + d0), GPoint(cx + d1, cy + d1));
  }
}

static void maybe_trigger_inline_divider(int new_idx) {
  const ClairvoyanceState *st = poi_store_get();
  if (new_idx > 0 && new_idx < st->quest_count && quest_has_divider_before(st, (uint8_t)new_idx)) {
    s_inline_div_idx = (int8_t)new_idx;
    s_inline_div_tick = 1;
  }
}

static void anim_cb(void *ctx) {
  (void)ctx;
  s_timer = NULL;
  bool keep = false;

  // Small inline day-divider animation (never replaces the screen!)
  if (s_inline_div_tick > 0) {
    s_inline_div_tick++;
    if (s_inline_div_tick >= 16) {
      s_inline_div_tick = 0;
    } else {
      keep = true;
    }
  }

  // Fluid 50 Hz touch momentum/inertia OR proportional ease-out button scroll
#ifdef PBL_PLATFORM_EMERY
  if (s_touch_inertia) {
    if (s_touch_vel_y != 0) {
      int16_t next = (int16_t)(s_scroll_y + s_touch_vel_y);
      int16_t ms = max_scroll_px();
      if (next <= 0) {
        if (s_scroll_y > 2) {
          s_top_bump_armed = true;
          vibes_short_pulse();
        }
        next = 0;
        s_sel_idx = 0;
        s_touch_vel_y = 0;
        s_touch_inertia = false;
      } else if (next >= ms) {
        next = ms;
        s_touch_vel_y = 0;
        s_touch_inertia = false;
      } else {
        s_touch_vel_y = (int16_t)((s_touch_vel_y * 82) / 100);
        if (s_touch_vel_y >= -1 && s_touch_vel_y <= 1) {
          s_touch_vel_y = 0;
          s_touch_inertia = false;
        }
      }
      s_scroll_y = next;
      s_target_scroll_y = next;
      if (s_touch_inertia) keep = true;
    } else {
      s_touch_inertia = false;
    }
  } else
#endif
  {
    int16_t diff = (int16_t)(s_target_scroll_y - s_scroll_y);
    if (diff != 0) {
      s_scroll_y = (int16_t)(s_scroll_y + smooth_step(diff));
      keep = true;
    }
  }

  // Fluid sliding top shutter
  int16_t sh_target = s_shutter_open ? SHUTTER_H : 0;
  int16_t sh_diff = (int16_t)(sh_target - s_shutter_y);
  if (sh_diff != 0) {
    s_shutter_y = (int16_t)(s_shutter_y + smooth_step(sh_diff));
    keep = true;
  }

  // Persistent Accent Anchor morph (borderless right rail <-> detail top header band)
  bool want_detail = (s_mode == ModeDetail || s_mode == ModeConfirmOffLoc) && !s_leaving_detail;
  int16_t morph_target = want_detail ? 100 : 0;
  if (s_morph_t < morph_target) {
    s_morph_t = (int16_t)(s_morph_t + 9);
    if (s_morph_t > morph_target) s_morph_t = morph_target;
    keep = true;
  } else if (s_morph_t > morph_target) {
    s_morph_t = (int16_t)(s_morph_t - 10);
    if (s_morph_t <= 0) {
      s_morph_t = 0;
      if (s_leaving_detail) {
        s_leaving_detail = false;
        s_mode = ModeList;
        s_detail_scroll_y = 0;
        s_detail_target_sy = 0;
      }
    } else {
      keep = true;
    }
  }

  // 3-beat hero icon animation inside detail header (fires as Swoosh lands)
  if (want_detail && s_morph_t >= 45 && s_hero_tick < 100) {
    s_hero_tick = (int16_t)(s_hero_tick + 7);
    if (s_hero_tick > 100) s_hero_tick = 100;
    keep = true;
  }

  // Header push scroll in detail view
  int16_t dsy_diff = (int16_t)(s_detail_target_sy - s_detail_scroll_y);
  if (dsy_diff != 0) {
    s_detail_scroll_y = (int16_t)(s_detail_scroll_y + smooth_step(dsy_diff));
    keep = true;
  }

  // Damped springy overshoot on icons only
  if (s_bounce_step > 0) {
    s_bounce_step--;
    keep = true;
  }

  // Cute RxDev-style "Consulting Obelisk" / "Creating Quest" animation with 30s safety timeout
  if (s_mode == ModeOracle && poi_store_get()->oracle_count == 0 && !poi_store_get()->oracle_done) {
    s_oracle_anim_tick = (uint8_t)((s_oracle_anim_tick + 1) % 60);
    s_wait_ticks++;
    if (s_wait_ticks >= 900) {
      poi_store_set_oracle_empty("Timed out - open app");
      s_wait_ticks = 0;
    } else {
      keep = true;
    }
  } else if (s_mode == ModeVoicePreview && !poi_store_get()->has_voice_preview && !poi_store_get()->voice_failed) {
    s_oracle_anim_tick = (uint8_t)((s_oracle_anim_tick + 1) % 60);
    s_wait_ticks++;
    if (s_wait_ticks >= 900) {
      poi_store_set_voice_error("Timed out - open app");
      s_wait_ticks = 0;
    } else {
      keep = true;
    }
  }

  // 3-Tier Treasure Chest animation with 3 x importance flying red diamonds
  if (s_mode == ModeChestAnim) {
    s_chest_tick++;
    if (s_chest_tick >= 76) {
      s_mode = ModeList;
      s_chest_tick = 0;
    } else {
      keep = true;
    }
  }

  // 3-Beat Set Active Quest choreography:
  // 0..16: Obelisk diamond morphs into Active Quest arrow
  // 17..28: Detail scroll minimizes & list scrolls smoothly to top
  // 29..46: Active Quest arrow flies to compass destination (or Active Quest rail icon)
  if (s_mode == ModeActivateAnim) {
    s_act_tick++;
    if (s_act_tick >= 17) {
      s_target_scroll_y = 0;
      if (s_scroll_y > 0) {
        s_scroll_y = (int16_t)(s_scroll_y + smooth_step((int16_t)(-s_scroll_y)));
      }
      s_morph_t = 0;
      s_leaving_detail = false;
    }
    if (s_act_tick >= 47) {
      s_mode = ModeList;
      s_act_tick = 0;
      s_scroll_y = 0;
      s_target_scroll_y = 0;
      s_sel_idx = 0;
      if (poi_store_get()->quest_count > 1 && (poi_store_get()->quests[0].flags & QUEST_FLAG_ACTIVE)) {
        s_inline_div_idx = 1;
        s_inline_div_tick = 1;
        keep = true;
      }
    } else {
      keep = true;
    }
  }

  if (s_layer) layer_mark_dirty(s_layer);
  if (keep) {
    s_timer = app_timer_register(ANIM_MS, anim_cb, NULL);
  }
}

static void kick_anim(void) {
  if (!s_timer) {
    s_timer = app_timer_register(ANIM_MS, anim_cb, NULL);
  }
}

static inline void fb_put_rgb_dither(uint8_t *fb_data, uint16_t stride,
                                     int16_t x, int16_t y,
                                     int16_t r, int16_t g, int16_t b) {
  static const uint8_t k_bayer4[16] = {
     0,  8,  2, 10,
    12,  4, 14,  6,
     3, 11,  1,  9,
    15,  7, 13,  5,
  };
  if (x < 0 || x >= EMERY_W || y < 0 || y >= EMERY_H) return;
  if (r < 0) r = 0; else if (r > 255) r = 255;
  if (g < 0) g = 0; else if (g > 255) g = 255;
  if (b < 0) b = 0; else if (b > 255) b = 255;
  int16_t th = (int16_t)((k_bayer4[((y & 3) << 2) | (x & 3)] * 85) >> 4);
  uint8_t qr = (uint8_t)((r + th) / 85); if (qr > 3) qr = 3;
  uint8_t qg = (uint8_t)((g + th) / 85); if (qg > 3) qg = 3;
  uint8_t qb = (uint8_t)((b + th) / 85); if (qb > 3) qb = 3;
  fb_data[y * stride + x] = (uint8_t)(0xC0 | (qr << 4) | (qg << 2) | qb);
}

static void fb_draw_xp_finial_diamond(uint8_t *fb_data, uint16_t stride,
                                      int16_t cx, int16_t cy) {
  // Solid Pebble hardware gold outline (170,85,0) & bold metallic gold center (255,170,0)
  for (int16_t dy = -3; dy <= 3; dy++) {
    int16_t ady = (dy < 0) ? -dy : dy;
    for (int16_t dx = -3; dx <= 3; dx++) {
      int16_t adx = (dx < 0) ? -dx : dx;
      int16_t dist = (int16_t)(adx + ady);
      if (dist > 3) continue;
      if (dist == 3) {
        fb_put_rgb_dither(fb_data, stride, (int16_t)(cx + dx), (int16_t)(cy + dy), 170, 85, 0);
      } else {
        fb_put_rgb_dither(fb_data, stride, (int16_t)(cx + dx), (int16_t)(cy + dy), 255, 170, 0);
      }
    }
  }
}

// Slimmer RPG-styled beveled XP bar (+1px thicker: bar_h = 11, XP_BAR_H = 13) with bold solid
// 2px INNER hardware gold stroke (#AA5500 outer / #FFAA00 inner, zero dithering speckle).
static void draw_xp_bar(GContext *ctx, int16_t y) {
  const ClairvoyanceState *st = poi_store_get();
  if (y + XP_BAR_H <= 0 || y >= EMERY_H) return;

  char label[40];
  compass_ui_get_band_label(label, sizeof(label));
  bool has_label = (label[0] != '\0');

  const int16_t bar_x = 10;
  const int16_t bar_w = EMERY_W - 20; // 180
  const int16_t bar_x1 = (int16_t)(bar_x + bar_w - 1); // 189
  const int16_t bar_y = (int16_t)(y + 1);
  const int16_t bar_h = 11;
  const int16_t bar_y1 = (int16_t)(bar_y + bar_h - 1); // bar_y + 10
  const int16_t inner_x0 = (int16_t)(bar_x + 2); // 12 (2px inner stroke)
  const int16_t inner_x1 = (int16_t)(bar_x1 - 2); // 187
  const int16_t inner_w = (int16_t)(bar_w - 4);  // 176

  uint32_t next = st->xp_for_next > 0 ? st->xp_for_next : 500;
  int16_t fill_w = (int16_t)(((uint32_t)st->xp_in_level * (uint32_t)inner_w) / next);
  if (fill_w < 0) fill_w = 0;
  if (fill_w > inner_w) fill_w = inner_w;

  // Level-scaled crimson blended over dark charcoal-stone track (42, 34, 34) for strong text contrast
  int16_t lvl = (st->xp_level >= 1) ? st->xp_level : 1;
  int16_t lvl_t = (lvl >= 10) ? 100 : (int16_t)(((lvl - 1) * 100) / 9);
  int16_t alpha_pct = (int16_t)(58 + (lvl_t * 36) / 100); // 58% Lv1 -> 94% Lv10+
  int16_t src_r = (int16_t)(160 + (lvl_t * 60) / 100);
  int16_t src_g = (int16_t)(22 + (lvl_t * 16) / 100);
  int16_t src_b = (int16_t)(22 + (lvl_t * 12) / 100);

  const int16_t trk_r = 42, trk_g = 34, trk_b = 34;
  const int16_t fill_r = (int16_t)((trk_r * (100 - alpha_pct) + src_r * alpha_pct) / 100);
  const int16_t fill_g = (int16_t)((trk_g * (100 - alpha_pct) + src_g * alpha_pct) / 100);
  const int16_t fill_b = (int16_t)((trk_b * (100 - alpha_pct) + src_b * alpha_pct) / 100);

  // Exact Pebble RGB222 hardware gold values for 100% solid unbroken bold lines (zero Bayer speckle)
  const int16_t gold_outer_r = 170, gold_outer_g = 85, gold_outer_b = 0;   // #AA5500 WindsorTan
  const int16_t gold_inner_r = 255, gold_inner_g = 170, gold_inner_b = 0;  // #FFAA00 ChromeYellow

  GBitmap *fb = graphics_capture_frame_buffer(ctx);
  if (fb) {
    uint8_t *fb_data = gbitmap_get_data(fb);
    uint16_t stride = gbitmap_get_bytes_per_row(fb);

    // Flanking filigree spines + diamond end-finials (dead-center at spine_y = bar_y + 5)
    int16_t spine_y = (int16_t)(bar_y + bar_h / 2);
    for (int16_t x = 1; x <= 9; x++) {
      fb_put_rgb_dither(fb_data, stride, x, spine_y, gold_outer_r, gold_outer_g, gold_outer_b);
    }
    for (int16_t x = 190; x <= 198; x++) {
      fb_put_rgb_dither(fb_data, stride, x, spine_y, gold_outer_r, gold_outer_g, gold_outer_b);
    }
    fb_draw_xp_finial_diamond(fb_data, stride, 5, spine_y);
    fb_draw_xp_finial_diamond(fb_data, stride, 194, spine_y);

    // Interior fill shrunk inside the 2px inner gold border (rows bar_y+2..bar_y1-2, height 7px)
    for (int16_t py = (int16_t)(bar_y + 2); py <= (int16_t)(bar_y1 - 2); py++) {
      for (int16_t px = inner_x0; px <= inner_x1; px++) {
        int16_t rel_x = (int16_t)(px - inner_x0);
        if (rel_x < fill_w) {
          int16_t rr = fill_r, gg = fill_g, bb = fill_b;
          if (py == bar_y + 2) {
            rr += 22; gg += 16; bb += 10; // Subtle top sheen on filled bar
          }
          if (fill_w > 1 && fill_w < inner_w && rel_x == fill_w - 1) {
            rr += 26; gg += 18; bb += 10; // Bright leading-edge tip highlight
          }
          fb_put_rgb_dither(fb_data, stride, px, py, rr, gg, bb);
        } else if (py == bar_y + 2) {
          fb_put_rgb_dither(fb_data, stride, px, py, 28, 22, 22); // Recessed dark top track shadow
        } else {
          fb_put_rgb_dither(fb_data, stride, px, py, trk_r, trk_g, trk_b);
        }
      }
    }

    // Quarter-bar RPG segmentation ticks (25%, 50%, 75%) in solid bold gold
    static const int16_t k_ticks[3] = { 55, 100, 145 };
    for (int i = 0; i < 3; i++) {
      int16_t tx = k_ticks[i];
      if (has_label) {
        fb_put_rgb_dither(fb_data, stride, tx, (int16_t)(bar_y + 2), gold_inner_r, gold_inner_g, gold_inner_b);
        fb_put_rgb_dither(fb_data, stride, tx, (int16_t)(bar_y1 - 2), gold_inner_r, gold_inner_g, gold_inner_b);
      } else {
        for (int16_t py = (int16_t)(bar_y + 2); py <= (int16_t)(bar_y1 - 2); py++) {
          fb_put_rgb_dither(fb_data, stride, tx, py, gold_inner_r, gold_inner_g, gold_inner_b);
        }
      }
    }

    // Bold 2px solid hardware-gold INNER border strictly within bar_x..bar_x1, bar_y..bar_y1
    // Outer 1px chamfered rim: solid deep dark gold #AA5500
    for (int16_t px = (int16_t)(bar_x + 2); px <= (int16_t)(bar_x1 - 2); px++) {
      fb_put_rgb_dither(fb_data, stride, px, bar_y, gold_outer_r, gold_outer_g, gold_outer_b);
      fb_put_rgb_dither(fb_data, stride, px, bar_y1, gold_outer_r, gold_outer_g, gold_outer_b);
    }
    for (int16_t py = (int16_t)(bar_y + 2); py <= (int16_t)(bar_y1 - 2); py++) {
      fb_put_rgb_dither(fb_data, stride, bar_x, py, gold_outer_r, gold_outer_g, gold_outer_b);
      fb_put_rgb_dither(fb_data, stride, bar_x1, py, gold_outer_r, gold_outer_g, gold_outer_b);
    }
    // Inner 1px rim (all 4 sides): solid bold metallic gold #FFAA00
    for (int16_t px = (int16_t)(bar_x + 1); px <= (int16_t)(bar_x1 - 1); px++) {
      fb_put_rgb_dither(fb_data, stride, px, (int16_t)(bar_y + 1), gold_inner_r, gold_inner_g, gold_inner_b);
      fb_put_rgb_dither(fb_data, stride, px, (int16_t)(bar_y1 - 1), gold_inner_r, gold_inner_g, gold_inner_b);
    }
    for (int16_t py = (int16_t)(bar_y + 1); py <= (int16_t)(bar_y1 - 1); py++) {
      fb_put_rgb_dither(fb_data, stride, (int16_t)(bar_x + 1), py, gold_inner_r, gold_inner_g, gold_inner_b);
      fb_put_rgb_dither(fb_data, stride, (int16_t)(bar_x1 - 1), py, gold_inner_r, gold_inner_g, gold_inner_b);
    }

    // Subtle brass center pips on border when bar has no label
    if (!has_label) {
      fb_put_rgb_dither(fb_data, stride, EMERY_W / 2, bar_y, gold_inner_r, gold_inner_g, gold_inner_b);
      fb_put_rgb_dither(fb_data, stride, EMERY_W / 2, bar_y1, gold_inner_r, gold_inner_g, gold_inner_b);
    }

    graphics_release_frame_buffer(ctx, fb);
  } else {
    graphics_context_set_fill_color(ctx, COL_SLATE);
    graphics_fill_rect(ctx, GRect(bar_x, bar_y, bar_w, bar_h), 2, GCornersAll);
    if (fill_w > 0) {
      graphics_context_set_fill_color(ctx, COL_CRIMSON);
      graphics_fill_rect(ctx, GRect(inner_x0, bar_y + 2, fill_w, bar_h - 4), 0, GCornerNone);
    }
    graphics_context_set_stroke_color(ctx, COL_BRONZE);
    graphics_context_set_stroke_width(ctx, 2);
    graphics_draw_round_rect(ctx, GRect(bar_x, bar_y, bar_w, bar_h), 2);
  }

  if (has_label) {
    GFont lbl_font = fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD);
    // Crisp white label with subtle 1px drop shadow centered cleanly in the 11px bar
    graphics_context_set_text_color(ctx, GColorBlack);
    graphics_draw_text(ctx, label, lbl_font, GRect(bar_x + 7, bar_y - 3, bar_w - 12, 15),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    graphics_context_set_text_color(ctx, GColorWhite);
    graphics_draw_text(ctx, label, lbl_font, GRect(bar_x + 6, bar_y - 4, bar_w - 12, 15),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
  }
}

// Treasure Chest XP Animation: chest opens & erupts 3 x importance red diamonds (zero yellow/green)
static void draw_chest_overlay(GContext *ctx) {
  static const struct { int8_t vx; int8_t vy; uint8_t delay; uint8_t rx; uint8_t ry; } k_gems[15] = {
    {   0, 48,  0, 5, 7 }, // 1: center hero
    { -13, 44,  1, 4, 6 }, // 2: left-mid
    {  13, 44,  2, 4, 6 }, // 3: right-mid (imp=1 -> 3 diamonds)
    {  -6, 46,  3, 4, 6 }, // 4
    {   6, 46,  4, 4, 6 }, // 5
    { -19, 39,  5, 4, 5 }, // 6 (imp=2 -> 6 diamonds)
    {  19, 39,  5, 4, 5 }, // 7
    { -10, 38,  6, 3, 5 }, // 8
    {  10, 38,  7, 3, 5 }, // 9 (imp=3 -> 9 diamonds)
    {  -3, 42,  8, 4, 6 }, // 10
    {   3, 42,  9, 4, 6 }, // 11
    { -16, 46, 10, 4, 6 }, // 12 (imp=4 -> 12 diamonds)
    {  16, 46, 10, 4, 6 }, // 13
    { -21, 34, 12, 3, 5 }, // 14
    {  21, 34, 12, 3, 5 }, // 15 (imp=5 -> 15 diamonds)
  };

  compass_ui_fill_parchment(ctx, GRect(0, 0, EMERY_W, EMERY_H));
  draw_oblivion_rect(ctx, GRect(8, 8, EMERY_W - 16, EMERY_H - 16), 6,
                     COL_CARD_BG, COL_BRONZE);

  uint8_t imp = (s_chest_imp >= 1 && s_chest_imp <= 5) ? s_chest_imp : 1;
  uint8_t gem_count = (uint8_t)(imp * 3);
  int16_t cx = EMERY_W / 2;
  int16_t cy = 122;
  int16_t bw = (int16_t)(54 + imp * 6);
  int16_t bh = (int16_t)(26 + imp * 2);

  if (s_chest_tick < 5) {
    int16_t r = (int16_t)(4 + s_chest_tick * 4);
    graphics_context_set_fill_color(ctx, COL_CRIMSON);
    graphics_fill_circle(ctx, GPoint(cx, cy), r);
    return;
  }

  int16_t shake = 0;
  if (s_chest_tick >= 5 && s_chest_tick <= 9) {
    shake = (s_chest_tick & 1) ? -2 : 2;
  }
  int16_t chx = (int16_t)(cx + shake);

  int16_t lid_open = 0;
  if (s_chest_tick >= 10) {
    int16_t lp = (int16_t)(((s_chest_tick - 10) * 100) / 10);
    if (lp > 100) lp = 100;
    lid_open = lerp16(0, 24, ease_out_pct(lp));
    if (s_chest_tick >= 16 && s_chest_tick <= 18) lid_open = 26;
  }

  // Burst rays behind lid & gems
  if (s_chest_tick >= 12 && s_chest_tick <= 38) {
    int16_t ray = (int16_t)(8 + ((s_chest_tick - 12) % 10) * 2);
    int16_t ry0 = (int16_t)(cy - 10 - lid_open / 2);
    graphics_context_set_stroke_color(ctx, (s_chest_tick & 2) ? COL_CRIMSON : COL_BRONZE);
    graphics_context_set_stroke_width(ctx, 2);
    graphics_draw_line(ctx, GPoint(chx, ry0), GPoint(chx, ry0 - ray - 8));
    graphics_draw_line(ctx, GPoint(chx - 18, ry0), GPoint(chx - 24 - ray / 2, ry0 - ray));
    graphics_draw_line(ctx, GPoint(chx + 18, ry0), GPoint(chx + 24 + ray / 2, ry0 - ray));
  }

  // Open lid hinged behind chest mouth
  draw_oblivion_rect(ctx, GRect(chx - bw / 2, cy - 16 - lid_open, bw, 16), 4,
                     COL_OBSIDIAN, COL_CRIMSON);
  // Dark interior cavity when open
  if (lid_open > 2) {
    int16_t open_h = (lid_open < 12) ? lid_open : 12;
    graphics_context_set_fill_color(ctx, COL_OBSIDIAN);
    graphics_fill_rect(ctx, GRect(chx - bw / 2 + 2, cy - open_h, bw - 4, open_h + 2), 0, GCornerNone);
  }

  // Fountain of 3 x importance flying red diamonds erupting out of the chest mouth
  if (s_chest_tick >= 12) {
    for (uint8_t i = 0; i < gem_count && i < 15; i++) {
      int16_t launch = (int16_t)(12 + k_gems[i].delay);
      if (s_chest_tick < launch) continue;
      int16_t dt = (int16_t)(s_chest_tick - launch);
      int16_t px = (int16_t)(cx + (k_gems[i].vx * dt) / 10);
      int16_t py = (int16_t)((cy - 10) - (k_gems[i].vy * dt) / 10 + (8 * dt * dt) / 100);
      if (px < 14 || px > EMERY_W - 14 || py < 16 || py > 156) continue;
      draw_diamond(ctx, px, py, k_gems[i].rx, k_gems[i].ry, COL_CRIMSON, COL_DARK_RED, 1);
      if (k_gems[i].ry >= 5) {
        graphics_context_set_stroke_color(ctx, GColorWhite);
        graphics_draw_pixel(ctx, GPoint(px - 1, py - 1));
      }
    }
  }

  // Chest front crimson body + bronze vertical straps + brass lock clasp
  draw_oblivion_rect(ctx, GRect(chx - bw / 2, cy, bw, bh), 4, COL_CRIMSON, COL_OBSIDIAN);
  graphics_context_set_fill_color(ctx, COL_BRONZE);
  graphics_fill_rect(ctx, GRect(chx - bw / 3, cy + 1, 4, bh - 2), 0, GCornerNone);
  graphics_fill_rect(ctx, GRect(chx + bw / 3 - 4, cy + 1, 4, bh - 2), 0, GCornerNone);
  draw_oblivion_rect(ctx, GRect(chx - 6, cy - 3, 12, 11), 2, COL_BRONZE, COL_OBSIDIAN);

  if (s_chest_tick >= 10) {
    char xp_buf[24];
    snprintf(xp_buf, sizeof(xp_buf), "+%u XP", (unsigned)s_chest_xp);
    graphics_context_set_text_color(ctx, COL_OBSIDIAN);
    graphics_draw_text(ctx, xp_buf, fonts_get_system_font(FONT_KEY_GOTHIC_28_BOLD),
                       GRect(12, 158, EMERY_W - 24, 32),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

    if (s_chest_level_up) {
      char lvl_buf[24];
      snprintf(lvl_buf, sizeof(lvl_buf), "LEVEL UP! LVL %u", (unsigned)s_chest_level);
      graphics_context_set_text_color(ctx, COL_CRIMSON);
      graphics_draw_text(ctx, lvl_buf, fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                         GRect(12, 190, EMERY_W - 24, 24),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    }
  }
}

static void draw_list_view(Layer *layer, GContext *ctx) {
  const ClairvoyanceState *st = poi_store_get();
  int16_t base_top_y = (int16_t)(s_shutter_y - s_scroll_y);

  int16_t top_y = base_top_y;
  int16_t rail_x = RAIL_X;

  // 1) Compact classic Clairvoyance compass (darker warm parchment, no framing bars)
  compass_ui_draw_band(layer, ctx, top_y, COMPASS_H);

  // 2) Full-width 2px crimson top bar + animated pull-down shutter tab
  if (top_y + 2 > 0 && top_y < EMERY_H) {
    graphics_context_set_fill_color(ctx, COL_CRIMSON);
    graphics_fill_rect(ctx, GRect(0, top_y, EMERY_W, 2), 0, GCornerNone);
  }
  int16_t half_sh = SHUTTER_H / 2;
  if (s_shutter_y < half_sh && top_y + 6 > 0) {
    int16_t frac = (int16_t)((s_shutter_y * 100) / half_sh);
    int16_t tab_w = lerp16(48, EMERY_W, frac);
    int16_t tab_h = lerp16(4, 0, frac);
    if (tab_h > 0) {
      int16_t tab_x = (int16_t)((EMERY_W - tab_w) / 2);
      graphics_context_set_fill_color(ctx, COL_CRIMSON);
      graphics_fill_rect(ctx, GRect(tab_x, top_y + 2, tab_w, tab_h), 3, GCornersBottom);
    }
  }
  // Draw distance text after top bar/tab so it can overlap the rounded rectangle cleanly
  compass_ui_draw_band_distance(ctx, top_y, COMPASS_H);

  // 3) Thicker XP bar with destination/status label inside (total header = 61px)
  draw_xp_bar(ctx, (int16_t)(top_y + COMPASS_H));

  // 4) Single smooth, BORDERLESS crimson right side rail with organic tapered top
  int16_t raw_rail_top = (int16_t)(top_y + HEADER_TOTAL);
  if (rail_x < EMERY_W) {
    int16_t rail_w = (int16_t)(EMERY_W - rail_x);
    graphics_context_set_fill_color(ctx, COL_CRIMSON);
    static const int8_t k_top_taper[12] = { 1, 1, 2, 2, 3, 4, 4, 5, 5, 6, 6, 6 };
    for (int16_t i = 0; i < 12; i++) {
      int16_t ty = (int16_t)(raw_rail_top + i);
      if (ty < 0 || ty >= EMERY_H) continue;
      int16_t w = (k_top_taper[i] < rail_w) ? k_top_taper[i] : rail_w;
      if (w > 0) {
        graphics_fill_rect(ctx, GRect(EMERY_W - w, ty, w, 1), 0, GCornerNone);
      }
    }
    int16_t straight_top = (int16_t)(raw_rail_top + 12);
    if (straight_top < 0) straight_top = 0;
    if (straight_top < EMERY_H) {
      graphics_fill_rect(ctx, GRect(rail_x, straight_top, rail_w, EMERY_H - straight_top), 0, GCornerNone);
    }
  }

  // 5) Borderless quests with thin 1px dividing lines + inline day dividers + enlarged diamonds
  ensure_quest_layout_cache(st);
  if (st->quest_count == 0) {
    int16_t ey = (int16_t)(top_y + HEADER_TOTAL + 20);
    if (ey < EMERY_H) {
      graphics_context_set_text_color(ctx, COL_OBSIDIAN);
      graphics_draw_text(ctx, "Journal Empty", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                         GRect(CARD_X, ey, CARD_W, 24),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
      graphics_context_set_text_color(ctx, COL_SLATE);
      graphics_draw_text(ctx, "UP: New Quest", fonts_get_system_font(FONT_KEY_GOTHIC_14),
                         GRect(CARD_X, ey + 26, CARD_W, 18),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    }
  } else {
    int8_t bounce = current_icon_bounce();
    for (uint8_t i = 0; i < st->quest_count; i++) {
      int16_t qy = (int16_t)(s_row_y[i] - s_scroll_y + s_shutter_y);
      bool has_div = s_row_has_div[i];

      // Inline animated divider right above the quest (e.g. "Up Next" below active quest, or "Tomorrow")
      if (has_div) {
        int16_t dy = (int16_t)(qy - DIV_H);
        if (dy + DIV_H >= 0 && dy < EMERY_H) {
          char bucket[16];
          divider_label_for_index(st, i, bucket, sizeof(bucket));
          int16_t dtick = (s_inline_div_idx == (int8_t)i) ? s_inline_div_tick : 0;
          draw_inline_day_divider(ctx, dy, bucket, dtick);
        }
      } else if (i > 0) {
        // Very thin 1px dividing line between quests of the same day
        int16_t ly = (int16_t)(qy - 1);
        if (ly >= 0 && ly < EMERY_H) {
          graphics_context_set_stroke_color(ctx, COL_SLATE_LT);
          graphics_context_set_stroke_width(ctx, 1);
          graphics_draw_line(ctx, GPoint(14, ly), GPoint(RAIL_X - 24, ly));
        }
      }

      int16_t rh = s_row_h[i];
      bool two_line = s_row_two_line[i];
      int16_t loc_y = (int16_t)(two_line ? (qy + 66) : (qy + 44));

      if (qy + rh < 0 || qy > EMERY_H) continue;

      const ClairvoyanceQuest *q = &st->quests[i];
      bool sel = (!s_shutter_open && (int)i == s_sel_idx);
      bool is_act = (q->flags & QUEST_FLAG_ACTIVE) != 0;
      bool is_temp = (q->flags & QUEST_FLAG_TEMP) != 0;

      int16_t row_dx = 0;
      int8_t row_bounce = 0;

      if (is_act) {
        // Active quest: bold solid crimson card at top
        draw_oblivion_rect(ctx, GRect(6, qy + 1, RAIL_X - 22, rh - 2), 4, COL_CRIMSON, COL_OBSIDIAN);
        graphics_context_set_stroke_color(ctx, COL_BRONZE);
        graphics_context_set_stroke_width(ctx, 1);
        graphics_draw_line(ctx, GPoint(11, qy + 3), GPoint(RAIL_X - 22, qy + 3));
        graphics_draw_line(ctx, GPoint(11, qy + rh - 4), GPoint(RAIL_X - 22, qy + rh - 4));
        if (sel) {
          graphics_context_set_fill_color(ctx, COL_CARD_BG);
          graphics_fill_rect(ctx, GRect(2, qy + 14, 3, rh - 28), 1, GCornersAll);
        }

        graphics_context_set_text_color(ctx, COL_SLATE_LT);
        graphics_draw_text(ctx, "Active Quest", fonts_get_system_font(FONT_KEY_GOTHIC_18),
                           GRect(CARD_X + 2, qy + 2, CARD_W - 6, 19),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

        graphics_context_set_text_color(ctx, COL_CARD_BG);
        draw_cached_title(ctx, i, (int16_t)(CARD_X + 2), (int16_t)(qy + 18), (int16_t)(CARD_W - 6));

        const char *loc_txt = ((q->flags & QUEST_FLAG_IS_HOME) || !q->loc[0]) ? "Home" : q->loc;
        graphics_context_set_text_color(ctx, COL_CARD_BG);
        graphics_draw_text(ctx, loc_txt, fonts_get_system_font(FONT_KEY_GOTHIC_18),
                           GRect(CARD_X + 2, loc_y, CARD_W - 6, 19),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
      } else if (is_temp) {
        // Non-active temporary quest: distinct softer card (white interior + bronze trim)
        draw_oblivion_rect(ctx, GRect(8, qy + 2, RAIL_X - 24, rh - 4), 4, COL_CARD_BG, COL_BRONZE);
        graphics_context_set_fill_color(ctx, sel ? COL_CRIMSON : COL_BRONZE);
        graphics_fill_rect(ctx, GRect(11, qy + 10, 2, rh - 20), 1, GCornersAll);
        if (sel) {
          graphics_context_set_fill_color(ctx, COL_CRIMSON);
          graphics_fill_rect(ctx, GRect(2, qy + 14, 3, rh - 28), 1, GCornersAll);
        }

        graphics_context_set_text_color(ctx, COL_BRONZE);
        graphics_draw_text(ctx, q->due[0] ? q->due : "Temporary", fonts_get_system_font(FONT_KEY_GOTHIC_18),
                           GRect(CARD_X + 6, qy + 2, CARD_W - 10, 19),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

        graphics_context_set_text_color(ctx, COL_OBSIDIAN);
        draw_cached_title(ctx, i, (int16_t)(CARD_X + 6), (int16_t)(qy + 18), (int16_t)(CARD_W - 10));

        const char *loc_txt = (q->flags & QUEST_FLAG_IS_HOME) ? "Home" : (q->loc[0] ? q->loc : "Waypoint");
        graphics_context_set_text_color(ctx, COL_OBSIDIAN);
        graphics_draw_text(ctx, loc_txt, fonts_get_system_font(FONT_KEY_GOTHIC_18),
                           GRect(CARD_X + 6, loc_y, CARD_W - 10, 19),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
      } else {
        if (sel) {
          graphics_context_set_fill_color(ctx, COL_CRIMSON);
          graphics_fill_rect(ctx, GRect(2 + row_dx, qy + 14, 3, rh - 28), 1, GCornersAll);
        }

        graphics_context_set_text_color(ctx, COL_BRONZE);
        graphics_draw_text(ctx, q->due[0] ? q->due : "Today", fonts_get_system_font(FONT_KEY_GOTHIC_18),
                           GRect(CARD_X + row_dx, qy + 2, CARD_W, 19),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

        graphics_context_set_text_color(ctx, COL_OBSIDIAN);
        draw_cached_title(ctx, i, (int16_t)(CARD_X + row_dx), (int16_t)(qy + 18), CARD_W);

        const char *loc_txt = ((q->flags & QUEST_FLAG_IS_HOME) || !q->loc[0]) ? "Home" : q->loc;
        graphics_context_set_text_color(ctx, COL_OBSIDIAN);
        graphics_draw_text(ctx, loc_txt, fonts_get_system_font(FONT_KEY_GOTHIC_18),
                           GRect(CARD_X + row_dx, loc_y, CARD_W, 19),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
      }

      // Enlarged soft-tipped crimson diamond strictly vertically centered on the quest row
      int16_t cy = (int16_t)(qy + rh / 2);
      int16_t pop = sel ? 2 : 0;

      draw_smooth_rail_lump_at(ctx, rail_x, cy, pop);

      int16_t icx = (int16_t)(rail_x - 4 - (sel ? 1 : 0));
      int16_t ib = (sel ? bounce : 0) + row_bounce;
      if (icx < EMERY_W + 6) {
        if (is_act) {
          draw_skyrim_marker(ctx, icx, cy, (int16_t)(16 + ib), COL_CARD_BG, COL_OBSIDIAN);
        } else {
          draw_importance_icon(ctx, icx, cy, q->importance, COL_CARD_BG, ib, 8);
        }
      }
    }
  }

  // 6) Vertical pull-down shutter ("New Quest" + thin "Obelisk" / "Voice" options)
  if (s_shutter_y > 0) {
    int16_t sy0 = (int16_t)(s_shutter_y - SHUTTER_H);
    graphics_context_set_fill_color(ctx, COL_CRIMSON);
    graphics_fill_rect(ctx, GRect(0, sy0, EMERY_W, SHUTTER_H), 0, GCornerNone);

    graphics_context_set_text_color(ctx, COL_SLATE_LT);
    graphics_draw_text(ctx, "New Quest", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(10, sy0 + 2, EMERY_W - 20, 16),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

    GRect b0 = GRect(16, sy0 + 20, EMERY_W - 32, 23);
    GRect b1 = GRect(16, sy0 + 46, EMERY_W - 32, 23);

    if (s_shutter_sel == 0) {
      draw_oblivion_rect(ctx, b0, 4, COL_OBSIDIAN, COL_CARD_BG);
      draw_diamond(ctx, b0.origin.x + 12, b0.origin.y + 11, 3, 4, COL_CARD_BG, COL_CARD_BG, 1);
    } else {
      graphics_context_set_stroke_color(ctx, COL_BRONZE);
      graphics_draw_line(ctx, GPoint(b0.origin.x + 8, b0.origin.y + 22), GPoint(b0.origin.x + b0.size.w - 8, b0.origin.y + 22));
    }
    if (s_shutter_sel == 1) {
      draw_oblivion_rect(ctx, b1, 4, COL_OBSIDIAN, COL_CARD_BG);
      draw_diamond(ctx, b1.origin.x + 12, b1.origin.y + 11, 3, 4, COL_CARD_BG, COL_CARD_BG, 1);
    }

    graphics_context_set_text_color(ctx, COL_CARD_BG);
    graphics_draw_text(ctx, "Obelisk", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(b0.origin.x, b0.origin.y, b0.size.w, 22),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    graphics_draw_text(ctx, "Voice", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(b1.origin.x, b1.origin.y, b1.size.w, 22),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
  }
}

// Compact RPG parchment scroll roller with crimson wood bar & bronze end-caps
static void draw_scroll_roller_h(GContext *ctx, int16_t x, int16_t y, int16_t w, int16_t h) {
  if (w < 20 || h < 6) return;
  const int16_t cap_w = (h >= 10) ? 10 : 8;
  // Crimson wood cylinder
  graphics_context_set_fill_color(ctx, COL_CRIMSON);
  graphics_fill_rect(ctx, GRect(x + cap_w - 1, y + 1, w - cap_w * 2 + 2, h - 2), 0, GCornerNone);
  graphics_context_set_stroke_color(ctx, COL_OBSIDIAN);
  graphics_context_set_stroke_width(ctx, 1);
  graphics_draw_rect(ctx, GRect(x + cap_w - 1, y + 1, w - cap_w * 2 + 2, h - 2));
  // Subtle highlight line along top of cylinder
  graphics_context_set_stroke_color(ctx, COL_BRONZE);
  graphics_draw_line(ctx, GPoint(x + cap_w, y + 2), GPoint(x + w - cap_w - 1, y + 2));
  // Left & right antique bronze end-caps
  graphics_context_set_fill_color(ctx, COL_BRONZE);
  graphics_fill_rect(ctx, GRect(x, y, cap_w, h), 2, GCornersAll);
  graphics_fill_rect(ctx, GRect(x + w - cap_w, y, cap_w, h), 2, GCornersAll);
  graphics_context_set_stroke_color(ctx, COL_OBSIDIAN);
  graphics_draw_round_rect(ctx, GRect(x, y, cap_w, h), 2);
  graphics_draw_round_rect(ctx, GRect(x + w - cap_w, y, cap_w, h), 2);
}

static void draw_scroll_roller(GContext *ctx, int16_t x, int16_t y, int16_t w) {
  draw_scroll_roller_h(ctx, x, y, w, 8);
}

// Pan the entire rendered Quest Log framebuffer cleanly off-screen to the left during Swoosh
static void shift_framebuffer_left(GContext *ctx, int16_t shift_px) {
  if (shift_px <= 0 || shift_px >= EMERY_W) return;
  GBitmap *fb = graphics_capture_frame_buffer(ctx);
  if (!fb) return;
  uint8_t *fb_data = gbitmap_get_data(fb);
  uint16_t stride = gbitmap_get_bytes_per_row(fb);
  int16_t copy_w = (int16_t)(EMERY_W - shift_px);
  for (int16_t y = 0; y < EMERY_H; y++) {
    uint8_t *row = &fb_data[y * stride];
    memmove(&row[0], &row[shift_px], (size_t)copy_w);
  }
  graphics_release_frame_buffer(ctx, fb);
}

static void draw_detail_view(GContext *ctx, const ClairvoyanceState *st) {
  // Two crisp sequential phases (zero fades, hard-edged camera pan + scroll unfurl):
  // 1) Horizontal Swoosh (s_morph_t = 0..45): Quest Log pans left, Quest Info enters from right
  // 2) Scroll unfurl (s_morph_t = 45..100): rolled scroll unrolls downward
  int16_t swoosh_p = (s_morph_t <= 45) ? (int16_t)((s_morph_t * 100) / 45) : 100;
  int16_t unfurl_p = (s_morph_t <= 45) ? 0 : (int16_t)(((s_morph_t - 45) * 100) / 55);
  int16_t swoosh_e = ease_out_pct(swoosh_p);
  int16_t unfurl_e = ease_out_pct(unfurl_p);

  const int16_t page_x = lerp16(EMERY_W, 0, swoosh_e);
  const int16_t hy = (int16_t)(-s_detail_scroll_y);
  const int16_t hh = DETAIL_HDR_H;

  // Quest Info parchment backdrop positioned directly to the right of the Quest Log seam
  if (page_x < EMERY_W) {
    compass_ui_fill_parchment(ctx, GRect(page_x, 0, EMERY_W - page_x, EMERY_H));
  }

  // Scroll geometry pans in cleanly rolled up, then unfurls once Swoosh finishes
  const int16_t roller_w = EMERY_W - 12; // 188px
  const int16_t scroll_x = (int16_t)(page_x + 6);
  const int16_t scroll_top_y = (int16_t)(DETAIL_HDR_H - s_detail_scroll_y + 4);
  const int16_t scroll_full_h = 194;
  const int16_t cur_h = lerp16(12, scroll_full_h, unfurl_e);
  const int16_t sheet_x = (int16_t)(scroll_x + 6);
  const int16_t sheet_w = (int16_t)(roller_w - 12); // 176px
  const int16_t sheet_top = (int16_t)(scroll_top_y + 7);
  const int16_t sheet_h = (int16_t)(cur_h - 14);
  const int16_t sheet_bot = (int16_t)(sheet_top + (sheet_h > 0 ? sheet_h : 0));

  // Draw crisp white unfurling parchment sheet between the rollers
  if (sheet_h > 0 && sheet_x < EMERY_W) {
    graphics_context_set_fill_color(ctx, COL_CARD_BG);
    graphics_fill_rect(ctx, GRect(sheet_x, sheet_top, sheet_w, sheet_h), 0, GCornerNone);
    graphics_context_set_stroke_color(ctx, COL_BRONZE);
    graphics_context_set_stroke_width(ctx, 1);
    graphics_draw_line(ctx, GPoint(sheet_x, sheet_top), GPoint(sheet_x, sheet_bot));
    graphics_draw_line(ctx, GPoint(sheet_x + sheet_w - 1, sheet_top), GPoint(sheet_x + sheet_w - 1, sheet_bot));
  }

  // Clean zero-fade clip reveal: draw each element only once the unfurling roller clears it!
  const ClairvoyanceQuest *q = (s_sel_idx >= 0 && s_sel_idx < st->quest_count) ? &st->quests[s_sel_idx] : NULL;
  bool is_act = (q != NULL) && ((q->flags & QUEST_FLAG_ACTIVE) != 0);
  if (q && unfurl_e > 15 && sheet_x < EMERY_W) {
    int16_t title_y = (int16_t)(sheet_top + 4);
    if (sheet_bot >= title_y + 24) {
      graphics_context_set_text_color(ctx, COL_OBSIDIAN);
      graphics_draw_text(ctx, q->title, fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                         GRect(sheet_x + 8, title_y, sheet_w - 16, 42),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
    }
    int16_t loc_y = (int16_t)(sheet_top + 46);
    if (sheet_bot >= loc_y + 16) {
      const char *loc_txt = ((q->flags & QUEST_FLAG_IS_HOME) || !q->loc[0]) ? "Home" : q->loc;
      graphics_context_set_text_color(ctx, COL_CRIMSON_LT);
      graphics_draw_text(ctx, loc_txt, fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                         GRect(sheet_x + 8, loc_y, sheet_w - 16, 20),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
    }
    int16_t rew_y = (int16_t)(sheet_top + 66);
    if (sheet_bot >= rew_y + 14) {
      uint16_t xp_rew = (q->flags & QUEST_FLAG_TEMP) ? 25 : (uint16_t)(100 * q->importance * q->importance);
      char reward[36];
      snprintf(reward, sizeof(reward), "+%u XP  ·  Priority %u",
               (unsigned)xp_rew, (unsigned)q->importance);
      graphics_context_set_text_color(ctx, COL_SLATE);
      graphics_draw_text(ctx, reward, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                         GRect(sheet_x + 8, rew_y, sheet_w - 16, 16),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
    }

    if (s_mode == ModeConfirmOffLoc) {
      GRect box = GRect(sheet_x + 6, sheet_top + 96, sheet_w - 12, 38);
      if (sheet_bot >= box.origin.y + box.size.h) {
        draw_oblivion_rect(ctx, box, 4, COL_OBSIDIAN, COL_CRIMSON);
        graphics_context_set_text_color(ctx, COL_CARD_BG);
        graphics_draw_text(ctx, "Away? SEL:Yes BACK:No", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                           GRect(box.origin.x + 4, box.origin.y + 9, box.size.w - 8, 20),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
      }
    } else {
      const char *btn0_label = is_act ? "Complete Quest" : "Set Active Quest";
      const char *btn1_label = is_act ? "Set Inactive" : "Complete Quest";
      GRect act_btn = GRect(sheet_x + 6, sheet_top + 85, sheet_w - 12, 27);
      if (sheet_bot >= act_btn.origin.y + act_btn.size.h) {
        bool sel0 = (s_detail_btn_sel == 0);
        draw_oblivion_rect(ctx, act_btn, 4,
                           sel0 ? COL_CRIMSON : COL_CARD_BG,
                           sel0 ? COL_OBSIDIAN : COL_CRIMSON);
        if (sel0) {
          draw_diamond(ctx, (int16_t)(act_btn.origin.x + 10), (int16_t)(act_btn.origin.y + 13),
                       3, 4, COL_CARD_BG, COL_CARD_BG, 1);
        }
        graphics_context_set_text_color(ctx, sel0 ? COL_CARD_BG : COL_CRIMSON);
        graphics_draw_text(ctx, btn0_label, fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                           GRect(act_btn.origin.x + 14, act_btn.origin.y + 2, act_btn.size.w - 18, 22),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
      }
      GRect done_btn = GRect(sheet_x + 6, sheet_top + 116, sheet_w - 12, 27);
      if (sheet_bot >= done_btn.origin.y + done_btn.size.h) {
        bool sel1 = (s_detail_btn_sel == 1);
        draw_oblivion_rect(ctx, done_btn, 4,
                           sel1 ? COL_OBSIDIAN : COL_CARD_BG,
                           sel1 ? COL_BRONZE : COL_OBSIDIAN);
        if (sel1) {
          draw_diamond(ctx, (int16_t)(done_btn.origin.x + 10), (int16_t)(done_btn.origin.y + 13),
                       3, 4, COL_CARD_BG, COL_CARD_BG, 1);
        }
        graphics_context_set_text_color(ctx, sel1 ? COL_CARD_BG : COL_OBSIDIAN);
        graphics_draw_text(ctx, btn1_label, fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                           GRect(done_btn.origin.x + 14, done_btn.origin.y + 2, done_btn.size.w - 18, 22),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
      }
      GRect abn_btn = GRect(sheet_x + 6, sheet_top + 147, sheet_w - 12, 27);
      if (sheet_bot >= abn_btn.origin.y + abn_btn.size.h) {
        bool sel2 = (s_detail_btn_sel == 2);
        draw_oblivion_rect(ctx, abn_btn, 4,
                           sel2 ? COL_CRIMSON : COL_CARD_BG,
                           sel2 ? COL_OBSIDIAN : COL_CRIMSON);
        if (sel2) {
          draw_diamond(ctx, (int16_t)(abn_btn.origin.x + 10), (int16_t)(abn_btn.origin.y + 13),
                       3, 4, COL_CARD_BG, COL_CARD_BG, 1);
        }
        graphics_context_set_text_color(ctx, sel2 ? COL_CARD_BG : COL_CRIMSON);
        graphics_draw_text(ctx, "Abandon Quest", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                           GRect(abn_btn.origin.x + 14, abn_btn.origin.y + 2, abn_btn.size.w - 18, 22),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
      }
    }
  }

  // Top & bottom crimson/bronze scroll rollers (always crisp on top of sheet edges)
  if (scroll_x < EMERY_W) {
    draw_scroll_roller(ctx, scroll_x, scroll_top_y, roller_w);
    draw_scroll_roller(ctx, scroll_x, (int16_t)(scroll_top_y + cur_h - 8), roller_w);
  }

  // Crimson top header band panning in with the Quest Info page (pushes offscreen on scroll)
  if (hy + hh > 0 && page_x < EMERY_W) {
    graphics_context_set_fill_color(ctx, COL_CRIMSON);
    graphics_fill_rect(ctx, GRect(page_x, hy, EMERY_W - page_x, hh), 0, GCornerNone);

    if (q && page_x < 40) {
      draw_hero_icon_animated(ctx, (int16_t)(page_x + 32), (int16_t)(hy + hh / 2), q, s_hero_tick);
      if (is_act) {
        graphics_context_set_text_color(ctx, COL_CARD_BG);
        graphics_draw_text(ctx, "Active Quest", fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                           GRect(page_x + 60, hy + 14, EMERY_W - 70, 30),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
      } else {
        graphics_context_set_text_color(ctx, COL_SLATE_LT);
        graphics_draw_text(ctx, "QUEST", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                           GRect(page_x + 60, hy + 11, EMERY_W - 70, 16),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
        graphics_context_set_text_color(ctx, COL_CARD_BG);
        graphics_draw_text(ctx, q->due[0] ? q->due : "Today", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                           GRect(page_x + 60, hy + 27, EMERY_W - 70, 24),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
      }
    }
  }

  // Crisp, playful horizontal Swoosh wind-streaks straddling the seam mid-pan
  if (swoosh_e > 10 && swoosh_e < 92) {
    static const int16_t k_sy[4] = { 32, 92, 148, 196 };
    static const int16_t k_sl[4] = { 34, 44, 28, 38 };
    for (int i = 0; i < 4; i++) {
      int16_t len = k_sl[i];
      int16_t sx = (int16_t)(page_x - len / 2 + ((i & 1) ? -6 : 6));
      GColor col = (i & 1) ? COL_CARD_BG : COL_CRIMSON;
      graphics_context_set_fill_color(ctx, col);
      graphics_fill_rect(ctx, GRect(sx, k_sy[i], len, 2), 0, GCornerNone);
      graphics_context_set_stroke_color(ctx, COL_OBSIDIAN);
      graphics_context_set_stroke_width(ctx, 1);
      graphics_draw_line(ctx, GPoint(sx + 4, k_sy[i] + 2), GPoint(sx + len - 6, k_sy[i] + 2));
    }
  }
}

static void draw_overlay(Layer *layer, GContext *ctx) {
  const ClairvoyanceState *st = poi_store_get();

  if (s_mode == ModeChestAnim) {
    draw_chest_overlay(ctx);
    return;
  }

  if (s_mode == ModeActivateAnim) {
    if (s_act_tick < 17) {
      // Beat 1: Obelisk diamond morphs into Active Quest arrow on crisp parchment
      compass_ui_fill_parchment(ctx, GRect(0, 0, EMERY_W, EMERY_H));
      const int16_t cx = EMERY_W / 2;
      const int16_t cy = EMERY_H / 2 - 8;
      if (s_act_tick < 6) {
        int16_t shrink = (int16_t)((s_act_tick * 100) / 6);
        int16_t rx = lerp16(14, 3, shrink);
        int16_t ry = lerp16(22, 4, shrink);
        draw_diamond(ctx, cx, cy, rx, ry, COL_CRIMSON, COL_OBSIDIAN, 2);
        if (s_act_tick < 4) {
          draw_diamond(ctx, cx, cy, (int16_t)(rx / 2), (int16_t)(ry / 3), GColorWhite, COL_OBSIDIAN, 1);
        }
      } else {
        int16_t p = (int16_t)(((s_act_tick - 6) * 100) / 10);
        int16_t e = ease_out_pct(p);
        int16_t h = lerp16(10, 44, e);
        if (s_act_tick >= 12 && s_act_tick <= 14) h = 48; // spring overshoot
        draw_skyrim_marker(ctx, cx, cy, h, GColorWhite, COL_CRIMSON);
        // 4 micro-sparkles popping outward
        int16_t sp = (int16_t)((s_act_tick - 6) * 3 + 12);
        graphics_context_set_stroke_color(ctx, COL_CRIMSON);
        graphics_context_set_stroke_width(ctx, 2);
        graphics_draw_line(ctx, GPoint(cx - sp, cy - sp), GPoint(cx - sp - 5, cy - sp - 5));
        graphics_draw_line(ctx, GPoint(cx + sp, cy - sp), GPoint(cx + sp + 5, cy - sp - 5));
        graphics_draw_line(ctx, GPoint(cx - sp, cy + sp), GPoint(cx - sp - 5, cy + sp + 5));
        graphics_draw_line(ctx, GPoint(cx + sp, cy + sp), GPoint(cx + sp + 5, cy + sp + 5));
      }
      graphics_context_set_text_color(ctx, COL_CRIMSON);
      graphics_draw_text(ctx, "ACTIVE QUEST", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                         GRect(12, cy + 36, EMERY_W - 24, 24),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    } else if (s_act_tick < 29) {
      // Beat 2: Minimize window upward onto list scrolled to top
      draw_list_view(layer, ctx);
      int16_t p = (int16_t)(((s_act_tick - 17) * 100) / 12);
      int16_t e = ease_out_pct(p);
      int16_t box_w = lerp16(EMERY_W - 12, 24, e);
      int16_t box_h = lerp16(EMERY_H - 12, 16, e);
      int16_t box_x = (int16_t)((EMERY_W - box_w) / 2);
      int16_t box_y = (int16_t)(lerp16(6, (EMERY_H / 2) - 8, e));
      draw_oblivion_rect(ctx, GRect(box_x, box_y, box_w, box_h), 4, COL_CARD_BG, COL_CRIMSON);
      if (box_w > 50) {
        draw_skyrim_marker(ctx, EMERY_W / 2, (int16_t)(box_y + box_h / 2), 24, GColorWhite, COL_CRIMSON);
      }
    } else {
      // Beat 3: Active Quest arrow flies to compass destination (or Active Quest rail icon)
      draw_list_view(layer, ctx);
      int16_t tx = (int16_t)(RAIL_X - 4);
      int16_t ty = (int16_t)(HEADER_TOTAL + 34);
      int16_t cx_dest = 0, cy_dest = 0;
      if (compass_ui_get_dest_screen_pos(&cx_dest, &cy_dest)) {
        tx = cx_dest;
        ty = cy_dest;
      }
      int16_t p = (int16_t)(((s_act_tick - 29) * 100) / 17);
      if (p > 100) p = 100;
      int16_t e = ease_out_pct(p);
      int16_t fx = lerp16(EMERY_W / 2, tx, e);
      int16_t fy = lerp16(EMERY_H / 2, ty, e);
      int16_t mh = lerp16(36, 18, e);
      draw_skyrim_marker(ctx, fx, fy, mh, GColorWhite, COL_CRIMSON);
      if (s_act_tick >= 42) {
        int16_t r = (int16_t)(8 + (s_act_tick - 42) * 3);
        draw_diamond(ctx, tx, ty, r, r, GColorClear, COL_CRIMSON, 1);
      }
    }
    return;
  }

  compass_ui_fill_parchment(ctx, GRect(0, 0, EMERY_W, EMERY_H));

  if (s_mode == ModeOracleDetail && s_oracle_sel < st->oracle_count) {
    const OracleSuggestion *o = &st->oracle[s_oracle_sel];
    graphics_context_set_fill_color(ctx, COL_CRIMSON);
    graphics_fill_rect(ctx, GRect(0, 0, EMERY_W, 30), 0, GCornerNone);
    graphics_context_set_text_color(ctx, COL_CARD_BG);
    graphics_draw_text(ctx, "OBELISK QUEST", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(10, 6, EMERY_W - 20, 18),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

    draw_oblivion_rect(ctx, GRect(10, 38, EMERY_W - 20, 110), 5, COL_CARD_BG, COL_BRONZE);
    graphics_context_set_text_color(ctx, COL_OBSIDIAN);
    graphics_draw_text(ctx, o->title, fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                       GRect(16, 42, EMERY_W - 32, 48),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
    graphics_context_set_text_color(ctx, COL_CRIMSON_LT);
    graphics_draw_text(ctx, o->due[0] ? o->due : "Soon", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(16, 90, EMERY_W - 32, 22),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
    graphics_context_set_text_color(ctx, COL_SLATE);
    graphics_draw_text(ctx, o->loc[0] ? o->loc : "Home", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(16, 112, EMERY_W - 32, 18),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
    char o_meta[32];
    snprintf(o_meta, sizeof(o_meta), "+%u XP  ·  P%u",
             (unsigned)(100 * o->importance * o->importance), (unsigned)o->importance);
    graphics_draw_text(ctx, o_meta, fonts_get_system_font(FONT_KEY_GOTHIC_14),
                       GRect(16, 128, EMERY_W - 32, 16),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

    bool sel0 = (s_oracle_btn_sel == 0);
    draw_oblivion_rect(ctx, GRect(10, 156, EMERY_W - 20, 30), 4,
                       sel0 ? COL_CRIMSON : COL_CARD_BG,
                       sel0 ? COL_OBSIDIAN : COL_CRIMSON);
    graphics_context_set_text_color(ctx, sel0 ? COL_CARD_BG : COL_CRIMSON);
    graphics_draw_text(ctx, "Accept Quest", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(10, 159, EMERY_W - 20, 22),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

    bool sel1 = (s_oracle_btn_sel == 1);
    draw_oblivion_rect(ctx, GRect(10, 190, EMERY_W - 20, 30), 4,
                       sel1 ? COL_OBSIDIAN : COL_CARD_BG,
                       sel1 ? COL_BRONZE : COL_OBSIDIAN);
    graphics_context_set_text_color(ctx, sel1 ? COL_CARD_BG : COL_OBSIDIAN);
    graphics_draw_text(ctx, "Dismiss", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(10, 193, EMERY_W - 20, 22),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    return;
  }

  if (s_mode == ModeOracle) {
    graphics_context_set_fill_color(ctx, COL_CRIMSON);
    graphics_fill_rect(ctx, GRect(0, 0, EMERY_W, 30), 0, GCornerNone);
    graphics_context_set_text_color(ctx, COL_CARD_BG);
    graphics_draw_text(ctx, "OBELISK QUESTS", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(10, 6, EMERY_W - 20, 18),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    if (st->oracle_count == 0 && st->oracle_done) {
      draw_oblivion_rect(ctx, GRect(16, 52, EMERY_W - 32, 146), 6, COL_CARD_BG, COL_BRONZE);
      draw_diamond(ctx, EMERY_W / 2, 86, 10, 15, COL_CRIMSON, COL_OBSIDIAN, 2);
      graphics_context_set_text_color(ctx, COL_OBSIDIAN);
      graphics_draw_text(ctx, st->oracle_empty_msg[0] ? st->oracle_empty_msg : "No new quests found",
                         fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                         GRect(22, 112, EMERY_W - 44, 48),
                         GTextOverflowModeWordWrap, GTextAlignmentCenter, NULL);
      graphics_context_set_text_color(ctx, COL_SLATE);
      graphics_draw_text(ctx, "BACK to return",
                         fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                         GRect(22, 166, EMERY_W - 44, 20),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    } else if (st->oracle_count == 0) {
      // Floating crimson Obelisk diamond with blinking eye-diamond, pulse ring & orbiting runes
      draw_oblivion_rect(ctx, GRect(16, 44, EMERY_W - 32, 166), 6, COL_CARD_BG, COL_BRONZE);

      const int16_t cx = EMERY_W / 2;
      int32_t ang_bob = (TRIG_MAX_ANGLE * s_oracle_anim_tick) / 60;
      int16_t bob = (int16_t)((sin_lookup(ang_bob) * 4) / TRIG_MAX_RATIO);
      int16_t cy = (int16_t)(104 + bob);

      // Expanding crisp geometric pulse ring behind diamond
      int16_t pulse_p = (int16_t)(s_oracle_anim_tick % 30);
      int16_t prx = (int16_t)(16 + (pulse_p * 18) / 30);
      int16_t pry = (int16_t)(22 + (pulse_p * 14) / 30);
      draw_diamond(ctx, cx, 104, prx, pry, GColorClear,
                   (pulse_p < 18) ? COL_BRONZE : COL_SLATE_LT, 1);

      // 4 orbiting rune-dots on a slanted ellipse around the diamond
      for (int i = 0; i < 4; i++) {
        int32_t a = (TRIG_MAX_ANGLE * ((s_oracle_anim_tick + i * 15) % 60)) / 60;
        int16_t rx = (int16_t)(cx + (cos_lookup(a) * 38) / TRIG_MAX_RATIO);
        int16_t ry = (int16_t)(104 + (sin_lookup(a) * 16) / TRIG_MAX_RATIO);
        bool front = (sin_lookup(a) >= 0);
        graphics_context_set_fill_color(ctx, (i & 1) ? COL_BRONZE : COL_CRIMSON);
        graphics_fill_circle(ctx, GPoint(rx, ry), front ? 3 : 2);
      }

      // Bobbing crimson Obelisk diamond with blinking inner eye-diamond
      draw_diamond(ctx, cx, cy, 13, 21, COL_CRIMSON, COL_OBSIDIAN, 2);
      int16_t eye_step = (int16_t)((s_oracle_anim_tick / 5) % 6);
      int16_t eye_ry = (eye_step == 5) ? 2 : 7;
      draw_diamond(ctx, cx, cy, 6, eye_ry, COL_CARD_BG, COL_OBSIDIAN, 1);
      if (eye_ry > 2) {
        graphics_context_set_fill_color(ctx, COL_OBSIDIAN);
        graphics_fill_circle(ctx, GPoint(cx, cy), 2);
      }

      // Staggered micro-pop corner sparkles (RxDev crisp line art)
      uint8_t sp = (uint8_t)(s_oracle_anim_tick % 16);
      graphics_context_set_stroke_color(ctx, (sp < 8) ? COL_CRIMSON : COL_BRONZE);
      graphics_context_set_stroke_width(ctx, 1);
      if (sp < 10) {
        int16_t r0 = (int16_t)(2 + (sp / 3));
        graphics_draw_line(ctx, GPoint(cx - 28 - r0, cy - 22), GPoint(cx - 28 + r0, cy - 22));
        graphics_draw_line(ctx, GPoint(cx - 28, cy - 22 - r0), GPoint(cx - 28, cy - 22 + r0));
      }
      if (sp >= 6) {
        int16_t r1 = (int16_t)(2 + ((sp - 6) / 3));
        graphics_draw_line(ctx, GPoint(cx + 28 - r1, cy - 18), GPoint(cx + 28 + r1, cy - 18));
        graphics_draw_line(ctx, GPoint(cx + 28, cy - 18 - r1), GPoint(cx + 28, cy - 18 + r1));
      }

      static const char *k_dots[4] = {
        "Consulting Obelisk",
        "Consulting Obelisk.",
        "Consulting Obelisk..",
        "Consulting Obelisk..."
      };
      graphics_context_set_text_color(ctx, COL_OBSIDIAN);
      graphics_draw_text(ctx, k_dots[(s_oracle_anim_tick / 10) & 3],
                         fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                         GRect(18, 152, EMERY_W - 36, 24),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
      graphics_context_set_text_color(ctx, COL_SLATE);
      graphics_draw_text(ctx, "Reading omens...",
                         fonts_get_system_font(FONT_KEY_GOTHIC_14),
                         GRect(18, 176, EMERY_W - 36, 18),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    } else {
      for (uint8_t i = 0; i < st->oracle_count && i < 3; i++) {
        int16_t ry = (int16_t)(38 + i * 60);
        bool sel = (i == s_oracle_sel);
        draw_oblivion_rect(ctx, GRect(8, ry, EMERY_W - 16, 54), 5,
                           sel ? COL_CRIMSON : COL_CARD_BG,
                           sel ? COL_OBSIDIAN : COL_SLATE_LT);
        graphics_context_set_text_color(ctx, sel ? COL_CARD_BG : COL_OBSIDIAN);
        graphics_draw_text(ctx, st->oracle[i].title, fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                           GRect(16, ry + 5, EMERY_W - 32, 24),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
        graphics_context_set_text_color(ctx, sel ? COL_SLATE_LT : COL_SLATE);
        graphics_draw_text(ctx, st->oracle[i].loc, fonts_get_system_font(FONT_KEY_GOTHIC_14),
                           GRect(16, ry + 30, EMERY_W - 32, 18),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
      }
    }
    return;
  }

  if (s_mode == ModeConfirmDest) {
    graphics_context_set_fill_color(ctx, COL_CRIMSON);
    graphics_fill_rect(ctx, GRect(0, 0, EMERY_W, 34), 0, GCornerNone);
    graphics_context_set_text_color(ctx, COL_CARD_BG);
    graphics_draw_text(ctx, "SET DESTINATION?", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(10, 8, EMERY_W - 20, 18),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

    const char *dest_name = (s_pending_dest_poi_idx >= 0 && s_pending_dest_poi_idx < st->poi_count)
        ? st->pois[s_pending_dest_poi_idx].name
        : "Location";
    draw_oblivion_rect(ctx, GRect(10, 48, EMERY_W - 20, 96), 5, COL_CARD_BG, COL_BRONZE);
    graphics_context_set_text_color(ctx, COL_OBSIDIAN);
    graphics_draw_text(ctx, dest_name, fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                       GRect(16, 62, EMERY_W - 32, 68),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

    GRect cancel_btn = GRect(10, 162, 86, 40);
    GRect yes_btn = GRect(104, 162, 86, 40);
    draw_oblivion_rect(ctx, cancel_btn, 4, COL_CARD_BG, COL_OBSIDIAN);
    draw_oblivion_rect(ctx, yes_btn, 4, COL_CRIMSON, COL_OBSIDIAN);
    graphics_context_set_text_color(ctx, COL_OBSIDIAN);
    graphics_draw_text(ctx, "Cancel", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(cancel_btn.origin.x, cancel_btn.origin.y + 8, cancel_btn.size.w, 24),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    graphics_context_set_text_color(ctx, COL_CARD_BG);
    graphics_draw_text(ctx, "Yes", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(yes_btn.origin.x, yes_btn.origin.y + 8, yes_btn.size.w, 24),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    return;
  }

  if (s_mode == ModeVoicePreview) {
    graphics_context_set_fill_color(ctx, COL_CRIMSON);
    graphics_fill_rect(ctx, GRect(0, 0, EMERY_W, 30), 0, GCornerNone);
    graphics_context_set_text_color(ctx, COL_CARD_BG);
    graphics_draw_text(ctx, st->has_voice_preview ? "ADD VOICE QUEST?" : "VOICE QUEST",
                       fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(10, 6, EMERY_W - 20, 18),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

    if (st->voice_failed) {
      draw_oblivion_rect(ctx, GRect(16, 52, EMERY_W - 32, 146), 6, COL_CARD_BG, COL_BRONZE);
      draw_diamond(ctx, EMERY_W / 2, 86, 10, 15, COL_CRIMSON, COL_OBSIDIAN, 2);
      graphics_context_set_text_color(ctx, COL_OBSIDIAN);
      graphics_draw_text(ctx, st->voice_err_msg[0] ? st->voice_err_msg : "Voice quest failed",
                         fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                         GRect(22, 112, EMERY_W - 44, 48),
                         GTextOverflowModeWordWrap, GTextAlignmentCenter, NULL);
      graphics_context_set_text_color(ctx, COL_SLATE);
      graphics_draw_text(ctx, "BACK to return",
                         fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                         GRect(22, 166, EMERY_W - 44, 20),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
      return;
    }

    if (!st->has_voice_preview) {
      draw_oblivion_rect(ctx, GRect(16, 44, EMERY_W - 32, 166), 6, COL_CARD_BG, COL_BRONZE);
      const int16_t cx = EMERY_W / 2;
      int32_t ang_bob = (TRIG_MAX_ANGLE * s_oracle_anim_tick) / 60;
      int16_t bob = (int16_t)((sin_lookup(ang_bob) * 4) / TRIG_MAX_RATIO);
      int16_t cy = (int16_t)(104 + bob);
      int16_t pulse_p = (int16_t)(s_oracle_anim_tick % 30);
      draw_diamond(ctx, cx, 104, (int16_t)(16 + (pulse_p * 18) / 30),
                   (int16_t)(22 + (pulse_p * 14) / 30), GColorClear,
                   (pulse_p < 18) ? COL_BRONZE : COL_SLATE_LT, 1);
      draw_diamond(ctx, cx, cy, 13, 21, COL_CRIMSON, COL_OBSIDIAN, 2);
      draw_diamond(ctx, cx, cy, 6, 7, COL_CARD_BG, COL_OBSIDIAN, 1);
      graphics_context_set_fill_color(ctx, COL_OBSIDIAN);
      graphics_fill_circle(ctx, GPoint(cx, cy), 2);
      static const char *k_dots[4] = {
        "Creating Quest",
        "Creating Quest.",
        "Creating Quest..",
        "Creating Quest..."
      };
      graphics_context_set_text_color(ctx, COL_OBSIDIAN);
      graphics_draw_text(ctx, k_dots[(s_oracle_anim_tick / 10) & 3],
                         fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                         GRect(18, 152, EMERY_W - 36, 24),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
      graphics_context_set_text_color(ctx, COL_SLATE);
      graphics_draw_text(ctx, "Sending to Obelisk...",
                         fonts_get_system_font(FONT_KEY_GOTHIC_14),
                         GRect(18, 176, EMERY_W - 36, 18),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
      return;
    }

    draw_oblivion_rect(ctx, GRect(10, 38, EMERY_W - 20, 110), 5, COL_CARD_BG, COL_BRONZE);
    graphics_context_set_text_color(ctx, COL_OBSIDIAN);
    graphics_draw_text(ctx, st->voice_preview.title, fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                       GRect(16, 42, EMERY_W - 32, 48),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
    graphics_context_set_text_color(ctx, COL_CRIMSON_LT);
    graphics_draw_text(ctx, st->voice_preview.due, fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(16, 90, EMERY_W - 32, 22),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
    graphics_context_set_text_color(ctx, COL_SLATE);
    graphics_draw_text(ctx, st->voice_preview.loc, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(16, 112, EMERY_W - 32, 18),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
    char vp_meta[32];
    snprintf(vp_meta, sizeof(vp_meta), "+%u XP  ·  P%u",
             (unsigned)(100 * st->voice_preview.importance * st->voice_preview.importance),
             (unsigned)st->voice_preview.importance);
    graphics_draw_text(ctx, vp_meta, fonts_get_system_font(FONT_KEY_GOTHIC_14),
                       GRect(16, 128, EMERY_W - 32, 16),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

    bool sel0 = (s_voice_btn_sel == 0);
    draw_oblivion_rect(ctx, GRect(10, 156, EMERY_W - 20, 30), 4,
                       sel0 ? COL_CRIMSON : COL_CARD_BG,
                       sel0 ? COL_OBSIDIAN : COL_CRIMSON);
    graphics_context_set_text_color(ctx, sel0 ? COL_CARD_BG : COL_CRIMSON);
    graphics_draw_text(ctx, "Approve", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(10, 159, EMERY_W - 20, 22),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

    bool sel1 = (s_voice_btn_sel == 1);
    draw_oblivion_rect(ctx, GRect(10, 190, EMERY_W - 20, 30), 4,
                       sel1 ? COL_OBSIDIAN : COL_CARD_BG,
                       sel1 ? COL_BRONZE : COL_OBSIDIAN);
    graphics_context_set_text_color(ctx, sel1 ? COL_CARD_BG : COL_OBSIDIAN);
    graphics_draw_text(ctx, "Reject", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(10, 193, EMERY_W - 20, 22),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    return;
  }

  bool in_detail_anim = (s_mode == ModeDetail || s_mode == ModeConfirmOffLoc || s_leaving_detail || s_morph_t > 0);
  if (s_morph_t == 0) {
    draw_list_view(layer, ctx);
  } else if (in_detail_anim && s_morph_t < 45) {
    int16_t swoosh_p = (int16_t)((s_morph_t * 100) / 45);
    int16_t swoosh_e = ease_out_pct(swoosh_p);
    int16_t shift_px = lerp16(0, EMERY_W, swoosh_e);
    draw_list_view(layer, ctx);
    shift_framebuffer_left(ctx, shift_px);
  }
  if (s_mode == ModeDetail || s_mode == ModeConfirmOffLoc || s_morph_t > 0) {
    draw_detail_view(ctx, st);
  }
}

#ifdef PBL_MICROPHONE
static void dictation_cb(DictationSession *session, DictationSessionStatus status, char *transcription, void *ctx) {
  (void)session; (void)ctx;
  if (status == DictationSessionStatusSuccess && transcription && transcription[0]) {
    poi_store_clear_voice_preview();
    s_voice_btn_sel = 0;
    s_oracle_anim_tick = 0;
    s_wait_ticks = 0;
    s_mode = ModeVoicePreview;
    comm_send_voice_quest(transcription);
    kick_anim();
  }
}
#endif

static void trigger_voice_quest(void) {
#ifdef PBL_MICROPHONE
  if (!s_dictation) {
    s_dictation = dictation_session_create(sizeof(s_voice_buf), dictation_cb, NULL);
  }
  if (s_dictation) {
    dictation_session_start(s_dictation);
  }
#endif
}

static void complete_selected_quest(bool skip_check) {
  const ClairvoyanceState *st = poi_store_get();
  if (s_sel_idx < 0 || s_sel_idx >= st->quest_count) return;
  const ClairvoyanceQuest *q = &st->quests[s_sel_idx];
  if (!skip_check && (q->flags & QUEST_FLAG_HAS_LOC) && !(q->flags & QUEST_FLAG_AT_LOCATION)) {
    s_mode = ModeConfirmOffLoc;
    s_detail_target_sy = 0;
    kick_anim();
    return;
  }
  uint16_t gain = (q->flags & QUEST_FLAG_TEMP) ? 25 : (uint16_t)(100 * q->importance * q->importance);
  uint8_t imp = (q->flags & QUEST_FLAG_TEMP) ? 1 : q->importance;
  uint8_t cur_lvl = st->xp_level;
  comm_send_complete_quest((uint8_t)s_sel_idx);
  poi_store_remove_quest((uint8_t)s_sel_idx);
  if (st->quest_count == 0) {
    s_sel_idx = 0;
  } else if (s_sel_idx >= st->quest_count) {
    s_sel_idx = st->quest_count - 1;
  }
  s_morph_t = 0;
  s_leaving_detail = false;
  s_detail_scroll_y = 0;
  s_detail_target_sy = 0;
  update_scroll_target();
  quest_overlay_show_chest(gain, cur_lvl, false, imp);
}

static void open_detail_for_selected(void) {
  s_mode = ModeDetail;
  s_leaving_detail = false;
  s_hero_tick = 0;
  s_detail_scroll_y = 0;
  s_detail_target_sy = 0;
  s_detail_btn_sel = 0;
  kick_anim();
}

static void close_detail_animated(void) {
  s_leaving_detail = true;
  kick_anim();
}

static bool selected_quest_is_active(void) {
  const ClairvoyanceState *st = poi_store_get();
  if (s_sel_idx < 0 || s_sel_idx >= st->quest_count) return false;
  return (st->quests[s_sel_idx].flags & QUEST_FLAG_ACTIVE) != 0;
}

static void deactivate_selected_quest(void) {
  comm_send_set_active_quest(0xFF);
  poi_store_clear_active_quest();
  vibes_short_pulse();
  close_detail_animated();
}

static void start_activate_selected_quest(void) {
  uint8_t idx = (uint8_t)s_sel_idx;
  comm_send_set_active_quest(idx);
  poi_store_set_active_quest(idx);
  s_sel_idx = 0;
  s_target_scroll_y = 0;
  s_leaving_detail = false;
  s_morph_t = 0;
  s_detail_scroll_y = 0;
  s_detail_target_sy = 0;
  s_act_tick = 0;
  s_mode = ModeActivateAnim;
  vibes_short_pulse();
  kick_anim();
}

static void abandon_selected_quest(void) {
  const ClairvoyanceState *st = poi_store_get();
  if (s_sel_idx < 0 || s_sel_idx >= st->quest_count) return;
  comm_send_abandon_quest((uint8_t)s_sel_idx);
  poi_store_remove_quest((uint8_t)s_sel_idx);
  if (st->quest_count == 0) {
    s_sel_idx = 0;
  } else if (s_sel_idx >= st->quest_count) {
    s_sel_idx = st->quest_count - 1;
  }
  update_scroll_target();
  vibes_short_pulse();
  close_detail_animated();
}

static void oracle_decide_selected(bool accept) {
  ClairvoyanceState *st = poi_store_get();
  if (s_oracle_sel >= st->oracle_count) {
    s_mode = ModeList;
    if (s_layer) layer_mark_dirty(s_layer);
    return;
  }
  uint8_t orig_idx = st->oracle[s_oracle_sel].index;
  if (accept) {
    comm_send_accept_oracle(orig_idx);
  } else {
    comm_send_dismiss_oracle(orig_idx);
  }
  poi_store_remove_oracle_item(s_oracle_sel);
  vibes_short_pulse();
  if (st->oracle_count == 0) {
    s_oracle_sel = 0;
    s_mode = ModeList;
  } else {
    if (s_oracle_sel >= st->oracle_count) s_oracle_sel = (uint8_t)(st->oracle_count - 1);
    s_mode = ModeOracle;
  }
  if (s_layer) layer_mark_dirty(s_layer);
}

static void up_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  if (s_mode == ModeDetail || s_mode == ModeConfirmOffLoc) {
    if (s_mode == ModeDetail && s_detail_btn_sel > 0) {
      s_detail_btn_sel--;
      if (s_detail_btn_sel == 0) {
        s_detail_target_sy = 0;
      } else if (s_detail_btn_sel == 1 && s_detail_target_sy > 24) {
        s_detail_target_sy = 16;
      }
      kick_anim();
      return;
    }
    s_detail_target_sy = (int16_t)(s_detail_target_sy - 32);
    if (s_detail_target_sy < 0) s_detail_target_sy = 0;
    kick_anim();
    return;
  }
  if (s_mode == ModeOracleDetail) {
    s_oracle_btn_sel = 0;
    if (s_layer) layer_mark_dirty(s_layer);
    return;
  }
  if (s_mode == ModeOracle) {
    if (s_oracle_sel > 0) s_oracle_sel--;
    if (s_layer) layer_mark_dirty(s_layer);
    return;
  }
  if (s_mode == ModeVoicePreview) {
    s_voice_btn_sel = 0;
    if (s_layer) layer_mark_dirty(s_layer);
    return;
  }
  if (s_mode != ModeList) return;
  if (s_shutter_open) {
    s_shutter_sel = 0;
  } else if (s_sel_idx > 0) {
    // One-scroll buffer: reaching the top quest stays silent; next UP vibrates; UP after that opens shade.
    const ClairvoyanceState *st = poi_store_get();
    s_sel_idx--;
    s_bounce_step = 5;
    // Animate the time divider ONLY when actually crossing past it going UP (symmetric with DOWN)
    if (quest_has_divider_before(st, (uint8_t)(s_sel_idx + 1))) {
      maybe_trigger_inline_divider(s_sel_idx + 1);
    }
    s_top_bump_armed = false;
  } else if (s_scroll_y > 2 || s_target_scroll_y > 0) {
    s_target_scroll_y = 0;
    s_top_bump_armed = false;
  } else if (!s_top_bump_armed) {
    s_top_bump_armed = true;
    vibes_short_pulse();
  } else if (click_number_of_clicks_counted(r) <= 1) {
    s_shutter_open = true;
    s_shutter_sel = 0;
    s_top_bump_armed = false;
  }
  update_scroll_target();
  kick_anim();
}

static void down_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  const ClairvoyanceState *st = poi_store_get();
  if (s_mode == ModeDetail || s_mode == ModeConfirmOffLoc) {
    if (s_mode == ModeDetail && s_detail_btn_sel < 2) {
      s_detail_btn_sel++;
      if (s_detail_btn_sel == 2) {
        s_detail_target_sy = 42;
      }
      kick_anim();
      return;
    }
    s_detail_target_sy = (int16_t)(s_detail_target_sy + 32);
    if (s_detail_target_sy > DETAIL_MAX_SY) s_detail_target_sy = DETAIL_MAX_SY;
    kick_anim();
    return;
  }
  if (s_mode == ModeOracleDetail) {
    s_oracle_btn_sel = 1;
    if (s_layer) layer_mark_dirty(s_layer);
    return;
  }
  if (s_mode == ModeOracle) {
    if (s_oracle_sel + 1 < st->oracle_count) s_oracle_sel++;
    if (s_layer) layer_mark_dirty(s_layer);
    return;
  }
  if (s_mode == ModeVoicePreview) {
    s_voice_btn_sel = 1;
    if (s_layer) layer_mark_dirty(s_layer);
    return;
  }
  if (s_mode != ModeList) return;
  if (s_shutter_open) {
    if (s_shutter_sel == 0) {
      s_shutter_sel = 1;
    } else {
      s_shutter_open = false;
    }
  } else if (s_sel_idx + 1 < st->quest_count) {
    s_top_bump_armed = false;
    s_sel_idx++;
    s_bounce_step = 5;
    // Play inline day-divider animation ONCE when actually crossing onto the next day's quest
    if (quest_has_divider_before(st, (uint8_t)s_sel_idx)) {
      maybe_trigger_inline_divider(s_sel_idx);
    }
  }
  update_scroll_target();
  kick_anim();
}

static void select_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  if (s_mode == ModeChestAnim) {
    s_mode = ModeList;
    if (s_layer) layer_mark_dirty(s_layer);
    return;
  }
  if (s_mode == ModeConfirmDest) {
    if (s_pending_dest_poi_idx >= 0) {
      comm_send_set_dest((uint8_t)s_pending_dest_poi_idx);
      vibes_short_pulse();
    }
    s_pending_dest_poi_idx = -1;
    s_mode = ModeList;
    if (s_layer) layer_mark_dirty(s_layer);
    return;
  }
  if (s_mode == ModeConfirmOffLoc) {
    complete_selected_quest(true);
    return;
  }
  if (s_mode == ModeActivateAnim) {
    s_mode = ModeList;
    s_act_tick = 0;
    s_scroll_y = 0;
    s_target_scroll_y = 0;
    if (s_layer) layer_mark_dirty(s_layer);
    return;
  }
  if (s_mode == ModeDetail) {
    bool is_act = selected_quest_is_active();
    if (s_detail_btn_sel == 2) {
      abandon_selected_quest();
    } else if (is_act) {
      if (s_detail_btn_sel == 0) {
        complete_selected_quest(false);
      } else {
        deactivate_selected_quest();
      }
    } else {
      if (s_detail_btn_sel == 0) {
        start_activate_selected_quest();
      } else {
        complete_selected_quest(false);
      }
    }
    return;
  }
  if (s_mode == ModeOracleDetail) {
    oracle_decide_selected(s_oracle_btn_sel == 0);
    return;
  }
  if (s_mode == ModeOracle) {
    if (s_oracle_sel < poi_store_get()->oracle_count) {
      s_oracle_btn_sel = 0;
      s_mode = ModeOracleDetail;
      if (s_layer) layer_mark_dirty(s_layer);
    }
    return;
  }
  if (s_mode == ModeVoicePreview) {
    if (!poi_store_get()->has_voice_preview) return;
    if (s_voice_btn_sel == 0) {
      comm_send_confirm_voice_quest();
      vibes_short_pulse();
    }
    poi_store_clear_voice_preview();
    s_mode = ModeList;
    if (s_layer) layer_mark_dirty(s_layer);
    return;
  }
  if (s_shutter_open) {
    s_shutter_open = false;
    s_top_bump_armed = false;
    if (s_shutter_sel == 0) {
      poi_store_clear_oracle();
      s_oracle_sel = 0;
      s_oracle_anim_tick = 0;
      s_wait_ticks = 0;
      s_mode = ModeOracle;
      comm_send_consult_oracle();
    } else {
      trigger_voice_quest();
    }
    kick_anim();
    return;
  }
  if (s_sel_idx < poi_store_get()->quest_count) {
    open_detail_for_selected();
  }
}

static void select_long_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  if (s_mode == ModeDetail) {
    if (selected_quest_is_active()) {
      complete_selected_quest(false);
    } else {
      start_activate_selected_quest();
    }
  }
}

static void back_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  if (s_mode == ModeDetail || s_mode == ModeConfirmOffLoc) {
    close_detail_animated();
    return;
  }
  if (s_mode == ModeOracleDetail) {
    s_mode = ModeOracle;
    if (s_layer) layer_mark_dirty(s_layer);
    return;
  }
  if (s_mode == ModeVoicePreview) {
    poi_store_clear_voice_preview();
    s_mode = ModeList;
    if (s_layer) layer_mark_dirty(s_layer);
    return;
  }
  if (s_mode != ModeList) {
    s_mode = ModeList;
    if (s_layer) layer_mark_dirty(s_layer);
    return;
  }
  if (s_shutter_open) {
    s_shutter_open = false;
    kick_anim();
    return;
  }
  window_stack_pop(true);
}

static void click_config(void *ctx) {
  (void)ctx;
  window_single_repeating_click_subscribe(BUTTON_ID_UP, 140, up_click);
  window_single_repeating_click_subscribe(BUTTON_ID_DOWN, 140, down_click);
  window_single_click_subscribe(BUTTON_ID_SELECT, select_click);
  window_long_click_subscribe(BUTTON_ID_SELECT, 450, select_long_click, NULL);
  window_single_click_subscribe(BUTTON_ID_BACK, back_click);
}

#ifdef PBL_PLATFORM_EMERY
static void overlay_touch_handler(const TouchEvent *ev, void *ctx) {
  (void)ctx;
  if (!ev) return;
  if (ev->type == TouchEvent_Touchdown) {
    s_touch_active = true;
    s_touch_dragging = false;
    s_touch_inertia = false;
    s_touch_vel_y = 0;
    s_touch_started_shutter_open = (s_mode == ModeList && s_shutter_open);
    s_touch_started_at_home = (s_mode == ModeList && !s_shutter_open && s_scroll_y <= 2 && s_target_scroll_y == 0);
    s_touch_hit_top_this_gesture = false;
    s_touch_start_x = ev->x;
    s_touch_start_y = ev->y;
    s_touch_drag_origin_y = ev->y;
    s_touch_prev_x = ev->x;
    s_touch_prev_y = ev->y;
    s_touch_start_scroll = s_scroll_y;
    s_touch_in_compass = (!s_shutter_open && s_mode == ModeList && ev->y >= s_shutter_y &&
                          (ev->y + s_scroll_y - s_shutter_y) < COMPASS_H);
    if (s_touch_in_compass) {
      compass_ui_touch_pan_begin();
    }
  } else if (ev->type == TouchEvent_PositionUpdate && s_touch_active) {
    int16_t dx = (int16_t)(ev->x - s_touch_start_x);
    int16_t dy = (int16_t)(ev->y - s_touch_start_y);
    int16_t adx = (dx < 0) ? -dx : dx;
    int16_t ady = (dy < 0) ? -dy : dy;
    if (!s_touch_dragging && (adx > 5 || ady > 5)) {
      s_touch_dragging = true;
      s_touch_drag_origin_y = ev->y;
      s_touch_start_scroll = s_scroll_y;
      s_touch_prev_y = ev->y;
      s_touch_vel_y = 0;
    }
    int16_t step_y = (int16_t)(ev->y - s_touch_prev_y);
    s_touch_prev_y = ev->y;
    if (s_touch_dragging && s_mode == ModeList) {
      if (s_touch_started_shutter_open) {
        if (s_shutter_open) {
          int16_t sh = (int16_t)(SHUTTER_H + dy);
          if (sh < 0) sh = 0;
          if (sh > SHUTTER_H) sh = SHUTTER_H;
          s_shutter_y = sh;
          if (dy <= -16) {
            s_shutter_open = false;
            kick_anim();
          }
        }
      } else if (s_touch_started_at_home && s_touch_start_y <= 58 && dy > 16 && ady > adx && !s_touch_hit_top_this_gesture) {
        s_touch_in_compass = false;
        s_shutter_open = true;
        s_shutter_sel = 0;
        s_top_bump_armed = false;
        s_touch_vel_y = 0;
        kick_anim();
      } else if (s_touch_in_compass && adx >= ady) {
        int16_t step_x = (int16_t)(ev->x - s_touch_prev_x);
        s_touch_prev_x = ev->x;
        compass_ui_touch_pan_by(step_x);
      } else {
        int16_t drag_dy = (int16_t)(ev->y - s_touch_drag_origin_y);
        int16_t inst_v = (int16_t)(-step_y);
        int16_t blended = (int16_t)((s_touch_vel_y + inst_v * 2) / 3);
        if (blended > 28) blended = 28;
        if (blended < -28) blended = -28;
        s_touch_vel_y = blended;

        int16_t next = (int16_t)(s_touch_start_scroll - drag_dy);
        if (next <= 0) {
          if (s_touch_started_at_home && !s_touch_hit_top_this_gesture && next < -16) {
            // Fresh swipe down from top opens the shade
            s_shutter_open = true;
            s_shutter_sel = 0;
            s_top_bump_armed = false;
            s_touch_vel_y = 0;
            kick_anim();
          } else {
            // Scrolling up into top stops & vibrates; user must lift and swipe from top to open shade
            if (!s_touch_hit_top_this_gesture && s_touch_start_scroll > 2) {
              s_touch_hit_top_this_gesture = true;
              s_top_bump_armed = true;
              vibes_short_pulse();
            }
            s_sel_idx = 0;
            s_touch_vel_y = 0;
          }
          next = 0;
        } else if (next > 2) {
          s_top_bump_armed = false;
        }
        int16_t ms = max_scroll_px();
        if (next > ms) {
          next = ms;
          s_touch_vel_y = 0;
        }
        if (next != s_scroll_y) {
          s_scroll_y = next;
          s_target_scroll_y = next;
          if (s_layer) layer_mark_dirty(s_layer);
        }
      }
      if (s_touch_started_shutter_open || s_shutter_open) {
        if (s_layer) layer_mark_dirty(s_layer);
      }
    } else if (s_touch_dragging && (s_mode == ModeDetail || s_mode == ModeConfirmOffLoc)) {
      int16_t next = (int16_t)(s_detail_scroll_y - step_y);
      if (next < 0) next = 0;
      if (next > DETAIL_MAX_SY) next = DETAIL_MAX_SY;
      if (next != s_detail_scroll_y) {
        s_detail_scroll_y = next;
        s_detail_target_sy = next;
        if (s_layer) layer_mark_dirty(s_layer);
      }
    }
  } else if (ev->type == TouchEvent_Liftoff) {
    bool tap = s_touch_active && !s_touch_dragging;
    bool was_compass = s_touch_in_compass;
    bool was_shutter_drag = s_touch_started_shutter_open;
    bool was_hit_top = s_touch_hit_top_this_gesture;
    s_touch_active = false;
    s_touch_dragging = false;
    s_touch_in_compass = false;
    s_touch_started_at_home = false;
    s_touch_hit_top_this_gesture = false;
    s_touch_started_shutter_open = false;
    if (was_compass) {
      compass_ui_touch_pan_end();
    }
    if (!tap) {
      if (was_shutter_drag) {
        if (s_shutter_y < SHUTTER_H - 12) {
          s_shutter_open = false;
        }
        s_touch_vel_y = 0;
        kick_anim();
      } else if (s_mode == ModeList && !s_shutter_open && !was_compass && !was_hit_top &&
                 (s_touch_vel_y >= 2 || s_touch_vel_y <= -2)) {
        s_touch_inertia = true;
        kick_anim();
      } else {
        s_touch_vel_y = 0;
      }
      return;
    }

    if (s_mode == ModeChestAnim) {
      s_mode = ModeList;
    } else if (s_mode == ModeConfirmDest) {
      if (ev->x >= EMERY_W / 2 && s_pending_dest_poi_idx >= 0) {
        comm_send_set_dest((uint8_t)s_pending_dest_poi_idx);
        vibes_short_pulse();
      }
      s_pending_dest_poi_idx = -1;
      s_mode = ModeList;
    } else if (s_mode == ModeConfirmOffLoc) {
      int16_t sheet_top = (int16_t)(DETAIL_HDR_H - s_detail_scroll_y + 11);
      int16_t box_top = (int16_t)(sheet_top + 96);
      int16_t box_bot = (int16_t)(box_top + 38);
      if (ev->y >= box_top && ev->y <= box_bot) {
        complete_selected_quest(true);
      } else {
        s_mode = ModeDetail;
      }
    } else if (s_mode == ModeVoicePreview && poi_store_get()->has_voice_preview) {
      if (ev->y >= 156 && ev->y <= 186) {
        comm_send_confirm_voice_quest();
        vibes_short_pulse();
        poi_store_clear_voice_preview();
        s_mode = ModeList;
      } else if (ev->y >= 190 && ev->y <= 220) {
        poi_store_clear_voice_preview();
        s_mode = ModeList;
      }
    } else if (s_mode == ModeOracleDetail) {
      if (ev->y >= 156 && ev->y <= 186) {
        oracle_decide_selected(true);
      } else if (ev->y >= 190 && ev->y <= 220) {
        oracle_decide_selected(false);
      }
    } else if (s_mode == ModeOracle && poi_store_get()->oracle_count > 0) {
      for (uint8_t i = 0; i < poi_store_get()->oracle_count && i < 3; i++) {
        int16_t ry = (int16_t)(38 + i * 60);
        if (ev->y >= ry && ev->y <= ry + 54) {
          s_oracle_sel = i;
          s_oracle_btn_sel = 0;
          s_mode = ModeOracleDetail;
          break;
        }
      }
    } else if (s_mode == ModeDetail) {
      int16_t sheet_top = (int16_t)(DETAIL_HDR_H - s_detail_scroll_y + 11);
      int16_t btn1_top = (int16_t)(sheet_top + 85);
      int16_t btn1_bot = (int16_t)(btn1_top + 27);
      int16_t btn2_top = (int16_t)(sheet_top + 116);
      int16_t btn2_bot = (int16_t)(btn2_top + 27);
      int16_t btn3_top = (int16_t)(sheet_top + 147);
      int16_t btn3_bot = (int16_t)(btn3_top + 27);
      bool is_act = selected_quest_is_active();
      if (ev->y >= btn1_top && ev->y <= btn1_bot) {
        if (is_act) {
          complete_selected_quest(false);
        } else {
          start_activate_selected_quest();
        }
      } else if (ev->y >= btn2_top && ev->y <= btn2_bot) {
        if (is_act) {
          deactivate_selected_quest();
        } else {
          complete_selected_quest(false);
        }
      } else if (ev->y >= btn3_top && ev->y <= btn3_bot) {
        abandon_selected_quest();
      }
    } else if (s_mode == ModeList && s_shutter_open) {
      if (ev->y <= s_shutter_y) {
        int16_t sy0 = (int16_t)(s_shutter_y - SHUTTER_H);
        s_shutter_open = false;
        if (ev->y < sy0 + 45) {
          poi_store_clear_oracle();
          s_oracle_sel = 0;
          s_oracle_anim_tick = 0;
          s_mode = ModeOracle;
          comm_send_consult_oracle();
        } else {
          trigger_voice_quest();
        }
      } else {
        s_shutter_open = false;
      }
      kick_anim();
    } else if (s_mode == ModeList && was_compass) {
      int16_t hit_idx = compass_ui_hit_test_poi(ev->x);
      if (hit_idx >= 0) {
        s_pending_dest_poi_idx = hit_idx;
        s_mode = ModeConfirmDest;
      } else {
        compass_ui_trigger_pause();
      }
    } else if (s_mode == ModeList) {
      const ClairvoyanceState *st = poi_store_get();
      int16_t abs_y = (int16_t)(ev->y + s_scroll_y - s_shutter_y);
      for (uint8_t i = 0; i < st->quest_count; i++) {
        int16_t qy = quest_row_y(st, i);
        if (abs_y >= qy && abs_y < qy + quest_row_height(st, i)) {
          s_sel_idx = (int)i;
          open_detail_for_selected();
          break;
        }
      }
    }
    if (s_layer) layer_mark_dirty(s_layer);
  }
}
#endif

static void win_load(Window *w) {
  Layer *root = window_get_root_layer(w);
  s_layer = layer_create(layer_get_bounds(root));
  layer_set_update_proc(s_layer, draw_overlay);
  layer_add_child(root, s_layer);
  compass_ui_init(s_layer);
  const ClairvoyanceState *st = poi_store_get();
  if (st->quest_count > 1 && (st->quests[0].flags & QUEST_FLAG_ACTIVE)) {
    s_inline_div_idx = 1;
    s_inline_div_tick = 1;
    kick_anim();
  }
#ifdef PBL_PLATFORM_EMERY
  touch_service_subscribe(overlay_touch_handler, NULL);
#endif
}

static void win_unload(Window *w) {
  (void)w;
  stop_timer();
#ifdef PBL_PLATFORM_EMERY
  touch_service_unsubscribe();
#endif
  compass_ui_deinit();
#ifdef PBL_MICROPHONE
  if (s_dictation) {
    dictation_session_destroy(s_dictation);
    s_dictation = NULL;
  }
#endif
  if (s_layer) { layer_destroy(s_layer); s_layer = NULL; }
  if (s_win) { window_destroy(s_win); s_win = NULL; }
}

void quest_overlay_init(void) {
  s_win = window_create();
  window_set_background_color(s_win, COL_PARCHMENT);
  window_set_click_config_provider(s_win, click_config);
  window_set_window_handlers(s_win, (WindowHandlers){ .load = win_load, .unload = win_unload });
  window_stack_push(s_win, false);
}

void quest_overlay_deinit(void) {
  stop_timer();
  if (s_win) window_stack_remove(s_win, false);
}

void quest_overlay_mark_dirty(void) {
  if (s_layer) layer_mark_dirty(s_layer);
}

void quest_overlay_show_chest(uint16_t xp_gain, uint8_t new_level, bool leveled_up, uint8_t importance) {
  s_chest_xp = xp_gain;
  s_chest_level = new_level;
  s_chest_imp = (importance >= 1 && importance <= 5) ? importance : 1;
  s_chest_level_up = leveled_up;
  s_chest_tick = 0;
  s_mode = ModeChestAnim;
  vibes_double_pulse();
  kick_anim();
}

void quest_overlay_show_oracle(void) {
  s_oracle_sel = 0;
  s_oracle_anim_tick = 0;
  s_wait_ticks = 0;
  s_mode = ModeOracle;
  kick_anim();
}

void quest_overlay_show_voice_preview(void) {
  s_voice_btn_sel = 0;
  s_wait_ticks = 0;
  s_mode = ModeVoicePreview;
  if (s_layer) layer_mark_dirty(s_layer);
}

void quest_overlay_on_send_failed(uint8_t msg_type) {
  if (msg_type == MSG_W2P_CONSULT_ORACLE && s_mode == ModeOracle && !poi_store_get()->oracle_done) {
    poi_store_set_oracle_empty("Phone not reachable");
    s_wait_ticks = 0;
    if (s_layer) layer_mark_dirty(s_layer);
  } else if (msg_type == MSG_W2P_VOICE_QUEST && s_mode == ModeVoicePreview && !poi_store_get()->has_voice_preview) {
    poi_store_set_voice_error("Phone not reachable");
    s_wait_ticks = 0;
    if (s_layer) layer_mark_dirty(s_layer);
  }
}

void quest_overlay_set_heading(int32_t heading_tenth, bool needs_calib) {
  compass_ui_set_heading(heading_tenth, needs_calib);
}
