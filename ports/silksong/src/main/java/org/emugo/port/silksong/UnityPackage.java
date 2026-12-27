package org.emugo.port.silksong;

import com.android.tools.r8.CompilationMode;
import com.android.tools.r8.D8;
import com.android.tools.r8.D8Command;
import com.android.tools.r8.OutputMode;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;
import java.util.function.IntConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/**
 * Takes Unity's Android player out of the installer that players download from Unity themselves. This
 * add-on contains nothing of Unity. The installer is a xar archive; in it, a gzipped cpio archive.
 */
final class UnityPackage {
  static final String VERSION = "6000.0.61f1";
  static final String FILE = "UnitySetup-Android-Support-for-Editor-" + VERSION + ".pkg";
  private static final String LIBUNITY_SHA256 = "4ac0f68ffd66e0af2470544b75500ccda60e1d3c00b172e870690bf75000007d";
  /** Raise when something here changes, so that it is set up anew. */
  private static final String STATE = VERSION + " 1";

  static final class WrongVersion extends IOException {}

  final File libraries, managed, dex, resources;
  private final File folder, ready;

  UnityPackage(File folder) {
    this.folder = folder;
    libraries = new File(folder, "lib");
    managed = new File(folder, "managed");
    dex = new File(folder, "classes.dex");
    resources = new File(folder, "unity default resources");
    ready = new File(folder, "ready");
  }

  boolean isReady() {
    try {
      return STATE.equals(new String(Files.readAllBytes(ready.toPath()), StandardCharsets.UTF_8));
    } catch (IOException e) {
      return false;
    }
  }

  /** streaming: where the game is to look for its big files. */
  void unpack(InputStream installer, String streaming, IntConsumer percent) throws Exception {
    delete(folder);
    Files.createDirectories(libraries.toPath());
    Files.createDirectories(managed.toPath());
    File classes = new File(folder, "classes.jar");
    Map<String, File> wanted = new HashMap<>();
    String player = "./Variations/mono/Release/";
    wanted.put(player + "Classes/classes.jar", classes);
    for (String name : new String[] {"libmain.so", "libunity.so"})
      wanted.put(player + "Libs/armeabi-v7a/" + name, new File(libraries, name));
    for (String name : new String[] {"libmonobdwgc-2.0.so", "libMonoPosixHelper.so", "libmono-native.so"})
      wanted.put(player + "MonoLibs/armeabi-v7a/" + name, new File(libraries, name));
    wanted.put("./Data/Resources/unity default resources", resources);
    try (InputStream in = new BufferedInputStream(installer, 1 << 18)) {
      extract(payload(in, percent), wanted);
    }
    if (!wanted.isEmpty() || !new File(managed, "UnityEngine.CoreModule.dll").isFile())
      throw new WrongVersion();
    patch(new File(libraries, "libunity.so"), streaming);
    // Android loads code only from files that nobody can change any more.
    for (File library : libraries.listFiles()) library.setReadOnly();
    D8.run(D8Command.builder()
               .addProgramFiles(classes.toPath())
               .setMinApiLevel(29)
               .setMode(CompilationMode.RELEASE)
               .setOutput(folder.toPath(), OutputMode.DexIndexed)
               .build());
    if (!dex.setReadOnly()) throw new IOException("Cannot protect " + dex);
    classes.delete();
    Files.write(ready.toPath(), STATE.getBytes(StandardCharsets.UTF_8));
  }

  /** The archive inside the installer; it is by far the biggest file there. */
  private static InputStream payload(InputStream in, IntConsumer percent) throws IOException {
    DataInputStream data = new DataInputStream(in);
    if (data.readInt() != 0x78617221) throw new WrongVersion(); // xar!
    int header = data.readUnsignedShort();
    data.readUnsignedShort();
    long packed = data.readLong();
    if (header < 20 || packed <= 0 || packed > 1 << 24) throw new WrongVersion();
    skip(data, header - 16);
    byte[] contents = new byte[(int) packed];
    data.readFully(contents);
    String toc;
    try (InputStream inflated = new InflaterInputStream(new ByteArrayInputStream(contents))) {
      toc = new String(inflated.readAllBytes(), StandardCharsets.UTF_8);
    }
    long offset = -1, length = 0;
    Matcher file = Pattern.compile("<data>(.*?)</data>", Pattern.DOTALL).matcher(toc);
    while (file.find()) {
      long size = number(file.group(1), "length");
      if (size > length) {
        length = size;
        offset = number(file.group(1), "offset");
      }
    }
    if (offset < 0) throw new WrongVersion();
    skip(data, offset);
    long total = length;
    return new GZIPInputStream(new FilterInputStream(data) {
      private long done;
      private int shown = -1;

      @Override
      public int read(byte[] b, int off, int len) throws IOException {
        if (done >= total) return -1;
        int n = in.read(b, off, (int) Math.min(len, total - done));
        if (n > 0) {
          done += n;
          int now = (int) (done * 100 / total);
          if (now != shown) percent.accept(shown = now);
        }
        return n;
      }
    }, 1 << 17);
  }

