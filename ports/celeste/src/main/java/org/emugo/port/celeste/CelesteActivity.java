package org.emugo.port.celeste;

import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.system.ErrnoException;
import android.system.Os;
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
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.emugo.port.PortActivity;
import org.emugo.shared.Rumble;

/** Celeste from the player's own copy, run by .NET with SDL, FNA3D and FMOD built for Android. */
public final class CelesteActivity extends PortActivity implements SurfaceHolder.Callback {
  private static final String TAG = "EmuGo-Celeste";
  /** Loading screens and menus are drawn at 1080 lines at most; the game itself at 180. */
  private static final int MAX_HEIGHT = 1080;
  // SDL's controller buttons, as bits.
  private static final int A = 1, B = 1 << 1, X = 1 << 2, Y = 1 << 3, BACK = 1 << 4, START = 1 << 6,
      LEFT_STICK = 1 << 7, RIGHT_STICK = 1 << 8, L = 1 << 9, R = 1 << 10, UP = 1 << 11,
      DOWN = 1 << 12, LEFT = 1 << 13, RIGHT = 1 << 14;
  private static final int SCREENSHOT_TRIES = 20;

  static {
    // FMOD first, by name: that is how it learns about the Java side.
    System.loadLibrary("fmod");
    System.loadLibrary("fmodstudio");
    System.loadLibrary("emugo_celeste");
  }

  private static CelesteActivity current;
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

  // ---- Files ----
  /** Without FNA.dll it is the Windows version for XNA, which cannot run here. */
  @Override
  protected String[] markers() {
    return new String[] {"FNA.dll"};
  }

  @Override
  protected boolean wanted(String path) {
    return path.startsWith("Content/") || path.equals("Celeste.exe") || path.equals("Celeste.Content.dll")
        || path.equals("FNA.dll") || path.equals("Steamworks.NET.dll")
        || path.equals("gamecontrollerdb.txt");
  }

  /** .NET cannot be started twice in a process. */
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
    org.fmod.FMOD.init(this);
    view = new SurfaceView(this);
    view.getHolder().addCallback(this);
    parent.addView(view, 0, new FrameLayout.LayoutParams(-1, -1));
    new Thread(() -> {
      try {
        File dotnet = unpackDotnet();
        nativeStart(dotnet.getPath(), files.getPath(), getApplicationInfo().nativeLibraryDir,
            new File(getFilesDir(), "log.txt").getPath(), environment(saves),
            "PlayStation".equals(getIntent().getStringExtra(EXTRA_LAYOUT)));
      } catch (Exception e) {
        Log.e(TAG, "Cannot start", e);
        over.countDown();
        failed(String.valueOf(e.getMessage()));
      }
    }, "Celeste start").start();
  }

  /** The runtime's assemblies as files, unpacked once per version. */
  private File unpackDotnet() throws IOException {
    AssetManager assets = getAssets();
    String version = assets.list("dotnet")[0];
    File parent = new File(getFilesDir(), "dotnet"), target = new File(parent, version);
    if (target.isDirectory()) return target;
    delete(parent);
    File part = new File(parent, "part");
    if (!part.mkdirs()) throw new IOException("Cannot create " + part);
    for (String name : assets.list("dotnet/" + version))
      try (InputStream in = assets.open("dotnet/" + version + "/" + name);
           OutputStream out = new FileOutputStream(new File(part, name))) {
        in.transferTo(out);
      }
    if (!part.renameTo(target)) throw new IOException("Cannot create " + target);
    return target;
  }

  private static void delete(File file) {
    File[] children = file.listFiles();
    if (children != null)
      for (File child : children) delete(child);
    file.delete();
  }

  /** Name, value, name, value... The game sees what it expects on Linux. */
  private String[] environment(File saves) throws IOException {
    // It saves to $XDG_DATA_HOME/Celeste; the link keeps that extra folder out of emugo/saves.
    File data = new File(getFilesDir(), "data"), link = new File(data, "Celeste");
    data.mkdirs();
    try {
      Files.deleteIfExists(link.toPath());
      Os.symlink(saves.getPath(), link.getPath());
    } catch (ErrnoException e) {
      throw new IOException(e);
    }
    return new String[] {"XDG_DATA_HOME", data.getPath(), "HOME", getFilesDir().getPath(), "TMPDIR",
        getCacheDir().getPath(), "LANG", language(), "SDL_VIDEODRIVER", "emugo",
        "SDL_VIDEO_EGL_DRIVER", "libEGL.so", "SDL_VIDEO_GL_DRIVER", "libGLESv2.so",
        "FNA3D_OPENGL_FORCE_ES3", "1"};
  }

  /** For the first start; later the game's own setting counts. */
  private String language() {
    String chosen = getIntent().getStringExtra(EXTRA_LANGUAGE);
    return "Deutsch".equals(chosen) ? "de"
        : "English".equals(chosen) ? "en" : Locale.getDefault().getLanguage();
  }

  /** Called on the game's thread. */
  @SuppressWarnings("unused")
  private static void onEnded(int code) {
    CelesteActivity activity = current;
    activity.over.countDown();
    String error = activity.error(code);
    if (error == null || activity.stopping) activity.gameEnded();
    else activity.failed(error);
  }

  /** The game writes its crashes to a file and then ends as if nothing had happened. */
  private String error(int code) {
    String report = crashReport(started);
    return report != null || code == 0 ? report : ".NET (" + code + ")";
  }

  @Override
  protected String crashReport(long since) {
    File log = new File(new File(getFilesDir(), "data/Celeste"), "errorLog.txt");
    if (log.lastModified() >= since / 1000 * 1000) {
      try {
        for (String line : new String(Files.readAllBytes(log.toPath()), StandardCharsets.UTF_8).split("\n"))
          if (line.contains("Exception") || line.contains("Error:")) return line.trim();
      } catch (IOException ignored) {
      }
      return "errorLog.txt";
    }
    return null;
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
    org.fmod.FMOD.close();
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
      showPicture(w, h);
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

  /** The game keeps 16:9 and centres itself. */
  private static RectF picture(int w, int h) {
    float pw = Math.min(w, h * 16f / 9), ph = Math.min(h, w * 9f / 16);
    return new RectF((w - pw) / 2, (h - ph) / 2, (w + pw) / 2, (h + ph) / 2);
  }

  private void showPicture(int w, int h) {
    setPicture(picture(w, h));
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

  // ---- src/main/cpp/main.c ----
  private static native void nativeStart(String dotnet, String files, String libraries, String log,
      String[] environment, boolean playstation);
  private static native void nativeSurface(Surface surface, int width, int height);
  private static native void nativePause(boolean paused);
  private static native void nativeQuit();
  private static native void nativePad(int buttons, int lx, int ly, int rx, int ry, int lt, int rt);
}
