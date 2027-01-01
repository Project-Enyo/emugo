/* Visits between towns over EmuGo!'s own connection. The game's online mode does it, but its servers are the ones in this
 * add-on, on the host's device, and the friend codes are exchanged and entered without the players. */
#pragma once

#include <stdint.h>

#include <vector>

namespace melonDS { class NDS; }

namespace visit {
/* The gatekeeper no longer asks how to connect. This changes his words in the ROM, as it is in memory. */
void offer(std::vector<uint8_t> &rom);
/* Once per picture. */
void update(melonDS::NDS &nds);
/* The console's Ethernet packets. */
int send(const uint8_t *data, int size);
int receive(uint8_t *data);
}
