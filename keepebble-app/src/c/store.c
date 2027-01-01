#include "store.h"
#include <pebble.h>
#include <string.h>

#define PERSIST_KEY_HEADER     1
#define PERSIST_KEY_LISTS_META 2
#define PERSIST_KEY_SYNC_INTERVAL 3
#define PERSIST_KEY_KITTY_CHANCE_BPS 5
#define PERSIST_KEY_LAST_SYNC_TS 6
#define PERSIST_KEY_SCROLL_SPEED_PCT 7
#define PERSIST_KEY_ITEMS_BASE 10
#define PERSIST_KEY_LISTS_BASE 50
#define PERSIST_MAGIC          0x504B4531UL  // "PKE1"
#define MAX_CACHED_ITEMS       48
#define ITEMS_PER_CHUNK        2
#define LISTS_PER_CHUNK        4
#define SAVE_DEBOUNCE_MS       250

#if PBL_DISPLAY_WIDTH >= 200
#define ITEM_POOL_CAPACITY 220
#else
#define ITEM_POOL_CAPACITY 120
#endif

typedef struct {
  uint32_t hash;
  uint16_t offset;
  uint8_t count;
} KeepListCacheEntry;

typedef struct {
  uint32_t magic;
  uint32_t active_list_hash;
  uint8_t active_color_id;
  uint8_t item_count;
  char active_title[MAX_TITLE_LEN];
} PersistHeader;

typedef struct {
  KeepItem items[ITEMS_PER_CHUNK];
} PersistItemChunk;

typedef struct {
  uint32_t magic;
  uint8_t list_count;
} PersistListsMeta;

typedef struct {
  KeepListMeta lists[LISTS_PER_CHUNK];
} PersistListsChunk;

static KeepStore s_store;

// Staging buffers so incoming phone streams swap atomically into s_store all at once.
static KeepListMeta s_stage_lists[MAX_LISTS];
static bool s_stage_list_seen[MAX_LISTS];
static uint16_t s_stage_list_seq = 0;
static uint8_t s_stage_list_total = 0;
static uint8_t s_stage_list_received = 0;

static KeepItem s_stage_items[MAX_ITEMS];
static bool s_stage_item_seen[MAX_ITEMS];
static uint16_t s_stage_item_seq = 0;
static uint32_t s_stage_item_hash = 0;
static uint8_t s_stage_item_color = KEEP_COLOR_YELLOW;
static char s_stage_item_title[MAX_TITLE_LEN];
static uint8_t s_stage_item_expected = 0;
static uint8_t s_stage_item_count = 0;
static uint8_t s_stage_item_received = 0;
static bool s_stage_item_active = false;
static bool s_stage_item_is_preload = false;

// In-RAM multi-list item cache pool so opening any list from "Your Lists" is instant.
static KeepListCacheEntry s_list_cache[MAX_LISTS];
static uint8_t s_list_cache_count = 0;
static KeepItem s_pool[ITEM_POOL_CAPACITY];
static uint16_t s_pool_used = 0;

// Track newly added or changed items during live syncs so UI can pop them in.
static uint32_t s_pop_hashes[MAX_POP_ITEMS];
static uint8_t s_pop_count = 0;
static uint32_t s_pop_seq = 0;
static bool s_active_list_loaded = false;
static bool s_initial_sync_done = false;

// Dirty flags + debounced persistence so BLE inbox callbacks never stall on flash writes.
static bool s_items_dirty = false;
static bool s_lists_dirty = false;
static bool s_last_sync_dirty = false;
static AppTimer *s_save_timer = NULL;

static void pop_add_hash(uint32_t hash) {
  if (hash == 0 || s_pop_count >= MAX_POP_ITEMS) return;
  for (uint8_t i = 0; i < s_pop_count; i++) {
    if (s_pop_hashes[i] == hash) return;
  }
  s_pop_hashes[s_pop_count++] = hash;
}

static uint16_t normalize_sync_interval(uint16_t seconds) {
  if (seconds == 0) return 0;
  if (seconds < 5) return 5;
  if (seconds > 3600) return 3600;
  return seconds;
}

