package org.emugo.port.mario64;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.util.Log;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.emugo.port.SdlPortActivity;
import org.emugo.shared.N64Rom;

/**
 * Super Mario 64 by Ghostship. The add-on holds none of the game: at the first start it creates
 * sm64.o2r, with the levels, textures and sounds, from the player's own ROM.
 */
public final class Mario64Activity extends SdlPortActivity {
  static {
    System.loadLibrary("emugo_mario64");
  }

  private static final String TAG = "EmuGo-port";
  private static final int MAX_ROM = 64 << 20;
  /** The ROMs that Ghostship has recipes for, as SHA-1: US and Japan. */
  private static final List<String> SUPPORTED =
      Arrays.asList("9bef1128717f958171a4afac3ed78ee2bb4e86ce", "8a20a5c83d6ceb0f0506cfc9fa20d8f438cafe51");
  /**
   * Settings for the first start: no touch controls over the picture, Ghostship's own menu (Select
   * button) usable with the controller, and 60 pictures per second between the game's 30.
   */
  private static final String SETTINGS = "{\"CVars\":{\"gTouchControls\":{\"Enabled\":0},"
      + "\"gSettings\":{\"ControlNav\":1,\"InterpolationFPS\":60}}}";

  /** Ghostship's folder: its recipes and own files, the created data, and its settings. */
  private File home() {
    return new File(getFilesDir(), "ghostship");
  }

  /** Not used: EmuGo! names the ROM itself. */
  @Override
  protected String[] markers() {
    return new String[0];
  }

  @Override
  protected boolean wanted(String path) {
    return true;
  }

  private byte[] rom(File files) throws Exception {
    File[] roms = files.listFiles();
    if (roms == null || roms.length != 1) throw new IOException("ROM");
    byte[] rom;
    try (InputStream file = new FileInputStream(roms[0]);
         InputStream in = N64Rom.open(file, roms[0].getName())) {
      rom = in == null ? new byte[0] : in.readNBytes(MAX_ROM);
    }
    if (!N64Rom.toConsoleOrder(rom) || !SUPPORTED.contains(sha1(rom)))
      throw new IOException(localized(R.string.unsupported_rom));
    return rom;
  }

  /** Mario's head as it is next to the number of lives, before the game's sky. */
  @Override
  protected Bitmap artwork(String name, File files) throws Exception {
    boolean cover = name.equals("cover");
    if (!cover && !name.equals("banner")) return null;
    RomPictures pictures = new RomPictures(rom(files));
    int size = RomPictures.SKY;
    Bitmap sky = Bitmap.createBitmap(pictures.sky(), size, size, Bitmap.Config.ARGB_8888);
    Bitmap out = cover ? Bitmap.createBitmap(1024, 1024, Bitmap.Config.ARGB_8888)
                       : Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888);
    Canvas canvas = new Canvas(out);
    // Without the water on the cover.
    Rect part = cover ? new Rect(size / 2, 0, size, size / 2) : new Rect(0, 0, size, size * 9 / 16);
    canvas.drawBitmap(sky, part, new Rect(0, 0, out.getWidth(), out.getHeight()),
        new Paint(Paint.FILTER_BITMAP_FLAG));
    if (cover) {
      int pixel = 48, margin = (out.getWidth() - RomPictures.HEAD * pixel) / 2;
      Bitmap head = Bitmap.createBitmap(
          pictures.head(), RomPictures.HEAD, RomPictures.HEAD, Bitmap.Config.ARGB_8888);
      canvas.drawBitmap(head, null,
          new Rect(margin, margin, out.getWidth() - margin, out.getHeight() - margin), new Paint(0));
    }
    return out;
  }

  @Override
  protected void prepareGame(File files) throws Exception {
    File home = home(), data = new File(home, "sm64.o2r"), stamp = new File(home, "created-from");
    byte[] rom = rom(files);
    byte[] recipes;
    try (InputStream in = getAssets().open("ghostship.zip")) {
      recipes = in.readAllBytes();
    }
    // A new version of the add-on or another ROM needs new data. Ghostship's menu asks for it too.
    String wanted = sha1(rom) + " " + sha1(recipes);
    File again = new File(home, "regenerate_o2r");
    if (data.length() > 0 && stamp.isFile() && !again.exists()
        && wanted.equals(new String(Files.readAllBytes(stamp.toPath()), StandardCharsets.UTF_8)))
      return;
    preparing(R.string.creating_game);
    Files.deleteIfExists(stamp.toPath());
    delete(new File(home, "assets"));
    unpack(recipes, home);
    File settings = new File(home, "ghostship.cfg.json");
    if (!settings.exists()) Files.write(settings.toPath(), SETTINGS.getBytes(StandardCharsets.UTF_8));
    File work = new File(getCacheDir(), "extract"), input = new File(work, "baserom.z64");
    delete(work);
    work.mkdirs();
    try {
      Files.write(input.toPath(), rom);
      ExtractProvider.extract(this, input, home, work);
      Files.move(new File(work, "sm64.o2r").toPath(), data.toPath(), StandardCopyOption.REPLACE_EXISTING);
    } catch (IOException e) {
      Log.e(TAG, "Cannot create the game data", e);
      throw new IOException(localized(R.string.creating_failed) + " (" + e.getMessage() + ")");
    } finally {
      delete(work);
    }
    Files.deleteIfExists(again.toPath());
    Files.write(stamp.toPath(), wanted.getBytes(StandardCharsets.UTF_8));
  }

  @Override
  protected String[] environment(File files, File saves) {
    return new String[] {"EMUGO_GHOSTSHIP", home().getPath(), "GHOSTSHIP_SAVES_DIR", saves.getPath()};
  }

  private static String sha1(byte[] data) throws Exception {
    return String.format("%040x", new BigInteger(1, MessageDigest.getInstance("SHA-1").digest(data)));
  }

  private static void unpack(byte[] archive, File to) throws IOException {
    try (ZipInputStream zip = new ZipInputStream(new java.io.ByteArrayInputStream(archive))) {
      for (ZipEntry entry; (entry = zip.getNextEntry()) != null;) {
        File file = new File(to, entry.getName());
        if (entry.isDirectory()) continue;
        file.getParentFile().mkdirs();
        Files.copy(zip, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
      }
    }
  }

  private static void delete(File folder) throws IOException {
    if (!folder.exists()) return;
    List<File> all;
    try (Stream<java.nio.file.Path> paths = Files.walk(folder.toPath())) {
      all = paths.sorted(Comparator.reverseOrder()).map(java.nio.file.Path::toFile).collect(Collectors.toList());
    }
    for (File file : all) Files.delete(file.toPath());
  }
}
