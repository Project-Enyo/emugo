#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <cstdint>
#include <chrono>
#include <condition_variable>
#include <deque>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <map>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "libretro.h"
#include "ra.h"
#include "vfs.h"

#include <zlib.h>

static JavaVM* vm = nullptr;
static jobject activity = nullptr;
static jmethodID frameMethod = nullptr, audioMethod = nullptr, audioFormatMethod = nullptr,
                 audioRateMethod = nullptr,
                 savedMethod = nullptr, geometryMethod = nullptr, stateMethod = nullptr,
                 rumbleMethod = nullptr;
// Reused for every frame and every audio batch, so the core thread allocates nothing per frame.
static jintArray frameArray = nullptr;
static jsize frameCapacity = 0;
static jshortArray audioArray = nullptr;
static jsize audioCapacity = 0;
static std::vector<int16_t> pendingAudio;
// Rumble motors of port 0 as the core last set them: 0 strong, 1 weak, 0..0xffff.
static std::atomic<uint16_t> rumble[4];  // port * 2 + effect
static std::atomic<bool> rumbleChanged{false};
static jmethodID commandMethod = nullptr;

// Requests from the UI that touch the game state run on the core thread, between frames, even
// while the game is paused. Each one reports back through onCommand(kind, value).
enum Command {
  SAVE_SLOT = 1,      // path: write a state there; value 1 on success
  LOAD_SLOT = 2,      // path: load the state there, keeping the current one for undo
  UNDO_LOAD = 3,      // go back to the state before the last LOAD_SLOT
  REWIND_OPEN = 4,    // value: number of rewind steps available
  REWIND_SEEK = 5,    // index: 0 is the moment the timeline opened, n the n-th step back
  REWIND_RESUME = 6,  // continue from the step shown, forgetting the newer ones
  REWIND_CANCEL = 7,  // continue from the moment the timeline opened
  NET_HOST = 8,       // path: write the state the guest starts from; index: input delay, plus
                      // 256 to start the game afresh first (both players boot together)
  NET_GUEST = 9,      // path: load the host's state; index: input delay
  NET_STOP = 10,      // back to playing alone
  NET_RESYNC_SAVE = 11,  // host, after a mismatch: path gets the state; value: its frame
  NET_RESYNC_LOAD = 12,  // guest: path has the host's state for frame index
  RELOAD = 13,        // load the game again, as from the library, with the options set now
};
struct Request {
  int kind;
  std::string path;
  int index;
};
static std::mutex requestLock;
static std::deque<Request> requests;
static std::vector<char> undoState;

// Rewind: compressed states taken every few frames, at most 30 seconds and 64 MB of them. The
// core thread only copies the state; a worker compresses it, so heavy cores do not stutter.
struct Snapshot {
  std::vector<uint8_t> data;
  size_t size;
};
static std::atomic<bool> rewindEnabled{true};
static std::mutex rewindLock;
static std::condition_variable rewindWake;
static std::deque<Snapshot> rewindRing;
static size_t rewindBytes = 0;
static std::vector<char> rewindPending;  // waiting for the worker, guarded by rewindLock
static bool rewindBusy = false, rewindQuit = false;
static size_t rewindLimit = 0;  // snapshots kept
static unsigned rewindInterval = 10;  // frames between snapshots
static std::vector<char> rewindNow;  // the moment the timeline opened
static int rewindShown = 0;
static const size_t rewindBudget = 64u << 20;

static void rewindWorker() {
  std::vector<char> raw;
  for (;;) {
    {
      std::unique_lock<std::mutex> lock(rewindLock);
      rewindWake.wait(lock, [] { return rewindQuit || !rewindPending.empty(); });
      if (rewindQuit) return;
      raw.swap(rewindPending);
      rewindPending.clear();
      rewindBusy = true;
    }
    Snapshot snapshot;
    snapshot.size = raw.size();
    uLongf length = compressBound(raw.size());
    snapshot.data.resize(length);
    bool ok = compress2(snapshot.data.data(), &length, (const Bytef*)raw.data(), raw.size(), 1) ==
              Z_OK;
    snapshot.data.resize(length);
    snapshot.data.shrink_to_fit();
    std::lock_guard<std::mutex> lock(rewindLock);
    if (ok) {
      rewindBytes += snapshot.data.size();
      rewindRing.push_back(std::move(snapshot));
      while (!rewindRing.empty() &&
             (rewindRing.size() > rewindLimit || rewindBytes > rewindBudget)) {
        rewindBytes -= rewindRing.front().data.size();
        rewindRing.pop_front();
      }
    }
    rewindBusy = false;
    rewindWake.notify_all();
  }
}
static void waitRewindIdle() {
  std::unique_lock<std::mutex> lock(rewindLock);
  rewindWake.wait(lock, [] { return !rewindBusy && rewindPending.empty(); });
}
static void clearRewind() {
  std::lock_guard<std::mutex> lock(rewindLock);
  rewindRing.clear();
  rewindBytes = 0;
  rewindPending.clear();
}
static std::atomic<bool> running{false};
static std::atomic<bool> paused{false};
static std::atomic<bool> saveStatesEnabled{false};
static std::atomic<bool> flushRequested{false};
static std::atomic<bool> stateRequested{false};
// Live input per player, written by the UI thread.
static std::atomic<unsigned> buttons[2];
static std::atomic<int16_t> axes[2][4];
// Touch screen as the libretro pointer (DS): -0x7fff..0x7fff across the picture.
static std::atomic<int16_t> pointerX{0}, pointerY{0};
static std::atomic<bool> pointerDown{false};

// What the core sees during a frame: copied from the live input before each frame, or in network
// play taken from the inputs both devices agreed on for that frame.
struct Input {
  uint16_t buttons = 0;
  int16_t axes[4] = {0, 0, 0, 0};
};
static Input frameInput[2];
static Input liveInput(int port) {
  Input in;
  in.buttons = (uint16_t)(buttons[port].load() & 0xffff);
  for (int i = 0; i < 4; i++) in.axes[i] = axes[port][i].load();
  return in;
}

// Network play: delay-based lockstep for two players. Each device sends its input for the frame
// `delay` frames ahead and runs a frame only once it has the other player's input for it, so
// both run exactly the same frames. Java carries the messages (NetSession).
static std::mutex netLock;
static std::condition_variable netWake;
static bool netActive = false;  // core thread
static int netLocalPort = 0;
static unsigned netDelay = 2;
static uint32_t netFrame = 0;
static std::map<uint32_t, Input> netLocal, netRemote;  // remote guarded by netLock
static jmethodID netInputMethod = nullptr, netWaitMethod = nullptr, netCheckMethod = nullptr;
// EmuGo!'s own GBA core: the game is waiting for a link cable (RETRO_ENVIRONMENT_PRIVATE | 'LK').
static const unsigned EMUGO_ENVIRONMENT_LINK_REQUEST = RETRO_ENVIRONMENT_PRIVATE | 0x4C4B;
static jmethodID linkRequestMethod = nullptr;

// ---- Hearing both games at the same moment ----
// The side that starts first stays ahead, and each device's sound reaches its speaker after a
// different delay. Each side estimates when the other one hears a frame (its input's arrival,
// half a round trip back, plus its speaker delay) and pauses once when it is the early one.
static std::atomic<int> netRttMs{-1};
static std::atomic<int> netLatencyDiffMs{INT32_MIN};  // other speaker's delay minus mine
static std::map<uint32_t, std::chrono::steady_clock::time_point> netRemoteArrival;  // netLock
static std::map<uint32_t, std::chrono::steady_clock::time_point> netLocalTime;      // core thread
static uint32_t netNextAlign = 0;
// Where a session's time goes, logged every 300 frames: waiting for the other player's input
// (the network) against running the core (the CPU).
static struct {
  double waitMs = 0, waitMax = 0, runMs = 0, runMax = 0;
  int waits = 0;
  bool waiting = false;
  std::chrono::steady_clock::time_point waitBegan;
} netStats;

