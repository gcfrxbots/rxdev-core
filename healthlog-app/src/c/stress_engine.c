#include "stress_engine.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static HealthLogConfig s_config;
static HealthLogBaseline s_baseline;
static HlDataStore s_store;
static HlWeekArchive s_week;
static HlSummaryStats s_summary;

// Incremental backfill state (hours 0..23 first, then prior days 1..6)
static uint8_t s_backfill_hour = 0;
static uint8_t s_backfill_day = 1;
static bool s_backfill_active = false;
static bool s_cache_dirty = false;
static bool s_week_dirty = false;
static uint8_t s_rest_hist[100];
static uint16_t s_rest_total = 0;

void hl_config_load(HealthLogConfig *cfg) {
  memset(cfg, 0, sizeof(*cfg));
  if (persist_exists(HL_PERSIST_CONFIG) &&
      persist_read_data(HL_PERSIST_CONFIG, cfg, sizeof(*cfg)) == (int)sizeof(*cfg) &&
      cfg->version == HL_CONFIG_VERSION) {
    cfg->default_window_hrs = hl_clamp_window_hrs(cfg->default_window_hrs);
    cfg->hrv_scan_cooldown_min = hl_clamp_cooldown_min(cfg->hrv_scan_cooldown_min);
    if (cfg->sensitivity > HL_SENS_SENSITIVE) cfg->sensitivity = HL_SENS_BALANCED;
    if (cfg->accent_color8 == 0) cfg->accent_color8 = HL_DEFAULT_ACCENT_COLOR8;
    return;
  }
  cfg->version = HL_CONFIG_VERSION;
  cfg->accent_color8 = HL_DEFAULT_ACCENT_COLOR8;
  cfg->default_window_hrs = HL_DEFAULT_WINDOW_HRS;
  cfg->sensitivity = HL_DEFAULT_SENSITIVITY;
  cfg->resting_hr_override = 0;
  cfg->baseline_rmssd_override = 0;
  cfg->bg_worker_enabled = HL_DEFAULT_BG_WORKER_ENABLED;
  cfg->hrv_scan_cooldown_min = HL_DEFAULT_COOLDOWN_MIN;
}

void hl_config_save(const HealthLogConfig *cfg) {
  persist_write_data(HL_PERSIST_CONFIG, cfg, sizeof(*cfg));
}

void hl_baseline_load(HealthLogBaseline *bl) {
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
  bl->last_verified_stress = 0;
  bl->last_scan_ts = 0;
  bl->cal_samples = 0;
}

void hl_baseline_save(const HealthLogBaseline *bl) {
  persist_write_data(HL_PERSIST_BASELINE, bl, sizeof(*bl));
}

HlDataStore *hl_store_get(void) { return &s_store; }
HealthLogConfig *hl_config_get(void) { return &s_config; }
HealthLogBaseline *hl_baseline_get(void) { return &s_baseline; }
const HlWeekArchive *hl_week_get(void) { return &s_week; }
const HlSummaryStats *hl_summary_get(void) { return &s_summary; }

static int16_t ts_to_bucket(time_t ts, time_t end_time) {
  time_t start_time = end_time - (time_t)HL_BUCKET_COUNT * HL_BUCKET_SECS;
  if (ts < start_time || ts >= end_time) return -1;
  int32_t b = (int32_t)((ts - start_time) / HL_BUCKET_SECS);
  if (b < 0 || b >= HL_BUCKET_COUNT) return -1;
  return (int16_t)b;
}

static void refresh_effective_baselines(void) {
  s_store.effective_resting_hr = (s_config.resting_hr_override >= 45 && s_config.resting_hr_override <= 95)
                                     ? s_config.resting_hr_override
                                     : s_baseline.resting_hr_bpm;
  s_store.effective_baseline_rmssd = (s_config.baseline_rmssd_override >= 20 && s_config.baseline_rmssd_override <= 100)
                                         ? s_config.baseline_rmssd_override
                                         : s_baseline.baseline_rmssd_ms;
}

static void save_week_archive(void) {
  s_week.version = HL_WEEK_VERSION;
  persist_write_data(HL_PERSIST_WEEK, &s_week, sizeof(s_week));
  s_week_dirty = false;
}

static void align_week_to_today(time_t now) {
  struct tm *lt = localtime(&now);
  if (!lt) return;
  uint32_t today_ymd = hl_ymd_from_tm(lt);
  uint8_t today_wday = (uint8_t)lt->tm_wday;
  int32_t today_dn = hl_ymd_to_daynum(today_ymd);
  if (today_dn < 0) return;

  if (s_week.version != HL_WEEK_VERSION) {
    memset(&s_week, 0, sizeof(s_week));
    s_week.version = HL_WEEK_VERSION;
  } else if (s_week.days[HL_WEEK_DAYS - 1].day_ymd != today_ymd) {
    int32_t prev_dn = hl_ymd_to_daynum(s_week.days[HL_WEEK_DAYS - 1].day_ymd);
    int32_t gap = (prev_dn >= 0) ? (today_dn - prev_dn) : HL_WEEK_DAYS;
    if (gap <= 0 || gap >= HL_WEEK_DAYS) {
      memset(s_week.days, 0, sizeof(s_week.days));
    } else {
      for (int i = 0; i < HL_WEEK_DAYS - gap; i++) {
        s_week.days[i] = s_week.days[i + gap];
      }
      for (int i = HL_WEEK_DAYS - gap; i < HL_WEEK_DAYS; i++) {
        memset(&s_week.days[i], 0, sizeof(HlDayRecord));
      }
    }
    s_week_dirty = true;
  }

  // Stamp expected day_ymd & wday across all 7 slots so x-axis labels are always accurate
  for (int d = 0; d < HL_WEEK_DAYS; d++) {
    int days_ago = (HL_WEEK_DAYS - 1) - d;
    uint8_t w = (uint8_t)((today_wday + 7 - (days_ago % 7)) % 7);
    s_week.days[d].wday = w;
    if (d == HL_WEEK_DAYS - 1) {
      s_week.days[d].day_ymd = today_ymd;
    } else if (s_week.days[d].flags == 0) {
      time_t day_ts = now - (time_t)days_ago * 86400;
      struct tm *dt = localtime(&day_ts);
      if (dt) s_week.days[d].day_ymd = hl_ymd_from_tm(dt);
    }
  }
}

