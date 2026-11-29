package org.emugo.frontend;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Picture borders around games that leave space at the sides.
 *
 * <p>NSO: a halftone fade from the screen edges into black, a game window with rounded corners and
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

  /** Pictures that already fill the width get no border. */
  static boolean leavesSpace(RectF picture, int viewWidth) {
    return picture.left >= viewWidth * 0.06f;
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

  /**
   * The NSO frame for a screen of width x height with the game at picture: opaque everywhere
   * except the rounded game window. Drawn over the game.
   */
  static Bitmap nso(int width, int height, RectF picture, Bitmap avatar) {
    Bitmap out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
    Canvas canvas = new Canvas(out);
    canvas.drawColor(0xff000000);
    float s = height / 1080f;
    Paint dots = new Paint(Paint.ANTI_ALIAS_FLAG);
    // The artwork: a 16 px grid with every other 8 px row offset by half, grey #262626 with black
    // holes that grow linearly from the screen edge until they close about 15 px before the game window.
    float margin = 15 * s;
    halftone(canvas, dots, 0, picture.left - margin, height, s, false);
    halftone(canvas, dots, picture.right + margin, width, height, s, true);
    Paint clear = new Paint(Paint.ANTI_ALIAS_FLAG);
    clear.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
    // Rounded only when there is black above and below; a picture that runs the full height
    // would show its corners cut against the screen edge.
    boolean fullHeight = picture.top < 1 && picture.bottom > height - 1;
    float radius = fullHeight ? 0 : 20 * s;
    canvas.drawRoundRect(picture, radius, radius, clear);
    if (avatar != null) {
      // Player icon: a 67 px circle at (41, 48) with a white ring around a 64 px picture.
      float cx = 74.5f * s, cy = 81.5f * s;
      Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
      ring.setColor(0xffffffff);
      canvas.drawCircle(cx, cy, 33.5f * s, ring);
      float inner = 32 * s;
      Paint image = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
      BitmapShader shader =
          new BitmapShader(avatar, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
      android.graphics.Matrix matrix = new android.graphics.Matrix();
      float side = Math.min(avatar.getWidth(), avatar.getHeight());
      float scale = inner * 2 / side;
      matrix.setScale(scale, scale);
      matrix.postTranslate(cx - avatar.getWidth() * scale / 2, cy - avatar.getHeight() * scale / 2);
      shader.setLocalMatrix(matrix);
      image.setShader(shader);
      canvas.drawCircle(cx, cy, inner, image);
    }
    return out;
  }

  private static void halftone(
      Canvas canvas, Paint paint, float from, float to, int height, float s, boolean mirrored) {
    float span = to - from;
    if (span < 8 * s) return;
    paint.setColor(0xff262626);
    canvas.drawRect(from, 0, to, height, paint);
    paint.setColor(0xff000000);
    float pitch = 16 * s, row = 8 * s;
    int rows = (int) Math.ceil(height / row) + 1;
    for (int j = 0; j < rows; j++) {
      float y = j * row;
      float offset = (j % 2) * pitch / 2;
      for (float x = offset; x <= span + pitch; x += pitch) {
        // 0 at the screen edge, 1 where the dots close up.
        float t = Math.min(1f, x / span);
        float r = 8.5f * t * s;  // measured from the artwork: nothing at the edge, 14 px late on
        if (r < 0.5f) continue;
        float px = mirrored ? to - x : from + x;
        canvas.drawCircle(px, y, r, paint);
      }
    }
    paint.setColor(0xff000000);
  }
}
