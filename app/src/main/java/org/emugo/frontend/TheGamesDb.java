package org.emugo.frontend;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * TheGamesDB lookup and a synced metadata/artwork cache. Each user brings their own API key,
 * which stays on this device. Requests are few per game: the monthly allowance is small.
 */
final class TheGamesDb {
  static final class Info {
    final String title, description, date, developer, publisher, genre, players;
    final Uri cover, logo, banner;
    final boolean missing;
    Info(String title, String description, String date, String developer, String publisher,
        String genre, String players, Uri cover, Uri logo, Uri banner, boolean missing) {
      this.title = title;
      this.description = description;
      this.date = date;
      this.developer = developer;
      this.publisher = publisher;
      this.genre = genre;
      this.players = players;
      this.cover = cover;
      this.logo = logo;
      this.banner = banner;
      this.missing = missing;
    }
  }
  static final class Match {
    final int id;
    final String title;
    Match(int id, String title) {
      this.id = id;
      this.title = title;
    }
  }
  interface Listener {
    void onGame(Library.Game game, Info info);
    void onProgress(int done, int total, String error);
  }

  private static final String BASE = "https://api.thegamesdb.net/";
  // Genre, developer and publisher names: TGDB answers with ids, the tables are fetched once.
  private static final Map<String, Map<Integer, String>> tables = new HashMap<>();
  private final Library library;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final ExecutorService work = Executors.newSingleThreadExecutor();
  private final ExecutorService interactive = Executors.newSingleThreadExecutor();
  private final Map<String, Info> memory = new HashMap<>();
  private final Set<String> loading = ConcurrentHashMap.newKeySet();
  private final Semaphore api = new Semaphore(1, true);
  private volatile String highlightedKey;
  private final Map<String, Uri> files = new HashMap<>();
  private Uri directory;
  private Uri directoryRoot;
  private volatile boolean scanning;
  private boolean queuedRefresh, queuedManual;
  private volatile boolean stopped;
  private Listener listener;

