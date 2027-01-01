/* The app side of a port that runs on SDL: the native half of SdlPortActivity. */
#define _GNU_SOURCE
#include <android/log.h>
#include <android/native_window_jni.h>
#include <jni.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "host.h"
#include "port.h"

#define TAG "EmuGo-game"
#define JNI(name) Java_org_emugo_port_SdlPortActivity_##name

static JavaVM *vm;
static jclass activity;
static jmethodID on_ended, on_rumble, on_play_together, on_role, on_drawn;
static atomic_int player;

/* ---- Output of the game: to the system log and to a file for bug reports ---- */

static void *copy_output(void *arg) {
    int *fds = arg;
    char line[1024];
    size_t used = 0;
    while (read(fds[0], line + used, 1) == 1) {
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

/* ---- The game's thread ---- */

static void *run(void *arg) {
    JNIEnv *env;
    (void)arg;
    pthread_setname_np(pthread_self(), "Game");
    (*vm)->AttachCurrentThread(vm, &env, NULL);
    int code = port_main();
    port_ended();
    printf("The game ended with %d\n", code);
    (*env)->CallStaticVoidMethod(env, activity, on_ended, (jint)code);
    (*vm)->DetachCurrentThread(vm);
    return NULL;
}

JavaVM *port_vm(void) { return vm; }

void port_rumble(int pad, uint16_t low, uint16_t high) {
    JNIEnv *env;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return;
    (*env)->CallStaticVoidMethod(env, activity, on_rumble, (jint)pad, (jint)low, (jint)high);
}

void port_drawn(void) {
    JNIEnv *env;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return;
    (*env)->CallStaticVoidMethod(env, activity, on_drawn);
}

int port_player(void) { return player; }

void port_play_together(void) {
    JNIEnv *env;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return;
    (*env)->CallStaticVoidMethod(env, activity, on_play_together);
}

void port_role(int player) {
    static int last = PORT_ALONE;
    JNIEnv *env;
    if (player == last || (*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return;
    last = player;
    (*env)->CallStaticVoidMethod(env, activity, on_role, player);
}

/* ---- Called by SdlPortActivity ---- */

static char *copy(JNIEnv *env, jstring value) {
    const char *text = (*env)->GetStringUTFChars(env, value, NULL);
    char *out = strdup(text);
    (*env)->ReleaseStringUTFChars(env, value, text);
    return out;
}

/* environment: name, value, name, value... */
JNIEXPORT void JNICALL JNI(nativeStart)(JNIEnv *env, jclass cls, jstring folder, jstring log,
                                        jobjectArray environment, jboolean playstation) {
    (*env)->GetJavaVM(env, &vm);
    activity = (*env)->NewGlobalRef(env, cls);
    on_ended = (*env)->GetStaticMethodID(env, cls, "onEnded", "(I)V");
    on_rumble = (*env)->GetStaticMethodID(env, cls, "onRumble", "(III)V");
    on_play_together = (*env)->GetStaticMethodID(env, cls, "onPlayTogether", "()V");
    on_role = (*env)->GetStaticMethodID(env, cls, "onRole", "(I)V");
    on_drawn = (*env)->GetStaticMethodID(env, cls, "onDrawn", "()V");
    char *path = copy(env, log);
    redirect_output(path);
    free(path);
    for (jsize i = 0; i + 1 < (*env)->GetArrayLength(env, environment); i += 2) {
        char *name = copy(env, (*env)->GetObjectArrayElement(env, environment, i));
        char *value = copy(env, (*env)->GetObjectArrayElement(env, environment, i + 1));
        setenv(name, value, 1);
        free(name);
        free(value);
    }
    path = copy(env, folder);
    if (chdir(path) != 0) perror(path);
    free(path);
    port_playstation_prompts(playstation);
    pthread_attr_t attributes;
    pthread_attr_init(&attributes);
    pthread_attr_setstacksize(&attributes, 16 << 20);
    pthread_attr_setdetachstate(&attributes, PTHREAD_CREATE_DETACHED);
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

JNIEXPORT void JNICALL JNI(nativeBehindMenu)(JNIEnv *env, jclass cls, jboolean value) {
    (void)env, (void)cls;
    port_behind_menu(value);
}

JNIEXPORT void JNICALL JNI(nativeQuit)(JNIEnv *env, jclass cls) {
    (void)env, (void)cls;
    port_quit();
}

JNIEXPORT void JNICALL JNI(nativePad)(JNIEnv *env, jclass cls, jint pad, jint buttons, jint lx, jint ly, jint rx,
                                      jint ry, jint lt, jint rt) {
    (void)env, (void)cls;
    port_pad_of(pad, (uint32_t)buttons, (int16_t[]){lx, ly, rx, ry, lt, rt});
}

JNIEXPORT void JNICALL JNI(nativeTouch)(JNIEnv *env, jclass cls, jint finger, jboolean down, jint x, jint y) {
    (void)env, (void)cls;
    port_finger(finger, down, x, y);
}

JNIEXPORT void JNICALL JNI(nativePlayer)(JNIEnv *env, jclass cls, jint value) {
    (void)env, (void)cls;
    player = value;
}
