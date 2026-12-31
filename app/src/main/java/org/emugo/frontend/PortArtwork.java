package org.emugo.frontend;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/**
 * What an add-on says about its game itself, instead of the game databases: assets/emugo/info.json
 * in its APK. Its pictures win over theirs, its texts fill what they do not know. A picture is a
 * link, a file of the add-on, or "generated": then the add-on makes it from the player's own files
 * when the game starts, and puts it into emugo/metadata. See ports/README.md.
 */
final class PortArtwork {
  static final String COVER = "cover", LOGO = "logo", BANNER = "banner";
  private static final String TAG = "EmuGo-ports", GENERATED = "generated";
  private static final int MAX_IMAGE = 16 << 20;
  private static final long RETRY_MILLIS = 60_000;

  private static final class Own {
    long version, retryAt;
    JSONObject info;
    Uri cover, logo, banner;
  }

  private static final Map<String, Own> known = new ConcurrentHashMap<>();
  private static final Set<String> loading = ConcurrentHashMap.newKeySet();
  private static final ExecutorService work = Executors.newSingleThreadExecutor();
  private static final Handler main = new Handler(Looper.getMainLooper());

  private PortArtwork() {}

  /**
   * On the main thread: these details with those of the add-on. What is not loaded yet is left out,
   * and changed runs once it is there.
   */
  static TheGamesDb.Info apply(Context context, Library library, Library.Game game,
      TheGamesDb.Info found, Runnable changed) {
    Own own = own(context, library, Ports.of(game), changed);
    if (own == null || own.info == null) return found;
    JSONObject info = own.info;
    boolean none = found == null || found.missing;
    String description = localized(context, info.opt("description"));
    if (none && description.isEmpty() && own.cover == null && own.banner == null) return found;
    return new TheGamesDb.Info(info.optString("title", none ? game.title : found.title),
        none || found.description.isEmpty() ? description : found.description,
        text(none ? "" : found.date, info, "date"),
        text(none ? "" : found.developer, info, "developer"),
        text(none ? "" : found.publisher, info, "publisher"),
        text(none ? "" : found.genre, info, "genre"),
        text(none ? "" : found.players, info, "players"),
        own.cover != null || found == null ? own.cover : found.cover,
        own.logo != null || found == null ? own.logo : found.logo,
        own.banner != null || found == null ? own.banner : found.banner,
        none && description.isEmpty());
  }

  private static String text(String found, JSONObject info, String name) {
    return found.isEmpty() ? info.optString(name, "") : found;
  }

  /** A text, or one for each language. */
  private static String localized(Context context, Object text) {
    if (!(text instanceof JSONObject)) return text instanceof String ? (String) text : "";
    String language = context.getResources().getConfiguration().getLocales().get(0).getLanguage();
    JSONObject texts = (JSONObject) text;
    return texts.optString(language, texts.optString("en", ""));
  }

  /** The cover's link, for Discord, or null. */
  static String coverLink(Ports.Port port) {
    Own own = known.get(port.pkg);
    String link = own == null || own.info == null ? ""
        : own.info.optString("coverLink", own.info.optString(COVER, ""));
    return link.startsWith("https://") ? link : port.cover;
  }

  /** Back in the library: looks again for what was missing, as a game may have made it meanwhile. */
  static void retry() {
    for (Own own : known.values()) if (own.retryAt != 0) own.retryAt = 1;
  }

  /** Before a game that makes its pictures. */
  static void forget(Ports.Port port) {
    known.remove(port.pkg);
  }

  private static Own own(Context context, Library library, Ports.Port port, Runnable changed) {
    long version = Ports.installedVersion(context, port);
    if (version == 0) return null;
    Own own = known.get(port.pkg);
    boolean current = own != null && own.version == version;
    if ((!current || own.retryAt != 0 && System.currentTimeMillis() > own.retryAt)
        && loading.add(port.pkg)) {
      Context app = context.getApplicationContext();
      work.execute(() -> {
        try (BackgroundWork.Scope ignored = BackgroundWork.begin()) {
          known.put(port.pkg, load(app, library, port, version));
        } finally {
          loading.remove(port.pkg);
        }
        if (changed != null) main.post(changed);
      });
    }
    return current ? own : null;
  }