  TheGamesDb(Library library) { this.library = library; }
  void setListener(Listener value) { listener = value; }
  boolean configured() { return !library.local.getString("tgdbApiKey", "").isEmpty(); }
  void key(String value) { library.local.edit().putString("tgdbApiKey", value.trim()).apply(); }
  void removeKey() { library.local.edit().remove("tgdbApiKey").apply(); }
  void close() {
    stopped = true;
    work.shutdownNow();
    interactive.shutdownNow();
  }
  Info remembered(Library.Game game) {
    synchronized (memory) { return memory.get(Library.favouriteKey(game)); }
  }
  Info cached(Library.Game game) {
    Info info = remembered(game);
    return info != null ? info : read(game);
  }
  void load(Library.Game game) {
    if (remembered(game) != null) return;
    String key = Library.favouriteKey(game);
    highlightedKey = key;
    if (!loading.add(key)) return;
    interactive.execute(() -> {
      try {
        Info info = read(game);
        if (info == null && key.equals(highlightedKey)
            && configured() && online() && library.root != null)
          try (BackgroundWork.Scope ignored = BackgroundWork.begin()) {
            info = fetch(game, null);
          }
        if (info != null) deliver(game, info);
      } catch (Exception e) {
        Listener current = listener;
        if (current != null) main.post(() -> current.onProgress(0, 0, e.getMessage()));
      } finally { loading.remove(key); }
    });
  }
  void scan(boolean force) { scan(force, false); }
  synchronized void scan(boolean force, boolean allowMobile) {
    if (!configured() || library.root == null) return;
    if (scanning) {
      queuedRefresh |= force;
      queuedManual |= allowMobile;
      return;
    }
    scanning = true;
    work.execute(() -> {
      try (BackgroundWork.Scope ignored = BackgroundWork.begin()) {
      List<Library.Game> games = new ArrayList<>();
      for (Library.SystemInfo system : library.visibleSystems()) games.addAll(library.games(system));
      int done = 0;
      String error = null;
      try {
        for (Library.Game game : games) {
          if (stopped) break;
          if (!allowMobile && !wifi()) break;
          if (force || read(game) == null) {
            try {
              Info info = fetch(game, null);
              if (info != null) deliver(game, info);
            } catch (Exception e) {
              error = e.getMessage();
              break; // API errors and quota limits should not spin through the library.
            }
            try { Thread.sleep(1100); } catch (InterruptedException e) { break; }
          }
          int count = ++done;
          Listener current = listener;
          if (current != null) main.post(() -> current.onProgress(count, games.size(), null));
        }
      } finally {
        boolean nextRefresh, nextManual;
        synchronized (this) {
          scanning = false;
          nextRefresh = queuedRefresh;
          nextManual = queuedManual;
          queuedRefresh = queuedManual = false;
        }
        String finalError = error;
        int finalDone = done;
        Listener current = listener;
        if (current != null) main.post(() -> current.onProgress(finalDone, games.size(), finalError));
        if (nextRefresh || nextManual) scan(nextRefresh, nextManual);
      }
      }
    });
  }
  void search(Library.Game game, String text, Consumer<List<Match>> done,
      Consumer<String> failed) {
    interactive.execute(() -> {
      try (BackgroundWork.Scope ignored = BackgroundWork.begin()) {
      try {
        JSONArray results = searchRequest(game, text);
        List<Match> matches = new ArrayList<>();
        for (int i = 0; i < results.length(); i++) {
          JSONObject item = results.optJSONObject(i);
          if (item == null) continue;
          int id = item.optInt("id");
          String date = item.optString("release_date", "");
          if (id > 0) matches.add(new Match(id, item.optString("game_title", "")
              + (date.length() >= 4 ? " (" + date.substring(0, 4) + ")" : "")));
        }
        main.post(() -> done.accept(matches));
      } catch (Exception e) {
        main.post(() -> failed.accept(e.getMessage()));
      }
      }
    });
  }
  void choose(Library.Game game, int id, Consumer<String> finished) {
    interactive.execute(() -> {
      try (BackgroundWork.Scope ignored = BackgroundWork.begin()) {
      String error = null;
      try {
        Info info = fetch(game, id);
        if (info != null) deliver(game, info);
      } catch (Exception e) {
        error = e.getMessage();
      }
      String result = error;
      main.post(() -> finished.accept(result));
      }
    });
  }

