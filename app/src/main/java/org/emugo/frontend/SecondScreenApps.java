package org.emugo.frontend;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import java.util.Comparator;
import java.util.List;

/** The game menu's page of apps to open on the second screen while the game plays on. */
final class SecondScreenApps {
  private SecondScreenApps() {}

  static boolean available(Context context) {
    return DeviceDisplays.secondary(
               (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE)) != null;
  }

  /** resume closes the menu and lets the game continue; it runs once an app is chosen. */
  static void show(Activity activity, PocketDialog.Builder menu, Runnable resume) {
    PackageManager pm = activity.getPackageManager();
    Intent query = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
    List<ResolveInfo> entries = pm.queryIntentActivities(query, 0);
    entries.removeIf(info -> info.activityInfo.packageName.equals(activity.getPackageName()));
    entries.sort(Comparator.comparing(
        info -> info.loadLabel(pm).toString(), String.CASE_INSENSITIVE_ORDER));
    String[] names = new String[entries.size()];
    for (int i = 0; i < names.length; i++) names[i] = entries.get(i).loadLabel(pm).toString();
    menu.replacePage(activity.getString(R.string.second_screen_apps),
        activity.getString(R.string.second_screen_apps_detail), names, -1, (d, w) -> {
          Display display = DeviceDisplays.secondary(
              (DisplayManager) activity.getSystemService(Context.DISPLAY_SERVICE));
          Intent launch = pm.getLaunchIntentForPackage(entries.get(w).activityInfo.packageName);
          if (display == null || launch == null) {
            PocketNotice.show(activity, R.string.second_screen_unavailable);
            return;
          }
          int task = activity.getTaskId();
          Context app = activity.getApplicationContext();
          LaunchDisplay.next(display.getDisplayId());
          Sounds.play(Sounds.Sound.SELECT);
          resume.run();
          try {
            activity.startActivity(launch, LaunchDisplay.prepare(activity, launch));
            // Android gives the controller to the screen that opened something last; it comes
            // back to the game, and the app stays on the second screen for touch.
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
              ActivityManager manager = app.getSystemService(ActivityManager.class);
              try {
                if (manager != null) manager.moveTaskToFront(task, 0);
              } catch (RuntimeException ignored) {
                // The game was closed in the meantime.
              }
            }, 600);
          } catch (Exception e) {
            PocketNotice.show(activity, R.string.second_screen_unavailable);
          }
        });
  }
}
