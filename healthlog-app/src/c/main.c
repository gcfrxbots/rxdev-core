#include <pebble.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "comm.h"
#include "icons.h"
#include "protocol.h"
#include "scan_window.h"
#include "stress_engine.h"

#pragma GCC diagnostic push
#pragma GCC diagnostic ignored "-Wexpansion-to-defined"
#if PBL_API_EXISTS(touch_service_subscribe)
#define HL_HAS_TOUCH 1
#else
#define HL_HAS_TOUCH 0
#endif
#pragma GCC diagnostic pop

#define RAIL_W             8
#define HEADER_H           56
#define ANIM_MS            33  // Crisp 30 Hz Pebble LCD cadence; stops when idle
#define SWITCH_TICKS       10  // ~330ms 3-beat graph switch
#define ZOOM_TICKS         7   // ~230ms crisp zoom wipe
#define INERTIA_TICKS      8   // ~264ms smooth touch scrub ease-out
#define BACKFILL_STEP_MS   45  // Non-blocking 1-hour slice after first frame

#define GRAPH_CARD_X       12
#define GRAPH_CARD_Y       60
#define GRAPH_CARD_W       184
#define GRAPH_CARD_H       138

#define PLOT_X0            40
#define PLOT_Y0            78
#define PLOT_X1            188
#define PLOT_Y1            176
#define PLOT_W             (PLOT_X1 - PLOT_X0)
#define PLOT_H             (PLOT_Y1 - PLOT_Y0)

#define MAX_CTRL_PTS       20
#define MAX_CURVE_PTS      44

typedef struct {
  int16_t x;
  int16_t y;
  bool valid;
  bool hrv_verified;
} HlCtrlPt;

typedef struct {
  int16_t x;
  int16_t y;
  int16_t stem_y;
  bool is_high;
  bool is_primary;
  GRect box;
  char tag[18];
} HlCachedOutlier;

typedef struct {
  bool valid;
  HlGraphType graph;
  uint8_t window_hrs;
  int16_t off_buckets;
  uint32_t store_rev;

  bool has_visible;
  uint8_t y_min;
  uint8_t y_max;
  char yl_hi[8];
  char yl_mid[8];
  char yl_lo[8];
  char xl_l[10];
  char xl_m[10];
  char xl_r[10];

  // Smoothed fewer-point curve polyline
  GPoint curve[MAX_CURVE_PTS];
  uint8_t curve_breaks[MAX_CURVE_PTS]; // 1 = start new segment (don't connect from prev)
  uint8_t curve_n;

  // HRV-verified markers
  GPoint hrv_pts[MAX_CTRL_PTS];
  uint8_t hrv_n;

  // Cached outlier callouts (zero localtime/snprintf/collision math during animations!)
  HlCachedOutlier outliers[HL_MAX_OUTLIERS];
  uint8_t outlier_n;
} HlPlotCache;

static Window *s_win = NULL;
static Layer *s_canvas = NULL;
static AppTimer *s_anim_timer = NULL;
static AppTimer *s_backfill_timer = NULL;
static HlPlotCache s_plot;

static HlGraphType s_graph = HL_GRAPH_STRESS;
static uint8_t s_window_hrs = HL_DEFAULT_WINDOW_HRS;
static int16_t s_scroll_offset_min = 0;
static time_t s_last_steps_update = 0;

// Animation state
static uint8_t s_switch_tick = SWITCH_TICKS;
static uint8_t s_zoom_tick = ZOOM_TICKS;
static int16_t s_rail_y = 14;
static int16_t s_rail_start_y = 14;

// Touch horizontal scrub state
#if HL_HAS_TOUCH
static bool s_touch_active = false;
static int16_t s_touch_last_x = 0;
static int32_t s_touch_prev_ms = 0;
static int32_t s_touch_vel_min_s = 0;
static int16_t s_inertia_start = 0;
static int16_t s_inertia_target = 0;
static uint8_t s_inertia_tick = INERTIA_TICKS;
#endif

static int16_t ease_out_pct(int16_t t) {
  if (t <= 0) return 0;
  if (t >= 100) return 100;
  int32_t inv = 100 - t;
  return (int16_t)(100 - (inv * inv) / 100);
}

static int16_t max_scroll_min(void) {
  int16_t m = (int16_t)(1440 - (int16_t)s_window_hrs * 60);
  return (m > 0) ? m : 0;
}

static void clamp_scroll(void) {
  int16_t m = max_scroll_min();
  if (s_scroll_offset_min < 0) s_scroll_offset_min = 0;
  if (s_scroll_offset_min > m) s_scroll_offset_min = m;
}

static int16_t rail_target_y(HlGraphType g) {
  return (int16_t)(14 + (int16_t)g * 14);
}

static bool anim_active(void) {
  if (s_switch_tick < SWITCH_TICKS || s_zoom_tick < ZOOM_TICKS) return true;
#if HL_HAS_TOUCH
  if (s_inertia_tick < INERTIA_TICKS) return true;
#endif
  return false;
}

static void anim_cb(void *context) {
  (void)context;
  s_anim_timer = NULL;

  if (s_switch_tick < SWITCH_TICKS) {
    s_switch_tick++;
    int16_t p = ease_out_pct((int16_t)((s_switch_tick * 100) / SWITCH_TICKS));
    int16_t ty = rail_target_y(s_graph);
    s_rail_y = (int16_t)(s_rail_start_y + ((int32_t)(ty - s_rail_start_y) * p) / 100);
  }
  if (s_zoom_tick < ZOOM_TICKS) s_zoom_tick++;

#if HL_HAS_TOUCH
  if (s_inertia_tick < INERTIA_TICKS) {
    s_inertia_tick++;
    int16_t p = ease_out_pct((int16_t)((s_inertia_tick * 100) / INERTIA_TICKS));
    s_scroll_offset_min = (int16_t)(s_inertia_start +
                                    ((int32_t)(s_inertia_target - s_inertia_start) * p) / 100);
    clamp_scroll();
  }
#endif

  if (s_canvas) layer_mark_dirty(s_canvas);
  if (anim_active()) {
    s_anim_timer = app_timer_register(ANIM_MS, anim_cb, NULL);
  }
}

