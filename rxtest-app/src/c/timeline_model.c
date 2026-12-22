#include "timeline_model.h"
#include <string.h>

#define MAX_FUTURE_PINS 10
#define MAX_PAST_PINS   4

static TimelinePin s_future_pins[MAX_FUTURE_PINS];
static int s_future_total = 0;

static TimelinePin s_past_pins[MAX_PAST_PINS];
static int s_past_total = 0;

void timeline_model_init(void) {
  s_future_pins[0] = (TimelinePin){
    .title = "Sunrise",
    .subtitle = "51°/28°",
    .time_str = "7:20",
    .ampm_str = "AM",
    .day_label = "Today",
    .date_header = "December 21",
    .location = "Clear Sky",
    .notes = "Sunrise at 7:20 AM. High 51°, Low 28°. Light breeze from the west.",
    .day_offset = 0,
    .start_min = 7 * 60 + 20,
    .duration_min = 0,
    .icon = TimelineIconSunrise,
    .primary_color = GColorOrange,
  };
  s_future_pins[1] = (TimelinePin){
    .title = "Team Standup",
    .subtitle = "Engineering",
    .time_str = "9:30",
    .ampm_str = "AM",
    .day_label = "Today",
    .date_header = "December 21",
    .location = "Conf Room B",
    .notes = "Daily sync with the Pebble firmware & companion team.",
    .day_offset = 0,
    .start_min = 9 * 60 + 30,
    .duration_min = 30,
    .icon = TimelineIconCalendar,
    .primary_color = GColorVividCerulean,
  };
  s_future_pins[2] = (TimelinePin){
    .title = "Design Review",
    .subtitle = "Time 2 UI",
    .time_str = "10:00",
    .ampm_str = "AM",
    .day_label = "Today",
    .date_header = "December 21",
    .location = "Studio 4",
    .notes = "Back-to-back review of PebbleOS Timeline animations and typography.",
    .day_offset = 0,
    .start_min = 10 * 60,
    .duration_min = 60,
    .icon = TimelineIconCalendar,
    .primary_color = GColorVividCerulean,
  };
  s_future_pins[3] = (TimelinePin){
    .title = "Lunch with Maya",
    .subtitle = "12:30 - 1:30 PM",
    .time_str = "12:30",
    .ampm_str = "PM",
    .day_label = "Today",
    .date_header = "December 21",
    .location = "Market St Cafe",
    .notes = "Catch up over sandwiches and coffee.",
    .day_offset = 0,
    .start_min = 12 * 60 + 30,
    .duration_min = 60,
    .icon = TimelineIconCalendar,
    .primary_color = GColorVividCerulean,
  };
  s_future_pins[4] = (TimelinePin){
    .title = "Sunset",
    .subtitle = "51°/28°",
    .time_str = "4:55",
    .ampm_str = "PM",
    .day_label = "Today",
    .date_header = "December 21",
    .location = "Clear Evening",
    .notes = "Sunset at 4:55 PM. Clear skies overnight.",
    .day_offset = 0,
    .start_min = 16 * 60 + 55,
    .duration_min = 0,
    .icon = TimelineIconSunset,
    .primary_color = GColorOrange,
  };
  s_future_pins[5] = (TimelinePin){
    .title = "Dentist Appt",
    .subtitle = "Checkup",
    .time_str = "8:30",
    .ampm_str = "AM",
    .day_label = "Tomorrow",
    .date_header = "December 22",
    .location = "Oakwood Dental",
    .notes = "Routine 6-month cleaning. Arrive 10 minutes early.",
    .day_offset = 1,
    .start_min = 8 * 60 + 30,
    .duration_min = 45,
    .icon = TimelineIconReminder,
    .primary_color = GColorIslamicGreen,
  };
  s_future_pins[6] = (TimelinePin){
    .title = "Warriors vs Celtics",
    .subtitle = "Tip-off",
    .time_str = "7:30",
    .ampm_str = "PM",
    .day_label = "Tomorrow",
    .date_header = "December 22",
    .location = "Chase Center",
    .notes = "NBA regular season matchup.",
    .day_offset = 1,
    .start_min = 19 * 60 + 30,
    .duration_min = 150,
    .icon = TimelineIconSports,
    .primary_color = GColorRed,
  };
  s_future_total = 7;

  s_past_pins[0] = (TimelinePin){
    .title = "Evening Run",
    .subtitle = "3.2 mi · 26m",
    .time_str = "6:15",
    .ampm_str = "PM",
    .day_label = "Yesterday",
    .date_header = "December 20",
    .location = "River Trail",
    .notes = "Completed 3.2 miles at 8:07/mi pace.",
    .day_offset = -1,
    .start_min = 18 * 60 + 15,
    .duration_min = 26,
    .icon = TimelineIconSports,
    .primary_color = GColorChromeYellow,
  };
  s_past_pins[1] = (TimelinePin){
    .title = "Pick up groceries",
    .subtitle = "Completed",
    .time_str = "4:00",
    .ampm_str = "PM",
    .day_label = "Yesterday",
    .date_header = "December 20",
    .location = "Market",
    .notes = "Bread, milk, eggs, coffee beans.",
    .day_offset = -1,
    .start_min = 16 * 60,
    .duration_min = 0,
    .icon = TimelineIconReminder,
    .primary_color = GColorIslamicGreen,
  };
  s_past_total = 2;
}

int timeline_model_count(TimelineIterDirection dir) {
  const TimelinePin *arr = (dir == TimelineIterDirectionPast) ? s_past_pins : s_future_pins;
  int total = (dir == TimelineIterDirectionPast) ? s_past_total : s_future_total;
  int c = 0;
  for (int i = 0; i < total; i++) {
    if (!arr[i].dismissed) c++;
  }
  return c;
}

const TimelinePin *timeline_model_get(TimelineIterDirection dir, int visible_idx) {
  if (visible_idx < 0) return NULL;
  const TimelinePin *arr = (dir == TimelineIterDirectionPast) ? s_past_pins : s_future_pins;
  int total = (dir == TimelineIterDirectionPast) ? s_past_total : s_future_total;
  int seen = 0;
  for (int i = 0; i < total; i++) {
    if (arr[i].dismissed) continue;
    if (seen == visible_idx) return &arr[i];
    seen++;
  }
  return NULL;
}

void timeline_model_dismiss(TimelineIterDirection dir, int visible_idx) {
  if (visible_idx < 0) return;
  TimelinePin *arr = (dir == TimelineIterDirectionPast) ? s_past_pins : s_future_pins;
  int total = (dir == TimelineIterDirectionPast) ? s_past_total : s_future_total;
  int seen = 0;
  for (int i = 0; i < total; i++) {
    if (arr[i].dismissed) continue;
    if (seen == visible_idx) {
      arr[i].dismissed = true;
      return;
    }
    seen++;
  }
}

RelationshipBarType timeline_model_get_rel(const TimelinePin *curr, const TimelinePin *next) {
  if (!curr || !next || curr->duration_min == 0 || curr->is_all_day) {
    return RelationshipBarTypeNone;
  }
  if (curr->day_offset != next->day_offset) {
    return RelationshipBarTypeNone;
  }
  uint16_t end_min = (uint16_t)(curr->start_min + curr->duration_min);
  if (next->start_min > end_min) return RelationshipBarTypeFreeTime;
  if (next->start_min == end_min) return RelationshipBarTypeBackToBack;
  return RelationshipBarTypeOverlap;
}
