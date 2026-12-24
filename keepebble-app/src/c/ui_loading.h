#pragma once

#include <pebble.h>
#include <stdbool.h>
#include <stdint.h>

typedef void (*LoadingCancelCallback)(void);

void ui_loading_show(LoadingCancelCallback on_cancel);
void ui_loading_attach_to_window(Window *window);
void ui_loading_detach_from_window(Window *window);
void ui_loading_notify_progress(uint8_t pct);
void ui_loading_notify_sync_done(void);
void ui_loading_cancel(void);
void ui_loading_hide(void);
bool ui_loading_is_visible(void);
void ui_loading_deinit(void);
