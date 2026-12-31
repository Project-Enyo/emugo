#pragma once
#include "types.h"

/* From platform.cpp: the game wrote its save, or the DS its settings. */
void game_saved(const melonDS::u8 *data, melonDS::u32 size);
void game_firmware_saved();
