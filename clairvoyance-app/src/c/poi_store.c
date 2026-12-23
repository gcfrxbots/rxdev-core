#include "poi_store.h"
#include <pebble.h>
#include <string.h>

#define PERSIST_KEY_BACKLIGHT    1
#define PERSIST_KEY_HEADING_MODE 2
#define PERSIST_KEY_QUEST_COUNT  10
#define PERSIST_KEY_QUEST_BASE   11
#define PERSIST_MAX_QUESTS       6

static ClairvoyanceState s_state;

static void persist_cached_quests(void) {
  uint8_t n = (s_state.quest_count < PERSIST_MAX_QUESTS) ? s_state.quest_count : PERSIST_MAX_QUESTS;
  persist_write_int(PERSIST_KEY_QUEST_COUNT, (int32_t)n);
  for (uint8_t i = 0; i < n; i++) {
    persist_write_data((uint32_t)(PERSIST_KEY_QUEST_BASE + i), &s_state.quests[i], sizeof(ClairvoyanceQuest));
  }
}

static void load_cached_quests(void) {
  if (!persist_exists(PERSIST_KEY_QUEST_COUNT)) {
    s_state.quest_count = 0;
    return;
  }
  int32_t n = persist_read_int(PERSIST_KEY_QUEST_COUNT);
  if (n < 0) n = 0;
  if (n > PERSIST_MAX_QUESTS) n = PERSIST_MAX_QUESTS;
  uint8_t loaded = 0;
  for (int32_t i = 0; i < n; i++) {
    uint32_t key = (uint32_t)(PERSIST_KEY_QUEST_BASE + i);
    if (!persist_exists(key)) break;
    int got = persist_read_data(key, &s_state.quests[loaded], sizeof(ClairvoyanceQuest));
    if (got == (int)sizeof(ClairvoyanceQuest)) {
      s_state.quests[loaded].title[MAX_QUEST_TITLE_BYTES] = '\0';
      s_state.quests[loaded].due[MAX_QUEST_DUE_BYTES] = '\0';
      s_state.quests[loaded].loc[MAX_QUEST_LOC_BYTES] = '\0';
      loaded++;
    }
  }
  s_state.quest_count = loaded;
}

static uint8_t normalize_heading_mode(uint8_t mode) {
  return (mode == HEADING_PHONE) ? HEADING_PHONE : HEADING_WATCH;
}

void poi_store_init(void) {
  memset(&s_state, 0, sizeof(s_state));
  s_state.range_m = 500;
  s_state.speed_tier = 0;
  s_state.heading_mode = persist_exists(PERSIST_KEY_HEADING_MODE)
      ? normalize_heading_mode((uint8_t)persist_read_int(PERSIST_KEY_HEADING_MODE))
      : HEADING_WATCH;
  s_state.keep_backlight = persist_exists(PERSIST_KEY_BACKLIGHT)
      ? persist_read_bool(PERSIST_KEY_BACKLIGHT)
      : true;
  s_state.max_pois = 24;
  s_state.xp_level = 1;
  s_state.xp_in_level = 150;
  s_state.xp_for_next = 500;
  s_state.status_code = STATUS_SEARCHING;
  strncpy(s_state.status_text, "Scanning nearby...", sizeof(s_state.status_text) - 1);

  // Restore last-synced quests immediately on launch (never show fake placeholder quests).
  load_cached_quests();
  s_state.poi_gen = 1;
  s_state.quest_gen = 1;
}

ClairvoyanceState *poi_store_get(void) {
  return &s_state;
}

static void unpack_records_into(const uint8_t *data, uint16_t len, uint8_t start_idx) {
  if (!data || len < 1) return;

  uint8_t count = data[0];
  uint16_t pos = 1;
  uint8_t parsed = start_idx;
  for (uint8_t i = 0; i < count && parsed < MAX_POIS; i++) {
    if (pos + 7 > len) break;
    uint16_t bearing = (uint16_t)data[pos] | ((uint16_t)data[pos + 1] << 8);
    uint16_t dist = (uint16_t)data[pos + 2] | ((uint16_t)data[pos + 3] << 8);
    uint8_t icon_id = data[pos + 4];
    uint8_t meta = data[pos + 5];
    uint8_t name_len = data[pos + 6];
    pos += 7;
    if (pos + name_len > len) break;

    ClairvoyancePoi *poi = &s_state.pois[parsed];
    bool is_dest = (meta & POI_FLAG_DESTINATION) != 0;
    bool is_park = (meta & POI_FLAG_PARKING) != 0;
    bool is_home = (meta & POI_FLAG_HOME) != 0;
    poi->bearing_deg = bearing % 360;
    poi->dist_m = dist;
    poi->is_destination = is_dest;
    poi->is_parking = is_park;
    poi->is_home = is_home;
    poi->priority_rank = meta & 0x0F;
    if (is_park) {
      poi->icon_id = ICON_PARKING_CAR;
    } else if (is_home) {
      poi->icon_id = ICON_HOME;
    } else if (is_dest) {
      poi->icon_id = (icon_id == ICON_PARKING_CAR || icon_id >= 64) ? ICON_QUEST_MARKER : icon_id;
    } else {
      poi->icon_id = (icon_id == ICON_QUEST_MARKER || icon_id == ICON_PARKING_CAR || icon_id >= 64)
          ? ICON_DEFAULT_LANDMARK
          : icon_id;
    }

    uint8_t copy_len = (name_len <= MAX_POI_NAME_BYTES) ? name_len : MAX_POI_NAME_BYTES;
    if (copy_len > 0) {
      memcpy(poi->name, &data[pos], copy_len);
    }
    poi->name[copy_len] = '\0';

    pos += name_len;
    parsed++;
  }
  s_state.poi_count = parsed;
}