// ---- Netpacket: a core's own link (gpSP's link cable and wireless adapter) ----
// Packets go through the EmuGo! session; both games run freely, only the link is shared. This
// is the current interface (send without broadcast, start with a poll-receive function).
typedef void(RETRO_CALLCONV* NpSend)(int flags, const void* buf, size_t len, uint16_t client);
typedef void(RETRO_CALLCONV* NpPollReceive)(void);
typedef void(RETRO_CALLCONV* NpStart)(uint16_t client, NpSend send, NpPollReceive poll);
typedef void(RETRO_CALLCONV* NpReceive)(const void* buf, size_t len, uint16_t client);
typedef void(RETRO_CALLCONV* NpStop)(void);
typedef void(RETRO_CALLCONV* NpPoll)(void);
typedef bool(RETRO_CALLCONV* NpConnected)(uint16_t client);
typedef void(RETRO_CALLCONV* NpDisconnected)(uint16_t client);
struct Netpacket {
  NpStart start;
  NpReceive receive;
  NpStop stop;
  NpPoll poll;
  NpConnected connected;
  NpDisconnected disconnected;
};
static Netpacket netpacket{};
static bool netpacketSet = false;            // the core offered the interface
static std::atomic<int> netpacketWanted{0};  // from Java: 1 host, 2 guest, -1 stop
static int netpacketRole = 0;                // core thread: 1 host, 2 guest, 0 off
static std::mutex packetLock;
static std::deque<std::vector<uint8_t>> packetsIn;
static jmethodID packetMethod = nullptr;
static JNIEnv* coreEnv = nullptr;  // the core thread's, for packets sent during retro_run
// workDir holds EmuGo!'s own battery and state files and is the core's system folder; saveDir
// is where the core writes save files of its own.
static std::string workDir, systemDir, saveDir;
static std::atomic<double> targetFps{60.0};
// A sample rate the core changed to while running, until the sound after it is played; or 0.
static std::atomic<int> newSampleRate{0};
static unsigned pixelFormat = RETRO_PIXEL_FORMAT_0RGB1555;
static void* handle = nullptr;
static retro_memory_map memoryMap{};
static std::vector<retro_memory_descriptor> memoryDescriptors;
static std::mutex variableLock;
static std::map<std::string, std::string> variables;
static std::map<std::string, std::string> variableValues;  // keeps returned pointers alive

