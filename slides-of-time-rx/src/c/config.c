#include "config.h"
#include <string.h>

#define PERSIST_KEY_CONFIG 1
#define PERSIST_KEY_CACHE  2

static uint32_t tuple_u32(const Tuple *t) {
  if (!t) return 0;
  switch (t->type) {
    case TUPLE_UINT:
      if (t->length == 1) return t->value->uint8;
      if (t->length == 2) return t->value->uint16;
      return t->value->uint32;
    case TUPLE_INT:
      if (t->length == 1) return (uint32_t)(int32_t)t->value->int8;
      if (t->length == 2) return (uint32_t)(int32_t)t->value->int16;
      return (uint32_t)t->value->int32;
    default:
      return 0;
  }
}

static int32_t tuple_i32(const Tuple *t) {
  if (!t) return 0;
  switch (t->type) {
    case TUPLE_INT:
      if (t->length == 1) return (int32_t)t->value->int8;
      if (t->length == 2) return (int32_t)t->value->int16;
      return t->value->int32;
    case TUPLE_UINT:
      if (t->length == 1) return (int32_t)t->value->uint8;
      if (t->length == 2) return (int32_t)t->value->uint16;
      return (int32_t)t->value->uint32;
    default:
      return 0;
  }
}

static void set_defaults(SotConfig *cfg) {
  memset(cfg, 0, sizeof(*cfg));
  cfg->magic = SOT_CONFIG_MAGIC;
  cfg->version = SOT_CONFIG_VERSION;

  cfg->rows[0] = ROW_RAND;
  cfg->rows[1] = ROW_DATE;
  cfg->rows[2] = ROW_TIME;
  cfg->rows[3] = ROW_YEAR;
  cfg->rows[4] = ROW_RAND;

  // Exact default splash: "IT'S" / "TIME"
  cfg->splash[1][0] = 'I';
  cfg->splash[1][1] = 'T';
  cfg->splash[1][2] = '\'';
  cfg->splash[1][3] = 'S';
  cfg->splash[2][0] = 'T';
  cfg->splash[2][1] = 'I';
  cfg->splash[2][2] = 'M';
  cfg->splash[2][3] = 'E';

  cfg->skin = SKIN_NORMAL;
  cfg->sans_serif = 0;
  cfg->display_side_cols = SIDECOLS_GRAY;

  cfg->animation_threshold = ANIM_EVERY_CHANGE;
  cfg->animation_speed = 150;
  cfg->animation_type = ANIM_EASE_OUT;
  cfg->disable_anim_low_bat = 0;
  cfg->skip_splash = 0;
  cfg->bt_loss_no_anim = 0;

  cfg->highlight_mode = PBL_IF_COLOR_ELSE(HL_COLOR_SINGLE, HL_BW_GRAY);
  cfg->highlight_color = 0x0000FF;   // Blue
  cfg->highlight_color_2 = 0xFF0000; // Red
  cfg->highlight_color_3 = 0x00FF00; // Green
  cfg->dither_percent = 50;
  cfg->invert_screen = INVERT_DISABLED;

  cfg->tapping_effect = TAP_NONE;
  cfg->tapping_timeout = 5000;

  cfg->date_format = DATE_MMDD;
  cfg->first_week_day = 0; // Sunday
  cfg->time_format = 0;    // Watch settings
  cfg->tz_offset_min = 0;
  cfg->is_dst = 0;
  cfg->custom_tz_1 = 0;
  cfg->custom_tf_1 = 1;
  cfg->custom_dst_1 = 0;
  cfg->custom_tz_2 = 0;
  cfg->custom_tf_2 = 0;
  cfg->custom_dst_2 = 0;

  cfg->temp_unit = 1; // F
  cfg->temp_update_interval = 30;
  cfg->temp_cache_interval = 60;
  cfg->hearts_update_interval = 30;
  cfg->hearts_vibe = VIBE_HEARTBEAT;

  cfg->health_update = 0;
  cfg->health_units = HU_METERS;
  cfg->health_overflow = HO_LONGER_UNIT;
  cfg->health_sleep = DND_DISABLED;

  cfg->language = 0; // English
  cfg->permanent_hints = 0;
  cfg->bt_icon = BT_ALERT_ICON;
  cfg->bt_vibe = VIBE_SHORT;
  cfg->bt_reconnect_vibe = VIBE_NONE;
  cfg->bat_format = 0;
  cfg->bat_icon = 1;
  cfg->bat_vibe = VIBE_NONE;
  cfg->vibrate_hourly = VIBE_NONE;
  cfg->no_vibe_charging = 0;
  cfg->no_vibe_period = DND_DISABLED;
  cfg->no_vibe_start_h = 0;
  cfg->no_vibe_start_m = 0;
  cfg->no_vibe_stop_h = 6;
  cfg->no_vibe_stop_m = 0;

  cfg->row_vsize_center = 100;
  cfg->row_vsize_mid = 96;
  cfg->row_vsize_edge = 88;
  cfg->row_vspace_center = 8;
  cfg->row_vspace_mid = 14;
  cfg->row_vspace_edge = 14;
}

