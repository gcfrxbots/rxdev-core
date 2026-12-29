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
  cfg->accent_color8 = HL_DEFAULT_ACCENT_COLOR8;
  cfg->default_window_hrs = HL_DEFAULT_WINDOW_HRS;
  cfg->sensitivity = HL_DEFAULT_SENSITIVITY;
  cfg->bg_worker_enabled = HL_DEFAULT_BG_WORKER_ENABLED;
  cfg->hrv_scan_cooldown_min = HL_DEFAULT_COOLDOWN_MIN;
}

static void read_baseline(HealthLogBaseline *bl) {
  memset(bl, 0, sizeof(*bl));
  if (persist_exists(HL_PERSIST_BASELINE) &&
      persist_read_data(HL_PERSIST_BASELINE, bl, sizeof(*bl)) == (int)sizeof(*bl) &&
      bl->version == HL_CONFIG_VERSION) {
    if (bl->resting_hr_bpm < 40 || bl->resting_hr_bpm > 120) bl->resting_hr_bpm = HL_DEFAULT_RESTING_HR;
    if (bl->baseline_rmssd_ms < 15 || bl->baseline_rmssd_ms > 150) bl->baseline_rmssd_ms = HL_DEFAULT_BASELINE_RMSSD;
    return;
  }
  bl->version = HL_CONFIG_VERSION;
  bl->resting_hr_bpm = HL_DEFAULT_RESTING_HR;
  bl->baseline_rmssd_ms = HL_DEFAULT_BASELINE_RMSSD;
}

static void clear_cache_half(uint32_t pkey) {
  HlCacheSlot half[HL_CACHE_HALF];
  memset(half, 0, sizeof(half));
  persist_write_data(pkey, half, sizeof(half));
}

// Updates 1 slot in the 96-slot circular 15-min profile cache using only 192 B stack RAM.
static void cache_write_slot(uint32_t now_ts, uint8_t hr_bpm, uint8_t act_val,
                             uint8_t stress_val, uint8_t add_flags, bool is_hrv_verified) {
  uint32_t cur_epoch = now_ts / HL_SLOT_SECS;
  HlCacheMeta meta;
  memset(&meta, 0, sizeof(meta));
  bool have_meta = persist_exists(HL_PERSIST_CACHE_META) &&
                   persist_read_data(HL_PERSIST_CACHE_META, &meta, sizeof(meta)) == (int)sizeof(meta) &&
                   meta.version == HL_CACHE_VERSION;

  if (!have_meta || cur_epoch < meta.end_epoch || (cur_epoch - meta.end_epoch) >= HL_SLOT_COUNT) {
    clear_cache_half(HL_PERSIST_CACHE_0);
    clear_cache_half(HL_PERSIST_CACHE_1);
    meta.version = HL_CACHE_VERSION;
    meta.reserved = 0;
    meta.populated_cnt = 0;
    meta.end_epoch = cur_epoch;
    meta.last_backfill_ts = 0;
  } else if (cur_epoch > meta.end_epoch) {
    uint32_t gap = cur_epoch - meta.end_epoch;
    HlCacheSlot half0[HL_CACHE_HALF];
    HlCacheSlot half1[HL_CACHE_HALF];
    bool dirty0 = false, dirty1 = false;
    bool loaded0 = false, loaded1 = false;

    for (uint32_t g = 1; g <= gap; g++) {
      uint32_t slot = (meta.end_epoch + g) % HL_SLOT_COUNT;
      if (slot < HL_CACHE_HALF) {
        if (!loaded0) {
          memset(half0, 0, sizeof(half0));
          if (persist_exists(HL_PERSIST_CACHE_0)) persist_read_data(HL_PERSIST_CACHE_0, half0, sizeof(half0));
          loaded0 = true;
        }
        memset(&half0[slot], 0, sizeof(HlCacheSlot));
        dirty0 = true;
      } else {
        if (!loaded1) {
          memset(half1, 0, sizeof(half1));
          if (persist_exists(HL_PERSIST_CACHE_1)) persist_read_data(HL_PERSIST_CACHE_1, half1, sizeof(half1));
          loaded1 = true;
        }
        memset(&half1[slot - HL_CACHE_HALF], 0, sizeof(HlCacheSlot));
        dirty1 = true;
      }
    }
    if (dirty0) persist_write_data(HL_PERSIST_CACHE_0, half0, sizeof(half0));
    if (dirty1) persist_write_data(HL_PERSIST_CACHE_1, half1, sizeof(half1));
    meta.end_epoch = cur_epoch;
  }

  uint32_t slot_idx = cur_epoch % HL_SLOT_COUNT;
  uint32_t pkey = (slot_idx < HL_CACHE_HALF) ? HL_PERSIST_CACHE_0 : HL_PERSIST_CACHE_1;
  uint32_t local_idx = (slot_idx < HL_CACHE_HALF) ? slot_idx : (slot_idx - HL_CACHE_HALF);

  HlCacheSlot half[HL_CACHE_HALF];
  memset(half, 0, sizeof(half));
  if (persist_exists(pkey)) {
    persist_read_data(pkey, half, sizeof(half));
  }
  HlCacheSlot *s = &half[local_idx];
  bool was_empty = (s->flags == 0);

  if (act_val > 0 || (add_flags & HL_FLAG_HAS_ACT)) {
    if (s->flags & HL_FLAG_HAS_ACT) s->activity = (uint8_t)((s->activity + act_val) / 2);
    else s->activity = act_val;
    s->flags |= HL_FLAG_HAS_ACT;
  }
  if (hr_bpm >= 40 && hr_bpm <= 220) {
    if (s->flags & HL_FLAG_HAS_HR) s->hr = (uint8_t)((s->hr + hr_bpm) / 2);
    else s->hr = hr_bpm;
    s->flags |= HL_FLAG_HAS_HR;
  }
  if (stress_val > 0) {
    if (is_hrv_verified) {
      s->stress = stress_val;
      s->flags |= (HL_FLAG_HAS_STRESS | HL_FLAG_HRV_VERIFIED);
    } else if (!(s->flags & HL_FLAG_HRV_VERIFIED)) {
      if (s->flags & HL_FLAG_HAS_STRESS) s->stress = (uint8_t)((s->stress + stress_val) / 2);
      else s->stress = stress_val;
      s->flags |= HL_FLAG_HAS_STRESS;
    }
  }
  if (add_flags & HL_FLAG_ACT_DAMPENED) {
    s->flags |= HL_FLAG_ACT_DAMPENED;
  }
  if (was_empty && s->flags != 0 && meta.populated_cnt < HL_SLOT_COUNT) {
    meta.populated_cnt++;
  }

  persist_write_data(pkey, half, sizeof(half));
  persist_write_data(HL_PERSIST_CACHE_META, &meta, sizeof(meta));
}

