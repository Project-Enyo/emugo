/* Draws pixel art anew in any size: finds the borders between its colors and lays the smoothest curves along them that
 * stay within half a pixel. */
#pragma once

#include <stdint.h>

#include <vector>

namespace trace {
/* What is behind it there, in place of A: it belongs to another picture, but may have been mixed into this one's edge. */
constexpr uint32_t SEEN_THROUGH = 0x01000000;

/* pixels: R, G, B, A from the lowest byte on; whatever has no A is nothing. Out: size times as large each way, the
 * colors multiplied by A. */
std::vector<uint32_t> enlarge(const uint32_t *pixels, int width, int height, int size);
}
