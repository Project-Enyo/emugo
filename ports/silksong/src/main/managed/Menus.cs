using System;
using System.Collections.Generic;
using System.Reflection;
using GlobalEnums;
using UnityEngine;
using UnityEngine.SceneManagement;
using UnityEngine.UI;

namespace EmuGo {
/// <summary>
/// Leaves out the menu entries that only make sense on a PC and starts with the lowest graphics
/// settings. The entries go before a menu sets itself up, the same way the game hides its own.
/// </summary>
static class Menus {
  /// <summary>Menu, then the entries to leave out.</summary>
  static readonly Dictionary<string, string[]> Unwanted = new Dictionary<string, string[]> {
    { "MainMenuButtons", new[] { "QuitGameButton" } }, // EmuGo's own menu ends the game
    { "OptionsMenuScreen", new[] { "KeyboardOptionsButton" } },
    { "VideoMenuScreen", new[] { "ResolutionOption", "FullscreenOption", "VSyncOption",
        "FrameCapOption", "DisplayOption", "DefaultsButton" } },
    // The game's defaults are the highest settings.
    { "AdvancedVideoMenuScreen", new[] { "DefaultsButton" } },
    { "AdvancedControllerMenuScreen", new[] { "NativeInputOption", "XInputOption", "MfiOption" } },
  };
  const BindingFlags Private = BindingFlags.Instance | BindingFlags.NonPublic;
  static readonly FieldInfo Entries = typeof(MenuButtonList).GetField("entries", Private);
  static readonly FieldInfo Started = typeof(MenuButtonList).GetField("started", Private);

  static readonly HashSet<int> done = new HashSet<int>();
  static readonly List<MenuSelectable> top = new List<MenuSelectable>();
  static int until, next;
  static bool broken;

  public static void Init() {
    Defaults();
    SceneManager.sceneLoaded += (scene, mode) => { until = Time.frameCount + 900; next = 0; Look(); };
  }

  /// <summary>Written once, so that the player can still choose something else.</summary>
  static void Defaults() {
    const string mark = "EmuGoLowest";
    if (PlayerPrefs.HasKey(mark)) return;
    PlayerPrefs.SetInt("VidParticles", 0);
    PlayerPrefs.SetInt("ShaderQuality", 0);
    PlayerPrefs.SetInt("VidDithering", 0);
    PlayerPrefs.SetInt("VidNoise", 0);
    PlayerPrefs.SetInt("VidVSync", 1);
    PlayerPrefs.SetInt(mark, 1);
    PlayerPrefs.Save();
  }

  /// <summary>Every frame: the menus come a while after their scene.</summary>
  public static void Update() {
    if (Time.frameCount < until && Time.frameCount >= next) Look();
    // Back in the main menu asks whether to quit; the game sets that again now and then.
    foreach (MenuSelectable button in top)
      if (button && button.cancelAction == CancelAction.GoToExitPrompt)
        button.cancelAction = CancelAction.DoNothing;
  }

  static void Look() {
    if (broken) return;
    next = Time.frameCount + 15;
    try {
      foreach (MenuButtonList list in UnityEngine.Object.FindObjectsByType<MenuButtonList>(
          FindObjectsInactive.Include, FindObjectsSortMode.None))
        if (done.Add(list.GetInstanceID())) Clean(list);
    } catch (Exception e) {
      broken = true;
      Debug.LogError("EmuGo: menus stay as they are: " + e);
    }
  }

  static void Clean(MenuButtonList list) {
    string[] unwanted;
    if (!Unwanted.TryGetValue(list.gameObject.name, out unwanted)) return;
    Array entries = (Array)Entries.GetValue(list);
    Type type = entries.GetType().GetElementType();
    PropertyInfo selectable = type.GetProperty("Selectable"), parent = type.GetProperty("AlsoAffectParent");
    List<object> kept = new List<object>();
    foreach (object entry in entries) {
      Selectable button = (Selectable)selectable.GetValue(entry, null);
      if (button && Array.IndexOf(unwanted, button.name) >= 0) {
        button.interactable = false;
        button.gameObject.SetActive(false);
        if ((bool)parent.GetValue(entry, null)) button.transform.parent.gameObject.SetActive(false);
        continue;
      }
      kept.Add(entry);
      if (list.gameObject.name == "MainMenuButtons" && button is MenuSelectable)
        top.Add((MenuSelectable)button);
    }
    top.RemoveAll(b => !b);
    Array rest = Array.CreateInstance(type, kept.Count);
    for (int i = 0; i < kept.Count; i++) rest.SetValue(kept[i], i);
    Entries.SetValue(list, rest);
    if ((bool)Started.GetValue(list)) list.SetupActive();
  }
}
}
