package org.emugo.port.stardew;

import android.system.Os;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.emugo.port.DotnetPortActivity;

/** Stardew Valley from the player's own copy, run by .NET with SDL and OpenAL Soft. */
public final class StardewActivity extends DotnetPortActivity {
  static {
    System.loadLibrary("emugo_stardew");
  }

  // ---- Files ----
  @Override
  protected String[] markers() {
    return new String[] {"Stardew Valley.dll"};
  }

  /** The game and its own libraries. .NET and everything native comes with the add-on. */
  @Override
  protected boolean wanted(String path) {
    if (path.startsWith("Content/")) return true;
    if (!path.endsWith(".dll") || path.contains("/")) return false;
    for (String name : new String[] {"Stardew Valley", "StardewValley.", "MonoGame.", "Lidgren.",
             "xTile", "BmFont", "CPExtBmFont", "TextCopy", "SkiaSharp", "Steamworks.",
             "GalaxyCSharp.", "Microsoft.Extensions.", "System.Data.HashFunction."})
      if (path.startsWith(name)) return true;
    return false;
  }

  // ---- Game ----
  /** Others may be on the farm. */
  @Override
  protected boolean worksUnseen() {
    return true;
  }

  /** What the game's own split screen allows. */
  @Override
  protected int players() {
    return 4;
  }

  /**
   * On Android .NET takes the settings folder below HOME, whatever XDG_CONFIG_HOME says. The saves
   * and settings of the game are linked to there.
   */
  @Override
  protected String[] environment(File files, File saves) throws Exception {
    File config = new File(getFilesDir(), ".config"), link = new File(config, "StardewValley");
    config.mkdirs();
    Files.deleteIfExists(link.toPath());
    Os.symlink(saves.getPath(), link.getPath());
    chooseLanguage(new File(saves, "startup_preferences"));
    return new String[] {"EMUGO_DOTNET", unpackDotnet().getPath(), "EMUGO_LIBRARIES",
        getApplicationInfo().nativeLibraryDir, "ALSOFT_DRIVERS", "opensl"};
  }

  /** Otherwise the game starts in English. Later its own setting counts. */
  private void chooseLanguage(File preferences) throws IOException {
    if (preferences.exists()) return;
    String language = language();
    switch (language) {
      case "de": case "es": case "fr": case "hu": case "it": case "ja": case "ko": case "pt":
      case "ru": case "tr": case "zh":
        break;
      default:
        return;
    }
    Files.write(preferences.toPath(),
        ("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<StartupPreferences><languageCode>" + language
            + "</languageCode></StartupPreferences>\n").getBytes(StandardCharsets.UTF_8));
  }

  /** The game writes its crashes to a file, which on Android is directly below HOME. */
  @Override
  protected String error(int code) {
    String report = crashReport(started());
    return report != null || code == 0 ? report : ".NET (" + code + ")";
  }

  @Override
  protected String crashReport(long since) {
    File[] logs = new File(getFilesDir(), "StardewValley/ErrorLogs").listFiles();
    if (logs == null) return null;
    for (File log : logs) {
      if (log.getName().equals("game-latest.txt") || log.lastModified() < since / 1000 * 1000) continue;
      try {
        for (String line : new String(Files.readAllBytes(log.toPath()), StandardCharsets.UTF_8).split("\n"))
          if (line.startsWith("Message: ")) return line.substring(9).trim();
      } catch (IOException ignored) {
      }
      return log.getName();
    }
    return null;
  }
}
