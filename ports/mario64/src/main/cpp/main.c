/* Starts Ghostship, which is a library of its own, as SDL's Android side otherwise would. */
#include <dlfcn.h>
#include <stdio.h>
#include <stdlib.h>

#include "port.h"

/* SDL's function of this name; ours is built without SDL's Java side. Ghostship keeps its game
 * data and settings there. */
__attribute__((visibility("default"))) const char *SDL_AndroidGetExternalStoragePath(void) {
    return getenv("EMUGO_GHOSTSHIP");
}

int port_main(void) {
    void *game = dlopen("libmain.so", RTLD_NOW);
    int (*start)(int, char **) = game ? (int (*)(int, char **))dlsym(game, "SDL_main") : NULL;
    if (!start) {
        fprintf(stderr, "Ghostship: %s\n", dlerror());
        return 1;
    }
    char *arguments[] = {"ghostship", NULL};
    return start(1, arguments);
}