void sot_config_init(SotConfig *cfg, SotRuntimeCache *cache) {
  set_defaults(cfg);
  if (persist_exists(PERSIST_KEY_CONFIG)) {
    int psize = persist_get_size(PERSIST_KEY_CONFIG);
    if (psize > 0 && psize <= (int)sizeof(SotConfig)) {
      SotConfig saved;
      memcpy(&saved, cfg, sizeof(saved));
      int rd = persist_read_data(PERSIST_KEY_CONFIG, &saved, (size_t)psize);
      if (rd == psize && saved.magic == SOT_CONFIG_MAGIC) {
        if (saved.version == SOT_CONFIG_VERSION && psize == (int)sizeof(SotConfig)) {
          *cfg = saved;
        } else if (saved.version < SOT_CONFIG_VERSION) {
          saved.version = SOT_CONFIG_VERSION;
          saved.row_vsize_center = 100;
          saved.row_vsize_mid = 96;
          saved.row_vsize_edge = 88;
          saved.row_vspace_center = 8;
          saved.row_vspace_mid = 14;
          saved.row_vspace_edge = 14;
          *cfg = saved;
          sot_config_save(cfg);
        }
      }
    }
  }

  memset(cache, 0, sizeof(*cache));
  if (persist_exists(PERSIST_KEY_CACHE)) {
    SotRuntimeCache sc;
    if (persist_read_data(PERSIST_KEY_CACHE, &sc, sizeof(sc)) == (int)sizeof(sc)) {
      *cache = sc;
    }
  }
}

void sot_config_save(const SotConfig *cfg) {
  persist_write_data(PERSIST_KEY_CONFIG, cfg, sizeof(*cfg));
}

void sot_cache_save(const SotRuntimeCache *cache) {
  persist_write_data(PERSIST_KEY_CACHE, cache, sizeof(*cache));
}

