package org.emugo.frontend;

import android.app.ActivityOptions;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;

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

  /**
   * Options for starting `intent`: the given ones, plus the chosen display if there is one.
   * Another display needs a task of its own.
   */
  static Bundle prepare(Intent intent, ActivityOptions base) {
    int display = pending;
    pending = -1;
    if (display < 0 || SystemClock.uptimeMillis() > until)
      return base == null ? null : base.toBundle();
    ActivityOptions options = base != null ? base : ActivityOptions.makeBasic();
    options.setLaunchDisplayId(display);
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
    return options.toBundle();
  }

  private LaunchDisplay() {}
}
