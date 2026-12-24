#pragma once

#include <pebble.h>

typedef void (*HlConfigUpdatedCb)(bool window_hrs_changed);

void hl_comm_init(HlConfigUpdatedCb cb);
void hl_comm_deinit(void);
void hl_comm_send_init_status(void);
