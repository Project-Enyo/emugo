package org.emugo.frontend;

import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/**
 * Keeps EmuGo! connected to Discord while an Android game, a port or another emulator it launched
 * is in front; without it Android would freeze the process. Runs until the launcher reappears or the player taps "Stop
 * showing", and hides the game while the screen is locked.
 */
public final class AwayPresenceService extends Service {
  private static final String CHANNEL = "discord_playing";
  private static final int NOTIFICATION_ID = 4804;
  private static final String ACTION_STOP = "org.emugo.frontend.STOP_AWAY_PRESENCE";

  private final BroadcastReceiver screen = new BroadcastReceiver() {
    @Override
    public void onReceive(Context context, Intent intent) {
      if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
        DiscordPresence.setLocked(true);
        return;
      }
      KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
      if (Intent.ACTION_USER_PRESENT.equals(intent.getAction()) || keyguard == null
          || !keyguard.isKeyguardLocked())
        DiscordPresence.setLocked(false);
    }
  };

  /**
   * Call while EmuGo! is still in front. A plain start: unlike startForegroundService it may be
   * stopped again before the service came up.
   */
  static void start(Context context) {
    try {
      context.startService(new Intent(context, AwayPresenceService.class));
    } catch (IllegalStateException | SecurityException e) {
      android.util.Log.w("EmuGo-Discord", "Presence service not started: " + e.getMessage());
    }
  }

  static void stop(Context context) {
    context.stopService(new Intent(context, AwayPresenceService.class));
  }

  @Override
  public void onCreate() {
    super.onCreate();
    IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
    filter.addAction(Intent.ACTION_SCREEN_ON);
    filter.addAction(Intent.ACTION_USER_PRESENT);
    registerReceiver(screen, filter); // system broadcasts only
  }

  @Override
  public int onStartCommand(Intent intent, int flags, int startId) {
    if (intent != null && ACTION_STOP.equals(intent.getAction())) DiscordPresence.endAway();
    String game = DiscordPresence.awayGame();
    if (game == null) {
      stopSelf();
      return START_NOT_STICKY;
    }
    try {
      Notification notification = notification(game);
      if (Build.VERSION.SDK_INT >= 34)
        startForeground(
            NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
      else
        startForeground(NOTIFICATION_ID, notification);
    } catch (IllegalStateException | SecurityException e) {
      android.util.Log.w("EmuGo-Discord", "Presence service not in front: " + e.getMessage());
    }
    return START_NOT_STICKY;
  }

  private Notification notification(String game) {
    Context context = L10n.wrap(this);
    NotificationManager manager = getSystemService(NotificationManager.class);
    manager.createNotificationChannel(new NotificationChannel(CHANNEL,
        context.getString(R.string.discord_playing_channel), NotificationManager.IMPORTANCE_LOW));
    PendingIntent stop = PendingIntent.getService(this, 0,
        new Intent(this, AwayPresenceService.class).setAction(ACTION_STOP),
        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    return new Notification.Builder(context, CHANNEL)
        .setSmallIcon(
            getResources().getIdentifier("ic_emugo_mark", "drawable", getPackageName()))
        .setContentTitle(game)
        .setContentText(context.getString(R.string.discord_playing_text))
        .setOngoing(true)
        .addAction(new Notification.Action.Builder(
            null, context.getString(R.string.discord_stop_showing), stop).build())
        .build();
  }

  @Override
  public void onDestroy() {
    unregisterReceiver(screen);
    super.onDestroy();
  }

  @Override
  public IBinder onBind(Intent intent) {
    return null;
  }
}
