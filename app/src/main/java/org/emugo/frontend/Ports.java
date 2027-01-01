package org.emugo.frontend;

import android.database.Cursor;
import android.content.ContentResolver;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.util.Log;
import java.io.OutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.emugo.shared.N64Rom;
import org.emugo.shared.NdsRom;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Games that run natively from the player's own files in ROMs/ports. Each is an add-on app of
 * its own (see ports/ in the repository): EmuGo! checks the files, installs the add-on, lends it
 * the ROMs folder and starts it. The add-on writes the saves to emugo/saves like any other game.
 */
final class Ports {
  private static final String COVERS =
      "https://cdn.thegamesdb.net/images/cropped_center_thumb/boxart/front/";

  static final class Port {
    final String folder, pkg, activity, engine;
    String title;
    /** What it was called first; it names what is kept about the game. */
    final String fileTitle;
    /** That title as the name of a file or folder, where Android allows no colon. */
    final String fileName;
    /** The add-on version this EmuGo! was made for; an older one is updated first. */
    final int version;
    /**
     * One of these files must be there, anywhere in the port's folder; none if it needs no files.
     * For a port that needs a ROM: the ROMs it can use, by the checksums in their headers, or for
     * the Nintendo DS by their game codes.
     */
    final String[] markers;
    /** The system in whose folder the ROM may be as well, or null for a port with files. */
    final String romSystem;
    final int guide;
    /** The game's entry at TheGamesDB, as a search by name finds fan games too; 0 for none. */
    final int gamesDbId;
    /** Its cover there, for Discord, which loads pictures by link only; or null. */
    final String cover;
    /**
     * Where the game listens for another player's packets when it is the host, for Play together;
     * 0 for a port that is played alone.
     */
    int udpPort;
    /** How many can play together, with the host. */
    int players = 1;
    /** Whether a friend can be joined in the middle of the game, without starting it again. */
    boolean joinsInGame;

    Port(String title, String folder, String activity, String engine, int version, int guide,
        int gamesDbId, String cover, String romSystem, String... markers) {
      this.title = title;
      this.fileTitle = title;
      this.fileName = title.replace(":", "");
      this.folder = folder;
      this.pkg = "org.emugo.port." + folder;
      this.activity = pkg + "." + activity;
      this.engine = engine;
      this.version = version;
      this.guide = guide;
      this.gamesDbId = gamesDbId;
      this.cover = cover == null || cover.startsWith("https://") ? cover : COVERS + cover;
      this.romSystem = romSystem;
      this.markers = markers;
    }

    /** Shows another title. Its saves, play time and add-on keep the name that they have. */
    Port renamed(String title) {
      this.title = title;
      return this;
    }

    /** The game can be played with someone else; see ports/README.md. */
    Port together(int udpPort) {
      return together(udpPort, 2);
    }

    Port together(int udpPort, int players) {
      this.udpPort = udpPort;
      this.players = players;
      return this;
    }

    Port joinsInGame() {
      joinsInGame = true;
      return this;
    }

    String apkUrl() {
      return "https://github.com/Project-Enyo/emugo/releases/download/ports/EmuGo-"
          + assetName(fileName) + "-"
          + version + ".apk";
    }
  }