static void RETRO_CALLCONV coreLog(enum retro_log_level level, const char* format, ...) {
  va_list args;
  va_start(args, format);
  int priority = level >= RETRO_LOG_ERROR ? ANDROID_LOG_ERROR
                 : level == RETRO_LOG_WARN ? ANDROID_LOG_WARN
                 : level == RETRO_LOG_INFO ? ANDROID_LOG_INFO
                                           : ANDROID_LOG_DEBUG;
  __android_log_vprint(priority, "EmuGo-core", format, args);
  va_end(args);
}
static void notifyGeometry(const retro_game_geometry& geometry) {
  float aspect = geometry.aspect_ratio > 0 ? geometry.aspect_ratio
                 : geometry.base_height    ? (float)geometry.base_width / geometry.base_height
                                           : 0.0f;
  JNIEnv* env = nullptr;
  if (!vm || !activity || !geometryMethod) return;
  vm->GetEnv((void**)&env, JNI_VERSION_1_6);
  if (!env) return;
  env->CallVoidMethod(activity, geometryMethod, (jfloat)aspect);
  if (env->ExceptionCheck()) env->ExceptionClear();
}
static bool RETRO_CALLCONV setRumble(unsigned port, enum retro_rumble_effect effect,
                                     uint16_t strength) {
  if (port > 1 || effect > RETRO_RUMBLE_WEAK) return false;
  if (rumble[port * 2 + effect].exchange(strength) != strength) rumbleChanged = true;
  return true;
}
static bool environment(unsigned command, void* data) {
  switch (command) {
    case RETRO_ENVIRONMENT_GET_CAN_DUPE:
      *static_cast<bool*>(data) = true;
      return true;
    case EMUGO_ENVIRONMENT_LINK_REQUEST:
      // Called from retro_run on the core thread.
      if (coreEnv && activity && linkRequestMethod) {
        // What the game waits for: 1 another GBA with its own cartridge, 2 a GBA without one.
        jint kind = data ? static_cast<jint>(*static_cast<unsigned*>(data)) : 1;
        coreEnv->CallVoidMethod(activity, linkRequestMethod, kind);
        if (coreEnv->ExceptionCheck()) coreEnv->ExceptionClear();
      }
      return true;
    case RETRO_ENVIRONMENT_SET_NETPACKET_INTERFACE:
    case 78:  // the same interface under its current number (newer cores, gpSP among them)
      // Only the six callbacks are read: older cores end the struct there.
      if (data) memcpy(&netpacket, data, sizeof(Netpacket));
      else netpacket = Netpacket{};
      netpacketSet = data && netpacket.start && netpacket.receive;
      return true;
    case RETRO_ENVIRONMENT_SET_PIXEL_FORMAT:
      pixelFormat = *static_cast<retro_pixel_format*>(data);
      return true;
    case RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY:
      *static_cast<const char**>(data) = systemDir.c_str();
      return true;
    case RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY:
      *static_cast<const char**>(data) = saveDir.c_str();
      return true;
    case RETRO_ENVIRONMENT_GET_LOG_INTERFACE:
      static_cast<retro_log_callback*>(data)->log = coreLog;
      return true;
    case RETRO_ENVIRONMENT_GET_VFS_INTERFACE: {
      auto* info = static_cast<retro_vfs_interface_info*>(data);
      if (info->required_interface_version > 3) return false;
      info->required_interface_version = 3;
      info->iface = vfs::interface();
      return true;
    }
    case RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE:
      *static_cast<bool*>(data) = false;
      return true;
    case RETRO_ENVIRONMENT_GET_VARIABLE: {
      auto* variable = static_cast<retro_variable*>(data);
      if (!variable || !variable->key) return false;
      std::lock_guard<std::mutex> lock(variableLock);
      auto found = variables.find(variable->key);
      if (found == variables.end()) {
        variable->value = nullptr;
        return false;
      }
      variableValues[found->first] = found->second;
      variable->value = variableValues[found->first].c_str();
      return true;
    }
    case RETRO_ENVIRONMENT_SET_VARIABLES:
      return true;
    case RETRO_ENVIRONMENT_SET_SUPPORT_NO_GAME:
      return true;
    case RETRO_ENVIRONMENT_GET_INPUT_BITMASKS:
      return true;
    // No RETRO_ENVIRONMENT_SET_HW_RENDER: OpenGL ES proved unreliable on the target handhelds,
    // so cores that offer both use their software renderer.
    case RETRO_ENVIRONMENT_SET_GEOMETRY:
      notifyGeometry(*static_cast<const retro_game_geometry*>(data));
      return true;
    case RETRO_ENVIRONMENT_SET_SYSTEM_AV_INFO: {
      auto* info = static_cast<const retro_system_av_info*>(data);
      if (info->timing.fps > 1) targetFps = info->timing.fps;
      // N64 games choose their rate only once they run; until then the core names a usual one.
      if (info->timing.sample_rate > 8000) newSampleRate = (int)(info->timing.sample_rate + .5);
      notifyGeometry(info->geometry);
      return true;
    }
    case RETRO_ENVIRONMENT_GET_INPUT_DEVICE_CAPABILITIES:
      *static_cast<uint64_t*>(data) =
          (1 << RETRO_DEVICE_JOYPAD) | (1 << RETRO_DEVICE_ANALOG) | (1 << RETRO_DEVICE_POINTER);
      return true;
    case RETRO_ENVIRONMENT_GET_RUMBLE_INTERFACE:
      static_cast<retro_rumble_interface*>(data)->set_rumble_state = setRumble;
      return true;
    case RETRO_ENVIRONMENT_SET_MEMORY_MAPS: {
      auto* map = static_cast<const retro_memory_map*>(data);
      memoryDescriptors.clear();
      if (map && map->descriptors)
        memoryDescriptors.assign(map->descriptors, map->descriptors + map->num_descriptors);
      memoryMap.descriptors = memoryDescriptors.data();
      memoryMap.num_descriptors = (unsigned)memoryDescriptors.size();
      return true;
    }
    default:
      return false;
  }
}
static void video(const void* data, unsigned width, unsigned height, size_t pitch) {
  if (!data || data == RETRO_HW_FRAME_BUFFER_VALID || !activity) return;
  JNIEnv* env = nullptr;
  vm->GetEnv((void**)&env, JNI_VERSION_1_6);
  if (!env) return;
  jsize count = (jsize)(width * height);
  if (count <= 0) return;
  if (count > frameCapacity) {
    if (frameArray) env->DeleteGlobalRef(frameArray);
    jintArray local = env->NewIntArray(count);
    if (!local) {
      env->ExceptionClear();
      frameArray = nullptr;
      frameCapacity = 0;
      return;
    }
    frameArray = (jintArray)env->NewGlobalRef(local);
    env->DeleteLocalRef(local);
    frameCapacity = count;
  }
  auto* argb = (uint32_t*)env->GetPrimitiveArrayCritical(frameArray, nullptr);
  if (!argb) return;
  for (unsigned y = 0; y < height; y++) {
    const uint8_t* row = (const uint8_t*)data + y * pitch;
    uint32_t* out = argb + y * width;
    if (pixelFormat == RETRO_PIXEL_FORMAT_XRGB8888) {
      const uint32_t* in = (const uint32_t*)row;
      for (unsigned x = 0; x < width; x++) out[x] = in[x] | 0xff000000;
    } else if (pixelFormat == RETRO_PIXEL_FORMAT_RGB565) {
      const uint16_t* in = (const uint16_t*)row;
      for (unsigned x = 0; x < width; x++) {
        uint32_t raw = in[x];
        out[x] = 0xff000000 | ((raw & 0xf800) << 8) | ((raw & 0x07e0) << 5) | ((raw & 0x001f) << 3);
      }
    } else {
      const uint16_t* in = (const uint16_t*)row;
      for (unsigned x = 0; x < width; x++) {
        uint32_t raw = in[x];
        out[x] = 0xff000000 | ((raw & 0x7c00) << 9) | ((raw & 0x03e0) << 6) | ((raw & 0x001f) << 3);
      }
    }
  }
  env->ReleasePrimitiveArrayCritical(frameArray, argb, 0);
  env->CallVoidMethod(activity, frameMethod, frameArray, (jint)width, (jint)height);
  if (env->ExceptionCheck()) env->ExceptionClear();
}
static void RETRO_CALLCONV packetSend(int, const void* buf, size_t len, uint16_t) {
  // The only other player is the peer; a flush request (no buffer) has nothing to flush.
  JNIEnv* env = coreEnv;
  if (!buf || !len || !env || !activity || !packetMethod || netpacketRole == 0) return;
  jbyteArray bytes = env->NewByteArray((jsize)len);
  if (!bytes) {
    env->ExceptionClear();
    return;
  }
  env->SetByteArrayRegion(bytes, 0, (jsize)len, (const jbyte*)buf);
  env->CallVoidMethod(activity, packetMethod, bytes);
  if (env->ExceptionCheck()) env->ExceptionClear();
  env->DeleteLocalRef(bytes);
}
static void RETRO_CALLCONV packetPollReceive() {
  if (netpacketRole == 0 || !netpacket.receive) return;
  std::deque<std::vector<uint8_t>> arrived;
  {
    std::lock_guard<std::mutex> lock(packetLock);
    arrived.swap(packetsIn);
  }
  uint16_t from = netpacketRole == 1 ? 1 : 0;  // the host is client 0, the guest client 1
  for (auto& packet : arrived) netpacket.receive(packet.data(), packet.size(), from);
}
static void stopNetpacket() {
  if (netpacketRole == 0) return;
  if (netpacketRole == 1 && netpacket.disconnected) netpacket.disconnected(1);
  if (netpacket.stop) netpacket.stop();
  netpacketRole = 0;
  std::lock_guard<std::mutex> lock(packetLock);
  packetsIn.clear();
}
/** Core thread, between frames: starts or stops the link Java asked for, delivers packets. */
static void serviceNetpacket() {
  int want = netpacketWanted.exchange(0);
  if (want < 0) stopNetpacket();
  if (want > 0 && netpacketSet && netpacketRole == 0) {
    netpacketRole = want;
    __android_log_print(ANDROID_LOG_INFO, "EmuGo-net", "netpacket link started as %s",
                        want == 1 ? "host" : "guest");
    netpacket.start(want == 1 ? 0 : 1, packetSend, packetPollReceive);
    if (want == 1 && netpacket.connected) netpacket.connected(1);
  } else if (want > 0 && !netpacketSet) {
    __android_log_print(ANDROID_LOG_WARN, "EmuGo-net", "this core has no netpacket link");
  }
  if (netpacketRole) {
    packetPollReceive();
    if (netpacket.poll) netpacket.poll();
  }
}
extern "C" JNIEXPORT void JNICALL Java_org_emugo_frontend_CoreActivity_nativeLinkStart(
    JNIEnv*, jclass, jboolean host) {
  netpacketWanted = host ? 1 : 2;
}
extern "C" JNIEXPORT void JNICALL Java_org_emugo_frontend_CoreActivity_nativeLinkStop(JNIEnv*,
                                                                                    jclass) {
  netpacketWanted = -1;
}
extern "C" JNIEXPORT void JNICALL Java_org_emugo_frontend_CoreActivity_nativeLinkPacket(
    JNIEnv* env, jclass, jbyteArray data) {
  jsize length = env->GetArrayLength(data);
  std::vector<uint8_t> packet((size_t)length);
  if (length) env->GetByteArrayRegion(data, 0, length, (jbyte*)packet.data());
  std::lock_guard<std::mutex> lock(packetLock);
  packetsIn.push_back(std::move(packet));
}
// Cores hand audio over in pieces during a frame; it goes to Java once per frame.
static void audioSample(int16_t left, int16_t right) {
  pendingAudio.push_back(left);
  pendingAudio.push_back(right);
}
static size_t audioBatch(const int16_t* data, size_t frames) {
  pendingAudio.insert(pendingAudio.end(), data, data + frames * 2);
  return frames;
}
/**
 * Sends this frame's audio to Java, which waits until the AudioTrack has room for it. That wait
 * paces emulation by the audio clock. Returns false when there was no audio to pace by.
 */
