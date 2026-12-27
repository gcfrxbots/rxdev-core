#include "scan_window.h"
#include "icons.h"
#include "protocol.h"
#include "stress_engine.h"
#include <stdio.h>
#include <stdlib.h>

#define SCAN_DURATION_MS     60000
#define SCAN_EARLY_MIN_MS    30000
#define SCAN_EARLY_MIN_BEATS 30
#define SCAN_ANIM_MS         25

typedef enum {
  ScanPhaseActive = 0,
  ScanPhaseDone,
  ScanPhaseNoSignal,
} ScanPhase;

static Window *s_win = NULL;
static Layer *s_layer = NULL;
static AppTimer *s_anim_timer = NULL;
static HlScanFinishedCb s_on_done = NULL;

static ScanPhase s_phase = ScanPhaseActive;
static uint32_t s_elapsed_ms = 0;
static uint16_t s_prev_ppi = 0;
static uint32_t s_sum_sq_diff = 0;
static uint16_t s_valid_pairs = 0;
static uint16_t s_valid_beats = 0;
static uint16_t s_last_ppi = 0;
static uint8_t s_last_hr = 0;
static uint8_t s_live_rmssd = 0;
static uint8_t s_result_stress = 0;
static bool s_hrv_subscribed = false;
static uint8_t s_beat_tick = 0;

static void stop_hrv_sensor(void) {
  if (s_hrv_subscribed) {
    health_service_set_hrv_sample_period(0);
    health_service_events_unsubscribe();
    s_hrv_subscribed = false;
  }
}

static void finish_scan(void) {
  stop_hrv_sensor();
  if (s_anim_timer) {
    app_timer_cancel(s_anim_timer);
    s_anim_timer = NULL;
  }

  HealthLogConfig *cfg = hl_config_get();
  HlDataStore *st = hl_store_get();
  uint8_t hr_use = s_last_hr;
  if (hr_use < 40) {
    HealthValue cur = health_service_peek_current_value(HealthMetricHeartRateBPM);
    if (cur >= 40 && cur <= 220) hr_use = (uint8_t)cur;
  }

  if (s_valid_pairs >= 5) {
    uint32_t rmssd = hl_isqrt32(s_sum_sq_diff / s_valid_pairs);
    if (rmssd > 150) rmssd = 150;
    if (rmssd < 5) rmssd = 5;
    s_live_rmssd = (uint8_t)rmssd;
    if (hr_use < 40) hr_use = st->effective_resting_hr;
    s_last_hr = hr_use;
    s_result_stress = hl_compute_hrv_stress(rmssd, hr_use,
                                            st->effective_resting_hr,
                                            st->effective_baseline_rmssd,
                                            cfg->sensitivity);
    bool is_calm_cal = (hr_use <= st->effective_resting_hr + 6);
    hl_store_record_hrv_scan(s_result_stress, hr_use, s_live_rmssd, false, is_calm_cal);
    s_phase = ScanPhaseDone;
    vibes_short_pulse();
  } else {
    s_phase = ScanPhaseNoSignal;
  }
  if (s_layer) layer_mark_dirty(s_layer);
  if (s_on_done) s_on_done();
}

static void on_health_event(HealthEventType event, void *context) {
  (void)context;
  if (s_phase != ScanPhaseActive) return;

  if (event == HealthEventHRVUpdate) {
    uint16_t ppi = health_service_peek_hrv_ppi_ms();
    if (ppi >= 300 && ppi <= 2000) {
      s_last_ppi = ppi;
      s_valid_beats++;
      if (s_prev_ppi >= 300) {
        int32_t d = abs((int32_t)ppi - (int32_t)s_prev_ppi);
        if (d <= 250) {
          s_sum_sq_diff += (uint32_t)(d * d);
          s_valid_pairs++;
          s_live_rmssd = (uint8_t)hl_clamp32((int32_t)hl_isqrt32(s_sum_sq_diff / s_valid_pairs), 5, 150);
        }
      }
      s_prev_ppi = ppi;
    }
  } else if (event == HealthEventHeartRateUpdate) {
    HealthValue hr = health_service_peek_current_value(HealthMetricHeartRateRawBPM);
    if (hr >= 40 && hr <= 220) s_last_hr = (uint8_t)hr;
  }
}

static void on_anim_tick(void *context) {
  (void)context;
  s_anim_timer = NULL;
  if (s_phase != ScanPhaseActive) return;

  s_elapsed_ms += SCAN_ANIM_MS;
  s_beat_tick = (uint8_t)((s_beat_tick + 3) % 100);
  if (s_elapsed_ms >= SCAN_DURATION_MS) {
    finish_scan();
    return;
  }
  if (s_layer) layer_mark_dirty(s_layer);
  s_anim_timer = app_timer_register(SCAN_ANIM_MS, on_anim_tick, NULL);
}