  private static final Port[] PORTS = {
      new Port("Undertale", "undertale", "UndertaleActivity", "Butterscotch", 1,
          R.string.port_guide_undertale, 31602, "31602-1.jpg", null, "game.unx", "data.win", "game.ios"),
      new Port("Deltarune", "deltarune", "DeltaruneActivity", "Butterscotch", 1,
          R.string.port_guide_deltarune, 136339, "136339-1.jpg", null, "chapter1_windows/data.win"),
      new Port("Celeste", "celeste", "CelesteActivity", ".NET & FNA3D", 1,
          R.string.port_guide_celeste, 53935, "53935-1.jpg", null, "FNA.dll"),
      // US and Japan.
      new Port("Super Mario 64", "mario64", "Mario64Activity", "Ghostship", 2,
          R.string.port_guide_mario64, 216, "216-1.jpg", "n64", "635A2BFF8B022326", "4EAA3D0E74757C24"),
      new Port("Stardew Valley", "stardew", "StardewActivity", ".NET, SDL & OpenAL Soft", 1,
          R.string.port_guide_stardew, 35320, "35320-1.jpg", null, "Stardew Valley.dll")
          .together(24642, 8).joinsInGame(),
      new Port("Hollow Knight: Silksong", "silksong", "SilksongActivity", "Unity, from your own package", 1,
          R.string.port_guide_silksong, 101643, "101643-1.jpg", null,
          "Hollow Knight Silksong_Data/globalgamemanagers"),
      new Port("Luka und das geheimnisvolle Silberpferd", "luka", "LukaActivity", "ReLuka", 1,
          R.string.port_guide_luka, 0, null, null, "media/media.cfg", "Luka.exe"),
      // Europe, US and Japan.
      new Port("Animal Crossing: Wild World", "wildworld", "WildWorldActivity", "melonDS", 3,
          R.string.port_guide_wildworld, 0,
          "https://emugo.koyu.space/ports/wildworld.jpg", "nds", "ADMP", "ADME", "ADMJ")
          .renamed("Animal Crossing: Wild World Deluxe").together(24644, 4).joinsInGame(),
      // The template for new ports; it needs no files.
      new Port("Demo", "demo", "DemoActivity", "SDL", 1, R.string.port_guide_demo, 0,
          null, null).together(24643)};
  private static final String LIST = "portsJson", LIST_ETAG = "portsEtag";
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
    // An unchanged list answers 304, which GitHub does not count against its hourly limit.
    SharedPreferences prefs = context.getSharedPreferences("local", 0);
    String etag = prefs.getString(LIST_ETAG, null), text = prefs.getString(LIST, null);
    if (etag != null && text != null) c.setRequestProperty("If-None-Match", etag);
    try (BackgroundWork.Scope ignored = BackgroundWork.begin()) {
      int status = c.getResponseCode();
      if (status == 404) return new ArrayList<>();
      if (status != 304 || text == null) {
        if (status != 200) throw new IOException("HTTP " + status);
        try (InputStream in = c.getInputStream()) {
          text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        prefs.edit().putString(LIST, text).putString(LIST_ETAG, c.getHeaderField("ETag")).apply();
      }
    } finally {
      c.disconnect();
    }
    return known = parse(text);
  }

  /** The list as it was last loaded. */
  private static volatile List<Published> known;

  private static List<Published> known(Context context) {
    List<Published> list = known;
    if (list != null) return list;
    String text = context.getSharedPreferences("local", 0).getString(LIST, null);
    try {
      list = text == null ? new ArrayList<>() : parse(text);
    } catch (JSONException e) {
      list = new ArrayList<>();
    }
    return known = list;
  }

  /** A newer version of an installed add-on, as far as is known without asking GitHub, or null. */
  static Published update(Context context, Port port) {
    long installed = installedVersion(context, port);
    if (installed == 0) return null;
    for (Published entry : known(context))
      if (of(entry.game) == port && entry.version > installed) return entry;
    return null;
  }

  static List<Published> updates(Context context) {
    List<Published> out = new ArrayList<>();
    for (Port port : PORTS) {
      Published update = update(context, port);
      if (update != null) out.add(update);
    }
    return out;
  }

  /** The newest published add-on, or the one that this EmuGo! was made for. */
  private static String newestUrl(Context context, Port port) {
    for (Published entry : known(context))
      if (of(entry.game) == port && entry.version >= port.version) return entry.url;
    return port.apkUrl();
  }