bool sot_config_apply_inbox(DictionaryIterator *iter, SotConfig *cfg, SotRuntimeCache *cache,
                            bool *out_hearts_changed, bool *out_needs_weather) {
  bool cfg_changed = false;
  bool cache_changed = false;
  if (out_hearts_changed) *out_hearts_changed = false;
  if (out_needs_weather) *out_needs_weather = false;

  Tuple *t;

  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_TEMPERATURE_VALUE)) != NULL) {
    cache->temp_c_x100 = tuple_i32(t);
    cache->temp_timestamp = (uint32_t)time(NULL);
    cache->has_temp = true;
    cache_changed = true;
  }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_HEARTS_VALUE)) != NULL) {
    int32_t nv = tuple_i32(t);
    if (cache->has_hearts && nv != cache->hearts_value && out_hearts_changed) {
      *out_hearts_changed = true;
    }
    cache->hearts_value = nv;
    cache->has_hearts = true;
    cache_changed = true;
  }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_HEARTS_LAST_UPDATE)) != NULL) {
    cache->hearts_timestamp = tuple_u32(t);
    cache_changed = true;
  }

  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_ROWS_CONFIG)) != NULL && t->type == TUPLE_BYTE_ARRAY) {
    const uint8_t *bytes = t->value->data;
    for (int i = 0; i < 5 && (uint32_t)i < t->length; i++) {
      uint8_t rv = bytes[i];
      if (rv < ROW_TYPE_COUNT) cfg->rows[i] = rv;
    }
    cfg_changed = true;
    if (out_needs_weather && sot_has_temp_row(cfg)) *out_needs_weather = true;
  }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_SPLASH_SCREEN)) != NULL && t->type == TUPLE_BYTE_ARRAY) {
    const uint8_t *bytes = t->value->data;
    for (int r = 0; r < 5; r++) {
      for (int c = 0; c < 4; c++) {
        int idx = r * 4 + c;
        cfg->splash[r][c] = ((uint32_t)idx < t->length) ? (char)bytes[idx] : 0;
      }
    }
    cfg_changed = true;
  }

  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_TEMPERATURE_UNIT)) != NULL) { cfg->temp_unit = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_BATTERY_ICON)) != NULL) { cfg->bat_icon = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_BATTERY_VIBRATE)) != NULL) { cfg->bat_vibe = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_BLUETOOTH_ICON)) != NULL) { cfg->bt_icon = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_BLUETOOTH_VIBRATE)) != NULL) { cfg->bt_vibe = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_BLUETOOTH_RECONNECT_VIBRATE)) != NULL) { cfg->bt_reconnect_vibe = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_ANIMATION_THRESHOLD)) != NULL) { cfg->animation_threshold = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_ANIMATION_SPEED)) != NULL) {
    uint32_t sp = tuple_u32(t);
    if (sp < 50) sp = 50;
    if (sp > 1000) sp = 1000;
    cfg->animation_speed = (uint16_t)sp;
    cfg_changed = true;
  }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_ANIMATION_TYPE)) != NULL) { cfg->animation_type = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_DISABLE_ANIMATION_ON_LOW_BATTERY)) != NULL) { cfg->disable_anim_low_bat = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_SKIP_SPLASH_SCREEN)) != NULL) { cfg->skip_splash = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_BT_LOSS_NO_ANIMATION)) != NULL) { cfg->bt_loss_no_anim = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_HIGHLIGHT_MODE)) != NULL) { cfg->highlight_mode = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_HIGHLIGHT_COLOR)) != NULL) { cfg->highlight_color = tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_HIGHLIGHT_COLOR_2)) != NULL) { cfg->highlight_color_2 = tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_HIGHLIGHT_COLOR_3)) != NULL) { cfg->highlight_color_3 = tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_DITHER_PERCENT)) != NULL) {
    uint32_t dp = tuple_u32(t);
    if (dp < 10) dp = 10;
    if (dp > 90) dp = 90;
    cfg->dither_percent = (uint8_t)dp;
    cfg_changed = true;
  }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_INVERT_SCREEN)) != NULL) { cfg->invert_screen = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_DATE_FORMAT)) != NULL) { cfg->date_format = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_TAPPING_EFFECT)) != NULL) { cfg->tapping_effect = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_TAPPING_EFFECT_TIMEOUT)) != NULL) {
    uint32_t to = tuple_u32(t);
    if (to < 100) to = 100;
    if (to > 5000) to = 5000;
    cfg->tapping_timeout = (uint16_t)to;
    cfg_changed = true;
  }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_VIBRATE_HOURLY)) != NULL) { cfg->vibrate_hourly = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_TEMPERATURE_UPDATE_INTERVAL)) != NULL) { cfg->temp_update_interval = (uint16_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_TEMPERATURE_CACHING_INTERVAL)) != NULL) { cfg->temp_cache_interval = (uint16_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_HEARTS_UPDATE_INTERVAL)) != NULL) { cfg->hearts_update_interval = (uint16_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_HEARTS_VIBRATION_PATTERN)) != NULL) { cfg->hearts_vibe = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_NO_VIBE_CHARGING)) != NULL) { cfg->no_vibe_charging = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_NO_VIBE_PERIOD)) != NULL) { cfg->no_vibe_period = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_NO_VIBE_START_H)) != NULL) { cfg->no_vibe_start_h = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_NO_VIBE_START_M)) != NULL) { cfg->no_vibe_start_m = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_NO_VIBE_STOP_H)) != NULL) { cfg->no_vibe_stop_h = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_NO_VIBE_STOP_M)) != NULL) { cfg->no_vibe_stop_m = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_TIMEZONE_OFFSET)) != NULL) { cfg->tz_offset_min = (int16_t)tuple_i32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_ISDST)) != NULL) { cfg->is_dst = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_CUSTOM_TIMEZONE_OFFSET)) != NULL) { cfg->custom_tz_1 = (int16_t)tuple_i32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_CUSTOM_TIME_FORMAT)) != NULL) { cfg->custom_tf_1 = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_CUSTOM_TIME_DST)) != NULL) { cfg->custom_dst_1 = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_CUSTOM_TIMEZONE_2_OFFSET)) != NULL) { cfg->custom_tz_2 = (int16_t)tuple_i32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_CUSTOM_TIME_2_FORMAT)) != NULL) { cfg->custom_tf_2 = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_CUSTOM_TIME_2_DST)) != NULL) { cfg->custom_dst_2 = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_TIME_FORMAT)) != NULL) { cfg->time_format = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_SKIN)) != NULL) { cfg->skin = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_CUSTOM_LANGUAGE)) != NULL) { cfg->language = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_FIRST_WEEK_DAY)) != NULL) { cfg->first_week_day = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_PERMANENT_HINTS)) != NULL) { cfg->permanent_hints = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_BATTERY_FORMAT)) != NULL) { cfg->bat_format = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_SANS_SERIF)) != NULL) { cfg->sans_serif = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_DISPLAY_SIDE_COLS)) != NULL) { cfg->display_side_cols = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_HEALTH_UPDATE)) != NULL) { cfg->health_update = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_HEALTH_UNITS)) != NULL) { cfg->health_units = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_HEALTH_OVERFLOW)) != NULL) { cfg->health_overflow = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_HEALTH_SLEEP)) != NULL) { cfg->health_sleep = (uint8_t)tuple_u32(t); cfg_changed = true; }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_CENTER_ROW_VSIZE)) != NULL) {
    uint32_t v = tuple_u32(t);
    if (v < 50) { v = 50; }
    if (v > 130) { v = 130; }
    cfg->row_vsize_center = (uint8_t)v;
    cfg_changed = true;
  }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_MID_ROW_VSIZE)) != NULL) {
    uint32_t v = tuple_u32(t);
    if (v < 50) { v = 50; }
    if (v > 130) { v = 130; }
    cfg->row_vsize_mid = (uint8_t)v;
    cfg_changed = true;
  }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_EDGE_ROW_VSIZE)) != NULL) {
    uint32_t v = tuple_u32(t);
    if (v < 50) { v = 50; }
    if (v > 130) { v = 130; }
    cfg->row_vsize_edge = (uint8_t)v;
    cfg_changed = true;
  }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_CENTER_ROW_VSPACE)) != NULL) {
    uint32_t v = tuple_u32(t);
    if (v > 30) v = 30;
    cfg->row_vspace_center = (uint8_t)v;
    cfg_changed = true;
  }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_MID_ROW_VSPACE)) != NULL) {
    uint32_t v = tuple_u32(t);
    if (v > 30) v = 30;
    cfg->row_vspace_mid = (uint8_t)v;
    cfg_changed = true;
  }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_EDGE_ROW_VSPACE)) != NULL) {
    uint32_t v = tuple_u32(t);
    if (v > 30) {
      v = 30;
    }
    cfg->row_vspace_edge = (uint8_t)v;
    cfg_changed = true;
  }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_FOODVISOR_KCAL)) != NULL) {
    cache->foodvisor_kcal = tuple_i32(t);
    cache->foodvisor_timestamp = (uint32_t)time(NULL);
    cache->has_foodvisor = true;
    cache_changed = true;
  }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_HL_STRESS)) != NULL) {
    uint32_t sv = tuple_u32(t);
    if (sv > 0 && sv <= 100) {
      cache->hl_stress = (uint8_t)sv;
      cache->hl_stress_timestamp = (uint32_t)time(NULL);
      cache->has_hl_stress = true;
      cache_changed = true;
    }
  }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_HL_RESTING_HR)) != NULL) {
    uint32_t rhr = tuple_u32(t);
    if (rhr <= 120) {
      cache->hl_resting_hr = (uint8_t)rhr;
      cache_changed = true;
    }
  }
  if ((t = dict_find(iter, MESSAGE_KEY_APP_MSG_KEY_HL_SENSITIVITY)) != NULL) {
    uint32_t sens = tuple_u32(t);
    if (sens <= 2) {
      cache->hl_sensitivity = (uint8_t)sens;
      cache_changed = true;
    }
  }

  if (cfg_changed) sot_config_save(cfg);
  if (cache_changed) sot_cache_save(cache);
  return cfg_changed || cache_changed;
}

