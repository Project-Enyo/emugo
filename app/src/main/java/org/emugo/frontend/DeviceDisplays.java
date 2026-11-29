package org.emugo.frontend;

import android.os.Build;
import android.hardware.display.DisplayManager;
import android.view.Display;
import java.util.Locale;

/** A few known handhelds; measured displays remain the fallback for every other device. */
final class DeviceDisplays {
  private enum Shape { WIDE, COMPACT }
  private static final class Known {
    final String brand, model;
    final Shape shape;
    final boolean dual;
    Known(String brand, String model, Shape shape, boolean dual) {
      this.brand = brand;
      this.model = model;
      this.shape = shape;
      this.dual = dual;
    }
  }
  private static final Known[] KNOWN = {
      new Known("ayn", "thor", Shape.WIDE, true),
      new Known("ayn", "odin", Shape.WIDE, false),
      new Known("ayaneo", "pocket ds", Shape.WIDE, true),
      new Known("ayaneo", "pocket air", Shape.WIDE, false),
      new Known("anbernic", "rg556", Shape.WIDE, false),
      new Known("anbernic", "rg cube", Shape.COMPACT, false),
      new Known("anbernic", "rg ds", Shape.COMPACT, true),
      new Known("konkr", "pocket block", Shape.COMPACT, false),
      new Known("konkr", "pocket fit", Shape.WIDE, false),
      new Known("retroid", "pocket duo", Shape.WIDE, true),
      new Known("retroid", "pocket 5", Shape.WIDE, false),
      new Known("mangmi", "air x", Shape.WIDE, false),
      new Known("mangmi", "air y", Shape.COMPACT, false),
  };

  private DeviceDisplays() {}

  private static Known known() {
    String brand = (Build.BRAND + " " + Build.MANUFACTURER).toLowerCase(Locale.ROOT);
    String model = Build.MODEL.toLowerCase(Locale.ROOT).replace('_', ' ');
    for (Known device : KNOWN)
      if (brand.contains(device.brand) && model.contains(device.model)) return device;
    // Some handheld firmware reports the model in the brand field only.
    for (Known device : KNOWN)
      if ((brand + " " + model).contains(device.model)) return device;
    return null;
  }

  static boolean wide(Display display) {
    if (display == null) return false;
    android.graphics.Point size = new android.graphics.Point();
    display.getRealSize(size);
    if (size.x <= size.y) return false;
    Known device = known();
    if (device != null) return device.shape == Shape.WIDE;
    int longSide = Math.max(size.x, size.y), shortSide = Math.min(size.x, size.y);
    return shortSide > 0 && longSide >= shortSide * 1.5f;
  }

  static boolean supportsSecondScreen(DisplayManager manager) {
    Known device = known();
    return device != null && device.dual || secondary(manager) != null;
  }

  static Display secondary(DisplayManager manager) {
    if (manager == null) return null;
    for (Display candidate : manager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION))
      if (candidate.getDisplayId() != Display.DEFAULT_DISPLAY
          && candidate.getState() == Display.STATE_ON) return candidate;
    for (Display candidate : manager.getDisplays())
      if (candidate.getDisplayId() != Display.DEFAULT_DISPLAY
          && candidate.getState() == Display.STATE_ON) return candidate;
    return null;
  }
}
