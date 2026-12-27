package org.emugo.port.mario64;

import java.util.Arrays;

/** A few of the game's own pictures, read from the player's ROM, as ARGB pixels. */
final class RomPictures {
  static final int HEAD = 16, SKY = 8 * 31;
  private static final int TILE = 32, TILE_BYTES = TILE * TILE * 2;
  /** Where the compressed blocks begin, and Mario's head in the first; Japan, then US. */
  private static final int[][] PLACES = {{0x1076D0, 0x5A00, 0x2AAC50}, {0x108A40, 0x4600, 0x2AC6B0}};

  private final byte[] rom;
  private final int[] places;

  RomPictures(byte[] rom) {
    this.rom = rom;
    places = PLACES[rom[0x3e] == 'J' ? 0 : 1];
  }

  /** From the number of lives. */
  int[] head() {
    int[] out = new int[HEAD * HEAD];
    texture(unpack(places[0]), places[1], HEAD, HEAD, HEAD, out, 0, HEAD);
    return out;
  }

  /** The sky over water. Its tiles overlap by a pixel. */
  int[] sky() {
    byte[] tiles = unpack(places[2]);
    int[] out = new int[SKY * SKY];
    for (int y = 0; y < 8; y++)
      for (int x = 0; x < 8; x++)
        texture(tiles, (y * 8 + x) * TILE_BYTES, TILE, TILE - 1, TILE - 1, out, (y * SKY + x) * (TILE - 1), SKY);
    return out;
  }

  /** RGBA with 5 bits for each colour. */
  private static void texture(byte[] data, int from, int stride, int w, int h, int[] out, int to, int outStride) {
    for (int y = 0; y < h; y++)
      for (int x = 0; x < w; x++) {
        int at = from + (y * stride + x) * 2, v = (data[at] & 0xff) << 8 | data[at + 1] & 0xff;
        out[to + y * outStride + x] = (v & 1) == 0 ? 0
            : 0xff000000 | wide(v >> 11) << 16 | wide(v >> 6 & 31) << 8 | wide(v >> 1 & 31);
      }
  }

  private static int wide(int bits) {
    return bits << 3 | bits >> 2;
  }

  /** Nintendo's MIO0: literal bytes, and copies of what came before. */
  private byte[] unpack(int start) {
    if (!Arrays.equals(Arrays.copyOfRange(rom, start, start + 4), new byte[] {'M', 'I', 'O', '0'}))
      throw new IllegalArgumentException("Not where it should be");
    byte[] out = new byte[number(start + 4)];
    int copies = start + number(start + 8), literals = start + number(start + 12);
    for (int bit = 0, n = 0; n < out.length; bit++) {
      if ((rom[start + 16 + bit / 8] >> 7 - bit % 8 & 1) != 0) {
        out[n++] = rom[literals++];
        continue;
      }
      int value = (rom[copies] & 0xff) << 8 | rom[copies + 1] & 0xff;
      copies += 2;
      for (int length = (value >> 12) + 3; length > 0 && n < out.length; length--, n++)
        out[n] = out[n - (value & 0xfff) - 1];
    }
    return out;
  }

  private int number(int at) {
    return (rom[at] & 0xff) << 24 | (rom[at + 1] & 0xff) << 16 | (rom[at + 2] & 0xff) << 8 | rom[at + 3] & 0xff;
  }
}
