#include <pebble.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "protocol.h"

#define PERSIST_KEY_CACHE 1
#define CACHE_MAGIC       0x46565331UL // "FVS1"
#define HERO_ANIM_MS      520
#define SYNC_TICK_MS      220

typedef struct {
  uint32_t magic;
  int32_t remaining_kcal;
  uint16_t goal_kcal;
  uint16_t eaten_kcal;
  uint16_t burned_kcal;
  uint16_t updated_min_ago;
  uint8_t flags;
  char status_text[MAX_STATUS_LEN];
} FoodvisorCache;

static Window *s_window = NULL;
static Layer *s_canvas = NULL;

static int32_t s_remaining = 0;
static int32_t s_anim_from = 0;
static int32_t s_anim_display = 0;
static uint16_t s_goal = 0;
static uint16_t s_eaten = 0;
static uint16_t s_burned = 0;
static uint16_t s_updated_min_ago = UPDATED_NEVER;
static uint8_t s_flags = 0;
static char s_status_text[MAX_STATUS_LEN] = "Opening...";

static bool s_syncing = false;
static uint8_t s_sync_dot = 0;
static bool s_show_breakdown = false;
static int16_t s_anim_progress = 1000; // 0..1000
static Animation *s_hero_anim = NULL;
static AppTimer *s_sync_timer = NULL;

static uint32_t tuple_to_u32(const Tuple *t) {
  if (!t) return 0;
  switch (t->type) {
    case TUPLE_UINT:
      if (t->length == 1) return t->value->uint8;
      if (t->length == 2) return t->value->uint16;
      return t->value->uint32;
    case TUPLE_INT:
      if (t->length == 1) return (uint32_t)(int32_t)t->value->int8;
      if (t->length == 2) return (uint32_t)(int32_t)t->value->int16;
      return (uint32_t)t->value->int32;
    default:
      return 0;
  }
}

static int32_t tuple_to_i32(const Tuple *t) {
  if (!t) return 0;
  switch (t->type) {
    case TUPLE_INT:
      if (t->length == 1) return (int32_t)t->value->int8;
      if (t->length == 2) return (int32_t)t->value->int16;
      return t->value->int32;
    case TUPLE_UINT:
      if (t->length == 1) return (int32_t)t->value->uint8;
      if (t->length == 2) return (int32_t)t->value->uint16;
      return (int32_t)t->value->uint32;
    default:
      return 0;
  }
}

static int16_t ease_out_cubic(int16_t t) {
  if (t <= 0) return 0;
  if (t >= 1000) return 1000;
  int32_t inv = 1000 - t;
  int32_t inv3 = (inv * inv) / 1000;
  inv3 = (inv3 * inv) / 1000;
  return (int16_t)(1000 - inv3);
}

static void format_kcal(int32_t val, char *buf, size_t len) {
  bool neg = val < 0;
  int32_t abs_v = neg ? -val : val;
  if (abs_v >= 1000) {
    snprintf(buf, len, "%s%ld,%03ld",
             neg ? "-" : "",
             (long)(abs_v / 1000),
             (long)(abs_v % 1000));
  } else {
    snprintf(buf, len, "%s%ld", neg ? "-" : "", (long)abs_v);
  }
}

static void save_cache(void) {
  FoodvisorCache cache;
  memset(&cache, 0, sizeof(cache));
  cache.magic = CACHE_MAGIC;
  cache.remaining_kcal = s_remaining;
  cache.goal_kcal = s_goal;
  cache.eaten_kcal = s_eaten;
  cache.burned_kcal = s_burned;
  cache.updated_min_ago = s_updated_min_ago;
  cache.flags = s_flags;
  strncpy(cache.status_text, s_status_text, MAX_STATUS_LEN - 1);
  cache.status_text[MAX_STATUS_LEN - 1] = '\0';
  persist_write_data(PERSIST_KEY_CACHE, &cache, sizeof(cache));
}

