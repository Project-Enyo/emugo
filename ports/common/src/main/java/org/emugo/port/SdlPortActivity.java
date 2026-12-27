package org.emugo.port;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.widget.FrameLayout;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.emugo.shared.Rumble;

/**
 * A port whose game uses SDL: its screen, controller, sound and life cycle. The native half is
 * common/src/main/cpp, which each port builds into its own library and loads.
 */
public abstract class SdlPortActivity extends PortActivity implements SurfaceHolder.Callback {
  private static final String TAG = "EmuGo-port";
  /** Games are drawn at 1080 lines at most; Android scales the picture. */
  private static final int MAX_HEIGHT = 1080;
  // SDL's controller buttons, as bits.
  private static final int A = 1, B = 1 << 1, X = 1 << 2, Y = 1 << 3, BACK = 1 << 4, START = 1 << 6,
      LEFT_STICK = 1 << 7, RIGHT_STICK = 1 << 8, L = 1 << 9, R = 1 << 10, UP = 1 << 11,
      DOWN = 1 << 12, LEFT = 1 << 13, RIGHT = 1 << 14;
  private static final int SCREENSHOT_TRIES = 20;

  private static SdlPortActivity current;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final CountDownLatch over = new CountDownLatch(1);
  private SurfaceView view;
  private Rumble rumble;
  private int width, height;
  private boolean shown, stopping;
  private long started;
  private Consumer<Bitmap> screenshot;

  // Input as it is now.
  private int keys, hat;
  private boolean l2, r2;
  private final float[] axes = new float[6];

  // ---- For the port ----
  /** Environment variables for the game, as name, value, name, value... Runs in the background. */
  protected abstract String[] environment(File files, File saves) throws Exception;

  /** What went wrong when the game ended with this code, or null. */
  protected String error(int code) {
    return code == 0 ? null : "(" + code + ")";
  }

  /** Where the game draws on a screen of this size, without its own black bars. */
  protected RectF picture(int w, int h) {
    return new RectF(0, 0, w, h);
  }

  /** The game has ended; on the main thread. */
  protected void gameStopped() {}

  /** These engines keep global state and cannot be started twice in a process. */
  @Override
  protected boolean needsNewProcess() {
    return true;
  }

  // ---- Game ----
  @Override
  protected void startGame(FrameLayout parent, File files, File saves) {
    current = this;
    started = System.currentTimeMillis();
    if (getIntent().getBooleanExtra(EXTRA_RUMBLE, true)) rumble = new Rumble(this, true);
    view = new SurfaceView(this);
    view.getHolder().addCallback(this);
    parent.addView(view, 0, new FrameLayout.LayoutParams(-1, -1));
    new Thread(() -> {
      try {
        List<String> environment = new ArrayList<>();
        Collections.addAll(environment, "HOME", getFilesDir().getPath(), "TMPDIR",
            getCacheDir().getPath(), "SDL_VIDEODRIVER", "emugo", "SDL_VIDEO_EGL_DRIVER",
            "libEGL.so", "SDL_VIDEO_GL_DRIVER", "libGLESv2.so");
        Collections.addAll(environment, environment(files, saves));
        nativeStart(files.getPath(), new File(getFilesDir(), "log.txt").getPath(),
            environment.toArray(new String[0]),
            "PlayStation".equals(getIntent().getStringExtra(EXTRA_LAYOUT)));
      } catch (Exception e) {
        Log.e(TAG, "Cannot start", e);
        over.countDown();
        failed(String.valueOf(e.getMessage()));
      }
    }, "Game start").start();
  }

  /** When the game was started, for looking up its own reports. */
  protected final long started() {
    return started;
  }

  /** Called on the game's thread. */
  @SuppressWarnings("unused")
  private static void onEnded(int code) {
    SdlPortActivity activity = current;
    activity.over.countDown();
    String error = activity.error(code);
    if (error == null || activity.stopping) activity.gameEnded();
    else activity.failed(error);
  }

  @SuppressWarnings("unused")
  private static void onRumble(int low, int high) {
    Rumble rumble = current.rumble;
    if (rumble != null) rumble.set(low, high);
  }

  @Override
  protected void setPaused(boolean paused) {
    if (paused) {
      keys = hat = 0;
      l2 = r2 = false;
      java.util.Arrays.fill(axes, 0);
      sendPad();
    }
    if (rumble != null) rumble.setPaused(paused);
    nativePause(paused);
    if (!paused && screenshot != null) copyPicture(SCREENSHOT_TRIES);
  }

