package org.emugo.frontend;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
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

/** iiDB artwork and available game metadata, cached alongside TheGamesDB results. */
final class IiDb {
  static final class Info {
    final String title, year, developer, publisher;
    final Uri cover, logo, banner;
    final boolean missing;
    Info(String title, String year, String developer, String publisher,
        Uri cover, Uri logo, Uri banner, boolean missing) {
      this.title = title;
      this.year = year;
      this.developer = developer;
      this.publisher = publisher;
      this.cover = cover;
      this.logo = logo;
      this.banner = banner;
      this.missing = missing;
    }
  }
  static final class Match {
    final int id;
    final String title;
    Match(int id, String title) { this.id = id; this.title = title; }
  }
  interface Listener {
    void onGame(Library.Game game, Info info);
    void onError(String error);
  }
  private final Library library;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private final ExecutorService interactive = Executors.newSingleThreadExecutor();
  private final Map<String, Info> memory = new HashMap<>();
  private final Set<String> loading = ConcurrentHashMap.newKeySet();
  private final Semaphore api = new Semaphore(1, true);
  private volatile String highlightedKey;
  private final Map<String, Uri> files = new HashMap<>();
  private Uri folder, root;
  private volatile boolean scanning, stopped;
  private boolean queuedRefresh, queuedManual;
  private Listener listener;

