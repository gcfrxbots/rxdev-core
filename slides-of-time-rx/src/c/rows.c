#include "rows.h"
#include "glyphs.h"
#include <pebble.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static uint32_t xorshift32(uint32_t *state) {
  uint32_t x = *state;
  if (x == 0) x = 0x9E3779B9UL;
  x ^= x << 13;
  x ^= x >> 17;
  x ^= x << 5;
  *state = x;
  return x;
}

static char rand_digit(uint32_t *state) {
  return (char)('0' + (xorshift32(state) % 10));
}

void sot_compute_random_row(uint32_t seed, SotRowContent *out) {
  memset(out, 0, sizeof(*out));
  uint32_t s = seed;
  for (int i = 0; i < 4; i++) {
    out->chars[i] = rand_digit(&s);
  }
}

void sot_compute_splash_row(const SotConfig *cfg, int row_index, uint32_t seed, SotRowContent *out) {
  memset(out, 0, sizeof(*out));
  uint32_t s = seed + (uint32_t)(row_index * 7919);
  bool all_empty = true;
  for (int c = 0; c < 4; c++) {
    if (cfg->splash[row_index][c] != 0) {
      all_empty = false;
      break;
    }
  }
  if (all_empty) {
    sot_compute_random_row(s, out);
    return;
  }
  for (int c = 0; c < 4; c++) {
    char ch = cfg->splash[row_index][c];
    out->chars[c] = (ch == 0) ? ' ' : ch;
  }
}

static void put_2d(char *dst, int val) {
  if (val < 0) val = -val;
  val %= 100;
  dst[0] = (char)('0' + (val / 10));
  dst[1] = (char)('0' + (val % 10));
}

static void put_4d(char *dst, int val) {
  if (val < 0) val = -val;
  val %= 10000;
  dst[0] = (char)('0' + (val / 1000));
  dst[1] = (char)('0' + ((val / 100) % 10));
  dst[2] = (char)('0' + ((val / 10) % 10));
  dst[3] = (char)('0' + (val % 10));
}

static void format_time_4(char *dst, int hour, int min, uint8_t tf) {
  bool is_24 = (tf == 1) || (tf == 0 && clock_is_24h_style());
  if (!is_24) {
    hour %= 12;
    if (hour == 0) hour = 12;
  }
  put_2d(dst, hour);
  put_2d(dst + 2, min);
}

static int compute_week_number(const struct tm *t, uint8_t first_week_day) {
  // first_week_day: 0=Sun, 6=Mon (match config.html)
  char buf[4];
  if (first_week_day == 0) {
    strftime(buf, sizeof(buf), "%U", t);
    int w = atoi(buf);
    return (w <= 0) ? 1 : w;
  }
  strftime(buf, sizeof(buf), "%V", t);
  int w = atoi(buf);
  return (w <= 0) ? 1 : w;
}

static int c_to_display_temp(int32_t c_x100, uint8_t unit) {
  if (unit == 0) {
    return (int)((c_x100 + (c_x100 >= 0 ? 50 : -50)) / 100);
  }
  // Accurate Fahrenheit rounding: C*9/5 + 32
  int32_t f_x100 = (c_x100 * 9) / 5 + 3200;
  return (int)((f_x100 + (f_x100 >= 0 ? 50 : -50)) / 100);
}

static void put_temp_2slot(SotRowContent *out, int col_start, int temp, bool has_temp) {
  if (!has_temp) {
    out->chars[col_start] = '-';
    out->chars[col_start + 1] = '-';
    return;
  }
  if (temp < 0) {
    int a = -temp;
    if (a >= 10) {
      put_2d(&out->chars[col_start], a);
      out->hints[col_start + 1] = HINT_PLUS; // truncated indicator
    } else {
      out->chars[col_start] = '-';
      out->chars[col_start + 1] = (char)('0' + a);
    }
  } else if (temp >= 100) {
    put_2d(&out->chars[col_start], temp % 100);
    out->hints[col_start + 1] = HINT_PLUS; // truncated 3rd digit indicator (v1.14!)
  } else {
    put_2d(&out->chars[col_start], temp);
  }
}

