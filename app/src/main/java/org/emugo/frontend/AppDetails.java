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
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONObject;

/**
 * Details of Android apps from their store pages: F-Droid for apps from F-Droid and its clients,
 * Google Play for everything else, each trying the other when it does not know the app. Neither
 * needs a key. Results and pictures are cached in ROMs/emugo/metadata beside the game details.
 */
final class AppDetails {
  static final class Info {
    final String source, title, summary, description, developer, genre;
    final Uri icon, banner;
    final boolean missing;
    /** The icon's address in the store; null in details cached before it was kept. */
    final String iconUrl;

    Info(String source, String title, String summary, String description, String developer,
        String genre, Uri icon, Uri banner, boolean missing, String iconUrl) {
      this.source = source;
      this.title = title;
      this.summary = summary;
      this.description = description;
      this.developer = developer;
      this.genre = genre;
      this.icon = icon;
      this.banner = banner;
      this.missing = missing;
      this.iconUrl = iconUrl;
    }
  }

  interface Listener {
    void onApp(String pkg, Info info);
  }

  /** Synced setting: fetching sends package names to F-Droid and Google Play. */
  static final String SETTING = "appDetails";
  private static final Set<String> FDROID = Set.of("org.fdroid.fdroid",
      "org.fdroid.fdroid.privileged", "org.fdroid.basic", "com.looker.droidify",
      "com.looker.droidify.debug", "com.machiav3lli.fdroid", "neo.store");
  private final Library library;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final ExecutorService work = Executors.newSingleThreadExecutor();
  private final Map<String, Info> memory = new HashMap<>();
  private final Set<String> loading = ConcurrentHashMap.newKeySet();
  private final Map<String, Uri> files = new HashMap<>();
  private Uri folder, folderRoot;
  private volatile String highlighted;
  private Listener listener;

  AppDetails(Library library) {
    this.library = library;
  }

  void setListener(Listener value) {
    listener = value;
  }

  boolean enabled() {
    return library.get(SETTING, true);
  }

  void close() {
    work.shutdownNow();
  }

  Info remembered(String pkg) {
    synchronized (memory) {
      return memory.get(pkg);
    }
  }

  /** Shows the cached details, or fetches them while the app stays highlighted. */
  void load(String pkg, String installer) {
    if (!enabled() || remembered(pkg) != null) return;
    highlighted = pkg;
    if (!loading.add(pkg)) return;
    work.execute(() -> {
      try {
        Info info = read(pkg);
        if (info == null && pkg.equals(highlighted) && online())
          try (BackgroundWork.Scope ignored = BackgroundWork.begin()) {
            info = fetch(pkg, installer);
          }
        if (info != null) deliver(pkg, info);
      } catch (Exception ignored) {
      } finally {
        loading.remove(pkg);
      }
    });
  }

  /** Fetches again, for "Refresh details" in the app's menu. */
  void refresh(String pkg, String installer, Consumer<String> done) {
    work.execute(() -> {
      String error = null;
      try (BackgroundWork.Scope ignored = BackgroundWork.begin()) {
        deliver(pkg, fetch(pkg, installer));
      } catch (Exception e) {
        error = e.getMessage() == null ? e.toString() : e.getMessage();
      }
      String result = error;
      main.post(() -> done.accept(result));
    });
  }

  /**
   * The web address of the app's store icon, for Discord, which cannot show local pictures. Only
   * calls back when there is one.
   */
  void iconUrl(String pkg, String installer, Consumer<String> done) {
    if (!enabled()) return;
    work.execute(() -> {
      try {
        Info info = remembered(pkg);
        if (info == null) info = read(pkg);
        if ((info == null || info.iconUrl == null) && online()) {
          info = fetch(pkg, installer);
          deliver(pkg, info);
        }
        String url = info == null ? null : info.iconUrl;
        if (url != null && url.startsWith("https://")) main.post(() -> done.accept(url));
      } catch (Exception ignored) {
      }
    });
  }

  private void deliver(String pkg, Info info) {
    synchronized (memory) {
      memory.put(pkg, info);
    }
    Listener current = listener;
    if (current != null) main.post(() -> current.onApp(pkg, info));
  }

  // ---- Fetching ----
  private Info fetch(String pkg, String installer) throws Exception {
    boolean fdroidFirst = installer != null && FDROID.contains(installer);
    Info info = fdroidFirst ? fdroid(pkg) : play(pkg);
    if (info == null) info = fdroidFirst ? play(pkg) : fdroid(pkg);
    if (info == null) info = new Info("", "", "", "", "", "", null, null, true, "");
    return save(pkg, info);
  }

