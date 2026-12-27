package org.emugo.shared;

import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Reads Nintendo 64 ROMs whatever their byte order, and from a ZIP. */
public final class N64Rom {
  private static final int BLOCK = 4;

  private N64Rom() {}

  public static boolean isRom(String name) {
    return hasExtension(name, "z64", "n64", "v64", "zip");
  }

  /** The ROM in this file of its own or in the ZIP; null when the ZIP has none. */
  public static InputStream open(InputStream file, String name) throws IOException {
    if (!hasExtension(name, "zip")) return file;
    ZipInputStream zip = new ZipInputStream(file);
    for (ZipEntry entry; (entry = zip.getNextEntry()) != null;)
      if (hasExtension(entry.getName(), "z64", "n64", "v64")) return zip;
    return null;
  }

  /**
   * Turns the start of a ROM, or all of it, into the console's own byte order (.z64). The first
   * bytes show the order it is in; false when they are not a ROM's.
   */
  public static boolean toConsoleOrder(byte[] rom) {
    if (rom.length < BLOCK) return false;
    int[] order;
    if (rom[0] == (byte) 0x80 && rom[1] == 0x37) return true;
    else if (rom[0] == 0x37 && rom[1] == (byte) 0x80) order = new int[] {1, 0, 3, 2};
    else if (rom[2] == 0x37 && rom[3] == (byte) 0x80) order = new int[] {3, 2, 1, 0};
    else return false;
    byte[] block = new byte[BLOCK];
    for (int at = 0; at + BLOCK <= rom.length; at += BLOCK) {
      System.arraycopy(rom, at, block, 0, BLOCK);
      for (int i = 0; i < BLOCK; i++) rom[at + i] = block[order[i]];
    }
    return true;
  }

  /** The checksum that a ROM carries in its header, or null; the file is read only that far. */
  public static String headerChecksum(InputStream file, String name) throws IOException {
    InputStream in = open(file, name);
    if (in == null) return null;
    byte[] header = in.readNBytes(0x40);
    if (header.length < 0x40 || !toConsoleOrder(header)) return null;
    StringBuilder out = new StringBuilder();
    for (int i = 0x10; i < 0x18; i++) out.append(String.format(Locale.ROOT, "%02X", header[i]));
    return out.toString();
  }

  private static boolean hasExtension(String name, String... extensions) {
    String extension = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
    for (String wanted : extensions)
      if (wanted.equals(extension)) return true;
    return false;
  }
}
