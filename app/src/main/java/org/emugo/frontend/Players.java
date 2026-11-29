package org.emugo.frontend;

import android.view.InputDevice;

/**
 * Which controller plays which player on this device. The handheld's own controls (anything not
 * external) count as one controller. The first controller used is player 1; the next external
 * one becomes player 2. A third controller is ignored until a player is reset.
 */
final class Players {
  interface Listener {
    void onPlayerTwo(String name);
  }

  private static final String BUILT_IN = "built-in";
  private final String[] ids = new String[2];
  private final String[] names = new String[2];
  private final Listener listener;

  Players(Listener listener) {
    this.listener = listener;
  }

  private static String id(InputDevice device) {
    return device.isExternal() ? device.getDescriptor() : BUILT_IN;
  }

  /** The player a device's input belongs to (0 or 1), or -1 for a controller without one. */
  int port(InputDevice device) {
    if (device == null || device.isVirtual()) return 0;
    String id = id(device);
    if (id.equals(ids[0])) return 0;
    if (id.equals(ids[1])) return 1;
    if (ids[0] == null) {
      ids[0] = id;
      names[0] = device.getName();
      return 0;
    }
    if (ids[1] == null && device.isExternal()) {
      ids[1] = id;
      names[1] = device.getName();
      if (listener != null) listener.onPlayerTwo(names[1]);
      return 1;
    }
    return -1;
  }

  /** The name of a player's controller, or null when none is assigned. */
  String name(int port) {
    return ids[port] == null ? null : BUILT_IN.equals(ids[port]) ? null : names[port];
  }

  boolean assigned(int port) {
    return ids[port] != null;
  }

  boolean builtIn(int port) {
    return BUILT_IN.equals(ids[port]);
  }

  void swap() {
    String id = ids[0], name = names[0];
    ids[0] = ids[1];
    names[0] = names[1];
    ids[1] = id;
    names[1] = name;
  }

  /** Player 2 is free again; the next new controller takes it. */
  void resetPlayerTwo() {
    ids[1] = null;
    names[1] = null;
  }

  /** A controller was disconnected: its player is free again. */
  void removed(InputDevice device) {
    if (device == null) return;
    String id = id(device);
    for (int port = 0; port < 2; port++)
      if (id.equals(ids[port])) {
        ids[port] = null;
        names[port] = null;
      }
  }
}
