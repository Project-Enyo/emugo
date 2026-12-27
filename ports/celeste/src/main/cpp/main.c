/* Runs the player's own Celeste.exe on .NET; see common's dotnet.c. */
#include <jni.h>
#include <pthread.h>
#include <stddef.h>

#include <mono/metadata/assembly.h>
#include <mono/metadata/profiler.h>

#include "dotnet.h"
#include "host.h"
#include "port.h"

static JavaVM *vm;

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
    vm = port_vm();
    MonoDomain *domain = port_dotnet_start("celeste");
    if (!domain) return -1;
    pthread_key_create(&attached, detach_thread);
    mono_profiler_set_thread_started_callback(mono_profiler_create(NULL), thread_started);
    MonoAssembly *assembly = port_dotnet_open("Celeste.exe");
    if (!assembly) return -1;
    /* It would open its error log in an editor, and crash as there is none. The app shows it. */
    port_replace_method(mono_assembly_get_image(assembly), "Monocle", "ErrorLog", "Open", 0,
                        (const unsigned char[]){0x2a /* ret */}, 1);
    return port_dotnet_run(domain, assembly);
}