// Maintains today's entry in the 128-byte 7-day rolling archive (stack local — low worker RAM!).
static void week_update_today(uint32_t now_ts, uint8_t avg_hr, uint8_t rest_hr,
                              uint8_t act_val, uint8_t stress_val, uint8_t rmssd_ms) {
  time_t ts = (time_t)now_ts;
  struct tm *lt = localtime(&ts);
  if (!lt) return;
  uint32_t today_ymd = hl_ymd_from_tm(lt);
  uint8_t today_wday = (uint8_t)lt->tm_wday;
  int32_t today_dn = hl_ymd_to_daynum(today_ymd);
  if (today_dn < 0) return;

  HlWeekArchive wk;
  memset(&wk, 0, sizeof(wk));
  bool ok = persist_exists(HL_PERSIST_WEEK) &&
            persist_read_data(HL_PERSIST_WEEK, &wk, sizeof(wk)) == (int)sizeof(wk) &&
            wk.version == HL_WEEK_VERSION;
  if (!ok) {
    wk.version = HL_WEEK_VERSION;
    wk.reserved = 0;
    wk.days[HL_WEEK_DAYS - 1].day_ymd = today_ymd;
    wk.days[HL_WEEK_DAYS - 1].wday = today_wday;
  } else if (wk.days[HL_WEEK_DAYS - 1].day_ymd != today_ymd) {
    int32_t prev_dn = hl_ymd_to_daynum(wk.days[HL_WEEK_DAYS - 1].day_ymd);
    int32_t gap = (prev_dn >= 0) ? (today_dn - prev_dn) : HL_WEEK_DAYS;
    if (gap <= 0 || gap >= HL_WEEK_DAYS) {
      memset(wk.days, 0, sizeof(wk.days));
    } else {
      for (int i = 0; i < HL_WEEK_DAYS - gap; i++) {
        wk.days[i] = wk.days[i + gap];
      }
      for (int i = HL_WEEK_DAYS - gap; i < HL_WEEK_DAYS; i++) {
        memset(&wk.days[i], 0, sizeof(HlDayRecord));
      }
    }
    wk.days[HL_WEEK_DAYS - 1].day_ymd = today_ymd;
    wk.days[HL_WEEK_DAYS - 1].wday = today_wday;
  }

  HlDayRecord *td = &wk.days[HL_WEEK_DAYS - 1];
  td->wday = today_wday;
  if (stress_val > 0) {
    if (td->flags & HL_DAY_HAS_STRESS) td->avg_stress = (uint8_t)((td->avg_stress * 3 + stress_val) / 4);
    else td->avg_stress = stress_val;
    if (stress_val > td->max_stress) td->max_stress = stress_val;
    td->flags |= HL_DAY_HAS_STRESS;
  }
  if (avg_hr >= 40 && avg_hr <= 220) {
    if (td->flags & HL_DAY_HAS_HR) td->avg_hr = (uint8_t)((td->avg_hr * 3 + avg_hr) / 4);
    else td->avg_hr = avg_hr;
    td->flags |= HL_DAY_HAS_HR;
  }
  if (rest_hr >= 40 && rest_hr <= 120) {
    td->resting_hr = rest_hr;
  }
  if (act_val > 0 || !(td->flags & HL_DAY_HAS_ACT)) {
    if (td->flags & HL_DAY_HAS_ACT) td->avg_activity = (uint8_t)((td->avg_activity * 3 + act_val) / 4);
    else td->avg_activity = act_val;
    td->flags |= HL_DAY_HAS_ACT;
  }
  if (rmssd_ms >= 10 && rmssd_ms <= 150) {
    td->avg_rmssd = (td->avg_rmssd > 0) ? (uint8_t)((td->avg_rmssd * 3 + rmssd_ms) / 4) : rmssd_ms;
  }
  int32_t steps = health_service_sum_today(HealthMetricStepCount);
  if (steps >= 0) td->steps_x10 = (uint16_t)hl_clamp32(steps / 10, 0, 65535);
  int32_t act_sec = health_service_sum_today(HealthMetricActiveSeconds);
  if (act_sec >= 0) td->active_min = (uint16_t)hl_clamp32(act_sec / 60, 0, 1440);

  persist_write_data(HL_PERSIST_WEEK, &wk, sizeof(wk));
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
  cache_write_slot((uint32_t)now, hr_use, 0, stress, HL_FLAG_HAS_STRESS | HL_FLAG_HRV_VERIFIED, true);
  week_update_today((uint32_t)now, hr_use, rest_hr, 0, stress, (uint8_t)rmssd);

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

  // Single lightweight 5-minute history read (keeps worker fast & battery-friendly)
  HealthMinuteData buf[5];
  time_t t0 = now - 300;
  time_t t1 = now;
  uint32_t got = health_service_get_minute_history(buf, 5, &t0, &t1);
  if (got == 0) return;

  uint32_t steps_sum = 0, vmc_sum = 0, hr_sum = 0, hr_cnt = 0;
  uint32_t valid_mins = 0, diff_sum = 0, diff_cnt = 0;
  uint8_t prev_hr = 0;
  for (uint32_t i = 0; i < got; i++) {
    if (buf[i].is_invalid) continue;
    valid_mins++;
    steps_sum += buf[i].steps;
    vmc_sum += buf[i].vmc;
    uint8_t bpm = buf[i].heart_rate_bpm;
    if (bpm >= 40 && bpm <= 220) {
      hr_sum += bpm;
      hr_cnt++;
      if (prev_hr > 0) {
        diff_sum += (uint32_t)abs((int)bpm - (int)prev_hr);
        diff_cnt++;
      }
      prev_hr = bpm;
    }
  }
  if (valid_mins == 0) return;

  uint8_t avg_steps = (uint8_t)(steps_sum / valid_mins);
  uint16_t avg_vmc = (uint16_t)(vmc_sum / valid_mins);
  uint8_t act_val = hl_compute_activity_score(steps_sum, vmc_sum, (uint16_t)valid_mins);

  uint8_t avg_hr = (hr_cnt > 0) ? (uint8_t)(hr_sum / hr_cnt) : 0;
  uint8_t avg_delta = (diff_cnt > 0) ? (uint8_t)(diff_sum / diff_cnt) : 0;
  uint8_t rest_hr = (cfg.resting_hr_override >= 45 && cfg.resting_hr_override <= 95)
                        ? cfg.resting_hr_override : bl.resting_hr_bpm;

  uint8_t est_stress = 0;
  uint8_t add_flags = HL_FLAG_HAS_ACT;
  if (avg_hr >= 40) {
    bool dampened = false;
    est_stress = hl_compute_hr_stress_est(avg_hr, act_val, avg_delta,
                                          rest_hr, cfg.sensitivity, &dampened);
    add_flags |= HL_FLAG_HAS_HR | HL_FLAG_HAS_STRESS;
    if (dampened) add_flags |= HL_FLAG_ACT_DAMPENED;

    // Gentle resting HR baseline adaptation during calm stationary minutes
    if (cfg.resting_hr_override == 0 && avg_steps <= 2 && avg_vmc < 250 &&
        avg_hr >= 42 && avg_hr <= 105 && avg_hr < (uint8_t)(bl.resting_hr_bpm + 4)) {
      bl.resting_hr_bpm = (uint8_t)((bl.resting_hr_bpm * 7 + avg_hr) / 8);
      if (bl.cal_samples < 60000) bl.cal_samples++;
      persist_write_data(HL_PERSIST_BASELINE, &bl, sizeof(bl));
      rest_hr = bl.resting_hr_bpm;
    }
  }

  // Persist current 15-min profile slot so opening the watchapp is instant
  cache_write_slot((uint32_t)now, avg_hr, act_val, est_stress, add_flags, false);
  week_update_today((uint32_t)now, avg_hr, rest_hr, act_val, est_stress, 0);

  // VitalGauge hybrid 60s HRV variance scan trigger (stationary only!)
  if (avg_hr < 40 || avg_steps > 4 || avg_vmc >= 350) return;

  uint32_t cooldown_sec = (uint32_t)hl_clamp_cooldown_min(cfg.hrv_scan_cooldown_min) * 60;
  if (bl.last_scan_ts > 0 && (uint32_t)(now - (time_t)bl.last_scan_ts) < cooldown_sec) {
    return;
  }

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
