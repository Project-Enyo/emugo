// The part of SDL 3 that ReLuka uses, on the SDL 2 that all ports share: that one has EmuGo!'s
// screen, controller, touch and sound. sdl3.cpp does the work. The functions are C++ in a namespace
// of their own, so they do not get in the way of SDL 2's, which have the same names.
#pragma once
#include <cstdint>

struct SDL_Window;
struct SDL_AudioStream;

namespace sdl3 {

using ::SDL_AudioStream;
using ::SDL_Window;
struct SDL_Cursor;
struct SDL_Gamepad;
using SDL_JoystickID = uint32_t;
using SDL_DisplayID = uint32_t;
using SDL_WindowFlags = uint64_t;

enum : uint32_t { SDL_INIT_AUDIO = 0x10, SDL_INIT_VIDEO = 0x20, SDL_INIT_GAMEPAD = 0x2000 };
enum : uint64_t {
  SDL_WINDOW_FULLSCREEN = 0x1,
  SDL_WINDOW_RESIZABLE = 0x20,
  SDL_WINDOW_MINIMIZED = 0x40,
  SDL_WINDOW_MAXIMIZED = 0x80,
  SDL_WINDOW_HIGH_PIXEL_DENSITY = 0x2000,
  SDL_WINDOW_VULKAN = 0x10000000
};
enum { SDL_WINDOWPOS_CENTERED = 0x2fff0000 };
enum { SDL_MESSAGEBOX_ERROR = 0x10 };
enum { SDL_BUTTON_LEFT = 1, SDL_BUTTON_MIDDLE, SDL_BUTTON_RIGHT };

enum SDL_Scancode {
  SDL_SCANCODE_A = 4,
  SDL_SCANCODE_C = 6,
  SDL_SCANCODE_D = 7,
  SDL_SCANCODE_E = 8,
  SDL_SCANCODE_I = 12,
  SDL_SCANCODE_L = 15,
  SDL_SCANCODE_Q = 20,
  SDL_SCANCODE_S = 22,
  SDL_SCANCODE_W = 26,
  SDL_SCANCODE_RETURN = 40,
  SDL_SCANCODE_ESCAPE = 41,
  SDL_SCANCODE_TAB = 43,
  SDL_SCANCODE_SPACE = 44,
  SDL_SCANCODE_F1 = 58,
  SDL_SCANCODE_F11 = 68,
  SDL_SCANCODE_F12 = 69,
  SDL_SCANCODE_DOWN = 81,
  SDL_SCANCODE_UP = 82,
  SDL_SCANCODE_KP_ENTER = 88,
  SDL_SCANCODE_LSHIFT = 225,
  SDL_SCANCODE_RSHIFT = 229
};

enum SDL_GamepadButton {
  SDL_GAMEPAD_BUTTON_SOUTH,
  SDL_GAMEPAD_BUTTON_EAST,
  SDL_GAMEPAD_BUTTON_WEST,
  SDL_GAMEPAD_BUTTON_NORTH,
  SDL_GAMEPAD_BUTTON_BACK,
  SDL_GAMEPAD_BUTTON_GUIDE,
  SDL_GAMEPAD_BUTTON_START,
  SDL_GAMEPAD_BUTTON_LEFT_STICK,
  SDL_GAMEPAD_BUTTON_RIGHT_STICK,
  SDL_GAMEPAD_BUTTON_LEFT_SHOULDER,
  SDL_GAMEPAD_BUTTON_RIGHT_SHOULDER,
  SDL_GAMEPAD_BUTTON_DPAD_UP,
  SDL_GAMEPAD_BUTTON_DPAD_DOWN,
  SDL_GAMEPAD_BUTTON_DPAD_LEFT,
  SDL_GAMEPAD_BUTTON_DPAD_RIGHT
};
enum SDL_GamepadAxis {
  SDL_GAMEPAD_AXIS_LEFTX,
  SDL_GAMEPAD_AXIS_LEFTY,
  SDL_GAMEPAD_AXIS_RIGHTX,
  SDL_GAMEPAD_AXIS_RIGHTY,
  SDL_GAMEPAD_AXIS_LEFT_TRIGGER,
  SDL_GAMEPAD_AXIS_RIGHT_TRIGGER
};
enum SDL_GamepadType {
  SDL_GAMEPAD_TYPE_UNKNOWN,
  SDL_GAMEPAD_TYPE_XBOX360,
  SDL_GAMEPAD_TYPE_PS3,
  SDL_GAMEPAD_TYPE_PS4,
  SDL_GAMEPAD_TYPE_PS5,
  SDL_GAMEPAD_TYPE_NINTENDO_SWITCH_PRO,
  SDL_GAMEPAD_TYPE_NINTENDO_SWITCH_JOYCON_LEFT,
  SDL_GAMEPAD_TYPE_NINTENDO_SWITCH_JOYCON_RIGHT,
  SDL_GAMEPAD_TYPE_NINTENDO_SWITCH_JOYCON_PAIR
};
enum SDL_GamepadButtonLabel { SDL_GAMEPAD_BUTTON_LABEL_UNKNOWN, SDL_GAMEPAD_BUTTON_LABEL_A };

enum SDL_EventType : uint32_t {
  SDL_EVENT_NONE,
  SDL_EVENT_QUIT,
  SDL_EVENT_WINDOW_RESIZED,
  SDL_EVENT_WINDOW_PIXEL_SIZE_CHANGED,
  SDL_EVENT_WINDOW_MAXIMIZED,
  SDL_EVENT_WINDOW_RESTORED,
  SDL_EVENT_WINDOW_FOCUS_LOST,
  SDL_EVENT_KEY_DOWN,
  SDL_EVENT_KEY_UP,
  SDL_EVENT_MOUSE_MOTION,
  SDL_EVENT_MOUSE_BUTTON_DOWN,
  SDL_EVENT_MOUSE_BUTTON_UP,
  SDL_EVENT_GAMEPAD_AXIS_MOTION,
  SDL_EVENT_GAMEPAD_BUTTON_DOWN,
  SDL_EVENT_GAMEPAD_BUTTON_UP,
  SDL_EVENT_GAMEPAD_ADDED,
  SDL_EVENT_GAMEPAD_REMOVED
};

struct SDL_Event {
  uint32_t type;
  union {
    struct { int32_t data1, data2; } window;
    struct { SDL_Scancode scancode; bool repeat; } key;
    struct { float x, y, xrel, yrel; } motion;
    struct { uint8_t button, clicks; float x, y; } button;
    struct { SDL_JoystickID which; } gdevice;
    struct { SDL_JoystickID which; uint8_t button; } gbutton;
    struct { SDL_JoystickID which; int16_t value; } gaxis;
  };
};

bool SDL_Init(uint32_t flags);
void SDL_Quit();
const char* SDL_GetError();
void SDL_free(void* memory);
const char* SDL_GetBasePath();
char* SDL_GetPrefPath(const char* org, const char* app);
bool SDL_ShowSimpleMessageBox(uint32_t flags, const char* title, const char* message, SDL_Window* window);

void SDL_PumpEvents();
bool SDL_PollEvent(SDL_Event* event);
const bool* SDL_GetKeyboardState(int* count);

// The window is the screen, whatever the game asks for.
SDL_Window* SDL_CreateWindow(const char* title, int w, int h, SDL_WindowFlags flags);
void SDL_DestroyWindow(SDL_Window* window);
bool SDL_GetWindowSize(SDL_Window* window, int* w, int* h);
bool SDL_GetWindowSizeInPixels(SDL_Window* window, int* w, int* h);
struct SDL_DisplayMode { int w, h; };
inline SDL_WindowFlags SDL_GetWindowFlags(SDL_Window*) { return SDL_WINDOW_FULLSCREEN; }
inline bool SDL_SetWindowFullscreen(SDL_Window*, bool) { return false; }
inline bool SDL_SetWindowFullscreenMode(SDL_Window*, const SDL_DisplayMode*) { return false; }
inline bool SDL_SetWindowSize(SDL_Window*, int, int) { return false; }
inline bool SDL_SetWindowPosition(SDL_Window*, int, int) { return false; }
inline bool SDL_RestoreWindow(SDL_Window*) { return false; }
inline bool SDL_SyncWindow(SDL_Window*) { return true; }
inline bool SDL_SetWindowRelativeMouseMode(SDL_Window*, bool) { return false; }
inline SDL_DisplayID SDL_GetDisplayForWindow(SDL_Window*) { return 1; }
inline const SDL_DisplayMode* SDL_GetDesktopDisplayMode(SDL_DisplayID) { return nullptr; }
inline SDL_DisplayMode** SDL_GetFullscreenDisplayModes(SDL_DisplayID, int*) { return nullptr; }
inline bool SDL_GetClosestFullscreenDisplayMode(SDL_DisplayID, int, int, float, bool, SDL_DisplayMode*) {
  return false;
}

// There is no pointer: the player uses a controller or a finger.
enum SDL_PixelFormat { SDL_PIXELFORMAT_RGBA32 };
struct SDL_Surface { void* pixels; int pitch; };
inline SDL_Surface* SDL_CreateSurface(int, int, SDL_PixelFormat) { return nullptr; }
inline SDL_Surface* SDL_CreateSurfaceFrom(int, int, SDL_PixelFormat, void*, int) { return nullptr; }
inline void SDL_DestroySurface(SDL_Surface*) {}
inline bool SDL_SetWindowIcon(SDL_Window*, SDL_Surface*) { return false; }
inline SDL_Cursor* SDL_CreateColorCursor(SDL_Surface*, int, int) { return nullptr; }
inline SDL_Cursor* SDL_GetDefaultCursor() { return nullptr; }
inline void SDL_DestroyCursor(SDL_Cursor*) {}
inline bool SDL_SetCursor(SDL_Cursor*) { return true; }
inline bool SDL_ShowCursor() { return true; }
inline bool SDL_HideCursor() { return true; }

inline int SDL_AddGamepadMappingsFromFile(const char*) { return 0; }
SDL_JoystickID* SDL_GetGamepads(int* count);
SDL_Gamepad* SDL_OpenGamepad(SDL_JoystickID id);
void SDL_CloseGamepad(SDL_Gamepad* pad);
bool SDL_GamepadConnected(SDL_Gamepad* pad);
SDL_JoystickID SDL_GetGamepadID(SDL_Gamepad* pad);
const char* SDL_GetGamepadName(SDL_Gamepad* pad);
SDL_GamepadType SDL_GetGamepadType(SDL_Gamepad* pad);
SDL_GamepadButtonLabel SDL_GetGamepadButtonLabel(SDL_Gamepad* pad, SDL_GamepadButton button);
bool SDL_GetGamepadButton(SDL_Gamepad* pad, SDL_GamepadButton button);
int16_t SDL_GetGamepadAxis(SDL_Gamepad* pad, SDL_GamepadAxis axis);
bool SDL_RumbleGamepad(SDL_Gamepad* pad, uint16_t low, uint16_t high, uint32_t ms);

enum SDL_AudioFormat { SDL_AUDIO_F32 };
struct SDL_AudioSpec { SDL_AudioFormat format; int channels, freq; };
enum : uint32_t { SDL_AUDIO_DEVICE_DEFAULT_PLAYBACK = 0xffffffff };
using SDL_AudioStreamCallback = void (*)(void* user, SDL_AudioStream* stream, int additional, int total);
SDL_AudioStream* SDL_OpenAudioDeviceStream(uint32_t device, const SDL_AudioSpec* spec,
                                           SDL_AudioStreamCallback callback, void* user);
bool SDL_ResumeAudioStreamDevice(SDL_AudioStream* stream);
bool SDL_PutAudioStreamData(SDL_AudioStream* stream, const void* data, int size);
void SDL_DestroyAudioStream(SDL_AudioStream* stream);

}  // namespace sdl3

#ifndef EMUGO_SDL3_ITSELF
using namespace sdl3;
#endif
