/* wipeout-rewrite's platform layer (src/platform.h) for EmuGo!: like its own platform_sdl.c, with
 * the folders EmuGo! gives it, and with the left stick and the triggers in use from the start. */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#include "SDL.h"

#include "input.h"
#include "platform.h"
#include "system.h"
#include "utils.h"

#include "port.h"

static SDL_Window *window;
static SDL_AudioDeviceID audio;
static SDL_GameController *gamepad;
static void (*mix)(float *buffer, uint32_t len);
static bool wants_to_exit;
static char path[1024];

/* ---- Input ---- */

static const struct {
    uint8_t from;
    button_t to;
} BUTTONS[] = {
    {SDL_CONTROLLER_BUTTON_A, INPUT_GAMEPAD_A},
    {SDL_CONTROLLER_BUTTON_B, INPUT_GAMEPAD_B},
    {SDL_CONTROLLER_BUTTON_X, INPUT_GAMEPAD_X},
    {SDL_CONTROLLER_BUTTON_Y, INPUT_GAMEPAD_Y},
    {SDL_CONTROLLER_BUTTON_BACK, INPUT_GAMEPAD_SELECT},
    {SDL_CONTROLLER_BUTTON_START, INPUT_GAMEPAD_START},
    {SDL_CONTROLLER_BUTTON_LEFTSTICK, INPUT_GAMEPAD_L_STICK_PRESS},
    {SDL_CONTROLLER_BUTTON_RIGHTSTICK, INPUT_GAMEPAD_R_STICK_PRESS},
};
#define BUTTON_COUNT (sizeof(BUTTONS) / sizeof(BUTTONS[0]))

static float axis(SDL_GameControllerAxis which) { return SDL_GameControllerGetAxis(gamepad, which) / 32767.f; }
static float pressed(SDL_GameControllerButton which) { return SDL_GameControllerGetButton(gamepad, which); }

/* The game remembers what is held, and takes each call as news. */
static void set(button_t button, float value) {
    static float last[INPUT_BUTTON_MAX];
    if (last[button] == value) return;
    last[button] = value;
    input_set_button_state(button, value);
}

/* The game's own settings know one button per action, so the stick acts as an analog D-pad and the
 * triggers as the shoulder buttons. */
static void read_gamepad(void) {
    if (!gamepad) return;
    for (size_t i = 0; i < BUTTON_COUNT; i++) set(BUTTONS[i].to, pressed(BUTTONS[i].from));
    float x = axis(SDL_CONTROLLER_AXIS_LEFTX), y = axis(SDL_CONTROLLER_AXIS_LEFTY);
    set(INPUT_GAMEPAD_DPAD_LEFT, max(pressed(SDL_CONTROLLER_BUTTON_DPAD_LEFT), -min(x, 0.f)));
    set(INPUT_GAMEPAD_DPAD_RIGHT, max(pressed(SDL_CONTROLLER_BUTTON_DPAD_RIGHT), max(x, 0.f)));
    set(INPUT_GAMEPAD_DPAD_UP, max(pressed(SDL_CONTROLLER_BUTTON_DPAD_UP), -min(y, 0.f)));
    set(INPUT_GAMEPAD_DPAD_DOWN, max(pressed(SDL_CONTROLLER_BUTTON_DPAD_DOWN), max(y, 0.f)));
    set(INPUT_GAMEPAD_L_SHOULDER,
        max(pressed(SDL_CONTROLLER_BUTTON_LEFTSHOULDER), axis(SDL_CONTROLLER_AXIS_TRIGGERLEFT)));
    set(INPUT_GAMEPAD_R_SHOULDER,
        max(pressed(SDL_CONTROLLER_BUTTON_RIGHTSHOULDER), axis(SDL_CONTROLLER_AXIS_TRIGGERRIGHT)));
    float rx = axis(SDL_CONTROLLER_AXIS_RIGHTX), ry = axis(SDL_CONTROLLER_AXIS_RIGHTY);
    set(INPUT_GAMEPAD_R_STICK_LEFT, -min(rx, 0.f));
    set(INPUT_GAMEPAD_R_STICK_RIGHT, max(rx, 0.f));
    set(INPUT_GAMEPAD_R_STICK_UP, -min(ry, 0.f));
    set(INPUT_GAMEPAD_R_STICK_DOWN, max(ry, 0.f));
}

