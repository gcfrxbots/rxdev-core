#include "ui_loading.h"
#include "palette.h"
#include "store.h"
#include "ui_header.h"
#include "ui_list.h"
#include <pebble.h>
#include <string.h>

#define ANIM_MS                   20
#define INTRO_STEP_NORMAL         28   // ~720ms normal intro
#define INTRO_STEP_FAST           56   // ~2x adaptive speed-up once sync completes
#define CELEBRATE_STEP            125  // ~160ms cheerful burst at 100%
#define CLOSE_STEP                62   // ~320ms crisp steep ease-out anchor collapse
#define STARTUP_SAFETY_TIMEOUT_MS 11000

typedef enum {
  PHASE_IDLE = 0,
  PHASE_INTRO,
  PHASE_SYNCING,
  PHASE_CELEBRATE,
  PHASE_CLOSE,
} LoadingPhase;

static Window *s_host_window = NULL;
static Layer *s_overlay_layer = NULL;
static AppTimer *s_anim_timer = NULL;
static LoadingCancelCallback s_on_cancel = NULL;
static GFont s_title_font = NULL;

static LoadingPhase s_phase = PHASE_IDLE;
static int16_t s_t = 0;            // 0..1000 normalized phase progress
static uint16_t s_loop_tick = 0;   // continuous ticker during PHASE_SYNCING
static uint32_t s_elapsed_ms = 0;  // total time since ui_loading_show
static uint8_t s_sync_pct = 8;     // real sync progress from phone packets (0..100)
static uint8_t s_disp_pct = 0;     // smoothed displayed capsule fill (0..100)
static bool s_sync_done = false;
static bool s_pending_cancel = false;

static int16_t ease_out_pct(int16_t t) {
  if (t <= 0) return 0;
  if (t >= 100) return 100;
  int32_t inv = 100 - t;
  return (int16_t)(100 - (inv * inv) / 100);
}

static int16_t lerp16(int16_t a, int16_t b, int16_t pct) {
  return (int16_t)(a + ((int32_t)(b - a) * pct) / 100);
}

static void stop_timer(void) {
  if (s_anim_timer) {
    app_timer_cancel(s_anim_timer);
    s_anim_timer = NULL;
  }
}

static void destroy_overlay(void) {
  if (s_overlay_layer) {
    layer_remove_from_parent(s_overlay_layer);
    layer_destroy(s_overlay_layer);
    s_overlay_layer = NULL;
  }
  if (s_title_font) {
    fonts_unload_custom_font(s_title_font);
    s_title_font = NULL;
  }
}

static void draw_sparkle(GContext *ctx, int16_t x, int16_t y, int16_t arm, GColor col) {
  if (arm <= 0) return;
  if (arm <= 1) {
    graphics_context_set_fill_color(ctx, col);
    graphics_fill_circle(ctx, GPoint(x, y), 1);
    return;
  }
  graphics_context_set_stroke_color(ctx, col);
  graphics_context_set_stroke_width(ctx, (arm >= 4) ? 2 : 1);
  graphics_draw_line(ctx, GPoint((int16_t)(x - arm), y), GPoint((int16_t)(x + arm), y));
  graphics_draw_line(ctx, GPoint(x, (int16_t)(y - arm)), GPoint(x, (int16_t)(y + arm)));
}

static void draw_filled_taper_neck(GContext *ctx, int16_t cx, int16_t top_y,
                                   int16_t bot_y, int16_t top_half, int16_t bot_half,
                                   GColor fill) {
  int16_t h = (int16_t)(bot_y - top_y);
  if (h <= 0) return;
  graphics_context_set_fill_color(ctx, fill);
  for (int16_t i = 0; i <= h; i++) {
    int16_t half = (int16_t)(top_half + (((int32_t)(bot_half - top_half) * i) / h));
    graphics_fill_rect(ctx, GRect((int16_t)(cx - half), (int16_t)(top_y + i),
                                  (int16_t)(half * 2 + 1), 1), 0, GCornerNone);
  }
}

