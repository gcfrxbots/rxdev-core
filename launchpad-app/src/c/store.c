#include "store.h"
#include <string.h>

#define PERSIST_KEY_SLOTS 1
#define PERSIST_KEY_THEME 2

static LaunchpadState s_state;

static bool color_is_dark(GColor c) {
  uint8_t r = (c.argb >> 4) & 3;
  uint8_t g = (c.argb >> 2) & 3;
  uint8_t b = c.argb & 3;
  // Weighted luminance (max 3*2 + 3*5 + 3*1 = 24)
  return (r * 2 + g * 5 + b) <= 11;
}

static void apply_resolved_colors(uint8_t bg_a, uint8_t fg_a, uint8_t acc_a,
                                  uint8_t acc2_a, uint8_t mode) {
  GColor bg = (GColor){ .argb = (uint8_t)(bg_a | 0xC0) };
  GColor fg = (GColor){ .argb = (uint8_t)(fg_a | 0xC0) };
  GColor acc = (GColor){ .argb = (uint8_t)(acc_a | 0xC0) };
  GColor acc2 = (GColor){ .argb = (uint8_t)(acc2_a | 0xC0) };

  if (mode == THEME_MODE_WATCH_CASE) {
    bg = GColorFromRGB(0xF7, 0xE5, 0xCA);
    fg = GColorFromRGB(0x0C, 0x09, 0x10);
    acc = GColorDarkCandyAppleRed;
    acc2 = GColorFromRGB(0xAA, 0x55, 0x00);
    switch (watch_info_get_color()) {
      case WATCH_INFO_COLOR_BLUE:
      case WATCH_INFO_COLOR_COREDEVICES_PT2_SILVER_BLUE:
        acc = GColorCobaltBlue;
        acc2 = GColorPictonBlue;
        break;
      case WATCH_INFO_COLOR_TIME_STEEL_GOLD:
      case WATCH_INFO_COLOR_TIME_ROUND_ROSE_GOLD_14:
      case WATCH_INFO_COLOR_PEBBLE_TIME_2_GOLD:
      case WATCH_INFO_COLOR_COREDEVICES_PR2_GOLD_14:
        acc = GColorFromRGB(0xAA, 0x55, 0x00);
        acc2 = GColorDarkCandyAppleRed;
        break;
      case WATCH_INFO_COLOR_BLACK:
      case WATCH_INFO_COLOR_MATTE_BLACK:
      case WATCH_INFO_COLOR_TIME_BLACK:
      case WATCH_INFO_COLOR_TIME_STEEL_BLACK:
      case WATCH_INFO_COLOR_PEBBLE_2_HR_BLACK:
      case WATCH_INFO_COLOR_PEBBLE_TIME_2_BLACK:
      case WATCH_INFO_COLOR_COREDEVICES_PT2_BLACK_GREY:
        bg = GColorWhite;
        fg = GColorBlack;
        acc = GColorDarkCandyAppleRed;
        acc2 = GColorDarkGray;
        break;
      default:
        break;
    }
  }

  if (gcolor_equal(acc, bg) || gcolor_equal(acc, fg)) {
    acc = GColorDarkCandyAppleRed;
  }
  s_state.theme.bg = bg;
  s_state.theme.fg = fg;
  s_state.theme.accent = acc;
  s_state.theme.accent2 = acc2;
  s_state.theme.accent_fg = gcolor_legible_over(acc);
  s_state.theme.muted = color_is_dark(bg) ? GColorLightGray : GColorDarkGray;
  s_state.theme.mode = mode;
}

static void load_default_slots(void) {
  static const struct { uint8_t icon; const char *name; } k_defaults[SLOT_COUNT] = {
    { ICON_COMPASS, "Clairvoyance" },
    { ICON_NOTES,   "Keepebble" },
    { ICON_CAMERA,  "Shutterbeam" },
    { ICON_MUSIC,   "Music" },
    { ICON_BELL,    "Notifications" },
    { ICON_SUN,     "Weather" },
    { ICON_ALARM,   "Alarms" },
    { ICON_HEART,   "Health" },
    { ICON_GEAR,    "Settings" },
  };
  for (uint8_t i = 0; i < SLOT_COUNT; i++) {
    s_state.slots[i].active = true;
    s_state.slots[i].icon_id = k_defaults[i].icon;
    strncpy(s_state.slots[i].name, k_defaults[i].name, MAX_NAME_BYTES);
    s_state.slots[i].name[MAX_NAME_BYTES] = '\0';
  }
}