static void load_cache(void) {
  if (!persist_exists(PERSIST_KEY_CACHE)) return;
  FoodvisorCache cache;
  if (persist_read_data(PERSIST_KEY_CACHE, &cache, sizeof(cache)) != (int)sizeof(cache)) return;
  if (cache.magic != CACHE_MAGIC) return;
  s_remaining = cache.remaining_kcal;
  s_anim_display = cache.remaining_kcal;
  s_anim_from = cache.remaining_kcal;
  s_goal = cache.goal_kcal;
  s_eaten = cache.eaten_kcal;
  s_burned = cache.burned_kcal;
  s_updated_min_ago = cache.updated_min_ago;
  s_flags = cache.flags;
  strncpy(s_status_text, cache.status_text, MAX_STATUS_LEN - 1);
  s_status_text[MAX_STATUS_LEN - 1] = '\0';
}

static void stop_sync_timer(void) {
  s_syncing = false;
  if (s_sync_timer) {
    app_timer_cancel(s_sync_timer);
    s_sync_timer = NULL;
  }
}

static void sync_tick_cb(void *ctx) {
  (void)ctx;
  s_sync_timer = NULL;
  if (!s_syncing) return;
  s_sync_dot = (uint8_t)((s_sync_dot + 1) % 3);
  if (s_canvas) layer_mark_dirty(s_canvas);
  s_sync_timer = app_timer_register(SYNC_TICK_MS, sync_tick_cb, NULL);
}

static void start_sync_pulse(void) {
  s_syncing = true;
  if (s_sync_timer) {
    app_timer_cancel(s_sync_timer);
  }
  s_sync_timer = app_timer_register(SYNC_TICK_MS, sync_tick_cb, NULL);
  if (s_canvas) layer_mark_dirty(s_canvas);
}

static void hero_anim_update(Animation *anim, const AnimationProgress progress) {
  (void)anim;
  int16_t raw = (int16_t)((progress * 1000) / ANIMATION_NORMALIZED_MAX);
  int16_t e = ease_out_cubic(raw);
  s_anim_progress = e;
  int32_t delta = s_remaining - s_anim_from;
  s_anim_display = s_anim_from + (int32_t)(((int32_t)delta * e) / 1000);
  if (s_canvas) layer_mark_dirty(s_canvas);
}

static void hero_anim_teardown(Animation *anim) {
  (void)anim;
  s_hero_anim = NULL;
  s_anim_progress = 1000;
  s_anim_display = s_remaining;
  if (s_canvas) layer_mark_dirty(s_canvas);
}

static const AnimationImplementation s_hero_anim_impl = {
  .update = hero_anim_update,
  .teardown = hero_anim_teardown,
};

static void start_hero_animation(int32_t from_val) {
  if (s_hero_anim) {
    animation_unschedule(s_hero_anim);
    s_hero_anim = NULL;
  }
  s_anim_from = from_val;
  s_anim_progress = 0;
  s_hero_anim = animation_create();
  if (!s_hero_anim) {
    s_anim_progress = 1000;
    s_anim_display = s_remaining;
    if (s_canvas) layer_mark_dirty(s_canvas);
    return;
  }
  animation_set_duration(s_hero_anim, HERO_ANIM_MS);
  animation_set_implementation(s_hero_anim, &s_hero_anim_impl);
  animation_schedule(s_hero_anim);
}

static void send_opcode(uint8_t opcode) {
  DictionaryIterator *iter = NULL;
  if (app_message_outbox_begin(&iter) != APP_MSG_OK || !iter) return;
  dict_write_uint8(iter, KEY_MSG_TYPE, opcode);
  if (app_message_outbox_send() == APP_MSG_OK) {
    start_sync_pulse();
  }
}

