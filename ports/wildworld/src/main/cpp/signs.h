/* The most prominent things in the menus are drawings of our own (assets/ui): tabs, letters, buttons, bubbles. They go
 * over what trace.h has made of them. */
#pragma once

#include <stdint.h>

#include <string>
#include <vector>

namespace signs {
/* The files, without their ending. */
std::vector<std::string> names();
/* pixels: R, G, B, A from the lowest byte on, the colors multiplied by A. Before the first one is drawn. */
void add(const std::string &name, const uint8_t *pixels, int width, int height);
struct Found {
    int sign, x, y;
};
/* In a picture of the DS. */
std::vector<Found> find(const uint32_t *from, int width, int height);
/* Takes those out that would disturb the lines around them. */
void remove(uint32_t *pixels, int width, int height, const std::vector<Found> &all);
/* from: the DS's picture. out: the same, size times as large each way. */
void draw(std::vector<uint32_t> &out, const uint32_t *from, int width, int height, int size, const std::vector<Found> &all);
}
