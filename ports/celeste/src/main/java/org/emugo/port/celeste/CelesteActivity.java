package org.emugo.port.celeste;

import android.graphics.RectF;
import android.system.Os;
import android.util.Log;
import android.widget.FrameLayout;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import java.util.zip.ZipException;
import org.emugo.port.DotnetPortActivity;
import org.emugo.port.PlayerFiles;

/** Celeste from the player's own copy, run by .NET with SDL and FNA3D, and FMOD from their own package. */
public final class CelesteActivity extends DotnetPortActivity {
  private static boolean loaded;

  // ---- Files ----
  /** Without FNA.dll it is the Windows version for XNA, which cannot run here. */
  @Override
  protected String[] markers() {
    return new String[] {"FNA.dll"};
  }

  @Override
  protected boolean wanted(String path) {
    // The game would prefer these caches to the dialog files that ConsoleText changes.
    if (path.endsWith(".txt.export")) return false;
    return path.startsWith("Content/") || path.equals("Celeste.exe") || path.equals("Celeste.Content.dll")
        || path.equals("FNA.dll") || path.equals("Steamworks.NET.dll")
        || path.equals("gamecontrollerdb.txt");
  }

  /** The libraries can only be loaded once FMOD is there. */
  @Override
  protected void playerFiles(PlayerFiles files) throws Exception {
    FmodPackage fmod = new FmodPackage(new File(getFilesDir(), "fmod"));
    if (!fmod.isReady()) {
      PlayerFiles.Item archive = null;
      for (PlayerFiles.Item item : files.top())
        if (item.path.toLowerCase(Locale.ROOT).matches("fmodstudioapi.*android.*\\.(tar|tar\\.gz|tgz)")
            && (archive == null || item.path.equalsIgnoreCase(FmodPackage.FILE)))
          archive = item;
      if (archive == null)
        throw new IOException(localized(R.string.celeste_no_fmod)
            .replace("%1$s", FmodPackage.VERSION).replace("%2$s", FmodPackage.FILE));
      try (InputStream in = files.read(archive)) {
        fmod.unpack(in);
      } catch (EOFException e) {
        throw new IOException(localized(R.string.celeste_incomplete_fmod), e);
      } catch (FmodPackage.WrongVersion | ZipException | NumberFormatException e) {
        throw new IOException(
            localized(R.string.celeste_wrong_fmod).replace("%1$s", FmodPackage.VERSION), e);
      }
    }
    if (loaded) return;
    try {
      // From Java, and before our own library, which needs them: so FMOD learns about the Java side.
      for (File library : fmod.libraries()) System.load(library.getPath());
      System.loadLibrary("emugo_celeste");
    } catch (UnsatisfiedLinkError e) {
      throw new IOException(e.getMessage(), e);
    }
    loaded = true;
  }

  @Override
  protected void prepareGame(File files) throws IOException {
    ConsoleText.apply(new File(files, "Content/Dialog"));
    if (!ConsoleMenus.apply(new File(files, "Celeste.exe")))
      Log.w("EmuGo-port", "Unknown version of Celeste: its menus stay as on a computer");
  }

  // ---- Game ----
  @Override
  protected void startGame(FrameLayout parent, File files, File saves) {
    org.fmod.FMOD.init(this);
    super.startGame(parent, files, saves);
  }

  /** The game sees what it expects on Linux. */
  @Override
  protected String[] environment(File files, File saves) throws Exception {
    // It saves to $XDG_DATA_HOME/Celeste; the link keeps that extra folder out of emugo/saves.
    File data = new File(getFilesDir(), "data"), link = new File(data, "Celeste");
    data.mkdirs();
    Files.deleteIfExists(link.toPath());
    Os.symlink(saves.getPath(), link.getPath());
    return new String[] {"EMUGO_DOTNET", unpackDotnet().getPath(), "EMUGO_LIBRARIES",
        getApplicationInfo().nativeLibraryDir, "XDG_DATA_HOME", data.getPath(), "LANG", language(),
        "FNA3D_OPENGL_FORCE_ES3", "1"};
  }

  /** The game writes its crashes to a file and then ends as if nothing had happened. */
  @Override
  protected String error(int code) {
    String report = crashReport(started());
    return report != null || code == 0 ? report : ".NET (" + code + ")";
  }

  @Override
  protected String crashReport(long since) {
    File log = new File(new File(getFilesDir(), "data/Celeste"), "errorLog.txt");
    if (log.lastModified() >= since / 1000 * 1000) {
      try {
        for (String line : new String(Files.readAllBytes(log.toPath()), StandardCharsets.UTF_8).split("\n"))
          if (line.contains("Exception") || line.contains("Error:")) return line.trim();
      } catch (IOException ignored) {
      }
      return "errorLog.txt";
    }
    return null;
  }

  @Override
  protected void gameStopped() {
    org.fmod.FMOD.close();
  }

  /** The game keeps 16:9 and centres itself. */
  @Override
  protected RectF picture(int w, int h) {
    float pw = Math.min(w, h * 16f / 9), ph = Math.min(h, w * 9f / 16);
    return new RectF((w - pw) / 2, (h - ph) / 2, (w + pw) / 2, (h + ph) / 2);
  }
}
