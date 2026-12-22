#pragma once

#include <pebble.h>
#include <stdbool.h>
#include <stdint.h>

typedef enum {
  TimelineIterDirectionFuture = 0,
  TimelineIterDirectionPast = 1,
} TimelineIterDirection;

typedef enum {
  TimelineIconSunrise = 0,
  TimelineIconSunset,
  TimelineIconCalendar,
  TimelineIconWeatherSun,
  TimelineIconReminder,
  TimelineIconSports,
  TimelineIconAlarm,
} TimelinePinIcon;

typedef enum {
  RelationshipBarTypeNone = 0,
  RelationshipBarTypeFreeTime,
  RelationshipBarTypeBackToBack,
  RelationshipBarTypeOverlap,
} RelationshipBarType;

typedef struct {
  char title[48];
  char subtitle[36];
  char time_str[16];
  char ampm_str[6];
  char day_label[20];
  char date_header[24];
  char location[40];
  char notes[144];
  int8_t day_offset;      // -1 = Yesterday, 0 = Today, 1 = Tomorrow
  uint16_t start_min;     // minutes since midnight
  uint16_t duration_min;  // 0 for point-in-time pin
  TimelinePinIcon icon;
  GColor primary_color;
  bool is_all_day;
  bool dismissed;
} TimelinePin;

void timeline_model_init(void);
int timeline_model_count(TimelineIterDirection dir);
const TimelinePin *timeline_model_get(TimelineIterDirection dir, int visible_idx);
void timeline_model_dismiss(TimelineIterDirection dir, int visible_idx);
RelationshipBarType timeline_model_get_rel(const TimelinePin *curr, const TimelinePin *next);
