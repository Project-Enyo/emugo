package org.emugo.port.luka;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Deflate as NSIS writes it: stored blocks lack the second, inverted length, so java.util.zip does
 * not read them.
 */
final class NsisInflater {
  private static final int FAST = 10, WINDOW = 1 << 15, MAX_BITS = 15;
  private static final int[] LENGTHS = {3, 4, 5, 6, 7, 8, 9, 10, 11, 13, 15, 17, 19, 23, 27, 31, 35,
      43, 51, 59, 67, 83, 99, 115, 131, 163, 195, 227, 258};
  private static final int[] LENGTH_BITS = {0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3,
      3, 4, 4, 4, 4, 5, 5, 5, 5, 0};
  private static final int[] DISTANCES = {1, 2, 3, 4, 5, 7, 9, 13, 17, 25, 33, 49, 65, 97, 129, 193,
      257, 385, 513, 769, 1025, 1537, 2049, 3073, 4097, 6145, 8193, 12289, 16385, 24577};
  private static final int[] ORDER = {16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15};

  /** The codes of one alphabet: short ones in a table, the others by counting. */
  private static final class Codes {
    final int[] count = new int[MAX_BITS + 1], symbols;
    /** Symbol and length for the next bits, or 0. */
    final short[] fast = new short[1 << FAST];

    Codes(int[] lengths, int from, int n) {
      symbols = new int[n];
      for (int i = 0; i < n; i++) count[lengths[from + i]]++;
      count[0] = 0;
      int[] offset = new int[MAX_BITS + 2], next = new int[MAX_BITS + 2];
      for (int bits = 1; bits <= MAX_BITS; bits++) {
        offset[bits + 1] = offset[bits] + count[bits];
        next[bits + 1] = next[bits] + count[bits] << 1;
        if (next[bits] + count[bits] > 1 << bits) throw new IllegalArgumentException("Damaged data");
      }
      for (int i = 0; i < n; i++) {
        int bits = lengths[from + i];
        if (bits == 0) continue;
        symbols[offset[bits]++] = i;
        int code = Integer.reverse(next[bits]++) >>> 32 - bits;
        for (; bits <= FAST && code < 1 << FAST; code += 1 << bits) fast[code] = (short) (i << 4 | bits);
      }
    }
  }

  private static final Codes FIXED, FIXED_DISTANCES;

  static {
    int[] lengths = new int[288 + 30];
    for (int i = 0; i < lengths.length; i++)
      lengths[i] = i < 144 ? 8 : i < 256 ? 9 : i < 280 ? 7 : i < 288 ? 8 : 5;
    FIXED = new Codes(lengths, 0, 288);
    FIXED_DISTANCES = new Codes(lengths, 288, 30);
  }

  private final InputStream in;
  private final OutputStream out;
  private final byte[] input = new byte[1 << 16], window = new byte[WINDOW];
  private int at, end, bits, held, position;
  private long written;

  private NsisInflater(InputStream in, OutputStream out) {
    this.in = in;
    this.out = out;
  }

  static void inflate(InputStream in, OutputStream out) throws IOException {
    new NsisInflater(in, out).run();
  }

  private void run() throws IOException {
    boolean last;
    do {
      last = bits(1) != 0;
      switch (bits(2)) {
        case 0:
          bits(held & 7);
          for (int n = bits(16); n > 0; n--) put(bits(8));
          break;
        case 1:
          block(FIXED, FIXED_DISTANCES);
          break;
        case 2:
          int n = bits(5) + 257, distances = bits(5) + 1, given = bits(4) + 4;
          int[] lengths = new int[19];
          for (int i = 0; i < given; i++) lengths[ORDER[i]] = bits(3);
          Codes codes = new Codes(lengths, 0, 19);
          lengths = new int[n + distances];
          for (int i = 0; i < lengths.length;) {
            int symbol = symbol(codes);
            if (symbol < 16) {
              lengths[i++] = symbol;
              continue;
            }
            int value = symbol == 16 ? lengths[i - 1] : 0;
            for (int times = symbol == 16 ? 3 + bits(2) : symbol == 17 ? 3 + bits(3) : 11 + bits(7);
                 times > 0; times--)
              lengths[i++] = value;
          }
          block(new Codes(lengths, 0, n), new Codes(lengths, n, distances));
          break;
        default:
          throw new IllegalArgumentException("Damaged data");
      }
    } while (!last);
    out.write(window, 0, position);
  }

  private void block(Codes codes, Codes distances) throws IOException {
    for (;;) {
      int symbol = symbol(codes);
      if (symbol < 256) {
        put(symbol);
        continue;
      }
      if (symbol == 256) return;
      int length = LENGTHS[symbol - 257] + bits(LENGTH_BITS[symbol - 257]), code = symbol(distances);
      int distance = DISTANCES[code] + bits(Math.max(0, code / 2 - 1));
      if (distance > written) throw new IllegalArgumentException("Damaged data");
      for (; length > 0; length--) put(window[position - distance & WINDOW - 1]);
    }
  }

  private void put(int value) throws IOException {
    window[position++] = (byte) value;
    written++;
    if (position == WINDOW) {
      out.write(window, 0, WINDOW);
      position = 0;
    }
  }

  private int symbol(Codes codes) throws IOException {
    // Near the end there may be fewer bits left than the longest code has.
    while (held < MAX_BITS && more()) {}
    int known = codes.fast[bits & (1 << FAST) - 1];
    if (known != 0 && (known & 15) <= held) {
      take(known & 15);
      return known >> 4;
    }
    for (int length = 1, code = 0, first = 0, index = 0; length <= MAX_BITS; length++) {
      code |= bits >>> length - 1 & 1;
      int count = codes.count[length];
      if (code - count < first) {
        if (length > held) throw new EOFException();
        take(length);
        return codes.symbols[index + code - first];
      }
      index += count;
      first = first + count << 1;
      code <<= 1;
    }
    throw new IllegalArgumentException("Damaged data");
  }

  private int bits(int n) throws IOException {
    while (held < n) if (!more()) throw new EOFException();
    return take(n);
  }

  private int take(int n) {
    int value = bits & (1 << n) - 1;
    bits >>>= n;
    held -= n;
    return value;
  }

  private boolean more() throws IOException {
    if (at == end) {
      at = 0;
      end = Math.max(0, in.read(input));
      if (end == 0) return false;
    }
    bits |= (input[at++] & 0xff) << held;
    held += 8;
    return true;
  }
}
