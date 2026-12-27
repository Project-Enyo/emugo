package org.emugo.port.silksong;

import android.content.pm.ApplicationInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.SurfaceView;
import android.widget.FrameLayout;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.emugo.port.PlayerFiles;
import org.emugo.port.PortActivity;
import org.emugo.shared.Rumble;

/**
 * Hollow Knight: Silksong on Unity's Android player, both from the player's own files. Unity asks the
 * activity for its paths, so the overrides below point it to what was set up here instead of an APK.
 */
public final class SilksongActivity extends PortActivity {
  static {
    System.loadLibrary("emugo_silksong");
  }

  private static final String TAG = "EmuGo-silksong";
  private static final String DATA = "Hollow Knight Silksong_Data/", BUNDLES = "StandaloneLinux64/";
  /** More than this and the graphics chip of a small handheld falls behind. */
  private static final int HEIGHT = 720;
  private static final int SCREENSHOT_TRIES = 30, RUMBLE_MS = 30;
  // The bits of Unity's GamepadButton.
  private static final int UP = 1, DOWN = 2, LEFT = 4, RIGHT = 8;

  private static PlayerFiles files;
  /** The big files, sorted like the native side expects them. */
  private static List<PlayerFiles.Item> bundles;

  private final Handler main = new Handler(Looper.getMainLooper());
  private final Runnable rumbling = this::rumble;
  private UnityPackage unityPackage;
  private Unity unity;
  private Rumble rumble;
  /** Set once Unity is to find its files; until then Android's own answers count. */
  private File archive, saveFolder;
  private int keys, hat, triggers;
  private float lx, ly, rx, ry, lt, rt;
  private Consumer<Bitmap> screenshot;

  // ---- Files ----
  @Override
  protected String[] markers() {
    return new String[] {DATA + "globalgamemanagers"};
  }

  /** The small files. The others, more than 9 GB, stay where they are. */
  @Override
  protected boolean wanted(String path) {
    if (path.equals(DATA)) return true;
    if (!path.startsWith(DATA)) return false;
    String name = path.substring(DATA.length());
    if (name.startsWith("StreamingAssets/"))
      return !name.startsWith("StreamingAssets/aa/" + BUNDLES);
    if (name.startsWith("MonoBleedingEdge/")) return !name.startsWith("MonoBleedingEdge/x86_64/");
    return !name.startsWith("Plugins/");
  }

  private File streaming() {
    return new File(getFilesDir(), "stream");
  }

  @Override
  protected void playerFiles(PlayerFiles files) throws Exception {
    List<PlayerFiles.Item> bundles = files.list(DATA + "StreamingAssets/aa/" + BUNDLES);
    if (bundles.isEmpty()) throw new IOException(localized(R.string.silksong_not_linux));
    bundles.sort((a, b) -> compare(a.path, b.path));
    // An empty file for each: the game looks whether a file exists before it opens it.
    File folder = new File(streaming(), "aa/" + BUNDLES), parent = null;
    for (PlayerFiles.Item bundle : bundles) {
      File file = new File(folder, bundle.path);
      if (!file.getParentFile().equals(parent)) {
        parent = file.getParentFile();
        Files.createDirectories(parent.toPath());
      }
      file.createNewFile();
    }
    SilksongActivity.files = files;
    SilksongActivity.bundles = bundles;

    unityPackage = new UnityPackage(new File(getFilesDir(), "unity"));
    if (unityPackage.isReady()) return;
    PlayerFiles.Item installer = null, other = null;
    for (PlayerFiles.Item item : files.top())
      if (item.path.equalsIgnoreCase(UnityPackage.FILE)) installer = item;
      else if (item.path.toLowerCase(java.util.Locale.ROOT).endsWith(".pkg")) other = item;
    if (installer == null) installer = other; // renamed, perhaps
    if (installer == null)
      throw new IOException(localized(R.string.silksong_no_package).replace("%s", UnityPackage.FILE));
    preparing(R.string.silksong_unpacking_x, 0);
    try (InputStream in = files.read(installer)) {
      unityPackage.unpack(
          in, streaming().getPath(), percent -> preparing(R.string.silksong_unpacking_x, percent));
    } catch (EOFException e) {
      throw new IOException(localized(R.string.silksong_incomplete_package), e);
    } catch (UnityPackage.WrongVersion e) {
      throw new IOException(
          localized(R.string.silksong_wrong_package).replace("%s", UnityPackage.VERSION), e);
    }
  }