static uint16_t normalize_kitty_bps(uint16_t bps) {
  return (bps > 10000) ? 10000 : bps;
}

static uint16_t normalize_scroll_speed_pct(uint16_t pct) {
  if (pct == 0) return DEFAULT_SCROLL_SPEED_PCT;
  if (pct < MIN_SCROLL_SPEED_PCT) return MIN_SCROLL_SPEED_PCT;
  if (pct > MAX_SCROLL_SPEED_PCT) return MAX_SCROLL_SPEED_PCT;
  return pct;
}

static void safe_copy(char *dst, size_t dst_size, const char *src) {
  if (!dst || dst_size == 0) return;
  if (!src) {
    dst[0] = '\0';
    return;
  }
  strncpy(dst, src, dst_size - 1);
  dst[dst_size - 1] = '\0';
}

static int cache_find_index(uint32_t list_hash) {
  if (list_hash == 0) return -1;
  for (uint8_t i = 0; i < s_list_cache_count; i++) {
    if (s_list_cache[i].hash == list_hash) return (int)i;
  }
  return -1;
}

static void cache_remove_at(int idx) {
  if (idx < 0 || idx >= (int)s_list_cache_count) return;
  uint16_t rem_off = s_list_cache[idx].offset;
  uint8_t rem_cnt = s_list_cache[idx].count;

  if (rem_cnt > 0 && (uint16_t)(rem_off + rem_cnt) <= s_pool_used) {
    uint16_t tail_count = (uint16_t)(s_pool_used - (rem_off + rem_cnt));
    if (tail_count > 0) {
      memmove(&s_pool[rem_off], &s_pool[rem_off + rem_cnt], sizeof(KeepItem) * tail_count);
    }
    s_pool_used = (uint16_t)(s_pool_used - rem_cnt);
    for (uint8_t i = 0; i < s_list_cache_count; i++) {
      if ((int)i != idx && s_list_cache[i].offset > rem_off) {
        s_list_cache[i].offset = (uint16_t)(s_list_cache[i].offset - rem_cnt);
      }
    }
  }

  for (uint8_t i = (uint8_t)idx; i + 1 < s_list_cache_count; i++) {
    s_list_cache[i] = s_list_cache[i + 1];
  }
  if (s_list_cache_count > 0) {
    s_list_cache_count--;
  }
}

static int find_meta_rank(uint32_t list_hash) {
  for (uint8_t i = 0; i < s_store.list_count; i++) {
    if (s_store.lists[i].hash == list_hash) return (int)i;
  }
  return 255;
}

static bool cache_evict_one_lru(uint32_t protected_hash) {
  int victim = -1;
  int worst_rank = -1;
  for (uint8_t i = 0; i < s_list_cache_count; i++) {
    uint32_t h = s_list_cache[i].hash;
    if (h == protected_hash || h == s_store.active_list_hash) continue;
    int rank = find_meta_rank(h);
    if (rank >= worst_rank) {
      worst_rank = rank;
      victim = (int)i;
    }
  }
  if (victim < 0) return false;
  cache_remove_at(victim);
  return true;
}

static void cache_put_list(uint32_t list_hash, const KeepItem *items, uint8_t count) {
  if (list_hash == 0) return;
  int existing = cache_find_index(list_hash);
  if (existing >= 0) {
    cache_remove_at(existing);
  }

  if (count > MAX_ITEMS) count = MAX_ITEMS;
  if (count > ITEM_POOL_CAPACITY) count = ITEM_POOL_CAPACITY;

  while ((s_pool_used + count > ITEM_POOL_CAPACITY || s_list_cache_count >= MAX_LISTS)) {
    if (!cache_evict_one_lru(list_hash)) break;
  }
  if (s_pool_used + count > ITEM_POOL_CAPACITY) {
    count = (uint8_t)(ITEM_POOL_CAPACITY - s_pool_used);
  }
  if (s_list_cache_count >= MAX_LISTS) {
    return;
  }

  KeepListCacheEntry *entry = &s_list_cache[s_list_cache_count++];
  entry->hash = list_hash;
  entry->offset = s_pool_used;
  entry->count = count;
  if (count > 0 && items) {
    memcpy(&s_pool[s_pool_used], items, sizeof(KeepItem) * count);
    s_pool_used = (uint16_t)(s_pool_used + count);
  }
}

