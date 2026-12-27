/* Starts .NET's Mono runtime inside the app and runs the player's own Celeste.exe on it. */
#define _GNU_SOURCE
#include <dirent.h>
#include <jni.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>

#include <mono/jit/jit.h>
#include <mono/jit/mono-private-unstable.h>
#include <mono/metadata/assembly.h>
#include <mono/metadata/appdomain.h>
#include <mono/metadata/class.h>
#include <mono/metadata/metadata.h>
#include <mono/metadata/mono-debug.h>
#include <mono/metadata/profiler.h>

#include "host.h"
#include "pinvoke.h"
#include "port.h"

static JavaVM *vm;

/* ---- .NET ---- */

/* Adds the assemblies of a folder to a list of the form path:path:... */
static char *add_assemblies(char *list, const char *folder) {
    size_t used = strlen(list), size = used + 1;
    DIR *dir = opendir(folder);
    for (struct dirent *entry; dir && (entry = readdir(dir));) {
        size_t length = strlen(entry->d_name);
        if (length < 5 || strcmp(entry->d_name + length - 4, ".dll") != 0) continue;
        size_t needed = used + strlen(folder) + length + 3;
        if (needed > size) list = realloc(list, size = needed * 2);
        used += sprintf(list + used, "%s%s/%s", used ? ":" : "", folder, entry->d_name);
    }
    if (dir) closedir(dir);
    return list;
}

/* Gives a method another body, in memory and before it is first used. */
static void replace_method(MonoImage *image, const char *space, const char *type, const char *name, int parameters,
                           const unsigned char *il, size_t length) {
    MonoClass *class = mono_class_from_name(image, space, type);
    MonoMethod *method = class ? mono_class_get_method_from_name(class, name, parameters) : NULL;
    MonoMethodHeader *header = method ? mono_method_get_header(method) : NULL;
    bool done = false;
    if (header) {
        uint32_t size = 0;
        unsigned char *code = (unsigned char *)mono_method_header_get_code(header, &size, NULL);
        uintptr_t page = (uintptr_t)code & ~((uintptr_t)getpagesize() - 1);
        done = size >= length &&
               mprotect((void *)page, (uintptr_t)code + length - page, PROT_READ | PROT_WRITE) == 0;
        if (done) memcpy(code, il, length);
        mono_metadata_free_mh(header);
    }
    if (!done) fprintf(stderr, "%s.%s was not changed\n", type, name);
}

/* FMOD only works on threads that Java knows. The game also uses it on threads of .NET. */
static pthread_key_t attached;

static void detach_thread(void *value) {
    (void)value;
    (*vm)->DetachCurrentThread(vm);
}

static void thread_started(MonoProfiler *profiler, uintptr_t id) {
    JNIEnv *env;
    (void)profiler, (void)id;
    if (!vm || (*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) == JNI_OK) return;
    if ((*vm)->AttachCurrentThreadAsDaemon(vm, &env, NULL) == JNI_OK) pthread_setspecific(attached, env);
}

int port_main(void) {
    char override[24], base[1024], exe[1024], game_dir[1000];
    const char *dotnet_dir = getenv("EMUGO_DOTNET"), *library_dir = getenv("EMUGO_LIBRARIES");
    vm = port_vm();
    if (!getcwd(game_dir, sizeof(game_dir))) return -1;
    snprintf(override, sizeof(override), "%p", (void *)port_pinvoke);
    snprintf(base, sizeof(base), "%s/", game_dir);
    snprintf(exe, sizeof(exe), "%s/Celeste.exe", game_dir);
    const char *keys[] = {"TRUSTED_PLATFORM_ASSEMBLIES", "APP_CONTEXT_BASE_DIRECTORY", "APP_PATHS",
                          "NATIVE_DLL_SEARCH_DIRECTORIES", "PINVOKE_OVERRIDE", "RUNTIME_IDENTIFIER",
                          "System.Globalization.Invariant", "System.Globalization.PredefinedCulturesOnly"};
    const char *values[] = {add_assemblies(add_assemblies(strdup(""), dotnet_dir), game_dir), base, game_dir, library_dir, override, "android-arm64", "true", "false"};
    if (monovm_initialize(sizeof(keys) / sizeof(keys[0]), keys, values) != 0) {
        fprintf(stderr, "monovm_initialize failed\n");
        return -1;
    }
    mono_set_signal_chaining(true); /* Android's own runtime uses signals, too */
    mono_debug_init(MONO_DEBUG_FORMAT_MONO);
    pthread_key_create(&attached, detach_thread);
    mono_profiler_set_thread_started_callback(mono_profiler_create(NULL), thread_started);
    MonoDomain *domain = mono_jit_init("celeste");
    if (!domain) return -1;
    /* The game asks for short garbage collections, which Mono answers with an exception: let it
     * return "Succeeded" (0). */
    replace_method(mono_get_corlib(), "System.Runtime", "GCSettings", "SetGCLatencyMode", 1,
                   (const unsigned char[]){0x16 /* ldc.i4.0 */, 0x2a /* ret */}, 2);
    MonoImageOpenStatus status = MONO_IMAGE_OK;
    MonoAssembly *assembly = mono_assembly_open(exe, &status);
    if (!assembly) {
        fprintf(stderr, "Cannot open %s (%d)\n", exe, status);
        return -1;
    }
    /* It would open its error log in an editor, and crash as there is none. The app shows it. */
    replace_method(mono_assembly_get_image(assembly), "Monocle", "ErrorLog", "Open", 0,
                   (const unsigned char[]){0x2a /* ret */}, 1);
    char *args[] = {exe, NULL};
    return mono_jit_exec(domain, assembly, 1, args);
}