  @Override
  protected void stopGame() {
    stopping = true;
    if (rumble != null) rumble.stop();
    // Before it has drawn anything there is nothing to save, and the process ends anyway.
    if (!shown) return;
    nativeQuit();
    try {
      if (!over.await(3, TimeUnit.SECONDS)) Log.w(TAG, "The game did not end in time");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    gameStopped();
  }

  // ---- Picture ----
  @Override
  public void surfaceCreated(SurfaceHolder holder) {}

  @Override
  public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {
    if (width == 0) {
      // The size stays for as long as the game runs; Android scales it should the screen change.
      height = Math.min(h, MAX_HEIGHT);
      width = Math.round((float) w * height / h);
      holder.setFixedSize(width, height);
      setPicture(picture(w, h));
    }
    if (w != width || h != height) return;
    Surface surface = holder.getSurface();
    if (Build.VERSION.SDK_INT >= 30)
      surface.setFrameRate(60, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE);
    shown = true;
    nativeSurface(surface, width, height);
  }

  @Override
  public void surfaceDestroyed(SurfaceHolder holder) {
    nativeSurface(null, 0, 0);
  }

  @Override
  protected void takeScreenshot(Consumer<Bitmap> done) {
    screenshot = done;
  }

  /** The surface may be new after the menu, so this waits until there is a picture on it. */
  private void copyPicture(int tries) {
    Consumer<Bitmap> done = screenshot;
    if (done == null) return;
    if (tries == 0 || isDestroyed()) {
      screenshot = null;
      done.accept(null);
      return;
    }
    Runnable again = () -> main.postDelayed(() -> copyPicture(tries - 1), 100);
    if (!view.getHolder().getSurface().isValid()) {
      again.run();
      return;
    }
    RectF area = picture(width, height);
    Rect source = new Rect();
    area.round(source);
    Bitmap bitmap = Bitmap.createBitmap(source.width(), source.height(), Bitmap.Config.ARGB_8888);
    try {
      PixelCopy.request(view, source, bitmap, result -> {
        if (result != PixelCopy.SUCCESS) {
          again.run();
          return;
        }
        screenshot = null;
        done.accept(bitmap);
      }, main);
    } catch (IllegalArgumentException e) {
      again.run();
    }
  }

  // ---- Input ----
  @Override
  public boolean dispatchKeyEvent(KeyEvent event) {
    if (rumble != null && KeyEvent.isGamepadButton(event.getKeyCode())) rumble.useDevice(event.getDevice());
    return super.dispatchKeyEvent(event);
  }

  @Override
  protected boolean onKey(int key, boolean down) {
    if (key == KeyEvent.KEYCODE_BUTTON_L2) l2 = down;
    else if (key == KeyEvent.KEYCODE_BUTTON_R2) r2 = down;
    else {
      int bit = bit(key);
      if (bit == 0) return false;
      keys = down ? keys | bit : keys & ~bit;
    }
    sendPad();
    return true;
  }

  private static int bit(int key) {
    switch (key) {
      case KeyEvent.KEYCODE_BUTTON_A:
      case KeyEvent.KEYCODE_DPAD_CENTER:
        return A;
      case KeyEvent.KEYCODE_BUTTON_B: return B;
      case KeyEvent.KEYCODE_BUTTON_X: return X;
      case KeyEvent.KEYCODE_BUTTON_Y: return Y;
      case KeyEvent.KEYCODE_BUTTON_SELECT: return BACK;
      case KeyEvent.KEYCODE_BUTTON_START: return START;
      case KeyEvent.KEYCODE_BUTTON_THUMBL: return LEFT_STICK;
      case KeyEvent.KEYCODE_BUTTON_THUMBR: return RIGHT_STICK;
      case KeyEvent.KEYCODE_BUTTON_L1: return L;
      case KeyEvent.KEYCODE_BUTTON_R1: return R;
      case KeyEvent.KEYCODE_DPAD_UP: return UP;
      case KeyEvent.KEYCODE_DPAD_DOWN: return DOWN;
      case KeyEvent.KEYCODE_DPAD_LEFT: return LEFT;
      case KeyEvent.KEYCODE_DPAD_RIGHT: return RIGHT;
      default: return 0;
    }
  }

  @Override
  protected boolean onMotion(MotionEvent event) {
    if (!event.isFromSource(InputDevice.SOURCE_CLASS_JOYSTICK)
        || event.getActionMasked() != MotionEvent.ACTION_MOVE)
      return false;
    float x = event.getAxisValue(MotionEvent.AXIS_HAT_X), y = event.getAxisValue(MotionEvent.AXIS_HAT_Y);
    hat = (x < -0.5f ? LEFT : x > 0.5f ? RIGHT : 0) | (y < -0.5f ? UP : y > 0.5f ? DOWN : 0);
    axes[0] = event.getAxisValue(MotionEvent.AXIS_X);
    axes[1] = event.getAxisValue(MotionEvent.AXIS_Y);
    axes[2] = event.getAxisValue(MotionEvent.AXIS_Z);
    axes[3] = event.getAxisValue(MotionEvent.AXIS_RZ);
    axes[4] = Math.max(event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_BRAKE));
    axes[5] = Math.max(event.getAxisValue(MotionEvent.AXIS_RTRIGGER), event.getAxisValue(MotionEvent.AXIS_GAS));
    sendPad();
    return true;
  }

  private void sendPad() {
    nativePad(keys | hat, stick(axes[0]), stick(axes[1]), stick(axes[2]), stick(axes[3]),
        trigger(l2 ? 1 : axes[4]), trigger(r2 ? 1 : axes[5]));
  }

  private static int stick(float value) {
    return Math.round(Math.max(-1, Math.min(1, value)) * 32767);
  }

  /** At rest a trigger is at the lowest value. */
  private static int trigger(float value) {
    return Math.round(Math.max(0, Math.min(1, value)) * 65535) - 32768;
  }

  // ---- src/main/cpp/host.c ----
  private static native void nativeStart(String folder, String log, String[] environment,
      boolean playstation);
  private static native void nativeSurface(Surface surface, int width, int height);
  private static native void nativePause(boolean paused);
  private static native void nativeQuit();
  private static native void nativePad(int buttons, int lx, int ly, int rx, int ry, int lt, int rt);
}
