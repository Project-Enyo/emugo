/* Starts .NET's Mono runtime inside the app and runs the player's own Celeste.exe on it. */
#define _GNU_SOURCE
#include <android/log.h>
#include <android/native_window_jni.h>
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

#include "port.h"

#define TAG "EmuGo-Celeste"
#define JNI(name) Java_org_emugo_port_celeste_CelesteActivity_##name

static JavaVM *vm;
static jclass activity;
static jmethodID on_ended, on_rumble;
static char *dotnet_dir, *game_dir, *library_dir;

/* ---- Output of the game and of .NET: to the system log and to a file for bug reports ---- */

static void *copy_output(void *arg) {
    int *fds = arg;
    char line[1024];
    size_t used = 0, n;
    while ((n = read(fds[0], line + used, 1)) == 1) {
        if (fds[1] >= 0) write(fds[1], line + used, 1);
        if (line[used] == '\n' || used == sizeof(line) - 2) {
            line[line[used] == '\n' ? used : used + 1] = 0;
            __android_log_write(ANDROID_LOG_INFO, TAG, line);
            used = 0;
        } else {
            used++;
        }
    }
    return NULL;
}

static void redirect_output(const char *path) {
    static int fds[2];
    int ends[2];
    if (pipe(ends) != 0) return;
    FILE *log = fopen(path, "w");
    fds[0] = ends[0];
    fds[1] = log ? fileno(log) : -1;
    dup2(ends[1], STDOUT_FILENO);
    dup2(ends[1], STDERR_FILENO);
    close(ends[1]);
    setvbuf(stdout, NULL, _IOLBF, 0);
    pthread_t thread;
    if (pthread_create(&thread, NULL, copy_output, fds) == 0) pthread_detach(thread);
}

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

static int run_celeste(void) {
    char override[24], base[1024], exe[1024];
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

static void *run(void *arg) {
    JNIEnv *env;
    (void)arg;
    pthread_setname_np(pthread_self(), "Celeste");
    (*vm)->AttachCurrentThread(vm, &env, NULL);
    int code = run_celeste();
    port_ended();
    printf("The game ended with %d\n", code);
    (*env)->CallStaticVoidMethod(env, activity, on_ended, (jint)code);
    (*vm)->DetachCurrentThread(vm);
    return NULL;
}

void port_rumble(uint16_t low, uint16_t high) {
    JNIEnv *env;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return;
    (*env)->CallStaticVoidMethod(env, activity, on_rumble, (jint)low, (jint)high);
}

/* ---- Called by CelesteActivity ---- */

static char *copy(JNIEnv *env, jstring value) {
    const char *text = (*env)->GetStringUTFChars(env, value, NULL);
    char *out = strdup(text);
    (*env)->ReleaseStringUTFChars(env, value, text);
    return out;
}

/* environment: name, value, name, value... */
JNIEXPORT void JNICALL JNI(nativeStart)(JNIEnv *env, jclass cls, jstring dotnet, jstring files, jstring libraries,
                                        jstring log, jobjectArray environment, jboolean playstation) {
    (*env)->GetJavaVM(env, &vm);
    activity = (*env)->NewGlobalRef(env, cls);
    on_ended = (*env)->GetStaticMethodID(env, cls, "onEnded", "(I)V");
    on_rumble = (*env)->GetStaticMethodID(env, cls, "onRumble", "(II)V");
    dotnet_dir = copy(env, dotnet);
    game_dir = copy(env, files);
    library_dir = copy(env, libraries);
    char *log_path = copy(env, log);
    redirect_output(log_path);
    free(log_path);
    for (jsize i = 0; i + 1 < (*env)->GetArrayLength(env, environment); i += 2) {
        char *name = copy(env, (*env)->GetObjectArrayElement(env, environment, i));
        char *value = copy(env, (*env)->GetObjectArrayElement(env, environment, i + 1));
        setenv(name, value, 1);
        free(name);
        free(value);
    }
    if (chdir(game_dir) != 0) perror(game_dir);
    port_playstation_prompts(playstation);
    pthread_attr_t attributes;
    pthread_attr_init(&attributes);
    pthread_attr_setstacksize(&attributes, 16 << 20);
    pthread_t game;
    pthread_create(&game, &attributes, run, NULL);
    pthread_attr_destroy(&attributes);
}

JNIEXPORT void JNICALL JNI(nativeSurface)(JNIEnv *env, jclass cls, jobject surface, jint width, jint height) {
    (void)cls;
    port_window(surface ? ANativeWindow_fromSurface(env, surface) : NULL, width, height);
}

JNIEXPORT void JNICALL JNI(nativePause)(JNIEnv *env, jclass cls, jboolean paused) {
    (void)env, (void)cls;
    port_pause(paused);
}

JNIEXPORT void JNICALL JNI(nativeQuit)(JNIEnv *env, jclass cls) {
    (void)env, (void)cls;
    port_quit();
}

JNIEXPORT void JNICALL JNI(nativePad)(JNIEnv *env, jclass cls, jint buttons, jint lx, jint ly, jint rx, jint ry,
                                      jint lt, jint rt) {
    (void)env, (void)cls;
    port_pad((uint32_t)buttons, (int16_t[]){lx, ly, rx, ry, lt, rt});
}
