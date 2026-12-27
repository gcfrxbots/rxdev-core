#include <pebble.h>
#include <stdlib.h>
#include "comm.h"
#include "store.h"
#include "ui_header.h"
#include "ui_list.h"
#include "ui_loading.h"
#include "ui_picker.h"
#include "ui_popup.h"

static AppTimer *s_auto_refresh_timer = NULL;
static bool s_popup_dismissed = false;
static bool s_awaiting_initial_sync = false;
static uint16_t s_scheduled_interval_sec = 0xFFFF;

static void auto_refresh_timer_cb(void *context);

static void reschedule_auto_refresh_timer(bool force) {
  uint16_t sec = store_get()->sync_interval_sec;
  if (!force && sec == s_scheduled_interval_sec) {
    return;
  }
  if (s_auto_refresh_timer) {
    app_timer_cancel(s_auto_refresh_timer);
    s_auto_refresh_timer = NULL;
  }
  s_scheduled_interval_sec = sec;
  if (sec > 0) {
    s_auto_refresh_timer = app_timer_register((uint32_t)sec * 1000UL, auto_refresh_timer_cb, NULL);
  }
}

static void auto_refresh_timer_cb(void *context) {
  (void)context;
  s_auto_refresh_timer = NULL;
  KeepStore *store = store_get();
  uint16_t sec = store->sync_interval_sec;
  s_scheduled_interval_sec = sec;
  if (sec > 0) {
    s_auto_refresh_timer = app_timer_register((uint32_t)sec * 1000UL, auto_refresh_timer_cb, NULL);
  }
  if (store->sync_status != STATUS_SYNCING && store->sync_status != STATUS_AUTH_REQUIRED) {
    comm_send_silent_refresh(store->active_list_hash);
  }
}

static void on_loading_cancel(void) {
  s_awaiting_initial_sync = false;
}

static void on_comm_update(void) {
  reschedule_auto_refresh_timer(false);
  if (s_awaiting_initial_sync) {
    KeepStore *store = store_get();
    if (store_is_initial_sync_done() ||
        store->sync_status == STATUS_ERROR ||
        store->sync_status == STATUS_AUTH_REQUIRED) {
      s_awaiting_initial_sync = false;
      ui_loading_notify_sync_done();
    }
  }
  ui_list_refresh();
  ui_picker_refresh();
}

static void on_popup_retry(void) {
  s_popup_dismissed = false;
  KeepStore *store = store_get();
  store_set_status(STATUS_SYNCING, "Syncing...");
  ui_header_start_manual_sync_anim();
  if (store->list_count == 0) {
    comm_send_init(store->active_list_hash);
  } else {
    comm_send_refresh(store->active_list_hash);
  }
  on_comm_update();
}

static void on_popup_dismiss(void) {
  s_popup_dismissed = true;
}

static void on_comm_error(CommErrorType error, bool force_show) {
  if (error == COMM_ERR_NONE) {
    s_popup_dismissed = false;
    ui_popup_hide();
    return;
  }

  s_awaiting_initial_sync = false;
  ui_loading_hide();

  if (store_get()->sync_status == STATUS_SYNCING) {
    store_set_status(STATUS_OK, "");
    on_comm_update();
  }

  if (s_popup_dismissed && !force_show) {
    return;
  }

  s_popup_dismissed = false;
  if (error == COMM_ERR_BT_DISCONNECTED) {
    ui_popup_show("Phone disconnected", "Check Bluetooth and the Pebble app.",
                  on_popup_retry, on_popup_dismiss);
  } else {
    ui_popup_show("Can't reach phone", "Install & open RxDev Core on Android.",
                  on_popup_retry, on_popup_dismiss);
  }
}

static void init(void) {
  srand((unsigned int)time(NULL));
  store_init();
  comm_init();
  comm_set_update_callback(on_comm_update);
  comm_set_error_callback(on_comm_error);
  KeepStore *store = store_get();
  comm_send_init(store->active_list_hash);
  ui_picker_init();
  ui_list_push(false);
  if (connection_service_peek_pebble_app_connection()) {
    s_awaiting_initial_sync = true;
    ui_loading_show(on_loading_cancel);
  }
  reschedule_auto_refresh_timer(true);
}

static void deinit(void) {
  if (s_auto_refresh_timer) {
    app_timer_cancel(s_auto_refresh_timer);
    s_auto_refresh_timer = NULL;
  }
  store_deinit();
  comm_deinit();
  ui_loading_deinit();
  ui_popup_deinit();
  ui_header_deinit();
  ui_list_deinit();
  ui_picker_deinit();
}

int main(void) {
  init();
  app_event_loop();
  deinit();
  return 0;
}
