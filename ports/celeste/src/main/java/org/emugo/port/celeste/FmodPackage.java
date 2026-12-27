package org.emugo.port.celeste;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.zip.GZIPInputStream;

/**
 * Takes FMOD Engine's two libraries out of the archive that players download from FMOD themselves.
 * This add-on contains nothing of FMOD.
 */
final class FmodPackage {
  static final String VERSION = "2.03.16";
  static final String FILE = "fmodstudioapi20316android.tar.gz";
  private static final String[] NAMES = {"libfmod.so", "libfmodstudio.so"};
  private static final String[] PATHS = {
      "/api/core/lib/arm64-v8a/libfmod.so", "/api/studio/lib/arm64-v8a/libfmodstudio.so"};
  /** Only these run: any app with access to the ROMs folder could put another file there. */
  private static final String[] SHA256 = {
      "fb3c8a3868fe76bbee88b9d4377897c0998bff798bb91e97077b80b5f2747209",
      "54a24780625c06a8358e81e8d3072da6260e2f4edf391c1d7a346703a1837752"};

  static final class WrongVersion extends IOException {}

  private final File folder;

  FmodPackage(File folder) {
    this.folder = folder;
  }

  boolean isReady() {
    for (String name : NAMES)
      if (!new File(folder, name).isFile()) return false;
    return true;
  }

  /** In the order in which they must be loaded. */
  File[] libraries() {
    return new File[] {new File(folder, NAMES[0]), new File(folder, NAMES[1])};
  }

  void unpack(InputStream archive) throws Exception {
    Files.createDirectories(folder.toPath());
    BufferedInputStream buffered = new BufferedInputStream(archive, 1 << 17);
    // Some browsers unpack the outer layer while downloading.
    buffered.mark(2);
    boolean gzip = buffered.read() == 0x1f && buffered.read() == 0x8b;
    buffered.reset();
    DataInputStream in = new DataInputStream(new BufferedInputStream(
        gzip ? new GZIPInputStream(buffered, 1 << 17) : buffered, 1 << 17));
    byte[] header = new byte[512];
    int found = 0;
    while (found < NAMES.length) {
      in.readFully(header);
      if (header[0] == 0) throw new WrongVersion(); // the end
      if (!text(header, 257, 5).equals("ustar")) throw new WrongVersion();
      String path = text(header, 0, 100);
      long size = Long.parseLong(text(header, 124, 12).trim(), 8);
      long padded = (size + 511) / 512 * 512;
      int wanted = -1;
      for (int i = 0; i < PATHS.length; i++)
        if (path.endsWith(PATHS[i])) wanted = i;
      if (wanted < 0) {
        skip(in, padded);
        continue;
      }
      if (size > 1 << 26) throw new WrongVersion();
      byte[] library = new byte[(int) size];
      in.readFully(library);
      skip(in, padded - size);
      if (!sha256(library).equals(SHA256[wanted])) throw new WrongVersion();
      File part = new File(folder, NAMES[wanted] + ".part"), target = new File(folder, NAMES[wanted]);
      Files.write(part.toPath(), library);
      part.setReadOnly();
      if (!part.renameTo(target)) throw new IOException("Cannot write " + target.getName());
      found++;
    }
  }

  private static String text(byte[] header, int start, int length) {
    int end = start;
    while (end < start + length && header[end] != 0) end++;
    return new String(header, start, end - start, StandardCharsets.UTF_8);
  }

  private static String sha256(byte[] data) throws Exception {
    StringBuilder sum = new StringBuilder();
    for (byte b : MessageDigest.getInstance("SHA-256").digest(data)) sum.append(String.format("%02x", b));
    return sum.toString();
  }

  private static void skip(InputStream in, long bytes) throws IOException {
    byte[] nowhere = new byte[1 << 16];
    while (bytes > 0) {
      int n = in.read(nowhere, 0, (int) Math.min(nowhere.length, bytes));
      if (n < 0) throw new EOFException();
      bytes -= n;
    }
  }
}