static void load_week_archive(time_t now) {
  memset(&s_week, 0, sizeof(s_week));
  if (persist_exists(HL_PERSIST_WEEK)) {
    if (persist_read_data(HL_PERSIST_WEEK, &s_week, sizeof(s_week)) != (int)sizeof(s_week) ||
        s_week.version != HL_WEEK_VERSION) {
      memset(&s_week, 0, sizeof(s_week));
    }
  }
  align_week_to_today(now);
}

static int16_t compute_delta_pct(int32_t cur, int32_t base) {
  if (base <= 0) return HL_DELTA_NONE;
  int32_t pct = ((cur - base) * 100) / base;
  return (int16_t)hl_clamp32(pct, -99, 999);
}

static void sync_today_and_summary(void) {
  time_t now = time(NULL);
  time_t midnight = time_start_of_today();
  time_t series_start = s_store.end_time - (time_t)HL_BUCKET_COUNT * HL_BUCKET_SECS;

  memset(&s_summary, 0, sizeof(s_summary));
  s_summary.stress_delta_pct = HL_DELTA_NONE;
  s_summary.hr_delta_pct = HL_DELTA_NONE;
  s_summary.act_delta_pct = HL_DELTA_NONE;
  s_summary.steps_delta_pct = HL_DELTA_NONE;

  uint32_t st_sum = 0, hr_sum = 0, act_sum = 0;
  uint16_t st_cnt = 0, hr_cnt = 0, act_cnt = 0;
  uint16_t calm_cnt = 0, high_cnt = 0;
  uint16_t zone_cnt[4] = {0, 0, 0, 0};
  uint8_t max_st = 0;
  time_t peak_ts = 0;
  uint8_t rhr = s_store.effective_resting_hr;

  for (uint16_t b = 0; b < HL_BUCKET_COUNT; b++) {
    time_t bts = series_start + (time_t)b * HL_BUCKET_SECS;
    if (bts < midnight) continue;
    uint8_t f = s_store.flags[b];
    if (f & HL_FLAG_HAS_STRESS) {
      uint8_t sv = s_store.stress[b];
      st_sum += sv;
      st_cnt++;
      if (sv <= 28) calm_cnt++;
      else if (sv >= 65) high_cnt++;
      if (sv > max_st) { max_st = sv; peak_ts = bts; }
    }
    if (f & HL_FLAG_HAS_HR) {
      uint8_t hv = s_store.hr[b];
      hr_sum += hv;
      hr_cnt++;
      int16_t diff = (int16_t)hv - (int16_t)rhr;
      if (diff < 15) zone_cnt[0]++;
      else if (diff < 35) zone_cnt[1]++;
      else if (diff < 60) zone_cnt[2]++;
      else zone_cnt[3]++;
    }
    if (f & HL_FLAG_HAS_ACT) {
      act_sum += s_store.activity[b];
      act_cnt++;
    }
  }

  HlDayRecord *td = &s_week.days[HL_WEEK_DAYS - 1];
  if (st_cnt > 0) {
    s_summary.has_today_stress = true;
    s_summary.today_avg_stress = (uint8_t)(st_sum / st_cnt);
    s_summary.today_max_stress = max_st;
    s_summary.today_peak_stress_ts = peak_ts;
    s_summary.today_pct_calm = (uint8_t)((calm_cnt * 100) / st_cnt);
    s_summary.today_pct_high = (uint8_t)((high_cnt * 100) / st_cnt);
    uint16_t used = (uint16_t)(s_summary.today_pct_calm + s_summary.today_pct_high);
    s_summary.today_pct_steady = (used <= 100) ? (uint8_t)(100 - used) : 0;

    td->avg_stress = s_summary.today_avg_stress;
    td->max_stress = s_summary.today_max_stress;
    td->pct_calm = s_summary.today_pct_calm;
    td->pct_high = s_summary.today_pct_high;
    td->flags |= HL_DAY_HAS_STRESS;
  } else if (td->flags & HL_DAY_HAS_STRESS) {
    s_summary.has_today_stress = true;
    s_summary.today_avg_stress = td->avg_stress;
    s_summary.today_max_stress = td->max_stress;
    s_summary.today_pct_calm = td->pct_calm;
    s_summary.today_pct_high = td->pct_high;
    uint16_t used = (uint16_t)(td->pct_calm + td->pct_high);
    s_summary.today_pct_steady = (used <= 100) ? (uint8_t)(100 - used) : 0;
  }

  if (hr_cnt > 0) {
    s_summary.has_today_hr = true;
    s_summary.today_avg_hr = (uint8_t)(hr_sum / hr_cnt);
    for (int z = 0; z < 4; z++) {
      s_summary.hr_zone_pct[z] = (uint8_t)((zone_cnt[z] * 100) / hr_cnt);
    }
    td->avg_hr = s_summary.today_avg_hr;
    td->resting_hr = rhr;
    td->flags |= HL_DAY_HAS_HR;
  } else if (td->flags & HL_DAY_HAS_HR) {
    s_summary.has_today_hr = true;
    s_summary.today_avg_hr = td->avg_hr;
    s_summary.hr_zone_pct[0] = 100;
  }

  if (act_cnt > 0) {
    s_summary.has_today_act = true;
    s_summary.today_avg_activity = (uint8_t)(act_sum / act_cnt);
    td->avg_activity = s_summary.today_avg_activity;
    td->flags |= HL_DAY_HAS_ACT;
  } else if (td->flags & HL_DAY_HAS_ACT) {
    s_summary.has_today_act = true;
    s_summary.today_avg_activity = td->avg_activity;
  }

  int32_t act_sec = health_service_sum_today(HealthMetricActiveSeconds);
  if (act_sec > 0) {
    s_summary.today_active_min = (uint16_t)hl_clamp32(act_sec / 60, 0, 1440);
    td->active_min = s_summary.today_active_min;
  } else {
    s_summary.today_active_min = td->active_min;
  }

  if (s_store.today_steps > 0) {
    td->steps_x10 = (uint16_t)hl_clamp32((int32_t)(s_store.today_steps / 10), 0, 65535);
    td->flags |= HL_DAY_HAS_ACT;
    s_summary.has_today_act = true;
  }
  if (s_store.live_rmssd_ms >= 10) {
    td->avg_rmssd = s_store.live_rmssd_ms;
  } else if (td->avg_rmssd == 0 && s_store.effective_baseline_rmssd >= 15) {
    td->avg_rmssd = s_store.effective_baseline_rmssd;
  }

  // Compute weekly baselines across prior days (days[0..5]) for unbiased delta %,
  // and fall back to including today when fewer prior days exist.
  uint32_t p_st = 0, p_hr = 0, p_rhr = 0, p_act = 0, p_rmssd = 0, p_stp = 0;
  uint8_t p_stc = 0, p_hrc = 0, p_rhrc = 0, p_actc = 0, p_rmc = 0, p_stpc = 0;
  uint32_t a_st = 0, a_hr = 0, a_rhr = 0, a_act = 0, a_rmssd = 0, a_stp = 0;
  uint8_t a_stc = 0, a_hrc = 0, a_rhrc = 0, a_actc = 0, a_rmc = 0, a_stpc = 0;

  for (int d = 0; d < HL_WEEK_DAYS; d++) {
    const HlDayRecord *rec = &s_week.days[d];
    bool is_prior = (d < HL_WEEK_DAYS - 1);
    if ((rec->flags & HL_DAY_HAS_STRESS) && rec->avg_stress > 0) {
      a_st += rec->avg_stress; a_stc++;
      if (is_prior) { p_st += rec->avg_stress; p_stc++; }
    }
    if ((rec->flags & HL_DAY_HAS_HR) && rec->avg_hr >= 40) {
      a_hr += rec->avg_hr; a_hrc++;
      if (is_prior) { p_hr += rec->avg_hr; p_hrc++; }
    }
    if (rec->resting_hr >= 40 && rec->resting_hr <= 120) {
      a_rhr += rec->resting_hr; a_rhrc++;
      if (is_prior) { p_rhr += rec->resting_hr; p_rhrc++; }
    }
    if (rec->flags & HL_DAY_HAS_ACT) {
      a_act += rec->avg_activity; a_actc++;
      if (is_prior) { p_act += rec->avg_activity; p_actc++; }
    }
    if (rec->steps_x10 > 0) {
      uint32_t stp = (uint32_t)rec->steps_x10 * 10U;
      a_stp += stp; a_stpc++;
      if (is_prior) { p_stp += stp; p_stpc++; }
    }
    if (rec->avg_rmssd >= 10) {
      a_rmssd += rec->avg_rmssd; a_rmc++;
      if (is_prior) { p_rmssd += rec->avg_rmssd; p_rmc++; }
    }
  }

  s_summary.wk_stress_days = a_stc;
  s_summary.wk_hr_days = a_hrc;
  s_summary.wk_act_days = a_actc;

  if (a_stc > 0) s_summary.wk_avg_stress = (uint8_t)(a_st / a_stc);
  if (a_hrc > 0) s_summary.wk_avg_hr = (uint8_t)(a_hr / a_hrc);
  s_summary.wk_resting_hr = (a_rhrc > 0) ? (uint8_t)(a_rhr / a_rhrc) : s_store.effective_resting_hr;
  if (a_actc > 0) s_summary.wk_avg_activity = (uint8_t)(a_act / a_actc);
  if (a_stpc > 0) s_summary.wk_avg_steps = a_stp / a_stpc;
  s_summary.wk_avg_rmssd = (a_rmc > 0) ? (uint8_t)(a_rmssd / a_rmc) : s_store.effective_baseline_rmssd;

  // Percentage deltas compare live/today value against prior days' average (unbiased!)
  if (p_stc > 0 && s_summary.has_today_stress) {
    s_summary.stress_delta_pct = compute_delta_pct(s_summary.today_avg_stress, (int32_t)(p_st / p_stc));
  }
  if (p_hrc > 0 && s_summary.has_today_hr) {
    s_summary.hr_delta_pct = compute_delta_pct(s_summary.today_avg_hr, (int32_t)(p_hr / p_hrc));
  }
  if (p_actc > 0 && s_summary.has_today_act) {
    s_summary.act_delta_pct = compute_delta_pct(s_summary.today_avg_activity, (int32_t)(p_act / p_actc));
  }
  if (p_stpc > 0 && s_store.today_steps > 0) {
    s_summary.steps_delta_pct = compute_delta_pct((int32_t)s_store.today_steps, (int32_t)(p_stp / p_stpc));
  }
  (void)now;
}

