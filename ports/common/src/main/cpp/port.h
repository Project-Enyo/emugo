/* Shared by the ports that run on SDL. MIT, like the rest of EmuGo!. */
#ifndef EMUGO_PORT_H
#define EMUGO_PORT_H
#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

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

/* host.c; called by video.c on the game's thread. */
void port_rumble(uint16_t low, uint16_t high);

/* ---- Provided by each port ---- */

/* Runs the game on its own thread, in the folder of its files, and returns its exit code. */
int port_main(void);
/* The game stands still, or goes on. audio.c has it for games that use SDL's sound. */
void port_audio_pause(bool paused);

#ifdef __cplusplus
}
#endif
#endif