  private void deliver(Library.Game game, Info info) {
    synchronized (memory) { memory.put(Library.favouriteKey(game), info); }
    Listener current = listener;
    if (current != null) main.post(() -> current.onGame(game, info));
  }
  private static final String FIELDS = "players,publishers,genres,overview";
  private Info fetch(Library.Game game, Integer chosenId) throws Exception {
    if (chosenId == null && Ports.isPort(game) && Ports.of(game).gamesDbId == 0) return read(game);
    api.acquire();
    try {
    JSONObject selected;
    Integer knownId = chosenId == null && Ports.isPort(game)
        ? Integer.valueOf(Ports.of(game).gamesDbId) : chosenId;
    if (knownId != null) {
      Map<String, String> params = new HashMap<>();
      params.put("id", String.valueOf(knownId));
      params.put("fields", FIELDS);
      JSONArray found = games(request("v1/Games/ByGameID", params));
      selected = found.length() > 0 ? found.optJSONObject(0) : null;
    } else {
      selected = byHash(game);
      if (selected == null) selected = best(searchRequest(game, query(game)), game);
    }
    if (selected == null) {
      Info missing = new Info(game.title, "", "", "", "", "", "", null, null, null, true);
      save(game, missing, 0, false, null, null, null);
      return missing;
    }
    int id = selected.optInt("id");
    String[] art = images(id);
    int players = selected.optInt("players", 0);
    Info info = new Info(selected.optString("game_title", game.title),
        selected.optString("overview", ""), selected.optString("release_date", ""),
        names("Developers", selected.optJSONArray("developers")),
        names("Publishers", selected.optJSONArray("publishers")),
        names("Genres", selected.optJSONArray("genres")),
        players > 0 ? String.valueOf(players) : "", null, null, null, false);
    return save(game, info, id, chosenId != null, art[0], art[1], art[2]);
    } finally { api.release(); }
  }
  /** A ROM hash names the exact release; big disc images are left to the title search. */
  private JSONObject byHash(Library.Game game) {
    if (Library.isApp(game)) return null;
    try {
      long size = -1;
      try (android.os.ParcelFileDescriptor fd =
               library.context.getContentResolver().openFileDescriptor(game.uri, "r")) {
        if (fd != null) size = fd.getStatSize();
      }
      if (size <= 0 || size > 64L << 20) return null;
      Map<String, String> params = new HashMap<>();
      params.put("hash", NetGame.md5(library.context, game.uri));
      params.put("filter[type]", "md5");
      int system = systemId(game.system.folder);
      if (system > 0) params.put("filter[platform]", String.valueOf(system));
      params.put("fields", FIELDS);
      JSONArray found = games(request("v1/Games/ByGameHash", params));
      return found.length() > 0 ? found.optJSONObject(0) : null;
    } catch (Exception e) {
      return null;
    }
  }
  private JSONArray searchRequest(Library.Game game, String text) throws Exception {
    Map<String, String> params = new HashMap<>();
    params.put("name", text);
    params.put("fields", FIELDS);
    int system = systemId(game.system.folder);
    if (system > 0) params.put("filter[platform]", String.valueOf(system));
    return games(request("v1.1/Games/ByGameName", params));
  }
  private static JSONArray games(JSONObject root) {
    JSONObject data = root.optJSONObject("data");
    JSONArray games = data == null ? null : data.optJSONArray("games");
    return games == null ? new JSONArray() : games;
  }
  /** Front box art, clear logo and fan art (or a banner) for one game id. */
  private String[] images(int id) throws Exception {
    String[] result = {"", "", ""};
    Map<String, String> params = new HashMap<>();
    params.put("games_id", String.valueOf(id));
    params.put("filter[type]", "boxart,clearlogo,fanart,banner");
    JSONObject data = request("v1/Games/Images", params).optJSONObject("data");
    if (data == null) return result;
    JSONObject base = data.optJSONObject("base_url");
    String prefix = base == null ? "" : base.optString("large", base.optString("original", ""));
    JSONObject all = data.optJSONObject("images");
    JSONArray list = all == null ? null : all.optJSONArray(String.valueOf(id));
    if (list == null || !prefix.startsWith("https://")) return result;
    String banner = "";
    for (int i = 0; i < list.length(); i++) {
      JSONObject image = list.optJSONObject(i);
      if (image == null) continue;
      String type = image.optString("type", ""), file = image.optString("filename", "");
      if (file.isEmpty()) continue;
      if (type.equals("boxart") && "front".equals(image.optString("side")) && result[0].isEmpty())
        result[0] = prefix + file;
      else if (type.equals("clearlogo") && result[1].isEmpty()) result[1] = prefix + file;
      else if (type.equals("fanart") && result[2].isEmpty()) result[2] = prefix + file;
      else if (type.equals("banner") && banner.isEmpty()) banner = prefix + file;
    }
    if (result[2].isEmpty()) result[2] = banner;
    return result;
  }
  private String names(String table, JSONArray ids) {
    if (ids == null || ids.length() == 0) return "";
    Map<Integer, String> names;
    synchronized (tables) { names = tables.get(table); }
    if (names == null) {
      names = new HashMap<>();
      try {
        JSONObject data = request("v1/" + table, new HashMap<>()).optJSONObject("data");
        JSONObject entries = data == null ? null : data.optJSONObject(table.toLowerCase(Locale.ROOT));
        if (entries != null) {
          java.util.Iterator<String> keys = entries.keys();
          while (keys.hasNext()) {
            JSONObject entry = entries.optJSONObject(keys.next());
            if (entry != null) names.put(entry.optInt("id"), entry.optString("name", ""));
          }
        }
      } catch (Exception e) {
        return "";
      }
      synchronized (tables) { tables.put(table, names); }
    }
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < ids.length(); i++) {
      String name = names.get(ids.optInt(i));
      if (name == null || name.isEmpty()) continue;
      if (out.length() > 0) out.append(", ");
      out.append(name);
    }
    return out.toString();
  }
  private JSONObject request(String endpoint, Map<String, String> params) throws Exception {
    if (!configured()) throw new Exception("TheGamesDB API key is missing");
    StringBuilder url = new StringBuilder(BASE).append(endpoint).append("?apikey=")
        .append(URLEncoder.encode(library.local.getString("tgdbApiKey", ""), "UTF-8"));
    for (Map.Entry<String, String> entry : params.entrySet()) append(url, entry.getKey(), entry.getValue());
    HttpURLConnection connection = (HttpURLConnection) new URL(url.toString()).openConnection();
    connection.setConnectTimeout(12000);
    connection.setReadTimeout(20000);
    connection.setInstanceFollowRedirects(false);
    connection.setRequestProperty("User-Agent", Version.userAgent(library.context));
    try {
      int status = connection.getResponseCode();
      if (status == 403) throw new Exception("TheGamesDB: invalid API key or monthly limit reached");
      if (status != 200) throw new Exception("TheGamesDB HTTP " + status);
      // The developer and publisher tables are big; everything else is small.
      byte[] body;
      try {
        body = readLimited(connection.getInputStream(), 16 * 1024 * 1024);
      } catch (Exception e) {
        android.util.Log.w("EmuGo-gamesdb", endpoint + " " + params, e); // without the key
        throw e;
      }
      return new JSONObject(new String(body, StandardCharsets.UTF_8));
    } finally {
      connection.disconnect();
    }
  }
  private static void append(StringBuilder url, String key, String value) throws Exception {
    url.append('&').append(URLEncoder.encode(key, "UTF-8")).append('=')
        .append(URLEncoder.encode(value, "UTF-8"));
  }
  private static byte[] readLimited(InputStream input, int limit) throws Exception {
    try (InputStream in = input; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      byte[] buffer = new byte[16384];
      int count;
      while ((count = in.read(buffer)) != -1) {
        if (out.size() + count > limit) throw new Exception("TheGamesDB response is too large");
        out.write(buffer, 0, count);
      }
      return out.toByteArray();
    }
  }
  private static String query(Library.Game game) {
    return Library.searchName(game).replaceAll("\\s*[\\[(][^\\])]*[\\])]", "")
        .replace('_', ' ').trim();
  }
  private static JSONObject best(JSONArray found, Library.Game game) {
    String wanted = Library.matchKey(query(game));
    JSONObject best = null;
    float bestScore = 0;
    for (int i = 0; i < found.length(); i++) {
      JSONObject item = found.optJSONObject(i);
      if (item == null) continue;
      String title = Library.matchKey(item.optString("game_title", ""));
      float score = title.equals(wanted) ? 1f
          : title.contains(wanted) || wanted.contains(title) ? .8f : 0f;
      if (score > bestScore) { bestScore = score; best = item; }
    }
    return bestScore >= .8f ? best : null;
  }
  private synchronized Uri folder() {
    if (directory != null && library.root != null && library.root.equals(directoryRoot))
      return directory;
    directoryRoot = library.root;
    directory = library.ensureFolder("metadata");
    files.clear();
    if (directory != null)
      for (Library.Item item : library.children(directory)) files.put(item.name, item.uri);
    return directory;
  }
  private static String fileStem(Library.Game game) {
    try {
      byte[] bytes = MessageDigest.getInstance("SHA-1")
          .digest(Library.favouriteKey(game).getBytes(StandardCharsets.UTF_8));
      StringBuilder result = new StringBuilder();
      for (byte b : bytes) result.append(String.format(Locale.ROOT, "%02x", b & 255));
      return result.toString();
    } catch (Exception e) { return Integer.toHexString(Library.favouriteKey(game).hashCode()); }
  }
  private synchronized Uri file(String name) {
    if (folder() == null) return null;
    return files.get(name);
  }
  private synchronized Uri create(String name, String mime) throws Exception {
    Uri parent = folder();
    if (parent == null) throw new Exception("ROM folder is unavailable");
    Uri found = files.get(name);
    if (found != null) return found;
    Uri created = DocumentsContract.createDocument(library.context.getContentResolver(),
        parent, mime, name);
    if (created == null) throw new Exception("Cannot write metadata cache");
    files.put(name, created);
    return created;
  }
  /** For a port without an entry, such as the demo. */
  private Info nothing(Library.Game game) {
    Info info = new Info(game.title, "", "", "", "", "", "", null, null, null, true);
    synchronized (memory) { memory.put(Library.favouriteKey(game), info); }
    return info;
  }
  private Info read(Library.Game game) {
    try {
      Uri lending = file(fileStem(game) + "-lending.json");
      Uri uri = file(fileStem(game) + ".json");
      if (uri == null) uri = lending;
      if (uri == null)
        return Ports.isPort(game) && Ports.of(game).gamesDbId == 0 ? nothing(game) : null;
      JSONObject json = new JSONObject(new String(readLimited(
          library.context.getContentResolver().openInputStream(uri), 1024 * 1024),
          StandardCharsets.UTF_8));
      if (json.optBoolean("missing") && lending != null && !lending.equals(uri))
        json = new JSONObject(new String(readLimited(
            library.context.getContentResolver().openInputStream(lending), 1024 * 1024),
            StandardCharsets.UTF_8));
      // Found by name before the port had its entry; what the player picked stays.
      if (Ports.isPort(game) && !json.optBoolean("chosen")
          && json.optInt("id") != Ports.of(game).gamesDbId)
        return Ports.of(game).gamesDbId == 0 ? nothing(game) : null;
      Uri cover = file(json.optString("cover", ""));
      Uri logo = file(json.optString("logo", ""));
      Uri banner = file(json.optString("banner", ""));
      Info info = new Info(json.optString("title", game.title), json.optString("description", ""),
          json.optString("date", ""), json.optString("developer", ""),
          json.optString("publisher", ""), json.optString("genre", ""),
          json.optString("players", ""), cover, logo, banner, json.optBoolean("missing"));
      synchronized (memory) { memory.put(Library.favouriteKey(game), info); }
      return info;
    } catch (Exception e) { return null; }
  }
  /**
   * The web address of the game's cover, or "". Covers saved before the address was kept with them
   * are looked up once. Blocks, so not for the main thread.
   */
  String coverLink(Library.Game game) {
    try {
      Uri uri = file(fileStem(game) + ".json");
      if (uri == null) return "";
      JSONObject json = new JSONObject(new String(readLimited(
          library.context.getContentResolver().openInputStream(uri), 1024 * 1024),
          StandardCharsets.UTF_8));
      if (json.has("coverUrl")) return json.optString("coverUrl", "");
      int id = json.optInt("id");
      if (id <= 0 || json.optBoolean("missing") || !configured() || !online()) return "";
      String link = images(id)[0];
      json.put("coverUrl", link);
      try (OutputStream out = library.context.getContentResolver().openOutputStream(uri, "wt")) {
        out.write(json.toString(2).getBytes(StandardCharsets.UTF_8));
      }
      return link;
    } catch (Exception e) {
      return "";
    }
  }
  private Info save(Library.Game game, Info info, int id, boolean chosen, String coverUrl,
      String logoUrl, String bannerUrl)
      throws Exception {
    String coverName = fileStem(game) + ".jpg";
    String logoName = fileStem(game) + "-logo.png";
    String bannerName = fileStem(game) + "-banner.jpg";
    Uri cover = downloadImage(coverName, "image/jpeg", coverUrl);
    Uri logo = downloadImage(logoName, "image/png", logoUrl);
    Uri banner = downloadImage(bannerName, "image/jpeg", bannerUrl);
    JSONObject json = new JSONObject();
    json.put("source", "TheGamesDB");
    json.put("id", id);
    if (chosen) json.put("chosen", true);
    json.put("title", info.title);
    json.put("description", info.description);
    json.put("date", info.date);
    json.put("developer", info.developer);
    json.put("publisher", info.publisher);
    json.put("genre", info.genre);
    json.put("players", info.players);
    json.put("missing", info.missing);
    if (cover != null) json.put("cover", coverName);
    if (coverUrl != null) json.put("coverUrl", coverUrl);
    if (logo != null) json.put("logo", logoName);
    if (banner != null) json.put("banner", bannerName);
    Uri uri = create(fileStem(game) + ".json", "application/json");
    try (OutputStream out = library.context.getContentResolver().openOutputStream(uri, "wt")) {
      out.write(json.toString(2).getBytes(StandardCharsets.UTF_8));
    }
    Info result = new Info(info.title, info.description, info.date, info.developer,
        info.publisher, info.genre, info.players, cover, logo, banner, info.missing);
    synchronized (memory) { memory.put(Library.favouriteKey(game), result); }
    return result;
  }
  private Uri downloadImage(String name, String mime, String url) throws Exception {
    Uri current = file(name);
    if (url == null || !url.startsWith("https://")) return current;
    HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
    connection.setConnectTimeout(12000);
    connection.setReadTimeout(20000);
    try {
      if (connection.getResponseCode() != 200) return null;
      byte[] image = readLimited(connection.getInputStream(), 4 * 1024 * 1024);
      Uri created = current != null ? current : create(name, mime);
      try (OutputStream out = library.context.getContentResolver().openOutputStream(created, "wt")) {
        out.write(image);
      }
      ImageCache.invalidate(created);
      return created;
    } finally { connection.disconnect(); }
  }
  private boolean wifi() {
    ConnectivityManager manager = (ConnectivityManager)
        library.context.getSystemService(Context.CONNECTIVITY_SERVICE);
    NetworkCapabilities capabilities = manager == null ? null
        : manager.getNetworkCapabilities(manager.getActiveNetwork());
    return capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
  }
  private boolean online() {
    ConnectivityManager manager = (ConnectivityManager)
        library.context.getSystemService(Context.CONNECTIVITY_SERVICE);
    NetworkCapabilities capabilities = manager == null ? null
        : manager.getNetworkCapabilities(manager.getActiveNetwork());
    return capabilities != null
        && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
  }
  /** TheGamesDB platform ids. */
  private static int systemId(String folder) {
    switch (folder) {
      case "android": return 4916;
      case "gb": return 4; case "gbc": return 41; case "gba": return 5;
      case "nes": return 7; case "snes": return 6; case "n64": return 3;
      case "nds": return 8; case "virtualboy": return 4918; case "pokemini": return 4957;
      case "gameandwatch": return 4950; case "genesis": return 18;
      case "mastersystem": return 35; case "gamegear": return 20;
      case "sg-1000": return 4949; case "segacd": return 21; case "sega32x": return 33;
      case "saturn": return 17; case "dreamcast": return 16;
      case "pcengine": return 34; case "pcenginecd": return 4955;
      case "ngp": return 4922; case "ngpc": return 4923;
      case "wonderswan": return 4925; case "wonderswancolor": return 4926;
      case "atari2600": return 22; case "atari7800": return 27; case "atarilynx": return 4924;
      case "colecovision": return 31; case "msx": return 4929;
      case "arcade": case "fbneo": case "cps1": case "cps2": case "cps3": return 23;
      case "neogeo": return 24; case "dos": case "ports": return 1;
      case "psx": return 10; case "psp": return 13; case "ps2": return 11;
      case "ps3": return 12; case "psvita": return 39;
      case "gc": return 2; case "wii": return 9; case "wiiu": return 38;
      case "3ds": return 4912; case "switch": return 4971;
      case "xbox": return 14; case "xbox360": return 15;
      default: return 0;
    }
  }
}
