#pragma once

#include <stdbool.h>

void ui_list_push(bool animated);
void ui_list_deinit(void);
void ui_list_refresh(void);
void ui_list_restore_click_config(void);
