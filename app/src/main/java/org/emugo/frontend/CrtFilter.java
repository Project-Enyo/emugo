package org.emugo.frontend;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.Shader;
import android.os.Build;
import android.util.Log;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * The look of a tube television for consoles that were played on one. The picture first goes
 * through the television's signal ({@link TvSignal}: bleeding colours, melting dithering; arcade
 * machines had their screen wired directly and skip it). Then {@link CrtShader} draws the tube
 * itself. Before Android 13 there are no shaders for a canvas, and a simpler look stands in: a
 * strip three pixels wide with scanlines and a faint grille repeats across the picture and is
 * multiplied onto it, and the glow, a small blurred copy, is added on top.
 */
final class CrtFilter {
  static final String SETTING = "crtFilter";
  private static final Set<String> SYSTEMS = new HashSet<>(Arrays.asList("nes", "snes", "n64",
      "genesis", "mastersystem", "sg-1000", "segacd", "sega32x", "pcengine", "pcenginecd",
      "atari2600", "atari7800", "colecovision", "msx", "psx", "arcade", "fbneo", "neogeo", "cps1",
      "cps2", "cps3"));
  private static final Set<String> WIRED = new HashSet<>(
      Arrays.asList("arcade", "fbneo", "neogeo", "cps1", "cps2", "cps3"));
  /** How much light is missing between two lines, and from the other colours of a stripe. */
  private static final double LINE_DEPTH = .36, GRILLE_DEPTH = .14;
  /** Makes up for most of the light the lines and the grille take. */
  private static final float GAIN = 1.15f;
  /** The glow is this many blocks wide and high; its strength is out of 255. */
  private static final int GLOW_COLUMNS = 80, GLOW_ROWS = 60, GLOW = 44;

  private final Paint picture = new Paint(Paint.FILTER_BITMAP_FLAG);
  private final Paint overlay = new Paint();
  private final Matrix position = new Matrix();
  private BitmapShader shader;
  private int stripHeight, stripLines;
  /** null for arcade machines. */
  private final TvSignal signal;
  private final Paint glowPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
  /** null before Android 13. */
  private final CrtShader shaderLook;
  /** Used in turn, as the GPU may still be reading the ones before. */
  private final Bitmap[] frames = new Bitmap[3], glows = new Bitmap[3];
  private int turn;
  private final int[] light = new int[3 * GLOW_COLUMNS * GLOW_ROWS], rowsDone = light.clone();
  private final int[] glowPixels = new int[GLOW_COLUMNS * GLOW_ROWS];