  private static List<Published> parse(String text) throws JSONException {
    JSONArray assets = new JSONObject(text).getJSONArray("assets");
    List<Published> out = new ArrayList<>();
    // Only ports this EmuGo! knows: it must be able to say which files they need.
    for (Library.Game game : games()) {
      Published newest = null;
      for (int i = 0; i < assets.length(); i++) {
        JSONObject asset = assets.getJSONObject(i);
        Matcher name = APK.matcher(asset.getString("name"));
        if (!name.matches() || !name.group(1).equals(assetName(game.saveStem))) continue;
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

  /** GitHub turns the spaces in a file's name into dots. */
  private static String assetName(String fileName) {
    return fileName.replace(' ', '.');
  }

  static boolean isPort(Library.Game game) {
    return game != null && game.system == Library.PORTS;
  }

  static List<Library.Game> games() {
    List<Library.Game> out = new ArrayList<>();
    for (Port port : PORTS)
      out.add(new Library.Game(Library.PORTS, port.title, port.fileTitle, port.fileName,
          Uri.parse("port:" + port.folder)));
    return out;
  }

  static Port of(Library.Game game) {
    for (Port port : PORTS)
      if (port.fileName.equals(game.saveStem)) return port;
    throw new IllegalArgumentException(game.saveStem);
  }

  static boolean installed(Context context, Port port) {
    return installedVersion(context, port) > 0;
  }

  /** 0 if it is not installed. */
  static long installedVersion(Context context, Port port) {
    try {
      return context.getPackageManager().getPackageInfo(port.pkg, 0).getLongVersionCode();
    } catch (PackageManager.NameNotFoundException e) {
      return 0;
    }
  }

  /** Starts the game, or says what is still missing: first the files, then the add-on. */
  static void launch(Activity activity, Library library, Library.Game game) {
    launch(activity, library, game, null);
  }

  /** The same as the guest of a session, which ends if the game cannot start. */
  static void launch(Activity activity, Library library, Library.Game game, NetSession session) {
    Port port = of(game);
    DiscordPresence.avatarUrl(activity); // refreshes the remembered avatar on the main thread
    new Thread(() -> {
      Uri files = null, rom = null, saves = null, screenshots = null, artwork = null;
      List<String> pictures = new ArrayList<>();
      boolean found = false, answers = true;
      try (BackgroundWork.Scope ignored = BackgroundWork.begin()) {
        files = library.ensureFolderIn(library.ensureFolderIn(library.rootDocument(), "ports"),
            port.folder);
        if (files != null && port.romSystem != null) {
          rom = findRom(library, files, port, 0);
          if (rom == null)
            rom = findRom(library, library.findChild(library.rootDocument(), port.romSystem),
                port, 0);
          found = rom != null;
        } else {
          found = files != null
              && (port.markers.length == 0 || hasMarker(library, files, port.markers, 0));
        }
        if (found) {
          saves = library.ensureFolderIn(library.ensureFolder("saves"), port.fileName);
          screenshots = library.ensureFolder(Screenshots.FOLDER);
          artwork = library.ensureFolder("metadata");
          pictures = PortArtwork.toGenerate(activity, library, port, artwork);
        } else {
          answers = library.storageAnswers();
        }
      }
      Uri filesFolder = files, romFile = rom, savesFolder = saves, shotsFolder = screenshots;
      Uri ownSave = found && session == null ? saveBesideRom(library, port, rom, saves) : null;
      Intent extras = new Intent();
      if (!pictures.isEmpty())
        extras.putExtra("org.emugo.port.ARTWORK", artwork.toString())
            .putExtra("org.emugo.port.PICTURES", pictures.toArray(new String[0]));
      Bitmap avatar = found ? PlayerAvatar.current(activity, library) : null;
      boolean ready = found, noAnswer = !answers;
      activity.runOnUiThread(() -> {
        boolean gone = activity.isFinishing() || activity.isDestroyed();
        if (session != null
            && (gone || !ready || installedVersion(activity, port) < port.version
                || savesFolder == null)) {
          session.leave();
          NetJoin.endWifi();
        }
        if (gone) return;
        if (noAnswer) PocketNotice.show(activity, R.string.port_storage_busy);
        else if (!ready) showGuide(activity, library, port);
        else if (installedVersion(activity, port) < port.version) offerAddOn(activity, port, newestUrl(activity, port));
        else if (savesFolder == null)
          PocketNotice.show(activity, R.string.port_no_save_folder);
        else {
          Runnable start = () -> start(activity, library, game, port, filesFolder, romFile, savesFolder, shotsFolder, avatar, session, extras);
          if (ownSave == null) start.run();
          else offerSave(activity, library, port, ownSave, savesFolder, start);
        }
      });
    }, "EmuGo-port").start();
  }

  private static boolean hasMarker(Library library, Uri folder, String[] markers, int depth) {
    List<Library.Item> items = library.children(folder);
    for (Library.Item item : items)
      for (String marker : markers)
        if (marks(library, item, marker)) return true;
    if (depth < MAX_DEPTH)
      for (Library.Item item : items)
        if (item.directory() && hasMarker(library, item.uri, markers, depth + 1)) return true;
    return false;
  }

  /** A marker is a file name, or the path of a file below the folder. */
  private static boolean marks(Library library, Library.Item item, String marker) {
    int slash = marker.indexOf('/');
    if (slash < 0) return !item.directory() && marker.equalsIgnoreCase(item.name);
    if (!item.directory() || !marker.substring(0, slash).equalsIgnoreCase(item.name)) return false;
    for (Library.Item child : library.children(item.uri))
      if (marks(library, child, marker.substring(slash + 1))) return true;
    return false;
  }

  /** The port's ROM, whatever its name and byte order. */
  private static Uri findRom(Library library, Uri folder, Port port, int depth) {
    List<Library.Item> items = library.children(folder);
    // Each file has to be opened, so the likely ones come first.
    String likely = port.romSystem.equals("nds") ? "animal" : "mario";
    items.sort(Comparator.comparing(item -> !item.name.toLowerCase(Locale.ROOT).contains(likely)));
    for (Library.Item item : items) {
      if (item.directory() || !isRom(port, item.name)) continue;
      try (InputStream in = library.context.getContentResolver().openInputStream(item.uri)) {
        if (Arrays.asList(port.markers).contains(romMark(port, in, item.name))) return item.uri;
      } catch (IOException | RuntimeException e) {
        Log.w("EmuGo-ports", "Cannot read " + item.name, e);
      }
    }
    if (depth < MAX_DEPTH)
      for (Library.Item item : items)
        if (item.directory()) {
          Uri found = findRom(library, item.uri, port, depth + 1);
          if (found != null) return found;
        }
    return null;
  }

  /** The size of Wild World's save. Other emulators append their own data, which this one cannot read. */
  private static final int NDS_SAVE = 256 * 1024;

  /** The save that an emulator left next to the ROM, while the port has none of its own, or null. */
  private static Uri saveBesideRom(Library library, Port port, Uri rom, Uri saves) {
    if (!"nds".equals(port.romSystem) || rom == null || saves == null
        || library.findChild(saves, port.fileName + ".sav") != null)
      return null;
    String id = DocumentsContract.getDocumentId(rom);
    int dot = id.lastIndexOf('.');
    if (dot <= id.lastIndexOf('/')) return null;
    Uri save = DocumentsContract.buildDocumentUriUsingTree(library.root, id.substring(0, dot) + ".sav");
    try (Cursor cursor = library.context.getContentResolver().query(
             save, new String[] {DocumentsContract.Document.COLUMN_SIZE}, null, null, null)) {
      return cursor != null && cursor.moveToFirst() && cursor.getLong(0) == NDS_SAVE ? save : null;
    } catch (RuntimeException e) {
      return null; // there is none
    }
  }

  /** Copies it if the player wants that. The file next to the ROM stays as it is. */
  private static void offerSave(Activity activity, Library library, Port port, Uri save, Uri saves,
      Runnable start) {
    new PocketDialog.Builder(activity)
        .setTitle(port.title)
        .setMessage(activity.getString(R.string.port_save_found))
        .setPositiveButton(R.string.port_save_copy, (d, w) -> new Thread(() -> {
          boolean copied;
          try (BackgroundWork.Scope ignored = BackgroundWork.begin()) {
            copied = copySave(library, port, save, saves);
          }
          activity.runOnUiThread(() -> {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            if (copied) start.run();
            else PocketNotice.show(activity, R.string.port_save_not_copied);
          });
        }, "EmuGo-port-save").start())
        .setNegativeButton(R.string.port_save_new, (d, w) -> start.run())
        .show();
  }

  private static boolean copySave(Library library, Port port, Uri save, Uri saves) {
    ContentResolver resolver = library.context.getContentResolver();
    Uri copy = null;
    try {
      byte[] data;
      try (InputStream in = resolver.openInputStream(save)) {
        data = in.readAllBytes();
      }
      if (data.length != NDS_SAVE) return false;
      copy = DocumentsContract.createDocument(
          resolver, saves, "application/octet-stream", port.fileName + ".sav");
      try (OutputStream out = resolver.openOutputStream(copy, "wt")) {
        out.write(data);
      }
      return true;
    } catch (IOException | RuntimeException e) {
      Log.w("EmuGo-ports", "Cannot copy the save", e);
      // Half a save must not stay: the game would start with it.
      try {
        if (copy != null) DocumentsContract.deleteDocument(resolver, copy);
      } catch (IOException | RuntimeException ignored) {
      }
      return false;
    }
  }

  private static boolean isRom(Port port, String name) {
    return port.romSystem.equals("nds") ? NdsRom.isRom(name) : N64Rom.isRom(name);
  }

  /** What tells a ROM apart, as in Port.markers, or null. */
  private static String romMark(Port port, InputStream in, String name) throws IOException {
    return port.romSystem.equals("nds") ? NdsRom.gameCode(in, name) : N64Rom.headerChecksum(in, name);
  }

  /** Where the game files go. */
  static void showGuide(Activity activity, Library library, Port port) {
    new PocketDialog.Builder(activity)
        .setTitle(port.title)
        .setMessage(activity.getString(
            port.guide, folderPath(library, port), rootName(library) + "/emugo/saves/" + port.fileName))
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
      Uri files, Uri rom, Uri saves, Uri screenshots, Bitmap avatar, NetSession session,
      Intent extras) {
    if (activity.getPackageManager().checkSignatures(activity.getPackageName(), port.pkg)
        != PackageManager.SIGNATURE_MATCH) {
      PocketNotice.show(activity, R.string.port_wrong_signature);
      if (session != null) session.leave();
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
    intent.putExtras(extras);
    String cover = PortArtwork.coverLink(port);
    if (extras.hasExtra("org.emugo.port.ARTWORK")) PortArtwork.forget(port);
    if (rom != null) intent.putExtra("org.emugo.port.ROM", rom.toString());
    if (screenshots != null) intent.putExtra("org.emugo.port.SCREENSHOTS", screenshots.toString());
    addLook(activity, library, intent);
    Intent host = new Intent(activity, PortHostActivity.class)
                      .putExtra(PortHostActivity.EXTRA_PORT, intent)
                      .putExtra(PortHostActivity.EXTRA_TITLE, port.title)
                      .addFlags(GameTask.FLAGS);
    GameTask.endRunning(activity);
    PortLink link = null;
    if (session != null) {
      try {
        link = PortLink.start(activity, session, port, null);
      } catch (IOException e) {
        session.leave();
        NetJoin.endWifi();
        PocketNotice.show(activity, R.string.could_not_connect);
        return;
      }
      intent.putExtra(PortMenuActivity.EXTRA_PLAYER, PortLink.GUEST);
      host.putExtra(PortHostActivity.EXTRA_GUEST, true);
      session.send(NetSession.READY, new byte[0]);
    }
    PortMenuActivity.prepareArtwork(activity, game);
    boolean covers = !LaunchDisplay.chosen(); // not on the second screen
    android.os.Bundle options = LaunchDisplay.prepare(activity, host);
    try {
      activity.startActivity(host, options);
    } catch (Exception e) {
      PocketNotice.show(activity,
          activity.getString(R.string.could_not_launch_x_x, port.title, e.getMessage()));
      if (link != null) link.leave();
      return;
    }
    PlayHistory.openedGame(library, game);
    if (covers) {
      DiscordPresence.playingApp(activity, port.pkg, port.title, Library.PORTS.name);
      if (cover != null) DiscordPresence.appImage(port.pkg, cover);
      // The add-on's own link stays. Without an entry in the databases a search finds other games.
      if (port.gamesDbId != 0 && (cover == null || cover.equals(port.cover)))
        DiscordPresence.findCover(game, found -> DiscordPresence.appImage(port.pkg, found));
    }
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
