/* Where the game's native libraries are: SDL2 and FNA3D are part of this library, FMOD is next to
 * it, and what fmod.c and steam.c define comes first. */
#include <string.h>

#include "dotnet.h"

const void *port_pinvoke(const char *library, const char *entry) {
    static const char *ours[] = {"SDL2", "FNA3D", "fmod", "fmodstudio", "fmod_SDL", "CSteamworks"};
    for (size_t i = 0; library && entry && i < sizeof(ours) / sizeof(ours[0]); i++)
        if (strcmp(library, ours[i]) == 0) return port_symbol(entry);
    return NULL;
}
