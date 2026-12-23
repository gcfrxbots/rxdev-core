#pragma once

#include <pebble.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

typedef void (*ClairvoyanceDestConfirmCb)(uint8_t poi_idx);
typedef void (*ClairvoyanceDestCancelCb)(void);

void compass_ui_init(Layer *view_layer);
void compass_ui_deinit(void);

void compass_ui_set_heading(int32_t target_heading_tenth, bool needs_calib_hint);
void compass_ui_set_calib_hint(bool needs_calib_hint);
void compass_ui_touch_pan_begin(void);
void compass_ui_touch_pan_by(int16_t dx_px);
void compass_ui_touch_pan_end(void);
bool compass_ui_has_manual_offset(void);
void compass_ui_reset_manual_offset(void);
void compass_ui_sync_range(uint16_t range_m);
void compass_ui_animate_range(uint16_t new_range_m, int8_t zoom_dir);
uint16_t compass_ui_get_target_range(void);
void compass_ui_set_dest_callbacks(ClairvoyanceDestConfirmCb confirm_cb,
                                   ClairvoyanceDestCancelCb cancel_cb);
int16_t compass_ui_get_focused_poi_index(void);
void compass_ui_start_dest_hold(uint8_t poi_idx, bool is_cancel);
bool compass_ui_cancel_dest_hold(void);
void compass_ui_show_toast(const char *msg);
void compass_ui_trigger_pause(void);
void compass_ui_extend_pause(uint16_t ms);
bool compass_ui_is_paused(void);
int16_t compass_ui_hit_test_poi(int16_t tap_x);
bool compass_ui_get_dest_screen_pos(int16_t *out_x, int16_t *out_y);
void compass_ui_draw(Layer *layer, GContext *ctx);
void compass_ui_draw_band(Layer *layer, GContext *ctx, int16_t top_y, int16_t band_h);
void compass_ui_draw_band_distance(GContext *ctx, int16_t top_y, int16_t band_h);
void compass_ui_get_band_label(char *buf, size_t buf_sz);
void compass_ui_fill_parchment(GContext *ctx, GRect r);
