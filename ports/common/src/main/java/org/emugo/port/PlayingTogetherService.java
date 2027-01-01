package org.emugo.port;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;

/**
 * Does nothing itself. EmuGo! is bound to it while others play along, so that Android gives the game
 * as much of the processor behind EmuGo!'s menu as in front of it, and does not end it.
 */
public final class PlayingTogetherService extends Service {
  @Override
  public IBinder onBind(Intent intent) {
    return new Binder();
  }
}
