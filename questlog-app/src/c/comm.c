#include "comm.h"
#include "protocol.h"
#include "quest_store.h"
#include <pebble.h>
#include <string.h>

#define OUTBOX_CAP 4

typedef struct {
  uint8_t msg_type;
  uint8_t retries_left;
  uint8_t arg;
} OutboxItem;

static QuestLogDataCb s_data_cb = NULL;
static QuestLogDetailCb s_detail_cb = NULL;
static QuestLogActivatedCb s_activated_cb = NULL;
static QuestLogSuggestRxCb s_suggest_rx_cb = NULL;
static OutboxItem s_queue[OUTBOX_CAP];
static uint8_t s_q_count = 0;
static bool s_in_flight = false;
static AppTimer *s_retry_timer = NULL;

static int32_t tuple_to_i32(const Tuple *t) {
  if (!t) return 0;
  switch (t->type) {
    case TUPLE_UINT:
      if (t->length == 1) return (int32_t)t->value->uint8;
      if (t->length == 2) return (int32_t)t->value->uint16;
      return (int32_t)t->value->uint32;
    case TUPLE_INT:
      if (t->length == 1) return (int32_t)t->value->int8;
      if (t->length == 2) return (int32_t)t->value->int16;
      return t->value->int32;
    default:
      return 0;
  }
}

static void dispatch_next(void);

static void pop_head(void) {
  if (s_q_count == 0) return;
  for (uint8_t i = 0; i + 1 < s_q_count; i++) {
    s_queue[i] = s_queue[i + 1];
  }
  s_q_count--;
  s_in_flight = false;
}

static void retry_cb(void *ctx) {
  (void)ctx;
  s_retry_timer = NULL;
  dispatch_next();
}

static void dispatch_next(void) {
  if (s_q_count == 0 || s_in_flight || s_retry_timer) return;

  OutboxItem *head = &s_queue[0];
  DictionaryIterator *iter = NULL;
  if (app_message_outbox_begin(&iter) != APP_MSG_OK || !iter) {
    if (head->retries_left > 0) {
      head->retries_left--;
      s_retry_timer = app_timer_register(60, retry_cb, NULL);
    } else {
      pop_head();
      dispatch_next();
    }
    return;
  }

  dict_write_uint8(iter, KEY_MSG_TYPE, head->msg_type);
  if (head->msg_type == MSG_W2P_REQUEST_DETAIL ||
      head->msg_type == MSG_W2P_SET_ACTIVE_QUEST ||
      head->msg_type == MSG_W2P_ASSIGN_LOCATION ||
      head->msg_type == MSG_W2P_COMPLETE_QUEST ||
      head->msg_type == MSG_W2P_AI_FIND_LOCATION ||
      head->msg_type == MSG_W2P_ACCEPT_SUGGESTION ||
      head->msg_type == MSG_W2P_DISMISS_SUGGESTION) {
    dict_write_uint8(iter, KEY_QUEST_INDEX, head->arg);
  }
  s_in_flight = true;
  if (app_message_outbox_send() != APP_MSG_OK) {
    s_in_flight = false;
    if (head->retries_left > 0) {
      head->retries_left--;
      s_retry_timer = app_timer_register(60, retry_cb, NULL);
    } else {
      pop_head();
      dispatch_next();
    }
  }
}

static void enqueue_msg(uint8_t msg_type, uint8_t arg, uint8_t retries) {
  for (uint8_t i = s_in_flight ? 1 : 0; i < s_q_count; i++) {
    if (s_queue[i].msg_type == msg_type) {
      s_queue[i].arg = arg;
      return;
    }
  }
  if (s_q_count >= OUTBOX_CAP) pop_head();
  s_queue[s_q_count++] = (OutboxItem){ .msg_type = msg_type, .retries_left = retries, .arg = arg };
  dispatch_next();
}

