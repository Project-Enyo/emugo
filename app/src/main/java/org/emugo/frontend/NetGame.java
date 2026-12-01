package org.emugo.frontend;

import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * The game of a network play session: what it is, the host's file hash, and for a guest without
 * the game, the copy the host sent. That copy lives only in memory (a RAM-backed file), is never
 * written to storage and is gone when the session ends.
 */
final class NetGame {
  /** Biggest single-file game the host sends. */
  static final long SEND_LIMIT = 768L << 20;

  String system, core, title, fileTitle, saveStem, md5, extension;
  /** The host's core library; the guest must run the same build or the games drift apart. */
  String coreMd5 = "";
  /**
   * Game Boy and Game Boy Color: two consoles joined by an emulated link cable, each running its
   * own game, instead of both players on one console in lockstep.
   */
  boolean link;

  /** Consoles where two players share one machine, each with a controller. */
  private static final java.util.Set<String> TWO_CONTROLLERS = new java.util.HashSet<>(
      java.util.Arrays.asList("nes", "snes", "n64", "genesis", "mastersystem", "sg-1000",
          "segacd", "sega32x", "pcengine", "pcenginecd", "atari2600", "atari7800",
          "colecovision", "msx", "arcade", "fbneo", "neogeo", "cps1", "cps2", "cps3"));

  /** Two players on one console: same-device controllers and lockstep sessions. */
  static boolean twoControllers(String system) {
    return TWO_CONTROLLERS.contains(system);
  }

  /** The core a Game Boy Advance session links with: gpSP and its netpacket link. */
  static final String GBA_LINK_CORE = "gpsp";

  /**
   * GBA games that link only through the Wireless Adapter: gpSP emulates it, the two-GBA core
   * does not. Every other GBA game links by cable in the two-GBA core.
   */
  private static final java.util.Set<String> GBA_WIRELESS_ONLY = new java.util.HashSet<>(
      java.util.Arrays.asList(("B2WE,B3AE,B4UE,B4UP,B85A,B85P,BDGE,BDGP,BG3E,BKRJ,BMGD,BMGE,"
          + "BMGF,BMGI,BMGJ,BMGP,BMGS,BMGU,BTME,BTMJ,BTMP").split(",")));

  static boolean gbaWirelessOnly(java.io.File rom) {
    String code = gbaGameCode(rom);
    return code != null && GBA_WIRELESS_ONLY.contains(code);
  }

  private static String gbaGameCode(java.io.File rom) {
    if (rom == null) return null;
    try (java.io.RandomAccessFile file = new java.io.RandomAccessFile(rom, "r")) {
      if (file.length() < 0xB0) return null;
      byte[] code = new byte[4];
      file.seek(0xAC);
      file.readFully(code);
      return new String(code, java.nio.charset.StandardCharsets.US_ASCII);
    } catch (IOException e) {
      return null;
    }
  }

  /** Whether Play together is offered: two controllers, or a link cable the core emulates. */
  static boolean playTogether(String system, String core, java.io.File rom) {
    return twoControllers(system) || "gb".equals(system) || "gbc".equals(system)
        || "gba".equals(system);
  }

  /**
   * GBA games whose waiting link screen opens the link menu by itself. Only games checked on
   * the link probe: others hold the port the same way while simply being played (Pokemon
   * Emerald in its overworld), so they keep the menu's Play together instead.
   */
  private static final java.util.Set<String> LINK_MENU_ON_REQUEST = new java.util.HashSet<>(
      java.util.Arrays.asList("AMKE", "AMKP", "AMKJ")); // Mario Kart: Super Circuit

  static boolean linkMenuOnRequest(String gameCode) {
    return LINK_MENU_ON_REQUEST.contains(gameCode) || wirelessCounter(gameCode) != null;
  }

  /**
   * Games whose wireless counter opens the link menu, with where the game keeps its current
   * screen routine and its overworld's ("IWRAM offset=routine", hex): an adapter check while the
   * overworld runs is a counter's; at boot and on the main menu the game checks too. Measured.
   */
  static String wirelessCounter(String gameCode) {
    // Screen routine, overworld, script engine status (a counter's check runs in a script).
    if ("BPED".equals(gameCode)) return "22C4=08085E79,E38"; // Pokemon Smaragd (Germany)
    return null;
  }