static bool cache_load_into_active(uint32_t list_hash) {
  int idx = cache_find_index(list_hash);
  if (idx < 0) return false;
  KeepListCacheEntry *entry = &s_list_cache[idx];
  uint8_t count = entry->count;
  if (count > MAX_ITEMS) count = MAX_ITEMS;
  if (count > 0) {
    memcpy(s_store.items, &s_pool[entry->offset], sizeof(KeepItem) * count);
  }
  s_store.item_count = count;
  s_store.expected_item_count = count;
  return true;
}

static uint32_t fnv1a_byte(uint32_t hash, uint8_t b) {
  return (hash ^ b) * 0x01000193UL;
}

static uint32_t fnv1a_u32_le(uint32_t hash, uint32_t val) {
  hash = fnv1a_byte(hash, (uint8_t)(val & 0xFF));
  hash = fnv1a_byte(hash, (uint8_t)((val >> 8) & 0xFF));
  hash = fnv1a_byte(hash, (uint8_t)((val >> 16) & 0xFF));
  return fnv1a_byte(hash, (uint8_t)((val >> 24) & 0xFF));
}

static uint32_t fnv1a_cstr_step(uint32_t hash, const char *s) {
  if (s) {
    while (*s) {
      hash = fnv1a_byte(hash, (uint8_t)(*s++));
    }
  }
  return fnv1a_byte(hash, 0);
}

static uint32_t fnv1a_cstr(const char *s) {
  uint32_t hash = 0x811c9dc5UL;
  if (!s) return hash;
  while (*s) {
    hash ^= (uint8_t)(*s++);
    hash *= 0x01000193UL;
  }
  return hash;
}

static void save_timer_cb(void *ctx) {
  (void)ctx;
  s_save_timer = NULL;
  store_save_cache_if_dirty();
}