static GColor accent_color(void) {
  if (!(s_flags & FLAG_HAS_DATA)) {
    return PBL_IF_COLOR_ELSE(GColorMintGreen, GColorWhite);
  }
  if (s_remaining <= 0) {
    return PBL_IF_COLOR_ELSE(GColorFolly, GColorWhite);
  }
  if (s_remaining < 250) {
    return PBL_IF_COLOR_ELSE(GColorChromeYellow, GColorWhite);
  }
  return PBL_IF_COLOR_ELSE(GColorMalachite, GColorWhite);
}

static GColor track_color(void) {
  return PBL_IF_COLOR_ELSE(GColorDarkGreen, GColorDarkGray);
}

static void draw_leaf_badge(GContext *ctx, int16_t cx, int16_t cy, GColor color) {
  graphics_context_set_fill_color(ctx, color);
  graphics_fill_circle(ctx, GPoint(cx, cy), 4);
  graphics_context_set_fill_color(ctx, GColorBlack);
  graphics_fill_circle(ctx, GPoint(cx + 2, cy - 2), 2);
  graphics_context_set_stroke_color(ctx, color);
  graphics_context_set_stroke_width(ctx, 2);
  graphics_draw_line(ctx, GPoint(cx, cy - 4), GPoint(cx + 3, cy - 8));
}

