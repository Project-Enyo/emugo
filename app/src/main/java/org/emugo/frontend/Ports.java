package org.emugo.frontend;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * PC games that run natively from the player's own files in ROMs/ports. Each is an add-on app of
 * its own (see ports/ in the repository): EmuGo! checks the files, installs the add-on, lends it
 * the ROMs folder and starts it. The add-on writes the saves to emugo/saves like any other game.
 */
final class Ports {
  static final class Port {
    final String title, folder, pkg, activity, engine;
    /** The add-on version this EmuGo! was made for; an older one is updated first. */
    final int version;
    /** One of these files must be there, anywhere in the port's folder. */
    final String[] markers;
    final int guide;

    Port(String title, String folder, String activity, String engine, int version, int guide,
        String... markers) {
      this.title = title;
      this.folder = folder;
      this.pkg = "org.emugo.port." + folder;
      this.activity = pkg + "." + activity;
      this.engine = engine;
      this.version = version;
      this.guide = guide;
      this.markers = markers;
    }

    String apkUrl() {
      return "https://github.com/Project-Enyo/emugo/releases/download/ports/EmuGo-" + title + "-"
          + version + ".apk";
    }
  }

  private static final Port[] PORTS = {new Port("Undertale", "undertale", "UndertaleActivity",
      "Butterscotch", 1, R.string.port_guide_undertale, "game.unx", "data.win", "game.ios"),
      new Port("Celeste", "celeste", "CelesteActivity", ".NET, FNA3D & FMOD", 1,
          R.string.port_guide_celeste, "FNA.dll")};
  private static final int MAX_DEPTH = 5;
  private static final String RELEASE =
      "https://api.github.com/repos/Project-Enyo/emugo/releases/tags/ports";
  private static final Pattern APK = Pattern.compile("EmuGo-(.+)-(\\d+)\\.apk");

  /** An add-on published on GitHub. */
  static final class Published {
    final Library.Game game;
    final int version;
    final String url;
    final long size;

    Published(Library.Game game, int version, String url, long size) {
      this.game = game;
      this.version = version;
      this.url = url;
      this.size = size;
    }
  }

  /** Blocking: the newest published add-on of each port; empty until there is a release. */
  static List<Published> published(Context context) throws Exception {
    HttpURLConnection c = (HttpURLConnection) new URL(RELEASE).openConnection();
    c.setConnectTimeout(10000);
    c.setReadTimeout(15000);
    c.setRequestProperty("Accept", "application/vnd.github+json");
    c.setRequestProperty("User-Agent", Version.userAgent(context));
    String text;
    try (BackgroundWork.Scope ignored = BackgroundWork.begin()) {
      int status = c.getResponseCode();
      if (status == 404) return new ArrayList<>();
      if (status != 200) throw new IOException("HTTP " + status);
      try (InputStream in = c.getInputStream()) {
        text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
      }
    } finally {
      c.disconnect();
    }
    JSONArray assets = new JSONObject(text).getJSONArray("assets");
    List<Published> out = new ArrayList<>();
    // Only ports this EmuGo! knows: it must be able to say which files they need.
    for (Library.Game game : games()) {
      Published newest = null;
      for (int i = 0; i < assets.length(); i++) {
        JSONObject asset = assets.getJSONObject(i);
        Matcher name = APK.matcher(asset.getString("name"));
        if (!name.matches() || !name.group(1).equals(game.title)) continue;
        int version = Integer.parseInt(name.group(2));
        if (newest == null || version > newest.version)
          newest = new Published(
              game, version, asset.getString("browser_download_url"), asset.optLong("size"));
      }
      if (newest != null) out.add(newest);
    }
    return out;
  }

  /** The ports whose add-on is installed. */
  static List<Library.Game> installedGames(Context context) {
    List<Library.Game> out = games();
    out.removeIf(game -> !installed(context, of(game)));
    return out;
  }

  private Ports() {}

  static boolean isPort(Library.Game game) {
    return game != null && game.system == Library.PORTS;
  }

  static List<Library.Game> games() {
    List<Library.Game> out = new ArrayList<>();
    for (Port port : PORTS)
      out.add(new Library.Game(Library.PORTS, port.title, port.title, port.title,
          Uri.parse("port:" + port.folder)));
    return out;
  }

  static Port of(Library.Game game) {
    for (Port port : PORTS)
      if (port.title.equals(game.saveStem)) return port;
    throw new IllegalArgumentException(game.saveStem);
  }

  static boolean installed(Context context, Port port) {
    return installedVersion(context, port) > 0;
  }

  private static long installedVersion(Context context, Port port) {
    try {
      return context.getPackageManager().getPackageInfo(port.pkg, 0).getLongVersionCode();
    } catch (PackageManager.NameNotFoundException e) {
      return 0;
    }
  }

  /** Starts the game, or says what is still missing: first the files, then the add-on. */
  static void launch(Activity activity, Library library, Library.Game game) {
    Port port = of(game);
    DiscordPresence.avatarUrl(activity); // refreshes the remembered avatar on the main thread
    new Thread(() -> {
      Uri files = null, saves = null, screenshots = null;
      boolean found = false;
      try (BackgroundWork.Scope ignored = BackgroundWork.begin()) {
        files = library.ensureFolderIn(library.ensureFolderIn(library.rootDocument(), "ports"),
            port.folder);
        found = files != null && hasMarker(library, files, port.markers, 0);
        if (found) {
          saves = library.ensureFolderIn(library.ensureFolder("saves"), port.title);
          screenshots = library.ensureFolder(Screenshots.FOLDER);
        }
      }
      Uri filesFolder = files, savesFolder = saves, shotsFolder = screenshots;
      Bitmap avatar = found ? PlayerAvatar.current(activity, library) : null;
      boolean ready = found;
      activity.runOnUiThread(() -> {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        if (!ready) showGuide(activity, library, port);
        else if (installedVersion(activity, port) < port.version) offerAddOn(activity, port, port.apkUrl());
        else if (savesFolder == null)
          PocketNotice.show(activity, R.string.port_no_save_folder);
        else start(activity, library, game, port, filesFolder, savesFolder, shotsFolder, avatar);
      });
    }, "EmuGo-port").start();
  }

