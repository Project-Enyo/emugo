/* Tom Nook's job at the start of the game, which explains it, can be turned down. */
#pragma once

#include <stdint.h>

#include <vector>

namespace melonDS { class NDS; }

namespace tutorial {
/* Lets him ask. This changes his words in the ROM, as it is in memory. */
void offer(std::vector<uint8_t> &rom);
/* Once per picture: ends the job when the player does not want it. */
void update(melonDS::NDS &nds);
}
