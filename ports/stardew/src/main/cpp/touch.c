/* Touch controls. The PC version knows a mouse, a keyboard and a controller, so fingers become
 * those:
 * - In menus a finger is the mouse: a tap clicks, a long press is the right button, and moving it
 *   drags.
 * - In the world a tap uses the tool there, or talks, opens, picks up or harvests where there is
 *   something to do; tapping the own character eats or uses what it holds. Holding on charges the
 *   tool. A finger that moves on the left half walks.
 * - Two fingers tapped at once open the game's menu and close menus. */
#include <math.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>

#include <mono/jit/jit.h>
#include <mono/metadata/appdomain.h>
#include <mono/metadata/class.h>
#include <mono/metadata/object.h>

#include "SDL_mouse.h"
#include "SDL_scancode.h"
#include "SDL_timer.h"
#include "SDL_video.h"
#include "port.h"
#include "stardew.h"

#define FINGERS 2
#define LONG_PRESS 450 /* ms */
#define TAP 220
/* The game notices what is below the pointer one frame after it moved there. */
#define AIM_FRAMES 3
#define CLICK_FRAMES 3

/* ---- What the game is doing ---- */

static MonoClass *game;
static MonoVTable *statics;
static MonoMethod *get_menu, *get_mode, *get_minigame, *get_player, *get_mouse_x, *get_mouse_y, *can_grab,
    *character_at, *get_tile;
static MonoClassField *viewport, *event_up, *action_here;

static MonoMethod *method(MonoImage *image, const char *type, const char *name, int parameters) {
    MonoClass *class = mono_class_from_name(image, "StardewValley", type);
    MonoMethod *found = class ? mono_class_get_method_from_name(class, name, parameters) : NULL;
    if (!found) fprintf(stderr, "%s.%s was not found\n", type, name);
    return found;
}

void touch_start(MonoImage *image) {
    game = mono_class_from_name(image, "StardewValley", "Game1");
    get_menu = method(image, "Game1", "get_activeClickableMenu", 0);
    get_mode = method(image, "Game1", "get_gameMode", 0);
    get_minigame = method(image, "Game1", "get_currentMinigame", 0);
    get_player = method(image, "Game1", "get_player", 0);
    get_mouse_x = method(image, "Game1", "getOldMouseX", 0);
    get_mouse_y = method(image, "Game1", "getOldMouseY", 0);
    can_grab = method(image, "Utility", "canGrabSomethingFromHere", 3);
    character_at = method(image, "Utility", "checkForCharacterInteractionAtTile", 2);
    get_tile = method(image, "Character", "get_Tile", 0);
    if (!game) return;
    viewport = mono_class_get_field_from_name(game, "viewport");
    event_up = mono_class_get_field_from_name(game, "eventUp");
    action_here = mono_class_get_field_from_name(game, "isActionAtCurrentCursorTile");
}

static MonoObject *call(MonoMethod *method, void *object, void **arguments) {
    MonoObject *error = NULL, *result = method ? mono_runtime_invoke(method, object, arguments, &error) : NULL;
    return error ? NULL : result;
}

static int number(MonoMethod *method) {
    MonoObject *result = call(method, NULL, NULL);
    return result ? *(int *)mono_object_unbox(result) : 0;
}

static bool flag(MonoClassField *field) {
    uint8_t value = 0;
    if (field) mono_field_static_get_value(statics, field, &value);
    return value;
}

/* Whether the player walks around: no menu, no scene, no minigame. */
bool game_in_world(void) {
    if (!game || (!statics && !(statics = mono_class_vtable(mono_domain_get(), game)))) return false;
    MonoObject *mode = call(get_mode, NULL, NULL);
    return mode && *(uint8_t *)mono_object_unbox(mode) == 3 && !call(get_menu, NULL, NULL)
        && !call(get_minigame, NULL, NULL) && !flag(event_up) && call(get_player, NULL, NULL);
}

/* The mouse button that fits what is below the pointer in the world. */
static uint32_t fitting_button(void) {
    MonoObject *player = call(get_player, NULL, NULL);
    int view[4] = {0}; /* x, y, width, height */
    if (!player || !viewport || !get_tile) return SDL_BUTTON_LMASK;
    if (flag(action_here)) return SDL_BUTTON_RMASK;
    mono_field_static_get_value(statics, viewport, view);
    int x = number(get_mouse_x) + view[0], y = number(get_mouse_y) + view[1];
    /* A person is two tiles high, and is found by their feet. */
    for (int i = 0; i < 2; i++) {
        float tile[2] = {floorf(x / 64.f), floorf(y / 64.f) + i};
        MonoObject *own = call(get_tile, player, NULL);
        if (own) {
            float *at = mono_object_unbox(own);
            if (at[0] == tile[0] && at[1] == tile[1]) return SDL_BUTTON_RMASK;
        }
        MonoObject *there = call(character_at, NULL, (void *[]){tile, player});
        if (there && *(uint8_t *)mono_object_unbox(there)) return SDL_BUTTON_RMASK;
    }
    MonoObject *grab = call(can_grab, NULL, (void *[]){&x, &y, player});
    return grab && *(uint8_t *)mono_object_unbox(grab) ? SDL_BUTTON_RMASK : SDL_BUTTON_LMASK;
}

