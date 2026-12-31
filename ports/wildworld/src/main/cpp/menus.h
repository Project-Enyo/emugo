/* The menus' pictures, redrawn by trace.h: on threads of their own, as each takes longer than a picture of the game. */
#pragma once

#include <stdint.h>

namespace menus {
/* Pictures that took long are kept in this file, and those in it need not be drawn again. */
void start(const char *path);
/* As GLRenderer::Redraw: which picture this is, or 0 if it is not done yet. On the thread with OpenGL, as the others. */
uint32_t find(const uint8_t *pixels, int width, int height, const uint16_t *palette, const uint16_t *behind);
/* True once after some have been done. */
bool news();
/* True once after one was asked for that has been forgotten: they all have to be found again. */
bool lost();
/* The OpenGL texture of a picture. */
unsigned texture(uint32_t picture);
/* It has no gaps. */
bool whole(uint32_t picture);
/* How many pixels of the display one of the DS has. */
void set_scale(float scale);
}
