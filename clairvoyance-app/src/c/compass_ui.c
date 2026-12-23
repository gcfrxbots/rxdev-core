#include "compass_ui.h"
#include "poi_store.h"
#include "protocol.h"
#include <stdio.h>
#include <string.h>

#define EMERY_W            200
#define EMERY_H            228
#define CENTER_X           100
#define COMPASS_Y          114
#define ATLAS_CELL_SZ      32
#define ANIM_STEP_MS       33
#define FOV_HALF_DEG_TENTH 450  // +/- 45 deg visible span (90 deg FOV, matching Android)
#define FOCUS_THRESH_TENTH 90   // +/- 9 deg (+/- 20 px) considered "centered"
#define EDGE_FADE_PX       32
#define EDGE_MARGIN_X      4

static Layer *s_layer = NULL;
static GBitmap *s_atlas = NULL;
static GBitmap *s_quest_bmp = NULL;
static GBitmap *s_quest_small_bmp = NULL;
static ClairvoyanceDestConfirmCb s_dest_cb = NULL;
static ClairvoyanceDestCancelCb s_cancel_cb = NULL;

static int32_t s_sensor_heading_tenth = 0;
static int32_t s_manual_offset_tenth = 0;
static int32_t s_target_heading_tenth = 0;
static int32_t s_mid_heading_tenth = 0;
static int32_t s_display_heading_tenth = 0;
static bool s_touch_panning = false;
static uint16_t s_recenter_ticks = 0;
static uint16_t s_target_range_m = 500;
static uint16_t s_display_range_m = 500;
static uint8_t s_zoom_anim_step = 0;
static int8_t s_zoom_dir = 0;
static uint16_t s_range_badge_ticks = 0;
static int16_t s_focused_poi_idx = -1;
static bool s_hold_active = false;
static bool s_hold_completed = false;
static bool s_hold_is_cancel = false;
static uint8_t s_hold_poi_idx = 0;
static uint16_t s_hold_elapsed_ms = 0;
static uint16_t s_dest_toast_ticks = 0;
static bool s_dest_toast_canceled = false;
static uint16_t s_dest_cooldown_ticks = 0;
static char s_custom_toast[28] = "";
static uint16_t s_custom_toast_ticks = 0;
static bool s_needs_calib_hint = false;
static uint16_t s_pause_rem_ms = 0;
static int16_t s_speed_pct = 100;
static uint8_t s_last_vis_count = 0;
static AppTimer *s_anim_timer = NULL;

#define DEST_HOLD_TOTAL_MS   2000
#define RECENTER_IDLE_TICKS  61   // ~2.0 seconds after last touch before gliding back to live heading

typedef struct {
  uint8_t idx;
  int16_t base_size;
  uint8_t opacity_pct;
  int32_t bearing_tenth;
  uint8_t rank;
  uint8_t icon_id;
  bool is_dest;
  bool is_parking;
  bool is_home;
} CirclePoi;

typedef struct {
  uint8_t idx;
  int16_t x;
  int16_t y;
  int16_t size;
  uint8_t opacity_pct;
  int32_t abs_delta;
  uint8_t icon_id;
  bool is_dest;
  bool is_parking;
  bool is_home;
  bool is_pinned;
} VisiblePoi;

// Static buffers keep 64-POI layout safely off Pebble's ~8 KB stack
static CirclePoi s_circle[MAX_POIS];
static CirclePoi s_admitted[MAX_POIS];
static VisiblePoi s_placed[MAX_POIS];

// Cached full-360 admitted POI set (recomputed only when POI batch/range/mode changes)
static uint8_t s_admit_count = 0;
static uint32_t s_admit_poi_gen = 0;
static uint16_t s_admit_range_m = 0;
static bool s_admit_band_mode = false;

static int32_t wrap_tenth(int32_t deg_tenth) {
  int32_t m = deg_tenth % 3600;
  return (m < 0) ? (m + 3600) : m;
}

static int32_t shortest_arc_tenth(int32_t target, int32_t current) {
  int32_t diff = wrap_tenth(target) - wrap_tenth(current);
  if (diff > 1800) diff -= 3600;
  if (diff < -1800) diff += 3600;
  return diff;
}

static void anim_timer_cb(void *ctx) {
  (void)ctx;
  s_anim_timer = NULL;
  bool keep_going = false;

  // Smooth 1s tap-to-pause slowdown/speedup ramp (100% -> 0% -> 100%)
  if (s_pause_rem_ms > 0) {
    if (s_pause_rem_ms > ANIM_STEP_MS) {
      s_pause_rem_ms = (uint16_t)(s_pause_rem_ms - ANIM_STEP_MS);
    } else {
      s_pause_rem_ms = 0;
    }
    if (s_speed_pct > 0) {
      s_speed_pct = (int16_t)(s_speed_pct - 13);
      if (s_speed_pct < 0) s_speed_pct = 0;
    }
    keep_going = true;
  } else if (s_speed_pct < 100) {
    s_speed_pct = (int16_t)(s_speed_pct + 13);
    if (s_speed_pct > 100) s_speed_pct = 100;
    keep_going = true;
  }

  // Deepened two-stage circular EMA glide scaled smoothly by s_speed_pct
  if (s_speed_pct > 0) {
    int32_t d1 = shortest_arc_tenth(s_target_heading_tenth, s_mid_heading_tenth);
    int32_t d2 = shortest_arc_tenth(s_mid_heading_tenth, s_display_heading_tenth);
    if (d1 >= -3 && d1 <= 3 && d2 >= -3 && d2 <= 3) {
      s_mid_heading_tenth = s_target_heading_tenth;
      s_display_heading_tenth = s_target_heading_tenth;
    } else {
      int32_t s1 = (d1 * 7 * s_speed_pct) / 5000;
      if (s1 == 0 && d1 != 0 && s_speed_pct >= 30) s1 = (d1 > 0) ? 1 : -1;
      s_mid_heading_tenth = wrap_tenth(s_mid_heading_tenth + s1);

      int32_t d2_next = shortest_arc_tenth(s_mid_heading_tenth, s_display_heading_tenth);
      int32_t s2 = (d2_next * 7 * s_speed_pct) / 5000;
      if (s2 == 0 && d2_next != 0 && s_speed_pct >= 30) s2 = (d2_next > 0) ? 1 : -1;
      s_display_heading_tenth = wrap_tenth(s_display_heading_tenth + s2);
      keep_going = true;
    }
  }

  int32_t rdiff = (int32_t)s_target_range_m - (int32_t)s_display_range_m;
  if (rdiff >= -10 && rdiff <= 10) {
    s_display_range_m = s_target_range_m;
  } else {
    int32_t rstep = (rdiff * 3) / 10;
    if (rstep == 0) rstep = (rdiff > 0) ? 1 : -1;
    s_display_range_m = (uint16_t)((int32_t)s_display_range_m + rstep);
    keep_going = true;
  }

  if (s_zoom_anim_step > 0) {
    s_zoom_anim_step--;
    keep_going = true;
  }
  if (s_range_badge_ticks > 0) {
    s_range_badge_ticks--;
    if (s_range_badge_ticks > 0) {
      keep_going = true;
    }
  }
  if (s_dest_toast_ticks > 0) {
    s_dest_toast_ticks--;
    if (s_dest_toast_ticks > 0) {
      keep_going = true;
    }
  }
  if (s_custom_toast_ticks > 0) {
    s_custom_toast_ticks--;
    if (s_custom_toast_ticks > 0) {
      keep_going = true;
    }
  }
  if (s_dest_cooldown_ticks > 0) {
    s_dest_cooldown_ticks--;
    if (s_dest_cooldown_ticks > 0) {
      keep_going = true;
    }
  }
  if (s_manual_offset_tenth != 0 && !s_touch_panning && !s_hold_active) {
    if (s_recenter_ticks > 0) {
      s_recenter_ticks--;
      if (s_recenter_ticks == 0) {
        s_manual_offset_tenth = 0;
        s_target_heading_tenth = s_sensor_heading_tenth;
      }
      keep_going = true;
    }
  }
  if (s_hold_active) {
    s_hold_elapsed_ms += ANIM_STEP_MS;
    if (s_hold_elapsed_ms >= DEST_HOLD_TOTAL_MS) {
      s_hold_elapsed_ms = DEST_HOLD_TOTAL_MS;
      s_hold_active = false;
      s_hold_completed = true;
      s_dest_cooldown_ticks = 35;
      s_dest_toast_ticks = 45;
      s_dest_toast_canceled = s_hold_is_cancel;
      vibes_double_pulse();
      if (s_hold_is_cancel) {
        if (s_cancel_cb) s_cancel_cb();
      } else if (s_dest_cb) {
        s_dest_cb(s_hold_poi_idx);
      }
    }
    keep_going = true;
  }

  if (keep_going) {
    s_anim_timer = app_timer_register(ANIM_STEP_MS, anim_timer_cb, NULL);
  }
  if (s_layer) layer_mark_dirty(s_layer);
}