/* ---- Fingers ---- */

static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static struct {
    bool down, tapped; /* tapped: came and went between two frames */
    int x, y;
} fingers[FINGERS]; /* guarded by lock */

void port_touch(int finger, bool down, int x, int y) {
    if (finger < 0 || finger >= FINGERS) return;
    pthread_mutex_lock(&lock);
    if (down && !fingers[finger].down) fingers[finger].tapped = true;
    fingers[finger].down = down;
    fingers[finger].x = x;
    fingers[finger].y = y;
    pthread_mutex_unlock(&lock);
}

/* The game's thread only. */
static enum { NONE, AIM, WAIT, HOLD, CLICK, WALK, IGNORE } state;
static int start_x, start_y, x, y, frames, escape;
static uint32_t since, button;
static bool world;

static void press(uint32_t buttons) {
    port_mouse(x, y, buttons);
}

static void walk(int radius) {
    float dx = (float)(x - start_x) / radius, dy = (float)(y - start_y) / radius;
    float length = sqrtf(dx * dx + dy * dy);
    if (length > 1) dx /= length, dy /= length;
    port_stick((int16_t)(dx * 32767), (int16_t)(dy * 32767));
}

void port_frame(void) {
    together_frame();
    pthread_mutex_lock(&lock);
    /* The players share the screen: they all have a controller. */
    if (splitscreen_players() > 1) fingers[0].down = fingers[1].down = fingers[0].tapped = fingers[1].tapped = false;
    bool down = fingers[0].down || fingers[0].tapped, second = fingers[1].down || fingers[1].tapped;
    int now_x = fingers[0].x, now_y = fingers[0].y;
    fingers[0].tapped = fingers[1].tapped = false;
    pthread_mutex_unlock(&lock);
    if (escape && --escape == 0) port_key(SDL_SCANCODE_ESCAPE, false);
    if (!down && state == NONE) return;

    int width = 1920, height = 1080;
    SDL_GetWindowSize(SDL_GetMouseFocus(), &width, &height);
    int slop = height / 40;
    if (down) {
        x = now_x;
        y = now_y;
    }
    bool moved = abs(x - start_x) > slop || abs(y - start_y) > slop;
    uint32_t now = SDL_GetTicks();

    if (second && (state == AIM || state == WAIT)) {
        /* Before the first finger has done anything. */
        port_key(SDL_SCANCODE_ESCAPE, true);
        escape = 3;
        state = IGNORE;
        return;
    }
    switch (state) {
        case NONE:
            start_x = x;
            start_y = y;
            since = now;
            frames = 0;
            world = game_in_world();
            state = AIM;
            press(0);
            break;
        case AIM: /* the pointer is there, the game takes notice */
            if (world && moved && start_x < width / 2) {
                state = WALK;
            } else if (++frames >= AIM_FRAMES) {
                state = WAIT;
            }
            break;
        case WAIT: /* a tap, a long press or a movement? */
            if (!down) {
                x = start_x;
                y = start_y;
                button = world ? fitting_button() : SDL_BUTTON_LMASK;
                press(button);
                frames = 0;
                state = CLICK;
            } else if (moved) {
                if (world && start_x < width / 2) {
                    state = WALK;
                } else {
                    button = SDL_BUTTON_LMASK;
                    press(button);
                    state = HOLD;
                }
            } else if (now - since >= (world ? TAP : LONG_PRESS)) {
                button = world ? fitting_button() : SDL_BUTTON_RMASK;
                press(button);
                state = HOLD;
            }
            break;
        case HOLD:
            press(down ? button : 0);
            if (!down) state = NONE;
            break;
        case CLICK:
            if (++frames >= CLICK_FRAMES) {
                press(0);
                state = NONE;
            }
            break;
        case WALK:
            if (down) {
                walk(height / 8);
            } else {
                port_stick(0, 0);
                state = NONE;
            }
            break;
        case IGNORE:
            if (!down && !second) state = NONE;
            break;
    }
}
