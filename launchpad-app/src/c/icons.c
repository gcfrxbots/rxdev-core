#include "icons.h"
#include "protocol.h"

static void draw_poly(GContext *ctx, const GPoint *pts, uint32_t count,
                      int16_t cx, int16_t cy, GColor fill, GColor stroke, uint8_t sw) {
  GPathInfo info = { .num_points = count, .points = (GPoint *)pts };
  GPath *p = gpath_create(&info);
  if (!p) return;
  gpath_move_to(p, GPoint(cx, cy));
  if (!gcolor_equal(fill, GColorClear)) {
    graphics_context_set_fill_color(ctx, fill);
    gpath_draw_filled(ctx, p);
  }
  if (!gcolor_equal(stroke, GColorClear) && sw > 0) {
    graphics_context_set_stroke_color(ctx, stroke);
    graphics_context_set_stroke_width(ctx, sw);
    gpath_draw_outline(ctx, p);
  }
  gpath_destroy(p);
}

static int16_t sc(int16_t r, int16_t pct) {
  return (int16_t)((r * pct) / 100);
}

static void draw_spark_cross(GContext *ctx, int16_t x, int16_t y, int16_t arm, GColor col) {
  if (arm < 1) return;
  graphics_context_set_stroke_color(ctx, col);
  graphics_context_set_stroke_width(ctx, 2);
  graphics_draw_line(ctx, GPoint(x - arm, y), GPoint(x + arm, y));
  graphics_draw_line(ctx, GPoint(x, y - arm), GPoint(x, y + arm));
}