void compass_ui_init(Layer *view_layer) {
  s_layer = view_layer;
  s_manual_offset_tenth = 0;
  s_touch_panning = false;
  s_recenter_ticks = 0;
  s_focused_poi_idx = -1;
  s_hold_active = false;
  s_hold_completed = false;
  s_hold_is_cancel = false;
  s_dest_cooldown_ticks = 0;
  s_custom_toast[0] = '\0';
  s_custom_toast_ticks = 0;
  uint16_t init_range = poi_store_get()->range_m;
  if (init_range < 150) init_range = 500;
  s_target_range_m = init_range;
  s_display_range_m = init_range;
  if (!s_atlas) {
    s_atlas = gbitmap_create_with_resource(RESOURCE_ID_IMAGE_POI_ATLAS);
  }
  if (!s_quest_bmp) {
    s_quest_bmp = gbitmap_create_with_resource(RESOURCE_ID_IMAGE_QUEST_MARKER);
  }
  if (!s_quest_small_bmp) {
    s_quest_small_bmp = gbitmap_create_with_resource(RESOURCE_ID_IMAGE_QUEST_MARKER_SMALL);
  }
}

void compass_ui_deinit(void) {
  if (s_anim_timer) {
    app_timer_cancel(s_anim_timer);
    s_anim_timer = NULL;
  }
  if (s_atlas) {
    gbitmap_destroy(s_atlas);
    s_atlas = NULL;
  }
  if (s_quest_bmp) {
    gbitmap_destroy(s_quest_bmp);
    s_quest_bmp = NULL;
  }
  if (s_quest_small_bmp) {
    gbitmap_destroy(s_quest_small_bmp);
    s_quest_small_bmp = NULL;
  }
  s_dest_cb = NULL;
  s_cancel_cb = NULL;
  s_layer = NULL;
}

void compass_ui_set_heading(int32_t target_heading_tenth, bool needs_calib_hint) {
  s_needs_calib_hint = needs_calib_hint;
  int32_t wrapped = wrap_tenth(target_heading_tenth);
  int32_t jitter = shortest_arc_tenth(wrapped, s_sensor_heading_tenth);
  if (jitter > -30 && jitter < 30) {
    // 3.0 deg stationary deadband blends gently to silence hand jitter
    s_sensor_heading_tenth = wrap_tenth(s_sensor_heading_tenth + (jitter / 6));
  } else {
    s_sensor_heading_tenth = wrapped;
  }
  s_target_heading_tenth = wrap_tenth(s_sensor_heading_tenth + s_manual_offset_tenth);

  int16_t d1 = (int16_t)shortest_arc_tenth(s_target_heading_tenth, s_mid_heading_tenth);
  int16_t d2 = (int16_t)shortest_arc_tenth(s_mid_heading_tenth, s_display_heading_tenth);
  if (d1 >= -3 && d1 <= 3 && d2 >= -3 && d2 <= 3 &&
      s_display_range_m == s_target_range_m &&
      s_zoom_anim_step == 0 && s_range_badge_ticks == 0 &&
      !s_hold_active && s_dest_toast_ticks == 0 &&
      s_custom_toast_ticks == 0 && s_dest_cooldown_ticks == 0 &&
      s_recenter_ticks == 0) {
    s_mid_heading_tenth = s_target_heading_tenth;
    s_display_heading_tenth = s_target_heading_tenth;
    if (s_layer) layer_mark_dirty(s_layer);
  } else if (!s_anim_timer) {
    s_anim_timer = app_timer_register(ANIM_STEP_MS, anim_timer_cb, NULL);
  }
}

void compass_ui_touch_pan_begin(void) {
  s_touch_panning = true;
  s_recenter_ticks = RECENTER_IDLE_TICKS;
  if (!s_anim_timer) {
    s_anim_timer = app_timer_register(ANIM_STEP_MS, anim_timer_cb, NULL);
  }
}

void compass_ui_touch_pan_by(int16_t dx_px) {
  if (dx_px == 0) return;
  // 200px / 90 deg -> 9/2 tenth-deg per px; negative dx (drag left) rotates heading clockwise (+)
  int32_t delta_tenth = -((int32_t)dx_px * 9) / 2;
  if (delta_tenth == 0) {
    delta_tenth = (dx_px < 0) ? 3 : -3;
  }
  s_manual_offset_tenth = wrap_tenth(s_manual_offset_tenth + delta_tenth);
  s_target_heading_tenth = wrap_tenth(s_sensor_heading_tenth + s_manual_offset_tenth);
  s_mid_heading_tenth = s_target_heading_tenth;
  s_display_heading_tenth = s_target_heading_tenth;
  s_recenter_ticks = RECENTER_IDLE_TICKS;
  if (!s_anim_timer) {
    s_anim_timer = app_timer_register(ANIM_STEP_MS, anim_timer_cb, NULL);
  }
  if (s_layer) layer_mark_dirty(s_layer);
}

void compass_ui_touch_pan_end(void) {
  s_touch_panning = false;
  if (s_manual_offset_tenth != 0) {
    s_recenter_ticks = RECENTER_IDLE_TICKS;
    if (!s_anim_timer) {
      s_anim_timer = app_timer_register(ANIM_STEP_MS, anim_timer_cb, NULL);
    }
  }
}

bool compass_ui_has_manual_offset(void) {
  return s_manual_offset_tenth != 0;
}

void compass_ui_reset_manual_offset(void) {
  s_touch_panning = false;
  if (s_manual_offset_tenth == 0 && s_recenter_ticks == 0) return;
  s_manual_offset_tenth = 0;
  s_recenter_ticks = 0;
  s_target_heading_tenth = s_sensor_heading_tenth;
  if (!s_anim_timer) {
    s_anim_timer = app_timer_register(ANIM_STEP_MS, anim_timer_cb, NULL);
  }
  if (s_layer) layer_mark_dirty(s_layer);
}

void compass_ui_sync_range(uint16_t range_m) {
  if (range_m < 50) return;
  s_target_range_m = range_m;
  if (s_display_range_m != s_target_range_m && !s_anim_timer) {
    s_anim_timer = app_timer_register(ANIM_STEP_MS, anim_timer_cb, NULL);
  }
}

void compass_ui_animate_range(uint16_t new_range_m, int8_t zoom_dir) {
  if (new_range_m < 50) return;
  s_target_range_m = new_range_m;
  s_zoom_dir = (zoom_dir >= 0) ? 1 : -1;
  s_zoom_anim_step = 12;
  s_range_badge_ticks = 45;
  if (!s_anim_timer) {
    s_anim_timer = app_timer_register(ANIM_STEP_MS, anim_timer_cb, NULL);
  }
  if (s_layer) layer_mark_dirty(s_layer);
}

