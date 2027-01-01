/* What melonDS asks of the system it runs on. The game needs threads, a clock and its save; files,
 * the microphone, cameras and the add-ons of the DS are not there. */
#include "Platform.h"

#include <dlfcn.h>
#include <stdarg.h>
#include <stdio.h>

#include <chrono>
#include <condition_variable>
#include <mutex>
#include <thread>

#include "game.h"
#include "visit.h"
#ifdef __ANDROID__
#include <android/log.h>
#endif

using namespace std::chrono;

namespace melonDS::Platform {
void Log(LogLevel level, const char *format, ...) {
    if (level < Warn) return;
    va_list args;
    va_start(args, format);
#ifdef __ANDROID__
    __android_log_vprint(level == Error ? ANDROID_LOG_ERROR : ANDROID_LOG_WARN, "EmuGo-melonDS", format, args);
#else
    vfprintf(stderr, format, args);
#endif
    va_end(args);
}

void SignalStop(StopReason reason, void *) { Log(Error, "The DS stopped: %d\n", int(reason)); }

/* ---- Threads and time ---- */

struct Thread {
    std::thread thread;
};
Thread *Thread_Create(std::function<void()> run) { return new Thread{std::thread(run)}; }
void Thread_Wait(Thread *t) {
    if (t->thread.joinable()) t->thread.join();
}
void Thread_Free(Thread *t) {
    if (t->thread.joinable()) t->thread.detach();
    delete t;
}

struct Semaphore {
    std::mutex lock;
    std::condition_variable changed;
    int count = 0;
};
Semaphore *Semaphore_Create() { return new Semaphore; }
void Semaphore_Free(Semaphore *s) { delete s; }
void Semaphore_Reset(Semaphore *s) {
    std::lock_guard<std::mutex> hold(s->lock);
    s->count = 0;
}
void Semaphore_Wait(Semaphore *s) {
    std::unique_lock<std::mutex> hold(s->lock);
    s->changed.wait(hold, [s] { return s->count > 0; });
    s->count--;
}
bool Semaphore_TryWait(Semaphore *s, int timeout) {
    std::unique_lock<std::mutex> hold(s->lock);
    if (!s->changed.wait_for(hold, milliseconds(timeout), [s] { return s->count > 0; })) return false;
    s->count--;
    return true;
}
void Semaphore_Post(Semaphore *s, int count) {
    std::lock_guard<std::mutex> hold(s->lock);
    s->count += count;
    s->changed.notify_all();
}

struct Mutex {
    std::mutex lock;
};
Mutex *Mutex_Create() { return new Mutex; }
void Mutex_Free(Mutex *m) { delete m; }
void Mutex_Lock(Mutex *m) { m->lock.lock(); }
void Mutex_Unlock(Mutex *m) { m->lock.unlock(); }
bool Mutex_TryLock(Mutex *m) { return m->lock.try_lock(); }

static const steady_clock::time_point begin = steady_clock::now();
void Sleep(u64 micros) { std::this_thread::sleep_for(microseconds(micros)); }
u64 GetMSCount() { return duration_cast<milliseconds>(steady_clock::now() - begin).count(); }
u64 GetUSCount() { return duration_cast<microseconds>(steady_clock::now() - begin).count(); }

/* ---- Saves ---- */

void WriteNDSSave(const u8 *data, u32 size, u32, u32, void *) { game_saved(data, size); }
void WriteFirmware(const Firmware &, u32, u32, void *) { game_firmware_saved(); }
void WriteGBASave(const u8 *, u32, u32, u32, void *) {}
void WriteDateTime(int, int, int, int, int, int, void *) {}

/* ---- Not there ---- */

struct FileHandle {};
std::string GetLocalFilePath(const std::string &name) { return name; }
FileHandle *OpenFile(const std::string &, FileMode) { return nullptr; }
FileHandle *OpenLocalFile(const std::string &, FileMode) { return nullptr; }
bool FileExists(const std::string &) { return false; }
bool LocalFileExists(const std::string &) { return false; }
bool CheckFileWritable(const std::string &) { return false; }
bool CheckLocalFileWritable(const std::string &) { return false; }
bool CloseFile(FileHandle *) { return true; }
bool IsEndOfFile(FileHandle *) { return true; }
bool FileReadLine(char *, int, FileHandle *) { return false; }
u64 FilePosition(FileHandle *) { return 0; }
bool FileSeek(FileHandle *, s64, FileSeekOrigin) { return false; }
void FileRewind(FileHandle *) {}
u64 FileRead(void *, u64, u64, FileHandle *) { return 0; }
bool FileFlush(FileHandle *) { return true; }
u64 FileWrite(const void *, u64, u64, FileHandle *) { return 0; }
u64 FileWriteFormatted(FileHandle *, const char *, ...) { return 0; }
u64 FileLength(FileHandle *) { return 0; }

void MP_Begin(void *) {}
void MP_End(void *) {}
int MP_SendPacket(u8 *, int, u64, void *) { return 0; }
int MP_RecvPacket(u8 *, u64 *, void *) { return 0; }
int MP_SendCmd(u8 *, int, u64, void *) { return 0; }
int MP_SendReply(u8 *, int, u64, u16, void *) { return 0; }
int MP_SendAck(u8 *, int, u64, void *) { return 0; }
int MP_RecvHostPacket(u8 *, u64 *, void *) { return 0; }
u16 MP_RecvReplies(u8 *, u64, u16, void *) { return 0; }
int Net_SendPacket(u8 *data, int size, void *) { return visit::send(data, size); }
int Net_RecvPacket(u8 *data, void *) { return visit::receive(data); }

void Camera_Start(int, void *) {}
void Camera_Stop(int, void *) {}
void Camera_CaptureFrame(int, u32 *, int, int, bool, void *) {}
void Mic_Start(void *) {}
void Mic_Stop(void *) {}
int Mic_ReadInput(s16 *, int, void *) { return 0; }

AACDecoder *AAC_Init() { return nullptr; }
void AAC_DeInit(AACDecoder *) {}
bool AAC_Configure(AACDecoder *, int, int) { return false; }
bool AAC_DecodeFrame(AACDecoder *, const void *, int, void *, int) { return false; }

bool Addon_KeyDown(KeyType, void *) { return false; }
void Addon_RumbleStart(u32, void *) {}
void Addon_RumbleStop(void *) {}
float Addon_MotionQuery(MotionQueryType, void *) { return 0; }

/* melonDS gets ASharedMemory_create with these: without it the memory cannot be made on Android. */
DynamicLibrary *DynamicLibrary_Load(const char *name) {
    return static_cast<DynamicLibrary *>(dlopen(name, RTLD_NOW | RTLD_LOCAL));
}
void DynamicLibrary_Unload(DynamicLibrary *library) { if (library) dlclose(library); }
void *DynamicLibrary_LoadFunction(DynamicLibrary *library, const char *name) {
    return library ? dlsym(library, name) : nullptr;
}
}
