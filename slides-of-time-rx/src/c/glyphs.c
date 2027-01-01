#include "glyphs.h"
#include <string.h>

static int16_t scale_px(int16_t base, int16_t num, int16_t den) {
  return (int16_t)((base * num + den / 2) / den);
}

void sot_compute_metrics(int16_t w, int16_t h, bool large_skin, SotMetrics *m) {
  memset(m, 0, sizeof(*m));
  m->screen_w = w;
  m->screen_h = h;

  // Match shot_1..shot_5 EXACTLY on 144x168; scale proportionally on chalk/emery/gabbro.
  int16_t ref_w = 144;
  int16_t ref_h = 168;
  // On round watches (180x180 chalk, 260x260 gabbro), keep square aspect based on height so glyphs stay crisp.
  int16_t use_w_num = (w == h) ? h : w;
  int16_t use_w_den = (w == h) ? ref_h : ref_w;

  if (!large_skin) {
    // Normal: 16x25 on 144x168, col_x = 13,47,81,115 (pitch 34), row_pitch = 40, hl y=65..103 (h=39)
    m->glyph_w = scale_px(16, use_w_num, use_w_den);
    m->glyph_h = scale_px(25, h, ref_h);
    m->stroke = scale_px(5, use_w_num, use_w_den);
    m->top_bar = scale_px(5, h, ref_h);
    m->mid_bar = scale_px(5, h, ref_h);
    m->bot_bar = scale_px(5, h, ref_h);
    m->mid_y = scale_px(10, h, ref_h);
    m->row_pitch = scale_px(40, h, ref_h);
    m->col_pitch = scale_px(34, use_w_num, use_w_den);
    m->hl_h = scale_px(39, h, ref_h);
  } else {
    // Large (Enigma): 21x29 on 144x168, col_x = 8,44,80,116 (pitch 36), row_pitch = 44, hl y=63..105 (h=43)
    m->glyph_w = scale_px(21, use_w_num, use_w_den);
    m->glyph_h = scale_px(29, h, ref_h);
    m->stroke = scale_px(6, use_w_num, use_w_den);
    m->top_bar = scale_px(6, h, ref_h);
    m->mid_bar = scale_px(6, h, ref_h);
    m->bot_bar = scale_px(6, h, ref_h);
    m->mid_y = scale_px(11, h, ref_h);
    m->row_pitch = scale_px(44, h, ref_h);
    m->col_pitch = scale_px(36, use_w_num, use_w_den);
    m->hl_h = scale_px(43, h, ref_h);
  }

  if (m->stroke < 3) m->stroke = 3;
  if (m->top_bar < 3) m->top_bar = 3;
  if (m->mid_bar < 3) m->mid_bar = 3;
  if (m->bot_bar < 3) m->bot_bar = 3;

  int16_t grid_w = (int16_t)(m->col_pitch * 3 + m->glyph_w);
  int16_t left_x = (int16_t)((w - grid_w) / 2);
  for (int c = 0; c < 4; c++) {
    m->col_x[c] = (int16_t)(left_x + c * m->col_pitch);
  }

  int16_t center_row_y = (int16_t)((h - m->glyph_h) / 2);
  m->row_y[2] = center_row_y;
  m->row_y[1] = (int16_t)(center_row_y - m->row_pitch);
  m->row_y[0] = (int16_t)(center_row_y - 2 * m->row_pitch);
  m->row_y[3] = (int16_t)(center_row_y + m->row_pitch);
  m->row_y[4] = (int16_t)(center_row_y + 2 * m->row_pitch);

  m->hl_y = (int16_t)((h - m->hl_h) / 2);
  m->scale_x_100 = scale_px(100, use_w_num, use_w_den);
  m->scale_y_100 = scale_px(100, h, ref_h);
}

