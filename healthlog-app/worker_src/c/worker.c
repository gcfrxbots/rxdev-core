#include <pebble_worker.h>
#include <stdlib.h>
#include <string.h>
#include "../../src/c/protocol.h"

#define WORKER_SCAN_DURATION_MS 60000

static bool s_scanning = false;
static AppTimer *s_scan_timer = NULL;
static uint16_t s_prev_ppi = 0;
static uint32_t s_sum_sq_diff = 0;
static uint16_t s_valid_pairs = 0;
static uint8_t s_scan_hr = 0;
static bool s_scan_is_baseline = false;

static void read_config(HealthLogConfig *cfg) {
  memset(cfg, 0, sizeof(*cfg));
  if (persist_exists(HL_PERSIST_CONFIG) &&
      persist_read_data(HL_PERSIST_CONFIG, cfg, sizeof(*cfg)) == (int)sizeof(*cfg) &&
      cfg->version == HL_CONFIG_VERSION) {
    return;
  }
  cfg->version = HL_CONFIG_VERSION;
  cfg->sensitivity = HL_DEFAULT_SENSITIVITY;
  cfg->hrv_scan_cooldown_min = HL_DEFAULT_COOLDOWN_MIN;
}

static void read_baseline(HealthLogBaseline *bl) {
  memset(bl, 0, sizeof(*bl));
  if (persist_exists(HL_PERSIST_BASELINE) &&
      persist_read_data(HL_PERSIST_BASELINE, bl, sizeof(*bl)) == (int)sizeof(*bl) &&
      bl->version == HL_CONFIG_VERSION) {
    if (bl->resting_hr_bpm < 40) bl->resting_hr_bpm = HL_DEFAULT_RESTING_HR;
    if (bl->baseline_rmssd_ms < 15) bl->baseline_rmssd_ms = HL_DEFAULT_BASELINE_RMSSD;
    return;
  }
  bl->version = HL_CONFIG_VERSION;
  bl->resting_hr_bpm = HL_DEFAULT_RESTING_HR;
  bl->baseline_rmssd_ms = HL_DEFAULT_BASELINE_RMSSD;
}

static void append_hrv_entry(const HrvLogEntry *entry) {
  HrvLogMeta meta = { .version = HL_CONFIG_VERSION, .write_idx = 0, .count = 0, .reserved = 0 };
  if (persist_exists(HL_PERSIST_HRV_META)) {
    persist_read_data(HL_PERSIST_HRV_META, &meta, sizeof(meta));
    if (meta.version != HL_CONFIG_VERSION || meta.write_idx >= HL_HRV_MAX_ENTRIES) {
      meta.version = HL_CONFIG_VERSION;
      meta.write_idx = 0;
      meta.count = 0;
    }
  }
  uint8_t chunk_idx = meta.write_idx / HL_HRV_PER_CHUNK;
  uint8_t slot_idx = meta.write_idx % HL_HRV_PER_CHUNK;
  HrvLogEntry chunk[HL_HRV_PER_CHUNK];
  memset(chunk, 0, sizeof(chunk));
  uint32_t pkey = HL_PERSIST_HRV_CHUNK_BASE + chunk_idx;
  if (persist_exists(pkey)) {
    persist_read_data(pkey, chunk, sizeof(chunk));
  }
  chunk[slot_idx] = *entry;
  persist_write_data(pkey, chunk, sizeof(chunk));

  meta.write_idx = (uint8_t)((meta.write_idx + 1) % HL_HRV_MAX_ENTRIES);
  if (meta.count < HL_HRV_MAX_ENTRIES) meta.count++;
  persist_write_data(HL_PERSIST_HRV_META, &meta, sizeof(meta));
}

static void stop_scan_and_save(void) {
  if (!s_scanning) return;
  s_scanning = false;
  health_service_set_hrv_sample_period(0);
  if (s_scan_timer) {
    app_timer_cancel(s_scan_timer);
    s_scan_timer = NULL;
  }
  if (s_valid_pairs < 6) return;

  HealthLogConfig cfg;
  HealthLogBaseline bl;
  read_config(&cfg);
  read_baseline(&bl);

  uint8_t rest_hr = (cfg.resting_hr_override >= 45 && cfg.resting_hr_override <= 95)
                        ? cfg.resting_hr_override : bl.resting_hr_bpm;
  uint8_t base_rmssd = (cfg.baseline_rmssd_override >= 20 && cfg.baseline_rmssd_override <= 100)
                           ? cfg.baseline_rmssd_override : bl.baseline_rmssd_ms;

  uint32_t rmssd = hl_isqrt32(s_sum_sq_diff / s_valid_pairs);
  if (rmssd > 150) rmssd = 150;
  if (rmssd < 5) rmssd = 5;
  uint8_t hr_use = (s_scan_hr >= 40) ? s_scan_hr : rest_hr;
  uint8_t stress = hl_compute_hrv_stress((uint16_t)rmssd, hr_use, rest_hr, base_rmssd, cfg.sensitivity);

  time_t now = time(NULL);
  HrvLogEntry entry = {
    .timestamp = (uint32_t)now,
    .stress = stress,
    .hr_bpm = hr_use,
    .rmssd_ms = (uint8_t)rmssd,
    .flags = (uint8_t)(HL_ENTRY_FLAG_VERIFIED_HRV | HL_ENTRY_FLAG_FROM_WORKER |
                       (s_scan_is_baseline ? HL_ENTRY_FLAG_BASELINE_CAL : 0)),
  };
  append_hrv_entry(&entry);

  bl.last_scan_ts = (uint32_t)now;
  bl.last_verified_stress = stress;
  if (s_scan_is_baseline && rmssd >= 15 && rmssd <= 150) {
    bl.baseline_rmssd_ms = (uint8_t)((bl.baseline_rmssd_ms * 4 + rmssd) / 5);
    if (bl.cal_samples < 60000) bl.cal_samples++;
  }
  persist_write_data(HL_PERSIST_BASELINE, &bl, sizeof(bl));

  AppWorkerMessage msg = {
    .data0 = stress,
    .data1 = (uint16_t)rmssd,
    .data2 = hr_use,
  };
  app_worker_send_message(HL_WORKER_MSG_HRV_SAVED, &msg);
}

