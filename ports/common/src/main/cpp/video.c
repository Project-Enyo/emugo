/* SDL's video driver for the port: one full-screen window on the Android surface that the
 * activity lends it, and a virtual controller fed by the activity. The game runs on its own
 * thread; whenever it shows a frame it stops here while it is paused or has no surface. */
#include "SDL_internal.h"

#include <errno.h>
#include <pthread.h>
#include <time.h>

#include "SDL.h"
#include "events/SDL_events_c.h"
#include "events/SDL_keyboard_c.h"
#include "events/SDL_mouse_c.h"
#include "events/SDL_touch_c.h"
#include "video/SDL_egl_c.h"
#include "video/SDL_sysvideo.h"

#include "port.h"

#ifndef EMUGO_OFFSCREEN
#include <android/native_window.h>
#endif

static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t changed = PTHREAD_COND_INITIALIZER;
/* Guarded by lock. Each window comes with one reference, which wanted and shown share while they
 * are the same: a game may close its window and open another on the same screen. */
static void *wanted;
static int width, height;
static bool paused, behind, quitting, idle = true, drawn;
#define AT_REST {0, 0, 0, 0, SDL_JOYSTICK_AXIS_MIN, SDL_JOYSTICK_AXIS_MIN}
static uint32_t pad_buttons[PADS];
static int16_t pad_axes[PADS][PAD_AXES] = {AT_REST, AT_REST, AT_REST, AT_REST};
static int pad_count = 1;
static bool playstation;
#define FINGER_EVENTS 64
static struct finger {
    int id, x, y;
    bool down;
} fingers[FINGER_EVENTS];
static int finger_count;

/* The game's thread only. */
static void *shown;
static EGLSurface surface = EGL_NO_SURFACE;
static SDL_GLContext context;
static SDL_Joystick *pads[PADS];
static bool pad_failed, quit_sent, focused;
static int16_t stick_x, stick_y;
static bool vulkan; /* the game draws by itself */
static void (*vulkan_release)(void *);
static void *vulkan_user;
static bool dropped; /* the surface, since the last picture */
static Uint32 last_unseen; /* picture */

static void release_window(void *window) {
#ifndef EMUGO_OFFSCREEN
    if (window) ANativeWindow_release(window);
#else
    (void)window;
#endif
}

/* Waits until the game stands still, or, if it goes on without one, has let go of the surface. But not for ever. Holds
 * the lock. Before its first picture the game is loading, and does not stop. */
static void await_idle(void) {
    if (!drawn) return;
    struct timespec until;
    clock_gettime(CLOCK_REALTIME, &until);
    until.tv_sec += 2;
    while (!idle && (paused || !behind || shown))
        if (pthread_cond_timedwait(&changed, &lock, &until) == ETIMEDOUT) return;
}

void port_window(void *window, int w, int h) {
    pthread_mutex_lock(&lock);
    void *unused = wanted != shown ? wanted /* never reached the game */
                                   : window == shown ? window /* there already */ : NULL;
    wanted = window;
    if (window) {
        width = w;
        height = h;
    }
    pthread_cond_broadcast(&changed);
    if (!window) await_idle();
    pthread_mutex_unlock(&lock);
    release_window(unused);
}

void port_pause(bool value) {
    pthread_mutex_lock(&lock);
    paused = value;
    pthread_cond_broadcast(&changed);
    if (value) await_idle();
    pthread_mutex_unlock(&lock);
}

void port_behind_menu(bool value) {
    pthread_mutex_lock(&lock);
    behind = value && !vulkan;
    pthread_cond_broadcast(&changed);
    pthread_mutex_unlock(&lock);
}

void port_quit(void) {
    pthread_mutex_lock(&lock);
    quitting = true;
    pthread_cond_broadcast(&changed);
    pthread_mutex_unlock(&lock);
}

