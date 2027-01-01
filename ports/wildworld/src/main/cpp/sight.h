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
/* The world rolls away under who walks north or south. The game rounds how far to 4096ths of a turn, more than a pixel
 * of the DS, and the ground otherwise than each tree: all of it trembles. Makes that 65536ths, which it reckons with
 * anyway. To be called before each picture too. */
void smooth(melonDS::NDS &nds);
/* The camera's angle is rounded too, and with it the whole picture hops. Keeps what the game makes it from, for
 * GPU3D::HoldSteady. To be called before each picture too. */
void keep(melonDS::NDS &nds);
/* Whether a sprite shows how good the connection to others is. That also stays while it is black. */
bool signal(melonDS::NDS &nds, bool first, int number);
/* Whether there is nothing but black on a screen, 0 for the upper one, also if that is a layer in front of all else. */
bool black(melonDS::NDS &nds, int screen);
/* Whether the menu with one's things is there, */
bool menu(melonDS::NDS &nds);
/* and whether it shows the page with one's designs. */
bool designs(melonDS::NDS &nds);
/* Puts the yellow pattern with the dots behind the menu again, as it was at first. The game itself does so, with the
 * sound that it has for a new one. Only the European game is known well enough. */
void dots(melonDS::NDS &nds);
/* Makes the sound of the game's buttons, in the European game. */
void press(melonDS::NDS &nds);
}