static void draw_bulb_icon(GContext *ctx, int16_t cx, int16_t bulb_cy, int16_t bulb_r,
                           bool large, GColor fill, GColor stroke, bool show_details) {
  if (bulb_r <= 0) return;
  if (bulb_r <= 7) {
    graphics_context_set_fill_color(ctx, fill);
    graphics_fill_circle(ctx, GPoint(cx, bulb_cy), bulb_r);
    graphics_context_set_stroke_color(ctx, stroke);
    graphics_context_set_stroke_width(ctx, 2);
    graphics_draw_circle(ctx, GPoint(cx, bulb_cy), bulb_r);
    return;
  }

  int16_t sw = large ? 4 : 3;
  // Smooth pear-shaped neck + white glass bulb
  int16_t join_y = (int16_t)(bulb_cy + (bulb_r * 68) / 100);
  int16_t join_half = (int16_t)((bulb_r * 68) / 100);
  int16_t neck_half = (int16_t)((bulb_r * 44) / 100);
  int16_t neck_bot = (int16_t)(bulb_cy + (bulb_r * 116) / 100);

  graphics_context_set_fill_color(ctx, fill);
  graphics_fill_circle(ctx, GPoint(cx, bulb_cy), bulb_r);
  draw_filled_taper_neck(ctx, cx, (int16_t)(join_y - 2), neck_bot,
                         (int16_t)(join_half - 1), neck_half, fill);

  graphics_context_set_stroke_color(ctx, stroke);
  graphics_context_set_stroke_width(ctx, sw);
  graphics_draw_circle(ctx, GPoint(cx, bulb_cy), bulb_r);

  // Re-clear interior neck seam cleanly so outline reads as one continuous pear doodle
  draw_filled_taper_neck(ctx, cx, (int16_t)(join_y - (large ? 3 : 2)), (int16_t)(neck_bot - 1),
                         (int16_t)(join_half - (large ? 2 : 1)),
                         (int16_t)(neck_half > 1 ? neck_half - 1 : 1), fill);

  graphics_context_set_stroke_color(ctx, stroke);
  graphics_context_set_stroke_width(ctx, sw);
  graphics_draw_line(ctx, GPoint((int16_t)(cx - join_half), (int16_t)(join_y - 1)),
                     GPoint((int16_t)(cx - neck_half), neck_bot));
  graphics_draw_line(ctx, GPoint((int16_t)(cx + join_half), (int16_t)(join_y - 1)),
                     GPoint((int16_t)(cx + neck_half), neck_bot));
  graphics_draw_line(ctx, GPoint((int16_t)(cx - neck_half), neck_bot),
                     GPoint((int16_t)(cx + neck_half), neck_bot));

  if (show_details) {
    // Cute smiling V/U filament inside white glass
    int16_t fx = (int16_t)((bulb_r * 30) / 100);
    int16_t fy_top = (int16_t)(bulb_cy - (bulb_r * 8) / 100);
    int16_t fy_mid = (int16_t)(bulb_cy + (bulb_r * 24) / 100);
    graphics_context_set_stroke_color(ctx, stroke);
    graphics_context_set_stroke_width(ctx, large ? 2 : 1);
    graphics_draw_line(ctx, GPoint((int16_t)(cx - fx), fy_top), GPoint(cx, fy_mid));
    graphics_draw_line(ctx, GPoint((int16_t)(cx + fx), fy_top), GPoint(cx, fy_mid));
    graphics_draw_line(ctx, GPoint(cx, fy_mid), GPoint(cx, (int16_t)(neck_bot - 3)));

    // Minimalist rounded pill base lines below neck
    int16_t bar1_y = (int16_t)(neck_bot + (large ? 7 : 5));
    int16_t bar2_y = (int16_t)(bar1_y + (large ? 6 : 5));
    int16_t bar1_half = (int16_t)((bulb_r * 44) / 100);
    int16_t bar2_half = (int16_t)((bulb_r * 24) / 100);
    graphics_context_set_stroke_width(ctx, sw);
    graphics_draw_line(ctx, GPoint((int16_t)(cx - bar1_half), bar1_y),
                       GPoint((int16_t)(cx + bar1_half), bar1_y));
    graphics_draw_line(ctx, GPoint((int16_t)(cx - bar2_half), bar2_y),
                       GPoint((int16_t)(cx + bar2_half), bar2_y));
  }
}

