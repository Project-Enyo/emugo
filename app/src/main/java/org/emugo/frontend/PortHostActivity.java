package org.emugo.frontend;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;

/**
 * The bottom of a port's task. The add-on's own screen runs above it, so the task belongs to
 * EmuGo! (see GameTask) and EmuGo! learns when the game ends.
 */
public class PortHostActivity extends Activity {
  static final String EXTRA_PORT = "port", EXTRA_TITLE = "title";
  /** The newest one of this process; it may be finishing. */
  static PortHostActivity latest;

  @Override
  protected void attachBaseContext(Context base) {
    super.attachBaseContext(L10n.wrap(base));
  }

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    latest = this;
    org.emugo.shared.Splash.skip(this);
    setTaskDescription(new ActivityManager.TaskDescription(getIntent().getStringExtra(EXTRA_TITLE)));
    if (state != null) return; // the game is already running above
    Intent port = getIntent().getParcelableExtra(EXTRA_PORT);
    try {
      startActivityForResult(port, 1, LaunchDisplay.plain(this).toBundle());
    } catch (Exception e) {
      Log.e("EmuGo", "Cannot start the port", e);
      finish();
    }
  }

  @Override
  protected void onActivityResult(int request, int result, Intent data) {
    PortMenuActivity.addPlayTime(this, getIntent().getStringExtra(EXTRA_TITLE), data);
    finish();
    overridePendingTransition(0, 0);
    GameTask.showLibrary(this);
  }

  @Override
  protected void onDestroy() {
    if (latest == this) latest = null;
    super.onDestroy();
  }
}
