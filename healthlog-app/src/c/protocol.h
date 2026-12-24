#pragma once

#include <stdint.h>
#include <stdbool.h>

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

// Default settings
#define HL_CONFIG_VERSION             1
#define HL_DEFAULT_ACCENT_COLOR8      0xE0  // Crimson (#AA0000)
#define HL_DEFAULT_WINDOW_HRS         6
#define HL_DEFAULT_SENSITIVITY        HL_SENS_BALANCED
#define HL_DEFAULT_RESTING_HR         65
#define HL_DEFAULT_BASELINE_RMSSD     45
#define HL_DEFAULT_COOLDOWN_MIN       30

// Persist keys (each chunk strictly <= 200 bytes; Pebble max is 256)
#define HL_PERSIST_CONFIG             100
#define HL_PERSIST_BASELINE           101
#define HL_PERSIST_HRV_META           102
#define HL_PERSIST_HRV_CHUNK_BASE     110  // 110..113 (4 chunks)
#define HL_PERSIST_LIVE_META          103
#define HL_PERSIST_LIVE_CHUNK_BASE    120  // 120..121 (2 chunks)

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
  if (hrs <= 3) return 3;
  if (hrs <= 6) return 6;
  if (hrs <= 12) return 12;
  return 24;
}

static inline uint8_t hl_clamp_cooldown_min(uint8_t mins) {
  if (mins <= 15) return 15;
  if (mins <= 30) return 30;
  return 60;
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
