/* Finds what else of the game's 2D is drawn anew: speech bubbles, the choice and what is on them (assets/ui). */
#pragma once

#include <stdint.h>

#include <vector>

#include "GPU_OpenGL.h"

namespace shapes {
/* In the order of the pictures' names in WildWorldActivity. */
enum Kind : uint8_t { BUBBLE, NAME, BOX, ARROW, DISC, WHEEL, BUTTON, BUTTONS, PEN, FEATHER, SIGNAL, FILL = SIGNAL + 4, RESETTI, BUTTERFLY, END, KINDS };

/* Takes what they look like in the game out of the ROM. */
bool load(const std::vector<uint8_t> &rom);

/* On a layer of 16-color tiles. gone: its pixels that belong to them. */
void find(const uint16_t *map, int columns, int rows, const uint8_t *tiles, const uint8_t *pixels,
          std::vector<melonDS::ShapeOnLayer> &out, std::vector<uint8_t> &gone);
/* A sprite, by its first four tiles: true if it is drawn anew. The shape is as large as it at first; with a width of 0
 * it belongs to another one. */
bool find_sprite(const uint8_t *const tiles[4], int width, int height, melonDS::ShapeOnLayer &shape);
/* One of the clock's, as only that has. */
bool is_clock(const uint8_t *tile);
/* The first one of what shows how good the connection to others is: from 0 on, the best, or -1. */
int signal(const uint8_t *tile);
}
