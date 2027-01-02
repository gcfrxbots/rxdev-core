#include "glyphs.h"
#include <string.h>

static int16_t scale_px(int16_t base, int16_t num, int16_t den) {
  return (int16_t)((base * num + den / 2) / den);
}

static void fill_glyph_size_scaled(SotGlyphSize *gs,
                                   int16_t base_w, int16_t base_sw,
                                   int16_t base_h, int16_t base_bar,
                                   uint8_t vsize_pct,
                                   int16_t wn, int16_t wd) {
  uint8_t pct = vsize_pct;
  if (pct < 50) pct = 50;
  if (pct > 130) pct = 130;

  gs->glyph_w = scale_px(base_w, wn, wd);
  gs->stroke = scale_px(base_sw, wn, wd);
  if (gs->stroke < 2) gs->stroke = 2;

  gs->glyph_h = (int16_t)((base_h * pct + 50) / 100);
  if (gs->glyph_h < 10) gs->glyph_h = 10;

  int16_t bar = (int16_t)((base_bar * pct + 50) / 100);
  int16_t max_bar = (int16_t)(gs->glyph_h / 4);
  if (max_bar < 2) max_bar = 2;
  if (bar < 2) bar = 2;
  if (bar > max_bar) bar = max_bar;

  gs->top_bar = bar;
  gs->mid_bar = bar;
  gs->bot_bar = bar;
  gs->mid_y = (int16_t)((gs->glyph_h - gs->mid_bar) / 2);
}

void sot_compute_metrics(int16_t w, int16_t h, const SotConfig *cfg, SotMetrics *m) {
  memset(m, 0, sizeof(*m));
  m->screen_w = w;
  m->screen_h = h;

  int16_t ref_w = 144;
  int16_t ref_h = 168;
  // On round watches (180x180 chalk, 260x260 gabbro), keep square aspect based on height so glyphs stay crisp.
  int16_t use_w_num = (w == h) ? h : w;
  int16_t use_w_den = (w == h) ? ref_h : ref_w;

  bool large_skin = cfg && (cfg->skin == SKIN_LARGE);
  uint8_t vc = cfg ? cfg->row_vsize_center : 100;
  uint8_t vm = cfg ? cfg->row_vsize_mid : 96;
  uint8_t ve = cfg ? cfg->row_vsize_edge : 88;
  uint8_t sc = cfg ? cfg->row_vspace_center : 8;
  uint8_t sm = cfg ? cfg->row_vspace_mid : 14;
  uint8_t se = cfg ? cfg->row_vspace_edge : 14;

  if (!large_skin) {
    int16_t base_h = scale_px(25, h, ref_h);
    int16_t base_bar = scale_px(5, h, ref_h);
    fill_glyph_size_scaled(&m->tier[0], 16, 5, base_h, base_bar, vc, use_w_num, use_w_den);
    fill_glyph_size_scaled(&m->tier[1], 16, 5, base_h, base_bar, vm, use_w_num, use_w_den);
    fill_glyph_size_scaled(&m->tier[2], 15, 4, base_h, base_bar, ve, use_w_num, use_w_den);
    m->col_pitch = scale_px(34, use_w_num, use_w_den);
  } else {
    int16_t base_h = scale_px(29, h, ref_h);
    int16_t base_bar = scale_px(6, h, ref_h);
    fill_glyph_size_scaled(&m->tier[0], 21, 6, base_h, base_bar, vc, use_w_num, use_w_den);
    fill_glyph_size_scaled(&m->tier[1], 20, 5, base_h, base_bar, vm, use_w_num, use_w_den);
    fill_glyph_size_scaled(&m->tier[2], 19, 5, base_h, base_bar, ve, use_w_num, use_w_den);
    m->col_pitch = scale_px(36, use_w_num, use_w_den);
  }

  // Keep primary fields mirroring tier[0] for backwards compatibility.
  m->glyph_w = m->tier[0].glyph_w;
  m->glyph_h = m->tier[0].glyph_h;
  m->stroke  = m->tier[0].stroke;
  m->top_bar = m->tier[0].top_bar;
  m->mid_bar = m->tier[0].mid_bar;
  m->bot_bar = m->tier[0].bot_bar;
  m->mid_y   = m->tier[0].mid_y;

  m->row_tier[0] = 2;
  m->row_tier[1] = 1;
  m->row_tier[2] = 0;
  m->row_tier[3] = 1;
  m->row_tier[4] = 2;

  int16_t grid_w = (int16_t)(m->col_pitch * 3 + m->glyph_w);
  int16_t left_x = (int16_t)((w - grid_w) / 2);
  for (int c = 0; c < 4; c++) {
    m->col_x[c] = (int16_t)(left_x + c * m->col_pitch);
    m->col_cx[c] = (int16_t)(m->col_x[c] + m->glyph_w / 2);
  }

  // Position rows directly from user-configured Center/Mid/Edge vertical spacing (px at 228h).
  int16_t center_pad = scale_px((int16_t)sc, h, 228);
  int16_t mid_gap    = scale_px((int16_t)sm, h, 228);
  int16_t edge_gap   = scale_px((int16_t)se, h, 228);

  m->row_y[2] = (int16_t)((h - m->tier[0].glyph_h) / 2);
  m->hl_h = (int16_t)(m->tier[0].glyph_h + 2 * center_pad);
  m->hl_y = (int16_t)((h - m->hl_h) / 2);

  m->row_y[1] = (int16_t)(m->hl_y - mid_gap - m->tier[1].glyph_h);
  m->row_y[3] = (int16_t)((m->hl_y + m->hl_h) + mid_gap);

  m->row_y[0] = (int16_t)(m->row_y[1] - edge_gap - m->tier[2].glyph_h);
  m->row_y[4] = (int16_t)((m->row_y[3] + m->tier[1].glyph_h) + edge_gap);

  for (int r = 0; r < 5; r++) {
    m->row_cy[r] = (int16_t)(m->row_y[r] + m->tier[m->row_tier[r]].glyph_h / 2);
  }

  int16_t r0_bot = (int16_t)(m->row_y[0] + m->tier[2].glyph_h);
  m->top_cut = (int16_t)(r0_bot + (m->row_y[1] - r0_bot) / 2);
  int16_t r3_bot = (int16_t)(m->row_y[3] + m->tier[1].glyph_h);
  m->bot_cut = (int16_t)(r3_bot + (m->row_y[4] - r3_bot) / 2);
  m->row_pitch = (int16_t)(m->row_cy[2] - m->row_cy[1]);

  m->scale_x_100 = scale_px(100, use_w_num, use_w_den);
  m->scale_y_100 = scale_px(100, h, ref_h);
}

