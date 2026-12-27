// The native half of the port. It carries the controller to the game's C# side and the rumble back,
// and lets Unity open the game's big files right in the player's folder: Android gives an app no
// paths there, only open files, so Unity's calls to open() and stat() for them end up here.
#include <android/log.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <link.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "EmuGo-silksong", __VA_ARGS__)
#define JAVA(name) JNIEXPORT void JNICALL Java_org_emugo_port_silksong_SilksongActivity_##name

// ---- Shared with the C# side, which finds it through the environment. Pad.cs reads the same order.
static struct {
  int32_t version; // odd while a change is being written
  int32_t buttons;
  float axes[6];
  int32_t height, playStation;
  float rumble[2]; // written by the game
} shared;

JAVA(nativePad)(JNIEnv *env, jclass type, jint buttons, jfloat lx, jfloat ly, jfloat rx, jfloat ry,
                jfloat lt, jfloat rt) {
  (void)env, (void)type;
  const float axes[6] = {lx, ly, rx, ry, lt, rt};
  __atomic_add_fetch(&shared.version, 1, __ATOMIC_SEQ_CST);
  shared.buttons = buttons;
  memcpy(shared.axes, axes, sizeof axes);
  __atomic_add_fetch(&shared.version, 1, __ATOMIC_SEQ_CST);
}

static int motor(float value) {
  return value <= 0 ? 0 : value >= 1 ? 0xffff : (int)(value * 0xffff);
}

/** The strong motor in the upper half, the weak one in the lower. */
JNIEXPORT jint JNICALL Java_org_emugo_port_silksong_SilksongActivity_nativeRumble(JNIEnv *env, jclass type) {
  (void)env, (void)type;
  return (jint)((unsigned)motor(shared.rumble[0]) << 16 | (unsigned)motor(shared.rumble[1]));
}

// ---- The player's files ----
static JavaVM *vm;
static jclass activity;
static jmethodID openFile;
static pthread_key_t attached;
static char *root; // where Unity believes the files are, with a slash at the end
static char **paths; // below it, sorted
static int64_t *sizes;
static int count;

static void detach(void *unused) {
  (void)unused;
  (*vm)->DetachCurrentThread(vm);
}

static JNIEnv *thread(void) {
  JNIEnv *env = NULL;
  if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) == JNI_OK) return env;
  if ((*vm)->AttachCurrentThread(vm, &env, NULL) != JNI_OK) return NULL;
  pthread_setspecific(attached, env); // detached when the thread ends
  return env;
}

static int compare(const void *a, const void *b) {
  return strcmp(*(char *const *)a, *(char *const *)b);
}

/** The number of the player's file with this path, or -1. */
static int find(const char *path) {
  if (!root || !path) return -1;
  size_t length = strlen(root);
  if (strncmp(path, root, length)) return -1;
  char plain[1024], *out = plain; // without doubled slashes
  for (const char *in = path + length; *in; in++) {
    if (*in == '/' && (out == plain || out[-1] == '/')) continue;
    if (out == plain + sizeof plain - 1) return -1;
    *out++ = *in;
  }
  *out = 0;
  const char *key = plain;
  char **found = bsearch(&key, paths, (size_t)count, sizeof *paths, compare);
  return found ? (int)(found - paths) : -1;
}

static int silk_open(const char *path, int flags, ...) {
  va_list args;
  va_start(args, flags);
  int mode = flags & O_CREAT ? va_arg(args, int) : 0;
  va_end(args);
  int file = find(path);
  if (file < 0) return open(path, flags, mode);
  JNIEnv *env = thread();
  int fd = env ? (*env)->CallStaticIntMethod(env, activity, openFile, file) : -1;
  if (env && (*env)->ExceptionCheck(env)) {
    (*env)->ExceptionClear(env);
    fd = -1;
  }
  if (fd < 0) {
    LOG("cannot open %s", path);
    errno = EIO;
  }
  return fd;
}

static int silk_stat(const char *path, struct stat *out) {
  int result = stat(path, out), file = result ? -1 : find(path);
  if (file >= 0) out->st_size = sizes[file];
  return result;
}

static int silk_lstat(const char *path, struct stat *out) {
  int result = lstat(path, out), file = result ? -1 : find(path);
  if (file >= 0) out->st_size = sizes[file];
  return result;
}

