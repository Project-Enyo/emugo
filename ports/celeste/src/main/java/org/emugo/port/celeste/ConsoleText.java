package org.emugo.port.celeste;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Makes the game speak of a console, such as in the autosave notice at the start. Its dialog files
 * hold the wording of every version side by side: KEY_PC, KEY_NS and so on. Here KEY_NS becomes
 * KEY_PC, and the old KEY_PC a name nobody asks for. The files keep their size and time, so they
 * are not copied again, and doing it twice changes nothing.
 */
final class ConsoleText {
  private static final Pattern KEY = Pattern.compile("(?m)^([ \\t]*)([A-Za-z0-9_]+)_(PC|NS)(?=[ \\t]*=)");

  private ConsoleText() {}

  static void apply(File dialogs) throws IOException {
    File[] files = dialogs.listFiles((folder, name) -> name.endsWith(".txt"));
    if (files == null) return;
    for (File file : files) {
      // One character per byte: only the keys matter, and they are plain ASCII.
      String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.ISO_8859_1);
      String changed = convert(text);
      if (changed.equals(text)) continue;
      long modified = file.lastModified();
      File part = new File(dialogs, file.getName() + ".part");
      Files.write(part.toPath(), changed.getBytes(StandardCharsets.ISO_8859_1));
      part.setLastModified(modified);
      Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }
  }

  static String convert(String text) {
    Set<String> pc = new HashSet<>(), console = new HashSet<>();
    for (Matcher m = KEY.matcher(text); m.find();) (m.group(3).equals("PC") ? pc : console).add(m.group(2));
    pc.retainAll(console);
    Matcher m = KEY.matcher(text);
    StringBuilder out = new StringBuilder();
    while (m.find())
      m.appendReplacement(out, !pc.contains(m.group(2)) ? "$0"
          : m.group(3).equals("NS") ? "$1$2_PC" : "$1$2_P0");
    return m.appendTail(out).toString();
  }
}