void port_ended(void) {
    pthread_mutex_lock(&lock);
    idle = true;
    pthread_cond_broadcast(&changed);
    pthread_mutex_unlock(&lock);
}

void port_pad_of(int pad, uint32_t buttons, const int16_t axes[PAD_AXES]) {
    if (pad < 0 || pad >= PADS) return;
    pthread_mutex_lock(&lock);
    pad_buttons[pad] = buttons;
    SDL_memcpy(pad_axes[pad], axes, sizeof(pad_axes[pad]));
    if (pad >= pad_count) pad_count = pad + 1;
    pthread_mutex_unlock(&lock);
}

void port_pad(uint32_t buttons, const int16_t axes[PAD_AXES]) { port_pad_of(0, buttons, axes); }

void port_playstation_prompts(bool value) { playstation = value; }

/* ---- Window ---- */

static void drop_surface(_THIS) {
    if (vulkan && shown && vulkan_release) vulkan_release(vulkan_user);
    if (surface != EGL_NO_SURFACE) {
        /* The context stays current without a surface where the driver can do that. */
        SDL_EGL_MakeCurrent(_this, EGL_NO_SURFACE, NULL);
        SDL_EGL_DestroySurface(_this, surface);
        surface = EGL_NO_SURFACE;
    }
    if (shown != wanted) release_window(shown);
    shown = NULL;
    dropped = true;
}

static bool make_surface(_THIS) {
    if (vulkan) {
        shown = wanted;
        return true;
    }
#ifdef EMUGO_OFFSCREEN
    surface = SDL_EGL_CreateOffscreenSurface(_this, width, height);
#else
    surface = SDL_EGL_CreateSurface(_this, (NativeWindowType)wanted);
#endif
    shown = wanted;
    if (surface == EGL_NO_SURFACE) return false;
    if (context) {
        SDL_EGL_MakeCurrent(_this, surface, context);
        SDL_EGL_SetSwapInterval(_this, 1);
    }
    return true;
}

/* Goes on with the surface there is, or without one. Holds the lock. */
static void go_on_behind(_THIS) {
    if (shown == wanted && (wanted || last_unseen)) return;
    if (shown) drop_surface(_this);
    if (wanted) {
        if (!make_surface(_this)) SDL_Log("No surface: %s", SDL_GetError());
        last_unseen = 0;
    } else {
        SDL_EGL_MakeCurrent(_this, EGL_NO_SURFACE, context);
        last_unseen = SDL_GetTicks();
    }
    if (port_audio_quiet) port_audio_quiet(!wanted);
    pthread_cond_broadcast(&changed);
}

bool port_unseen(void) { return last_unseen != 0; }

static void end_audio(void) {
    static bool done;
    if (!done) port_audio_end();
    done = true;
}

/* Between two frames: stops while paused or without a surface, and moves to a new surface. */
static void gate(_THIS) {
    pthread_mutex_lock(&lock);
    bool ending = quitting, go_on = !paused && wanted && wanted == shown;
    if (!ending && !paused && behind) {
        go_on_behind(_this);
        go_on = true;
    }
    pthread_mutex_unlock(&lock);
    if (ending) {
        end_audio();
        return;
    }
    if (go_on) return;
    port_audio_pause(true);
    pthread_mutex_lock(&lock);
    while (!quitting) {
        if (shown && shown != wanted) drop_surface(_this);
        if (!paused && (wanted || behind)) break;
        idle = true;
        pthread_cond_broadcast(&changed);
        pthread_cond_wait(&changed, &lock);
    }
    if (!quitting) {
        idle = false;
        last_unseen = 0;
        if (port_audio_quiet) port_audio_quiet(false);
        if (behind) go_on_behind(_this);
        else if (!shown && !make_surface(_this)) SDL_Log("No surface: %s", SDL_GetError());
    } else if (surface == EGL_NO_SURFACE && context) {
        SDL_EGL_MakeCurrent(_this, EGL_NO_SURFACE, context);
    }
    ending = quitting;
    pthread_mutex_unlock(&lock);
    if (ending) end_audio();
    else port_audio_pause(false);
}

