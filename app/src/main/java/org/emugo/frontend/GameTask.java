package org.emugo.frontend;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Intent;

/**
 * A running game, built-in or port, has a task of its own. The Home button opens the launcher, and
 * in the launcher's own task Android would clear away everything above it, the game included. This
 * way the launcher comes up, sees the running game and brings it back; the game paused when it
 * left the screen and shows its menu on return.
 */
final class GameTask {
  /** For starting a game. Always a new task: Android would otherwise only show an old one. */
  static final int FLAGS =
      Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK;

  private GameTask() {}

  /** Whether a game waits on the launcher's own screen; one on the second screen plays on. */
  static boolean waiting(Activity launcher) {
    return find(launcher) != null;
  }

  /** Brings that game back to the front. */
  static boolean bringBack(Activity launcher) {
    ActivityManager.AppTask task = find(launcher);
    if (task == null) return false;
    try {
      launcher.getSystemService(ActivityManager.class)
          .moveTaskToFront(task.getTaskInfo().taskId, 0,
              ActivityOptions.makeCustomAnimation(launcher, 0, 0).toBundle());
      return true;
    } catch (RuntimeException e) {
      return false;
    }
  }

  private static ActivityManager.AppTask find(Activity launcher) {
    for (ActivityManager.AppTask task : launcher.getSystemService(ActivityManager.class).getAppTasks()) {
      String base = base(task);
      Activity game = null;
      if (CoreActivity.class.getName().equals(base)) {
        game = CoreActivity.latest;
        // Without its process a built-in game is gone; its save and automatic state are kept.
        if (game == null) {
          task.finishAndRemoveTask();
          continue;
        }
      } else if (PortHostActivity.class.getName().equals(base)) {
        // A port lives in the add-on's process and may have outlived this one.
        game = PortHostActivity.latest;
      } else {
        continue;
      }
      if (game == null) return task;
      if (game.isFinishing() || game.getTaskId() != taskId(task)) continue;
      if (display(game) == display(launcher)) return task;
    }
    return null;
  }

  /** Only one game runs at a time: ends the current one before another starts. */
  static void endRunning(Activity from) {
    CoreActivity core = CoreActivity.latest;
    if (core != null && core != from && !core.isFinishing()) core.endForAnother();
    for (ActivityManager.AppTask task : from.getSystemService(ActivityManager.class).getAppTasks())
      if (PortHostActivity.class.getName().equals(base(task))) task.finishAndRemoveTask();
  }

  /** After a game: the library, even if another launcher was opened in between. */
  static void showLibrary(Activity game) {
    // The launcher is not to follow a game onto the second screen.
    if (display(game) != android.view.Display.DEFAULT_DISPLAY) return;
    Intent intent =
        new Intent(game, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    game.startActivity(intent, ActivityOptions.makeCustomAnimation(game, 0, 0).toBundle());
  }

  private static String base(ActivityManager.AppTask task) {
    try {
      ActivityManager.RecentTaskInfo info = task.getTaskInfo();
      ComponentName base = info == null || info.numActivities == 0 ? null : info.baseActivity;
      return base == null ? null : base.getClassName();
    } catch (RuntimeException e) {
      return null; // the task ended meanwhile
    }
  }

  private static int taskId(ActivityManager.AppTask task) {
    try {
      return task.getTaskInfo().taskId;
    } catch (RuntimeException e) {
      return -1;
    }
  }

  private static int display(Activity activity) {
    return activity.getWindowManager().getDefaultDisplay().getDisplayId();
  }
}
