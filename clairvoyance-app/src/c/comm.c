#include "comm.h"
#include "poi_store.h"
#include "protocol.h"
#include <pebble.h>
#include <string.h>

#define OUTBOX_CAP 4

typedef struct {
  uint8_t msg_type;
  uint8_t retries_left;
  uint16_t arg;
} OutboxItem;

static ClairvoyanceDataCb s_data_cb = NULL;
static ClairvoyanceHeadingCb s_heading_cb = NULL;
static ClairvoyanceXpCb s_xp_cb = NULL;
static ClairvoyanceOracleCb s_oracle_cb = NULL;
static ClairvoyanceVoicePreviewCb s_voice_cb = NULL;
static ClairvoyanceSendFailCb s_send_fail_cb = NULL;
static OutboxItem s_queue[OUTBOX_CAP];
static uint8_t s_q_count = 0;
static bool s_in_flight = false;
static AppTimer *s_retry_timer = NULL;
static char s_voice_payload[160];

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
      uint8_t failed_type = head->msg_type;
      pop_head();
      if (s_send_fail_cb) s_send_fail_cb(failed_type);
      dispatch_next();
    }
    return;
  }

  dict_write_uint8(iter, KEY_MSG_TYPE, head->msg_type);
  if (head->msg_type == MSG_W2P_SET_RANGE) {
    dict_write_uint16(iter, KEY_RANGE_M, head->arg);
  } else if (head->msg_type == MSG_W2P_SET_DEST) {
    dict_write_uint8(iter, KEY_POI_INDEX, (uint8_t)head->arg);
  } else if (head->msg_type == MSG_W2P_SET_MAX_POIS) {
    dict_write_uint8(iter, KEY_MAX_POIS, (uint8_t)head->arg);
  } else if (head->msg_type == MSG_W2P_SET_HEADING_MODE) {
    dict_write_uint8(iter, KEY_HEADING_MODE, (uint8_t)head->arg);
  } else if (head->msg_type == MSG_W2P_SET_ACTIVE_QUEST ||
             head->msg_type == MSG_W2P_COMPLETE_QUEST ||
             head->msg_type == MSG_W2P_ACCEPT_ORACLE ||
             head->msg_type == MSG_W2P_DISMISS_ORACLE ||
             head->msg_type == MSG_W2P_ABANDON_QUEST) {
    dict_write_uint8(iter, KEY_QUEST_INDEX, (uint8_t)head->arg);
  } else if (head->msg_type == MSG_W2P_VOICE_QUEST) {
    dict_write_cstring(iter, KEY_TEXT, s_voice_payload);
  } else if (head->msg_type == MSG_W2P_COMPASS_CALIB) {
    dict_write_uint8(iter, KEY_STATUS, (uint8_t)head->arg);
  }
  s_in_flight = true;
  if (app_message_outbox_send() != APP_MSG_OK) {
    s_in_flight = false;
    if (head->retries_left > 0) {
      head->retries_left--;
      s_retry_timer = app_timer_register(60, retry_cb, NULL);
    } else {
      uint8_t failed_type = head->msg_type;
      pop_head();
      if (s_send_fail_cb) s_send_fail_cb(failed_type);
      dispatch_next();
    }
  }
}