uint16_t compass_ui_get_target_range(void) {
  return s_target_range_m;
}

void compass_ui_set_dest_callbacks(ClairvoyanceDestConfirmCb confirm_cb,
                                   ClairvoyanceDestCancelCb cancel_cb) {
  s_dest_cb = confirm_cb;
  s_cancel_cb = cancel_cb;
}

int16_t compass_ui_get_focused_poi_index(void) {
  return s_focused_poi_idx;
}

void compass_ui_start_dest_hold(uint8_t poi_idx, bool is_cancel) {
  if (s_dest_cooldown_ticks > 0) {
    return;
  }
  s_hold_active = true;
  s_hold_completed = false;
  s_hold_is_cancel = is_cancel;
  s_hold_poi_idx = poi_idx;
  s_hold_elapsed_ms = 0;
  if (!s_anim_timer) {
    s_anim_timer = app_timer_register(ANIM_STEP_MS, anim_timer_cb, NULL);
  }
  if (s_layer) layer_mark_dirty(s_layer);
}

bool compass_ui_cancel_dest_hold(void) {
  bool was_completed = s_hold_completed;
  s_hold_active = false;
  s_hold_completed = false;
  s_hold_is_cancel = false;
  s_hold_elapsed_ms = 0;
  if (s_layer) layer_mark_dirty(s_layer);
  return was_completed;
}

void compass_ui_show_toast(const char *msg) {
  if (!msg || msg[0] == '\0') return;
  strncpy(s_custom_toast, msg, sizeof(s_custom_toast) - 1);
  s_custom_toast[sizeof(s_custom_toast) - 1] = '\0';
  s_custom_toast_ticks = 45;
  if (!s_anim_timer) {
    s_anim_timer = app_timer_register(ANIM_STEP_MS, anim_timer_cb, NULL);
  }
  if (s_layer) layer_mark_dirty(s_layer);
}

static uint8_t atlas_sample_argb8(const uint8_t *src, uint16_t stride,
                                  GBitmapFormat fmt, const GColor *pal,
                                  int16_t sx, int16_t sy) {
  if (fmt == GBitmapFormat8Bit) {
    return src[sy * stride + sx];
  }
  if (!pal) return 0;
  if (fmt == GBitmapFormat4BitPalette) {
    uint8_t byte_val = src[sy * stride + (sx >> 1)];
    uint8_t idx = (sx & 1) ? (byte_val & 0x0F) : (byte_val >> 4);
    return pal[idx].argb;
  }
  if (fmt == GBitmapFormat2BitPalette) {
    uint8_t byte_val = src[sy * stride + (sx >> 2)];
    uint8_t shift = (uint8_t)((3 - (sx & 3)) * 2);
    return pal[(byte_val >> shift) & 0x03].argb;
  }
  if (fmt == GBitmapFormat1BitPalette) {
    uint8_t byte_val = src[sy * stride + (sx >> 3)];
    uint8_t shift = (uint8_t)(7 - (sx & 7));
    return pal[(byte_val >> shift) & 0x01].argb;
  }
  return 0;
}

static void blit_icon_scaled(uint8_t *fb_data, uint16_t fb_stride,
                             uint8_t icon_id, int16_t cx, int16_t cy,
                             int16_t draw_size, uint8_t opacity_pct,
                             int16_t clip_y0, int16_t clip_y1) {
  static const uint8_t k_bayer4[16] = {
     0,  8,  2, 10,
    12,  4, 14,  6,
     3, 11,  1,  9,
    15,  7, 13,  5,
  };
  if (!s_atlas || draw_size <= 0 || opacity_pct < 6) return;
  if (opacity_pct > 100) opacity_pct = 100;

  const uint8_t *src_data = gbitmap_get_data(s_atlas);
  uint16_t src_stride = gbitmap_get_bytes_per_row(s_atlas);
  GBitmapFormat fmt = gbitmap_get_format(s_atlas);
  const GColor *pal = gbitmap_get_palette(s_atlas);
  if (!src_data) return;

  int16_t cell_x0 = (int16_t)((icon_id & 7) * ATLAS_CELL_SZ);
  int16_t cell_y0 = (int16_t)((icon_id >> 3) * ATLAS_CELL_SZ);

  int16_t dst_x0 = cx - (draw_size / 2);
  int16_t dst_y0 = cy - (draw_size / 2);
  bool full_opaque = (opacity_pct >= 98);
  uint16_t a64 = (uint16_t)((opacity_pct * 64) / 100);
  uint16_t inv64 = 64 - a64;

  for (int16_t dy = 0; dy < draw_size; dy++) {
    int16_t py = dst_y0 + dy;
    if (py < clip_y0 || py >= clip_y1 || py < 0 || py >= EMERY_H) continue;
    int16_t sy = cell_y0 + (int16_t)((dy * ATLAS_CELL_SZ) / draw_size);
    uint8_t *dst_row = &fb_data[py * fb_stride];
    uint8_t b_row = (uint8_t)((py & 3) << 2);

    for (int16_t dx = 0; dx < draw_size; dx++) {
      int16_t px = dst_x0 + dx;
      if (px < 0 || px >= EMERY_W) continue;
      int16_t sx = cell_x0 + (int16_t)((dx * ATLAS_CELL_SZ) / draw_size);
      uint8_t argb = atlas_sample_argb8(src_data, src_stride, fmt, pal, sx, sy);
      // Skip transparent pixels (top 2 alpha bits == 0)
      if ((argb & 0xC0) == 0) continue;

      if (full_opaque) {
        dst_row[px] = (uint8_t)(argb | 0xC0);
      } else {
        uint8_t dst_c = dst_row[px];
        uint16_t b6 = (uint16_t)(k_bayer4[b_row | (px & 3)] << 2); // 0..60
        uint8_t rr = (uint8_t)((((dst_c >> 4) & 3) * inv64 + ((argb >> 4) & 3) * a64 + b6) >> 6);
        uint8_t gg = (uint8_t)((((dst_c >> 2) & 3) * inv64 + ((argb >> 2) & 3) * a64 + b6) >> 6);
        uint8_t bb = (uint8_t)((((dst_c) & 3) * inv64 + ((argb) & 3) * a64 + b6) >> 6);
        dst_row[px] = (uint8_t)(0xC0 | (rr << 4) | (gg << 2) | bb);
      }
    }
  }
}

static void blit_bitmap_scaled(uint8_t *fb_data, uint16_t fb_stride,
                               GBitmap *bmp, int16_t cx, int16_t cy,
                               int16_t draw_size,
                               int16_t clip_y0, int16_t clip_y1) {
  if (!bmp || draw_size <= 0) return;

  const uint8_t *src_data = gbitmap_get_data(bmp);
  uint16_t src_stride = gbitmap_get_bytes_per_row(bmp);
  GBitmapFormat fmt = gbitmap_get_format(bmp);
  const GColor *pal = gbitmap_get_palette(bmp);
  GSize sz = gbitmap_get_bounds(bmp).size;
  if (!src_data || sz.w <= 0 || sz.h <= 0) return;

  int16_t dst_x0 = cx - (draw_size / 2);
  int16_t dst_y0 = cy - (draw_size / 2);

  for (int16_t dy = 0; dy < draw_size; dy++) {
    int16_t py = dst_y0 + dy;
    if (py < clip_y0 || py >= clip_y1 || py < 0 || py >= EMERY_H) continue;
    int16_t sy = (int16_t)((dy * sz.h) / draw_size);
    uint8_t *dst_row = &fb_data[py * fb_stride];

    for (int16_t dx = 0; dx < draw_size; dx++) {
      int16_t px = dst_x0 + dx;
      if (px < 0 || px >= EMERY_W) continue;
      int16_t sx = (int16_t)((dx * sz.w) / draw_size);
      uint8_t argb = atlas_sample_argb8(src_data, src_stride, fmt, pal, sx, sy);
      if ((argb & 0xC0) == 0) continue;
      dst_row[px] = (uint8_t)(argb | 0xC0);
    }
  }
}

