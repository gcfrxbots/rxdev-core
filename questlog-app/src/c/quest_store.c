#include "quest_store.h"
#include <string.h>

static QuestLogState s_state;

void quest_store_init(void) {
  memset(&s_state, 0, sizeof(s_state));
  s_state.status_code = STATUS_SYNCING;
  strncpy(s_state.status_text, "Loading quests...", sizeof(s_state.status_text) - 1);
}

QuestLogState *quest_store_get(void) {
  return &s_state;
}

static void unpack_records(const uint8_t *data, uint16_t len, uint8_t start_idx) {
  if (!data || len < 1) return;
  uint8_t count = data[0];
  uint16_t pos = 1;
  uint8_t parsed = start_idx;

  for (uint8_t i = 0; i < count && parsed < MAX_QUESTS; i++) {
    if (pos + 5 > len) break;
    uint8_t flags = data[pos];
    uint8_t src = data[pos + 1];
    uint8_t title_len = data[pos + 2];
    uint8_t due_len = data[pos + 3];
    uint8_t loc_len = data[pos + 4];
    pos += 5;
    if (pos + title_len + due_len + loc_len > len) break;

    QuestSummary *q = &s_state.quests[parsed];
    q->flags = flags;
    q->source = src;

    uint8_t t_copy = (title_len <= MAX_TITLE_BYTES) ? title_len : MAX_TITLE_BYTES;
    if (t_copy > 0) memcpy(q->title, &data[pos], t_copy);
    q->title[t_copy] = '\0';
    pos += title_len;

    uint8_t d_copy = (due_len <= MAX_DUE_BYTES) ? due_len : MAX_DUE_BYTES;
    if (d_copy > 0) memcpy(q->due, &data[pos], d_copy);
    q->due[d_copy] = '\0';
    pos += due_len;

    uint8_t l_copy = (loc_len <= MAX_LOC_BYTES) ? loc_len : MAX_LOC_BYTES;
    if (l_copy > 0) memcpy(q->loc, &data[pos], l_copy);
    q->loc[l_copy] = '\0';
    pos += loc_len;

    parsed++;
  }
  s_state.quest_count = parsed;
}

void quest_store_unpack_batch(const uint8_t *data, uint16_t len) {
  if (!data || len < 1) return;
  s_state.quest_count = 0;
  unpack_records(data, len, 0);
}

void quest_store_append_batch(const uint8_t *data, uint16_t len) {
  if (!data || len < 1) return;
  unpack_records(data, len, s_state.quest_count);
}

void quest_store_set_status(uint8_t status_code, const char *text) {
  s_state.status_code = status_code;
  if (text) {
    strncpy(s_state.status_text, text, sizeof(s_state.status_text) - 1);
    s_state.status_text[sizeof(s_state.status_text) - 1] = '\0';
  } else {
    s_state.status_text[0] = '\0';
  }
}

void quest_store_set_active_local(uint8_t index) {
  for (uint8_t i = 0; i < s_state.quest_count; i++) {
    if (i == index) {
      s_state.quests[i].flags |= FLAG_ACTIVE;
    } else {
      s_state.quests[i].flags &= (uint8_t)(~FLAG_ACTIVE);
    }
  }
  if (s_state.detail.loaded && s_state.detail.index == index) {
    s_state.detail.flags |= FLAG_ACTIVE;
  }
}

static void copy_str(char *dst, size_t dst_sz, const char *src) {
  if (!dst || dst_sz == 0) return;
  if (src) {
    strncpy(dst, src, dst_sz - 1);
    dst[dst_sz - 1] = '\0';
  } else {
    dst[0] = '\0';
  }
}

void quest_store_set_detail(uint8_t index, uint8_t flags, const char *title,
                            const char *due, const char *loc,
                            const char *source, const char *notes) {
  s_state.detail.loaded = true;
  s_state.detail.index = index;
  s_state.detail.flags = flags;
  copy_str(s_state.detail.title, sizeof(s_state.detail.title), title);
  copy_str(s_state.detail.due, sizeof(s_state.detail.due), due);
  copy_str(s_state.detail.loc, sizeof(s_state.detail.loc), loc);
  copy_str(s_state.detail.source, sizeof(s_state.detail.source), source);
  copy_str(s_state.detail.notes, sizeof(s_state.detail.notes), notes);
}
