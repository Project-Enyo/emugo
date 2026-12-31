/* Larger pictures for the items in the menus, in place of the DS's 16 x 16 pixels: those in assets/icons. For an item
 * that has none, trace.h redraws the DS's. */
#pragma once

#include <stdint.h>

#include <string>
#include <vector>

namespace icons {
/* The size of an item's picture, with the edge that is left around it. */
constexpr int SIDE = 16, EDGE = 2;

/* False if the ROM has other pictures than those that are known. */
bool load(const std::vector<uint8_t> &rom);
/* The files, without their ending. */
std::vector<std::string> names();
/* pixels: R, G, B, A from the lowest byte on, the colors multiplied by A. Before the first one is asked for. */
void add(const std::string &name, const uint8_t *pixels, int width, int height);
/* Which item this is, or -1. pixels: numbers in a palette of 16 colors. */
int find(const uint8_t *pixels, int width, int height);
/* What trace::enlarge would make of it, or nothing if there is no picture for that. */
std::vector<uint32_t> draw(int item, const uint32_t *pixels, int size);
}
