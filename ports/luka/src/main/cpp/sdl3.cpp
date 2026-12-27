// See sdl3/SDL3/SDL.h.
#define VK_USE_PLATFORM_ANDROID_KHR
#define EMUGO_SDL3_ITSELF
#include "sdl3/SDL3/SDL_vulkan.h"

#include <cstdio>
#include <cstdlib>
#include <cstring>

// SDL 2; its macros come after the names above, and both have a type of this name.
#define SDL_AudioStream SDL2_AudioStream
#include "SDL.h"
#undef SDL_AudioStream
#include "port.h"

struct SDL_AudioStream {
  SDL_AudioDeviceID device;
  sdl3::SDL_AudioStreamCallback callback;
  void* user;
  Uint8* out;  // what is left to fill of the piece that SDL 2 asks for
  int left;
};

namespace {

SDL_GameController* pad(sdl3::SDL_Gamepad* pad) { return reinterpret_cast<SDL_GameController*>(pad); }

/** EmuGo!'s Nintendo layout: Switch symbols. A confirms there as well, but sits where B is on others. */
bool nintendo() {
  static const bool value = [] {
    const char* layout = std::getenv("LUKA_LAYOUT");
    return layout && !std::strcmp(layout, "Nintendo");
  }();
  return value;
}

int place(int button) {
  static_assert(SDL_CONTROLLER_BUTTON_Y == 3);
  return nintendo() && button <= SDL_CONTROLLER_BUTTON_Y ? button ^ 1 : button;
}

bool translate(const SDL_Event& in, sdl3::SDL_Event* out) {
  *out = {};
  switch (in.type) {
    case SDL_QUIT: out->type = sdl3::SDL_EVENT_QUIT; return true;
    case SDL_KEYDOWN:
    case SDL_KEYUP:
      out->type = in.type == SDL_KEYDOWN ? sdl3::SDL_EVENT_KEY_DOWN : sdl3::SDL_EVENT_KEY_UP;
      out->key = {static_cast<sdl3::SDL_Scancode>(in.key.keysym.scancode), in.key.repeat != 0};
      return true;
    case SDL_MOUSEMOTION:
      out->type = sdl3::SDL_EVENT_MOUSE_MOTION;
      out->motion = {float(in.motion.x), float(in.motion.y), float(in.motion.xrel), float(in.motion.yrel)};
      return true;
    case SDL_MOUSEBUTTONDOWN:
    case SDL_MOUSEBUTTONUP:
      out->type = in.type == SDL_MOUSEBUTTONDOWN ? sdl3::SDL_EVENT_MOUSE_BUTTON_DOWN : sdl3::SDL_EVENT_MOUSE_BUTTON_UP;
      out->button = {in.button.button, in.button.clicks, float(in.button.x), float(in.button.y)};
      return true;
    case SDL_CONTROLLERAXISMOTION:
      out->type = sdl3::SDL_EVENT_GAMEPAD_AXIS_MOTION;
      out->gaxis = {sdl3::SDL_JoystickID(in.caxis.which), in.caxis.value};
      return true;
    case SDL_CONTROLLERBUTTONDOWN:
    case SDL_CONTROLLERBUTTONUP:
      out->type = in.type == SDL_CONTROLLERBUTTONDOWN ? sdl3::SDL_EVENT_GAMEPAD_BUTTON_DOWN
                                                      : sdl3::SDL_EVENT_GAMEPAD_BUTTON_UP;
      out->gbutton = {sdl3::SDL_JoystickID(in.cbutton.which), uint8_t(place(in.cbutton.button))};
      return true;
    default: return false;  // the controller is found without its events
  }
}

void fill(void* user, Uint8* out, int size) {
  auto* stream = static_cast<SDL_AudioStream*>(user);
  std::memset(out, 0, size);
  stream->out = out;
  stream->left = size;
  stream->callback(stream->user, stream, size, size);
}

}  // namespace