void store_init(void) {
  memset(&s_store, 0, sizeof(s_store));
  memset(s_list_cache, 0, sizeof(s_list_cache));
  s_list_cache_count = 0;
  s_pool_used = 0;
  safe_copy(s_store.active_title, sizeof(s_store.active_title), "Shopping List");
  s_store.active_color_id = KEEP_COLOR_YELLOW;
  s_store.sync_status = STATUS_SYNCING;
  s_store.sync_interval_sec = 15;
  s_store.kitty_chance_bps = 200;
  s_store.scroll_speed_pct = DEFAULT_SCROLL_SPEED_PCT;
  s_pop_count = 0;
  s_pop_seq = 0;
  s_active_list_loaded = false;
  s_initial_sync_done = false;
  s_items_dirty = false;
  s_lists_dirty = false;
  s_last_sync_dirty = false;
  if (s_save_timer) {
    app_timer_cancel(s_save_timer);
    s_save_timer = NULL;
  }

  if (persist_exists(PERSIST_KEY_SYNC_INTERVAL)) {
    int32_t saved_interval = persist_read_int(PERSIST_KEY_SYNC_INTERVAL);
    if (saved_interval >= 0 && saved_interval <= 3600) {
      s_store.sync_interval_sec = normalize_sync_interval((uint16_t)saved_interval);
    }
  }
  if (persist_exists(PERSIST_KEY_KITTY_CHANCE_BPS)) {
    int32_t saved_kitty = persist_read_int(PERSIST_KEY_KITTY_CHANCE_BPS);
    if (saved_kitty >= 0 && saved_kitty <= 10000) {
      s_store.kitty_chance_bps = normalize_kitty_bps((uint16_t)saved_kitty);
    }
  }
  if (persist_exists(PERSIST_KEY_SCROLL_SPEED_PCT)) {
    int32_t saved_scroll = persist_read_int(PERSIST_KEY_SCROLL_SPEED_PCT);
    if (saved_scroll >= MIN_SCROLL_SPEED_PCT && saved_scroll <= MAX_SCROLL_SPEED_PCT) {
      s_store.scroll_speed_pct = normalize_scroll_speed_pct((uint16_t)saved_scroll);
    }
  }
  if (persist_exists(PERSIST_KEY_LAST_SYNC_TS)) {
    int32_t saved_ts = persist_read_int(PERSIST_KEY_LAST_SYNC_TS);
    if (saved_ts > 0) {
      s_store.last_sync_ts = (uint32_t)saved_ts;
    }
  }

  if (persist_exists(PERSIST_KEY_HEADER)) {
    PersistHeader hdr;
    int read = persist_read_data(PERSIST_KEY_HEADER, &hdr, sizeof(hdr));
    if (read == (int)sizeof(hdr) && hdr.magic == PERSIST_MAGIC) {
      s_store.active_list_hash = hdr.active_list_hash;
      s_store.active_color_id = hdr.active_color_id;
      safe_copy(s_store.active_title, sizeof(s_store.active_title), hdr.active_title);

      uint8_t cached = hdr.item_count;
      if (cached > MAX_CACHED_ITEMS) cached = MAX_CACHED_ITEMS;
      if (cached > MAX_ITEMS) cached = MAX_ITEMS;

      uint8_t loaded = 0;
      for (uint8_t chunk_idx = 0; loaded < cached; chunk_idx++) {
        PersistItemChunk chunk;
        uint32_t key = PERSIST_KEY_ITEMS_BASE + chunk_idx;
        if (!persist_exists(key)) break;
        if (persist_read_data(key, &chunk, sizeof(chunk)) != (int)sizeof(chunk)) break;

        for (uint8_t j = 0; j < ITEMS_PER_CHUNK && loaded < cached; j++) {
          s_store.items[loaded] = chunk.items[j];
          s_store.items[loaded].text[MAX_TEXT_LEN - 1] = '\0';
          loaded++;
        }
      }
      s_store.item_count = loaded;
      s_store.expected_item_count = loaded;
    }
  }

  if (persist_exists(PERSIST_KEY_LISTS_META)) {
    PersistListsMeta lmeta;
    if (persist_read_data(PERSIST_KEY_LISTS_META, &lmeta, sizeof(lmeta)) == (int)sizeof(lmeta) &&
        lmeta.magic == PERSIST_MAGIC) {
      uint8_t cached_lists = lmeta.list_count;
      if (cached_lists > MAX_LISTS) cached_lists = MAX_LISTS;
      uint8_t loaded_lists = 0;
      for (uint8_t chunk_idx = 0; loaded_lists < cached_lists; chunk_idx++) {
        PersistListsChunk chunk;
        uint32_t key = PERSIST_KEY_LISTS_BASE + chunk_idx;
        if (!persist_exists(key)) break;
        if (persist_read_data(key, &chunk, sizeof(chunk)) != (int)sizeof(chunk)) break;

        for (uint8_t j = 0; j < LISTS_PER_CHUNK && loaded_lists < cached_lists; j++) {
          s_store.lists[loaded_lists] = chunk.lists[j];
          s_store.lists[loaded_lists].title[MAX_TITLE_LEN - 1] = '\0';
          loaded_lists++;
        }
      }
      s_store.list_count = loaded_lists;
    }
  }

  if (s_store.active_list_hash != 0 && s_store.item_count > 0) {
    cache_put_list(s_store.active_list_hash, s_store.items, s_store.item_count);
    s_active_list_loaded = true;
  }
}

void store_set_sync_interval(uint16_t seconds) {
  uint16_t norm = normalize_sync_interval(seconds);
  if (s_store.sync_interval_sec != norm) {
    s_store.sync_interval_sec = norm;
    persist_write_int(PERSIST_KEY_SYNC_INTERVAL, (int32_t)norm);
  }
}

void store_set_kitty_chance_bps(uint16_t bps) {
  uint16_t norm = normalize_kitty_bps(bps);
  if (s_store.kitty_chance_bps != norm) {
    s_store.kitty_chance_bps = norm;
    persist_write_int(PERSIST_KEY_KITTY_CHANCE_BPS, (int32_t)norm);
  }
}

void store_set_scroll_speed_pct(uint16_t pct) {
  uint16_t norm = normalize_scroll_speed_pct(pct);
  if (s_store.scroll_speed_pct != norm) {
    s_store.scroll_speed_pct = norm;
    persist_write_int(PERSIST_KEY_SCROLL_SPEED_PCT, (int32_t)norm);
  }
}