static void put_temp_full(SotRowContent *out, int temp, bool has_temp, uint8_t unit) {
  if (!has_temp) {
    out->chars[0] = ' ';
    out->chars[1] = '-';
    out->chars[2] = '-';
    out->chars[3] = (unit == 0) ? 'C' : 'F';
    return;
  }
  if (temp <= -10) {
    int a = -temp;
    out->chars[0] = '-';
    put_2d(&out->chars[1], a);
    out->chars[3] = (unit == 0) ? 'C' : 'F';
  } else if (temp < 0) {
    out->chars[0] = ' ';
    out->chars[1] = '-';
    out->chars[2] = (char)('0' + (-temp));
    out->chars[3] = (unit == 0) ? 'C' : 'F';
  } else if (temp >= 100) {
    out->chars[0] = (char)('0' + ((temp / 100) % 10));
    put_2d(&out->chars[1], temp % 100);
    out->chars[3] = (unit == 0) ? 'C' : 'F';
  } else {
    out->chars[0] = ' ';
    put_2d(&out->chars[1], temp);
    out->chars[3] = (unit == 0) ? 'C' : 'F';
  }
  out->hints[2] = HINT_DEGREE;
}

static void put_bat_2slot(SotRowContent *out, int col_start, uint8_t bat_pct, uint8_t bat_format) {
  if (bat_format == 1) {
    // % format: 00..99 (100 -> 99 + hint) or 2 chars
    int disp = (bat_pct >= 100) ? 99 : bat_pct;
    put_2d(&out->chars[col_start], disp);
    out->hints[col_start + 1] = HINT_PERCENT;
  } else {
    // x/10 format
    int dec = bat_pct / 10;
    if (dec > 9) {
      out->chars[col_start] = '1';
      out->chars[col_start + 1] = '0';
    } else {
      out->chars[col_start] = ' ';
      out->chars[col_start + 1] = (char)('0' + dec);
    }
    out->hints[col_start + 1] = HINT_PERCENT;
  }
}

static bool is_approx_dst(const struct tm *utc_tm) {
  // Northern hemisphere DST approximation: late March to late October.
  int m = utc_tm->tm_mon + 1;
  int d = utc_tm->tm_mday;
  if (m > 3 && m < 10) return true;
  if (m == 3 && d >= 14) return true;
  if (m == 10 && d < 25) return true;
  return false;
}

static void format_custom_tz(time_t now_utc, int16_t tz_offset_min, uint8_t tf, uint8_t use_dst, SotRowContent *out) {
  time_t shifted = now_utc + (time_t)tz_offset_min * 60;
  struct tm *gtm = gmtime(&shifted);
  if (gtm && use_dst && is_approx_dst(gtm)) {
    shifted += 3600;
    gtm = gmtime(&shifted);
  }
  if (!gtm) {
    sot_compute_random_row((uint32_t)now_utc, out);
    return;
  }
  format_time_4(out->chars, gtm->tm_hour, gtm->tm_min, tf);
  out->hints[1] = HINT_COLON;
}

#if defined(PBL_HEALTH)
static void format_distance(const SotConfig *cfg, uint32_t meters, SotRowContent *out) {
  uint32_t val = meters;
  uint8_t unit_hint = HINT_M;
  switch (cfg->health_units) {
    case HU_YARDS:
      val = (meters * 1094UL) / 1000UL;
      unit_hint = HINT_YD;
      break;
    case HU_KM:
      val = meters / 1000UL;
      unit_hint = HINT_KM;
      break;
    case HU_MILES:
      val = (meters * 621UL) / 1000000UL;
      unit_hint = HINT_MI;
      break;
    case HU_METERS:
    default:
      val = meters;
      unit_hint = HINT_M;
      break;
  }

  if (val > 9999) {
    if (cfg->health_overflow == HO_LONGER_UNIT) {
      if (cfg->health_units == HU_METERS) {
        val = meters / 1000UL;
        unit_hint = HINT_KM;
      } else if (cfg->health_units == HU_YARDS) {
        val = (meters * 621UL) / 1000000UL;
        unit_hint = HINT_MI;
      } else {
        val = val % 10000UL;
      }
    } else if (cfg->health_overflow == HO_SHIFT) {
      while (val > 9999) val /= 10;
    } else {
      val %= 10000UL;
    }
  }
  put_4d(out->chars, (int)val);
  out->hints[3] = unit_hint;
}

