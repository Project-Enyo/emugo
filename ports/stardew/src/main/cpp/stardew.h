#ifndef EMUGO_STARDEW_H
#define EMUGO_STARDEW_H
#include <stdbool.h>

#include <mono/metadata/image.h>

/* gl.c: an OpenGL function for the game, which expects the desktop's OpenGL. */
void *gl_function(const char *name);

/* menus.c: before the game starts. */
void menus_change(MonoImage *game);

/* touch.c: looks up what it needs to know about the game. */
void touch_start(MonoImage *game);
/* The player walks around: no menu, no scene, no minigame. */
bool game_in_world(void);

/* together.c: before the game starts, and before each frame. */
void together_start(MonoImage *game);
void together_frame(void);

/* splitscreen.c: before the game starts, and how many people play on this screen. */
void splitscreen_start(MonoImage *game);
int splitscreen_players(void);

#endif
