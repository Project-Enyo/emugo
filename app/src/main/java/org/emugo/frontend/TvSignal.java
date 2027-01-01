package org.emugo.frontend;

/**
 * What the aerial or composite cable did to a console's picture. A television receives brightness
 * with little detail and colour with far less, so colours bleed sideways (a little to the right)
 * and dithering of neighbouring pixels melts into the shade or transparency its artists meant.
 * The widths follow the line of the television, not the pixel: 320 pixels melt more than 256.
 */
final class TvSignal {
  /** Spread of brightness and colour as a part of the line's length. */
  private static final double LUMA = .0023, CHROMA = .0085;

  private int width;
  /** Weights of a pixel and its neighbours at each distance; together 1024. */
  private int[] luma = new int[0];
  private int box, delay;
  private int[] y = new int[0], blue = y, red = y, scratch = y;

  /** Softens the rows of pixels in place. */
  void apply(int[] pixels, int w, int h) {
    if (w < 16) return;
    if (w != width) prepare(w);
    int reach = luma.length - 1;
    for (int row = 0; row < h; row++) {
      int start = row * w;
      for (int x = 0; x < w; x++) {
        int color = pixels[start + x];
        int r = color >> 16 & 255, g = color >> 8 & 255, b = color & 255;
        int bright = 77 * r + 150 * g + 29 * b;
        y[reach + x] = bright;
        blue[x] = (b << 8) - bright;
        red[x] = (r << 8) - bright;
      }
      for (int i = 0; i < reach; i++) {
        y[i] = y[reach];
        y[reach + w + i] = y[reach + w - 1];
      }
      spread(blue, w, delay);
      spread(blue, w, 0);
      spread(red, w, delay);
      spread(red, w, 0);
      for (int x = 0; x < w; x++) {
        int at = reach + x;
        int bright = y[at] * luma[0];
        for (int i = 1; i <= reach; i++) bright += (y[at - i] + y[at + i]) * luma[i];
        bright >>= 10;
        int b = blue[x], r = red[x];
        int g = (29 * b + 77 * r) / 150;
        pixels[start + x] = 0xff000000 | clamp(bright + r) << 16 | clamp(bright - g) << 8
            | clamp(bright + b);
      }
    }
  }

  private void prepare(int w) {
    width = w;
    double sigma = w * LUMA;
    int reach = Math.max(1, Math.min(4, (int) Math.ceil(sigma * 2)));
    double[] weights = new double[reach + 1];
    double sum = 0;
    for (int i = 0; i <= reach; i++) {
      weights[i] = Math.exp(-i * i / (2 * sigma * sigma));
      sum += i == 0 ? weights[i] : 2 * weights[i];
    }
    luma = new int[reach + 1];
    int rest = 1024;
    for (int i = 1; i <= reach; i++) {
      luma[i] = (int) Math.round(1024 * weights[i] / sum);
      rest -= 2 * luma[i];
    }
    luma[0] = rest;
    // Two running means of this width spread the colour like a bell curve, at any width for free.
    double spread = w * CHROMA;
    box = Math.max(1, (int) Math.round((Math.sqrt(6 * spread * spread + 1) - 1) / 2));
    delay = Math.round(w / 320f);
    y = new int[w + 2 * reach];
    blue = new int[w];
    red = new int[w];
    scratch = new int[w];
  }

  /** The running mean over box pixels to either side, taken from shift pixels to the left. */
  private void spread(int[] values, int w, int shift) {
    System.arraycopy(values, 0, scratch, 0, w);
    int count = 2 * box + 1, last = w - 1, sum = 0;
    for (int i = -box; i <= box; i++) sum += scratch[Math.max(0, Math.min(last, i - shift))];
    for (int x = 0; x < w; x++) {
      values[x] = sum / count;
      int in = x + 1 + box - shift, out = x - box - shift;
      sum += scratch[in < 0 ? 0 : Math.min(in, last)] - scratch[out < 0 ? 0 : Math.min(out, last)];
    }
  }

  private static int clamp(int value) {
    value = value + 128 >> 8;
    return value < 0 ? 0 : Math.min(value, 255);
  }
}
