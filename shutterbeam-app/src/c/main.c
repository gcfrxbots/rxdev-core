#include <pebble.h>
#include <stdio.h>
#include <string.h>
#include "comm.h"
#include "decoder.h"
#include "protocol.h"

#define PERSIST_KEY_PRESET 1
#define FLASH_DURATION_MS  220
#define BANNER_DURATION_MS 1800
#define GUIDE_DURATION_MS  7000
#define BACKLIGHT_IDLE_MS  5000
#define ANIM_TICK_MS       30
#define ROT_ANIM_TICKS     22   // ~660 ms crisp ease-out rotation transition
#define FLASH_ANIM_TICKS   66   // ~1980 ms (~2 s) Flash ON/OFF confirmation animation

static Window *s_window = NULL;
static Layer *s_view_layer = NULL;

static uint8_t s_preset = PRESET_ADAPTIVE_CRISP;
static bool s_flash_active = false;
static bool s_camera_closed = false;
static bool s_show_guide = false;
static bool s_backlight_held = false;
static uint8_t s_countdown_sec = 0;
static char s_banner_text[44] = "";

// Orientation & rotation animation state
static uint8_t s_orientation = ORIENT_PORTRAIT;
static bool s_rot_anim_active = false;
static uint8_t s_rot_anim_tick = 0;
static bool s_rot_to_landscape = false;
static int8_t s_rot_spin_dir = 1;

// 2-second Flash ON/OFF animation state
static bool s_flash_anim_active = false;
static bool s_flash_anim_on = false;
static uint8_t s_flash_anim_tick = 0;

// Reusable static GPath for the vector lightning bolt (zero per-frame allocations)
static const GPoint s_bolt_base[6] = {
  {   3, -24 },
  { -13,   2 },
  {  -2,   2 },
  {  -5,  24 },
  {  13,  -4 },
  {   2,  -4 },
};
static GPoint s_bolt_pts[6];
static GPathInfo s_bolt_info = {
  .num_points = 6,
  .points = s_bolt_pts,
};
static GPath *s_bolt_path = NULL;

static AppTimer *s_flash_timer = NULL;
static AppTimer *s_banner_timer = NULL;
static AppTimer *s_countdown_timer = NULL;
static AppTimer *s_guide_timer = NULL;
static AppTimer *s_backlight_timer = NULL;
static AppTimer *s_anim_timer = NULL;

static const uint32_t s_snap_vibe_seg[] = { 35, 35, 45 };
static const VibePattern s_snap_vibe = {
  .durations = s_snap_vibe_seg,
  .num_segments = ARRAY_LENGTH(s_snap_vibe_seg),
};

static const uint32_t s_tick_vibe_seg[] = { 25 };
static const VibePattern s_tick_vibe = {
  .durations = s_tick_vibe_seg,
  .num_segments = ARRAY_LENGTH(s_tick_vibe_seg),
};

static const uint32_t s_flash_on_vibe_seg[] = { 28, 30, 38 };
static const VibePattern s_flash_on_vibe = {
  .durations = s_flash_on_vibe_seg,
  .num_segments = ARRAY_LENGTH(s_flash_on_vibe_seg),
};

static int16_t clamp16(int16_t v, int16_t lo, int16_t hi) {
  if (v < lo) return lo;
  if (v > hi) return hi;
  return v;
}

// Steep cubic ease-out: 0..100 -> 0..100
static int16_t ease_out_pct(int16_t t) {
  if (t <= 0) return 0;
  if (t >= 100) return 100;
  int32_t inv = 100 - t;
  return (int16_t)(100 - (inv * inv * inv) / 10000);
}

// Icon springy overshoot: ramps up to ~110% then settles back to 100%
static int16_t overshoot_scale_pct(int16_t t) {
  if (t <= 0) return 0;
  if (t >= 100) return 100;
  if (t < 65) {
    return (int16_t)((t * 112) / 65);
  }
  return (int16_t)(112 - ((t - 65) * 12) / 35);
}

static void stop_anim_timer_if_idle(void) {
  if (!s_rot_anim_active && !s_flash_anim_active && s_anim_timer) {
    app_timer_cancel(s_anim_timer);
    s_anim_timer = NULL;
  }
}

static void anim_timer_cb(void *ctx) {
  (void)ctx;
  s_anim_timer = NULL;
  bool any = false;

  if (s_rot_anim_active) {
    s_rot_anim_tick++;
    if (s_rot_anim_tick >= ROT_ANIM_TICKS) {
      s_rot_anim_active = false;
    } else {
      any = true;
    }
  }

  if (s_flash_anim_active) {
    s_flash_anim_tick++;
    if (s_flash_anim_tick >= FLASH_ANIM_TICKS) {
      s_flash_anim_active = false;
    } else {
      any = true;
    }
  }

  if (s_view_layer) {
    layer_mark_dirty(s_view_layer);
  }
  if (any) {
    s_anim_timer = app_timer_register(ANIM_TICK_MS, anim_timer_cb, NULL);
  }
}

static void ensure_anim_timer(void) {
  if (!s_anim_timer && (s_rot_anim_active || s_flash_anim_active)) {
    s_anim_timer = app_timer_register(ANIM_TICK_MS, anim_timer_cb, NULL);
  }
}

static void clear_banner(void) {
  if (s_banner_timer) {
    app_timer_cancel(s_banner_timer);
    s_banner_timer = NULL;
  }
  s_banner_text[0] = '\0';
}

