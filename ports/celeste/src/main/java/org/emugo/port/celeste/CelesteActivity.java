package org.emugo.port.celeste;

import android.content.res.AssetManager;
import android.graphics.RectF;
import android.system.Os;
import android.util.Log;
import android.widget.FrameLayout;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import org.emugo.port.SdlPortActivity;

/** Celeste from the player's own copy, run by .NET with SDL, FNA3D and FMOD built for Android. */
public final class CelesteActivity extends SdlPortActivity {
  static {
    // FMOD first, by name: that is how it learns about the Java side.
    System.loadLibrary("fmod");
    System.loadLibrary("fmodstudio");
    System.loadLibrary("emugo_celeste");
  }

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

  /** The runtime's assemblies as files, unpacked once per version. */
  private File unpackDotnet() throws IOException {
    AssetManager assets = getAssets();
    String version = assets.list("dotnet")[0];
    File parent = new File(getFilesDir(), "dotnet"), target = new File(parent, version);
    if (target.isDirectory()) return target;
    delete(parent);
    File part = new File(parent, "part");
    if (!part.mkdirs()) throw new IOException("Cannot create " + part);
    for (String name : assets.list("dotnet/" + version))
      try (InputStream in = assets.open("dotnet/" + version + "/" + name);
           OutputStream out = new FileOutputStream(new File(part, name))) {
        in.transferTo(out);
      }
    if (!part.renameTo(target)) throw new IOException("Cannot create " + target);
    return target;
  }

  private static void delete(File file) {
    File[] children = file.listFiles();
    if (children != null)
      for (File child : children) delete(child);
    file.delete();
  }

  /** For the first start; later the game's own setting counts. */
  private String language() {
    String chosen = getIntent().getStringExtra(EXTRA_LANGUAGE);
    return "Deutsch".equals(chosen) ? "de"
        : "English".equals(chosen) ? "en" : Locale.getDefault().getLanguage();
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
