#pragma once

#include <stdbool.h>
#include <stdint.h>
#include <time.h>
#include "config.h"

typedef struct {
  char chars[4];
  uint8_t hints[4]; // hint slot 0 (0-1), 1 (1-2), 2 (2-3), 3 (right of 3)
} SotRowContent;

void sot_compute_row(const SotConfig *cfg, const SotRuntimeCache *cache,
                     uint8_t row_type, int row_index, const struct tm *local_tm,
                     time_t now_utc, uint8_t bat_pct, uint32_t seed,
                     SotRowContent *out);

void sot_compute_splash_row(const SotConfig *cfg, int row_index, uint32_t seed, SotRowContent *out);
void sot_compute_random_row(uint32_t seed, SotRowContent *out);