static bool flushAudio(JNIEnv* env) {
  if (pendingAudio.empty() || !activity) return false;
  if (int rate = newSampleRate.exchange(0)) {
    env->CallVoidMethod(activity, audioRateMethod, (jint)rate);
    if (env->ExceptionCheck()) env->ExceptionClear();
  }
  jsize count = (jsize)pendingAudio.size();
  if (count > audioCapacity) {
    if (audioArray) env->DeleteGlobalRef(audioArray);
    jshortArray local = env->NewShortArray(count * 2);
    if (!local) {
      env->ExceptionClear();
      audioArray = nullptr;
      audioCapacity = 0;
      pendingAudio.clear();
      return false;
    }
    audioArray = (jshortArray)env->NewGlobalRef(local);
    env->DeleteLocalRef(local);
    audioCapacity = count * 2;
  }
  env->SetShortArrayRegion(audioArray, 0, count, pendingAudio.data());
  pendingAudio.clear();
  jboolean paced = env->CallBooleanMethod(activity, audioMethod, audioArray, (jint)count);
  if (env->ExceptionCheck()) {
    env->ExceptionClear();
    return false;
  }
  return paced;
}
static void flushRumble(JNIEnv* env) {
  if (!rumbleChanged.exchange(false) || !activity || !rumbleMethod) return;
  for (int port = 0; port < 2; port++) {
    env->CallVoidMethod(activity, rumbleMethod, (jint)port, (jint)rumble[port * 2].load(),
                        (jint)rumble[port * 2 + 1].load());
    if (env->ExceptionCheck()) env->ExceptionClear();
  }
}
static void inputPoll() {}
static int16_t inputState(unsigned port, unsigned device, unsigned index, unsigned id) {
  if (port > 1) return 0;
  if (port == 1 && device == RETRO_DEVICE_POINTER) return 0;
  if (device == RETRO_DEVICE_POINTER) {
    if (index) return 0;
    switch (id) {
      case RETRO_DEVICE_ID_POINTER_X:
        return pointerX.load();
      case RETRO_DEVICE_ID_POINTER_Y:
        return pointerY.load();
      case RETRO_DEVICE_ID_POINTER_PRESSED:
        return pointerDown.load() ? 1 : 0;
      case RETRO_DEVICE_ID_POINTER_COUNT:
        return pointerDown.load() ? 1 : 0;
      default:
        return 0;
    }
  }
  if (device == RETRO_DEVICE_ANALOG) {
    if (index > RETRO_DEVICE_INDEX_ANALOG_RIGHT || id > RETRO_DEVICE_ID_ANALOG_Y) return 0;
    return frameInput[port].axes[index * 2 + id];
  }
  if (device != RETRO_DEVICE_JOYPAD) return 0;
  if (id == RETRO_DEVICE_ID_JOYPAD_MASK) return (int16_t)frameInput[port].buttons;
  if (id > 15) return 0;
  return (frameInput[port].buttons & (1u << id)) ? 1 : 0;
}
// Battery saves (save RAM) and the cartridge clock (RTC) live in core memory. They are written to
// the work folder whenever they change, so a killed process or a crash loses at most a few
// seconds, never a whole session. Writes go to a temp file first and are renamed into place.
struct BatteryFile {
  unsigned id;
  std::string path;
  std::vector<uint8_t> written;
};
static void loadBattery(BatteryFile& file, void* (*data)(unsigned), size_t (*size)(unsigned)) {
  if (!data || !size) return;
  void* memory = data(file.id);
  size_t length = size(file.id);
  if (!memory || !length) return;
  std::ifstream in(file.path, std::ios::binary);
  if (in) in.read((char*)memory, length);
  file.written.assign((uint8_t*)memory, (uint8_t*)memory + length);
}
// Returns true when the file on disk changed.
static bool flushBattery(BatteryFile& file, void* (*data)(unsigned), size_t (*size)(unsigned)) {
  if (!data || !size) return false;
  void* memory = data(file.id);
  size_t length = size(file.id);
  if (!memory || !length) return false;
  if (file.written.size() == length && std::memcmp(file.written.data(), memory, length) == 0)
    return false;
  std::string temp = file.path + ".tmp";
  {
    std::ofstream out(temp, std::ios::binary | std::ios::trunc);
    out.write((const char*)memory, length);
    out.flush();
    if (!out) return false;
  }
  if (std::rename(temp.c_str(), file.path.c_str()) != 0) return false;
  file.written.assign((uint8_t*)memory, (uint8_t*)memory + length);
  return true;
}
static void notifySaved(JNIEnv* env) {
  if (env && activity && savedMethod) {
    env->CallVoidMethod(activity, savedMethod);
    if (env->ExceptionCheck()) env->ExceptionClear();
  }
}
static void notifyState(JNIEnv* env) {
  if (env && activity && stateMethod) {
    env->CallVoidMethod(activity, stateMethod);
    if (env->ExceptionCheck()) env->ExceptionClear();
  }
}
// Through a temporary file, so a process killed mid-write never leaves a truncated state.
static bool writeState(const std::string& path, size_t (*serializeSize)(),
                       bool (*serialize)(void*, size_t)) {
  if (!serializeSize || !serialize) return false;
  size_t size = serializeSize();
  if (!size) return false;
  std::vector<char> state(size);
  if (!serialize(state.data(), size)) return false;
  std::string temp = path + ".tmp";
  {
    std::ofstream out(temp, std::ios::binary | std::ios::trunc);
    out.write(state.data(), size);
    if (!out) return false;
  }
  return std::rename(temp.c_str(), path.c_str()) == 0;
}
// Through the VFS: games served from a descriptor (a borrowed game in memory) cannot be opened
// again by path, since SELinux denies reopening memfds through /proc/self/fd.
static bool readContent(const std::string& path, std::vector<char>& out) {
  retro_vfs_file_handle* file = vfs::open(path.c_str(), RETRO_VFS_FILE_ACCESS_READ, 0);
  if (!file) return false;
  int64_t size = vfs::seek(file, 0, RETRO_VFS_SEEK_POSITION_END);
  if (size < 0) size = vfs::tell(file);
  vfs::seek(file, 0, RETRO_VFS_SEEK_POSITION_START);
  bool ok = size > 0;
  if (ok) {
    out.resize((size_t)size);
    int64_t done = 0;
    while (done < size) {
      int64_t got = vfs::read(file, out.data() + done, (uint64_t)(size - done));
      if (got <= 0) break;
      done += got;
    }
    ok = done == size;
    if (!ok) out.clear();
  }
  vfs::close(file);
  return ok;
}
static bool readFile(const std::string& path, std::vector<char>& out) {
  std::ifstream in(path, std::ios::binary);
  if (!in) return false;
  out.assign(std::istreambuf_iterator<char>(in), std::istreambuf_iterator<char>());
  return !out.empty();
}
static bool captureState(std::vector<char>& out, size_t (*serializeSize)(),
                         bool (*serialize)(void*, size_t)) {
  if (!serializeSize || !serialize) return false;
  size_t size = serializeSize();
  if (!size) return false;
  out.resize(size);
  return serialize(out.data(), size);
}
static bool inflateSnapshot(const Snapshot& snapshot, std::vector<char>& out) {
  out.resize(snapshot.size);
  uLongf length = snapshot.size;
  return uncompress((Bytef*)out.data(), &length, snapshot.data.data(), snapshot.data.size()) ==
             Z_OK &&
         length == snapshot.size;
}
template <typename T>
static T symbol(const char* name) {
  return reinterpret_cast<T>(dlsym(handle, name));
}
extern "C" JNIEXPORT void JNICALL Java_org_emugo_frontend_CoreActivity_nativeButtons(
    JNIEnv*, jclass, jint port, jint value) {
  if (port < 0 || port > 1) return;
  buttons[port].store((unsigned)value);
}
extern "C" JNIEXPORT void JNICALL Java_org_emugo_frontend_CoreActivity_nativeSetVariable(
    JNIEnv* env, jclass, jstring key, jstring value) {
  const char* k = env->GetStringUTFChars(key, nullptr);
  const char* v = env->GetStringUTFChars(value, nullptr);
  {
    std::lock_guard<std::mutex> lock(variableLock);
    variables[k] = v;
  }
  env->ReleaseStringUTFChars(key, k);
  env->ReleaseStringUTFChars(value, v);
}
extern "C" JNIEXPORT void JNICALL Java_org_emugo_frontend_CoreActivity_nativeAxes(
    JNIEnv*, jclass, jint port, jint lx, jint ly, jint rx, jint ry) {
  if (port < 0 || port > 1) return;
  axes[port][0] = (int16_t)lx;
  axes[port][1] = (int16_t)ly;
  axes[port][2] = (int16_t)rx;
  axes[port][3] = (int16_t)ry;
}
/** The other player's input for a frame, from the network. */
extern "C" JNIEXPORT void JNICALL Java_org_emugo_frontend_CoreActivity_nativeNetRemote(
    JNIEnv*, jclass, jint frame, jint pressed, jint lx, jint ly, jint rx, jint ry) {
  Input in;
  in.buttons = (uint16_t)pressed;
  in.axes[0] = (int16_t)lx;
  in.axes[1] = (int16_t)ly;
  in.axes[2] = (int16_t)rx;
  in.axes[3] = (int16_t)ry;
  {
    std::lock_guard<std::mutex> lock(netLock);
    netRemote.emplace((uint32_t)frame, in);  // the first copy wins
    netRemoteArrival.emplace((uint32_t)frame, std::chrono::steady_clock::now());
  }
  netWake.notify_all();
}
extern "C" JNIEXPORT void JNICALL Java_org_emugo_frontend_CoreActivity_nativeNetTiming(
    JNIEnv*, jclass, jint rttMs, jint latencyDiffMs) {
  netRttMs = rttMs;
  netLatencyDiffMs = latencyDiffMs;
}
/**
 * Core thread, every few seconds of a session: how much earlier this side is heard than the
 * other, from the last second of frames. The early side delays its sound by that much: Java adds
 * silence and the same room to its buffer, so the game itself keeps its timing.
 */
