package org.emugo.frontend;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.function.Consumer;

/**
 * The player icon shown in the NSO border: the Discord or RetroAchievements avatar, or Gravatar's
 * mystery man when neither is signed in. Each source is kept in app storage, so the icon also
 * shows offline.
 */
final class PlayerAvatar {
  static final String AUTOMATIC = "Automatic";
  static final String DISCORD = "Discord";
  static final String RETROACHIEVEMENTS = "RetroAchievements";
  private static final String MYSTERY_MAN =
      "https://www.gravatar.com/avatar/00000000000000000000000000000000?d=mp&f=y&s=128";
  private static final Handler main = new Handler(Looper.getMainLooper());

  private PlayerAvatar() {}

  /** Delivers on the main thread: first the stored icon at once, then a fresh one if it changed. */
  static void load(Context context, Library library, Consumer<Bitmap> done) {
    Context app = context.getApplicationContext();
    new Thread(() -> {
      String source = source(app, library);
      File file = new File(app.getFilesDir(), "avatars/" + source + ".png");
      Bitmap stored = file.exists() ? BitmapFactory.decodeFile(file.getPath()) : null;
      if (stored != null) main.post(() -> done.accept(stored));
      String url = url(app, library, source);
      Bitmap fresh = url == null ? null : download(app, url, file);
      if (fresh != null) main.post(() -> done.accept(fresh));
      else if (stored == null) main.post(() -> done.accept(placeholder()));
    }, "EmuGo-avatar").start();
  }

  /**
   * The current icon for a port's add-on, small enough to hand over. Blocking: like load, it asks
   * for a fresh one, but a slow network holds the game up for two seconds at most.
   */
  static Bitmap current(Context context, Library library) {
    Context app = context.getApplicationContext();
    String source = source(app, library);
    File file = new File(app.getFilesDir(), "avatars/" + source + ".png");
    java.util.concurrent.FutureTask<Bitmap> fresh = new java.util.concurrent.FutureTask<>(() -> {
      String url = url(app, library, source);
      return url == null ? null : download(app, url, file);
    });
    new Thread(fresh, "EmuGo-avatar").start();
    Bitmap image = null;
    try {
      image = fresh.get(2, java.util.concurrent.TimeUnit.SECONDS);
    } catch (Exception ignored) {
      // Too slow or offline: the stored one.
    }
    return image != null ? small(image) : stored(app, library);
  }

  /** The stored icon, or the placeholder. */
  static Bitmap stored(Context context, Library library) {
    File file = new File(context.getFilesDir(), "avatars/" + source(context, library) + ".png");
    Bitmap image = file.exists() ? BitmapFactory.decodeFile(file.getPath()) : null;
    return image == null ? placeholder() : small(image);
  }

  private static Bitmap small(Bitmap image) {
    return Bitmap.createScaledBitmap(image, 128, 128, true);
  }

  /** Which account the icon comes from: the user's choice when it is signed in. */
  private static String source(Context context, Library library) {
    boolean discord = DiscordPresence.avatarUrl(context) != null;
    boolean ra = !library.get("raUser", "").isEmpty() && !library.get("raToken", "").isEmpty();
    String choice = library.get("playerIcon", AUTOMATIC);
    if (choice.equals(RETROACHIEVEMENTS) && ra) return "ra";
    if (choice.equals(DISCORD) && discord) return "discord";
    if (discord) return "discord";
    if (ra) return "ra";
    return "gravatar";
  }

  private static String url(Context context, Library library, String source) {
    switch (source) {
      case "discord":
        return DiscordPresence.avatarUrl(context);
      case "ra":
        return "https://media.retroachievements.org/UserPic/"
            + android.net.Uri.encode(library.get("raUser", "")) + ".png";
      default:
        return MYSTERY_MAN;
    }
  }

  private static Bitmap download(Context context, String url, File file) {
    try {
      HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
      c.setConnectTimeout(8000);
      c.setReadTimeout(10000);
      c.setRequestProperty("User-Agent", Version.userAgent(context));
      if (c.getResponseCode() != 200) return null;
      byte[] data;
      try (InputStream in = c.getInputStream()) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[16384];
        int n;
        while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        data = out.toByteArray();
      }
      Bitmap image = BitmapFactory.decodeByteArray(data, 0, data.length);
      if (image == null) return null;
      file.getParentFile().mkdirs();
      File part = new File(file.getPath() + ".part");
      try (FileOutputStream out = new FileOutputStream(part)) {
        out.write(data);
      }
      part.renameTo(file);
      return image;
    } catch (Exception e) {
      return null;
    }
  }

  /** Offline before any icon was stored: a plain grey head and shoulders. */
  private static Bitmap placeholder() {
    Bitmap image = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888);
    Canvas canvas = new Canvas(image);
    canvas.drawColor(0xffd6d6d6);
    Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    paint.setColor(0xfff5f5f5);
    canvas.drawCircle(64, 50, 24, paint);
    canvas.drawCircle(64, 132, 46, paint);
    return image;
  }
}