  /** German when EmuGo! is in German, English otherwise. */
  private String language() {
    String chosen = library.get("language", "System");
    if (chosen.equals("Deutsch")) return "de";
    if (chosen.equals("English")) return "en";
    return Locale.getDefault().getLanguage().equals("de") ? "de" : "en";
  }

  private Info play(String pkg) throws Exception {
    String html = page("https://play.google.com/store/apps/details?id=" + pkg + "&hl="
        + language());
    if (html == null) return null;
    String title = "", summary = "", developer = "", icon = "";
    Matcher ld = Pattern.compile(
        "<script type=\"application/ld\\+json\"[^>]*>(\\{.*?\\})</script>", Pattern.DOTALL)
        .matcher(html);
    while (ld.find()) {
      try {
        JSONObject json = new JSONObject(ld.group(1));
        if (!"SoftwareApplication".equals(json.optString("@type"))) continue;
        title = json.optString("name", "");
        summary = json.optString("description", "");
        icon = json.optString("image", "");
        JSONObject author = json.optJSONObject("author");
        if (author != null) developer = author.optString("name", "");
      } catch (Exception ignored) {
      }
    }
    if (title.isEmpty()) return null;
    String description = text(first(html,
        "data-g-id=\"description\"[^>]*>(.*?)</div>"));
    String genre = text(first(html, "itemprop=\"genre\"[^>]*>(?:<[^>]+>)*([^<]+)"));
    // The first screenshot is the wide picture behind the list.
    String banner = first(html, "<img src=\"(https://play-lh\\.googleusercontent\\.com/[^\"=]+)"
        + "=[^\"]*\"[^>]*alt=\"Screenshot");
    if (icon.contains("=")) icon = icon.substring(0, icon.indexOf('='));
    return new Info("Google Play", title, summary, description.isEmpty() ? summary : description,
        developer, genre, image(icon.isEmpty() ? null : icon + "=s512"),
        image(banner.isEmpty() ? null : banner + "=w1280"), false,
        icon.isEmpty() ? "" : icon + "=s512");
  }

  private Info fdroid(String pkg) throws Exception {
    String html = page("https://f-droid.org/" + language() + "/packages/" + pkg + "/");
    if (html == null) return null;
    String title = text(first(html, "<h3 class=\"package-name\">(.*?)</h3>"));
    if (title.isEmpty()) return null;
    String summary = text(first(html, "<div class=\"package-summary\">(.*?)</div>"));
    String description = text(first(html, "<div class=\"package-description\"[^>]*>(.*?)</div>"));
    String icon = first(html, "<img class=\"package-icon\" src=\"([^\"]+)\"");
    // The repository's placeholder is no picture of the app.
    if (icon.contains("ic_repo_app_default")) icon = "";
    if (icon.startsWith("/")) icon = "https://f-droid.org" + icon;
    String screenshot = first(html, "<img[^>]*class=\"[^\"]*screenshot[^\"]*\"[^>]*src=\"([^\"]+)\"");
    if (screenshot.startsWith("/")) screenshot = "https://f-droid.org" + screenshot;
    return new Info("F-Droid", title, summary, description.isEmpty() ? summary : description, "",
        "", image(icon), image(screenshot), false, icon);
  }

  private static String first(String html, String pattern) {
    Matcher m = Pattern.compile(pattern, Pattern.DOTALL).matcher(html);
    return m.find() ? m.group(1) : "";
  }

  /** Markup to plain text: line breaks kept, tags dropped, entities decoded. */
  private static String text(String html) {
    if (html == null || html.isEmpty()) return "";
    String marked = html.replaceAll("(?i)<br\\s*/?>", "\n").replaceAll("(?i)</p>", "\n\n");
    String plain = android.text.Html.fromHtml(marked.replace("\n", "<br>"),
        android.text.Html.FROM_HTML_MODE_LEGACY).toString();
    return plain.replaceAll("\n{3,}", "\n\n").trim();
  }

  /** The page's text, or null when the store does not know the app. */
  private String page(String url) throws Exception {
    HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
    connection.setConnectTimeout(12000);
    connection.setReadTimeout(20000);
    connection.setRequestProperty("User-Agent",
        "Mozilla/5.0 (Linux; Android " + android.os.Build.VERSION.RELEASE + ") EmuGo");
    try {
      int status = connection.getResponseCode();
      if (status == 404) return null;
      if (status != 200) throw new Exception("HTTP " + status);
      return new String(readLimited(connection.getInputStream(), 8 * 1024 * 1024),
          StandardCharsets.UTF_8);
    } finally {
      connection.disconnect();
    }
  }

  /** A picture to download into the cache: its address until it is saved. */
  private static String pending(String url) {
    return url == null || !url.startsWith("https://") ? null : url;
  }

