package org.emugo.port.butterscotch;

import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.util.Log;
import android.view.Surface;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.function.Consumer;
import net.perfectdreams.butterscotch.android.ButterscotchNative;

/** Owns the EGL context and runs Butterscotch frame by frame at the game's own speed. */
final class GameThread extends Thread {
  private static final String TAG = "EmuGo-Butterscotch";
  private final String dataFile, saves;
  private final int osType;
  private final Runnable frame, ended;
  private final Consumer<String> failed;
  private final Consumer<RectF> picture;
  // Guarded by this.
  private final ArrayDeque<Runnable> input = new ArrayDeque<>();
  private Surface surface;
  private boolean paused = true, quit, idle = true;
  private Consumer<Bitmap> screenshot;

  private EGLDisplay display = EGL14.EGL_NO_DISPLAY;
  private EGLContext context = EGL14.EGL_NO_CONTEXT;
  private EGLSurface window = EGL14.EGL_NO_SURFACE;
  private EGLConfig config;

  GameThread(String dataFile, String saves, int osType, Runnable frame, Runnable ended, Consumer<String> failed,
      Consumer<RectF> picture) {
    super(null, null, "EmuGo-Butterscotch", 8 << 20); // GML calls nest deeply
    this.dataFile = dataFile;
    this.saves = saves;
    this.osType = osType;
    this.frame = frame;
    this.ended = ended;
    this.failed = failed;
    this.picture = picture;
  }

  /** Returns once the old surface is no longer used. */
  synchronized void setSurface(Surface value) {
    surface = value;
    notifyAll();
    if (value == null) awaitIdle();
  }

  /** Pausing returns once the game stands still. */
  synchronized void setPaused(boolean value) {
    paused = value;
    notifyAll();
    if (value) awaitIdle();
  }

  /** Calls ButterscotchNative before the next frame, in the order they came. */
  synchronized void input(Runnable call) {
    input.add(call);
  }

  synchronized void screenshot(Consumer<Bitmap> done) {
    screenshot = done;
  }

