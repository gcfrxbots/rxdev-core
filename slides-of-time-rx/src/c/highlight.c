#include "highlight.h"

// 4x4 Bayer matrix (values 0..15) for smooth ordered dithering.
static const uint8_t k_bayer4[4][4] = {
  {  0,  8,  2, 10 },
  { 12,  4, 14,  6 },
  {  3, 11,  1,  9 },
  { 15,  7, 13,  5 },
};

static bool bayer_pick(int x, int y, int threshold_0_16) {
  return k_bayer4[y & 3][x & 3] < threshold_0_16;
}

#if defined(PBL_COLOR)
static GColor rgb_to_pebble(uint8_t r, uint8_t g, uint8_t b) {
  return GColorFromRGB(r, g, b);
}

static GColor hex_to_pebble(uint32_t hex) {
  uint8_t r = (uint8_t)((hex >> 16) & 0xFF);
  uint8_t g = (uint8_t)((hex >> 8) & 0xFF);
  uint8_t b = (uint8_t)(hex & 0xFF);
  return rgb_to_pebble(r, g, b);
}
#endif

static uint8_t effective_invert(const SotConfig *cfg, bool bt_connected) {
  uint8_t inv = cfg->invert_screen;
  if (!bt_connected) {
    if (cfg->bt_icon == BT_ALERT_INVERT) inv = (inv == INVERT_EVERYTHING) ? INVERT_DISABLED : INVERT_EVERYTHING;
    else if (cfg->bt_icon == BT_ALERT_INVERT_WOH) inv = (inv == INVERT_WITHOUT_HL) ? INVERT_DISABLED : INVERT_WITHOUT_HL;
    else if (cfg->bt_icon == BT_ALERT_INVERT_HO) inv = (inv == INVERT_HL_ONLY) ? INVERT_DISABLED : INVERT_HL_ONLY;
  }
  return inv;
}

void sot_resolve_palette(const SotConfig *cfg, bool bt_connected, SotPalette *out) {
  uint8_t inv = effective_invert(cfg, bt_connected);
  bool inv_bg = (inv == INVERT_EVERYTHING || inv == INVERT_WITHOUT_HL);
  bool inv_hl = (inv == INVERT_EVERYTHING || inv == INVERT_HL_ONLY);

  out->bg = inv_bg ? GColorWhite : GColorBlack;
  out->fg_main = inv_bg ? GColorBlack : GColorWhite;
#if defined(PBL_COLOR)
  out->fg_dim = inv_bg ? GColorLightGray : GColorDarkGray;
  out->dim_dither_50 = false;
  out->center_outline = false;
  out->center_outline_color = GColorBlack;
  out->fg_center = inv_hl ? GColorBlack : GColorWhite;

  // Automatic high-contrast text on pure black/white single-color highlight.
  if (cfg->highlight_mode == HL_COLOR_SINGLE) {
    uint32_t c = cfg->highlight_color & 0xFFFFFF;
    if (!inv_hl && c == 0xFFFFFF) out->fg_center = GColorBlack;
    else if (inv_hl && c == 0x000000) out->fg_center = GColorWhite;
  } else if (cfg->highlight_mode == HL_COLOR_NONE) {
    out->fg_center = inv_hl ? (inv_bg ? GColorWhite : GColorBlack) : out->fg_main;
  }
#else
  out->fg_dim = out->fg_main;
  out->dim_dither_50 = true;
  out->center_outline = false;
  out->center_outline_color = GColorBlack;
  out->fg_center = inv_hl ? GColorBlack : GColorWhite;

  switch (cfg->highlight_mode) {
    case HL_BW_NONE:
      out->fg_center = out->fg_main;
      break;
    case HL_BW_INVERTED:
      out->fg_center = inv_bg ? GColorWhite : GColorBlack;
      break;
    case HL_BW_GRAY:
    case HL_BW_DARK_GRAY:
    case HL_BW_STRIPES:
      // Exact match to shot_5.png: white center digits with crisp 1px black border on dithered gray!
      out->fg_center = inv_hl ? GColorBlack : GColorWhite;
      out->center_outline = true;
      out->center_outline_color = inv_hl ? GColorWhite : GColorBlack;
      break;
    case HL_BW_BOX:
      out->fg_center = out->fg_main;
      break;
    default:
      out->fg_center = out->fg_main;
      break;
  }
#endif
}

