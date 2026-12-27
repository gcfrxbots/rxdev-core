#include "store.h"
#include <string.h>

#define PERSIST_KEY_SLOTS      1
#define PERSIST_KEY_THEME      2
#define PERSIST_KEY_DELAY      3
#define PERSIST_KEY_ICON_MASK  4
#define PERSIST_KEY_CATEGORIES 5
#define PERSIST_KEY_ICON_SIZE  6
#define PERSIST_KEY_ICON_BASE  10  // keys 10..18 (218 B each)

static LaunchpadState s_state;

static uint16_t clamp_delay(uint16_t ms) {
  if (ms < LAUNCH_DELAY_MIN_MS) return LAUNCH_DELAY_MIN_MS;
  if (ms > LAUNCH_DELAY_MAX_MS) return LAUNCH_DELAY_MAX_MS;
  return ms;
}

static uint8_t clamp_icon_size(uint8_t pct) {
  if (pct < ICON_SIZE_MIN_PCT) return ICON_SIZE_MIN_PCT;
  if (pct > ICON_SIZE_MAX_PCT) return ICON_SIZE_MAX_PCT;
  return pct;
}

static void apply_resolved_colors(uint8_t bg_a, uint8_t fg_a, uint8_t acc_a,
                                  uint8_t acc2_a, uint8_t mode) {
  (void)bg_a;
  (void)fg_a;
#ifdef PBL_COLOR
  // Always keep the warm RxDev / Clairvoyance parchment + obsidian theme;
  // only the accent color changes per the user's picker.
  GColor bg = GColorWhite;
  GColor fg = GColorFromRGB(0x0C, 0x09, 0x10);
  GColor acc = (GColor){ .argb = (uint8_t)(acc_a | 0xC0) };
  GColor acc2 = (GColor){ .argb = (uint8_t)(acc2_a | 0xC0) };

  if (gcolor_equal(acc, GColorWhite) || gcolor_equal(acc, GColorBlack) || gcolor_equal(acc, fg)) {
    acc = GColorDarkCandyAppleRed;
  }
  s_state.theme.bg = bg;
  s_state.theme.fg = fg;
  s_state.theme.accent = acc;
  s_state.theme.accent2 = acc2;
  s_state.theme.accent_fg = gcolor_legible_over(acc);
  s_state.theme.muted = GColorDarkGray;
  s_state.theme.mode = mode;
#else
  (void)acc_a;
  (void)acc2_a;
  s_state.theme.bg = GColorWhite;
  s_state.theme.fg = GColorBlack;
  s_state.theme.accent = GColorBlack;
  s_state.theme.accent2 = GColorBlack;
  s_state.theme.accent_fg = GColorWhite;
  s_state.theme.muted = GColorBlack;
  s_state.theme.mode = mode;
#endif
}

