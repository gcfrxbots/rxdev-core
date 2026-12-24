#pragma once

#include <pebble.h>

typedef void (*HlScanFinishedCb)(void);

void hl_scan_window_push(HlScanFinishedCb on_done);