typedef struct {
  const SotMetrics *m;
  GColor fg_main;
  GColor fg_dim;
  GColor fg_center;
  bool dim_dither_50;
  bool center_outline;
  GColor center_outline_color;
} SotBandStyle;

static void fill_rect_raw(GContext *ctx, int16_t x, int16_t y, int16_t w, int16_t h,
                          GColor fg, bool dither_50) {
  if (w <= 0 || h <= 0) return;
  if (!dither_50) {
    graphics_context_set_fill_color(ctx, fg);
    graphics_fill_rect(ctx, GRect(x, y, w, h), 0, GCornerNone);
    return;
  }
  // B&W 50% checkerboard dither using global (x+y) parity so overlapping bars never leave solid squares!
  graphics_context_set_stroke_color(ctx, fg);
  for (int16_t py = y; py < y + h; py++) {
    int16_t start_x = (int16_t)(x + (((x + py) & 1) ? 1 : 0));
    for (int16_t px = start_x; px < x + w; px += 2) {
      graphics_draw_pixel(ctx, GPoint(px, py));
    }
  }
}

static void fill_rect_band_clip(GContext *ctx, int16_t x, int16_t y, int16_t w, int16_t h,
                                int16_t band_y0, int16_t band_y1, int16_t scr_h,
                                GColor fg, bool dither_50) {
  int16_t b0 = (band_y0 > 0) ? band_y0 : 0;
  int16_t b1 = (band_y1 < scr_h) ? band_y1 : scr_h;
  if (b1 <= b0) return;
  int16_t y0 = (y > b0) ? y : b0;
  int16_t y1 = ((int16_t)(y + h) < b1) ? (int16_t)(y + h) : b1;
  if (y1 <= y0 || w <= 0) return;
  fill_rect_raw(ctx, x, y0, w, (int16_t)(y1 - y0), fg, dither_50);
}

