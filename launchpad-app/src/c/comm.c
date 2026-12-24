#include "comm.h"
#include "protocol.h"
#include "store.h"
#include <pebble.h>
#include <string.h>

#define OUTBOX_CAP 4

typedef struct {
  uint8_t msg_type;
  uint8_t arg;
  uint8_t retries;
} OutItem;

static LaunchpadConfigCb s_config_cb = NULL;
static LaunchpadResultCb s_result_cb = NULL;
static OutItem s_queue[OUTBOX_CAP];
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
  OutItem *head = &s_queue[0];
  DictionaryIterator *iter = NULL;
  if (app_message_outbox_begin(&iter) != APP_MSG_OK || !iter) {
    if (head->retries > 0) {
      head->retries--;
      s_retry_timer = app_timer_register(60, retry_cb, NULL);
    } else {
      uint8_t failed = head->msg_type;
      pop_head();
      if (failed == MSG_W2P_LAUNCH_SLOT && s_result_cb) {
        s_result_cb(false, "Open RxDev Core");
      }
      dispatch_next();
    }
    return;
  }

  dict_write_uint8(iter, KEY_MSG_TYPE, head->msg_type);
  if (head->msg_type == MSG_W2P_LAUNCH_SLOT) {
    dict_write_uint8(iter, KEY_SLOT_INDEX, head->arg);
  }
  s_in_flight = true;
  if (app_message_outbox_send() != APP_MSG_OK) {
    s_in_flight = false;
    if (head->retries > 0) {
      head->retries--;
      s_retry_timer = app_timer_register(60, retry_cb, NULL);
    } else {
      uint8_t failed = head->msg_type;
      pop_head();
      if (failed == MSG_W2P_LAUNCH_SLOT && s_result_cb) {
        s_result_cb(false, "Open RxDev Core");
      }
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
  s_queue[s_q_count++] = (OutItem){ .msg_type = msg_type, .arg = arg, .retries = retries };
  dispatch_next();
}

static void inbox_received_cb(DictionaryIterator *iter, void *ctx) {
  (void)ctx;
  Tuple *type_t = dict_find(iter, KEY_MSG_TYPE);
  if (!type_t) return;
  uint8_t msg_type = (uint8_t)tuple_to_i32(type_t);

  if (msg_type == MSG_P2W_CONFIG) {
    Tuple *slots_t = dict_find(iter, KEY_SLOTS_PACKED);
    if (slots_t && slots_t->type == TUPLE_BYTE_ARRAY) {
      store_unpack_slots(slots_t->value->data, slots_t->length);
    }
    Tuple *cat_t = dict_find(iter, KEY_CATEGORIES_PACKED);
    if (cat_t && cat_t->type == TUPLE_BYTE_ARRAY) {
      store_unpack_categories(cat_t->value->data, cat_t->length);
    }
    Tuple *bg_t = dict_find(iter, KEY_THEME_BG);
    Tuple *fg_t = dict_find(iter, KEY_THEME_FG);
    Tuple *acc_t = dict_find(iter, KEY_THEME_ACCENT);
    Tuple *acc2_t = dict_find(iter, KEY_THEME_ACCENT2);
    Tuple *mode_t = dict_find(iter, KEY_THEME_MODE);
    if (bg_t && fg_t && acc_t) {
      store_set_theme(
          (uint8_t)tuple_to_i32(bg_t),
          (uint8_t)tuple_to_i32(fg_t),
          (uint8_t)tuple_to_i32(acc_t),
          acc2_t ? (uint8_t)tuple_to_i32(acc2_t) : (uint8_t)tuple_to_i32(acc_t),
          mode_t ? (uint8_t)tuple_to_i32(mode_t) : THEME_MODE_PHONE);
    }
    Tuple *delay_t = dict_find(iter, KEY_LAUNCH_DELAY_MS);
    if (delay_t) {
      store_set_launch_delay((uint16_t)tuple_to_i32(delay_t));
    }
    Tuple *size_t = dict_find(iter, KEY_ICON_SIZE_PCT);
    if (size_t) {
      store_set_icon_size((uint8_t)tuple_to_i32(size_t));
    }
    Tuple *mask_t = dict_find(iter, KEY_CUSTOM_ICON_MASK);
    if (mask_t) {
      store_set_custom_icon_mask((uint16_t)tuple_to_i32(mask_t));
    }
    if (s_config_cb) s_config_cb();
  } else if (msg_type == MSG_P2W_SLOT_ICON) {
    Tuple *idx_t = dict_find(iter, KEY_SLOT_INDEX);
    Tuple *bytes_t = dict_find(iter, KEY_ICON_BYTES);
    if (idx_t && bytes_t && bytes_t->type == TUPLE_BYTE_ARRAY) {
      store_set_custom_icon((uint8_t)tuple_to_i32(idx_t), bytes_t->value->data, bytes_t->length);
      if (s_config_cb) s_config_cb();
    }
  } else if (msg_type == MSG_P2W_LAUNCH_RESULT) {
    Tuple *st_t = dict_find(iter, KEY_LAUNCH_STATUS);
    Tuple *txt_t = dict_find(iter, KEY_TEXT);
    bool ok = st_t ? (tuple_to_i32(st_t) == LAUNCH_OK) : false;
    const char *msg = (txt_t && txt_t->type == TUPLE_CSTRING) ? txt_t->value->cstring : "";
    if (s_result_cb) s_result_cb(ok, msg);
  }
}

static void outbox_sent_cb(DictionaryIterator *iter, void *ctx) {
  (void)iter;
  (void)ctx;
  pop_head();
  dispatch_next();
}

static void outbox_failed_cb(DictionaryIterator *iter, AppMessageResult reason, void *ctx) {
  (void)iter;
  (void)reason;
  (void)ctx;
  s_in_flight = false;
  if (s_q_count > 0 && s_queue[0].retries > 0) {
    s_queue[0].retries--;
    if (!s_retry_timer) {
      s_retry_timer = app_timer_register(75, retry_cb, NULL);
    }
  } else {
    uint8_t failed = (s_q_count > 0) ? s_queue[0].msg_type : 0;
    pop_head();
    if (failed == MSG_W2P_LAUNCH_SLOT && s_result_cb) {
      s_result_cb(false, "Open RxDev Core");
    }
    dispatch_next();
  }
}

void comm_init(void) {
  memset(s_queue, 0, sizeof(s_queue));
  s_q_count = 0;
  s_in_flight = false;
  app_message_register_inbox_received(inbox_received_cb);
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
  s_config_cb = NULL;
  s_result_cb = NULL;
}

void comm_set_callbacks(LaunchpadConfigCb config_cb, LaunchpadResultCb result_cb) {
  s_config_cb = config_cb;
  s_result_cb = result_cb;
}

void comm_send_init(void) {
  enqueue_msg(MSG_W2P_INIT, 0, 3);
}

void comm_send_launch_slot(uint8_t slot_idx) {
  enqueue_msg(MSG_W2P_LAUNCH_SLOT, slot_idx, 3);
}