static int create_window(_THIS, SDL_Window *window) {
    pthread_mutex_lock(&lock);
    while (!wanted && !quitting) pthread_cond_wait(&changed, &lock);
    idle = false;
    bool ok = shown || quitting || make_surface(_this);
    window->x = window->y = 0;
    window->w = width;
    window->h = height;
    pthread_mutex_unlock(&lock);
    window->driverdata = window;
    return ok ? 0 : -1;
}

static void destroy_window(_THIS, SDL_Window *window) {
    pthread_mutex_lock(&lock);
    drop_surface(_this);
    pthread_mutex_unlock(&lock);
    window->driverdata = NULL;
}

/* The game may ask for a window of any size; the screen is what it gets. */
static void set_window_size(_THIS, SDL_Window *window) {}
static void set_window_fullscreen(_THIS, SDL_Window *window, SDL_VideoDisplay *display, SDL_bool on) {}
static void drawable_size(_THIS, SDL_Window *window, int *w, int *h) {
    pthread_mutex_lock(&lock);
    if (w) *w = width;
    if (h) *h = height;
    pthread_mutex_unlock(&lock);
}
static int set_display_mode(_THIS, SDL_VideoDisplay *display, SDL_DisplayMode *mode) { return 0; }

/* ---- OpenGL ES ---- */

/* Whatever the game asks for: every device has OpenGL ES 3.0, few have a desktop version. */
static void want_es3(_THIS) {
    _this->gl_config.profile_mask = SDL_GL_CONTEXT_PROFILE_ES;
    _this->gl_config.major_version = 3;
    _this->gl_config.minor_version = 0;
}

static int load_library(_THIS, const char *path) {
    want_es3(_this);
#ifdef EMUGO_OFFSCREEN
    if (SDL_EGL_LoadLibraryOnly(_this, path) != 0) return -1;
    _this->gl_config.driver_loaded++;
    int result = SDL_EGL_InitializeOffscreen(_this, 0);
    _this->gl_config.driver_loaded--;
    return result != 0 ? result : SDL_EGL_ChooseConfig(_this);
#else
    return SDL_EGL_LoadLibrary(_this, path, EGL_DEFAULT_DISPLAY, 0);
#endif
}

static SDL_GLContext create_context(_THIS, SDL_Window *window) {
    want_es3(_this);
    return context = SDL_EGL_CreateContext(_this, surface);
}

static int make_current(_THIS, SDL_Window *window, SDL_GLContext value) {
    return SDL_EGL_MakeCurrent(_this, window ? surface : EGL_NO_SURFACE, value);
}

static void delete_context(_THIS, SDL_GLContext value) {
    if (value == context) context = NULL;
    SDL_EGL_DeleteContext(_this, value);
}

static void after_picture(_THIS) {
    if (!drawn) {
        pthread_mutex_lock(&lock);
        drawn = true;
        pthread_mutex_unlock(&lock);
        if (port_drawn) port_drawn();
    }
    gate(_this);
}

static int swap_window(_THIS, SDL_Window *window) {
    int result = surface != EGL_NO_SURFACE ? SDL_EGL_SwapBuffers(_this, surface) : 0;
    if (last_unseen) { /* nothing else makes it wait for the next picture */
        Uint32 now = SDL_GetTicks(), due = last_unseen + 16;
        if (due > now) SDL_Delay(due - now);
        last_unseen = SDL_GetTicks();
    }
    after_picture(_this);
    return result;
}

/* ---- Vulkan ---- */

void port_vulkan(void) { vulkan = true; }

void *port_screen(void) { return shown; }

