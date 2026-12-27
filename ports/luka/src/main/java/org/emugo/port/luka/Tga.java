package org.emugo.port.luka;

import android.graphics.Bitmap;

/** Reads the kinds of TGA pictures that the game has. */
final class Tga {
  private Tga() {}

  static Bitmap read(byte[] file) {
    int type = file[2] & 0xff, width = number(file, 12), height = number(file, 14);
    int bytes = (file[16] & 0xff) / 8;
    if (type != 2 && type != 10 || bytes != 3 && bytes != 4)
      throw new IllegalArgumentException("TGA of type " + type);
    boolean topDown = (file[17] & 0x20) != 0;
    int[] pixels = new int[width * height];
    int at = 18 + (file[0] & 0xff);
    for (int i = 0; i < pixels.length;) {
      int count = pixels.length;
      boolean repeated = false;
      if (type == 10) {
        int packet = file[at++] & 0xff;
        count = (packet & 0x7f) + 1;
        repeated = packet > 0x7f;
      }
      for (int n = 0; n < count && i < pixels.length; n++, i++) {
        int row = i / width;
        pixels[(topDown ? row : height - 1 - row) * width + i % width] = 0xff000000
            | (file[at + 2] & 0xff) << 16 | (file[at + 1] & 0xff) << 8 | file[at] & 0xff;
        if (!repeated) at += bytes;
      }
      if (repeated) at += bytes;
    }
    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888);
  }

  private static int number(byte[] file, int at) {
    return file[at] & 0xff | (file[at + 1] & 0xff) << 8;
  }
}
