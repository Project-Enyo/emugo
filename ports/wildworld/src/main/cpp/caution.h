/* What the game shows when the connection to the others is lost: Resetti and some words on blue, in front of the world. It is
 * made for the DS's 4:3 screen, and drawn anew here for all of the display. */
#pragma once

#include "NDS.h"
#include "screens.h"

namespace caution {
/* Whether it is there now. Then text gets all that is to be seen. */
bool show(melonDS::NDS &nds, screens::Text &text);
}
