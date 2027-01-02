#pragma once

#include <pebble.h>
#include <stdbool.h>
#include <stdint.h>

#define SOT_CONFIG_MAGIC   0x534F5432UL  // "SOT2"
#define SOT_CONFIG_VERSION 2

// Row data type indices (exact match to Slides of Time config.html)
enum {
  ROW_RAND = 0,
  ROW_YEAR = 1,
  ROW_DATE = 2,
  ROW_TIME = 3,
  ROW_TEMP = 4,
  ROW_BAT_RIGHT = 5,
  ROW_BAT_LEFT = 6,
  ROW_BAT_TEMP = 7,
  ROW_BAT_CW = 8,
  ROW_CW_RIGHT = 9,
  ROW_CW_LEFT = 10,
  ROW_CW_TEMP = 11,
  ROW_CW_BAT = 12,
  ROW_SPLASH = 13,
  ROW_HEARTS = 14,
  ROW_DUAL_TEMP = 15,
  ROW_CTZ1 = 16,
  ROW_CTZ2 = 17,
  ROW_MONTH_YEAR = 18,
  ROW_EMPTY = 19,
  ROW_CW_WDAY_NUM = 20,
  ROW_CW_SEC = 21,
  ROW_TEMP_SEC = 22,
  ROW_STEPS = 23,
  ROW_DISTANCE = 24,
  ROW_ACTIVE_TIME = 25,
  ROW_ACTIVE_HR = 26,
  ROW_HL_STRESS = 27,
  ROW_HL_HR = 28,
  ROW_HL_ACTIVITY = 29,
  ROW_FOODVISOR = 30,
  ROW_TYPE_COUNT = 31
};

// Highlight modes (Color platforms)
enum {
  HL_COLOR_NONE = 0,
  HL_COLOR_SINGLE = 1,
  HL_COLOR_DITHERED = 2,
  HL_COLOR_BOX = 3,
  HL_COLOR_STRIPES = 4,
  HL_COLOR_BOLD_BOX = 5,
  HL_COLOR_SMOOTH_GRAD_V2 = 6,
  HL_COLOR_SMOOTH_GRAD_H2 = 7,
  HL_COLOR_DITH_GRAD_V2 = 8,
  HL_COLOR_DITH_GRAD_H2 = 9,
  HL_COLOR_RAINBOW = 10,
  HL_COLOR_SMOOTH_GRAD_V3 = 11,
  HL_COLOR_SMOOTH_GRAD_H3 = 12,
  HL_COLOR_DITH_GRAD_V3 = 13,
  HL_COLOR_DITH_GRAD_H3 = 14,
  HL_COLOR_TWO_STRIPES = 15,
  HL_COLOR_THREE_STRIPES = 16,
  HL_COLOR_BOLD_STRIPES_2 = 17,
  HL_COLOR_BOLD_STRIPES_3 = 18,
  HL_COLOR_DIAG_STRIPES_2 = 19,
  HL_COLOR_DIAG_STRIPES_3 = 20,
  HL_COLOR_TWO_COLS = 21,
  HL_COLOR_THREE_COLS = 22
};

// Highlight modes (Monochrome platforms: aplite/diorite/flint)
enum {
  HL_BW_NONE = 0,
  HL_BW_INVERTED = 1,
  HL_BW_GRAY = 2,
  HL_BW_BOX = 3,
  HL_BW_STRIPES = 4,
  HL_BW_DARK_GRAY = 5
};

// Invert black & white options
enum {
  INVERT_DISABLED = 0,
  INVERT_EVERYTHING = 1,
  INVERT_WITHOUT_HL = 2,
  INVERT_HL_ONLY = 3
};

// Animation limits
enum {
  ANIM_EVERY_CHANGE = 0,
  ANIM_MORE_THAN_1_COL = 1,
  ANIM_MORE_THAN_2_COLS = 2,
  ANIM_ALL_COLS = 3,
  ANIM_NONE = 4,
  ANIM_STARTUP_ONLY = 5,
  ANIM_TAP_ONLY = 6,
  ANIM_STARTUP_AND_TAP = 7
};

// Animation easing types
enum {
  ANIM_EASE_IN_OUT = 0,
  ANIM_EASE_IN = 1,
  ANIM_EASE_OUT = 2,
  ANIM_LINEAR = 3
};

// Tapping effects
enum {
  TAP_NONE = 0,
  TAP_SCRAMBLE = 1,
  TAP_SHOW_HINTS = 2,
  TAP_SHORT_ANIM = 3,
  TAP_LONG_ANIM = 4,
  TAP_SHOW_SPLASH = 5
};

// Vibration patterns
enum {
  VIBE_NONE = 0,
  VIBE_SHORT = 1,
  VIBE_LONG = 2,
  VIBE_DOUBLE = 3,
  VIBE_HEARTBEAT = 4,
  VIBE_HALFBEAT = 5
};

// Schedule / Sleep modes
enum {
  DND_DISABLED = 0,
  DND_NO_VIBE = 1,
  DND_NO_ANIM = 2,
  DND_NO_VIBE_NO_ANIM = 3
};

// BT loss alert modes
enum {
  BT_ALERT_NONE = 0,
  BT_ALERT_ICON = 1,
  BT_ALERT_INVERT = 2,
  BT_ALERT_INVERT_WOH = 3,
  BT_ALERT_INVERT_HO = 4
};

