#pragma once

#include <pebble.h>
#include <stdbool.h>
#include <stdint.h>

void quest_overlay_init(void);
void quest_overlay_deinit(void);
void quest_overlay_mark_dirty(void);
void quest_overlay_show_chest(uint16_t xp_gain, uint8_t new_level, bool leveled_up, uint8_t importance);
void quest_overlay_show_oracle(void);
void quest_overlay_show_voice_preview(void);
void quest_overlay_on_send_failed(uint8_t msg_type);
void quest_overlay_set_heading(int32_t heading_tenth, bool needs_calib);
