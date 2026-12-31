/* On the way to the town the driver also asks what the player looks like. */
#pragma once

#include <stdint.h>

#include <vector>

namespace melonDS { class NDS; }

namespace looks {
/* Lets him ask, with the game's own choices. This changes his words in the ROM, as it is in memory. */
void offer(std::vector<uint8_t> &rom);
/* Once per picture: takes the answers, and shows them in the player's face. */
void update(melonDS::NDS &nds);
}