static void format_distance_imperial(uint16_t meters, char *buf, size_t buf_sz) {
  if (meters < 402) {
    int32_t feet = ((int32_t)meters * 3281 + 500) / 1000;
    if (feet < 10) {
      feet = (feet < 5) ? 5 : feet;
    } else if (feet < 100) {
      feet = ((feet + 2) / 5) * 5;
    } else {
      feet = ((feet + 5) / 10) * 10;
    }
    snprintf(buf, buf_sz, "%ld ft", (long)feet);
  } else {
    int32_t tenths = ((int32_t)meters * 10 + 804) / 1609;
    snprintf(buf, buf_sz, "%ld.%ld mi", (long)(tenths / 10), (long)(tenths % 10));
  }
}

static void draw_skyrim_marker_vec(GContext *ctx, int16_t cx, int16_t cy, int16_t h) {
  if (h < 8) h = 8;
  // Exact normalized geometry matching Android's drawSkyrimMarkerCanvas
  GPoint top_pts[4] = {
    { 0, (int16_t)((-56 * h) / 100) },
    { (int16_t)((16 * h) / 100), (int16_t)((-34 * h) / 100) },
    { 0, (int16_t)((-18 * h) / 100) },
    { (int16_t)((-16 * h) / 100), (int16_t)((-34 * h) / 100) },
  };
  GPoint body_pts[4] = {
    { (int16_t)((-30 * h) / 100), (int16_t)((-24 * h) / 100) },
    { 0, (int16_t)((-4 * h) / 100) },
    { (int16_t)((30 * h) / 100), (int16_t)((-24 * h) / 100) },
    { 0, (int16_t)((52 * h) / 100) },
  };
  GPathInfo top_info = { .num_points = 4, .points = top_pts };
  GPathInfo body_info = { .num_points = 4, .points = body_pts };

  GPath *top_p = gpath_create(&top_info);
  GPath *body_p = gpath_create(&body_info);
  int16_t outer_w = (h >= 18) ? 4 : 3;
  int16_t inner_w = (h >= 18) ? 2 : 1;
  if (top_p) gpath_move_to(top_p, GPoint(cx, cy));
  if (body_p) gpath_move_to(body_p, GPoint(cx, cy));

  // Pass 1: thin black outer stroke
  graphics_context_set_stroke_color(ctx, COL_OBSIDIAN);
  graphics_context_set_stroke_width(ctx, outer_w);
  if (top_p) gpath_draw_outline(ctx, top_p);
  if (body_p) gpath_draw_outline(ctx, body_p);

  // Pass 2: thin red inner stroke
  graphics_context_set_stroke_color(ctx, COL_CRIMSON);
  graphics_context_set_stroke_width(ctx, inner_w);
  if (top_p) gpath_draw_outline(ctx, top_p);
  if (body_p) gpath_draw_outline(ctx, body_p);

  // Pass 3: crisp white fill
  graphics_context_set_fill_color(ctx, GColorWhite);
  if (top_p) gpath_draw_filled(ctx, top_p);
  if (body_p) gpath_draw_filled(ctx, body_p);

  if (top_p) gpath_destroy(top_p);
  if (body_p) gpath_destroy(body_p);
}

static void draw_ornate_rule(GContext *ctx, int16_t y, GColor gold, GColor dim) {
  graphics_context_set_stroke_color(ctx, dim);
  graphics_context_set_stroke_width(ctx, 1);
  graphics_draw_line(ctx, GPoint(14, y), GPoint(CENTER_X - 8, y));
  graphics_draw_line(ctx, GPoint(CENTER_X + 8, y), GPoint(EMERY_W - 14, y));

  graphics_context_set_fill_color(ctx, gold);
  graphics_fill_rect(ctx, GRect(CENTER_X - 2, y - 2, 5, 5), 0, GCornerNone);
}

static void draw_hold_progress_border(GContext *ctx, GColor color,
                                      uint16_t elapsed_ms, uint16_t total_ms) {
  if (elapsed_ms == 0 || total_ms == 0) return;
  if (elapsed_ms > total_ms) elapsed_ms = total_ms;

  const int16_t x0 = 10;
  const int16_t x1 = EMERY_W - 10;
  const int16_t y0 = COMPASS_Y - 28;
  const int16_t y1 = COMPASS_Y + 28;
  const int16_t top_half = CENTER_X - x0;       // 90 px
  const int16_t side_h = y1 - y0;               // 56 px
  const int16_t bot_half = CENTER_X - x0;       // 90 px
  const int32_t arm_max = top_half + side_h + bot_half; // 236 px per side

  int32_t len = (arm_max * elapsed_ms) / total_ms;
  graphics_context_set_stroke_color(ctx, color);
  graphics_context_set_stroke_width(ctx, 3);

  // Top halves extending left & right symmetrically from top-center
  int16_t top_seg = (len < top_half) ? (int16_t)len : top_half;
  if (top_seg > 0) {
    graphics_draw_line(ctx, GPoint(CENTER_X, y0), GPoint(CENTER_X + top_seg, y0));
    graphics_draw_line(ctx, GPoint(CENTER_X, y0), GPoint(CENTER_X - top_seg, y0));
  }
  if (len <= top_half) return;

  // Vertical outer edges extending downward
  int32_t rem = len - top_half;
  int16_t side_seg = (rem < side_h) ? (int16_t)rem : side_h;
  if (side_seg > 0) {
    graphics_draw_line(ctx, GPoint(x1, y0), GPoint(x1, y0 + side_seg));
    graphics_draw_line(ctx, GPoint(x0, y0), GPoint(x0, y0 + side_seg));
  }
  if (rem <= side_h) return;

  // Bottom halves closing inward toward bottom-center
  int32_t rem2 = rem - side_h;
  int16_t bot_seg = (rem2 < bot_half) ? (int16_t)rem2 : bot_half;
  if (bot_seg > 0) {
    graphics_draw_line(ctx, GPoint(x1, y1), GPoint(x1 - bot_seg, y1));
    graphics_draw_line(ctx, GPoint(x0, y1), GPoint(x0 + bot_seg, y1));
  }
}

void compass_ui_fill_parchment(GContext *ctx, GRect r) {
  int16_t x0 = r.origin.x;
  int16_t y0 = r.origin.y;
  int16_t x1 = (int16_t)(x0 + r.size.w);
  int16_t y1 = (int16_t)(y0 + r.size.h);
  if (x0 < 0) x0 = 0;
  if (y0 < 0) y0 = 0;
  if (x1 > EMERY_W) x1 = EMERY_W;
  if (y1 > EMERY_H) y1 = EMERY_H;
  if (x0 >= x1 || y0 >= y1) return;

  GBitmap *fb = graphics_capture_frame_buffer(ctx);
  if (!fb) {
    graphics_context_set_fill_color(ctx, GColorWhite);
    graphics_fill_rect(ctx, GRect(x0, y0, x1 - x0, y1 - y0), 0, GCornerNone);
    return;
  }
  uint8_t *fb_data = gbitmap_get_data(fb);
  uint16_t stride = gbitmap_get_bytes_per_row(fb);
  const uint8_t c_white = GColorWhite.argb;
  const uint8_t c_pyel  = GColorPastelYellow.argb;
  const uint8_t c_melon = GColorMelon.argb;

  // Fast 32-bit word writes for warm 2x2 ordered dither approximating #FFEAD4
  const uint32_t pat_even = (uint32_t)c_white | ((uint32_t)c_melon << 8) | ((uint32_t)c_white << 16) | ((uint32_t)c_melon << 24);
  const uint32_t pat_odd  = (uint32_t)c_white | ((uint32_t)c_pyel  << 8) | ((uint32_t)c_white << 16) | ((uint32_t)c_pyel  << 24);
  const bool aligned_full = (x0 == 0 && x1 == EMERY_W && (stride & 3) == 0);
  if (aligned_full) {
    const int16_t words = EMERY_W >> 2;
    for (int16_t y = y0; y < y1; y++) {
      uint32_t *wrow = (uint32_t *)&fb_data[y * stride];
      const uint32_t pat = ((y & 1) == 0) ? pat_even : pat_odd;
      for (int16_t w = 0; w < words; w++) {
        wrow[w] = pat;
      }
    }
  } else {
    for (int16_t y = y0; y < y1; y++) {
      uint8_t *row = &fb_data[y * stride];
      const uint8_t alt = ((y & 1) == 0) ? c_melon : c_pyel;
      for (int16_t x = x0; x < x1; x++) {
        row[x] = (x & 1) ? alt : c_white;
      }
    }
  }
  graphics_release_frame_buffer(ctx, fb);
}

