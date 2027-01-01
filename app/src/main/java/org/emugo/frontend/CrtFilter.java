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
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * The look of a tube television for consoles that were played on one. The picture first goes
 * through the television's signal ({@link TvSignal}: bleeding colours, melting dithering; arcade
 * machines had their screen wired directly and skip it). Then come scanlines, a faint red, green
 * and blue grille, and the glow of bright areas, which fills the gaps between their lines. Like
 * the Game Boy overlays it needs no OpenGL: a strip three pixels wide repeats across the picture
 * and is multiplied onto it, and the glow is a small blurred copy added on top.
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
  /** The glow is made from blocks of this many pixels; its strength is out of 255. */
  private static final int BLOCK = 4, GLOW = 44;

  private final Paint picture = new Paint(Paint.FILTER_BITMAP_FLAG);
  private final Paint overlay = new Paint();
  private final Matrix position = new Matrix();
  private BitmapShader shader;
  private int stripHeight, stripLines;
  /** null for arcade machines. */
  private final TvSignal signal;
  private final Paint glowPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
  private Bitmap glow;
  private int[] blocks = new int[0], blurred = blocks;

  CrtFilter(String system) {
    signal = WIRED.contains(system) ? null : new TvSignal();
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

  /** A new frame, changed in place: the signal, and the glow that goes with it. */
  void process(int[] pixels, int w, int h) {
    if (signal != null) signal.apply(pixels, w, h);
    int columns = w / BLOCK, rows = h / BLOCK;
    if (columns < 3 || rows < 3) {
      glow = null;
      return;
    }
    int n = columns * rows;
    if (blocks.length != n) {
      blocks = new int[n];
      blurred = new int[n];
    }
    for (int row = 0; row < rows; row++)
      for (int column = 0; column < columns; column++) {
        int r = 0, g = 0, b = 0;
        for (int y = 0; y < BLOCK; y++) {
          int at = (row * h / rows + y) * w + column * w / columns;
          for (int x = 0; x < BLOCK; x++) {
            int color = pixels[at + x];
            r += color >> 16 & 255;
            g += color >> 8 & 255;
            b += color & 255;
          }
        }
        // Squared, so dark and middle tones hardly glow.
        int area = BLOCK * BLOCK;
        r /= area;
        g /= area;
        b /= area;
        blocks[row * columns + column] = r * r / 255 << 16 | g * g / 255 << 8 | b * b / 255;
      }
    for (int row = 0; row < rows; row++) {
      int above = Math.max(0, row - 1) * columns, here = row * columns;
      int below = Math.min(rows - 1, row + 1) * columns;
      for (int column = 0; column < columns; column++) {
        int left = Math.max(0, column - 1), right = Math.min(columns - 1, column + 1);
        int a = blocks[above + left], b = blocks[above + column], c = blocks[above + right];
        int d = blocks[here + left], e = blocks[here + column], f = blocks[here + right];
        int g = blocks[below + left], i = blocks[below + column], j = blocks[below + right];
        // Red with blue, then green: the sums of sixteen bytes stay clear of each other.
        int redBlue = mean(a & 0xff00ff, b & 0xff00ff, c & 0xff00ff, d & 0xff00ff, e & 0xff00ff,
            f & 0xff00ff, g & 0xff00ff, i & 0xff00ff, j & 0xff00ff) & 0xff00ff;
        int green = mean(a & 0xff00, b & 0xff00, c & 0xff00, d & 0xff00, e & 0xff00, f & 0xff00,
            g & 0xff00, i & 0xff00, j & 0xff00) & 0xff00;
        blurred[here + column] = 0xff000000 | redBlue | green;
      }
    }
    if (glow == null || glow.getWidth() != columns || glow.getHeight() != rows)
      glow = Bitmap.createBitmap(columns, rows, Bitmap.Config.ARGB_8888);
    glow.setPixels(blurred, 0, columns, 0, 0, columns, rows);
  }

  private static int mean(
      int a, int b, int c, int d, int e, int f, int g, int i, int j) {
    return a + c + g + j + 2 * (b + d + f + i) + 4 * e >>> 4;
  }

  void draw(Canvas canvas, Bitmap frame, Rect target) {
    canvas.drawBitmap(frame, null, target, picture);
    if (target.isEmpty()) return;
    // Interlaced and high-resolution pictures have two rows for each line of the television.
    int lines = frame.getHeight() >= 400 ? frame.getHeight() / 2 : frame.getHeight();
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
