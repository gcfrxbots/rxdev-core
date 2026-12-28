#pragma once

#include <stdbool.h>
#include <stdint.h>

typedef void (*ObReplyCb)(uint32_t turn_id,
                          uint32_t thread_id,
                          uint16_t flags,
                          const char *reply,
                          const char *badge,
                          uint32_t timer_sec,
                          uint32_t alarm_epoch,
                          const char *label,
                          bool is_error);
typedef void (*ObReadyCb)(void);

void ob_comm_init(ObReadyCb ready_cb, ObReplyCb reply_cb);
void ob_comm_deinit(void);
void ob_comm_send_init(void);
bool ob_comm_send_prompt(const char *prompt, uint32_t thread_id, bool is_followup);
void ob_comm_send_open_on_phone(uint32_t turn_id);