static void compass_ui_draw_internal(Layer *layer, GContext *ctx,
                                     bool band_mode, int16_t top_y, int16_t band_h) {
  (void)layer;
  if (band_mode && (top_y + band_h <= 0 || top_y >= EMERY_H)) return;
  ClairvoyanceState *st = poi_store_get();

  const int16_t clip_y0 = band_mode ? ((top_y < 0) ? 0 : top_y) : 0;
  const int16_t clip_y1 = band_mode ? (((top_y + band_h) > EMERY_H) ? EMERY_H : (top_y + band_h)) : EMERY_H;
  const int16_t compass_y = band_mode ? (int16_t)(top_y + 40) : COMPASS_Y;
  const int16_t rail_half_h = band_mode ? 12 : 28;

  // Classic Clairvoyance palette tuned for crisp high-contrast visibility (ZERO yellow, ZERO green!)
  GColor ink = COL_OBSIDIAN;
  GColor accent_north = COL_CRIMSON;
  GColor accent_bronze = COL_BRONZE;
  GColor rail_dark = COL_OBSIDIAN;
  GColor rail_light = COL_SLATE;

  if (!band_mode) {
    compass_ui_fill_parchment(ctx, GRect(0, clip_y0, EMERY_W, clip_y1 - clip_y0));
  }

  // Subtle top & bottom ornate divider bars & framing hairlines (full-screen mode only)
  if (!band_mode) {
    draw_ornate_rule(ctx, 8, accent_bronze, rail_light);
    draw_ornate_rule(ctx, EMERY_H - 10, accent_bronze, rail_light);
    if (compass_y - rail_half_h >= clip_y0 && compass_y - rail_half_h < clip_y1) {
      graphics_context_set_stroke_color(ctx, rail_light);
      graphics_context_set_stroke_width(ctx, 1);
      graphics_draw_line(ctx, GPoint(14, compass_y - rail_half_h), GPoint(EMERY_W - 14, compass_y - rail_half_h));
    }
    if (compass_y + rail_half_h >= clip_y0 && compass_y + rail_half_h < clip_y1) {
      graphics_context_set_stroke_color(ctx, rail_light);
      graphics_context_set_stroke_width(ctx, 1);
      graphics_draw_line(ctx, GPoint(14, compass_y + rail_half_h), GPoint(EMERY_W - 14, compass_y + rail_half_h));
    }
  }

  if (compass_y >= clip_y0 && compass_y < clip_y1) {
    graphics_context_set_stroke_color(ctx, compass_ui_is_paused() ? COL_CRIMSON : ink);
    graphics_context_set_stroke_width(ctx, 2);
    graphics_draw_line(ctx, GPoint(8, compass_y), GPoint(EMERY_W - 8, compass_y));

    graphics_context_set_fill_color(ctx, ink);
    graphics_fill_rect(ctx, GRect(5, compass_y - 3, 5, 6), 0, GCornerNone);
    graphics_fill_rect(ctx, GRect(EMERY_W - 10, compass_y - 3, 5, 6), 0, GCornerNone);
    graphics_context_set_fill_color(ctx, accent_bronze);
    graphics_fill_rect(ctx, GRect(6, compass_y - 2, 3, 4), 0, GCornerNone);
    graphics_fill_rect(ctx, GRect(EMERY_W - 9, compass_y - 2, 3, 4), 0, GCornerNone);
    graphics_context_set_fill_color(ctx, accent_north);
    graphics_fill_rect(ctx, GRect(CENTER_X - 2, compass_y - 4, 5, 9), 0, GCornerNone);
    graphics_context_set_fill_color(ctx, ink);
    graphics_fill_rect(ctx, GRect(CENTER_X - 1, compass_y - 3, 3, 7), 0, GCornerNone);
    graphics_context_set_fill_color(ctx, accent_bronze);
    graphics_fill_rect(ctx, GRect(CENTER_X, compass_y - 2, 1, 5), 0, GCornerNone);
  }

  // Draw crisp high-contrast cardinal & intercardinal markers across +/-45 deg FOV
  static const char *labels[8] = { "N", "NE", "E", "SE", "S", "SW", "W", "NW" };
  GFont major_font = fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD);
  GFont minor_font = fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD);
  for (int i = 0; i < 8; i++) {
    int32_t marker_tenth = i * 450;
    int32_t delta = shortest_arc_tenth(marker_tenth, s_display_heading_tenth);
    if (delta < -FOV_HALF_DEG_TENTH || delta > FOV_HALF_DEG_TENTH) continue;

    int16_t mx = (int16_t)(CENTER_X + (delta * 20) / 90);
    bool is_north = (i == 0);
    bool is_major = ((i & 1) == 0);

    // Compact tick centered on the compass horizon line so it never intersects cardinal letters
    int16_t half_tick = band_mode ? (is_major ? 4 : 3) : (is_major ? 6 : 4);
    int16_t tick_top = (int16_t)(compass_y - half_tick);
    int16_t tick_bot = (int16_t)(compass_y + half_tick);
    if (tick_bot > clip_y0 && tick_top < clip_y1) {
      int16_t ty0 = (tick_top < clip_y0) ? clip_y0 : tick_top;
      int16_t ty1 = (tick_bot >= clip_y1) ? (clip_y1 - 1) : tick_bot;
      graphics_context_set_stroke_color(ctx, is_north ? accent_north : (is_major ? ink : rail_light));
      graphics_context_set_stroke_width(ctx, (is_north || is_major) ? 2 : 1);
      graphics_draw_line(ctx, GPoint(mx, ty0), GPoint(mx, ty1));
    }

    int16_t lbl_y = band_mode ? (int16_t)(compass_y - 22) : (int16_t)(COMPASS_Y - 50);
    if (lbl_y >= clip_y0 && lbl_y + 14 <= clip_y1) {
      GColor label_color = is_north ? accent_north : ink;
      graphics_context_set_text_color(ctx, label_color);
      graphics_draw_text(ctx, labels[i], is_major ? major_font : minor_font,
                         GRect(mx - 18, lbl_y, 36, 16),
                         GTextOverflowModeFill, GTextAlignmentCenter, NULL);
    }
  }

  // 1) Evaluate ALL in-range POIs across the FULL 360-deg circle before FOV clipping.
  // Cached by (poi_gen, effective_range, band_mode) so 30Hz compass frames skip O(N^2) sort & anti-overlap.
  uint16_t effective_range = (s_display_range_m >= 50) ? s_display_range_m : 500;
  if (st->poi_gen != s_admit_poi_gen ||
      effective_range != s_admit_range_m ||
      band_mode != s_admit_band_mode) {
    uint8_t circle_count = 0;
    for (uint8_t i = 0; i < st->poi_count && i < MAX_POIS; i++) {
      const ClairvoyancePoi *poi = &st->pois[i];
      int16_t base_sz;
      uint8_t base_op;

      if (poi->is_destination) {
        int32_t capped = (poi->dist_m < effective_range) ? poi->dist_m : effective_range;
        int32_t close_pct = 100 - (capped * 100) / effective_range;
        base_sz = (int16_t)(28 + (close_pct * 24) / 100);
        base_op = 100;
      } else if (poi->is_parking || poi->is_home) {
        int32_t capped = (poi->dist_m < effective_range) ? poi->dist_m : effective_range;
        int32_t close_pct = 100 - (capped * 100) / effective_range;
        base_sz = (int16_t)(30 + (close_pct * 18) / 100);
        base_op = 100;
      } else {
        if (poi->dist_m <= effective_range) {
          int32_t closeness_pct = 100 - ((int32_t)poi->dist_m * 100) / effective_range;
          base_sz = (int16_t)(26 + (closeness_pct * 26) / 100);
          base_op = (uint8_t)(65 + (closeness_pct * 35) / 100);
        } else {
          int32_t fade_span = effective_range / 4;
          if (fade_span < 50) fade_span = 50;
          int32_t over = (int32_t)poi->dist_m - effective_range;
          if (over >= fade_span) continue;
          base_sz = (int16_t)(26 - (over * 16) / fade_span);
          base_op = (uint8_t)(65 - (over * 50) / fade_span);
          if (base_sz < 10 || base_op < 15) continue;
        }
      }

      if (band_mode) {
        base_sz = (int16_t)((base_sz * 5) / 6);
        if (base_sz < 20) base_sz = 20;
        if (base_sz > 32) base_sz = 32;
      }

      s_circle[circle_count++] = (CirclePoi){
        .idx = i,
        .base_size = base_sz,
        .opacity_pct = base_op,
        .bearing_tenth = (int32_t)poi->bearing_deg * 10,
        .rank = poi->priority_rank,
        .icon_id = poi->icon_id,
        .is_dest = poi->is_destination,
        .is_parking = poi->is_parking,
        .is_home = poi->is_home,
      };
    }

    // Deterministic full-360 sort: Destination -> Parking -> Home -> Priority Rank -> Closest Distance
    for (uint8_t i = 0; i + 1 < circle_count; i++) {
      for (uint8_t j = i + 1; j < circle_count; j++) {
        const CirclePoi *a = &s_circle[i];
        const CirclePoi *b = &s_circle[j];
        bool swap = false;
        if (a->is_dest != b->is_dest) {
          swap = b->is_dest;
        } else if (a->is_parking != b->is_parking) {
          swap = b->is_parking;
        } else if (a->is_home != b->is_home) {
          swap = b->is_home;
        } else if (a->rank != b->rank) {
          swap = (b->rank < a->rank);
        } else if (st->pois[a->idx].dist_m != st->pois[b->idx].dist_m) {
          swap = (st->pois[b->idx].dist_m < st->pois[a->idx].dist_m);
        }
        if (swap) {
          CirclePoi tmp = s_circle[i];
          s_circle[i] = s_circle[j];
          s_circle[j] = tmp;
        }
      }
    }

    // Full-360 circular anti-overlap (<= 15% overlap; Destination, Parking & Home never evicted,
    // and normal POIs collide against them so nothing pops in beside/under a pinned marker)
    uint8_t new_admit_count = 0;
    for (uint8_t i = 0; i < circle_count; i++) {
      const CirclePoi *cand = &s_circle[i];
      bool collides = false;
      if (!cand->is_dest && !cand->is_parking && !cand->is_home) {
        for (uint8_t p = 0; p < new_admit_count; p++) {
          int32_t sep_tenth = shortest_arc_tenth(cand->bearing_tenth, s_admitted[p].bearing_tenth);
          if (sep_tenth < 0) sep_tenth = -sep_tenth;
          int16_t sep_px = (int16_t)((sep_tenth * 20) / 90);
          int16_t min_sep = (int16_t)(((cand->base_size + s_admitted[p].base_size) * 85) / 200);
          if (sep_px < min_sep) {
            collides = true;
            break;
          }
        }
      }
      if (!collides) {
        s_admitted[new_admit_count++] = *cand;
      }
    }

    s_admit_count = new_admit_count;
    s_admit_poi_gen = st->poi_gen;
    s_admit_range_m = effective_range;
    s_admit_band_mode = band_mode;
  }
  uint8_t admit_count = s_admit_count;

  // 2) Project admitted POIs onto the visible FOV with smooth edge enter/exit scale & opacity
  uint8_t vis_count = 0;
  int16_t anim_y_off = (int16_t)((-s_zoom_dir * (int32_t)s_zoom_anim_step) / 3);
  for (uint8_t i = 0; i < admit_count; i++) {
    const CirclePoi *cand = &s_admitted[i];
    int32_t delta = shortest_arc_tenth(cand->bearing_tenth, s_display_heading_tenth);
    int32_t abs_d = (delta < 0) ? -delta : delta;

    int16_t px;
    int16_t sz = cand->base_size;
    uint8_t op = cand->opacity_pct;
    bool pinned = false;

    if (cand->is_dest) {
      int32_t clamped_d = (abs_d > FOV_HALF_DEG_TENTH) ? FOV_HALF_DEG_TENTH : abs_d;
      int32_t scale_pct = 100 - (clamped_d * 44) / FOV_HALF_DEG_TENTH; // 100% centered -> 56% off-center
      if (delta < -FOV_HALF_DEG_TENTH) {
        px = 18;
        sz = (int16_t)((cand->base_size * 56) / 100);
        if (sz < 16) sz = 16;
        if (sz > 24) sz = 24;
        pinned = true;
      } else if (delta > FOV_HALF_DEG_TENTH) {
        px = EMERY_W - 18;
        sz = (int16_t)((cand->base_size * 56) / 100);
        if (sz < 16) sz = 16;
        if (sz > 24) sz = 24;
        pinned = true;
      } else {
        int16_t anim_dx = (s_zoom_anim_step > 0)
            ? (int16_t)((delta * (int32_t)(-s_zoom_dir) * (int32_t)s_zoom_anim_step) / 480)
            : 0;
        px = (int16_t)(CENTER_X + (delta * 20) / 90 + anim_dx);
        if (px < 18) px = 18;
        if (px > EMERY_W - 18) px = EMERY_W - 18;
        sz = (int16_t)((cand->base_size * scale_pct) / 100);
        if (sz < 16) sz = 16;
      }
    } else {
      if (delta < -FOV_HALF_DEG_TENTH || delta > FOV_HALF_DEG_TENTH) continue;
      int16_t anim_dx = (s_zoom_anim_step > 0)
          ? (int16_t)((delta * (int32_t)(-s_zoom_dir) * (int32_t)s_zoom_anim_step) / 480)
          : 0;
      px = (int16_t)(CENTER_X + (delta * 20) / 90 + anim_dx);

      int16_t left_d = px - EDGE_MARGIN_X;
      int16_t right_d = (EMERY_W - EDGE_MARGIN_X) - px;
      int16_t edge_d = (left_d < right_d) ? left_d : right_d;
      if (edge_d <= 0) continue;
      if (edge_d < EDGE_FADE_PX) {
        int16_t edge_pct = (int16_t)((edge_d * 100) / EDGE_FADE_PX);
        sz = (int16_t)((cand->base_size * (45 + (edge_pct * 55) / 100)) / 100);
        op = (uint8_t)((cand->opacity_pct * edge_pct) / 100);
        if (sz < 8 || op < 8) continue;
      }
    }

    s_placed[vis_count++] = (VisiblePoi){
      .idx = cand->idx,
      .x = px,
      .y = (int16_t)(compass_y + anim_y_off),
      .size = sz,
      .opacity_pct = op,
      .abs_delta = abs_d,
      .icon_id = cand->icon_id,
      .is_dest = cand->is_dest,
      .is_parking = cand->is_parking,
      .is_home = cand->is_home,
      .is_pinned = pinned,
    };
  }

  // Identify centered POI among placed icons (prefer unpinned Destination over overlapping POIs)
  int16_t focused_poi_idx = -1;
  int16_t focused_x = CENTER_X;
  int16_t focused_y = compass_y;
  int16_t focused_size = 40;
  int32_t best_abs_delta = FOCUS_THRESH_TENTH + 1;
  bool focused_is_dest = false;
  for (uint8_t i = 0; i < vis_count; i++) {
    if (s_placed[i].is_pinned) continue;
    if (s_placed[i].abs_delta > FOCUS_THRESH_TENTH) continue;
    bool take = false;
    if (s_placed[i].is_dest != focused_is_dest) {
      take = s_placed[i].is_dest;
    } else if (s_placed[i].abs_delta < best_abs_delta) {
      take = true;
    }
    if (take) {
      best_abs_delta = s_placed[i].abs_delta;
      focused_poi_idx = s_placed[i].idx;
      focused_x = s_placed[i].x;
      focused_y = s_placed[i].y;
      focused_size = s_placed[i].size;
      focused_is_dest = s_placed[i].is_dest;
    }
  }
  s_focused_poi_idx = focused_poi_idx;
  s_last_vis_count = vis_count;

  // Sort draw order: normal POIs (farthest-to-nearest) -> Home -> Parking -> Destination
  for (uint8_t i = 0; i + 1 < vis_count; i++) {
    for (uint8_t j = i + 1; j < vis_count; j++) {
      const VisiblePoi *a = &s_placed[i];
      const VisiblePoi *b = &s_placed[j];
      bool swap = false;
      if (a->is_dest != b->is_dest) {
        swap = a->is_dest;
      } else if (a->is_parking != b->is_parking) {
        swap = a->is_parking;
      } else if (a->is_home != b->is_home) {
        swap = a->is_home;
      } else if (st->pois[a->idx].dist_m < st->pois[b->idx].dist_m) {
        swap = true;
      }
      if (swap) {
        VisiblePoi tmp = s_placed[i];
        s_placed[i] = s_placed[j];
        s_placed[j] = tmp;
      }
    }
  }

  // 3) Direct framebuffer blit with distance + edge opacity dithering; Parking & Destination on top
  if (vis_count > 0 && (s_atlas || s_quest_bmp || s_quest_small_bmp)) {
    GBitmap *fb = graphics_capture_frame_buffer(ctx);
    if (fb) {
      uint8_t *fb_data = gbitmap_get_data(fb);
      uint16_t fb_stride = gbitmap_get_bytes_per_row(fb);
      for (uint8_t i = 0; i < vis_count; i++) {
        if (s_placed[i].is_dest) continue;
        if (!s_atlas) continue;
        const ClairvoyancePoi *poi = &st->pois[s_placed[i].idx];
        uint8_t draw_icon;
        if (poi->is_parking) {
          draw_icon = ICON_PARKING_CAR;
        } else if (poi->is_home) {
          draw_icon = ICON_HOME;
        } else {
          draw_icon = (poi->icon_id == ICON_QUEST_MARKER || poi->icon_id == ICON_PARKING_CAR)
              ? ICON_DEFAULT_LANDMARK
              : poi->icon_id;
        }
        blit_icon_scaled(fb_data, fb_stride, draw_icon, s_placed[i].x, s_placed[i].y,
                         s_placed[i].size, s_placed[i].opacity_pct, clip_y0, clip_y1);
      }
      for (uint8_t i = 0; i < vis_count; i++) {
        if (!s_placed[i].is_dest) continue;
        const ClairvoyancePoi *poi = &st->pois[s_placed[i].idx];
        if (poi->icon_id != ICON_QUEST_MARKER && s_atlas) {
          blit_icon_scaled(fb_data, fb_stride, poi->icon_id, s_placed[i].x, s_placed[i].y,
                           s_placed[i].size, 100, clip_y0, clip_y1);
        }
      }
      graphics_release_frame_buffer(ctx, fb);
    }
    // Draw unified Skyrim quest marker vector silhouette (identical to Android drawSkyrimMarkerCanvas)
    for (uint8_t i = 0; i < vis_count; i++) {
      if (!s_placed[i].is_dest) continue;
      const ClairvoyancePoi *poi = &st->pois[s_placed[i].idx];
      if (poi->icon_id == ICON_QUEST_MARKER || !s_atlas) {
        int16_t mh = (int16_t)((s_placed[i].size * 115) / 100);
        if (mh < 14) mh = 14;
        draw_skyrim_marker_vec(ctx, s_placed[i].x, s_placed[i].y, mh);
      } else {
        int16_t icon_sz = s_placed[i].size;
        int16_t mh = (int16_t)((icon_sz * 68) / 100);
        if (mh < 11) mh = 11;
        if (mh > 22) mh = 22;
        int16_t my = (int16_t)(s_placed[i].y - (icon_sz / 2) - (mh / 3) - 1);
        draw_skyrim_marker_vec(ctx, s_placed[i].x, my, mh);
      }
    }
  }

  // 2-second Hold-SELECT Confirmation Bar (delayed 200ms so quick pause taps never flash it)
  if (s_hold_active && s_hold_elapsed_ms >= 200) {
    draw_hold_progress_border(ctx, accent_north, s_hold_elapsed_ms, DEST_HOLD_TOTAL_MS);
  }

  // Highlight brackets above & below centered POI, distance ABOVE compass, wrapped name BELOW compass
  if (focused_poi_idx >= 0) {
    const ClairvoyancePoi *focused = &st->pois[focused_poi_idx];
    int16_t half = (focused_size / 2) + 2;
    graphics_context_set_stroke_color(ctx, focused->is_destination ? accent_north : accent_bronze);
    graphics_context_set_stroke_width(ctx, 2);
    if (!(focused->is_destination && focused->icon_id != ICON_QUEST_MARKER) &&
        focused_y - half >= clip_y0 && focused_y - half < clip_y1) {
      graphics_draw_line(ctx, GPoint(focused_x - 8, focused_y - half), GPoint(focused_x + 8, focused_y - half));
    }
    if (focused_y + half >= clip_y0 && focused_y + half < clip_y1) {
      graphics_draw_line(ctx, GPoint(focused_x - 8, focused_y + half), GPoint(focused_x + 8, focused_y + half));
    }

    if (!band_mode) {
      char dist_buf[20];
      format_distance_imperial(focused->dist_m, dist_buf, sizeof(dist_buf));
      graphics_context_set_text_color(ctx, ink);
      graphics_draw_text(ctx, dist_buf, fonts_get_system_font(FONT_KEY_GOTHIC_24_BOLD),
                         GRect(8, 20, EMERY_W - 16, 30),
                         GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);

      size_t nlen = strlen(focused->name);
      GFont title_font = fonts_get_system_font(nlen <= 22 ? FONT_KEY_GOTHIC_24_BOLD : FONT_KEY_GOTHIC_18_BOLD);
      graphics_draw_text(ctx, focused->name, title_font,
                         GRect(8, 148, EMERY_W - 16, 56),
                         GTextOverflowModeWordWrap, GTextAlignmentCenter, NULL);
    }
  } else if (!band_mode && st->status_code != STATUS_READY && st->status_text[0] != '\0') {
    graphics_context_set_text_color(ctx, rail_dark);
    graphics_draw_text(ctx, st->status_text, fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD),
                       GRect(8, 154, EMERY_W - 16, 48),
                       GTextOverflowModeWordWrap, GTextAlignmentCenter, NULL);
  }

  // Short expanding bottom-middle 1s timer bar during pause
  if (band_mode && s_pause_rem_ms > 0) {
    int16_t prog_pct = (int16_t)(((int32_t)(1360 - s_pause_rem_ms) * 100) / 1360);
    if (prog_pct < 0) prog_pct = 0;
    if (prog_pct > 100) prog_pct = 100;
    int16_t half_w = (int16_t)((54 * prog_pct) / 100);
    int16_t bar_y = (int16_t)(top_y + band_h - 3);
    if (bar_y >= clip_y0 && bar_y < clip_y1) {
      graphics_context_set_fill_color(ctx, COL_CRIMSON);
      graphics_fill_rect(ctx, GRect(CENTER_X - half_w, bar_y, half_w * 2 + 1, 3), 0, GCornerNone);
      graphics_context_set_fill_color(ctx, COL_BRONZE);
      graphics_fill_rect(ctx, GRect(CENTER_X - 1, bar_y, 3, 3), 0, GCornerNone);
    }
  }

  if (band_mode) return;

  // Bottom transient status / range / pause / hold hint (cleanly above bottom ornate rule at EMERY_H - 10)
  if (s_hold_active && s_hold_elapsed_ms >= 200) {
    const char *hold_msg = s_hold_is_cancel ? "Hold to Cancel Nav..." : "Hold for Destination...";
    graphics_context_set_text_color(ctx, accent_north);
    graphics_draw_text(ctx, hold_msg, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(8, EMERY_H - 32, EMERY_W - 16, 18),
                       GTextOverflowModeFill, GTextAlignmentCenter, NULL);
  } else if (s_dest_toast_ticks > 0) {
    const char *toast_msg = s_dest_toast_canceled ? "Navigation canceled" : "Destination set!";
    graphics_context_set_text_color(ctx, accent_north);
    graphics_draw_text(ctx, toast_msg, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(8, EMERY_H - 32, EMERY_W - 16, 18),
                       GTextOverflowModeFill, GTextAlignmentCenter, NULL);
  } else if (s_custom_toast_ticks > 0 && s_custom_toast[0] != '\0') {
    graphics_context_set_text_color(ctx, accent_bronze);
    graphics_draw_text(ctx, s_custom_toast, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(12, EMERY_H - 32, EMERY_W - 24, 18),
                       GTextOverflowModeFill, GTextAlignmentCenter, NULL);
  } else if (s_range_badge_ticks > 0) {
    char range_val[20];
    char range_msg[28];
    format_distance_imperial(s_target_range_m, range_val, sizeof(range_val));
    snprintf(range_msg, sizeof(range_msg), "Range: %s", range_val);
    graphics_context_set_text_color(ctx, accent_bronze);
    graphics_draw_text(ctx, range_msg, fonts_get_system_font(FONT_KEY_GOTHIC_14_BOLD),
                       GRect(12, EMERY_H - 32, EMERY_W - 24, 18),
                       GTextOverflowModeFill, GTextAlignmentCenter, NULL);
  } else if (s_manual_offset_tenth != 0) {
    graphics_context_set_text_color(ctx, accent_bronze);
    graphics_draw_text(ctx, "Free look", fonts_get_system_font(FONT_KEY_GOTHIC_14),
                       GRect(10, EMERY_H - 31, EMERY_W - 20, 16),
                       GTextOverflowModeFill, GTextAlignmentCenter, NULL);
  } else if (s_needs_calib_hint && st->heading_mode != HEADING_PHONE) {
    graphics_context_set_text_color(ctx, accent_bronze);
    graphics_draw_text(ctx, "Wave wrist", fonts_get_system_font(FONT_KEY_GOTHIC_14),
                       GRect(12, EMERY_H - 30, EMERY_W - 24, 16),
                       GTextOverflowModeFill, GTextAlignmentCenter, NULL);
  }
}