static void fill_rect_opt(GContext *ctx, int16_t x, int16_t y, int16_t w, int16_t h,
                          GColor fg, bool dither_50, bool is_outline, const SotBandStyle *bs) {
  if (w <= 0 || h <= 0) return;
  if (bs) {
    const SotMetrics *m = bs->m;
    int16_t scr_h = m->screen_h;
    int16_t hl_y0 = m->hl_y;
    int16_t hl_y1 = (int16_t)(m->hl_y + m->hl_h);
    if (is_outline) {
      if (bs->center_outline) {
        fill_rect_band_clip(ctx, (int16_t)(x - 1), (int16_t)(y - 1), (int16_t)(w + 2), (int16_t)(h + 2),
                            hl_y0, hl_y1, scr_h, bs->center_outline_color, false);
      }
      return;
    }
    fill_rect_band_clip(ctx, x, y, w, h, 0, m->top_cut, scr_h, bs->fg_dim, bs->dim_dither_50);
    fill_rect_band_clip(ctx, x, y, w, h, m->top_cut, hl_y0, scr_h, bs->fg_main, false);
    fill_rect_band_clip(ctx, x, y, w, h, hl_y0, hl_y1, scr_h, bs->fg_center, false);
    fill_rect_band_clip(ctx, x, y, w, h, hl_y1, m->bot_cut, scr_h, bs->fg_main, false);
    fill_rect_band_clip(ctx, x, y, w, h, m->bot_cut, scr_h, scr_h, bs->fg_dim, bs->dim_dither_50);
    return;
  }
  if (is_outline) {
    fill_rect_raw(ctx, (int16_t)(x - 1), (int16_t)(y - 1), (int16_t)(w + 2), (int16_t)(h + 2), fg, false);
    return;
  }
  fill_rect_raw(ctx, x, y, w, h, fg, dither_50);
}

static void draw_diag_opt(GContext *ctx, int16_t x0, int16_t y0, int16_t x1, int16_t y1,
                          int16_t thick, GColor fg, bool dither_50, bool is_outline, const SotBandStyle *bs) {
  int16_t steps = (y1 > y0) ? (int16_t)(y1 - y0) : (int16_t)(y0 - y1);
  if (steps <= 0) steps = 1;
  for (int16_t i = 0; i <= steps; i++) {
    int16_t px = (int16_t)(x0 + ((int32_t)(x1 - x0) * i) / steps);
    int16_t py = (int16_t)(y0 + ((int32_t)(y1 - y0) * i) / steps);
    fill_rect_opt(ctx, px, py, thick, 1, fg, dither_50, is_outline, bs);
  }
}

