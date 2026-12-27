using System;

namespace UnityEngine.InputSystem {
public class InputControl { }
public class InputDevice : InputControl { }
public class Gamepad : InputDevice { }
public static class InputSystem {
  public static event Action onBeforeUpdate, onAfterUpdate;
  public static event LowLevel.InputDeviceCommandDelegate onDeviceCommand;
  public static TDevice AddDevice<TDevice>(string name = null) where TDevice : InputDevice => null;
  public static void QueueStateEvent<TState>(InputDevice device, TState state, double time = -1.0)
      where TState : struct, LowLevel.IInputStateTypeInfo { }
}
}
namespace UnityEngine.InputSystem.Utilities {
public struct FourCC {
  public static implicit operator int(FourCC code) => 0;
}
}
namespace UnityEngine.InputSystem.LowLevel {
public interface IInputStateTypeInfo { }
public struct InputDeviceCommand {
  public Utilities.FourCC type;
  public int sizeInBytes;
}
public unsafe delegate long? InputDeviceCommandDelegate(InputDevice device, InputDeviceCommand* command);
public struct GamepadState : IInputStateTypeInfo {
  public uint buttons;
  public Vector2 leftStick, rightStick;
  public float leftTrigger, rightTrigger;
}
}