static void draw_rays(GContext *ctx, int16_t cx, int16_t bulb_cy, int16_t bulb_r,
                      bool large, GColor stroke, const int16_t ray_len_pct[5]) {
  static const int8_t k_dx[5] = { -10, -7, 0, 7, 10 };
  static const int8_t k_dy[5] = { 0, -7, -10, -7, 0 };
  int16_t r_inner = (int16_t)(bulb_r + (large ? 10 : 7));
  int16_t max_len = large ? 14 : 10;
  graphics_context_set_stroke_color(ctx, stroke);
  graphics_context_set_stroke_width(ctx, large ? 4 : 3);
  for (int i = 0; i < 5; i++) {
    int16_t len = (int16_t)((max_len * ray_len_pct[i]) / 100);
    if (len <= 0) continue;
    int16_t r_outer = (int16_t)(r_inner + len);
    int16_t x0 = (int16_t)(cx + (k_dx[i] * r_inner) / 10);
    int16_t y0 = (int16_t)(bulb_cy + (k_dy[i] * r_inner) / 10);
    int16_t x1 = (int16_t)(cx + (k_dx[i] * r_outer) / 10);
    int16_t y1 = (int16_t)(bulb_cy + (k_dy[i] * r_outer) / 10);
    graphics_draw_line(ctx, GPoint(x0, y0), GPoint(x1, y1));
  }
}

static void draw_progress_capsule(GContext *ctx, int16_t cx, int16_t y, bool large,
                                  uint8_t pct, GColor border_fg, GColor fill_bg) {
  int16_t w = large ? 96 : 72;
  int16_t h = 8;
  int16_t x = (int16_t)(cx - w / 2);
  GRect outer = GRect(x, y, w, h);
  graphics_context_set_fill_color(ctx, fill_bg);
  graphics_fill_rect(ctx, outer, 4, GCornersAll);
  if (pct > 0) {
    int16_t inner_max = (int16_t)(w - 4);
    int16_t fw = (int16_t)(((int32_t)pct * inner_max) / 100);
    if (fw < 2) fw = 2;
    if (fw > inner_max) fw = inner_max;
    graphics_context_set_fill_color(ctx, border_fg);
    graphics_fill_rect(ctx, GRect((int16_t)(x + 2), (int16_t)(y + 2), fw, (int16_t)(h - 4)),
                       2, GCornersAll);
  }
  graphics_context_set_stroke_color(ctx, border_fg);
  graphics_context_set_stroke_width(ctx, 2);
  graphics_draw_round_rect(ctx, outer, 4);
}

