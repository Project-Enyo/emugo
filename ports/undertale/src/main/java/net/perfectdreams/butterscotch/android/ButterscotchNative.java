package net.perfectdreams.butterscotch.android;

/**
 * Butterscotch's JNI interface; the library looks this class up by name. Everything from
 * startRunner on must run on the thread that owns the EGL context.
 */
public final class ButterscotchNative {
  public static final int CONTINUE = 0, SHOULD_EXIT = 1, CONTINUE_NO_SWAP = 2;

  static {
    System.loadLibrary("butterscotch");
  }

  private ButterscotchNative() {}

  public static native boolean startRunner(String dataWin, String saves, int osType, int framebuffer);
  public static native void beginFrame();
  public static native void onKeyDown(int key);
  public static native void onKeyUp(int key);
  public static native int stepAndDraw(int width, int height, float seconds);
  public static native int getTargetFrameHz();
  /** x, y, width and height of the game in the window, as of the last frame. */
  public static native void getViewport(int[] out);
  public static native void suspendAudio();
  public static native void resumeAudio();
  public static native void stopRunner();

  // Called by the library.
  static void onTitleChanged(String title) {}
  static void onGameSizeChanged(int width, int height) {}
}
