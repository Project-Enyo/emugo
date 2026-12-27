package org.fmod;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;

/**
 * What FMOD's library asks Android through Java. EmuGo!'s own code in place of FMOD's fmod.jar, which
 * the add-on may not contain; the library looks for these names.
 */
public final class FMOD {
  private static Context context;
  private static BroadcastReceiver headphones;
  private static AudioDeviceCallback devices;

  private FMOD() {}

  public static void init(Context from) {
    close();
    context = from.getApplicationContext();
    headphones = new BroadcastReceiver() {
      @Override
      public void onReceive(Context c, Intent intent) {
        OutputAAudioHeadphonesChanged();
      }
    };
    context.registerReceiver(headphones, new IntentFilter(Intent.ACTION_HEADSET_PLUG));
    devices = new AudioDeviceCallback() {
      @Override
      public void onAudioDevicesAdded(AudioDeviceInfo[] added) {
        changed(added);
      }

      @Override
      public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) {
        changed(removed);
      }
    };
    audio().registerAudioDeviceCallback(devices, new Handler(Looper.getMainLooper()));
  }

  public static void close() {
    if (context == null) return;
    context.unregisterReceiver(headphones);
    audio().unregisterAudioDeviceCallback(devices);
    context = null;
  }

  private static void changed(AudioDeviceInfo[] infos) {
    boolean input = false, output = false;
    for (AudioDeviceInfo info : infos) {
      input |= info.isSource();
      output |= info.isSink();
    }
    if (input) SetInputEnumerationChanged();
    if (output) SetOutputEnumerationChanged();
  }

  // ---- Called by the library ----
  public static boolean checkInit() {
    return context != null;
  }

  public static AssetManager getAssetManager() {
    return context == null ? null : context.getAssets();
  }

  public static boolean supportsSpatial() {
    return false; // the game is in stereo
  }

  public static boolean supportsLowLatency() {
    int block = getOutputBlockSize();
    return feature(PackageManager.FEATURE_AUDIO_LOW_LATENCY) && block > 0 && block <= 1024
        && !isBluetoothOn();
  }

  public static boolean supportsAAudio() {
    return true; // since Android 8.1
  }

  public static int getOutputSampleRate() {
    return property(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE);
  }

  public static int getOutputBlockSize() {
    return property(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER);
  }

  public static boolean isBluetoothOn() {
    return context != null && (audio().isBluetoothA2dpOn() || audio().isBluetoothScoOn());
  }

  public static AudioDeviceInfo[] getAudioDevices(int flags) {
    return context == null ? new AudioDeviceInfo[0] : audio().getDevices(flags);
  }

  /** The game's sounds are plain files. */
  public static int fileDescriptorFromUri(String uri) {
    return -1;
  }

  private static native void OutputAAudioHeadphonesChanged();
  private static native void SetInputEnumerationChanged();
  private static native void SetOutputEnumerationChanged();

  private static AudioManager audio() {
    return context.getSystemService(AudioManager.class);
  }

  private static boolean feature(String name) {
    return context != null && context.getPackageManager().hasSystemFeature(name);
  }

  private static int property(String name) {
    try {
      return context == null ? 0 : Integer.parseInt(audio().getProperty(name));
    } catch (NumberFormatException e) {
      return 0;
    }
  }
}
