#include <pebble.h>
#include <stdio.h>
#include <string.h>
#include "comm.h"
#include "obelisk_art.h"
#include "protocol.h"
#include "store.h"

#pragma GCC diagnostic push
#pragma GCC diagnostic ignored "-Wexpansion-to-defined"
#if PBL_API_EXISTS(touch_service_subscribe)
#define OB_HAS_TOUCH 1
#else
#define OB_HAS_TOUCH 0
#endif
#pragma GCC diagnostic pop

#define SAFE_PAD_X    PBL_IF_ROUND_ELSE(((OB_SCR_W >= 240) ? 24 : 18), 8)
#define SAFE_TOP_Y    PBL_IF_ROUND_ELSE(((OB_SCR_W >= 240) ? 14 : 10), 4)
#define SAFE_BOT_Y    PBL_IF_ROUND_ELSE(((OB_SCR_W >= 240) ? 18 : 12), 6)
#define RAIL_W        5
#define HIST_ROW_H    ((OB_SCR_H <= 180) ? 46 : 54)
#define HIST_HDR_H    ((OB_SCR_H <= 180) ? 32 : 38)
#define ANIM_MS       33  // Crisp 30 Hz Pebble cadence

typedef enum {
  OB_MODE_HOME = 0,
  OB_MODE_CONSULTING,
  OB_MODE_RESPONSE,
  OB_MODE_HISTORY,
  OB_MODE_WAKEUP_ALERT,
} ObMode;

static Window *s_win = NULL;
static Layer *s_canvas = NULL;
static AppTimer *s_anim_timer = NULL;
static AppTimer *s_alert_vibe_timer = NULL;

static ObMode s_mode = OB_MODE_HOME;
static uint8_t s_anim_tick = 0;
static uint16_t s_wait_ticks = 0;
static bool s_phone_ready = false;

// Smooth ease-out slide between Home (0) and History (100)
static int16_t s_hist_slide_pct = 0;
static int16_t s_hist_slide_target = 0;

// Response stone tablet reveal & scroll state
static int16_t s_resp_reveal_t = 100; // 0..100
static int16_t s_resp_scroll_y = 0;
static int16_t s_resp_target_sy = 0;
static int16_t s_resp_max_sy = 0;
static int8_t s_crest_bounce = 0;

// History scroll & selection
static int8_t s_hist_sel = 0;
static int16_t s_hist_scroll_y = 0;
static int16_t s_hist_target_sy = 0;
static int8_t s_hist_bounce = 0;

// Active turn state (BSS, never on stack)
static uint32_t s_active_turn_id = 0;
static uint32_t s_active_thread_id = 0;
static uint16_t s_active_flags = 0;
static bool s_active_is_error = false;
static char s_active_prompt[OB_MAX_PROMPT_LEN + 1];
static char s_active_reply[OB_MAX_REPLY_LEN + 1];
static char s_active_badge[OB_MAX_BADGE_LEN + 1];
static char s_alert_label[OB_MAX_LABEL_LEN + 1];
static bool s_alert_is_timer = true;
static bool s_pending_followup = false;

#ifdef PBL_MICROPHONE
static DictationSession *s_dictation = NULL;
static char s_voice_buf[OB_MAX_PROMPT_LEN];
#endif

#if OB_HAS_TOUCH
static bool s_touch_active = false;
static bool s_touch_dragged = false;
static int16_t s_touch_start_y = 0;
static int16_t s_touch_prev_y = 0;
#endif

static int16_t smooth_step(int16_t diff) {
  if (diff == 0) return 0;
  int16_t s = (int16_t)((diff * 4) / 9);
  if (s == 0) s = (diff > 0) ? 1 : -1;
  return s;
}

static int16_t ease_out_pct(int16_t t) {
  if (t <= 0) return 0;
  if (t >= 100) return 100;
  int32_t inv = 100 - t;
  return (int16_t)(100 - (inv * inv) / 100);
}

static void schedule_anim(void);

static void alert_vibe_cb(void *ctx) {
  (void)ctx;
  s_alert_vibe_timer = NULL;
  if (s_mode != OB_MODE_WAKEUP_ALERT) return;
  vibes_double_pulse();
  s_alert_vibe_timer = app_timer_register(2000, alert_vibe_cb, NULL);
}

static void stop_alert_vibe(void) {
  if (s_alert_vibe_timer) {
    app_timer_cancel(s_alert_vibe_timer);
    s_alert_vibe_timer = NULL;
  }
}

static void format_remaining_timer(char *out, size_t out_sz) {
  out[0] = '\0';
  const ObWakeupState *wk = ob_store_get_wakeup();
  if (!wk->active || !wk->is_timer) return;
  time_t now = time(NULL);
  if ((uint32_t)now >= wk->target_epoch) {
    snprintf(out, out_sz, "0:00");
    return;
  }
  uint32_t rem = wk->target_epoch - (uint32_t)now;
  uint32_t h = rem / 3600;
  uint32_t m = (rem % 3600) / 60;
  uint32_t s = rem % 60;
  if (h > 0) {
    snprintf(out, out_sz, "%lu:%02lu:%02lu", (unsigned long)h, (unsigned long)m, (unsigned long)s);
  } else {
    snprintf(out, out_sz, "%lu:%02lu", (unsigned long)m, (unsigned long)s);
  }
}