  /** In the order of the bytes, as strcmp() has it. */
  private static int compare(String a, String b) {
    byte[] x = a.getBytes(StandardCharsets.UTF_8), y = b.getBytes(StandardCharsets.UTF_8);
    for (int i = 0; i < Math.min(x.length, y.length); i++)
      if (x[i] != y[i]) return (x[i] & 0xff) - (y[i] & 0xff);
    return x.length - y.length;
  }

  /** From Unity's threads: a file of the player's, open for reading, or -1. */
  @SuppressWarnings("unused")
  private static int openFile(int number) {
    try {
      return files.open(bundles.get(number)).detachFd();
    } catch (IOException | RuntimeException e) {
      Log.e(TAG, "Cannot open " + bundles.get(number).path, e);
      return -1;
    }
  }

  @Override
  protected void prepareGame(File copied) throws Exception {
    File game = new File(copied, DATA), archive = new File(getFilesDir(), "data.apk");
    byte[] ours;
    try (InputStream in = getAssets().open(GameData.OURS)) {
      ours = in.readAllBytes();
    }
    File state = new File(getFilesDir(), "data.txt");
    String now = state(game, ours);
    if (!archive.isFile() || !state.isFile()
        || !now.equals(new String(Files.readAllBytes(state.toPath()), StandardCharsets.UTF_8))) {
      preparing(R.string.silksong_building);
      state.delete();
      byte[] start = new byte[64];
      try (InputStream in = Files.newInputStream(new File(game, "globalgamemanagers").toPath())) {
        in.read(start);
      }
      if (!new String(start, StandardCharsets.ISO_8859_1).contains(UnityPackage.VERSION))
        throw new IOException(
            localized(R.string.silksong_other_unity).replace("%s", UnityPackage.VERSION));
      GameData.build(game, unityPackage, ours, archive);
      copy(new File(game, "StreamingAssets"), streaming());
      Files.write(state.toPath(), now.getBytes(StandardCharsets.UTF_8));
    }
  }

  /** Changes with the game's files, the Unity package and this add-on. */
  private String state(File game, byte[] ours) {
    StringBuilder out = new StringBuilder("1 " + UnityPackage.VERSION + "\n" + java.util.Arrays.hashCode(ours) + "\n");
    describe(game, out);
    return out.toString();
  }

  private static void describe(File file, StringBuilder out) {
    File[] children = file.listFiles();
    if (children == null) {
      out.append(file.getPath()).append(' ').append(file.length()).append(' ')
          .append(file.lastModified()).append('\n');
      return;
    }
    java.util.Arrays.sort(children);
    for (File child : children) describe(child, out);
  }

  private static void copy(File from, File to) throws IOException {
    File[] children = from.listFiles();
    if (children == null) {
      Files.copy(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING);
      return;
    }
    Files.createDirectories(to.toPath());
    for (File child : children) copy(child, new File(to, child.getName()));
  }

  // ---- What Unity asks the activity for ----
  @Override
  public String getPackageCodePath() {
    return archive == null ? super.getPackageCodePath() : archive.getPath();
  }

  @Override
  public ApplicationInfo getApplicationInfo() {
    ApplicationInfo info = super.getApplicationInfo();
    if (archive == null) return info;
    info = new ApplicationInfo(info);
    info.nativeLibraryDir = unityPackage.libraries.getPath();
    return info;
  }

  /** The game's folder for its saves. */
  @Override
  public File getExternalFilesDir(String type) {
    return archive == null ? super.getExternalFilesDir(type) : saveFolder;
  }