static void load_default_slots(void) {
  static const struct { uint8_t icon; const char *name; } k_defaults[SLOT_COUNT] = {
    { ICON_DIAMOND, "Clairvoyance" },
    { ICON_BULB,    "Keepebble" },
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

static void load_default_categories(void) {
  static const char *const k_default_cats[ROW_COUNT] = {
    "RxDev",
    "Daily",
    "Tools",
  };
  for (uint8_t i = 0; i < ROW_COUNT; i++) {
    strncpy(s_state.categories[i], k_default_cats[i], MAX_CATEGORY_BYTES);
    s_state.categories[i][MAX_CATEGORY_BYTES] = '\0';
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

  if (persist_exists(PERSIST_KEY_CATEGORIES)) {
    int got = persist_read_data(PERSIST_KEY_CATEGORIES, s_state.categories, sizeof(s_state.categories));
    if (got != (int)sizeof(s_state.categories)) {
      load_default_categories();
    } else {
      for (uint8_t i = 0; i < ROW_COUNT; i++) {
        s_state.categories[i][MAX_CATEGORY_BYTES] = '\0';
      }
    }
  } else {
    load_default_categories();
  }

  LaunchpadThemeRaw raw;
  if (persist_exists(PERSIST_KEY_THEME) &&
      persist_read_data(PERSIST_KEY_THEME, &raw, sizeof(raw)) == (int)sizeof(raw)) {
    apply_resolved_colors(raw.bg_argb, raw.fg_argb, raw.accent_argb, raw.accent2_argb, raw.mode);
  } else {
#ifdef PBL_COLOR
    GColor def_acc = GColorDarkCandyAppleRed;
    GColor def_acc2 = GColorFromRGB(0xAA, 0x55, 0x00);
#else
    GColor def_acc = GColorBlack;
    GColor def_acc2 = GColorBlack;
#endif
    apply_resolved_colors(GColorWhite.argb, GColorBlack.argb, def_acc.argb, def_acc2.argb, THEME_MODE_PHONE);
  }

  if (persist_exists(PERSIST_KEY_DELAY)) {
    int saved = persist_read_int(PERSIST_KEY_DELAY);
    s_state.launch_delay_ms = clamp_delay((saved > 0) ? (uint16_t)saved : LAUNCH_DELAY_MS);
  } else {
    s_state.launch_delay_ms = LAUNCH_DELAY_MS;
  }

  if (persist_exists(PERSIST_KEY_ICON_SIZE)) {
    int saved_sz = persist_read_int(PERSIST_KEY_ICON_SIZE);
    s_state.icon_size_pct = clamp_icon_size((saved_sz > 0) ? (uint8_t)saved_sz : ICON_SIZE_DEFAULT_PCT);
  } else {
    s_state.icon_size_pct = ICON_SIZE_DEFAULT_PCT;
  }

  if (persist_exists(PERSIST_KEY_ICON_MASK)) {
    s_state.custom_icon_mask = (uint16_t)persist_read_int(PERSIST_KEY_ICON_MASK);
  } else {
    s_state.custom_icon_mask = 0;
  }

  for (uint8_t i = 0; i < SLOT_COUNT; i++) {
    uint32_t key = (uint32_t)(PERSIST_KEY_ICON_BASE + i);
    if (persist_exists(key)) {
      int n = persist_read_data(key, s_state.custom_icons[i], CUSTOM_ICON_BYTES);
      if (n == CUSTOM_ICON_BYTES &&
          s_state.custom_icons[i][0] == CUSTOM_ICON_W &&
          s_state.custom_icons[i][1] == CUSTOM_ICON_H) {
        s_state.custom_icon_loaded[i] = true;
      }
    }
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

void store_unpack_categories(const uint8_t *data, uint16_t len) {
  if (!data || len < 1) return;
  uint16_t pos = 0;
  for (uint8_t i = 0; i < ROW_COUNT; i++) {
    if (pos + 1 > len) {
      s_state.categories[i][0] = '\0';
      continue;
    }
    uint8_t slen = data[pos++];
    if (pos + slen > len) {
      s_state.categories[i][0] = '\0';
      continue;
    }
    uint8_t cp = (slen <= MAX_CATEGORY_BYTES) ? slen : MAX_CATEGORY_BYTES;
    if (cp > 0) {
      memcpy(s_state.categories[i], &data[pos], cp);
    }
    s_state.categories[i][cp] = '\0';
    pos = (uint16_t)(pos + slen);
  }
  persist_write_data(PERSIST_KEY_CATEGORIES, s_state.categories, sizeof(s_state.categories));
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

void store_set_launch_delay(uint16_t ms) {
  s_state.launch_delay_ms = clamp_delay(ms);
  persist_write_int(PERSIST_KEY_DELAY, (int32_t)s_state.launch_delay_ms);
}

void store_set_icon_size(uint8_t pct) {
  s_state.icon_size_pct = clamp_icon_size(pct);
  persist_write_int(PERSIST_KEY_ICON_SIZE, (int32_t)s_state.icon_size_pct);
}

void store_set_custom_icon_mask(uint16_t mask) {
  s_state.custom_icon_mask = mask;
  persist_write_int(PERSIST_KEY_ICON_MASK, (int32_t)mask);
}

void store_set_custom_icon(uint8_t slot_idx, const uint8_t *data, uint16_t len) {
  if (slot_idx >= SLOT_COUNT || !data || len != CUSTOM_ICON_BYTES) return;
  if (data[0] != CUSTOM_ICON_W || data[1] != CUSTOM_ICON_H) return;
  memcpy(s_state.custom_icons[slot_idx], data, CUSTOM_ICON_BYTES);
  s_state.custom_icon_loaded[slot_idx] = true;
  s_state.custom_icon_mask = (uint16_t)(s_state.custom_icon_mask | (1u << slot_idx));
  persist_write_data((uint32_t)(PERSIST_KEY_ICON_BASE + slot_idx),
                     s_state.custom_icons[slot_idx], CUSTOM_ICON_BYTES);
  persist_write_int(PERSIST_KEY_ICON_MASK, (int32_t)s_state.custom_icon_mask);
}

bool store_has_custom_icon(uint8_t slot_idx) {
  if (slot_idx >= SLOT_COUNT) return false;
  return ((s_state.custom_icon_mask & (1u << slot_idx)) != 0) &&
         s_state.custom_icon_loaded[slot_idx];
}

const uint8_t *store_get_custom_icon(uint8_t slot_idx) {
  if (!store_has_custom_icon(slot_idx)) return NULL;
  return s_state.custom_icons[slot_idx];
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
