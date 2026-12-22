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
#define COMPASS_H     76
#define XP_BAR_H      6
#define HEADER_TOTAL  (COMPASS_H + XP_BAR_H)
#define RAIL_W        34
#define RAIL_X        (EMERY_W - RAIL_W)
#define CONTENT_X     10
#define CONTENT_W     (RAIL_X - CONTENT_X - 8)
#define ROW_H         68
#define SHUTTER_H     48

typedef enum {
  ModeList = 0,
  ModeDetail,
  ModeConfirmOffLoc,
  ModeOracle,
  ModeVoicePreview,
  ModeChestAnim,
} OverlayMode;

static Window *s_win = NULL;
static Layer *s_layer = NULL;
static AppTimer *s_timer = NULL;

static OverlayMode s_mode = ModeList;
static int s_sel_idx = 0;
static bool s_shutter_open = false;
static int s_shutter_sel = 0; // 0 = Consult Oracle, 1 = Voice Quest
static int16_t s_scroll_y = 0;
static int16_t s_target_scroll_y = 0;
static int16_t s_rail_morph = 0; // 0 = list rail, 10 = detail top header band
static int8_t s_icon_bounce = 0; // springy overshoot on icons only!
static int16_t s_pan_deg = 0;
static int32_t s_heading_tenth = 0;

// Oracle & Voice preview state
static uint8_t s_oracle_sel = 0;
#ifdef PBL_MICROPHONE
static DictationSession *s_dictation = NULL;
static char s_voice_buf[96];
#endif

// 3-Tier Treasure Chest XP Animation
static uint16_t s_chest_xp = 0;
static uint8_t s_chest_level = 1;
static bool s_chest_level_up = false;
static uint8_t s_chest_tick = 0;

#if PBL_API_EXISTS(touch_service_subscribe)
static bool s_touch_active = false;
static bool s_touch_in_compass = false;
static bool s_touch_dragging = false;
static int16_t s_touch_start_x = 0;
static int16_t s_touch_start_y = 0;
static int16_t s_touch_start_scroll = 0;
static int16_t s_touch_prev_x = 0;
#endif