  private static boolean hasMarker(Library library, Uri folder, String[] markers, int depth) {
    List<Library.Item> items = library.children(folder);
    for (Library.Item item : items)
      for (String marker : markers)
        if (!item.directory() && marker.equalsIgnoreCase(item.name)) return true;
    if (depth < MAX_DEPTH)
      for (Library.Item item : items)
        if (item.directory() && hasMarker(library, item.uri, markers, depth + 1)) return true;
    return false;
  }

  /** Where the game files go. */
  static void showGuide(Activity activity, Library library, Port port) {
    new PocketDialog.Builder(activity)
        .setTitle(port.title)
        .setMessage(activity.getString(
            port.guide, folderPath(library, port), rootName(library) + "/emugo/saves/" + port.title))
        .setPositiveButton(R.string.ok, null)
        .show();
  }

  static String folderPath(Library library, Port port) {
    return rootName(library) + "/ports/" + port.folder;
  }

  /** The ROMs folder as the player knows it, such as "ROMs". */
  private static String rootName(Library library) {
    try {
      String id = DocumentsContract.getTreeDocumentId(library.root);
      String path = id.substring(id.indexOf(':') + 1);
      if (!path.isEmpty()) return path;
    } catch (Exception ignored) {
    }
    return "ROMs";
  }

  static void offerAddOn(Activity activity, Port port, String url) {
    boolean update = installed(activity, port);
    new PocketDialog.Builder(activity)
        .setTitle(port.title)
        .setMessage(activity.getString(
            update ? R.string.port_update_add_on : R.string.port_install_add_on, port.title, port.engine))
        .setPositiveButton(R.string.download_and_install,
            (d, w) -> UpdateChecker.downloadAddOn(activity, port.title, url, port.pkg))
        .setNegativeButton(R.string.later, null)
        .show();
  }

  private static void start(Activity activity, Library library, Library.Game game, Port port,
      Uri files, Uri saves, Uri screenshots, Bitmap avatar) {
    if (activity.getPackageManager().checkSignatures(activity.getPackageName(), port.pkg)
        != PackageManager.SIGNATURE_MATCH) {
      PocketNotice.show(activity, R.string.port_wrong_signature);
      return;
    }
    // The whole tree is lent, as Android cannot lend one folder below it. Only an app signed like
    // EmuGo! can be this add-on, and the access ends when the game closes.
    Intent intent = new Intent()
                        .setClassName(port.pkg, port.activity)
                        .setData(library.root)
                        .putExtra(PortMenuActivity.EXTRA_TITLE, port.title)
                        .putExtra("org.emugo.port.FILES", files.toString())
                        .putExtra("org.emugo.port.SAVES", saves.toString())
                        .putExtra("org.emugo.port.LANGUAGE", library.get("language", "System"))
                        .putExtra("org.emugo.port.SWAP_BUTTONS", Buttons.swapped())
                        .putExtra("org.emugo.port.START", System.currentTimeMillis())
                        .putExtra("org.emugo.port.LAYOUT", library.get("layout", "Nintendo"))
                        .putExtra("org.emugo.port.RUMBLE", library.get("rumble", true))
                        .putExtra("org.emugo.port.MENU_KEYS", CoreActivity.menuKeys(library))
                        .putExtra("org.emugo.port.AVATAR", avatar)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                            | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
    if (screenshots != null) intent.putExtra("org.emugo.port.SCREENSHOTS", screenshots.toString());
    addLook(activity, library, intent);
    Intent host = new Intent(activity, PortHostActivity.class)
                      .putExtra(PortHostActivity.EXTRA_PORT, intent)
                      .putExtra(PortHostActivity.EXTRA_TITLE, port.title)
                      .addFlags(GameTask.FLAGS);
    GameTask.endRunning(activity);
    PortMenuActivity.prepareArtwork(activity, game);
    boolean covers = !LaunchDisplay.chosen(); // not on the second screen
    android.os.Bundle options = LaunchDisplay.prepare(activity, host);
    try {
      activity.startActivity(host, options);
    } catch (Exception e) {
      PocketNotice.show(activity,
          activity.getString(R.string.could_not_launch_x_x, port.title, e.getMessage()));
      return;
    }
    PlayHistory.openedGame(library, game);
    if (covers) DiscordPresence.playingApp(activity, port.pkg, port.title);
  }

  /** What makes the add-on look like EmuGo!; sent again after each visit to the menu. */
  static void addLook(Activity activity, Library library, Intent intent) {
    ThemePalette colors = ThemePalette.resolve(activity, library);
    intent.putExtra("org.emugo.port.BORDERS", Borders.style(library))
        .putExtra("org.emugo.port.BACKGROUND", colors.background)
        .putExtra("org.emugo.port.FOREGROUND", colors.foreground)
        .putExtra("org.emugo.port.BRIGHTNESS", Brightness.value(activity));
  }

  /** The port's package, for "Remove add-on". */
  static void uninstall(Activity activity, Port port) {
    activity.startActivity(
        new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + port.pkg)));
  }
}