void poi_store_unpack_batch(const uint8_t *data, uint16_t len) {
  if (!data || len < 1) return;
  s_state.poi_count = 0;
  unpack_records_into(data, len, 0);
  s_state.poi_gen++;
}

void poi_store_append_batch(const uint8_t *data, uint16_t len) {
  if (!data || len < 1) return;
  unpack_records_into(data, len, s_state.poi_count);
  s_state.poi_gen++;
}

void poi_store_set_max_pois(uint8_t max_pois) {
  if (max_pois < 8) max_pois = 8;
  if (max_pois > MAX_POIS) max_pois = MAX_POIS;
  s_state.max_pois = max_pois;
}

void poi_store_set_heading_mode(uint8_t heading_mode) {
  uint8_t norm = normalize_heading_mode(heading_mode);
  if (s_state.heading_mode != norm || !persist_exists(PERSIST_KEY_HEADING_MODE)) {
    s_state.heading_mode = norm;
    persist_write_int(PERSIST_KEY_HEADING_MODE, norm);
  }
}

void poi_store_set_keep_backlight(bool enabled) {
  if (s_state.keep_backlight != enabled || !persist_exists(PERSIST_KEY_BACKLIGHT)) {
    s_state.keep_backlight = enabled;
    persist_write_bool(PERSIST_KEY_BACKLIGHT, enabled);
  }
}

void poi_store_set_state(int16_t declination_deg, uint16_t range_m,
                         uint8_t speed_tier, uint8_t heading_mode) {
  s_state.declination_deg = declination_deg;
  s_state.range_m = (range_m >= 50) ? range_m : 500;
  s_state.speed_tier = speed_tier;
  poi_store_set_heading_mode(heading_mode);
  s_state.poi_gen++;
}

void poi_store_set_phone_heading(uint16_t heading_deg, bool needs_calib) {
  s_state.phone_heading_deg = heading_deg % 360;
  s_state.has_phone_heading = true;
  s_state.phone_compass_needs_calib = needs_calib;
}

void poi_store_set_watch_compass_calib(bool needs_calib) {
  s_state.watch_compass_needs_calib = needs_calib;
}

void poi_store_set_status(uint8_t status_code, const char *text) {
  s_state.status_code = status_code;
  if (text) {
    strncpy(s_state.status_text, text, sizeof(s_state.status_text) - 1);
    s_state.status_text[sizeof(s_state.status_text) - 1] = '\0';
  } else {
    s_state.status_text[0] = '\0';
  }
}

void poi_store_unpack_quests(const uint8_t *data, uint16_t len, bool append) {
  if (!data || len < 1) return;
  if (!append) s_state.quest_count = 0;
  uint8_t count = data[0];
  uint16_t pos = 1;
  uint8_t parsed = s_state.quest_count;
  for (uint8_t i = 0; i < count && parsed < MAX_QUESTS; i++) {
    if (pos + 5 > len) break;
    uint8_t flags = data[pos];
    uint8_t imp = data[pos + 1];
    uint8_t tlen = data[pos + 2];
    uint8_t dlen = data[pos + 3];
    uint8_t llen = data[pos + 4];
    pos += 5;
    if (pos + tlen + dlen + llen > len) break;

    ClairvoyanceQuest *q = &s_state.quests[parsed];
    q->flags = flags;
    q->importance = (imp >= 1 && imp <= 5) ? imp : 2;
    uint8_t tc = (tlen <= MAX_QUEST_TITLE_BYTES) ? tlen : MAX_QUEST_TITLE_BYTES;
    if (tc) memcpy(q->title, &data[pos], tc);
    q->title[tc] = '\0';
    pos += tlen;

    uint8_t dc = (dlen <= MAX_QUEST_DUE_BYTES) ? dlen : MAX_QUEST_DUE_BYTES;
    if (dc) memcpy(q->due, &data[pos], dc);
    q->due[dc] = '\0';
    pos += dlen;

    uint8_t lc = (llen <= MAX_QUEST_LOC_BYTES) ? llen : MAX_QUEST_LOC_BYTES;
    if (lc) memcpy(q->loc, &data[pos], lc);
    q->loc[lc] = '\0';
    pos += llen;
    parsed++;
  }
  s_state.quest_count = parsed;
  s_state.quest_gen++;
  persist_cached_quests();
}