  private static Uri image(String url) {
    String value = pending(url);
    return value == null ? null : Uri.parse(value);
  }

  // ---- Cache ----
  private static String stem(String pkg) {
    return "app-" + pkg.replaceAll("[^a-zA-Z0-9._-]", "_");
  }

  private synchronized Uri folder() {
    if (folder != null && library.root != null && library.root.equals(folderRoot)) return folder;
    folderRoot = library.root;
    folder = library.root == null ? null : library.ensureFolder("metadata");
    files.clear();
    if (folder != null)
      for (Library.Item item : library.children(folder)) files.put(item.name, item.uri);
    return folder;
  }

  private synchronized Uri file(String name) {
    return folder() == null ? null : files.get(name);
  }

  private synchronized Uri create(String name, String mime) throws Exception {
    Uri parent = folder();
    if (parent == null) throw new Exception("ROM folder is unavailable");
    Uri found = files.get(name);
    if (found != null) return found;
    Uri created = DocumentsContract.createDocument(library.context.getContentResolver(), parent,
        mime, name);
    if (created == null) throw new Exception("Cannot write metadata cache");
    files.put(name, created);
    return created;
  }

  private Info read(String pkg) {
    try {
      Uri uri = file(stem(pkg) + ".json");
      if (uri == null) return null;
      JSONObject json;
      try (InputStream in = library.context.getContentResolver().openInputStream(uri)) {
        json = new JSONObject(new String(readLimited(in, 1024 * 1024), StandardCharsets.UTF_8));
      }
      return new Info(json.optString("source"), json.optString("title"),
          json.optString("summary"), json.optString("description"), json.optString("developer"),
          json.optString("genre"), file(json.optString("icon", "")),
          file(json.optString("banner", "")), json.optBoolean("missing"),
          json.has("iconUrl") ? json.optString("iconUrl") : null);
    } catch (Exception e) {
      return null;
    }
  }

  /** Downloads the pictures and writes the details; without a ROMs folder they stay in memory. */
  private Info save(String pkg, Info info) throws Exception {
    if (folder() == null) return new Info(info.source, info.title, info.summary,
        info.description, info.developer, info.genre, null, null, info.missing,
        info.iconUrl);
    String iconName = stem(pkg) + "-icon.png";
    String bannerName = stem(pkg) + "-banner.jpg";
    Uri icon = download(iconName, "image/png", info.icon);
    Uri banner = download(bannerName, "image/jpeg", info.banner);
    JSONObject json = new JSONObject();
    json.put("source", info.source);
    json.put("title", info.title);
    json.put("summary", info.summary);
    json.put("description", info.description);
    json.put("developer", info.developer);
    json.put("genre", info.genre);
    json.put("missing", info.missing);
    json.put("iconUrl", info.iconUrl);
    if (icon != null) json.put("icon", iconName);
    if (banner != null) json.put("banner", bannerName);
    Uri uri = create(stem(pkg) + ".json", "application/json");
    try (OutputStream out = library.context.getContentResolver().openOutputStream(uri, "wt")) {
      out.write(json.toString(2).getBytes(StandardCharsets.UTF_8));
    }
    return new Info(info.source, info.title, info.summary, info.description, info.developer,
        info.genre, icon, banner, info.missing, info.iconUrl);
  }

  private Uri download(String name, String mime, Uri remote) {
    if (remote == null) return null;
    try {
      HttpURLConnection connection =
          (HttpURLConnection) new URL(remote.toString()).openConnection();
      connection.setConnectTimeout(12000);
      connection.setReadTimeout(20000);
      try {
        if (connection.getResponseCode() != 200) return null;
        byte[] image = readLimited(connection.getInputStream(), 4 * 1024 * 1024);
        Uri target = create(name, mime);
        try (OutputStream out =
                 library.context.getContentResolver().openOutputStream(target, "wt")) {
          out.write(image);
        }
        ImageCache.invalidate(target);
        return target;
      } finally {
        connection.disconnect();
      }
    } catch (Exception e) {
      return null;
    }
  }

  private static byte[] readLimited(InputStream input, int limit) throws Exception {
    try (InputStream in = input; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      byte[] buffer = new byte[16384];
      int count;
      while ((count = in.read(buffer)) != -1) {
        if (out.size() + count > limit) throw new Exception("Response is too large");
        out.write(buffer, 0, count);
      }
      return out.toByteArray();
    }
  }

  private boolean online() {
    ConnectivityManager manager = (ConnectivityManager)
        library.context.getSystemService(Context.CONNECTIVITY_SERVICE);
    NetworkCapabilities capabilities = manager == null ? null
        : manager.getNetworkCapabilities(manager.getActiveNetwork());
    return capabilities != null
        && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
  }
}
