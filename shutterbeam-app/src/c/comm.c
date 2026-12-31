#include "comm.h"
#include "decoder.h"
#include "protocol.h"
#include <pebble.h>
#include <string.h>

#define OUTBOX_CAP 6

typedef struct {
  uint8_t msg_type;
  uint8_t arg8;
  uint16_t frame_id;
  uint8_t retries_left;
} OutboxItem;

static ShutterUpdateCb s_frame_cb = NULL;
static ShutterStatusCb s_status_cb = NULL;
static ShutterOrientationCb s_orient_cb = NULL;
static ShutterStopDoneCb s_stop_done_cb = NULL;
static OutboxItem s_queue[OUTBOX_CAP];
static uint8_t s_q_count = 0;
static bool s_in_flight = false;
static AppTimer *s_retry_timer = NULL;

static uint32_t tuple_to_u32(const Tuple *t) {
  if (!t) return 0;
  switch (t->type) {
    case TUPLE_UINT:
      if (t->length == 1) return t->value->uint8;
      if (t->length == 2) return t->value->uint16;
      return t->value->uint32;
    case TUPLE_INT:
      if (t->length == 1) return (uint32_t)(uint8_t)t->value->int8;
      if (t->length == 2) return (uint32_t)(uint16_t)t->value->int16;
      return (uint32_t)t->value->int32;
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
      s_retry_timer = app_timer_register(45, retry_cb, NULL);
    } else {
      pop_head();
      dispatch_next();
    }
    return;
  }

  dict_write_uint8(iter, KEY_MSG_TYPE, head->msg_type);
  switch (head->msg_type) {
    case MSG_W2P_START:
    case MSG_W2P_SET_PRESET:
      dict_write_uint8(iter, KEY_PRESET, head->arg8);
      break;
    case MSG_W2P_SHUTTER:
      dict_write_uint8(iter, KEY_TIMER_SEC, head->arg8);
      break;
    case MSG_W2P_FRAME_ACK:
      dict_write_uint16(iter, KEY_FRAME_ID, head->frame_id);
      break;
    default:
      break;
  }

  s_in_flight = true;
  if (app_message_outbox_send() != APP_MSG_OK) {
    s_in_flight = false;
    if (head->retries_left > 0) {
      head->retries_left--;
      s_retry_timer = app_timer_register(45, retry_cb, NULL);
    } else {
      pop_head();
      dispatch_next();
    }
  }
}

static void enqueue_msg(const OutboxItem *item, bool high_priority) {
  if (!item) return;

  // Coalesce duplicate low-priority ACKs
  if (item->msg_type == MSG_W2P_FRAME_ACK) {
    for (uint8_t i = s_in_flight ? 1 : 0; i < s_q_count; i++) {
      if (s_queue[i].msg_type == MSG_W2P_FRAME_ACK) {
        s_queue[i].frame_id = item->frame_id;
        return;
      }
    }
  }

  if (s_q_count >= OUTBOX_CAP) {
    pop_head();
  }

  if (high_priority) {
    uint8_t insert_at = s_in_flight ? 1 : 0;
    for (uint8_t i = s_q_count; i > insert_at; i--) {
      s_queue[i] = s_queue[i - 1];
    }
    s_queue[insert_at] = *item;
    s_q_count++;
  } else {
    s_queue[s_q_count++] = *item;
  }
  dispatch_next();
}