bool store_is_item_popping(uint32_t item_hash) {
  if (item_hash == 0 || s_pop_count == 0) return false;
  for (uint8_t i = 0; i < s_pop_count; i++) {
    if (s_pop_hashes[i] == item_hash) return true;
  }
  return false;
}

uint8_t store_get_pop_count(void) {
  return s_pop_count;
}

uint32_t store_get_pop_seq(void) {
  return s_pop_seq;
}

void store_clear_pop_items(void) {
  s_pop_count = 0;
}

void store_deinit(void) {
  if (s_save_timer) {
    app_timer_cancel(s_save_timer);
    s_save_timer = NULL;
  }
  store_save_cache_if_dirty();
}

void store_mark_initial_sync_done(void) {
  s_initial_sync_done = true;
  s_store.last_sync_ts = (uint32_t)time(NULL);
  s_last_sync_dirty = true;
  store_schedule_save_cache();
}

bool store_is_initial_sync_done(void) {
  return s_initial_sync_done;
}

bool store_is_cache_stale(uint32_t max_age_sec) {
  if (s_store.last_sync_ts == 0) return true;
  uint32_t now = (uint32_t)time(NULL);
  if (now < s_store.last_sync_ts) return true;
  return (now - s_store.last_sync_ts) > max_age_sec;
}

uint32_t store_compute_active_digest(void) {
  if (s_store.active_list_hash == 0) return 0;
  uint32_t h = 0x811c9dc5UL;
  h = fnv1a_u32_le(h, s_store.active_list_hash);
  h = fnv1a_byte(h, s_store.active_color_id);
  h = fnv1a_cstr_step(h, s_store.active_title);
  h = fnv1a_byte(h, s_store.item_count);
  for (uint8_t i = 0; i < s_store.item_count; i++) {
    h = fnv1a_u32_le(h, s_store.items[i].hash);
    h = fnv1a_byte(h, s_store.items[i].checked ? 1 : 0);
    h = fnv1a_cstr_step(h, s_store.items[i].text);
  }
  return (h == 0) ? 1UL : h;
}

uint32_t store_compute_meta_digest(void) {
  if (s_store.list_count == 0) return 0;
  uint32_t h = 0x811c9dc5UL;
  h = fnv1a_byte(h, s_store.list_count);
  for (uint8_t i = 0; i < s_store.list_count; i++) {
    h = fnv1a_u32_le(h, s_store.lists[i].hash);
    h = fnv1a_byte(h, s_store.lists[i].color_id);
    h = fnv1a_byte(h, s_store.lists[i].unchecked_count);
    h = fnv1a_cstr_step(h, s_store.lists[i].title);
  }
  return (h == 0) ? 1UL : h;
}

void store_schedule_save_cache(void) {
  if (s_save_timer) {
    app_timer_cancel(s_save_timer);
  }
  s_save_timer = app_timer_register(SAVE_DEBOUNCE_MS, save_timer_cb, NULL);
}

