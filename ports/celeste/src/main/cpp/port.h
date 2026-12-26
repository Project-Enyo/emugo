/* Shared by the parts of the Celeste port. MIT, like the rest of EmuGo!. */
#ifndef EMUGO_PORT_H
#define EMUGO_PORT_H
#include <stdbool.h>
#include <stdint.h>

#define PAD_AXES 6
/* SDL's controller order: left x/y, right x/y, both triggers; buttons as SDL_CONTROLLER_BUTTON_*. */
void port_pad(uint32_t buttons, const int16_t axes[PAD_AXES]);
/* Whether the game shows PlayStation button prompts instead of A, B, X, Y. */
void port_playstation_prompts(bool value);
/* The screen to draw on (an ANativeWindow, one reference is handed over) or NULL. Returns once the
 * old one is no longer used. */
void port_window(void *window, int width, int height);
/* Returns once the game stands still. */
void port_pause(bool paused);
/* Ends the game as closing its window would. */
void port_quit(void);
/* The game is over: nobody has to wait for it any more. */
void port_ended(void);

/* Provided by the app side. */
void port_rumble(uint16_t low, uint16_t high);
/* fmod.c */
void port_audio_pause(bool paused);

/* pinvoke.c: where the game's native calls go; NULL leaves it to .NET. */
const void *port_pinvoke(const char *library, const char *entry);
#endif
