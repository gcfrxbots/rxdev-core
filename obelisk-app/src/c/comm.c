#include "comm.h"
#include "protocol.h"
#include <pebble.h>
#include <string.h>

static ObReadyCb s_ready_cb = NULL;
static ObReplyCb s_reply_cb = NULL;

static void copy_tuple_str(DictionaryIterator *iter, uint32_t key, char *out, size_t out_sz) {
  if (!out || out_sz == 0) return;
  out[0] = '\0';
  Tuple *t = dict_find(iter, key);
  if (!t || t->type != TUPLE_CSTRING) return;
  size_t len = strlen(t->value->cstring);
  if (len >= out_sz) len = out_sz - 1;
  memcpy(out, t->value->cstring, len);
  out[len] = '\0';
}

static uint32_t read_tuple_u32(DictionaryIterator *iter, uint32_t key) {
  Tuple *t = dict_find(iter, key);
  if (!t) return 0;
  if (t->type == TUPLE_UINT) {
    if (t->length == 1) return t->value->uint8;
    if (t->length == 2) return t->value->uint16;
    return t->value->uint32;
  }
  if (t->type == TUPLE_INT) {
    if (t->length == 1) return (uint32_t)t->value->int8;
    if (t->length == 2) return (uint32_t)t->value->int16;
    return (uint32_t)t->value->int32;
  }
  return 0;
}

static void on_inbox_received(DictionaryIterator *iter, void *context) {
  (void)context;
  uint32_t msg_type = read_tuple_u32(iter, OB_KEY_MSG_TYPE);
  if (msg_type == OB_MSG_P2W_READY) {
    if (s_ready_cb) s_ready_cb();
    return;
  }
  if (msg_type != OB_MSG_P2W_REPLY && msg_type != OB_MSG_P2W_ERROR) return;

  static char s_reply[OB_MAX_REPLY_LEN + 1];
  static char s_badge[OB_MAX_BADGE_LEN + 1];
  static char s_label[OB_MAX_LABEL_LEN + 1];

  uint32_t turn_id = read_tuple_u32(iter, OB_KEY_TURN_ID);
  uint32_t thread_id = read_tuple_u32(iter, OB_KEY_THREAD_ID);
  uint16_t flags = (uint16_t)read_tuple_u32(iter, OB_KEY_FLAGS);
  uint32_t timer_sec = read_tuple_u32(iter, OB_KEY_TIMER_SEC);
  uint32_t alarm_epoch = read_tuple_u32(iter, OB_KEY_ALARM_EPOCH);

  copy_tuple_str(iter, OB_KEY_REPLY, s_reply, sizeof(s_reply));
  copy_tuple_str(iter, OB_KEY_ACTION_BADGE, s_badge, sizeof(s_badge));
  copy_tuple_str(iter, OB_KEY_LABEL, s_label, sizeof(s_label));

  if (s_reply_cb) {
    s_reply_cb(turn_id, thread_id, flags, s_reply, s_badge, timer_sec, alarm_epoch, s_label,
               msg_type == OB_MSG_P2W_ERROR || (flags & OB_FLAG_IS_ERROR) != 0);
  }
}

void ob_comm_init(ObReadyCb ready_cb, ObReplyCb reply_cb) {
  s_ready_cb = ready_cb;
  s_reply_cb = reply_cb;
  app_message_register_inbox_received(on_inbox_received);
  app_message_open(1024, 512);
}

void ob_comm_deinit(void) {
  app_message_deregister_callbacks();
  s_ready_cb = NULL;
  s_reply_cb = NULL;
}

void ob_comm_send_init(void) {
  DictionaryIterator *iter = NULL;
  if (app_message_outbox_begin(&iter) != APP_MSG_OK || !iter) return;
  dict_write_uint8(iter, OB_KEY_MSG_TYPE, OB_MSG_W2P_INIT);
  dict_write_end(iter);
  app_message_outbox_send();
}

bool ob_comm_send_prompt(const char *prompt, uint32_t thread_id, bool is_followup) {
  if (!prompt || !prompt[0]) return false;
  DictionaryIterator *iter = NULL;
  if (app_message_outbox_begin(&iter) != APP_MSG_OK || !iter) return false;
  dict_write_uint8(iter, OB_KEY_MSG_TYPE, is_followup ? OB_MSG_W2P_FOLLOWUP : OB_MSG_W2P_PROMPT);
  dict_write_uint32(iter, OB_KEY_THREAD_ID, thread_id);
  dict_write_cstring(iter, OB_KEY_PROMPT, prompt);
  dict_write_end(iter);
  return app_message_outbox_send() == APP_MSG_OK;
}

void ob_comm_send_open_on_phone(uint32_t turn_id) {
  DictionaryIterator *iter = NULL;
  if (app_message_outbox_begin(&iter) != APP_MSG_OK || !iter) return;
  dict_write_uint8(iter, OB_KEY_MSG_TYPE, OB_MSG_W2P_OPEN_ON_PHONE);
  dict_write_uint32(iter, OB_KEY_TURN_ID, turn_id);
  dict_write_end(iter);
  app_message_outbox_send();
}
