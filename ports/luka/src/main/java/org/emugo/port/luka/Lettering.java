package org.emugo.port.luka;

/** Cuts the lettering out of the game's title screen, by its colours; it keeps a violet edge. */
final class Lettering {
  private static final int LEFT = 108, TOP = 56, RIGHT = 406, BOTTOM = 143, SCALE = 4;
  static final int WIDTH = (RIGHT - LEFT) * SCALE, HEIGHT = (BOTTOM - TOP) * SCALE;
  /** LUKA in orange stands above the light subtitle. */
  private static final int SUBTITLE = 54, LUKA_LEFT = 78, LUKA_RIGHT = 216;
  private static final int EDGE = 7, SPECK = 90, VIOLET = 0x2a1446;

  private Lettering() {}

  /** From ARGB pixels to WIDTH times HEIGHT of them. */
  static int[] cut(int[] title, int stride) {
    int[] colours = new int[WIDTH * HEIGHT];
    float[] letters = new float[WIDTH * HEIGHT];
    for (int y = 0; y < HEIGHT; y++)
      for (int x = 0; x < WIDTH; x++) {
        float px = LEFT + (x + 0.5f) / SCALE - 0.5f, py = TOP + (y + 0.5f) / SCALE - 0.5f;
        int left = (int) px, top = (int) py, at = top * stride + left;
        float fx = px - left, fy = py - top;
        int[] rgb = new int[3];
        for (int c = 0; c < 3; c++) {
          int shift = 16 - 8 * c;
          float upper = mix(title[at] >> shift & 255, title[at + 1] >> shift & 255, fx);
          float lower =
              mix(title[at + stride] >> shift & 255, title[at + stride + 1] >> shift & 255, fx);
          rgb[c] = Math.round(mix(upper, lower, fy));
        }
        int i = y * WIDTH + x;
        colours[i] = rgb[0] << 16 | rgb[1] << 8 | rgb[2];
        if (y >= SUBTITLE * SCALE)
          letters[i] = step(Math.min(rgb[0], Math.min(rgb[1], rgb[2])), 70, 130);
        else if (x >= LUKA_LEFT * SCALE && x < LUKA_RIGHT * SCALE && rgb[0] >= rgb[1])
          letters[i] = step(rgb[0] - rgb[2], 55, 100) * step(rgb[0], 110, 170);
      }
    dropSpecks(letters);
    float[] edge = widest(widest(letters, 1, WIDTH), WIDTH, HEIGHT);
    int[] out = new int[WIDTH * HEIGHT];
    for (int i = 0; i < out.length; i++) {
      int rgb = 0;
      for (int shift = 0; shift <= 16; shift += 8)
        rgb |= Math.round(mix(VIOLET >> shift & 255, colours[i] >> shift & 255, letters[i])) << shift;
      out[i] = Math.round(255 * Math.max(letters[i], edge[i])) << 24 | rgb;
    }
    return out;
  }

  /** Leaves in the background that have the colour of the letters are smaller than any dot of an i. */
  private static void dropSpecks(float[] letters) {
    boolean[] seen = new boolean[letters.length];
    int[] part = new int[letters.length];
    for (int start = 0; start < letters.length; start++) {
      if (seen[start] || letters[start] == 0) continue;
      int size = 1, solid = 0;
      part[0] = start;
      seen[start] = true;
      for (int n = 0; n < size; n++) {
        int at = part[n], x = at % WIDTH;
        if (letters[at] > 0.5f) solid++;
        for (int next : new int[] {x > 0 ? at - 1 : at, x < WIDTH - 1 ? at + 1 : at, at - WIDTH, at + WIDTH})
          if (next >= 0 && next < letters.length && !seen[next] && letters[next] > 0) {
            seen[next] = true;
            part[size++] = next;
          }
      }
      if (solid < SPECK) for (int n = 0; n < size; n++) letters[part[n]] = 0;
    }
  }

  /** The largest value nearby along one direction, falling off towards the end. */
  private static float[] widest(float[] in, int next, int length) {
    float[] out = new float[in.length];
    for (int i = 0; i < in.length; i++) {
      int place = i / next % length;
      for (int d = -EDGE; d <= EDGE; d++)
        if (place + d >= 0 && place + d < length)
          out[i] = Math.max(out[i], in[i + d * next] * (1 - step(Math.abs(d), EDGE - 3, EDGE)));
    }
    return out;
  }

  private static float mix(float a, float b, float part) {
    return a + (b - a) * part;
  }

  private static float step(float value, float from, float to) {
    float x = Math.max(0, Math.min(1, (value - from) / (to - from)));
    return x * x * (3 - 2 * x);
  }
}
