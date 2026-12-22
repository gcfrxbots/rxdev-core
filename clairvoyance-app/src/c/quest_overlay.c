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
#define COMPASS_H     108
#define XP_BAR_H      18
#define HEADER_TOTAL  (COMPASS_H + XP_BAR_H)
#define RAIL_W        10
#define RAIL_X        (EMERY_W - RAIL_W)
#define BUMP_W        24
#define BUMP_H        26
#define CARD_X        6
#define CARD_W        (EMERY_W - 44)
#define ROW_H         66
#define SHUTTER_H     46
#define DETAIL_HDR_H  64
#define DETAIL_MAX_SY 72
#define ANIM_MS       28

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
static bool s_leaving_detail = false;
static int s_sel_idx = 0;
static bool s_shutter_open = false;
static int s_shutter_sel = 0; // 0 = Oracle, 1 = Voice
static int16_t s_shutter_y = 0;
static int16_t s_scroll_y = 0;
static int16_t s_target_scroll_y = 0;

// Persistent Accent Anchor morph (0 = list rail, 100 = detail top header band)
static int16_t s_morph_t = 0;
static int16_t s_hero_tick = 0;
static int16_t s_detail_scroll_y = 0;
static int16_t s_detail_target_sy = 0;
static int8_t s_icon_bounce = 0;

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

#ifdef PBL_PLATFORM_EMERY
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

static void kick_anim(void);

// Steep ease-out interpolation helper (t in 0..100 -> 0..100)
static int16_t ease_out_pct(int16_t t) {
  if (t <= 0) return 0;
  if (t >= 100) return 100;
  int32_t inv = 100 - t;
  return (int16_t)(100 - (inv * inv) / 100);
}

static int16_t lerp16(int16_t a, int16_t b, int16_t pct) {
  return (int16_t)(a + ((int32_t)(b - a) * pct) / 100);
}