static void sot_hl_recent_stats(uint8_t *out_act, uint8_t *out_hr_fallback, uint8_t *out_avg_delta) {
  if (out_act) *out_act = 0;
  if (out_hr_fallback) *out_hr_fallback = 0;
  if (out_avg_delta) *out_avg_delta = 0;

  HealthMinuteData buf[15];
  time_t t1 = time(NULL);
  time_t t0 = t1 - 15 * 60;
  uint32_t got = health_service_get_minute_history(buf, 15, &t0, &t1);
  if (got == 0) return;

  uint32_t total_steps = 0;
  uint32_t total_vmc = 0;
  uint8_t last_hr = 0;
  uint8_t prev_hr = 0;
  uint32_t delta_sum = 0;
  uint16_t delta_cnt = 0;

  for (uint32_t i = 0; i < got; i++) {
    if (!buf[i].is_invalid) {
      total_steps += buf[i].steps;
      total_vmc += buf[i].vmc;
      if (buf[i].heart_rate_bpm > 0) {
        if (prev_hr > 0) {
          int d = (int)buf[i].heart_rate_bpm - (int)prev_hr;
          if (d < 0) d = -d;
          delta_sum += (uint32_t)d;
          delta_cnt++;
        }
        prev_hr = buf[i].heart_rate_bpm;
        last_hr = buf[i].heart_rate_bpm;
      }
    }
  }

  uint32_t avg_steps = total_steps / got;
  uint32_t avg_vmc = total_vmc / got;
  int32_t score = (int32_t)((avg_steps * 55) / 60 + (avg_vmc * 45) / 1800);
  if (score == 0 && (total_steps > 0 || total_vmc > 60)) {
    score = 2;
  }
  if (score < 0) score = 0;
  if (score > 100) score = 100;

  if (out_act) *out_act = (uint8_t)score;
  if (out_hr_fallback) *out_hr_fallback = last_hr;
  if (out_avg_delta && delta_cnt > 0) *out_avg_delta = (uint8_t)(delta_sum / delta_cnt);
}

static uint8_t sot_hl_compute_stress(uint8_t hr_bpm, uint8_t activity,
                                     uint8_t avg_delta, uint8_t resting_hr,
                                     uint8_t sensitivity) {
  int32_t rhr = (resting_hr >= 45 && resting_hr <= 95) ? (int32_t)resting_hr : 65;
  int32_t expected_hr = rhr + ((int32_t)activity * 45) / 100;
  int32_t excess_hr = (int32_t)hr_bpm - expected_hr;
  int32_t base = 18 + (excess_hr * 24) / 10;

  if (activity < 30 && avg_delta > 0) {
    if (avg_delta >= 7) {
      base += 8;
    } else if (avg_delta >= 4) {
      base += 4;
    } else if (avg_delta <= 1 && excess_hr <= 2) {
      base -= 4;
    }
  }

  if (activity >= 55) {
    base = (base * 45 + 22 * 55) / 100;
  }

  int32_t scale = (sensitivity == 0) ? 85 : ((sensitivity == 2) ? 118 : 100);
  base = (base * scale) / 100;
  if (base < 1) base = 1;
  if (base > 100) base = 100;
  return (uint8_t)base;
}
#endif

