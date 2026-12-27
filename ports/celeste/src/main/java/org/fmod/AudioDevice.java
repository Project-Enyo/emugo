package org.fmod;

/**
 * FMOD's library wants this class to be there. It is for Android versions without AAudio, which this
 * add-on does not run on.
 */
public final class AudioDevice {
  public boolean init(int a, int b, int c, int d) {
    return false;
  }

  public void write(short[] samples, int count) {}

  public void close() {}
}