static void pump_events(void) {
    SDL_Event event;
    while (SDL_PollEvent(&event)) {
        if (event.type == SDL_QUIT) wants_to_exit = true;
        else if (event.type == SDL_CONTROLLERDEVICEADDED && !gamepad)
            gamepad = SDL_GameControllerOpen(event.cdevice.which);
    }
    read_gamepad();
}

/* ---- What the game asks for ---- */

void platform_exit(void) { wants_to_exit = true; }

vec2i_t platform_screen_size(void) {
    int width, height;
    SDL_GL_GetDrawableSize(window, &width, &height);
    return vec2i(width, height);
}

double platform_now(void) {
    return (double)SDL_GetPerformanceCounter() / (double)SDL_GetPerformanceFrequency();
}

/* It always fills the screen. */
bool platform_get_fullscreen(void) { return true; }
void platform_set_fullscreen(bool fullscreen) { (void)fullscreen; }

static void fill_audio(void *userdata, uint8_t *stream, int len) {
    (void)userdata;
    if (mix) mix((float *)stream, len / sizeof(float));
    else memset(stream, 0, len);
}

void platform_set_audio_mix_cb(void (*callback)(float *buffer, uint32_t len)) {
    mix = callback;
    SDL_PauseAudioDevice(audio, 0);
}

/* The game runs in the folder above its files, so their names are paths already. */
bool platform_asset_exists(const char *name) { return access(name, R_OK) == 0; }
FILE *platform_open_asset(const char *name, const char *mode) { return fopen(name, mode); }
uint8_t *platform_load_asset(const char *name, uint32_t *bytes_read) { return file_load(name, bytes_read); }

static const char *save_path(const char *name) {
    snprintf(path, sizeof(path), "%s/%s", getenv("EMUGO_SAVES"), name);
    return path;
}

uint8_t *platform_load_userdata(const char *name, uint32_t *bytes_read) {
    *bytes_read = 0;
    return access(save_path(name), R_OK) == 0 ? file_load(path, bytes_read) : NULL;
}

/* A new file takes the old one's place, so that a crash cannot leave half a save. */
uint32_t platform_store_userdata(const char *name, void *bytes, int32_t len) {
    char part[sizeof(path) + 8];
    snprintf(part, sizeof(part), "%s.part", save_path(name));
    FILE *file = fopen(part, "wb");
    if (!file) return 0;
    bool written = fwrite(bytes, 1, len, file) == (size_t)len;
    written = fclose(file) == 0 && written;
    if (written && rename(part, path) == 0) return len;
    unlink(part);
    return 0;
}

/* ---- */

int port_main(void) {
    if (chdir(getenv("EMUGO_ROOT")) != 0) {
        perror("EMUGO_ROOT");
        return 1;
    }
    if (SDL_Init(SDL_INIT_VIDEO | SDL_INIT_AUDIO | SDL_INIT_GAMECONTROLLER) != 0) {
        fprintf(stderr, "SDL: %s\n", SDL_GetError());
        return 1;
    }
    SDL_AudioSpec wanted = {.freq = 44100, .format = AUDIO_F32SYS, .channels = 2, .samples = 1024,
                            .callback = fill_audio};
    audio = SDL_OpenAudioDevice(NULL, 0, &wanted, NULL, 0);
    if (!audio) fprintf(stderr, "No sound: %s\n", SDL_GetError());
    window = SDL_CreateWindow("wipEout", 0, 0, 1280, 720, SDL_WINDOW_OPENGL);
    SDL_GLContext context = window ? SDL_GL_CreateContext(window) : NULL;
    if (!context) {
        fprintf(stderr, "No screen: %s\n", SDL_GetError());
        return 1;
    }
    SDL_GL_SetSwapInterval(1);
    system_init();
    while (!wants_to_exit) {
        pump_events();
        system_update();
        SDL_GL_SwapWindow(window);
    }
    SDL_CloseAudioDevice(audio);
    system_cleanup();
    SDL_GL_DeleteContext(context);
    SDL_DestroyWindow(window);
    SDL_Quit();
    return 0;
}