static void schedule_watch_wakeup(uint32_t timer_sec, uint32_t alarm_epoch, const char *label) {
  const ObWakeupState *prev = ob_store_get_wakeup();
  if (prev->active && prev->wakeup_id >= 0) {
    wakeup_cancel(prev->wakeup_id);
  }

  time_t now = time(NULL);
  time_t target = 0;
  bool is_timer = false;
  if (timer_sec > 0) {
    target = now + (time_t)timer_sec;
    is_timer = true;
  } else if (alarm_epoch > (uint32_t)now) {
    target = (time_t)alarm_epoch;
    is_timer = false;
  } else {
    return;
  }

  int32_t cookie = is_timer ? OB_WAKEUP_COOKIE_TIMER : OB_WAKEUP_COOKIE_ALARM;
  WakeupId wid = wakeup_schedule(target, cookie, true);
  if (wid == E_RANGE) {
    // Fallback slightly further out if colliding with another wakeup
    wid = wakeup_schedule(target + 2, cookie, true);
  }
  if (wid >= 0) {
    ob_store_set_wakeup(wid, (uint32_t)target, is_timer, label);
  }
}

#ifdef PBL_MICROPHONE
static void on_dictation_result(DictationSession *session, DictationSessionStatus status,
                                char *transcription, void *context);
#endif

static void start_dictation(bool followup) {
  s_pending_followup = followup && (s_active_thread_id > 0);
#ifdef PBL_MICROPHONE
  if (!s_dictation) {
    s_dictation = dictation_session_create(sizeof(s_voice_buf), on_dictation_result, NULL);
  }
  if (s_dictation) {
    dictation_session_enable_confirmation(s_dictation, false);
    dictation_session_start(s_dictation);
  }
#else
  strncpy(s_active_prompt, "Voice unavailable", sizeof(s_active_prompt) - 1);
  strncpy(s_active_reply, "No microphone on this watch. Use RxDev Core on phone.", sizeof(s_active_reply) - 1);
  s_active_badge[0] = '\0';
  s_active_is_error = true;
  s_resp_reveal_t = 0;
  s_resp_scroll_y = 0;
  s_resp_target_sy = 0;
  s_mode = OB_MODE_RESPONSE;
  schedule_anim();
#endif
}

#ifdef PBL_MICROPHONE
static void on_dictation_result(DictationSession *session, DictationSessionStatus status,
                                char *transcription, void *context) {
  (void)session;
  (void)context;
  if (status != DictationSessionStatusSuccess || !transcription || !transcription[0]) {
    if (status == DictationSessionStatusFailureConnectivityError ||
        status == DictationSessionStatusFailureSystemAborted) {
      strncpy(s_active_reply, "Voice error. Try again.", sizeof(s_active_reply) - 1);
      s_active_badge[0] = '\0';
      s_active_is_error = true;
      s_resp_reveal_t = 0;
      s_mode = OB_MODE_RESPONSE;
      schedule_anim();
    }
    return;
  }

  size_t len = strlen(transcription);
  if (len >= sizeof(s_active_prompt)) len = sizeof(s_active_prompt) - 1;
  memcpy(s_active_prompt, transcription, len);
  s_active_prompt[len] = '\0';

  s_active_reply[0] = '\0';
  s_active_badge[0] = '\0';
  s_active_is_error = false;
  s_wait_ticks = 0;
  s_mode = OB_MODE_CONSULTING;
  vibes_short_pulse();

  bool sent = ob_comm_send_prompt(s_active_prompt, s_pending_followup ? s_active_thread_id : 0, s_pending_followup);
  if (!sent) {
    strncpy(s_active_reply, "Open RxDev Core on phone and retry.", sizeof(s_active_reply) - 1);
    s_active_is_error = true;
    s_resp_reveal_t = 0;
    s_mode = OB_MODE_RESPONSE;
  }
  schedule_anim();
}
#endif

static void on_phone_ready(void) {
  s_phone_ready = true;
  if (s_canvas) layer_mark_dirty(s_canvas);
}

static void on_phone_reply(uint32_t turn_id,
                           uint32_t thread_id,
                           uint16_t flags,
                           const char *reply,
                           const char *badge,
                           uint32_t timer_sec,
                           uint32_t alarm_epoch,
                           const char *label,
                           bool is_error) {
  s_active_turn_id = turn_id;
  if (thread_id > 0) s_active_thread_id = thread_id;
  s_active_flags = flags;
  s_active_is_error = is_error;

  strncpy(s_active_reply, reply ? reply : "Done.", sizeof(s_active_reply) - 1);
  s_active_reply[sizeof(s_active_reply) - 1] = '\0';
  strncpy(s_active_badge, badge ? badge : "", sizeof(s_active_badge) - 1);
  s_active_badge[sizeof(s_active_badge) - 1] = '\0';

  if (timer_sec > 0 || alarm_epoch > 0) {
    schedule_watch_wakeup(timer_sec, alarm_epoch, label);
  }

  if (!is_error) {
    ob_store_add_turn(turn_id, s_active_thread_id, flags, s_active_prompt, s_active_reply, s_active_badge);
  }

  s_resp_reveal_t = 0;
  s_resp_scroll_y = 0;
  s_resp_target_sy = 0;
  s_crest_bounce = 3;
  s_wait_ticks = 0;
  s_mode = OB_MODE_RESPONSE;
  vibes_short_pulse();
  schedule_anim();
}

