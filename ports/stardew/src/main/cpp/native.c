/* The native libraries the game brings for a PC, and what takes their place here. MonoGame looks
 * for SDL and OpenAL with dlopen and dlsym, which this answers: SDL is part of this library, OpenAL
 * is next to it. There is no Steam, which the game copes with. */
#include <dlfcn.h>
#include <signal.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "AL/alc.h"
#include "dotnet.h"
#include "lz4.h"
#include "port.h"
#include "stardew.h"

/* ---- Sound ---- */

static void *openal;
static ALCdevice *device;
static ALCdevice *(*open_device)(const char *name);
static void (*pause_device)(ALCdevice *), (*resume_device)(ALCdevice *);

static void *load_openal(void) {
    if (openal) return openal;
    char path[1024];
    snprintf(path, sizeof(path), "%s/libopenal.so", getenv("EMUGO_LIBRARIES"));
    openal = dlopen(path, RTLD_NOW);
    if (!openal) {
        fprintf(stderr, "%s\n", dlerror());
        return NULL;
    }
    *(void **)&open_device = dlsym(openal, "alcOpenDevice");
    *(void **)&pause_device = dlsym(openal, "alcDevicePauseSOFT");
    *(void **)&resume_device = dlsym(openal, "alcDeviceResumeSOFT");
    return openal;
}

/* The game passes an empty name where NULL would mean the default. */
static ALCdevice *remember_device(const char *name) {
    device = open_device(name && *name ? name : NULL);
    if (!device) fprintf(stderr, "No sound output\n");
    return device;
}

void port_audio_pause(bool paused) {
    if (!device || !pause_device || !resume_device) return;
    if (paused) pause_device(device);
    else resume_device(device);
}

/* The game can close a device that stands still. */
void port_audio_end(void) { port_audio_pause(true); }

/* ---- dlopen and dlsym, as MonoGame uses them ---- */

static void *find_library(const char *path, int flags) {
    const char *name = strrchr(path, '/');
    name = name ? name + 1 : path;
    if (strncmp(name, "libSDL2", 7) == 0) return port_self();
    if (strncmp(name, "libopenal", 9) == 0) return load_openal();
    return dlopen(path, flags);
}

static void *find_function(void *library, const char *name) {
    if (library && library == port_self())
        return strcmp(name, "SDL_GL_GetProcAddress") == 0 ? (void *)gl_function : port_symbol(name);
    if (library && library == openal && strcmp(name, "alcOpenDevice") == 0) return (void *)remember_device;
    return dlsym(library, name);
}

/* ---- LZ4, for multiplayer; the game uses a library made for Java ---- */

static int lz4_bound(void *env, void *class, int size) {
    (void)env, (void)class;
    return LZ4_compressBound(size);
}

static int lz4_compress(void *env, void *class, const char *in, char *out, int size, int capacity) {
    (void)env, (void)class;
    return LZ4_compress_default(in, out, size, capacity);
}

static int lz4_decompress(void *env, void *class, const char *in, char *out, int size, int capacity) {
    (void)env, (void)class;
    return LZ4_decompress_safe(in, out, size, capacity);
}

/* ---- The end ---- */

/* The game ends by killing its own process, which would take the app with it before the saves are
 * written back. Without that it returns from Main like others. */
static int32_t send_signal(int32_t pid, int32_t number) {
    if (pid == getpid() && number == SIGKILL) return 0;
    return kill(pid, number);
}

/* ---- Playing together ---- */

/* The players of a split screen reach the game through the network, and are refused unless it can
 * look up this device's own name, which not every device can. */
static int32_t host_name(uint8_t *name, int32_t length) {
    return snprintf((char *)name, length, "localhost") < length ? 0 : -1;
}

const void *port_pinvoke(const char *library, const char *entry) {
    static const struct {
        const char *library, *entry;
        const void *function;
    } ours[] = {
        {"libdl.so.2", "dlopen", (void *)find_library},
        {"libdl.so.2", "dlsym", (void *)find_function},
        {"liblwjgl_lz4", "Java_org_lwjgl_util_lz4_LZ4_LZ4_1compressBound", (void *)lz4_bound},
        {"liblwjgl_lz4", "Java_org_lwjgl_util_lz4_LZ4_nLZ4_1compress_1default", (void *)lz4_compress},
        {"liblwjgl_lz4", "Java_org_lwjgl_util_lz4_LZ4_nLZ4_1decompress_1safe", (void *)lz4_decompress},
        {"libSystem.Native", "SystemNative_Kill", (void *)send_signal},
        {"libSystem.Native", "SystemNative_GetHostName", (void *)host_name},
    };
    if (!library || !entry) return NULL;
    for (size_t i = 0; i < sizeof(ours) / sizeof(ours[0]); i++)
        if (strcmp(library, ours[i].library) == 0 && strcmp(entry, ours[i].entry) == 0) return ours[i].function;
    if (strncmp(library, "libSDL2", 7) == 0) return port_symbol(entry);
    return NULL;
}
