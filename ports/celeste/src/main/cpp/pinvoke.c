/* Where the game's native libraries are: SDL2 and FNA3D are part of this library, FMOD is next to
 * it, and what fmod.c and steam.c define comes first. */
#define _GNU_SOURCE
#include <dlfcn.h>
#include <stdio.h>
#include <string.h>

#include "port.h"

static void *self(void) {
    static void *handle;
    Dl_info info;
    if (!handle && dladdr((void *)self, &info)) handle = dlopen(info.dli_fname, RTLD_NOW);
    return handle;
}

const void *port_pinvoke(const char *library, const char *entry) {
    static const char *ours[] = {"SDL2", "FNA3D", "fmod", "fmodstudio", "fmod_SDL", "CSteamworks"};
    bool known = false;
    for (size_t i = 0; library && entry && i < sizeof(ours) / sizeof(ours[0]); i++)
        known |= strcmp(library, ours[i]) == 0;
    if (!known) return NULL;
    char name[256];
    snprintf(name, sizeof(name), "port_%s", entry);
    const void *found = dlsym(self(), name);
    /* dlsym on a handle also searches the libraries it is linked to, FMOD among them. */
    return found ? found : dlsym(self(), entry);
}