/** Points Unity's imports of these functions here. */
static int redirect(struct dl_phdr_info *info, size_t size, void *done) {
  (void)size;
  const char *name = info->dlpi_name ? strrchr(info->dlpi_name, '/') : NULL;
  if (!name || strcmp(name, "/libunity.so")) return 0;
  const ElfW(Dyn) *dynamic = NULL;
  for (int i = 0; i < info->dlpi_phnum; i++)
    if (info->dlpi_phdr[i].p_type == PT_DYNAMIC)
      dynamic = (void *)(info->dlpi_addr + info->dlpi_phdr[i].p_vaddr);
  if (!dynamic) return 0;
  const ElfW(Rel) *slots = NULL;
  const ElfW(Sym) *symbols = NULL;
  const char *strings = NULL;
  size_t bytes = 0;
  for (; dynamic->d_tag != DT_NULL; dynamic++) {
    uintptr_t address = info->dlpi_addr + dynamic->d_un.d_ptr;
    if (dynamic->d_tag == DT_JMPREL) slots = (void *)address;
    else if (dynamic->d_tag == DT_SYMTAB) symbols = (void *)address;
    else if (dynamic->d_tag == DT_STRTAB) strings = (void *)address;
    else if (dynamic->d_tag == DT_PLTRELSZ) bytes = dynamic->d_un.d_val;
  }
  if (!slots || !symbols || !strings) return 0;
  const struct { const char *name; void *function; } mine[] = {
      {"open", (void *)silk_open}, {"stat", (void *)silk_stat}, {"lstat", (void *)silk_lstat}};
  uintptr_t page = (uintptr_t)sysconf(_SC_PAGESIZE);
  for (size_t i = 0; i < bytes / sizeof *slots; i++) {
    const char *import = strings + symbols[ELF32_R_SYM(slots[i].r_info)].st_name;
    for (size_t j = 0; j < sizeof mine / sizeof *mine; j++) {
      if (strcmp(import, mine[j].name)) continue;
      void **slot = (void **)(info->dlpi_addr + slots[i].r_offset);
      void *start = (void *)((uintptr_t)slot & ~(page - 1));
      if (mprotect(start, page, PROT_READ | PROT_WRITE)) continue;
      *slot = mine[j].function;
      mprotect(start, page, PROT_READ);
      ++*(int *)done;
    }
  }
  return 1;
}

/** Once libunity.so is loaded and before the game starts. Returns whether everything was found. */
JNIEXPORT jboolean JNICALL Java_org_emugo_port_silksong_SilksongActivity_nativeRedirect(JNIEnv *env, jclass type) {
  (void)env, (void)type;
  int done = 0;
  dl_iterate_phdr(redirect, &done);
  return done == 3;
}

/** The paths have to be sorted by their bytes. */
JAVA(nativeSetUp)(JNIEnv *env, jclass type, jstring folder, jobjectArray names, jlongArray lengths,
                  jint height, jboolean playStation) {
  (*env)->GetJavaVM(env, &vm);
  activity = (*env)->NewGlobalRef(env, type);
  openFile = (*env)->GetStaticMethodID(env, type, "openFile", "(I)I");
  pthread_key_create(&attached, detach);
  count = (*env)->GetArrayLength(env, names);
  paths = calloc((size_t)count + 1, sizeof *paths);
  sizes = calloc((size_t)count + 1, sizeof *sizes);
  (*env)->GetLongArrayRegion(env, lengths, 0, count, (jlong *)sizes);
  for (int i = 0; i < count; i++) {
    jstring name = (*env)->GetObjectArrayElement(env, names, i);
    const char *text = (*env)->GetStringUTFChars(env, name, NULL);
    paths[i] = strdup(text);
    (*env)->ReleaseStringUTFChars(env, name, text);
    (*env)->DeleteLocalRef(env, name);
  }
  const char *text = (*env)->GetStringUTFChars(env, folder, NULL);
  root = strdup(text);
  (*env)->ReleaseStringUTFChars(env, folder, text);
  shared.height = height;
  shared.playStation = playStation;
  char address[32];
  snprintf(address, sizeof address, "%lu", (unsigned long)(uintptr_t)&shared);
  setenv("EMUGO_SILKSONG", address, 1);
}