void store_save_cache_if_dirty(void) {
  if (s_items_dirty) {
    uint8_t to_save = s_store.item_count;
    if (to_save > MAX_CACHED_ITEMS) to_save = MAX_CACHED_ITEMS;

    PersistHeader hdr;
    memset(&hdr, 0, sizeof(hdr));
    hdr.magic = PERSIST_MAGIC;
    hdr.active_list_hash = s_store.active_list_hash;
    hdr.active_color_id = s_store.active_color_id;
    hdr.item_count = to_save;
    safe_copy(hdr.active_title, sizeof(hdr.active_title), s_store.active_title);
    persist_write_data(PERSIST_KEY_HEADER, &hdr, sizeof(hdr));

    uint8_t saved = 0;
    for (uint8_t chunk_idx = 0; saved < to_save; chunk_idx++) {
      PersistItemChunk chunk;
      memset(&chunk, 0, sizeof(chunk));
      for (uint8_t j = 0; j < ITEMS_PER_CHUNK && saved < to_save; j++) {
        chunk.items[j] = s_store.items[saved];
        saved++;
      }
      persist_write_data(PERSIST_KEY_ITEMS_BASE + chunk_idx, &chunk, sizeof(chunk));
    }
    s_items_dirty = false;
  }

  if (s_lists_dirty) {
    uint8_t lists_to_save = s_store.list_count;
    if (lists_to_save > MAX_LISTS) lists_to_save = MAX_LISTS;
    PersistListsMeta lmeta;
    memset(&lmeta, 0, sizeof(lmeta));
    lmeta.magic = PERSIST_MAGIC;
    lmeta.list_count = lists_to_save;
    persist_write_data(PERSIST_KEY_LISTS_META, &lmeta, sizeof(lmeta));

    uint8_t saved_lists = 0;
    for (uint8_t chunk_idx = 0; saved_lists < lists_to_save; chunk_idx++) {
      PersistListsChunk chunk;
      memset(&chunk, 0, sizeof(chunk));
      for (uint8_t j = 0; j < LISTS_PER_CHUNK && saved_lists < lists_to_save; j++) {
        chunk.lists[j] = s_store.lists[saved_lists];
        saved_lists++;
      }
      persist_write_data(PERSIST_KEY_LISTS_BASE + chunk_idx, &chunk, sizeof(chunk));
    }
    s_lists_dirty = false;
  }

  if (s_last_sync_dirty) {
    if (s_store.last_sync_ts > 0) {
      persist_write_int(PERSIST_KEY_LAST_SYNC_TS, (int32_t)s_store.last_sync_ts);
    }
    s_last_sync_dirty = false;
  }
}

void store_save_cache(void) {
  s_items_dirty = true;
  s_lists_dirty = true;
  s_last_sync_dirty = true;
  store_save_cache_if_dirty();
}

KeepStore *store_get(void) {
  return &s_store;
}

bool store_clear_lists(uint16_t seq) {
  s_stage_list_seq = seq;
  s_stage_list_total = 0;
  s_stage_list_received = 0;
  s_store.list_count = 0;
  s_store.list_seq = seq;
  s_lists_dirty = true;
  store_schedule_save_cache();
  return true;
}

bool store_apply_list_meta(uint16_t seq, uint8_t index, uint8_t total,
                           uint32_t list_hash, uint8_t color_id,
                           uint8_t unchecked_count, const char *title) {
  if (total == 0 || index >= MAX_LISTS) return false;
  if (total > MAX_LISTS) total = MAX_LISTS;
  if (index >= total) return false;

  if (seq != s_stage_list_seq) {
    s_stage_list_seq = seq;
    s_stage_list_total = total;
    s_stage_list_received = 0;
    memset(s_stage_lists, 0, sizeof(s_stage_lists));
    memset(s_stage_list_seen, 0, sizeof(s_stage_list_seen));
  }

  if (total > s_stage_list_total) {
    s_stage_list_total = total;
  }

  KeepListMeta *meta = &s_stage_lists[index];
  meta->hash = list_hash;
  meta->color_id = color_id;
  meta->unchecked_count = unchecked_count;
  safe_copy(meta->title, sizeof(meta->title), title);

  if (!s_stage_list_seen[index]) {
    s_stage_list_seen[index] = true;
    s_stage_list_received++;
  }

  if (s_stage_list_received >= s_stage_list_total) {
    memcpy(s_store.lists, s_stage_lists, sizeof(KeepListMeta) * s_stage_list_total);
    s_store.list_count = s_stage_list_total;
    s_store.list_seq = seq;
    s_lists_dirty = true;
    store_schedule_save_cache();
    return true;
  }
  return false;
}

