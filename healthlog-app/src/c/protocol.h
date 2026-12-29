#pragma once

#include <stdint.h>
#include <stdbool.h>
#include <stdlib.h>
#include <time.h>

// AppMessage dictionary keys (uint32_t) - must match HealthLogProtocol.kt
#define HL_KEY_MSG_TYPE               1
#define HL_KEY_ACCENT_COLOR8          2
#define HL_KEY_DEFAULT_WINDOW_HRS     3
#define HL_KEY_SENSITIVITY            4
#define HL_KEY_RESTING_HR_OVERRIDE    5
#define HL_KEY_BASELINE_RMSSD_OVRD    6
#define HL_KEY_BG_WORKER_ENABLED      7
#define HL_KEY_HRV_SCAN_COOLDOWN_MIN  8
#define HL_KEY_WATCH_STATUS_FLAGS     9
#define HL_KEY_WATCH_RESTING_HR       10
#define HL_KEY_WATCH_RMSSD_MS         11
#define HL_KEY_WATCH_LAST_STRESS      12

// Opcodes
#define HL_MSG_W2P_INIT               1
#define HL_MSG_P2W_CONFIG             10

// Status flags (watch -> phone)
#define HL_STATUS_WORKER_RUNNING      (1 << 0)
#define HL_STATUS_HAS_CALIBRATION     (1 << 1)

// Sensitivity levels
#define HL_SENS_CALM                  0
#define HL_SENS_BALANCED              1
#define HL_SENS_SENSITIVE             2

// Default settings (v2 enables background VitalGauge profiler by default)
#define HL_CONFIG_VERSION             2

// Cross-platform color palette (vivid colors on color watches; crisp B&W on diorite/flint)
#ifdef PBL_COLOR
#define HL_INK         GColorFromRGB(0x0C, 0x09, 0x10)
#define HL_PARCH_SOLID GColorFromRGB(0xF7, 0xE5, 0xCA)
#define HL_GRAY_DARK   GColorDarkGray
#define HL_GRAY_LIGHT  GColorLightGray
#define HL_TEAL        GColorTiffanyBlue
#define HL_CADET       GColorCadetBlue
#define HL_RED         GColorDarkCandyAppleRed
#define HL_ROSE        GColorRoseVale
#define HL_TAN         GColorWindsorTan
#define HL_GREEN       GColorDarkGreen
#define HL_GREEN_TINT  GColorMayGreen
#define HL_BLUE        GColorCobaltBlue
#else
#define HL_INK         GColorBlack
#define HL_PARCH_SOLID GColorWhite
#define HL_GRAY_DARK   GColorBlack
#define HL_GRAY_LIGHT  GColorBlack
#define HL_TEAL        GColorBlack
#define HL_CADET       GColorBlack
#define HL_RED         GColorBlack
#define HL_ROSE        GColorBlack
#define HL_TAN         GColorBlack
#define HL_GREEN       GColorBlack
#define HL_GREEN_TINT  GColorBlack
#define HL_BLUE        GColorBlack
#endif
#define HL_CACHE_VERSION              1
#define HL_WEEK_VERSION               1
#define HL_DEFAULT_ACCENT_COLOR8      0xE0  // Crimson (#AA0000)
#define HL_DEFAULT_WINDOW_HRS         6
#define HL_WINDOW_7D_HRS              168   // Sentinel for 7d Weekly View inside graphs
#define HL_DEFAULT_SENSITIVITY        HL_SENS_BALANCED
#define HL_DEFAULT_RESTING_HR         65
#define HL_DEFAULT_BASELINE_RMSSD     45
#define HL_DEFAULT_BG_WORKER_ENABLED  1
#define HL_DEFAULT_COOLDOWN_MIN       30

// Shared 24h 15-minute circular profile cache (96 * 4 B = 384 B total across 2 persist keys)
#define HL_SLOT_SECS                  900   // 15 minutes per slot
#define HL_SLOT_COUNT                 96    // 24 hours = 96 * 15 min
#define HL_CACHE_HALF                 48    // 48 * 4 B = 192 B (<= 256 B persist limit)
#define HL_WEEK_DAYS                  7

// Bucket flags (shared between cache, worker, and foreground store)
#define HL_FLAG_HAS_HR                (1 << 0)
#define HL_FLAG_HAS_ACT               (1 << 1)
#define HL_FLAG_HAS_STRESS            (1 << 2)
#define HL_FLAG_HRV_VERIFIED          (1 << 3)
#define HL_FLAG_ACT_DAMPENED          (1 << 4)

// Daily archive record flags
#define HL_DAY_HAS_STRESS             (1 << 0)
#define HL_DAY_HAS_HR                 (1 << 1)
#define HL_DAY_HAS_ACT                (1 << 2)
#define HL_DAY_FROM_OS                (1 << 3)

