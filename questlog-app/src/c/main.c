#include <pebble.h>
#include "comm.h"
#include "protocol.h"
#include "quest_detail.h"
#include "quest_list.h"
#include "quest_store.h"

static void on_data_cb(void) {
  quest_list_mark_dirty();
  quest_detail_refresh();
}

static void on_detail_cb(void) {
  quest_detail_refresh();
}

static void on_activated_cb(const char *loc_label) {
  (void)loc_label;
  quest_list_mark_dirty();
  quest_detail_refresh();
}

static void on_detail_activate(uint8_t quest_idx) {
  comm_send_set_active_quest(quest_idx);
}

static void on_detail_assign_loc(uint8_t quest_idx) {
  comm_send_assign_location(quest_idx);
}

static void on_detail_complete(uint8_t quest_idx) {
  comm_send_complete_quest(quest_idx);
}

static void on_detail_request(uint8_t quest_idx) {
  comm_send_request_detail(quest_idx);
}

static void on_detail_ai_find(uint8_t quest_idx) {
  comm_send_ai_find_location(quest_idx);
}

static void on_list_select(uint8_t quest_idx) {
  comm_send_request_detail(quest_idx);
  quest_detail_show(quest_idx,
                    on_detail_activate,
                    on_detail_assign_loc,
                    on_detail_complete,
                    on_detail_request,
                    on_detail_ai_find);
}

static void on_list_refresh(void) {
  quest_store_set_status(STATUS_SYNCING, "Syncing quests...");
  quest_list_mark_dirty();
  comm_send_refresh();
}

static void on_list_suggest(void) {
  quest_store_set_status(STATUS_SYNCING, "Finding new quests...");
  quest_list_mark_dirty();
  comm_send_suggest_quests();
}

static void on_suggest_rx_cb(uint8_t idx, const char *title, const char *loc, const char *due, const char *reason) {
  quest_list_show_suggestion(idx, title, loc, due, reason);
}

static void on_suggest_action(uint8_t idx, bool accept) {
  if (accept) {
    comm_send_accept_suggestion(idx);
  } else {
    comm_send_dismiss_suggestion(idx);
  }
}

static void init(void) {
  quest_store_init();
  comm_init();
  comm_set_callbacks(on_data_cb, on_detail_cb, on_activated_cb, on_suggest_rx_cb);
  quest_list_init(on_list_select, on_list_refresh, on_list_suggest, on_suggest_action);
  comm_send_start();
}

static void deinit(void) {
  quest_detail_deinit();
  quest_list_deinit();
  comm_send_stop();
  comm_deinit();
}

int main(void) {
  init();
  app_event_loop();
  deinit();
  return 0;
}