static bool commit_staged_items(void) {
  cache_put_list(s_stage_item_hash, s_stage_items, s_stage_item_count);
  bool targets_active = (!s_stage_item_is_preload) ||
                        (s_store.active_list_hash == 0) ||
                        (s_stage_item_hash == s_store.active_list_hash);
  s_stage_item_active = false;
  if (!targets_active) {
    return false;
  }

  bool is_live_update = (s_initial_sync_done &&
                         s_active_list_loaded &&
                         s_store.active_list_hash != 0 &&
                         s_store.active_list_hash == s_stage_item_hash);
  if (is_live_update) {
    s_pop_count = 0;
    for (uint8_t i = 0; i < s_stage_item_count; i++) {
      KeepItem *staged = &s_stage_items[i];
      bool found_by_hash = false;
      for (uint8_t j = 0; j < s_store.item_count; j++) {
        if (s_store.items[j].hash == staged->hash) {
          found_by_hash = true;
          if (s_store.items[j].checked != staged->checked ||
              strcmp(s_store.items[j].text, staged->text) != 0) {
            pop_add_hash(staged->hash);
          }
          break;
        }
      }
      if (!found_by_hash) {
        bool found_same_text = false;
        for (uint8_t j = 0; j < s_store.item_count; j++) {
          if (s_store.items[j].checked == staged->checked &&
              strcmp(s_store.items[j].text, staged->text) == 0) {
            found_same_text = true;
            break;
          }
        }
        if (!found_same_text) {
          pop_add_hash(staged->hash);
        }
      }
    }
    if (s_pop_count > 0) {
      s_pop_seq++;
    }
  } else {
    s_pop_count = 0;
  }

  if (s_stage_item_count > 0) {
    memcpy(s_store.items, s_stage_items, sizeof(KeepItem) * s_stage_item_count);
  }
  s_store.item_count = s_stage_item_count;
  s_store.expected_item_count = s_stage_item_expected;
  s_store.item_seq = s_stage_item_seq;
  s_store.active_list_hash = s_stage_item_hash;
  s_store.active_color_id = s_stage_item_color;
  safe_copy(s_store.active_title, sizeof(s_store.active_title), s_stage_item_title);
  s_active_list_loaded = true;
  if (!s_stage_item_is_preload && s_store.list_count <= 1) {
    s_store.sync_status = STATUS_OK;
  }
  s_store.status_message[0] = '\0';
  s_items_dirty = true;
  store_schedule_save_cache();
  return true;
}

bool store_begin_items(uint16_t seq, uint32_t list_hash, uint8_t color_id,
                       uint8_t item_count, const char *title, bool is_preload) {
  if (item_count > MAX_ITEMS) item_count = MAX_ITEMS;

  s_stage_item_seq = seq;
  s_stage_item_hash = list_hash;
  s_stage_item_color = color_id;
  s_stage_item_is_preload = is_preload;
  safe_copy(s_stage_item_title, sizeof(s_stage_item_title), title);
  s_stage_item_expected = item_count;
  s_stage_item_count = 0;
  s_stage_item_received = 0;
  memset(s_stage_items, 0, sizeof(s_stage_items));
  memset(s_stage_item_seen, 0, sizeof(s_stage_item_seen));

  if (item_count == 0) {
    s_stage_item_active = false;
    return commit_staged_items();
  }

  s_stage_item_active = true;
  return false;
}

bool store_apply_item(uint16_t seq, uint32_t list_hash, uint8_t index,
                      uint8_t total, uint32_t item_hash, bool checked,
                      const char *text) {
  if (!s_stage_item_active || seq != s_stage_item_seq || list_hash != s_stage_item_hash) {
    return false;
  }
  if (index >= MAX_ITEMS) return false;
  if (total > MAX_ITEMS) total = MAX_ITEMS;
  if (index >= total) return false;

  KeepItem *item = &s_stage_items[index];
  item->hash = item_hash;
  item->checked = checked ? 1 : 0;
  safe_copy(item->text, sizeof(item->text), text);

  if (index + 1 > s_stage_item_count) {
    s_stage_item_count = index + 1;
  }
  s_stage_item_expected = total;
  if (!s_stage_item_seen[index]) {
    s_stage_item_seen[index] = true;
    s_stage_item_received++;
  }

  if (s_stage_item_received >= total) {
    return commit_staged_items();
  }
  return false;
}

bool store_flush_staging_if_any(void) {
  if (!s_stage_item_active || s_stage_item_received == 0) {
    return false;
  }
  return commit_staged_items();
}

void store_set_status(uint8_t status, const char *message) {
  s_store.sync_status = status;
  safe_copy(s_store.status_message, sizeof(s_store.status_message), message);
}