// Draws one geometric block glyph (pass is_outline=true first for B&W highlight 1px black border).
static void draw_glyph_pass(GContext *ctx, const SotGlyphSize *gs, char raw_ch,
                            int16_t x, int16_t y, GColor fg,
                            bool sans_serif_5, bool dither_50, bool is_outline,
                            const SotBandStyle *bs) {
  char ch = raw_ch;
  if (ch >= 'a' && ch <= 'z') ch = (char)(ch - 'a' + 'A');

  const int16_t gw = gs->glyph_w;
  const int16_t gh = gs->glyph_h;
  const int16_t sw = gs->stroke;
  const int16_t tb = gs->top_bar;
  const int16_t mb = gs->mid_bar;
  const int16_t bb = gs->bot_bar;
  const int16_t my = gs->mid_y;
  const int16_t rx = (int16_t)(x + gw - sw);
  const int16_t by = (int16_t)(y + gh - bb);
  const int16_t cx = (int16_t)(x + (gw - sw) / 2);
  const int16_t uh = (int16_t)(my - tb);           // upper stem height
  const int16_t lh = (int16_t)(gh - bb - my - mb); // lower stem height
  const int16_t uy = (int16_t)(y + tb);
  const int16_t ly = (int16_t)(y + my + mb);
  const int16_t serif_h = (uh <= 5) ? 3 : 4;
  const int16_t serif7_h = serif_h;

  #define RECT(rx0, ry0, rw0, rh0) fill_rect_opt(ctx, (rx0), (ry0), (rw0), (rh0), fg, dither_50, is_outline, bs)
  #define DIAG(dx0, dy0, dx1, dy1, dt) draw_diag_opt(ctx, (dx0), (dy0), (dx1), (dy1), (dt), fg, dither_50, is_outline, bs)
  #define BAR_TOP()   RECT(x, y, gw, tb)
  #define BAR_MID()   RECT(x, (int16_t)(y + my), gw, mb)
  #define BAR_BOT()   RECT(x, by, gw, bb)
  #define STEM_TL()   RECT(x, uy, sw, uh)
  #define STEM_TR()   RECT(rx, uy, sw, uh)
  #define STEM_BL()   RECT(x, ly, sw, lh)
  #define STEM_BR()   RECT(rx, ly, sw, lh)
  #define STEM_L()    RECT(x, y, sw, gh)
  #define STEM_R()    RECT(rx, y, sw, gh)
  #define STEM_C()    RECT(cx, y, sw, gh)

  switch (ch) {
    case ' ':
    case '\0':
      break;

    case '0':
      BAR_TOP(); BAR_BOT(); STEM_L(); STEM_R();
      break;

    case '1': {
      // Exact match to res_011 (1px left indent on top flag & bottom bar)
      int16_t top_w = (int16_t)(cx - x + sw - 1);
      RECT((int16_t)(x + 1), y, top_w, tb);
      RECT(cx, uy, sw, (int16_t)(gh - tb - bb));
      RECT((int16_t)(x + 1), by, (int16_t)(gw - 1), bb);
      break;
    }

    case '2':
      BAR_TOP(); BAR_MID(); BAR_BOT(); STEM_TR(); STEM_BL();
      RECT(x, uy, sw, serif_h);
      break;

    case '3':
      BAR_TOP(); BAR_BOT(); STEM_TR(); STEM_BR();
      RECT((int16_t)(x + (gw / 8)), (int16_t)(y + my), (int16_t)(gw - (gw / 8)), mb);
      break;

    case '4':
      // Exact match to res_014: left vertical stem starts at top y (NOT y + tb)!
      RECT(x, y, sw, my);
      BAR_MID();
      STEM_R();
      break;

    case '5':
      BAR_TOP(); BAR_MID(); BAR_BOT(); STEM_TL(); STEM_BR();
      if (!sans_serif_5) {
        RECT(x, (int16_t)(by - serif_h), sw, serif_h);
      }
      break;

    case '6':
      BAR_TOP(); BAR_MID(); BAR_BOT(); STEM_TL(); STEM_BL(); STEM_BR();
      break;

    case '7':
      BAR_TOP(); STEM_R();
      RECT(x, uy, sw, serif7_h);
      break;

    case '8':
      BAR_TOP(); BAR_MID(); BAR_BOT(); STEM_TL(); STEM_TR(); STEM_BL(); STEM_BR();
      break;

    case '9':
      BAR_TOP(); BAR_MID(); BAR_BOT(); STEM_TL(); STEM_TR(); STEM_BR();
      break;

    case 'A':
      BAR_TOP(); BAR_MID(); STEM_L(); STEM_R();
      break;

    case 'B':
      BAR_TOP(); BAR_MID(); BAR_BOT(); STEM_L();
      RECT(rx, uy, sw, uh);
      RECT(rx, ly, sw, lh);
      break;

    case 'C':
      BAR_TOP(); BAR_BOT(); STEM_L();
      break;

    case 'D':
      RECT(x, y, (int16_t)(gw - 2), tb);
      RECT(x, by, (int16_t)(gw - 2), bb);
      STEM_L();
      RECT(rx, (int16_t)(y + 2), sw, (int16_t)(gh - 4));
      break;

    case 'E':
      BAR_TOP(); BAR_MID(); BAR_BOT(); STEM_L();
      break;

    case 'F':
      BAR_TOP(); STEM_L();
      RECT(x, (int16_t)(y + my), (int16_t)(gw - sw / 2), mb);
      break;

    case 'G':
      BAR_TOP(); BAR_BOT(); STEM_L(); STEM_BR();
      RECT(cx, (int16_t)(y + my), (int16_t)(gw - (cx - x)), mb);
      break;

    case 'H':
      BAR_MID(); STEM_L(); STEM_R();
      break;

    case 'I':
      BAR_TOP();
      RECT(cx, uy, sw, (int16_t)(gh - tb - bb));
      BAR_BOT();
      break;

    case 'J':
      BAR_TOP(); BAR_BOT(); STEM_R();
      RECT(x, (int16_t)(by - serif_h), sw, serif_h);
      break;

    case 'K':
      STEM_L();
      DIAG((int16_t)(x + sw), (int16_t)(y + my), rx, y, sw);
      DIAG((int16_t)(x + sw), (int16_t)(y + my), rx, (int16_t)(y + gh - 1), sw);
      break;

    case 'L':
      BAR_BOT(); STEM_L();
      break;

    case 'M': {
      int16_t m_sw = (sw > 3) ? (int16_t)(sw - 2) : 2;
      STEM_L(); STEM_R();
      DIAG((int16_t)(x + sw / 2), y, (int16_t)(cx + (sw - m_sw) / 2), (int16_t)(y + my + mb / 2), m_sw);
      DIAG((int16_t)(rx - sw / 2), y, (int16_t)(cx + (sw - m_sw) / 2), (int16_t)(y + my + mb / 2), m_sw);
      break;
    }

    case 'N':
      STEM_L(); STEM_R();
      DIAG(x, y, rx, (int16_t)(y + gh - 1), sw);
      break;

    case 'O':
      BAR_TOP(); BAR_BOT(); STEM_L(); STEM_R();
      break;

    case 'P':
      BAR_TOP(); BAR_MID(); STEM_L(); STEM_TR();
      break;

    case 'Q':
      BAR_TOP(); BAR_BOT(); STEM_L(); STEM_R();
      RECT((int16_t)(rx - sw / 2), (int16_t)(by - serif_h), sw, serif_h);
      break;

    case 'R':
      BAR_TOP(); BAR_MID(); STEM_L(); STEM_TR();
      DIAG((int16_t)(x + sw), ly, rx, (int16_t)(y + gh - 1), sw);
      break;

    case 'S':
      BAR_TOP(); BAR_MID(); BAR_BOT(); STEM_TL(); STEM_BR();
      RECT(rx, uy, sw, serif_h);
      RECT(x, (int16_t)(by - serif_h), sw, serif_h);
      break;

    case 'T':
      BAR_TOP(); STEM_C();
      break;

    case 'U':
      BAR_BOT(); STEM_L(); STEM_R();
      break;

    case 'V':
      DIAG(x, y, cx, (int16_t)(y + gh - 1), sw);
      DIAG(rx, y, cx, (int16_t)(y + gh - 1), sw);
      break;

    case 'W':
      STEM_L(); STEM_R();
      DIAG(cx, (int16_t)(y + my - 2), (int16_t)(x + sw / 2), (int16_t)(y + gh - 1), (int16_t)(sw - 1));
      DIAG(cx, (int16_t)(y + my - 2), (int16_t)(rx - sw / 2), (int16_t)(y + gh - 1), (int16_t)(sw - 1));
      break;

    case 'X':
      DIAG(x, y, rx, (int16_t)(y + gh - 1), sw);
      DIAG(rx, y, x, (int16_t)(y + gh - 1), sw);
      break;

    case 'Y':
      DIAG(x, y, cx, (int16_t)(y + my), sw);
      DIAG(rx, y, cx, (int16_t)(y + my), sw);
      RECT(cx, (int16_t)(y + my), sw, (int16_t)(gh - my));
      break;

    case 'Z':
      BAR_TOP(); BAR_BOT();
      DIAG(rx, uy, x, by, sw);
      break;

    case '\'':
      RECT((int16_t)(x + gw / 3), y, (int16_t)(sw - 1), (int16_t)(tb + 1));
      break;

    case '.':
      RECT(cx, by, sw, bb);
      break;

    case '-':
      BAR_MID();
      break;

    case '+':
      BAR_MID();
      RECT(cx, (int16_t)(y + tb / 2), sw, (int16_t)(gh - tb));
      break;

    case '!':
      RECT(cx, y, sw, (int16_t)(gh - bb - mb / 2 - 2));
      RECT(cx, by, sw, bb);
      break;

    case '?':
      BAR_TOP(); STEM_TR();
      RECT(cx, (int16_t)(y + my), (int16_t)(gw - (cx - x)), mb);
      RECT(cx, ly, sw, (int16_t)(lh / 2));
      RECT(cx, by, sw, bb);
      break;

    case '/':
      DIAG(rx, y, x, (int16_t)(y + gh - 1), sw);
      break;

    case '\\':
      DIAG(x, y, rx, (int16_t)(y + gh - 1), sw);
      break;

    case '*':
      BAR_MID();
      DIAG((int16_t)(x + 2), (int16_t)(y + 3), (int16_t)(rx - 2), (int16_t)(by - 1), (int16_t)(sw - 1));
      DIAG((int16_t)(rx - 2), (int16_t)(y + 3), (int16_t)(x + 2), (int16_t)(by - 1), (int16_t)(sw - 1));
      break;

    case '#': {
      int16_t h2 = (int16_t)(gh / 5);
      RECT((int16_t)(x + 1), (int16_t)(y + h2), (int16_t)(gw / 2 - 2), (int16_t)(h2 + 2));
      RECT((int16_t)(x + gw / 2 + 1), (int16_t)(y + h2), (int16_t)(gw / 2 - 2), (int16_t)(h2 + 2));
      RECT(x, (int16_t)(y + h2 + 2), gw, (int16_t)(h2 + 2));
      RECT((int16_t)(x + gw / 8), (int16_t)(y + h2 * 2 + 3), (int16_t)(gw - gw / 4), h2);
      RECT((int16_t)(x + gw / 4), (int16_t)(y + h2 * 3 + 2), (int16_t)(gw / 2), h2);
      RECT(cx, (int16_t)(y + h2 * 4), sw, (int16_t)(gh - h2 * 4 - 1));
      break;
    }

    default:
      break;
  }

  #undef RECT
  #undef DIAG
  #undef BAR_TOP
  #undef BAR_MID
  #undef BAR_BOT
  #undef STEM_TL
  #undef STEM_TR
  #undef STEM_BL
  #undef STEM_BR
  #undef STEM_L
  #undef STEM_R
  #undef STEM_C
}

