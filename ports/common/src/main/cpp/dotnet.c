/* Starts .NET's Mono runtime inside the app and runs the player's own program on it. */
#define _GNU_SOURCE
#include <dirent.h>
#include <dlfcn.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>

#include <mono/jit/mono-private-unstable.h>
#include <mono/metadata/appdomain.h>
#include <mono/metadata/assembly.h>
#include <mono/metadata/class.h>
#include <mono/metadata/metadata.h>
#include <mono/metadata/mono-debug.h>

#include "dotnet.h"

static char game_dir[1000];

void *port_self(void) {
    static void *handle;
    Dl_info info;
    if (!handle && dladdr((void *)port_self, &info)) handle = dlopen(info.dli_fname, RTLD_NOW);
    return handle;
}

void *port_symbol(const char *name) {
    char own[256];
    snprintf(own, sizeof(own), "port_%s", name);
    /* dlsym on a handle also searches the libraries it is linked to. */
    void *found = dlsym(port_self(), own);
    return found ? found : dlsym(port_self(), name);
}

/* Adds the assemblies of a folder to a list of the form path:path:... One that is already there
 * stays: the runtime's own come first, and games bring older copies of them. */
static char *add_assemblies(char *list, const char *folder) {
    size_t used = strlen(list), size = used + 1;
    DIR *dir = opendir(folder);
    for (struct dirent *entry; dir && (entry = readdir(dir));) {
        size_t length = strlen(entry->d_name);
        if (length < 5 || strcmp(entry->d_name + length - 4, ".dll") != 0) continue;
        char name[300];
        snprintf(name, sizeof(name), "/%s:", entry->d_name);
        if (strstr(list, name)) continue;
        size_t needed = used + strlen(folder) + length + 3;
        if (needed > size) list = realloc(list, size = needed * 2);
        used += sprintf(list + used, "%s/%s:", folder, entry->d_name);
    }
    if (dir) closedir(dir);
    return list;
}

unsigned char *port_method_code(MonoImage *image, const char *space, const char *type, const char *name,
                                int parameters, size_t *size) {
    MonoClass *class = mono_class_from_name(image, space, type);
    MonoMethod *method = class ? mono_class_get_method_from_name(class, name, parameters) : NULL;
    MonoMethodHeader *header = method ? mono_method_get_header(method) : NULL;
    if (!header) {
        fprintf(stderr, "%s.%s was not found\n", type, name);
        return NULL;
    }
    uint32_t length = 0;
    unsigned char *code = (unsigned char *)mono_method_header_get_code(header, &length, NULL);
    uintptr_t page = (uintptr_t)code & ~((uintptr_t)getpagesize() - 1);
    bool writable = mprotect((void *)page, (uintptr_t)code + length - page, PROT_READ | PROT_WRITE) == 0;
    mono_metadata_free_mh(header);
    if (!writable) perror("mprotect");
    *size = length;
    return writable ? code : NULL;
}

void port_replace_method(MonoImage *image, const char *space, const char *type, const char *name, int parameters,
                         const unsigned char *il, size_t length) {
    size_t size = 0;
    unsigned char *code = port_method_code(image, space, type, name, parameters, &size);
    if (code && size >= length) memcpy(code, il, length);
    else fprintf(stderr, "%s.%s was not changed\n", type, name);
}

MonoDomain *port_dotnet_start(const char *name) {
    char override[24], base[1024];
    const char *dotnet_dir = getenv("EMUGO_DOTNET"), *library_dir = getenv("EMUGO_LIBRARIES");
    if (!getcwd(game_dir, sizeof(game_dir))) return NULL;
    snprintf(override, sizeof(override), "%p", (void *)port_pinvoke);
    snprintf(base, sizeof(base), "%s/", game_dir);
    const char *keys[] = {"TRUSTED_PLATFORM_ASSEMBLIES", "APP_CONTEXT_BASE_DIRECTORY", "APP_PATHS",
                          "NATIVE_DLL_SEARCH_DIRECTORIES", "PINVOKE_OVERRIDE", "RUNTIME_IDENTIFIER",
                          "System.Globalization.Invariant", "System.Globalization.PredefinedCulturesOnly"};
    char *assemblies = add_assemblies(add_assemblies(strdup(""), dotnet_dir), game_dir);
    if (*assemblies) assemblies[strlen(assemblies) - 1] = 0; /* the last colon */
    const char *values[] = {assemblies, base, game_dir,
                            library_dir, override, "android-arm64", "true", "false"};
    if (monovm_initialize(sizeof(keys) / sizeof(keys[0]), keys, values) != 0) {
        fprintf(stderr, "monovm_initialize failed\n");
        return NULL;
    }
    mono_set_signal_chaining(true); /* Android's own runtime uses signals, too */
    mono_debug_init(MONO_DEBUG_FORMAT_MONO);
    MonoDomain *domain = mono_jit_init(name);
    /* Games ask for short garbage collections, which Mono answers with an exception: let it return
     * "Succeeded" (0). */
    if (domain)
        port_replace_method(mono_get_corlib(), "System.Runtime", "GCSettings", "SetGCLatencyMode", 1,
                            (const unsigned char[]){0x16 /* ldc.i4.0 */, 0x2a /* ret */}, 2);
    return domain;
}

MonoAssembly *port_dotnet_open(const char *file) {
    char path[1200];
    snprintf(path, sizeof(path), "%s/%s", game_dir, file);
    MonoImageOpenStatus status = MONO_IMAGE_OK;
    MonoAssembly *assembly = mono_assembly_open(path, &status);
    if (!assembly) fprintf(stderr, "Cannot open %s (%d)\n", path, status);
    return assembly;
}

int port_dotnet_run(MonoDomain *domain, MonoAssembly *assembly) {
    char *args[] = {(char *)mono_image_get_filename(mono_assembly_get_image(assembly)), NULL};
    return mono_jit_exec(domain, assembly, 1, args);
}