  @Override
  public File getExternalCacheDir() {
    return archive == null ? super.getExternalCacheDir() : getCacheDir();
  }

  // ---- Game ----
  /** Neither Unity nor .NET can start twice in a process. */
  @Override
  protected boolean needsNewProcess() {
    return true;
  }

  @Override
  protected void startGame(FrameLayout parent, File copied, File saves) {
    saveFolder = saves;
    archive = new File(getFilesDir(), "data.apk");
    if (getIntent().getBooleanExtra(EXTRA_RUMBLE, true)) rumble = new Rumble(this, true);
    String[] paths = new String[bundles.size()];
    long[] sizes = new long[paths.length];
    for (int i = 0; i < paths.length; i++) {
      paths[i] = bundles.get(i).path;
      sizes[i] = bundles.get(i).size;
    }
    nativeSetUp(new File(streaming(), "aa/" + BUNDLES).getPath() + "/", paths, sizes, HEIGHT,
        "PlayStation".equals(getIntent().getStringExtra(EXTRA_LAYOUT)));
    getIntent().putExtra("unity", "-force-vulkan");
    try {
      unity = new Unity(this, unityPackage, this::gameEnded);
      if (!nativeRedirect()) throw new IOException("Unity's file access is not as expected");
    } catch (Exception | LinkageError e) {
      Log.e(TAG, "Unity does not start", e);
      unity = null;
      failed(String.valueOf(e.getMessage()));
      return;
    }
    // The game is always 16:9; around it is room for EmuGo!'s border.
    FrameLayout view = unity.view();
    parent.addView(view, 0, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
    parent.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> fit(view, r - l, b - t));
    fit(view, parent.getWidth(), parent.getHeight());
    unity.focusChanged(hasWindowFocus());
  }