void store_init(void) {
  memset(&s_state, 0, sizeof(s_state));
  if (persist_exists(PERSIST_KEY_SLOTS)) {
    int got = persist_read_data(PERSIST_KEY_SLOTS, s_state.slots, sizeof(s_state.slots));
    if (got != (int)sizeof(s_state.slots)) {
      load_default_slots();
    } else {
      for (uint8_t i = 0; i < SLOT_COUNT; i++) {
        s_state.slots[i].name[MAX_NAME_BYTES] = '\0';
        if (s_state.slots[i].icon_id >= ICON_COUNT) {
          s_state.slots[i].icon_id = ICON_ROCKET;
        }
      }
    }
  } else {
    load_default_slots();
  }

  LaunchpadThemeRaw raw;
  if (persist_exists(PERSIST_KEY_THEME) &&
      persist_read_data(PERSIST_KEY_THEME, &raw, sizeof(raw)) == (int)sizeof(raw)) {
    apply_resolved_colors(raw.bg_argb, raw.fg_argb, raw.accent_argb, raw.accent2_argb, raw.mode);
  } else {
    // Default crisp RxDev parchment/crimson/obsidian until phone pushes live system theme
    GColor def_bg = GColorFromRGB(0xF7, 0xE5, 0xCA);
    GColor def_fg = GColorFromRGB(0x0C, 0x09, 0x10);
    GColor def_acc = GColorDarkCandyAppleRed;
    GColor def_acc2 = GColorFromRGB(0xAA, 0x55, 0x00);
    apply_resolved_colors(def_bg.argb, def_fg.argb, def_acc.argb, def_acc2.argb, THEME_MODE_PHONE);
  }
}

LaunchpadState *store_get(void) {
  return &s_state;
}

void store_unpack_slots(const uint8_t *data, uint16_t len) {
  if (!data || len < 3) return;
  uint16_t pos = 0;
  for (uint8_t i = 0; i < SLOT_COUNT; i++) {
    if (pos + 3 > len) {
      s_state.slots[i].active = false;
      s_state.slots[i].name[0] = '\0';
      continue;
    }
    uint8_t active = data[pos];
    uint8_t icon_id = data[pos + 1];
    uint8_t nlen = data[pos + 2];
    pos += 3;
    if (pos + nlen > len) {
      s_state.slots[i].active = false;
      s_state.slots[i].name[0] = '\0';
      continue;
    }
    s_state.slots[i].active = (active != 0 && nlen > 0);
    s_state.slots[i].icon_id = (icon_id < ICON_COUNT) ? icon_id : ICON_ROCKET;
    uint8_t cp = (nlen <= MAX_NAME_BYTES) ? nlen : MAX_NAME_BYTES;
    if (s_state.slots[i].active && cp > 0) {
      memcpy(s_state.slots[i].name, &data[pos], cp);
    }
    s_state.slots[i].name[s_state.slots[i].active ? cp : 0] = '\0';
    pos = (uint16_t)(pos + nlen);
  }
  persist_write_data(PERSIST_KEY_SLOTS, s_state.slots, sizeof(s_state.slots));
}

void store_set_theme(uint8_t bg_argb, uint8_t fg_argb, uint8_t accent_argb,
                     uint8_t accent2_argb, uint8_t mode) {
  LaunchpadThemeRaw raw = {
    .bg_argb = bg_argb,
    .fg_argb = fg_argb,
    .accent_argb = accent_argb,
    .accent2_argb = accent2_argb,
    .mode = mode,
  };
  apply_resolved_colors(bg_argb, fg_argb, accent_argb, accent2_argb, mode);
  persist_write_data(PERSIST_KEY_THEME, &raw, sizeof(raw));
}

uint8_t store_row_count(uint8_t row) {
  if (row >= 3) return 0;
  uint8_t base = (uint8_t)(row * SLOTS_PER_ROW);
  uint8_t count = 0;
  for (uint8_t i = 0; i < SLOTS_PER_ROW; i++) {
    if (s_state.slots[base + i].active) count++;
  }
  return count;
}

int8_t store_row_nth_slot(uint8_t row, uint8_t nth) {
  if (row >= 3) return -1;
  uint8_t base = (uint8_t)(row * SLOTS_PER_ROW);
  uint8_t seen = 0;
  for (uint8_t i = 0; i < SLOTS_PER_ROW; i++) {
    if (s_state.slots[base + i].active) {
      if (seen == nth) return (int8_t)(base + i);
      seen++;
    }
  }
  return -1;
}