namespace sdl3 {

bool SDL_Init(uint32_t flags) { return ::SDL_Init(flags) == 0; }
void SDL_Quit() { ::SDL_Quit(); }
const char* SDL_GetError() { return ::SDL_GetError(); }
void SDL_free(void* memory) { ::SDL_free(memory); }
const char* SDL_GetBasePath() { return nullptr; }

/** The folder that EmuGo! keeps the saves in; the same layout as ReLuka's on a computer. */
char* SDL_GetPrefPath(const char*, const char*) { return ::SDL_strdup(std::getenv("LUKA_SAVES")); }

/** ReLuka ends the process after this. The activity shows the text when Android starts it again. */
bool SDL_ShowSimpleMessageBox(uint32_t, const char*, const char* message, SDL_Window*) {
  std::FILE* file = std::fopen(std::getenv("LUKA_ERROR"), "w");
  if (!file) return false;
  std::fputs(message, file);
  return std::fclose(file) == 0;
}

void SDL_PumpEvents() { ::SDL_PumpEvents(); }

bool SDL_PollEvent(SDL_Event* event) {
  ::SDL_Event next;
  while (::SDL_PollEvent(&next))
    if (translate(next, event)) return true;
  return false;
}

const bool* SDL_GetKeyboardState(int* count) {
  static_assert(sizeof(bool) == sizeof(Uint8));
  return reinterpret_cast<const bool*>(::SDL_GetKeyboardState(count));
}

SDL_Window* SDL_CreateWindow(const char* title, int w, int h, SDL_WindowFlags) {
  port_vulkan();
  return ::SDL_CreateWindow(title, 0, 0, w, h, 0);
}

void SDL_DestroyWindow(SDL_Window* window) { ::SDL_DestroyWindow(window); }

bool SDL_GetWindowSize(SDL_Window* window, int* w, int* h) {
  ::SDL_GetWindowSize(window, w, h);
  return true;
}

bool SDL_GetWindowSizeInPixels(SDL_Window* window, int* w, int* h) {
  return sdl3::SDL_GetWindowSize(window, w, h);
}

const char* const* SDL_Vulkan_GetInstanceExtensions(uint32_t* count) {
  static const char* const names[] = {VK_KHR_SURFACE_EXTENSION_NAME, VK_KHR_ANDROID_SURFACE_EXTENSION_NAME};
  *count = 2;
  return names;
}

bool SDL_Vulkan_CreateSurface(SDL_Window*, VkInstance instance, const VkAllocationCallbacks* allocator,
                              VkSurfaceKHR* surface) {
  VkAndroidSurfaceCreateInfoKHR info{VK_STRUCTURE_TYPE_ANDROID_SURFACE_CREATE_INFO_KHR};
  info.window = static_cast<ANativeWindow*>(port_screen());
  if (!info.window) return ::SDL_SetError("no screen") == 0;
  const VkResult result = vkCreateAndroidSurfaceKHR(instance, &info, allocator, surface);
  return result == VK_SUCCESS || ::SDL_SetError("vkCreateAndroidSurfaceKHR: %d", result) == 0;
}

SDL_JoystickID* SDL_GetGamepads(int* count) {
  *count = 0;
  const int all = ::SDL_NumJoysticks();
  auto* ids = static_cast<SDL_JoystickID*>(::SDL_calloc(all + 1, sizeof(SDL_JoystickID)));
  for (int i = 0; ids && i < all; i++)
    if (::SDL_IsGameController(i)) ids[(*count)++] = ::SDL_JoystickGetDeviceInstanceID(i);
  return ids;
}

SDL_Gamepad* SDL_OpenGamepad(SDL_JoystickID id) {
  for (int i = 0; i < ::SDL_NumJoysticks(); i++)
    if (SDL_JoystickID(::SDL_JoystickGetDeviceInstanceID(i)) == id)
      return reinterpret_cast<SDL_Gamepad*>(::SDL_GameControllerOpen(i));
  return nullptr;
}

void SDL_CloseGamepad(SDL_Gamepad* p) { ::SDL_GameControllerClose(pad(p)); }
bool SDL_GamepadConnected(SDL_Gamepad* p) { return ::SDL_GameControllerGetAttached(pad(p)); }
SDL_JoystickID SDL_GetGamepadID(SDL_Gamepad* p) {
  return ::SDL_JoystickInstanceID(::SDL_GameControllerGetJoystick(pad(p)));
}
const char* SDL_GetGamepadName(SDL_Gamepad* p) { return ::SDL_GameControllerName(pad(p)); }

SDL_GamepadType SDL_GetGamepadType(SDL_Gamepad* p) {
  if (nintendo()) return SDL_GAMEPAD_TYPE_NINTENDO_SWITCH_PRO;
  return ::SDL_GameControllerGetType(pad(p)) == SDL_CONTROLLER_TYPE_PS4 ? SDL_GAMEPAD_TYPE_PS4
                                                                        : SDL_GAMEPAD_TYPE_XBOX360;
}

SDL_GamepadButtonLabel SDL_GetGamepadButtonLabel(SDL_Gamepad*, SDL_GamepadButton) {
  return SDL_GAMEPAD_BUTTON_LABEL_UNKNOWN;
}

bool SDL_GetGamepadButton(SDL_Gamepad* p, SDL_GamepadButton button) {
  return ::SDL_GameControllerGetButton(pad(p), static_cast<SDL_GameControllerButton>(place(button)));
}

int16_t SDL_GetGamepadAxis(SDL_Gamepad* p, SDL_GamepadAxis axis) {
  return ::SDL_GameControllerGetAxis(pad(p), static_cast<SDL_GameControllerAxis>(axis));
}

bool SDL_RumbleGamepad(SDL_Gamepad* p, uint16_t low, uint16_t high, uint32_t ms) {
  return ::SDL_GameControllerRumble(pad(p), low, high, ms) == 0;
}

SDL_AudioStream* SDL_OpenAudioDeviceStream(uint32_t, const SDL_AudioSpec* spec, SDL_AudioStreamCallback callback,
                                           void* user) {
  auto* stream = new SDL_AudioStream{0, callback, user, nullptr, 0};
  ::SDL_AudioSpec want{};
  want.freq = spec->freq;
  want.format = AUDIO_F32SYS;
  want.channels = Uint8(spec->channels);
  want.samples = 1024;
  want.callback = fill;
  want.userdata = stream;
  stream->device = ::SDL_OpenAudioDevice(nullptr, 0, &want, nullptr, 0);
  if (stream->device) return stream;
  delete stream;
  return nullptr;
}

bool SDL_ResumeAudioStreamDevice(SDL_AudioStream* stream) {
  ::SDL_PauseAudioDevice(stream->device, 0);
  return true;
}

/** Only from the callback, which is given the size of one piece. */
bool SDL_PutAudioStreamData(SDL_AudioStream* stream, const void* data, int size) {
  if (size > stream->left) size = stream->left;
  std::memcpy(stream->out, data, size);
  stream->out += size;
  stream->left -= size;
  return true;
}

void SDL_DestroyAudioStream(SDL_AudioStream* stream) {
  ::SDL_CloseAudioDevice(stream->device);
  delete stream;
}

}  // namespace sdl3