static void recompute_summary_flags(void) {
  s_store.has_any_stress = false;
  s_store.has_any_hr = false;
  s_store.has_any_activity = false;

  int16_t last_hr = -1, last_stress = -1, last_act = -1;
  bool last_verified = false;
  for (int16_t i = 0; i < HL_BUCKET_COUNT; i++) {
    uint8_t f = s_store.flags[i];
    if (f & HL_FLAG_HAS_HR) {
      s_store.has_any_hr = true;
      last_hr = i;
    }
    if (f & HL_FLAG_HAS_STRESS) {
      s_store.has_any_stress = true;
      last_stress = i;
      last_verified = (f & HL_FLAG_HRV_VERIFIED) != 0;
    }
    if (f & HL_FLAG_HAS_ACT) {
      s_store.has_any_activity = true;
      last_act = i;
    }
  }

  HealthValue cur_hr = health_service_peek_current_value(HealthMetricHeartRateBPM);
  if (cur_hr < 40 || cur_hr > 220) {
    cur_hr = health_service_peek_current_value(HealthMetricHeartRateRawBPM);
  }
  if (cur_hr >= 40 && cur_hr <= 220) {
    s_store.live_hr = (uint8_t)cur_hr;
  } else if (last_hr >= 0) {
    s_store.live_hr = s_store.hr[last_hr];
  }

  if (last_act >= 0) s_store.live_activity = s_store.activity[last_act];
  if (!s_store.live_stress_verified && last_stress >= 0) {
    s_store.live_stress = s_store.stress[last_stress];
    s_store.live_stress_verified = last_verified;
  }
  s_store.today_steps = (uint32_t)health_service_sum_today(HealthMetricStepCount);
  sync_today_and_summary();
}