static void fill_rect_opt(GContext *ctx, int16_t x, int16_t y, int16_t w, int16_t h,
                          GColor fg, bool dither_50, bool is_outline) {
  if (w <= 0 || h <= 0) return;
  if (is_outline) {
    graphics_context_set_fill_color(ctx, fg);
    graphics_fill_rect(ctx, GRect(x - 1, y - 1, w + 2, h + 2), 0, GCornerNone);
    return;
  }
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

static void draw_diag_opt(GContext *ctx, int16_t x0, int16_t y0, int16_t x1, int16_t y1,
                          int16_t thick, GColor fg, bool dither_50, bool is_outline) {
  int16_t steps = (y1 > y0) ? (int16_t)(y1 - y0) : (int16_t)(y0 - y1);
  if (steps <= 0) steps = 1;
  for (int16_t i = 0; i <= steps; i++) {
    int16_t px = (int16_t)(x0 + ((int32_t)(x1 - x0) * i) / steps);
    int16_t py = (int16_t)(y0 + ((int32_t)(y1 - y0) * i) / steps);
    fill_rect_opt(ctx, px, py, thick, 1, fg, dither_50, is_outline);
  }
}

// Draws one geometric block glyph (pass is_outline=true first for B&W highlight 1px black border).
static void draw_glyph_pass(GContext *ctx, const SotMetrics *m, char raw_ch,
                            int16_t x, int16_t y, GColor fg,
                            bool sans_serif_5, bool dither_50, bool is_outline) {
  char ch = raw_ch;
  if (ch >= 'a' && ch <= 'z') ch = (char)(ch - 'a' + 'A');

  const int16_t gw = m->glyph_w;
  const int16_t gh = m->glyph_h;
  const int16_t sw = m->stroke;
  const int16_t tb = m->top_bar;
  const int16_t mb = m->mid_bar;
  const int16_t bb = m->bot_bar;
  const int16_t my = m->mid_y;
  const int16_t rx = (int16_t)(x + gw - sw);
  const int16_t by = (int16_t)(y + gh - bb);
  const int16_t cx = (int16_t)(x + (gw - sw) / 2);
  const int16_t uh = (int16_t)(my - tb);           // upper stem height
  const int16_t lh = (int16_t)(gh - bb - my - mb); // lower stem height
  const int16_t uy = (int16_t)(y + tb);
  const int16_t ly = (int16_t)(y + my + mb);
  const int16_t serif_h = (uh <= 5) ? 2 : 3;
  const int16_t serif7_h = (int16_t)((uh * 2) / 3);

  #define BAR_TOP()   fill_rect_opt(ctx, x, y, gw, tb, fg, dither_50, is_outline)
  #define BAR_MID()   fill_rect_opt(ctx, x, (int16_t)(y + my), gw, mb, fg, dither_50, is_outline)
  #define BAR_BOT()   fill_rect_opt(ctx, x, by, gw, bb, fg, dither_50, is_outline)
  #define STEM_TL()   fill_rect_opt(ctx, x, uy, sw, uh, fg, dither_50, is_outline)
  #define STEM_TR()   fill_rect_opt(ctx, rx, uy, sw, uh, fg, dither_50, is_outline)
  #define STEM_BL()   fill_rect_opt(ctx, x, ly, sw, lh, fg, dither_50, is_outline)
  #define STEM_BR()   fill_rect_opt(ctx, rx, ly, sw, lh, fg, dither_50, is_outline)
  #define STEM_L()    fill_rect_opt(ctx, x, y, sw, gh, fg, dither_50, is_outline)
  #define STEM_R()    fill_rect_opt(ctx, rx, y, sw, gh, fg, dither_50, is_outline)
  #define STEM_C()    fill_rect_opt(ctx, cx, y, sw, gh, fg, dither_50, is_outline)

  switch (ch) {
    case ' ':
    case '\0':
      break;

    case '0':
      BAR_TOP(); BAR_BOT(); STEM_L(); STEM_R();
      break;

    case '1': {
      // Exact match to Big 1 in shot_3.png
      int16_t top_w = (int16_t)(cx - x + sw);
      fill_rect_opt(ctx, x, y, top_w, tb, fg, dither_50, is_outline);
      fill_rect_opt(ctx, cx, uy, sw, (int16_t)(gh - tb - bb), fg, dither_50, is_outline);
      BAR_BOT();
      break;
    }

    case '2':
      BAR_TOP(); BAR_MID(); BAR_BOT(); STEM_TR(); STEM_BL();
      fill_rect_opt(ctx, x, uy, sw, serif_h, fg, dither_50, is_outline);
      break;

    case '3':
      BAR_TOP(); BAR_BOT(); STEM_TR(); STEM_BR();
      fill_rect_opt(ctx, (int16_t)(x + sw), (int16_t)(y + my), (int16_t)(gw - sw), mb, fg, dither_50, is_outline);
      break;

    case '4':
      BAR_MID(); STEM_TL(); STEM_R();
      break;

    case '5':
      BAR_TOP(); BAR_MID(); BAR_BOT(); STEM_TL(); STEM_BR();
      if (!sans_serif_5) {
        fill_rect_opt(ctx, x, (int16_t)(by - serif_h), sw, serif_h, fg, dither_50, is_outline);
      }
      break;

    case '6':
      BAR_TOP(); BAR_MID(); BAR_BOT(); STEM_TL(); STEM_BL(); STEM_BR();
      break;

    case '7':
      BAR_TOP(); STEM_R();
      fill_rect_opt(ctx, x, uy, sw, serif7_h, fg, dither_50, is_outline);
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
      fill_rect_opt(ctx, rx, uy, sw, uh, fg, dither_50, is_outline);
      fill_rect_opt(ctx, rx, ly, sw, lh, fg, dither_50, is_outline);
      break;

    case 'C':
      BAR_TOP(); BAR_BOT(); STEM_L();
      break;

    case 'D':
      fill_rect_opt(ctx, x, y, (int16_t)(gw - 2), tb, fg, dither_50, is_outline);
      fill_rect_opt(ctx, x, by, (int16_t)(gw - 2), bb, fg, dither_50, is_outline);
      STEM_L();
      fill_rect_opt(ctx, rx, (int16_t)(y + 2), sw, (int16_t)(gh - 4), fg, dither_50, is_outline);
      break;

    case 'E':
      BAR_TOP(); BAR_MID(); BAR_BOT(); STEM_L();
      break;

    case 'F':
      BAR_TOP(); STEM_L();
      fill_rect_opt(ctx, x, (int16_t)(y + my), (int16_t)(gw - sw / 2), mb, fg, dither_50, is_outline);
      break;

    case 'G':
      BAR_TOP(); BAR_BOT(); STEM_L(); STEM_BR();
      fill_rect_opt(ctx, cx, (int16_t)(y + my), (int16_t)(gw - (cx - x)), mb, fg, dither_50, is_outline);
      break;

    case 'H':
      BAR_MID(); STEM_L(); STEM_R();
      break;

    case 'I':
      // Exact match to Normal I in shot_1.png
      BAR_TOP();
      fill_rect_opt(ctx, cx, uy, sw, (int16_t)(gh - tb - bb), fg, dither_50, is_outline);
      BAR_BOT();
      break;

    case 'J':
      BAR_TOP(); BAR_BOT(); STEM_R();
      fill_rect_opt(ctx, x, (int16_t)(by - serif_h), sw, serif_h, fg, dither_50, is_outline);
      break;

    case 'K':
      STEM_L();
      draw_diag_opt(ctx, (int16_t)(x + sw), (int16_t)(y + my), rx, y, sw, fg, dither_50, is_outline);
      draw_diag_opt(ctx, (int16_t)(x + sw), (int16_t)(y + my), rx, (int16_t)(y + gh - 1), sw, fg, dither_50, is_outline);
      break;

    case 'L':
      BAR_BOT(); STEM_L();
      break;

    case 'M': {
      int16_t m_sw = (sw > 3) ? (int16_t)(sw - 2) : 2;
      STEM_L(); STEM_R();
      draw_diag_opt(ctx, (int16_t)(x + sw / 2), y, (int16_t)(cx + (sw - m_sw) / 2), (int16_t)(y + my + mb / 2), m_sw, fg, dither_50, is_outline);
      draw_diag_opt(ctx, (int16_t)(rx - sw / 2), y, (int16_t)(cx + (sw - m_sw) / 2), (int16_t)(y + my + mb / 2), m_sw, fg, dither_50, is_outline);
      break;
    }

    case 'N':
      STEM_L(); STEM_R();
      draw_diag_opt(ctx, x, y, rx, (int16_t)(y + gh - 1), sw, fg, dither_50, is_outline);
      break;

    case 'O':
      BAR_TOP(); BAR_BOT(); STEM_L(); STEM_R();
      break;

    case 'P':
      BAR_TOP(); BAR_MID(); STEM_L(); STEM_TR();
      break;

    case 'Q':
      BAR_TOP(); BAR_BOT(); STEM_L(); STEM_R();
      fill_rect_opt(ctx, (int16_t)(rx - sw / 2), (int16_t)(by - serif_h), sw, serif_h, fg, dither_50, is_outline);
      break;

    case 'R':
      // Exact match to Big R in shot_3.png
      BAR_TOP(); BAR_MID(); STEM_L(); STEM_TR();
      draw_diag_opt(ctx, (int16_t)(x + sw), ly, rx, (int16_t)(y + gh - 1), sw, fg, dither_50, is_outline);
      break;

    case 'S':
      BAR_TOP(); BAR_MID(); BAR_BOT(); STEM_TL(); STEM_BR();
      fill_rect_opt(ctx, rx, uy, sw, serif_h, fg, dither_50, is_outline);
      fill_rect_opt(ctx, x, (int16_t)(by - serif_h), sw, serif_h, fg, dither_50, is_outline);
      break;

    case 'T':
      BAR_TOP(); STEM_C();
      break;

    case 'U':
      BAR_BOT(); STEM_L(); STEM_R();
      break;

    case 'V':
      draw_diag_opt(ctx, x, y, cx, (int16_t)(y + gh - 1), sw, fg, dither_50, is_outline);
      draw_diag_opt(ctx, rx, y, cx, (int16_t)(y + gh - 1), sw, fg, dither_50, is_outline);
      break;

    case 'W':
      STEM_L(); STEM_R();
      draw_diag_opt(ctx, cx, (int16_t)(y + my - 2), (int16_t)(x + sw / 2), (int16_t)(y + gh - 1), (int16_t)(sw - 1), fg, dither_50, is_outline);
      draw_diag_opt(ctx, cx, (int16_t)(y + my - 2), (int16_t)(rx - sw / 2), (int16_t)(y + gh - 1), (int16_t)(sw - 1), fg, dither_50, is_outline);
      break;

    case 'X':
      draw_diag_opt(ctx, x, y, rx, (int16_t)(y + gh - 1), sw, fg, dither_50, is_outline);
      draw_diag_opt(ctx, rx, y, x, (int16_t)(y + gh - 1), sw, fg, dither_50, is_outline);
      break;

    case 'Y':
      draw_diag_opt(ctx, x, y, cx, (int16_t)(y + my), sw, fg, dither_50, is_outline);
      draw_diag_opt(ctx, rx, y, cx, (int16_t)(y + my), sw, fg, dither_50, is_outline);
      fill_rect_opt(ctx, cx, (int16_t)(y + my), sw, (int16_t)(gh - my), fg, dither_50, is_outline);
      break;

    case 'Z':
      BAR_TOP(); BAR_BOT();
      draw_diag_opt(ctx, rx, uy, x, by, sw, fg, dither_50, is_outline);
      break;

    case '\'':
      // Exact apostrophe in shot_1.png ("IT'S")
      fill_rect_opt(ctx, (int16_t)(x + gw / 3), y, (int16_t)(sw - 1), (int16_t)(tb + 1), fg, dither_50, is_outline);
      break;

    case '.':
      fill_rect_opt(ctx, cx, by, sw, bb, fg, dither_50, is_outline);
      break;

    case '-':
      BAR_MID();
      break;

    case '+':
      BAR_MID();
      fill_rect_opt(ctx, cx, (int16_t)(y + tb / 2), sw, (int16_t)(gh - tb), fg, dither_50, is_outline);
      break;

    case '!':
      fill_rect_opt(ctx, cx, y, sw, (int16_t)(gh - bb - mb / 2 - 2), fg, dither_50, is_outline);
      fill_rect_opt(ctx, cx, by, sw, bb, fg, dither_50, is_outline);
      break;

    case '?':
      BAR_TOP(); STEM_TR();
      fill_rect_opt(ctx, cx, (int16_t)(y + my), (int16_t)(gw - (cx - x)), mb, fg, dither_50, is_outline);
      fill_rect_opt(ctx, cx, ly, sw, (int16_t)(lh / 2), fg, dither_50, is_outline);
      fill_rect_opt(ctx, cx, by, sw, bb, fg, dither_50, is_outline);
      break;

    case '/':
      draw_diag_opt(ctx, rx, y, x, (int16_t)(y + gh - 1), sw, fg, dither_50, is_outline);
      break;

    case '\\':
      draw_diag_opt(ctx, x, y, rx, (int16_t)(y + gh - 1), sw, fg, dither_50, is_outline);
      break;

    case '*':
      BAR_MID();
      draw_diag_opt(ctx, (int16_t)(x + 2), (int16_t)(y + 3), (int16_t)(rx - 2), (int16_t)(by - 1), (int16_t)(sw - 1), fg, dither_50, is_outline);
      draw_diag_opt(ctx, (int16_t)(rx - 2), (int16_t)(y + 3), (int16_t)(x + 2), (int16_t)(by - 1), (int16_t)(sw - 1), fg, dither_50, is_outline);
      break;

    case '#': {
      // Heart symbol (exact Slides of Time '#' -> heart!)
      int16_t h2 = (int16_t)(gh / 5);
      fill_rect_opt(ctx, (int16_t)(x + 1), (int16_t)(y + h2), (int16_t)(gw / 2 - 2), (int16_t)(h2 + 2), fg, dither_50, is_outline);
      fill_rect_opt(ctx, (int16_t)(x + gw / 2 + 1), (int16_t)(y + h2), (int16_t)(gw / 2 - 2), (int16_t)(h2 + 2), fg, dither_50, is_outline);
      fill_rect_opt(ctx, x, (int16_t)(y + h2 + 2), gw, (int16_t)(h2 + 2), fg, dither_50, is_outline);
      fill_rect_opt(ctx, (int16_t)(x + gw / 8), (int16_t)(y + h2 * 2 + 3), (int16_t)(gw - gw / 4), h2, fg, dither_50, is_outline);
      fill_rect_opt(ctx, (int16_t)(x + gw / 4), (int16_t)(y + h2 * 3 + 2), (int16_t)(gw / 2), h2, fg, dither_50, is_outline);
      fill_rect_opt(ctx, cx, (int16_t)(y + h2 * 4), sw, (int16_t)(gh - h2 * 4 - 1), fg, dither_50, is_outline);
      break;
    }

    default:
      break;
  }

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
    draw_glyph_pass(ctx, m, ch, x, y, outline_color, sans_serif_5, false, true);
  }
  draw_glyph_pass(ctx, m, ch, x, y, fg, sans_serif_5, dither_50, false);
}

void sot_draw_hint(GContext *ctx, const SotMetrics *m, uint8_t hint,
                   int16_t slot, int16_t row_y, GColor fg) {
  if (hint == HINT_NONE) return;
  // slot: 0 = between col 0&1, 1 = between col 1&2, 2 = between col 2&3, 3 = right of col 3
  int16_t hx;
  if (slot < 3) {
    hx = (int16_t)(m->col_x[slot] + m->glyph_w + (m->col_x[slot + 1] - (m->col_x[slot] + m->glyph_w)) / 2);
  } else {
    hx = (int16_t)(m->col_x[3] + m->glyph_w + 5);
  }
  int16_t gh = m->glyph_h;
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
      graphics_draw_text(ctx, "hr", fonts_get_system_font(FONT_KEY_GOTHIC_14),
                         GRect(hx - 8, row_y + gh - 8, 16, 14),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
      break;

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
