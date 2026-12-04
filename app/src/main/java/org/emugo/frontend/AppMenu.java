package org.emugo.frontend;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import java.io.File;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Set;

/** The Select menu of an Android app. */
final class AppMenu {
  interface Host {
    boolean secondScreenFree();
    void openOnSecondScreen(String pkg);
    void launch(String pkg);
    /** Favourites, hidden apps, game marks or Recent changed: the list redraws. */
    void appsChanged();
    /** Store page and game database details, null while loading. */
    TheGamesDb.Info details(String pkg);
    /** "Find the right game" for Android games, null for other apps. */
    Runnable fixMatch(String pkg);
    boolean canRefresh();
    void refreshDetails(String pkg, Runnable done);
  }

  /** A store an app can come from, and how to open the app's page in it. */
  private static final class Store {
    final String name;
    final String[] packages;
    final int kind;
    static final int MARKET = 0, OPEN_APP = 1, GALAXY = 2, AMAZON = 3;
    final String web;

    Store(String name, int kind, String web, String... packages) {
      this.name = name;
      this.kind = kind;
      this.web = web;
      this.packages = packages;
    }
  }

  private static final String FDROID_WEB = "https://f-droid.org/packages/";
  private static final String PLAY_WEB = "https://play.google.com/store/apps/details?id=";
  private static final Store[] STORES = {
      new Store("Google Play", Store.MARKET, PLAY_WEB, "com.android.vending",
          "com.google.android.feedback"),
      new Store("F-Droid", Store.MARKET, FDROID_WEB, "org.fdroid.fdroid",
          "org.fdroid.fdroid.privileged", "org.fdroid.basic"),
      new Store("Droid-ify", Store.MARKET, FDROID_WEB, "com.looker.droidify",
          "com.looker.droidify.debug"),
      new Store("Neo Store", Store.MARKET, FDROID_WEB, "com.machiav3lli.fdroid", "neo.store"),
      new Store("Aurora Store", Store.MARKET, PLAY_WEB, "com.aurora.store",
          "com.aurora.store.nightly"),
      new Store("Accrescent", Store.MARKET, null, "app.accrescent.client"),
      new Store("Obtainium", Store.OPEN_APP, null, "dev.imranr.obtainium",
          "dev.imranr.obtainium.fdroid"),
      new Store("Galaxy Store", Store.GALAXY, "https://galaxystore.samsung.com/detail/",
          "com.sec.android.app.samsungapps"),
      new Store("Amazon Appstore", Store.AMAZON, "https://www.amazon.com/gp/mas/dl/android?p=",
          "com.amazon.venezia"),
  };
  private static final Set<String> PACKAGE_INSTALLERS = Set.of("com.google.android.packageinstaller",
      "com.android.packageinstaller", "com.android.shell");

  private AppMenu() {}

  static ManageMenu show(Activity activity, Library library, String pkg, Host host) {
    PackageManager pm = activity.getPackageManager();
    PackageInfo info;
    try {
      info = pm.getPackageInfo(pkg, 0);
    } catch (PackageManager.NameNotFoundException e) {
      PocketNotice.show(activity, R.string.app_not_installed);
      return null;
    }
    ApplicationInfo app = info.applicationInfo;
    String label = pm.getApplicationLabel(app).toString();
    String version = info.versionName == null ? "" : info.versionName;
    ManageMenu menu = new ManageMenu(activity, library);
    TheGamesDb.Info details = host.details(pkg);
    menu.header(pm.getApplicationIcon(app), details == null || details.missing ? null
        : details.cover, 0, label,
        version.isEmpty() ? pkg : activity.getString(R.string.version_x, version) + "  |  " + pkg);
    Runnable rebuild = new Runnable() {
      @Override
      public void run() {
        menu.setSections(sections(activity, library, pkg, info, label, host, menu, this));
      }
    };
    rebuild.run();
    menu.show();
    return menu;
  }