static void trigger_orientation_anim(uint8_t next_orient, bool vibe) {
  if (next_orient > ORIENT_LANDSCAPE_RIGHT) next_orient = ORIENT_PORTRAIT;
  if (next_orient == s_orientation) return;

  bool prev_land = (s_orientation != ORIENT_PORTRAIT);
  bool next_land = (next_orient != ORIENT_PORTRAIT);
  s_rot_spin_dir = (next_orient == ORIENT_LANDSCAPE_RIGHT) ? 1 : -1;
  if (prev_land && !next_land) {
    s_rot_spin_dir = (s_orientation == ORIENT_LANDSCAPE_RIGHT) ? -1 : 1;
  }

  s_orientation = next_orient;
  s_rot_to_landscape = next_land;
  s_rot_anim_tick = 0;
  s_rot_anim_active = true;
  if (vibe && !s_camera_closed) {
    vibes_enqueue_custom_pattern(s_tick_vibe);
  }
  ensure_anim_timer();
  if (s_view_layer) layer_mark_dirty(s_view_layer);
}

static void trigger_flash_anim(bool flash_on) {
  clear_banner();
  s_flash_anim_on = flash_on;
  s_flash_anim_tick = 0;
  s_flash_anim_active = true;
  vibes_enqueue_custom_pattern(flash_on ? s_flash_on_vibe : s_tick_vibe);
  ensure_anim_timer();
  if (s_view_layer) layer_mark_dirty(s_view_layer);
}

static void flash_timer_cb(void *ctx) {
  (void)ctx;
  s_flash_timer = NULL;
  s_flash_active = false;
  if (s_view_layer) layer_mark_dirty(s_view_layer);
}

static void banner_timer_cb(void *ctx) {
  (void)ctx;
  s_banner_timer = NULL;
  s_banner_text[0] = '\0';
  if (s_view_layer) layer_mark_dirty(s_view_layer);
}

static void guide_timer_cb(void *ctx) {
  (void)ctx;
  s_guide_timer = NULL;
  s_show_guide = false;
  if (s_view_layer) layer_mark_dirty(s_view_layer);
}

static void backlight_timer_cb(void *ctx) {
  (void)ctx;
  s_backlight_timer = NULL;
  if (s_backlight_held) {
    light_enable(false);
    s_backlight_held = false;
  }
}

static void set_backlight_hold(bool hold) {
  if (s_backlight_timer) {
    app_timer_cancel(s_backlight_timer);
    s_backlight_timer = NULL;
  }
  if (hold != s_backlight_held) {
    light_enable(hold);
    s_backlight_held = hold;
  }
  if (hold) {
    s_backlight_timer = app_timer_register(BACKLIGHT_IDLE_MS, backlight_timer_cb, NULL);
  }
}

static void hide_guide(void) {
  s_show_guide = false;
  if (s_guide_timer) {
    app_timer_cancel(s_guide_timer);
    s_guide_timer = NULL;
  }
}

static void show_banner(const char *msg) {
  if (!msg) return;
  strncpy(s_banner_text, msg, sizeof(s_banner_text) - 1);
  s_banner_text[sizeof(s_banner_text) - 1] = '\0';
  if (s_banner_timer) app_timer_cancel(s_banner_timer);
  s_banner_timer = app_timer_register(BANNER_DURATION_MS, banner_timer_cb, NULL);
  if (s_view_layer) layer_mark_dirty(s_view_layer);
}

static void fire_immediate_shutter(void) {
  s_flash_active = true;
  if (s_flash_timer) app_timer_cancel(s_flash_timer);
  s_flash_timer = app_timer_register(FLASH_DURATION_MS, flash_timer_cb, NULL);
  vibes_enqueue_custom_pattern(s_snap_vibe);
  comm_send_shutter(0);
  show_banner("Snap!");
}

static void countdown_timer_cb(void *ctx) {
  (void)ctx;
  s_countdown_timer = NULL;
  if (s_camera_closed) {
    s_countdown_sec = 0;
    if (s_view_layer) layer_mark_dirty(s_view_layer);
    return;
  }
  if (s_countdown_sec <= 1) {
    s_countdown_sec = 0;
    fire_immediate_shutter();
    return;
  }
  s_countdown_sec--;
  vibes_enqueue_custom_pattern(s_tick_vibe);
  if (s_view_layer) layer_mark_dirty(s_view_layer);
  s_countdown_timer = app_timer_register(1000, countdown_timer_cb, NULL);
}

