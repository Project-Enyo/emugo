package org.emugo.frontend;

import android.content.Context;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * What was played and for how long. Play time and the last start of each game are kept in the
 * synced settings ("playStats", keyed like favourites), so they follow the ROMs folder to other
 * devices. The Recent list mixes games and Android apps and stays on this device: "g:" + game key
 * or "a:" + package, newest first.
 */
final class PlayHistory {
  static final int RECENT_MAX = 20;
  private static final Object LOCK = new Object();

  private PlayHistory() {}

  static String gameEntry(Library.Game game) {
    return "g:" + Library.favouriteKey(game);
  }

  static String appEntry(String pkg) {
    return "a:" + pkg;
  }

  /** A game was started from EmuGo!: it goes to the top of Recent and counts as last played. */
  static void openedGame(Library library, Library.Game game) {
    String key = Library.favouriteKey(game);
    synchronized (LOCK) {
      try {
        JSONObject stats = library.object("playStats");
        JSONObject entry = stats.optJSONObject(key);
        if (entry == null) entry = new JSONObject();
        entry.put("last", System.currentTimeMillis());
        stats.put(key, entry);
        library.put("playStats", stats);
      } catch (Exception ignored) {
      }
    }
    addRecent(library.context, gameEntry(game));
  }

  static void openedApp(Context context, String pkg) {
    addRecent(context, appEntry(pkg));
  }

  /** Adds time a game really ran (not paused, not in the background). */
  static void addTime(Library library, String key, long millis) {
    if (millis < 1000 || key == null) return;
    synchronized (LOCK) {
      try {
        JSONObject stats = library.object("playStats");
        JSONObject entry = stats.optJSONObject(key);
        if (entry == null) entry = new JSONObject();
        entry.put("ms", entry.optLong("ms", 0) + millis);
        stats.put(key, entry);
        library.put("playStats", stats);
      } catch (Exception ignored) {
      }
    }
  }

  static long playTime(Library library, Library.Game game) {
    JSONObject entry = library.object("playStats").optJSONObject(Library.favouriteKey(game));
    return entry == null ? 0 : entry.optLong("ms", 0);
  }

  static long lastPlayed(Library library, Library.Game game) {
    JSONObject entry = library.object("playStats").optJSONObject(Library.favouriteKey(game));
    return entry == null ? 0 : entry.optLong("last", 0);
  }

  /** A game's statistics go with it when it is deleted. */
  static void forgetGame(Library library, Library.Game game) {
    synchronized (LOCK) {
      JSONObject stats = library.object("playStats");
      if (stats.remove(Library.favouriteKey(game)) != null) library.put("playStats", stats);
    }
    removeRecent(library.context, gameEntry(game));
  }

  static List<String> recent(Context context) {
    List<String> out = new ArrayList<>();
    try {
      JSONArray list = new JSONArray(prefs(context).getString("recent", "[]"));
      for (int index = 0; index < list.length(); index++) out.add(list.getString(index));
    } catch (Exception ignored) {
    }
    return out;
  }

  static boolean isRecent(Context context, String entry) {
    return recent(context).contains(entry);
  }

  static void removeRecent(Context context, String entry) {
    synchronized (LOCK) {
      List<String> list = recent(context);
      if (list.remove(entry)) store(context, list);
    }
  }

  private static void addRecent(Context context, String entry) {
    synchronized (LOCK) {
      List<String> list = recent(context);
      list.remove(entry);
      list.add(0, entry);
      while (list.size() > RECENT_MAX) list.remove(list.size() - 1);
      store(context, list);
    }
  }

  private static void store(Context context, List<String> list) {
    prefs(context).edit().putString("recent", new JSONArray(list).toString()).apply();
  }

  private static android.content.SharedPreferences prefs(Context context) {
    return context.getSharedPreferences("local", 0);
  }

  /** "12 h 5 min", "5 min" or "Less than a minute". */
  static String formatDuration(Context context, long millis) {
    long minutes = millis / 60000;
    if (minutes < 1) return context.getString(R.string.less_than_a_minute);
    long hours = minutes / 60;
    if (hours == 0) return context.getString(R.string.n_minutes, minutes);
    return context.getString(R.string.n_hours_n_minutes, hours, minutes % 60);
  }
}