  void quit() {
    synchronized (this) {
      quit = true;
      notifyAll();
    }
    try {
      join();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private void awaitIdle() {
    while (!idle && isAlive())
      try {
        wait(100);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      }
  }

  @Override
  public void run() {
    boolean started = false;
    try {
      while (true) {
        Surface target;
        synchronized (this) {
          while (!quit && (paused || surface == null)) wait();
          if (quit) return;
          target = surface;
          idle = false;
        }
        try {
          bind(target);
          if (!started) {
            if (!ButterscotchNative.startRunner(dataFile, saves, osType, 0)) {
              failed.accept("game data");
              return;
            }
            started = true;
          }
          ButterscotchNative.resumeAudio();
          if (!play(target)) {
            ended.run();
            return;
          }
        } finally {
          if (started) ButterscotchNative.suspendAudio();
          unbind();
          synchronized (this) {
            idle = true;
            notifyAll();
          }
        }
      }
    } catch (InterruptedException e) {
      // Leaving anyway.
    } catch (RuntimeException e) {
      Log.e(TAG, "The game stopped", e);
      failed.accept(String.valueOf(e.getMessage()));
    } finally {
      if (started) {
        // Freeing textures needs the context, which can be current without a window.
        EGL14.eglMakeCurrent(
            display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, context);
        ButterscotchNative.stopRunner();
      }
      release();
    }
  }

  /** Runs until paused (true) or until the game ended itself (false). */
  private boolean play(Surface target) {
    long next = System.nanoTime(), last = next;
    int[] size = new int[2], area = new int[4], shown = new int[4];
    while (true) {
      ButterscotchNative.beginFrame();
      frame.run();
      synchronized (this) {
        if (quit || paused || surface != target) return true;
        for (Runnable call; (call = input.poll()) != null;) call.run();
      }
      EGL14.eglQuerySurface(display, window, EGL14.EGL_WIDTH, size, 0);
      EGL14.eglQuerySurface(display, window, EGL14.EGL_HEIGHT, size, 1);
      long now = System.nanoTime();
      int result = ButterscotchNative.stepAndDraw(size[0], size[1], (now - last) / 1e9f);
      last = now;
      if (result == ButterscotchNative.SHOULD_EXIT) return false;
      if (result == ButterscotchNative.CONTINUE) {
        ButterscotchNative.getViewport(area);
        if (area[2] > 1 && !Arrays.equals(area, shown)) {
          shown = area.clone();
          picture.accept(new RectF(area[0], area[1], area[0] + area[2], area[1] + area[3]));
        }
        Consumer<Bitmap> wanted;
        synchronized (this) {
          wanted = screenshot;
          screenshot = null;
        }
        if (wanted != null) wanted.accept(read(area, size[1]));
        EGL14.eglSwapBuffers(display, window);
      }
      int hz = ButterscotchNative.getTargetFrameHz();
      long period = 1_000_000_000L / (hz > 0 ? hz : 30);
      next += period;
      now = System.nanoTime();
      if (next < now - 3 * period) next = now; // too slow or a long load: do not race to catch up
      while (next > (now = System.nanoTime())) {
        long left = next - now;
        java.util.concurrent.locks.LockSupport.parkNanos(left);
      }
    }
  }

  /** The game's part of the frame just drawn. */
  private static Bitmap read(int[] area, int windowHeight) {
    int width = area[2], height = area[3];
    if (width < 1 || height < 1) return null;
    ByteBuffer pixels = ByteBuffer.allocateDirect(width * height * 4);
    GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
    GLES20.glReadPixels(area[0], windowHeight - area[1] - height, width, height, GLES20.GL_RGBA,
        GLES20.GL_UNSIGNED_BYTE, pixels);
    Bitmap raw = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
    raw.setHasAlpha(false);
    raw.copyPixelsFromBuffer(pixels);
    Matrix flip = new Matrix(); // OpenGL counts rows from the bottom
    flip.setScale(1, -1);
    return Bitmap.createBitmap(raw, 0, 0, width, height, flip, false);
  }

  // ---- EGL ----
  private void bind(Surface target) {
    int[] none = {EGL14.EGL_NONE};
    if (context == EGL14.EGL_NO_CONTEXT) {
      display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
      int[] version = new int[2];
      check(EGL14.eglInitialize(display, version, 0, version, 1), "eglInitialize");
      int[] wanted = {EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT, EGL14.EGL_RENDERABLE_TYPE,
          0x40 /* ES 3 */, EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
          EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE};
      EGLConfig[] configs = new EGLConfig[1];
      int[] count = new int[1];
      check(EGL14.eglChooseConfig(display, wanted, 0, configs, 0, 1, count, 0) && count[0] > 0,
          "eglChooseConfig");
      config = configs[0];
      context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
          new int[] {EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE}, 0);
      check(context != EGL14.EGL_NO_CONTEXT, "eglCreateContext");
    }
    window = EGL14.eglCreateWindowSurface(display, config, target, none, 0);
    check(window != EGL14.EGL_NO_SURFACE, "eglCreateWindowSurface");
    check(EGL14.eglMakeCurrent(display, window, window, context), "eglMakeCurrent");
  }

  private void unbind() {
    if (window == EGL14.EGL_NO_SURFACE) return;
    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
    EGL14.eglDestroySurface(display, window);
    window = EGL14.EGL_NO_SURFACE;
  }

  private void release() {
    if (display == EGL14.EGL_NO_DISPLAY) return;
    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
    if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context);
    EGL14.eglTerminate(display);
  }

  private static void check(boolean ok, String call) {
    if (!ok)
      throw new IllegalStateException(call + " 0x" + Integer.toHexString(EGL14.eglGetError()));
  }
}