static void append_live_ring(const LiveSampleEntry *entry) {
  LiveRingMeta meta = { .version = HL_CONFIG_VERSION, .write_idx = 0, .count = 0, .reserved = 0 };
  if (persist_exists(HL_PERSIST_LIVE_META)) {
    persist_read_data(HL_PERSIST_LIVE_META, &meta, sizeof(meta));
    if (meta.version != HL_CONFIG_VERSION || meta.write_idx >= HL_LIVE_MAX_ENTRIES) {
      meta.version = HL_CONFIG_VERSION;
      meta.write_idx = 0;
      meta.count = 0;
    }
  }
  uint8_t chunk_idx = meta.write_idx / HL_LIVE_PER_CHUNK;
  uint8_t slot_idx = meta.write_idx % HL_LIVE_PER_CHUNK;
  LiveSampleEntry chunk[HL_LIVE_PER_CHUNK];
  memset(chunk, 0, sizeof(chunk));
  uint32_t pkey = HL_PERSIST_LIVE_CHUNK_BASE + chunk_idx;
  if (persist_exists(pkey)) {
    persist_read_data(pkey, chunk, sizeof(chunk));
  }
  chunk[slot_idx] = *entry;
  persist_write_data(pkey, chunk, sizeof(chunk));

  meta.write_idx = (uint8_t)((meta.write_idx + 1) % HL_LIVE_MAX_ENTRIES);
  if (meta.count < HL_LIVE_MAX_ENTRIES) meta.count++;
  persist_write_data(HL_PERSIST_LIVE_META, &meta, sizeof(meta));
}