static void start_anim_if_needed(void) {
  if (!s_anim_timer && anim_active()) {
    s_anim_timer = app_timer_register(ANIM_MS, anim_cb, NULL);
  }
}

static void backfill_cb(void *context) {
  (void)context;
  s_backfill_timer = NULL;
  uint32_t prev_rev = hl_store_get()->revision;
  bool more = hl_store_backfill_step();
  if (hl_store_get()->revision != prev_rev && s_canvas) {
    layer_mark_dirty(s_canvas);
  }
  if (more) {
    s_backfill_timer = app_timer_register(BACKFILL_STEP_MS, backfill_cb, NULL);
  }
}

static void switch_graph(HlGraphType next) {
  s_rail_start_y = s_rail_y;
  s_graph = next;
  s_switch_tick = 0;
  start_anim_if_needed();
  if (s_canvas) layer_mark_dirty(s_canvas);
}

static void cycle_zoom_window(void) {
  if (s_window_hrs <= 3) s_window_hrs = 6;
  else if (s_window_hrs <= 6) s_window_hrs = 12;
  else if (s_window_hrs <= 12) s_window_hrs = 24;
  else s_window_hrs = 3;
  clamp_scroll();
  s_zoom_tick = 0;
  start_anim_if_needed();
  if (s_canvas) layer_mark_dirty(s_canvas);
}

static void on_up_click(ClickRecognizerRef ref, void *ctx) {
  (void)ref; (void)ctx;
  switch_graph((HlGraphType)((s_graph + HL_GRAPH_COUNT - 1) % HL_GRAPH_COUNT));
}

static void on_down_click(ClickRecognizerRef ref, void *ctx) {
  (void)ref; (void)ctx;
  switch_graph((HlGraphType)((s_graph + 1) % HL_GRAPH_COUNT));
}

static void on_select_click(ClickRecognizerRef ref, void *ctx) {
  (void)ref; (void)ctx;
  cycle_zoom_window();
}

static void on_scan_done(void) {
  s_plot.valid = false;
  if (s_canvas) layer_mark_dirty(s_canvas);
}

static void on_select_long_click(ClickRecognizerRef ref, void *ctx) {
  (void)ref; (void)ctx;
  hl_scan_window_push(on_scan_done);
}

static void click_config_provider(void *ctx) {
  (void)ctx;
  window_single_click_subscribe(BUTTON_ID_UP, on_up_click);
  window_single_click_subscribe(BUTTON_ID_DOWN, on_down_click);
  window_single_click_subscribe(BUTTON_ID_SELECT, on_select_click);
  window_long_click_subscribe(BUTTON_ID_SELECT, 550, on_select_long_click, NULL);
}

#if HL_HAS_TOUCH
static int32_t now_ms_small(void) {
  time_t s = 0;
  uint16_t ms = 0;
  time_ms(&s, &ms);
  return ((int32_t)(s & 0xFFFFF) * 1000) + (int32_t)ms;
}

static void on_touch_event(const TouchEvent *event, void *context) {
  (void)context;
  if (!event || event->non_navigational) return;
  if (window_stack_get_top_window() != s_win) return;

  switch (event->type) {
    case TouchEvent_Touchdown:
      s_touch_active = true;
      s_touch_last_x = event->x;
      s_touch_prev_ms = now_ms_small();
      s_touch_vel_min_s = 0;
      s_inertia_tick = INERTIA_TICKS;
      break;

    case TouchEvent_PositionUpdate: {
      if (!s_touch_active) return;
      int16_t dx = (int16_t)(event->x - s_touch_last_x);
      if (abs((int)dx) < 2) return;
      int32_t t = now_ms_small();
      int32_t dt = t - s_touch_prev_ms;
      s_touch_last_x = event->x;
      s_touch_prev_ms = t;

      int16_t prev_off = s_scroll_offset_min;
      int32_t window_min = (int32_t)s_window_hrs * 60;
      int32_t dmin = ((int32_t)dx * window_min) / PLOT_W;
      s_scroll_offset_min = (int16_t)(s_scroll_offset_min + dmin);
      clamp_scroll();

      if (dt > 0 && dt < 200) {
        int32_t inst = (dmin * 1000) / dt;
        s_touch_vel_min_s = (s_touch_vel_min_s + inst) / 2;
      }
      if (s_canvas && abs((int)(s_scroll_offset_min - prev_off)) >= 5) {
        layer_mark_dirty(s_canvas);
      }
      break;
    }

    case TouchEvent_Liftoff: {
      if (!s_touch_active) return;
      s_touch_active = false;
      int32_t glide = (s_touch_vel_min_s * 140) / 1000;
      if (abs((int)glide) >= 10) {
        s_inertia_start = s_scroll_offset_min;
        s_inertia_target = (int16_t)hl_clamp32(s_scroll_offset_min + glide, 0, max_scroll_min());
        s_inertia_tick = 0;
        start_anim_if_needed();
      }
      break;
    }
  }
}
#endif

static bool rects_overlap(GRect a, GRect b) {
  return !(a.origin.x + a.size.w + 2 < b.origin.x ||
           b.origin.x + b.size.w + 2 < a.origin.x ||
           a.origin.y + a.size.h + 1 < b.origin.y ||
           b.origin.y + b.size.h + 1 < a.origin.y);
}

