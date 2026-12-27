package org.emugo.port.celeste;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Gives the menus the shape they have on consoles: no Exit in the main menu, as EmuGo!'s game menu
 * closes the game, and no fullscreen, window size and vertical sync in the options.
 *
 * <p>The game leaves both out on Stadia, where it checks Celeste.IsGGP. In the add-on's copy of
 * Celeste.exe each of these two checks, "ldsfld IsGGP", becomes "ldc.i4.1" and four nops: always.
 * IsGGP itself stays false, so nothing else for Stadia is switched on. Each check is found by the
 * text of the menu item that it skips. The file keeps its size and time, so it is not copied again,
 * and doing it twice changes nothing.
 */
final class ConsoleMenus {
  private static final String CHECK = "(?:\\x7e...\\x04|\\x17\\x00{4})", ALWAYS = "\u0017\0\0\0\0";
  /** brtrue.s past the button, then its text. */
  private static final Pattern EXIT = pattern(CHECK + "\\x2d.\\x72(...)\\x70");
  /** brtrue past the three settings, the menu they go to, then the first one's text. */
  private static final Pattern DISPLAY = pattern(CHECK + "\\x3a....\\x7e...\\x04\\x72(...)\\x70");

  private ConsoleMenus() {}

  /** False when the game's version is an unknown one; its menus then stay as they are. */
  static boolean apply(File exe) throws IOException {
    byte[] data = Files.readAllBytes(exe.toPath());
    // One character per byte, for the search.
    String code = new String(data, StandardCharsets.ISO_8859_1);
    int exit, display;
    try {
      int strings = userStrings(data, code);
      exit = find(EXIT, code, data, strings, "menu_exit");
      display = find(DISPLAY, code, data, strings, "options_fullscreen");
    } catch (IndexOutOfBoundsException e) {
      return false;
    }
    if (exit < 0 || display < 0) return false;
    if (code.startsWith(ALWAYS, exit) && code.startsWith(ALWAYS, display)) return true;
    byte[] always = ALWAYS.getBytes(StandardCharsets.ISO_8859_1);
    System.arraycopy(always, 0, data, exit, always.length);
    System.arraycopy(always, 0, data, display, always.length);
    long modified = exe.lastModified();
    File part = new File(exe.getPath() + ".part");
    Files.write(part.toPath(), data);
    part.setLastModified(modified);
    Files.move(part.toPath(), exe.toPath(), StandardCopyOption.REPLACE_EXISTING);
    return true;
  }

  private static Pattern pattern(String bytes) {
    return Pattern.compile(bytes, Pattern.DOTALL);
  }

  /** The only place that leads to this text, or -1. */
  private static int find(Pattern pattern, String code, byte[] data, int strings, String item) {
    int found = -1;
    Matcher m = pattern.matcher(code);
    for (int from = 0; m.find(from); from = m.start() + 1) {
      String token = m.group(1);
      int at = strings + (token.charAt(0) | token.charAt(1) << 8 | token.charAt(2) << 16);
      // Short texts have one byte for their length, which counts a closing byte too.
      int length = item.length() * 2;
      if (at + 1 + length > data.length || (data[at] & 0xff) != length + 1
          || !item.equals(new String(data, at + 1, length, StandardCharsets.UTF_16LE)))
        continue;
      if (found >= 0) return -1;
      found = m.start();
    }
    return found;
  }

  /** Where the program's texts begin: its "#US" heap, by way of the PE and CLI headers. */
  private static int userStrings(byte[] data, String code) {
    ByteBuffer exe = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
    int pe = exe.getInt(0x3c), optional = pe + 24;
    int cli = offset(exe, pe, exe.getInt(optional + 208));
    int meta = offset(exe, pe, exe.getInt(cli + 8));
    int streams = meta + 16 + exe.getInt(meta + 12);
    int at = streams + 4;
    for (int i = exe.getShort(streams + 2); i > 0; i--) {
      int end = code.indexOf('\0', at + 8);
      if (code.substring(at + 8, end).equals("#US")) return meta + exe.getInt(at);
      at += 8 + ((end - at - 8) / 4 + 1) * 4;
    }
    throw new IndexOutOfBoundsException("#US");
  }

  private static int offset(ByteBuffer exe, int pe, int address) {
    int table = pe + 24 + exe.getShort(pe + 20);
    for (int i = 0; i < exe.getShort(pe + 6); i++) {
      int section = table + 40 * i, size = exe.getInt(section + 8), start = exe.getInt(section + 12);
      if (address >= start && address < start + size)
        return address - start + exe.getInt(section + 20);
    }
    throw new IndexOutOfBoundsException("address");
  }
}
