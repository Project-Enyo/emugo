package org.emugo.frontend;

import android.app.Activity;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Standalone emulator apps that EmuGo! hands games to. */
final class ExternalEmulators {
  static final class App {
    final String key, name;
    /** Known package ids, most common first. */
    final String[] packages;
    /** Lowercase parts of a package id, for builds whose id is not listed above. */
    final String[] keywords;
    App(String key, String name, String[] packages, String... keywords) {
      this.key = key;
      this.name = name;
      this.packages = packages;
      this.keywords = keywords;
    }
  }

  private static final Map<String, App> APPS = new HashMap<>();

  private static void add(String key, String name, String[] packages, String... keywords) {
    APPS.put(key, new App(key, name, packages, keywords));
  }

  static {
    add("dolphin", "Dolphin",
        new String[] {"org.dolphinemu.dolphinemu", "org.dolphinemu.dolphinemu.mmjr"}, "dolphin");
    add("azahar", "Azahar",
        new String[] {"org.azahar_emu.azahar", "io.github.lime3ds.android", "org.citra.citra_emu"},
        "azahar", "lime3ds", "citra");
    add("eden", "Eden",
        new String[] {"dev.eden.eden_emulator", "org.eden.eden_emulator", "org.yuzu.yuzu_emu"},
        "eden");
    add("ppsspp", "PPSSPP", new String[] {"org.ppsspp.ppsspp", "org.ppsspp.ppssppgold"}, "ppsspp");
    add("melonds", "melonDS", new String[] {"me.magnum.melonds", "me.magnum.melonds.nightly"},
        "melonds");
    add("nethersx2", "NetherSX2", new String[] {"xyz.nethersx2.android", "xyz.aethersx2.android"},
        "nethersx2", "aethersx2");
    add("mupen64plusfz", "Mupen64Plus FZ",
        new String[] {"org.mupen64plusae.v3.fzurita", "org.mupen64plusae.v3.fzurita.pro"},
        "mupen64plus");
    add("redream", "Redream", new String[] {"io.recompiled.redream"}, "redream");
    add("flycast", "Flycast", new String[] {"com.flycast.emulator"}, "flycast");
    add("yabasanshiro", "Yaba Sanshiro 2",
        new String[] {"org.devmiyax.yabasanshioro2", "org.devmiyax.yabasanshioro2.pro"},
        "yabasanshi");
    add("duckstation", "DuckStation", new String[] {"com.github.stenzek.duckstation"},
        "duckstation");
    add("scummvm", "ScummVM", new String[] {"org.scummvm.scummvm"}, "scummvm");
    add("cemu", "Cemu", new String[] {"info.cemu.cemu"}, "cemu");
    add("ax360e", "aX360e", new String[] {"aenu.ax360e"}, "x360");
    add("aps3e", "aPS3e", new String[] {"aenu.aps3e"}, "aps3e");
    add("rpcsx", "RPCSX", new String[] {"net.rpcsx"}, "rpcsx");
    add("vita3k", "Vita3K", new String[] {"org.vita3k.emulator"}, "vita3k");
  }

  /** An app that is installed, with the package it was found under. */
  static final class Installed {
    final App app;
    final String pkg;
    Installed(App app, String pkg) {
      this.app = app;
      this.pkg = pkg;
    }
  }