// Persist keys (each chunk strictly <= 200 bytes; Pebble max is 256)
#define HL_PERSIST_CONFIG             100
#define HL_PERSIST_BASELINE           101
#define HL_PERSIST_HRV_META           102
#define HL_PERSIST_LIVE_META          103
#define HL_PERSIST_CACHE_META         104
#define HL_PERSIST_WEEK               105   // 128 B (7-day rolling archive)
#define HL_PERSIST_HRV_CHUNK_BASE     110  // 110..113 (4 chunks)
#define HL_PERSIST_LIVE_CHUNK_BASE    120  // 120..121 (2 chunks)
#define HL_PERSIST_CACHE_0            130  // slots 0..47 (192 B)
#define HL_PERSIST_CACHE_1            131  // slots 48..95 (192 B)

#define HL_HRV_CHUNKS                 4
#define HL_HRV_PER_CHUNK              24
#define HL_HRV_MAX_ENTRIES            (HL_HRV_CHUNKS * HL_HRV_PER_CHUNK)  // 96

#define HL_LIVE_CHUNKS                2
#define HL_LIVE_PER_CHUNK             24
#define HL_LIVE_MAX_ENTRIES           (HL_LIVE_CHUNKS * HL_LIVE_PER_CHUNK) // 48

// Entry flags
#define HL_ENTRY_FLAG_VERIFIED_HRV    (1 << 0)
#define HL_ENTRY_FLAG_BASELINE_CAL    (1 << 1)
#define HL_ENTRY_FLAG_FROM_WORKER     (1 << 2)

// Worker -> Foreground app message types
#define HL_WORKER_MSG_HRV_SAVED       1

typedef struct __attribute__((packed)) {
  uint8_t version;
  uint8_t accent_color8;
  uint8_t default_window_hrs;
  uint8_t sensitivity;
  uint8_t resting_hr_override;      // 0 = auto, else 45..95
  uint8_t baseline_rmssd_override;  // 0 = auto, else 20..100
  uint8_t bg_worker_enabled;        // 0 = off, 1 = on
  uint8_t hrv_scan_cooldown_min;    // 15, 30, 60
} HealthLogConfig;

typedef struct __attribute__((packed)) {
  uint8_t version;
  uint8_t resting_hr_bpm;
  uint8_t baseline_rmssd_ms;
  uint8_t last_verified_stress;
  uint32_t last_scan_ts;
  uint16_t cal_samples;
} HealthLogBaseline;

typedef struct __attribute__((packed)) {
  uint8_t stress;
  uint8_t hr;
  uint8_t activity;
  uint8_t flags;
} HlCacheSlot;  // 4 bytes * 48 = 192 bytes per persist chunk

typedef struct __attribute__((packed)) {
  uint8_t version;
  uint8_t reserved;
  uint16_t populated_cnt;
  uint32_t end_epoch;        // now / HL_SLOT_SECS
  uint32_t last_backfill_ts;
} HlCacheMeta;

typedef struct __attribute__((packed)) {
  uint32_t day_ymd;      // e.g. 20261224
  uint8_t wday;          // 0=Sun..6=Sat
  uint8_t avg_stress;
  uint8_t max_stress;
  uint8_t avg_hr;
  uint8_t resting_hr;
  uint8_t avg_activity;
  uint8_t avg_rmssd;
  uint8_t pct_calm;
  uint8_t pct_high;
  uint8_t flags;
  uint16_t steps_x10;    // steps / 10 (max 655,350)
  uint16_t active_min;
} HlDayRecord;           // 18 bytes

typedef struct __attribute__((packed)) {
  uint8_t version;
  uint8_t reserved;
  HlDayRecord days[HL_WEEK_DAYS]; // days[0] = 6 days ago .. days[6] = today
} HlWeekArchive;                  // 128 bytes (<= 256 B persist limit)

typedef struct __attribute__((packed)) {
  uint8_t version;
  uint8_t write_idx;  // 0..HL_HRV_MAX_ENTRIES-1
  uint8_t count;      // 0..HL_HRV_MAX_ENTRIES
  uint8_t reserved;
} HrvLogMeta;

typedef struct __attribute__((packed)) {
  uint32_t timestamp;
  uint8_t stress;
  uint8_t hr_bpm;
  uint8_t rmssd_ms;
  uint8_t flags;
} HrvLogEntry;  // 8 bytes * 24 = 192 bytes per persist chunk

typedef struct __attribute__((packed)) {
  uint8_t version;
  uint8_t write_idx;  // 0..HL_LIVE_MAX_ENTRIES-1
  uint8_t count;      // 0..HL_LIVE_MAX_ENTRIES
  uint8_t reserved;
} LiveRingMeta;

typedef struct __attribute__((packed)) {
  uint32_t timestamp;
  uint8_t hr_bpm;
  uint8_t activity;
  uint8_t stress;
  uint8_t flags;
} LiveSampleEntry;  // 8 bytes * 24 = 192 bytes per persist chunk

static inline uint32_t hl_isqrt32(uint32_t n) {
  uint32_t res = 0;
  uint32_t bit = (uint32_t)1 << 30;
  while (bit > n) bit >>= 2;
  while (bit != 0) {
    if (n >= res + bit) {
      n -= res + bit;
      res = (res >> 1) + bit;
    } else {
      res >>= 1;
    }
    bit >>= 2;
  }
  return res;
}

