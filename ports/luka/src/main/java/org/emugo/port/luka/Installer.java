package org.emugo.port.luka;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.IntConsumer;

/**
 * Unpacks the game's original installer, which players have from the game's website or disc. It was
 * made with NSIS 2: a small program for Windows, a header with the install script, and then every
 * file, each compressed on its own.
 */
final class Installer {
  /** The file is not the installer, or it is damaged. */
  static final class Unknown extends IOException {
    Unknown(String message, Throwable cause) {
      super(message, cause);
    }
  }

  private static final byte[] SIGNATURE = {(byte) 0xef, (byte) 0xbe, (byte) 0xad, (byte) 0xde,
      'N', 'u', 'l', 'l', 's', 'o', 'f', 't', 'I', 'n', 's', 't'};
  private static final int MAX_HEADER = 16 << 20, COMPRESSED = 1 << 31;
  // The script's instructions that matter here, and their size.
  private static final int CREATE_DIRECTORY = 11, EXTRACT_FILE = 20, SET_VARIABLE = 25, ENTRY = 28;
  // Characters that stand for something else in the script's texts, and its variables.
  private static final int ESCAPE = 252, VARIABLE = 253;
  private static final int INSTALL_FOLDER = 21, CURRENT_FOLDER = 22;

  private final FileChannel file;
  private ByteBuffer header;
  private int texts;
  private final Map<Integer, String> variables = new LinkedHashMap<>();
  private final byte[] buffer = new byte[1 << 16];

  private Installer(FileChannel file) {
    this.file = file;
  }

  /** Writes the files whose path starts with one of these to the folder. */
  static void unpack(FileChannel file, File folder, String[] wanted, IntConsumer percent)
      throws IOException {
    try {
      new Installer(file).unpack(folder, wanted, percent);
    } catch (IndexOutOfBoundsException | IllegalArgumentException
        | EOFException e) {
      throw new Unknown(String.valueOf(e.getMessage()), e);
    }
  }

  private void unpack(File folder, String[] wanted, IntConsumer percent) throws IOException {
    long start = findHeader();
    int size = read(start, 4).getInt();
    if ((size & COMPRESSED) == 0 || (size & ~COMPRESSED) > MAX_HEADER)
      throw new IllegalArgumentException("Compressed in another way");
    size &= ~COMPRESSED;
    long data = start + 4 + size;
    ByteArrayOutputStream unpacked = new ByteArrayOutputStream();
    NsisInflater.inflate(new Part(start + 4, size), unpacked);
    header = ByteBuffer.wrap(unpacked.toByteArray()).order(ByteOrder.LITTLE_ENDIAN);
    // After the flags: position and length of pages, sections, instructions, texts...
    int entries = header.getInt(4 + 2 * 8), count = header.getInt(4 + 2 * 8 + 4);
    texts = header.getInt(4 + 3 * 8);

    Map<String, Long> files = new LinkedHashMap<>();
    variables.put(INSTALL_FOLDER, "");
    for (int i = 0; i < count; i++) {
      int entry = entries + i * ENTRY;
      int first = header.getInt(entry + 4), second = header.getInt(entry + 8);
      switch (header.getInt(entry)) {
        case CREATE_DIRECTORY:
          if (second != 0) variables.put(CURRENT_FOLDER, text(first));
          break;
        case SET_VARIABLE:
          variables.put(first, text(second));
          break;
        case EXTRACT_FILE:
          String path = (variables.getOrDefault(CURRENT_FOLDER, "") + "/" + text(second))
              .replace('\\', '/').replaceAll("^/+", "");
          for (String prefix : wanted)
            if (path.startsWith(prefix)) files.put(path, data + (header.getInt(entry + 12) & 0xffffffffL));
          break;
        default:
      }
    }
    int done = 0, shown = -1;
    for (Map.Entry<String, Long> next : files.entrySet()) {
      if (Arrays.asList(next.getKey().split("/")).contains(".."))
        throw new IllegalArgumentException(next.getKey());
      File target = new File(folder, next.getKey());
      Files.createDirectories(target.getParentFile().toPath());
      try (OutputStream stream = new BufferedOutputStream(Files.newOutputStream(target.toPath()))) {
        write(next.getValue(), stream);
      }
      int now = ++done * 100 / files.size();
      if (now != shown) percent.accept(shown = now);
    }
  }

  /** The header comes after the program, at a multiple of 512 bytes. */
  private long findHeader() throws IOException {
    for (long at = 0; at + 28 <= file.size() && at < 1 << 20; at += 512) {
      byte[] start = read(at, 28).array();
      if (Arrays.equals(Arrays.copyOfRange(start, 4, 4 + SIGNATURE.length), SIGNATURE)) return at + 28;
    }
    throw new IllegalArgumentException("No installer");
  }

  private void write(long at, OutputStream stream) throws IOException {
    int size = read(at, 4).getInt();
    Part part = new Part(at + 4, size & ~COMPRESSED);
    if ((size & COMPRESSED) != 0) NsisInflater.inflate(part, stream);
    else for (int n; (n = part.read(buffer)) > 0;) stream.write(buffer, 0, n);
    if (part.left > 0) throw new EOFException();
  }

  /** Some of the installer's bytes. */
  private final class Part extends InputStream {
    private long at;
    private int left;

    Part(long at, int size) {
      this.at = at;
      this.left = size;
    }

    @Override
    public int read(byte[] bytes, int offset, int length) throws IOException {
      if (left == 0) return -1;
      int n = file.read(ByteBuffer.wrap(bytes, offset, Math.min(length, left)), at);
      if (n <= 0) throw new EOFException();
      at += n;
      left -= n;
      return n;
    }

    @Override
    public int read() throws IOException {
      byte[] one = new byte[1];
      return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
    }
  }

  private ByteBuffer read(long at, int size) throws IOException {
    ByteBuffer buffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
    while (buffer.hasRemaining()) {
      int n = file.read(buffer, at + buffer.position());
      if (n <= 0) throw new EOFException();
    }
    buffer.flip();
    return buffer;
  }

  /** A text of the script, in the Latin alphabet of Windows. */
  private String text(int offset) {
    StringBuilder text = new StringBuilder();
    for (int at = texts + offset;;) {
      int c = header.get(at++) & 0xff;
      if (c == 0) return text.toString();
      if (c < ESCAPE) {
        text.append((char) c);
      } else if (c == ESCAPE) {
        text.append((char) (header.get(at++) & 0xff));
      } else {
        int number = header.get(at) & 0x7f | (header.get(at + 1) & 0x7f) << 7;
        at += 2;
        if (c == VARIABLE) text.append(variables.getOrDefault(number, ""));
      }
    }
  }
}