static void enqueue_msg(uint8_t msg_type, uint16_t arg, uint8_t retries) {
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
    case MSG_P2W_POI_BATCH: {
      Tuple *decl_t = dict_find(iter, KEY_DECLINATION);
      Tuple *range_t = dict_find(iter, KEY_RANGE_M);
      Tuple *tier_t = dict_find(iter, KEY_SPEED_TIER);
      Tuple *mode_t = dict_find(iter, KEY_HEADING_MODE);
      Tuple *max_t = dict_find(iter, KEY_MAX_POIS);
      if (decl_t || range_t || tier_t || mode_t) {
        ClairvoyanceState *st = poi_store_get();
        poi_store_set_state(
            decl_t ? (int16_t)tuple_to_i32(decl_t) : st->declination_deg,
            range_t ? (uint16_t)tuple_to_i32(range_t) : st->range_m,
            tier_t ? (uint8_t)tuple_to_i32(tier_t) : st->speed_tier,
            mode_t ? (uint8_t)tuple_to_i32(mode_t) : st->heading_mode);
      }
      if (max_t) {
        poi_store_set_max_pois((uint8_t)tuple_to_i32(max_t));
      }
      Tuple *bl_t = dict_find(iter, KEY_KEEP_BACKLIGHT);
      if (bl_t) {
        poi_store_set_keep_backlight(tuple_to_i32(bl_t) != 0);
      }
      Tuple *append_t = dict_find(iter, KEY_BATCH_APPEND);
      bool is_append = append_t && tuple_to_i32(append_t) != 0;
      Tuple *batch_t = dict_find(iter, KEY_POI_BATCH);
      if (batch_t && batch_t->type == TUPLE_BYTE_ARRAY) {
        if (is_append) {
          poi_store_append_batch(batch_t->value->data, batch_t->length);
        } else {
          poi_store_unpack_batch(batch_t->value->data, batch_t->length);
        }
      }
      poi_store_set_status(STATUS_READY, "");
      if (s_data_cb) s_data_cb();
      break;
    }

    case MSG_P2W_STATE: {
      ClairvoyanceState *st = poi_store_get();
      Tuple *decl_t = dict_find(iter, KEY_DECLINATION);
      Tuple *range_t = dict_find(iter, KEY_RANGE_M);
      Tuple *tier_t = dict_find(iter, KEY_SPEED_TIER);
      Tuple *mode_t = dict_find(iter, KEY_HEADING_MODE);
      Tuple *max_t = dict_find(iter, KEY_MAX_POIS);
      poi_store_set_state(
          decl_t ? (int16_t)tuple_to_i32(decl_t) : st->declination_deg,
          range_t ? (uint16_t)tuple_to_i32(range_t) : st->range_m,
          tier_t ? (uint8_t)tuple_to_i32(tier_t) : st->speed_tier,
          mode_t ? (uint8_t)tuple_to_i32(mode_t) : st->heading_mode);
      if (max_t) {
        poi_store_set_max_pois((uint8_t)tuple_to_i32(max_t));
      }
      Tuple *bl_t = dict_find(iter, KEY_KEEP_BACKLIGHT);
      if (bl_t) {
        poi_store_set_keep_backlight(tuple_to_i32(bl_t) != 0);
      }

      Tuple *hdg_t = dict_find(iter, KEY_PHONE_HEADING);
      if (hdg_t) {
        int32_t raw = tuple_to_i32(hdg_t);
        bool needs_calib = (raw & PHONE_HEADING_CALIB_FLAG) != 0;
        uint16_t hdg = (uint16_t)(((raw & 0x0FFF) % 360 + 360) % 360);
        poi_store_set_phone_heading(hdg, needs_calib);
        if (s_heading_cb) s_heading_cb(hdg, needs_calib);
      }
      if (s_data_cb) s_data_cb();
      break;
    }

    case MSG_P2W_HEADING: {
      Tuple *hdg_t = dict_find(iter, KEY_PHONE_HEADING);
      if (hdg_t) {
        int32_t raw = tuple_to_i32(hdg_t);
        bool needs_calib = (raw & PHONE_HEADING_CALIB_FLAG) != 0;
        uint16_t hdg = (uint16_t)(((raw & 0x0FFF) % 360 + 360) % 360);
        poi_store_set_phone_heading(hdg, needs_calib);
        if (s_heading_cb) s_heading_cb(hdg, needs_calib);
      }
      break;
    }

    case MSG_P2W_STATUS: {
      Tuple *st_t = dict_find(iter, KEY_STATUS);
      Tuple *txt_t = dict_find(iter, KEY_TEXT);
      uint8_t code = st_t ? (uint8_t)tuple_to_i32(st_t) : STATUS_READY;
      poi_store_set_status(code, txt_t ? txt_t->value->cstring : "");
      if (s_data_cb) s_data_cb();
      break;
    }

    case MSG_P2W_QUEST_BATCH: {
      Tuple *b_t = dict_find(iter, KEY_QUEST_BATCH);
      Tuple *a_t = dict_find(iter, KEY_BATCH_APPEND);
      if (b_t && b_t->type == TUPLE_BYTE_ARRAY) {
        poi_store_unpack_quests(b_t->value->data, b_t->length, a_t && tuple_to_i32(a_t) != 0);
        if (s_data_cb) s_data_cb();
      }
      break;
    }

    case MSG_P2W_XP_STATE: {
      Tuple *lvl_t = dict_find(iter, KEY_XP_LEVEL);
      Tuple *tot_t = dict_find(iter, KEY_XP_TOTAL);
      Tuple *next_t = dict_find(iter, KEY_XP_GAIN);
      poi_store_set_xp(
          lvl_t ? (uint8_t)tuple_to_i32(lvl_t) : 1,
          tot_t ? (uint16_t)tuple_to_i32(tot_t) : 0,
          next_t ? (uint16_t)tuple_to_i32(next_t) : 500);
      if (s_data_cb) s_data_cb();
      break;
    }

    case MSG_P2W_XP_AWARDED: {
      Tuple *gain_t = dict_find(iter, KEY_XP_GAIN);
      Tuple *lvl_t = dict_find(iter, KEY_XP_LEVEL);
      Tuple *tot_t = dict_find(iter, KEY_XP_TOTAL);
      Tuple *imp_t = dict_find(iter, KEY_QUEST_IMPORTANCE);
      uint16_t gain = gain_t ? (uint16_t)tuple_to_i32(gain_t) : 0;
      uint8_t new_lvl = lvl_t ? (uint8_t)tuple_to_i32(lvl_t) : poi_store_get()->xp_level;
      uint8_t imp = 0;
      if (imp_t) {
        int32_t raw_imp = tuple_to_i32(imp_t);
        if (raw_imp >= 1 && raw_imp <= 5) imp = (uint8_t)raw_imp;
      }
      if (imp == 0) {
        imp = (gain >= 2500) ? 5 : (gain >= 1600) ? 4 : (gain >= 900) ? 3 : (gain >= 400) ? 2 : 1;
      }
      if (tot_t) {
        poi_store_set_xp(new_lvl, (uint16_t)tuple_to_i32(tot_t), poi_store_get()->xp_for_next);
      }
      if (s_xp_cb) s_xp_cb(gain, new_lvl, imp);
      if (s_data_cb) s_data_cb();
      break;
    }

    case MSG_P2W_ORACLE_ITEM: {
      Tuple *idx_t = dict_find(iter, KEY_QUEST_INDEX);
      Tuple *imp_t = dict_find(iter, KEY_QUEST_IMPORTANCE);
      Tuple *t_t = dict_find(iter, KEY_TEXT);
      Tuple *d_t = dict_find(iter, KEY_QUEST_DUE);
      Tuple *l_t = dict_find(iter, KEY_QUEST_LOC);
      uint8_t idx = idx_t ? (uint8_t)tuple_to_i32(idx_t) : 0;
      if (idx == 0xFF) {
        poi_store_set_oracle_empty(t_t ? t_t->value->cstring : "No new quests found");
      } else {
        poi_store_set_oracle_item(
            idx,
            imp_t ? (uint8_t)tuple_to_i32(imp_t) : 2,
            t_t ? t_t->value->cstring : "",
            d_t ? d_t->value->cstring : "",
            l_t ? l_t->value->cstring : "Home");
      }
      if (s_oracle_cb) s_oracle_cb();
      break;
    }

    case MSG_P2W_VOICE_PREVIEW: {
      Tuple *imp_t = dict_find(iter, KEY_QUEST_IMPORTANCE);
      Tuple *t_t = dict_find(iter, KEY_TEXT);
      Tuple *d_t = dict_find(iter, KEY_QUEST_DUE);
      Tuple *l_t = dict_find(iter, KEY_QUEST_LOC);
      poi_store_set_voice_preview(
          imp_t ? (uint8_t)tuple_to_i32(imp_t) : 2,
          t_t ? t_t->value->cstring : "",
          d_t ? d_t->value->cstring : "",
          l_t ? l_t->value->cstring : "Home");
      if (s_voice_cb) s_voice_cb();
      break;
    }

    default:
      break;
  }
}

