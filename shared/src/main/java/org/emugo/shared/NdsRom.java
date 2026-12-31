package org.emugo.shared;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Reads Nintendo DS ROMs, also from a ZIP. */
public final class NdsRom {
  /** The start of the Nintendo logo that every ROM has in its header, and where it is. */
  private static final byte[] LOGO = {0x24, (byte) 0xFF, (byte) 0xAE, 0x51};
  private static final int LOGO_AT = 0xC0, CODE_AT = 0x0C;

  private NdsRom() {}

  public static boolean isRom(String name) {
    return isPlain(name) || isZip(name);
  }

  public static boolean isZip(String name) {
    return name.toLowerCase(Locale.ROOT).endsWith(".zip");
  }

  private static boolean isPlain(String name) {
    return name.toLowerCase(Locale.ROOT).endsWith(".nds");
  }

  /** The ROM in this file of its own or in the ZIP; null when the ZIP has none. */
  public static InputStream open(InputStream file, String name) throws IOException {
    if (!isZip(name)) return file;
    ZipInputStream zip = new ZipInputStream(file);
    for (ZipEntry entry; (entry = zip.getNextEntry()) != null;)
      if (isPlain(entry.getName())) return zip;
    return null;
  }

  /** The four letters that name the game and its region, or null; the file is read only that far. */
  public static String gameCode(InputStream file, String name) throws IOException {
    InputStream in = open(file, name);
    if (in == null) return null;
    byte[] header = in.readNBytes(LOGO_AT + LOGO.length);
    if (header.length < LOGO_AT + LOGO.length) return null;
    for (int i = 0; i < LOGO.length; i++)
      if (header[LOGO_AT + i] != LOGO[i]) return null;
    return new String(header, CODE_AT, 4, StandardCharsets.US_ASCII);
  }
}
