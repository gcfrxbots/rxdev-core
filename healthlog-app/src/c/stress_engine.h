#pragma once

#include <pebble.h>
#include "protocol.h"

#define HL_BUCKET_SECS         HL_SLOT_SECS    // 15 minutes per bucket
#define HL_BUCKET_COUNT        HL_SLOT_COUNT   // 24 hours = 96 * 15 min
#define HL_MAX_OUTLIERS        4

typedef enum {
  HL_GRAPH_STRESS = 0,
  HL_GRAPH_HR = 1,
  HL_GRAPH_ACTIVITY = 2,
  HL_GRAPH_COUNT = 3,
} HlGraphType;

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

// Instant (<10 ms) startup load from the 96-slot flash cache + rings. Zero minute-history reads!
void hl_store_init(void);
void hl_store_reload_from_cache(void);
void hl_store_save_cache(void);

// Non-blocking 1-hour incremental backfill step. Returns true while more hours remain.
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

uint8_t hl_get_bucket_value(const HlDataStore *st, HlGraphType graph, uint16_t idx, bool *out_valid);
uint8_t hl_find_outliers(const HlDataStore *st, HlGraphType graph,
                         uint16_t start_idx, uint16_t end_idx,
                         HlOutlierPoint *out_pts, uint8_t max_pts);

void hl_format_short_time(time_t ts, char *buf, size_t len);
void hl_format_axis_time(time_t ts, bool is_now, char *buf, size_t len);
const char *hl_stress_label(uint8_t stress);
GColor hl_graph_color(HlGraphType graph);
GColor hl_graph_fill_tint(HlGraphType graph);
GColor hl_accent_gcolor(uint8_t color8);
