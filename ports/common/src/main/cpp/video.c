/* SDL's video driver for the port: one full-screen window on the Android surface that the
 * activity lends it, and a virtual controller fed by the activity. The game runs on its own
 * thread; whenever it shows a frame it stops here while it is paused or has no surface. */
#include "SDL_internal.h"

#include <errno.h>
#include <pthread.h>
#include <time.h>

#include "SDL.h"
#include "events/SDL_events_c.h"
#include "video/SDL_egl_c.h"
#include "video/SDL_sysvideo.h"

#include "port.h"

#ifndef EMUGO_OFFSCREEN
#include <android/native_window.h>
#endif

static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t changed = PTHREAD_COND_INITIALIZER;
/* Guarded by lock. */
static void *wanted;
static int width, height;
static bool paused, quitting, idle = true;
static uint32_t pad_buttons;
static int16_t pad_axes[PAD_AXES] = {0, 0, 0, 0, SDL_JOYSTICK_AXIS_MIN, SDL_JOYSTICK_AXIS_MIN};
static bool playstation;

/* The game's thread only. */
static void *shown;
static EGLSurface surface = EGL_NO_SURFACE;
static SDL_GLContext context;
static SDL_Joystick *pad;
static bool pad_failed, quit_sent;

static void release_window(void *window) {
#ifndef EMUGO_OFFSCREEN
    if (window) ANativeWindow_release(window);
#else
    (void)window;
#endif
}

/* Waits until the game stands still, but not for ever: it may be loading. Holds the lock. */
static void await_idle(void) {
    struct timespec until;
    clock_gettime(CLOCK_REALTIME, &until);
    until.tv_sec += 2;
    while (!idle)
        if (pthread_cond_timedwait(&changed, &lock, &until) == ETIMEDOUT) return;
}

void port_window(void *window, int w, int h) {
    pthread_mutex_lock(&lock);
    void *unused = wanted != shown ? wanted : NULL; /* never reached the game */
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

void port_pad(uint32_t buttons, const int16_t axes[PAD_AXES]) {
    pthread_mutex_lock(&lock);
    pad_buttons = buttons;
    SDL_memcpy(pad_axes, axes, sizeof(pad_axes));
    pthread_mutex_unlock(&lock);
}

void port_playstation_prompts(bool value) { playstation = value; }

/* ---- Window ---- */

static void drop_surface(_THIS) {
    if (surface != EGL_NO_SURFACE) {
        /* The context stays current without a surface where the driver can do that. */
        SDL_EGL_MakeCurrent(_this, EGL_NO_SURFACE, NULL);
        SDL_EGL_DestroySurface(_this, surface);
        surface = EGL_NO_SURFACE;
    }
    release_window(shown);
    shown = NULL;
}

static bool make_surface(_THIS) {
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

/* Between two frames: stops while paused or without a surface, and moves to a new surface. */
static void gate(_THIS) {
    pthread_mutex_lock(&lock);
    if (quitting || (!paused && wanted && wanted == shown)) {
        pthread_mutex_unlock(&lock);
        return;
    }
    pthread_mutex_unlock(&lock);
    port_audio_pause(true);
    pthread_mutex_lock(&lock);
    while (!quitting) {
        if (shown && shown != wanted) drop_surface(_this);
        if (!paused && wanted) break;
        idle = true;
        pthread_cond_broadcast(&changed);
        pthread_cond_wait(&changed, &lock);
    }
    if (!quitting) {
        idle = false;
        if (!shown && !make_surface(_this)) SDL_Log("No surface: %s", SDL_GetError());
    } else if (surface == EGL_NO_SURFACE && context) {
        SDL_EGL_MakeCurrent(_this, EGL_NO_SURFACE, context);
    }
    pthread_mutex_unlock(&lock);
    port_audio_pause(false);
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
    *w = width;
    *h = height;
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

static int swap_window(_THIS, SDL_Window *window) {
    int result = surface != EGL_NO_SURFACE ? SDL_EGL_SwapBuffers(_this, surface) : 0;
    gate(_this);
    return result;
}

/* ---- Events ---- */

static int rumble(void *userdata, Uint16 low, Uint16 high) {
    port_rumble(low, high);
    return 0;
}

static void attach_pad(void) {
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
    int index = SDL_JoystickAttachVirtualEx(&desc);
    pad = index < 0 ? NULL : SDL_JoystickOpen(index);
    if (!pad) {
        pad_failed = true;
        SDL_Log("No controller: %s", SDL_GetError());
    }
}

static void pump_events(_THIS) {
    if (!pad && !pad_failed && SDL_WasInit(SDL_INIT_GAMECONTROLLER)) attach_pad();
    pthread_mutex_lock(&lock);
    uint32_t buttons = pad_buttons;
    int16_t axes[PAD_AXES];
    SDL_memcpy(axes, pad_axes, sizeof(axes));
    bool quit = quitting && !quit_sent;
    pthread_mutex_unlock(&lock);
    if (pad) {
        for (int i = 0; i < PAD_AXES; i++) SDL_JoystickSetVirtualAxis(pad, i, axes[i]);
        for (int i = 0; i <= SDL_CONTROLLER_BUTTON_DPAD_RIGHT; i++)
            SDL_JoystickSetVirtualButton(pad, i, (buttons >> i) & 1);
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