static bool time_in_range(const struct tm *t, uint8_t sh, uint8_t sm, uint8_t eh, uint8_t em) {
  int now = t->tm_hour * 60 + t->tm_min;
  int st = sh * 60 + sm;
  int en = eh * 60 + em;
  if (st == en) return false;
  if (st < en) return now >= st && now < en;
  return now >= st || now < en;
}

bool sot_is_dnd_active(const SotConfig *cfg, const struct tm *t, uint8_t flag_type) {
  if (cfg->no_vibe_period == DND_DISABLED) return false;
  bool matches = (cfg->no_vibe_period == flag_type || cfg->no_vibe_period == DND_NO_VIBE_NO_ANIM);
  if (!matches) return false;
  return time_in_range(t, cfg->no_vibe_start_h, cfg->no_vibe_start_m, cfg->no_vibe_stop_h, cfg->no_vibe_stop_m);
}

bool sot_is_sleeping_suppressed(const SotConfig *cfg, uint8_t flag_type) {
#if defined(PBL_HEALTH)
  if (cfg->health_sleep == DND_DISABLED) return false;
  bool matches = (cfg->health_sleep == flag_type || cfg->health_sleep == DND_NO_VIBE_NO_ANIM);
  if (!matches) return false;
  HealthActivityMask mask = health_service_peek_current_activities();
  return (mask & (HealthActivitySleep | HealthActivityRestfulSleep)) != 0;
#else
  (void)cfg;
  (void)flag_type;
  return false;
#endif
}