  private static List<ManageMenu.Section> sections(Activity activity, Library library, String pkg,
      PackageInfo info, String label, Host host, ManageMenu menu, Runnable rebuild) {
    ApplicationInfo app = info.applicationInfo;
    boolean system = (app.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
    String installer = installer(activity.getPackageManager(), pkg);
    Store store = store(installer);
    List<ManageMenu.Section> out = new ArrayList<>();
    DateFormat date = DateFormat.getDateInstance(DateFormat.MEDIUM);

    ManageMenu.Section about = new ManageMenu.Section(activity.getString(R.string.information));
    long code = Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    about.info(activity.getString(R.string.version),
        (info.versionName == null ? "" : info.versionName + " ") + "(" + code + ")");
    about.info(activity.getString(R.string.package_name), pkg);
    about.info(activity.getString(R.string.installed_from),
        system && store == null ? activity.getString(R.string.preinstalled)
            : store != null ? store.name
            : installer == null || PACKAGE_INSTALLERS.contains(installer)
            ? activity.getString(R.string.apk_file)
            : installerLabel(activity.getPackageManager(), installer));
    about.info(activity.getString(R.string.installed_on), date.format(new Date(info.firstInstallTime)));
    about.info(activity.getString(R.string.updated_on), date.format(new Date(info.lastUpdateTime)));
    about.info(activity.getString(R.string.app_size), size(activity, app));
    about.info(activity.getString(R.string.category),
        activity.getString(isGame(activity, app) ? R.string.category_game : R.string.category_app));
    about.info(activity.getString(R.string.requires_android), androidVersion(app.minSdkVersion));
    TheGamesDb.Info details = host.details(pkg);
    if (details != null && !details.missing) {
      about.heading(activity.getString(R.string.details));
      about.info(activity.getString(R.string.developer), details.developer);
      about.info(activity.getString(R.string.publisher), details.publisher);
      about.info(activity.getString(R.string.released), details.date);
      about.info(activity.getString(R.string.genre), details.genre);
      about.info(activity.getString(R.string.players), details.players);
      if (!details.description.isEmpty()) {
        about.heading(activity.getString(R.string.description));
        about.note(details.description);
      }
    }
    out.add(about);

    ManageMenu.Section manage = new ManageMenu.Section(activity.getString(R.string.manage));
    manage.action(activity.getString(R.string.open), null, () -> {
      menu.dismiss();
      host.launch(pkg);
    });
    if (host.secondScreenFree())
      manage.action(activity.getString(R.string.on_second_screen), null, () -> {
        menu.dismiss();
        host.openOnSecondScreen(pkg);
      });
    boolean favourite = library.favouriteApps().contains(pkg);
    manage.action(activity.getString(favourite ? R.string.remove_from_favourites
                                               : R.string.add_to_favourites),
        null, () -> {
          boolean added = library.toggleFavouriteApp(pkg);
          Sounds.play(added ? Sounds.Sound.TOGGLE_ON : Sounds.Sound.TOGGLE_OFF);
          host.appsChanged();
          rebuild.run();
        });
    boolean game = isGame(activity, app);
    manage.action(activity.getString(game ? R.string.not_a_game : R.string.mark_as_game),
        activity.getString(game ? R.string.not_a_game_detail : R.string.mark_as_game_detail), () -> {
          setGame(activity, app, !game);
          host.appsChanged();
          rebuild.run();
        });
    Runnable fix = host.fixMatch(pkg);
    if (fix != null)
      manage.action(activity.getString(R.string.scraper_fix_match),
          activity.getString(R.string.fix_match_detail), () -> {
            menu.dismiss();
            fix.run();
          });
    if (host.canRefresh())
      manage.action(activity.getString(R.string.refresh_details),
          activity.getString(R.string.refresh_details_detail), () -> {
            PocketNotice.show(activity, R.string.working);
            host.refreshDetails(pkg, () -> {
              if (menu.isShowing()) rebuild.run();
            });
          });
    String recent = PlayHistory.appEntry(pkg);
    if (PlayHistory.isRecent(activity, recent))
      manage.action(activity.getString(R.string.remove_from_recent), null, () -> {
        PlayHistory.removeRecent(activity, recent);
        host.appsChanged();
        rebuild.run();
      });
    manage.action(activity.getString(R.string.hide_from_list),
        activity.getString(R.string.hide_from_list_detail), () -> {
          setHidden(activity, pkg, true);
          menu.dismiss();
          host.appsChanged();
          PocketNotice.show(activity, activity.getString(R.string.x_hidden, label));
        });
    if (!system)
      manage.action(activity.getString(R.string.uninstall), null, () -> {
        menu.dismiss();
        try {
          activity.startActivity(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + pkg)));
        } catch (ActivityNotFoundException e) {
          PocketNotice.show(activity, R.string.could_not_open);
        }
      });
    out.add(manage);