static void fill_bayer_blend(GContext *ctx, int16_t x0, int16_t y0, int16_t w, int16_t h,
                             GColor c1, GColor c2, int threshold_0_16) {
  graphics_context_set_fill_color(ctx, c1);
  graphics_fill_rect(ctx, GRect(x0, y0, w, h), 0, GCornerNone);
  graphics_context_set_stroke_color(ctx, c2);
  for (int16_t y = y0; y < y0 + h; y++) {
    for (int16_t x = x0; x < x0 + w; x++) {
      if (bayer_pick(x, y, threshold_0_16)) {
        graphics_draw_pixel(ctx, GPoint(x, y));
      }
    }
  }
}

#if defined(PBL_COLOR)
static uint8_t clamp_u8(int v) {
  if (v < 0) return 0;
  if (v > 255) return 255;
  return (uint8_t)v;
}

static void draw_smooth_grad_2(GContext *ctx, int16_t w, int16_t y0, int16_t h,
                               uint32_t hex1, uint32_t hex2, bool horiz) {
  int r1 = (hex1 >> 16) & 0xFF, g1 = (hex1 >> 8) & 0xFF, b1 = hex1 & 0xFF;
  int r2 = (hex2 >> 16) & 0xFF, g2 = (hex2 >> 8) & 0xFF, b2 = hex2 & 0xFF;
  int span = horiz ? (w - 1) : (h - 1);
  if (span < 1) span = 1;

  for (int16_t y = 0; y < h; y++) {
    for (int16_t x = 0; x < w; x++) {
      int pos = horiz ? x : y;
      // Quantize RGB222 with Bayer 4x4 dithering so gradients look silky smooth on 64-color Pebble!
      int d = (k_bayer4[y & 3][x & 3] - 7) * 5;
      int r = r1 + ((r2 - r1) * pos) / span + d;
      int g = g1 + ((g2 - g1) * pos) / span + d;
      int b = b1 + ((b2 - b1) * pos) / span + d;
      graphics_context_set_stroke_color(ctx, GColorFromRGB(clamp_u8(r), clamp_u8(g), clamp_u8(b)));
      graphics_draw_pixel(ctx, GPoint(x, (int16_t)(y0 + y)));
    }
  }
}

static void draw_smooth_grad_3(GContext *ctx, int16_t w, int16_t y0, int16_t h,
                               uint32_t hex1, uint32_t hex2, uint32_t hex3, bool horiz) {
  int span = horiz ? w : h;
  int half = span / 2;
  if (half < 1) half = 1;
  int r1 = (hex1 >> 16) & 0xFF, g1 = (hex1 >> 8) & 0xFF, b1 = hex1 & 0xFF;
  int r2 = (hex2 >> 16) & 0xFF, g2 = (hex2 >> 8) & 0xFF, b2 = hex2 & 0xFF;
  int r3 = (hex3 >> 16) & 0xFF, g3 = (hex3 >> 8) & 0xFF, b3 = hex3 & 0xFF;

  for (int16_t y = 0; y < h; y++) {
    for (int16_t x = 0; x < w; x++) {
      int pos = horiz ? x : y;
      int d = (k_bayer4[y & 3][x & 3] - 7) * 5;
      int r, g, b;
      if (pos < half) {
        r = r1 + ((r2 - r1) * pos) / half + d;
        g = g1 + ((g2 - g1) * pos) / half + d;
        b = b1 + ((b2 - b1) * pos) / half + d;
      } else {
        int p2 = pos - half;
        int s2 = span - half;
        if (s2 < 1) s2 = 1;
        r = r2 + ((r3 - r2) * p2) / s2 + d;
        g = g2 + ((g3 - g2) * p2) / s2 + d;
        b = b2 + ((b3 - b2) * p2) / s2 + d;
      }
      graphics_context_set_stroke_color(ctx, GColorFromRGB(clamp_u8(r), clamp_u8(g), clamp_u8(b)));
      graphics_draw_pixel(ctx, GPoint(x, (int16_t)(y0 + y)));
    }
  }
}

