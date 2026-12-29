// The few classes of the game that EmuGo.Silksong touches, by name only.
using GlobalEnums;
using UnityEngine;

public class MenuButtonList : MonoBehaviour {
  public void SetupActive() { }
}
public class InputHandler : MonoBehaviour {
  public GamepadType activeGamepadType;
}
public class CheatManager : MonoBehaviour {
  public static bool IsForcingUnloads { get; private set; }
}
namespace GlobalEnums {
public enum CancelAction { DoNothing, GoToExitPrompt = 6 }
public enum GamepadType { NONE, XBOX_360 = 3, PS4 }
}
namespace UnityEngine.UI {
public class MenuSelectable : Selectable {
  public CancelAction cancelAction;
}
}
