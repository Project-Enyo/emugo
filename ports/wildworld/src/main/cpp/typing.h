/* What someone types on the game's keyboards, in the spacing of our font: the game's letters are as wide as others. So the
 * cursor, the box of what is selected and the finger have their places in that text, too. */
#pragma once

#include "screens.h"

namespace typing {
/* Whether there is a keyboard. */
bool lay_out(screens::Text &text);
/* The game's column for what is seen in this one of the lower screen, there. */
float column(float x, float y);
}
