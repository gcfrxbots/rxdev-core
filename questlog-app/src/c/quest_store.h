#pragma once

#include <stdbool.h>
#include <stdint.h>
#include "protocol.h"

typedef struct {
  uint8_t flags;
  uint8_t source;
  char title[MAX_TITLE_BYTES + 1];
  char due[MAX_DUE_BYTES + 1];
  char loc[MAX_LOC_BYTES + 1];
} QuestSummary;

typedef struct {
  bool loaded;
  uint8_t index;
  uint8_t flags;
  char title[84];
  char due[32];
  char loc[44];
  char source[16];
  char notes[144];
} QuestDetail;

typedef struct {
  QuestSummary quests[MAX_QUESTS];
  uint8_t quest_count;
  uint8_t status_code;
  char status_text[40];
  QuestDetail detail;
} QuestLogState;

void quest_store_init(void);
QuestLogState *quest_store_get(void);
void quest_store_unpack_batch(const uint8_t *data, uint16_t len);
void quest_store_append_batch(const uint8_t *data, uint16_t len);
void quest_store_set_status(uint8_t status_code, const char *text);
void quest_store_set_active_local(uint8_t index);
void quest_store_set_detail(uint8_t index, uint8_t flags, const char *title,
                            const char *due, const char *loc,
                            const char *source, const char *notes);
