// What EmuGo.Silksong uses of Unity: names and signatures to compile against, without any content.
using System;

namespace UnityEngine {
public class Object {
  public string name { get => null; set { } }
  public int GetInstanceID() => 0;
  public static implicit operator bool(Object exists) => false;
  public static T FindAnyObjectByType<T>() where T : Object => null;
  public static T[] FindObjectsByType<T>(FindObjectsInactive inactive, FindObjectsSortMode sort) where T : Object => null;
}
public class Component : Object {
  public GameObject gameObject => null;
  public Transform transform => null;
}
public class Behaviour : Component { }
public class MonoBehaviour : Behaviour { }
public class Transform : Component {
  public Transform parent { get => null; set { } }
}
public sealed class GameObject : Object {
  public void SetActive(bool value) { }
}
public enum FindObjectsInactive { Exclude, Include }
public enum FindObjectsSortMode { None, InstanceID }
public enum FullScreenMode { ExclusiveFullScreen, FullScreenWindow, MaximizedWindow, Windowed }
public struct Vector2 {
  public float x, y;
  public Vector2(float x, float y) { this.x = x; this.y = y; }
}
public static class Debug {
  public static void Log(object message) { }
  public static void LogError(object message) { }
}
public static class Screen {
  public static int height => 0;
  public static void SetResolution(int width, int height, FullScreenMode mode) { }
}
public static class Time {
  public static int frameCount => 0;
}
public static class PlayerPrefs {
  public static void SetInt(string key, int value) { }
  public static bool HasKey(string key) => false;
  public static void Save() { }
}
}
namespace UnityEngine.Events {
public delegate void UnityAction<T0, T1>(T0 arg0, T1 arg1);
}
namespace UnityEngine.SceneManagement {
public struct Scene { }
public enum LoadSceneMode { Single, Additive }
public class SceneManager {
  public static event Events.UnityAction<Scene, LoadSceneMode> sceneLoaded;
}
}