static void overlay_update_proc(Layer *layer, GContext *ctx) {
  if (s_phase == PHASE_IDLE) return;

  GRect bounds = layer_get_bounds(layer);
  bool large = (bounds.size.w >= 200);
  int16_t cx = (int16_t)(bounds.size.w / 2);
  int16_t base_bulb_cy = (int16_t)((bounds.size.h / 2) - (large ? 28 : 22));
  int16_t base_bulb_r = large ? 25 : 19;
  int16_t base_neck_bot = (int16_t)(base_bulb_cy + (large ? 29 : 22));
  int16_t bar2_y = (int16_t)(base_neck_bot + (large ? 13 : 10));
  int16_t title_y = (int16_t)(bar2_y + (large ? 6 : 5));
  int16_t title_h = large ? 36 : 28;
  int16_t cap_y = (int16_t)(title_y + (large ? 40 : 30));

  GColor bg = PBL_IF_COLOR_ELSE(GColorYellow, GColorWhite);
  GColor fg = GColorBlack;
  GFont title_font = s_title_font
                         ? s_title_font
                         : fonts_get_system_font(large ? FONT_KEY_GOTHIC_28_BOLD : FONT_KEY_GOTHIC_18_BOLD);

  if (s_phase == PHASE_CLOSE) {
    // Persistent Accent Anchor Morph: fullscreen splash collapses cleanly into the
    // live top header bar while revealing the freshly synced checklist underneath.
    int16_t p = ease_out_pct((int16_t)(s_t / 10));
    int16_t hdr_h = ui_header_height();
    int16_t cur_h = lerp16(bounds.size.h, hdr_h, p);
    KeepTheme target = palette_for_keep_color(store_get()->active_color_id);

    // 1. Base splash curtain
    GRect curtain = GRect(0, 0, bounds.size.w, cur_h);
    graphics_context_set_fill_color(ctx, bg);
    graphics_fill_rect(ctx, curtain, 0, GCornerNone);

    // 2. Hard-edged solid color wipe into active list's header color (zero fades!)
    bool wiped = false;
#ifdef PBL_COLOR
    if (!gcolor_equal(target.header_bg, bg)) {
      int16_t wp = (p >= 65) ? 100 : (int16_t)((p * 100) / 65);
      int16_t wipe_h = (int16_t)((cur_h * wp) / 100);
      if (wipe_h > 0) {
        graphics_context_set_fill_color(ctx, target.header_bg);
        graphics_fill_rect(ctx, GRect(0, 0, bounds.size.w, wipe_h), 0, GCornerNone);
        wiped = (wp >= 50);
      }
    }
#endif
    GColor ink = wiped ? target.header_fg : fg;

    // 3. Title & progress bar slide upward and vanish cleanly before header edge hits them
    int16_t rise = (int16_t)((p * (large ? 38 : 28)) / 100);
    int16_t ty = (int16_t)(title_y - rise);
    if (ty + title_h < cur_h - 4 && p < 55) {
      graphics_context_set_text_color(ctx, ink);
      graphics_draw_text(ctx, "Keepebble", title_font,
                         GRect(4, ty, (int16_t)(bounds.size.w - 8), title_h),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    }
    int16_t cy_cap = (int16_t)(cap_y - rise);
    if (cy_cap + 8 < cur_h - 4 && p < 40) {
      draw_progress_capsule(ctx, cx, cy_cap, large, 100, ink, GColorWhite);
    }

    // 4. Retract rays during first 35% of close
    if (p < 35) {
      int16_t r_pct = (int16_t)(100 - (p * 100) / 35);
      int16_t rl[5] = { r_pct, r_pct, r_pct, r_pct, r_pct };
      int16_t bx = lerp16(cx, 15, p);
      int16_t by = lerp16(base_bulb_cy, (int16_t)((hdr_h - 2) / 2 - 3), p);
      int16_t br = lerp16(base_bulb_r, 5, p);
      draw_rays(ctx, bx, by, br, large, ink, rl);
    }

    // 5. Lightbulb shrinks smoothly into exact ui_header.c glyph position (15, mid_y - 3)
    int16_t target_by = (int16_t)((hdr_h - 2) / 2 - 3);
    int16_t bx = lerp16(cx, 15, p);
    int16_t by = lerp16(base_bulb_cy, target_by, p);
    int16_t br = lerp16(base_bulb_r, 5, p);
    bool keep_white = (!wiped && br > 7);
    draw_bulb_icon(ctx, bx, by, br, large,
                   keep_white ? GColorWhite : (wiped ? target.header_bg : bg),
                   ink, (br >= 14));

    // 6. Crisp 2px black bottom border matching ui_header.c + trailing motion ticks
#ifdef PBL_COLOR
    graphics_context_set_fill_color(ctx, GColorBlack);
    graphics_fill_rect(ctx, GRect(0, (int16_t)(cur_h - 2), bounds.size.w, 2), 0, GCornerNone);
#else
    graphics_context_set_fill_color(ctx, GColorBlack);
    graphics_fill_rect(ctx, GRect(0, (int16_t)(cur_h - 2), bounds.size.w, 2), 0, GCornerNone);
#endif
    if (p >= 15 && p <= 75 && cur_h + 13 < bounds.size.h) {
      graphics_context_set_stroke_color(ctx, GColorBlack);
      graphics_context_set_stroke_width(ctx, 2);
      int16_t m0 = (int16_t)(cur_h + 4);
      int16_t m1 = (int16_t)(cur_h + 12);
      graphics_draw_line(ctx, GPoint((int16_t)(cx - (large ? 44 : 30)), m0),
                         GPoint((int16_t)(cx - (large ? 44 : 30)), (int16_t)(m1 - 2)));
      graphics_draw_line(ctx, GPoint(cx, m0), GPoint(cx, m1));
      graphics_draw_line(ctx, GPoint((int16_t)(cx + (large ? 44 : 30)), m0),
                         GPoint((int16_t)(cx + (large ? 44 : 30)), (int16_t)(m1 - 2)));
    }
    return;
  }

  // Fullscreen crisp splash backdrop (PHASE_INTRO, PHASE_SYNCING, PHASE_CELEBRATE)
  graphics_context_set_fill_color(ctx, bg);
  graphics_fill_rect(ctx, bounds, 0, GCornerNone);

  int16_t bulb_cy = base_bulb_cy;
  int16_t bulb_r = base_bulb_r;
  bool show_details = false;
  int16_t ray_len[5] = { 0, 0, 0, 0, 0 };
  int16_t title_dy = 0;
  bool draw_title = false;
  bool draw_sparks = false;
  int16_t spark_arm = 0;
  bool celebrate_sparks = false;

  if (s_phase == PHASE_INTRO) {
    if (s_t < 180) {
      // Beat 1: Playful geometric dot seed anticipation blink (4 -> 8 -> 5)
      int16_t dp = (int16_t)((s_t * 100) / 180);
      int16_t dot_r = (dp < 55) ? lerp16(4, 8, ease_out_pct((int16_t)((dp * 100) / 55)))
                                : lerp16(8, 5, (int16_t)(((dp - 55) * 100) / 45));
      graphics_context_set_fill_color(ctx, fg);
      graphics_fill_circle(ctx, GPoint(cx, base_bulb_cy), dot_r);
    } else if (s_t < 520) {
      // Beat 2: Bulb springs open from dot with +14% mechanical overshoot
      int16_t bp = (int16_t)(((s_t - 180) * 100) / 340);
      int16_t peak_r = large ? 28 : 22;
      int16_t reb_r = large ? 23 : 17;
      if (bp < 45) {
        bulb_r = lerp16(4, peak_r, ease_out_pct((int16_t)((bp * 100) / 45)));
      } else if (bp < 75) {
        bulb_r = lerp16(peak_r, reb_r, (int16_t)(((bp - 45) * 100) / 30));
      } else {
        bulb_r = lerp16(reb_r, base_bulb_r, (int16_t)(((bp - 75) * 100) / 25));
      }
      show_details = (bp >= 35);
    } else {
      show_details = true;
      // Beat 3: 5 rays pop clockwise (t = 520, 600, 680, 760, 840) with overshoot
      for (int i = 0; i < 5; i++) {
        int16_t rt = (int16_t)(s_t - (520 + i * 80));
        if (rt <= 0) {
          ray_len[i] = 0;
        } else if (rt < 90) {
          ray_len[i] = lerp16(0, 128, ease_out_pct((int16_t)((rt * 100) / 90)));
        } else if (rt < 160) {
          ray_len[i] = lerp16(128, 100, (int16_t)(((rt - 90) * 100) / 70));
        } else {
          ray_len[i] = 100;
        }
      }
      if (s_t >= 760) {
        draw_sparks = true;
        int16_t sp = (int16_t)(((s_t - 760) * 100) / 240);
        spark_arm = (sp < 50) ? (int16_t)(2 + (sp * 3) / 50) : (int16_t)(5 - ((sp - 50) * 2) / 50);
      }
    }

    // Crisp upward title slide under hard-edged mask strip (zero fade!)
    if (s_t >= 300) {
      draw_title = true;
      if (s_t < 520) {
        int16_t tp = ease_out_pct((int16_t)(((s_t - 300) * 100) / 220));
        title_dy = lerp16(18, 0, tp);
      }
    }
  } else if (s_phase == PHASE_SYNCING) {
    show_details = true;
    draw_title = true;
    // Gentle cheerful bob (±2px) + clockwise ray twinkle wave
    uint8_t bob_phase = (uint8_t)((s_loop_tick / 5) & 7);
    static const int8_t k_bob[8] = { 0, -1, -2, -1, 0, 1, 2, 1 };
    bulb_cy = (int16_t)(base_bulb_cy + k_bob[bob_phase]);

    uint8_t wave_idx = (uint8_t)((s_loop_tick / 6) % 5);
    for (int i = 0; i < 5; i++) {
      ray_len[i] = (i == wave_idx) ? 132 : 100;
    }
    draw_sparks = true;
    spark_arm = (int16_t)(((s_loop_tick / 8) & 1) ? 4 : 2);
  } else if (s_phase == PHASE_CELEBRATE) {
    show_details = true;
    draw_title = true;
    int16_t cp = (int16_t)(s_t / 10);
    int16_t boost = (cp < 55) ? lerp16(0, 12, ease_out_pct((int16_t)((cp * 100) / 55)))
                              : lerp16(12, 0, (int16_t)(((cp - 55) * 100) / 45));
    bulb_r = (int16_t)(base_bulb_r + (base_bulb_r * boost) / 100);
    for (int i = 0; i < 5; i++) {
      ray_len[i] = (cp < 60) ? 140 : 112;
    }
    draw_sparks = true;
    celebrate_sparks = true;
    spark_arm = (cp < 60) ? 5 : 3;
  }

  if (s_phase != PHASE_INTRO || s_t >= 180) {
    draw_rays(ctx, cx, bulb_cy, bulb_r, large, fg, ray_len);
    draw_bulb_icon(ctx, cx, bulb_cy, bulb_r, large, GColorWhite, fg, show_details);
  }

  if (draw_sparks && spark_arm > 0) {
    int16_t sx = (int16_t)(base_bulb_r + (large ? 28 : 20));
    int16_t sy = (int16_t)(base_bulb_cy - (large ? 26 : 19));
    bool alt = (s_phase == PHASE_SYNCING && ((s_loop_tick / 12) & 1) != 0);
    draw_sparkle(ctx, (int16_t)(cx - sx), (int16_t)(sy + (alt ? 6 : 0)), spark_arm, fg);
    draw_sparkle(ctx, (int16_t)(cx + sx), (int16_t)(sy + (alt ? 0 : 6)),
                 (int16_t)(spark_arm > 2 ? spark_arm - 1 : spark_arm), fg);
    if (celebrate_sparks) {
      draw_sparkle(ctx, (int16_t)(cx - sx + 4), (int16_t)(base_bulb_cy + (large ? 18 : 13)), 3, fg);
      draw_sparkle(ctx, (int16_t)(cx + sx - 4), (int16_t)(base_bulb_cy + (large ? 16 : 12)), 4, fg);
    }
  }

  if (draw_title) {
    graphics_context_set_text_color(ctx, fg);
    graphics_draw_text(ctx, "Keepebble", title_font,
                       GRect(4, (int16_t)(title_y + title_dy), (int16_t)(bounds.size.w - 8), title_h),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    // Hard-edged mask below title slot so sliding text emerges crisply (zero fade)
    graphics_context_set_fill_color(ctx, bg);
    graphics_fill_rect(ctx, GRect(0, (int16_t)(title_y + title_h), bounds.size.w, 22), 0, GCornerNone);
  }

  if (s_phase != PHASE_INTRO || s_t >= 260) {
    draw_progress_capsule(ctx, cx, cap_y, large,
                          (s_phase == PHASE_CELEBRATE) ? 100 : s_disp_pct,
                          fg, GColorWhite);
  }
}

static void finish_close(void) {
  stop_timer();
  bool should_cancel = s_pending_cancel;
  LoadingCancelCallback cb = s_on_cancel;
  s_phase = PHASE_IDLE;
  s_pending_cancel = false;
  destroy_overlay();
  ui_list_restore_click_config();
  if (should_cancel && cb) {
    cb();
  }
}

static void start_close(bool from_cancel) {
  if (s_phase == PHASE_CLOSE || s_phase == PHASE_IDLE) return;
  s_phase = PHASE_CLOSE;
  s_t = 0;
  s_disp_pct = 100;
  if (from_cancel) {
    s_pending_cancel = true;
  }
  if (s_overlay_layer) {
    layer_mark_dirty(s_overlay_layer);
  }
}

static void anim_timer_cb(void *ctx) {
  (void)ctx;
  s_anim_timer = NULL;
  if (s_phase == PHASE_IDLE) return;

  s_elapsed_ms += ANIM_MS;

  // Smoothly ease displayed capsule fill toward max(real sync progress, slow creep)
  if (s_phase == PHASE_INTRO || s_phase == PHASE_SYNCING) {
    uint8_t creep = (uint8_t)((s_elapsed_ms * 85UL) / 5000UL);
    if (creep > 85) creep = 85;
    uint8_t target = s_sync_done ? 100 : ((s_sync_pct > creep) ? s_sync_pct : creep);
    if (s_disp_pct < target) {
      uint8_t delta = (uint8_t)(target - s_disp_pct);
      uint8_t step = s_sync_done ? 12 : (uint8_t)((delta + 3) / 4);
      if (step < 1) step = 1;
      uint16_t next = (uint16_t)(s_disp_pct + step);
      s_disp_pct = (next > target) ? target : (uint8_t)next;
    }
  }

  switch (s_phase) {
    case PHASE_INTRO: {
      int16_t step = s_sync_done ? INTRO_STEP_FAST : INTRO_STEP_NORMAL;
      s_t = (int16_t)(s_t + step);
      if (s_t >= 1000) {
        s_t = 0;
        if (s_sync_done) {
          s_phase = PHASE_CELEBRATE;
          s_disp_pct = 100;
        } else {
          s_phase = PHASE_SYNCING;
          s_loop_tick = 0;
        }
      }
      break;
    }
    case PHASE_SYNCING: {
      s_loop_tick++;
      if (s_sync_done) {
        s_phase = PHASE_CELEBRATE;
        s_t = 0;
        s_disp_pct = 100;
      } else if (s_elapsed_ms >= STARTUP_SAFETY_TIMEOUT_MS) {
        start_close(true);
      }
      break;
    }
    case PHASE_CELEBRATE: {
      s_t = (int16_t)(s_t + CELEBRATE_STEP);
      if (s_t >= 1000) {
        start_close(false);
      }
      break;
    }
    case PHASE_CLOSE: {
      s_t = (int16_t)(s_t + CLOSE_STEP);
      if (s_t >= 1000) {
        finish_close();
        return;
      }
      break;
    }
    default:
      return;
  }

  if (s_overlay_layer) {
    layer_mark_dirty(s_overlay_layer);
  }
  s_anim_timer = app_timer_register(ANIM_MS, anim_timer_cb, NULL);
}

static void back_click_cb(ClickRecognizerRef recognizer, void *context) {
  (void)recognizer;
  (void)context;
  start_close(true);
}

static void noop_click_cb(ClickRecognizerRef recognizer, void *context) {
  (void)recognizer;
  (void)context;
}

static void loading_click_config_provider(void *context) {
  (void)context;
  window_single_click_subscribe(BUTTON_ID_BACK, back_click_cb);
  window_single_click_subscribe(BUTTON_ID_SELECT, noop_click_cb);
  window_single_click_subscribe(BUTTON_ID_UP, noop_click_cb);
  window_single_click_subscribe(BUTTON_ID_DOWN, noop_click_cb);
}

static void mount_overlay_on_host(void) {
  if (!s_host_window || s_overlay_layer) return;
  Layer *root = window_get_root_layer(s_host_window);
  GRect bounds = layer_get_bounds(root);
  if (!s_title_font) {
    s_title_font = fonts_load_custom_font(
        resource_get_handle((bounds.size.w >= 200) ? RESOURCE_ID_FONT_TITLE_30
                                                   : RESOURCE_ID_FONT_TITLE_22));
  }
  s_overlay_layer = layer_create(bounds);
  layer_set_update_proc(s_overlay_layer, overlay_update_proc);
  layer_add_child(root, s_overlay_layer);
  window_set_click_config_provider(s_host_window, loading_click_config_provider);
}

void ui_loading_attach_to_window(Window *window) {
  s_host_window = window;
  if (s_phase != PHASE_IDLE) {
    mount_overlay_on_host();
  }
}

void ui_loading_detach_from_window(Window *window) {
  if (window != s_host_window) return;
  stop_timer();
  destroy_overlay();
  s_host_window = NULL;
  s_phase = PHASE_IDLE;
  s_pending_cancel = false;
}

void ui_loading_show(LoadingCancelCallback on_cancel) {
  s_on_cancel = on_cancel;
  s_phase = PHASE_INTRO;
  s_t = 0;
  s_loop_tick = 0;
  s_elapsed_ms = 0;
  s_sync_pct = 8;
  s_disp_pct = 0;
  s_sync_done = false;
  s_pending_cancel = false;

  mount_overlay_on_host();
  if (s_overlay_layer) {
    layer_mark_dirty(s_overlay_layer);
  }
  stop_timer();
  s_anim_timer = app_timer_register(ANIM_MS, anim_timer_cb, NULL);
}

void ui_loading_notify_progress(uint8_t pct) {
  if (s_phase == PHASE_IDLE || s_phase == PHASE_CLOSE) return;
  if (pct > 100) pct = 100;
  if (pct > s_sync_pct) {
    s_sync_pct = pct;
  }
}

void ui_loading_notify_sync_done(void) {
  s_sync_done = true;
  s_sync_pct = 100;
  if (s_phase == PHASE_SYNCING) {
    s_phase = PHASE_CELEBRATE;
    s_t = 0;
    s_disp_pct = 100;
    if (s_overlay_layer) {
      layer_mark_dirty(s_overlay_layer);
    }
  }
}

void ui_loading_hide(void) {
  stop_timer();
  bool was_active = (s_phase != PHASE_IDLE || s_overlay_layer != NULL);
  s_phase = PHASE_IDLE;
  s_pending_cancel = false;
  destroy_overlay();
  if (was_active) {
    ui_list_restore_click_config();
  }
}

bool ui_loading_is_visible(void) {
  return (s_phase != PHASE_IDLE);
}

void ui_loading_deinit(void) {
  stop_timer();
  s_phase = PHASE_IDLE;
  s_pending_cancel = false;
  destroy_overlay();
  s_host_window = NULL;
  s_on_cancel = NULL;
}
