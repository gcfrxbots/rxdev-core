#include "store.h"
#include <pebble.h>
#include <string.h>

typedef struct {
  uint8_t version;
  uint8_t count;
} ObStoreMeta;

// Split header + reply so every persist_write_data call stays <= PERSIST_DATA_MAX_LENGTH (256B)
typedef struct {
  uint32_t turn_id;
  uint32_t thread_id;
  uint32_t timestamp;
  uint16_t flags;
  char prompt[OB_MAX_HIST_PROMPT];
  char badge[OB_MAX_BADGE_LEN];
} ObHistoryHeader;

_Static_assert(sizeof(ObHistoryHeader) <= PERSIST_DATA_MAX_LENGTH, "Header exceeds 256B");
_Static_assert(OB_MAX_HIST_REPLY <= PERSIST_DATA_MAX_LENGTH, "Reply exceeds 256B");

static ObHistoryItem s_items[OB_MAX_HISTORY];
static uint8_t s_count = 0;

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
  s_count = 0;

  if (!persist_exists(OB_PERSIST_META_KEY)) return;
  ObStoreMeta meta = {0};
  if (persist_read_data(OB_PERSIST_META_KEY, &meta, sizeof(meta)) != (int)sizeof(meta)) return;
  if (meta.version != OB_STORE_META_VERSION) return;

  uint8_t want = meta.count;
  if (want > OB_MAX_HISTORY) want = OB_MAX_HISTORY;
  for (uint8_t i = 0; i < want; i++) {
    uint32_t hdr_key = (uint32_t)(OB_PERSIST_HDR_BASE + i);
    uint32_t rpl_key = (uint32_t)(OB_PERSIST_RPL_BASE + i);
    if (!persist_exists(hdr_key) || !persist_exists(rpl_key)) continue;

    ObHistoryHeader hdr = {0};
    if (persist_read_data(hdr_key, &hdr, sizeof(hdr)) != (int)sizeof(hdr)) continue;

    ObHistoryItem *dst = &s_items[s_count];
    memset(dst, 0, sizeof(*dst));
    int rpl_read = persist_read_data(rpl_key, dst->reply, OB_MAX_HIST_REPLY);
    if (rpl_read <= 0) continue;

    dst->turn_id = hdr.turn_id;
    dst->thread_id = hdr.thread_id;
    dst->timestamp = hdr.timestamp;
    dst->flags = hdr.flags;
    hdr.prompt[OB_MAX_HIST_PROMPT - 1] = '\0';
    hdr.badge[OB_MAX_BADGE_LEN - 1] = '\0';
    safe_copy(dst->prompt, sizeof(dst->prompt), hdr.prompt);
    safe_copy(dst->badge, sizeof(dst->badge), hdr.badge);
    dst->reply[OB_MAX_HIST_REPLY - 1] = '\0';
    s_count++;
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

  ObStoreMeta meta = { .version = OB_STORE_META_VERSION, .count = s_count };
  persist_write_data(OB_PERSIST_META_KEY, &meta, sizeof(meta));
  for (uint8_t i = 0; i < s_count; i++) {
    ObHistoryHeader hdr = {
      .turn_id = s_items[i].turn_id,
      .thread_id = s_items[i].thread_id,
      .timestamp = s_items[i].timestamp,
      .flags = s_items[i].flags,
    };
    safe_copy(hdr.prompt, sizeof(hdr.prompt), s_items[i].prompt);
    safe_copy(hdr.badge, sizeof(hdr.badge), s_items[i].badge);
    persist_write_data((uint32_t)(OB_PERSIST_HDR_BASE + i), &hdr, sizeof(hdr));

    size_t rlen = strlen(s_items[i].reply) + 1;
    if (rlen > OB_MAX_HIST_REPLY) rlen = OB_MAX_HIST_REPLY;
    persist_write_data((uint32_t)(OB_PERSIST_RPL_BASE + i), s_items[i].reply, rlen);
  }
}

void ob_store_clear_history(void) {
  for (uint8_t i = 0; i < OB_MAX_HISTORY; i++) {
    persist_delete((uint32_t)(OB_PERSIST_HDR_BASE + i));
    persist_delete((uint32_t)(OB_PERSIST_RPL_BASE + i));
  }
  s_count = 0;
  ObStoreMeta meta = { .version = OB_STORE_META_VERSION, .count = 0 };
  persist_write_data(OB_PERSIST_META_KEY, &meta, sizeof(meta));
}