void sot_draw_glyph(GContext *ctx, const SotMetrics *m, char ch, int16_t x, int16_t y,
                    GColor fg, bool sans_serif_5, bool dither_50,
                    bool outline, GColor outline_color) {
  if (outline && ch != ' ' && ch != '\0') {
    draw_glyph_pass(ctx, &m->tier[0], ch, x, y, outline_color, sans_serif_5, false, true, NULL);
  }
  draw_glyph_pass(ctx, &m->tier[0], ch, x, y, fg, sans_serif_5, dither_50, false, NULL);
}

void sot_draw_glyph_banded(GContext *ctx, const SotMetrics *m, char ch, int16_t x, int16_t y,
                           GColor fg_main, GColor fg_dim, GColor fg_center,
                           bool sans_serif_5, bool dim_dither_50,
                           bool center_outline, GColor center_outline_color) {
  if (ch == ' ' || ch == '\0') return;
  SotBandStyle bs = {
    .m = m,
    .fg_main = fg_main,
    .fg_dim = fg_dim,
    .fg_center = fg_center,
    .dim_dither_50 = dim_dither_50,
    .center_outline = center_outline,
    .center_outline_color = center_outline_color,
  };
  if (center_outline && y < (int16_t)(m->hl_y + m->hl_h) && (int16_t)(y + m->tier[0].glyph_h) > m->hl_y) {
    draw_glyph_pass(ctx, &m->tier[0], ch, x, y, center_outline_color, sans_serif_5, false, true, &bs);
  }
  draw_glyph_pass(ctx, &m->tier[0], ch, x, y, fg_main, sans_serif_5, false, false, &bs);
}