bool sot_can_vibrate(const SotConfig *cfg, const struct tm *t, bool charging) {
  if (cfg->no_vibe_charging && charging) return false;
  if (sot_is_dnd_active(cfg, t, DND_NO_VIBE)) return false;
  if (sot_is_sleeping_suppressed(cfg, DND_NO_VIBE)) return false;
  return true;
}

bool sot_can_animate(const SotConfig *cfg, const struct tm *t, bool bt_connected, uint8_t bat_pct) {
  if (cfg->animation_threshold == ANIM_NONE) return false;
  if (cfg->disable_anim_low_bat && bat_pct <= 20) return false;
  if (cfg->bt_loss_no_anim && !bt_connected) return false;
  if (sot_is_dnd_active(cfg, t, DND_NO_ANIM)) return false;
  if (sot_is_sleeping_suppressed(cfg, DND_NO_ANIM)) return false;
  return true;
}

void sot_play_vibe(uint8_t pattern) {
  static const uint32_t heartbeat_segs[] = { 60, 120, 60 };
  static const uint32_t halfbeat_segs[] = { 60 };
  switch (pattern) {
    case VIBE_SHORT:
      vibes_short_pulse();
      break;
    case VIBE_LONG:
      vibes_long_pulse();
      break;
    case VIBE_DOUBLE:
      vibes_double_pulse();
      break;
    case VIBE_HEARTBEAT: {
      VibePattern p = { .durations = heartbeat_segs, .num_segments = 3 };
      vibes_enqueue_custom_pattern(p);
      break;
    }
    case VIBE_HALFBEAT: {
      VibePattern p = { .durations = halfbeat_segs, .num_segments = 1 };
      vibes_enqueue_custom_pattern(p);
      break;
    }
    case VIBE_NONE:
    default:
      break;
  }
}

bool sot_has_seconds_row(const SotConfig *cfg) {
  for (int i = 0; i < 5; i++) {
    if (cfg->rows[i] == ROW_CW_SEC || cfg->rows[i] == ROW_TEMP_SEC) return true;
  }
  return false;
}

bool sot_has_temp_row(const SotConfig *cfg) {
  for (int i = 0; i < 5; i++) {
    uint8_t r = cfg->rows[i];
    if (r == ROW_TEMP || r == ROW_BAT_TEMP || r == ROW_CW_TEMP || r == ROW_DUAL_TEMP || r == ROW_TEMP_SEC) return true;
  }
  return false;
}

bool sot_has_hearts_row(const SotConfig *cfg) {
  for (int i = 0; i < 5; i++) {
    if (cfg->rows[i] == ROW_HEARTS) return true;
  }
  return false;
}

bool sot_has_health_row(const SotConfig *cfg) {
  for (int i = 0; i < 5; i++) {
    uint8_t r = cfg->rows[i];
    if (r == ROW_STEPS || r == ROW_DISTANCE || r == ROW_ACTIVE_TIME || r == ROW_ACTIVE_HR ||
        r == ROW_HL_STRESS || r == ROW_HL_HR || r == ROW_HL_ACTIVITY) {
      return true;
    }
  }
  return false;
}

bool sot_has_foodvisor_row(const SotConfig *cfg) {
  for (int i = 0; i < 5; i++) {
    if (cfg->rows[i] == ROW_FOODVISOR) {
      return true;
    }
  }
  return false;
}

bool sot_has_healthlog_row(const SotConfig *cfg) {
  for (int i = 0; i < 5; i++) {
    uint8_t r = cfg->rows[i];
    if (r == ROW_HL_STRESS || r == ROW_HL_HR || r == ROW_HL_ACTIVITY) {
      return true;
    }
  }
  return false;
}