void launchpad_draw_icon(GContext *ctx, uint8_t icon_id, int16_t cx, int16_t cy,
                         int16_t r, GColor stroke, GColor fill, GColor accent,
                         uint8_t micro_pop_pct) {
  if (r < 4) {
    graphics_context_set_fill_color(ctx, stroke);
    graphics_fill_circle(ctx, GPoint(cx, cy), (r < 2) ? 2 : r);
    return;
  }

  uint8_t sw = (r >= 24) ? 3 : 2;
  uint8_t mp = (micro_pop_pct > 100) ? 100 : micro_pop_pct;
  int16_t pop = (int16_t)((sc(r, 24) * mp) / 100);

  graphics_context_set_stroke_color(ctx, stroke);
  graphics_context_set_fill_color(ctx, fill);
  graphics_context_set_stroke_width(ctx, sw);

  switch (icon_id) {
    case ICON_ROCKET: {
      GPoint fins[3] = {
        { (int16_t)-sc(r, 72), sc(r, 48) },
        { (int16_t)-sc(r, 32), (int16_t)-sc(r, 4) },
        { (int16_t)-sc(r, 24), sc(r, 40) },
      };
      draw_poly(ctx, fins, 3, cx, cy, accent, stroke, sw);
      GPoint finr[3] = {
        { sc(r, 72), sc(r, 48) },
        { sc(r, 32), (int16_t)-sc(r, 4) },
        { sc(r, 24), sc(r, 40) },
      };
      draw_poly(ctx, finr, 3, cx, cy, accent, stroke, sw);
      GPoint body[5] = {
        { 0, (int16_t)-sc(r, 86) },
        { sc(r, 38), (int16_t)-sc(r, 26) },
        { sc(r, 34), sc(r, 46) },
        { (int16_t)-sc(r, 34), sc(r, 46) },
        { (int16_t)-sc(r, 38), (int16_t)-sc(r, 26) },
      };
      draw_poly(ctx, body, 5, cx, cy, fill, stroke, sw);
      // Cute porthole
      graphics_context_set_fill_color(ctx, accent);
      graphics_fill_circle(ctx, GPoint(cx, (int16_t)(cy - sc(r, 20))), sc(r, 18));
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_draw_circle(ctx, GPoint(cx, (int16_t)(cy - sc(r, 20))), sc(r, 18));
      // Staggered micro-pop flame puff
      if (mp > 10) {
        int16_t fl = (int16_t)(sc(r, 30) + pop);
        GPoint flame[3] = {
          { (int16_t)-sc(r, 20), sc(r, 52) },
          { 0, (int16_t)(sc(r, 52) + fl) },
          { sc(r, 20), sc(r, 52) },
        };
        draw_poly(ctx, flame, 3, cx, cy, accent, stroke, 1);
      }
      break;
    }

    case ICON_NOTES: {
      int16_t w = sc(r, 146);
      int16_t h = sc(r, 174);
      GRect pad = GRect(cx - w / 2, cy - h / 2 + sc(r, 10), w, h);
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_rect(ctx, pad, 3, GCornersAll);
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_context_set_stroke_width(ctx, sw);
      graphics_draw_round_rect(ctx, pad, 3);
      // Top clip pill in accent
      GRect clip = GRect(cx - sc(r, 34), pad.origin.y - sc(r, 18), sc(r, 68), sc(r, 32));
      graphics_context_set_fill_color(ctx, accent);
      graphics_fill_rect(ctx, clip, 3, GCornersAll);
      graphics_context_set_stroke_width(ctx, 1);
      graphics_draw_round_rect(ctx, clip, 3);
      // Crisp 1px checklist lines inside pad
      graphics_context_set_stroke_width(ctx, 1);
      for (int i = 0; i < 3; i++) {
        int16_t ly = (int16_t)(pad.origin.y + sc(r, 56 + i * 42));
        int16_t line_w = (i == 2 && mp > 0) ? (int16_t)(sc(r, 20) + (sc(r, 40) * mp) / 100) : sc(r, 60);
        graphics_context_set_fill_color(ctx, (i == 0 && mp > 30) ? accent : stroke);
        graphics_fill_circle(ctx, GPoint(pad.origin.x + sc(r, 30), ly), (r >= 24) ? 2 : 1);
        graphics_context_set_stroke_color(ctx, stroke);
        graphics_draw_line(ctx, GPoint(pad.origin.x + sc(r, 52), ly),
                           GPoint(pad.origin.x + sc(r, 52) + line_w, ly));
      }
      break;
    }

    case ICON_CAMERA: {
      int16_t w = sc(r, 188);
      int16_t h = sc(r, 126);
      GRect body = GRect(cx - w / 2, cy - h / 2 + sc(r, 14), w, h);
      // Crisp top viewfinder hump
      GRect hump = GRect(cx - sc(r, 42), body.origin.y - sc(r, 28), sc(r, 84), sc(r, 30));
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_rect(ctx, hump, 2, GCornersTop);
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_context_set_stroke_width(ctx, sw);
      graphics_draw_round_rect(ctx, hump, 2);
      // Crisp rectangular camera body (corners 3px so it never reads like an oval eye)
      graphics_fill_rect(ctx, body, 3, GCornersAll);
      graphics_draw_round_rect(ctx, body, 3);
      // Accent flash dot (top-right corner)
      graphics_context_set_fill_color(ctx, accent);
      graphics_fill_rect(ctx, GRect(body.origin.x + w - sc(r, 44), body.origin.y + sc(r, 16), sc(r, 24), sc(r, 16)), 1, GCornersAll);
      // Clean centered lens
      int16_t lr = sc(r, 38);
      graphics_context_set_fill_color(ctx, accent);
      graphics_fill_circle(ctx, GPoint(cx, body.origin.y + h / 2 + sc(r, 4)), lr);
      graphics_context_set_stroke_width(ctx, 1);
      graphics_draw_circle(ctx, GPoint(cx, body.origin.y + h / 2 + sc(r, 4)), lr);
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_circle(ctx, GPoint(cx - sc(r, 10), body.origin.y + h / 2 - sc(r, 6)),
                           (sc(r, 10) < 2) ? 2 : sc(r, 10));
      if (mp > 20) {
        draw_spark_cross(ctx, body.origin.x + w - sc(r, 10), body.origin.y - sc(r, 18),
                         (int16_t)(2 + (pop * 2) / 5), accent);
      }
      break;
    }

    case ICON_COMPASS: {
      // Cute Skyrim-inspired diamond compass star
      int16_t cr = sc(r, 82);
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_circle(ctx, GPoint(cx, cy), cr);
      graphics_draw_circle(ctx, GPoint(cx, cy), cr);
      int16_t tilt = (mp > 0 && mp < 85) ? (int16_t)(((mp % 40) < 20 ? 1 : -1) * sc(r, 14)) : 0;
      GPoint top[3] = {
        { tilt, (int16_t)-sc(r, 62) },
        { sc(r, 22), 0 },
        { (int16_t)-sc(r, 22), 0 },
      };
      draw_poly(ctx, top, 3, cx, cy, accent, stroke, 1);
      GPoint bot[3] = {
        { (int16_t)-tilt, sc(r, 62) },
        { sc(r, 22), 0 },
        { (int16_t)-sc(r, 22), 0 },
      };
      draw_poly(ctx, bot, 3, cx, cy, fill, stroke, 1);
      graphics_context_set_fill_color(ctx, stroke);
      graphics_fill_circle(ctx, GPoint(cx, cy), (r >= 24) ? 3 : 2);
      break;
    }

    case ICON_MUSIC: {
      // Chunky beamed double eighth note
      int16_t lx = (int16_t)(cx - sc(r, 34));
      int16_t rx = (int16_t)(cx + sc(r, 34));
      int16_t hy = (int16_t)(cy + sc(r, 42));
      int16_t ty = (int16_t)(cy - sc(r, 56));
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_context_set_stroke_width(ctx, sw + 1);
      graphics_draw_line(ctx, GPoint(lx + sc(r, 14), hy), GPoint(lx + sc(r, 14), ty + sc(r, 10)));
      graphics_draw_line(ctx, GPoint(rx + sc(r, 14), hy - sc(r, 14)), GPoint(rx + sc(r, 14), ty));
      GPoint beam[4] = {
        { (int16_t)(lx + sc(r, 10) - cx), (int16_t)(ty + sc(r, 10) - cy) },
        { (int16_t)(rx + sc(r, 16) - cx), (int16_t)(ty - cy) },
        { (int16_t)(rx + sc(r, 16) - cx), (int16_t)(ty + sc(r, 22) - cy) },
        { (int16_t)(lx + sc(r, 10) - cx), (int16_t)(ty + sc(r, 32) - cy) },
      };
      draw_poly(ctx, beam, 4, cx, cy, accent, stroke, 1);
      graphics_context_set_fill_color(ctx, stroke);
      graphics_fill_circle(ctx, GPoint(lx, hy), sc(r, 22));
      graphics_fill_circle(ctx, GPoint(rx, (int16_t)(hy - sc(r, 14))), sc(r, 22));
      if (mp > 25) {
        graphics_context_set_stroke_color(ctx, accent);
        graphics_context_set_stroke_width(ctx, 2);
        int16_t wy = (int16_t)(ty - sc(r, 12) - pop / 3);
        graphics_draw_line(ctx, GPoint(cx - sc(r, 18), wy), GPoint(cx - sc(r, 6), wy - 3));
        graphics_draw_line(ctx, GPoint(cx + sc(r, 8), wy - 4), GPoint(cx + sc(r, 22), wy - 1));
      }
      break;
    }

    case ICON_ALARM: {
      int16_t cr = sc(r, 64);
      int16_t wiggle = (mp > 0 && mp < 70) ? ((mp & 8) ? 2 : -2) : 0;
      int16_t ax = (int16_t)(cx + wiggle);
      // Cute top bells
      graphics_context_set_fill_color(ctx, accent);
      graphics_fill_circle(ctx, GPoint(ax - sc(r, 48), cy - sc(r, 54)), sc(r, 22));
      graphics_draw_circle(ctx, GPoint(ax - sc(r, 48), cy - sc(r, 54)), sc(r, 22));
      graphics_fill_circle(ctx, GPoint(ax + sc(r, 48), cy - sc(r, 54)), sc(r, 22));
      graphics_draw_circle(ctx, GPoint(ax + sc(r, 48), cy - sc(r, 54)), sc(r, 22));
      // Feet
      graphics_draw_line(ctx, GPoint(ax - sc(r, 34), cy + sc(r, 52)), GPoint(ax - sc(r, 50), cy + sc(r, 74)));
      graphics_draw_line(ctx, GPoint(ax + sc(r, 34), cy + sc(r, 52)), GPoint(ax + sc(r, 50), cy + sc(r, 74)));
      // Face
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_circle(ctx, GPoint(ax, cy), cr);
      graphics_draw_circle(ctx, GPoint(ax, cy), cr);
      // Hands
      graphics_draw_line(ctx, GPoint(ax, cy), GPoint(ax, cy - sc(r, 38)));
      graphics_draw_line(ctx, GPoint(ax, cy), GPoint(ax + sc(r, 28), cy + sc(r, 12)));
      break;
    }

    case ICON_BELL: {
      int16_t swig = (mp > 0 && mp < 70) ? ((mp & 8) ? 2 : -2) : 0;
      GPoint bell[6] = {
        { 0, (int16_t)-sc(r, 70) },
        { sc(r, 42), (int16_t)-sc(r, 38) },
        { sc(r, 52), sc(r, 24) },
        { sc(r, 74), sc(r, 48) },
        { (int16_t)-sc(r, 74), sc(r, 48) },
        { (int16_t)-sc(r, 52), sc(r, 24) },
      };
      draw_poly(ctx, bell, 6, (int16_t)(cx + swig), cy, fill, stroke, sw);
      graphics_context_set_fill_color(ctx, accent);
      graphics_fill_circle(ctx, GPoint(cx - swig, cy + sc(r, 62)), sc(r, 18));
      graphics_draw_circle(ctx, GPoint(cx - swig, cy + sc(r, 62)), sc(r, 18));
      graphics_context_set_fill_color(ctx, stroke);
      graphics_fill_circle(ctx, GPoint(cx + swig, cy - sc(r, 78)), sc(r, 12));
      if (mp > 25) {
        graphics_context_set_stroke_color(ctx, accent);
        graphics_draw_line(ctx, GPoint(cx - sc(r, 74), cy - sc(r, 22)), GPoint(cx - sc(r, 82) - pop / 3, cy - sc(r, 34)));
        graphics_draw_line(ctx, GPoint(cx + sc(r, 74), cy - sc(r, 22)), GPoint(cx + sc(r, 82) + pop / 3, cy - sc(r, 34)));
      }
      break;
    }

    case ICON_GEAR: {
      int16_t teeth = 8;
      int16_t outer = sc(r, 92);
      int16_t mid = sc(r, 58);
      int32_t rot = (mp > 0) ? ((TRIG_MAX_ANGLE / 16) * mp) / 100 : 0;
      for (int i = 0; i < teeth; i++) {
        int32_t a = rot + (TRIG_MAX_ANGLE * i) / teeth;
        int16_t tx = (int16_t)(cx + (cos_lookup(a) * outer) / TRIG_MAX_RATIO);
        int16_t ty = (int16_t)(cy + (sin_lookup(a) * outer) / TRIG_MAX_RATIO);
        graphics_context_set_stroke_color(ctx, stroke);
        graphics_context_set_stroke_width(ctx, (r >= 24) ? 6 : 3);
        graphics_draw_line(ctx, GPoint(cx, cy), GPoint(tx, ty));
      }
      graphics_context_set_fill_color(ctx, stroke);
      graphics_fill_circle(ctx, GPoint(cx, cy), mid);
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_circle(ctx, GPoint(cx, cy), sc(r, 42));
      graphics_context_set_fill_color(ctx, accent);
      graphics_fill_circle(ctx, GPoint(cx, cy), sc(r, 24));
      break;
    }

    case ICON_SUN: {
      int16_t core = sc(r, 44);
      int16_t ray0 = sc(r, 62);
      int16_t ray1 = (int16_t)(sc(r, 82) + pop / 2);
      graphics_context_set_stroke_color(ctx, accent);
      graphics_context_set_stroke_width(ctx, sw);
      for (int i = 0; i < 8; i++) {
        int32_t a = (TRIG_MAX_ANGLE * i) / 8;
        int16_t x0 = (int16_t)(cx + (cos_lookup(a) * ray0) / TRIG_MAX_RATIO);
        int16_t y0 = (int16_t)(cy + (sin_lookup(a) * ray0) / TRIG_MAX_RATIO);
        int16_t x1 = (int16_t)(cx + (cos_lookup(a) * ray1) / TRIG_MAX_RATIO);
        int16_t y1 = (int16_t)(cy + (sin_lookup(a) * ray1) / TRIG_MAX_RATIO);
        graphics_draw_line(ctx, GPoint(x0, y0), GPoint(x1, y1));
      }
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_circle(ctx, GPoint(cx, cy), core);
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_draw_circle(ctx, GPoint(cx, cy), core);
      // Cute happy smile!
      if (r >= 13) {
        graphics_context_set_fill_color(ctx, stroke);
        graphics_fill_circle(ctx, GPoint(cx - sc(r, 15), cy - sc(r, 8)), 1);
        graphics_fill_circle(ctx, GPoint(cx + sc(r, 15), cy - sc(r, 8)), 1);
        graphics_draw_line(ctx, GPoint(cx - sc(r, 12), cy + sc(r, 12)), GPoint(cx + sc(r, 12), cy + sc(r, 12)));
      }
      break;
    }

    case ICON_HEART: {
      int16_t beat = (mp > 15 && mp < 55) ? sc(r, 14) : 0;
      int16_t hr = (int16_t)(r + beat);
      int16_t lr = sc(hr, 38);
      int16_t lx = (int16_t)(cx - sc(hr, 34));
      int16_t rx = (int16_t)(cx + sc(hr, 34));
      int16_t ly = (int16_t)(cy - sc(hr, 22));
      int16_t bw = (int16_t)(lr + 1);
      // Outer crisp stroke silhouette
      graphics_context_set_fill_color(ctx, stroke);
      graphics_fill_circle(ctx, GPoint(lx, ly), (int16_t)(lr + 2));
      graphics_fill_circle(ctx, GPoint(rx, ly), (int16_t)(lr + 2));
      GPoint tri_out[3] = {
        { (int16_t)-(sc(hr, 34) + bw + 1), (int16_t)-sc(hr, 4) },
        { (int16_t)(sc(hr, 34) + bw + 1),  (int16_t)-sc(hr, 4) },
        { 0, sc(hr, 78) },
      };
      draw_poly(ctx, tri_out, 3, cx, cy, stroke, GColorClear, 0);
      // Clean inner filled heart
      graphics_context_set_fill_color(ctx, accent);
      graphics_fill_circle(ctx, GPoint(lx, ly), lr);
      graphics_fill_circle(ctx, GPoint(rx, ly), lr);
      GPoint tri_in[3] = {
        { (int16_t)-(sc(hr, 34) + lr - 1), (int16_t)-sc(hr, 6) },
        { (int16_t)(sc(hr, 34) + lr - 1),  (int16_t)-sc(hr, 6) },
        { 0, sc(hr, 66) },
      };
      draw_poly(ctx, tri_in, 3, cx, cy, accent, GColorClear, 0);
      // Cute specular glint
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_circle(ctx, GPoint(lx - sc(hr, 8), ly - sc(hr, 10)),
                           (sc(hr, 10) < 2) ? 2 : sc(hr, 10));
      break;
    }

    case ICON_BOLT: {
      GPoint bolt[6] = {
        { sc(r, 14), (int16_t)-sc(r, 82) },
        { (int16_t)-sc(r, 56), sc(r, 8) },
        { (int16_t)-sc(r, 4), sc(r, 8) },
        { (int16_t)-sc(r, 18), sc(r, 82) },
        { sc(r, 58), (int16_t)-sc(r, 14) },
        { sc(r, 4), (int16_t)-sc(r, 14) },
      };
      draw_poly(ctx, bolt, 6, cx, cy, accent, stroke, sw);
      if (mp > 30) {
        draw_spark_cross(ctx, cx + sc(r, 62), cy - sc(r, 52), (int16_t)(2 + pop / 3), stroke);
      }
      break;
    }

    case ICON_CALENDAR: {
      int16_t w = sc(r, 150);
      int16_t h = sc(r, 138);
      GRect box = GRect(cx - w / 2, cy - h / 2 + sc(r, 10), w, h);
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_rect(ctx, box, 4, GCornersAll);
      graphics_context_set_fill_color(ctx, accent);
      graphics_fill_rect(ctx, GRect(box.origin.x, box.origin.y, w, sc(r, 42)), 4, GCornersTop);
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_draw_round_rect(ctx, box, 4);
      // Binding rings
      graphics_draw_line(ctx, GPoint(cx - sc(r, 34), box.origin.y - sc(r, 14)), GPoint(cx - sc(r, 34), box.origin.y + sc(r, 14)));
      graphics_draw_line(ctx, GPoint(cx + sc(r, 34), box.origin.y - sc(r, 14)), GPoint(cx + sc(r, 34), box.origin.y + sc(r, 14)));
      // Cute date dot
      graphics_context_set_fill_color(ctx, (mp > 30) ? accent : stroke);
      graphics_fill_rect(ctx, GRect(cx - sc(r, 18), cy + sc(r, 14), sc(r, 36), sc(r, 28)), 2, GCornersAll);
      break;
    }

    case ICON_CHAT: {
      int16_t w = sc(r, 160);
      int16_t h = sc(r, 114);
      GRect bubble = GRect(cx - w / 2, cy - h / 2 - sc(r, 12), w, h);
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_rect(ctx, bubble, 6, GCornersAll);
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_draw_round_rect(ctx, bubble, 6);
      GPoint tail[3] = {
        { (int16_t)(bubble.origin.x + sc(r, 34) - cx), (int16_t)(bubble.origin.y + h - 2 - cy) },
        { (int16_t)(bubble.origin.x + sc(r, 72) - cx), (int16_t)(bubble.origin.y + h - 2 - cy) },
        { (int16_t)(bubble.origin.x + sc(r, 22) - cx), (int16_t)(bubble.origin.y + h + sc(r, 36) - cy) },
      };
      draw_poly(ctx, tail, 3, cx, cy, fill, stroke, sw);
      // 3 staggered typing dots
      for (int i = 0; i < 3; i++) {
        int16_t dx = (int16_t)(cx + (i - 1) * sc(r, 38));
        int16_t dy = (int16_t)(bubble.origin.y + h / 2);
        bool hop = (mp > (uint8_t)(i * 25) && mp < (uint8_t)(i * 25 + 30));
        if (hop) dy = (int16_t)(dy - 2);
        graphics_context_set_fill_color(ctx, (i == 1 && mp > 40) ? accent : stroke);
        graphics_fill_circle(ctx, GPoint(dx, dy), (r >= 24) ? 4 : 2);
      }
      break;
    }

    case ICON_WATCH: {
      int16_t sw_w = sc(r, 66);
      graphics_context_set_fill_color(ctx, accent);
      graphics_fill_rect(ctx, GRect(cx - sw_w / 2, cy - sc(r, 82), sw_w, sc(r, 164)), 3, GCornersAll);
      graphics_draw_round_rect(ctx, GRect(cx - sw_w / 2, cy - sc(r, 82), sw_w, sc(r, 164)), 3);
      int16_t fw = sc(r, 114);
      int16_t fh = sc(r, 116);
      GRect face = GRect(cx - fw / 2, cy - fh / 2, fw, fh);
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_rect(ctx, face, 6, GCornersAll);
      graphics_draw_round_rect(ctx, face, 6);
      graphics_draw_line(ctx, GPoint(cx, cy), GPoint(cx, cy - sc(r, 28)));
      graphics_draw_line(ctx, GPoint(cx, cy), GPoint(cx + sc(r, 24), cy + sc(r, 6)));
      break;
    }

    case ICON_MOON: {
      int16_t mr = sc(r, 68);
      graphics_context_set_fill_color(ctx, accent);
      graphics_fill_circle(ctx, GPoint(cx - sc(r, 6), cy + sc(r, 4)), mr);
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_draw_circle(ctx, GPoint(cx - sc(r, 6), cy + sc(r, 4)), mr);
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_circle(ctx, GPoint(cx + sc(r, 26), cy - sc(r, 18)), sc(r, 56));
      if (mp > 20) {
        draw_spark_cross(ctx, cx + sc(r, 52), cy - sc(r, 46), (int16_t)(2 + pop / 3), stroke);
        graphics_context_set_fill_color(ctx, stroke);
        graphics_fill_circle(ctx, GPoint(cx + sc(r, 26), cy - sc(r, 58)), 2);
      }
      break;
    }

    case ICON_TIMER: {
      // Chunky stopwatch with top knob + animated sweeping hand
      GRect cap = GRect(cx - sc(r, 24), cy - sc(r, 82), sc(r, 48), sc(r, 20));
      graphics_context_set_fill_color(ctx, accent);
      graphics_fill_rect(ctx, cap, 2, GCornersAll);
      graphics_draw_round_rect(ctx, cap, 2);
      graphics_draw_line(ctx, GPoint(cx, cy - sc(r, 64)), GPoint(cx, cy - sc(r, 52)));
      int16_t cr = sc(r, 64);
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_circle(ctx, GPoint(cx, cy + sc(r, 8)), cr);
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_draw_circle(ctx, GPoint(cx, cy + sc(r, 8)), cr);
      // Side button nub
      graphics_draw_line(ctx, GPoint(cx + sc(r, 44), cy - sc(r, 38)), GPoint(cx + sc(r, 58), cy - sc(r, 50)));
      int32_t ang = -TRIG_MAX_ANGLE / 4 + ((TRIG_MAX_ANGLE / 3) * (mp + 30)) / 100;
      int16_t hx = (int16_t)(cx + (cos_lookup(ang) * sc(r, 40)) / TRIG_MAX_RATIO);
      int16_t hy = (int16_t)(cy + sc(r, 8) + (sin_lookup(ang) * sc(r, 40)) / TRIG_MAX_RATIO);
      graphics_context_set_stroke_color(ctx, accent);
      graphics_draw_line(ctx, GPoint(cx, cy + sc(r, 8)), GPoint(hx, hy));
      graphics_context_set_fill_color(ctx, stroke);
      graphics_fill_circle(ctx, GPoint(cx, cy + sc(r, 8)), (r >= 24) ? 3 : 2);
      break;
    }

    case ICON_HOME: {
      // Cozy cottage with chimney + rising smoke dot
      GRect chim = GRect(cx + sc(r, 28), cy - sc(r, 64), sc(r, 22), sc(r, 38));
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_rect(ctx, chim, 1, GCornersTop);
      graphics_draw_rect(ctx, chim);
      GRect walls = GRect(cx - sc(r, 54), cy - sc(r, 8), sc(r, 108), sc(r, 78));
      graphics_fill_rect(ctx, walls, 2, GCornersBottom);
      graphics_draw_round_rect(ctx, walls, 2);
      GPoint roof[3] = {
        { 0, (int16_t)-sc(r, 74) },
        { sc(r, 78), (int16_t)-sc(r, 4) },
        { (int16_t)-sc(r, 78), (int16_t)-sc(r, 4) },
      };
      draw_poly(ctx, roof, 3, cx, cy, accent, stroke, sw);
      GRect door = GRect(cx - sc(r, 18), cy + sc(r, 26), sc(r, 36), sc(r, 44));
      graphics_context_set_fill_color(ctx, accent);
      graphics_fill_rect(ctx, door, 3, GCornersTop);
      graphics_draw_round_rect(ctx, door, 3);
      if (mp > 25) {
        graphics_context_set_fill_color(ctx, stroke);
        graphics_fill_circle(ctx, GPoint(cx + sc(r, 42), (int16_t)(cy - sc(r, 78) - pop / 2)), 2);
      }
      break;
    }

    case ICON_PIN: {
      // Chunky map teardrop pin + ground ripple
      if (mp > 20) {
        int16_t rw = (int16_t)(sc(r, 40) + pop / 2);
        graphics_context_set_stroke_color(ctx, accent);
        graphics_context_set_stroke_width(ctx, 1);
        graphics_draw_round_rect(ctx, GRect(cx - rw, cy + sc(r, 62), rw * 2, sc(r, 18)), 4);
      }
      GPoint tail[3] = {
        { (int16_t)-sc(r, 46), sc(r, 4) },
        { sc(r, 46), sc(r, 4) },
        { 0, sc(r, 74) },
      };
      draw_poly(ctx, tail, 3, cx, cy, accent, stroke, sw);
      int16_t pr = sc(r, 52);
      graphics_context_set_fill_color(ctx, accent);
      graphics_fill_circle(ctx, GPoint(cx, cy - sc(r, 16)), pr);
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_context_set_stroke_width(ctx, sw);
      graphics_draw_circle(ctx, GPoint(cx, cy - sc(r, 16)), pr);
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_circle(ctx, GPoint(cx, cy - sc(r, 16)), sc(r, 22));
      graphics_draw_circle(ctx, GPoint(cx, cy - sc(r, 16)), sc(r, 22));
      break;
    }

    case ICON_CAR: {
      // Cute rounded front-facing car with headlights
      GPoint cabin[4] = {
        { (int16_t)-sc(r, 48), (int16_t)-sc(r, 4) },
        { (int16_t)-sc(r, 34), (int16_t)-sc(r, 52) },
        { sc(r, 34), (int16_t)-sc(r, 52) },
        { sc(r, 48), (int16_t)-sc(r, 4) },
      };
      draw_poly(ctx, cabin, 4, cx, cy, fill, stroke, sw);
      // Wheels
      graphics_context_set_fill_color(ctx, stroke);
      graphics_fill_rect(ctx, GRect(cx - sc(r, 64), cy + sc(r, 34), sc(r, 30), sc(r, 30)), 3, GCornersAll);
      graphics_fill_rect(ctx, GRect(cx + sc(r, 34), cy + sc(r, 34), sc(r, 30), sc(r, 30)), 3, GCornersAll);
      // Body
      GRect body = GRect(cx - sc(r, 72), cy - sc(r, 8), sc(r, 144), sc(r, 50));
      graphics_context_set_fill_color(ctx, accent);
      graphics_fill_rect(ctx, body, 6, GCornersAll);
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_draw_round_rect(ctx, body, 6);
      // Headlights
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_circle(ctx, GPoint(cx - sc(r, 42), cy + sc(r, 16)), sc(r, 14));
      graphics_fill_circle(ctx, GPoint(cx + sc(r, 42), cy + sc(r, 16)), sc(r, 14));
      if (mp > 30) {
        draw_spark_cross(ctx, cx - sc(r, 42), cy + sc(r, 16), 2, accent);
      }
      break;
    }

    case ICON_BULB: {
      // Bold line-art lightbulb: white glass, crisp gap before rays, thin accent filament
      int16_t bcy = (int16_t)(cy - sc(r, 18));
      int16_t br = sc(r, 52);
      int16_t ray_w = (r >= 24) ? 2 : 1;
      int16_t r0 = sc(r, 78);
      int16_t r1 = (int16_t)(sc(r, 98) + pop / 3);
      graphics_context_set_stroke_color(ctx, accent);
      graphics_context_set_stroke_width(ctx, ray_w);
      graphics_draw_line(ctx, GPoint(cx, (int16_t)(bcy - r0)), GPoint(cx, (int16_t)(bcy - r1)));
      graphics_draw_line(ctx, GPoint((int16_t)(cx - r0), bcy), GPoint((int16_t)(cx - r1), bcy));
      graphics_draw_line(ctx, GPoint((int16_t)(cx + r0), bcy), GPoint((int16_t)(cx + r1), bcy));

      // White glass bulb + bold black outline
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_circle(ctx, GPoint(cx, bcy), br);
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_context_set_stroke_width(ctx, sw);
      graphics_draw_circle(ctx, GPoint(cx, bcy), br);

      // Clean thin accent filament Y/V centered inside generous white interior
      graphics_context_set_stroke_color(ctx, accent);
      graphics_context_set_stroke_width(ctx, 1);
      int16_t fx = sc(r, 18);
      int16_t fy_top = (int16_t)(bcy - sc(r, 2));
      int16_t fy_mid = (int16_t)(bcy + sc(r, 18));
      int16_t fy_bot = (int16_t)(cy + sc(r, 32));
      graphics_draw_line(ctx, GPoint((int16_t)(cx - fx), fy_top), GPoint(cx, fy_mid));
      graphics_draw_line(ctx, GPoint((int16_t)(cx + fx), fy_top), GPoint(cx, fy_mid));
      graphics_draw_line(ctx, GPoint(cx, fy_mid), GPoint(cx, fy_bot));

      // Screw base drawn on top of bottom curve for clean lightbulb neck
      GRect base = GRect((int16_t)(cx - sc(r, 22)), (int16_t)(cy + sc(r, 32)), sc(r, 44), sc(r, 36));
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_rect(ctx, base, 3, GCornersBottom);
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_context_set_stroke_width(ctx, (r >= 24) ? 2 : 1);
      graphics_draw_round_rect(ctx, base, 3);
      graphics_draw_line(ctx, GPoint((int16_t)(cx - sc(r, 14)), (int16_t)(cy + sc(r, 50))),
                         GPoint((int16_t)(cx + sc(r, 14)), (int16_t)(cy + sc(r, 50))));
      break;
    }

    case ICON_SHIELD: {
      // Crisp heraldic shield with diagonal sheen
      GPoint sh[5] = {
        { 0, (int16_t)-sc(r, 76) },
        { sc(r, 62), (int16_t)-sc(r, 54) },
        { sc(r, 52), sc(r, 18) },
        { 0, sc(r, 76) },
        { (int16_t)-sc(r, 52), sc(r, 18) },
      };
      // Add symmetric top-left shoulder
      GPoint shield[6] = {
        { 0, (int16_t)-sc(r, 76) },
        { sc(r, 60), (int16_t)-sc(r, 54) },
        { sc(r, 50), sc(r, 20) },
        { 0, sc(r, 76) },
        { (int16_t)-sc(r, 50), sc(r, 20) },
        { (int16_t)-sc(r, 60), (int16_t)-sc(r, 54) },
      };
      (void)sh;
      draw_poly(ctx, shield, 6, cx, cy, accent, stroke, sw);
      graphics_context_set_stroke_color(ctx, fill);
      graphics_context_set_stroke_width(ctx, 2);
      graphics_draw_line(ctx, GPoint(cx - sc(r, 24), cy + sc(r, 2)), GPoint(cx - sc(r, 4), cy + sc(r, 24)));
      graphics_draw_line(ctx, GPoint(cx - sc(r, 4), cy + sc(r, 24)), GPoint(cx + sc(r, 28), cy - sc(r, 18)));
      if (mp > 35) {
        draw_spark_cross(ctx, cx + sc(r, 54), cy - sc(r, 56), (int16_t)(2 + pop / 4), stroke);
      }
      break;
    }

    case ICON_SWORD: {
      // RPG quest blade angled diagonally with crossguard + sparkle
      GPoint blade[4] = {
        { sc(r, 64), (int16_t)-sc(r, 68) },
        { sc(r, 70), (int16_t)-sc(r, 42) },
        { (int16_t)-sc(r, 18), sc(r, 34) },
        { (int16_t)-sc(r, 34), sc(r, 18) },
      };
      draw_poly(ctx, blade, 4, cx, cy, fill, stroke, sw);
      // Crossguard
      graphics_context_set_stroke_color(ctx, accent);
      graphics_context_set_stroke_width(ctx, (r >= 24) ? 5 : 4);
      graphics_draw_line(ctx, GPoint(cx - sc(r, 48), cy + sc(r, 2)), GPoint(cx - sc(r, 2), cy + sc(r, 48)));
      // Hilt + pommel
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_context_set_stroke_width(ctx, (r >= 24) ? 4 : 3);
      graphics_draw_line(ctx, GPoint(cx - sc(r, 26), cy + sc(r, 26)), GPoint(cx - sc(r, 58), cy + sc(r, 58)));
      graphics_context_set_fill_color(ctx, accent);
      graphics_fill_circle(ctx, GPoint(cx - sc(r, 62), cy + sc(r, 62)), sc(r, 14));
      if (mp > 25) {
        draw_spark_cross(ctx, cx + sc(r, 62), cy - sc(r, 64), (int16_t)(2 + pop / 3), accent);
      }
      break;
    }

    case ICON_PHONE: {
      // Classic chunky curved handset with call waves
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_context_set_stroke_width(ctx, (r >= 24) ? 7 : 5);
      graphics_draw_line(ctx, GPoint(cx - sc(r, 44), cy - sc(r, 28)), GPoint(cx + sc(r, 28), cy + sc(r, 44)));
      graphics_context_set_fill_color(ctx, accent);
      graphics_fill_circle(ctx, GPoint(cx - sc(r, 44), cy - sc(r, 38)), sc(r, 24));
      graphics_draw_circle(ctx, GPoint(cx - sc(r, 44), cy - sc(r, 38)), sc(r, 24));
      graphics_fill_circle(ctx, GPoint(cx + sc(r, 38), cy + sc(r, 44)), sc(r, 24));
      graphics_draw_circle(ctx, GPoint(cx + sc(r, 38), cy + sc(r, 44)), sc(r, 24));
      if (mp > 20) {
        graphics_context_set_stroke_color(ctx, accent);
        graphics_context_set_stroke_width(ctx, 2);
        graphics_draw_line(ctx, GPoint(cx + sc(r, 22), cy - sc(r, 48)), GPoint(cx + sc(r, 52), cy - sc(r, 18)));
        if (mp > 50) {
          graphics_draw_line(ctx, GPoint(cx + sc(r, 42), cy - sc(r, 64)), GPoint(cx + sc(r, 68), cy - sc(r, 38)));
        }
      }
      break;
    }

    case ICON_MIC: {
      // Pill microphone capsule + cradle + stand
      GRect cap = GRect(cx - sc(r, 28), cy - sc(r, 74), sc(r, 56), sc(r, 82));
      graphics_context_set_fill_color(ctx, accent);
      graphics_fill_rect(ctx, cap, sc(r, 28), GCornersAll);
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_draw_round_rect(ctx, cap, sc(r, 28));
      // Cradle U-frame
      graphics_draw_line(ctx, GPoint(cx - sc(r, 46), cy - sc(r, 10)), GPoint(cx - sc(r, 46), cy + sc(r, 22)));
      graphics_draw_line(ctx, GPoint(cx + sc(r, 46), cy - sc(r, 10)), GPoint(cx + sc(r, 46), cy + sc(r, 22)));
      graphics_draw_line(ctx, GPoint(cx - sc(r, 46), cy + sc(r, 22)), GPoint(cx + sc(r, 46), cy + sc(r, 22)));
      // Stem + foot
      graphics_draw_line(ctx, GPoint(cx, cy + sc(r, 22)), GPoint(cx, cy + sc(r, 62)));
      graphics_draw_line(ctx, GPoint(cx - sc(r, 32), cy + sc(r, 62)), GPoint(cx + sc(r, 32), cy + sc(r, 62)));
      if (mp > 25) {
        graphics_context_set_stroke_color(ctx, accent);
        graphics_draw_line(ctx, GPoint(cx + sc(r, 62), cy - sc(r, 44)), GPoint(cx + sc(r, 62), cy - sc(r, 12)));
        graphics_draw_line(ctx, GPoint(cx - sc(r, 62), cy - sc(r, 44)), GPoint(cx - sc(r, 62), cy - sc(r, 12)));
      }
      break;
    }

    case ICON_BATTERY: {
      // Chunky horizontal battery with popping charge bars
      GRect body = GRect(cx - sc(r, 76), cy - sc(r, 42), sc(r, 136), sc(r, 84));
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_rect(ctx, body, 4, GCornersAll);
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_draw_round_rect(ctx, body, 4);
      graphics_context_set_fill_color(ctx, stroke);
      graphics_fill_rect(ctx, GRect(body.origin.x + body.size.w, cy - sc(r, 18), sc(r, 16), sc(r, 36)), 2, GCornersRight);
      int bars = (mp == 0) ? 3 : (mp < 33 ? 1 : (mp < 66 ? 2 : 3));
      graphics_context_set_fill_color(ctx, accent);
      for (int i = 0; i < bars; i++) {
        graphics_fill_rect(ctx, GRect(body.origin.x + sc(r, 14 + i * 38), body.origin.y + sc(r, 14),
                                      sc(r, 28), body.size.h - sc(r, 28)), 2, GCornersAll);
      }
      break;
    }

    case ICON_GAMEPAD: {
      // Retro controller with D-pad + accent A/B buttons
      GRect pad = GRect(cx - sc(r, 82), cy - sc(r, 40), sc(r, 164), sc(r, 84));
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_rect(ctx, pad, sc(r, 28), GCornersAll);
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_draw_round_rect(ctx, pad, sc(r, 28));
      // D-pad
      graphics_draw_line(ctx, GPoint(cx - sc(r, 48), cy), GPoint(cx - sc(r, 18), cy));
      graphics_draw_line(ctx, GPoint(cx - sc(r, 33), cy - sc(r, 15)), GPoint(cx - sc(r, 33), cy + sc(r, 15)));
      // A/B buttons
      graphics_context_set_fill_color(ctx, accent);
      graphics_fill_circle(ctx, GPoint(cx + sc(r, 28), cy + sc(r, 10)), sc(r, 12));
      graphics_fill_circle(ctx, GPoint(cx + sc(r, 50), cy - sc(r, 10)), sc(r, 12));
      if (mp > 35) {
        graphics_context_set_fill_color(ctx, fill);
        graphics_fill_circle(ctx, GPoint(cx + sc(r, 50), cy - sc(r, 10)), 2);
      }
      break;
    }

    case ICON_COFFEE: {
      // Warm mug + handle + rising steam wisps
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_draw_round_rect(ctx, GRect(cx + sc(r, 28), cy - sc(r, 8), sc(r, 44), sc(r, 48)), 6);
      GRect cup = GRect(cx - sc(r, 56), cy - sc(r, 18), sc(r, 98), sc(r, 82));
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_rect(ctx, cup, 5, GCornersBottom);
      graphics_context_set_fill_color(ctx, accent);
      graphics_fill_rect(ctx, GRect(cup.origin.x, cy + sc(r, 16), cup.size.w, sc(r, 22)), 0, GCornerNone);
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_draw_round_rect(ctx, cup, 5);
      int16_t sy = (int16_t)(pop / 3);
      graphics_context_set_stroke_color(ctx, accent);
      graphics_draw_line(ctx, GPoint(cx - sc(r, 24), cy - sc(r, 34) - sy), GPoint(cx - sc(r, 14), cy - sc(r, 64) - sy));
      graphics_draw_line(ctx, GPoint(cx + sc(r, 8), cy - sc(r, 34) - sy), GPoint(cx + sc(r, 18), cy - sc(r, 64) - sy));
      break;
    }

    case ICON_CLOUD: {
      // Fluffy cloud with staggered raindrops
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_circle(ctx, GPoint(cx - sc(r, 34), cy + sc(r, 6)), sc(r, 30));
      graphics_fill_circle(ctx, GPoint(cx + sc(r, 34), cy + sc(r, 6)), sc(r, 28));
      graphics_fill_circle(ctx, GPoint(cx - sc(r, 2), cy - sc(r, 14)), sc(r, 40));
      graphics_fill_rect(ctx, GRect(cx - sc(r, 34), cy + sc(r, 4), sc(r, 68), sc(r, 32)), 0, GCornerNone);
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_draw_circle(ctx, GPoint(cx - sc(r, 34), cy + sc(r, 6)), sc(r, 30));
      graphics_draw_circle(ctx, GPoint(cx + sc(r, 34), cy + sc(r, 6)), sc(r, 28));
      graphics_draw_circle(ctx, GPoint(cx - sc(r, 2), cy - sc(r, 14)), sc(r, 40));
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_rect(ctx, GRect(cx - sc(r, 34), cy + sc(r, 2), sc(r, 68), sc(r, 30)), 0, GCornerNone);
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_draw_line(ctx, GPoint(cx - sc(r, 42), cy + sc(r, 34)), GPoint(cx + sc(r, 42), cy + sc(r, 34)));
      if (mp > 15) {
        graphics_context_set_stroke_color(ctx, accent);
        graphics_draw_line(ctx, GPoint(cx - sc(r, 28), cy + sc(r, 50)), GPoint(cx - sc(r, 36), cy + sc(r, 70)));
        graphics_draw_line(ctx, GPoint(cx, cy + sc(r, 54)), GPoint(cx, cy + sc(r, 74)));
        graphics_draw_line(ctx, GPoint(cx + sc(r, 28), cy + sc(r, 50)), GPoint(cx + sc(r, 22), cy + sc(r, 70)));
      }
      break;
    }

    case ICON_CALC: {
      // Pocket calculator with accent screen + 4 button dots
      GRect body = GRect(cx - sc(r, 58), cy - sc(r, 74), sc(r, 116), sc(r, 148));
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_rect(ctx, body, 5, GCornersAll);
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_draw_round_rect(ctx, body, 5);
      GRect screen = GRect(cx - sc(r, 38), cy - sc(r, 56), sc(r, 76), sc(r, 38));
      graphics_context_set_fill_color(ctx, accent);
      graphics_fill_rect(ctx, screen, 2, GCornersAll);
      graphics_draw_round_rect(ctx, screen, 2);
      for (int row = 0; row < 2; row++) {
        for (int col = 0; col < 2; col++) {
          int16_t bx = (int16_t)(cx + (col == 0 ? -sc(r, 22) : sc(r, 22)));
          int16_t by = (int16_t)(cy + sc(r, 10 + row * 36));
          graphics_context_set_fill_color(ctx, (row == 1 && col == 1) ? accent : stroke);
          graphics_fill_circle(ctx, GPoint(bx, by), (r >= 24) ? 5 : 3);
        }
      }
      break;
    }

    case ICON_LOCK: {
      // Padlock with popping shackle
      int16_t sh_lift = (mp > 20 && mp < 70) ? sc(r, 14) : 0;
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_context_set_stroke_width(ctx, (r >= 24) ? 4 : 3);
      graphics_draw_round_rect(ctx, GRect(cx - sc(r, 34), cy - sc(r, 74) - sh_lift, sc(r, 68), sc(r, 74)), sc(r, 28));
      GRect body = GRect(cx - sc(r, 58), cy - sc(r, 14), sc(r, 116), sc(r, 88));
      graphics_context_set_fill_color(ctx, accent);
      graphics_fill_rect(ctx, body, 6, GCornersAll);
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_context_set_stroke_width(ctx, sw);
      graphics_draw_round_rect(ctx, body, 6);
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_circle(ctx, GPoint(cx, cy + sc(r, 22)), sc(r, 14));
      graphics_fill_rect(ctx, GRect(cx - sc(r, 6), cy + sc(r, 28), sc(r, 12), sc(r, 26)), 1, GCornersBottom);
      break;
    }

    case ICON_FLAME: {
      // Cute layered flame with rising ember spark
      GPoint outer[6] = {
        { 0, (int16_t)-sc(r, 82) },
        { sc(r, 48), (int16_t)-sc(r, 12) },
        { sc(r, 56), sc(r, 32) },
        { 0, sc(r, 76) },
        { (int16_t)-sc(r, 56), sc(r, 32) },
        { (int16_t)-sc(r, 48), (int16_t)-sc(r, 12) },
      };
      draw_poly(ctx, outer, 6, cx, cy, accent, stroke, sw);
      GPoint inner[4] = {
        { 0, (int16_t)-sc(r, 18) },
        { sc(r, 24), sc(r, 26) },
        { 0, sc(r, 58) },
        { (int16_t)-sc(r, 24), sc(r, 26) },
      };
      draw_poly(ctx, inner, 4, cx, cy, fill, GColorClear, 0);
      if (mp > 20) {
        graphics_context_set_fill_color(ctx, accent);
        graphics_fill_circle(ctx, GPoint(cx + sc(r, 34), (int16_t)(cy - sc(r, 66) - pop / 2)), 2);
      }
      break;
    }

    case ICON_DIAMOND: {
      // Skyrim Level-5 Quest Gem: bold outer diamond, nested accent inner diamond, cardinal pips
      GPoint outer[4] = {
        { 0, (int16_t)-sc(r, 76) },
        { sc(r, 62), 0 },
        { 0, sc(r, 76) },
        { (int16_t)-sc(r, 62), 0 },
      };
      draw_poly(ctx, outer, 4, cx, cy, fill, stroke, sw);
      GPoint inner[4] = {
        { 0, (int16_t)-sc(r, 38) },
        { sc(r, 30), 0 },
        { 0, sc(r, 38) },
        { (int16_t)-sc(r, 30), 0 },
      };
      draw_poly(ctx, inner, 4, cx, cy, accent, stroke, 1);
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_circle(ctx, GPoint(cx, cy), (r >= 24) ? 2 : 1);
      // 4 short cardinal N/E/S/W pip lines (stroke at rest, popping outward in accent when mp > 25)
      bool popped = (mp > 25);
      int16_t p_off = popped ? (int16_t)(pop / 4) : 0;
      graphics_context_set_stroke_color(ctx, popped ? accent : stroke);
      graphics_context_set_stroke_width(ctx, (r >= 24) ? 2 : 1);
      int16_t py0 = (int16_t)(sc(r, 82) + p_off);
      int16_t py1 = (int16_t)(sc(r, 94) + p_off);
      int16_t px0 = (int16_t)(sc(r, 68) + p_off);
      int16_t px1 = (int16_t)(sc(r, 84) + p_off);
      graphics_draw_line(ctx, GPoint(cx, (int16_t)(cy - py0)), GPoint(cx, (int16_t)(cy - py1)));
      graphics_draw_line(ctx, GPoint(cx, (int16_t)(cy + py0)), GPoint(cx, (int16_t)(cy + py1)));
      graphics_draw_line(ctx, GPoint((int16_t)(cx - px0), cy), GPoint((int16_t)(cx - px1), cy));
      graphics_draw_line(ctx, GPoint((int16_t)(cx + px0), cy), GPoint((int16_t)(cx + px1), cy));
      break;
    }

    case ICON_BOOK: {
      // Chunky hardcover journal with accent spine + ribbon
      int16_t bx = (int16_t)(cx - sc(r, 56));
      int16_t by = (int16_t)(cy - sc(r, 70));
      int16_t bw = sc(r, 112);
      int16_t bh = sc(r, 136);
      GRect cover = GRect(bx, by, bw, bh);
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_rect(ctx, cover, 3, GCornersAll);
      GRect spine = GRect(bx, by, sc(r, 30), bh);
      graphics_context_set_fill_color(ctx, accent);
      graphics_fill_rect(ctx, spine, 3, GCornersLeft);
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_context_set_stroke_width(ctx, sw);
      graphics_draw_round_rect(ctx, cover, 3);
      graphics_draw_line(ctx, GPoint((int16_t)(bx + sc(r, 30)), by),
                         GPoint((int16_t)(bx + sc(r, 30)), (int16_t)(by + bh)));
      graphics_context_set_stroke_width(ctx, 1);
      graphics_draw_line(ctx, GPoint((int16_t)(bx + sc(r, 46)), (int16_t)(by + sc(r, 40))),
                         GPoint((int16_t)(bx + bw - sc(r, 18)), (int16_t)(by + sc(r, 40))));
      graphics_draw_line(ctx, GPoint((int16_t)(bx + sc(r, 46)), (int16_t)(by + sc(r, 68))),
                         GPoint((int16_t)(bx + bw - sc(r, 24)), (int16_t)(by + sc(r, 68))));
      int16_t rib_h = (int16_t)(sc(r, 20) + ((mp > 20) ? pop / 3 : 0));
      GRect rib = GRect((int16_t)(bx + bw - sc(r, 38)), (int16_t)(by + bh - 2), sc(r, 22), rib_h);
      graphics_context_set_fill_color(ctx, accent);
      graphics_fill_rect(ctx, rib, 0, GCornerNone);
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_draw_rect(ctx, rib);
      break;
    }

    case ICON_CART: {
      // Chunky shopping cart: white basket, bold black outline, accent parcel & wheels
      int16_t hop = (mp > 20) ? (int16_t)(pop / 3) : 0;
      GRect pkg = GRect((int16_t)(cx - sc(r, 8)), (int16_t)(cy - sc(r, 64) - hop),
                        sc(r, 44), sc(r, 36));
      graphics_context_set_fill_color(ctx, accent);
      graphics_fill_rect(ctx, pkg, 2, GCornersTop);
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_context_set_stroke_width(ctx, 1);
      graphics_draw_round_rect(ctx, pkg, 2);

      // Handle
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_context_set_stroke_width(ctx, sw);
      graphics_draw_line(ctx, GPoint((int16_t)(cx - sc(r, 78)), (int16_t)(cy - sc(r, 54))),
                         GPoint((int16_t)(cx - sc(r, 56)), (int16_t)(cy - sc(r, 54))));
      graphics_draw_line(ctx, GPoint((int16_t)(cx - sc(r, 56)), (int16_t)(cy - sc(r, 54))),
                         GPoint((int16_t)(cx - sc(r, 48)), (int16_t)(cy - sc(r, 34))));

      // Basket
      GPoint basket[4] = {
        { (int16_t)-sc(r, 50), (int16_t)-sc(r, 34) },
        { sc(r, 68), (int16_t)-sc(r, 34) },
        { sc(r, 50), sc(r, 22) },
        { (int16_t)-sc(r, 34), sc(r, 22) },
      };
      draw_poly(ctx, basket, 4, cx, cy, fill, stroke, sw);

      // Lower frame + wheels
      graphics_draw_line(ctx, GPoint((int16_t)(cx - sc(r, 34)), (int16_t)(cy + sc(r, 22))),
                         GPoint((int16_t)(cx - sc(r, 30)), (int16_t)(cy + sc(r, 40))));
      graphics_draw_line(ctx, GPoint((int16_t)(cx - sc(r, 30)), (int16_t)(cy + sc(r, 40))),
                         GPoint((int16_t)(cx + sc(r, 46)), (int16_t)(cy + sc(r, 40))));
      int16_t wr = sc(r, 16);
      graphics_context_set_fill_color(ctx, accent);
      graphics_fill_circle(ctx, GPoint((int16_t)(cx - sc(r, 20)), (int16_t)(cy + sc(r, 58))), wr);
      graphics_draw_circle(ctx, GPoint((int16_t)(cx - sc(r, 20)), (int16_t)(cy + sc(r, 58))), wr);
      graphics_fill_circle(ctx, GPoint((int16_t)(cx + sc(r, 38)), (int16_t)(cy + sc(r, 58))), wr);
      graphics_draw_circle(ctx, GPoint((int16_t)(cx + sc(r, 38)), (int16_t)(cy + sc(r, 58))), wr);
      break;
    }

    case ICON_CHECK: {
      // Chunky white checkbox with bold accent checkmark
      GRect box = GRect((int16_t)(cx - sc(r, 62)), (int16_t)(cy - sc(r, 60)),
                        sc(r, 124), sc(r, 124));
      graphics_context_set_fill_color(ctx, fill);
      graphics_fill_rect(ctx, box, 5, GCornersAll);
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_context_set_stroke_width(ctx, sw);
      graphics_draw_round_rect(ctx, box, 5);
      graphics_context_set_stroke_color(ctx, accent);
      graphics_context_set_stroke_width(ctx, (r >= 24) ? 5 : 3);
      int16_t tip_x = (int16_t)(cx + sc(r, 54) + ((mp > 15) ? pop / 4 : 0));
      int16_t tip_y = (int16_t)(cy - sc(r, 36) - ((mp > 15) ? pop / 4 : 0));
      graphics_draw_line(ctx, GPoint((int16_t)(cx - sc(r, 34)), (int16_t)(cy + sc(r, 4))),
                         GPoint((int16_t)(cx - sc(r, 6)), (int16_t)(cy + sc(r, 34))));
      graphics_draw_line(ctx, GPoint((int16_t)(cx - sc(r, 6)), (int16_t)(cy + sc(r, 34))),
                         GPoint(tip_x, tip_y));
      if (mp > 35) {
        draw_spark_cross(ctx, (int16_t)(cx + sc(r, 58)), (int16_t)(cy - sc(r, 62)),
                         (int16_t)(2 + pop / 4), accent);
      }
      break;
    }

    case ICON_OBELISK: {
      // Bold floating Obelisk monolith diamond with central eye & aura ticks
      int16_t hover = (mp > 15 && mp < 85) ? (int16_t)(-pop / 4) : 0;
      int16_t ocy = (int16_t)(cy + hover);
      GPoint mono[4] = {
        { 0, (int16_t)-sc(r, 86) },
        { sc(r, 60), 0 },
        { 0, sc(r, 86) },
        { (int16_t)-sc(r, 60), 0 },
      };
      draw_poly(ctx, mono, 4, cx, ocy, accent, stroke, sw);

      // Clean bold white eye diamond inside the monolith
      GPoint eye[4] = {
        { 0, (int16_t)-sc(r, 24) },
        { sc(r, 34), 0 },
        { 0, sc(r, 24) },
        { (int16_t)-sc(r, 34), 0 },
      };
      draw_poly(ctx, eye, 4, cx, ocy, fill, stroke, (r >= 24) ? 2 : 1);

      // Bold solid pupil
      graphics_context_set_fill_color(ctx, stroke);
      graphics_fill_circle(ctx, GPoint(cx, ocy), (r >= 24) ? 4 : ((r >= 14) ? 3 : 2));

      // Subtle side aura ticks (echoing Clairvoyance/Obelisk style without clutter)
      graphics_context_set_stroke_color(ctx, stroke);
      graphics_context_set_stroke_width(ctx, (r >= 24) ? 2 : 1);
      int16_t tick_off = (int16_t)(sc(r, 72) + ((mp > 25) ? pop / 4 : 0));
      graphics_draw_line(ctx, GPoint((int16_t)(cx - tick_off), ocy),
                         GPoint((int16_t)(cx - tick_off - sc(r, 14)), ocy));
      graphics_draw_line(ctx, GPoint((int16_t)(cx + tick_off), ocy),
                         GPoint((int16_t)(cx + tick_off + sc(r, 14)), ocy));
      if (mp > 35) {
        draw_spark_cross(ctx, (int16_t)(cx + sc(r, 64)), (int16_t)(ocy - sc(r, 58)),
                         (int16_t)(2 + pop / 5), accent);
      }
      break;
    }

    case ICON_STAR:
    default: {
      GPoint star[10];
      int16_t outer = (int16_t)(sc(r, 82) + pop / 4);
      int16_t inner = sc(r, 38);
      for (int i = 0; i < 10; i++) {
        int32_t a = -TRIG_MAX_ANGLE / 4 + (TRIG_MAX_ANGLE * i) / 10;
        int16_t rad = (i & 1) ? inner : outer;
        star[i].x = (int16_t)((cos_lookup(a) * rad) / TRIG_MAX_RATIO);
        star[i].y = (int16_t)((sin_lookup(a) * rad) / TRIG_MAX_RATIO);
      }
      draw_poly(ctx, star, 10, cx, cy, accent, stroke, sw);
      if (mp > 35) {
        graphics_context_set_fill_color(ctx, fill);
        graphics_fill_circle(ctx, GPoint(cx, cy), (r >= 24) ? 4 : 2);
      }
      break;
    }
  }
}