void sot_draw_glyph_sized_banded(GContext *ctx, const SotMetrics *m, const SotGlyphSize *gs,
                                 char ch, int16_t cx, int16_t cy,
                                 GColor fg_main, GColor fg_dim, GColor fg_center,
                                 bool sans_serif_5, bool dim_dither_50,
                                 bool center_outline, GColor center_outline_color) {
  if (ch == ' ' || ch == '\0' || !gs) return;
  int16_t x = (int16_t)(cx - gs->glyph_w / 2);
  int16_t y = (int16_t)(cy - gs->glyph_h / 2);
  if ((int16_t)(y + gs->glyph_h) <= 0 || y >= m->screen_h) return;

  SotBandStyle bs = {
    .m = m,
    .fg_main = fg_main,
    .fg_dim = fg_dim,
    .fg_center = fg_center,
    .dim_dither_50 = dim_dither_50,
    .center_outline = center_outline,
    .center_outline_color = center_outline_color,
  };
  if (center_outline && y < (int16_t)(m->hl_y + m->hl_h) && (int16_t)(y + gs->glyph_h) > m->hl_y) {
    draw_glyph_pass(ctx, gs, ch, x, y, center_outline_color, sans_serif_5, false, true, &bs);
  }
  draw_glyph_pass(ctx, gs, ch, x, y, fg_main, sans_serif_5, false, false, &bs);
}