  static boolean linkSystem(String system, String core) {
    return ("gb".equals(system) || "gbc".equals(system)) && "gambatte".equals(core)
        || "gba".equals(system) && GBA_LINK_CORE.equals(core);
  }

  /** Links through the core's netpacket interface instead of a cable socket of its own. */
  static boolean netpacketLink(String core) {
    return GBA_LINK_CORE.equals(core);
  }
  long size;
  boolean canSend;

  /** A borrowed game for the guest's next start; taken by CoreActivity. */
  static volatile ParcelFileDescriptor borrowed;
  static volatile String borrowedName;

  byte[] encode() {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    DataOutputStream out = new DataOutputStream(bytes);
    try {
      out.writeUTF(system);
      out.writeUTF(core == null ? "" : core);
      out.writeUTF(title);
      out.writeUTF(fileTitle == null ? title : fileTitle);
      out.writeUTF(saveStem == null ? "" : saveStem);
      out.writeUTF(md5);
      out.writeUTF(extension);
      out.writeLong(size);
      out.writeBoolean(canSend);
      out.writeUTF(coreMd5);
      out.writeBoolean(link);
    } catch (IOException ignored) {
    }
    return bytes.toByteArray();
  }

  static NetGame decode(byte[] payload) throws IOException {
    DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload));
    NetGame game = new NetGame();
    game.system = in.readUTF();
    game.core = in.readUTF();
    game.title = in.readUTF();
    game.fileTitle = in.readUTF();
    game.saveStem = in.readUTF();
    if (game.saveStem.isEmpty()) game.saveStem = null;
    game.md5 = in.readUTF();
    game.extension = in.readUTF();
    game.size = in.readLong();
    game.canSend = in.readBoolean();
    game.coreMd5 = in.readUTF();
    game.link = in.readBoolean();
    return game;
  }

  /** Whether the file the core loads can be sent: one file, not too big. */
  static boolean sendable(Library.Media media, File loaded) {
    if (loaded == null || !loaded.exists() || loaded.length() > SEND_LIMIT) return false;
    String name = loaded.getName().toLowerCase(Locale.ROOT);
    if (media == Library.Media.COPY) return true;
    return media == Library.Media.LINK && !name.endsWith(".cue") && !name.endsWith(".gdi")
        && !name.endsWith(".ccd") && !name.endsWith(".mds");
  }

  static String md5(InputStream in) throws IOException {
    try {
      MessageDigest digest = MessageDigest.getInstance("MD5");
      byte[] buffer = new byte[65536];
      int n;
      while ((n = in.read(buffer)) > 0) digest.update(buffer, 0, n);
      StringBuilder hex = new StringBuilder();
      for (byte b : digest.digest()) hex.append(String.format(Locale.ROOT, "%02x", b));
      return hex.toString();
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IOException(e);
    }
  }

  static String md5(Context context, Uri uri) throws IOException {
    try (InputStream in = context.getContentResolver().openInputStream(uri)) {
      if (in == null) throw new IOException("Cannot open " + uri);
      return md5(in);
    }
  }

  /** The guest's own copy: a game of the system with the same name and the same file hash. */
  Library.Game findOwn(Context context, Library library) {
    Library.SystemInfo info = Library.system(system);
    if (info == null) return null;
    for (Library.Game game : library.games(info)) {
      boolean named = game.fileTitle != null && game.fileTitle.equals(fileTitle)
          || game.title.equals(title);
      if (!named) continue;
      try {
        if (md5.equals(md5(context, game.uri))) return game;
      } catch (IOException ignored) {
      }
    }
    return null;
  }

  /** A RAM-backed file for a borrowed game: memfd, or an unlinked cache file before Android 11. */
  static ParcelFileDescriptor memoryFile(Context context, String name) throws IOException {
    try {
      if (Build.VERSION.SDK_INT >= 30) {
        FileDescriptor fd = Os.memfd_create(name, 0);
        try {
          return ParcelFileDescriptor.dup(fd);
        } finally {
          Os.close(fd);
        }
      }
      File file = File.createTempFile("borrowed", null, context.getCacheDir());
      ParcelFileDescriptor descriptor = ParcelFileDescriptor.open(
          file, ParcelFileDescriptor.MODE_READ_WRITE);
      file.delete(); // no name left in storage; the data goes with the descriptor
      return descriptor;
    } catch (android.system.ErrnoException e) {
      throw new IOException(e);
    }
  }

  /** Writes pieces of a borrowed game as they arrive. */
  static final class Receiver {
    final ParcelFileDescriptor file;
    private final FileOutputStream out;
    long received;

    Receiver(ParcelFileDescriptor file) {
      this.file = file;
      this.out = new FileOutputStream(file.getFileDescriptor());
    }

    void write(byte[] chunk) throws IOException {
      out.write(chunk);
      received += chunk.length;
    }
  }

  /** Where the host's core build is kept on a guest: by its hash, next to the own cores. */
  static File sessionCore(Context context, String name, String md5) {
    return new File(context.getFilesDir(), "cores/net/" + name + "-" + md5 + "_libretro_android.so");
  }

  /** The two-GBA link core ships inside EmuGo! itself; both players have the same build. */
  static final String DUAL_GBA_CORE = "emugo_dualgba";

  /** A core that comes with the app, or null for cores downloaded from the libretro buildbot. */
  static File bundledCore(Context context, String name) {
    if (!DUAL_GBA_CORE.equals(name)) return null;
    return new File(context.getApplicationInfo().nativeLibraryDir, "lib" + name + ".so");
  }

  /** The core build to run as a guest, or null when the host's must be fetched first. */
  File guestCore(Context context) {
    File bundled = bundledCore(context, core);
    File own = bundled != null ? bundled
        : new File(context.getFilesDir(), "cores/" + core + "_libretro_android.so");
    try {
      if (own.exists() && coreMd5.equals(md5(new java.io.FileInputStream(own)))) return own;
    } catch (IOException ignored) {
    }
    File kept = sessionCore(context, core, coreMd5);
    return kept.exists() ? kept : null;
  }

  /** The host's core options and BIOS files; the BIOS lives in memory only, like the game. */
  static final class Setup {
    final java.util.Map<String, String> options = new java.util.LinkedHashMap<>();
    final java.util.Map<String, ParcelFileDescriptor> bios = new java.util.LinkedHashMap<>();
  }

  static volatile Setup setup;

  static Setup decodeSetup(Context context, byte[] payload) throws IOException {
    DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload));
    Setup result = new Setup();
    int options = in.readInt();
    for (int i = 0; i < options; i++) result.options.put(in.readUTF(), in.readUTF());
    int files = in.readInt();
    for (int i = 0; i < files; i++) {
      String name = in.readUTF();
      byte[] data = new byte[in.readInt()];
      in.readFully(data);
      // Plain names inside the system folder only.
      if (name.contains("..") || name.startsWith("/")) continue;
      ParcelFileDescriptor file = memoryFile(context, "emugo-bios");
      // Written through the descriptor (closing a stream would close it too); the core reads
      // it through the VFS, never by reopening it.
      try {
        int done = 0;
        while (done < data.length)
          done += Os.write(file.getFileDescriptor(), data, done, data.length - done);
      } catch (android.system.ErrnoException e) {
        file.close();
        throw new IOException(e);
      }
      result.bios.put(name, file);
    }
    return result;
  }

  static void forgetBorrowed() {
    Setup old = setup;
    setup = null;
    if (old != null)
      for (ParcelFileDescriptor file : old.bios.values())
        try {
          file.close();
        } catch (IOException ignored) {
        }
    ParcelFileDescriptor file = borrowed;
    borrowed = null;
    borrowedName = null;
    if (file != null)
      try {
        file.close();
      } catch (IOException ignored) {
      }
  }
}
