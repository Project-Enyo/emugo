/* Small changes to the game's code: what it leaves out because a DS would not show it, and a mistake. */
#pragma once

#include "NDS.h"

namespace sight {
/* The game draws only what is in sight on its 4:3 screen. Makes that 16:9. To be called before each picture, as the
 * game loads its code in parts. */
void widen(melonDS::NDS &nds);
/* Some saves have feelings that the game has no face for. Their buttons on the keyboard showed whatever is in memory
 * behind the faces: they stay empty. To be called before each picture too. */
void mend(melonDS::NDS &nds);
}
