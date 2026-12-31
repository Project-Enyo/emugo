/* Finds the game's letters in its 2D pictures, to draw them in a better quality. */
#pragma once

#include <stdint.h>

#include <vector>

#include "GPU_OpenGL.h"

namespace letters {
/* The font of all texts, the letters on the keyboard's keys, the clock's figures, and the small font of the buttons
 * beside the keys, the money in the inventory, the day of the week: a whole disc with its letters cut out, and
 * the pages of the list of friends. */
enum Style : uint8_t { TEXT, KEY, DATE, TIME, LABEL, MONEY = 6, DAY, PAGE };
/* Two keys with a word. */
constexpr uint16_t CAPS = 0xE000, SHIFT = 0xE001;
constexpr int COLUMNS = 18;

/* 16 rows with the baseline below the 13th, and the columns that are not empty. */
struct Glyph {
    Style style;
    uint16_t code; /* in Windows-1252 for TEXT and LABEL, for DAY its language * 8 + the day from Monday on, else in Unicode */
    uint8_t width; /* to the next letter, without the space between them */
    uint8_t first, columns;
    uint16_t bits[COLUMNS]; /* per column, the topmost row is the lowest bit */
    int ink;
};
constexpr int ROWS = 16;

/* Takes the font out of the ROM. */
bool load(const std::vector<uint8_t> &rom);
const std::vector<Glyph> &font();

/* The letters that are drawn instead, in the game's pixels: where the ink begins and ends, and to the next one. */
struct Shape {
    float left, right, advance;
};
void set_shapes(std::vector<Shape> shapes);
const std::vector<Shape> &shapes();
void find(const uint8_t *pixels, int width, int height, std::vector<melonDS::GLRenderer::sLetter> &out);
}
