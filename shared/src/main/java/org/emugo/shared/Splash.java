package org.emugo.shared;

import android.app.Activity;
import android.os.Build;
import android.window.SplashScreenView;

/** Android 12 and later fade their start screen out; EmuGo! and its ports simply appear. */
public final class Splash {
  private Splash() {}

  /** Call from onCreate. */
  public static void skip(Activity activity) {
    if (Build.VERSION.SDK_INT >= 31)
      activity.getSplashScreen().setOnExitAnimationListener(SplashScreenView::remove);
  }
}