    ManageMenu.Section settings = new ManageMenu.Section(activity.getString(R.string.android_settings));
    settings.action(activity.getString(R.string.app_info),
        activity.getString(R.string.app_info_detail), () -> open(activity,
            new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg))));
    settings.action(activity.getString(R.string.notifications), null, () -> open(activity,
        new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, pkg)));
    if (Build.VERSION.SDK_INT >= 31)
      settings.action(activity.getString(R.string.open_by_default), null, () -> open(activity,
          new Intent(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, Uri.parse("package:" + pkg))));
    out.add(settings);

    if (store != null) {
      ManageMenu.Section page = new ManageMenu.Section(store.name);
      page.note(activity.getString(R.string.installed_with_x, store.name));
      page.action(activity.getString(store.kind == Store.OPEN_APP ? R.string.open_x
                                                                  : R.string.open_in_x, store.name),
          store.kind == Store.OPEN_APP ? activity.getString(R.string.obtainium_detail) : null,
          () -> openStore(activity, store, installer, pkg));
      out.add(page);
    }
    return out;
  }

  // ---- Install sources ----
  static String installer(PackageManager pm, String pkg) {
    try {
      if (Build.VERSION.SDK_INT >= 30) {
        android.content.pm.InstallSourceInfo source = pm.getInstallSourceInfo(pkg);
        String value = source.getInstallingPackageName();
        if (value == null || PACKAGE_INSTALLERS.contains(value)) {
          String initiating = source.getInitiatingPackageName();
          if (initiating != null && store(initiating) != null) return initiating;
        }
        return value;
      }
      return pm.getInstallerPackageName(pkg);
    } catch (Exception e) {
      return null;
    }
  }

  private static Store store(String installer) {
    if (installer == null) return null;
    for (Store store : STORES)
      for (String candidate : store.packages)
        if (candidate.equals(installer)) return store;
    return null;
  }

  private static String installerLabel(PackageManager pm, String installer) {
    try {
      return pm.getApplicationLabel(pm.getApplicationInfo(installer, 0)).toString();
    } catch (Exception e) {
      return installer;
    }
  }

  /** The app's page in the store it came from; the store's website or the store itself else. */
  private static void openStore(Activity activity, Store store, String installer, String pkg) {
    List<Intent> tries = new ArrayList<>();
    switch (store.kind) {
      case Store.MARKET:
        tries.add(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + pkg))
                      .setPackage(installer));
        break;
      case Store.GALAXY:
        tries.add(new Intent(Intent.ACTION_VIEW, Uri.parse("samsungapps://ProductDetail/" + pkg)));
        break;
      case Store.AMAZON:
        tries.add(new Intent(Intent.ACTION_VIEW, Uri.parse("amzn://apps/android?p=" + pkg)));
        break;
      default:
        break;
    }
    if (store.web != null) tries.add(new Intent(Intent.ACTION_VIEW, Uri.parse(store.web + pkg)));
    Intent app = activity.getPackageManager().getLaunchIntentForPackage(installer);
    if (store.kind == Store.OPEN_APP && app != null) tries.add(0, app);
    else if (app != null) tries.add(app);
    for (Intent intent : tries) {
      try {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        activity.startActivity(intent);
        return;
      } catch (ActivityNotFoundException | SecurityException ignored) {
      }
    }
    PocketNotice.show(activity, R.string.could_not_open);
  }

  private static void open(Activity activity, Intent intent) {
    try {
      activity.startActivity(intent);
    } catch (ActivityNotFoundException | SecurityException e) {
      PocketNotice.show(activity, R.string.could_not_open);
    }
  }

  // ---- Games, hidden apps ----
  /** Android's own game category, unless the player said otherwise. */
  static boolean isGame(android.content.Context context, ApplicationInfo app) {
    String mark = context.getSharedPreferences("local", 0).getString("appGame:" + app.packageName, null);
    if (mark != null) return mark.equals("yes");
    return app.category == ApplicationInfo.CATEGORY_GAME
        || (app.flags & ApplicationInfo.FLAG_IS_GAME) != 0;
  }

  private static void setGame(android.content.Context context, ApplicationInfo app, boolean game) {
    android.content.SharedPreferences.Editor edit =
        context.getSharedPreferences("local", 0).edit();
    String key = "appGame:" + app.packageName;
    // Back to Android's category when the mark agrees with it, so updates to it still count.
    boolean android = app.category == ApplicationInfo.CATEGORY_GAME
        || (app.flags & ApplicationInfo.FLAG_IS_GAME) != 0;
    if (game == android) edit.remove(key);
    else edit.putString(key, game ? "yes" : "no");
    edit.apply();
  }

  static Set<String> hidden(android.content.Context context) {
    return new java.util.TreeSet<>(context.getSharedPreferences("local", 0)
                                       .getStringSet("hiddenApps", new java.util.HashSet<>()));
  }

  static void setHidden(android.content.Context context, String pkg, boolean hide) {
    Set<String> set = hidden(context);
    if (hide) set.add(pkg);
    else set.remove(pkg);
    context.getSharedPreferences("local", 0).edit().putStringSet("hiddenApps", set).apply();
  }

  private static String size(Activity activity, ApplicationInfo app) {
    long bytes = 0;
    if (app.sourceDir != null) bytes += new File(app.sourceDir).length();
    if (app.splitSourceDirs != null)
      for (String split : app.splitSourceDirs) bytes += new File(split).length();
    return bytes <= 0 ? "" : android.text.format.Formatter.formatShortFileSize(activity, bytes);
  }

  private static String androidVersion(int sdk) {
    String[] names = {"", "1.0", "1.1", "1.5", "1.6", "2.0", "2.0.1", "2.1", "2.2", "2.3",
        "2.3.3", "3.0", "3.1", "3.2", "4.0", "4.0.3", "4.1", "4.2", "4.3", "4.4", "4.4W", "5.0",
        "5.1", "6", "7", "7.1", "8", "8.1", "9", "10", "11", "12", "12L", "13", "14", "15", "16"};
    return sdk > 0 && sdk < names.length ? names[sdk] : sdk > 0 ? "API " + sdk : "";
  }
}
