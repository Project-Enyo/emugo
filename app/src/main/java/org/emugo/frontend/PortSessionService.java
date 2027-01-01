package org.emugo.frontend;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

/**
 * Keeps EmuGo! running while two devices play a port together: the add-on is in front then, and
 * Android would freeze EmuGo!, which holds the connection.
 */
public final class PortSessionService extends Service {
  private static final String CHANNEL = "port_session";
  private static final int NOTIFICATION_ID = 4805;
  private static final String ACTION_LEAVE = "org.emugo.frontend.LEAVE_PORT_SESSION";

  /** Call while EmuGo! is still in front. */
  static void start(Context context) {
    try {
      context.startService(new Intent(context, PortSessionService.class));
    } catch (IllegalStateException | SecurityException e) {
      Log.w("EmuGo-net", "Session service not started: " + e.getMessage());
    }
  }

  static void stop(Context context) {
    context.stopService(new Intent(context, PortSessionService.class));
  }

  @Override
  public int onStartCommand(Intent intent, int flags, int startId) {
    PortLink link = PortLink.current;
    if (link != null && intent != null && ACTION_LEAVE.equals(intent.getAction())) {
      PortLink.leaveAll();
      link = null;
    }
    if (link == null) {
      stopSelf();
      return START_NOT_STICKY;
    }
    try {
      Notification notification = notification(PortLink.names());
      if (Build.VERSION.SDK_INT >= 34)
        startForeground(
            NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
      else
        startForeground(NOTIFICATION_ID, notification);
    } catch (IllegalStateException | SecurityException e) {
      Log.w("EmuGo-net", "Session service not in front: " + e.getMessage());
    }
    return START_NOT_STICKY;
  }

  private Notification notification(String peer) {
    Context context = L10n.wrap(this);
    getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel(
        CHANNEL, context.getString(R.string.play_together), NotificationManager.IMPORTANCE_LOW));
    PendingIntent leave = PendingIntent.getService(this, 0,
        new Intent(this, PortSessionService.class).setAction(ACTION_LEAVE),
        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    return new Notification.Builder(context, CHANNEL)
        .setSmallIcon(
            getResources().getIdentifier("ic_emugo_mark", "drawable", getPackageName()))
        .setContentTitle(context.getString(R.string.playing_with_x, peer))
        .setOngoing(true)
        .addAction(new Notification.Action.Builder(
            null, context.getString(R.string.leave_session), leave).build())
        .build();
  }

  @Override
  public IBinder onBind(Intent intent) {
    return null;
  }
}
