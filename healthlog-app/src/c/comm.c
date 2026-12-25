#include "comm.h"
#include "protocol.h"
#include "stress_engine.h"

static HlConfigUpdatedCb s_cb = NULL;

static void reconcile_worker(bool enable) {
  bool running = app_worker_is_running();
  if (enable && !running) {
    app_worker_launch();
  } else if (!enable && running) {
    app_worker_kill();
  }
}

void hl_comm_send_init_status(void) {
  DictionaryIterator *iter = NULL;
  if (app_message_outbox_begin(&iter) != APP_MSG_OK || !iter) {
    return;
  }
  HealthLogBaseline *bl = hl_baseline_get();
  uint8_t flags = 0;
  if (app_worker_is_running()) flags |= HL_STATUS_WORKER_RUNNING;
  if (bl->cal_samples > 0) flags |= HL_STATUS_HAS_CALIBRATION;

  dict_write_uint8(iter, HL_KEY_MSG_TYPE, HL_MSG_W2P_INIT);
  dict_write_uint8(iter, HL_KEY_WATCH_STATUS_FLAGS, flags);
  dict_write_uint8(iter, HL_KEY_WATCH_RESTING_HR, bl->resting_hr_bpm);
  dict_write_uint8(iter, HL_KEY_WATCH_RMSSD_MS, bl->baseline_rmssd_ms);
  dict_write_uint8(iter, HL_KEY_WATCH_LAST_STRESS, bl->last_verified_stress);
  dict_write_end(iter);
  app_message_outbox_send();
}

static void on_inbox_received(DictionaryIterator *iter, void *context) {
  (void)context;
  Tuple *t_type = dict_find(iter, HL_KEY_MSG_TYPE);
  if (!t_type || t_type->value->uint8 != HL_MSG_P2W_CONFIG) return;

  HealthLogConfig *cfg = hl_config_get();
  uint8_t prev_win = cfg->default_window_hrs;
  uint8_t prev_worker = cfg->bg_worker_enabled;

  Tuple *t = dict_find(iter, HL_KEY_ACCENT_COLOR8);
  if (t) cfg->accent_color8 = (uint8_t)(t->value->uint8 | 0xC0);

  t = dict_find(iter, HL_KEY_DEFAULT_WINDOW_HRS);
  if (t) cfg->default_window_hrs = hl_clamp_window_hrs(t->value->uint8);

  t = dict_find(iter, HL_KEY_SENSITIVITY);
  if (t) {
    uint8_t s = t->value->uint8;
    cfg->sensitivity = (s > HL_SENS_SENSITIVE) ? HL_SENS_BALANCED : s;
  }

  t = dict_find(iter, HL_KEY_RESTING_HR_OVERRIDE);
  if (t) {
    uint8_t rhr = t->value->uint8;
    cfg->resting_hr_override = (rhr == 0) ? 0 : (uint8_t)hl_clamp32(rhr, 45, 95);
  }

  t = dict_find(iter, HL_KEY_BASELINE_RMSSD_OVRD);
  if (t) {
    uint8_t rm = t->value->uint8;
    cfg->baseline_rmssd_override = (rm == 0) ? 0 : (uint8_t)hl_clamp32(rm, 20, 100);
  }

  t = dict_find(iter, HL_KEY_BG_WORKER_ENABLED);
  if (t) cfg->bg_worker_enabled = t->value->uint8 ? 1 : 0;

  t = dict_find(iter, HL_KEY_HRV_SCAN_COOLDOWN_MIN);
  if (t) cfg->hrv_scan_cooldown_min = hl_clamp_cooldown_min(t->value->uint8);

  hl_config_save(cfg);
  hl_store_recompute_stress_from_ram();

  if (cfg->bg_worker_enabled != prev_worker) {
    reconcile_worker(cfg->bg_worker_enabled != 0);
  }
  if (s_cb) {
    s_cb(cfg->default_window_hrs != prev_win);
  }
  hl_comm_send_init_status();
}

void hl_comm_init(HlConfigUpdatedCb cb) {
  s_cb = cb;
  app_message_register_inbox_received(on_inbox_received);
  app_message_open(256, 256);
}

void hl_comm_deinit(void) {
  app_message_deregister_callbacks();
  s_cb = NULL;
}