void launchpad_draw_custom_icon(GContext *ctx, const uint8_t *icon_data,
                                int16_t cx, int16_t cy, int16_t draw_size) {
  if (!icon_data || icon_data[0] != CUSTOM_ICON_W || icon_data[1] != CUSTOM_ICON_H) return;
  if (draw_size < 12) draw_size = 12;
  if (draw_size > 56) draw_size = 56;
  int16_t x0 = (int16_t)(cx - draw_size / 2);
  int16_t y0 = (int16_t)(cy - draw_size / 2);
  const uint8_t *palette = &icon_data[2];
  const uint8_t *packed = &icon_data[2 + CUSTOM_ICON_PALETTE_LEN];

#ifdef PBL_COLOR
  GBitmap *fb = graphics_capture_frame_buffer(ctx);
  if (!fb) return;
  GRect fb_b = gbitmap_get_bounds(fb);
  uint8_t *fb_data = gbitmap_get_data(fb);
  uint16_t stride = gbitmap_get_bytes_per_row(fb);

  for (int16_t dy = 0; dy < draw_size; dy++) {
    int16_t py = (int16_t)(y0 + dy);
    if (py < 0 || py >= fb_b.size.h) continue;
    int16_t iy = (int16_t)((dy * CUSTOM_ICON_H) / draw_size);
    int16_t row_off = (int16_t)(iy * CUSTOM_ICON_W);
    uint8_t *row = &fb_data[py * stride];
    for (int16_t dx = 0; dx < draw_size; dx++) {
      int16_t px = (int16_t)(x0 + dx);
      if (px < 0 || px >= fb_b.size.w) continue;
      int16_t ix = (int16_t)((dx * CUSTOM_ICON_W) / draw_size);
      uint8_t byte = packed[(row_off + ix) >> 1];
      uint8_t idx = (ix & 1) ? (uint8_t)(byte & 0x0F) : (uint8_t)((byte >> 4) & 0x0F);
      if (idx == 0) continue;
      uint8_t raw_c = palette[idx];
      if (raw_c == 0) continue;
      row[px] = (uint8_t)(raw_c | 0xC0);
    }
  }
  graphics_release_frame_buffer(ctx, fb);
#else
  for (int16_t dy = 0; dy < draw_size; dy++) {
    int16_t py = (int16_t)(y0 + dy);
    int16_t iy = (int16_t)((dy * CUSTOM_ICON_H) / draw_size);
    int16_t row_off = (int16_t)(iy * CUSTOM_ICON_W);
    for (int16_t dx = 0; dx < draw_size; dx++) {
      int16_t px = (int16_t)(x0 + dx);
      int16_t ix = (int16_t)((dx * CUSTOM_ICON_W) / draw_size);
      uint8_t byte = packed[(row_off + ix) >> 1];
      uint8_t idx = (ix & 1) ? (uint8_t)(byte & 0x0F) : (uint8_t)((byte >> 4) & 0x0F);
      if (idx == 0) continue;
      uint8_t raw_c = palette[idx];
      if (raw_c == 0) continue;
      uint8_t r2 = (uint8_t)((raw_c >> 4) & 0x03);
      uint8_t g2 = (uint8_t)((raw_c >> 2) & 0x03);
      uint8_t b2 = (uint8_t)(raw_c & 0x03);
      graphics_context_set_stroke_color(ctx, (r2 + g2 + b2 <= 5) ? GColorBlack : GColorWhite);
      graphics_draw_pixel(ctx, GPoint(px, py));
    }
  }
#endif
}