uint8_t store_count_items(bool checked_filter) {
  uint8_t count = 0;
  for (uint8_t i = 0; i < s_store.item_count; i++) {
    bool is_checked = s_store.items[i].checked != 0;
    if (is_checked == checked_filter) {
      count++;
    }
  }
  return count;
}

int store_find_nth_item_index(bool checked_filter, uint8_t n) {
  uint8_t seen = 0;
  for (uint8_t i = 0; i < s_store.item_count; i++) {
    bool is_checked = s_store.items[i].checked != 0;
    if (is_checked == checked_filter) {
      if (seen == n) return (int)i;
      seen++;
    }
  }
  return -1;
}

void store_select_list_optimistic(uint8_t list_index) {
  if (list_index >= s_store.list_count) return;
  KeepListMeta chosen = s_store.lists[list_index];
  uint32_t prev_active_hash = s_store.active_list_hash;
  if (list_index > 0) {
    memmove(&s_store.lists[1], &s_store.lists[0], sizeof(KeepListMeta) * list_index);
    s_store.lists[0] = chosen;
  }

  s_store.active_list_hash = chosen.hash;
  s_store.active_color_id = chosen.color_id;
  safe_copy(s_store.active_title, sizeof(s_store.active_title), chosen.title);

  if (chosen.hash == prev_active_hash && s_store.item_count > 0) {
    s_store.sync_status = STATUS_OK;
    s_active_list_loaded = true;
    s_pop_count = 0;
    s_items_dirty = true;
    s_lists_dirty = true;
    store_schedule_save_cache();
    return;
  }
  if (cache_load_into_active(chosen.hash)) {
    s_store.sync_status = STATUS_OK;
    s_active_list_loaded = true;
    s_pop_count = 0;
    s_items_dirty = true;
    s_lists_dirty = true;
    store_schedule_save_cache();
    return;
  }
  s_store.item_count = 0;
  s_store.expected_item_count = 0;
  s_store.sync_status = STATUS_SYNCING;
  s_active_list_loaded = false;
  s_pop_count = 0;
  s_items_dirty = true;
  s_lists_dirty = true;
  store_schedule_save_cache();
}

bool store_toggle_item_at(int item_index) {
  if (item_index < 0 || item_index >= (int)s_store.item_count) return false;
  s_store.items[item_index].checked = s_store.items[item_index].checked ? 0 : 1;

  // Update matching list meta unchecked count optimistically
  uint8_t remaining = store_count_items(false);
  for (uint8_t i = 0; i < s_store.list_count; i++) {
    if (s_store.lists[i].hash == s_store.active_list_hash) {
      s_store.lists[i].unchecked_count = remaining;
      break;
    }
  }
  cache_put_list(s_store.active_list_hash, s_store.items, s_store.item_count);
  s_items_dirty = true;
  s_lists_dirty = true;
  store_schedule_save_cache();
  return s_store.items[item_index].checked != 0;
}

void store_insert_optimistic_item(const char *text) {
  if (!text || text[0] == '\0') return;
  uint8_t shift_count = s_store.item_count;
  if (shift_count >= MAX_ITEMS) {
    shift_count = MAX_ITEMS - 1;
  }
  for (int i = shift_count; i > 0; i--) {
    s_store.items[i] = s_store.items[i - 1];
  }
  s_store.items[0].hash = fnv1a_cstr(text);
  s_store.items[0].checked = 0;
  safe_copy(s_store.items[0].text, sizeof(s_store.items[0].text), text);

  if (s_store.item_count < MAX_ITEMS) {
    s_store.item_count++;
  }
  s_pop_count = 0;
  pop_add_hash(s_store.items[0].hash);
  if (s_pop_count > 0) {
    s_pop_seq++;
  }
  s_active_list_loaded = true;
  uint8_t remaining = store_count_items(false);
  for (uint8_t i = 0; i < s_store.list_count; i++) {
    if (s_store.lists[i].hash == s_store.active_list_hash) {
      s_store.lists[i].unchecked_count = remaining;
      break;
    }
  }
  cache_put_list(s_store.active_list_hash, s_store.items, s_store.item_count);
  s_items_dirty = true;
  s_lists_dirty = true;
  store_schedule_save_cache();
}