  private static long number(String xml, String tag) {
    Matcher value = Pattern.compile("<" + tag + ">(\\d+)</" + tag + ">").matcher(xml);
    return value.find() ? Long.parseLong(value.group(1)) : -1;
  }

  /** Reads until everything wanted is there, and takes it off the list. */
  private void extract(InputStream archive, Map<String, File> wanted) throws IOException {
    DataInputStream in = new DataInputStream(new BufferedInputStream(archive, 1 << 17));
    byte[] header = new byte[76];
    String modules = "./Variations/mono/Managed/";
    while (!wanted.isEmpty()) {
      in.readFully(header);
      String text = new String(header, StandardCharsets.US_ASCII);
      if (!text.startsWith("070707")) throw new WrongVersion();
      byte[] name = new byte[Integer.parseInt(text.substring(59, 65), 8)];
      long size = Long.parseLong(text.substring(65, 76), 8);
      in.readFully(name);
      String path = new String(name, 0, name.length - 1, StandardCharsets.UTF_8);
      if (path.equals("TRAILER!!!")) return;
      File target = wanted.remove(path);
      if (target == null && path.startsWith(modules) && path.endsWith(".dll"))
        target = new File(managed, path.substring(modules.length()).replace('/', '_'));
      if (target == null) skip(in, size);
      else copy(in, size, target.toPath());
    }
  }

  private static void skip(InputStream in, long bytes) throws IOException {
    byte[] nowhere = new byte[1 << 16];
    while (bytes > 0) {
      int n = in.read(nowhere, 0, (int) Math.min(nowhere.length, bytes));
      if (n < 0) throw new EOFException();
      bytes -= n;
    }
  }

  private static void copy(InputStream in, long size, Path target) throws IOException {
    long[] left = {size};
    Files.copy(new InputStream() {
      @Override
      public int read() {
        throw new UnsupportedOperationException();
      }

      @Override
      public int read(byte[] b, int off, int len) throws IOException {
        if (left[0] == 0) return -1;
        int n = in.read(b, off, (int) Math.min(len, left[0]));
        if (n < 0) throw new EOFException();
        left[0] -= n;
        return n;
      }
    }, target, StandardCopyOption.REPLACE_EXISTING);
  }

  /** Two changes to the copy on this device, so that it plays files that were made for Linux. */
  private static void patch(File library, String streaming) throws Exception {
    byte[] code = Files.readAllBytes(library.toPath());
    StringBuilder sum = new StringBuilder();
    for (byte b : MessageDigest.getInstance("SHA-256").digest(code)) sum.append(String.format("%02x", b));
    if (!sum.toString().equals(LIBUNITY_SHA256)) throw new WrongVersion();
    // Unity takes files made for another platform for broken ones: skip that branch.
    put(code, 0x5b35b6, 0x00, 0xbf, 0x00, 0xbf);
    // Application.streamingAssetsPath would be inside the APK. It becomes a function that returns the
    // path behind it: push {r4,lr}; sub sp,#8; mov r4,r0; mov r0,sp; adr r1,path; movs r2,#length;
    // bl <Unity's string from UTF-8>; ldrd r0,r1,[sp]; strd r0,r1,[r4]; add sp,#8; pop {r4,pc}
    byte[] path = streaming.getBytes(StandardCharsets.UTF_8);
    if (path.length > 56) throw new IOException("Path too long: " + streaming);
    put(code, 0x303644, 0x10, 0xb5, 0x82, 0xb0, 0x04, 0x46, 0x68, 0x46, 0x04, 0xa1, 0x18, 0x22, 0x1c, 0xf0, 0xf0, 0xfe, 0xdd, 0xe9, 0x00, 0x01, 0xc4, 0xe9, 0x00, 0x01, 0x02, 0xb0, 0x10, 0xbd);
    System.arraycopy(path, 0, code, 0x303644 + 28, path.length);
    code[0x303644 + 10] = (byte) path.length;
    Files.write(library.toPath(), code);
  }

  private static void put(byte[] code, int at, int... bytes) {
    for (int b : bytes) code[at++] = (byte) b;
  }

  static void delete(File file) {
    File[] children = file.listFiles();
    if (children != null)
      for (File child : children) delete(child);
    file.delete();
  }
}
