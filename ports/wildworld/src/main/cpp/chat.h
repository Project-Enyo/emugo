/* What the others say to each other during a visit. The game shows that on the upper screen while the world is on the lower
 * one, and with one display nobody sees the upper one then: so it is drawn anew in front of the world. */
#pragma once

#include "NDS.h"
#include "screens.h"

namespace chat {
void show(melonDS::NDS &nds, screens::Text &text);
}