bool port_presented(void (*release)(void *), void *user) {
    vulkan_release = release;
    vulkan_user = user;
    void *before = shown;
    dropped = false;
    after_picture(SDL_GetVideoDevice());
    vulkan_release = NULL; /* the game may be gone by the time its window closes */
    return shown && (dropped || shown != before);
}

/* ---- Events ---- */

static int rumble(void *userdata, Uint16 low, Uint16 high) {
    port_rumble((int)(intptr_t)userdata, low, high);
    return 0;
}

static void attach_pad(int number) {
    SDL_VirtualJoystickDesc desc;
    SDL_zero(desc);
    desc.version = SDL_VIRTUAL_JOYSTICK_DESC_VERSION;
    desc.type = SDL_JOYSTICK_TYPE_GAMECONTROLLER;
    desc.naxes = PAD_AXES;
    desc.nbuttons = SDL_CONTROLLER_BUTTON_DPAD_RIGHT + 1;
    desc.vendor_id = playstation ? 0x054c : 0x045e;
    desc.product_id = playstation ? 0x05c4 : 0x028e;
    desc.name = "EmuGo!";
    desc.Rumble = rumble;
    desc.userdata = (void *)(intptr_t)number;
    int index = SDL_JoystickAttachVirtualEx(&desc);
    pads[number] = index < 0 ? NULL : SDL_JoystickOpen(index);
    if (!pads[number]) {
        pad_failed = true;
        SDL_Log("No controller: %s", SDL_GetError());
    }
}

void port_mouse(int x, int y, uint32_t buttons) {
    SDL_Window *window = SDL_GetMouseFocus();
    int old_x, old_y;
    uint32_t old = SDL_GetMouseState(&old_x, &old_y);
    if (x != old_x || y != old_y) SDL_SendMouseMotion(window, 0, 0, x, y);
    for (int i = SDL_BUTTON_LEFT; i <= SDL_BUTTON_RIGHT; i++)
        if ((buttons ^ old) & SDL_BUTTON(i))
            SDL_SendMouseButton(window, 0, buttons & SDL_BUTTON(i) ? SDL_PRESSED : SDL_RELEASED, i);
}

void port_key(int scancode, bool down) { SDL_SendKeyboardKey(down ? SDL_PRESSED : SDL_RELEASED, scancode); }

void port_stick(int16_t x, int16_t y) {
    stick_x = x;
    stick_y = y;
}

void port_finger(int id, bool down, int x, int y) {
    if (port_touch) {
        port_touch(id, down, x, y);
        return;
    }
    pthread_mutex_lock(&lock);
    int i = finger_count;
    /* Only the newest of several movements counts. */
    if (down)
        while (i > 0 && fingers[i - 1].id != id) i--;
    if (down && i > 0 && fingers[i - 1].down) i--;
    else i = finger_count;
    if (i == FINGER_EVENTS) i--; /* the game is loading */
    fingers[i] = (struct finger){id, x, y, down};
    if (i >= finger_count) finger_count = i + 1;
    pthread_mutex_unlock(&lock);
}

static void send_fingers(SDL_Window *window) {
    struct finger events[FINGER_EVENTS];
    pthread_mutex_lock(&lock);
    int count = finger_count;
    SDL_memcpy(events, fingers, count * sizeof(events[0]));
    finger_count = 0;
    pthread_mutex_unlock(&lock);
    if (!count || !window) return;
    if (SDL_AddTouch(1, SDL_TOUCH_DEVICE_DIRECT, "EmuGo!") < 0) return;
    for (int i = 0; i < count; i++) {
        float x = (float)events[i].x / window->w, y = (float)events[i].y / window->h;
        SDL_Touch *touch = SDL_GetTouch(1);
        bool known = false;
        for (int n = 0; touch && n < touch->num_fingers; n++) known |= touch->fingers[n]->id == events[i].id;
        if (events[i].down && known) SDL_SendTouchMotion(1, events[i].id, window, x, y, 1);
        else if (events[i].down != known) SDL_SendTouch(1, events[i].id, window, events[i].down, x, y, 1);
    }
}

