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
/* The same for one of several controllers; port_pad() is the first one, which always exists. The
 * others appear in the game with their first input. */
#define PADS 4
void port_pad_of(int pad, uint32_t buttons, const int16_t axes[PAD_AXES]);
/* Whether the game shows PlayStation button prompts instead of A, B, X, Y. */
void port_playstation_prompts(bool value);
/* The screen to draw on (an ANativeWindow, one reference is handed over) or NULL. Returns once the
 * old one is no longer used. */
void port_window(void *window, int width, int height);
/* Returns once the game stands still. */
void port_pause(bool paused);
/* EmuGo!'s menu covers the game, which goes on all the same because others play along: unseen and unheard, until
 * port_pause() or false. Not for games that draw with Vulkan. */
void port_behind_menu(bool value);
/* For the game: whether nobody sees it at the moment, so that it need not draw. */
bool port_unseen(void) __attribute__((weak));
/* Ends the game as closing its window would. */
void port_quit(void);
/* The game is over: nobody has to wait for it any more. */
void port_ended(void);
/* A finger on the picture moved, or is gone. The game sees SDL's touch events, and SDL's mouse
 * follows the first finger; a port with port_touch() gets the fingers itself instead. */
void port_finger(int finger, bool down, int x, int y);

/* host.c; called by video.c on the game's thread. */
void port_rumble(int pad, uint16_t low, uint16_t high);
/* The game has shown its first picture. */
void port_drawn(void) __attribute__((weak));

/* ---- Playing together ----
 * EmuGo! connects two devices, nearby or with a code, and carries UDP packets between the two games
 * through this device's own address. The host's game listens on 127.0.0.1 at the port that is set for
 * the game in EmuGo!'s Ports.java; the guest's game sends to 127.0.0.1 at the same port. */
enum { PORT_ALONE, PORT_HOST, PORT_GUEST };
/* Who this player is right now. The other side leaving shows only in the packets that stop. */
int port_player(void);
/* Opens EmuGo!'s menu to play together, as the player could themselves. */
void port_play_together(void);
/* What this player is about to be, as soon as the game knows: PORT_HOST when others can only come to them, PORT_GUEST when
 * they want to go to someone. EmuGo!'s menu then offers only that. PORT_ALONE again when either is possible. */
void port_role(int player);

/* video.c; for port_frame(). buttons: SDL_BUTTON_LMASK and so on. */
void port_mouse(int x, int y, uint32_t buttons);
void port_key(int scancode, bool down);
/* Moves the left stick while the player does not. */
void port_stick(int16_t x, int16_t y);

/* ---- Vulkan ----
 * video.c makes an OpenGL ES screen. A game that draws with Vulkan calls port_vulkan() before it
 * opens its window and makes its surface on port_screen(), an ANativeWindow. */
void port_vulkan(void);
void *port_screen(void);
/* Then, after each picture: returns once the game may go on, as swapping does for OpenGL. Before
 * the screen goes, release(user) has to destroy the surface on it; true means that there is a new
 * screen to make one on. When the game is being closed there may be none any more. */
bool port_presented(void (*release)(void *), void *user);

/* ---- Provided by each port ---- */

/* Runs the game on its own thread, in the folder of its files, and returns its exit code. */
int port_main(void);
/* Optional, on the game's thread before it reads its events. A port that has it also gets the
 * window's focus, and can use the functions below there. */
void port_frame(void) __attribute__((weak));
/* Optional, on the game's thread: may change what the controllers do before the game sees it. */
void port_pads(uint32_t buttons[PADS], int16_t axes[PADS][PAD_AXES]) __attribute__((weak));
/* Optional, instead of SDL's touch events. On the app's thread. */
void port_touch(int finger, bool down, int x, int y) __attribute__((weak));

/* The game stands still, or goes on. audio.c has it for games that use SDL's sound. */
void port_audio_pause(bool paused);
/* It goes on, but is not to be heard. audio.c has it as well. */
void port_audio_quiet(bool quiet) __attribute__((weak));
/* The game is being closed, often while it stands still: nothing may be heard any more, but the
 * sound must not keep the game from ending. Then no port_audio_pause(false) follows. */
void port_audio_end(void);

#ifdef __cplusplus
}
#endif
#endif