static void stop_timer(void) {
  if (s_timer) {
    app_timer_cancel(s_timer);
    s_timer = NULL;
  }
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

static void draw_skyrim_marker(GContext *ctx, int16_t cx, int16_t cy, int16_t h, GColor fill, GColor stroke) {
  int16_t top_ry = (int16_t)(h / 5);
  int16_t top_rx = (int16_t)(h / 7);
  if (top_ry < 2) top_ry = 2;
  if (top_rx < 2) top_rx = 2;
  draw_diamond(ctx, cx, (int16_t)(cy - h / 3), top_rx, top_ry, fill, stroke, 1);

  GPoint body[4] = {
    { (int16_t)(cx - h / 4), (int16_t)(cy - h / 6) },
    { cx, (int16_t)(cy - h / 12) },
    { (int16_t)(cx + h / 4), (int16_t)(cy - h / 6) },
    { cx, (int16_t)(cy + h / 2) },
  };
  GPathInfo info = { .num_points = 4, .points = body };
  GPath *p = gpath_create(&info);
  if (p) {
    graphics_context_set_fill_color(ctx, fill);
    gpath_draw_filled(ctx, p);
    graphics_context_set_stroke_color(ctx, stroke);
    graphics_context_set_stroke_width(ctx, 1);
    gpath_draw_outline(ctx, p);
    gpath_destroy(p);
  }
}

// Vector Morphing Importance 1-5 Diamond Icons (chunky line art, uniform strokes)
static void draw_importance_icon(GContext *ctx, int16_t cx, int16_t cy, uint8_t imp,
                                 GColor col, int8_t bounce_px) {
  uint8_t clamped = (imp >= 1 && imp <= 5) ? imp : 2;
  int16_t r = (int16_t)(5 + clamped + bounce_px);
  if (r < 4) r = 4;
  draw_diamond(ctx, cx, cy, (int16_t)(r * 8 / 10), r, GColorClear, col, (clamped >= 4) ? 2 : 1);
  if (clamped >= 2) {
    graphics_context_set_fill_color(ctx, col);
    graphics_fill_circle(ctx, GPoint(cx, cy), 2);
  }
  if (clamped >= 3) {
    draw_diamond(ctx, cx, cy, (int16_t)(r / 3), (int16_t)(r / 2), col, col, 1);
  }
  if (clamped >= 4) {
    graphics_context_set_stroke_color(ctx, col);
    graphics_context_set_stroke_width(ctx, 2);
    graphics_draw_line(ctx, GPoint(cx - r - 2, cy), GPoint(cx - r + 2, cy));
    graphics_draw_line(ctx, GPoint(cx + r - 2, cy), GPoint(cx + r + 2, cy));
  }
  if (clamped == 5) {
    graphics_draw_line(ctx, GPoint(cx, cy - r - 3), GPoint(cx, cy - r - 1));
    graphics_draw_line(ctx, GPoint(cx, cy + r + 1), GPoint(cx, cy + r + 3));
  }
}

static int16_t max_scroll_px(void) {
  const ClairvoyanceState *st = poi_store_get();
  int16_t total_h = (int16_t)(HEADER_TOTAL + st->quest_count * ROW_H + 12);
  int16_t m = (int16_t)(total_h - EMERY_H);
  return (m > 0) ? m : 0;
}

static void update_scroll_target(void) {
  if (s_shutter_open) {
    s_target_scroll_y = 0;
    return;
  }
  int16_t row_top = (int16_t)(HEADER_TOTAL + s_sel_idx * ROW_H);
  int16_t row_bot = (int16_t)(row_top + ROW_H);
  if (s_sel_idx == 0) {
    s_target_scroll_y = 0;
  } else if (row_top < s_target_scroll_y + 10) {
    s_target_scroll_y = (int16_t)(row_top - 10);
  } else if (row_bot > s_target_scroll_y + EMERY_H - 8) {
    s_target_scroll_y = (int16_t)(row_bot - EMERY_H + 8);
  }
  int16_t ms = max_scroll_px();
  if (s_target_scroll_y < 0) s_target_scroll_y = 0;
  if (s_target_scroll_y > ms) s_target_scroll_y = ms;
}

static void anim_cb(void *ctx) {
  (void)ctx;
  s_timer = NULL;
  bool keep = false;

  // Steep ease-out scroll (zero fades, pure Y slide)
  int16_t diff = (int16_t)(s_target_scroll_y - s_scroll_y);
  if (diff != 0) {
    int16_t step = (int16_t)(diff / 2);
    if (step == 0) step = (diff > 0) ? 1 : -1;
    s_scroll_y = (int16_t)(s_scroll_y + step);
    keep = true;
  }

  // Persistent accent anchor morph (rail <-> top header band)
  int16_t morph_target = (s_mode == ModeDetail || s_mode == ModeConfirmOffLoc) ? 10 : 0;
  if (s_rail_morph < morph_target) {
    s_rail_morph += 2;
    if (s_rail_morph > morph_target) s_rail_morph = morph_target;
    keep = true;
  } else if (s_rail_morph > morph_target) {
    s_rail_morph -= 2;
    if (s_rail_morph < morph_target) s_rail_morph = morph_target;
    keep = true;
  }

  // Springy overshoot on icons only
  if (s_icon_bounce > 0) {
    s_icon_bounce--;
    keep = true;
  }

  // 3-Tier Treasure Chest animation
  if (s_mode == ModeChestAnim) {
    s_chest_tick++;
    if (s_chest_tick >= 42) {
      s_mode = ModeList;
      s_chest_tick = 0;
    } else {
      keep = true;
    }
  }

  if (s_layer) layer_mark_dirty(s_layer);
  if (keep) {
    s_timer = app_timer_register(28, anim_cb, NULL);
  }
}

static void kick_anim(void) {
  if (!s_timer) {
    s_timer = app_timer_register(28, anim_cb, NULL);
  }
}

static void draw_compass_top(GContext *ctx, int16_t top_y) {
  const ClairvoyanceState *st = poi_store_get();
  if (top_y + COMPASS_H <= 0) return;

  graphics_context_set_fill_color(ctx, COL_PARCHMENT);
  graphics_fill_rect(ctx, GRect(0, top_y, EMERY_W, COMPASS_H), 0, GCornerNone);

  int32_t hdg = (s_heading_tenth / 10 + s_pan_deg) % 360;
  if (hdg < 0) hdg += 360;

  // Find focused POI within 18 deg
  int focused = -1;
  int best_d = 19;
  for (uint8_t i = 0; i < st->poi_count; i++) {
    int d = (int)st->pois[i].bearing_deg - (int)hdg;
    while (d > 180) d -= 360;
    while (d < -180) d += 360;
    int ad = d < 0 ? -d : d;
    if (ad < best_d) {
      best_d = ad;
      focused = (int)i;
    }
  }

  // Distance / degree readout above bar
  char top_buf[24];
  if (focused >= 0) {
    uint16_t m = st->pois[focused].dist_m;
    if (m >= 402) {
      int tenths = (int)((m * 10) / 1609);
      snprintf(top_buf, sizeof(top_buf), "%d.%d mi", tenths / 10, tenths % 10);
    } else {
      int ft = (int)(m * 328 / 100);
      snprintf(top_buf, sizeof(top_buf), "%d ft", ft);
    }
  } else {
    snprintf(top_buf, sizeof(top_buf), "%ld deg", (long)hdg);
  }
  graphics_context_set_text_color(ctx, COL_OBSIDIAN);
  graphics_draw_text(ctx, top_buf, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(8, top_y + 1, EMERY_W - 16, 15),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

  // Horizontal compass bar
  int16_t cy = (int16_t)(top_y + 42);
  graphics_context_set_stroke_color(ctx, COL_OBSIDIAN);
  graphics_context_set_stroke_width(ctx, 2);
  graphics_draw_line(ctx, GPoint(10, cy), GPoint(EMERY_W - 10, cy));
  graphics_draw_line(ctx, GPoint(EMERY_W / 2, cy - 8), GPoint(EMERY_W / 2, cy + 8));

  // Cardinals (N, E, S, W)
  static const int16_t c_deg[4] = { 0, 90, 180, 270 };
  static const char *c_lbl[4] = { "N", "E", "S", "W" };
  for (int i = 0; i < 4; i++) {
    int d = c_deg[i] - (int)hdg;
    while (d > 180) d -= 360;
    while (d < -180) d += 360;
    if (d >= -45 && d <= 45) {
      int16_t x = (int16_t)(EMERY_W / 2 + (d * 86) / 45);
      graphics_context_set_text_color(ctx, COL_OBSIDIAN);
      graphics_draw_text(ctx, c_lbl[i], fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                         GRect(x - 8, cy - 25, 16, 15),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    }
  }

  // POIs & active quest Skyrim marker
  for (uint8_t i = 0; i < st->poi_count && i < 16; i++) {
    const ClairvoyancePoi *p = &st->pois[i];
    int d = (int)p->bearing_deg - (int)hdg;
    while (d > 180) d -= 360;
    while (d < -180) d += 360;
    if (d < -45 || d > 45) continue;
    int16_t x = (int16_t)(EMERY_W / 2 + (d * 86) / 45);
    if (p->is_destination || p->icon_id == ICON_QUEST_MARKER) {
      draw_skyrim_marker(ctx, x, cy, 18, COL_CRIMSON, COL_OBSIDIAN);
    } else {
      graphics_context_set_fill_color(ctx, COL_SAGE);
      graphics_fill_circle(ctx, GPoint(x, cy), 4);
      graphics_context_set_stroke_color(ctx, COL_OBSIDIAN);
      graphics_context_set_stroke_width(ctx, 1);
      graphics_draw_circle(ctx, GPoint(x, cy), 4);
    }
  }

  // Focused POI name below compass bar
  const char *name_lbl = (focused >= 0) ? st->pois[focused].name : "Slide to pan compass";
  graphics_context_set_text_color(ctx, (focused >= 0) ? COL_CRIMSON : COL_OBSIDIAN);
  graphics_draw_text(ctx, name_lbl, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(8, top_y + 56, EMERY_W - 16, 16),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
}

static void draw_xp_bar(GContext *ctx, int16_t y) {
  const ClairvoyanceState *st = poi_store_get();
  if (y + XP_BAR_H <= 0 || y >= EMERY_H) return;
  graphics_context_set_fill_color(ctx, COL_OBSIDIAN);
  graphics_fill_rect(ctx, GRect(0, y, EMERY_W, XP_BAR_H), 0, GCornerNone);
  uint32_t next = st->xp_for_next > 0 ? st->xp_for_next : 500;
  int16_t fill_w = (int16_t)((uint32_t)st->xp_in_level * EMERY_W / next);
  if (fill_w > EMERY_W) fill_w = EMERY_W;
  graphics_context_set_fill_color(ctx, COL_SAGE);
  graphics_fill_rect(ctx, GRect(0, y + 1, fill_w, XP_BAR_H - 2), 0, GCornerNone);
}

static void draw_chest_overlay(GContext *ctx) {
  graphics_context_set_fill_color(ctx, COL_PARCHMENT);
  graphics_fill_rect(ctx, GRect(0, 0, EMERY_W, EMERY_H), 0, GCornerNone);

  // 3-tier chest sizing: Small (100-400 XP), Ornate (900 XP), Grand Magic (1600-2500 XP)
  int tier = (s_chest_xp >= 1600) ? 3 : (s_chest_xp >= 900) ? 2 : 1;
  int16_t cx = EMERY_W / 2;
  int16_t cy = 104;
  int16_t bw = (int16_t)(46 + tier * 16);
  int16_t bh = (int16_t)(28 + tier * 6);
  int16_t lid_open = (s_chest_tick > 8) ? (int16_t)((s_chest_tick - 8) * 2) : 0;
  if (lid_open > 26) lid_open = 26;

  // Anticipation dot -> crisp vector chest reveal
  if (s_chest_tick < 4) {
    graphics_context_set_fill_color(ctx, COL_CRIMSON);
    graphics_fill_circle(ctx, GPoint(cx, cy), (int16_t)(3 + s_chest_tick * 2));
    return;
  }

  // Magic rays & staggered micro-pops for tier 2 and 3
  if (s_chest_tick > 12) {
    graphics_context_set_stroke_color(ctx, tier == 3 ? COL_CRIMSON : COL_SAGE);
    graphics_context_set_stroke_width(ctx, 2);
    int16_t ray = (int16_t)(12 + ((s_chest_tick - 12) % 8) * 2);
    graphics_draw_line(ctx, GPoint(cx, cy - bh / 2 - lid_open), GPoint(cx, cy - bh / 2 - lid_open - ray));
    graphics_draw_line(ctx, GPoint(cx - 22, cy - bh / 2 - lid_open), GPoint(cx - 22 - ray / 2, cy - bh / 2 - lid_open - ray));
    graphics_draw_line(ctx, GPoint(cx + 22, cy - bh / 2 - lid_open), GPoint(cx + 22 + ray / 2, cy - bh / 2 - lid_open - ray));
    if (tier == 3) {
      draw_diamond(ctx, cx - 44, cy - 36 - (s_chest_tick % 6), 5, 7, COL_CRIMSON, COL_OBSIDIAN, 1);
      draw_diamond(ctx, cx + 44, cy - 32 - ((s_chest_tick + 3) % 6), 5, 7, COL_SAGE, COL_OBSIDIAN, 1);
      draw_diamond(ctx, cx, cy - 58, 7, 9, COL_CRIMSON, COL_OBSIDIAN, 1);
    }
  }

  // Chest base
  GRect base = GRect(cx - bw / 2, cy, bw, bh);
  graphics_context_set_fill_color(ctx, COL_CRIMSON);
  graphics_fill_rect(ctx, base, 3, GCornersBottom);
  graphics_context_set_stroke_color(ctx, COL_OBSIDIAN);
  graphics_context_set_stroke_width(ctx, 2);
  graphics_draw_round_rect(ctx, base, 3);
  // Clasp
  graphics_context_set_fill_color(ctx, COL_PARCHMENT);
  graphics_fill_rect(ctx, GRect(cx - 5, cy - 3, 10, 10), 2, GCornersAll);
  graphics_draw_round_rect(ctx, GRect(cx - 5, cy - 3, 10, 10), 2);

  // Opening lid (pure Y slide, zero fades)
  GRect lid = GRect(cx - bw / 2, cy - 16 - lid_open, bw, 16);
  graphics_context_set_fill_color(ctx, COL_CRIMSON);
  graphics_fill_rect(ctx, lid, 4, GCornersTop);
  graphics_draw_round_rect(ctx, lid, 4);

  // XP & Level text
  char xp_buf[24];
  snprintf(xp_buf, sizeof(xp_buf), "+%u XP", (unsigned)s_chest_xp);
  graphics_context_set_text_color(ctx, COL_OBSIDIAN);
  graphics_draw_text(ctx, xp_buf, fonts_get_system_font(FONT_KEY_GOTHIC_28_BOLD),
                     GRect(10, 158, EMERY_W - 20, 32),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

  if (s_chest_level_up) {
    char lvl_buf[24];
    snprintf(lvl_buf, sizeof(lvl_buf), "LEVEL UP! LVL %u", (unsigned)s_chest_level);
    graphics_context_set_text_color(ctx, COL_CRIMSON);
    graphics_draw_text(ctx, lvl_buf, fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(10, 192, EMERY_W - 20, 24),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
  }
}

static void draw_overlay(Layer *layer, GContext *ctx) {
  (void)layer;
  const ClairvoyanceState *st = poi_store_get();

  if (s_mode == ModeChestAnim) {
    draw_chest_overlay(ctx);
    return;
  }

  graphics_context_set_fill_color(ctx, COL_PARCHMENT);
  graphics_fill_rect(ctx, GRect(0, 0, EMERY_W, EMERY_H), 0, GCornerNone);

  // Persistent Accent Anchor morphing from right rail into top header band
  if (s_mode == ModeDetail || s_mode == ModeConfirmOffLoc) {
    int16_t hdr_h = (int16_t)(52);
    graphics_context_set_fill_color(ctx, COL_CRIMSON);
    graphics_fill_rect(ctx, GRect(0, 0, EMERY_W, hdr_h), 0, GCornerNone);

    const ClairvoyanceQuest *q = (s_sel_idx >= 0 && s_sel_idx < st->quest_count) ? &st->quests[s_sel_idx] : NULL;
    if (q) {
      draw_importance_icon(ctx, 22, 26, q->importance, COL_PARCHMENT, s_icon_bounce);
      graphics_context_set_text_color(ctx, COL_PARCHMENT);
      graphics_draw_text(ctx, q->due[0] ? q->due : "Quest", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                         GRect(42, 16, EMERY_W - 52, 20),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

      graphics_context_set_text_color(ctx, COL_OBSIDIAN);
      graphics_draw_text(ctx, q->title, fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                         GRect(12, 62, EMERY_W - 24, 58),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

      graphics_context_set_text_color(ctx, COL_CRIMSON);
      graphics_draw_text(ctx, q->loc[0] ? q->loc : "Home", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                         GRect(12, 122, EMERY_W - 24, 24),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

      if (s_mode == ModeConfirmOffLoc) {
        graphics_context_set_fill_color(ctx, COL_OBSIDIAN);
        graphics_fill_rect(ctx, GRect(10, 148, EMERY_W - 20, 70), 6, GCornersAll);
        graphics_context_set_text_color(ctx, COL_PARCHMENT);
        graphics_draw_text(ctx, "Not at location. Completed?", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                           GRect(16, 154, EMERY_W - 32, 34),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
        graphics_draw_text(ctx, "SEL: Yes  BACK: No", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                           GRect(16, 192, EMERY_W - 32, 18),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
      } else {
        GRect act_btn = GRect(12, 168, 84, 38);
        GRect done_btn = GRect(104, 168, 84, 38);
        graphics_context_set_fill_color(ctx, COL_CRIMSON);
        graphics_fill_rect(ctx, act_btn, 6, GCornersAll);
        graphics_context_set_fill_color(ctx, COL_SAGE);
        graphics_fill_rect(ctx, done_btn, 6, GCornersAll);
        graphics_context_set_text_color(ctx, COL_PARCHMENT);
        graphics_draw_text(ctx, "Track", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                           GRect(act_btn.origin.x, act_btn.origin.y + 7, act_btn.size.w, 24),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
        graphics_draw_text(ctx, "Done", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                           GRect(done_btn.origin.x, done_btn.origin.y + 7, done_btn.size.w, 24),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
      }
    }
    return;
  }

  if (s_mode == ModeOracle) {
    graphics_context_set_fill_color(ctx, COL_CRIMSON);
    graphics_fill_rect(ctx, GRect(0, 0, EMERY_W, 30), 0, GCornerNone);
    graphics_context_set_text_color(ctx, COL_PARCHMENT);
    graphics_draw_text(ctx, "ORACLE QUESTS", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(10, 6, EMERY_W - 20, 18),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    if (st->oracle_count == 0) {
      graphics_context_set_text_color(ctx, COL_OBSIDIAN);
      graphics_draw_text(ctx, "Consulting Oracle...", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                         GRect(12, 92, EMERY_W - 24, 30),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    } else {
      for (uint8_t i = 0; i < st->oracle_count && i < 3; i++) {
        int16_t ry = (int16_t)(38 + i * 60);
        if (i == s_oracle_sel) {
          graphics_context_set_fill_color(ctx, COL_CRIMSON);
          graphics_fill_rect(ctx, GRect(8, ry, EMERY_W - 16, 54), 6, GCornersAll);
          graphics_context_set_text_color(ctx, COL_PARCHMENT);
        } else {
          graphics_context_set_text_color(ctx, COL_OBSIDIAN);
        }
        graphics_draw_text(ctx, st->oracle[i].title, fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                           GRect(14, ry + 4, EMERY_W - 28, 24),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
        graphics_draw_text(ctx, st->oracle[i].loc, fonts_get_system_font(FONT_KEY_GOTHIC_14),
                           GRect(14, ry + 30, EMERY_W - 28, 18),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
      }
    }
    return;
  }

  if (s_mode == ModeVoicePreview && st->has_voice_preview) {
    graphics_context_set_fill_color(ctx, COL_CRIMSON);
    graphics_fill_rect(ctx, GRect(0, 0, EMERY_W, 34), 0, GCornerNone);
    graphics_context_set_text_color(ctx, COL_PARCHMENT);
    graphics_draw_text(ctx, "ADD VOICE QUEST?", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(10, 8, EMERY_W - 20, 18),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    graphics_context_set_text_color(ctx, COL_OBSIDIAN);
    graphics_draw_text(ctx, st->voice_preview.title, fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                       GRect(12, 46, EMERY_W - 24, 58),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
    graphics_context_set_text_color(ctx, COL_CRIMSON);
    graphics_draw_text(ctx, st->voice_preview.due, fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(12, 110, EMERY_W - 24, 24),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
    graphics_draw_text(ctx, st->voice_preview.loc, fonts_get_system_font(FONT_KEY_GOTHIC_18),
                       GRect(12, 136, EMERY_W - 24, 24),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
    graphics_context_set_fill_color(ctx, COL_SAGE);
    graphics_fill_rect(ctx, GRect(16, 178, EMERY_W - 32, 34), 6, GCornersAll);
    graphics_context_set_text_color(ctx, COL_PARCHMENT);
    graphics_draw_text(ctx, "SEL: Confirm Add", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(16, 182, EMERY_W - 32, 24),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    return;
  }

  // Main Coupled Dual-Column View: Compass (top 1/3) + XP Bar + Quest List
  int16_t shutter_off = s_shutter_open ? SHUTTER_H : 0;
  int16_t top_y = (int16_t)(shutter_off - s_scroll_y);

  draw_compass_top(ctx, top_y);
  draw_xp_bar(ctx, (int16_t)(top_y + COMPASS_H));

  // Right persistent Crimson rail
  int16_t rail_top = (int16_t)(top_y + HEADER_TOTAL);
  if (rail_top < 0) rail_top = 0;
  graphics_context_set_fill_color(ctx, COL_CRIMSON);
  graphics_fill_rect(ctx, GRect(RAIL_X, rail_top, RAIL_W, EMERY_H - rail_top), 0, GCornerNone);

  // Quest rows coupled to rail
  for (uint8_t i = 0; i < st->quest_count; i++) {
    int16_t ry = (int16_t)(top_y + HEADER_TOTAL + 4 + i * ROW_H);
    if (ry + ROW_H < 0 || ry > EMERY_H) continue;
    const ClairvoyanceQuest *q = &st->quests[i];
    bool sel = (!s_shutter_open && (int)i == s_sel_idx);
    bool is_act = (q->flags & QUEST_FLAG_ACTIVE) != 0;

    if (sel) {
      graphics_context_set_fill_color(ctx, is_act ? GColorFromRGB(0xE8, 0xCE, 0xC2) : GColorFromRGB(0xF0, 0xDA, 0xB8));
      graphics_fill_rect(ctx, GRect(0, ry, RAIL_X, ROW_H - 2), 0, GCornerNone);
      // Notch pointing from Crimson rail into active row
      GPoint notch[3] = {
        { (int16_t)(RAIL_X + 1), (int16_t)(ry + 22) },
        { (int16_t)(RAIL_X - 8), (int16_t)(ry + 32) },
        { (int16_t)(RAIL_X + 1), (int16_t)(ry + 42) },
      };
      GPathInfo ninfo = { .num_points = 3, .points = notch };
      GPath *np = gpath_create(&ninfo);
      if (np) {
        graphics_context_set_fill_color(ctx, COL_CRIMSON);
        gpath_draw_filled(ctx, np);
        gpath_destroy(np);
      }
    }

    graphics_context_set_text_color(ctx, is_act ? COL_CRIMSON : COL_SAGE);
    graphics_draw_text(ctx, q->due[0] ? q->due : "Today", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(CONTENT_X, ry + 3, CONTENT_W, 16),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

    graphics_context_set_text_color(ctx, COL_OBSIDIAN);
    graphics_draw_text(ctx, q->title, fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(CONTENT_X, ry + 19, CONTENT_W, 28),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

    graphics_context_set_text_color(ctx, COL_SAGE);
    graphics_draw_text(ctx, q->loc[0] ? q->loc : "Home", fonts_get_system_font(FONT_KEY_GOTHIC_14),
                       GRect(CONTENT_X, ry + 48, CONTENT_W, 16),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

    // Rail icon (Skyrim marker for active quest, vector importance diamond otherwise)
    int8_t b = sel ? s_icon_bounce : 0;
    if (is_act) {
      draw_skyrim_marker(ctx, (int16_t)(RAIL_X + RAIL_W / 2), (int16_t)(ry + 32), (int16_t)(20 + b), COL_PARCHMENT, COL_OBSIDIAN);
    } else {
      draw_importance_icon(ctx, (int16_t)(RAIL_X + RAIL_W / 2), (int16_t)(ry + 32), q->importance, COL_PARCHMENT, b);
    }
  }

  // Scroll-Up Top Shutter: Consult Oracle | Voice Quest
  if (s_shutter_open) {
    graphics_context_set_fill_color(ctx, COL_CRIMSON);
    graphics_fill_rect(ctx, GRect(0, 0, EMERY_W, SHUTTER_H), 0, GCornerNone);
    GRect b0 = GRect(6, 7, 90, 34);
    GRect b1 = GRect(104, 7, 90, 34);
    graphics_context_set_fill_color(ctx, s_shutter_sel == 0 ? COL_OBSIDIAN : COL_SAGE);
    graphics_fill_rect(ctx, b0, 6, GCornersAll);
    graphics_context_set_fill_color(ctx, s_shutter_sel == 1 ? COL_OBSIDIAN : COL_SAGE);
    graphics_fill_rect(ctx, b1, 6, GCornersAll);
    graphics_context_set_text_color(ctx, COL_PARCHMENT);
    graphics_draw_text(ctx, "Oracle", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(b0.origin.x, b0.origin.y + 5, b0.size.w, 24),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    graphics_draw_text(ctx, "Voice", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(b1.origin.x, b1.origin.y + 5, b1.size.w, 24),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
  }
}

#ifdef PBL_MICROPHONE
static void dictation_cb(DictationSession *session, DictationSessionStatus status, char *transcription, void *ctx) {
  (void)session; (void)ctx;
  if (status == DictationSessionStatusSuccess && transcription && transcription[0]) {
    comm_send_voice_quest(transcription);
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
    if (s_layer) layer_mark_dirty(s_layer);
    return;
  }
  uint16_t gain = (uint16_t)(100 * q->importance * q->importance);
  comm_send_complete_quest((uint8_t)s_sel_idx);
  quest_overlay_show_chest(gain, st->xp_level, false);
}

static void up_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  if (s_mode == ModeOracle) {
    if (s_oracle_sel > 0) s_oracle_sel--;
    if (s_layer) layer_mark_dirty(s_layer);
    return;
  }
  if (s_mode != ModeList) return;
  if (s_shutter_open) {
    s_shutter_sel = 0;
  } else if (s_sel_idx == 0) {
    s_shutter_open = true;
    s_shutter_sel = 0;
  } else {
    s_sel_idx--;
    s_icon_bounce = 3;
  }
  update_scroll_target();
  kick_anim();
}

static void down_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  const ClairvoyanceState *st = poi_store_get();
  if (s_mode == ModeOracle) {
    if (s_oracle_sel + 1 < st->oracle_count) s_oracle_sel++;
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
    s_sel_idx++;
    s_icon_bounce = 3;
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
  if (s_mode == ModeConfirmOffLoc) {
    complete_selected_quest(true);
    return;
  }
  if (s_mode == ModeDetail) {
    complete_selected_quest(false);
    return;
  }
  if (s_mode == ModeOracle) {
    if (s_oracle_sel < poi_store_get()->oracle_count) {
      comm_send_accept_oracle(s_oracle_sel);
      s_mode = ModeList;
      if (s_layer) layer_mark_dirty(s_layer);
    }
    return;
  }
  if (s_mode == ModeVoicePreview) {
    comm_send_confirm_voice_quest();
    poi_store_clear_voice_preview();
    s_mode = ModeList;
    if (s_layer) layer_mark_dirty(s_layer);
    return;
  }
  if (s_shutter_open) {
    s_shutter_open = false;
    if (s_shutter_sel == 0) {
      s_mode = ModeOracle;
      comm_send_consult_oracle();
    } else {
      trigger_voice_quest();
    }
    if (s_layer) layer_mark_dirty(s_layer);
    return;
  }
  if (s_sel_idx < poi_store_get()->quest_count) {
    s_mode = ModeDetail;
    s_icon_bounce = 4;
    kick_anim();
  }
}

static void select_long_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  if (s_mode == ModeDetail) {
    comm_send_set_active_quest((uint8_t)s_sel_idx);
    s_mode = ModeList;
    vibes_short_pulse();
    if (s_layer) layer_mark_dirty(s_layer);
  }
}

static void back_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  if (s_mode != ModeList) {
    s_mode = ModeList;
    if (s_layer) layer_mark_dirty(s_layer);
    return;
  }
  if (s_shutter_open) {
    s_shutter_open = false;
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
  window_long_click_subscribe(BUTTON_ID_SELECT, 450, select_long_click, NULL);
  window_single_click_subscribe(BUTTON_ID_BACK, back_click);
}

#if PBL_API_EXISTS(touch_service_subscribe)
static void overlay_touch_handler(const TouchEvent *ev, void *ctx) {
  (void)ctx;
  if (!ev) return;
  if (ev->type == TouchEvent_Touchdown) {
    s_touch_active = true;
    s_touch_dragging = false;
    s_touch_start_x = ev->x;
    s_touch_start_y = ev->y;
    s_touch_prev_x = ev->x;
    s_touch_start_scroll = s_scroll_y;
    s_touch_in_compass = (s_mode == ModeList && ev->y + s_scroll_y < COMPASS_H);
  } else if (ev->type == TouchEvent_PositionUpdate && s_touch_active) {
    int16_t dx = (int16_t)(ev->x - s_touch_start_x);
    int16_t dy = (int16_t)(ev->y - s_touch_start_y);
    if (!s_touch_dragging && (dx > 8 || dx < -8 || dy > 8 || dy < -8)) {
      s_touch_dragging = true;
    }
    if (s_touch_dragging && s_mode == ModeList) {
      if (s_touch_in_compass && (dx > dy || dx < -dy)) {
        int16_t step_x = (int16_t)(ev->x - s_touch_prev_x);
        s_touch_prev_x = ev->x;
        s_pan_deg = (int16_t)((s_pan_deg - step_x) % 360);
      } else {
        int16_t next = (int16_t)(s_touch_start_scroll - dy);
        if (next < -12) {
          s_shutter_open = true;
          next = 0;
        }
        int16_t ms = max_scroll_px();
        if (next > ms) next = ms;
        s_scroll_y = next;
        s_target_scroll_y = next;
      }
      if (s_layer) layer_mark_dirty(s_layer);
    }
  } else if (ev->type == TouchEvent_Liftoff) {
    bool tap = s_touch_active && !s_touch_dragging;
    s_touch_active = false;
    s_touch_dragging = false;
    if (!tap) return;

    if (s_mode == ModeChestAnim) {
      s_mode = ModeList;
    } else if (s_mode == ModeDetail) {
      if (ev->y >= 164 && ev->x < EMERY_W / 2) {
        comm_send_set_active_quest((uint8_t)s_sel_idx);
        s_mode = ModeList;
      } else if (ev->y >= 164 && ev->x >= EMERY_W / 2) {
        complete_selected_quest(false);
      }
    } else if (s_mode == ModeList && s_shutter_open && ev->y <= SHUTTER_H) {
      s_shutter_open = false;
      if (ev->x < EMERY_W / 2) {
        s_mode = ModeOracle;
        comm_send_consult_oracle();
      } else {
        trigger_voice_quest();
      }
    } else if (s_mode == ModeList) {
      int16_t rel_y = (int16_t)(ev->y + s_scroll_y - (s_shutter_open ? SHUTTER_H : 0) - HEADER_TOTAL - 4);
      if (rel_y >= 0) {
        int idx = rel_y / ROW_H;
        if (idx >= 0 && idx < poi_store_get()->quest_count) {
          s_sel_idx = idx;
          s_mode = ModeDetail;
          s_icon_bounce = 4;
          kick_anim();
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
#if PBL_API_EXISTS(touch_service_subscribe)
  touch_service_subscribe(overlay_touch_handler, NULL);
#endif
}

static void win_unload(Window *w) {
  (void)w;
  stop_timer();
#if PBL_API_EXISTS(touch_service_subscribe)
  touch_service_unsubscribe();
#endif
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
  window_stack_push(s_win, true);
}

void quest_overlay_deinit(void) {
  stop_timer();
  if (s_win) window_stack_remove(s_win, false);
}

void quest_overlay_mark_dirty(void) {
  if (s_layer) layer_mark_dirty(s_layer);
}

void quest_overlay_show_chest(uint16_t xp_gain, uint8_t new_level, bool leveled_up) {
  s_chest_xp = xp_gain;
  s_chest_level = new_level;
  s_chest_level_up = leveled_up;
  s_chest_tick = 0;
  s_mode = ModeChestAnim;
  vibes_double_pulse();
  kick_anim();
}

void quest_overlay_show_oracle(void) {
  s_oracle_sel = 0;
  s_mode = ModeOracle;
  if (s_layer) layer_mark_dirty(s_layer);
}

void quest_overlay_show_voice_preview(void) {
  s_mode = ModeVoicePreview;
  if (s_layer) layer_mark_dirty(s_layer);
}

void quest_overlay_set_heading(int32_t heading_tenth) {
  s_heading_tenth = heading_tenth;
  if (s_mode == ModeList && s_layer) layer_mark_dirty(s_layer);
}