  IiDb(Library library) { this.library = library; }
  void setListener(Listener value) { listener = value; }
  boolean configured() { return !library.local.getString("iidbApiKey", "").isEmpty(); }
  void key(String value) { library.local.edit().putString("iidbApiKey", value.trim()).apply(); }
  void removeKey() { library.local.edit().remove("iidbApiKey").apply(); }
  void close() { stopped = true; worker.shutdownNow(); interactive.shutdownNow(); }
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
        if (current != null) main.post(() -> current.onError(e.getMessage()));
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
    worker.execute(() -> {
      try (BackgroundWork.Scope ignored = BackgroundWork.begin()) {
        for (Library.SystemInfo system : library.visibleSystems()) {
          for (Library.Game game : library.games(system)) {
            if (stopped || (!allowMobile && !wifi())) return;
            if (!force && read(game) != null) continue;
            try {
              deliver(game, fetch(game, null));
            } catch (Exception e) {
              Listener current = listener;
              if (current != null) main.post(() -> current.onError(e.getMessage()));
              return;
            }
            try { Thread.sleep(1100); } catch (InterruptedException e) { return; }
          }
        }
      } finally {
        boolean nextRefresh, nextManual;
        synchronized (this) {
          scanning = false;
          nextRefresh = queuedRefresh;
          nextManual = queuedManual;
          queuedRefresh = queuedManual = false;
        }
        if (nextRefresh || nextManual) scan(nextRefresh, nextManual);
      }
    });
  }
  void search(String query, Consumer<List<Match>> done, Consumer<String> failed) {
    interactive.execute(() -> {
      try (BackgroundWork.Scope ignored = BackgroundWork.begin()) {
      try {
        JSONObject result = get("search/parents?q=" + encode(query) + "&limit=20");
        JSONArray items = result.optJSONArray("results");
        List<Match> matches = new ArrayList<>();
        if (items != null) for (int i = 0; i < items.length(); i++) {
          JSONObject item = items.optJSONObject(i);
          if (item != null && item.optInt("parent_id") > 0)
            matches.add(new Match(item.optInt("parent_id"), item.optString("name")));
        }
        main.post(() -> done.accept(matches));
      } catch (Exception e) { main.post(() -> failed.accept(e.getMessage())); }
      }
    });
  }
  void choose(Library.Game game, int parentId, Consumer<String> finished) {
    interactive.execute(() -> {
      try (BackgroundWork.Scope ignored = BackgroundWork.begin()) {
      String error = null;
      try { deliver(game, fetch(game, parentId)); }
      catch (Exception e) { error = e.getMessage(); }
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
  private Info fetch(Library.Game game, Integer parentId) throws Exception {
    api.acquire();
    try {
    String region = gameRegion(game);
    String path = "resolve?artwork=recommended&slots=boxart,logo,background"
        + "&candidates_per_slot=6&include=parent_metadata,game";
    path += "&preferred_region=" + encode(regionName(region));
    if (parentId != null) path += "&parent_id=" + parentId;
    else path += "&title=" + encode(searchTitle(game));
    JSONObject result = get(path);
    JSONObject match = result.optJSONObject("match");
    JSONObject parent = match == null ? null : match.optJSONObject("parent");
    if (match == null || !"matched".equals(match.optString("status")) || parent == null) {
      Info missing = new Info(game.title, "", "", "", null, null, null, true);
      save(game, missing, null, null, null);
      return missing;
    }
    JSONObject artwork = result.optJSONObject("artwork");
    int id = parent.optInt("id");
    String coverUrl = id > 0 ? mostLiked(id, "boxart", region) : artworkUrl(artwork, "boxart");
    String logoUrl = id > 0 ? mostLiked(id, "logo", region) : artworkUrl(artwork, "logo");
    String bannerUrl = id > 0 ? mostLiked(id, "banner", region) : artworkUrl(artwork, "background");
    if (bannerUrl == null && id > 0) bannerUrl = mostLiked(id, "hero", region);
    Info info = new Info(parent.optString("name", game.title),
        parent.optInt("year") > 0 ? String.valueOf(parent.optInt("year")) : "",
        name(parent, "developer"), name(parent, "publisher"),
        null, null, null, false);
    return save(game, info, coverUrl, logoUrl, bannerUrl);
    } finally { api.release(); }
  }
  private static String artworkUrl(JSONObject artwork, String slot) {
    JSONArray options = artwork == null ? null : artwork.optJSONArray(slot);
    if (options == null) return null;
    JSONObject best = null;
    int likes = -1;
    for (int i = 0; i < options.length(); i++) {
      JSONObject choice = options.optJSONObject(i);
      if (choice == null || !choice.optString("url", "").startsWith("https://")) continue;
      int count = choice.optInt("like_count", 0);
      if (count > likes) { likes = count; best = choice; }
    }
    return best == null ? null : best.optString("url");
  }
  private String mostLiked(int parentId, String type, String region) throws Exception {
    JSONObject best = null;
    String cursor = null;
    String preferred = regionName(region);
    for (int page = 0; page < 100; page++) {
      String path = "assets/parents/" + parentId + "/gallery?asset_type=" + type
          + "&limit=24&preferred_region=" + encode(preferred)
          + (cursor == null ? "" : "&cursor=" + encode(cursor));
      JSONObject gallery = get(path);
      JSONArray items = gallery.optJSONArray("items");
      for (int i = 0; items != null && i < items.length(); i++) {
        JSONObject item = items.optJSONObject(i);
        if (item == null || !item.optString("url", "").startsWith("https://")) continue;
        if (best == null || item.optInt("like_count") > best.optInt("like_count")
            || (item.optInt("like_count") == best.optInt("like_count")
                && preferred.equalsIgnoreCase(item.optString("region"))
                && !preferred.equalsIgnoreCase(best.optString("region")))) best = item;
      }
      JSONObject paging = gallery.optJSONObject("page");
      if (paging == null || !paging.optBoolean("has_more")) break;
      String next = paging.optString("next_cursor", "");
      if (next.isEmpty() || next.equals(cursor)) break;
      cursor = next;
    }
    return best == null ? null : best.optString("url");
  }
  private String gameRegion(Library.Game game) {
    String name = game.saveStem.toLowerCase(Locale.ROOT);
    if (name.matches(".*[\\[(](japan|jp)[\\])].*")) return "jp";
    if (name.matches(".*[\\[(](germany|de)[\\])].*")) return "de";
    if (name.matches(".*[\\[(](france|fr)[\\])].*")) return "fr";
    if (name.matches(".*[\\[(](usa|us)[\\])].*")) return "us";
    if (name.matches(".*[\\[(](europe|eu)[\\])].*")) return "eu";
    return library.local.getString("scraperRegion", "wor");
  }
  private static String regionName(String code) {
    switch (code) {
      case "us": return "USA"; case "eu": return "Europe"; case "jp": return "Japan";
      case "fr": return "France"; case "de": return "Germany"; default: return "World";
    }
  }
  private JSONObject get(String path) throws Exception {
    String key = library.local.getString("iidbApiKey", "");
    if (key.isEmpty()) throw new Exception("iiDB API key is missing");
    HttpURLConnection connection = (HttpURLConnection)
        new URL("https://iidb-api.iisu.network/api/v1/" + path).openConnection();
    connection.setConnectTimeout(12000);
    connection.setReadTimeout(20000);
    connection.setInstanceFollowRedirects(false);
    connection.setRequestProperty("X-API-Key", key);
    connection.setRequestProperty("User-Agent", Version.userAgent(library.context));
    try {
      int status = connection.getResponseCode();
      if (status != 200) throw new Exception("iiDB HTTP " + status);
      return new JSONObject(new String(readLimited(connection.getInputStream(), 16 * 1024 * 1024),
          StandardCharsets.UTF_8));
    } finally { connection.disconnect(); }
  }
  private static String encode(String value) throws Exception {
    return URLEncoder.encode(value, "UTF-8");
  }
  private static byte[] readLimited(InputStream input, int max) throws Exception {
    try (InputStream in = input; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      byte[] buffer = new byte[16384];
      int read;
      while ((read = in.read(buffer)) != -1) {
        if (out.size() + read > max) throw new Exception("iiDB response is too large");
        out.write(buffer, 0, read);
      }
      return out.toByteArray();
    }
  }
  private synchronized Uri directory() {
    if (folder != null && library.root != null && library.root.equals(root)) return folder;
    root = library.root;
    folder = library.ensureFolder("metadata");
    files.clear();
    if (folder != null)
      for (Library.Item item : library.children(folder)) files.put(item.name, item.uri);
    return folder;
  }
  private synchronized Uri file(String name) {
    return directory() == null ? null : files.get(name);
  }
  private synchronized Uri create(String name, String mime) throws Exception {
    Uri parent = directory();
    if (parent == null) throw new Exception("ROM folder is unavailable");
    Uri found = files.get(name);
    if (found != null) return found;
    Uri created = DocumentsContract.createDocument(library.context.getContentResolver(),
        parent, mime, name);
    if (created == null) throw new Exception("Cannot write iiDB cache");
    files.put(name, created);
    return created;
  }
  private static String stem(Library.Game game) {
    try {
      byte[] hash = MessageDigest.getInstance("SHA-1")
          .digest(Library.favouriteKey(game).getBytes(StandardCharsets.UTF_8));
      StringBuilder out = new StringBuilder();
      for (byte b : hash) out.append(String.format(Locale.ROOT, "%02x", b & 255));
      return out.toString() + "-iidb";
    } catch (Exception e) { return Integer.toHexString(Library.favouriteKey(game).hashCode()) + "-iidb"; }
  }
  private Info read(Library.Game game) {
    try {
      Uri uri = file(stem(game) + ".json");
      if (uri == null) return null;
      JSONObject json = new JSONObject(new String(readLimited(
          library.context.getContentResolver().openInputStream(uri), 1024 * 1024),
          StandardCharsets.UTF_8));
      Info info = new Info(json.optString("title", game.title), json.optString("year", ""),
          name(json, "developer"), name(json, "publisher"),
          file(json.optString("cover", "")), file(json.optString("logo", "")),
          file(json.optString("banner", "")), json.optBoolean("missing"));
      synchronized (memory) { memory.put(Library.favouriteKey(game), info); }
      return info;
    } catch (Exception e) { return null; }
  }
  /**
   * The web address of the game's cover, or "" if there is none. It is looked up if it was not
   * saved, as in entries of older versions. Not for the main thread.
   */
  String coverLink(Library.Game game) {
    try {
      Uri uri = file(stem(game) + ".json");
      JSONObject json = uri == null ? null : new JSONObject(new String(readLimited(
          library.context.getContentResolver().openInputStream(uri), 1024 * 1024),
          StandardCharsets.UTF_8));
      if (json != null && json.has("coverUrl")) return json.optString("coverUrl", "");
      if (json != null && json.optBoolean("missing") || !configured() || !online()) return "";
      // The saved title is that of the entry, which may have been chosen by hand.
      String link = findCover(json == null ? searchTitle(game) : json.optString("title", game.title),
          gameRegion(game));
      if (json != null) {
        json.put("coverUrl", link);
        try (OutputStream out = library.context.getContentResolver().openOutputStream(uri, "wt")) {
          out.write(json.toString(2).getBytes(StandardCharsets.UTF_8));
        }
      }
      return link;
    } catch (Exception e) {
      return "";
    }
  }
  private String findCover(String title, String region) throws Exception {
    api.acquire();
    try {
      JSONObject match = get("resolve?artwork=recommended&slots=boxart&candidates_per_slot=1"
          + "&include=parent_metadata,game&preferred_region=" + encode(regionName(region))
          + "&title=" + encode(title)).optJSONObject("match");
      JSONObject parent = match == null ? null : match.optJSONObject("parent");
      if (parent == null || !"matched".equals(match.optString("status"))
          || parent.optInt("id") <= 0) return "";
      String link = mostLiked(parent.optInt("id"), "boxart", region);
      return link == null ? "" : link;
    } finally { api.release(); }
  }
  private static String searchTitle(Library.Game game) {
    return Library.searchName(game).replaceAll("\\s*[\\[(][^\\])]*[\\])]", "")
        .replace('_', ' ').trim();
  }
  private Info save(Library.Game game, Info info, String coverUrl, String logoUrl,
      String bannerUrl) throws Exception {
    String base = stem(game);
    Uri cover = downloadOptional(base + "-cover.jpg", "image/jpeg", coverUrl);
    Uri logo = downloadOptional(base + "-logo.png", "image/png", logoUrl);
    Uri banner = downloadOptional(base + "-banner.jpg", "image/jpeg", bannerUrl);
    JSONObject json = new JSONObject();
    json.put("source", "iiDB");
    json.put("title", info.title);
    json.put("year", info.year);
    json.put("developer", info.developer);
    json.put("publisher", info.publisher);
    json.put("missing", info.missing);
    if (cover != null) json.put("cover", base + "-cover.jpg");
    if (coverUrl != null) json.put("coverUrl", coverUrl);
    if (logo != null) json.put("logo", base + "-logo.png");
    if (banner != null) json.put("banner", base + "-banner.jpg");
    Uri uri = create(base + ".json", "application/json");
    try (OutputStream out = library.context.getContentResolver().openOutputStream(uri, "wt")) {
      out.write(json.toString(2).getBytes(StandardCharsets.UTF_8));
    }
    return new Info(info.title, info.year, info.developer, info.publisher,
        cover, logo, banner, info.missing);
  }
  private Uri download(String name, String mime, String source) throws Exception {
    Uri cached = file(name);
    if (source == null || !source.startsWith("https://")) return cached;
    HttpURLConnection connection = (HttpURLConnection) new URL(source).openConnection();
    connection.setConnectTimeout(12000);
    connection.setReadTimeout(20000);
    try {
      if (connection.getResponseCode() != 200) return null;
      File temp = File.createTempFile("iidb-art-", ".part", library.context.getCacheDir());
      try {
        long bytes = 0;
        try (InputStream in = connection.getInputStream();
             OutputStream out = new FileOutputStream(temp)) {
          byte[] buffer = new byte[65536];
          int count;
          while ((count = in.read(buffer)) != -1) {
            bytes += count;
            if (bytes > 64L * 1024 * 1024) throw new Exception("iiDB artwork exceeds 64 MB");
            out.write(buffer, 0, count);
          }
        }
        Uri created = cached != null ? cached : create(name, mime);
        try (InputStream in = new FileInputStream(temp);
             OutputStream out = library.context.getContentResolver().openOutputStream(created, "wt")) {
          byte[] buffer = new byte[65536];
          int count;
          while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
        }
        ImageCache.invalidate(created);
        return created;
      } finally { temp.delete(); }
    } finally { connection.disconnect(); }
  }
  private Uri downloadOptional(String name, String mime, String source) {
    try { return download(name, mime, source); }
    catch (Exception e) {
      android.util.Log.w("EmuGo-iiDB", "artwork unavailable: " + name, e);
      return file(name);
    }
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
  /** An unknown name is null at iiDB, which Android reads as the word "null". */
  private static String name(JSONObject json, String key) {
    String value = json.optString(key, "");
    return "null".equals(value) ? "" : value;
  }
}