static void open_history_item(uint8_t idx) {
  const ObHistoryItem *it = ob_store_get(idx);
  if (!it) return;
  s_active_turn_id = it->turn_id;
  s_active_thread_id = it->thread_id;
  s_active_flags = it->flags;
  s_active_is_error = (it->flags & OB_FLAG_IS_ERROR) != 0;
  strncpy(s_active_prompt, it->prompt, sizeof(s_active_prompt) - 1);
  s_active_prompt[sizeof(s_active_prompt) - 1] = '\0';
  strncpy(s_active_reply, it->reply, sizeof(s_active_reply) - 1);
  s_active_reply[sizeof(s_active_reply) - 1] = '\0';
  strncpy(s_active_badge, it->badge, sizeof(s_active_badge) - 1);
  s_active_badge[sizeof(s_active_badge) - 1] = '\0';

  s_resp_reveal_t = 0;
  s_resp_scroll_y = 0;
  s_resp_target_sy = 0;
  s_crest_bounce = 3;
  s_hist_slide_pct = 0;
  s_hist_slide_target = 0;
  s_mode = OB_MODE_RESPONSE;
  schedule_anim();
}

static void update_hist_scroll_target(void) {
  uint8_t count = ob_store_count();
  if (count == 0) {
    s_hist_target_sy = 0;
    return;
  }
  int16_t visible_h = (int16_t)(OB_SCR_H - HIST_HDR_H - SAFE_BOT_Y - 6);
  int16_t row_top = (int16_t)(s_hist_sel * HIST_ROW_H);
  int16_t row_bot = (int16_t)(row_top + HIST_ROW_H);
  if (row_top < s_hist_target_sy) s_hist_target_sy = row_top;
  if (row_bot > s_hist_target_sy + visible_h) s_hist_target_sy = (int16_t)(row_bot - visible_h);
  int16_t max_sy = (int16_t)(count * HIST_ROW_H - visible_h);
  if (max_sy < 0) max_sy = 0;
  if (s_hist_target_sy < 0) s_hist_target_sy = 0;
  if (s_hist_target_sy > max_sy) s_hist_target_sy = max_sy;
}

static void anim_cb(void *ctx) {
  (void)ctx;
  s_anim_timer = NULL;
  s_anim_tick = (uint8_t)((s_anim_tick + 1) % 60);

  bool keep = false;

  if (s_mode == OB_MODE_HOME || s_mode == OB_MODE_CONSULTING || s_mode == OB_MODE_WAKEUP_ALERT) {
    keep = true;
  }

  if (s_mode == OB_MODE_CONSULTING) {
    s_wait_ticks++;
    if (s_wait_ticks >= 750) { // ~25s timeout
      strncpy(s_active_reply, "Timed out. Check phone connection.", sizeof(s_active_reply) - 1);
      s_active_badge[0] = '\0';
      s_active_is_error = true;
      s_resp_reveal_t = 0;
      s_mode = OB_MODE_RESPONSE;
      s_wait_ticks = 0;
    }
  }

  int16_t hs_diff = (int16_t)(s_hist_slide_target - s_hist_slide_pct);
  if (hs_diff != 0) {
    s_hist_slide_pct = (int16_t)(s_hist_slide_pct + smooth_step(hs_diff));
    keep = true;
  }

  if (s_mode == OB_MODE_RESPONSE && s_resp_reveal_t < 100) {
    s_resp_reveal_t = (int16_t)(s_resp_reveal_t + 10);
    if (s_resp_reveal_t > 100) s_resp_reveal_t = 100;
    keep = true;
  }

  int16_t rsy_diff = (int16_t)(s_resp_target_sy - s_resp_scroll_y);
  if (rsy_diff != 0) {
    s_resp_scroll_y = (int16_t)(s_resp_scroll_y + smooth_step(rsy_diff));
    keep = true;
  }

  int16_t hsy_diff = (int16_t)(s_hist_target_sy - s_hist_scroll_y);
  if (hsy_diff != 0) {
    s_hist_scroll_y = (int16_t)(s_hist_scroll_y + smooth_step(hsy_diff));
    keep = true;
  }

  if (s_crest_bounce > 0) {
    s_crest_bounce--;
    keep = true;
  }
  if (s_hist_bounce > 0) {
    s_hist_bounce--;
    keep = true;
  }

  if (s_mode == OB_MODE_RESPONSE && (s_active_flags & OB_FLAG_HAS_TIMER) && ob_store_get_wakeup()->active) {
    keep = true;
  }

  if (s_canvas) layer_mark_dirty(s_canvas);
  if (keep) {
    s_anim_timer = app_timer_register(ANIM_MS, anim_cb, NULL);
  }
}

static void schedule_anim(void) {
  if (s_canvas) layer_mark_dirty(s_canvas);
  if (!s_anim_timer) {
    s_anim_timer = app_timer_register(ANIM_MS, anim_cb, NULL);
  }
}