void compass_ui_draw(Layer *layer, GContext *ctx) {
  compass_ui_draw_internal(layer, ctx, false, 0, EMERY_H);
}

void compass_ui_draw_band(Layer *layer, GContext *ctx, int16_t top_y, int16_t band_h) {
  compass_ui_draw_internal(layer, ctx, true, top_y, band_h);
}

// Drawn after the top 2px bar & rounded pull-down tab so distance reads cleanly over the tab.
void compass_ui_draw_band_distance(GContext *ctx, int16_t top_y, int16_t band_h) {
  if (top_y + band_h <= 0 || top_y >= EMERY_H) return;
  ClairvoyanceState *st = poi_store_get();
  if (s_focused_poi_idx < 0 || s_focused_poi_idx >= st->poi_count) return;
  const ClairvoyancePoi *focused = &st->pois[s_focused_poi_idx];
  char dist_buf[20];
  format_distance_imperial(focused->dist_m, dist_buf, sizeof(dist_buf));

  int16_t dist_y = (int16_t)(top_y + 1);
  if (dist_y + 18 <= 0 || dist_y >= EMERY_H) return;
  GFont font = fonts_get_system_font(FONT_KEY_GOTHIC_18_BOLD);
  // Subtle light halo so obsidian glyphs remain legible over the top crimson tab without clipping
  graphics_context_set_text_color(ctx, GColorWhite);
  graphics_draw_text(ctx, dist_buf, font, GRect(7, dist_y, EMERY_W - 16, 20),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
  graphics_draw_text(ctx, dist_buf, font, GRect(9, dist_y, EMERY_W - 16, 20),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
  graphics_draw_text(ctx, dist_buf, font, GRect(8, dist_y + 1, EMERY_W - 16, 20),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
  graphics_context_set_text_color(ctx, COL_OBSIDIAN);
  graphics_draw_text(ctx, dist_buf, font, GRect(8, dist_y, EMERY_W - 16, 20),
                     GTextOverflowModeTrailingEllipsis, GTextAlignmentCenter, NULL);
}

void compass_ui_trigger_pause(void) {
  s_pause_rem_ms = 1360;
  if (!s_anim_timer) {
    s_anim_timer = app_timer_register(ANIM_STEP_MS, anim_timer_cb, NULL);
  }
  if (s_layer) layer_mark_dirty(s_layer);
}

void compass_ui_extend_pause(uint16_t ms) {
  s_pause_rem_ms = ms;
  if (!s_anim_timer) {
    s_anim_timer = app_timer_register(ANIM_STEP_MS, anim_timer_cb, NULL);
  }
  if (s_layer) layer_mark_dirty(s_layer);
}

bool compass_ui_is_paused(void) {
  return s_pause_rem_ms > 0 || s_speed_pct < 85;
}

int16_t compass_ui_hit_test_poi(int16_t tap_x) {
  int16_t best_idx = -1;
  int16_t best_dist = 23;
  for (uint8_t i = 0; i < s_last_vis_count && i < MAX_POIS; i++) {
    int16_t d = (int16_t)(s_placed[i].x - tap_x);
    if (d < 0) d = -d;
    if (d < best_dist) {
      best_dist = d;
      best_idx = s_placed[i].idx;
    }
  }
  return best_idx;
}

void compass_ui_get_band_label(char *buf, size_t buf_sz) {
  if (!buf || buf_sz == 0) return;
  buf[0] = '\0';
  if (compass_ui_is_paused()) {
    strncpy(buf, "PAUSED · Tap icon", buf_sz - 1);
    buf[buf_sz - 1] = '\0';
    return;
  }
  const ClairvoyanceState *st = poi_store_get();
  if (s_focused_poi_idx >= 0 && s_focused_poi_idx < st->poi_count) {
    strncpy(buf, st->pois[s_focused_poi_idx].name, buf_sz - 1);
    buf[buf_sz - 1] = '\0';
  } else if (st->status_code != STATUS_READY && st->status_text[0] != '\0') {
    strncpy(buf, st->status_text, buf_sz - 1);
    buf[buf_sz - 1] = '\0';
  } else if (s_manual_offset_tenth != 0) {
    strncpy(buf, "Free look", buf_sz - 1);
    buf[buf_sz - 1] = '\0';
  }
}