static jmethodID soundDelayMethod = nullptr;
static void alignSound(JNIEnv* env) {
  if (netFrame < 300 || netFrame < netNextAlign) return;
  netNextAlign = netFrame + 120;
  int rtt = netRttMs, diff = netLatencyDiffMs;
  if (rtt < 0 || diff == INT32_MIN) return;
  std::vector<double> early, lead;
  {
    std::lock_guard<std::mutex> lock(netLock);
    for (uint32_t k = netFrame - 60; k < netFrame; k++) {
      auto mine = netLocalTime.find(k);
      auto theirs = netRemoteArrival.find(k + netDelay);
      if (mine == netLocalTime.end() || theirs == netRemoteArrival.end()) continue;
      // When the other side ran frame k: it sent input for k + delay then, half a trip ago.
      double emulated = std::chrono::duration<double, std::milli>(theirs->second - mine->second)
                            .count() - rtt / 2.0;
      lead.push_back(emulated);           // > 0: this side emulates k earlier
      early.push_back(emulated + diff);   // > 0: this side's k is heard earlier
    }
  }
  if (early.size() < 30) return;
  std::sort(early.begin(), early.end());
  std::sort(lead.begin(), lead.end());
  double heard = early[early.size() / 2], ahead = lead[lead.size() / 2];
  // Early: add delay here. Late: take back delay added here before (Java knows how much);
  // the other side is then the early one only if it really is. Small gaps are left alone.
  bool act = (heard > 15 || heard < -15) && soundDelayMethod && env;
  __android_log_print(ANDROID_LOG_INFO, "EmuGo-audio",
                      "sync: heard %.0f ms earlier (emulating %.0f ms ahead, speaker difference %d ms,"
                      " round trip %d ms)%s",
                      heard, ahead, diff, rtt,
                      !act ? "" : heard > 0 ? ", delaying the sound" : ", taking back delay");
  if (!act) return;
  // Half of a take-back: the other side may still correct its own part.
  env->CallVoidMethod(activity, soundDelayMethod,
                      (jint)(heard > 0 ? heard + .5 : heard / 2 - .5));
  if (env->ExceptionCheck()) env->ExceptionClear();
  // The next estimate needs the other side's figure for the new delay.
  netNextAlign = netFrame + 300;
}
extern "C" JNIEXPORT jint JNICALL Java_org_emugo_frontend_CoreActivity_nativeMapFile(JNIEnv* env,
                                                                                     jclass,
                                                                                     jstring path,
                                                                                     jint fd) {
  const char* p = env->GetStringUTFChars(path, nullptr);
  int copy = vfs::map(p, fd);
  env->ReleaseStringUTFChars(path, p);
  return copy;
}
extern "C" JNIEXPORT void JNICALL Java_org_emugo_frontend_CoreActivity_nativePointer(
    JNIEnv*, jclass, jint x, jint y, jboolean pressed) {
  pointerX = (int16_t)x;
  pointerY = (int16_t)y;
  pointerDown = pressed;
}
extern "C" JNIEXPORT void JNICALL Java_org_emugo_frontend_CoreActivity_nativeClearFiles(JNIEnv*,
                                                                                        jclass) {
  vfs::clear();
}
extern "C" JNIEXPORT void JNICALL Java_org_emugo_frontend_CoreActivity_nativeFlush(JNIEnv*,
                                                                                    jclass) {
  flushRequested = true;
}
extern "C" JNIEXPORT void JNICALL Java_org_emugo_frontend_CoreActivity_nativeSaveState(JNIEnv*,
                                                                                        jclass) {
  stateRequested = true;
}
extern "C" JNIEXPORT void JNICALL Java_org_emugo_frontend_CoreActivity_nativeCommand(
    JNIEnv* env, jclass, jint kind, jstring path, jint index) {
  Request request{kind, "", index};
  if (path) {
    const char* p = env->GetStringUTFChars(path, nullptr);
    request.path = p;
    env->ReleaseStringUTFChars(path, p);
  }
  std::lock_guard<std::mutex> lock(requestLock);
  if (kind == REWIND_SEEK)  // only the newest position matters while scrubbing
    for (auto it = requests.begin(); it != requests.end();)
      it = it->kind == REWIND_SEEK ? requests.erase(it) : it + 1;
  requests.push_back(request);
}
extern "C" JNIEXPORT void JNICALL Java_org_emugo_frontend_CoreActivity_nativeRewind(JNIEnv*, jclass,
                                                                                    jboolean value) {
  rewindEnabled = value;
  if (!value) clearRewind();
}
extern "C" JNIEXPORT void JNICALL Java_org_emugo_frontend_CoreActivity_nativeStop(JNIEnv*, jclass) {
  running = false;
}
extern "C" JNIEXPORT void JNICALL Java_org_emugo_frontend_CoreActivity_nativePause(JNIEnv*, jclass,
                                                                                   jboolean value) {
  paused = value;
}
extern "C" JNIEXPORT void JNICALL Java_org_emugo_frontend_CoreActivity_nativeAutoStates(
    JNIEnv*, jclass, jboolean value) {
  saveStatesEnabled = value;
}
extern "C" JNIEXPORT jstring JNICALL Java_org_emugo_frontend_CoreActivity_nativeRun(
    JNIEnv* env, jclass, jobject owner, jstring corePath, jstring romPath, jstring workPath,
    jstring savePath, jboolean autoStates) {
  saveStatesEnabled = autoStates;
  const char* cp = env->GetStringUTFChars(corePath, nullptr);
  const char* rp = env->GetStringUTFChars(romPath, nullptr);
  const char* wp = env->GetStringUTFChars(workPath, nullptr);
  const char* sp = env->GetStringUTFChars(savePath, nullptr);
  std::string core(cp), rom(rp);
  workDir = wp;
  systemDir = wp;
  saveDir = sp;
  env->ReleaseStringUTFChars(corePath, cp);
  env->ReleaseStringUTFChars(romPath, rp);
  env->ReleaseStringUTFChars(workPath, wp);
  env->ReleaseStringUTFChars(savePath, sp);
  targetFps = 60.0;
  newSampleRate = 0;
  pointerDown = false;
  vm = nullptr;
  env->GetJavaVM(&vm);
  activity = env->NewGlobalRef(owner);
  jclass cls = env->GetObjectClass(owner);
  frameMethod = env->GetMethodID(cls, "onFrame", "([III)V");
  audioMethod = env->GetMethodID(cls, "onAudio", "([SI)Z");
  rumbleMethod = env->GetMethodID(cls, "onRumble", "(III)V");
  netInputMethod = env->GetMethodID(cls, "onNetInput", "(IIIIII)V");
  netWaitMethod = env->GetMethodID(cls, "onNetWait", "(Z)V");
  netCheckMethod = env->GetMethodID(cls, "onNetCheck", "(II)V");
  packetMethod = env->GetMethodID(cls, "onLinkPacket", "([B)V");
  linkRequestMethod = env->GetMethodID(cls, "onLinkRequest", "(I)V");
  soundDelayMethod = env->GetMethodID(cls, "onSoundDelay", "(I)V");
  coreEnv = env;
  netpacketRole = 0;
  netActive = false;
  netLocal.clear();
  commandMethod = env->GetMethodID(cls, "onCommand", "(II)V");
  // Requests and the other player's input may already be waiting (a network guest gets the
  // host's state while it still loads); both are cleared when a game ends, not here.
  undoState.clear();
  rewindNow.clear();
  clearRewind();
  pendingAudio.clear();
  pendingAudio.reserve(8192);
  for (auto& motor : rumble) motor = 0;
  rumbleChanged = false;
  audioFormatMethod = env->GetMethodID(cls, "onAudioFormat", "(I)V");
  audioRateMethod = env->GetMethodID(cls, "onAudioRate", "(I)V");
  savedMethod = env->GetMethodID(cls, "onSaveWritten", "()V");
  geometryMethod = env->GetMethodID(cls, "onGeometry", "(F)V");
  stateMethod = env->GetMethodID(cls, "onStateWritten", "()V");
  handle = dlopen(core.c_str(), RTLD_NOW | RTLD_LOCAL);
  if (!handle) {
    std::string err = dlerror();
    env->DeleteGlobalRef(activity);
    activity = nullptr;
    return env->NewStringUTF(err.c_str());
  }
  auto setEnv = symbol<void (*)(retro_environment_t)>("retro_set_environment");
  auto setVideo = symbol<void (*)(retro_video_refresh_t)>("retro_set_video_refresh");
  auto setAudio = symbol<void (*)(retro_audio_sample_t)>("retro_set_audio_sample");
  auto setBatch = symbol<void (*)(retro_audio_sample_batch_t)>("retro_set_audio_sample_batch");
  auto setPoll = symbol<void (*)(retro_input_poll_t)>("retro_set_input_poll");
  auto setInput = symbol<void (*)(retro_input_state_t)>("retro_set_input_state");
  auto init = symbol<void (*)()>("retro_init");
  auto deinit = symbol<void (*)()>("retro_deinit");
  auto load = symbol<bool (*)(const retro_game_info*)>("retro_load_game");
  auto unload = symbol<void (*)()>("retro_unload_game");
  auto run = symbol<void (*)()>("retro_run");
  auto reset = symbol<void (*)()>("retro_reset");
  auto av = symbol<void (*)(retro_system_av_info*)>("retro_get_system_av_info");
  auto systemInfo = symbol<void (*)(retro_system_info*)>("retro_get_system_info");
  auto serializeSize = symbol<size_t (*)()>("retro_serialize_size");
  auto serialize = symbol<bool (*)(void*, size_t)>("retro_serialize");
  auto unserialize = symbol<bool (*)(const void*, size_t)>("retro_unserialize");
  auto memoryData = symbol<void* (*)(unsigned)>("retro_get_memory_data");
  auto memorySize = symbol<size_t (*)(unsigned)>("retro_get_memory_size");
  std::string error;
  if (!setEnv || !setVideo || !setAudio || !setBatch || !setPoll || !setInput || !init || !deinit ||
      !load || !unload || !run || !av)
    error = "Incomplete Libretro core";
  else {
    setEnv(environment);
    setVideo(video);
    setAudio(audioSample);
    setBatch(audioBatch);
    setPoll(inputPoll);
    setInput(inputState);
    memoryDescriptors.clear();
    memoryMap = {};
    init();
    retro_system_info sys{};
    if (systemInfo) systemInfo(&sys);
    std::vector<char> content;
    if (!sys.need_fullpath) readContent(rom, content);
    retro_game_info game{};
    game.path = rom.c_str();
    game.data = content.empty() ? nullptr : content.data();
    game.size = content.size();
    retro_system_av_info info{};
    if (!load(&game)) {
      error = "Core could not load this game";
    } else {
      av(&info);
    }
    if (error.empty()) {
      notifyGeometry(info.geometry);
      if (info.timing.fps > 1) targetFps = info.timing.fps;
      env->CallVoidMethod(activity, audioFormatMethod,
                          (jint)(info.timing.sample_rate > 8000 ? info.timing.sample_rate : 44100));
      std::string save = workDir + "/state.sav";
      BatteryFile sram{RETRO_MEMORY_SAVE_RAM, workDir + "/save.srm", {}};
      BatteryFile rtc{RETRO_MEMORY_RTC, workDir + "/save.rtc", {}};
      loadBattery(sram, memoryData, memorySize);
      loadBattery(rtc, memoryData, memorySize);
      if (autoStates && unserialize) {
        std::ifstream in(save, std::ios::binary);
        if (in) {
          std::vector<char> state((std::istreambuf_iterator<char>(in)),
                                  std::istreambuf_iterator<char>());
          unserialize(state.data(), state.size());
        }
      }
      ra::gameLoaded(rom.c_str(), content.empty() ? nullptr : (const uint8_t*)content.data(),
                     content.size(), memoryData,
                     memorySize, memoryDescriptors.empty() ? nullptr : &memoryMap);
      running = true;
      size_t stateSize = serializeSize && serialize && unserialize ? serializeSize() : 0;
      // Small states (8 and 16 bit) every 10 frames; big ones (N64, PSX, DS) less often.
      rewindInterval = stateSize <= (512u << 10) ? 10 : stateSize <= (4u << 20) ? 20 : 60;
      rewindLimit = (size_t)(30.0 * targetFps.load() / rewindInterval) + 1;
      {
        std::lock_guard<std::mutex> lock(rewindLock);
        rewindQuit = false;
        rewindBusy = false;
      }
      std::thread compressor;
      if (stateSize) compressor = std::thread(rewindWorker);
      unsigned framesSinceSnapshot = 0;
      bool inTimeline = false;
      bool netWaiting = false;
      auto netWaitStart = std::chrono::steady_clock::now();
      auto report = [&](int kind, int value) {
        if (commandMethod) env->CallVoidMethod(activity, commandMethod, (jint)kind, (jint)value);
        if (env->ExceptionCheck()) env->ExceptionClear();
      };
      // Shows a state without moving on from it: one frame is run for the picture, then the
      // state is loaded again.
      auto preview = [&](const std::vector<char>& state) {
        if (!unserialize(state.data(), state.size())) return false;
        run();
        pendingAudio.clear();
        unserialize(state.data(), state.size());
        return true;
      };
      // Powers on afresh, after keeping the progress in the battery save. A full reload, as from
      // the library: Gambatte's soft reset leaves the boot ROM unable to run again and the game
      // hangs on a blank screen. Core options set since are read again.
      auto reloadGame = [&]() {
        if (flushBattery(sram, memoryData, memorySize)) {
          flushBattery(rtc, memoryData, memorySize);
          notifySaved(env);
        }
        ra::gameUnloaded();
        unload();
        if (!load(&game)) {
          __android_log_print(ANDROID_LOG_ERROR, "EmuGo-net", "reload failed");
          running = false;
          return false;
        }
        loadBattery(sram, memoryData, memorySize);
        loadBattery(rtc, memoryData, memorySize);
        ra::gameLoaded(rom.c_str(), content.empty() ? nullptr : (const uint8_t*)content.data(),
                       content.size(), memoryData, memorySize,
                       memoryDescriptors.empty() ? nullptr : &memoryMap);
        stateSize = serializeSize ? serializeSize() : 0;
        clearRewind();
        __android_log_print(ANDROID_LOG_INFO, "EmuGo-net", "game reloaded");
        return true;
      };
      auto handle = [&](const Request& request) {
        switch (request.kind) {
          case SAVE_SLOT:
            report(SAVE_SLOT, writeState(request.path, serializeSize, serialize) ? 1 : 0);
            break;
          case LOAD_SLOT: {
            std::vector<char> state, before;
            bool ok = unserialize && readFile(request.path, state) &&
                      captureState(before, serializeSize, serialize) &&
                      unserialize(state.data(), state.size());
            if (ok) {
              undoState.swap(before);
              ra::stateLoaded();
            }
            report(LOAD_SLOT, ok ? 1 : 0);
            break;
          }
          case UNDO_LOAD: {
            bool ok = !undoState.empty() && unserialize(undoState.data(), undoState.size());
            if (ok) {
              undoState.clear();
              ra::stateLoaded();
            }
            report(UNDO_LOAD, ok ? 1 : 0);
            break;
          }
          case REWIND_OPEN: {
            int steps = 0;
            if (stateSize && rewindEnabled && captureState(rewindNow, serializeSize, serialize)) {
              waitRewindIdle();
              std::lock_guard<std::mutex> lock(rewindLock);
              steps = (int)rewindRing.size();
              inTimeline = true;
              rewindShown = 0;
            }
            // Steps in the low 16 bits, milliseconds per step above them.
            int msPerStep = (int)(rewindInterval * 1000.0 / targetFps.load());
            report(REWIND_OPEN, (steps & 0xffff) | (msPerStep << 16));
            break;
          }
          case REWIND_SEEK: {
            if (!inTimeline) break;
            int index = request.index;
            bool ok;
            if (index <= 0) {
              index = 0;
              ok = preview(rewindNow);
            } else {
              std::vector<char> state;
              {
                std::lock_guard<std::mutex> lock(rewindLock);
                if (index > (int)rewindRing.size()) index = (int)rewindRing.size();
                ok = index > 0 && inflateSnapshot(rewindRing[rewindRing.size() - index], state);
              }
              ok = ok && preview(state);
            }
            if (ok) rewindShown = index;
            report(REWIND_SEEK, rewindShown);
            break;
          }
          case REWIND_RESUME:
          case REWIND_CANCEL: {
            if (!inTimeline) break;
            if (request.kind == REWIND_CANCEL || rewindShown == 0) {
              unserialize(rewindNow.data(), rewindNow.size());
            } else {
              std::lock_guard<std::mutex> lock(rewindLock);
              for (int i = 0; i < rewindShown && !rewindRing.empty(); i++) {
                rewindBytes -= rewindRing.back().data.size();
                rewindRing.pop_back();
              }
              ra::stateLoaded();
            }
            inTimeline = false;
            rewindNow.clear();
            rewindNow.shrink_to_fit();
            framesSinceSnapshot = 0;
            report(request.kind, rewindShown);
            break;
          }
          case NET_HOST:
          case NET_GUEST: {
            bool ok;
            if (request.kind == NET_HOST) {
              if ((request.index & 256) && !reloadGame()) {
                report(NET_HOST, 0);
                break;
              }
              ok = writeState(request.path, serializeSize, serialize);
            } else {
              std::vector<char> state;
              ok = unserialize && readFile(request.path, state) &&
                   unserialize(state.data(), state.size());
            }
            if (ok && memoryData && memorySize) {
              void* ram = memoryData(RETRO_MEMORY_SYSTEM_RAM);
              size_t length = memorySize(RETRO_MEMORY_SYSTEM_RAM);
              if (ram && length)
                __android_log_print(ANDROID_LOG_INFO, "EmuGo-net", "start ram crc %08lx",
                                    (unsigned long)crc32(0L, (const Bytef*)ram, (uInt)length));
            }
            if (ok) {
              netActive = true;
              netLocalPort = request.kind == NET_HOST ? 0 : 1;
              netDelay = (unsigned)std::max(1, std::min(request.index & 255, 12));
              netFrame = 0;
              netLocal.clear();
              netLocalTime.clear();
              netNextAlign = 0;
              netWaiting = false;
              netWaitStart = std::chrono::steady_clock::now();
              // Suspend points, undo and rewind belong to playing alone.
              undoState.clear();
              clearRewind();
              if (request.kind == NET_GUEST) ra::stateLoaded();
            }
            report(request.kind, ok ? 1 : 0);
            break;
          }
          case RELOAD:
            report(RELOAD, reloadGame() ? 1 : 0);
            break;
          case NET_STOP: {
            netActive = false;
            netLocal.clear();
            netLocalTime.clear();
            netRttMs = -1;
            netLatencyDiffMs = INT32_MIN;
            {
              std::lock_guard<std::mutex> lock(netLock);
              netRemote.clear();
              netRemoteArrival.clear();
            }
            report(NET_STOP, 1);
            break;
          }
          case NET_RESYNC_SAVE:
            report(NET_RESYNC_SAVE, netActive && writeState(request.path, serializeSize, serialize)
                                        ? (int)netFrame
                                        : -1);
            break;
          case NET_RESYNC_LOAD: {
            std::vector<char> state;
            bool ok = netActive && readFile(request.path, state) &&
                      unserialize(state.data(), state.size());
            if (ok) {
              __android_log_print(ANDROID_LOG_INFO, "EmuGo-net", "resync from frame %u to %d",
                                  netFrame, request.index);
              netFrame = (uint32_t)request.index;
              // Times from before the jump would mislead the next sound alignment.
              netLocalTime.clear();
              netNextAlign = netFrame + 300;
              // The host needs this side's input from the resync frame on; any not sent yet
              // is sent now with the current input.
              for (uint32_t f = netFrame; f < netFrame + netDelay; f++)
                if (!netLocal.count(f)) {
                  Input in = liveInput(0);
                  netLocal[f] = in;
                  if (netInputMethod)
                    env->CallVoidMethod(activity, netInputMethod, (jint)f, (jint)in.buttons,
                                        (jint)in.axes[0], (jint)in.axes[1], (jint)in.axes[2],
                                        (jint)in.axes[3]);
                }
              ra::stateLoaded();
            }
            report(NET_RESYNC_LOAD, ok ? 1 : 0);
            break;
          }
        }
      };
      auto next = std::chrono::steady_clock::now();
      auto lastCheck = next;
      flushRequested = false;
      stateRequested = false;
      while (running) {
        for (;;) {
          Request request;
          {
            std::lock_guard<std::mutex> lock(requestLock);
            if (requests.empty()) break;
            request = requests.front();
            requests.pop_front();
          }
          handle(request);
        }
        auto now = std::chrono::steady_clock::now();
        if (flushRequested.exchange(false) || now - lastCheck > std::chrono::seconds(5)) {
          lastCheck = now;
          // The clock ticks constantly; it is written alongside save RAM changes and on exit.
          if (flushBattery(sram, memoryData, memorySize)) {
            flushBattery(rtc, memoryData, memorySize);
            notifySaved(env);
          }
        }
        if (stateRequested.exchange(false) && saveStatesEnabled &&
            writeState(save, serializeSize, serialize))
          notifyState(env);
        if (paused) {
          ra::idle();
          std::this_thread::sleep_for(std::chrono::milliseconds(16));
          next = std::chrono::steady_clock::now();
          continue;
        }
        if (inTimeline) {  // the game stays where the timeline shows it until resumed
          std::this_thread::sleep_for(std::chrono::milliseconds(4));
          next = std::chrono::steady_clock::now();
          continue;
        }
        if (netActive) {
          // This side's input for a frame `delay` ahead goes out first.
          uint32_t ahead = netFrame + netDelay;
          netLocalTime.emplace(netFrame, std::chrono::steady_clock::now());
          if (!netLocal.count(ahead)) {
            Input in = liveInput(0);
            netLocal[ahead] = in;
            env->CallVoidMethod(activity, netInputMethod, (jint)ahead, (jint)in.buttons,
                                (jint)in.axes[0], (jint)in.axes[1], (jint)in.axes[2],
                                (jint)in.axes[3]);
            if (env->ExceptionCheck()) env->ExceptionClear();
          }
          // The first `delay` frames run with no input on either side.
          Input remote;
          bool have = netFrame < netDelay;
          if (!have) {
            std::unique_lock<std::mutex> lock(netLock);
            netWake.wait_for(lock, std::chrono::milliseconds(4),
                             [] { return netRemote.count(netFrame) > 0; });
            auto found = netRemote.find(netFrame);
            if (found != netRemote.end()) {
              remote = found->second;
              have = true;
              // Used inputs stay for ten seconds: a resync may jump back to one of those frames.
              if (netFrame > 600) {
                netRemote.erase(netRemote.begin(), netRemote.lower_bound(netFrame - 600));
                netRemoteArrival.erase(netRemoteArrival.begin(),
                                       netRemoteArrival.lower_bound(netFrame - 600));
              }
            }
          }
          if (!have && !netStats.waiting) {
            netStats.waiting = true;
            netStats.waitBegan = std::chrono::steady_clock::now();
          } else if (have && netStats.waiting) {
            netStats.waiting = false;
            double waited = std::chrono::duration<double, std::milli>(
                                std::chrono::steady_clock::now() - netStats.waitBegan).count();
            netStats.waitMs += waited;
            netStats.waits++;
            if (waited > netStats.waitMax) netStats.waitMax = waited;
          }
          if (!have) {
            // Waiting for the other player; after a moment the UI says so.
            if (!netWaiting && std::chrono::steady_clock::now() - netWaitStart >
                                   std::chrono::milliseconds(300)) {
              netWaiting = true;
              env->CallVoidMethod(activity, netWaitMethod, (jboolean) true);
              if (env->ExceptionCheck()) env->ExceptionClear();
            }
            next = std::chrono::steady_clock::now();
            continue;
          }
          if (netWaiting) {
            netWaiting = false;
            env->CallVoidMethod(activity, netWaitMethod, (jboolean) false);
            if (env->ExceptionCheck()) env->ExceptionClear();
          }
          netWaitStart = std::chrono::steady_clock::now();
          auto mine = netLocal.find(netFrame);
          frameInput[netLocalPort] = mine != netLocal.end() ? mine->second : Input();
          frameInput[1 - netLocalPort] = remote;
          if (netFrame > 600) {
            netLocal.erase(netLocal.begin(), netLocal.lower_bound(netFrame - 600));
            netLocalTime.erase(netLocalTime.begin(), netLocalTime.lower_bound(netFrame - 600));
          }
        } else {
          frameInput[0] = liveInput(0);
          frameInput[1] = liveInput(1);
        }
        serviceNetpacket();
        auto runStart = std::chrono::steady_clock::now();
        run();
        {
          double ran = std::chrono::duration<double, std::milli>(
                           std::chrono::steady_clock::now() - runStart).count();
          netStats.runMs += ran;
          if (ran > netStats.runMax) netStats.runMax = ran;
          // Outside sessions too, every 600 frames: how long the core takes.
          static uint32_t localFrames = 0;
          if (!netActive && ++localFrames % 600 == 0) {
            __android_log_print(ANDROID_LOG_INFO, "EmuGo-core",
                                "600 frames: core %.1f ms average, %.1f ms worst",
                                netStats.runMs / 600, netStats.runMax);
            netStats.runMs = netStats.runMax = 0;
          }
        }
        if (netActive) {
          if (netFrame > 0 && netFrame % 300 == 0) {
            __android_log_print(ANDROID_LOG_INFO, "EmuGo-net",
                                "frames to %u: core %.1f ms average, %.1f ms worst; waited for the"
                                " other player %d times, %.0f ms in all, %.0f ms longest",
                                netFrame, netStats.runMs / 300, netStats.runMax, netStats.waits,
                                netStats.waitMs, netStats.waitMax);
            netStats.waitMs = netStats.waitMax = netStats.runMs = netStats.runMax = 0;
            netStats.waits = 0;
          }
        }
        ra::frame();
        if (ra::takeResetRequest() && reset) reset();
        flushRumble(env);
        if (netActive) {
          // Both sides compare a checksum of system RAM every two seconds to catch a desync.
          if (netFrame > 0 && netFrame % 120 == 0 && memoryData && memorySize) {
            void* ram = memoryData(RETRO_MEMORY_SYSTEM_RAM);
            size_t length = memorySize(RETRO_MEMORY_SYSTEM_RAM);
            if (ram && length) {
              uLong crc = crc32(0L, (const Bytef*)ram, (uInt)length);
              __android_log_print(ANDROID_LOG_INFO, "EmuGo-net", "check frame %u ram %zu crc %08lx",
                                  netFrame, length, (unsigned long)crc);
              env->CallVoidMethod(activity, netCheckMethod, (jint)netFrame, (jint)crc);
              if (env->ExceptionCheck()) env->ExceptionClear();
            }
          }
          netFrame++;
          alignSound(env);
        }
        if (stateSize && rewindEnabled && !netActive && ++framesSinceSnapshot >= rewindInterval) {
          framesSinceSnapshot = 0;
          std::unique_lock<std::mutex> lock(rewindLock, std::try_to_lock);
          // A worker still busy with the previous snapshot means this one is skipped.
          if (lock.owns_lock() && !rewindBusy && rewindPending.empty()) {
            rewindPending.resize(stateSize);
            if (serializeSize() == stateSize && serialize(rewindPending.data(), stateSize))
              rewindWake.notify_all();
            else
              rewindPending.clear();
          }
        }
        if (flushAudio(env)) {
          // The audio clock paced this frame; the timer takes over from here if audio stops.
          next = std::chrono::steady_clock::now();
          continue;
        }
        next += std::chrono::nanoseconds((long long)(1000000000.0 / targetFps.load()));
        std::this_thread::sleep_until(next);
        if (next < std::chrono::steady_clock::now() - std::chrono::milliseconds(100))
          next = std::chrono::steady_clock::now();
      }
      if (compressor.joinable()) {
        {
          std::lock_guard<std::mutex> lock(rewindLock);
          rewindQuit = true;
        }
        rewindWake.notify_all();
        compressor.join();
      }
      clearRewind();
      undoState.clear();
      undoState.shrink_to_fit();
      rewindNow.clear();
      if (inTimeline) unserialize(rewindNow.data(), rewindNow.size());
      if (saveStatesEnabled) writeState(save, serializeSize, serialize);
      flushBattery(sram, memoryData, memorySize);
      flushBattery(rtc, memoryData, memorySize);
      stopNetpacket();
      ra::gameUnloaded();
      unload();
      if (rumble[0] || rumble[1] || rumble[2] || rumble[3]) {
        for (auto& motor : rumble) motor = 0;
        rumbleChanged = true;
        flushRumble(env);
      }
    }
    deinit();
  }
  dlclose(handle);
  handle = nullptr;
  netpacket = Netpacket{};
  netpacketSet = false;
  netpacketWanted = 0;
  coreEnv = nullptr;
  pendingAudio.clear();
  {
    std::lock_guard<std::mutex> lock(requestLock);
    requests.clear();
  }
  {
    std::lock_guard<std::mutex> lock(netLock);
    netRemote.clear();
  }
  netActive = false;
  {
    // Options belong to one game: a link cable left set would plug in the next game too.
    std::lock_guard<std::mutex> lock(variableLock);
    variables.clear();
    variableValues.clear();
  }
  if (frameArray) env->DeleteGlobalRef(frameArray);
  if (audioArray) env->DeleteGlobalRef(audioArray);
  frameArray = nullptr;
  audioArray = nullptr;
  frameCapacity = audioCapacity = 0;
  env->DeleteGlobalRef(activity);
  activity = nullptr;
  return env->NewStringUTF(error.c_str());
}
