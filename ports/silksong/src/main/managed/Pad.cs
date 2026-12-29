using System;
using System.Runtime.InteropServices;
using System.Threading;
using GlobalEnums;
using UnityEngine;
using UnityEngine.InputSystem;
using UnityEngine.InputSystem.LowLevel;
using GamepadState = UnityEngine.InputSystem.LowLevel.GamepadState; // the game has one, too

namespace EmuGo {
/// <summary>
/// The game's own input library is the one for Linux and does not know Android's controllers. This
/// adds one that carries what the Android side reads from the real ones, and the rumble back.
/// </summary>
public static class Pad {
  // The struct "shared" in silksong.c.
  const int Buttons = 4, Axes = 8, Height = 32, PlayStation = 36, Rumble = 40;
  static IntPtr shared;
  static Gamepad pad;
  static InputHandler handler;
  static int version = -1, height, checkedAt;

  /// <summary>Unity calls this before the first scene; GameData.java puts it on its list.</summary>
  static void Init() {
    ulong address;
    if (!ulong.TryParse(Environment.GetEnvironmentVariable("EMUGO_SILKSONG"), out address)) {
      Debug.LogError("EmuGo: started without its Android side");
      return;
    }
    // In 32 bits, IntPtr takes an address in the upper half only as a negative number.
    shared = IntPtr.Size == 4 ? new IntPtr(unchecked((int)address)) : new IntPtr(unchecked((long)address));
    height = Marshal.ReadInt32(shared, Height);
    pad = InputSystem.AddDevice<Gamepad>("EmuGo Controller");
    InputSystem.onBeforeUpdate += Feed;
    InputSystem.onAfterUpdate += Frame;
    unsafe { InputSystem.onDeviceCommand += Command; }
    Resize();
    Menus.Init();
  }

  /// <summary>The GPU of a small handheld cannot fill 1080p; Android scales the picture up.</summary>
  static void Resize() {
    Screen.SetResolution(height * 16 / 9, height, FullScreenMode.FullScreenWindow);
  }

  static float Number(int offset) {
    return BitConverter.Int32BitsToSingle(Marshal.ReadInt32(shared, offset));
  }

  static void Feed() {
    int before = Marshal.ReadInt32(shared, 0);
    if (before == version || (before & 1) != 0) return;
    Thread.MemoryBarrier();
    GamepadState state = new GamepadState {
      buttons = (uint)Marshal.ReadInt32(shared, Buttons),
      leftStick = new Vector2(Number(Axes), Number(Axes + 4)),
      rightStick = new Vector2(Number(Axes + 8), Number(Axes + 12)),
      leftTrigger = Number(Axes + 16),
      rightTrigger = Number(Axes + 20)
    };
    Thread.MemoryBarrier();
    if (Marshal.ReadInt32(shared, 0) != before) return; // changed meanwhile; next frame
    version = before;
    InputSystem.QueueStateEvent(pad, state);
  }

  /// <summary>What the game sends to the controller.</summary>
  static unsafe long? Command(InputDevice device, InputDeviceCommand* command) {
    const int rumble = 'R' << 24 | 'M' << 16 | 'B' << 8 | 'L';
    if (device != pad || command->type != rumble) return null;
    int* motors = (int*)(command + 1);
    Marshal.WriteInt32(shared, Rumble, motors[0]);
    Marshal.WriteInt32(shared, Rumble + 4, motors[1]);
    return 1;
  }

  static void Frame() {
    Menus.Update();
    if (Time.frameCount - checkedAt < 60) return;
    checkedAt = Time.frameCount;
    Memory.Update();
    // The game sets its own now and then, as after a video.
    if (Screen.height != height) Resize();
    if (Marshal.ReadInt32(shared, PlayStation) == 0) return;
    if (!handler) handler = UnityEngine.Object.FindAnyObjectByType<InputHandler>();
    if (handler && handler.activeGamepadType == GamepadType.XBOX_360)
      handler.activeGamepadType = GamepadType.PS4;
  }
}
}