static void draw_camera_closed_view(GContext *ctx, GRect bounds) {
  GColor bg = GColorFromRGB(0x26, 0x26, 0x26);
  graphics_context_set_fill_color(ctx, bg);
  graphics_fill_rect(ctx, bounds, 0, GCornerNone);

  int16_t cx = bounds.size.w / 2;
  int16_t cy = bounds.size.h / 2 - 26;

  // Viewfinder top hump
  GRect hump = GRect(cx - 14, cy - 26, 28, 10);
  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_fill_rect(ctx, hump, 3, GCornersTop);

  // Camera body
  GRect body = GRect(cx - 32, cy - 18, 64, 42);
  graphics_fill_rect(ctx, body, 7, GCornersAll);

  // Outer dark lens cut + white lens ring + dark inner lens dot
  graphics_context_set_fill_color(ctx, bg);
  graphics_fill_circle(ctx, GPoint(cx, cy + 3), 13);
  graphics_context_set_stroke_color(ctx, GColorWhite);
  graphics_context_set_stroke_width(ctx, 2);
  graphics_draw_circle(ctx, GPoint(cx, cy + 3), 8);

  // Flash dot in upper-right of camera body
  graphics_context_set_fill_color(ctx, bg);
  graphics_fill_circle(ctx, GPoint(cx + 21, cy - 9), 3);

  // Bold diagonal slash with charcoal halo separating it cleanly from the white camera icon
  GPoint slash_a = GPoint(cx - 30, cy + 28);
  GPoint slash_b = GPoint(cx + 30, cy - 28);
  graphics_context_set_stroke_color(ctx, bg);
  graphics_context_set_stroke_width(ctx, 9);
  graphics_draw_line(ctx, slash_a, slash_b);
  graphics_context_set_stroke_color(ctx, GColorRed);
  graphics_context_set_stroke_width(ctx, 5);
  graphics_draw_line(ctx, slash_a, slash_b);

  graphics_context_set_text_color(ctx, GColorWhite);
  graphics_draw_text(ctx, "Camera Closed", fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                     GRect(10, cy + 38, bounds.size.w - 20, 30),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
  graphics_context_set_text_color(ctx, GColorLightGray);
  graphics_draw_text(ctx, "SELECT to reopen camera", fonts_get_system_font(FONT_KEY_GOTHIC_14),
                     GRect(10, cy + 72, bounds.size.w - 20, 20),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
}

static void draw_guide_pill(GContext *ctx, GRect box) {
  graphics_context_set_fill_color(ctx, GColorBlack);
  graphics_fill_rect(ctx, box, 6, GCornersAll);
  graphics_context_set_stroke_color(ctx, GColorRed);
  graphics_context_set_stroke_width(ctx, 2);
  graphics_draw_round_rect(ctx, box, 6);
}

static void draw_button_guide(GContext *ctx, GRect bounds) {
  GFont label_font = fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD);

  // BACK button guide (top-left): left arrow + "Exit"
  GRect back_box = GRect(4, 24, 68, 28);
  draw_guide_pill(ctx, back_box);
  graphics_context_set_stroke_color(ctx, GColorWhite);
  graphics_context_set_stroke_width(ctx, 2);
  int16_t by = back_box.origin.y + 14;
  graphics_draw_line(ctx, GPoint(13, by), GPoint(24, by));
  graphics_draw_line(ctx, GPoint(13, by), GPoint(18, by - 4));
  graphics_draw_line(ctx, GPoint(13, by), GPoint(18, by + 4));
  graphics_context_set_text_color(ctx, GColorWhite);
  graphics_draw_text(ctx, "Exit", label_font,
                     GRect(28, back_box.origin.y + 5, 36, 18),
                     GTextOverflowModeFill, GTextAlignmentLeft, NULL);

  // UP button guide (top-right): "Flip / Flash" + circular flip arrows
  GRect up_box = GRect(bounds.size.w - 114, 24, 110, 28);
  draw_guide_pill(ctx, up_box);
  graphics_context_set_text_color(ctx, GColorWhite);
  graphics_draw_text(ctx, "Flip / Flash", label_font,
                     GRect(up_box.origin.x + 8, up_box.origin.y + 5, 72, 18),
                     GTextOverflowModeFill, GTextAlignmentLeft, NULL);
  int16_t fx = up_box.origin.x + 92;
  int16_t fy = up_box.origin.y + 14;
  graphics_context_set_stroke_color(ctx, GColorWhite);
  graphics_context_set_stroke_width(ctx, 2);
  graphics_draw_circle(ctx, GPoint(fx, fy), 6);
  graphics_draw_line(ctx, GPoint(fx + 3, fy - 7), GPoint(fx + 7, fy - 3));
  graphics_draw_line(ctx, GPoint(fx - 7, fy + 3), GPoint(fx - 3, fy + 7));

  // SELECT button guide (middle-right): "Snap / 3s" + shutter circle-in-camera icon
  GRect sel_box = GRect(bounds.size.w - 108, (bounds.size.h / 2) - 15, 104, 30);
  draw_guide_pill(ctx, sel_box);
  graphics_context_set_text_color(ctx, GColorWhite);
  graphics_draw_text(ctx, "Snap / 3s", label_font,
                     GRect(sel_box.origin.x + 8, sel_box.origin.y + 6, 66, 18),
                     GTextOverflowModeFill, GTextAlignmentLeft, NULL);
  int16_t sx = sel_box.origin.x + 84;
  int16_t sy = sel_box.origin.y + 15;
  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_fill_rect(ctx, GRect(sx - 9, sy - 6, 18, 13), 2, GCornersAll);
  graphics_context_set_fill_color(ctx, GColorRed);
  graphics_fill_circle(ctx, GPoint(sx, sy), 4);

  // DOWN button guide (bottom-right): "Hide" + larger circle-less "?"
  GRect dn_box = GRect(bounds.size.w - 82, bounds.size.h - 52, 78, 28);
  draw_guide_pill(ctx, dn_box);
  graphics_context_set_text_color(ctx, GColorWhite);
  graphics_draw_text(ctx, "Hide", label_font,
                     GRect(dn_box.origin.x + 12, dn_box.origin.y + 5, 36, 18),
                     GTextOverflowModeFill, GTextAlignmentLeft, NULL);
  graphics_draw_text(ctx, "?", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                     GRect(dn_box.origin.x + 50, dn_box.origin.y + 1, 20, 22),
                     GTextOverflowModeFill, GTextAlignmentCenter, NULL);
}

static void draw_outlined_text(GContext *ctx, const char *text, GFont font, GRect rect,
                               GTextAlignment align) {
  static const int8_t dx[8] = { -1, 0, 1, -1, 1, -1, 0, 1 };
  static const int8_t dy[8] = { -1, -1, -1, 0, 0, 1, 1, 1 };

  graphics_context_set_text_color(ctx, GColorBlack);
  for (int i = 0; i < 8; i++) {
    GRect off = GRect(rect.origin.x + dx[i], rect.origin.y + dy[i], rect.size.w, rect.size.h);
    graphics_draw_text(ctx, text, font, off, GTextOverflowModeFill, align, NULL);
  }
  graphics_context_set_text_color(ctx, GColorWhite);
  graphics_draw_text(ctx, text, font, rect, GTextOverflowModeFill, align, NULL);
}

static void draw_mini_hint_icon(GContext *ctx, GRect bounds) {
  draw_outlined_text(ctx, "?", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                     GRect(bounds.size.w - 22, bounds.size.h - 24, 18, 22),
                     GTextAlignmentCenter);
}

static void draw_corner_brackets(GContext *ctx, GRect r, int16_t len, int16_t width, GColor color) {
  int16_t x0 = r.origin.x;
  int16_t y0 = r.origin.y;
  int16_t x1 = (int16_t)(r.origin.x + r.size.w - 1);
  int16_t y1 = (int16_t)(r.origin.y + r.size.h - 1);
  graphics_context_set_stroke_color(ctx, color);
  graphics_context_set_stroke_width(ctx, width);
  graphics_draw_line(ctx, GPoint(x0, y0), GPoint(x0 + len, y0));
  graphics_draw_line(ctx, GPoint(x0, y0), GPoint(x0, y0 + len));
  graphics_draw_line(ctx, GPoint(x1, y0), GPoint(x1 - len, y0));
  graphics_draw_line(ctx, GPoint(x1, y0), GPoint(x1, y0 + len));
  graphics_draw_line(ctx, GPoint(x0, y1), GPoint(x0 + len, y1));
  graphics_draw_line(ctx, GPoint(x0, y1), GPoint(x0, y1 - len));
  graphics_draw_line(ctx, GPoint(x1, y1), GPoint(x1 - len, y1));
  graphics_draw_line(ctx, GPoint(x1, y1), GPoint(x1, y1 - len));
}

static GPoint rot_pt(int16_t cx, int16_t cy, int16_t px, int16_t py, int32_t sin_v, int32_t cos_v) {
  int32_t rx = ((int32_t)px * cos_v - (int32_t)py * sin_v) / TRIG_MAX_RATIO;
  int32_t ry = ((int32_t)px * sin_v + (int32_t)py * cos_v) / TRIG_MAX_RATIO;
  return GPoint((int16_t)(cx + rx), (int16_t)(cy + ry));
}

static void draw_rotation_overlay(GContext *ctx, GRect bounds) {
  GColor obsidian = GColorFromRGB(0x0C, 0x09, 0x10);
  GColor crimson = GColorFromRGB(0xAA, 0x00, 0x00);
  GColor bright_red = GColorRed;

  int16_t raw_t = (int16_t)((s_rot_anim_tick * 100) / ROT_ANIM_TICKS);
  int16_t e = ease_out_pct(raw_t);

  // Morphing viewfinder frame corners: portrait (4,4,192,220) <-> landscape (4,38,192,152)
  int16_t start_y = s_rot_to_landscape ? 4 : 38;
  int16_t end_y = s_rot_to_landscape ? 38 : 4;
  int16_t start_h = s_rot_to_landscape ? 220 : 152;
  int16_t end_h = s_rot_to_landscape ? 152 : 220;
  int16_t fy = (int16_t)(start_y + ((end_y - start_y) * e) / 100);
  int16_t fh = (int16_t)(start_h + ((end_h - start_h) * e) / 100);
  draw_corner_brackets(ctx, GRect(4, fy, bounds.size.w - 8, fh), 16, 2, bright_red);

  // Hard-edged vertical expand/collapse wipe for centered pill (zero opacity fades)
  int16_t card_w = 114;
  int16_t card_h = 94;
  int16_t wipe_pct = 100;
  if (raw_t < 18) wipe_pct = (int16_t)((raw_t * 100) / 18);
  else if (raw_t > 84) wipe_pct = (int16_t)(((100 - raw_t) * 100) / 16);
  wipe_pct = clamp16(wipe_pct, 12, 100);

  int16_t cur_h = (int16_t)((card_h * wipe_pct) / 100);
  int16_t cx = bounds.size.w / 2;
  int16_t cy = bounds.size.h / 2;
  GRect card = GRect((int16_t)(cx - card_w / 2), (int16_t)(cy - cur_h / 2), card_w, cur_h);
  graphics_context_set_fill_color(ctx, obsidian);
  graphics_fill_rect(ctx, card, 8, GCornersAll);
  graphics_context_set_stroke_color(ctx, crimson);
  graphics_context_set_stroke_width(ctx, 2);
  graphics_draw_round_rect(ctx, card, 8);

  if (cur_h < 56) return;

  // Rotating chunky vector phone outline with ~8% springy overshoot on the angle
  int16_t spin_t = clamp16((int16_t)(((raw_t - 10) * 100) / 68), 0, 100);
  int16_t ang_pct = overshoot_scale_pct(spin_t);
  int16_t start_deg = s_rot_to_landscape ? 0 : (int16_t)(s_rot_spin_dir * -90);
  int16_t delta_deg = (int16_t)(s_rot_spin_dir * 90);
  int16_t deg = (int16_t)(start_deg + (delta_deg * ang_pct) / 100);
  int32_t trig_ang = (TRIG_MAX_ANGLE * deg) / 360;
  int32_t sin_v = sin_lookup(trig_ang);
  int32_t cos_v = cos_lookup(trig_ang);

  int16_t icy = (int16_t)(cy - 10);
  int16_t hw = 14;
  int16_t hh = 22;
  GPoint c0 = rot_pt(cx, icy, -hw, -hh, sin_v, cos_v);
  GPoint c1 = rot_pt(cx, icy,  hw, -hh, sin_v, cos_v);
  GPoint c2 = rot_pt(cx, icy,  hw,  hh, sin_v, cos_v);
  GPoint c3 = rot_pt(cx, icy, -hw,  hh, sin_v, cos_v);

  graphics_context_set_antialiased(ctx, true);
  graphics_context_set_stroke_color(ctx, GColorWhite);
  graphics_context_set_stroke_width(ctx, 3);
  graphics_draw_line(ctx, c0, c1);
  graphics_draw_line(ctx, c1, c2);
  graphics_draw_line(ctx, c2, c3);
  graphics_draw_line(ctx, c3, c0);

  // Camera lens ring inside the phone + earpiece dot near the phone top
  GPoint lens = rot_pt(cx, icy, 0, 3, sin_v, cos_v);
  GPoint ear = rot_pt(cx, icy, 0, -14, sin_v, cos_v);
  graphics_context_set_stroke_color(ctx, bright_red);
  graphics_context_set_stroke_width(ctx, 2);
  graphics_draw_circle(ctx, lens, 5);
  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_fill_circle(ctx, ear, 2);

  // Curved directional arrow + staggered micro-sparkle dots
  if (raw_t >= 20 && raw_t <= 88) {
    int16_t adx = (int16_t)(s_rot_spin_dir * 32);
    int16_t bow = (int16_t)(s_rot_spin_dir * 35);
    graphics_context_set_stroke_color(ctx, bright_red);
    graphics_context_set_stroke_width(ctx, 2);
    graphics_draw_line(ctx, GPoint(cx + adx, icy - 10), GPoint(cx + bow, icy));
    graphics_draw_line(ctx, GPoint(cx + bow, icy), GPoint(cx + adx, icy + 9));
    // Clean V arrowhead at the bottom tip pointing in spin direction
    graphics_draw_line(ctx, GPoint(cx + adx, icy + 9), GPoint(cx + adx - (s_rot_spin_dir * 4), icy + 4));
    graphics_draw_line(ctx, GPoint(cx + adx, icy + 9), GPoint(cx + adx + (s_rot_spin_dir * 4), icy + 5));
  }
  if (raw_t >= 34 && raw_t <= 80) {
    graphics_context_set_fill_color(ctx, GColorWhite);
    graphics_fill_circle(ctx, GPoint(cx - 34, icy - 16), 2);
    graphics_fill_circle(ctx, GPoint(cx + 34, icy + 16), 2);
  }

  // Locked crisp label
  graphics_context_set_text_color(ctx, GColorWhite);
  graphics_draw_text(ctx, s_rot_to_landscape ? "Landscape" : "Portrait",
                     fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                     GRect(card.origin.x + 6, cy + 18, card_w - 12, 22),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
}

static void draw_diamond_pop(GContext *ctx, int16_t x, int16_t y, int16_t r, GColor color) {
  graphics_context_set_stroke_color(ctx, color);
  graphics_context_set_stroke_width(ctx, 2);
  graphics_draw_line(ctx, GPoint(x, y - r), GPoint(x, y + r));
  graphics_draw_line(ctx, GPoint(x - r, y), GPoint(x + r, y));
}

static void draw_flash_overlay(GContext *ctx, GRect bounds) {
  GColor parchment = GColorFromRGB(0xF7, 0xE5, 0xCA);
  GColor obsidian = GColorFromRGB(0x0C, 0x09, 0x10);
  GColor crimson_dark = GColorFromRGB(0x71, 0x32, 0x32);
  GColor crimson = GColorFromRGB(0xAA, 0x00, 0x00);

  uint8_t tk = s_flash_anim_tick;
  int16_t card_w = 132;
  int16_t card_h = 116;
  int16_t cx = bounds.size.w / 2;
  int16_t cy = bounds.size.h / 2;

  // Beat 1 (0..5) expand wipe, Beat 4 (59..66) collapse wipe
  int16_t wipe_pct = 100;
  if (tk < 6) {
    wipe_pct = ease_out_pct((int16_t)((tk * 100) / 5));
  } else if (tk >= 59) {
    int16_t rem = (int16_t)(FLASH_ANIM_TICKS - tk);
    wipe_pct = clamp16((int16_t)((rem * 100) / 7), 0, 100);
  }
  int16_t cur_h = clamp16((int16_t)((card_h * wipe_pct) / 100), 10, card_h);

  GRect card = GRect((int16_t)(cx - card_w / 2), (int16_t)(cy - cur_h / 2), card_w, cur_h);
  graphics_context_set_fill_color(ctx, parchment);
  graphics_fill_rect(ctx, card, 10, GCornersAll);
  graphics_context_set_stroke_color(ctx, obsidian);
  graphics_context_set_stroke_width(ctx, 3);
  graphics_draw_round_rect(ctx, card, 10);

  if (cur_h < 42) return;

  GRect inner = GRect(card.origin.x + 4, card.origin.y + 4, card.size.w - 8, card.size.h - 8);
  graphics_context_set_stroke_color(ctx, crimson_dark);
  graphics_context_set_stroke_width(ctx, 2);
  graphics_draw_round_rect(ctx, inner, 7);

  if (cur_h < 80) return;

  int16_t icy = (int16_t)(cy - 11);

  // Beat 1: centered anticipation dot seed
  if (tk < 6) {
    graphics_context_set_fill_color(ctx, s_flash_anim_on ? crimson : obsidian);
    graphics_fill_circle(ctx, GPoint(cx, icy), 5);
  } else {
    // Beat 2 (6..13): springy overshoot scale 112% -> 100% on the lightning bolt icon only
    int16_t scale_pct = 100;
    if (tk < 14) {
      scale_pct = overshoot_scale_pct((int16_t)(((tk - 5) * 100) / 8));
    } else if (s_flash_anim_on && tk >= 32 && tk <= 38) {
      // Gentle playful twinkle pulse mid-hold
      scale_pct = (tk == 35 || tk == 36) ? 108 : 103;
    }

    if (s_bolt_path) {
      for (int i = 0; i < 6; i++) {
        s_bolt_pts[i].x = (int16_t)((s_bolt_base[i].x * scale_pct) / 100);
        s_bolt_pts[i].y = (int16_t)((s_bolt_base[i].y * scale_pct) / 100);
      }
      gpath_move_to(s_bolt_path, GPoint(cx, icy));
      graphics_context_set_antialiased(ctx, true);
      graphics_context_set_fill_color(ctx, s_flash_anim_on ? crimson : GColorLightGray);
      gpath_draw_filled(ctx, s_bolt_path);
      graphics_context_set_stroke_color(ctx, obsidian);
      graphics_context_set_stroke_width(ctx, 2);
      gpath_draw_outline(ctx, s_bolt_path);
    }

    if (s_flash_anim_on) {
      // Crisp white inner sheen along the upper bolt arm
      graphics_context_set_stroke_color(ctx, GColorWhite);
      graphics_context_set_stroke_width(ctx, 2);
      graphics_draw_line(ctx, GPoint(cx, icy - 14), GPoint(cx - 6, icy - 2));

      // Beat 3: 6 staggered radial spark rays & 2 diamond micro-pops (zero yellow!)
      if (tk >= 12 && tk < 59) {
        static const int8_t rx0[6] = { -19, -21, -18, 19, 21, 18 };
        static const int8_t ry0[6] = { -13,   0,  12, -13,  0, 12 };
        static const int8_t rx1[6] = { -28, -32, -27, 28, 32, 27 };
        static const int8_t ry1[6] = { -19,   0,  18, -19,  0, 18 };
        bool twinkle = (tk >= 33 && tk <= 39);
        int16_t extra = twinkle ? 3 : 0;
        graphics_context_set_stroke_width(ctx, 2);
        for (int r = 0; r < 6; r++) {
          if (tk < (uint8_t)(12 + r)) continue;
          graphics_context_set_stroke_color(ctx, (r % 2 == 0) ? crimson : crimson_dark);
          int16_t sx0 = (int16_t)(cx + rx0[r]);
          int16_t sy0 = (int16_t)(icy + ry0[r]);
          int16_t sx1 = (int16_t)(cx + rx1[r] + (rx1[r] > 0 ? extra : -extra));
          int16_t sy1 = (int16_t)(icy + ry1[r] + (ry1[r] > 0 ? extra / 2 : (ry1[r] < 0 ? -extra / 2 : 0)));
          graphics_draw_line(ctx, GPoint(sx0, sy0), GPoint(sx1, sy1));
        }
        if (tk >= 16) {
          int16_t dr = twinkle ? 5 : 4;
          draw_diamond_pop(ctx, (int16_t)(cx - 38), (int16_t)(icy - 20), dr, crimson);
          draw_diamond_pop(ctx, (int16_t)(cx + 38), (int16_t)(icy + 18), dr, obsidian);
        }
      }
    } else {
      // OFF: bold diagonal Crimson slash with Parchment halo drawing across ticks 13..22
      if (tk >= 13 && tk < 59) {
        int16_t sp = clamp16((int16_t)(((tk - 13) * 100) / 8), 0, 100);
        int16_t se = ease_out_pct(sp);
        int16_t x0 = (int16_t)(cx - 21);
        int16_t y0 = (int16_t)(icy - 21);
        int16_t x1 = (int16_t)(x0 + (42 * se) / 100);
        int16_t y1 = (int16_t)(y0 + (42 * se) / 100);
        graphics_context_set_stroke_color(ctx, parchment);
        graphics_context_set_stroke_width(ctx, 8);
        graphics_draw_line(ctx, GPoint(x0, y0), GPoint(x1, y1));
        graphics_context_set_stroke_color(ctx, crimson);
        graphics_context_set_stroke_width(ctx, 4);
        graphics_draw_line(ctx, GPoint(x0, y0), GPoint(x1, y1));
        if (tk >= 21) {
          graphics_context_set_fill_color(ctx, crimson_dark);
          graphics_fill_circle(ctx, GPoint(x0 - 4, y0 - 4), 2);
          graphics_fill_circle(ctx, GPoint(cx + 25, icy + 25), 2);
        }
      }
    }
  }

  // Locked crisp status text
  graphics_context_set_text_color(ctx, s_flash_anim_on ? crimson : obsidian);
  graphics_draw_text(ctx, s_flash_anim_on ? "FLASH ON" : "FLASH OFF",
                     fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                     GRect(card.origin.x + 8, cy + 20, card_w - 16, 22),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

  // Thin shrinking timer bar across bottom of the card showing the 2s duration
  if (tk >= 6 && tk < 59) {
    int16_t bar_max = (int16_t)(card_w - 28);
    int16_t rem_w = (int16_t)((bar_max * (59 - tk)) / (59 - 6));
    int16_t bar_x = (int16_t)(cx - bar_max / 2);
    int16_t bar_y = (int16_t)(cy + 46);
    graphics_context_set_fill_color(ctx, GColorLightGray);
    graphics_fill_rect(ctx, GRect(bar_x, bar_y, bar_max, 4), 2, GCornersAll);
    if (rem_w > 0) {
      graphics_context_set_fill_color(ctx, s_flash_anim_on ? crimson : GColorDarkGray);
      graphics_fill_rect(ctx, GRect(bar_x, bar_y, rem_w, 4), 2, GCornersAll);
    }
  }
}

static void view_update_proc(Layer *layer, GContext *ctx) {
  GRect bounds = layer_get_bounds(layer);

  if (s_camera_closed) {
    draw_camera_closed_view(ctx, bounds);
  } else if (decoder_has_frame() && decoder_get_bitmap()) {
    graphics_draw_bitmap_in_rect(ctx, decoder_get_bitmap(), bounds);
  } else {
    // Dark RX Charcoal standby viewfinder until first frame lands
    graphics_context_set_fill_color(ctx, GColorFromRGB(0x26, 0x26, 0x26));
    graphics_fill_rect(ctx, bounds, 0, GCornerNone);

    // Crimson RX viewfinder corners (only when in portrait standby so landscape brackets don't double up)
    if (s_orientation == ORIENT_PORTRAIT && !s_rot_anim_active) {
      draw_corner_brackets(ctx, GRect(16, 16, bounds.size.w - 32, bounds.size.h - 32),
                           22, 3, GColorFromRGB(0xFF, 0x55, 0x55));
    }

    graphics_context_set_text_color(ctx, GColorWhite);
    graphics_draw_text(ctx, "Shutterbeam", fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                       GRect(12, bounds.size.h / 2 - 28, bounds.size.w - 24, 30),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    graphics_context_set_text_color(ctx, GColorLightGray);
    graphics_draw_text(ctx, "Opening camera...", fonts_get_system_font(FONT_KEY_GOTHIC_14),
                       GRect(12, bounds.size.h / 2 + 4, bounds.size.w - 24, 20),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
  }

  // Crisp letterbox framing ticks when settled in landscape mode
  if (!s_camera_closed && !s_rot_anim_active && s_orientation != ORIENT_PORTRAIT) {
    draw_corner_brackets(ctx, GRect(4, 38, bounds.size.w - 8, 152), 10, 2, GColorFromRGB(0xFF, 0x55, 0x55));
  }

  // Transparent backgroundless countdown overlay (3, 2, 1) with crisp thin black stroke
  if (s_countdown_sec > 0 && !s_camera_closed) {
    char num[4];
    snprintf(num, sizeof(num), "%u", (unsigned)s_countdown_sec);
    GRect text_box = GRect((bounds.size.w - 80) / 2, (bounds.size.h - 54) / 2, 80, 54);
    draw_outlined_text(ctx, num, fonts_get_system_font(FONT_KEY_BITHAM_42_BOLD),
                       text_box, GTextAlignmentCenter);
  }

  // Button icon guide overlay or larger circle-less ? corner hint
  if (s_show_guide) {
    draw_button_guide(ctx, bounds);
  } else if (!s_camera_closed) {
    draw_mini_hint_icon(ctx, bounds);
  }

  // Status overlay banner at bottom (leaves room for bottom-right ? hint)
  if (s_banner_text[0] != '\0' && !s_camera_closed && !s_flash_anim_active) {
    GRect pill = GRect(12, bounds.size.h - 32, bounds.size.w - 40, 24);
    graphics_context_set_fill_color(ctx, GColorBlack);
    graphics_fill_rect(ctx, pill, 6, GCornersAll);
    graphics_context_set_stroke_color(ctx, GColorRed);
    graphics_context_set_stroke_width(ctx, 2);
    graphics_draw_round_rect(ctx, pill, 6);
    graphics_context_set_text_color(ctx, GColorWhite);
    graphics_draw_text(ctx, s_banner_text, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(pill.origin.x + 6, pill.origin.y + 2, pill.size.w - 12, 20),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
  }

  // Rotation animation overlay
  if (s_rot_anim_active && !s_camera_closed) {
    draw_rotation_overlay(ctx, bounds);
  }

  // 2-second Flash ON/OFF confirmation overlay
  if (s_flash_anim_active && !s_camera_closed) {
    draw_flash_overlay(ctx, bounds);
  }

  // Crisp shutter flash frame border
  if (s_flash_active) {
    graphics_context_set_stroke_color(ctx, GColorWhite);
    graphics_context_set_stroke_width(ctx, 8);
    graphics_draw_rect(ctx, bounds);
  }
}

static void select_click_cb(ClickRecognizerRef recognizer, void *context) {
  (void)recognizer;
  (void)context;
  hide_guide();
  if (s_camera_closed) {
    s_camera_closed = false;
    comm_send_start(s_preset);
    show_banner("Opening camera...");
    if (s_view_layer) layer_mark_dirty(s_view_layer);
    return;
  }
  if (s_flash_anim_active) {
    s_flash_anim_active = false;
    stop_anim_timer_if_idle();
  }
  if (s_countdown_timer) {
    app_timer_cancel(s_countdown_timer);
    s_countdown_timer = NULL;
    s_countdown_sec = 0;
  }
  fire_immediate_shutter();
}

static void select_long_click_cb(ClickRecognizerRef recognizer, void *context) {
  (void)recognizer;
  (void)context;
  if (s_camera_closed) return;
  hide_guide();
  if (s_countdown_timer) app_timer_cancel(s_countdown_timer);
  s_countdown_sec = 3;
  vibes_enqueue_custom_pattern(s_tick_vibe);
  if (s_view_layer) layer_mark_dirty(s_view_layer);
  s_countdown_timer = app_timer_register(1000, countdown_timer_cb, NULL);
}

static void up_click_cb(ClickRecognizerRef recognizer, void *context) {
  (void)recognizer;
  (void)context;
  hide_guide();
  if (s_camera_closed) {
    s_camera_closed = false;
    comm_send_start(s_preset);
    show_banner("Opening camera...");
    if (s_view_layer) layer_mark_dirty(s_view_layer);
    return;
  }
  vibes_enqueue_custom_pattern(s_tick_vibe);
  comm_send_switch_camera();
  show_banner("Flipping camera...");
}

static void up_long_click_cb(ClickRecognizerRef recognizer, void *context) {
  (void)recognizer;
  (void)context;
  if (s_camera_closed) return;
  hide_guide();
  vibes_enqueue_custom_pattern(s_tick_vibe);
  comm_send_toggle_flash();
  show_banner("Toggling flash...");
}

static void down_click_cb(ClickRecognizerRef recognizer, void *context) {
  (void)recognizer;
  (void)context;
  s_show_guide = !s_show_guide;
  if (s_guide_timer) {
    app_timer_cancel(s_guide_timer);
    s_guide_timer = NULL;
  }
  if (s_show_guide) {
    s_guide_timer = app_timer_register(GUIDE_DURATION_MS, guide_timer_cb, NULL);
  }
  if (s_view_layer) layer_mark_dirty(s_view_layer);
}

static void back_click_cb(ClickRecognizerRef recognizer, void *context) {
  (void)recognizer;
  (void)context;
  if (s_countdown_sec > 0) {
    if (s_countdown_timer) {
      app_timer_cancel(s_countdown_timer);
      s_countdown_timer = NULL;
    }
    s_countdown_sec = 0;
    show_banner("Timer cancelled");
    return;
  }
  if (s_show_guide) {
    hide_guide();
    if (s_view_layer) layer_mark_dirty(s_view_layer);
    return;
  }
  comm_send_stop();
  window_stack_pop_all(true);
}

static void click_config_provider(void *context) {
  (void)context;
  window_single_click_subscribe(BUTTON_ID_SELECT, select_click_cb);
  window_long_click_subscribe(BUTTON_ID_SELECT, 500, select_long_click_cb, NULL);
  window_single_click_subscribe(BUTTON_ID_UP, up_click_cb);
  window_long_click_subscribe(BUTTON_ID_UP, 500, up_long_click_cb, NULL);
  window_single_click_subscribe(BUTTON_ID_DOWN, down_click_cb);
  window_single_click_subscribe(BUTTON_ID_BACK, back_click_cb);
}

static void on_frame_received(bool frame_ready, bool keep_backlight, bool is_landscape) {
  (void)frame_ready;
  s_camera_closed = false;
  set_backlight_hold(keep_backlight);
  if (is_landscape != (s_orientation != ORIENT_PORTRAIT) && !s_rot_anim_active) {
    trigger_orientation_anim(is_landscape ? ORIENT_LANDSCAPE_LEFT : ORIENT_PORTRAIT, false);
  }
  if (s_view_layer) {
    layer_mark_dirty(s_view_layer);
  }
}

static void on_orientation_received(uint8_t orientation) {
  trigger_orientation_anim(orientation, true);
}

static void on_flash_state_received(uint8_t flash_state, const char *text) {
  clear_banner();
  if (flash_state == FLASH_STATE_UNAVAILABLE) {
    show_banner((text && text[0] != '\0') ? text : "Flash btn not found");
    return;
  }
  trigger_flash_anim(flash_state == FLASH_STATE_ON);
}

static void on_status_received(uint8_t status, const char *text, bool is_shutter_ack) {
  if (status == STATUS_CAMERA_CLOSED) {
    s_camera_closed = true;
    set_backlight_hold(false);
    s_countdown_sec = 0;
    s_rot_anim_active = false;
    s_flash_anim_active = false;
    stop_anim_timer_if_idle();
    if (s_countdown_timer) {
      app_timer_cancel(s_countdown_timer);
      s_countdown_timer = NULL;
    }
    s_banner_text[0] = '\0';
    if (s_view_layer) layer_mark_dirty(s_view_layer);
    return;
  }

  if (is_shutter_ack) {
    if (status == STATUS_SNAPPED) {
      show_banner("Photo captured!");
    } else if (text && text[0] != '\0') {
      show_banner(text);
    }
  } else if (text && text[0] != '\0' && status != STATUS_STREAMING) {
    show_banner(text);
  }
}

static void window_load(Window *window) {
  Layer *root = window_get_root_layer(window);
  GRect bounds = layer_get_bounds(root);
  s_view_layer = layer_create(bounds);
  layer_set_update_proc(s_view_layer, view_update_proc);
  layer_add_child(root, s_view_layer);
}

static void window_unload(Window *window) {
  (void)window;
  if (s_flash_timer) {
    app_timer_cancel(s_flash_timer);
    s_flash_timer = NULL;
  }
  if (s_banner_timer) {
    app_timer_cancel(s_banner_timer);
    s_banner_timer = NULL;
  }
  if (s_countdown_timer) {
    app_timer_cancel(s_countdown_timer);
    s_countdown_timer = NULL;
  }
  if (s_guide_timer) {
    app_timer_cancel(s_guide_timer);
    s_guide_timer = NULL;
  }
  if (s_anim_timer) {
    app_timer_cancel(s_anim_timer);
    s_anim_timer = NULL;
  }
  s_rot_anim_active = false;
  s_flash_anim_active = false;
  set_backlight_hold(false);
  if (s_view_layer) {
    layer_destroy(s_view_layer);
    s_view_layer = NULL;
  }
}

static void init(void) {
  if (persist_exists(PERSIST_KEY_PRESET)) {
    int32_t saved = persist_read_int(PERSIST_KEY_PRESET);
    if (saved >= 0 && saved <= 3) {
      s_preset = (uint8_t)saved;
    }
  }
  decoder_init();
  s_bolt_path = gpath_create(&s_bolt_info);
  comm_init();
  comm_set_callbacks(on_frame_received, on_status_received,
                     on_orientation_received, on_flash_state_received);

  s_window = window_create();
  window_set_click_config_provider(s_window, click_config_provider);
  window_set_window_handlers(s_window, (WindowHandlers){
    .load = window_load,
    .unload = window_unload,
  });
  window_stack_push(s_window, true);
  comm_send_start(s_preset);
}

static void deinit(void) {
  set_backlight_hold(false);
  comm_send_stop();
  comm_deinit();
  if (s_window) {
    window_destroy(s_window);
    s_window = NULL;
  }
  if (s_bolt_path) {
    gpath_destroy(s_bolt_path);
    s_bolt_path = NULL;
  }
  decoder_deinit();
}

int main(void) {
  init();
  app_event_loop();
  deinit();
  return 0;
}