static inline int32_t hl_clamp32(int32_t v, int32_t lo, int32_t hi) {
  if (v < lo) return lo;
  if (v > hi) return hi;
  return v;
}

static inline uint8_t hl_clamp_window_hrs(uint8_t hrs) {
  if (hrs >= 100) return HL_WINDOW_7D_HRS;
  if (hrs <= 3) return 3;
  if (hrs <= 6) return 6;
  if (hrs <= 12) return 12;
  return 24;
}

static inline uint32_t hl_ymd_from_tm(const struct tm *t) {
  if (!t) return 0;
  return (uint32_t)(t->tm_year + 1900) * 10000U +
         (uint32_t)(t->tm_mon + 1) * 100U +
         (uint32_t)t->tm_mday;
}

// Pure integer Gregorian YYYYMMDD -> days since Unix epoch (no libc TZ quirks)
static inline int32_t hl_ymd_to_daynum(uint32_t ymd) {
  int32_t y = (int32_t)(ymd / 10000U);
  int32_t m = (int32_t)((ymd / 100U) % 100U);
  int32_t d = (int32_t)(ymd % 100U);
  if (y < 1970 || m < 1 || m > 12 || d < 1 || d > 31) return -1;
  y -= (m <= 2) ? 1 : 0;
  int32_t era = (y >= 0 ? y : y - 399) / 400;
  int32_t yoe = y - era * 400;
  int32_t doy = (153 * (m + (m > 2 ? -3 : 9)) + 2) / 5 + d - 1;
  int32_t doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
  return era * 146097 + doe - 719468;
}

static inline uint8_t hl_clamp_cooldown_min(uint8_t mins) {
  if (mins <= 15) return 15;
  if (mins <= 30) return 30;
  return 60;
}

static inline uint8_t hl_compute_activity_score(uint32_t total_steps, uint32_t total_vmc,
                                                uint16_t minutes) {
  if (minutes == 0) return 0;
  uint32_t avg_steps = total_steps / minutes;
  uint32_t avg_vmc = total_vmc / minutes;
  int32_t score = (int32_t)((avg_steps * 55) / 60 + (avg_vmc * 45) / 1800);
  if (score == 0 && (total_steps > 0 || total_vmc > 60)) {
    score = 2;
  }
  return (uint8_t)hl_clamp32(score, 0, 100);
}

static inline uint8_t hl_compute_hr_stress_est(uint8_t hr_bpm, uint8_t activity,
                                               uint8_t avg_delta, uint8_t resting_hr,
                                               uint8_t sensitivity, bool *out_dampened) {
  if (resting_hr < 40) resting_hr = HL_DEFAULT_RESTING_HR;
  int32_t expected_hr = (int32_t)resting_hr + ((int32_t)activity * 45) / 100;
  int32_t excess_hr = (int32_t)hr_bpm - expected_hr;
  int32_t base = 18 + (excess_hr * 24) / 10;

  // Stationary beat-to-beat instability heuristic (proxy for reduced vagal tone)
  if (activity < 30 && avg_delta > 0) {
    if (avg_delta >= 7) base += 8;
    else if (avg_delta >= 4) base += 4;
    else if (avg_delta <= 1 && excess_hr <= 2) base -= 4;
  }

  bool dampened = false;
  if (activity >= 55) {
    base = (base * 45 + 22 * 55) / 100;
    dampened = true;
  }
  if (out_dampened) *out_dampened = dampened;

  int32_t scale = (sensitivity == HL_SENS_CALM) ? 85 :
                  (sensitivity == HL_SENS_SENSITIVE) ? 118 : 100;
  base = (base * scale) / 100;
  return (uint8_t)hl_clamp32(base, 1, 100);
}

// VitalGauge-style HRV + stationary HR composite stress score (1..100).
static inline uint8_t hl_compute_hrv_stress(uint16_t rmssd_ms, uint8_t hr_bpm,
                                            uint8_t resting_hr, uint8_t baseline_rmssd,
                                            uint8_t sensitivity) {
  if (baseline_rmssd < 15) baseline_rmssd = HL_DEFAULT_BASELINE_RMSSD;
  if (resting_hr < 40) resting_hr = HL_DEFAULT_RESTING_HR;

  int32_t hrv_drop_pct = ((int32_t)baseline_rmssd - (int32_t)rmssd_ms) * 100 / (int32_t)baseline_rmssd;
  hrv_drop_pct = hl_clamp32(hrv_drop_pct, -35, 100);
  int32_t hrv_score = hl_clamp32(24 + (hrv_drop_pct * 82) / 100, 5, 100);

  int32_t hr_excess = (hr_bpm > resting_hr) ? ((int32_t)hr_bpm - (int32_t)resting_hr) : 0;
  int32_t hr_score = hl_clamp32(15 + (hr_excess * 22) / 10, 5, 100);

  int32_t composite = (hrv_score * 65 + hr_score * 35) / 100;
  int32_t scale = (sensitivity == HL_SENS_CALM) ? 85 :
                  (sensitivity == HL_SENS_SENSITIVE) ? 118 : 100;
  composite = (composite * scale) / 100;
  return (uint8_t)hl_clamp32(composite, 1, 100);
}