static void compute_y_scale(const HlDataStore *st, HlGraphType graph,
                            uint16_t start_idx, uint16_t end_idx,
                            uint8_t *out_min, uint8_t *out_max) {
  if (graph == HL_GRAPH_STRESS || graph == HL_GRAPH_ACTIVITY) {
    *out_min = 0;
    *out_max = 100;
    return;
  }
  uint8_t mn = 255, mx = 0;
  for (uint16_t i = start_idx; i <= end_idx; i++) {
    bool ok = false;
    uint8_t v = hl_get_bucket_value(st, HL_GRAPH_HR, i, &ok);
    if (!ok) continue;
    if (v < mn) mn = v;
    if (v > mx) mx = v;
  }
  if (mn > mx) {
    *out_min = 40;
    *out_max = 120;
    return;
  }
  uint8_t lo = (mn > 10) ? (uint8_t)(((mn - 8) / 10) * 10) : 40;
  uint8_t hi = (uint8_t)(((mx + 12) / 10) * 10);
  if (lo < 30) lo = 30;
  if (hi <= lo + 20) hi = (uint8_t)(lo + 30);
  if (hi > 220) hi = 220;
  *out_min = lo;
  *out_max = hi;
}

static void rebuild_plot_cache(const HlDataStore *st) {
  int16_t win_buckets = (int16_t)((s_window_hrs * 60) / (HL_BUCKET_SECS / 60));
  int16_t off_buckets = (int16_t)(s_scroll_offset_min / (HL_BUCKET_SECS / 60));

  if (s_plot.valid &&
      s_plot.graph == s_graph &&
      s_plot.window_hrs == s_window_hrs &&
      s_plot.off_buckets == off_buckets &&
      s_plot.store_rev == st->revision) {
    return;
  }

  memset(&s_plot, 0, sizeof(s_plot));
  s_plot.valid = true;
  s_plot.graph = s_graph;
  s_plot.window_hrs = s_window_hrs;
  s_plot.off_buckets = off_buckets;
  s_plot.store_rev = st->revision;

  int16_t end_idx = (int16_t)(HL_BUCKET_COUNT - 1 - off_buckets);
  if (end_idx < 1) end_idx = 1;
  int16_t start_idx = (int16_t)(end_idx - win_buckets + 1);
  if (start_idx < 0) start_idx = 0;
  uint16_t span = (uint16_t)(end_idx - start_idx);
  if (span == 0) span = 1;

  compute_y_scale(st, s_graph, (uint16_t)start_idx, (uint16_t)end_idx,
                  &s_plot.y_min, &s_plot.y_max);
  int32_t y_range = (int32_t)(s_plot.y_max - s_plot.y_min);
  if (y_range < 1) y_range = 1;

  snprintf(s_plot.yl_hi, sizeof(s_plot.yl_hi), "%u", (unsigned)s_plot.y_max);
  snprintf(s_plot.yl_mid, sizeof(s_plot.yl_mid), "%u", (unsigned)((s_plot.y_max + s_plot.y_min) / 2));
  snprintf(s_plot.yl_lo, sizeof(s_plot.yl_lo), "%u", (unsigned)s_plot.y_min);

  time_t series_start = st->end_time - (time_t)HL_BUCKET_COUNT * HL_BUCKET_SECS;
  hl_format_axis_time(series_start + (time_t)start_idx * HL_BUCKET_SECS, false, s_plot.xl_l, sizeof(s_plot.xl_l));
  hl_format_axis_time(series_start + (time_t)((start_idx + end_idx) / 2) * HL_BUCKET_SECS, false, s_plot.xl_m, sizeof(s_plot.xl_m));
  hl_format_axis_time(series_start + (time_t)end_idx * HL_BUCKET_SECS, (off_buckets == 0), s_plot.xl_r, sizeof(s_plot.xl_r));

  // Window mean & visible check for peak-preserving downsampling
  uint32_t sum = 0;
  uint16_t vcnt = 0;
  for (int16_t i = start_idx; i <= end_idx; i++) {
    bool ok = false;
    uint8_t v = hl_get_bucket_value(st, s_graph, (uint16_t)i, &ok);
    if (ok) { sum += v; vcnt++; }
  }
  s_plot.has_visible = (vcnt > 0);
  if (!s_plot.has_visible) return;
  int32_t mean = (int32_t)(sum / vcnt);

  // Fewer display points for smoother, cleaner Pebble line graphs:
  // 3h -> 12 pts (step 1), 6h -> 12 pts (step 2), 12h -> 16 pts (step 3), 24h -> 16 pts (step 6)
  int16_t step = (s_window_hrs <= 3) ? 1 :
                 (s_window_hrs <= 6) ? 2 :
                 (s_window_hrs <= 12) ? 3 : 6;

  HlCtrlPt ctrl[MAX_CTRL_PTS];
  uint8_t ctrl_n = 0;

  for (int16_t b0 = start_idx; b0 <= end_idx && ctrl_n < MAX_CTRL_PTS; b0 += step) {
    int16_t b1 = (int16_t)(b0 + step - 1);
    if (b1 > end_idx) b1 = end_idx;

    int16_t pick_idx = -1;
    uint8_t pick_val = 0;
    int32_t best_dev = -1;
    bool any_hrv = false;
    uint32_t grp_sum = 0;
    uint32_t idx_sum = 0;
    uint8_t grp_cnt = 0;

    for (int16_t i = b0; i <= b1; i++) {
      bool ok = false;
      uint8_t v = hl_get_bucket_value(st, s_graph, (uint16_t)i, &ok);
      if (!ok) continue;
      grp_sum += v;
      idx_sum += (uint32_t)i;
      grp_cnt++;
      if (s_graph == HL_GRAPH_STRESS && (st->flags[i] & HL_FLAG_HRV_VERIFIED)) any_hrv = true;
      int32_t dev = abs((int32_t)v - mean);
      if (dev > best_dev) {
        best_dev = dev;
        pick_idx = i;
        pick_val = v;
      }
    }

    if (grp_cnt == 0) {
      ctrl[ctrl_n++] = (HlCtrlPt){ .valid = false };
      continue;
    }

    // Align curve directly onto real data points (zero offset dots on sparse or extreme readings)
    bool use_pick = (grp_cnt == 1) || (best_dev >= 4 && pick_idx >= 0);
    uint8_t draw_val = use_pick ? pick_val : (uint8_t)(grp_sum / grp_cnt);
    int16_t x_idx = use_pick ? pick_idx :
                    (b1 == end_idx) ? end_idx : (int16_t)(idx_sum / grp_cnt);
    int16_t x = (int16_t)(PLOT_X0 + ((int32_t)(x_idx - start_idx) * PLOT_W) / span);
    int32_t clamped = hl_clamp32(draw_val, s_plot.y_min, s_plot.y_max);
    int16_t y = (int16_t)(PLOT_Y1 - ((clamped - s_plot.y_min) * PLOT_H) / y_range);

    ctrl[ctrl_n++] = (HlCtrlPt){
      .x = x,
      .y = y,
      .valid = true,
      .hrv_verified = any_hrv,
    };
    if (any_hrv && s_plot.hrv_n < MAX_CTRL_PTS) {
      s_plot.hrv_pts[s_plot.hrv_n++] = GPoint(x, y);
    }
  }

  // Gentle 3-point smoothing on interior valid control points (preserves endpoints)
  int16_t sy[MAX_CTRL_PTS];
  for (uint8_t i = 0; i < ctrl_n; i++) {
    if (!ctrl[i].valid) { sy[i] = 0; continue; }
    if (i > 0 && i + 1 < ctrl_n && ctrl[i - 1].valid && ctrl[i + 1].valid) {
      sy[i] = (int16_t)((ctrl[i - 1].y + ctrl[i].y * 2 + ctrl[i + 1].y) / 4);
    } else {
      sy[i] = ctrl[i].y;
    }
  }
  for (uint8_t i = 0; i < ctrl_n; i++) {
    if (ctrl[i].valid) ctrl[i].y = sy[i];
  }

  // Quadratic midpoint subdivision for silky smooth curve (<= 44 vertices total)
  uint8_t i = 0;
  while (i < ctrl_n && s_plot.curve_n < MAX_CURVE_PTS) {
    if (!ctrl[i].valid) { i++; continue; }
    uint8_t seg_start = i;
    while (i < ctrl_n && ctrl[i].valid) i++;
    uint8_t seg_len = (uint8_t)(i - seg_start);

    if (seg_len == 1) {
      s_plot.curve[s_plot.curve_n] = GPoint(ctrl[seg_start].x, ctrl[seg_start].y);
      s_plot.curve_breaks[s_plot.curve_n++] = 1;
    } else {
      s_plot.curve[s_plot.curve_n] = GPoint(ctrl[seg_start].x, ctrl[seg_start].y);
      s_plot.curve_breaks[s_plot.curve_n++] = 1;

      for (uint8_t k = (uint8_t)(seg_start + 1); k < (uint8_t)(i - 1) && s_plot.curve_n + 2 < MAX_CURVE_PTS; k++) {
        int16_t m0x = (int16_t)((ctrl[k - 1].x + ctrl[k].x) / 2);
        int16_t m0y = (int16_t)((ctrl[k - 1].y + ctrl[k].y) / 2);
        int16_t m1x = (int16_t)((ctrl[k].x + ctrl[k + 1].x) / 2);
        int16_t m1y = (int16_t)((ctrl[k].y + ctrl[k + 1].y) / 2);
        int16_t qx = (int16_t)((m0x + ctrl[k].x * 2 + m1x) / 4);
        int16_t qy = (int16_t)((m0y + ctrl[k].y * 2 + m1y) / 4);

        s_plot.curve[s_plot.curve_n] = GPoint(qx, qy);
        s_plot.curve_breaks[s_plot.curve_n++] = 0;
        s_plot.curve[s_plot.curve_n] = GPoint(m1x, m1y);
        s_plot.curve_breaks[s_plot.curve_n++] = 0;
      }

      if (s_plot.curve_n < MAX_CURVE_PTS) {
        s_plot.curve[s_plot.curve_n] = GPoint(ctrl[i - 1].x, ctrl[i - 1].y);
        s_plot.curve_breaks[s_plot.curve_n++] = 0;
      }
    }
  }

  // Precompute outliers, formatted timestamps, and collision-free pill boxes
  HlOutlierPoint pts[HL_MAX_OUTLIERS];
  uint8_t count = hl_find_outliers(st, s_graph, (uint16_t)start_idx, (uint16_t)end_idx,
                                   pts, HL_MAX_OUTLIERS);
  GRect placed[HL_MAX_OUTLIERS];
  uint8_t placed_n = 0;

  for (uint8_t k = 0; k < count && s_plot.outlier_n < HL_MAX_OUTLIERS; k++) {
    HlOutlierPoint *pt = &pts[k];
    int16_t x = (int16_t)(PLOT_X0 + ((int32_t)(pt->bucket_idx - start_idx) * PLOT_W) / span);
    int32_t clamped = hl_clamp32(pt->value, s_plot.y_min, s_plot.y_max);
    int16_t y = (int16_t)(PLOT_Y1 - ((clamped - s_plot.y_min) * PLOT_H) / y_range);

    char tbuf[10], tag[18];
    hl_format_short_time(pt->timestamp, tbuf, sizeof(tbuf));
    snprintf(tag, sizeof(tag), "%u %s", (unsigned)pt->value, tbuf);

    int16_t tag_w = (int16_t)(strlen(tag) * 6 + 8);
    if (tag_w > 66) tag_w = 66;
    if (tag_w < 40) tag_w = 40;
    int16_t tag_h = 16;

    int16_t tx = (int16_t)(x - tag_w / 2);
    if (tx < GRAPH_CARD_X + 4) tx = GRAPH_CARD_X + 4;
    if (tx + tag_w > GRAPH_CARD_X + GRAPH_CARD_W - 4) tx = (int16_t)(GRAPH_CARD_X + GRAPH_CARD_W - 4 - tag_w);

    int16_t ty_pref = pt->is_high ? (int16_t)(y - tag_h - 6) : (int16_t)(y + 6);
    int16_t ty_alt  = pt->is_high ? (int16_t)(y + 6) : (int16_t)(y - tag_h - 6);
    if (ty_pref < GRAPH_CARD_Y + 3) ty_pref = (int16_t)(y + 6);
    if (ty_pref + tag_h > 180) ty_pref = (int16_t)(y - tag_h - 6);
    if (ty_alt < GRAPH_CARD_Y + 3) ty_alt = GRAPH_CARD_Y + 3;
    if (ty_alt + tag_h > 180) ty_alt = (int16_t)(180 - tag_h);

    GRect box = GRect(tx, ty_pref, tag_w, tag_h);
    bool collides = false;
    for (uint8_t p = 0; p < placed_n; p++) {
      if (rects_overlap(box, placed[p])) { collides = true; break; }
    }
    if (collides) {
      box = GRect(tx, ty_alt, tag_w, tag_h);
      collides = false;
      for (uint8_t p = 0; p < placed_n; p++) {
        if (rects_overlap(box, placed[p])) { collides = true; break; }
      }
    }
    if (collides && !pt->is_primary) continue;
    placed[placed_n++] = box;

    HlCachedOutlier *dst = &s_plot.outliers[s_plot.outlier_n++];
    dst->x = x;
    dst->y = y;
    dst->stem_y = (box.origin.y < y) ? (int16_t)(box.origin.y + box.size.h) : box.origin.y;
    dst->is_high = pt->is_high;
    dst->is_primary = pt->is_primary;
    dst->box = box;
    memcpy(dst->tag, tag, sizeof(dst->tag));
  }
}

