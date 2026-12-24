#pragma once

#include <stdbool.h>
#include <stdint.h>

typedef void (*LaunchpadConfigCb)(void);
typedef void (*LaunchpadResultCb)(bool ok, const char *msg);

void comm_init(void);
void comm_deinit(void);
void comm_set_callbacks(LaunchpadConfigCb config_cb, LaunchpadResultCb result_cb);
void comm_send_init(void);
void comm_send_launch_slot(uint8_t slot_idx);
