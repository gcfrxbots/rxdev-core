#include <pebble.h>
#include "timeline_model.h"
#include "timeline_view.h"

static void init(void) {
  timeline_model_init();
  timeline_view_init();
}

static void deinit(void) {
  timeline_view_deinit();
}

int main(void) {
  init();
  app_event_loop();
  deinit();
  return 0;
}
