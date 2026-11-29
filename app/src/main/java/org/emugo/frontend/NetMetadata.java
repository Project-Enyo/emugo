package org.emugo.frontend;

import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import org.json.JSONObject;

/** Sends the host's already cached game details and artwork with a borrowed ROM. */
final class NetMetadata {
  private static final int MAX_JSON = 512 * 1024;
  private static final int[] ART_LIMITS = {8 << 20, 4 << 20, 12 << 20};
  private NetMetadata() {}

  static byte[] pack(Library library, Library.Game game) {
    if (game == null) return null;
    TheGamesDb screens = new TheGamesDb(library);
    IiDb iidb = new IiDb(library);
    try {
      TheGamesDb.Info ss = screens.cached(game);
      IiDb.Info ii = iidb.cached(game);
      if ((ss == null || ss.missing) && (ii == null || ii.missing)) return null;
      String source = library.get("artworkSource", "Automatic");
      JSONObject json = new JSONObject();
      json.put("title", ss != null && !ss.missing ? ss.title
          : ii != null && !ii.missing ? ii.title : game.title);
      json.put("description", ss == null ? "" : ss.description);
      json.put("date", ss != null && !ss.date.isEmpty() ? ss.date
          : ii == null ? "" : ii.year);
      json.put("developer", ss != null && !ss.developer.isEmpty() ? ss.developer
          : ii == null ? "" : ii.developer);
      json.put("publisher", ss != null && !ss.publisher.isEmpty() ? ss.publisher
          : ii == null ? "" : ii.publisher);
      json.put("genre", ss == null ? "" : ss.genre);
      json.put("players", ss == null ? "" : ss.players);
      byte[] details = json.toString().getBytes(StandardCharsets.UTF_8);
      if (details.length > MAX_JSON) return null;
      Uri[] artwork = {
          MainActivity.artwork(source, ss == null ? null : ss.cover, ii == null ? null : ii.cover),
          MainActivity.artwork(source, ss == null ? null : ss.logo, ii == null ? null : ii.logo),
          MainActivity.artwork(source, ss == null ? null : ss.banner, ii == null ? null : ii.banner)};
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      DataOutputStream out = new DataOutputStream(bytes);
      out.writeInt(1);
      out.writeInt(details.length);
      out.write(details);
      for (int i = 0; i < artwork.length; i++) {
        byte[] image = readArt(library, artwork[i], ART_LIMITS[i]);
        out.writeInt(image == null ? 0 : image.length);
        if (image != null) out.write(image);
      }
      return bytes.toByteArray();
    } catch (Exception e) {
      android.util.Log.w("EmuGo-net", "metadata bundle unavailable", e);
      return null;
    } finally {
      screens.close();
      iidb.close();
    }
  }

  private static byte[] readArt(Library library, Uri uri, int limit) {
    if (uri == null) return null;
    try (InputStream in = library.context.getContentResolver().openInputStream(uri);
         ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      if (in == null) return null;
      byte[] buffer = new byte[65536];
      int count;
      while ((count = in.read(buffer)) != -1) {
        if (out.size() + count > limit) return null;
        out.write(buffer, 0, count);
      }
      return out.toByteArray();
    } catch (Exception e) { return null; }
  }

  static void save(Library library, NetGame game, byte[] payload) throws Exception {
    DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload));
    if (in.readInt() != 1) throw new Exception("Unsupported metadata bundle");
    int length = in.readInt();
    if (length < 0 || length > MAX_JSON) throw new Exception("Invalid metadata bundle");
    byte[] details = new byte[length];
    in.readFully(details);
    JSONObject json = new JSONObject(new String(details, StandardCharsets.UTF_8));
    Uri folder = library.ensureFolder("metadata");
    if (folder == null) return;
    String stem = stem(Library.gameKey(game.system, game.saveStem));
    String[] names = {stem + "-lending-cover.jpg", stem + "-lending-logo.png",
        stem + "-lending-banner.jpg"};
    String[] keys = {"cover", "logo", "banner"};
    String[] types = {"image/jpeg", "image/png", "image/jpeg"};
    for (int i = 0; i < names.length; i++) {
      int size = in.readInt();
      if (size < 0 || size > ART_LIMITS[i]) throw new Exception("Invalid metadata artwork");
      byte[] image = new byte[size];
      in.readFully(image);
      if (size == 0) continue;
      write(library, folder, names[i], types[i], image);
      json.put(keys[i], names[i]);
    }
    json.put("source", "Netplay");
    json.put("missing", false);
    write(library, folder, stem + "-lending.json", "application/json",
        json.toString().getBytes(StandardCharsets.UTF_8));
  }

  private static void write(Library library, Uri folder, String name, String type, byte[] bytes)
      throws Exception {
    Uri target = library.findChild(folder, name);
    if (target == null) target = DocumentsContract.createDocument(
        library.context.getContentResolver(), folder, type, name);
    if (target == null) throw new Exception("Cannot write borrowed metadata");
    try (OutputStream out = library.context.getContentResolver().openOutputStream(target, "wt")) {
      out.write(bytes);
    }
  }

  private static String stem(String key) throws Exception {
    byte[] hash = MessageDigest.getInstance("SHA-1").digest(key.getBytes(StandardCharsets.UTF_8));
    StringBuilder out = new StringBuilder();
    for (byte b : hash) out.append(String.format(Locale.ROOT, "%02x", b & 255));
    return out.toString();
  }
}
