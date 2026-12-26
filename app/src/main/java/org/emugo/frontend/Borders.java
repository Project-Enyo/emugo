package org.emugo.frontend;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Rect;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Picture borders around games that leave space at the sides.
 *
 * <p>NSO (drawn by NsoFrame): a halftone fade from the screen edges into black, a game window with rounded corners and
 * the player icon at the top left. Drawn to the layout of the original 1920x1080 artwork, scaled
 * to the screen, so it fits any screen and picture size.
 *
 * <p>Console: bezels from the Slot firmware (GPL-3.0), downloaded on first use and not bundled.
 * The game is placed in the bezel's transparent window.
 */
final class Borders {
  static final String NSO = "NSO";
  static final String CONSOLE = "Console";
  static final String NONE = "None";
  private static final String SLOT =
      "https://raw.githubusercontent.com/fragilesilver/slot-fragile/fragile/card/Bezels/";

  private Borders() {}

  static String style(Library library) {
    return library.get("borders", NSO);
  }

  /** The Slot bezel file for a system, or null when Slot has none. */
  private static String slotBezel(String system) {
    return "gb".equals(system) || "gbc".equals(system) ? "GB/Classic.png" : null;
  }

  static boolean hasConsoleBezel(String system) {
    return slotBezel(system) != null;
  }

  /** Blocking: the stored bezel, downloaded first if needed; null when unavailable. */
  static Bitmap consoleBezel(Context context, String system) {
    String name = slotBezel(system);
    if (name == null) return null;
    File file = new File(context.getFilesDir(), "bezels/slot/" + name);
    if (!file.exists() || file.length() == 0) {
      try {
        HttpURLConnection c =
            (HttpURLConnection) new URL(SLOT + name.replace(" ", "%20")).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(20000);
        if (c.getResponseCode() != 200) return null;
        file.getParentFile().mkdirs();
        File part = new File(file.getPath() + ".part");
        try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(part)) {
          byte[] buffer = new byte[16384];
          int n;
          while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        }
        if (!part.renameTo(file)) return null;
      } catch (Exception e) {
        return null;
      }
    }
    BitmapFactory.Options options = new BitmapFactory.Options();
    options.inMutable = false;
    return BitmapFactory.decodeFile(file.getPath(), options);
  }

  /** The transparent window of a bezel, in bezel pixels; the whole bezel when it has none. */
  static Rect window(Bitmap bezel) {
    int w = bezel.getWidth(), h = bezel.getHeight();
    int cx = w / 2, cy = h / 2;
    if (alpha(bezel, cx, cy) > 8) return new Rect(0, 0, w, h);
    int left = cx, right = cx, top = cy, bottom = cy;
    while (left > 0 && alpha(bezel, left - 1, cy) <= 8) left--;
    while (right < w - 1 && alpha(bezel, right + 1, cy) <= 8) right++;
    while (top > 0 && alpha(bezel, cx, top - 1) <= 8) top--;
    while (bottom < h - 1 && alpha(bezel, cx, bottom + 1) <= 8) bottom++;
    return new Rect(left, top, right + 1, bottom + 1);
  }

  private static int alpha(Bitmap bitmap, int x, int y) {
    return bitmap.getPixel(x, y) >>> 24;
  }
}
