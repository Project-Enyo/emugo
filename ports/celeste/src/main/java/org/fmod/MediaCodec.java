package org.fmod;

/**
 * FMOD's library wants this class to be there. It is for sounds in formats that Android decodes,
 * such as AAC, of which the game has none.
 */
public final class MediaCodec {
  public boolean init(long codec) {
    return false;
  }

  public int read(byte[] samples, int count) {
    return 0;
  }

  public void seek(int position) {}

  public void release() {}

  public long getLength() {
    return 0;
  }

  public int getSampleRate() {
    return 0;
  }

  public int getChannelCount() {
    return 0;
  }

  // The library refuses to load without these two.
  private static native int fmodReadAt(long codec, long position, byte[] buffer, int offset, int size);
  private static native long fmodGetSize(long codec);
}
