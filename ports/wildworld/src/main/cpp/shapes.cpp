#include "shapes.h"

#include <string.h>

#include "rom.h"

namespace shapes {
namespace {
constexpr int SIDE = 32, TILE = 32; /* a map's cells in a row, a tile's bytes */
constexpr uint16_t PLACE = 0xFFF;   /* which tile and how it is turned, without the palette */
constexpr uint16_t NOTHING = 0x10;
/* The tiles of the frames; those before them get the text. */
constexpr int FIRST = 0x11B, LAST = 0x13F, CORNER = 0x355;
constexpr uint16_t RIGHT = 0x400, DOWN = 0x800; /* turned the other way */

std::vector<uint8_t> bubble, named, tiles, sprites, signs, controls, signals;

uint16_t cell(const std::vector<uint8_t> &map, int x, int y) { return rom::number(map, (y * SIDE + x) * 2, 2); }

struct Sprite {
    Kind kind;
    int tile;
    uint8_t colors[3];
};
/* The button that opens the menu is 24 wide: two sprites. */
constexpr int BUTTON_TILE = 0x115, BUTTON_REST = 0x117, BUTTON_WIDTH = 24;
constexpr uint8_t BUTTON_COLORS[] = {15, 14, 15};
/* What the game is played with, shown after a change: 32 x 16. */
constexpr Sprite CONTROLS[] = {{BUTTONS, 0x00, {1, 1, 2}}, {PEN, 0x04, {1, 1, 2}}};
/* How good the connection to others is, in four steps: 16 x 16 each, and the color of its rim. */
constexpr int SIGNAL_TILE = 0x10;
constexpr uint8_t SIGNAL_RIMS[] = {8, 8, 11, 9};
/* The edges of the clock's plate. */
constexpr int CLOCK_TILES[] = {0x0D, 0x10, 0x12, 0x2D};
constexpr Sprite SPRITES[] = {{ARROW, 0xC, {6, 2, 7}}, {WHEEL, 0x12, {1, 1, 1}}, {DISC, 0x55, {6, 6, 6}}};

struct Layer {
    const uint16_t *map;
    int columns, rows;
    const uint8_t *pixels;
    std::vector<uint8_t> &gone;

