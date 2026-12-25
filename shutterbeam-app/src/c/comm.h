#pragma once

#include <stdbool.h>
#include <stdint.h>

typedef void (*ShutterUpdateCb)(bool frame_ready, bool keep_backlight, bool is_landscape);
typedef void (*ShutterStatusCb)(uint8_t status, const char *text, bool is_shutter_ack);
typedef void (*ShutterOrientationCb)(uint8_t orientation);
typedef void (*ShutterFlashCb)(uint8_t flash_state, const char *text);

void comm_init(void);
void comm_deinit(void);
void comm_set_callbacks(ShutterUpdateCb frame_cb,
                        ShutterStatusCb status_cb,
                        ShutterOrientationCb orient_cb,
                        ShutterFlashCb flash_cb);

void comm_send_start(uint8_t preset);
void comm_send_shutter(uint8_t timer_sec);
void comm_send_set_preset(uint8_t preset);
void comm_send_frame_ack(uint16_t frame_id);
void comm_send_switch_camera(void);
void comm_send_toggle_flash(void);
void comm_send_stop(void);
