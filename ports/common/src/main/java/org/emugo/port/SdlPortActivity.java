package org.emugo.port;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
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
import java.util.HashSet;
import java.util.List;
import java.util.Set;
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
  private Rumble[] rumbles = {};
  private int width, height;
  private boolean shown, stopping;
  private int player;
  private long started;
  private Consumer<Bitmap> screenshot;

  // Input as it is now.
  private static final class Pad {
    int keys, hat;
    boolean l2, r2;
    final float[] axes = new float[6];
    /** The controller, or null while there is none. */
    String device;
  }

  private Pad[] pads;

  // ---- For the port ----
  /**
   * How many people play on this device, each with a controller; 4 at most. With one, every
   * controller is theirs.
   */
  protected int players() {
    return 1;
  }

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

  /**
   * Width by height of the game's screen, for a game made for one shape: the rest of the device's
   * screen is left to the border, and picture() is not asked. 0 for the whole screen.
   */
  protected float screenShape() {
    return 0;
  }

  /** The most lines the game draws; Android scales them to the screen. */
  protected int maxLines() {
    return MAX_HEIGHT;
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
    pads = new Pad[players()];
    for (int i = 0; i < pads.length; i++) pads[i] = new Pad();
    if (getIntent().getBooleanExtra(EXTRA_RUMBLE, true)) {
      rumbles = new Rumble[pads.length];
      // Only the first player may hold the device itself.
      for (int i = 0; i < rumbles.length; i++) rumbles[i] = new Rumble(this, i == 0);
    }
    float shape = screenShape();
    view = new SurfaceView(this) {
      @Override
      protected void onMeasure(int w, int h) {
        super.onMeasure(w, h);
        if (shape <= 0) return;
        int width = getMeasuredWidth(), height = getMeasuredHeight();
        setMeasuredDimension(Math.min(width, Math.round(height * shape)),
            Math.min(height, Math.round(width / shape)));
      }
    };
    if (shape > 0) {
      view.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> setPicture(new RectF(l, t, r, b)));
    }
    view.getHolder().addCallback(this);
    view.setOnTouchListener((v, event) -> onTouch(event));
    parent.addView(view, 0, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
    message(localized(org.emugo.port.R.string.port_loading));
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

  /** The first picture is there. */
  @SuppressWarnings("unused")
  private static void onDrawn() {
    current.clearMessage();
  }

  @SuppressWarnings("unused")
  private static void onPlayTogether() {
    current.playTogether();
  }

  @SuppressWarnings("unused")
  private static void onRole(int player) {
    current.playAs(player);
  }

  /** Whether this game can go on without a screen; see goesOnBehindMenu(). */
  protected boolean worksUnseen() {
    return false;
  }

  @Override
  protected final boolean goesOnBehindMenu() {
    return player != 0 && worksUnseen();
  }

  @Override
  protected void goOnBehindMenu() {
    letGo();
    for (Rumble rumble : rumbles) rumble.setPaused(true);
    nativeBehindMenu(true);
  }

  @Override
  protected void playerChanged(int player) {
    this.player = player;
    nativePlayer(player);
  }

  @SuppressWarnings("unused")
  private static void onRumble(int pad, int low, int high) {
    Rumble[] rumbles = current.rumbles;
    if (pad < rumbles.length) rumbles[pad].set(low, high);
  }

  @Override
  protected void setPaused(boolean paused) {
    if (paused) letGo();
    nativeBehindMenu(false);
    for (Rumble rumble : rumbles) rumble.setPaused(paused);
    nativePause(paused);
    if (!paused && screenshot != null) copyPicture(SCREENSHOT_TRIES);
  }

  /** As if the player had let go of every button. */
  private void letGo() {
    for (int i = 0; i < pads.length; i++) {
      Pad pad = pads[i];
      pad.keys = pad.hat = 0;
      pad.l2 = pad.r2 = false;
      java.util.Arrays.fill(pad.axes, 0);
      if (i == 0 || pad.device != null) sendPad(i);
    }
  }

  @Override
  protected void stopGame() {
    stopping = true;
    for (Rumble rumble : rumbles) rumble.stop();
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
      height = Math.min(h, maxLines());
      width = Math.round((float) w * height / h);
      holder.setFixedSize(width, height);
      if (screenShape() <= 0) setPicture(picture(w, h));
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
    RectF area = screenShape() > 0 ? new RectF(0, 0, width, height) : picture(width, height);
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
    if (rumbles.length > 0 && KeyEvent.isGamepadButton(event.getKeyCode())) {
      int pad = padOf(event.getDevice());
      if (pad >= 0) rumbles[pad].useDevice(event.getDevice());
    }
    return super.dispatchKeyEvent(event);
  }

  /**
   * The player a controller belongs to, or -1 when all have one. The first one used is player 1.
   * The device's own controls are one controller. One that is gone leaves its place to a new one,
   * but gets it back if it returns before that.
   */
  private int padOf(InputDevice device) {
    if (pads.length == 1 || device == null || device.isVirtual()) return 0;
    String id = device.isExternal() ? device.getDescriptor() : "built-in";
    for (int i = 0; i < pads.length; i++)
      if (id.equals(pads[i].device)) return i;
    for (int i = 0; i < pads.length; i++)
      if (pads[i].device == null) return take(i, id);
    Set<String> connected = new HashSet<>();
    connected.add("built-in");
    for (int other : InputDevice.getDeviceIds()) {
      InputDevice found = InputDevice.getDevice(other);
      if (found != null) connected.add(found.getDescriptor());
    }
    for (int i = 0; i < pads.length; i++)
      if (!connected.contains(pads[i].device)) return take(i, id);
    return -1;
  }

  private int take(int pad, String device) {
    pads[pad] = new Pad();
    pads[pad].device = device;
    return pad;
  }

  @Override
  protected boolean onKey(int key, boolean down) {
    return onKey(null, key, down);
  }

  @Override
  protected boolean onKey(InputDevice device, int key, boolean down) {
    int bit = bit(key);
    if (bit == 0 && key != KeyEvent.KEYCODE_BUTTON_L2 && key != KeyEvent.KEYCODE_BUTTON_R2) return false;
    int number = padOf(device);
    if (number < 0) return true;
    Pad pad = pads[number];
    if (key == KeyEvent.KEYCODE_BUTTON_L2) pad.l2 = down;
    else if (key == KeyEvent.KEYCODE_BUTTON_R2) pad.r2 = down;
    else pad.keys = down ? pad.keys | bit : pad.keys & ~bit;
    sendPad(number);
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
    int number = padOf(event.getDevice());
    if (number < 0) return true;
    Pad pad = pads[number];
    float[] axes = pad.axes;
    pad.hat = (x < -0.5f ? LEFT : x > 0.5f ? RIGHT : 0) | (y < -0.5f ? UP : y > 0.5f ? DOWN : 0);
    axes[0] = event.getAxisValue(MotionEvent.AXIS_X);
    axes[1] = event.getAxisValue(MotionEvent.AXIS_Y);
    axes[2] = event.getAxisValue(MotionEvent.AXIS_Z);
    axes[3] = event.getAxisValue(MotionEvent.AXIS_RZ);
    axes[4] = Math.max(event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_BRAKE));
    axes[5] = Math.max(event.getAxisValue(MotionEvent.AXIS_RTRIGGER), event.getAxisValue(MotionEvent.AXIS_GAS));
    sendPad(number);
    return true;
  }

  /** For games that use a touch screen; the others ignore it. */
  private boolean onTouch(MotionEvent event) {
    int action = event.getActionMasked(), lifted = event.getActionIndex();
    boolean over = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL;
    for (int i = 0; i < event.getPointerCount(); i++)
      nativeTouch(event.getPointerId(i),
          !over && !(action == MotionEvent.ACTION_POINTER_UP && i == lifted),
          Math.round(event.getX(i) * width / Math.max(1, view.getWidth())),
          Math.round(event.getY(i) * height / Math.max(1, view.getHeight())));
    return true;
  }

  private void sendPad(int number) {
    Pad pad = pads[number];
    float[] axes = pad.axes;
    nativePad(number, pad.keys | pad.hat, stick(axes[0]), stick(axes[1]), stick(axes[2]),
        stick(axes[3]), trigger(pad.l2 ? 1 : axes[4]), trigger(pad.r2 ? 1 : axes[5]));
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
  private static native void nativeBehindMenu(boolean value);
  private static native void nativeQuit();
  private static native void nativePlayer(int player);
  private static native void nativeTouch(int finger, boolean down, int x, int y);
  private static native void nativePad(int pad, int buttons, int lx, int ly, int rx, int ry, int lt,
      int rt);
}
