#include "store.h"
#include <pebble.h>
#include <string.h>

typedef struct {
  uint8_t version;
  uint8_t count;
} ObStoreMeta;

static ObHistoryItem s_items[OB_MAX_HISTORY];
static uint8_t s_count = 0;
static ObWakeupState s_wakeup;

static void safe_copy(char *dst, size_t dst_sz, const char *src) {
  if (!dst || dst_sz == 0) return;
  if (!src) {
    dst[0] = '\0';
    return;
  }
  size_t len = strlen(src);
  if (len >= dst_sz) len = dst_sz - 1;
  memcpy(dst, src, len);
  dst[len] = '\0';
}

void ob_store_init(void) {
  memset(s_items, 0, sizeof(s_items));
  memset(&s_wakeup, 0, sizeof(s_wakeup));
  s_count = 0;

  if (persist_exists(OB_PERSIST_META_KEY)) {
    ObStoreMeta meta = {0};
    if (persist_read_data(OB_PERSIST_META_KEY, &meta, sizeof(meta)) == (int)sizeof(meta) && meta.version == 1) {
      uint8_t want = meta.count;
      if (want > OB_MAX_HISTORY) want = OB_MAX_HISTORY;
      for (uint8_t i = 0; i < want; i++) {
        uint32_t key = (uint32_t)(OB_PERSIST_ITEM_BASE + i);
        if (persist_exists(key)) {
          if (persist_read_data(key, &s_items[s_count], sizeof(ObHistoryItem)) == (int)sizeof(ObHistoryItem)) {
            s_items[s_count].prompt[OB_MAX_HIST_PROMPT - 1] = '\0';
            s_items[s_count].reply[OB_MAX_HIST_REPLY - 1] = '\0';
            s_items[s_count].badge[OB_MAX_BADGE_LEN - 1] = '\0';
            s_count++;
          }
        }
      }
    }
  }

  if (persist_exists(OB_PERSIST_WAKEUP_KEY)) {
    if (persist_read_data(OB_PERSIST_WAKEUP_KEY, &s_wakeup, sizeof(s_wakeup)) == (int)sizeof(s_wakeup)) {
      s_wakeup.label[OB_MAX_LABEL_LEN - 1] = '\0';
      time_t now = time(NULL);
      if (s_wakeup.active && s_wakeup.target_epoch + 60 < (uint32_t)now) {
        s_wakeup.active = 0;
      }
    } else {
      memset(&s_wakeup, 0, sizeof(s_wakeup));
    }
  }
}

uint8_t ob_store_count(void) {
  return s_count;
}

const ObHistoryItem *ob_store_get(uint8_t idx) {
  if (idx >= s_count) return NULL;
  return &s_items[idx];
}

void ob_store_add_turn(uint32_t turn_id,
                       uint32_t thread_id,
                       uint16_t flags,
                       const char *prompt,
                       const char *reply,
                       const char *badge) {
  uint8_t move_count = s_count;
  if (move_count >= OB_MAX_HISTORY) move_count = OB_MAX_HISTORY - 1;
  for (int i = move_count; i > 0; i--) {
    s_items[i] = s_items[i - 1];
  }
  ObHistoryItem *it = &s_items[0];
  memset(it, 0, sizeof(*it));
  it->turn_id = turn_id;
  it->thread_id = thread_id;
  it->timestamp = (uint32_t)time(NULL);
  it->flags = flags;
  safe_copy(it->prompt, sizeof(it->prompt), prompt);
  safe_copy(it->reply, sizeof(it->reply), reply);
  safe_copy(it->badge, sizeof(it->badge), badge);

  if (s_count < OB_MAX_HISTORY) s_count++;

  ObStoreMeta meta = { .version = 1, .count = s_count };
  persist_write_data(OB_PERSIST_META_KEY, &meta, sizeof(meta));
  for (uint8_t i = 0; i < s_count; i++) {
    persist_write_data((uint32_t)(OB_PERSIST_ITEM_BASE + i), &s_items[i], sizeof(ObHistoryItem));
  }
}

void ob_store_clear_history(void) {
  for (uint8_t i = 0; i < OB_MAX_HISTORY; i++) {
    persist_delete((uint32_t)(OB_PERSIST_ITEM_BASE + i));
  }
  s_count = 0;
  ObStoreMeta meta = { .version = 1, .count = 0 };
  persist_write_data(OB_PERSIST_META_KEY, &meta, sizeof(meta));
}

const ObWakeupState *ob_store_get_wakeup(void) {
  return &s_wakeup;
}

void ob_store_set_wakeup(int32_t wakeup_id, uint32_t target_epoch, bool is_timer, const char *label) {
  s_wakeup.wakeup_id = wakeup_id;
  s_wakeup.target_epoch = target_epoch;
  s_wakeup.is_timer = is_timer ? 1 : 0;
  s_wakeup.active = 1;
  safe_copy(s_wakeup.label, sizeof(s_wakeup.label), label);
  persist_write_data(OB_PERSIST_WAKEUP_KEY, &s_wakeup, sizeof(s_wakeup));
}

void ob_store_clear_wakeup(void) {
  s_wakeup.active = 0;
  s_wakeup.wakeup_id = -1;
  persist_write_data(OB_PERSIST_WAKEUP_KEY, &s_wakeup, sizeof(s_wakeup));
}
