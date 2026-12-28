#include "obelisk_art.h"
#include "protocol.h"

void ob_draw_diamond(GContext *ctx, int16_t cx, int16_t cy, int16_t rx, int16_t ry,
                     GColor fill, GColor stroke, uint8_t width) {
  if (rx <= 0 || ry <= 0) return;
  GPoint pts[4] = {
    { 0, (int16_t)(-ry) },
    { rx, 0 },
    { 0, ry },
    { (int16_t)(-rx), 0 },
  };
  GPathInfo info = { .num_points = 4, .points = pts };
  GPath *p = gpath_create(&info);
  if (!p) return;
  gpath_move_to(p, GPoint(cx, cy));
  if (!gcolor_equal(fill, GColorClear)) {
    graphics_context_set_fill_color(ctx, fill);
    gpath_draw_filled(ctx, p);
  }
  if (!gcolor_equal(stroke, GColorClear) && width > 0) {
    graphics_context_set_stroke_color(ctx, stroke);
    graphics_context_set_stroke_width(ctx, width);
    gpath_draw_outline(ctx, p);
  }
  gpath_destroy(p);
}

void ob_draw_chamfered_rect(GContext *ctx, GRect r, int16_t bevel,
                            GColor fill, GColor stroke, uint8_t stroke_w) {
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
  if (!gcolor_equal(stroke, GColorClear) && stroke_w > 0) {
    graphics_context_set_stroke_color(ctx, stroke);
    graphics_context_set_stroke_width(ctx, stroke_w);
    gpath_draw_outline(ctx, p);
  }
  gpath_destroy(p);
}

void ob_draw_stone_tablet(GContext *ctx, GRect r, int16_t reveal_pct, uint8_t rune_tick) {
  if (r.size.w < 16 || r.size.h < 16 || reveal_pct <= 0) return;
  if (reveal_pct > 100) reveal_pct = 100;

  int16_t cur_h = (int16_t)((r.size.h * reveal_pct) / 100);
  if (cur_h < 12) cur_h = 12;
  int16_t cur_y = (int16_t)(r.origin.y + (r.size.h - cur_h) / 2);
  GRect slab = GRect(r.origin.x, cur_y, r.size.w, cur_h);

  // Outer carved dark stone silhouette with bevel rim
  ob_draw_chamfered_rect(ctx, slab, 6, OB_COL_STONE_BG, OB_COL_ACCENT, 2);

  // Inner chiseled border line
  if (slab.size.w > 14 && slab.size.h > 14) {
    GRect inner = GRect(slab.origin.x + 3, slab.origin.y + 3, slab.size.w - 6, slab.size.h - 6);
    ob_draw_chamfered_rect(ctx, inner, 4, GColorClear, OB_COL_STONE_BEVEL, 1);
  }

  // Subtle carved stone notches along left/right edges
  if (reveal_pct >= 80 && slab.size.h > 44) {
    int16_t mid_y = (int16_t)(slab.origin.y + slab.size.h / 2);
    graphics_context_set_stroke_color(ctx, OB_COL_STONE_BEVEL);
    graphics_context_set_stroke_width(ctx, 1);
    graphics_draw_line(ctx, GPoint(slab.origin.x + 1, mid_y - 6), GPoint(slab.origin.x + 4, mid_y - 6));
    graphics_draw_line(ctx, GPoint(slab.origin.x + 1, mid_y + 6), GPoint(slab.origin.x + 4, mid_y + 6));
    graphics_draw_line(ctx, GPoint(slab.origin.x + slab.size.w - 5, mid_y - 6), GPoint(slab.origin.x + slab.size.w - 2, mid_y - 6));
    graphics_draw_line(ctx, GPoint(slab.origin.x + slab.size.w - 5, mid_y + 6), GPoint(slab.origin.x + slab.size.w - 2, mid_y + 6));
  }

  // Glowing corner rune dots (alternating crisp ice-cyan and teal)
  if (reveal_pct >= 65) {
    bool pulse = ((rune_tick / 12) & 1) == 0;
    GColor c_a = pulse ? OB_COL_GLOW : OB_COL_ACCENT;
    GColor c_b = pulse ? OB_COL_ACCENT : OB_COL_GLOW;
    graphics_context_set_fill_color(ctx, c_a);
    graphics_fill_circle(ctx, GPoint(slab.origin.x + 7, slab.origin.y + 7), 1);
    graphics_fill_circle(ctx, GPoint(slab.origin.x + slab.size.w - 8, slab.origin.y + slab.size.h - 8), 1);
    graphics_context_set_fill_color(ctx, c_b);
    graphics_fill_circle(ctx, GPoint(slab.origin.x + slab.size.w - 8, slab.origin.y + 7), 1);
    graphics_fill_circle(ctx, GPoint(slab.origin.x + 7, slab.origin.y + slab.size.h - 8), 1);
  }
}