static void pump_events(_THIS) {
    send_fingers(_this->windows);
    if (port_frame && _this->windows) {
        if (!focused) {
            focused = true;
            SDL_SetMouseFocus(_this->windows);
            SDL_SetKeyboardFocus(_this->windows);
        }
        port_frame();
    }
    pthread_mutex_lock(&lock);
    int count = pad_count;
    uint32_t buttons[PADS];
    int16_t axes[PADS][PAD_AXES];
    SDL_memcpy(buttons, pad_buttons, sizeof(buttons));
    SDL_memcpy(axes, pad_axes, sizeof(axes));
    bool quit = quitting && !quit_sent;
    pthread_mutex_unlock(&lock);
    if (port_pads) port_pads(buttons, axes);
    if (abs(axes[0][0]) < 8000 && abs(axes[0][1]) < 8000 && (stick_x || stick_y)) {
        axes[0][0] = stick_x;
        axes[0][1] = stick_y;
    }
    for (int n = 0; n < count; n++) {
        if (!pads[n] && !pad_failed && SDL_WasInit(SDL_INIT_GAMECONTROLLER)) attach_pad(n);
        if (!pads[n]) break;
        for (int i = 0; i < PAD_AXES; i++) SDL_JoystickSetVirtualAxis(pads[n], i, axes[n][i]);
        for (int i = 0; i <= SDL_CONTROLLER_BUTTON_DPAD_RIGHT; i++)
            SDL_JoystickSetVirtualButton(pads[n], i, (buttons[n] >> i) & 1);
    }
    if (quit) {
        quit_sent = true;
        SDL_SendQuit();
    }
}

/* ---- Driver ---- */

static int video_init(_THIS) {
    SDL_DisplayMode mode;
    SDL_zero(mode);
    pthread_mutex_lock(&lock);
    while (!wanted && !quitting) pthread_cond_wait(&changed, &lock);
    mode.w = width ? width : 1920;
    mode.h = height ? height : 1080;
    pthread_mutex_unlock(&lock);
    mode.format = SDL_PIXELFORMAT_RGB888;
    mode.refresh_rate = 60;
    if (SDL_AddBasicVideoDisplay(&mode) < 0) return -1;
    SDL_AddDisplayMode(&_this->displays[0], &mode);
    return 0;
}

static void video_quit(_THIS) {}
static void delete_device(SDL_VideoDevice *device) { SDL_free(device); }

static SDL_VideoDevice *create_device(void) {
    SDL_VideoDevice *device = SDL_calloc(1, sizeof(*device));
    if (!device) return NULL;
    device->VideoInit = video_init;
    device->VideoQuit = video_quit;
    device->SetDisplayMode = set_display_mode;
    device->PumpEvents = pump_events;
    device->CreateSDLWindow = create_window;
    device->DestroyWindow = destroy_window;
    device->SetWindowSize = set_window_size;
    device->SetWindowFullscreen = set_window_fullscreen;
    device->GL_LoadLibrary = load_library;
    device->GL_UnloadLibrary = SDL_EGL_UnloadLibrary;
    device->GL_GetProcAddress = SDL_EGL_GetProcAddress;
    device->GL_CreateContext = create_context;
    device->GL_MakeCurrent = make_current;
    device->GL_DeleteContext = delete_context;
    device->GL_GetDrawableSize = drawable_size;
    device->GL_SetSwapInterval = SDL_EGL_SetSwapInterval;
    device->GL_GetSwapInterval = SDL_EGL_GetSwapInterval;
    device->GL_SwapWindow = swap_window;
    device->free = delete_device;
    return device;
}

/* SDL_video.c looks for it under this name. */
VideoBootStrap OFFSCREEN_bootstrap = {"emugo", "EmuGo! port screen", create_device, NULL};