// Oblivion-style chamfered beveled RPG rectangle (8-point GPath)
static void draw_oblivion_rect(GContext *ctx, GRect r, int16_t bevel,
                               GColor fill, GColor outer, GColor inner) {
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

  if (!gcolor_equal(inner, GColorClear) && r.size.w > 12 && r.size.h > 12) {
    int16_t ib = (b > 2) ? (int16_t)(b - 1) : 1;
    int16_t ix0 = (int16_t)(x0 + 2);
    int16_t iy0 = (int16_t)(y0 + 2);
    int16_t ix1 = (int16_t)(x1 - 2);
    int16_t iy1 = (int16_t)(y1 - 2);
    GPoint ipts[8] = {
      { (int16_t)(ix0 + ib), iy0 },
      { (int16_t)(ix1 - ib), iy0 },
      { ix1, (int16_t)(iy0 + ib) },
      { ix1, (int16_t)(iy1 - ib) },
      { (int16_t)(ix1 - ib), iy1 },
      { (int16_t)(ix0 + ib), iy1 },
      { ix0, (int16_t)(iy1 - ib) },
      { ix0, (int16_t)(iy0 + ib) },
    };
    GPathInfo iinfo = { .num_points = 8, .points = ipts };
    GPath *ip = gpath_create(&iinfo);
    if (ip) {
      graphics_context_set_stroke_color(ctx, inner);
      graphics_context_set_stroke_width(ctx, 1);
      gpath_draw_outline(ctx, ip);
      gpath_destroy(ip);
    }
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

static void draw_skyrim_marker(GContext *ctx, int16_t cx, int16_t cy, int16_t h,
                               GColor fill, GColor stroke) {
  if (h < 8) {
    graphics_context_set_fill_color(ctx, fill);
    graphics_fill_circle(ctx, GPoint(cx, cy), 3);
    return;
  }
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

// Chunky vector-morphing Importance 1-5 Diamond Icons
static void draw_importance_icon(GContext *ctx, int16_t cx, int16_t cy, uint8_t imp,
                                 GColor col, int16_t scale_bonus) {
  uint8_t clamped = (imp >= 1 && imp <= 5) ? imp : 2;
  int16_t r = (int16_t)(4 + clamped + scale_bonus);
  if (r < 3) r = 3;
  draw_diamond(ctx, cx, cy, (int16_t)((r * 8) / 10), r, GColorClear, col, (clamped >= 4) ? 2 : 1);
  if (clamped >= 2) {
    graphics_context_set_fill_color(ctx, col);
    graphics_fill_circle(ctx, GPoint(cx, cy), (r > 10) ? 3 : 2);
  }
  if (clamped >= 3) {
    draw_diamond(ctx, cx, cy, (int16_t)(r / 3), (int16_t)(r / 2), col, col, 1);
  }
  if (clamped >= 4) {
    graphics_context_set_stroke_color(ctx, col);
    graphics_context_set_stroke_width(ctx, 1);
    graphics_draw_line(ctx, GPoint(cx - r - 2, cy), GPoint(cx - r + 1, cy));
    graphics_draw_line(ctx, GPoint(cx + r - 1, cy), GPoint(cx + r + 2, cy));
  }
  if (clamped == 5) {
    graphics_draw_line(ctx, GPoint(cx, cy - r - 2), GPoint(cx, cy - r));
    graphics_draw_line(ctx, GPoint(cx, cy + r), GPoint(cx, cy + r + 2));
  }
}

// Draw 3-beat Hero Icon (anticipation dot -> vector morph + overshoot -> micro-pops)
static void draw_hero_icon_animated(GContext *ctx, int16_t cx, int16_t cy,
                                    const ClairvoyanceQuest *q, int16_t tick) {
  bool is_act = q && ((q->flags & QUEST_FLAG_ACTIVE) != 0);
  uint8_t imp = q ? q->importance : 2;

  if (tick < 25) {
    // Beat 1: geometric anticipation dot
    int16_t dot_r = (int16_t)(5 - (tick / 10));
    if (dot_r < 2) dot_r = 2;
    graphics_context_set_fill_color(ctx, COL_GOLD);
    graphics_fill_circle(ctx, GPoint(cx, cy), dot_r);
    return;
  }

  // Beat 2: morph & scale up with +15% springy overshoot before settling
  int16_t bonus = 0;
  int16_t marker_h = 26;
  if (tick < 55) {
    int16_t p = (int16_t)(((tick - 25) * 100) / 30);
    bonus = (int16_t)((11 * p) / 100);
    marker_h = (int16_t)(10 + (22 * p) / 100); // overshoots to 32
  } else if (tick < 75) {
    int16_t p = (int16_t)(((tick - 55) * 100) / 20);
    bonus = (int16_t)(11 - (3 * p) / 100);
    marker_h = (int16_t)(32 - (6 * p) / 100); // settles cleanly to 26
  } else {
    bonus = 8;
    marker_h = 26;
  }

  if (is_act) {
    draw_skyrim_marker(ctx, cx, cy, marker_h, COL_PARCHMENT, COL_OBSIDIAN);
  } else {
    draw_importance_icon(ctx, cx, cy, imp, COL_PARCHMENT, bonus);
  }

  // Beat 3: staggered diagonal gold/parchment micro-pop sparkles
  if (tick >= 75) {
    int16_t sp = (int16_t)((tick - 75) / 5);
    if (sp > 4) sp = 4;
    int16_t d0 = 15;
    int16_t d1 = (int16_t)(d0 + sp + 1);
    graphics_context_set_stroke_color(ctx, COL_GOLD);
    graphics_context_set_stroke_width(ctx, 2);
    graphics_draw_line(ctx, GPoint(cx - d0, cy - d0), GPoint(cx - d1, cy - d1));
    graphics_draw_line(ctx, GPoint(cx + d0, cy - d0), GPoint(cx + d1, cy - d1));
    graphics_draw_line(ctx, GPoint(cx - d0, cy + d0), GPoint(cx - d1, cy + d1));
    graphics_draw_line(ctx, GPoint(cx + d0, cy + d0), GPoint(cx + d1, cy + d1));
  }
}

static int16_t max_scroll_px(void) {
  const ClairvoyanceState *st = poi_store_get();
  int16_t total_h = (int16_t)(HEADER_TOTAL + st->quest_count * ROW_H + 14);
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
  } else if (row_top < s_target_scroll_y + 12) {
    s_target_scroll_y = (int16_t)(row_top - 12);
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

  // Steep ease-out list scroll (pure Y slide, zero fades)
  int16_t diff = (int16_t)(s_target_scroll_y - s_scroll_y);
  if (diff != 0) {
    int16_t step = (int16_t)(diff / 2);
    if (step == 0) step = (diff > 0) ? 1 : -1;
    s_scroll_y = (int16_t)(s_scroll_y + step);
    keep = true;
  }

  // Smooth sliding top shutter
  int16_t sh_target = s_shutter_open ? SHUTTER_H : 0;
  int16_t sh_diff = (int16_t)(sh_target - s_shutter_y);
  if (sh_diff != 0) {
    int16_t step = (int16_t)(sh_diff / 2);
    if (step == 0) step = (sh_diff > 0) ? 1 : -1;
    s_shutter_y = (int16_t)(s_shutter_y + step);
    keep = true;
  }

  // Persistent Accent Anchor morph (right rail <-> detail top header band)
  bool want_detail = (s_mode == ModeDetail || s_mode == ModeConfirmOffLoc) && !s_leaving_detail;
  int16_t morph_target = want_detail ? 100 : 0;
  if (s_morph_t < morph_target) {
    s_morph_t = (int16_t)(s_morph_t + 14);
    if (s_morph_t > morph_target) s_morph_t = morph_target;
    keep = true;
  } else if (s_morph_t > morph_target) {
    s_morph_t = (int16_t)(s_morph_t - 16);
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

  // 3-beat hero icon animation inside detail header
  if (want_detail && s_morph_t >= 40 && s_hero_tick < 100) {
    s_hero_tick = (int16_t)(s_hero_tick + 10);
    if (s_hero_tick > 100) s_hero_tick = 100;
    keep = true;
  }

  // Header push scroll in detail view
  int16_t dsy_diff = (int16_t)(s_detail_target_sy - s_detail_scroll_y);
  if (dsy_diff != 0) {
    int16_t step = (int16_t)(dsy_diff / 2);
    if (step == 0) step = (dsy_diff > 0) ? 1 : -1;
    s_detail_scroll_y = (int16_t)(s_detail_scroll_y + step);
    keep = true;
  }

  // Springy overshoot on selected rail icon only
  if (s_icon_bounce > 0) {
    s_icon_bounce--;
    keep = true;
  }

  // 3-Tier Treasure Chest animation
  if (s_mode == ModeChestAnim) {
    s_chest_tick++;
    if (s_chest_tick >= 44) {
      s_mode = ModeList;
      s_chest_tick = 0;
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

static void draw_xp_bar(GContext *ctx, int16_t y) {
  const ClairvoyanceState *st = poi_store_get();
  if (y + XP_BAR_H <= 0 || y >= EMERY_H) return;

  graphics_context_set_fill_color(ctx, COL_PARCHMENT);
  graphics_fill_rect(ctx, GRect(0, y, EMERY_W, XP_BAR_H), 0, GCornerNone);

  // Subtle top & bottom bronze rules
  graphics_context_set_stroke_color(ctx, COL_BRONZE);
  graphics_context_set_stroke_width(ctx, 1);
  graphics_draw_line(ctx, GPoint(0, y), GPoint(EMERY_W, y));
  graphics_draw_line(ctx, GPoint(0, y + XP_BAR_H - 1), GPoint(EMERY_W, y + XP_BAR_H - 1));

  char lvl_buf[10];
  snprintf(lvl_buf, sizeof(lvl_buf), "L%u", (unsigned)(st->xp_level > 0 ? st->xp_level : 1));
  graphics_context_set_text_color(ctx, COL_CRIMSON);
  graphics_draw_text(ctx, lvl_buf, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(6, y, 26, XP_BAR_H - 1),
                     GTextOverflowModeFill, GTextAlignmentLeft, NULL);

  // Right XP readout
  char xp_buf[16];
  snprintf(xp_buf, sizeof(xp_buf), "%u XP", (unsigned)st->xp_in_level);
  graphics_context_set_text_color(ctx, COL_SLATE);
  graphics_draw_text(ctx, xp_buf, fonts_get_system_font(FONT_KEY_GOTHIC_14),
                     GRect(EMERY_W - 48, y, 42, XP_BAR_H - 1),
                     GTextOverflowModeFill, GTextAlignmentRight, NULL);

  // Sunken beveled bronze-bordered XP track in center
  const int16_t tx = 30;
  const int16_t tw = EMERY_W - 80;
  const int16_t th = 8;
  const int16_t ty = (int16_t)(y + (XP_BAR_H - th) / 2);
  graphics_context_set_fill_color(ctx, COL_CARD_BG);
  graphics_fill_rect(ctx, GRect(tx, ty, tw, th), 1, GCornersAll);

  uint32_t next = st->xp_for_next > 0 ? st->xp_for_next : 500;
  int16_t fill_w = (int16_t)(((uint32_t)st->xp_in_level * (tw - 2)) / next);
  if (fill_w > tw - 2) fill_w = tw - 2;
  if (fill_w > 0) {
    graphics_context_set_fill_color(ctx, COL_CRIMSON);
    graphics_fill_rect(ctx, GRect(tx + 1, ty + 1, fill_w, th - 2), 0, GCornerNone);
    graphics_context_set_fill_color(ctx, COL_GOLD);
    graphics_fill_rect(ctx, GRect(tx + 1, ty + 1, fill_w, 1), 0, GCornerNone);
  }

  graphics_context_set_stroke_color(ctx, COL_BRONZE);
  graphics_context_set_stroke_width(ctx, 1);
  graphics_draw_rect(ctx, GRect(tx, ty, tw, th));
  // 3 quartile tick marks
  for (int q = 1; q <= 3; q++) {
    int16_t qx = (int16_t)(tx + (tw * q) / 4);
    graphics_draw_line(ctx, GPoint(qx, ty), GPoint(qx, ty + th - 1));
  }
}

static void draw_chest_overlay(GContext *ctx) {
  graphics_context_set_fill_color(ctx, COL_PARCHMENT);
  graphics_fill_rect(ctx, GRect(0, 0, EMERY_W, EMERY_H), 0, GCornerNone);

  // Subtle ornate frame border
  draw_oblivion_rect(ctx, GRect(6, 6, EMERY_W - 12, EMERY_H - 12), 8,
                     COL_PARCHMENT, COL_BRONZE, COL_CRIMSON_DK);

  int tier = (s_chest_xp >= 1600) ? 3 : (s_chest_xp >= 900) ? 2 : 1;
  int16_t cx = EMERY_W / 2;
  int16_t cy = 108;
  int16_t bw = (int16_t)(46 + tier * 16);
  int16_t bh = (int16_t)(28 + tier * 5);
  int16_t lid_open = (s_chest_tick > 8) ? (int16_t)((s_chest_tick - 8) * 2) : 0;
  if (lid_open > 26) lid_open = 26;

  // Beat 1: anticipation dot
  if (s_chest_tick < 5) {
    graphics_context_set_fill_color(ctx, COL_CRIMSON);
    graphics_fill_circle(ctx, GPoint(cx, cy), (int16_t)(3 + s_chest_tick * 2));
    return;
  }

  // Gold & crimson magic rays + floating diamond sparkles (ZERO green!)
  if (s_chest_tick > 12) {
    graphics_context_set_stroke_color(ctx, tier == 3 ? COL_GOLD : COL_BRONZE);
    graphics_context_set_stroke_width(ctx, 2);
    int16_t ray = (int16_t)(10 + ((s_chest_tick - 12) % 8) * 2);
    int16_t ly = (int16_t)(cy - bh / 2 - lid_open);
    graphics_draw_line(ctx, GPoint(cx, ly), GPoint(cx, ly - ray));
    graphics_draw_line(ctx, GPoint(cx - 20, ly), GPoint(cx - 20 - ray / 2, ly - ray));
    graphics_draw_line(ctx, GPoint(cx + 20, ly), GPoint(cx + 20 + ray / 2, ly - ray));
    if (tier >= 2) {
      draw_diamond(ctx, cx - 42, (int16_t)(cy - 54 - (s_chest_tick % 6)), 4, 6, COL_GOLD, COL_OBSIDIAN, 1);
      draw_diamond(ctx, cx + 42, (int16_t)(cy - 50 - ((s_chest_tick + 3) % 6)), 4, 6, COL_CRIMSON, COL_OBSIDIAN, 1);
    }
    if (tier == 3) {
      draw_diamond(ctx, cx, (int16_t)(cy - 68), 6, 8, COL_GOLD, COL_OBSIDIAN, 1);
    }
  }

  // Beveled crimson & bronze chest base
  GRect base = GRect(cx - bw / 2, cy, bw, bh);
  draw_oblivion_rect(ctx, base, 4, COL_CRIMSON, COL_OBSIDIAN, COL_BRONZE);

  // Brass clasp
  draw_oblivion_rect(ctx, GRect(cx - 6, cy - 3, 12, 11), 2, COL_GOLD, COL_OBSIDIAN, COL_CRIMSON_DK);

  // Opening lid (pure Y slide, zero fades)
  GRect lid = GRect(cx - bw / 2, cy - 16 - lid_open, bw, 16);
  draw_oblivion_rect(ctx, lid, 4, COL_CRIMSON_DK, COL_OBSIDIAN, COL_BRONZE);

  char xp_buf[24];
  snprintf(xp_buf, sizeof(xp_buf), "+%u XP", (unsigned)s_chest_xp);
  graphics_context_set_text_color(ctx, COL_OBSIDIAN);
  graphics_draw_text(ctx, xp_buf, fonts_get_system_font(FONT_KEY_GOTHIC_28_BOLD),
                     GRect(12, 154, EMERY_W - 24, 32),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

  if (s_chest_level_up) {
    char lvl_buf[24];
    snprintf(lvl_buf, sizeof(lvl_buf), "LEVEL UP! LVL %u", (unsigned)s_chest_level);
    graphics_context_set_text_color(ctx, COL_CRIMSON);
    graphics_draw_text(ctx, lvl_buf, fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(12, 188, EMERY_W - 24, 24),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
  }
}

static void draw_list_view(Layer *layer, GContext *ctx) {
  const ClairvoyanceState *st = poi_store_get();
  int16_t top_y = (int16_t)(s_shutter_y - s_scroll_y);

  // 1) Classic Clairvoyance compass (EXACT original renderer)
  compass_ui_draw_band(layer, ctx, top_y, COMPASS_H);

  // 2) Blended parchment & bronze XP divider bar
  draw_xp_bar(ctx, (int16_t)(top_y + COMPASS_H));

  // 3) Narrow persistent crimson spine on the right edge
  int16_t rail_top = (int16_t)(top_y + HEADER_TOTAL);
  if (rail_top < 0) rail_top = 0;
  graphics_context_set_fill_color(ctx, COL_CRIMSON);
  graphics_fill_rect(ctx, GRect(RAIL_X, rail_top, RAIL_W, EMERY_H - rail_top), 0, GCornerNone);
  graphics_context_set_stroke_color(ctx, COL_OBSIDIAN);
  graphics_context_set_stroke_width(ctx, 1);
  graphics_draw_line(ctx, GPoint(RAIL_X, rail_top), GPoint(RAIL_X, EMERY_H));

  // 4) Oblivion beveled quest cards + quirky protruding rail bumps
  if (st->quest_count == 0) {
    int16_t ey = (int16_t)(top_y + HEADER_TOTAL + 12);
    if (ey < EMERY_H) {
      draw_oblivion_rect(ctx, GRect(10, ey, EMERY_W - 34, 72), 6,
                         COL_CARD_BG, COL_BRONZE, COL_SLATE_LIGHT);
      graphics_context_set_text_color(ctx, COL_OBSIDIAN);
      graphics_draw_text(ctx, "Journal Empty", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                         GRect(14, ey + 14, EMERY_W - 42, 24),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
      graphics_context_set_text_color(ctx, COL_SLATE);
      graphics_draw_text(ctx, "UP: Oracle or Voice", fonts_get_system_font(FONT_KEY_GOTHIC_14),
                         GRect(14, ey + 42, EMERY_W - 42, 18),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    }
  } else {
    for (uint8_t i = 0; i < st->quest_count; i++) {
      int16_t ry = (int16_t)(top_y + HEADER_TOTAL + 5 + i * ROW_H);
      if (ry + ROW_H < 0 || ry > EMERY_H) continue;
      const ClairvoyanceQuest *q = &st->quests[i];
      bool sel = (!s_shutter_open && (int)i == s_sel_idx);
      bool is_act = (q->flags & QUEST_FLAG_ACTIVE) != 0;

      // Oblivion-beveled RPG card
      GColor c_fill = is_act ? COL_PARCHMENT : COL_CARD_BG;
      GColor c_out = is_act ? COL_CRIMSON : (sel ? COL_OBSIDIAN : COL_BRONZE);
      GColor c_in = sel ? COL_GOLD : (is_act ? COL_CRIMSON_DK : COL_PARCHMENT);
      GRect card = GRect(CARD_X, ry, CARD_W, ROW_H - 6);
      draw_oblivion_rect(ctx, card, 5, c_fill, c_out, c_in);

      graphics_context_set_text_color(ctx, is_act ? COL_CRIMSON : COL_BRONZE);
      graphics_draw_text(ctx, q->due[0] ? q->due : "Today", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                         GRect(CARD_X + 7, ry + 4, CARD_W - 14, 15),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

      graphics_context_set_text_color(ctx, COL_OBSIDIAN);
      graphics_draw_text(ctx, q->title, fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                         GRect(CARD_X + 7, ry + 19, CARD_W - 14, 24),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

      graphics_context_set_text_color(ctx, COL_SLATE);
      graphics_draw_text(ctx, q->loc[0] ? q->loc : "Home", fonts_get_system_font(FONT_KEY_GOTHIC_14),
                         GRect(CARD_X + 7, ry + 41, CARD_W - 14, 15),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

      // Quirky protruding crimson bump attached to right spine (with slight 5% parallax!)
      int16_t parallax = (int16_t)(-((s_scroll_y - (int16_t)(i * 8)) / 20));
      if (parallax > 3) parallax = 3;
      if (parallax < -3) parallax = -3;
      int16_t cy = (int16_t)(ry + (ROW_H - 6) / 2 + parallax);
      int16_t pop = sel ? 4 : 0;
      int16_t bw = (int16_t)(BUMP_W + pop);
      int16_t bx = (int16_t)(EMERY_W - RAIL_W - bw + 8);
      int16_t by = (int16_t)(cy - BUMP_H / 2);

      // Rounded-left pill bump fused into the crimson spine
      GRect bump = GRect(bx, by, (int16_t)(bw + RAIL_W), BUMP_H);
      graphics_context_set_fill_color(ctx, sel ? COL_CRIMSON_DK : COL_CRIMSON);
      graphics_fill_rect(ctx, bump, 8, GCornersLeft);
      graphics_context_set_stroke_color(ctx, COL_OBSIDIAN);
      graphics_context_set_stroke_width(ctx, 1);
      graphics_draw_round_rect(ctx, bump, 8);
      if (sel) {
        graphics_context_set_stroke_color(ctx, COL_GOLD);
        graphics_draw_round_rect(ctx, GRect(bx + 2, by + 2, (int16_t)(bw + RAIL_W - 2), BUMP_H - 4), 6);
      }

      int16_t icx = (int16_t)(bx + (bw + 2) / 2);
      int16_t bounce = sel ? s_icon_bounce : 0;
      if (is_act) {
        draw_skyrim_marker(ctx, icx, cy, (int16_t)(16 + bounce), COL_PARCHMENT, COL_OBSIDIAN);
      } else {
        draw_importance_icon(ctx, icx, cy, q->importance, COL_PARCHMENT, bounce);
      }
    }
  }

  // 5) Scroll-up sliding RPG top shutter (Oracle | Voice, zero green!)
  if (s_shutter_y > 0) {
    int16_t sy0 = (int16_t)(s_shutter_y - SHUTTER_H);
    graphics_context_set_fill_color(ctx, COL_CRIMSON);
    graphics_fill_rect(ctx, GRect(0, sy0, EMERY_W, SHUTTER_H), 0, GCornerNone);
    graphics_context_set_stroke_color(ctx, COL_BRONZE);
    graphics_context_set_stroke_width(ctx, 2);
    graphics_draw_line(ctx, GPoint(0, s_shutter_y - 1), GPoint(EMERY_W, s_shutter_y - 1));

    GRect b0 = GRect(6, sy0 + 7, 90, 32);
    GRect b1 = GRect(104, sy0 + 7, 90, 32);
    draw_oblivion_rect(ctx, b0, 5,
                       s_shutter_sel == 0 ? COL_OBSIDIAN : COL_CRIMSON_DK,
                       s_shutter_sel == 0 ? COL_GOLD : COL_BRONZE,
                       GColorClear);
    draw_oblivion_rect(ctx, b1, 5,
                       s_shutter_sel == 1 ? COL_OBSIDIAN : COL_CRIMSON_DK,
                       s_shutter_sel == 1 ? COL_GOLD : COL_BRONZE,
                       GColorClear);
    graphics_context_set_text_color(ctx, COL_PARCHMENT);
    graphics_draw_text(ctx, "Oracle", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(b0.origin.x, b0.origin.y + 4, b0.size.w, 24),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    graphics_draw_text(ctx, "Voice", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(b1.origin.x, b1.origin.y + 4, b1.size.w, 24),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
  }
}

static void draw_detail_view(GContext *ctx, const ClairvoyanceState *st) {
  int16_t e = ease_out_pct(s_morph_t);

  // Morph Persistent Accent Anchor: right rail -> top header band
  int16_t hx = lerp16(RAIL_X, 0, e);
  int16_t hy = lerp16(HEADER_TOTAL, (int16_t)(-s_detail_scroll_y), e);
  int16_t hw = lerp16(RAIL_W, EMERY_W, e);
  int16_t hh = lerp16((int16_t)(EMERY_H - HEADER_TOTAL), DETAIL_HDR_H, e);

  // Slide detail parchment card upward behind the header band
  int16_t content_y = lerp16(EMERY_H, (int16_t)(DETAIL_HDR_H - s_detail_scroll_y), e);
  if (content_y < EMERY_H) {
    graphics_context_set_fill_color(ctx, COL_PARCHMENT);
    graphics_fill_rect(ctx, GRect(0, content_y, EMERY_W, EMERY_H - content_y), 0, GCornerNone);
  }

  const ClairvoyanceQuest *q = (s_sel_idx >= 0 && s_sel_idx < st->quest_count) ? &st->quests[s_sel_idx] : NULL;
  if (q && e >= 35) {
    // Title, location, XP reward inside scrollable parchment container
    draw_oblivion_rect(ctx, GRect(8, content_y + 8, EMERY_W - 16, 98), 6,
                       COL_CARD_BG, COL_BRONZE, COL_PARCHMENT);
    graphics_context_set_text_color(ctx, COL_OBSIDIAN);
    graphics_draw_text(ctx, q->title, fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                       GRect(14, content_y + 12, EMERY_W - 28, 52),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

    graphics_context_set_text_color(ctx, COL_CRIMSON);
    graphics_draw_text(ctx, q->loc[0] ? q->loc : "Home", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(14, content_y + 64, EMERY_W - 28, 22),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

    char reward[36];
    snprintf(reward, sizeof(reward), "+%u XP  ·  Priority %u",
             (unsigned)(100 * q->importance * q->importance), (unsigned)q->importance);
    graphics_context_set_text_color(ctx, COL_SLATE);
    graphics_draw_text(ctx, reward, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(14, content_y + 85, EMERY_W - 28, 18),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

    if (s_mode == ModeConfirmOffLoc) {
      GRect box = GRect(10, content_y + 114, EMERY_W - 20, 66);
      draw_oblivion_rect(ctx, box, 6, COL_OBSIDIAN, COL_GOLD, COL_BRONZE);
      graphics_context_set_text_color(ctx, COL_PARCHMENT);
      graphics_draw_text(ctx, "Not at location. Done?", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                         GRect(16, box.origin.y + 8, EMERY_W - 32, 26),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
      graphics_draw_text(ctx, "SEL: Yes   BACK: No", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                         GRect(16, box.origin.y + 40, EMERY_W - 32, 18),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    } else {
      GRect act_btn = GRect(10, content_y + 116, 86, 36);
      GRect done_btn = GRect(104, content_y + 116, 86, 36);
      draw_oblivion_rect(ctx, act_btn, 6, COL_CRIMSON, COL_OBSIDIAN, COL_GOLD);
      draw_oblivion_rect(ctx, done_btn, 6, COL_OBSIDIAN, COL_BRONZE, COL_GOLD);
      graphics_context_set_text_color(ctx, COL_PARCHMENT);
      graphics_draw_text(ctx, "Track", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                         GRect(act_btn.origin.x, act_btn.origin.y + 6, act_btn.size.w, 24),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
      graphics_draw_text(ctx, "Done", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                         GRect(done_btn.origin.x, done_btn.origin.y + 6, done_btn.size.w, 24),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    }
  }

  // Draw the morphing crimson anchor on top (so hero header scrolls off cleanly!)
  if (hy + hh > 0) {
    graphics_context_set_fill_color(ctx, COL_CRIMSON);
    graphics_fill_rect(ctx, GRect(hx, hy, hw, hh), 0, GCornerNone);
    graphics_context_set_stroke_color(ctx, COL_BRONZE);
    graphics_context_set_stroke_width(ctx, 2);
    graphics_draw_line(ctx, GPoint(hx, hy + hh - 1), GPoint(hx + hw, hy + hh - 1));

    if (q && e >= 60) {
      draw_hero_icon_animated(ctx, 32, (int16_t)(hy + hh / 2), q, s_hero_tick);
      graphics_context_set_text_color(ctx, COL_GOLD);
      graphics_draw_text(ctx, "QUEST", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                         GRect(60, hy + 12, EMERY_W - 70, 16),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
      graphics_context_set_text_color(ctx, COL_PARCHMENT);
      graphics_draw_text(ctx, q->due[0] ? q->due : "Today", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                         GRect(60, hy + 28, EMERY_W - 70, 24),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
    }
  }
}

static void draw_overlay(Layer *layer, GContext *ctx) {
  const ClairvoyanceState *st = poi_store_get();

  if (s_mode == ModeChestAnim) {
    draw_chest_overlay(ctx);
    return;
  }

  graphics_context_set_fill_color(ctx, COL_PARCHMENT);
  graphics_fill_rect(ctx, GRect(0, 0, EMERY_W, EMERY_H), 0, GCornerNone);

  if (s_mode == ModeOracle) {
    graphics_context_set_fill_color(ctx, COL_CRIMSON);
    graphics_fill_rect(ctx, GRect(0, 0, EMERY_W, 30), 0, GCornerNone);
    graphics_context_set_stroke_color(ctx, COL_BRONZE);
    graphics_context_set_stroke_width(ctx, 2);
    graphics_draw_line(ctx, GPoint(0, 29), GPoint(EMERY_W, 29));
    graphics_context_set_text_color(ctx, COL_PARCHMENT);
    graphics_draw_text(ctx, "ORACLE QUESTS", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(10, 6, EMERY_W - 20, 18),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    if (st->oracle_count == 0) {
      draw_oblivion_rect(ctx, GRect(16, 82, EMERY_W - 32, 54), 6, COL_CARD_BG, COL_BRONZE, COL_PARCHMENT);
      graphics_context_set_text_color(ctx, COL_OBSIDIAN);
      graphics_draw_text(ctx, "Consulting Oracle...", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                         GRect(20, 96, EMERY_W - 40, 26),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    } else {
      for (uint8_t i = 0; i < st->oracle_count && i < 3; i++) {
        int16_t ry = (int16_t)(38 + i * 60);
        bool sel = (i == s_oracle_sel);
        draw_oblivion_rect(ctx, GRect(8, ry, EMERY_W - 16, 54), 6,
                           sel ? COL_CRIMSON : COL_CARD_BG,
                           sel ? COL_OBSIDIAN : COL_BRONZE,
                           sel ? COL_GOLD : COL_PARCHMENT);
        graphics_context_set_text_color(ctx, sel ? COL_PARCHMENT : COL_OBSIDIAN);
        graphics_draw_text(ctx, st->oracle[i].title, fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                           GRect(16, ry + 5, EMERY_W - 32, 24),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
        graphics_context_set_text_color(ctx, sel ? COL_GOLD : COL_SLATE);
        graphics_draw_text(ctx, st->oracle[i].loc, fonts_get_system_font(FONT_KEY_GOTHIC_14),
                           GRect(16, ry + 30, EMERY_W - 32, 18),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
      }
    }
    return;
  }

  if (s_mode == ModeVoicePreview && st->has_voice_preview) {
    graphics_context_set_fill_color(ctx, COL_CRIMSON);
    graphics_fill_rect(ctx, GRect(0, 0, EMERY_W, 34), 0, GCornerNone);
    graphics_context_set_stroke_color(ctx, COL_BRONZE);
    graphics_context_set_stroke_width(ctx, 2);
    graphics_draw_line(ctx, GPoint(0, 33), GPoint(EMERY_W, 33));
    graphics_context_set_text_color(ctx, COL_PARCHMENT);
    graphics_draw_text(ctx, "ADD VOICE QUEST?", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(10, 8, EMERY_W - 20, 18),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

    draw_oblivion_rect(ctx, GRect(10, 44, EMERY_W - 20, 118), 6, COL_CARD_BG, COL_BRONZE, COL_PARCHMENT);
    graphics_context_set_text_color(ctx, COL_OBSIDIAN);
    graphics_draw_text(ctx, st->voice_preview.title, fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                       GRect(16, 50, EMERY_W - 32, 56),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
    graphics_context_set_text_color(ctx, COL_CRIMSON);
    graphics_draw_text(ctx, st->voice_preview.due, fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(16, 108, EMERY_W - 32, 24),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
    graphics_context_set_text_color(ctx, COL_SLATE);
    graphics_draw_text(ctx, st->voice_preview.loc, fonts_get_system_font(FONT_KEY_GOTHIC_18),
                       GRect(16, 132, EMERY_W - 32, 24),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

    draw_oblivion_rect(ctx, GRect(16, 176, EMERY_W - 32, 36), 6, COL_CRIMSON, COL_OBSIDIAN, COL_GOLD);
    graphics_context_set_text_color(ctx, COL_PARCHMENT);
    graphics_draw_text(ctx, "SEL: Confirm Add", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(16, 182, EMERY_W - 32, 24),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    return;
  }

  // Render list underneath while rail-to-header morph animates
  if (s_morph_t < 100) {
    draw_list_view(layer, ctx);
  }
  if (s_mode == ModeDetail || s_mode == ModeConfirmOffLoc || s_morph_t > 0) {
    draw_detail_view(ctx, st);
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
    s_detail_target_sy = 0;
    kick_anim();
    return;
  }
  uint16_t gain = (uint16_t)(100 * q->importance * q->importance);
  comm_send_complete_quest((uint8_t)s_sel_idx);
  quest_overlay_show_chest(gain, st->xp_level, false);
}

static void open_detail_for_selected(void) {
  s_mode = ModeDetail;
  s_leaving_detail = false;
  s_hero_tick = 0;
  s_detail_scroll_y = 0;
  s_detail_target_sy = 0;
  kick_anim();
}

static void close_detail_animated(void) {
  s_leaving_detail = true;
  kick_anim();
}

static void up_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  if (s_mode == ModeDetail || s_mode == ModeConfirmOffLoc) {
    s_detail_target_sy = (int16_t)(s_detail_target_sy - 32);
    if (s_detail_target_sy < 0) s_detail_target_sy = 0;
    kick_anim();
    return;
  }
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
  if (s_mode == ModeDetail || s_mode == ModeConfirmOffLoc) {
    s_detail_target_sy = (int16_t)(s_detail_target_sy + 32);
    if (s_detail_target_sy > DETAIL_MAX_SY) s_detail_target_sy = DETAIL_MAX_SY;
    kick_anim();
    return;
  }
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
    comm_send_set_active_quest((uint8_t)s_sel_idx);
    vibes_short_pulse();
    close_detail_animated();
  }
}

static void back_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  if (s_mode == ModeDetail || s_mode == ModeConfirmOffLoc) {
    close_detail_animated();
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
    s_touch_start_x = ev->x;
    s_touch_start_y = ev->y;
    s_touch_prev_x = ev->x;
    s_touch_start_scroll = s_scroll_y;
    s_touch_in_compass = (s_mode == ModeList && (ev->y + s_scroll_y - s_shutter_y) < COMPASS_H);
    if (s_touch_in_compass) {
      compass_ui_touch_pan_begin();
    }
  } else if (ev->type == TouchEvent_PositionUpdate && s_touch_active) {
    int16_t dx = (int16_t)(ev->x - s_touch_start_x);
    int16_t dy = (int16_t)(ev->y - s_touch_start_y);
    int16_t adx = (dx < 0) ? -dx : dx;
    int16_t ady = (dy < 0) ? -dy : dy;
    if (!s_touch_dragging && (adx > 8 || ady > 8)) {
      s_touch_dragging = true;
    }
    if (s_touch_dragging && s_mode == ModeList) {
      if (s_touch_in_compass && adx >= ady) {
        int16_t step_x = (int16_t)(ev->x - s_touch_prev_x);
        s_touch_prev_x = ev->x;
        compass_ui_touch_pan_by(step_x);
      } else {
        int16_t next = (int16_t)(s_touch_start_scroll - dy);
        if (next < -14) {
          s_shutter_open = true;
          next = 0;
          kick_anim();
        }
        int16_t ms = max_scroll_px();
        if (next > ms) next = ms;
        s_scroll_y = next;
        s_target_scroll_y = next;
      }
      if (s_layer) layer_mark_dirty(s_layer);
    } else if (s_touch_dragging && (s_mode == ModeDetail || s_mode == ModeConfirmOffLoc)) {
      int16_t next = (int16_t)(s_detail_scroll_y - (ev->y - s_touch_start_y) / 3);
      if (next < 0) next = 0;
      if (next > DETAIL_MAX_SY) next = DETAIL_MAX_SY;
      s_detail_scroll_y = next;
      s_detail_target_sy = next;
      if (s_layer) layer_mark_dirty(s_layer);
    }
  } else if (ev->type == TouchEvent_Liftoff) {
    bool tap = s_touch_active && !s_touch_dragging;
    bool was_compass = s_touch_in_compass;
    s_touch_active = false;
    s_touch_dragging = false;
    s_touch_in_compass = false;
    if (was_compass) {
      compass_ui_touch_pan_end();
    }
    if (!tap) return;

    if (s_mode == ModeChestAnim) {
      s_mode = ModeList;
    } else if (s_mode == ModeDetail) {
      int16_t btn_top = (int16_t)(DETAIL_HDR_H - s_detail_scroll_y + 114);
      if (ev->y >= btn_top && ev->x < EMERY_W / 2) {
        comm_send_set_active_quest((uint8_t)s_sel_idx);
        close_detail_animated();
      } else if (ev->y >= btn_top && ev->x >= EMERY_W / 2) {
        complete_selected_quest(false);
      }
    } else if (s_mode == ModeList && s_shutter_open && ev->y <= s_shutter_y) {
      s_shutter_open = false;
      if (ev->x < EMERY_W / 2) {
        s_mode = ModeOracle;
        comm_send_consult_oracle();
      } else {
        trigger_voice_quest();
      }
      kick_anim();
    } else if (s_mode == ModeList && was_compass && compass_ui_has_manual_offset()) {
      compass_ui_reset_manual_offset();
    } else if (s_mode == ModeList) {
      int16_t rel_y = (int16_t)(ev->y + s_scroll_y - s_shutter_y - HEADER_TOTAL - 5);
      if (rel_y >= 0) {
        int idx = rel_y / ROW_H;
        if (idx >= 0 && idx < poi_store_get()->quest_count) {
          s_sel_idx = idx;
          open_detail_for_selected();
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
  compass_ui_set_heading(heading_tenth, false);
}