static void draw_dith_grad_2(GContext *ctx, int16_t w, int16_t y0, int16_t h,
                             GColor c1, GColor c2, bool horiz) {
  int span = horiz ? w : h;
  if (span < 1) span = 1;
  for (int16_t y = 0; y < h; y++) {
    for (int16_t x = 0; x < w; x++) {
      int pos = horiz ? x : y;
      int thr = (pos * 17) / span;
      graphics_context_set_stroke_color(ctx, bayer_pick(x, y, thr) ? c2 : c1);
      graphics_draw_pixel(ctx, GPoint(x, (int16_t)(y0 + y)));
    }
  }
}

static void draw_dith_grad_3(GContext *ctx, int16_t w, int16_t y0, int16_t h,
                             GColor c1, GColor c2, GColor c3, bool horiz) {
  int span = horiz ? w : h;
  int half = span / 2;
  if (half < 1) half = 1;
  for (int16_t y = 0; y < h; y++) {
    for (int16_t x = 0; x < w; x++) {
      int pos = horiz ? x : y;
      GColor col;
      if (pos < half) {
        int thr = (pos * 17) / half;
        col = bayer_pick(x, y, thr) ? c2 : c1;
      } else {
        int thr = ((pos - half) * 17) / (span - half > 0 ? span - half : 1);
        col = bayer_pick(x, y, thr) ? c3 : c2;
      }
      graphics_context_set_stroke_color(ctx, col);
      graphics_draw_pixel(ctx, GPoint(x, (int16_t)(y0 + y)));
    }
  }
}
#endif

