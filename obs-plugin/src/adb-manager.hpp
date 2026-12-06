// Automatic USB setup: polls `adb devices` and runs `adb reverse tcp:PORT tcp:PORT` for every
// newly authorized phone, so USB "just works" after plugging in (no manual commands).
#pragma once
#include <cstdint>

void adb_manager_start(uint16_t port);
void adb_manager_stop();
