#pragma once

#include <pebble.h>
#include "protocol.h"

#define HL_BUCKET_SECS         HL_SLOT_SECS    // 15 minutes per bucket
#define HL_BUCKET_COUNT        HL_SLOT_COUNT   // 24 hours = 96 * 15 min
#define HL_MAX_OUTLIERS        4
#define HL_DELTA_NONE          (-32768)

typedef enum {
  HL_GRAPH_STRESS = 0,
  HL_GRAPH_HR = 1,
  HL_GRAPH_ACTIVITY = 2,
  HL_GRAPH_COUNT = 3,
} HlGraphType;

typedef enum {
  HL_PAGE_STRESS = 0,
  HL_PAGE_HEART = 1,
  HL_PAGE_ACTIVITY = 2,
  HL_PAGE_DAILY = 3,
  HL_PAGE_WEEKLY = 4,
  HL_PAGE_COUNT = 5,
} HlPageType;

typedef struct {
  uint8_t stress[HL_BUCKET_COUNT];
  uint8_t hr[HL_BUCKET_COUNT];
  uint8_t activity[HL_BUCKET_COUNT];
  uint8_t flags[HL_BUCKET_COUNT];
  time_t end_time;          // end UTC timestamp of bucket HL_BUCKET_COUNT - 1
  uint32_t revision;        // bumped whenever plotted data changes
  uint8_t live_stress;
  uint8_t live_hr;
  uint8_t live_activity;
  uint8_t live_rmssd_ms;
  bool live_stress_verified;
  bool has_any_stress;
  bool has_any_hr;
  bool has_any_activity;
  uint32_t today_steps;
  uint8_t effective_resting_hr;
  uint8_t effective_baseline_rmssd;
} HlDataStore;

typedef struct {
  // 7-day rolling baselines (prior days when available for unbiased delta)
  uint8_t wk_avg_stress;
  uint8_t wk_avg_hr;
  uint8_t wk_resting_hr;
  uint8_t wk_avg_activity;
  uint8_t wk_avg_rmssd;
  uint32_t wk_avg_steps;
  uint8_t wk_stress_days;
  uint8_t wk_hr_days;
  uint8_t wk_act_days;

  // Percentage deltas: today vs prior weekly baseline (HL_DELTA_NONE if <1 prior day)
  int16_t stress_delta_pct;
  int16_t hr_delta_pct;
  int16_t act_delta_pct;
  int16_t steps_delta_pct;

  // Today's breakdown (for DAILY Summary)
  uint8_t today_avg_stress;
  uint8_t today_max_stress;
  time_t today_peak_stress_ts;
  uint8_t today_avg_hr;
  uint8_t today_avg_activity;
  uint8_t today_pct_calm;
  uint8_t today_pct_steady;
  uint8_t today_pct_high;
  uint8_t hr_zone_pct[4]; // 0=Rest, 1=Light, 2=Cardio, 3=Peak
  uint16_t today_active_min;
  bool has_today_stress;
  bool has_today_hr;
  bool has_today_act;
} HlSummaryStats;

typedef struct {
  uint16_t bucket_idx;
  uint8_t value;
  time_t timestamp;
  bool is_high;
  bool is_primary;
} HlOutlierPoint;

void hl_config_load(HealthLogConfig *cfg);
void hl_config_save(const HealthLogConfig *cfg);
void hl_baseline_load(HealthLogBaseline *bl);
void hl_baseline_save(const HealthLogBaseline *bl);

// Instant (<10 ms) startup load from the 96-slot flash cache, rings, and 7-day archive.
void hl_store_init(void);
void hl_store_reload_from_cache(void);
void hl_store_save_cache(void);

// Non-blocking 1-hour (then 1-day weekly) incremental backfill step.
bool hl_store_backfill_step(void);

// Instant (<0.5 ms) RAM recompute when sensitivity or resting HR settings change.
void hl_store_recompute_stress_from_ram(void);

// O(1) live updates
void hl_store_update_steps_only(void);
void hl_store_record_live_sample(uint8_t hr_bpm, uint8_t steps_delta, uint16_t vmc_hint);
void hl_store_record_hrv_scan(uint8_t stress, uint8_t hr_bpm, uint8_t rmssd_ms,
                              bool from_worker, bool is_baseline_cal);

HlDataStore *hl_store_get(void);
HealthLogConfig *hl_config_get(void);
HealthLogBaseline *hl_baseline_get(void);
const HlWeekArchive *hl_week_get(void);
const HlSummaryStats *hl_summary_get(void);

uint8_t hl_get_bucket_value(const HlDataStore *st, HlGraphType graph, uint16_t idx, bool *out_valid);

void hl_format_short_time(time_t ts, char *buf, size_t len);
void hl_format_axis_time(time_t ts, bool is_now, char *buf, size_t len);
void hl_format_delta(int16_t delta_pct, bool include_wk, char *buf, size_t len);
const char *hl_wday_short(uint8_t wday);
const char *hl_wday_letter(uint8_t wday);
const char *hl_stress_label(uint8_t stress);
GColor hl_graph_color(HlGraphType graph);
GColor hl_graph_fill_tint(HlGraphType graph);
GColor hl_page_color(HlPageType page);
GColor hl_accent_gcolor(uint8_t color8);
