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

#define SCR_W              PBL_DISPLAY_WIDTH
#define SCR_H              PBL_DISPLAY_HEIGHT
#define SAFE_X             PBL_IF_ROUND_ELSE(((SCR_W >= 240) ? 28 : 16), 4)
#define SAFE_TOP           PBL_IF_ROUND_ELSE(((SCR_W >= 240) ? 10 : 6), 0)
#define SAFE_BOT           PBL_IF_ROUND_ELSE(((SCR_W >= 240) ? 16 : 10), 2)
#define HEADER_H           ((SCR_H <= 180) ? 38 : ((SCR_H >= 245) ? 46 : 44))
#define FOOTER_H           22
#define ANIM_MS            33  // Locked 30 Hz Pebble LCD cadence; stops completely when idle
#define SWITCH_TICKS       10  // ~330ms 3-beat page switch
#define ZOOM_TICKS         7   // ~230ms crisp zoom/metric wipe
#define INERTIA_TICKS      8   // ~264ms smooth touch scrub ease-out
#define BACKFILL_STEP_MS   45  // Non-blocking 1-hour (then 1-day) backfill slice

#define GRAPH_CARD_X       SAFE_X
#define GRAPH_CARD_Y       (SAFE_TOP + HEADER_H + 4)
#define GRAPH_CARD_W       (SCR_W - SAFE_X * 2)
#define GRAPH_CARD_H       (SCR_H - GRAPH_CARD_Y - FOOTER_H - SAFE_BOT)

#define PLOT_X0            (GRAPH_CARD_X + 28)
#define PLOT_Y0            (GRAPH_CARD_Y + ((SCR_H <= 180) ? 12 : 18))
#define PLOT_X1            (GRAPH_CARD_X + GRAPH_CARD_W - 5)
#define PLOT_Y1            (GRAPH_CARD_Y + GRAPH_CARD_H - ((SCR_H <= 180) ? 18 : 22))
#define PLOT_W             (PLOT_X1 - PLOT_X0)
#define PLOT_H             (PLOT_Y1 - PLOT_Y0)

#define MAX_SERIES_PTS     112

typedef struct {
  time_t ts;
  uint8_t val;
  uint8_t wday;
  bool hrv;
  bool gap_before;
  bool is_extremum;
  int16_t tangent;
} HlSeriesPt;

typedef struct {
  bool valid;
  HlGraphType graph;
  uint8_t window_hrs;
  uint32_t store_rev;

  uint8_t y_min;
  uint8_t y_max;
  char yl_hi[8];
  char yl_mid[8];
  char yl_lo[8];

  HlSeriesPt pts[MAX_SERIES_PTS];
  uint16_t n;
} HlSeriesCache;

typedef struct {
  int16_t idx;
  int16_t x;
  int16_t y;
  uint8_t val;
  time_t ts;
  uint8_t wday;
  bool is_high;
  bool is_primary;
} HlOutlierView;

static Window *s_win = NULL;
static Layer *s_canvas = NULL;
static AppTimer *s_anim_timer = NULL;
static AppTimer *s_backfill_timer = NULL;
static HlSeriesCache s_series;

static HlPageType s_page = HL_PAGE_STRESS;
static HlGraphType s_weekly_metric = HL_GRAPH_STRESS;
static uint8_t s_window_hrs = HL_DEFAULT_WINDOW_HRS;
static int32_t s_scroll_offset_sec = 0; // Continuous 1:1 scroll offset in seconds (0 = LIVE)
static time_t s_last_steps_update = 0;

// Animation state
static uint8_t s_switch_tick = SWITCH_TICKS;
static uint8_t s_zoom_tick = ZOOM_TICKS;
static int16_t s_rail_y = 6;
static int16_t s_rail_start_y = 6;

// Touch horizontal scrub state (anchored to Touchdown for zero cumulative drift!)
#if HL_HAS_TOUCH
static bool s_touch_active = false;
static bool s_drag_dirty = false;
static int16_t s_touch_start_x = 0;
static int32_t s_touch_start_off_sec = 0;
static int16_t s_touch_last_x = 0;
static int32_t s_touch_prev_ms = 0;
static int32_t s_touch_vel_sec_s = 0;
static int32_t s_inertia_start = 0;
static int32_t s_inertia_target = 0;
static uint8_t s_inertia_tick = INERTIA_TICKS;
#endif

static bool is_graph_page(HlPageType p) {
  return p <= HL_PAGE_ACTIVITY;
}

static bool is_weekly_graph(void) {
  return s_window_hrs == HL_WINDOW_7D_HRS;
}

static int16_t ease_out_pct(int16_t t) {
  if (t <= 0) return 0;
  if (t >= 100) return 100;
  int32_t inv = 100 - t;
  return (int16_t)(100 - (inv * inv) / 100);
}

static int32_t max_scroll_sec(void) {
  if (is_weekly_graph()) return 0;
  int32_t m = (int32_t)(24 - (int16_t)s_window_hrs) * 3600;
  return (m > 0) ? m : 0;
}

static void clamp_scroll(void) {
  int32_t m = max_scroll_sec();
  if (s_scroll_offset_sec < 0) s_scroll_offset_sec = 0;
  if (s_scroll_offset_sec > m) s_scroll_offset_sec = m;
}

static int16_t rail_target_y(HlPageType p) {
  int16_t step = (HEADER_H <= 40) ? 6 : 7;
  return (int16_t)(SAFE_TOP + 5 + (int16_t)p * step);
}

static bool anim_active(void) {
  if (s_switch_tick < SWITCH_TICKS || s_zoom_tick < ZOOM_TICKS) return true;
#if HL_HAS_TOUCH
  if (s_inertia_tick < INERTIA_TICKS || s_drag_dirty) return true;
#endif
  return false;
}