    /* The pixels of a cell with one of these 16 colors, a bit each. */
    void take(int x, int y, uint16_t colors) {
        for (int row = y * 8; row < y * 8 + 8; row++) {
            for (int at = row * columns * 8 + x * 8, end = at + 8; at < end; at++)
                if (pixels[at] && colors >> (pixels[at] & 15) & 1) gone[at] = 1;
        }
    }
};
constexpr uint16_t BUBBLE_COLORS = 0x7C00, NAME_COLORS = 0xF8F8, BOX_COLORS = 0xF000;

uint8_t color(uint16_t entry, int number) { return (entry >> 12) << 4 | number; }

void find_bubble(Layer &layer, std::vector<melonDS::ShapeOnLayer> &out) {
    const uint16_t bank = layer.map[18 * layer.columns + 1] >> 12;
    /* The name may be on its upper rows. */
    for (int y = 17; y < 25; y++) {
        for (int x = 0; x < SIDE; x++) {
            uint16_t want = cell(bubble, x, y), there = layer.map[y * layer.columns + x];
            if ((want & 0x3FF) <= 0x120) continue;
            if ((there ^ want) & PLACE || there >> 12 != bank) return;
        }
    }
    const uint16_t plate = layer.map[13 * layer.columns + 4];
    const bool has_name = ((plate ^ cell(named, 4, 13)) & PLACE) == 0;
    out.push_back({BUBBLE, {color(bank << 12, 10), color(bank << 12, 13), color(bank << 12, 14)}, 6, 118, 244, 84});
    if (has_name) out.push_back({NAME, {color(plate, 11), color(plate, 13), color(plate, 14)}, 26, 108, 94, 28});
    for (int y = 13; y < 25; y++) {
        for (int x = 0; x < SIDE; x++) {
            uint16_t there = layer.map[y * layer.columns + x];
            if ((there & 0x3FF) == NOTHING) continue;
            layer.take(x, y, has_name && there >> 12 == plate >> 12 ? NAME_COLORS : BUBBLE_COLORS);
        }
    }
}

/* From its upper left corner on: as wide and as high as what there is to choose from. */
void find_box(Layer &layer, int left, int top, std::vector<melonDS::ShapeOnLayer> &out) {
    auto at = [&](int x, int y) { return layer.map[y * layer.columns + x]; };
    const uint16_t inner = at(left + 1, top);
    if ((inner & PLACE) != (0x11D | RIGHT)) return;
    int right = left + 2, bottom = top + 2;
    while (right < layer.columns && (at(right, top) & PLACE) == 0x11C) right++;
    if (++right >= layer.columns || (at(right - 1, top) & PLACE) != 0x11D || (at(right, top) & PLACE) != CORNER) return;
    while (bottom < layer.rows && (at(left, bottom) & PLACE) == (0x11B | RIGHT)) bottom++;
    if (++bottom >= layer.rows || (at(left, bottom) & PLACE) != (CORNER | RIGHT | DOWN)) return;
    if ((at(right, bottom) & PLACE) != (CORNER | DOWN)) return;
    out.push_back({BOX, {color(inner, 14), color(inner, 13), color(inner, 14)}, int16_t(left * 8), int16_t(top * 8),
                   int16_t((right - left + 1) * 8), int16_t((bottom - top + 1) * 8)});
    for (int y = top; y <= bottom; y++)
        for (int x = left; x <= right; x++) layer.take(x, y, BOX_COLORS);
}
}

bool load(const std::vector<uint8_t> &data) {
    auto read = [&](const char *name) { return rom::unpacked(rom::file(data, name)); };
    bubble = read("a_mes/a_mes0b_bg_nsc.bin");
    named = read("a_mes/a_mes0a_bg_nsc.bin");
    tiles = read("a_mes/a_mes_bg_ncg.bin");
    sprites = read("ab_all/ab_all_obj_ncg.bin");
    signs = read("a_mes/a_mes_obj_ncg.bin");
    controls = read("ab_all/ab_all_obj_ncg.bin");
    signals = read("a_mes/a_mes_ten2_obj_ncg.bin");
    if (signals.size() < (SIGNAL_TILE + 8 + SIDE) * TILE) signals.clear();
    if (controls.size() < 8 * TILE) controls.clear();
    if (signs.size() < (BUTTON_REST + 1) * TILE) signs.clear();
    if (bubble.size() == SIDE * SIDE * 2 && named.size() == bubble.size() && tiles.size() >= (LAST + 1) * TILE &&
        sprites.size() >= (0x55 + 34) * TILE)
        return true;
    bubble.clear();
    sprites.clear();
    return false;
}

void find(const uint16_t *map, int columns, int rows, const uint8_t *there, const uint8_t *pixels,
          std::vector<melonDS::ShapeOnLayer> &out, std::vector<uint8_t> &gone) {
    if (bubble.empty() || memcmp(there + FIRST * TILE, &tiles[FIRST * TILE], (LAST + 1 - FIRST) * TILE) != 0) return;
    Layer layer{map, columns, rows, pixels, gone};
    if (columns == SIDE && rows == SIDE) find_bubble(layer, out);
    for (int y = 0; y + 2 < rows; y++)
        for (int x = 0; x + 2 < columns; x++)
            if ((map[y * columns + x] & PLACE) == (CORNER | RIGHT)) find_box(layer, x, y, out);
}

bool find_sprite(const uint8_t *const there[4], int width, int height, melonDS::ShapeOnLayer &shape) {
    if (height != 16) return false;
    auto is = [](const uint8_t *tile, const std::vector<uint8_t> &from, int number) {
        return memcmp(tile, &from[number * TILE], TILE) == 0;
    };
    if (width == 32 && !controls.empty()) {
        for (const Sprite &sprite : CONTROLS) {
            if (!is(there[0], controls, sprite.tile) || !is(there[1], controls, sprite.tile + 1)) continue;
            memcpy(shape.Colors, sprite.colors, 3);
            shape.Kind = sprite.kind;
            return true;
        }
    }
    if (width > 16) return false;
    if (!signs.empty()) {
        if (width == 16 && is(there[0], signs, BUTTON_TILE) && is(there[1], signs, BUTTON_TILE + 1)) {
            shape.Kind = BUTTON;
            shape.W = BUTTON_WIDTH;
            memcpy(shape.Colors, BUTTON_COLORS, 3);
            return true;
        }
        if (width == 8 && is(there[0], signs, BUTTON_REST)) {
            shape.W = 0;
            return true;
        }
    }
    if (const int number = width == 16 ? signal(there[0]) : -1; number >= 0) {
        shape.Kind = SIGNAL + number;
        shape.Colors[0] = 2;
        shape.Colors[1] = SIGNAL_RIMS[number];
        shape.Colors[2] = 10;
        return true;
    }
    if (sprites.empty() || width != 16) return false;
    for (const Sprite &sprite : SPRITES) {
        bool same = true;
        for (int i = 0; i < 4 && same; i++) same = is(there[i], sprites, sprite.tile + (i & 1) + (i >> 1) * SIDE);
        if (!same) continue;
        memcpy(shape.Colors, sprite.colors, 3);
        shape.Kind = sprite.kind;
        return true;
    }
    return false;
}

int signal(const uint8_t *tile) {
    if (signals.empty()) return -1;
    for (int i = 0; i < 4; i++)
        if (memcmp(tile, &signals[(SIGNAL_TILE + i * 2) * TILE], TILE) == 0) return i;
    return -1;
}

bool is_clock(const uint8_t *tile) {
    if (signs.empty()) return false;
    for (int number : CLOCK_TILES)
        if (memcmp(tile, &signs[number * TILE], TILE) == 0) return true;
    return false;
}
}
