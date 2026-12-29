using System;
using System.IO;
using System.Reflection;
using UnityEngine;

namespace EmuGo {
/// <summary>
/// Between two scenes the game drops what the old areas left behind, but only when it believes memory
/// is short. It takes half of the device's memory for its own and does not count the textures, so on
/// a small handheld it never does, until Vulkan has no room for the next texture and Unity crashes.
/// This looks at what is really left and turns on the game's own switch for it.
/// </summary>
static class Memory {
  const long Available = 1500 << 10, Addresses = 2560 << 10; // in kB, like the files below
  static Action<bool> force;
  static bool broken, forcing;

  /// <summary>Now and then: the game asks before and after it loads a scene.</summary>
  public static void Update() {
    if (broken) return;
    try {
      if (force == null)
        force = (Action<bool>)Delegate.CreateDelegate(typeof(Action<bool>),
            typeof(CheatManager).GetProperty("IsForcingUnloads").GetSetMethod(true));
      // A 32-bit program can run out of addresses as well, however much memory there is.
      bool needed = Read("/proc/meminfo", "MemAvailable:") < Available
          || Read("/proc/self/status", "VmSize:") > Addresses;
      if (needed == forcing) return;
      force(needed);
      forcing = needed;
      Debug.Log("EmuGo: unloading between scenes " + (needed ? "on" : "off"));
    } catch (Exception e) {
      broken = true;
      Debug.LogError("EmuGo: the game decides alone when to unload: " + e);
    }
  }

  static long Read(string file, string name) {
    foreach (string line in File.ReadLines(file))
      if (line.StartsWith(name, StringComparison.Ordinal))
        return long.Parse(line.Substring(name.Length).Replace("kB", "").Trim());
    throw new IOException(name + " is not in " + file);
  }
}
}