static void scan_done_timer(void *ctx) {
  (void)ctx;
  s_scan_timer = NULL;
  stop_scan_and_save();
}

static void start_hrv_scan(uint8_t hr_bpm, bool is_baseline) {
  if (s_scanning) return;
  s_scanning = true;
  s_prev_ppi = 0;
  s_sum_sq_diff = 0;
  s_valid_pairs = 0;
  s_scan_hr = hr_bpm;
  s_scan_is_baseline = is_baseline;
  health_service_set_hrv_sample_period(1);
  s_scan_timer = app_timer_register(WORKER_SCAN_DURATION_MS, scan_done_timer, NULL);
}

static void worker_health_cb(HealthEventType event, void *ctx) {
  (void)ctx;
  if (!s_scanning) return;
  if (event == HealthEventHRVUpdate) {
    uint16_t ppi = health_service_peek_hrv_ppi_ms();
    if (ppi >= 300 && ppi <= 2000) {
      if (s_prev_ppi >= 300) {
        int32_t d = abs((int32_t)ppi - (int32_t)s_prev_ppi);
        if (d <= 250) {
          s_sum_sq_diff += (uint32_t)(d * d);
          s_valid_pairs++;
        }
      }
      s_prev_ppi = ppi;
    }
  } else if (event == HealthEventHeartRateUpdate) {
    HealthValue hr = health_service_peek_current_value(HealthMetricHeartRateRawBPM);
    if (hr >= 40 && hr <= 220) s_scan_hr = (uint8_t)hr;
  }
}

static void worker_tick_cb(struct tm *tick_time, TimeUnits units_changed) {
  (void)units_changed;
  if (!tick_time || (tick_time->tm_min % 5) != 0 || s_scanning) return;

  HealthLogConfig cfg;
  read_config(&cfg);
  if (!cfg.bg_worker_enabled) return;

  HealthLogBaseline bl;
  read_baseline(&bl);
  time_t now = time(NULL);
  uint32_t cooldown_sec = (uint32_t)hl_clamp_cooldown_min(cfg.hrv_scan_cooldown_min) * 60;
  if (bl.last_scan_ts > 0 && (uint32_t)(now - (time_t)bl.last_scan_ts) < cooldown_sec) {
    return;
  }

  HealthMinuteData buf[3];
  time_t t0 = now - 180;
  time_t t1 = now;
  uint32_t got = health_service_get_minute_history(buf, 3, &t0, &t1);
  if (got == 0) return;

  uint32_t steps_sum = 0, vmc_sum = 0, hr_sum = 0, hr_cnt = 0;
  for (uint32_t i = 0; i < got; i++) {
    if (buf[i].is_invalid) continue;
    steps_sum += buf[i].steps;
    vmc_sum += buf[i].vmc;
    if (buf[i].heart_rate_bpm >= 40 && buf[i].heart_rate_bpm <= 200) {
      hr_sum += buf[i].heart_rate_bpm;
      hr_cnt++;
    }
  }
  if (hr_cnt == 0) return;
  uint8_t avg_steps = (uint8_t)(steps_sum / got);
  uint16_t avg_vmc = (uint16_t)(vmc_sum / got);
  if (avg_steps > 4 || avg_vmc >= 350) return; // Not stationary

  uint8_t avg_hr = (uint8_t)(hr_sum / hr_cnt);
  uint8_t rest_hr = (cfg.resting_hr_override >= 45 && cfg.resting_hr_override <= 95)
                        ? cfg.resting_hr_override : bl.resting_hr_bpm;
  int16_t anomaly_delta = (cfg.sensitivity == HL_SENS_CALM) ? 16 :
                          (cfg.sensitivity == HL_SENS_SENSITIVE) ? 9 : 12;

  if ((int16_t)avg_hr >= (int16_t)rest_hr + anomaly_delta) {
    start_hrv_scan(avg_hr, false);
  } else if ((bl.last_scan_ts == 0 || (uint32_t)(now - (time_t)bl.last_scan_ts) >= 4 * 3600) &&
             avg_steps == 0 && (int16_t)avg_hr <= (int16_t)rest_hr + 4) {
    start_hrv_scan(avg_hr, true);
  }
}

static void worker_init(void) {
  health_service_events_subscribe(worker_health_cb, NULL);
  tick_timer_service_subscribe(MINUTE_UNIT, worker_tick_cb);
}

static void worker_deinit(void) {
  health_service_set_hrv_sample_period(0);
  if (s_scan_timer) {
    app_timer_cancel(s_scan_timer);
    s_scan_timer = NULL;
  }
  tick_timer_service_unsubscribe();
  health_service_events_unsubscribe();
}

int main(void) {
  worker_init();
  worker_event_loop();
  worker_deinit();
}