  private void fit(FrameLayout view, int width, int height) {
    if (width <= 0 || height <= 0) return;
    int w = Math.min(width, height * 16 / 9), h = Math.min(height, width * 9 / 16);
    FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) view.getLayoutParams();
    if (params.width != w || params.height != h) {
      params.width = w;
      params.height = h;
      main.post(() -> view.setLayoutParams(params));
    }
    float x = (width - w) / 2f, y = (height - h) / 2f;
    setPicture(new RectF(x, y, x + w, y + h));
  }

  @Override
  protected void setPaused(boolean paused) {
    if (unity == null) return;
    main.removeCallbacks(rumbling);
    if (paused) {
      keys = hat = triggers = 0;
      lx = ly = rx = ry = lt = rt = 0;
      sendPad();
    } else if (rumble != null) {
      main.postDelayed(rumbling, RUMBLE_MS);
    }
    if (rumble != null) rumble.setPaused(paused);
    unity.setPaused(paused); // when pausing, returns once the game stands still
    if (!paused && screenshot != null) main.postDelayed(() -> copyPicture(SCREENSHOT_TRIES), 300);
  }

  /** The game stands still by now, and the process ends as soon as the saves are written. */
  @Override
  protected void stopGame() {
    if (unity == null) return;
    setPaused(true);
    if (rumble != null) rumble.stop();
  }

  @Override
  public void onWindowFocusChanged(boolean focused) {
    super.onWindowFocusChanged(focused);
    if (unity != null) unity.focusChanged(focused);
  }

  @Override
  public void onConfigurationChanged(Configuration configuration) {
    super.onConfigurationChanged(configuration);
    if (unity != null) unity.configurationChanged(configuration);
  }

  // ---- Screenshots ----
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
    SurfaceView surface = unity.surface();
    if (surface == null || !surface.getHolder().getSurface().isValid()) {
      again.run();
      return;
    }
    Bitmap bitmap = Bitmap.createBitmap(HEIGHT * 16 / 9, HEIGHT, Bitmap.Config.ARGB_8888);
    try {
      PixelCopy.request(surface, bitmap, result -> {
        if (result != PixelCopy.SUCCESS) {
          again.run();
          return;
        }
        screenshot = null;
        done.accept(bitmap);
      }, main);
    } catch (IllegalArgumentException e) {
      again.run(); // the surface has just gone
    }
  }

  // ---- Controller ----
  private void rumble() {
    int motors = nativeRumble();
    rumble.set(motors >>> 16, motors & 0xffff);
    main.postDelayed(rumbling, RUMBLE_MS);
  }

  private static int bit(int key) {
    switch (key) {
      case KeyEvent.KEYCODE_DPAD_UP: return UP;
      case KeyEvent.KEYCODE_DPAD_DOWN: return DOWN;
      case KeyEvent.KEYCODE_DPAD_LEFT: return LEFT;
      case KeyEvent.KEYCODE_DPAD_RIGHT: return RIGHT;
      case KeyEvent.KEYCODE_BUTTON_Y: return 1 << 4;
      case KeyEvent.KEYCODE_BUTTON_B: return 1 << 5;
      case KeyEvent.KEYCODE_BUTTON_A: return 1 << 6;
      case KeyEvent.KEYCODE_BUTTON_X: return 1 << 7;
      case KeyEvent.KEYCODE_BUTTON_THUMBL: return 1 << 8;
      case KeyEvent.KEYCODE_BUTTON_THUMBR: return 1 << 9;
      case KeyEvent.KEYCODE_BUTTON_L1: return 1 << 10;
      case KeyEvent.KEYCODE_BUTTON_R1: return 1 << 11;
      case KeyEvent.KEYCODE_BUTTON_START: return 1 << 12;
      case KeyEvent.KEYCODE_BUTTON_SELECT: return 1 << 13;
      default: return 0;
    }
  }

  @Override
  protected boolean onKey(InputDevice device, int key, boolean down) {
    if (rumble != null) rumble.useDevice(device);
    return onKey(key, down);
  }

  @Override
  protected boolean onKey(int key, boolean down) {
    int bit = bit(key);
    int trigger = key == KeyEvent.KEYCODE_BUTTON_L2 ? 1 : key == KeyEvent.KEYCODE_BUTTON_R2 ? 2 : 0;
    if (bit == 0 && trigger == 0) return false;
    keys = down ? keys | bit : keys & ~bit;
    triggers = down ? triggers | trigger : triggers & ~trigger;
    sendPad();
    return true;
  }

  @Override
  protected boolean onMotion(MotionEvent event) {
    if (!event.isFromSource(InputDevice.SOURCE_CLASS_JOYSTICK)
        || event.getActionMasked() != MotionEvent.ACTION_MOVE)
      return false;
    float x = event.getAxisValue(MotionEvent.AXIS_HAT_X), y = event.getAxisValue(MotionEvent.AXIS_HAT_Y);
    hat = (x < -0.5f ? LEFT : x > 0.5f ? RIGHT : 0) | (y < -0.5f ? UP : y > 0.5f ? DOWN : 0);
    lx = event.getAxisValue(MotionEvent.AXIS_X);
    ly = -event.getAxisValue(MotionEvent.AXIS_Y);
    rx = event.getAxisValue(MotionEvent.AXIS_Z);
    ry = -event.getAxisValue(MotionEvent.AXIS_RZ);
    lt = Math.max(event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_BRAKE));
    rt = Math.max(event.getAxisValue(MotionEvent.AXIS_RTRIGGER), event.getAxisValue(MotionEvent.AXIS_GAS));
    sendPad();
    return true;
  }

  private void sendPad() {
    nativePad(keys | hat, lx, ly, rx, ry, (triggers & 1) != 0 ? 1 : lt, (triggers & 2) != 0 ? 1 : rt);
  }

  private static native void nativeSetUp(
      String folder, String[] paths, long[] sizes, int height, boolean playStation);
  private static native boolean nativeRedirect();
  private static native void nativePad(
      int buttons, float lx, float ly, float rx, float ry, float lt, float rt);
  private static native int nativeRumble();
}
