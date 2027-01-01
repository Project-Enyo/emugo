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
  static final String EXTRA_GUEST = "guest";
  /** The sessions of this game while it is played together; those of the next one are not its own. */
  final java.util.List<PortLink> links = new java.util.ArrayList<>();
  /** The player chose Join a friend: Home's join screen follows instead of the library. */
  boolean joinNext;

  @Override
  protected void attachBaseContext(Context base) {
    super.attachBaseContext(L10n.wrap(base));
  }

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    latest = this;
    if (getIntent().getBooleanExtra(EXTRA_GUEST, false) && PortLink.current != null)
      links.add(PortLink.current);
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
    if (joinNext)
      startActivity(new Intent(this, MainActivity.class)
                        .putExtra(MainActivity.EXTRA_JOIN_GAME, true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
          android.app.ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle());
    else GameTask.showLibrary(this);
  }

  @Override
  protected void onDestroy() {
    if (latest == this) latest = null;
    if (isFinishing())
      for (PortLink link : links) link.leave();
    super.onDestroy();
  }
}