void poi_store_remove_quest(uint8_t idx) {
  if (idx >= s_state.quest_count) return;
  for (uint8_t i = idx; i + 1 < s_state.quest_count; i++) {
    s_state.quests[i] = s_state.quests[i + 1];
  }
  s_state.quest_count--;
  s_state.quest_gen++;
  persist_cached_quests();
}

void poi_store_set_active_quest(uint8_t idx) {
  if (idx >= s_state.quest_count) return;
  for (uint8_t i = 0; i < s_state.quest_count; i++) {
    s_state.quests[i].flags &= (uint8_t)~QUEST_FLAG_ACTIVE;
  }
  ClairvoyanceQuest picked = s_state.quests[idx];
  picked.flags |= QUEST_FLAG_ACTIVE;
  for (uint8_t i = idx; i > 0; i--) {
    s_state.quests[i] = s_state.quests[i - 1];
  }
  s_state.quests[0] = picked;
  s_state.quest_gen++;
  persist_cached_quests();
}

void poi_store_clear_active_quest(void) {
  bool changed = false;
  for (uint8_t i = 0; i < s_state.quest_count; i++) {
    if (s_state.quests[i].flags & QUEST_FLAG_ACTIVE) {
      s_state.quests[i].flags &= (uint8_t)~QUEST_FLAG_ACTIVE;
      changed = true;
    }
  }
  if (changed) {
    s_state.quest_gen++;
    persist_cached_quests();
  }
}

void poi_store_set_xp(uint8_t level, uint16_t xp_in_level, uint16_t xp_for_next) {
  s_state.xp_level = level > 0 ? level : 1;
  s_state.xp_in_level = xp_in_level;
  s_state.xp_for_next = xp_for_next > 0 ? xp_for_next : 500;
}

void poi_store_clear_oracle(void) {
  s_state.oracle_count = 0;
  s_state.oracle_done = false;
  s_state.oracle_empty_msg[0] = '\0';
}

void poi_store_set_oracle_empty(const char *msg) {
  s_state.oracle_count = 0;
  s_state.oracle_done = true;
  strncpy(s_state.oracle_empty_msg, (msg && msg[0]) ? msg : "No new quests found",
          sizeof(s_state.oracle_empty_msg) - 1);
  s_state.oracle_empty_msg[sizeof(s_state.oracle_empty_msg) - 1] = '\0';
}

void poi_store_set_oracle_item(uint8_t idx, uint8_t importance, const char *title, const char *due, const char *loc) {
  if (idx == 0) {
    s_state.oracle_count = 0;
    s_state.oracle_done = true;
  }
  if (s_state.oracle_count >= MAX_ORACLE_ITEMS || !title || !title[0]) return;
  OracleSuggestion *o = &s_state.oracle[s_state.oracle_count++];
  o->index = idx;
  o->importance = (importance >= 1 && importance <= 5) ? importance : 2;
  strncpy(o->title, title, MAX_QUEST_TITLE_BYTES);
  o->title[MAX_QUEST_TITLE_BYTES] = '\0';
  strncpy(o->due, due ? due : "", MAX_QUEST_DUE_BYTES);
  o->due[MAX_QUEST_DUE_BYTES] = '\0';
  strncpy(o->loc, loc ? loc : "Home", MAX_QUEST_LOC_BYTES);
  o->loc[MAX_QUEST_LOC_BYTES] = '\0';
}

void poi_store_remove_oracle_item(uint8_t list_idx) {
  if (list_idx >= s_state.oracle_count) return;
  for (uint8_t i = list_idx; i + 1 < s_state.oracle_count; i++) {
    s_state.oracle[i] = s_state.oracle[i + 1];
  }
  s_state.oracle_count--;
}

void poi_store_set_voice_preview(uint8_t importance, const char *title, const char *due, const char *loc) {
  if (!title || !title[0]) return;
  s_state.has_voice_preview = true;
  s_state.voice_failed = false;
  s_state.voice_err_msg[0] = '\0';
  OracleSuggestion *o = &s_state.voice_preview;
  o->index = 0;
  o->importance = (importance >= 1 && importance <= 5) ? importance : 2;
  strncpy(o->title, title, MAX_QUEST_TITLE_BYTES);
  o->title[MAX_QUEST_TITLE_BYTES] = '\0';
  strncpy(o->due, due ? due : "", MAX_QUEST_DUE_BYTES);
  o->due[MAX_QUEST_DUE_BYTES] = '\0';
  strncpy(o->loc, loc ? loc : "Home", MAX_QUEST_LOC_BYTES);
  o->loc[MAX_QUEST_LOC_BYTES] = '\0';
}

void poi_store_set_voice_error(const char *msg) {
  s_state.has_voice_preview = false;
  s_state.voice_failed = true;
  strncpy(s_state.voice_err_msg, (msg && msg[0]) ? msg : "Voice quest failed",
          sizeof(s_state.voice_err_msg) - 1);
  s_state.voice_err_msg[sizeof(s_state.voice_err_msg) - 1] = '\0';
}

void poi_store_clear_voice_preview(void) {
  s_state.has_voice_preview = false;
  s_state.voice_failed = false;
  s_state.voice_err_msg[0] = '\0';
}