// Date formats
enum {
  DATE_DDMM = 0,
  DATE_MMDD = 1,
  DATE_WDDD = 2,
  DATE_DNDD = 3
};

// Side columns (round watches)
enum {
  SIDECOLS_GRAY = 0,
  SIDECOLS_WHITE = 1,
  SIDECOLS_OFF = 2
};

// Skin / font size
enum {
  SKIN_NORMAL = 0,
  SKIN_LARGE = 1
};

// Health units & overflow
enum {
  HU_METERS = 0,
  HU_YARDS = 1,
  HU_KM = 2,
  HU_MILES = 3
};

enum {
  HO_LONGER_UNIT = 0,
  HO_SHIFT = 1,
  HO_WRAP = 2
};

typedef struct {
  uint32_t magic;
  uint16_t version;

  // Screens
  uint8_t rows[5];
  char splash[5][4]; // 0-terminated or 4 ASCII chars (0 = random)
  uint8_t skin;      // 0 normal, 1 large
  uint8_t sans_serif;
  uint8_t display_side_cols;

  // Animation
  uint8_t animation_threshold;
  uint16_t animation_speed;
  uint8_t animation_type;
  uint8_t disable_anim_low_bat;
  uint8_t skip_splash;
  uint8_t bt_loss_no_anim;

  // Highlighting
  uint8_t highlight_mode;
  uint32_t highlight_color;
  uint32_t highlight_color_2;
  uint32_t highlight_color_3;
  uint8_t dither_percent;
  uint8_t invert_screen;

  // Tapping
  uint8_t tapping_effect;
  uint16_t tapping_timeout;

  // Date & Time
  uint8_t date_format;
  uint8_t first_week_day; // 0=Sun, 1=Sat, ..., 6=Mon
  uint8_t time_format;    // 0=watch, 1=24h, 2=12h
  int16_t tz_offset_min;
  uint8_t is_dst;
  int16_t custom_tz_1;
  uint8_t custom_tf_1;
  uint8_t custom_dst_1;
  int16_t custom_tz_2;
  uint8_t custom_tf_2;
  uint8_t custom_dst_2;

  // Weather & Hearts
  uint8_t temp_unit; // 0=C, 1=F
  uint16_t temp_update_interval;
  uint16_t temp_cache_interval;
  uint16_t hearts_update_interval;
  uint8_t hearts_vibe;

  // Pebble Health
  uint8_t health_update;
  uint8_t health_units;
  uint8_t health_overflow;
  uint8_t health_sleep;

  // Other / Alerts
  uint8_t language;
  uint8_t permanent_hints;
  uint8_t bt_icon;
  uint8_t bt_vibe;
  uint8_t bt_reconnect_vibe;
  uint8_t bat_format; // 0=x/10, 1=%
  uint8_t bat_icon;
  uint8_t bat_vibe;
  uint8_t vibrate_hourly;
  uint8_t no_vibe_charging;
  uint8_t no_vibe_period;
  uint8_t no_vibe_start_h;
  uint8_t no_vibe_start_m;
  uint8_t no_vibe_stop_h;
  uint8_t no_vibe_stop_m;

  // Row Vertical Sizing (%) & Spacing (px at 228px height)
  uint8_t row_vsize_center;   // 50..130, default 100
  uint8_t row_vsize_mid;      // 50..130, default 96
  uint8_t row_vsize_edge;     // 50..130, default 88
  uint8_t row_vspace_center;  // 0..30, default 8 (highlight pad above/below center row)
  uint8_t row_vspace_mid;     // 0..30, default 14 (gap between highlight band & mid rows)
  uint8_t row_vspace_edge;    // 0..30, default 14 (gap between mid & edge rows)
} SotConfig;

typedef struct {
  int32_t temp_c_x100;
  uint32_t temp_timestamp;
  bool has_temp;
  int32_t hearts_value;
  uint32_t hearts_timestamp;
  bool has_hearts;
  int32_t foodvisor_kcal;
  uint32_t foodvisor_timestamp;
  bool has_foodvisor;
  uint8_t hl_stress;
  uint32_t hl_stress_timestamp;
  bool has_hl_stress;
  uint8_t hl_resting_hr;
  uint8_t hl_sensitivity;
} SotRuntimeCache;

void sot_config_init(SotConfig *cfg, SotRuntimeCache *cache);
void sot_config_save(const SotConfig *cfg);
void sot_cache_save(const SotRuntimeCache *cache);
bool sot_config_apply_inbox(DictionaryIterator *iter, SotConfig *cfg, SotRuntimeCache *cache,
                            bool *out_hearts_changed, bool *out_needs_weather);

bool sot_is_dnd_active(const SotConfig *cfg, const struct tm *t, uint8_t dnd_flag_type);
bool sot_is_sleeping_suppressed(const SotConfig *cfg, uint8_t flag_type);
bool sot_can_vibrate(const SotConfig *cfg, const struct tm *t, bool charging);
bool sot_can_animate(const SotConfig *cfg, const struct tm *t, bool bt_connected, uint8_t bat_pct);
void sot_play_vibe(uint8_t pattern);
bool sot_has_seconds_row(const SotConfig *cfg);
bool sot_has_temp_row(const SotConfig *cfg);
bool sot_has_hearts_row(const SotConfig *cfg);
bool sot_has_health_row(const SotConfig *cfg);
bool sot_has_foodvisor_row(const SotConfig *cfg);
bool sot_has_healthlog_row(const SotConfig *cfg);