static void anim_cb(void *context) {
  (void)context;
  s_anim_timer = NULL;

  bool need_draw = false;
  if (s_switch_tick < SWITCH_TICKS) {
    s_switch_tick++;
    int16_t p = ease_out_pct((int16_t)((s_switch_tick * 100) / SWITCH_TICKS));
    int16_t ty = rail_target_y(s_page);
    s_rail_y = (int16_t)(s_rail_start_y + ((int32_t)(ty - s_rail_start_y) * p) / 100);
    need_draw = true;
  }
  if (s_zoom_tick < ZOOM_TICKS) {
    s_zoom_tick++;
    need_draw = true;
  }

#if HL_HAS_TOUCH
  if (s_drag_dirty) {
    s_drag_dirty = false;
    need_draw = true;
  }
  if (s_inertia_tick < INERTIA_TICKS) {
    s_inertia_tick++;
    int16_t p = ease_out_pct((int16_t)((s_inertia_tick * 100) / INERTIA_TICKS));
    s_scroll_offset_sec = s_inertia_start +
                          (int32_t)(((int64_t)(s_inertia_target - s_inertia_start) * p) / 100);
    clamp_scroll();
    need_draw = true;
  }
#endif

  if (need_draw && s_canvas) layer_mark_dirty(s_canvas);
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

static void switch_page(HlPageType next) {
  s_rail_start_y = s_rail_y;
  s_page = next;
  s_switch_tick = 0;
  start_anim_if_needed();
  if (s_canvas) layer_mark_dirty(s_canvas);
}

static void cycle_zoom_or_metric(void) {
  if (is_graph_page(s_page)) {
    if (s_window_hrs <= 3) s_window_hrs = 6;
    else if (s_window_hrs <= 6) s_window_hrs = 12;
    else if (s_window_hrs <= 12) s_window_hrs = 24;
    else if (s_window_hrs <= 24) s_window_hrs = HL_WINDOW_7D_HRS;
    else s_window_hrs = 3;
    clamp_scroll();
    s_zoom_tick = 0;
    start_anim_if_needed();
    if (s_canvas) layer_mark_dirty(s_canvas);
  } else if (s_page == HL_PAGE_WEEKLY) {
    s_weekly_metric = (HlGraphType)((s_weekly_metric + 1) % HL_GRAPH_COUNT);
    s_zoom_tick = 0;
    start_anim_if_needed();
    if (s_canvas) layer_mark_dirty(s_canvas);
  }
}

static void on_up_click(ClickRecognizerRef ref, void *ctx) {
  (void)ref; (void)ctx;
  switch_page((HlPageType)((s_page + HL_PAGE_COUNT - 1) % HL_PAGE_COUNT));
}

static void on_down_click(ClickRecognizerRef ref, void *ctx) {
  (void)ref; (void)ctx;
  switch_page((HlPageType)((s_page + 1) % HL_PAGE_COUNT));
}

static void on_select_click(ClickRecognizerRef ref, void *ctx) {
  (void)ref; (void)ctx;
  cycle_zoom_or_metric();
}

static void on_scan_done(void) {
  s_series.valid = false;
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
  if (!is_graph_page(s_page) || is_weekly_graph()) return;

  switch (event->type) {
    case TouchEvent_Touchdown:
      s_touch_active = true;
      s_drag_dirty = false;
      s_touch_start_x = event->x;
      s_touch_start_off_sec = s_scroll_offset_sec;
      s_touch_last_x = event->x;
      s_touch_prev_ms = now_ms_small();
      s_touch_vel_sec_s = 0;
      s_inertia_tick = INERTIA_TICKS;
      break;

    case TouchEvent_PositionUpdate: {
      if (!s_touch_active) return;
      int32_t t = now_ms_small();
      int32_t dt = t - s_touch_prev_ms;
      int16_t step_dx = (int16_t)(event->x - s_touch_last_x);
      s_touch_last_x = event->x;
      s_touch_prev_ms = t;

      int32_t window_secs = (int32_t)s_window_hrs * 3600;
      int32_t total_dx = (int32_t)(event->x - s_touch_start_x);
      int32_t dsec_total = (int32_t)(((int64_t)total_dx * window_secs) / PLOT_W);
      int32_t new_off = hl_clamp32(s_touch_start_off_sec + dsec_total, 0, max_scroll_sec());

      if (dt > 0 && dt < 220) {
        int32_t dsec_step = (int32_t)(((int64_t)step_dx * window_secs) / PLOT_W);
        int32_t inst = (dsec_step * 1000) / dt;
        s_touch_vel_sec_s = (s_touch_vel_sec_s * 2 + inst * 3) / 5;
      }

      if (new_off != s_scroll_offset_sec) {
        s_scroll_offset_sec = new_off;
        s_drag_dirty = true;
        start_anim_if_needed();
      }
      break;
    }

    case TouchEvent_Liftoff: {
      if (!s_touch_active) return;
      s_touch_active = false;
      int32_t window_secs = (int32_t)s_window_hrs * 3600;
      int32_t min_vel = window_secs / 60;
      if (abs((int)s_touch_vel_sec_s) >= (int)min_vel) {
        int32_t glide = (s_touch_vel_sec_s * 180) / 1000;
        s_inertia_start = s_scroll_offset_sec;
        s_inertia_target = hl_clamp32(s_scroll_offset_sec + glide, 0, max_scroll_sec());
        if (s_inertia_target != s_inertia_start) {
          s_inertia_tick = 0;
          start_anim_if_needed();
        }
      }
      if (s_drag_dirty) {
        s_drag_dirty = false;
        if (s_canvas) layer_mark_dirty(s_canvas);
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

static void compute_24h_y_scale(const HlDataStore *st, HlGraphType graph,
                                uint8_t *out_min, uint8_t *out_max) {
  if (graph == HL_GRAPH_STRESS || graph == HL_GRAPH_ACTIVITY) {
    *out_min = 0;
    *out_max = 100;
    return;
  }
  uint8_t mn = 255, mx = 0;
  for (uint16_t i = 0; i < HL_BUCKET_COUNT; i++) {
    bool ok = false;
    uint8_t v = hl_get_bucket_value(st, HL_GRAPH_HR, i, &ok);
    if (!ok) continue;
    if (v < mn) mn = v;
    if (v > mx) mx = v;
  }
  if (mn > mx) { *out_min = 40; *out_max = 120; return; }
  uint8_t lo = (mn > 10) ? (uint8_t)(((mn - 8) / 10) * 10) : 40;
  uint8_t hi = (uint8_t)(((mx + 12) / 10) * 10);
  if (lo < 30) lo = 30;
  if (hi <= lo + 20) hi = (uint8_t)(lo + 30);
  if (hi > 220) hi = 220;
  *out_min = lo;
  *out_max = hi;
}

static void append_series_pt(time_t ts, uint8_t val, uint8_t wday, bool hrv,
                             bool gap_before, bool is_extremum) {
  if (s_series.n >= MAX_SERIES_PTS) return;
  HlSeriesPt *p = &s_series.pts[s_series.n++];
  p->ts = ts;
  p->val = val;
  p->wday = wday;
  p->hrv = hrv;
  p->gap_before = gap_before;
  p->is_extremum = is_extremum;
  p->tangent = 0;
}

static void compute_hermite_tangents(void) {
  for (uint16_t i = 0; i < s_series.n; i++) {
    bool has_prev = (i > 0) && !s_series.pts[i].gap_before;
    bool has_next = (i + 1 < s_series.n) && !s_series.pts[i + 1].gap_before;
    if (!has_prev || !has_next) {
      s_series.pts[i].tangent = 0;
      continue;
    }
    int32_t d0 = (int32_t)s_series.pts[i].val - (int32_t)s_series.pts[i - 1].val;
    int32_t d1 = (int32_t)s_series.pts[i + 1].val - (int32_t)s_series.pts[i].val;
    if (d0 * d1 <= 0) {
      s_series.pts[i].tangent = 0;
    } else {
      int32_t m = (d0 + d1) / 2;
      int32_t min_d = (abs((int)d0) < abs((int)d1)) ? abs((int)d0) : abs((int)d1);
      int32_t lim = 2 * min_d;
      m = hl_clamp32(m, -lim, lim);
      s_series.pts[i].tangent = (int16_t)((m * 3) / 4);
    }
  }
}

static uint8_t get_day_metric(const HlDayRecord *rec, HlGraphType graph, bool *out_valid) {
  switch (graph) {
    case HL_GRAPH_STRESS:
      if (out_valid) *out_valid = (rec->flags & HL_DAY_HAS_STRESS) != 0 && rec->avg_stress > 0;
      return rec->avg_stress;
    case HL_GRAPH_HR:
      if (out_valid) *out_valid = (rec->flags & HL_DAY_HAS_HR) != 0 && rec->avg_hr >= 40;
      return rec->avg_hr;
    case HL_GRAPH_ACTIVITY:
      if (out_valid) *out_valid = (rec->flags & HL_DAY_HAS_ACT) != 0;
      return rec->avg_activity;
    default:
      if (out_valid) *out_valid = false;
      return 0;
  }
}

static void ensure_series_cache(const HlDataStore *st, HlGraphType graph) {
  if (s_series.valid &&
      s_series.graph == graph &&
      s_series.window_hrs == s_window_hrs &&
      s_series.store_rev == st->revision) {
    return;
  }

  memset(&s_series, 0, sizeof(s_series));
  s_series.valid = true;
  s_series.graph = graph;
  s_series.window_hrs = s_window_hrs;
  s_series.store_rev = st->revision;

  if (s_window_hrs == HL_WINDOW_7D_HRS) {
    const HlWeekArchive *wk = hl_week_get();
    if (graph == HL_GRAPH_STRESS || graph == HL_GRAPH_ACTIVITY) {
      s_series.y_min = 0;
      s_series.y_max = 100;
    } else {
      uint8_t mn = 255, mx = 0;
      for (int d = 0; d < HL_WEEK_DAYS; d++) {
        bool ok = false;
        uint8_t v = get_day_metric(&wk->days[d], HL_GRAPH_HR, &ok);
        if (!ok) continue;
        if (v < mn) mn = v;
        if (v > mx) mx = v;
      }
      if (mn > mx) { s_series.y_min = 40; s_series.y_max = 120; }
      else {
        uint8_t lo = (mn > 10) ? (uint8_t)(((mn - 8) / 10) * 10) : 40;
        uint8_t hi = (uint8_t)(((mx + 12) / 10) * 10);
        if (lo < 30) lo = 30;
        if (hi <= lo + 20) hi = (uint8_t)(lo + 30);
        s_series.y_min = lo;
        s_series.y_max = hi;
      }
    }
    snprintf(s_series.yl_hi, sizeof(s_series.yl_hi), "%u", (unsigned)s_series.y_max);
    snprintf(s_series.yl_mid, sizeof(s_series.yl_mid), "%u", (unsigned)((s_series.y_max + s_series.y_min) / 2));
    snprintf(s_series.yl_lo, sizeof(s_series.yl_lo), "%u", (unsigned)s_series.y_min);

    bool pending_gap = true;
    for (int d = 0; d < HL_WEEK_DAYS; d++) {
      bool ok = false;
      uint8_t v = get_day_metric(&wk->days[d], graph, &ok);
      if (!ok) { pending_gap = true; continue; }
      append_series_pt((time_t)d, v, wk->days[d].wday, false, pending_gap, true);
      pending_gap = false;
    }
    compute_hermite_tangents();
    return;
  }

  // Sub-daily fixed-grid series (3h..24h)
  compute_24h_y_scale(st, graph, &s_series.y_min, &s_series.y_max);
  snprintf(s_series.yl_hi, sizeof(s_series.yl_hi), "%u", (unsigned)s_series.y_max);
  snprintf(s_series.yl_mid, sizeof(s_series.yl_mid), "%u", (unsigned)((s_series.y_max + s_series.y_min) / 2));
  snprintf(s_series.yl_lo, sizeof(s_series.yl_lo), "%u", (unsigned)s_series.y_min);

  time_t series_start = st->end_time - (time_t)HL_BUCKET_COUNT * HL_BUCKET_SECS;
  uint32_t base_epoch = (uint32_t)(series_start / HL_BUCKET_SECS);
  uint8_t step = (s_window_hrs <= 3) ? 1 :
                 (s_window_hrs <= 6) ? 2 :
                 (s_window_hrs <= 12) ? 3 : 4;

  bool pending_gap = true;
  uint16_t b = 0;
  while (b < HL_BUCKET_COUNT) {
    uint16_t b0 = b;
    uint32_t ep0 = base_epoch + b0;
    uint16_t rem = (uint16_t)(step - (ep0 % step));
    uint16_t b1 = (uint16_t)(b0 + rem);
    if (b1 > HL_BUCKET_COUNT) b1 = HL_BUCKET_COUNT;
    b = b1;

    uint32_t val_sum = 0, idx_sum = 0;
    uint8_t cnt = 0;
    int16_t min_i = -1, max_i = -1;
    uint8_t min_v = 255, max_v = 0;
    bool min_hrv = false, max_hrv = false, any_hrv = false;

    for (uint16_t i = b0; i < b1; i++) {
      bool ok = false;
      uint8_t v = hl_get_bucket_value(st, graph, i, &ok);
      if (!ok) continue;
      bool hrv = (graph == HL_GRAPH_STRESS) && ((st->flags[i] & HL_FLAG_HRV_VERIFIED) != 0);
      val_sum += v;
      idx_sum += i;
      cnt++;
      if (hrv) any_hrv = true;
      if (v < min_v) { min_v = v; min_i = (int16_t)i; min_hrv = hrv; }
      if (v > max_v) { max_v = v; max_i = (int16_t)i; max_hrv = hrv; }
    }
    if (cnt == 0) { pending_gap = true; continue; }

    if (cnt == 1) {
      append_series_pt(series_start + (time_t)min_i * HL_BUCKET_SECS, min_v, 0, min_hrv, pending_gap, true);
      pending_gap = false;
      continue;
    }

    uint8_t avg_v = (uint8_t)(val_sum / cnt);
    if ((max_v - min_v) >= 8 && min_i != max_i) {
      if (min_i < max_i) {
        append_series_pt(series_start + (time_t)min_i * HL_BUCKET_SECS, min_v, 0, min_hrv, pending_gap, true);
        append_series_pt(series_start + (time_t)max_i * HL_BUCKET_SECS, max_v, 0, max_hrv, false, true);
      } else {
        append_series_pt(series_start + (time_t)max_i * HL_BUCKET_SECS, max_v, 0, max_hrv, pending_gap, true);
        append_series_pt(series_start + (time_t)min_i * HL_BUCKET_SECS, min_v, 0, min_hrv, false, true);
      }
      pending_gap = false;
      continue;
    }

    int32_t hi_dev = (int32_t)max_v - (int32_t)avg_v;
    int32_t lo_dev = (int32_t)avg_v - (int32_t)min_v;
    if (hi_dev >= 3 && hi_dev >= lo_dev) {
      append_series_pt(series_start + (time_t)max_i * HL_BUCKET_SECS, max_v, 0, max_hrv, pending_gap, true);
    } else if (lo_dev >= 3) {
      append_series_pt(series_start + (time_t)min_i * HL_BUCKET_SECS, min_v, 0, min_hrv, pending_gap, true);
    } else {
      uint16_t avg_idx = (uint16_t)((idx_sum + cnt / 2) / cnt);
      append_series_pt(series_start + (time_t)avg_idx * HL_BUCKET_SECS, avg_v, 0, any_hrv, pending_gap, false);
    }
    pending_gap = false;
  }

  // Gentle [1,2,1]/4 smoothing ONLY on non-extremum interior points
  if (s_series.n >= 3) {
    uint8_t smoothed[MAX_SERIES_PTS];
    for (uint16_t i = 0; i < s_series.n; i++) smoothed[i] = s_series.pts[i].val;
    for (uint16_t i = 1; i + 1 < s_series.n; i++) {
      HlSeriesPt *cur = &s_series.pts[i];
      if (cur->is_extremum || cur->gap_before || s_series.pts[i + 1].gap_before) continue;
      uint8_t vl = s_series.pts[i - 1].val;
      uint8_t vr = s_series.pts[i + 1].val;
      if ((cur->val >= vl && cur->val >= vr) || (cur->val <= vl && cur->val <= vr)) {
        cur->is_extremum = true;
        continue;
      }
      smoothed[i] = (uint8_t)((vl + cur->val * 2 + vr + 2) / 4);
    }
    for (uint16_t i = 0; i < s_series.n; i++) s_series.pts[i].val = smoothed[i];
  }
  compute_hermite_tangents();
}

static int32_t map_ts_to_x(time_t ts, time_t view_start_ts, int32_t view_span_sec) {
  int32_t dt = (int32_t)(ts - view_start_ts);
  return (int32_t)PLOT_X0 + (int32_t)(((int64_t)dt * PLOT_W) / view_span_sec);
}

static int16_t map_val_to_y(uint8_t val, uint8_t y_min, uint8_t y_max) {
  int32_t y_range = (int32_t)(y_max - y_min);
  if (y_range < 1) y_range = 1;
  int32_t clamped = hl_clamp32(val, y_min, y_max);
  return (int16_t)(PLOT_Y1 - ((clamped - y_min) * PLOT_H) / y_range);
}

static void draw_clipped_seg(GContext *ctx, int32_t x0, int32_t y0,
                             int32_t x1, int32_t y1, int32_t clip_l, int32_t clip_r) {
  if (x0 == x1) {
    if (x0 >= clip_l && x0 <= clip_r) {
      graphics_draw_line(ctx, GPoint((int16_t)x0, (int16_t)y0), GPoint((int16_t)x1, (int16_t)y1));
    }
    return;
  }
  if (x0 > x1) {
    int32_t tx = x0; x0 = x1; x1 = tx;
    int32_t ty = y0; y0 = y1; y1 = ty;
  }
  if (x1 < clip_l || x0 > clip_r) return;
  int32_t dx = x1 - x0;
  int32_t dy = y1 - y0;
  if (x0 < clip_l) {
    y0 = y0 + (dy * (clip_l - x0)) / dx;
    x0 = clip_l;
  }
  if (x1 > clip_r) {
    y1 = y0 + (dy * (clip_r - x0)) / (x1 - x0);
    x1 = clip_r;
  }
  graphics_draw_line(ctx, GPoint((int16_t)x0, (int16_t)y0), GPoint((int16_t)x1, (int16_t)y1));
}

static void raster_clipped_col(int16_t *col_y, int32_t x0, int32_t y0,
                               int32_t x1, int32_t y1, int32_t clip_l, int32_t clip_r) {
  if (x0 == x1) {
    if (x0 >= clip_l && x0 <= clip_r) {
      int32_t ci = x0 - PLOT_X0;
      if (ci >= 0 && ci <= PLOT_W) {
        int16_t top = (int16_t)((y0 < y1) ? y0 : y1);
        if (col_y[ci] < 0 || top < col_y[ci]) col_y[ci] = top;
      }
    }
    return;
  }
  if (x0 > x1) {
    int32_t tx = x0; x0 = x1; x1 = tx;
    int32_t ty = y0; y0 = y1; y1 = ty;
  }
  if (x1 < clip_l || x0 > clip_r) return;
  int32_t dx = x1 - x0;
  int32_t dy = y1 - y0;
  int32_t sx = (x0 < clip_l) ? clip_l : x0;
  int32_t ex = (x1 > clip_r) ? clip_r : x1;
  for (int32_t x = sx; x <= ex; x++) {
    int32_t ci = x - PLOT_X0;
    if (ci < 0 || ci > PLOT_W) continue;
    int16_t y = (int16_t)(y0 + (dy * (x - x0)) / dx);
    if (col_y[ci] < 0 || y < col_y[ci]) col_y[ci] = y;
  }
}

static void fill_curve_area_30pct(GContext *ctx, const int16_t *col_y,
                                  int32_t wipe_x, GColor tint) {
#ifdef PBL_COLOR
  GBitmap *fb = graphics_capture_frame_buffer(ctx);
  if (!fb) return;

  GRect fb_b = gbitmap_get_bounds(fb);
  uint8_t *fb_data = gbitmap_get_data(fb);
  uint16_t stride = gbitmap_get_bytes_per_row(fb);
  const uint8_t c_tint = tint.argb;

  int32_t max_x = (wipe_x < PLOT_X1) ? wipe_x : PLOT_X1;
  if (max_x >= fb_b.size.w) max_x = fb_b.size.w - 1;
  int32_t min_x = (PLOT_X0 < 0) ? 0 : PLOT_X0;
  int32_t bot_y = (PLOT_Y1 < fb_b.size.h) ? PLOT_Y1 : (fb_b.size.h - 1);

  for (int32_t x = min_x; x <= max_x; x++) {
    int16_t ty = col_y[x - PLOT_X0];
    if (ty < 0) continue;
    int32_t y_start = (ty < PLOT_Y0) ? PLOT_Y0 : ty;
    if (y_start > bot_y) continue;
    for (int32_t y = y_start; y <= bot_y; y++) {
      if (((x + y) & 1) == 0) fb_data[y * stride + x] = c_tint;
    }
  }
  graphics_release_frame_buffer(ctx, fb);
#else
  (void)tint;
  int32_t max_x = (wipe_x < PLOT_X1) ? wipe_x : PLOT_X1;
  int32_t min_x = (PLOT_X0 < 0) ? 0 : PLOT_X0;
  graphics_context_set_stroke_color(ctx, GColorBlack);
  for (int32_t x = min_x; x <= max_x; x += 3) {
    int16_t ty = col_y[x - PLOT_X0];
    if (ty < 0) continue;
    int32_t y_start = (ty < PLOT_Y0) ? PLOT_Y0 : ty;
    if (y_start > PLOT_Y1) continue;
    for (int32_t y = y_start; y <= PLOT_Y1; y += 3) {
      graphics_draw_pixel(ctx, GPoint((int16_t)x, (int16_t)y));
    }
  }
#endif
}

static uint8_t find_visible_series_outliers(time_t view_start_ts, time_t view_end_ts,
                                            int32_t view_span_sec, int32_t wipe_x,
                                            bool weekly_mode,
                                            HlOutlierView *out_pts, uint8_t max_pts) {
  int32_t vis_right = (wipe_x < (PLOT_X1 - (weekly_mode ? 0 : 2))) ? wipe_x : (PLOT_X1 - (weekly_mode ? 0 : 2));
  int32_t vis_left = PLOT_X0 + (weekly_mode ? 0 : 2);
  if (vis_right < vis_left) return 0;

  uint32_t sum = 0;
  uint16_t cnt = 0;
  uint8_t global_max = 0, global_min = 255;
  int16_t best_hi = -1, best_lo = -1;
  uint8_t best_hi_v = 0, best_lo_v = 255;

  for (uint16_t i = 0; i < s_series.n; i++) {
    const HlSeriesPt *p = &s_series.pts[i];
    if (p->ts < view_start_ts || p->ts > view_end_ts) continue;
    int32_t x = map_ts_to_x(p->ts, view_start_ts, view_span_sec);
    if (x < vis_left || x > vis_right) continue;

    sum += p->val;
    cnt++;
    if (p->val > global_max) global_max = p->val;
    if (p->val < global_min) global_min = p->val;

    bool has_prev = (i > 0) && !p->gap_before;
    bool has_next = (i + 1 < s_series.n) && !s_series.pts[i + 1].gap_before;
    uint8_t vl = has_prev ? s_series.pts[i - 1].val : p->val;
    uint8_t vr = has_next ? s_series.pts[i + 1].val : p->val;

    bool is_local_max = (!has_prev || p->val >= vl) && (!has_next || p->val >= vr) &&
                        (!(has_prev && has_next) || p->val > vl || p->val > vr);
    bool is_local_min = (!has_prev || p->val <= vl) && (!has_next || p->val <= vr) &&
                        (!(has_prev && has_next) || p->val < vl || p->val < vr);

    if (is_local_max && (best_hi < 0 || p->val > best_hi_v)) { best_hi = (int16_t)i; best_hi_v = p->val; }
    if (is_local_min && (best_lo < 0 || p->val < best_lo_v)) { best_lo = (int16_t)i; best_lo_v = p->val; }
  }
  if (cnt == 0) return 0;

  uint8_t out_n = 0;
  uint8_t min_span = (s_series.graph == HL_GRAPH_HR) ? 3 : 4;
  if (cnt == 1) {
    int16_t pick = (best_hi >= 0) ? best_hi : best_lo;
    if (pick < 0) return 0;
    const HlSeriesPt *p = &s_series.pts[pick];
    out_pts[out_n++] = (HlOutlierView){
      .idx = pick,
      .x = (int16_t)map_ts_to_x(p->ts, view_start_ts, view_span_sec),
      .y = map_val_to_y(p->val, s_series.y_min, s_series.y_max),
      .val = p->val, .ts = p->ts, .wday = p->wday,
      .is_high = true, .is_primary = true,
    };
    return out_n;
  }

  if (best_hi >= 0 && out_n < max_pts) {
    const HlSeriesPt *p = &s_series.pts[best_hi];
    out_pts[out_n++] = (HlOutlierView){
      .idx = best_hi,
      .x = (int16_t)map_ts_to_x(p->ts, view_start_ts, view_span_sec),
      .y = map_val_to_y(p->val, s_series.y_min, s_series.y_max),
      .val = p->val, .ts = p->ts, .wday = p->wday,
      .is_high = true, .is_primary = true,
    };
  }
  if (best_lo >= 0 && best_lo != best_hi && (global_max - global_min) >= min_span && out_n < max_pts) {
    const HlSeriesPt *p = &s_series.pts[best_lo];
    out_pts[out_n++] = (HlOutlierView){
      .idx = best_lo,
      .x = (int16_t)map_ts_to_x(p->ts, view_start_ts, view_span_sec),
      .y = map_val_to_y(p->val, s_series.y_min, s_series.y_max),
      .val = p->val, .ts = p->ts, .wday = p->wday,
      .is_high = false, .is_primary = true,
    };
  }
  if (weekly_mode || out_n >= max_pts || (global_max - global_min) < min_span) return out_n;

  int32_t min_sep_sec = (view_span_sec * 22) / 100;
  int32_t mean = (int32_t)(sum / cnt);
  int32_t spread = (int32_t)(global_max - global_min);
  int32_t hi_thresh = mean + spread / 3;
  int32_t lo_thresh = mean - spread / 3;
  int16_t sec_hi = -1, sec_lo = -1;
  uint8_t sec_hi_v = 0, sec_lo_v = 255;

  for (uint16_t i = 0; i < s_series.n; i++) {
    const HlSeriesPt *p = &s_series.pts[i];
    if (p->ts < view_start_ts || p->ts > view_end_ts) continue;
    int32_t x = map_ts_to_x(p->ts, view_start_ts, view_span_sec);
    if (x < vis_left || x > vis_right) continue;

    bool has_prev = (i > 0) && !p->gap_before;
    bool has_next = (i + 1 < s_series.n) && !s_series.pts[i + 1].gap_before;
    uint8_t vl = has_prev ? s_series.pts[i - 1].val : p->val;
    uint8_t vr = has_next ? s_series.pts[i + 1].val : p->val;

    bool far_hi = (best_hi < 0) || (labs((long)(p->ts - s_series.pts[best_hi].ts)) >= min_sep_sec);
    bool far_lo = (best_lo < 0) || (labs((long)(p->ts - s_series.pts[best_lo].ts)) >= min_sep_sec);

    if (far_hi && far_lo && (!has_prev || p->val >= vl) && (!has_next || p->val >= vr) &&
        (!(has_prev && has_next) || p->val > vl || p->val > vr) &&
        (int32_t)p->val >= hi_thresh && p->val > sec_hi_v) {
      sec_hi_v = p->val; sec_hi = (int16_t)i;
    }
    if (far_hi && far_lo && (!has_prev || p->val <= vl) && (!has_next || p->val <= vr) &&
        (!(has_prev && has_next) || p->val < vl || p->val < vr) &&
        (int32_t)p->val <= lo_thresh && p->val < sec_lo_v) {
      sec_lo_v = p->val; sec_lo = (int16_t)i;
    }
  }

  if (out_n < max_pts && sec_hi >= 0) {
    const HlSeriesPt *p = &s_series.pts[sec_hi];
    out_pts[out_n++] = (HlOutlierView){
      .idx = sec_hi,
      .x = (int16_t)map_ts_to_x(p->ts, view_start_ts, view_span_sec),
      .y = map_val_to_y(p->val, s_series.y_min, s_series.y_max),
      .val = p->val, .ts = p->ts, .wday = p->wday,
      .is_high = true, .is_primary = false,
    };
  }
  if (out_n < max_pts && sec_lo >= 0 &&
      (sec_hi < 0 || labs((long)(s_series.pts[sec_lo].ts - s_series.pts[sec_hi].ts)) >= min_sep_sec)) {
    const HlSeriesPt *p = &s_series.pts[sec_lo];
    out_pts[out_n++] = (HlOutlierView){
      .idx = sec_lo,
      .x = (int16_t)map_ts_to_x(p->ts, view_start_ts, view_span_sec),
      .y = map_val_to_y(p->val, s_series.y_min, s_series.y_max),
      .val = p->val, .ts = p->ts, .wday = p->wday,
      .is_high = false, .is_primary = false,
    };
  }
  return out_n;
}

static void draw_header(GContext *ctx, const HlDataStore *st, const HlSummaryStats *sm,
                        GColor ink, GColor accent) {
  int16_t hx_pad = PBL_IF_ROUND_ELSE(((SCR_W >= 240) ? 38 : 26), 0);
  int16_t hdr_h = (int16_t)(SAFE_TOP + HEADER_H);
  graphics_context_set_fill_color(ctx, accent);
  graphics_fill_rect(ctx, GRect(0, 0, SCR_W, hdr_h), 0, GCornerNone);
  graphics_context_set_fill_color(ctx, ink);
  graphics_fill_rect(ctx, GRect(0, hdr_h - 2, SCR_W, 2), 0, GCornerNone);

#ifndef PBL_ROUND
  // Compact 5-page dot indicator strictly inside header left edge
  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_fill_rect(ctx, GRect(2, s_rail_y - 3, 3, 6), 1, GCornersAll);
  for (uint8_t i = 0; i < HL_PAGE_COUNT; i++) {
    if (i != s_page) {
      graphics_fill_circle(ctx, GPoint(3, rail_target_y((HlPageType)i)), 1);
    }
  }
#endif

  // Animated header icon (dot anticipation -> spring overshoot -> settle -> micro-pop)
  int16_t icon_base = (SCR_H <= 180) ? 10 : 13;
  int16_t icon_r = icon_base;
  uint8_t micro_pct = 100;
  if (s_switch_tick < SWITCH_TICKS) {
    uint8_t t = (uint8_t)((s_switch_tick * 100) / SWITCH_TICKS);
    if (t < 22) { icon_r = 3; micro_pct = 0; }
    else if (t < 58) {
      int16_t p = (int16_t)(((t - 22) * 100) / 36);
      icon_r = (int16_t)(4 + ((icon_base + 2 - 4) * p) / 100);
      micro_pct = 0;
    } else {
      int16_t p = (int16_t)(((t - 58) * 100) / 42);
      icon_r = (int16_t)(icon_base + 2 - (2 * ease_out_pct(p)) / 100);
      micro_pct = (uint8_t)hl_clamp32(((int32_t)t - 52) * 2, 0, 100);
    }
  }
  int16_t icon_x = (int16_t)(hx_pad + ((SCR_W <= 150) ? 19 : 24));
  int16_t icon_y = (int16_t)(SAFE_TOP + HEADER_H / 2 - 1);
  hl_draw_page_icon(ctx, s_page, icon_x, icon_y, icon_r, ink, GColorWhite, accent,
                    micro_pct, st->live_stress);

  const char *title = "STRESS";
  char sub[32], val_str[12], d_buf[12];
  const char *unit = "LVL";

  if (s_page == HL_PAGE_STRESS) {
    title = "STRESS";
    unit = is_weekly_graph() ? "WK" : "LVL";
    if (is_weekly_graph() && sm->wk_avg_stress > 0) {
      snprintf(val_str, sizeof(val_str), "%u", (unsigned)sm->wk_avg_stress);
      hl_format_delta(sm->stress_delta_pct, true, d_buf, sizeof(d_buf));
      snprintf(sub, sizeof(sub), "%s", d_buf[0] ? d_buf : "7d Average");
    } else if (st->has_any_stress && st->live_stress > 0) {
      snprintf(val_str, sizeof(val_str), "%u", (unsigned)st->live_stress);
      hl_format_delta(sm->stress_delta_pct, true, d_buf, sizeof(d_buf));
      if (d_buf[0]) snprintf(sub, sizeof(sub), "%s", d_buf);
      else snprintf(sub, sizeof(sub), "%s · %s", hl_stress_label(st->live_stress),
                    st->live_stress_verified ? "HRV" : "Est");
    } else {
      snprintf(val_str, sizeof(val_str), "--");
      snprintf(sub, sizeof(sub), "Rest %u", (unsigned)st->effective_resting_hr);
    }
  } else if (s_page == HL_PAGE_HEART) {
    title = "HEART";
    unit = is_weekly_graph() ? "WK" : "BPM";
    if (is_weekly_graph() && sm->wk_avg_hr >= 40) {
      snprintf(val_str, sizeof(val_str), "%u", (unsigned)sm->wk_avg_hr);
      hl_format_delta(sm->hr_delta_pct, true, d_buf, sizeof(d_buf));
      snprintf(sub, sizeof(sub), "%s", d_buf[0] ? d_buf : "7d Average");
    } else {
      if (st->live_hr >= 40) snprintf(val_str, sizeof(val_str), "%u", (unsigned)st->live_hr);
      else snprintf(val_str, sizeof(val_str), "--");
      hl_format_delta(sm->hr_delta_pct, true, d_buf, sizeof(d_buf));
      if (d_buf[0]) snprintf(sub, sizeof(sub), "R%u · %s", (unsigned)st->effective_resting_hr, d_buf);
      else snprintf(sub, sizeof(sub), "Rest %u", (unsigned)st->effective_resting_hr);
    }
  } else if (s_page == HL_PAGE_ACTIVITY) {
    title = "ACTIVITY";
    unit = is_weekly_graph() ? "WK" : "ACT";
    if (is_weekly_graph() && sm->wk_act_days > 0) {
      snprintf(val_str, sizeof(val_str), "%u", (unsigned)sm->wk_avg_activity);
      if (sm->wk_avg_steps >= 1000) {
        snprintf(sub, sizeof(sub), "%lu.%luk/d",
                 (unsigned long)(sm->wk_avg_steps / 1000),
                 (unsigned long)((sm->wk_avg_steps % 1000) / 100));
      } else {
        snprintf(sub, sizeof(sub), "%lu stp/d", (unsigned long)sm->wk_avg_steps);
      }
    } else {
      if (st->has_any_activity) snprintf(val_str, sizeof(val_str), "%u", (unsigned)st->live_activity);
      else snprintf(val_str, sizeof(val_str), "--");
      hl_format_delta(sm->steps_delta_pct, true, d_buf, sizeof(d_buf));
      if (d_buf[0] && st->today_steps >= 1000) {
        snprintf(sub, sizeof(sub), "%lu.%luk · %s",
                 (unsigned long)(st->today_steps / 1000),
                 (unsigned long)((st->today_steps % 1000) / 100), d_buf);
      } else if (d_buf[0]) {
        snprintf(sub, sizeof(sub), "%s", d_buf);
      } else {
        snprintf(sub, sizeof(sub), "%lu steps", (unsigned long)st->today_steps);
      }
    }
  } else if (s_page == HL_PAGE_DAILY) {
    title = "DAILY";
    unit = "AVG";
    if (sm->has_today_stress && sm->today_avg_stress > 0) {
      snprintf(val_str, sizeof(val_str), "%u", (unsigned)sm->today_avg_stress);
    } else {
      snprintf(val_str, sizeof(val_str), "--");
    }
    hl_format_delta(sm->stress_delta_pct, true, d_buf, sizeof(d_buf));
    if (d_buf[0]) snprintf(sub, sizeof(sub), "Today · %s", d_buf);
    else snprintf(sub, sizeof(sub), "Today Summary");
  } else {
    title = "WEEKLY";
    unit = "WK";
    if (s_weekly_metric == HL_GRAPH_STRESS) {
      if (sm->wk_avg_stress > 0) snprintf(val_str, sizeof(val_str), "%u", (unsigned)sm->wk_avg_stress);
      else snprintf(val_str, sizeof(val_str), "--");
      snprintf(sub, sizeof(sub), "7d · Stress");
    } else if (s_weekly_metric == HL_GRAPH_HR) {
      if (sm->wk_avg_hr >= 40) snprintf(val_str, sizeof(val_str), "%u", (unsigned)sm->wk_avg_hr);
      else snprintf(val_str, sizeof(val_str), "--");
      snprintf(sub, sizeof(sub), "7d · Heart");
    } else {
      if (sm->wk_act_days > 0) snprintf(val_str, sizeof(val_str), "%u", (unsigned)sm->wk_avg_activity);
      else snprintf(val_str, sizeof(val_str), "--");
      snprintf(sub, sizeof(sub), "7d · Activity");
    }
  }

  int16_t pill_w = (SCR_W <= 150) ? 44 : 56;
  int16_t pill_x = (int16_t)(SCR_W - hx_pad - pill_w - 4);
  int16_t txt_x = (int16_t)(icon_x + icon_base + 7);
  int16_t txt_w = (int16_t)(pill_x - txt_x - 2);
  if (txt_w < 30) txt_w = 30;
  graphics_context_set_text_color(ctx, GColorWhite);
  graphics_draw_text(ctx, title, fonts_get_system_font(SCR_W <= 150 ? FONT_KEY_GOTHIC_14_BOLD : FONT_KEY_GOTHIC_18_BOLD),
                     GRect(txt_x, SAFE_TOP + 2, txt_w, 20),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
  graphics_context_set_text_color(ctx, (s_page == HL_PAGE_STRESS)
                                           ? GColorWhite
                                           : HL_PARCH_SOLID);
  graphics_draw_text(ctx, sub, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(txt_x, SAFE_TOP + HEADER_H - 22, txt_w, 18),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

  int16_t pill_h = (HEADER_H <= 40) ? 30 : 34;
  GRect pill = GRect(pill_x, SAFE_TOP + (HEADER_H - pill_h) / 2 - 1, pill_w, pill_h);
  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_fill_rect(ctx, pill, 5, GCornersAll);
  graphics_context_set_stroke_color(ctx, ink);
  graphics_context_set_stroke_width(ctx, 2);
  graphics_draw_round_rect(ctx, pill, 5);

  graphics_context_set_text_color(ctx, ink);
  graphics_draw_text(ctx, val_str, fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                     GRect(pill.origin.x, pill.origin.y - 2, pill.size.w, 20),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
  graphics_context_set_text_color(ctx, accent);
  graphics_draw_text(ctx, unit, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(pill.origin.x, pill.origin.y + pill_h - 17, pill.size.w, 16),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
}

static void draw_graph_card(GContext *ctx, const HlDataStore *st, const HlSummaryStats *sm,
                            GColor ink, GColor accent) {
  HlGraphType graph = (HlGraphType)s_page;
  ensure_series_cache(st, graph);

  GRect card = GRect(GRAPH_CARD_X, GRAPH_CARD_Y, GRAPH_CARD_W, GRAPH_CARD_H);
  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_fill_rect(ctx, card, 6, GCornersAll);
  graphics_context_set_stroke_color(ctx, ink);
  graphics_context_set_stroke_width(ctx, 2);
  graphics_draw_round_rect(ctx, card, 6);

  bool weekly = is_weekly_graph();
  int32_t view_span_sec = weekly ? (HL_WEEK_DAYS - 1) : ((int32_t)s_window_hrs * 3600);
  time_t view_end_ts = weekly ? (HL_WEEK_DAYS - 1) : (st->end_time - s_scroll_offset_sec);
  time_t view_start_ts = weekly ? 0 : (view_end_ts - view_span_sec);

  bool has_visible = false;
  for (uint16_t i = 0; i < s_series.n; i++) {
    time_t ts = s_series.pts[i].ts;
    if (ts >= view_start_ts && ts <= view_end_ts) { has_visible = true; break; }
  }

  int16_t reveal_pct = 100;
  if (s_switch_tick < SWITCH_TICKS) {
    uint8_t t = (uint8_t)((s_switch_tick * 100) / SWITCH_TICKS);
    reveal_pct = (t < 15) ? 0 : ease_out_pct((int16_t)(((t - 15) * 100) / 60));
  } else if (s_zoom_tick < ZOOM_TICKS) {
    reveal_pct = ease_out_pct((int16_t)((s_zoom_tick * 100) / ZOOM_TICKS));
  }
  int32_t wipe_x = (int32_t)(PLOT_X0 + (PLOT_W * reveal_pct) / 100);
  int32_t y_range = (int32_t)(s_series.y_max - s_series.y_min);
  if (y_range < 1) y_range = 1;

  // 1) 30% tinted area fill under curve
  if (has_visible) {
    int16_t col_y[PLOT_W + 1];
    for (int16_t c = 0; c <= PLOT_W; c++) col_y[c] = -1;

    for (uint16_t i = 0; i < s_series.n; i++) {
      const HlSeriesPt *p1 = &s_series.pts[i];
      if (i == 0 || p1->gap_before) continue;
      const HlSeriesPt *p0 = &s_series.pts[i - 1];
      if (p1->ts < view_start_ts || p0->ts > view_end_ts) continue;

      int32_t x0 = map_ts_to_x(p0->ts, view_start_ts, view_span_sec);
      int32_t y0 = map_val_to_y(p0->val, s_series.y_min, s_series.y_max);
      int32_t x1 = map_ts_to_x(p1->ts, view_start_ts, view_span_sec);
      int32_t y1 = map_val_to_y(p1->val, s_series.y_min, s_series.y_max);

      int32_t m0_px = -((int32_t)p0->tangent * PLOT_H) / y_range;
      int32_t m1_px = -((int32_t)p1->tangent * PLOT_H) / y_range;
      int32_t ymin_px = (y0 < y1) ? y0 : y1;
      int32_t ymax_px = (y0 > y1) ? y0 : y1;
      int32_t y13 = hl_clamp32((20 * y0 + 7 * y1 + 4 * m0_px - 2 * m1_px + 13) / 27, ymin_px, ymax_px);
      int32_t y23 = hl_clamp32((7 * y0 + 20 * y1 + 2 * m0_px - 4 * m1_px + 13) / 27, ymin_px, ymax_px);
      int32_t x13 = x0 + (x1 - x0) / 3;
      int32_t x23 = x0 + (2 * (x1 - x0)) / 3;

      raster_clipped_col(col_y, x0, y0, x13, y13, PLOT_X0, wipe_x);
      raster_clipped_col(col_y, x13, y13, x23, y23, PLOT_X0, wipe_x);
      raster_clipped_col(col_y, x23, y23, x1, y1, PLOT_X0, wipe_x);
    }
    fill_curve_area_30pct(ctx, col_y, wipe_x, hl_graph_fill_tint(graph));
  }

  // Y-axis tick labels
  graphics_context_set_text_color(ctx, HL_GRAY_DARK);
  graphics_draw_text(ctx, s_series.yl_hi, fonts_get_system_font(FONT_KEY_GOTHIC_14),
                     GRect(GRAPH_CARD_X + 2, PLOT_Y0 - 9, 23, 16),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentRight, NULL);
  graphics_draw_text(ctx, s_series.yl_mid, fonts_get_system_font(FONT_KEY_GOTHIC_14),
                     GRect(GRAPH_CARD_X + 2, (PLOT_Y0 + PLOT_Y1) / 2 - 9, 23, 16),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentRight, NULL);
  graphics_draw_text(ctx, s_series.yl_lo, fonts_get_system_font(FONT_KEY_GOTHIC_14),
                     GRect(GRAPH_CARD_X + 2, PLOT_Y1 - 9, 23, 16),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentRight, NULL);

  // Dotted horizontal gridlines
  graphics_context_set_fill_color(ctx, HL_GRAY_LIGHT);
  int16_t ys[3] = { PLOT_Y0, (int16_t)((PLOT_Y0 + PLOT_Y1) / 2), PLOT_Y1 };
  for (int k = 0; k < 3; k++) {
    for (int16_t x = PLOT_X0; x <= PLOT_X1; x += 6) {
      graphics_fill_rect(ctx, GRect(x, ys[k], 2, 1), 0, GCornerNone);
    }
  }

  // X-axis labels (7 weekday initials in 7d mode; start/mid/Now in 3h..24h mode)
  int16_t xl_y = (int16_t)(PLOT_Y1 + 2);
  if (weekly) {
    const HlWeekArchive *wk = hl_week_get();
    for (int d = 0; d < HL_WEEK_DAYS; d++) {
      int32_t dx = map_ts_to_x((time_t)d, 0, HL_WEEK_DAYS - 1);
      bool is_today = (d == HL_WEEK_DAYS - 1);
      const char *lbl = is_today ? "Td" : hl_wday_letter(wk->days[d].wday);
      graphics_context_set_text_color(ctx, is_today ? ink : HL_GRAY_DARK);
      GRect dbox = is_today ? GRect(PLOT_X1 - 24, xl_y, 24, 16)
                            : GRect((int16_t)(dx - 10), xl_y, 20, 16);
      graphics_draw_text(ctx, lbl,
                         fonts_get_system_font(is_today ? FONT_KEY_GOTHIC_14_BOLD : FONT_KEY_GOTHIC_14),
                         dbox,
                         GTextOverflowModeTrailingEllipsis,
                         is_today ? GTextAlignmentRight : GTextAlignmentCenter, NULL);
    }
  } else {
    char xl_l[10], xl_m[10], xl_r[10];
    hl_format_axis_time(view_start_ts, false, xl_l, sizeof(xl_l));
    hl_format_axis_time(view_start_ts + view_span_sec / 2, false, xl_m, sizeof(xl_m));
    hl_format_axis_time(view_end_ts, (s_scroll_offset_sec < 60), xl_r, sizeof(xl_r));

    graphics_context_set_text_color(ctx, HL_GRAY_DARK);
    graphics_draw_text(ctx, xl_l, fonts_get_system_font(FONT_KEY_GOTHIC_14),
                       GRect(PLOT_X0 - 4, xl_y, 44, 16),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
    graphics_draw_text(ctx, xl_m, fonts_get_system_font(FONT_KEY_GOTHIC_14),
                       GRect((PLOT_X0 + PLOT_X1) / 2 - 22, xl_y, 44, 16),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    graphics_draw_text(ctx, xl_r, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(PLOT_X1 - 38, xl_y, 42, 16),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentRight, NULL);
  }

  if (!has_visible) {
    int16_t empty_cy = (int16_t)((PLOT_Y0 + PLOT_Y1) / 2);
    hl_draw_empty_doodle(ctx, (PLOT_X0 + PLOT_X1) / 2, empty_cy - 10, accent);
    graphics_context_set_text_color(ctx, ink);
    graphics_draw_text(ctx, weekly ? "Building 7d baseline" : "Waiting for vitals",
                       fonts_get_system_font(SCR_W <= 150 ? FONT_KEY_GOTHIC_14_BOLD : FONT_KEY_GOTHIC_18_BOLD),
                       GRect(GRAPH_CARD_X + 6, empty_cy + 10, GRAPH_CARD_W - 12, 22),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    graphics_context_set_text_color(ctx, HL_GRAY_DARK);
    graphics_draw_text(ctx, "Hold SELECT: HRV Scan",
                       fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(GRAPH_CARD_X + 6, empty_cy + 32, GRAPH_CARD_W - 12, 18),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    return;
  }

  // Weekly average baseline dashed line (falls back to resting HR / calm 30 while calibrating)
  uint8_t base_v = 0;
  bool is_wk_line = false;
  if (graph == HL_GRAPH_STRESS && sm->wk_avg_stress > 0) {
    base_v = sm->wk_avg_stress; is_wk_line = true;
  } else if (graph == HL_GRAPH_HR && sm->wk_avg_hr >= 40) {
    base_v = sm->wk_avg_hr; is_wk_line = true;
  } else if (graph == HL_GRAPH_ACTIVITY && sm->wk_act_days > 0) {
    base_v = sm->wk_avg_activity; is_wk_line = true;
  } else if (graph == HL_GRAPH_HR) {
    base_v = st->effective_resting_hr;
  } else if (graph == HL_GRAPH_STRESS) {
    base_v = 30;
  }
  if (base_v > s_series.y_min && base_v < s_series.y_max) {
    int16_t by = map_val_to_y(base_v, s_series.y_min, s_series.y_max);
    graphics_context_set_fill_color(ctx, accent);
    for (int16_t x = PLOT_X0; x <= PLOT_X1; x += 8) {
      graphics_fill_rect(ctx, GRect(x, by, 3, 1), 0, GCornerNone);
    }
  }

  // Smooth Monotone Cubic Hermite Spline
  graphics_context_set_antialiased(ctx, true);
  graphics_context_set_stroke_color(ctx, accent);
  graphics_context_set_stroke_width(ctx, 2);
  graphics_context_set_fill_color(ctx, accent);

  for (uint16_t i = 0; i < s_series.n; i++) {
    const HlSeriesPt *p1 = &s_series.pts[i];
    bool has_prev = (i > 0) && !p1->gap_before;
    bool has_next = (i + 1 < s_series.n) && !s_series.pts[i + 1].gap_before;
    if (!has_prev) {
      if (!has_next && p1->ts >= view_start_ts && p1->ts <= view_end_ts) {
        int32_t x = map_ts_to_x(p1->ts, view_start_ts, view_span_sec);
        if (x >= PLOT_X0 && x <= wipe_x) {
          graphics_fill_circle(ctx, GPoint((int16_t)x, map_val_to_y(p1->val, s_series.y_min, s_series.y_max)), 2);
        }
      }
      continue;
    }

    const HlSeriesPt *p0 = &s_series.pts[i - 1];
    if (p1->ts < view_start_ts || p0->ts > view_end_ts) continue;

    int32_t x0 = map_ts_to_x(p0->ts, view_start_ts, view_span_sec);
    int32_t y0 = map_val_to_y(p0->val, s_series.y_min, s_series.y_max);
    int32_t x1 = map_ts_to_x(p1->ts, view_start_ts, view_span_sec);
    int32_t y1 = map_val_to_y(p1->val, s_series.y_min, s_series.y_max);

    int32_t m0_px = -((int32_t)p0->tangent * PLOT_H) / y_range;
    int32_t m1_px = -((int32_t)p1->tangent * PLOT_H) / y_range;
    int32_t ymin_px = (y0 < y1) ? y0 : y1;
    int32_t ymax_px = (y0 > y1) ? y0 : y1;
    int32_t y13 = hl_clamp32((20 * y0 + 7 * y1 + 4 * m0_px - 2 * m1_px + 13) / 27, ymin_px, ymax_px);
    int32_t y23 = hl_clamp32((7 * y0 + 20 * y1 + 2 * m0_px - 4 * m1_px + 13) / 27, ymin_px, ymax_px);
    int32_t x13 = x0 + (x1 - x0) / 3;
    int32_t x23 = x0 + (2 * (x1 - x0)) / 3;

    draw_clipped_seg(ctx, x0, y0, x13, y13, PLOT_X0, wipe_x);
    draw_clipped_seg(ctx, x13, y13, x23, y23, PLOT_X0, wipe_x);
    draw_clipped_seg(ctx, x23, y23, x1, y1, PLOT_X0, wipe_x);
  }

  // Draw "wk" baseline badge above the curve so it stays readable when crossed
  if (is_wk_line && base_v > s_series.y_min && base_v < s_series.y_max) {
    int16_t by = map_val_to_y(base_v, s_series.y_min, s_series.y_max);
    int16_t wky = (by > PLOT_Y0 + 14) ? (int16_t)(by - 14) : (int16_t)(by + 2);
    graphics_context_set_fill_color(ctx, GColorWhite);
    graphics_fill_rect(ctx, GRect(PLOT_X1 - 21, wky + 1, 22, 12), 2, GCornersAll);
    graphics_context_set_text_color(ctx, accent);
    graphics_draw_text(ctx, "wk", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(PLOT_X1 - 20, wky - 2, 20, 15),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentRight, NULL);
  }

  // Verified HRV dots on sub-daily stress curve
  if (!weekly && graph == HL_GRAPH_STRESS) {
    for (uint16_t i = 0; i < s_series.n; i++) {
      const HlSeriesPt *p = &s_series.pts[i];
      if (!p->hrv || p->ts < view_start_ts || p->ts > view_end_ts) continue;
      int32_t x = map_ts_to_x(p->ts, view_start_ts, view_span_sec);
      if (x < PLOT_X0 || x > wipe_x) continue;
      int16_t y = map_val_to_y(p->val, s_series.y_min, s_series.y_max);
      graphics_context_set_fill_color(ctx, GColorWhite);
      graphics_fill_circle(ctx, GPoint((int16_t)x, y), 2);
      graphics_context_set_stroke_color(ctx, ink);
      graphics_context_set_stroke_width(ctx, 1);
      graphics_draw_circle(ctx, GPoint((int16_t)x, y), 2);
    }
  }

  bool show_outliers = (s_switch_tick >= (SWITCH_TICKS * 2) / 3) && (s_zoom_tick >= ZOOM_TICKS / 2);
  if (!show_outliers) return;

  HlOutlierView pts[HL_MAX_OUTLIERS];
  uint8_t count = find_visible_series_outliers(view_start_ts, view_end_ts, view_span_sec,
                                               wipe_x, weekly, pts, HL_MAX_OUTLIERS);
  GRect placed[HL_MAX_OUTLIERS];
  uint8_t placed_n = 0;

  for (uint8_t k = 0; k < count; k++) {
    const HlOutlierView *pt = &pts[k];
    if (pt->x < PLOT_X0 + (weekly ? 0 : 2) || pt->x > PLOT_X1 - (weekly ? 0 : 2) || pt->x > wipe_x) continue;

    graphics_context_set_fill_color(ctx, ink);
    graphics_fill_circle(ctx, GPoint(pt->x, pt->y), pt->is_primary ? 5 : 4);
    graphics_context_set_fill_color(ctx, pt->is_high ? accent : GColorWhite);
    graphics_fill_circle(ctx, GPoint(pt->x, pt->y), pt->is_primary ? 4 : 3);
    graphics_context_set_fill_color(ctx, pt->is_high ? GColorWhite : ink);
    graphics_fill_circle(ctx, GPoint(pt->x, pt->y), 1);

    char tbuf[10], tag[18];
    if (weekly) {
      snprintf(tag, sizeof(tag), "%u %s", (unsigned)pt->val, hl_wday_short(pt->wday));
    } else {
      hl_format_short_time(pt->ts, tbuf, sizeof(tbuf));
      snprintf(tag, sizeof(tag), "%u %s", (unsigned)pt->val, tbuf);
    }

    int16_t tag_w = (int16_t)(strlen(tag) * 6 + 8);
    if (tag_w > 66) tag_w = 66;
    if (tag_w < 40) tag_w = 40;
    int16_t tag_h = 16;

    int16_t tx = (int16_t)(pt->x - tag_w / 2);
    if (tx < PLOT_X0 - 2) tx = PLOT_X0 - 2;
    if (tx + tag_w > GRAPH_CARD_X + GRAPH_CARD_W - 6) tx = (int16_t)(GRAPH_CARD_X + GRAPH_CARD_W - 6 - tag_w);

    int16_t ty_pref = pt->is_high ? (int16_t)(pt->y - tag_h - 6) : (int16_t)(pt->y + 6);
    int16_t ty_alt  = pt->is_high ? (int16_t)(pt->y + 6) : (int16_t)(pt->y - tag_h - 6);
    if (ty_pref < GRAPH_CARD_Y + 3) ty_pref = (int16_t)(pt->y + 6);
    if (ty_pref + tag_h > PLOT_Y1 + 2) ty_pref = (int16_t)(pt->y - tag_h - 6);
    if (ty_alt < GRAPH_CARD_Y + 3) ty_alt = GRAPH_CARD_Y + 3;
    if (ty_alt + tag_h > PLOT_Y1 + 2) ty_alt = (int16_t)(PLOT_Y1 + 2 - tag_h);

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

    int16_t stem_y = (box.origin.y < pt->y) ? (int16_t)(box.origin.y + box.size.h) : box.origin.y;
    graphics_context_set_stroke_color(ctx, pt->is_high ? accent : ink);
    graphics_context_set_stroke_width(ctx, 1);
    graphics_draw_line(ctx, GPoint(pt->x, pt->y), GPoint(pt->x, stem_y));

    graphics_context_set_fill_color(ctx, pt->is_high ? GColorWhite : HL_PARCH_SOLID);
    graphics_fill_rect(ctx, box, 3, GCornersAll);
    graphics_draw_round_rect(ctx, box, 3);
    graphics_context_set_text_color(ctx, ink);
    graphics_draw_text(ctx, tag, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(box.origin.x, box.origin.y - 1, box.size.w, box.size.h + 1),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
  }
}

static void draw_stacked_bar(GContext *ctx, GRect bar, const uint8_t *pcts,
                             const GColor *cols, uint8_t n, GColor ink) {
  graphics_context_set_fill_color(ctx, HL_PARCH_SOLID);
  graphics_fill_rect(ctx, bar, 3, GCornersAll);

  int16_t x = bar.origin.x + 1;
  int16_t inner_w = bar.size.w - 2;
  int16_t end_x = bar.origin.x + bar.size.w - 1;
  for (uint8_t i = 0; i < n; i++) {
    int16_t w = (i == n - 1) ? (int16_t)(end_x - x) : (int16_t)((inner_w * pcts[i]) / 100);
    if (w <= 0) continue;
    if (x + w > end_x) w = (int16_t)(end_x - x);
    graphics_context_set_fill_color(ctx, cols[i]);
    graphics_fill_rect(ctx, GRect(x, bar.origin.y + 1, w, bar.size.h - 2), 0, GCornerNone);
    x = (int16_t)(x + w);
  }
  graphics_context_set_stroke_color(ctx, ink);
  graphics_context_set_stroke_width(ctx, 1);
  graphics_draw_round_rect(ctx, bar, 3);
}

static void draw_daily_card(GContext *ctx, const HlDataStore *st, const HlSummaryStats *sm,
                            GColor ink) {
  GRect card = GRect(GRAPH_CARD_X, GRAPH_CARD_Y, GRAPH_CARD_W, GRAPH_CARD_H);
  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_fill_rect(ctx, card, 6, GCornersAll);
  graphics_context_set_stroke_color(ctx, ink);
  graphics_context_set_stroke_width(ctx, 2);
  graphics_draw_round_rect(ctx, card, 6);

  int16_t lx = (int16_t)(GRAPH_CARD_X + 7);
  int16_t iw = (int16_t)(GRAPH_CARD_W - 14);
  int16_t r1 = (int16_t)(GRAPH_CARD_Y + 4);
  int16_t r2 = (int16_t)(GRAPH_CARD_Y + GRAPH_CARD_H / 3 + 2);
  int16_t r3 = (int16_t)(GRAPH_CARD_Y + (GRAPH_CARD_H * 2) / 3 + 2);
  int16_t bar_h = (GRAPH_CARD_H < 120) ? 7 : 10;
  bool tight = (GRAPH_CARD_H < 120);

  char rbuf[28], sub[40], dbuf[10];

  // --- Row 1: Stress Balance ---
  graphics_context_set_text_color(ctx, HL_TEAL);
  graphics_draw_text(ctx, "Stress", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(lx, r1, 48, 16), GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
  hl_format_delta(sm->stress_delta_pct, false, dbuf, sizeof(dbuf));
  if (sm->has_today_stress) {
    if (dbuf[0]) snprintf(rbuf, sizeof(rbuf), "Avg %u (%s)", (unsigned)sm->today_avg_stress, dbuf);
    else snprintf(rbuf, sizeof(rbuf), "Avg %u · Pk %u", (unsigned)sm->today_avg_stress, (unsigned)sm->today_max_stress);
  } else {
    snprintf(rbuf, sizeof(rbuf), "No data");
  }
  graphics_context_set_text_color(ctx, ink);
  graphics_draw_text(ctx, rbuf, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(lx + 46, r1, iw - 46, 16), GTextOverflowModeTrailingEllipsis, GTextAlignmentRight, NULL);

  uint8_t spcts[3] = {
    sm->has_today_stress ? sm->today_pct_calm : 0,
    sm->has_today_stress ? sm->today_pct_steady : 0,
    sm->has_today_stress ? sm->today_pct_high : 0,
  };
  GColor scols[3] = { HL_TEAL, HL_CADET, HL_RED };
  draw_stacked_bar(ctx, GRect(lx, r1 + 17, iw, bar_h), spcts, scols, 3, ink);

  if (!tight) {
    if (sm->has_today_stress) {
      snprintf(sub, sizeof(sub), "Calm %u%% · Hi %u%% · Pk %u",
               (unsigned)sm->today_pct_calm, (unsigned)sm->today_pct_high, (unsigned)sm->today_max_stress);
    } else {
      snprintf(sub, sizeof(sub), "Hold SELECT for HRV scan");
    }
    graphics_context_set_text_color(ctx, HL_GRAY_DARK);
    graphics_draw_text(ctx, sub, fonts_get_system_font(FONT_KEY_GOTHIC_14),
                       GRect(lx, r1 + 18 + bar_h, iw, 15), GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
  }

  graphics_context_set_fill_color(ctx, HL_GRAY_LIGHT);
  graphics_fill_rect(ctx, GRect(lx, r2 - 3, iw, 1), 0, GCornerNone);

  // --- Row 2: Heart & HRV Zones ---
  graphics_context_set_text_color(ctx, HL_RED);
  graphics_draw_text(ctx, "Heart", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(lx, r2, 42, 16), GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
  if (sm->has_today_hr) {
    snprintf(rbuf, sizeof(rbuf), "%u · R%u · %ums",
             (unsigned)sm->today_avg_hr,
             (unsigned)st->effective_resting_hr,
             (unsigned)(st->live_rmssd_ms > 0 ? st->live_rmssd_ms : st->effective_baseline_rmssd));
  } else {
    snprintf(rbuf, sizeof(rbuf), "Rest %u bpm", (unsigned)st->effective_resting_hr);
  }
  graphics_context_set_text_color(ctx, ink);
  graphics_draw_text(ctx, rbuf, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(lx + 42, r2, iw - 42, 16), GTextOverflowModeTrailingEllipsis, GTextAlignmentRight, NULL);

  GColor zcols[4] = { HL_ROSE, HL_TEAL, HL_TAN, HL_RED };
  draw_stacked_bar(ctx, GRect(lx, r2 + 17, iw, bar_h), sm->hr_zone_pct, zcols, 4, ink);

  if (!tight) {
    if (sm->has_today_hr) {
      snprintf(sub, sizeof(sub), "Rest %u%% · Lt %u%% · Crd %u%%",
               (unsigned)sm->hr_zone_pct[0], (unsigned)sm->hr_zone_pct[1],
               (unsigned)(sm->hr_zone_pct[2] + sm->hr_zone_pct[3]));
    } else {
      snprintf(sub, sizeof(sub), "Waiting for HR readings");
    }
    graphics_context_set_text_color(ctx, HL_GRAY_DARK);
    graphics_draw_text(ctx, sub, fonts_get_system_font(FONT_KEY_GOTHIC_14),
                       GRect(lx, r2 + 18 + bar_h, iw, 15), GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
  }

  graphics_context_set_fill_color(ctx, HL_GRAY_LIGHT);
  graphics_fill_rect(ctx, GRect(lx, r3 - 3, iw, 1), 0, GCornerNone);

  // --- Row 3: Activity & Peak Time ---
  graphics_context_set_text_color(ctx, HL_GREEN);
  graphics_draw_text(ctx, "Activity", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(lx, r3, 52, 16), GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
  hl_format_delta(sm->steps_delta_pct, false, dbuf, sizeof(dbuf));
  if (dbuf[0]) snprintf(rbuf, sizeof(rbuf), "%lu stp (%s)", (unsigned long)st->today_steps, dbuf);
  else snprintf(rbuf, sizeof(rbuf), "%lu steps", (unsigned long)st->today_steps);
  graphics_context_set_text_color(ctx, ink);
  graphics_draw_text(ctx, rbuf, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(lx + 52, r3, iw - 52, 16), GTextOverflowModeTrailingEllipsis, GTextAlignmentRight, NULL);

  if (!tight) {
    if (sm->today_peak_stress_ts > 0) {
      char pbuf[10];
      hl_format_short_time(sm->today_peak_stress_ts, pbuf, sizeof(pbuf));
      snprintf(sub, sizeof(sub), "Act %um · Peak %s", (unsigned)sm->today_active_min, pbuf);
    } else {
      snprintf(sub, sizeof(sub), "Active %um · Act %u",
               (unsigned)sm->today_active_min, (unsigned)sm->today_avg_activity);
    }
    graphics_context_set_text_color(ctx, HL_GRAY_DARK);
    graphics_draw_text(ctx, sub, fonts_get_system_font(FONT_KEY_GOTHIC_14),
                       GRect(lx, r3 + 17, iw, 16), GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
  }
}

static void draw_weekly_card(GContext *ctx, const HlSummaryStats *sm, GColor ink) {
  GRect card = GRect(GRAPH_CARD_X, GRAPH_CARD_Y, GRAPH_CARD_W, GRAPH_CARD_H);
  graphics_context_set_fill_color(ctx, GColorWhite);
  graphics_fill_rect(ctx, card, 6, GCornersAll);
  graphics_context_set_stroke_color(ctx, ink);
  graphics_context_set_stroke_width(ctx, 2);
  graphics_draw_round_rect(ctx, card, 6);

  const HlWeekArchive *wk = hl_week_get();
  GColor bar_col = hl_graph_color(s_weekly_metric);

  // Determine vertical scale for the 7-day mini bar chart
  uint8_t y_min = 0, y_max = 100;
  if (s_weekly_metric == HL_GRAPH_HR) {
    uint8_t mn = 255, mx = 0;
    for (int d = 0; d < HL_WEEK_DAYS; d++) {
      bool ok = false;
      uint8_t v = get_day_metric(&wk->days[d], HL_GRAPH_HR, &ok);
      if (!ok) continue;
      if (v < mn) mn = v;
      if (v > mx) mx = v;
    }
    if (mn <= mx) {
      y_min = (mn > 15) ? (uint8_t)(((mn - 10) / 10) * 10) : 40;
      y_max = (uint8_t)(((mx + 12) / 10) * 10);
      if (y_max <= y_min + 20) y_max = (uint8_t)(y_min + 30);
    } else { y_min = 40; y_max = 120; }
  }
  int32_t y_range = (int32_t)(y_max - y_min);
  if (y_range < 1) y_range = 1;

  // Bar reveal animation on SELECT metric cycle
  int16_t anim_pct = 100;
  if (s_switch_tick < SWITCH_TICKS) anim_pct = ease_out_pct((int16_t)((s_switch_tick * 100) / SWITCH_TICKS));
  else if (s_zoom_tick < ZOOM_TICKS) anim_pct = ease_out_pct((int16_t)((s_zoom_tick * 100) / ZOOM_TICKS));

  int16_t lx = (int16_t)(GRAPH_CARD_X + 7);
  int16_t iw = (int16_t)(GRAPH_CARD_W - 14);
  int16_t bar_top = (int16_t)(GRAPH_CARD_Y + 6);
  int16_t bar_bot = (int16_t)(GRAPH_CARD_Y + (GRAPH_CARD_H * 42) / 100);
  int16_t bar_h_max = (int16_t)(bar_bot - bar_top);
  int16_t slot_w = (int16_t)(iw / HL_WEEK_DAYS);
  int16_t bar_w = (int16_t)(slot_w - ((slot_w >= 20) ? 7 : 4));
  if (bar_w < 8) bar_w = 8;
  int16_t total_bw = (int16_t)(HL_WEEK_DAYS * slot_w);
  int16_t x_start = (int16_t)(GRAPH_CARD_X + (GRAPH_CARD_W - total_bw) / 2 + (slot_w - bar_w) / 2);

  // Subtle floor line
  graphics_context_set_fill_color(ctx, HL_GRAY_LIGHT);
  graphics_fill_rect(ctx, GRect(lx, bar_bot, iw, 1), 0, GCornerNone);

  for (int d = 0; d < HL_WEEK_DAYS; d++) {
    int16_t bx = (int16_t)(x_start + d * slot_w);
    bool ok = false;
    uint8_t v = get_day_metric(&wk->days[d], s_weekly_metric, &ok);
    bool is_today = (d == HL_WEEK_DAYS - 1);

    if (ok) {
      int32_t cl = hl_clamp32(v, y_min, y_max);
      int16_t bh = (int16_t)(((cl - y_min) * bar_h_max) / y_range);
      bh = (int16_t)((bh * anim_pct) / 100);
      if (bh < 3 && v > 0) bh = 3;
      GRect br = GRect(bx, (int16_t)(bar_bot - bh), bar_w, bh);
      graphics_context_set_fill_color(ctx, is_today ? bar_col : hl_graph_fill_tint(s_weekly_metric));
      graphics_fill_rect(ctx, br, 3, GCornersTop);
      graphics_context_set_stroke_color(ctx, is_today ? ink : bar_col);
      graphics_context_set_stroke_width(ctx, is_today ? 2 : 1);
      graphics_draw_round_rect(ctx, br, 3);
    } else {
      graphics_context_set_fill_color(ctx, HL_GRAY_LIGHT);
      graphics_fill_rect(ctx, GRect(bx + 2, bar_bot - 3, bar_w - 4, 3), 1, GCornersAll);
    }

    graphics_context_set_text_color(ctx, is_today ? ink : HL_GRAY_DARK);
    graphics_draw_text(ctx, is_today ? "Td" : hl_wday_letter(wk->days[d].wday),
                       fonts_get_system_font(is_today ? FONT_KEY_GOTHIC_14_BOLD : FONT_KEY_GOTHIC_14),
                       GRect(bx - 2, bar_bot + 1, bar_w + 4, 15),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
  }

  // Horizontal dashed weekly baseline line across the 7 bars
  uint8_t base_v = (s_weekly_metric == HL_GRAPH_STRESS) ? sm->wk_avg_stress :
                   (s_weekly_metric == HL_GRAPH_HR) ? sm->wk_avg_hr : sm->wk_avg_activity;
  if (base_v > y_min && base_v < y_max) {
    int16_t by = (int16_t)(bar_bot - (((int32_t)(base_v - y_min) * bar_h_max) / y_range));
    graphics_context_set_fill_color(ctx, ink);
    for (int16_t x = lx; x < lx + iw; x += 7) {
      graphics_fill_rect(ctx, GRect(x, by, 3, 1), 0, GCornerNone);
    }
  }

  int16_t grid_top = (int16_t)(bar_bot + 18);
  int16_t grid_h = (int16_t)((GRAPH_CARD_Y + GRAPH_CARD_H - 4) - grid_top);
  int16_t mid_x = (int16_t)(GRAPH_CARD_X + GRAPH_CARD_W / 2);
  int16_t mid_y = (int16_t)(grid_top + grid_h / 2);
  int16_t col_w = (int16_t)(iw / 2 - 4);
  graphics_context_set_fill_color(ctx, HL_GRAY_LIGHT);
  graphics_fill_rect(ctx, GRect(lx, grid_top - 1, iw, 1), 0, GCornerNone);
  graphics_fill_rect(ctx, GRect(mid_x, grid_top + 2, 1, grid_h - 4), 0, GCornerNone);
  graphics_fill_rect(ctx, GRect(lx, mid_y, iw, 1), 0, GCornerNone);

  // 2x2 Weekly Baseline Grid
  char b1[20], b2[20], b3[20], b4[20], dbuf[10];

  hl_format_delta(sm->stress_delta_pct, false, dbuf, sizeof(dbuf));
  if (sm->wk_avg_stress > 0) snprintf(b1, sizeof(b1), "%u %s", (unsigned)sm->wk_avg_stress, dbuf);
  else snprintf(b1, sizeof(b1), "--");
  graphics_context_set_text_color(ctx, HL_TEAL);
  graphics_draw_text(ctx, "STR BASE", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(lx, grid_top, col_w, 14), GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
  graphics_context_set_text_color(ctx, ink);
  graphics_draw_text(ctx, b1, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(lx, grid_top + 13, col_w, 16), GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

  if (sm->wk_avg_hr >= 40) snprintf(b2, sizeof(b2), "%u · R%u", (unsigned)sm->wk_avg_hr, (unsigned)sm->wk_resting_hr);
  else snprintf(b2, sizeof(b2), "R%u", (unsigned)sm->wk_resting_hr);
  graphics_context_set_text_color(ctx, HL_RED);
  graphics_draw_text(ctx, "HR BASE", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(mid_x + 5, grid_top, col_w, 14), GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
  graphics_context_set_text_color(ctx, ink);
  graphics_draw_text(ctx, b2, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(mid_x + 5, grid_top + 13, col_w, 16), GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

  snprintf(b3, sizeof(b3), "%u ms", (unsigned)sm->wk_avg_rmssd);
  graphics_context_set_text_color(ctx, HL_BLUE);
  graphics_draw_text(ctx, "HRV BASE", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(lx, mid_y + 1, col_w, 14), GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
  graphics_context_set_text_color(ctx, ink);
  graphics_draw_text(ctx, b3, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(lx, mid_y + 14, col_w, 16), GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

  if (sm->wk_avg_steps >= 1000) {
    snprintf(b4, sizeof(b4), "%lu.%luk/d",
             (unsigned long)(sm->wk_avg_steps / 1000),
             (unsigned long)((sm->wk_avg_steps % 1000) / 100));
  } else if (sm->wk_avg_steps > 0) {
    snprintf(b4, sizeof(b4), "%lu/d", (unsigned long)sm->wk_avg_steps);
  } else {
    snprintf(b4, sizeof(b4), "--");
  }
  graphics_context_set_text_color(ctx, HL_GREEN);
  graphics_draw_text(ctx, "STEPS AVG", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(mid_x + 5, mid_y + 1, col_w, 14), GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
  graphics_context_set_text_color(ctx, ink);
  graphics_draw_text(ctx, b4, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(mid_x + 5, mid_y + 14, col_w, 16), GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
}

static void draw_footer(GContext *ctx, const HlSummaryStats *sm, GColor ink, GColor accent) {
  int16_t fy = (int16_t)(GRAPH_CARD_Y + GRAPH_CARD_H + 3);
  int16_t fx_l = PBL_IF_ROUND_ELSE(((SCR_W >= 240) ? 46 : 32), 4);
  int16_t fx_r = (int16_t)(SCR_W - fx_l);
  int16_t fw = (int16_t)(fx_r - fx_l);
  if (is_graph_page(s_page)) {
    GRect zpill = GRect(fx_l, fy, 32, 17);
    graphics_context_set_fill_color(ctx, GColorWhite);
    graphics_fill_rect(ctx, zpill, 4, GCornersAll);
    graphics_context_set_stroke_color(ctx, ink);
    graphics_context_set_stroke_width(ctx, 1);
    graphics_draw_round_rect(ctx, zpill, 4);
    char zbuf[8];
    if (is_weekly_graph()) snprintf(zbuf, sizeof(zbuf), "7d");
    else snprintf(zbuf, sizeof(zbuf), "%uh", (unsigned)s_window_hrs);
    graphics_context_set_text_color(ctx, ink);
    graphics_draw_text(ctx, zbuf, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(zpill.origin.x, zpill.origin.y - 1, zpill.size.w, 18),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

    int16_t tr_x = (int16_t)(fx_l + 37);
    int16_t lbl_w = 40;
    int16_t tr_w = (int16_t)(fx_r - lbl_w - 4 - tr_x);
    if (tr_w < 24) tr_w = 24;
    GRect track = GRect(tr_x, fy + 6, tr_w, 6);
    graphics_context_set_fill_color(ctx, HL_GRAY_LIGHT);
    graphics_fill_rect(ctx, track, 3, GCornersAll);
    graphics_context_set_stroke_color(ctx, ink);
    graphics_context_set_stroke_width(ctx, 1);
    graphics_draw_round_rect(ctx, track, 3);

    if (is_weekly_graph()) {
      graphics_context_set_fill_color(ctx, accent);
      graphics_fill_rect(ctx, track, 3, GCornersAll);
    } else {
      int16_t thumb_w = (int16_t)(((int32_t)track.size.w * (int32_t)s_window_hrs) / 24);
      if (thumb_w < 12) thumb_w = 12;
      int32_t max_off = max_scroll_sec();
      int16_t avail = (int16_t)(track.size.w - thumb_w);
      int16_t thumb_x = (max_off > 0)
                            ? (int16_t)(track.origin.x + avail - (int32_t)(((int64_t)avail * s_scroll_offset_sec) / max_off))
                            : track.origin.x;
      graphics_context_set_fill_color(ctx, accent);
      graphics_fill_rect(ctx, GRect(thumb_x, track.origin.y, thumb_w, track.size.h), 3, GCornersAll);
    }

    char sbuf[12];
    if (is_weekly_graph()) {
      int16_t d = (s_page == HL_PAGE_STRESS) ? sm->stress_delta_pct :
                  (s_page == HL_PAGE_HEART) ? sm->hr_delta_pct : sm->act_delta_pct;
      hl_format_delta(d, false, sbuf, sizeof(sbuf));
      if (!sbuf[0]) snprintf(sbuf, sizeof(sbuf), "WEEK");
    } else if (s_scroll_offset_sec < 60) {
      snprintf(sbuf, sizeof(sbuf), "LIVE");
    } else if (s_scroll_offset_sec < 3600) {
      snprintf(sbuf, sizeof(sbuf), "-%dm", (int)(s_scroll_offset_sec / 60));
    } else {
      int16_t tenths = (int16_t)((s_scroll_offset_sec + 180) / 360);
      if ((tenths % 10) == 0) snprintf(sbuf, sizeof(sbuf), "-%dh", (int)(tenths / 10));
      else snprintf(sbuf, sizeof(sbuf), "-%d.%dh", (int)(tenths / 10), (int)(tenths % 10));
    }
    graphics_context_set_text_color(ctx, (is_weekly_graph() || s_scroll_offset_sec < 60) ? accent : ink);
    graphics_draw_text(ctx, sbuf, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(fx_r - lbl_w, fy - 1, lbl_w, 18),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentRight, NULL);
  } else if (s_page == HL_PAGE_DAILY) {
    GRect pill = GRect(fx_l, fy, 46, 17);
    graphics_context_set_fill_color(ctx, GColorWhite);
    graphics_fill_rect(ctx, pill, 4, GCornersAll);
    graphics_context_set_stroke_color(ctx, ink);
    graphics_context_set_stroke_width(ctx, 1);
    graphics_draw_round_rect(ctx, pill, 4);
    graphics_context_set_text_color(ctx, accent);
    graphics_draw_text(ctx, "TODAY", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(pill.origin.x, pill.origin.y - 1, pill.size.w, 18),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    graphics_context_set_text_color(ctx, HL_GRAY_DARK);
    graphics_draw_text(ctx, "Hold SEL: Scan", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(fx_l + 50, fy - 1, fw - 50, 18),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentRight, NULL);
  } else {
    GRect pill = GRect(fx_l, fy, 38, 17);
    graphics_context_set_fill_color(ctx, GColorWhite);
    graphics_fill_rect(ctx, pill, 4, GCornersAll);
    graphics_context_set_stroke_color(ctx, ink);
    graphics_context_set_stroke_width(ctx, 1);
    graphics_draw_round_rect(ctx, pill, 4);
    const char *ml = (s_weekly_metric == HL_GRAPH_STRESS) ? "STR" :
                     (s_weekly_metric == HL_GRAPH_HR) ? "HR" : "ACT";
    graphics_context_set_text_color(ctx, hl_graph_color(s_weekly_metric));
    graphics_draw_text(ctx, ml, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(pill.origin.x, pill.origin.y - 1, pill.size.w, 18),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    graphics_context_set_text_color(ctx, HL_GRAY_DARK);
    graphics_draw_text(ctx, "SEL: Metric", fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(fx_l + 42, fy - 1, fw - 42, 18),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentRight, NULL);
  }
}

static void canvas_update(Layer *layer, GContext *ctx) {
  (void)layer;
  GColor ink = HL_INK;
  GColor accent = hl_page_color(s_page);
  HlDataStore *st = hl_store_get();
  const HlSummaryStats *sm = hl_summary_get();

  // Only dither exposed parchment strips around opaque header & graph card
  int16_t hdr_h = (int16_t)(SAFE_TOP + HEADER_H);
  hl_fill_parchment(ctx, GRect(0, hdr_h, SCR_W, GRAPH_CARD_Y - hdr_h));
  hl_fill_parchment(ctx, GRect(0, GRAPH_CARD_Y, GRAPH_CARD_X, GRAPH_CARD_H));
  hl_fill_parchment(ctx, GRect(GRAPH_CARD_X + GRAPH_CARD_W, GRAPH_CARD_Y, SCR_W - (GRAPH_CARD_X + GRAPH_CARD_W), GRAPH_CARD_H));
  hl_fill_parchment(ctx, GRect(0, GRAPH_CARD_Y + GRAPH_CARD_H, SCR_W, SCR_H - (GRAPH_CARD_Y + GRAPH_CARD_H)));

  draw_header(ctx, st, sm, ink, accent);
  if (is_graph_page(s_page)) draw_graph_card(ctx, st, sm, ink, accent);
  else if (s_page == HL_PAGE_DAILY) draw_daily_card(ctx, st, sm, ink);
  else draw_weekly_card(ctx, sm, ink);
  draw_footer(ctx, sm, ink, accent);
}

static void on_health_event(HealthEventType event, void *context) {
  (void)context;
  if (event == HealthEventHeartRateUpdate) {
    HealthValue hr = health_service_peek_current_value(HealthMetricHeartRateRawBPM);
    if (hr < 40 || hr > 220) hr = health_service_peek_current_value(HealthMetricHeartRateBPM);
    if (hr >= 40 && hr <= 220) {
      hl_store_record_live_sample((uint8_t)hr, 0, 0);
      if (s_canvas) layer_mark_dirty(s_canvas);
    }
  } else if (event == HealthEventMovementUpdate) {
    time_t now = time(NULL);
    if ((now - s_last_steps_update) >= 15) {
      s_last_steps_update = now;
      hl_store_update_steps_only();
      if (s_canvas && (s_page == HL_PAGE_ACTIVITY || s_page == HL_PAGE_DAILY)) {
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
  s_series.valid = false;
  if (s_canvas) layer_mark_dirty(s_canvas);
}

static void win_load(Window *window) {
  Layer *root = window_get_root_layer(window);
  s_canvas = layer_create(layer_get_bounds(root));
  layer_set_update_proc(s_canvas, canvas_update);
  layer_add_child(root, s_canvas);

  s_window_hrs = hl_config_get()->default_window_hrs;
  s_rail_y = rail_target_y(s_page);
  s_rail_start_y = s_rail_y;
  s_switch_tick = 0;
  start_anim_if_needed();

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
  if (s_backfill_timer) { app_timer_cancel(s_backfill_timer); s_backfill_timer = NULL; }
  if (s_anim_timer) { app_timer_cancel(s_anim_timer); s_anim_timer = NULL; }
  if (s_canvas) { layer_destroy(s_canvas); s_canvas = NULL; }
}

static void init(void) {
  hl_icons_init();
  hl_store_init(); // Instant (<10 ms) from cache + 7-day archive!
  hl_comm_init(on_config_updated);
  health_service_events_subscribe(on_health_event, NULL);
  app_worker_message_subscribe(on_worker_message);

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
  if (s_win) { window_destroy(s_win); s_win = NULL; }
}

int main(void) {
  init();
  app_event_loop();
  deinit();
}
