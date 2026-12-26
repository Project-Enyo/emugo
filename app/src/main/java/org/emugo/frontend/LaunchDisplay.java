package org.emugo.frontend;

import android.app.ActivityOptions;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.window.SplashScreen;

/**
 * Where the next game or app opens: normally the main screen, or the second screen when the
 * player asked for it there. Set just before a launch and used by whichever starter runs it
 * (built-in core, standalone emulator, RetroArch or an app), even after a dialog in between.
 */
final class LaunchDisplay {
  private static volatile int pending = -1;
  private static volatile long until;

  /** The next launch within a minute goes to this display. */
  static void next(int displayId) {
    pending = displayId;
    until = SystemClock.uptimeMillis() + 60_000;
  }

  static void clear() {
    pending = -1;
  }

  /** Whether the next launch goes to a display the player chose. */
  static boolean chosen() {
    return pending >= 0 && SystemClock.uptimeMillis() <= until;
  }

  /** Starts something without an animation and, where Android allows it, without its icon. */
  static ActivityOptions plain(Context context) {
    ActivityOptions options = ActivityOptions.makeCustomAnimation(context, 0, 0);
    if (Build.VERSION.SDK_INT >= 33)
      options.setSplashScreenStyle(SplashScreen.SPLASH_SCREEN_STYLE_SOLID_COLOR);
    return options;
  }

  /**
   * Options for starting `intent`: no animation, and the chosen display if there is one.
   * Another display needs a task of its own.
   */
  static Bundle prepare(Context context, Intent intent) {
    ActivityOptions options = plain(context);
    if (chosen()) {
      options.setLaunchDisplayId(pending);
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
    }
    pending = -1;
    return options.toBundle();
  }

  private LaunchDisplay() {}
}