void sot_draw_hint(GContext *ctx, const SotMetrics *m, uint8_t hint,
                   int16_t slot, int16_t row_y, int16_t row_h, GColor fg) {
  if (hint == HINT_NONE) return;
  // slot: 0 = between col 0&1, 1 = between col 1&2, 2 = between col 2&3, 3 = right of col 3
  int16_t hx;
  if (slot < 3) {
    hx = (int16_t)(m->col_x[slot] + m->glyph_w + (m->col_x[slot + 1] - (m->col_x[slot] + m->glyph_w)) / 2);
  } else {
    hx = (int16_t)(m->col_x[3] + m->glyph_w + 5);
    if (hx + 8 > m->screen_w) {
      hx = (int16_t)(m->screen_w - 8);
    }
  }
  int16_t gh = row_h > 0 ? row_h : m->glyph_h;
  int16_t st = (gh >= 32) ? 5 : 4;

  graphics_context_set_fill_color(ctx, fg);
  graphics_context_set_stroke_color(ctx, fg);

  switch (hint) {
    case HINT_COLON:
      graphics_fill_rect(ctx, GRect(hx - st / 2, row_y + gh / 4, st, st), 0, GCornerNone);
      graphics_fill_rect(ctx, GRect(hx - st / 2, row_y + (gh * 3) / 4 - st, st, st), 0, GCornerNone);
      break;

    case HINT_SLASH:
      graphics_context_set_stroke_width(ctx, 2);
      graphics_draw_line(ctx, GPoint(hx + 3, row_y - 3), GPoint(hx - 3, row_y + gh + 3));
      break;

    case HINT_PERCENT: {
      int16_t py = (int16_t)(row_y + gh - 5);
      graphics_context_set_stroke_width(ctx, 1);
      graphics_draw_circle(ctx, GPoint(hx - 3, py - 5), 2);
      graphics_draw_circle(ctx, GPoint(hx + 3, py + 1), 2);
      graphics_draw_line(ctx, GPoint(hx + 4, py - 6), GPoint(hx - 4, py + 2));
      break;
    }

    case HINT_DEGREE: {
      int16_t dy = (int16_t)(row_y + 4);
      graphics_context_set_stroke_width(ctx, 2);
      graphics_draw_circle(ctx, GPoint(hx, dy), (gh >= 32) ? 4 : 3);
      break;
    }

    case HINT_PIPE:
      graphics_fill_rect(ctx, GRect(hx - 1, row_y - 2, 2, gh + 4), 0, GCornerNone);
      break;

    case HINT_PLUS:
      graphics_fill_rect(ctx, GRect(hx - 3, row_y + gh - 2, 7, 2), 0, GCornerNone);
      graphics_fill_rect(ctx, GRect(hx, row_y + gh - 5, 2, 7), 0, GCornerNone);
      break;

    case HINT_HEART:
      graphics_fill_rect(ctx, GRect(hx - 3, row_y + 1, 3, 3), 0, GCornerNone);
      graphics_fill_rect(ctx, GRect(hx + 1, row_y + 1, 3, 3), 0, GCornerNone);
      graphics_fill_rect(ctx, GRect(hx - 2, row_y + 3, 5, 2), 0, GCornerNone);
      graphics_fill_rect(ctx, GRect(hx - 1, row_y + 5, 3, 2), 0, GCornerNone);
      break;

    case HINT_WEEK:
      graphics_draw_text(ctx, "W", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                         GRect(hx - 8, row_y + gh - 8, 16, 14),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
      break;

    case HINT_TEMP_C:
      graphics_draw_text(ctx, "C", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                         GRect(hx - 6, row_y + gh - 10, 14, 14),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
      break;

    case HINT_TEMP_F:
      graphics_draw_text(ctx, "F", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                         GRect(hx - 6, row_y + gh - 10, 14, 14),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
      break;

    case HINT_KM:
      graphics_draw_text(ctx, "k", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                         GRect(hx - 6, row_y + gh - 8, 12, 14),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
      break;

    case HINT_MI:
      graphics_draw_text(ctx, "mi", fonts_get_system_font(FONT_KEY_GOTHIC_14),
                         GRect(hx - 8, row_y + gh - 8, 16, 14),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
      break;

    case HINT_M:
      graphics_draw_text(ctx, "m", fonts_get_system_font(FONT_KEY_GOTHIC_14),
                         GRect(hx - 6, row_y + gh - 8, 12, 14),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
      break;

    case HINT_YD:
      graphics_draw_text(ctx, "y", fonts_get_system_font(FONT_KEY_GOTHIC_14),
                         GRect(hx - 6, row_y + gh - 8, 12, 14),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
      break;

    case HINT_HR:
    case HINT_STRESS:
    case HINT_ACTIVITY:
    case HINT_KCAL: {
      const char *lbl = (hint == HINT_HR) ? "hr" :
                        (hint == HINT_STRESS) ? "ST" :
                        (hint == HINT_ACTIVITY) ? "AC" : "kc";
      int16_t hy = (int16_t)(row_y + gh - 12);
      if (hy + 14 > m->screen_h) {
        hy = (int16_t)(m->screen_h - 16);
      }
      if (hy < 0) {
        hy = 0;
      }
      GRect r = (slot == 3) ? GRect((int16_t)(m->screen_w - 18), hy, 17, 14) : GRect((int16_t)(hx - 9), hy, 18, 14);
      GTextAlignment align = (slot == 3) ? GTextAlignmentRight : GTextAlignmentCenter;
      graphics_draw_text(ctx, lbl, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                         r, GTextOverflowModeTrailingEllipsis, align, NULL);
      break;
    }

    default:
      break;
  }
}

void sot_draw_bt_icon(GContext *ctx, int16_t x, int16_t y, GColor fg, GColor bg) {
  graphics_context_set_fill_color(ctx, bg);
  graphics_fill_rect(ctx, GRect(x, y, 11, 15), 2, GCornersAll);
  graphics_context_set_stroke_color(ctx, fg);
  graphics_context_set_stroke_width(ctx, 1);
  // Bluetooth rune + diagonal strike
  graphics_draw_line(ctx, GPoint(x + 5, y + 1), GPoint(x + 5, y + 13));
  graphics_draw_line(ctx, GPoint(x + 5, y + 1), GPoint(x + 9, y + 4));
  graphics_draw_line(ctx, GPoint(x + 9, y + 4), GPoint(x + 2, y + 10));
  graphics_draw_line(ctx, GPoint(x + 5, y + 13), GPoint(x + 9, y + 10));
  graphics_draw_line(ctx, GPoint(x + 9, y + 10), GPoint(x + 2, y + 4));
  graphics_draw_line(ctx, GPoint(x + 1, y + 13), GPoint(x + 9, y + 2));
}

void sot_draw_low_bat_icon(GContext *ctx, int16_t x, int16_t y, GColor fg, GColor bg) {
  graphics_context_set_fill_color(ctx, bg);
  graphics_fill_rect(ctx, GRect(x, y, 18, 11), 2, GCornersAll);
  graphics_context_set_stroke_color(ctx, fg);
  graphics_context_set_stroke_width(ctx, 1);
  graphics_draw_rect(ctx, GRect(x + 1, y + 1, 14, 9));
  graphics_context_set_fill_color(ctx, fg);
  graphics_fill_rect(ctx, GRect(x + 15, y + 3, 2, 5), 0, GCornerNone);
  graphics_fill_rect(ctx, GRect(x + 3, y + 3, 3, 5), 0, GCornerNone);
}

void sot_weekday_abbrev(uint8_t lang, int wday, char out[2]) {
  static const char *const k_names[13][7] = {
    { "SU", "MO", "TU", "WE", "TH", "FR", "SA" }, // en
    { "SO", "MO", "DI", "MI", "DO", "FR", "SA" }, // de
    { "DO", "LU", "MA", "MI", "JU", "VI", "SA" }, // es
    { "ZO", "MA", "DI", "WO", "DO", "VR", "ZA" }, // nl
    { "DO", "LU", "MA", "ME", "GI", "VE", "SA" }, // it
    { "DI", "LU", "MA", "ME", "JE", "VE", "SA" }, // fr
    { "DO", "SE", "TE", "QA", "QI", "SE", "SA" }, // pt
    { "SO", "MA", "TI", "ON", "TO", "FR", "LO" }, // sv
    { "SO", "MA", "TI", "ON", "TO", "FR", "LO" }, // no
    { "SO", "MA", "TI", "ON", "TO", "FR", "LO" }, // da
    { "ND", "PN", "WT", "SR", "CZ", "PT", "SB" }, // pl
    { "VA", "HE", "KE", "SZ", "CS", "PE", "SZ" }, // hu
    { "SU", "MA", "TI", "KE", "TO", "PE", "LA" }, // fi
  };
  if (lang >= 13) lang = 0;
  if (wday < 0 || wday > 6) wday = 0;
  out[0] = k_names[lang][wday][0];
  out[1] = k_names[lang][wday][1];
}