static void inbox_received_cb(DictionaryIterator *iter, void *context) {
  (void)context;
  Tuple *type_t = dict_find(iter, KEY_MSG_TYPE);
  if (!type_t) return;
  uint8_t msg_type = (uint8_t)tuple_to_u32(type_t);

  switch (msg_type) {
    case MSG_P2W_TILE_CHUNK: {
      (void)tuple_to_u32(dict_find(iter, KEY_FRAME_ID));
      uint8_t flags = (uint8_t)tuple_to_u32(dict_find(iter, KEY_FLAGS));
      Tuple *tile_t = dict_find(iter, KEY_TILE_DATA);
      bool done = false;
      if (tile_t && tile_t->type == TUPLE_BYTE_ARRAY) {
        done = decoder_apply_chunk(flags, tile_t->value->data, tile_t->length);
      } else {
        done = (flags & FLAG_LAST_CHUNK) != 0;
      }
      if (done && s_frame_cb) {
        s_frame_cb(true, (flags & FLAG_KEEP_BACKLIGHT) != 0, (flags & FLAG_LANDSCAPE) != 0);
      }
      break;
    }
    case MSG_P2W_STATUS:
    case MSG_P2W_SHUTTER_ACK: {
      uint8_t status = (uint8_t)tuple_to_u32(dict_find(iter, KEY_STATUS));
      Tuple *text_t = dict_find(iter, KEY_TEXT);
      if (s_status_cb) {
        s_status_cb(status, text_t ? text_t->value->cstring : "",
                    msg_type == MSG_P2W_SHUTTER_ACK);
      }
      break;
    }
    case MSG_P2W_ORIENTATION: {
      uint8_t orient = (uint8_t)tuple_to_u32(dict_find(iter, KEY_STATUS));
      if (s_orient_cb) {
        s_orient_cb(orient);
      }
      break;
    }
    default:
      break;
  }
}

static void inbox_dropped_cb(AppMessageResult reason, void *context) {
  (void)context;
  APP_LOG(APP_LOG_LEVEL_WARNING, "Shutterbeam inbox dropped: %d", (int)reason);
}

static void outbox_sent_cb(DictionaryIterator *iter, void *context) {
  (void)iter;
  (void)context;
  bool was_stop = (s_q_count > 0 && s_queue[0].msg_type == MSG_W2P_STOP);
  pop_head();
  if (was_stop && s_stop_done_cb) {
    ShutterStopDoneCb cb = s_stop_done_cb;
    s_stop_done_cb = NULL;
    cb();
    return;
  }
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
      s_retry_timer = app_timer_register(60, retry_cb, NULL);
    }
  } else {
    bool was_stop = (s_q_count > 0 && s_queue[0].msg_type == MSG_W2P_STOP);
    pop_head();
    if (was_stop && s_stop_done_cb) {
      ShutterStopDoneCb cb = s_stop_done_cb;
      s_stop_done_cb = NULL;
      cb();
      return;
    }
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
  s_frame_cb = NULL;
  s_status_cb = NULL;
  s_orient_cb = NULL;
  s_stop_done_cb = NULL;
}

void comm_set_callbacks(ShutterUpdateCb frame_cb,
                        ShutterStatusCb status_cb,
                        ShutterOrientationCb orient_cb) {
  s_frame_cb = frame_cb;
  s_status_cb = status_cb;
  s_orient_cb = orient_cb;
}

void comm_send_start(uint8_t preset) {
  OutboxItem item = { .msg_type = MSG_W2P_START, .arg8 = preset, .frame_id = 0, .retries_left = 3 };
  enqueue_msg(&item, false);
}

void comm_send_shutter(uint8_t timer_sec) {
  OutboxItem item = { .msg_type = MSG_W2P_SHUTTER, .arg8 = timer_sec, .frame_id = 0, .retries_left = 4 };
  enqueue_msg(&item, true);
}

void comm_send_set_preset(uint8_t preset) {
  OutboxItem item = { .msg_type = MSG_W2P_SET_PRESET, .arg8 = preset, .frame_id = 0, .retries_left = 2 };
  enqueue_msg(&item, true);
}

void comm_send_frame_ack(uint16_t frame_id) {
  OutboxItem item = { .msg_type = MSG_W2P_FRAME_ACK, .arg8 = 0, .frame_id = frame_id, .retries_left = 0 };
  enqueue_msg(&item, false);
}

void comm_send_switch_camera(void) {
  OutboxItem item = { .msg_type = MSG_W2P_SWITCH_CAMERA, .arg8 = 0, .frame_id = 0, .retries_left = 2 };
  enqueue_msg(&item, true);
}

void comm_send_stop(void) {
  OutboxItem item = { .msg_type = MSG_W2P_STOP, .arg8 = 0, .frame_id = 0, .retries_left = 1 };
  enqueue_msg(&item, true);
}

void comm_send_stop_and_notify(ShutterStopDoneCb on_done) {
  s_stop_done_cb = on_done;
  OutboxItem item = { .msg_type = MSG_W2P_STOP, .arg8 = 0, .frame_id = 0, .retries_left = 1 };
  enqueue_msg(&item, true);
}