static void inbox_dropped_cb(AppMessageResult reason, void *context) {
  (void)context;
  APP_LOG(APP_LOG_LEVEL_WARNING, "Clairvoyance inbox dropped: %d", (int)reason);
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
    uint8_t failed_type = (s_q_count > 0) ? s_queue[0].msg_type : 0;
    pop_head();
    if (failed_type && s_send_fail_cb) s_send_fail_cb(failed_type);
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
  s_heading_cb = NULL;
}

void comm_set_callbacks(ClairvoyanceDataCb data_cb, ClairvoyanceHeadingCb heading_cb) {
  s_data_cb = data_cb;
  s_heading_cb = heading_cb;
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

void comm_send_set_range(uint16_t range_m) {
  enqueue_msg(MSG_W2P_SET_RANGE, range_m, 2);
}

void comm_send_set_dest(uint8_t poi_index) {
  enqueue_msg(MSG_W2P_SET_DEST, poi_index, 3);
}

void comm_send_clear_dest(void) {
  enqueue_msg(MSG_W2P_CLEAR_DEST, 0, 3);
}

void comm_send_find_new(void) {
  enqueue_msg(MSG_W2P_FIND_NEW, 0, 2);
}

void comm_send_set_max_pois(uint8_t max_pois) {
  enqueue_msg(MSG_W2P_SET_MAX_POIS, max_pois, 3);
}

void comm_send_save_parking(void) {
  enqueue_msg(MSG_W2P_SAVE_PARKING, 0, 3);
}

void comm_set_heading_mode_noop(void) {}

void comm_set_quest_callbacks(ClairvoyanceXpCb xp_cb, ClairvoyanceOracleCb oracle_cb, ClairvoyanceVoicePreviewCb voice_cb) {
  s_xp_cb = xp_cb;
  s_oracle_cb = oracle_cb;
  s_voice_cb = voice_cb;
}

void comm_set_send_fail_cb(ClairvoyanceSendFailCb fail_cb) {
  s_send_fail_cb = fail_cb;
}

void comm_send_set_active_quest(uint8_t quest_index) {
  enqueue_msg(MSG_W2P_SET_ACTIVE_QUEST, quest_index, 3);
}

void comm_send_complete_quest(uint8_t quest_index) {
  enqueue_msg(MSG_W2P_COMPLETE_QUEST, quest_index, 3);
}

void comm_send_consult_oracle(void) {
  enqueue_msg(MSG_W2P_CONSULT_ORACLE, 0, 2);
}

void comm_send_accept_oracle(uint8_t oracle_index) {
  enqueue_msg(MSG_W2P_ACCEPT_ORACLE, oracle_index, 3);
}

void comm_send_dismiss_oracle(uint8_t oracle_index) {
  enqueue_msg(MSG_W2P_DISMISS_ORACLE, oracle_index, 3);
}

void comm_send_abandon_quest(uint8_t quest_index) {
  enqueue_msg(MSG_W2P_ABANDON_QUEST, quest_index, 3);
}

void comm_send_voice_quest(const char *text) {
  if (!text || !text[0]) return;
  strncpy(s_voice_payload, text, sizeof(s_voice_payload) - 1);
  s_voice_payload[sizeof(s_voice_payload) - 1] = '\0';
  enqueue_msg(MSG_W2P_VOICE_QUEST, 0, 3);
}

void comm_send_confirm_voice_quest(void) {
  enqueue_msg(MSG_W2P_CONFIRM_VOICE_QUEST, 0, 3);
}

void comm_send_set_heading_mode(uint8_t heading_mode) {
  enqueue_msg(MSG_W2P_SET_HEADING_MODE, heading_mode, 3);
}

void comm_send_compass_calib(bool needs_calib) {
  enqueue_msg(MSG_W2P_COMPASS_CALIB, needs_calib ? 1 : 0, 1);
}