static void canvas_update_proc(Layer *layer, GContext *ctx) {
  GRect bounds = layer_get_bounds(layer);
  int16_t w = bounds.size.w;
  int16_t h = bounds.size.h;
  int16_t cx = (int16_t)(w / 2);
  int16_t cy = (int16_t)(h / 2);

  // Deep forest-obsidian backdrop on color watches, pure black on B&W
  GColor bg = PBL_IF_COLOR_ELSE(GColorOxfordBlue, GColorBlack);
  graphics_context_set_fill_color(ctx, bg);
  graphics_fill_rect(ctx, bounds, 0, GCornerNone);

  GColor accent = accent_color();
  GColor muted = GColorLightGray;
  bool has_data = (s_flags & FLAG_HAS_DATA) != 0;

  // Radial ring geometry scaled for Basalt/Chalk/Diorite/Emery/Flint/Gabbro
  int16_t min_dim = (w < h) ? w : h;
  int16_t ring_dia = (int16_t)(min_dim - PBL_IF_ROUND_ELSE(18, 22));
  int16_t ring_thick = (min_dim >= 200) ? 10 : 8;
  GRect ring_rect = GRect(cx - ring_dia / 2, cy - ring_dia / 2, ring_dia, ring_dia);

  // Background track
  graphics_context_set_fill_color(ctx, track_color());
  graphics_fill_radial(ctx, ring_rect, GOvalScaleModeFitCircle, ring_thick,
                       DEG_TO_TRIGANGLE(0), DEG_TO_TRIGANGLE(360));

  // Progress sweep (fraction remaining vs goal, or cute full ring if goal unknown)
  int32_t target_deg = 0;
  if (has_data) {
    if (s_remaining <= 0) {
      target_deg = 360;
    } else if (s_goal > 0) {
      int32_t denom = (int32_t)s_goal + (int32_t)s_burned;
      if (denom < 1) denom = 1;
      int32_t frac = (s_remaining * 360) / denom;
      if (frac < 14) frac = 14;
      if (frac > 360) frac = 360;
      target_deg = frac;
    } else {
      target_deg = 270;
    }
  } else {
    target_deg = 90;
  }

  int32_t draw_deg = (target_deg * s_anim_progress) / 1000;
  if (draw_deg > 0) {
    graphics_context_set_fill_color(ctx, accent);
    graphics_fill_radial(ctx, ring_rect, GOvalScaleModeFitCircle, ring_thick,
                         DEG_TO_TRIGANGLE(0), DEG_TO_TRIGANGLE(draw_deg));
  }

  // Cute leaf/apple emblem above header
  draw_leaf_badge(ctx, cx, (int16_t)(cy - ring_dia / 2 + 22), accent);

  // Top label ("REMAINING" / "OVER BUDGET" / "FOODVISOR")
  const char *header_str = "FOODVISOR";
  if (has_data) {
    header_str = (s_remaining <= 0) ? "OVER BUDGET" : "REMAINING";
  }
  GFont hdr_font = fonts_get_system_font(
      (min_dim >= 200) ? FONT_KEY_GOTHIC_14_BOLD : FONT_KEY_GOTHIC_14);
  graphics_context_set_text_color(ctx, (has_data && s_remaining <= 0) ? accent : muted);
  graphics_draw_text(ctx, header_str, hdr_font,
                     GRect(0, cy - ring_dia / 2 + 30, w, 18),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

  // Hero remaining calorie number
  char num_buf[24];
  if (has_data) {
    format_kcal(s_anim_display, num_buf, sizeof(num_buf));
  } else {
    snprintf(num_buf, sizeof(num_buf), "--");
  }
  GFont hero_font = fonts_get_system_font(
      (min_dim >= 200) ? FONT_KEY_LECO_38_BOLD_NUMBERS : FONT_KEY_LECO_32_BOLD_NUMBERS);
  int16_t hero_h = (min_dim >= 200) ? 44 : 38;
  graphics_context_set_text_color(ctx, GColorWhite);
  graphics_draw_text(ctx, num_buf, hero_font,
                     GRect(8, cy - hero_h / 2 - 4, w - 16, hero_h),
                     GTextOverflowModeFill, GTextAlignmentCenter, NULL);

  // "kcal" subtitle
  GFont unit_font = fonts_get_system_font(
      (min_dim >= 200) ? FONT_KEY_GOTHIC_18_BOLD : FONT_KEY_GOTHIC_14_BOLD);
  graphics_context_set_text_color(ctx, accent);
  graphics_draw_text(ctx, "kcal", unit_font,
                     GRect(0, cy + hero_h / 2 - 10, w, 22),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

  // Bottom footer line (toggles on Up/Down between freshness and meal breakdown)
  char foot_buf[48];
  if (s_syncing) {
    const char *dots = (s_sync_dot == 0) ? "." : (s_sync_dot == 1 ? ".." : "...");
    snprintf(foot_buf, sizeof(foot_buf), "Syncing%s", dots);
  } else if (!has_data) {
    snprintf(foot_buf, sizeof(foot_buf), "Open RxDev Core");
  } else if (s_show_breakdown && (s_goal > 0 || s_eaten > 0)) {
    if (s_goal > 0) {
      snprintf(foot_buf, sizeof(foot_buf), "In %u · Goal %u", s_eaten, s_goal);
    } else {
      snprintf(foot_buf, sizeof(foot_buf), "Eaten %u kcal", s_eaten);
    }
  } else if (s_updated_min_ago == UPDATED_NEVER) {
    snprintf(foot_buf, sizeof(foot_buf), "%s", s_status_text);
  } else if (s_updated_min_ago == 0) {
    snprintf(foot_buf, sizeof(foot_buf), "%s · Now", s_status_text);
  } else if (s_updated_min_ago < 60) {
    snprintf(foot_buf, sizeof(foot_buf), "%s · %um ago", s_status_text, s_updated_min_ago);
  } else {
    snprintf(foot_buf, sizeof(foot_buf), "%s · %uh ago", s_status_text, s_updated_min_ago / 60);
  }

  GFont foot_font = fonts_get_system_font(FONT_KEY_GOTHIC_14);
  graphics_context_set_text_color(ctx, muted);
  graphics_draw_text(ctx, foot_buf, foot_font,
                     GRect(10, cy + ring_dia / 2 - 42, w - 20, 20),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
}

static void select_click_handler(ClickRecognizerRef recognizer, void *context) {
  (void)recognizer;
  (void)context;
  vibes_short_pulse();
  send_opcode(MSG_W2P_REFRESH);
}

static void toggle_footer_handler(ClickRecognizerRef recognizer, void *context) {
  (void)recognizer;
  (void)context;
  s_show_breakdown = !s_show_breakdown;
  if (s_canvas) layer_mark_dirty(s_canvas);
}

static void click_config_provider(void *context) {
  (void)context;
  window_single_click_subscribe(BUTTON_ID_SELECT, select_click_handler);
  window_single_click_subscribe(BUTTON_ID_UP, toggle_footer_handler);
  window_single_click_subscribe(BUTTON_ID_DOWN, toggle_footer_handler);
}

static void inbox_received_cb(DictionaryIterator *iter, void *ctx) {
  (void)ctx;
  Tuple *type_t = dict_find(iter, KEY_MSG_TYPE);
  if (!type_t || (uint8_t)tuple_to_u32(type_t) != MSG_P2W_CALORIES) return;

  stop_sync_timer();
  int32_t prev_display = s_anim_display;

  Tuple *rem_t = dict_find(iter, KEY_REMAINING_KCAL);
  Tuple *goal_t = dict_find(iter, KEY_GOAL_KCAL);
  Tuple *eaten_t = dict_find(iter, KEY_EATEN_KCAL);
  Tuple *burned_t = dict_find(iter, KEY_BURNED_KCAL);
  Tuple *min_t = dict_find(iter, KEY_UPDATED_MIN_AGO);
  Tuple *flags_t = dict_find(iter, KEY_STATUS_FLAGS);
  Tuple *text_t = dict_find(iter, KEY_STATUS_TEXT);

  if (rem_t) s_remaining = tuple_to_i32(rem_t);
  if (goal_t) s_goal = (uint16_t)tuple_to_u32(goal_t);
  if (eaten_t) s_eaten = (uint16_t)tuple_to_u32(eaten_t);
  if (burned_t) s_burned = (uint16_t)tuple_to_u32(burned_t);
  if (min_t) s_updated_min_ago = (uint16_t)tuple_to_u32(min_t);
  if (flags_t) s_flags = (uint8_t)tuple_to_u32(flags_t);
  if (text_t && text_t->type == TUPLE_CSTRING) {
    strncpy(s_status_text, text_t->value->cstring, MAX_STATUS_LEN - 1);
    s_status_text[MAX_STATUS_LEN - 1] = '\0';
  }

  save_cache();
  start_hero_animation(prev_display);
}

static void outbox_failed_cb(DictionaryIterator *iter, AppMessageResult reason, void *ctx) {
  (void)iter;
  (void)reason;
  (void)ctx;
  stop_sync_timer();
  if (s_canvas) layer_mark_dirty(s_canvas);
}

static void window_load(Window *window) {
  Layer *root = window_get_root_layer(window);
  GRect bounds = layer_get_bounds(root);
  s_canvas = layer_create(bounds);
  layer_set_update_proc(s_canvas, canvas_update_proc);
  layer_add_child(root, s_canvas);
  start_hero_animation(0);
}

static void window_unload(Window *window) {
  (void)window;
  stop_sync_timer();
  if (s_hero_anim) {
    animation_unschedule(s_hero_anim);
    s_hero_anim = NULL;
  }
  if (s_canvas) {
    layer_destroy(s_canvas);
    s_canvas = NULL;
  }
}

static void init(void) {
  load_cache();
  app_message_register_inbox_received(inbox_received_cb);
  app_message_register_outbox_failed(outbox_failed_cb);
  app_message_open(APPMESSAGE_INBOX_SIZE, APPMESSAGE_OUTBOX_SIZE);

  s_window = window_create();
  window_set_background_color(s_window, PBL_IF_COLOR_ELSE(GColorOxfordBlue, GColorBlack));
  window_set_click_config_provider(s_window, click_config_provider);
  window_set_window_handlers(s_window, (WindowHandlers) {
    .load = window_load,
    .unload = window_unload,
  });
  window_stack_push(s_window, true);
  send_opcode(MSG_W2P_INIT);
}

static void deinit(void) {
  stop_sync_timer();
  if (s_window) {
    window_destroy(s_window);
    s_window = NULL;
  }
}

int main(void) {
  init();
  app_event_loop();
  deinit();
}