static void append_hrv_ring(const HrvLogEntry *entry) {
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

static void load_circular_cache(uint32_t now_epoch) {
  HlCacheMeta meta;
  memset(&meta, 0, sizeof(meta));
  if (!persist_exists(HL_PERSIST_CACHE_META) ||
      persist_read_data(HL_PERSIST_CACHE_META, &meta, sizeof(meta)) != (int)sizeof(meta) ||
      meta.version != HL_CACHE_VERSION) {
    return;
  }
  if (now_epoch < meta.end_epoch || (now_epoch - meta.end_epoch) >= HL_BUCKET_COUNT) {
    return;
  }

  HlCacheSlot half0[HL_CACHE_HALF];
  HlCacheSlot half1[HL_CACHE_HALF];
  memset(half0, 0, sizeof(half0));
  memset(half1, 0, sizeof(half1));
  if (persist_exists(HL_PERSIST_CACHE_0)) persist_read_data(HL_PERSIST_CACHE_0, half0, sizeof(half0));
  if (persist_exists(HL_PERSIST_CACHE_1)) persist_read_data(HL_PERSIST_CACHE_1, half1, sizeof(half1));

  uint32_t oldest_epoch = now_epoch - (HL_BUCKET_COUNT - 1);
  for (uint16_t b = 0; b < HL_BUCKET_COUNT; b++) {
    uint32_t ep = oldest_epoch + b;
    if (ep > meta.end_epoch) break;
    uint32_t slot = ep % HL_BUCKET_COUNT;
    const HlCacheSlot *s = (slot < HL_CACHE_HALF) ? &half0[slot] : &half1[slot - HL_CACHE_HALF];
    if (s->flags == 0) continue;
    s_store.stress[b] = s->stress;
    s_store.hr[b] = s->hr;
    s_store.activity[b] = s->activity;
    s_store.flags[b] = s->flags;
  }
}

void hl_store_save_cache(void) {
  uint32_t cur_epoch = (uint32_t)((s_store.end_time - HL_BUCKET_SECS) / HL_BUCKET_SECS);
  uint32_t oldest_epoch = cur_epoch - (HL_BUCKET_COUNT - 1);

  HlCacheSlot half0[HL_CACHE_HALF];
  HlCacheSlot half1[HL_CACHE_HALF];
  memset(half0, 0, sizeof(half0));
  memset(half1, 0, sizeof(half1));
  uint16_t pop_cnt = 0;

  for (uint16_t b = 0; b < HL_BUCKET_COUNT; b++) {
    uint8_t f = s_store.flags[b];
    if (f == 0) continue;
    pop_cnt++;
    uint32_t slot = (oldest_epoch + b) % HL_BUCKET_COUNT;
    HlCacheSlot *dst = (slot < HL_CACHE_HALF) ? &half0[slot] : &half1[slot - HL_CACHE_HALF];
    dst->stress = s_store.stress[b];
    dst->hr = s_store.hr[b];
    dst->activity = s_store.activity[b];
    dst->flags = f;
  }

  HlCacheMeta meta = {
    .version = HL_CACHE_VERSION,
    .reserved = 0,
    .populated_cnt = pop_cnt,
    .end_epoch = cur_epoch,
    .last_backfill_ts = (uint32_t)time(NULL),
  };
  persist_write_data(HL_PERSIST_CACHE_0, half0, sizeof(half0));
  persist_write_data(HL_PERSIST_CACHE_1, half1, sizeof(half1));
  persist_write_data(HL_PERSIST_CACHE_META, &meta, sizeof(meta));
  save_week_archive();
  s_cache_dirty = false;
}

static void overlay_persisted_rings(void) {
  time_t end_time = s_store.end_time;

  LiveRingMeta lmeta;
  if (persist_exists(HL_PERSIST_LIVE_META) &&
      persist_read_data(HL_PERSIST_LIVE_META, &lmeta, sizeof(lmeta)) == (int)sizeof(lmeta) &&
      lmeta.version == HL_CONFIG_VERSION && lmeta.count > 0) {
    LiveSampleEntry chunk[HL_LIVE_PER_CHUNK];
    for (uint8_t c = 0; c < HL_LIVE_CHUNKS; c++) {
      uint32_t pkey = HL_PERSIST_LIVE_CHUNK_BASE + c;
      if (!persist_exists(pkey)) continue;
      if (persist_read_data(pkey, chunk, sizeof(chunk)) != (int)sizeof(chunk)) continue;
      for (uint8_t i = 0; i < HL_LIVE_PER_CHUNK; i++) {
        if (chunk[i].timestamp == 0) continue;
        int16_t b = ts_to_bucket((time_t)chunk[i].timestamp, end_time);
        if (b < 0) continue;
        if (chunk[i].hr_bpm >= 40 && chunk[i].hr_bpm <= 220 &&
            !(s_store.flags[b] & HL_FLAG_HAS_HR)) {
          s_store.hr[b] = chunk[i].hr_bpm;
          s_store.flags[b] |= HL_FLAG_HAS_HR;
        }
        if ((chunk[i].flags & HL_FLAG_HAS_ACT) &&
            !(s_store.flags[b] & HL_FLAG_HAS_ACT)) {
          s_store.activity[b] = chunk[i].activity;
          s_store.flags[b] |= HL_FLAG_HAS_ACT;
        }
        if (chunk[i].stress > 0 && !(s_store.flags[b] & HL_FLAG_HRV_VERIFIED) &&
            !(s_store.flags[b] & HL_FLAG_HAS_STRESS)) {
          s_store.stress[b] = chunk[i].stress;
          s_store.flags[b] |= HL_FLAG_HAS_STRESS;
        }
      }
    }
  }

  HrvLogMeta hmeta;
  if (persist_exists(HL_PERSIST_HRV_META) &&
      persist_read_data(HL_PERSIST_HRV_META, &hmeta, sizeof(hmeta)) == (int)sizeof(hmeta) &&
      hmeta.version == HL_CONFIG_VERSION && hmeta.count > 0) {
    HrvLogEntry chunk[HL_HRV_PER_CHUNK];
    uint32_t newest_ts = 0;
    uint8_t newest_rmssd = 0;
    uint8_t newest_stress = 0;
    for (uint8_t c = 0; c < HL_HRV_CHUNKS; c++) {
      uint32_t pkey = HL_PERSIST_HRV_CHUNK_BASE + c;
      if (!persist_exists(pkey)) continue;
      if (persist_read_data(pkey, chunk, sizeof(chunk)) != (int)sizeof(chunk)) continue;
      for (uint8_t i = 0; i < HL_HRV_PER_CHUNK; i++) {
        if (chunk[i].timestamp == 0 || chunk[i].stress == 0) continue;
        if (chunk[i].timestamp > newest_ts) {
          newest_ts = chunk[i].timestamp;
          newest_rmssd = chunk[i].rmssd_ms;
          newest_stress = chunk[i].stress;
        }
        int16_t b = ts_to_bucket((time_t)chunk[i].timestamp, end_time);
        if (b < 0) continue;
        s_store.stress[b] = chunk[i].stress;
        s_store.flags[b] |= (HL_FLAG_HAS_STRESS | HL_FLAG_HRV_VERIFIED);
        if (chunk[i].hr_bpm >= 40 && chunk[i].hr_bpm <= 220) {
          s_store.hr[b] = chunk[i].hr_bpm;
          s_store.flags[b] |= HL_FLAG_HAS_HR;
        }
      }
    }
    if (newest_ts > 0 && (time(NULL) - (time_t)newest_ts) <= 3600) {
      s_store.live_rmssd_ms = newest_rmssd;
      s_store.live_stress = newest_stress;
      s_store.live_stress_verified = true;
    }
  }
}

void hl_store_reload_from_cache(void) {
  hl_baseline_load(&s_baseline);
  time_t now = time(NULL);
  uint32_t cur_epoch = (uint32_t)(now / HL_BUCKET_SECS);
  time_t end_aligned = (time_t)(cur_epoch + 1) * HL_BUCKET_SECS;

  uint32_t prev_rev = s_store.revision;
  memset(&s_store, 0, sizeof(s_store));
  s_store.end_time = end_aligned;
  s_store.revision = prev_rev + 1;
  refresh_effective_baselines();

  load_week_archive(now);
  load_circular_cache(cur_epoch);
  overlay_persisted_rings();
  recompute_summary_flags();
}

void hl_store_init(void) {
  hl_config_load(&s_config);
  memset(&s_store, 0, sizeof(s_store));
  hl_store_reload_from_cache();

  s_backfill_hour = 0;
  s_backfill_day = 1;
  s_backfill_active = true;
  s_cache_dirty = false;
  s_week_dirty = false;
  memset(s_rest_hist, 0, sizeof(s_rest_hist));
  s_rest_total = 0;
}

static bool hour_needs_backfill(uint8_t hours_ago) {
  if (hours_ago == 0) return true;
  int16_t end_b = (int16_t)(HL_BUCKET_COUNT - 1 - (int16_t)hours_ago * 4);
  if (end_b < 0) return false;
  int16_t start_b = (int16_t)(end_b - 3);
  if (start_b < 0) start_b = 0;
  for (int16_t b = start_b; b <= end_b; b++) {
    uint8_t f = s_store.flags[b];
    if (!(f & HL_FLAG_HAS_ACT) && !(f & HL_FLAG_HAS_HR)) {
      return true;
    }
  }
  return false;
}

static void backfill_one_past_day(uint8_t days_ago) {
  int idx = (HL_WEEK_DAYS - 1) - (int)days_ago;
  if (idx < 0 || idx >= HL_WEEK_DAYS - 1) return;
  HlDayRecord *rec = &s_week.days[idx];
  if (rec->flags != 0) return; // already populated

  time_t day_end = time_start_of_today() - (time_t)(days_ago - 1) * 86400;
  time_t day_start = day_end - 86400;
  struct tm *dt = localtime(&day_start);
  if (dt) {
    rec->day_ymd = hl_ymd_from_tm(dt);
    rec->wday = (uint8_t)dt->tm_wday;
  }

  HealthServiceAccessibilityMask m_steps = health_service_metric_accessible(HealthMetricStepCount, day_start, day_end);
  HealthServiceAccessibilityMask m_hr = health_service_metric_accessible(HealthMetricHeartRateBPM, day_start, day_end);

  int32_t steps = 0, act_sec = 0;
  bool any = false;
  if (m_steps & HealthServiceAccessibilityMaskAvailable) {
    steps = health_service_sum(HealthMetricStepCount, day_start, day_end);
    act_sec = health_service_sum(HealthMetricActiveSeconds, day_start, day_end);
    if (steps > 0 || act_sec > 0) {
      rec->steps_x10 = (uint16_t)hl_clamp32(steps / 10, 0, 65535);
      rec->active_min = (uint16_t)hl_clamp32(act_sec / 60, 0, 1440);
      rec->avg_activity = (uint8_t)hl_clamp32(steps / 120 + (act_sec / 60) / 2, 0, 100);
      rec->flags |= (HL_DAY_HAS_ACT | HL_DAY_FROM_OS);
      any = true;
    }
  }

  if (m_hr & HealthServiceAccessibilityMaskAvailable) {
    HealthValue avg_hr = health_service_aggregate_averaged(
        HealthMetricHeartRateBPM, day_start, day_end,
        HealthAggregationAvg, HealthServiceTimeScopeOnce);
    HealthValue min_hr = health_service_aggregate_averaged(
        HealthMetricHeartRateBPM, day_start, day_end,
        HealthAggregationMin, HealthServiceTimeScopeOnce);
    if (avg_hr >= 40 && avg_hr <= 200) {
      rec->avg_hr = (uint8_t)avg_hr;
      uint8_t rhr = (min_hr >= 42 && min_hr <= 95) ? (uint8_t)min_hr : s_store.effective_resting_hr;
      rec->resting_hr = rhr;
      rec->avg_stress = hl_compute_hr_stress_est((uint8_t)avg_hr, rec->avg_activity, 0,
                                                 rhr, s_config.sensitivity, NULL);
      rec->max_stress = (uint8_t)hl_clamp32((int32_t)rec->avg_stress + 18, 1, 100);
      rec->pct_calm = (rec->avg_stress <= 30) ? 65 : (rec->avg_stress <= 50) ? 35 : 15;
      rec->pct_high = (rec->avg_stress >= 65) ? 45 : (rec->avg_stress >= 45) ? 18 : 5;
      rec->flags |= (HL_DAY_HAS_HR | HL_DAY_HAS_STRESS | HL_DAY_FROM_OS);
      any = true;
    }
  }

  if (any) {
    s_week_dirty = true;
    sync_today_and_summary();
    s_store.revision++;
  }
}

bool hl_store_backfill_step(void) {
  if (!s_backfill_active) return false;

  // Phase 1: 24-hour 15-min minute history backfill (1 hour per step)
  while (s_backfill_hour < 24 && !hour_needs_backfill(s_backfill_hour)) {
    s_backfill_hour++;
  }

  if (s_backfill_hour < 24) {
    uint8_t h = s_backfill_hour++;
    time_t now = time(NULL);
    time_t t1 = s_store.end_time - (time_t)h * 3600;
    if (t1 > now) t1 = now;
    time_t t0 = t1 - 3600;

    HealthMinuteData chunk[60];
    uint32_t got = health_service_get_minute_history(chunk, 60, &t0, &t1);
    if (got == 0) return true;

    int16_t base_b = ts_to_bucket(t0, s_store.end_time);
    if (base_b < 0) base_b = 0;

    uint16_t hr_sum[6] = {0}, hr_diff_sum[6] = {0}, steps_sum[6] = {0};
    uint32_t vmc_sum[6] = {0};
    uint8_t hr_cnt[6] = {0}, hr_prev[6] = {0}, hr_diff_cnt[6] = {0}, act_cnt[6] = {0};

    for (uint32_t i = 0; i < got; i++) {
      if (chunk[i].is_invalid) continue;
      time_t rec_ts = t0 + (time_t)i * 60;
      int16_t b = ts_to_bucket(rec_ts, s_store.end_time);
      if (b < 0) continue;
      int16_t local = (int16_t)(b - base_b);
      if (local < 0 || local >= 6) continue;

      steps_sum[local] += chunk[i].steps;
      vmc_sum[local] += chunk[i].vmc;
      if (act_cnt[local] < 255) act_cnt[local]++;

      uint8_t bpm = chunk[i].heart_rate_bpm;
      if (bpm >= 40 && bpm <= 220) {
        hr_sum[local] += bpm;
        if (hr_cnt[local] < 255) hr_cnt[local]++;
        if (hr_prev[local] > 0) {
          hr_diff_sum[local] += (uint16_t)abs((int)bpm - (int)hr_prev[local]);
          if (hr_diff_cnt[local] < 255) hr_diff_cnt[local]++;
        }
        hr_prev[local] = bpm;

        if (chunk[i].steps <= 4 && chunk[i].vmc < 400 && bpm >= 40 && bpm < 140) {
          if (s_rest_hist[bpm - 40] < 255) s_rest_hist[bpm - 40]++;
          if (s_rest_total < 65000) s_rest_total++;
        }
      }
    }

    bool changed = false;
    for (int16_t l = 0; l < 6; l++) {
      int16_t b = (int16_t)(base_b + l);
      if (b < 0 || b >= HL_BUCKET_COUNT) continue;
      if (act_cnt[l] > 0) {
        uint8_t act_val = hl_compute_activity_score(steps_sum[l], vmc_sum[l], act_cnt[l]);
        s_store.activity[b] = act_val;
        s_store.flags[b] |= HL_FLAG_HAS_ACT;
        changed = true;
      }
      if (hr_cnt[l] > 0) {
        uint8_t bpm = (uint8_t)(hr_sum[l] / hr_cnt[l]);
        s_store.hr[b] = bpm;
        s_store.flags[b] |= HL_FLAG_HAS_HR;
        if (!(s_store.flags[b] & HL_FLAG_HRV_VERIFIED)) {
          uint8_t avg_delta = (hr_diff_cnt[l] > 0) ? (uint8_t)(hr_diff_sum[l] / hr_diff_cnt[l]) : 0;
          bool dampened = false;
          s_store.stress[b] = hl_compute_hr_stress_est(bpm, s_store.activity[b], avg_delta,
                                                       s_store.effective_resting_hr,
                                                       s_config.sensitivity, &dampened);
          s_store.flags[b] |= HL_FLAG_HAS_STRESS;
          if (dampened) s_store.flags[b] |= HL_FLAG_ACT_DAMPENED;
        }
        changed = true;
      }
    }

    if (changed) {
      s_cache_dirty = true;
      s_week_dirty = true;
      recompute_summary_flags();
      s_store.revision++;
    }
    return true;
  }

  // Finalize resting HR calibration once 24h backfill completes
  if (s_rest_total >= 20 && s_config.resting_hr_override == 0) {
    uint16_t target = (s_rest_total * 15) / 100;
    if (target == 0) target = 1;
    uint16_t seen = 0;
    uint8_t p15 = s_baseline.resting_hr_bpm;
    for (uint8_t k = 0; k < 100; k++) {
      seen += s_rest_hist[k];
      if (seen >= target) { p15 = (uint8_t)(40 + k); break; }
    }
    if (s_baseline.cal_samples == 0) s_baseline.resting_hr_bpm = p15;
    else s_baseline.resting_hr_bpm = (uint8_t)((s_baseline.resting_hr_bpm * 3 + p15) / 4);
    if (s_baseline.cal_samples < 60000) s_baseline.cal_samples++;
    hl_baseline_save(&s_baseline);
    refresh_effective_baselines();
    hl_store_recompute_stress_from_ram();
    s_rest_total = 0;
  }

  // Phase 2: 6-day prior OS Health backfill for Weekly View & Weekly Baseline (1 day per step)
  while (s_backfill_day < HL_WEEK_DAYS) {
    int idx = (HL_WEEK_DAYS - 1) - (int)s_backfill_day;
    if (idx >= 0 && s_week.days[idx].flags == 0) {
      backfill_one_past_day(s_backfill_day++);
      return (s_backfill_day < HL_WEEK_DAYS) || s_cache_dirty || s_week_dirty;
    }
    s_backfill_day++;
  }

  s_backfill_active = false;
  if (s_cache_dirty) hl_store_save_cache();
  else if (s_week_dirty) save_week_archive();
  return false;
}

void hl_store_recompute_stress_from_ram(void) {
  refresh_effective_baselines();
  for (uint16_t b = 0; b < HL_BUCKET_COUNT; b++) {
    uint8_t f = s_store.flags[b];
    if ((f & HL_FLAG_HAS_HR) && !(f & HL_FLAG_HRV_VERIFIED)) {
      bool dampened = false;
      s_store.stress[b] = hl_compute_hr_stress_est(s_store.hr[b], s_store.activity[b], 0,
                                                   s_store.effective_resting_hr,
                                                   s_config.sensitivity, &dampened);
      s_store.flags[b] |= HL_FLAG_HAS_STRESS;
      if (dampened) s_store.flags[b] |= HL_FLAG_ACT_DAMPENED;
      else s_store.flags[b] &= (uint8_t)~HL_FLAG_ACT_DAMPENED;
    }
  }
  recompute_summary_flags();
  s_store.revision++;
  s_cache_dirty = true;
  s_week_dirty = true;
}

void hl_store_update_steps_only(void) {
  s_store.today_steps = (uint32_t)health_service_sum_today(HealthMetricStepCount);
  sync_today_and_summary();
}

void hl_store_record_live_sample(uint8_t hr_bpm, uint8_t steps_delta, uint16_t vmc_hint) {
  time_t now = time(NULL);
  if (now >= s_store.end_time) {
    hl_store_reload_from_cache();
  }
  int16_t b = ts_to_bucket(now, s_store.end_time);
  if (b < 0) return;

  uint8_t act_val = s_store.activity[b];
  if (steps_delta > 0 || vmc_hint > 0) {
    uint8_t inc = hl_compute_activity_score(steps_delta, vmc_hint, 1);
    act_val = (uint8_t)hl_clamp32((int32_t)act_val + inc / 2, inc, 100);
    s_store.activity[b] = act_val;
    s_store.flags[b] |= HL_FLAG_HAS_ACT;
    s_store.live_activity = act_val;
    s_store.has_any_activity = true;
  }

  uint8_t stress_val = s_store.stress[b];
  if (hr_bpm >= 40 && hr_bpm <= 220) {
    s_store.hr[b] = hr_bpm;
    s_store.flags[b] |= HL_FLAG_HAS_HR;
    s_store.live_hr = hr_bpm;
    s_store.has_any_hr = true;

    if (!(s_store.flags[b] & HL_FLAG_HRV_VERIFIED)) {
      bool dampened = false;
      stress_val = hl_compute_hr_stress_est(hr_bpm, act_val, 0,
                                            s_store.effective_resting_hr,
                                            s_config.sensitivity, &dampened);
      s_store.stress[b] = stress_val;
      s_store.flags[b] |= HL_FLAG_HAS_STRESS;
      if (dampened) s_store.flags[b] |= HL_FLAG_ACT_DAMPENED;
      s_store.live_stress = stress_val;
      s_store.live_stress_verified = false;
      s_store.has_any_stress = true;
    }
  }

  s_store.today_steps = (uint32_t)health_service_sum_today(HealthMetricStepCount);
  sync_today_and_summary();
  s_store.revision++;
  s_cache_dirty = true;
  s_week_dirty = true;

  LiveSampleEntry e = {
    .timestamp = (uint32_t)now,
    .hr_bpm = (hr_bpm >= 40 && hr_bpm <= 220) ? hr_bpm : 0,
    .activity = act_val,
    .stress = stress_val,
    .flags = (uint8_t)(s_store.flags[b] & (HL_FLAG_HAS_ACT | HL_FLAG_HAS_HR | HL_FLAG_HAS_STRESS)),
  };
  append_live_ring(&e);
}

void hl_store_record_hrv_scan(uint8_t stress, uint8_t hr_bpm, uint8_t rmssd_ms,
                              bool from_worker, bool is_baseline_cal) {
  time_t now = time(NULL);
  HrvLogEntry entry = {
    .timestamp = (uint32_t)now,
    .stress = stress,
    .hr_bpm = hr_bpm,
    .rmssd_ms = rmssd_ms,
    .flags = (uint8_t)(HL_ENTRY_FLAG_VERIFIED_HRV |
                       (from_worker ? HL_ENTRY_FLAG_FROM_WORKER : 0) |
                       (is_baseline_cal ? HL_ENTRY_FLAG_BASELINE_CAL : 0)),
  };
  append_hrv_ring(&entry);

  s_baseline.last_scan_ts = (uint32_t)now;
  s_baseline.last_verified_stress = stress;
  if (is_baseline_cal && rmssd_ms >= 15 && rmssd_ms <= 150) {
    s_baseline.baseline_rmssd_ms = (uint8_t)((s_baseline.baseline_rmssd_ms * 4 + rmssd_ms) / 5);
    if (s_baseline.cal_samples < 60000) s_baseline.cal_samples++;
  }
  hl_baseline_save(&s_baseline);
  refresh_effective_baselines();

  int16_t b = ts_to_bucket(now, s_store.end_time);
  if (b >= 0) {
    s_store.stress[b] = stress;
    s_store.flags[b] |= (HL_FLAG_HAS_STRESS | HL_FLAG_HRV_VERIFIED);
    if (hr_bpm >= 40 && hr_bpm <= 220) {
      s_store.hr[b] = hr_bpm;
      s_store.flags[b] |= HL_FLAG_HAS_HR;
      s_store.live_hr = hr_bpm;
      s_store.has_any_hr = true;
    }
    s_store.live_stress = stress;
    s_store.live_rmssd_ms = rmssd_ms;
    s_store.live_stress_verified = true;
    s_store.has_any_stress = true;
    sync_today_and_summary();
    s_store.revision++;
    hl_store_save_cache();
  }
}

uint8_t hl_get_bucket_value(const HlDataStore *st, HlGraphType graph, uint16_t idx, bool *out_valid) {
  if (!st || idx >= HL_BUCKET_COUNT) {
    if (out_valid) *out_valid = false;
    return 0;
  }
  uint8_t f = st->flags[idx];
  switch (graph) {
    case HL_GRAPH_STRESS:
      if (out_valid) *out_valid = (f & HL_FLAG_HAS_STRESS) != 0;
      return st->stress[idx];
    case HL_GRAPH_HR:
      if (out_valid) *out_valid = (f & HL_FLAG_HAS_HR) != 0;
      return st->hr[idx];
    case HL_GRAPH_ACTIVITY:
      if (out_valid) *out_valid = (f & HL_FLAG_HAS_ACT) != 0;
      return st->activity[idx];
    default:
      if (out_valid) *out_valid = false;
      return 0;
  }
}

void hl_format_short_time(time_t ts, char *buf, size_t len) {
  struct tm *t = localtime(&ts);
  if (!t) {
    snprintf(buf, len, "--");
    return;
  }
  if (clock_is_24h_style()) {
    snprintf(buf, len, "%02d:%02d", t->tm_hour, t->tm_min);
  } else {
    int h = t->tm_hour % 12;
    if (h == 0) h = 12;
    char ap = (t->tm_hour >= 12) ? 'p' : 'a';
    snprintf(buf, len, "%d:%02d%c", h, t->tm_min, ap);
  }
}

void hl_format_axis_time(time_t ts, bool is_now, char *buf, size_t len) {
  if (is_now) {
    snprintf(buf, len, "Now");
    return;
  }
  struct tm *t = localtime(&ts);
  if (!t) {
    snprintf(buf, len, "--");
    return;
  }
  if (clock_is_24h_style()) {
    snprintf(buf, len, "%02d:%02d", t->tm_hour, t->tm_min);
  } else {
    int h = t->tm_hour % 12;
    if (h == 0) h = 12;
    char ap = (t->tm_hour >= 12) ? 'p' : 'a';
    if (t->tm_min == 0) snprintf(buf, len, "%d%c", h, ap);
    else snprintf(buf, len, "%d:%02d%c", h, t->tm_min, ap);
  }
}

void hl_format_delta(int16_t delta_pct, bool include_wk, char *buf, size_t len) {
  if (delta_pct == HL_DELTA_NONE) {
    buf[0] = '\0';
    return;
  }
  if (delta_pct == 0) {
    snprintf(buf, len, include_wk ? "=wk" : "0%%");
  } else if (delta_pct > 0) {
    snprintf(buf, len, include_wk ? "+%d%% wk" : "+%d%%", (int)delta_pct);
  } else {
    snprintf(buf, len, include_wk ? "%d%% wk" : "%d%%", (int)delta_pct);
  }
}

const char *hl_wday_short(uint8_t wday) {
  static const char *names[7] = { "Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat" };
  return names[wday % 7];
}

const char *hl_wday_letter(uint8_t wday) {
  static const char *ltrs[7] = { "S", "M", "T", "W", "T", "F", "S" };
  return ltrs[wday % 7];
}

const char *hl_stress_label(uint8_t stress) {
  if (stress <= 28) return "Calm";
  if (stress <= 52) return "Steady";
  if (stress <= 74) return "Tense";
  return "High";
}

GColor hl_graph_color(HlGraphType graph) {
  switch (graph) {
    case HL_GRAPH_STRESS:   return GColorTiffanyBlue;        // Teal (#00AAAA)
    case HL_GRAPH_HR:       return GColorDarkCandyAppleRed;  // Red (#AA0000)
    case HL_GRAPH_ACTIVITY: return GColorDarkGreen;          // Forest Green (#005500)
    default:                return GColorTiffanyBlue;
  }
}

GColor hl_graph_fill_tint(HlGraphType graph) {
  switch (graph) {
    case HL_GRAPH_STRESS:   return GColorCadetBlue;  // Soft Teal 50/50 dither ~= 30%
    case HL_GRAPH_HR:       return GColorRoseVale;   // Soft Red 50/50 dither ~= 30%
    case HL_GRAPH_ACTIVITY: return GColorMayGreen;   // Soft Forest Green 50/50 dither ~= 30%
    default:                return GColorCadetBlue;
  }
}

GColor hl_page_color(HlPageType page) {
  switch (page) {
    case HL_PAGE_STRESS:   return GColorTiffanyBlue;
    case HL_PAGE_HEART:    return GColorDarkCandyAppleRed;
    case HL_PAGE_ACTIVITY: return GColorDarkGreen;
    case HL_PAGE_DAILY:    return GColorWindsorTan;    // Bronze (#AA5500)
    case HL_PAGE_WEEKLY:   return GColorCobaltBlue;    // Cobalt Blue (#0055AA)
    default:               return GColorTiffanyBlue;
  }
}

GColor hl_accent_gcolor(uint8_t color8) {
  uint8_t norm = (uint8_t)(color8 | 0xC0);
  if (norm == 0xC0 || norm == 0xFF) return GColorFromRGB(0xAA, 0x00, 0x00);
  return (GColor){ .argb = norm };
}
