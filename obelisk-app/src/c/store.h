#pragma once

#include <stdbool.h>
#include <stdint.h>
#include <time.h>
#include "protocol.h"

typedef struct {
  uint32_t turn_id;
  uint32_t thread_id;
  uint32_t timestamp;
  uint16_t flags;
  char prompt[OB_MAX_HIST_PROMPT];
  char reply[OB_MAX_HIST_REPLY];
  char badge[OB_MAX_BADGE_LEN];
} ObHistoryItem;

typedef struct {
  int32_t wakeup_id;
  uint32_t target_epoch;
  uint8_t is_timer;
  uint8_t active;
  char label[OB_MAX_LABEL_LEN];
} ObWakeupState;

void ob_store_init(void);
uint8_t ob_store_count(void);
const ObHistoryItem *ob_store_get(uint8_t idx);
void ob_store_add_turn(uint32_t turn_id,
                       uint32_t thread_id,
                       uint16_t flags,
                       const char *prompt,
                       const char *reply,
                       const char *badge);
void ob_store_clear_history(void);

const ObWakeupState *ob_store_get_wakeup(void);
void ob_store_set_wakeup(int32_t wakeup_id, uint32_t target_epoch, bool is_timer, const char *label);
void ob_store_clear_wakeup(void);
