package org.emugo.shared;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.Shader;

/** The NSO border: the same around the built-in emulators and around ports. */
public final class NsoFrame {
  private NsoFrame() {}

  /** Pictures that already fill the width get no border. */
  public static boolean leavesSpace(RectF picture, int viewWidth) {
    return picture.left >= viewWidth * 0.06f;
  }

  /**
   * The NSO frame for a screen of width x height with the game at picture: opaque everywhere
   * except the rounded game window. Drawn over the game.
   */
  public static Bitmap draw(int width, int height, RectF picture, Bitmap avatar) {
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