  /** The first of the system's apps that is installed, or null. */
  static Installed find(Context context, Library.SystemInfo system) {
    if (system.apps.length == 0)
      return null;
    PackageManager pm = context.getPackageManager();
    List<ResolveInfo> launchable = null;
    for (String key : system.apps) {
      App app = APPS.get(key);
      if (app == null)
        continue;
      for (String pkg : app.packages) {
        try {
          pm.getPackageInfo(pkg, 0);
          return new Installed(app, pkg);
        } catch (PackageManager.NameNotFoundException ignored) {
        }
      }
      if (launchable == null)
        launchable = pm.queryIntentActivities(
            new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
      for (ResolveInfo info : launchable) {
        String pkg = info.activityInfo.packageName.toLowerCase(Locale.ROOT);
        for (String keyword : app.keywords)
          if (pkg.contains(keyword))
            return new Installed(app, info.activityInfo.packageName);
      }
    }
    return null;
  }

  /** The app to suggest when nothing that can play the system is installed. */
  static String suggestion(Library.SystemInfo system) {
    App app = system.apps.length == 0 ? null : APPS.get(system.apps[0]);
    return app == null ? null : app.name;
  }

  static void start(Activity activity, Library.Game game, Installed installed) {
    String pkg = installed.pkg;
    String key = installed.app.key;
    Intent intent =
        new Intent(Intent.ACTION_VIEW).setPackage(pkg).setDataAndType(game.uri, mime(game.uri));
    if (key.equals("melonds")) {
      intent.setComponent(new ComponentName(pkg, "me.magnum.melonds.ui.emulator.EmulatorActivity"));
      intent.setData(game.uri);
    } else if (key.equals("dolphin")) {
      Intent launcher = activity.getPackageManager().getLaunchIntentForPackage(pkg);
      if (launcher != null) {
        intent.setComponent(launcher.getComponent());
        intent.setAction(Intent.ACTION_MAIN);
      }
    } else if (key.equals("nethersx2")) {
      intent.setComponent(new ComponentName(pkg, pkg + ".EmulationActivity"));
      intent.setAction(Intent.ACTION_MAIN);
      intent.putExtra("bootPath", game.uri.toString());
    } else if (key.equals("flycast")) {
      intent.setComponent(flycastActivity(activity, pkg));
      // A Flycast left in the background would get a second activity on top of its first.
      intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK);
      grantTracks(activity, pkg, game.uri);
    }
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
    intent.setClipData(ClipData.newUri(activity.getContentResolver(), "Game", game.uri));
    // Some emulators read content through a second resolver path. An explicit grant helps.
    activity.grantUriPermission(pkg, game.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
    String name = installed.app.name;
    boolean second = LaunchDisplay.chosen();
    android.os.Bundle options = LaunchDisplay.prepare(activity, intent);
    try {
      activity.startActivity(intent, options);
      // On the second screen EmuGo! stays in front, so nothing would tell when the game ends.
      if (!second) DiscordPresence.playingElsewhere(activity, game);
    } catch (Exception e) {
      Intent fallback = activity.getPackageManager().getLaunchIntentForPackage(pkg);
      if (fallback != null) {
        if (second)
          fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
        activity.startActivity(fallback, options);
        PocketNotice.show(
            activity, activity.getString(R.string.emulator_rejects_game_intents, name));
      } else
        PocketNotice.show(
            activity, activity.getString(R.string.could_not_launch_x_x, name, e.getMessage()));
    }
  }

  /**
   * Flycast opens content URIs, but its filter only lists file ones, so the activity is named.
   * MainActivity is an alias of it that carries the filter, for builds that don't export it.
   */
  private static ComponentName flycastActivity(Context context, String pkg) {
    ComponentName activity = new ComponentName(pkg, "com.flycast.emulator.NativeGLActivity");
    try {
      if (context.getPackageManager().getActivityInfo(activity, 0).exported) return activity;
    } catch (PackageManager.NameNotFoundException ignored) {
    }
    return new ComponentName(pkg, "com.flycast.emulator.MainActivity");
  }

  /**
   * Lets the app read the tracks a .gdi or .cue names: it opens them through the same folder
   * access as the sheet, which alone covers only the sheet.
   */
  private static void grantTracks(Context context, String pkg, Uri sheet) {
    try {
      String id = DocumentsContract.getDocumentId(sheet);
      String lower = id.toLowerCase(Locale.ROOT);
      int slash = id.lastIndexOf('/');
      if (slash < 0 || !(lower.endsWith(".gdi") || lower.endsWith(".cue"))) return;
      ByteArrayOutputStream text = new ByteArrayOutputStream();
      try (InputStream in = context.getContentResolver().openInputStream(sheet)) {
        if (in == null) return;
        byte[] buffer = new byte[8192];
        int count;
        // A real sheet is a few KB.
        while (text.size() < 65536 && (count = in.read(buffer)) > 0) text.write(buffer, 0, count);
      }
      for (String track : Library.sheetTracks(id, text.toString("UTF-8")))
        context.grantUriPermission(pkg,
            DocumentsContract.buildDocumentUriUsingTree(sheet, id.substring(0, slash + 1) + track),
            Intent.FLAG_GRANT_READ_URI_PERMISSION);
    } catch (Exception e) {
      // The app may have been given the folder itself; it says so when it cannot read a track.
      android.util.Log.w("EmuGo", "Cannot share the disc's tracks", e);
    }
  }

  private static String mime(Uri u) {
    String p = u.toString().toLowerCase(Locale.ROOT);
    if (p.endsWith(".chd"))
      return "application/x-chd";
    if (p.endsWith(".iso"))
      return "application/x-iso9660-image";
    return "application/octet-stream";
  }

  private ExternalEmulators() {}
}