void sot_draw_highlight(GContext *ctx, const SotConfig *cfg, const SotMetrics *m,
                        const SotPalette *pal, bool bt_connected) {
  const int16_t w = m->screen_w;
  const int16_t y0 = m->hl_y;
  const int16_t h = m->hl_h;
  const int16_t y1 = (int16_t)(y0 + h);
  (void)bt_connected;

#if defined(PBL_COLOR)
  GColor c1 = hex_to_pebble(cfg->highlight_color);
  GColor c2 = hex_to_pebble(cfg->highlight_color_2);
  GColor c3 = hex_to_pebble(cfg->highlight_color_3);
  int thr = (cfg->dither_percent * 16 + 50) / 100;

  switch (cfg->highlight_mode) {
    case HL_COLOR_NONE:
      break;

    case HL_COLOR_SINGLE:
      graphics_context_set_fill_color(ctx, c1);
      graphics_fill_rect(ctx, GRect(0, y0, w, h), 0, GCornerNone);
      break;

    case HL_COLOR_DITHERED:
      fill_bayer_blend(ctx, 0, y0, w, h, pal->bg, c1, thr);
      break;

    case HL_COLOR_BOX:
      graphics_context_set_fill_color(ctx, c1);
      graphics_fill_rect(ctx, GRect(0, y0, w, 2), 0, GCornerNone);
      graphics_fill_rect(ctx, GRect(0, y1 - 2, w, 2), 0, GCornerNone);
      break;

    case HL_COLOR_BOLD_BOX:
      graphics_context_set_fill_color(ctx, c1);
      graphics_fill_rect(ctx, GRect(0, y0, w, 4), 0, GCornerNone);
      graphics_fill_rect(ctx, GRect(0, y1 - 4, w, 4), 0, GCornerNone);
      break;

    case HL_COLOR_STRIPES:
      graphics_context_set_stroke_color(ctx, c1);
      for (int16_t y = y0; y < y1; y += 2) {
        graphics_draw_line(ctx, GPoint(0, y), GPoint(w - 1, y));
      }
      break;

    case HL_COLOR_SMOOTH_GRAD_V2:
      draw_smooth_grad_2(ctx, w, y0, h, cfg->highlight_color, cfg->highlight_color_2, false);
      break;

    case HL_COLOR_SMOOTH_GRAD_H2:
      draw_smooth_grad_2(ctx, w, y0, h, cfg->highlight_color, cfg->highlight_color_2, true);
      break;

    case HL_COLOR_DITH_GRAD_V2:
      draw_dith_grad_2(ctx, w, y0, h, c1, c2, false);
      break;

    case HL_COLOR_DITH_GRAD_H2:
      draw_dith_grad_2(ctx, w, y0, h, c1, c2, true);
      break;

    case HL_COLOR_RAINBOW: {
      // Exact 6 rainbow stripes measured from shot_3.png!
      static const uint32_t k_rb[6] = {
        0xFF0000, // Red
        0xFF5500, // Orange
        0xFFAA00, // Chrome Yellow
        0x005500, // Dark Green
        0x0000FF, // Blue
        0xAA00AA, // Purple
      };
      for (int i = 0; i < 6; i++) {
        int16_t sy = (int16_t)(y0 + (h * i) / 6);
        int16_t ey = (int16_t)(y0 + (h * (i + 1)) / 6);
        graphics_context_set_fill_color(ctx, hex_to_pebble(k_rb[i]));
        graphics_fill_rect(ctx, GRect(0, sy, w, (int16_t)(ey - sy)), 0, GCornerNone);
      }
      break;
    }

    case HL_COLOR_SMOOTH_GRAD_V3:
      draw_smooth_grad_3(ctx, w, y0, h, cfg->highlight_color, cfg->highlight_color_2, cfg->highlight_color_3, false);
      break;

    case HL_COLOR_SMOOTH_GRAD_H3:
      draw_smooth_grad_3(ctx, w, y0, h, cfg->highlight_color, cfg->highlight_color_2, cfg->highlight_color_3, true);
      break;

    case HL_COLOR_DITH_GRAD_V3:
      draw_dith_grad_3(ctx, w, y0, h, c1, c2, c3, false);
      break;

    case HL_COLOR_DITH_GRAD_H3:
      draw_dith_grad_3(ctx, w, y0, h, c1, c2, c3, true);
      break;

    case HL_COLOR_TWO_STRIPES:
      graphics_context_set_fill_color(ctx, c1);
      graphics_fill_rect(ctx, GRect(0, y0, w, h / 2), 0, GCornerNone);
      graphics_context_set_fill_color(ctx, c2);
      graphics_fill_rect(ctx, GRect(0, y0 + h / 2, w, h - h / 2), 0, GCornerNone);
      break;

    case HL_COLOR_THREE_STRIPES: {
      int16_t s1 = (int16_t)(h / 3);
      int16_t s2 = (int16_t)((h * 2) / 3);
      graphics_context_set_fill_color(ctx, c1);
      graphics_fill_rect(ctx, GRect(0, y0, w, s1), 0, GCornerNone);
      graphics_context_set_fill_color(ctx, c2);
      graphics_fill_rect(ctx, GRect(0, y0 + s1, w, s2 - s1), 0, GCornerNone);
      graphics_context_set_fill_color(ctx, c3);
      graphics_fill_rect(ctx, GRect(0, y0 + s2, w, h - s2), 0, GCornerNone);
      break;
    }

    case HL_COLOR_BOLD_STRIPES_2:
      for (int16_t y = y0; y < y1; y += 6) {
        graphics_context_set_fill_color(ctx, (((y - y0) / 6) & 1) ? c2 : c1);
        graphics_fill_rect(ctx, GRect(0, y, w, (y + 6 <= y1) ? 6 : (y1 - y)), 0, GCornerNone);
      }
      break;

    case HL_COLOR_BOLD_STRIPES_3:
      for (int16_t y = y0; y < y1; y += 6) {
        int idx = ((y - y0) / 6) % 3;
        graphics_context_set_fill_color(ctx, (idx == 0) ? c1 : (idx == 1 ? c2 : c3));
        graphics_fill_rect(ctx, GRect(0, y, w, (y + 6 <= y1) ? 6 : (y1 - y)), 0, GCornerNone);
      }
      break;

    case HL_COLOR_DIAG_STRIPES_2:
      for (int16_t y = y0; y < y1; y++) {
        for (int16_t x = 0; x < w; x++) {
          int band = ((x + (y - y0)) / 8) & 1;
          graphics_context_set_stroke_color(ctx, band ? c2 : c1);
          graphics_draw_pixel(ctx, GPoint(x, y));
        }
      }
      break;

    case HL_COLOR_DIAG_STRIPES_3:
      for (int16_t y = y0; y < y1; y++) {
        for (int16_t x = 0; x < w; x++) {
          int band = ((x + (y - y0)) / 8) % 3;
          graphics_context_set_stroke_color(ctx, (band == 0) ? c1 : (band == 1 ? c2 : c3));
          graphics_draw_pixel(ctx, GPoint(x, y));
        }
      }
      break;

    case HL_COLOR_TWO_COLS:
      graphics_context_set_fill_color(ctx, c1);
      graphics_fill_rect(ctx, GRect(0, y0, w / 2, h), 0, GCornerNone);
      graphics_context_set_fill_color(ctx, c2);
      graphics_fill_rect(ctx, GRect(w / 2, y0, w - w / 2, h), 0, GCornerNone);
      break;

    case HL_COLOR_THREE_COLS: {
      int16_t x1 = (int16_t)(w / 3);
      int16_t x2 = (int16_t)((w * 2) / 3);
      graphics_context_set_fill_color(ctx, c1);
      graphics_fill_rect(ctx, GRect(0, y0, x1, h), 0, GCornerNone);
      graphics_context_set_fill_color(ctx, c2);
      graphics_fill_rect(ctx, GRect(x1, y0, x2 - x1, h), 0, GCornerNone);
      graphics_context_set_fill_color(ctx, c3);
      graphics_fill_rect(ctx, GRect(x2, y0, w - x2, h), 0, GCornerNone);
      break;
    }

    default:
      graphics_context_set_fill_color(ctx, c1);
      graphics_fill_rect(ctx, GRect(0, y0, w, h), 0, GCornerNone);
      break;
  }
#else
  (void)cfg->highlight_color;
  (void)cfg->highlight_color_2;
  (void)cfg->highlight_color_3;
  switch (cfg->highlight_mode) {
    case HL_BW_NONE:
      break;
    case HL_BW_INVERTED:
      graphics_context_set_fill_color(ctx, pal->fg_main);
      graphics_fill_rect(ctx, GRect(0, y0, w, h), 0, GCornerNone);
      break;
    case HL_BW_GRAY:
      fill_bayer_blend(ctx, 0, y0, w, h, pal->bg, pal->fg_main, 8);
      break;
    case HL_BW_DARK_GRAY:
      fill_bayer_blend(ctx, 0, y0, w, h, pal->bg, pal->fg_main, 4);
      break;
    case HL_BW_BOX:
      graphics_context_set_fill_color(ctx, pal->fg_main);
      graphics_fill_rect(ctx, GRect(0, y0, w, 2), 0, GCornerNone);
      graphics_fill_rect(ctx, GRect(0, y1 - 2, w, 2), 0, GCornerNone);
      break;
    case HL_BW_STRIPES:
      graphics_context_set_stroke_color(ctx, pal->fg_main);
      for (int16_t y = y0; y < y1; y += 2) {
        graphics_draw_line(ctx, GPoint(0, y), GPoint(w - 1, y));
      }
      break;
    default:
      fill_bayer_blend(ctx, 0, y0, w, h, pal->bg, pal->fg_main, 8);
      break;
  }
#endif
}