  CrtFilter(String system) {
    signal = WIRED.contains(system) ? null : new TvSignal();
    shaderLook = createShader(signal == null);
    glowPaint.setAlpha(GLOW);
    glowPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.ADD));
    ColorMatrix gain = new ColorMatrix();
    gain.setScale(GAIN, GAIN, GAIN, 1);
    picture.setColorFilter(new ColorMatrixColorFilter(gain));
    overlay.setFilterBitmap(false);
    overlay.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.MULTIPLY));
  }

  static boolean suits(String system) {
    return SYSTEMS.contains(system);
  }

  private static CrtShader createShader(boolean wired) {
    if (Build.VERSION.SDK_INT < 33) return null;
    try {
      return new CrtShader(wired);
    } catch (RuntimeException e) {
      Log.w("EmuGo", "No CRT shader on this device", e);
      return null;
    }
  }

  /** Whether {@link #draw} needs a canvas that the GPU draws. */
  boolean needsGpu() {
    return shaderLook != null;
  }

  /** The bitmap to draw for a new frame, whose pixels are changed in place. */
  Bitmap frame(int[] pixels, int w, int h) {
    if (signal != null) signal.apply(pixels, w, h);
    turn = (turn + 1) % frames.length;
    frames[turn] = sized(frames[turn], w, h);
    frames[turn].setPixels(pixels, 0, w, 0, 0, w, h);
    makeGlow(pixels, w, h);
    glows[turn] = sized(glows[turn], GLOW_COLUMNS, GLOW_ROWS);
    glows[turn].setPixels(glowPixels, 0, GLOW_COLUMNS, 0, 0, GLOW_COLUMNS, GLOW_ROWS);
    return frames[turn];
  }

  private static Bitmap sized(Bitmap old, int w, int h) {
    return old != null && old.getWidth() == w && old.getHeight() == h
        ? old : Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
  }

  private void makeGlow(int[] pixels, int w, int h) {
    for (int row = 0, out = 0; row < GLOW_ROWS; row++) {
      int top = row * h / GLOW_ROWS, bottom = Math.max(top + 1, (row + 1) * h / GLOW_ROWS);
      for (int column = 0; column < GLOW_COLUMNS; column++, out += 3) {
        int left = column * w / GLOW_COLUMNS;
        int right = Math.max(left + 1, (column + 1) * w / GLOW_COLUMNS);
        int r = 0, g = 0, b = 0;
        for (int y = top; y < bottom; y++)
          for (int x = left; x < right; x++) {
            int color = pixels[y * w + x];
            r += color >> 16 & 255;
            g += color >> 8 & 255;
            b += color & 255;
          }
        // Squared, so dark and middle tones hardly glow.
        int area = (bottom - top) * (right - left);
        r /= area;
        g /= area;
        b /= area;
        light[out] = r * r;
        light[out + 1] = g * g;
        light[out + 2] = b * b;
      }
    }
    blur(light, rowsDone, 3, GLOW_COLUMNS, 3 * GLOW_COLUMNS, GLOW_ROWS);
    blur(rowsDone, light, 3 * GLOW_COLUMNS, GLOW_ROWS, 3, GLOW_COLUMNS);
    for (int i = 0, in = 0; i < glowPixels.length; i++, in += 3)
      glowPixels[i] = 0xff000000 | glowValue(light[in]) << 16 | glowValue(light[in + 1]) << 8
          | glowValue(light[in + 2]);
  }

  /** The shader squares the value again: 8 bits of light alone would show steps in the dark. */
  private int glowValue(int squared) {
    return shaderLook != null ? (int) Math.round(Math.sqrt(squared)) : squared / 255;
  }

  /** Spreads each of count values, step apart, over two neighbours to either side. */
  private static void blur(int[] in, int[] out, int step, int count, int lineStep, int lines) {
    for (int line = 0; line < lines; line++)
      for (int i = 0; i < count; i++) {
        int start = line * lineStep;
        int a = start + Math.max(0, i - 2) * step, b = start + Math.max(0, i - 1) * step;
        int c = start + i * step;
        int d = start + Math.min(count - 1, i + 1) * step;
        int e = start + Math.min(count - 1, i + 2) * step;
        for (int k = 0; k < 3; k++)
          out[c + k] = in[a + k] + in[e + k] + 4 * (in[b + k] + in[d + k]) + 6 * in[c + k] >> 4;
      }
  }

  /** Draws a bitmap that came from {@link #frame}. */
  void draw(Canvas canvas, Bitmap frame, Rect target) {
    Bitmap glow = glows[turn];
    // Interlaced and high-resolution pictures have two rows for each line of the television.
    int lines = frame.getHeight() >= 400 ? frame.getHeight() / 2 : frame.getHeight();
    if (shaderLook != null && glow != null && !target.isEmpty()) {
      shaderLook.draw(canvas, frame, glow, lines, target);
      return;
    }
    canvas.drawBitmap(frame, null, target, picture);
    if (target.isEmpty()) return;
    if (shader == null || stripHeight != target.height() || stripLines != lines)
      buildStrip(target.height(), lines);
    position.setTranslate(target.left, target.top);
    shader.setLocalMatrix(position);
    overlay.setShader(shader);
    canvas.drawRect(target, overlay);
    if (glow != null) canvas.drawBitmap(glow, null, target, glowPaint);
  }

  private void buildStrip(int height, int lines) {
    int[] pixels = new int[3 * height];
    double size = height / (double) lines;
    // Lines thinner than two pixels would only flicker and darken: the grille stays alone.
    double depth = size >= 2 ? LINE_DEPTH : 0;
    double turn = 2 * Math.PI / size;
    for (int y = 0; y < height; y++) {
      // Darkest between two lines. The mean over the whole pixel, not a sample at one point, so
      // sizes that are not a whole number of pixels show no bands.
      double gap = .5 + (Math.sin(turn * (y + 1)) - Math.sin(turn * y)) / (2 * turn);
      double light = 1 - depth * gap;
      int full = (int) Math.round(255 * light);
      int dim = (int) Math.round(255 * light * (1 - GRILLE_DEPTH));
      pixels[y * 3] = 0xff000000 | full << 16 | dim << 8 | dim;
      pixels[y * 3 + 1] = 0xff000000 | dim << 16 | full << 8 | dim;
      pixels[y * 3 + 2] = 0xff000000 | dim << 16 | dim << 8 | full;
    }
    shader = new BitmapShader(Bitmap.createBitmap(pixels, 3, height, Bitmap.Config.ARGB_8888),
        Shader.TileMode.REPEAT, Shader.TileMode.CLAMP);
    stripHeight = height;
    stripLines = lines;
  }
}
