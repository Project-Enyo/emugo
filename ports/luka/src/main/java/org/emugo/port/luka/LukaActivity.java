package org.emugo.port.luka;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.ParcelFileDescriptor;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import org.emugo.port.PlayerFiles;
import org.emugo.port.SdlPortActivity;

/**
 * Luka und das geheimnisvolle Silberpferd by ReLuka, in the shape and with the pictures of the
 * original. The player has the installed game, or its installer, which is unpacked here.
 */
public final class LukaActivity extends SdlPortActivity {
  static {
    System.loadLibrary("emugo_luka");
  }

  private static final String INSTALLER = "Luka.exe";
  private static final String[] FOLDERS = {"media/", "save/"};
  /** Raise it when the unpacked files have to be made anew. */
  private static final int UNPACKED_VERSION = 1;

  @Override
  protected String[] markers() {
    return new String[] {"media/media.cfg", INSTALLER};
  }

  /** The installer is read where it is. */
  @Override
  protected boolean wanted(String path) {
    for (String folder : FOLDERS)
      if (path.startsWith(folder)) return true;
    return false;
  }

  private static boolean installed(File folder) {
    return new File(folder, "media/media.cfg").isFile();
  }

  private File copied() {
    return new File(getFilesDir(), "game");
  }

  /** What the installer contained, next to the folder of copied files. */
  private File unpacked() {
    return new File(getFilesDir(), "unpacked");
  }

  @Override
  protected void playerFiles(PlayerFiles files) throws Exception {
    File folder = unpacked(), stamp = new File(getFilesDir(), "unpacked.txt");
    if (installed(copied())) {
      stamp.delete();
      delete(folder);
      return;
    }
    PlayerFiles.Item installer = null;
    for (PlayerFiles.Item item : files.top())
      if (item.path.equalsIgnoreCase(INSTALLER)) installer = item;
    if (installer == null) throw new IOException(localized(R.string.luka_wrong_installer));
    String now = UNPACKED_VERSION + " " + installer.size + " " + installer.modified;
    if (stamp.isFile() && installed(folder)
        && now.equals(new String(Files.readAllBytes(stamp.toPath()), StandardCharsets.UTF_8))) return;
    stamp.delete();
    delete(folder);
    preparing(R.string.luka_unpacking_x, 0);
    try (ParcelFileDescriptor file = files.open(installer);
         FileInputStream in = new FileInputStream(file.getFileDescriptor())) {
      Installer.unpack(in.getChannel(), folder, FOLDERS,
          percent -> preparing(R.string.luka_unpacking_x, percent));
    } catch (Installer.Unknown e) {
      throw new IOException(localized(R.string.luka_wrong_installer), e);
    }
    if (!installed(folder)) throw new IOException(localized(R.string.luka_wrong_installer));
    Files.write(stamp.toPath(), now.getBytes(StandardCharsets.UTF_8));
  }

  private static void delete(File file) {
    File[] children = file.listFiles();
    if (children != null) for (File child : children) delete(child);
    file.delete();
  }

  /** The symbols of the controller's buttons, which ReLuka looks for next to the game's folder. */
  @Override
  protected void prepareGame(File files) throws Exception {
    File folder = new File(getFilesDir(), "assets");
    Files.createDirectories(folder.toPath());
    for (String name : getAssets().list("prompts"))
      try (InputStream in = getAssets().open("prompts/" + name)) {
        Files.copy(in, new File(folder, name).toPath(), StandardCopyOption.REPLACE_EXISTING);
      }
  }

  /**
   * The original's title screen, which is stored as a square; the cover is what is in its middle, and the
   * logo is its lettering. The banner is what lies between that and the developer's logo in the corner.
   */
  @Override
  protected Bitmap artwork(String name, File files) throws Exception {
    boolean cover = name.equals("cover"), logo = name.equals("logo");
    if (!cover && !logo && !name.equals("banner")) return null;
    Bitmap title = Tga.read(Files.readAllBytes(new File(installed(files) ? files : unpacked(),
        "media/shared/textures/menu_background.tga").toPath()));
    int w = title.getWidth(), h = title.getHeight();
    if (logo) {
      int[] pixels = new int[w * h];
      title.getPixels(pixels, 0, w, 0, 0, w, h);
      int[] letters = Lettering.cut(pixels, w);
      int left = Lettering.WIDTH, top = Lettering.HEIGHT, right = 0, bottom = 0;
      for (int i = 0; i < letters.length; i++) {
        if (letters[i] >>> 24 < 16) continue;
        int x = i % Lettering.WIDTH, y = i / Lettering.WIDTH;
        left = Math.min(left, x);
        right = Math.max(right, x + 1);
        top = Math.min(top, y);
        bottom = Math.max(bottom, y + 1);
      }
      // Without an empty rim, which would make it smaller in the menu, and as wide as on the
      // screen, which is 4:3.
      Bitmap logoOnly = Bitmap.createBitmap(letters, top * Lettering.WIDTH + left, Lettering.WIDTH,
          right - left, bottom - top, Bitmap.Config.ARGB_8888);
      return Bitmap.createScaledBitmap(logoOnly, (right - left) * 4 / 3, bottom - top, true);
    }
    Rect part = cover ? new Rect(w / 8, 0, w * 7 / 8, h) : new Rect(0, h * 142 / 512, w * 460 / 512, h * 487 / 512);
    Bitmap out = cover ? Bitmap.createBitmap(1024, 1024, Bitmap.Config.ARGB_8888)
                       : Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888);
    new Canvas(out).drawBitmap(title, part, new Rect(0, 0, out.getWidth(), out.getHeight()),
        new Paint(Paint.FILTER_BITMAP_FLAG));
    return out;
  }

  @Override
  protected float screenShape() {
    return 4f / 3;
  }

  private File errorFile() {
    return new File(getFilesDir(), "error.txt");
  }

  @Override
  protected String[] environment(File files, File saves) {
    String layout = getIntent().getStringExtra(EXTRA_LAYOUT);
    errorFile().delete();
    return new String[] {"RELUKA_DATA", (installed(files) ? files : unpacked()).getPath(),
        "LUKA_SAVES", saves.getPath() + "/", "LUKA_ERROR", errorFile().getPath(),
        "LUKA_LAYOUT", layout == null ? "" : layout};
  }

  /** ReLuka's own message, when it could not go on. */
  @Override
  protected String crashReport(long since) {
    File file = errorFile();
    try {
      return file.isFile() ? new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8) : null;
    } catch (IOException e) {
      return null;
    }
  }
}
