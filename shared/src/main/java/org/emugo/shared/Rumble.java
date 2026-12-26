package org.emugo.shared;

import android.content.Context;
import android.os.Build;
import android.os.CombinedVibration;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.view.InputDevice;

/**
 * Plays the game's rumble on the controller in use, or on the handheld's own motor when the
 * controller has none. Strong and weak motors map to the controller's first and second vibrator
 * when it has two; with one vibrator, or on the device motor, the stronger of the two plays.
 */
public final class Rumble {
  private final Vibrator deviceMotor;
  private final Object lock = new Object();
  private InputDevice device;
  private int strong, weak;
  private boolean paused, playing;

  /** deviceFallback: use the handheld's own motor when the controller has none (player 1). */
  public Rumble(Context context, boolean deviceFallback) {
    Vibrator motor = null;
    if (Build.VERSION.SDK_INT >= 31) {
      VibratorManager manager = context.getSystemService(VibratorManager.class);
      if (manager != null) motor = manager.getDefaultVibrator();
    } else {
      motor = context.getSystemService(Vibrator.class);
    }
    deviceMotor = deviceFallback && motor != null && motor.hasVibrator() ? motor : null;
  }

  /** The controller the player last used; rumble follows it. */
  public void useDevice(InputDevice next) {
    if (next == null || next.isVirtual()) return;
    synchronized (lock) {
      if (device != null && device.getId() == next.getId()) return;
      cancelLocked();
      device = next;
      applyLocked();
    }
  }

  public void set(int strong, int weak) {
    synchronized (lock) {
      if (this.strong == strong && this.weak == weak) return;
      this.strong = strong;
      this.weak = weak;
      applyLocked();
    }
  }

  public void setPaused(boolean value) {
    synchronized (lock) {
      paused = value;
      applyLocked();
    }
  }

  public void stop() {
    synchronized (lock) {
      strong = weak = 0;
      cancelLocked();
    }
  }

  private static int amplitude(int strength) {
    return strength <= 0 ? 0 : Math.max(1, Math.min(255, strength * 255 / 0xffff));
  }

  /** Repeats until cancelled, so a motor the game leaves on keeps running. */
  private static VibrationEffect constant(int amplitude) {
    return VibrationEffect.createWaveform(new long[] {1000}, new int[] {amplitude}, 0);
  }

  private void applyLocked() {
    int s = paused ? 0 : amplitude(strong);
    int w = paused ? 0 : amplitude(weak);
    if (s == 0 && w == 0) {
      cancelLocked();
      return;
    }
    try {
      if (playController(s, w)) {
        playing = true;
        return;
      }
      if (deviceMotor != null) {
        deviceMotor.vibrate(constant(Math.max(s, w)));
        playing = true;
      }
    } catch (RuntimeException ignored) {
      // A controller that disconnected mid-call.
    }
  }

  private boolean playController(int s, int w) {
    InputDevice d = device;
    if (d == null) return false;
    if (Build.VERSION.SDK_INT >= 31) {
      VibratorManager manager = d.getVibratorManager();
      int[] ids = manager.getVibratorIds();
      if (ids.length == 0) return false;
      if (ids.length == 1) {
        manager.vibrate(CombinedVibration.createParallel(constant(Math.max(s, w))));
        return true;
      }
      CombinedVibration.ParallelCombination both = CombinedVibration.startParallel();
      if (s > 0) both.addVibrator(ids[0], constant(s));
      if (w > 0) both.addVibrator(ids[1], constant(w));
      manager.vibrate(both.combine());
      return true;
    }
    Vibrator motor = d.getVibrator();
    if (motor == null || !motor.hasVibrator()) return false;
    motor.vibrate(constant(Math.max(s, w)));
    return true;
  }

  private void cancelLocked() {
    if (!playing) return;
    playing = false;
    try {
      InputDevice d = device;
      if (d != null) {
        if (Build.VERSION.SDK_INT >= 31) d.getVibratorManager().cancel();
        else if (d.getVibrator() != null) d.getVibrator().cancel();
      }
      if (deviceMotor != null) deviceMotor.cancel();
    } catch (RuntimeException ignored) {
    }
  }
}