void ob_draw_obelisk_hero(GContext *ctx, int16_t cx, int16_t cy,
                          int16_t scale_pct, uint8_t anim_tick, bool consulting) {
  if (scale_pct <= 0) return;

  // Bobbing height driven by tick
  int32_t ang_bob = (TRIG_MAX_ANGLE * anim_tick) / 60;
  int16_t bob_amp = consulting ? 5 : 4;
  int16_t bob = (int16_t)((sin_lookup(ang_bob) * bob_amp) / TRIG_MAX_RATIO);
  int16_t dcy = (int16_t)(cy + bob);

  // Expanding geometric pulse ring(s) behind diamond
  int16_t period = consulting ? 24 : 36;
  int16_t wave_count = consulting ? 2 : 1;
  for (int w = 0; w < wave_count; w++) {
    int16_t p = (int16_t)((anim_tick + w * (period / 2)) % period);
    int16_t prx = (int16_t)(((20 + (p * (consulting ? 26 : 18)) / period) * scale_pct) / 100);
    int16_t pry = (int16_t)(((28 + (p * (consulting ? 24 : 16)) / period) * scale_pct) / 100);
    GColor ring_col = (p < (period * 2) / 3) ? OB_COL_GLOW : OB_COL_ACCENT;
    ob_draw_diamond(ctx, cx, cy, prx, pry, GColorClear, ring_col, 1);
  }

  // 4 orbiting rune-dots on a slanted ellipse around the diamond
  int16_t orb_rx = (int16_t)((42 * scale_pct) / 100);
  int16_t orb_ry = (int16_t)((17 * scale_pct) / 100);
  uint8_t orb_speed = consulting ? 2 : 1;
  for (int i = 0; i < 4; i++) {
    int32_t a = (TRIG_MAX_ANGLE * ((anim_tick * orb_speed + i * 15) % 60)) / 60;
    int16_t rx = (int16_t)(cx + (cos_lookup(a) * orb_rx) / TRIG_MAX_RATIO);
    int16_t ry = (int16_t)(cy + (sin_lookup(a) * orb_ry) / TRIG_MAX_RATIO);
    bool front = (sin_lookup(a) >= 0);
    graphics_context_set_fill_color(ctx, (i & 1) ? OB_COL_GLOW : OB_COL_ACCENT);
    graphics_fill_circle(ctx, GPoint(rx, ry), front ? 3 : 2);
  }

  // Main floating Obelisk diamond (dark teal fill + crisp obsidian/cyan outer facets)
  int16_t drx = (int16_t)((17 * scale_pct) / 100);
  int16_t dry = (int16_t)((28 * scale_pct) / 100);
  if (drx < 4) drx = 4;
  if (dry < 6) dry = 6;
  // Crisp outer rim
  ob_draw_diamond(ctx, cx, dcy, (int16_t)(drx + 2), (int16_t)(dry + 2),
                  OB_COL_STONE_BG, OB_COL_GLOW, 1);
  // Teal crystal body
  ob_draw_diamond(ctx, cx, dcy, drx, dry, OB_COL_ACCENT, OB_COL_STONE_BG, 2);

  // Subtle vertical facet line
  graphics_context_set_stroke_color(ctx, OB_COL_GLOW);
  graphics_context_set_stroke_width(ctx, 1);
  graphics_draw_line(ctx, GPoint(cx, (int16_t)(dcy - dry + 3)), GPoint(cx, (int16_t)(dcy - 10)));
  graphics_draw_line(ctx, GPoint(cx, (int16_t)(dcy + 10)), GPoint(cx, (int16_t)(dcy + dry - 3)));

  // Blinking white eye-diamond with dark pupil & tiny ice glint
  int16_t blink_phase = (int16_t)(anim_tick % 60);
  bool blinking = consulting ? ((anim_tick % 18) >= 16) : (blink_phase >= 54 && blink_phase <= 57);
  int16_t erx = (int16_t)((8 * scale_pct) / 100);
  int16_t ery = blinking ? 2 : (int16_t)((9 * scale_pct) / 100);
  if (erx < 3) erx = 3;
  if (ery < 2) ery = 2;

  ob_draw_diamond(ctx, cx, dcy, erx, ery, OB_COL_INK, OB_COL_PUPIL, 1);
  if (!blinking && ery > 3) {
    int16_t glance = consulting ? (int16_t)((sin_lookup((TRIG_MAX_ANGLE * anim_tick) / 20) * 2) / TRIG_MAX_RATIO) : 0;
    graphics_context_set_fill_color(ctx, OB_COL_PUPIL);
    graphics_fill_circle(ctx, GPoint((int16_t)(cx + glance), dcy), (scale_pct >= 90) ? 3 : 2);
    graphics_context_set_fill_color(ctx, OB_COL_GLOW);
    graphics_fill_circle(ctx, GPoint((int16_t)(cx + glance - 1), (int16_t)(dcy - 1)), 1);
  }

  // Staggered micro-pop corner sparkles (RxDev crisp line art)
  uint8_t sp = (uint8_t)(anim_tick % 20);
  int16_t sx_off = (int16_t)((32 * scale_pct) / 100);
  int16_t sy_off = (int16_t)((24 * scale_pct) / 100);
  graphics_context_set_stroke_color(ctx, OB_COL_GLOW);
  graphics_context_set_stroke_width(ctx, 1);
  if (sp < 11) {
    int16_t r0 = (int16_t)(2 + (sp / 3));
    graphics_draw_line(ctx, GPoint(cx - sx_off - r0, dcy - sy_off), GPoint(cx - sx_off + r0, dcy - sy_off));
    graphics_draw_line(ctx, GPoint(cx - sx_off, dcy - sy_off - r0), GPoint(cx - sx_off, dcy - sy_off + r0));
  }
  if (sp >= 8 && sp < 19) {
    int16_t r1 = (int16_t)(2 + ((sp - 8) / 3));
    graphics_draw_line(ctx, GPoint(cx + sx_off - r1, dcy - sy_off + 5), GPoint(cx + sx_off + r1, dcy - sy_off + 5));
    graphics_draw_line(ctx, GPoint(cx + sx_off, dcy - sy_off + 5 - r1), GPoint(cx + sx_off, dcy - sy_off + 5 + r1));
  }
}

void ob_draw_mini_obelisk(GContext *ctx, int16_t cx, int16_t cy, int8_t bounce_px) {
  int16_t rx = (int16_t)(6 + bounce_px);
  int16_t ry = (int16_t)(9 + bounce_px);
  if (rx < 4) rx = 4;
  if (ry < 6) ry = 6;
  ob_draw_diamond(ctx, cx, cy, rx, ry, OB_COL_ACCENT, OB_COL_STONE_BG, 1);
  ob_draw_diamond(ctx, cx, cy, 3, 3, OB_COL_INK, OB_COL_PUPIL, 1);
  graphics_context_set_fill_color(ctx, OB_COL_PUPIL);
  graphics_fill_circle(ctx, GPoint(cx, cy), 1);
}