static void inbox_received_cb(DictionaryIterator *iter, void *context) {
  (void)context;
  Tuple *type_t = dict_find(iter, KEY_MSG_TYPE);
  if (!type_t) return;
  uint8_t msg_type = (uint8_t)tuple_to_i32(type_t);

  switch (msg_type) {
    case MSG_P2W_QUEST_BATCH: {
      Tuple *append_t = dict_find(iter, KEY_BATCH_APPEND);
      bool is_append = append_t && tuple_to_i32(append_t) != 0;
      Tuple *batch_t = dict_find(iter, KEY_QUEST_BATCH);
      if (batch_t && batch_t->type == TUPLE_BYTE_ARRAY) {
        if (is_append) {
          quest_store_append_batch(batch_t->value->data, batch_t->length);
        } else {
          quest_store_unpack_batch(batch_t->value->data, batch_t->length);
        }
      }
      quest_store_set_status(STATUS_READY, "");
      if (s_data_cb) s_data_cb();
      break;
    }

    case MSG_P2W_QUEST_DETAIL: {
      Tuple *idx_t = dict_find(iter, KEY_QUEST_INDEX);
      Tuple *flags_t = dict_find(iter, KEY_QUEST_FLAGS);
      Tuple *title_t = dict_find(iter, KEY_QUEST_TITLE);
      Tuple *due_t = dict_find(iter, KEY_QUEST_DUE);
      Tuple *loc_t = dict_find(iter, KEY_QUEST_LOC);
      Tuple *src_t = dict_find(iter, KEY_QUEST_SOURCE);
      Tuple *txt_t = dict_find(iter, KEY_TEXT);
      quest_store_set_detail(
          idx_t ? (uint8_t)tuple_to_i32(idx_t) : 0,
          flags_t ? (uint8_t)tuple_to_i32(flags_t) : 0,
          title_t ? title_t->value->cstring : "",
          due_t ? due_t->value->cstring : "",
          loc_t ? loc_t->value->cstring : "",
          src_t ? src_t->value->cstring : "",
          txt_t ? txt_t->value->cstring : "");
      if (s_detail_cb) s_detail_cb();
      break;
    }

    case MSG_P2W_STATUS: {
      Tuple *st_t = dict_find(iter, KEY_STATUS);
      Tuple *txt_t = dict_find(iter, KEY_TEXT);
      uint8_t code = st_t ? (uint8_t)tuple_to_i32(st_t) : STATUS_READY;
      quest_store_set_status(code, txt_t ? txt_t->value->cstring : "");
      if (s_data_cb) s_data_cb();
      break;
    }

    case MSG_P2W_ACTIVATED: {
      Tuple *loc_t = dict_find(iter, KEY_QUEST_LOC);
      if (s_activated_cb) s_activated_cb(loc_t ? loc_t->value->cstring : "");
      break;
    }

    case MSG_P2W_SUGGESTION: {
      Tuple *idx_t = dict_find(iter, KEY_QUEST_INDEX);
      Tuple *title_t = dict_find(iter, KEY_QUEST_TITLE);
      Tuple *loc_t = dict_find(iter, KEY_QUEST_LOC);
      Tuple *due_t = dict_find(iter, KEY_QUEST_DUE);
      Tuple *txt_t = dict_find(iter, KEY_TEXT);
      if (s_suggest_rx_cb) {
        s_suggest_rx_cb(
            idx_t ? (uint8_t)tuple_to_i32(idx_t) : 0,
            title_t ? title_t->value->cstring : "",
            loc_t ? loc_t->value->cstring : "",
            due_t ? due_t->value->cstring : "",
            txt_t ? txt_t->value->cstring : "");
      }
      break;
    }

    default:
      break;
  }
}

static void inbox_dropped_cb(AppMessageResult reason, void *context) {
  (void)context;
  (void)reason;
}

static void outbox_sent_cb(DictionaryIterator *iter, void *context) {
  (void)iter;
  (void)context;
  pop_head();
  dispatch_next();
}

static void outbox_failed_cb(DictionaryIterator *iter, AppMessageResult reason, void *context) {
  (void)iter;
  (void)context;
  (void)reason;
  s_in_flight = false;
  if (s_q_count > 0 && s_queue[0].retries_left > 0) {
    s_queue[0].retries_left--;
    if (!s_retry_timer) {
      s_retry_timer = app_timer_register(75, retry_cb, NULL);
    }
  } else {
    pop_head();
    dispatch_next();
  }
}

void comm_init(void) {
  memset(s_queue, 0, sizeof(s_queue));
  s_q_count = 0;
  s_in_flight = false;
  app_message_register_inbox_received(inbox_received_cb);
  app_message_register_inbox_dropped(inbox_dropped_cb);
  app_message_register_outbox_sent(outbox_sent_cb);
  app_message_register_outbox_failed(outbox_failed_cb);
  app_message_open(APPMESSAGE_INBOX_SIZE, APPMESSAGE_OUTBOX_SIZE);
}

void comm_deinit(void) {
  if (s_retry_timer) {
    app_timer_cancel(s_retry_timer);
    s_retry_timer = NULL;
  }
  s_q_count = 0;
  s_in_flight = false;
  s_data_cb = NULL;
  s_detail_cb = NULL;
  s_activated_cb = NULL;
}

void comm_set_callbacks(QuestLogDataCb data_cb,
                        QuestLogDetailCb detail_cb,
                        QuestLogActivatedCb activated_cb,
                        QuestLogSuggestRxCb suggest_rx_cb) {
  s_data_cb = data_cb;
  s_detail_cb = detail_cb;
  s_activated_cb = activated_cb;
  s_suggest_rx_cb = suggest_rx_cb;
}

void comm_send_start(void) {
  enqueue_msg(MSG_W2P_START, 0, 4);
}

void comm_send_refresh(void) {
  enqueue_msg(MSG_W2P_REFRESH, 0, 2);
}

void comm_send_stop(void) {
  enqueue_msg(MSG_W2P_STOP, 0, 1);
}

void comm_send_request_detail(uint8_t quest_index) {
  enqueue_msg(MSG_W2P_REQUEST_DETAIL, quest_index, 3);
}

void comm_send_set_active_quest(uint8_t quest_index) {
  enqueue_msg(MSG_W2P_SET_ACTIVE_QUEST, quest_index, 3);
}

void comm_send_assign_location(uint8_t quest_index) {
  enqueue_msg(MSG_W2P_ASSIGN_LOCATION, quest_index, 3);
}

void comm_send_complete_quest(uint8_t quest_index) {
  enqueue_msg(MSG_W2P_COMPLETE_QUEST, quest_index, 3);
}

void comm_send_ai_find_location(uint8_t quest_index) {
  enqueue_msg(MSG_W2P_AI_FIND_LOCATION, quest_index, 3);
}

void comm_send_suggest_quests(void) {
  enqueue_msg(MSG_W2P_SUGGEST_QUESTS, 0, 2);
}

void comm_send_accept_suggestion(uint8_t idx) {
  enqueue_msg(MSG_W2P_ACCEPT_SUGGESTION, idx, 3);
}

void comm_send_dismiss_suggestion(uint8_t idx) {
  enqueue_msg(MSG_W2P_DISMISS_SUGGESTION, idx, 3);
}