static void draw_home_screen(GContext *ctx, int16_t y_off) {
  // Deep dark teal sanctuary
  graphics_context_set_fill_color(ctx, OB_COL_BG_TEAL);
  graphics_fill_rect(ctx, GRect(0, y_off, OB_SCR_W, OB_SCR_H), 0, GCornerNone);

  // Subtle top accent hairline
  graphics_context_set_fill_color(ctx, OB_COL_ACCENT);
  graphics_fill_rect(ctx, GRect(0, y_off, OB_SCR_W, 2), 0, GCornerNone);

  // Title flanked by mini diamonds
  int16_t title_y = (int16_t)(y_off + SAFE_TOP_Y + 4);
  graphics_context_set_text_color(ctx, OB_COL_INK);
  graphics_draw_text(ctx, "OBELISK", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                     GRect(SAFE_PAD_X, title_y, OB_SCR_W - SAFE_PAD_X * 2, 22),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
  ob_draw_diamond(ctx, (int16_t)(OB_SCR_W / 2 - 42), (int16_t)(title_y + 12), 3, 4, OB_COL_GLOW, OB_COL_STONE_BG, 1);
  ob_draw_diamond(ctx, (int16_t)(OB_SCR_W / 2 + 42), (int16_t)(title_y + 12), 3, 4, OB_COL_GLOW, OB_COL_STONE_BG, 1);

  // Active timer countdown chip if one is ticking
  const ObWakeupState *wk = ob_store_get_wakeup();
  if (wk->active && wk->is_timer) {
    char tbuf[20];
    format_remaining_timer(tbuf, sizeof(tbuf));
    if (tbuf[0]) {
      GRect chip = GRect(OB_SCR_W / 2 - 34, title_y + 22, 68, 17);
      ob_draw_chamfered_rect(ctx, chip, 3, OB_COL_STONE_BG, OB_COL_GLOW, 1);
      graphics_context_set_text_color(ctx, OB_COL_GLOW);
      graphics_draw_text(ctx, tbuf, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                         GRect(chip.origin.x, chip.origin.y - 1, chip.size.w, 16),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
    }
  }

  // Hero floating Obelisk diamond with blinking eye
  int16_t hero_cy = (int16_t)(y_off + (OB_SCR_H / 2) - ((OB_SCR_H <= 180) ? 4 : 6));
  int16_t hero_scale = (OB_SCR_H <= 180) ? 84 : ((OB_SCR_H >= 245) ? 112 : 100);
  ob_draw_obelisk_hero(ctx, OB_SCR_W / 2, hero_cy, hero_scale, s_anim_tick, false);

  // Bottom carved stone "Select · Speak" button pill
  int16_t pill_w = (int16_t)(OB_SCR_W - SAFE_PAD_X * 2 - PBL_IF_ROUND_ELSE(18, 12));
  int16_t pill_h = 28;
  int16_t pill_x = (int16_t)((OB_SCR_W - pill_w) / 2);
  int16_t pill_y = (int16_t)(y_off + OB_SCR_H - SAFE_BOT_Y - pill_h - 16);
  ob_draw_chamfered_rect(ctx, GRect(pill_x, pill_y, pill_w, pill_h), 5,
                         OB_COL_STONE_BG, OB_COL_ACCENT, 2);
  graphics_context_set_text_color(ctx, OB_COL_INK);
  graphics_draw_text(ctx, s_phone_ready ? "Select: Speak" : "Select: Ask",
                     fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                     GRect(pill_x + 4, pill_y + 2, pill_w - 8, 22),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

  // History indicator hint at bottom
  uint8_t hcount = ob_store_count();
  char hbuf[24];
  if (hcount > 0) {
    snprintf(hbuf, sizeof(hbuf), "v History (%u)", (unsigned)hcount);
  } else {
    snprintf(hbuf, sizeof(hbuf), "v History");
  }
  graphics_context_set_text_color(ctx, OB_COL_GLOW);
  graphics_draw_text(ctx, hbuf, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(SAFE_PAD_X, pill_y + pill_h + 1, OB_SCR_W - SAFE_PAD_X * 2, 16),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
}

static void draw_consulting_screen(GContext *ctx) {
  graphics_context_set_fill_color(ctx, OB_COL_BG_TEAL);
  graphics_fill_rect(ctx, GRect(0, 0, OB_SCR_W, OB_SCR_H), 0, GCornerNone);

  // Energetic Obelisk consulting animation
  int16_t hero_cy = (int16_t)((OB_SCR_H / 2) - ((OB_SCR_H <= 180) ? 20 : 26));
  int16_t hero_scale = (OB_SCR_H <= 180) ? 78 : ((OB_SCR_H >= 245) ? 105 : 94);
  ob_draw_obelisk_hero(ctx, OB_SCR_W / 2, hero_cy, hero_scale, s_anim_tick, true);

  // Carved stone status tablet beneath hero
  int16_t card_y = (int16_t)(OB_SCR_H - SAFE_BOT_Y - 68);
  GRect card = GRect(SAFE_PAD_X, card_y, OB_SCR_W - SAFE_PAD_X * 2, 62);
  ob_draw_stone_tablet(ctx, card, 100, s_anim_tick);

  static const char *k_label[4] = {
    "Consulting",
    "Consulting.",
    "Consulting..",
    "Consulting..."
  };
  graphics_context_set_text_color(ctx, OB_COL_GLOW);
  graphics_draw_text(ctx, k_label[(s_anim_tick / 8) & 3],
                     fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                     GRect(card.origin.x + 8, card.origin.y + 6, card.size.w - 16, 22),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

  graphics_context_set_text_color(ctx, OB_COL_MUTED);
  graphics_draw_text(ctx, s_active_prompt,
                     fonts_get_system_font(FONT_KEY_GOTHIC_14),
                     GRect(card.origin.x + 8, card.origin.y + 28, card.size.w - 16, 28),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
}

static void draw_response_screen(GContext *ctx) {
  graphics_context_set_fill_color(ctx, OB_COL_BG_TEAL);
  graphics_fill_rect(ctx, GRect(0, 0, OB_SCR_W, OB_SCR_H), 0, GCornerNone);

  // Persistent teal rail on right
  graphics_context_set_fill_color(ctx, OB_COL_ACCENT);
  graphics_fill_rect(ctx, GRect(OB_SCR_W - RAIL_W, 0, RAIL_W, OB_SCR_H), 0, GCornerNone);

  int16_t pad_x = SAFE_PAD_X;
  int16_t content_w = (int16_t)(OB_SCR_W - pad_x * 2 - RAIL_W);
  if (content_w < 96) content_w = (int16_t)(OB_SCR_W - 18);

  // Header push scroll: mini Obelisk crest + badge scrolls cleanly with text
  int16_t hdr_y = (int16_t)(SAFE_TOP_Y - s_resp_scroll_y);
  int16_t crest_h = 26;
  if (hdr_y + crest_h > 0) {
    ob_draw_mini_obelisk(ctx, (int16_t)(pad_x + 10), (int16_t)(hdr_y + 12), s_crest_bounce);
    graphics_context_set_text_color(ctx, OB_COL_GLOW);
    graphics_draw_text(ctx, s_active_is_error ? "OMEN LOST" : "INSCRIPTION",
                       fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(pad_x + 22, hdr_y + 3, content_w - 22, 18),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);
  }

  // Optional badge pill (live timer countdown if active!)
  char badge_txt[OB_MAX_BADGE_LEN + 16];
  badge_txt[0] = '\0';
  const ObWakeupState *wk = ob_store_get_wakeup();
  if ((s_active_flags & OB_FLAG_HAS_TIMER) && wk->active && wk->is_timer) {
    char tbuf[16];
    format_remaining_timer(tbuf, sizeof(tbuf));
    if (wk->label[0]) {
      snprintf(badge_txt, sizeof(badge_txt), "%s %s", tbuf, wk->label);
    } else {
      snprintf(badge_txt, sizeof(badge_txt), "Timer %s", tbuf);
    }
  } else if (s_active_badge[0]) {
    strncpy(badge_txt, s_active_badge, sizeof(badge_txt) - 1);
    badge_txt[sizeof(badge_txt) - 1] = '\0';
  }

  int16_t tablet_top = (int16_t)(hdr_y + crest_h + 2);
  int16_t footer_h = 18;
  int16_t visible_tablet_h = (int16_t)(OB_SCR_H - (SAFE_TOP_Y + crest_h + 2) - SAFE_BOT_Y - footer_h);
  if (visible_tablet_h < 72) visible_tablet_h = 72;

  int16_t reveal_e = ease_out_pct(s_resp_reveal_t);
  GRect tablet = GRect(pad_x, tablet_top, content_w, visible_tablet_h);
  // Keep slab visually anchored on screen when scrolling long inscriptions
  GRect visible_slab = GRect(pad_x, (int16_t)(SAFE_TOP_Y + crest_h + 2), content_w, visible_tablet_h);
  if (s_resp_scroll_y > 0) {
    visible_slab.origin.y = SAFE_TOP_Y;
    visible_slab.size.h = (int16_t)(OB_SCR_H - SAFE_TOP_Y - SAFE_BOT_Y - footer_h);
  }
  ob_draw_stone_tablet(ctx, visible_slab, reveal_e, s_anim_tick);

  if (reveal_e >= 35) {
    int16_t inner_x = (int16_t)(visible_slab.origin.x + 8);
    int16_t inner_w = (int16_t)(visible_slab.size.w - 16);
    int16_t text_y0 = (int16_t)(visible_slab.origin.y + 8 - s_resp_scroll_y);

    if (badge_txt[0]) {
      GColor bg = s_active_is_error ? OB_COL_ERR_BG : OB_COL_BADGE_BG;
      GColor fg = s_active_is_error ? OB_COL_ERR_FG : OB_COL_BADGE_FG;
      GRect br = GRect(inner_x, text_y0, inner_w, 19);
      if (br.origin.y + br.size.h > visible_slab.origin.y + 4) {
        ob_draw_chamfered_rect(ctx, br, 3, bg, OB_COL_GLOW, 1);
        graphics_context_set_text_color(ctx, fg);
        graphics_draw_text(ctx, badge_txt, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                           GRect(br.origin.x + 4, br.origin.y, br.size.w - 8, 17),
                           GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
      }
      text_y0 = (int16_t)(text_y0 + 23);
    }

    // Choose largest font that fits on one stone tablet screen (18 Bold -> 14 Bold)
    GFont font_lg = fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD);
    GFont font_sm = fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD);
    int16_t avail_h = (int16_t)(visible_slab.size.h - (badge_txt[0] ? 39 : 16));
    GSize sz_lg = graphics_text_layout_get_content_size(
        s_active_reply, font_lg, GRect(0, 0, inner_w, 512), GTextOverflowModeWordWrap, GTextAlignmentLeft);
    GFont use_font = (sz_lg.h <= avail_h) ? font_lg : font_sm;
    GSize sz_use = (use_font == font_lg) ? sz_lg : graphics_text_layout_get_content_size(
        s_active_reply, font_sm, GRect(0, 0, inner_w, 512), GTextOverflowModeWordWrap, GTextAlignmentLeft);

    int16_t total_text_h = (int16_t)(sz_use.h + (badge_txt[0] ? 39 : 18));
    s_resp_max_sy = (int16_t)(total_text_h - visible_slab.size.h);
    if (s_resp_max_sy < 0) s_resp_max_sy = 0;

    // Only draw text cleanly inside the tablet bounds
    graphics_context_set_text_color(ctx, OB_COL_INK);
    graphics_draw_text(ctx, s_active_reply, use_font,
                       GRect(inner_x, text_y0, inner_w, (int16_t)(sz_use.h + 8)),
                       GTextOverflowModeWordWrap, GTextAlignmentLeft, NULL);

    // Mask bottom edge behind footer & top edge behind teal bar (zero bleed!)
    graphics_context_set_fill_color(ctx, OB_COL_BG_TEAL);
    graphics_fill_rect(ctx, GRect(0, (int16_t)(OB_SCR_H - SAFE_BOT_Y - footer_h), OB_SCR_W - RAIL_W, footer_h + SAFE_BOT_Y), 0, GCornerNone);
    if (s_resp_scroll_y > 0) {
      graphics_fill_rect(ctx, GRect(0, 0, OB_SCR_W - RAIL_W, SAFE_TOP_Y), 0, GCornerNone);
    }
    // Re-stroke top/bottom stone frame border cleanly after masking
    ob_draw_chamfered_rect(ctx, visible_slab, 6, GColorClear, OB_COL_ACCENT, 2);

    // Scroll thumb on persistent teal right rail if scrollable
    if (s_resp_max_sy > 0) {
      int16_t thumb_h = 26;
      int16_t travel = (int16_t)(OB_SCR_H - thumb_h - 8);
      int16_t ty = (int16_t)(4 + ((int32_t)s_resp_scroll_y * travel) / s_resp_max_sy);
      graphics_context_set_fill_color(ctx, OB_COL_GLOW);
      graphics_fill_rect(ctx, GRect(OB_SCR_W - RAIL_W, ty, RAIL_W, thumb_h), 0, GCornerNone);
    }
  }

  (void)tablet;

  // Compact footer cue
  graphics_context_set_text_color(ctx, OB_COL_GLOW);
  graphics_draw_text(ctx, (s_resp_max_sy > 0) ? "SEL:Follow  ^v:Scroll" : "Select: Follow up",
                     fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(pad_x, (int16_t)(OB_SCR_H - SAFE_BOT_Y - footer_h + 1), content_w, 16),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
}

static void draw_history_screen(GContext *ctx, int16_t y_off) {
  graphics_context_set_fill_color(ctx, OB_COL_BG_TEAL);
  graphics_fill_rect(ctx, GRect(0, y_off, OB_SCR_W, OB_SCR_H), 0, GCornerNone);

  // Persistent teal right rail
  graphics_context_set_fill_color(ctx, OB_COL_ACCENT);
  graphics_fill_rect(ctx, GRect(OB_SCR_W - RAIL_W, y_off, RAIL_W, OB_SCR_H), 0, GCornerNone);

  // Top header bar
  graphics_context_set_fill_color(ctx, OB_COL_STONE_BG);
  graphics_fill_rect(ctx, GRect(0, y_off, OB_SCR_W, HIST_HDR_H), 0, GCornerNone);
  graphics_context_set_fill_color(ctx, OB_COL_ACCENT);
  graphics_fill_rect(ctx, GRect(0, (int16_t)(y_off + HIST_HDR_H - 2), OB_SCR_W, 2), 0, GCornerNone);
  graphics_context_set_text_color(ctx, OB_COL_GLOW);
  graphics_draw_text(ctx, "^ HISTORY", fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                     GRect(SAFE_PAD_X, (int16_t)(y_off + HIST_HDR_H - 26), OB_SCR_W - SAFE_PAD_X * 2, 22),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

  uint8_t count = ob_store_count();
  if (count == 0) {
    GRect empty = GRect(SAFE_PAD_X + 6, (int16_t)(y_off + OB_SCR_H / 2 - 30), OB_SCR_W - SAFE_PAD_X * 2 - 12, 68);
    ob_draw_stone_tablet(ctx, empty, 100, s_anim_tick);
    graphics_context_set_text_color(ctx, OB_COL_INK);
    graphics_draw_text(ctx, "No inscriptions yet.\nUP or BACK for Home.",
                       fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(empty.origin.x + 8, empty.origin.y + 16, empty.size.w - 16, 40),
                       GTextOverflowModeWordWrap, GTextAlignmentCenter, NULL);
    return;
  }

  int16_t list_top = (int16_t)(y_off + HIST_HDR_H + 4);
  int16_t card_w = (int16_t)(OB_SCR_W - SAFE_PAD_X - RAIL_W - 10);
  for (uint8_t i = 0; i < count; i++) {
    int16_t ry = (int16_t)(list_top + i * HIST_ROW_H - s_hist_scroll_y);
    if (ry + HIST_ROW_H < y_off + HIST_HDR_H || ry > y_off + OB_SCR_H) continue;
    const ObHistoryItem *it = ob_store_get(i);
    if (!it) continue;
    bool sel = (i == s_hist_sel);

    GRect card = GRect(SAFE_PAD_X, ry + 2, card_w, HIST_ROW_H - 4);
    ob_draw_chamfered_rect(ctx, card, 4,
                           sel ? OB_COL_STONE_BG : OB_COL_BG_TEAL,
                           sel ? OB_COL_GLOW : OB_COL_STONE_BEVEL,
                           sel ? 2 : 1);

    graphics_context_set_text_color(ctx, sel ? OB_COL_INK : OB_COL_MUTED);
    graphics_draw_text(ctx, it->prompt, fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(card.origin.x + 8, card.origin.y + 2, card.size.w - 16, 22),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

    graphics_context_set_text_color(ctx, sel ? OB_COL_GLOW : OB_COL_INK);
    graphics_draw_text(ctx, it->reply, fonts_get_system_font(FONT_KEY_GOTHIC_14),
                       GRect(card.origin.x + 8, card.origin.y + 23, card.size.w - 16, 18),
                       GTextOverflowModeTrailingEllipsis, GTextAlignmentLeft, NULL);

    if (sel) {
      int16_t r_sz = (int16_t)(5 + s_hist_bounce);
      ob_draw_diamond(ctx, (int16_t)(OB_SCR_W - RAIL_W - 2), (int16_t)(ry + HIST_ROW_H / 2),
                      r_sz, (int16_t)(r_sz + 2), OB_COL_GLOW, OB_COL_STONE_BG, 1);
    }
  }
}

static void draw_wakeup_alert(GContext *ctx) {
  bool flash = ((s_anim_tick / 10) & 1) == 0;
  graphics_context_set_fill_color(ctx, flash ? OB_COL_BG_TEAL : OB_COL_STONE_BG);
  graphics_fill_rect(ctx, GRect(0, 0, OB_SCR_W, OB_SCR_H), 0, GCornerNone);

  ob_draw_obelisk_hero(ctx, OB_SCR_W / 2, (int16_t)(OB_SCR_H / 2 - 22),
                       (OB_SCR_H <= 180) ? 76 : 92, s_anim_tick, true);

  GRect slab = GRect(SAFE_PAD_X, OB_SCR_H - SAFE_BOT_Y - 68, OB_SCR_W - SAFE_PAD_X * 2, 60);
  ob_draw_stone_tablet(ctx, slab, 100, s_anim_tick);
  graphics_context_set_text_color(ctx, OB_COL_GLOW);
  graphics_draw_text(ctx, s_alert_is_timer ? "TIMER DONE" : "ALARM",
                     fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                     GRect(slab.origin.x + 6, slab.origin.y + 4, slab.size.w - 12, 28),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
  graphics_context_set_text_color(ctx, OB_COL_INK);
  graphics_draw_text(ctx, s_alert_label[0] ? s_alert_label : "Press any button",
                     fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                     GRect(slab.origin.x + 6, slab.origin.y + 34, slab.size.w - 12, 18),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
}

static void canvas_update(Layer *layer, GContext *ctx) {
  (void)layer;
  if (s_mode == OB_MODE_WAKEUP_ALERT) {
    draw_wakeup_alert(ctx);
    return;
  }
  if (s_mode == OB_MODE_CONSULTING) {
    draw_consulting_screen(ctx);
    return;
  }
  if (s_mode == OB_MODE_RESPONSE) {
    draw_response_screen(ctx);
    return;
  }

  // Coupled vertical slide between Home (0%) and History (100%)
  int16_t e = ease_out_pct(s_hist_slide_pct);
  int16_t home_y = (int16_t)(-((int32_t)OB_SCR_H * e) / 100);
  int16_t hist_y = (int16_t)(home_y + OB_SCR_H);
  if (e < 100) draw_home_screen(ctx, home_y);
  if (e > 0) draw_history_screen(ctx, hist_y);
}

static void dismiss_wakeup_alert(void) {
  stop_alert_vibe();
  ob_store_clear_wakeup();
  s_mode = OB_MODE_HOME;
  schedule_anim();
}

static void select_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  if (s_mode == OB_MODE_WAKEUP_ALERT) {
    dismiss_wakeup_alert();
    return;
  }
  if (s_mode == OB_MODE_HOME) {
    start_dictation(false);
    return;
  }
  if (s_mode == OB_MODE_RESPONSE) {
    start_dictation(true);
    return;
  }
  if (s_mode == OB_MODE_HISTORY) {
    if (ob_store_count() > 0) {
      open_history_item((uint8_t)s_hist_sel);
    }
  }
}

static void up_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  if (s_mode == OB_MODE_WAKEUP_ALERT) {
    dismiss_wakeup_alert();
    return;
  }
  if (s_mode == OB_MODE_RESPONSE) {
    s_resp_target_sy = (int16_t)(s_resp_target_sy - 36);
    if (s_resp_target_sy < 0) s_resp_target_sy = 0;
    schedule_anim();
    return;
  }
  if (s_mode == OB_MODE_HISTORY) {
    if (s_hist_sel > 0) {
      s_hist_sel--;
      s_hist_bounce = 3;
      update_hist_scroll_target();
      schedule_anim();
    } else {
      s_mode = OB_MODE_HOME;
      s_hist_slide_target = 0;
      schedule_anim();
    }
  }
}

static void down_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  if (s_mode == OB_MODE_WAKEUP_ALERT) {
    dismiss_wakeup_alert();
    return;
  }
  if (s_mode == OB_MODE_HOME) {
    s_mode = OB_MODE_HISTORY;
    s_hist_sel = 0;
    s_hist_scroll_y = 0;
    s_hist_target_sy = 0;
    s_hist_slide_target = 100;
    schedule_anim();
    return;
  }
  if (s_mode == OB_MODE_RESPONSE) {
    s_resp_target_sy = (int16_t)(s_resp_target_sy + 36);
    if (s_resp_target_sy > s_resp_max_sy) s_resp_target_sy = s_resp_max_sy;
    schedule_anim();
    return;
  }
  if (s_mode == OB_MODE_HISTORY) {
    uint8_t count = ob_store_count();
    if (s_hist_sel + 1 < count) {
      s_hist_sel++;
      s_hist_bounce = 3;
      update_hist_scroll_target();
      schedule_anim();
    }
  }
}

static void back_click(ClickRecognizerRef r, void *ctx) {
  (void)r; (void)ctx;
  if (s_mode == OB_MODE_WAKEUP_ALERT) {
    dismiss_wakeup_alert();
    return;
  }
  if (s_mode == OB_MODE_HOME) {
    window_stack_pop(true);
    return;
  }
  if (s_mode == OB_MODE_HISTORY) {
    s_mode = OB_MODE_HOME;
    s_hist_slide_target = 0;
    schedule_anim();
    return;
  }
  s_mode = OB_MODE_HOME;
  s_hist_slide_pct = 0;
  s_hist_slide_target = 0;
  schedule_anim();
}

static void click_config(void *ctx) {
  (void)ctx;
  window_single_click_subscribe(BUTTON_ID_SELECT, select_click);
  window_single_repeating_click_subscribe(BUTTON_ID_UP, 140, up_click);
  window_single_repeating_click_subscribe(BUTTON_ID_DOWN, 140, down_click);
  window_single_click_subscribe(BUTTON_ID_BACK, back_click);
}

#if OB_HAS_TOUCH
static void touch_handler(const TouchEvent *ev, void *ctx) {
  (void)ctx;
  if (!ev) return;
  if (ev->type == TouchEvent_Touchdown) {
    s_touch_active = true;
    s_touch_dragged = false;
    s_touch_start_y = ev->y;
    s_touch_prev_y = ev->y;
  } else if (ev->type == TouchEvent_PositionUpdate && s_touch_active) {
    int16_t dy = (int16_t)(ev->y - s_touch_start_y);
    int16_t step_y = (int16_t)(ev->y - s_touch_prev_y);
    s_touch_prev_y = ev->y;
    if (dy > 8 || dy < -8) s_touch_dragged = true;
    if (s_mode == OB_MODE_RESPONSE && s_resp_max_sy > 0) {
      int16_t next = (int16_t)(s_resp_scroll_y - step_y);
      if (next < 0) next = 0;
      if (next > s_resp_max_sy) next = s_resp_max_sy;
      s_resp_scroll_y = next;
      s_resp_target_sy = next;
      if (s_canvas) layer_mark_dirty(s_canvas);
    } else if (s_mode == OB_MODE_HOME && dy < -28) {
      s_touch_active = false;
      s_mode = OB_MODE_HISTORY;
      s_hist_sel = 0;
      s_hist_slide_target = 100;
      schedule_anim();
    } else if (s_mode == OB_MODE_HISTORY && dy > 32 && s_hist_scroll_y <= 0) {
      s_touch_active = false;
      s_mode = OB_MODE_HOME;
      s_hist_slide_target = 0;
      schedule_anim();
    }
  } else if (ev->type == TouchEvent_Liftoff) {
    bool was_tap = s_touch_active && !s_touch_dragged;
    s_touch_active = false;
    s_touch_dragged = false;
    if (!was_tap) return;
    if (s_mode == OB_MODE_WAKEUP_ALERT) {
      dismiss_wakeup_alert();
    } else if (s_mode == OB_MODE_HOME) {
      start_dictation(false);
    } else if (s_mode == OB_MODE_RESPONSE) {
      start_dictation(true);
    }
  }
}
#endif

static void wakeup_handler(WakeupId id, int32_t cookie) {
  (void)id;
  const ObWakeupState *wk = ob_store_get_wakeup();
  s_alert_is_timer = (cookie == OB_WAKEUP_COOKIE_TIMER) || (wk->active && wk->is_timer);
  strncpy(s_alert_label, wk->label, sizeof(s_alert_label) - 1);
  s_alert_label[sizeof(s_alert_label) - 1] = '\0';
  s_mode = OB_MODE_WAKEUP_ALERT;
  vibes_double_pulse();
  stop_alert_vibe();
  s_alert_vibe_timer = app_timer_register(2000, alert_vibe_cb, NULL);
  schedule_anim();
}

static void win_load(Window *w) {
  Layer *root = window_get_root_layer(w);
  GRect bounds = layer_get_bounds(root);
  s_canvas = layer_create(bounds);
  layer_set_update_proc(s_canvas, canvas_update);
  layer_add_child(root, s_canvas);
  schedule_anim();
}

static void win_unload(Window *w) {
  (void)w;
  if (s_anim_timer) {
    app_timer_cancel(s_anim_timer);
    s_anim_timer = NULL;
  }
  stop_alert_vibe();
  if (s_canvas) {
    layer_destroy(s_canvas);
    s_canvas = NULL;
  }
}

static void init(void) {
  ob_store_init();
  ob_comm_init(on_phone_ready, on_phone_reply);
  wakeup_service_subscribe(wakeup_handler);

#ifdef PBL_MICROPHONE
  s_dictation = dictation_session_create(sizeof(s_voice_buf), on_dictation_result, NULL);
#endif

  s_win = window_create();
  window_set_background_color(s_win, OB_COL_BG_TEAL);
  window_set_click_config_provider(s_win, click_config);
  window_set_window_handlers(s_win, (WindowHandlers) {
    .load = win_load,
    .unload = win_unload,
  });
  window_stack_push(s_win, true);

#if OB_HAS_TOUCH
  touch_service_subscribe(touch_handler, NULL);
#endif

  if (launch_reason() == APP_LAUNCH_WAKEUP) {
    WakeupId id = 0;
    int32_t cookie = 0;
    if (wakeup_get_launch_event(&id, &cookie)) {
      wakeup_handler(id, cookie);
    }
  } else {
    ob_comm_send_init();
  }
}

static void deinit(void) {
#if OB_HAS_TOUCH
  touch_service_unsubscribe();
#endif
#ifdef PBL_MICROPHONE
  if (s_dictation) {
    dictation_session_destroy(s_dictation);
    s_dictation = NULL;
  }
#endif
  stop_alert_vibe();
  ob_comm_deinit();
  if (s_win) {
    window_destroy(s_win);
    s_win = NULL;
  }
}

int main(void) {
  init();
  app_event_loop();
  deinit();
}