static void on_select_click(ClickRecognizerRef ref, void *context) {
  (void)ref; (void)context;
  if (s_phase == ScanPhaseActive) {
    if (s_elapsed_ms >= SCAN_EARLY_MIN_MS || s_valid_pairs >= SCAN_EARLY_MIN_BEATS) {
      finish_scan();
    }
  } else {
    window_stack_pop(true);
  }
}

static void click_config_provider(void *context) {
  (void)context;
  window_single_click_subscribe(BUTTON_ID_SELECT, on_select_click);
}

static void draw_scan_layer(Layer *layer, GContext *ctx) {
  GRect b = layer_get_bounds(layer);
  GColor ink = HL_INK;
  GColor accent = hl_graph_color(HL_GRAPH_STRESS); // Teal for stress scan chrome
  GColor heart_col = hl_graph_color(HL_GRAPH_HR);  // Red for pulsing heart
  int16_t hdr_h = (b.size.h <= 180) ? 38 : 46;
  int16_t foot_y = (int16_t)(b.size.h - PBL_IF_ROUND_ELSE(32, 24));

  hl_fill_parchment(ctx, b);

  // Persistent Accent Header Band
  graphics_context_set_fill_color(ctx, accent);
  graphics_fill_rect(ctx, GRect(0, 0, b.size.w, hdr_h), 0, GCornerNone);
  graphics_context_set_fill_color(ctx, ink);
  graphics_fill_rect(ctx, GRect(0, hdr_h - 2, b.size.w, 2), 0, GCornerNone);

  graphics_context_set_text_color(ctx, GColorWhite);
  graphics_draw_text(ctx, (s_phase == ScanPhaseActive) ? "HRV STRESS SCAN" : "SCAN COMPLETE",
                     fonts_get_system_font(b.size.w <= 150 ? FONT_KEY_GOTHIC_14_BOLD : FONT_KEY_GOTHIC_18_BOLD),
                     GRect(8, (hdr_h - 24) / 2, b.size.w - 16, 24),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

  if (s_phase == ScanPhaseActive) {
    int16_t heart_y = (int16_t)(hdr_h + (b.size.h - hdr_h) / 4);
    int16_t bar_y = (int16_t)(heart_y + 34);
    hl_draw_scan_heart(ctx, b.size.w / 2, heart_y, (b.size.h <= 180) ? 16 : 22, s_beat_tick, heart_col);

    // Crisp progress bar
    int16_t bx = PBL_IF_ROUND_ELSE(32, 18);
    GRect bar = GRect(bx, bar_y, b.size.w - bx * 2, 12);
    graphics_context_set_fill_color(ctx, GColorWhite);
    graphics_fill_rect(ctx, bar, 4, GCornersAll);
    int16_t fill_w = (int16_t)(((int32_t)(bar.size.w - 4) * (int32_t)s_elapsed_ms) / SCAN_DURATION_MS);
    if (fill_w > 0) {
      graphics_context_set_fill_color(ctx, accent);
      graphics_fill_rect(ctx, GRect(bar.origin.x + 2, bar.origin.y + 2, fill_w, bar.size.h - 4), 2, GCornersAll);
    }
    graphics_context_set_stroke_color(ctx, ink);
    graphics_context_set_stroke_width(ctx, 2);
    graphics_draw_round_rect(ctx, bar, 4);

    char line1[40], line2[40];
    uint32_t rem = (SCAN_DURATION_MS > s_elapsed_ms) ? (SCAN_DURATION_MS - s_elapsed_ms + 999) / 1000 : 0;
    snprintf(line1, sizeof(line1), "%lus left · %u beats", (unsigned long)rem, (unsigned)s_valid_beats);
    if (s_live_rmssd > 0) {
      snprintf(line2, sizeof(line2), "RMSSD %ums · PPI %ums", (unsigned)s_live_rmssd, (unsigned)s_last_ppi);
    } else {
      snprintf(line2, sizeof(line2), "Hold still for HRV");
    }

    graphics_context_set_text_color(ctx, ink);
    graphics_draw_text(ctx, line1, fonts_get_system_font(b.size.w <= 150 ? FONT_KEY_GOTHIC_14_BOLD : FONT_KEY_GOTHIC_18_BOLD),
                       GRect(10, bar_y + 16, b.size.w - 20, 24),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    graphics_context_set_text_color(ctx, HL_GRAY_DARK);
    graphics_draw_text(ctx, line2, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(10, bar_y + 38, b.size.w - 20, 20),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    if (s_elapsed_ms >= SCAN_EARLY_MIN_MS || s_valid_pairs >= SCAN_EARLY_MIN_BEATS) {
      graphics_context_set_text_color(ctx, accent);
      graphics_draw_text(ctx, "Press SELECT to finish",
                         fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                         GRect(10, foot_y, b.size.w - 20, 20),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    }
  } else if (s_phase == ScanPhaseDone) {
    // Result Card
    int16_t cx_pad = PBL_IF_ROUND_ELSE(28, 14);
    int16_t card_h = (b.size.h <= 180) ? 94 : 124;
    GRect card = GRect(cx_pad, hdr_h + 12, b.size.w - cx_pad * 2, card_h);
    graphics_context_set_fill_color(ctx, GColorWhite);
    graphics_fill_rect(ctx, card, 8, GCornersAll);
    graphics_context_set_stroke_color(ctx, ink);
    graphics_context_set_stroke_width(ctx, 2);
    graphics_draw_round_rect(ctx, card, 8);

    char score_buf[12], detail_buf[40];
    snprintf(score_buf, sizeof(score_buf), "%u", (unsigned)s_result_stress);
    snprintf(detail_buf, sizeof(detail_buf), "RMSSD %ums · HR %ubpm",
             (unsigned)s_live_rmssd, (unsigned)s_last_hr);

    graphics_context_set_text_color(ctx, accent);
    graphics_draw_text(ctx, score_buf, fonts_get_system_font(b.size.h <= 180 ? FONT_KEY_BITHAM_30_BLACK : FONT_KEY_BITHAM_42_BOLD),
                       GRect(card.origin.x, card.origin.y + 4, card.size.w, 46),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    graphics_context_set_text_color(ctx, ink);
    graphics_draw_text(ctx, hl_stress_label(s_result_stress),
                       fonts_get_system_font(b.size.h <= 180 ? FONT_KEY_GOTHIC_18_BOLD : FONT_KEY_GOTHIC_24_BOLD),
                       GRect(card.origin.x, card.origin.y + (b.size.h <= 180 ? 44 : 58), card.size.w, 28),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    graphics_context_set_text_color(ctx, HL_GRAY_DARK);
    graphics_draw_text(ctx, detail_buf, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(card.origin.x, card.origin.y + card_h - 28, card.size.w, 22),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

    graphics_context_set_text_color(ctx, ink);
    graphics_draw_text(ctx, "Saved · SELECT to close",
                       fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(10, foot_y, b.size.w - 20, 20),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
  } else {
    int16_t dy = (int16_t)(hdr_h + 36);
    hl_draw_empty_doodle(ctx, b.size.w / 2, dy, accent);
    graphics_context_set_text_color(ctx, ink);
    graphics_draw_text(ctx, "Not enough HRV beats",
                       fonts_get_system_font(b.size.w <= 150 ? FONT_KEY_GOTHIC_14_BOLD : FONT_KEY_GOTHIC_18_BOLD),
                       GRect(12, dy + 22, b.size.w - 24, 24),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    graphics_context_set_text_color(ctx, HL_GRAY_DARK);
    graphics_draw_text(ctx, "Snug watch band & stay still.\nReal PPG required.",
                       fonts_get_system_font(FONT_KEY_GOTHIC_14),
                       GRect(12, dy + 46, b.size.w - 24, 38),
                       GTextOverflowModeWordWrap, GTextAlignmentCenter, NULL);
    graphics_context_set_text_color(ctx, ink);
    graphics_draw_text(ctx, "Press BACK or SELECT",
                       fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(12, foot_y, b.size.w - 24, 20),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
  }
}

static void win_load(Window *window) {
  Layer *root = window_get_root_layer(window);
  s_layer = layer_create(layer_get_bounds(root));
  layer_set_update_proc(s_layer, draw_scan_layer);
  layer_add_child(root, s_layer);

  s_phase = ScanPhaseActive;
  s_elapsed_ms = 0;
  s_prev_ppi = 0;
  s_sum_sq_diff = 0;
  s_valid_pairs = 0;
  s_valid_beats = 0;
  s_last_ppi = 0;
  s_last_hr = hl_store_get()->live_hr;
  s_live_rmssd = 0;
  s_result_stress = 0;
  s_beat_tick = 0;

  if (health_service_events_subscribe(on_health_event, NULL)) {
    s_hrv_subscribed = true;
    health_service_set_hrv_sample_period(1);
  }
  s_anim_timer = app_timer_register(SCAN_ANIM_MS, on_anim_tick, NULL);
}

static void win_unload(Window *window) {
  (void)window;
  stop_hrv_sensor();
  if (s_anim_timer) {
    app_timer_cancel(s_anim_timer);
    s_anim_timer = NULL;
  }
  if (s_layer) {
    layer_destroy(s_layer);
    s_layer = NULL;
  }
  if (s_win) {
    window_destroy(s_win);
    s_win = NULL;
  }
}

void hl_scan_window_push(HlScanFinishedCb on_done) {
  if (s_win) return;
  s_on_done = on_done;
  s_win = window_create();
  window_set_click_config_provider(s_win, click_config_provider);
  window_set_window_handlers(s_win, (WindowHandlers){
    .load = win_load,
    .unload = win_unload,
  });
  window_stack_push(s_win, true);
}