static void draw_header(GContext *ctx, const HlDataStore *st, GColor ink, GColor accent) {
  // Persistent Left Accent Rail + active graph notch
  graphics_context_set_fill_color(ctx, accent);
  graphics_fill_rect(ctx, GRect(0, 0, RAIL_W, 228), 0, GCornerNone);
  graphics_context_set_fill_color(ctx, ink);
  graphics_fill_rect(ctx, GRect(RAIL_W - 1, HEADER_H - 2, 1, 228 - (HEADER_H - 2)), 0, GCornerNone);
  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_fill_rect(ctx, GRect(2, s_rail_y - 5, 4, 10), 2, GCornersAll);

  for (uint8_t i = 0; i < HL_GRAPH_COUNT; i++) {
    int16_t dy = rail_target_y((HlGraphType)i);
    if (i != s_graph) {
      graphics_context_set_fill_color(ctx, GColorFromRGB(0xF7, 0xE5, 0xCA));
      graphics_fill_circle(ctx, GPoint(4, dy), 1);
    }
  }

  // Top Header Band
  graphics_context_set_fill_color(ctx, accent);
  graphics_fill_rect(ctx, GRect(RAIL_W, 0, 200 - RAIL_W, HEADER_H), 0, GCornerNone);
  graphics_context_set_fill_color(ctx, ink);
  graphics_fill_rect(ctx, GRect(RAIL_W, HEADER_H - 2, 200 - RAIL_W, 2), 0, GCornerNone);

  // Icon animation: dot anticipation -> +10% spring overshoot -> settle -> micro-pop
  int16_t icon_r = 16;
  uint8_t micro_pct = 100;
  if (s_switch_tick < SWITCH_TICKS) {
    uint8_t t = (uint8_t)((s_switch_tick * 100) / SWITCH_TICKS);
    if (t < 22) {
      icon_r = 4;
      micro_pct = 0;
    } else if (t < 58) {
      int16_t p = (int16_t)(((t - 22) * 100) / 36);
      icon_r = (int16_t)(5 + (14 * p) / 100);
      micro_pct = 0;
    } else {
      int16_t p = (int16_t)(((t - 58) * 100) / 42);
      icon_r = (int16_t)(19 - (3 * ease_out_pct(p)) / 100);
      micro_pct = (uint8_t)hl_clamp32(((int32_t)t - 52) * 2, 0, 100);
    }
  }
  hl_draw_graph_icon(ctx, s_graph, 32, 27, icon_r, ink, GColorWhite, accent,
                     micro_pct, st->live_stress);

  const char *title = (s_graph == HL_GRAPH_STRESS) ? "STRESS" :
                      (s_graph == HL_GRAPH_HR) ? "HEART" : "ACTIVITY";
  char sub[28], val_str[12];
  const char *unit = "LVL";

  if (s_graph == HL_GRAPH_STRESS) {
    unit = "LVL";
    if (st->has_any_stress && st->live_stress > 0) {
      snprintf(val_str, sizeof(val_str), "%u", (unsigned)st->live_stress);
      snprintf(sub, sizeof(sub), "%s · %s",
               hl_stress_label(st->live_stress),
               st->live_stress_verified ? "HRV" : "Est");
    } else {
      snprintf(val_str, sizeof(val_str), "--");
      snprintf(sub, sizeof(sub), "Rest %u", (unsigned)st->effective_resting_hr);
    }
  } else if (s_graph == HL_GRAPH_HR) {
    unit = "BPM";
    if (st->live_hr >= 40) snprintf(val_str, sizeof(val_str), "%u", (unsigned)st->live_hr);
    else snprintf(val_str, sizeof(val_str), "--");
    snprintf(sub, sizeof(sub), "Rest %u", (unsigned)st->effective_resting_hr);
  } else {
    unit = "ACT";
    if (st->has_any_activity) snprintf(val_str, sizeof(val_str), "%u", (unsigned)st->live_activity);
    else snprintf(val_str, sizeof(val_str), "--");
    snprintf(sub, sizeof(sub), "%lu steps", (unsigned long)st->today_steps);
  }

  graphics_context_set_text_color(ctx, GColorWhite);
  graphics_draw_text(ctx, title, fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                     GRect(54, 6, 84, 26),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
  graphics_context_set_text_color(ctx, GColorFromRGB(0xF7, 0xE5, 0xCA));
  graphics_draw_text(ctx, sub, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(54, 32, 84, 18),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

  GRect pill = GRect(138, 7, 56, 40);
  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_fill_rect(ctx, pill, 6, GCornersAll);
  graphics_context_set_stroke_color(ctx, ink);
  graphics_context_set_stroke_width(ctx, 2);
  graphics_draw_round_rect(ctx, pill, 6);

  graphics_context_set_text_color(ctx, ink);
  graphics_draw_text(ctx, val_str, fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                     GRect(pill.origin.x, pill.origin.y, pill.size.w, 26),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
  graphics_context_set_text_color(ctx, accent);
  graphics_draw_text(ctx, unit, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(pill.origin.x, pill.origin.y + 22, pill.size.w, 16),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
}

static void draw_graph_card(GContext *ctx, const HlDataStore *st, GColor ink, GColor accent) {
  rebuild_plot_cache(st);

  GRect card = GRect(GRAPH_CARD_X, GRAPH_CARD_Y, GRAPH_CARD_W, GRAPH_CARD_H);
  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_fill_rect(ctx, card, 6, GCornersAll);
  graphics_context_set_stroke_color(ctx, ink);
  graphics_context_set_stroke_width(ctx, 2);
  graphics_draw_round_rect(ctx, card, 6);

  // Y-axis tick labels
  graphics_context_set_text_color(ctx, GColorDarkGray);
  graphics_draw_text(ctx, s_plot.yl_hi, fonts_get_system_font(FONT_KEY_GOTHIC_14),
                     GRect(GRAPH_CARD_X + 2, PLOT_Y0 - 9, 23, 16),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentRight, NULL);
  graphics_draw_text(ctx, s_plot.yl_mid, fonts_get_system_font(FONT_KEY_GOTHIC_14),
                     GRect(GRAPH_CARD_X + 2, (PLOT_Y0 + PLOT_Y1) / 2 - 9, 23, 16),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentRight, NULL);
  graphics_draw_text(ctx, s_plot.yl_lo, fonts_get_system_font(FONT_KEY_GOTHIC_14),
                     GRect(GRAPH_CARD_X + 2, PLOT_Y1 - 9, 23, 16),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentRight, NULL);

  // Subtle dotted horizontal gridlines
  graphics_context_set_fill_color(ctx, GColorLightGray);
  int16_t ys[3] = { PLOT_Y0, (int16_t)((PLOT_Y0 + PLOT_Y1) / 2), PLOT_Y1 };
  for (int k = 0; k < 3; k++) {
    for (int16_t x = PLOT_X0; x <= PLOT_X1; x += 6) {
      graphics_fill_rect(ctx, GRect(x, ys[k], 2, 1), 0, GCornerNone);
    }
  }

  // X-axis timestamps
  graphics_context_set_text_color(ctx, GColorDarkGray);
  graphics_draw_text(ctx, s_plot.xl_l, fonts_get_system_font(FONT_KEY_GOTHIC_14),
                     GRect(PLOT_X0 - 4, 180, 44, 16),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
  graphics_draw_text(ctx, s_plot.xl_m, fonts_get_system_font(FONT_KEY_GOTHIC_14),
                     GRect((PLOT_X0 + PLOT_X1) / 2 - 22, 180, 44, 16),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
  graphics_draw_text(ctx, s_plot.xl_r, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(PLOT_X1 - 38, 180, 42, 16),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentRight, NULL);

  if (!s_plot.has_visible) {
    hl_draw_empty_doodle(ctx, (PLOT_X0 + PLOT_X1) / 2, 112, accent);
    graphics_context_set_text_color(ctx, ink);
    graphics_draw_text(ctx, "Waiting for vitals",
                       fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(GRAPH_CARD_X + 8, 132, GRAPH_CARD_W - 16, 22),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    graphics_context_set_text_color(ctx, GColorDarkGray);
    graphics_draw_text(ctx, "Hold SELECT: HRV Scan",
                       fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(GRAPH_CARD_X + 8, 155, GRAPH_CARD_W - 16, 18),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    return;
  }

  // Baseline reference line (only when data is visible)
  if (s_graph == HL_GRAPH_HR || s_graph == HL_GRAPH_STRESS) {
    uint8_t base_v = (s_graph == HL_GRAPH_HR) ? st->effective_resting_hr : 30;
    if (base_v > s_plot.y_min && base_v < s_plot.y_max) {
      int32_t y_range = (int32_t)(s_plot.y_max - s_plot.y_min);
      int16_t by = (int16_t)(PLOT_Y1 - ((int32_t)(base_v - s_plot.y_min) * PLOT_H) / y_range);
      graphics_context_set_fill_color(ctx, accent);
      for (int16_t x = PLOT_X0; x <= PLOT_X1; x += 8) {
        graphics_fill_rect(ctx, GRect(x, by, 3, 1), 0, GCornerNone);
      }
    }
  }

  // Hard-edged progressive left-to-right wipe reveal (Zero Fades!)
  int16_t reveal_pct = 100;
  if (s_switch_tick < SWITCH_TICKS) {
    uint8_t t = (uint8_t)((s_switch_tick * 100) / SWITCH_TICKS);
    reveal_pct = (t < 15) ? 0 : ease_out_pct((int16_t)(((t - 15) * 100) / 60));
  } else if (s_zoom_tick < ZOOM_TICKS) {
    reveal_pct = ease_out_pct((int16_t)((s_zoom_tick * 100) / ZOOM_TICKS));
  }
  int16_t wipe_x = (int16_t)(PLOT_X0 + (PLOT_W * reveal_pct) / 100);

  // Draw cached smooth curve (fast, <= 44 points!)
  GColor line_col = (s_graph == HL_GRAPH_ACTIVITY) ? ink : accent;
  graphics_context_set_antialiased(ctx, true);
  graphics_context_set_stroke_color(ctx, line_col);
  graphics_context_set_stroke_width(ctx, 2);
  graphics_context_set_fill_color(ctx, line_col);

  for (uint8_t i = 0; i < s_plot.curve_n; i++) {
    GPoint p = s_plot.curve[i];
    if (p.x > wipe_x) break;
    if (s_plot.curve_breaks[i]) {
      bool isolated = (i + 1 >= s_plot.curve_n) || s_plot.curve_breaks[i + 1];
      if (isolated) graphics_fill_circle(ctx, p, 2);
    } else if (i > 0) {
      graphics_draw_line(ctx, s_plot.curve[i - 1], p);
    }
  }

  // Tiny white/ink markers on HRV-verified stress points
  for (uint8_t i = 0; i < s_plot.hrv_n; i++) {
    GPoint p = s_plot.hrv_pts[i];
    if (p.x > wipe_x) break;
    graphics_context_set_fill_color(ctx, GColorWhite);
    graphics_fill_circle(ctx, p, 2);
    graphics_context_set_stroke_color(ctx, ink);
    graphics_context_set_stroke_width(ctx, 1);
    graphics_draw_circle(ctx, p, 2);
  }

  // Beat 3: Staggered micro-pop cached outlier markers & pills
  bool show_outliers = (s_switch_tick >= (SWITCH_TICKS * 2) / 3) && (s_zoom_tick >= ZOOM_TICKS / 2);
  if (!show_outliers) return;

  for (uint8_t k = 0; k < s_plot.outlier_n; k++) {
    const HlCachedOutlier *o = &s_plot.outliers[k];
    graphics_context_set_fill_color(ctx, ink);
    graphics_fill_circle(ctx, GPoint(o->x, o->y), o->is_primary ? 5 : 4);
    graphics_context_set_fill_color(ctx, o->is_high ? accent : GColorWhite);
    graphics_fill_circle(ctx, GPoint(o->x, o->y), o->is_primary ? 4 : 3);
    graphics_context_set_fill_color(ctx, o->is_high ? GColorWhite : ink);
    graphics_fill_circle(ctx, GPoint(o->x, o->y), 1);

    graphics_context_set_stroke_color(ctx, o->is_high ? accent : ink);
    graphics_context_set_stroke_width(ctx, 1);
    graphics_draw_line(ctx, GPoint(o->x, o->y), GPoint(o->x, o->stem_y));

    graphics_context_set_fill_color(ctx, o->is_high ? GColorWhite : GColorFromRGB(0xF7, 0xE5, 0xCA));
    graphics_fill_rect(ctx, o->box, 3, GCornersAll);
    graphics_draw_round_rect(ctx, o->box, 3);
    graphics_context_set_text_color(ctx, ink);
    graphics_draw_text(ctx, o->tag, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(o->box.origin.x, o->box.origin.y - 1, o->box.size.w, o->box.size.h + 1),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
  }
}

static void draw_footer(GContext *ctx, GColor ink, GColor accent) {
  GRect zpill = GRect(12, 204, 34, 18);
  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_fill_rect(ctx, zpill, 4, GCornersAll);
  graphics_context_set_stroke_color(ctx, ink);
  graphics_context_set_stroke_width(ctx, 1);
  graphics_draw_round_rect(ctx, zpill, 4);
  char zbuf[8];
  snprintf(zbuf, sizeof(zbuf), "%uh", (unsigned)s_window_hrs);
  graphics_context_set_text_color(ctx, ink);
  graphics_draw_text(ctx, zbuf, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(zpill.origin.x, zpill.origin.y - 1, zpill.size.w, 18),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

  GRect track = GRect(52, 210, 102, 6);
  graphics_context_set_fill_color(ctx, GColorLightGray);
  graphics_fill_rect(ctx, track, 3, GCornersAll);
  graphics_context_set_stroke_color(ctx, ink);
  graphics_context_set_stroke_width(ctx, 1);
  graphics_draw_round_rect(ctx, track, 3);

  int16_t thumb_w = (int16_t)(((int32_t)track.size.w * (int32_t)s_window_hrs) / 24);
  if (thumb_w < 14) thumb_w = 14;
  int16_t max_off = max_scroll_min();
  int16_t avail = (int16_t)(track.size.w - thumb_w);
  int16_t thumb_x = (max_off > 0)
                        ? (int16_t)(track.origin.x + avail - ((int32_t)avail * s_scroll_offset_min) / max_off)
                        : track.origin.x;
  graphics_context_set_fill_color(ctx, accent);
  graphics_fill_rect(ctx, GRect(thumb_x, track.origin.y, thumb_w, track.size.h), 3, GCornersAll);

  char sbuf[10];
  if (s_scroll_offset_min == 0) {
    snprintf(sbuf, sizeof(sbuf), "LIVE");
  } else {
    int16_t hrs = (int16_t)((s_scroll_offset_min + 30) / 60);
    if (hrs < 1) snprintf(sbuf, sizeof(sbuf), "-%dm", (int)s_scroll_offset_min);
    else snprintf(sbuf, sizeof(sbuf), "-%dh", (int)hrs);
  }
  graphics_context_set_text_color(ctx, (s_scroll_offset_min == 0) ? accent : ink);
  graphics_draw_text(ctx, sbuf, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(158, 203, 38, 18),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentRight, NULL);
}

static void canvas_update(Layer *layer, GContext *ctx) {
  (void)layer;
  GColor ink = GColorFromRGB(0x0C, 0x09, 0x10);
  GColor accent = hl_accent_gcolor(hl_config_get()->accent_color8);
  HlDataStore *st = hl_store_get();

  // Only dither exposed parchment strips around the opaque header & graph card (>80% faster!)
  hl_fill_parchment(ctx, GRect(RAIL_W, HEADER_H, 200 - RAIL_W, GRAPH_CARD_Y - HEADER_H));
  hl_fill_parchment(ctx, GRect(RAIL_W, GRAPH_CARD_Y, GRAPH_CARD_X - RAIL_W, GRAPH_CARD_H));
  hl_fill_parchment(ctx, GRect(GRAPH_CARD_X + GRAPH_CARD_W, GRAPH_CARD_Y, 200 - (GRAPH_CARD_X + GRAPH_CARD_W), GRAPH_CARD_H));
  hl_fill_parchment(ctx, GRect(RAIL_W, GRAPH_CARD_Y + GRAPH_CARD_H, 200 - RAIL_W, 228 - (GRAPH_CARD_Y + GRAPH_CARD_H)));

  draw_header(ctx, st, ink, accent);
  draw_graph_card(ctx, st, ink, accent);
  draw_footer(ctx, ink, accent);
}

static void on_health_event(HealthEventType event, void *context) {
  (void)context;
  if (event == HealthEventHeartRateUpdate) {
    HealthValue hr = health_service_peek_current_value(HealthMetricHeartRateRawBPM);
    if (hr < 40 || hr > 220) {
      hr = health_service_peek_current_value(HealthMetricHeartRateBPM);
    }
    if (hr >= 40 && hr <= 220) {
      hl_store_record_live_sample((uint8_t)hr, 0, 0);
      if (s_canvas) layer_mark_dirty(s_canvas);
    }
  } else if (event == HealthEventMovementUpdate) {
    time_t now = time(NULL);
    if ((now - s_last_steps_update) >= 15) {
      s_last_steps_update = now;
      hl_store_update_steps_only();
      if (s_canvas && s_graph == HL_GRAPH_ACTIVITY) {
        layer_mark_dirty(s_canvas);
      }
    }
  }
}

static void on_worker_message(uint16_t type, AppWorkerMessage *data) {
  (void)data;
  if (type == HL_WORKER_MSG_HRV_SAVED) {
    hl_store_reload_from_cache();
    if (s_canvas) layer_mark_dirty(s_canvas);
  }
}

static void on_config_updated(bool window_hrs_changed) {
  if (window_hrs_changed) {
    s_window_hrs = hl_config_get()->default_window_hrs;
    clamp_scroll();
  }
  s_plot.valid = false;
  if (s_canvas) layer_mark_dirty(s_canvas);
}

static void win_load(Window *window) {
  Layer *root = window_get_root_layer(window);
  s_canvas = layer_create(layer_get_bounds(root));
  layer_set_update_proc(s_canvas, canvas_update);
  layer_add_child(root, s_canvas);

  s_window_hrs = hl_config_get()->default_window_hrs;
  s_rail_y = rail_target_y(s_graph);
  s_rail_start_y = s_rail_y;
  s_switch_tick = 0;
  start_anim_if_needed();

  // Start non-blocking incremental backfill after frame 1 paints
  if (!s_backfill_timer) {
    s_backfill_timer = app_timer_register(BACKFILL_STEP_MS, backfill_cb, NULL);
  }

#if HL_HAS_TOUCH
  touch_service_subscribe(on_touch_event, NULL);
#endif
}

static void win_unload(Window *window) {
  (void)window;
#if HL_HAS_TOUCH
  touch_service_unsubscribe();
#endif
  if (s_backfill_timer) {
    app_timer_cancel(s_backfill_timer);
    s_backfill_timer = NULL;
  }
  if (s_anim_timer) {
    app_timer_cancel(s_anim_timer);
    s_anim_timer = NULL;
  }
  if (s_canvas) {
    layer_destroy(s_canvas);
    s_canvas = NULL;
  }
}

static void init(void) {
  hl_icons_init();
  hl_store_init(); // Instant (<10 ms) from 96-slot circular cache!
  hl_comm_init(on_config_updated);
  health_service_events_subscribe(on_health_event, NULL);
  app_worker_message_subscribe(on_worker_message);

  // Auto-launch background VitalGauge profiler when enabled (default ON)
  if (hl_config_get()->bg_worker_enabled && !app_worker_is_running()) {
    app_worker_launch();
  }

  s_win = window_create();
  window_set_click_config_provider(s_win, click_config_provider);
  window_set_window_handlers(s_win, (WindowHandlers){
    .load = win_load,
    .unload = win_unload,
  });
  window_stack_push(s_win, true);
  hl_comm_send_init_status();
}

static void deinit(void) {
  hl_store_save_cache();
  app_worker_message_unsubscribe();
  health_service_events_unsubscribe();
  hl_comm_deinit();
  hl_icons_deinit();
  if (s_win) {
    window_destroy(s_win);
    s_win = NULL;
  }
}

int main(void) {
  init();
  app_event_loop();
  deinit();
}