  private static Own load(Context context, Library library, Ports.Port port, long version) {
    Own own = new Own();
    own.version = version;
    try {
      own.info = info(context, port);
    } catch (Exception e) {
      Log.w(TAG, "Cannot read what " + port.pkg + " says about its game", e);
    }
    if (own.info == null) return own;
    own.cover = picture(context, library, port, own, COVER);
    own.logo = picture(context, library, port, own, LOGO);
    own.banner = picture(context, library, port, own, BANNER);
    return own;
  }

  /** Older add-ons have none. */
  private static JSONObject info(Context context, Ports.Port port) throws Exception {
    try (InputStream in =
             context.createPackageContext(port.pkg, 0).getAssets().open("emugo/info.json")) {
      return new JSONObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
    } catch (java.io.FileNotFoundException e) {
      return null;
    }
  }

  private static Uri picture(
      Context context, Library library, Ports.Port port, Own own, String name) {
    String value = own.info.optString(name, "");
    if (value.isEmpty()) return null;
    if (value.equals(GENERATED)) {
      Uri made = library.findChild(library.ensureFolder("metadata"), fileName(port, name));
      if (made == null) own.retryAt = System.currentTimeMillis() + RETRY_MILLIS;
      return made;
    }
    File folder = new File(context.getCacheDir(), "ports");
    try {
      boolean link = value.startsWith("https://");
      File file = new File(folder, hash(link ? value : port.pkg + " " + own.version + " " + value));
      if (!file.isFile()) {
        folder.mkdirs();
        File part = new File(folder, file.getName() + ".part");
        if (link) download(context, value, part);
        else copy(context.createPackageContext(port.pkg, 0).getAssets().open(value), part);
        if (!part.renameTo(file)) throw new IOException("Cannot write " + file);
      }
      return Uri.fromFile(file);
    } catch (Exception e) {
      Log.w(TAG, "No " + name + " for " + port.pkg, e);
      own.retryAt = System.currentTimeMillis() + RETRY_MILLIS;
      return null;
    }
  }

  private static void download(Context context, String url, File file) throws IOException {
    HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
    c.setConnectTimeout(10000);
    c.setReadTimeout(20000);
    c.setRequestProperty("User-Agent", Version.userAgent(context));
    try {
      if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
      copy(c.getInputStream(), file);
    } finally {
      c.disconnect();
    }
  }

  private static void copy(InputStream from, File file) throws IOException {
    try (InputStream in = from; OutputStream out = new FileOutputStream(file)) {
      byte[] buffer = new byte[1 << 16];
      int size = 0;
      for (int n; (n = in.read(buffer)) > 0;) {
        if ((size += n) > MAX_IMAGE) throw new IOException("Too large");
        out.write(buffer, 0, n);
      }
    }
  }

  private static String hash(String text) throws Exception {
    byte[] digest = MessageDigest.getInstance("SHA-1").digest(text.getBytes(StandardCharsets.UTF_8));
    return String.format("%040x", new BigInteger(1, digest));
  }

  /** In emugo/metadata; ports/common writes it under the same name. */
  private static String fileName(Ports.Port port, String name) {
    return "port-" + port.folder + "-" + name + ".jpg";
  }

  /**
   * Blocking: the names of the files that the add-on has yet to make. Another version of it may
   * make others, so those of the last one go first.
   */
  static List<String> toGenerate(Context context, Library library, Ports.Port port, Uri folder) {
    List<String> out = new ArrayList<>();
    try {
      JSONObject info = info(context, port);
      if (info == null || folder == null) return out;
      for (String name : new String[] {COVER, LOGO, BANNER})
        if (GENERATED.equals(info.optString(name))) out.add(fileName(port, name));
      if (out.isEmpty()) return out;
      SharedPreferences made = context.getSharedPreferences("local", 0);
      String key = "portPictures:" + port.pkg;
      long version = Ports.installedVersion(context, port);
      boolean current = made.getLong(key, 0) == version;
      for (Library.Item item : library.children(folder)) {
        if (!out.contains(item.name)) continue;
        if (current || !delete(context, item.uri)) out.remove(item.name);
      }
      if (!current) made.edit().putLong(key, version).apply();
    } catch (Exception e) {
      Log.w(TAG, "Cannot look for the pictures of " + port.pkg, e);
    }
    return out;
  }

  private static boolean delete(Context context, Uri picture) {
    try {
      if (!DocumentsContract.deleteDocument(context.getContentResolver(), picture)) return false;
      ImageCache.invalidate(picture);
      return true;
    } catch (Exception e) {
      Log.w(TAG, "Cannot replace " + picture, e);
      return false;
    }
  }
}
