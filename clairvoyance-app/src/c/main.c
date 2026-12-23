#include <pebble.h>
#include "comm.h"
#include "poi_store.h"
#include "protocol.h"
#include "compass_ui.h"
#include "quest_overlay.h"

static bool s_backlight_forced = false;
static uint8_t s_watch_calib_bad_streak = 0;
static bool s_last_reported_watch_calib = false;

static void sync_backlight_state(void) {
  bool want_on = poi_store_get()->keep_backlight;
  if (want_on && !s_backlight_forced) {
    light_enable(true);
    s_backlight_forced = true;
  } else if (!want_on && s_backlight_forced) {
    light_enable(false);
    s_backlight_forced = false;
  }
}

static void on_data_updated(void) {
  sync_backlight_state();
  const ClairvoyanceState *st = poi_store_get();
  compass_ui_sync_range(st->range_m);
  bool active_calib = (st->heading_mode == HEADING_PHONE)
      ? st->phone_compass_needs_calib
      : st->watch_compass_needs_calib;
  compass_ui_set_calib_hint(active_calib);
  quest_overlay_mark_dirty();
}

static void on_phone_heading(uint16_t heading_deg, bool phone_needs_calib) {
  if (poi_store_get()->heading_mode == HEADING_PHONE) {
    quest_overlay_set_heading((int32_t)heading_deg * 10, phone_needs_calib);
  }
}

static void on_compass_heading(CompassHeadingData heading_data) {
  bool needs_calib = false;
  if (heading_data.compass_status == CompassStatusCalibrated) {
    s_watch_calib_bad_streak = 0;
    needs_calib = false;
  } else if (heading_data.compass_status == CompassStatusCalibrating) {
    if (s_watch_calib_bad_streak < 4) s_watch_calib_bad_streak++;
    needs_calib = (s_watch_calib_bad_streak >= 2);
  } else {
    s_watch_calib_bad_streak = 3;
    needs_calib = true;
  }
  poi_store_set_watch_compass_calib(needs_calib);
  if (needs_calib != s_last_reported_watch_calib) {
    s_last_reported_watch_calib = needs_calib;
    comm_send_compass_calib(needs_calib);
  }

  if (poi_store_get()->heading_mode == HEADING_PHONE && poi_store_get()->has_phone_heading) return;
  int32_t deg = (TRIGANGLE_TO_DEG(TRIG_MAX_ANGLE - heading_data.magnetic_heading) + 360) % 360;
  quest_overlay_set_heading(deg * 10, needs_calib);
}

static void on_xp_awarded(uint16_t xp_gain, uint8_t new_level, uint8_t importance) {
  bool lvl_up = new_level > poi_store_get()->xp_level;
  quest_overlay_show_chest(xp_gain, new_level, lvl_up, importance);
}

static void on_oracle_item(void) {
  quest_overlay_show_oracle();
}

static void on_voice_preview(void) {
  quest_overlay_show_voice_preview();
}

static void on_send_failed(uint8_t msg_type) {
  quest_overlay_on_send_failed(msg_type);
}

static void init(void) {
  poi_store_init();
  comm_init();
  comm_set_callbacks(on_data_updated, on_phone_heading);
  comm_set_quest_callbacks(on_xp_awarded, on_oracle_item, on_voice_preview);
  comm_set_send_fail_cb(on_send_failed);
  compass_service_set_heading_filter(DEG_TO_TRIGANGLE(2));
  compass_service_subscribe(on_compass_heading);
  sync_backlight_state();
  quest_overlay_init();
  comm_send_start();
}

static void deinit(void) {
  if (s_backlight_forced) {
    light_enable(false);
    s_backlight_forced = false;
  }
  compass_service_unsubscribe();
  comm_send_stop();
  comm_deinit();
  quest_overlay_deinit();
}

int main(void) {
  init();
  app_event_loop();
  deinit();
  return 0;
}