void sot_compute_row(const SotConfig *cfg, const SotRuntimeCache *cache,
                     uint8_t row_type, int row_index, const struct tm *local_tm,
                     time_t now_utc, uint8_t bat_pct, uint32_t seed,
                     SotRowContent *out) {
  memset(out, 0, sizeof(*out));
  int week = compute_week_number(local_tm, cfg->first_week_day);
  int temp_primary = c_to_display_temp(cache->temp_c_x100, cfg->temp_unit);
  int temp_alt = c_to_display_temp(cache->temp_c_x100, cfg->temp_unit == 0 ? 1 : 0);

  switch (row_type) {
    case ROW_RAND:
      sot_compute_random_row(seed + (uint32_t)(row_index * 1013), out);
      break;

    case ROW_YEAR:
      put_4d(out->chars, local_tm->tm_year + 1900);
      break;

    case ROW_DATE:
      switch (cfg->date_format) {
        case DATE_DDMM:
          put_2d(out->chars, local_tm->tm_mday);
          put_2d(out->chars + 2, local_tm->tm_mon + 1);
          out->hints[1] = HINT_SLASH;
          break;
        case DATE_MMDD:
          put_2d(out->chars, local_tm->tm_mon + 1);
          put_2d(out->chars + 2, local_tm->tm_mday);
          out->hints[1] = HINT_SLASH;
          break;
        case DATE_WDDD: {
          char wd[2];
          sot_weekday_abbrev(cfg->language, local_tm->tm_wday, wd);
          out->chars[0] = wd[0];
          out->chars[1] = wd[1];
          put_2d(out->chars + 2, local_tm->tm_mday);
          break;
        }
        case DATE_DNDD: {
          // Weekday number 1..7 shifted by first_week_day
          int dn = ((local_tm->tm_wday + (cfg->first_week_day == 0 ? 0 : 6)) % 7) + 1;
          out->chars[0] = ' ';
          out->chars[1] = (char)('0' + dn);
          put_2d(out->chars + 2, local_tm->tm_mday);
          out->hints[1] = HINT_PIPE;
          break;
        }
        default:
          put_2d(out->chars, local_tm->tm_mon + 1);
          put_2d(out->chars + 2, local_tm->tm_mday);
          out->hints[1] = HINT_SLASH;
          break;
      }
      break;

    case ROW_TIME:
      format_time_4(out->chars, local_tm->tm_hour, local_tm->tm_min, cfg->time_format);
      out->hints[1] = HINT_COLON;
      break;

    case ROW_TEMP:
      put_temp_full(out, temp_primary, cache->has_temp, cfg->temp_unit);
      break;

    case ROW_BAT_RIGHT:
      out->chars[0] = ' ';
      if (cfg->bat_format == 1) {
        if (bat_pct >= 100) {
          out->chars[0] = '1'; out->chars[1] = '0'; out->chars[2] = '0'; out->chars[3] = ' ';
        } else {
          out->chars[0] = ' '; put_2d(out->chars + 1, bat_pct); out->chars[3] = ' ';
        }
        out->hints[2] = HINT_PERCENT;
      } else {
        out->chars[0] = ' '; out->chars[1] = ' ';
        put_bat_2slot(out, 2, bat_pct, 0);
      }
      break;

    case ROW_BAT_LEFT:
      if (cfg->bat_format == 1) {
        if (bat_pct >= 100) {
          out->chars[0] = '1'; out->chars[1] = '0'; out->chars[2] = '0'; out->chars[3] = ' ';
        } else {
          put_2d(out->chars, bat_pct); out->chars[2] = ' '; out->chars[3] = ' ';
        }
        out->hints[1] = HINT_PERCENT;
      } else {
        put_bat_2slot(out, 0, bat_pct, 0);
        out->chars[2] = ' '; out->chars[3] = ' ';
      }
      break;

    case ROW_BAT_TEMP:
      put_bat_2slot(out, 0, bat_pct, cfg->bat_format);
      put_temp_2slot(out, 2, temp_primary, cache->has_temp);
      out->hints[3] = HINT_DEGREE;
      break;

    case ROW_BAT_CW:
      put_bat_2slot(out, 0, bat_pct, cfg->bat_format);
      put_2d(out->chars + 2, week);
      out->hints[3] = HINT_WEEK;
      break;

    case ROW_CW_RIGHT:
      out->chars[0] = ' '; out->chars[1] = ' ';
      put_2d(out->chars + 2, week);
      out->hints[3] = HINT_WEEK;
      break;

    case ROW_CW_LEFT:
      put_2d(out->chars, week);
      out->chars[2] = ' '; out->chars[3] = ' ';
      out->hints[1] = HINT_WEEK;
      break;

    case ROW_CW_TEMP:
      put_2d(out->chars, week);
      out->hints[1] = HINT_WEEK;
      put_temp_2slot(out, 2, temp_primary, cache->has_temp);
      out->hints[3] = HINT_DEGREE;
      break;

    case ROW_CW_BAT:
      put_2d(out->chars, week);
      out->hints[1] = HINT_WEEK;
      put_bat_2slot(out, 2, bat_pct, cfg->bat_format);
      break;

    case ROW_SPLASH:
      sot_compute_splash_row(cfg, row_index, seed, out);
      break;

    case ROW_HEARTS:
      if (cache->has_hearts) {
        put_4d(out->chars, (int)cache->hearts_value);
      } else {
        out->chars[0] = ' '; out->chars[1] = '-'; out->chars[2] = '-'; out->chars[3] = ' ';
      }
      out->hints[3] = HINT_HEART;
      break;

    case ROW_DUAL_TEMP:
      put_temp_2slot(out, 0, temp_primary, cache->has_temp);
      put_temp_2slot(out, 2, temp_alt, cache->has_temp);
      out->hints[1] = HINT_DEGREE;
      out->hints[3] = HINT_DEGREE;
      break;

    case ROW_CTZ1:
      format_custom_tz(now_utc, cfg->custom_tz_1, cfg->custom_tf_1, cfg->custom_dst_1, out);
      break;

    case ROW_CTZ2:
      format_custom_tz(now_utc, cfg->custom_tz_2, cfg->custom_tf_2, cfg->custom_dst_2, out);
      break;

    case ROW_MONTH_YEAR:
      put_2d(out->chars, local_tm->tm_mon + 1);
      put_2d(out->chars + 2, local_tm->tm_year % 100);
      out->hints[1] = HINT_SLASH;
      break;

    case ROW_EMPTY:
      out->chars[0] = ' '; out->chars[1] = ' '; out->chars[2] = ' '; out->chars[3] = ' ';
      break;

    case ROW_CW_WDAY_NUM: {
      int dn = ((local_tm->tm_wday + (cfg->first_week_day == 0 ? 0 : 6)) % 7) + 1;
      put_2d(out->chars, week);
      out->chars[2] = ' ';
      out->chars[3] = (char)('0' + dn);
      out->hints[1] = HINT_PIPE;
      break;
    }

    case ROW_CW_SEC:
      put_2d(out->chars, week);
      put_2d(out->chars + 2, local_tm->tm_sec);
      out->hints[1] = HINT_PIPE;
      break;

    case ROW_TEMP_SEC:
      put_temp_2slot(out, 0, temp_primary, cache->has_temp);
      out->hints[1] = HINT_DEGREE;
      put_2d(out->chars + 2, local_tm->tm_sec);
      break;

    case ROW_STEPS: {
#if defined(PBL_HEALTH)
      HealthValue steps = health_service_sum_today(HealthMetricStepCount);
      if (steps > 9999 && cfg->health_overflow == HO_SHIFT) steps /= 10;
      put_4d(out->chars, (int)(steps % 10000));
#else
      out->chars[0] = '-'; out->chars[1] = '-'; out->chars[2] = '-'; out->chars[3] = '-';
#endif
      break;
    }

    case ROW_DISTANCE: {
#if defined(PBL_HEALTH)
      HealthValue dist_m = health_service_sum_today(HealthMetricWalkedDistanceMeters);
      format_distance(cfg, (uint32_t)(dist_m > 0 ? dist_m : 0), out);
#else
      out->chars[0] = '-'; out->chars[1] = '-'; out->chars[2] = '-'; out->chars[3] = '-';
#endif
      break;
    }

    case ROW_ACTIVE_TIME: {
#if defined(PBL_HEALTH)
      HealthValue secs = health_service_sum_today(HealthMetricActiveSeconds);
      int mins = (int)(secs / 60);
      put_2d(out->chars, mins / 60);
      put_2d(out->chars + 2, mins % 60);
      out->hints[1] = HINT_COLON;
#else
      out->chars[0] = '-'; out->chars[1] = '-'; out->chars[2] = '-'; out->chars[3] = '-';
#endif
      break;
    }

    case ROW_ACTIVE_HR: {
#if defined(PBL_HEALTH)
      HealthValue secs = health_service_sum_today(HealthMetricActiveSeconds);
      int mins = (int)(secs / 60);
      put_2d(out->chars, mins > 99 ? 99 : mins);
      out->hints[1] = HINT_PIPE;
#if defined(PBL_PLATFORM_DIORITE) || defined(PBL_PLATFORM_EMERY) || defined(PBL_PLATFORM_FLINT) || defined(PBL_PLATFORM_GABBRO)
      HealthValue hr = health_service_peek_current_value(HealthMetricHeartRateBPM);
      if (hr > 0) {
        put_2d(out->chars + 2, (int)(hr > 99 ? hr % 100 : hr));
        out->hints[3] = HINT_HR;
      } else {
        out->chars[2] = '-'; out->chars[3] = '-';
      }
#else
      out->chars[2] = '-'; out->chars[3] = '-';
#endif
#else
      out->chars[0] = '-'; out->chars[1] = '-'; out->chars[2] = '-'; out->chars[3] = '-';
#endif
      break;
    }

    case ROW_HL_STRESS: {
      bool used_cache = false;
      if (cache->has_hl_stress && cache->hl_stress > 0 &&
          now_utc >= (time_t)cache->hl_stress_timestamp &&
          (now_utc - (time_t)cache->hl_stress_timestamp) <= 2700) {
        put_4d(out->chars, (int)cache->hl_stress);
        used_cache = true;
      }
      if (!used_cache) {
#if defined(PBL_HEALTH)
        uint8_t act = 0, hr_fb = 0, avg_delta = 0;
        sot_hl_recent_stats(&act, &hr_fb, &avg_delta);
        uint8_t hr = 0;
#if defined(PBL_PLATFORM_DIORITE) || defined(PBL_PLATFORM_EMERY) || defined(PBL_PLATFORM_FLINT) || defined(PBL_PLATFORM_GABBRO)
        HealthValue cur_hr = health_service_peek_current_value(HealthMetricHeartRateBPM);
        if (cur_hr <= 0) {
          cur_hr = health_service_peek_current_value(HealthMetricHeartRateRawBPM);
        }
        if (cur_hr > 0) {
          hr = (uint8_t)(cur_hr > 255 ? 255 : cur_hr);
        }
#endif
        if (hr == 0) {
          hr = hr_fb;
        }
        if (hr > 0) {
          uint8_t stress = sot_hl_compute_stress(hr, act, avg_delta, cache->hl_resting_hr, cache->hl_sensitivity);
          put_4d(out->chars, (int)stress);
        } else {
          out->chars[0] = '-'; out->chars[1] = '-'; out->chars[2] = '-'; out->chars[3] = '-';
        }
#else
        out->chars[0] = '-'; out->chars[1] = '-'; out->chars[2] = '-'; out->chars[3] = '-';
#endif
      }
      out->hints[3] = HINT_STRESS;
      break;
    }

    case ROW_HL_HR: {
#if defined(PBL_HEALTH)
      uint8_t hr = 0;
#if defined(PBL_PLATFORM_DIORITE) || defined(PBL_PLATFORM_EMERY) || defined(PBL_PLATFORM_FLINT) || defined(PBL_PLATFORM_GABBRO)
      HealthValue cur_hr = health_service_peek_current_value(HealthMetricHeartRateBPM);
      if (cur_hr <= 0) {
        cur_hr = health_service_peek_current_value(HealthMetricHeartRateRawBPM);
      }
      if (cur_hr > 0) {
        hr = (uint8_t)(cur_hr > 255 ? 255 : cur_hr);
      }
#endif
      if (hr == 0) {
        uint8_t hr_fb = 0;
        sot_hl_recent_stats(NULL, &hr_fb, NULL);
        hr = hr_fb;
      }
      if (hr > 0) {
        put_4d(out->chars, (int)hr);
      } else {
        out->chars[0] = '-'; out->chars[1] = '-'; out->chars[2] = '-'; out->chars[3] = '-';
      }
#else
      out->chars[0] = '-'; out->chars[1] = '-'; out->chars[2] = '-'; out->chars[3] = '-';
#endif
      out->hints[3] = HINT_HR;
      break;
    }

    case ROW_HL_ACTIVITY: {
#if defined(PBL_HEALTH)
      uint8_t act = 0;
      sot_hl_recent_stats(&act, NULL, NULL);
      put_4d(out->chars, (int)act);
#else
      out->chars[0] = '-'; out->chars[1] = '-'; out->chars[2] = '-'; out->chars[3] = '-';
#endif
      out->hints[3] = HINT_ACTIVITY;
      break;
    }

    case ROW_FOODVISOR: {
      if (cache->has_foodvisor) {
        int v = (cache->foodvisor_kcal < 0) ? 0 :
                ((cache->foodvisor_kcal > 9999) ? 9999 : (int)cache->foodvisor_kcal);
        put_4d(out->chars, v);
      } else {
        out->chars[0] = '-'; out->chars[1] = '-'; out->chars[2] = '-'; out->chars[3] = '-';
      }
      out->hints[3] = HINT_KCAL;
      break;
    }

    default:
      sot_compute_random_row(seed, out);
      break;
  }
}
