package org.emugo.port;

import android.app.Activity;
import android.app.ActivityOptions;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.format.Formatter;
import android.util.Log;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import org.emugo.shared.NsoFrame;
import org.emugo.shared.Splash;

/**
 * What every port shares: EmuGo! starts it with access to the ROMs folder, it copies the game files
 * it needs, brings the saves up to date, runs the game, and writes the saves back whenever the game
 * is paused or closed. The game menu is EmuGo!'s own, opened with the same buttons as everywhere.
 */
public abstract class PortActivity extends Activity {
  /** Folder with the player's game files; a document inside the lent tree. */
  public static final String EXTRA_FILES = "org.emugo.port.FILES";
  /** Instead of the folder, for a port that needs one file: the player's ROM. */
  public static final String EXTRA_ROM = "org.emugo.port.ROM";
  /** Folder for the save files; a document inside the lent tree. */
  public static final String EXTRA_SAVES = "org.emugo.port.SAVES";
  /** EmuGo!'s language setting: "System", "English" or "Deutsch". */
  public static final String EXTRA_LANGUAGE = "org.emugo.port.LANGUAGE";
  /** EmuGo!'s "Swap buttons" setting. */
  public static final String EXTRA_SWAP_BUTTONS = "org.emugo.port.SWAP_BUTTONS";

  /** EmuGo!'s "Button layout" setting: "Nintendo", "Xbox" or "PlayStation". */
  public static final String EXTRA_LAYOUT = "org.emugo.port.LAYOUT";
  /** EmuGo!'s "Rumble" setting. */
  public static final String EXTRA_RUMBLE = "org.emugo.port.RUMBLE";

  /** A number that is different for every start by EmuGo!. */
  public static final String EXTRA_START = "org.emugo.port.START";

  /** EmuGo!'s name for the game, also used for screenshots and the menu. */
  public static final String EXTRA_TITLE = "org.emugo.port.TITLE";
  /** Folder for screenshots; a document inside the lent tree. */
  public static final String EXTRA_SCREENSHOTS = "org.emugo.port.SCREENSHOTS";
  /** The two key codes that open the game menu when held together. */
  public static final String EXTRA_MENU_KEYS = "org.emugo.port.MENU_KEYS";
  /** The player icon for the border. */
  public static final String EXTRA_AVATAR = "org.emugo.port.AVATAR";
  /** Folder for pictures of the game that the add-on makes itself; a document in the lent tree. */
  public static final String EXTRA_ARTWORK = "org.emugo.port.ARTWORK";
  /** The names of the files to make there. */
  public static final String EXTRA_PICTURES = "org.emugo.port.PICTURES";
  // EmuGo!'s look; sent at the start and again with each result of the menu.
  public static final String EXTRA_BORDERS = "org.emugo.port.BORDERS";
  public static final String EXTRA_FOREGROUND = "org.emugo.port.FOREGROUND";
  public static final String EXTRA_BACKGROUND = "org.emugo.port.BACKGROUND";
  public static final String EXTRA_BRIGHTNESS = "org.emugo.port.BRIGHTNESS";
  /** To EmuGo!: milliseconds played since the last report. */
  public static final String EXTRA_PLAYED = "org.emugo.port.PLAYED";
  /** From the menu: "resume", "screenshot" or "quit". */
  public static final String EXTRA_ACTION = "org.emugo.port.ACTION";

  /** While playing together: 1 for the host, 2 for the guest; otherwise 0. */
  public static final String EXTRA_PLAYER = "org.emugo.port.PLAYER";
  /** To EmuGo!: the menu opens at Play together. */
  public static final String EXTRA_PLAY_TOGETHER = "org.emugo.port.PLAY_TOGETHER";
  /** To EmuGo!: what the player is about to be, like EXTRA_PLAYER; 0 if that is open. */
  public static final String EXTRA_ROLE = "org.emugo.port.ROLE";

  private static final String TAG = "EmuGo-port", EMUGO = "org.emugo.frontend";
  private static final int MENU = 1;
  // One queue for the whole process: a new game waits until the last one's saves are written.
  private static final ExecutorService work = Executors.newSingleThreadExecutor();
  private static final ExecutorService shots = Executors.newSingleThreadExecutor();
  /** Engines keep global state, so only one game can run. */
  private static PortActivity current;
  private static boolean processUsed;
  private FrameLayout root;
  private TextView status;
  private ImageView border;
  private RectF picture;
  private Bitmap avatar;
  private int foreground = Color.WHITE, background = Color.BLACK;
  private boolean borders, swapButtons, resumed, running, closing, menuOpen, leftScreen;
  private int[] menuKeys = {KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_START};
  /** The devices that hold these keys. */
  private final Set<Integer> firstHeld = new HashSet<>(), secondHeld = new HashSet<>();
  private boolean menuCombo;
  private long playingSince, played;
  private Context texts;
  private SaveSync saves;

  // ---- For the port ----
  /**
   * Files of which one marks the game's folder, by name or by path below it. None for a game that
   * needs no files.
   */
  protected abstract String[] markers();
  /** Whether the game needs this file; folders end in a slash. */
  protected abstract boolean wanted(String path);
  /** Starts the game on the main thread. Add its view to parent. */
  protected abstract void startGame(FrameLayout parent, File files, File saves);
  /** Pauses or resumes the game. Once paused, it must not write saves any more. */
  protected abstract void setPaused(boolean paused);
  /** Ends the game; returns once it is over. */
  protected abstract void stopGame();
  /** A button or key while the game has the input; the player's swap is already applied. */
  protected abstract boolean onKey(int key, boolean down);

  /** The same for games that tell controllers apart. device may be null. */
  protected boolean onKey(InputDevice device, int key, boolean down) {
    return onKey(key, down);
  }
  /** Hands over the next picture the game draws, without borders; on any thread. */
  protected abstract void takeScreenshot(Consumer<Bitmap> done);
  /** Stick and D-pad movement while the game has the input. */
  protected abstract boolean onMotion(MotionEvent event);

  /**
   * The player's folder itself, for files that wanted() leaves out because they are too big to copy;
   * in the background, before prepareGame. Not called for a port that takes a single ROM.
   */
  protected void playerFiles(PlayerFiles files) throws Exception {}

  /** Whatever has to happen between copying the files and the game's start; in the background. */
  protected void prepareGame(File files) throws Exception {}

  /**
   * A picture of the game from the player's own files, for each one that assets/emugo/info.json
   * calls "generated": "cover", "logo" or "banner". In the background, after prepareGame.
   */
  protected Bitmap artwork(String name, File files) throws Exception {
    return null;
  }

  private void makeArtwork(Tree tree, File files) {
    Uri folder = uri(EXTRA_ARTWORK);
    String[] names = getIntent().getStringArrayExtra(EXTRA_PICTURES);
    if (folder == null || names == null) return;
    for (String name : names) {
      File file = new File(getCacheDir(), name);
      try {
        Bitmap picture = artwork(name.replaceAll(".*-|\\..*", ""), files);
        if (picture == null) continue;
        try (OutputStream out = Files.newOutputStream(file.toPath())) {
          // EmuGo! goes by what is in the file, whatever its name says.
          picture.compress(
              picture.hasAlpha() ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG, 92, out);
        }
        tree.write(tree.create(folder, name, false), file);
      } catch (Exception e) {
        Log.w(TAG, "Cannot make " + name, e);
      } finally {
        file.delete();
      }
    }
  }

  /** What the player reads while prepareGame runs. */
  protected final void preparing(int text) {
    runOnUiThread(() -> message(texts.getString(text)));
  }

  /** The same with a percentage in the text. */
  protected final void preparing(int text, int percent) {
    runOnUiThread(() -> message(texts.getString(text, percent)));
  }

  /** A message of the port in the player's language. */
  protected final String localized(int text) {
    return texts.getString(text);
  }

  /** Whether the engine can only be started once per process. */
  protected boolean needsNewProcess() {
    return false;
  }

  /** What the engine wrote down about a crash since that time, or null. */
  protected String crashReport(long since) {
    return null;
  }

  /**
   * Who the player is while playing together (see EXTRA_PLAYER): called before the game starts and
   * after each visit to EmuGo!'s menu.
   */
  protected void playerChanged(int player) {}

  /**
   * Whether the game goes on behind EmuGo!'s menu, because others play along and would lose it.
   * Then goOnBehindMenu() is called instead of setPaused(true), and setPaused(false) afterwards.
   */
  protected boolean goesOnBehindMenu() {
    return false;
  }

  protected void goOnBehindMenu() {}

  private volatile int role;

  /** The game knows what the player is about to be (see EXTRA_ROLE), on any thread. */
  protected final void playAs(int role) {
    this.role = role;
  }

  /** Opens EmuGo!'s menu at Play together, on any thread. */
  protected final void playTogether() {
    int as = role; // the game may already be somewhere else when the menu opens
    runOnUiThread(() -> openMenu(true, as));
  }

  /** The game ended by itself, on any thread. */
  protected final void gameEnded() {
    runOnUiThread(this::close);
  }

  protected final void failed(String reason) {
    runOnUiThread(() -> {
      if (closing) return;
      running = false;
      markPlaying(false);
      message(texts.getString(R.string.port_failed_x, reason));
    });
  }

  // ---- Life cycle ----
  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    Splash.skip(this);
    if (current != null) current.stopNow();
    current = this;
    if (processUsed && needsNewProcess()) {
      // Android starts this activity again in a new process (android:stateNotNeeded).
      endProcess();
      return;
    }
    Intent intent = getIntent();
    texts = localized(intent.getStringExtra(EXTRA_LANGUAGE));
    swapButtons = intent.getBooleanExtra(EXTRA_SWAP_BUTTONS, false);
    root = new FrameLayout(this);
    // Not as a flag of the window: Unity sets that one itself and lets the screen go dark.
    root.setKeepScreenOn(true);
    root.setBackgroundColor(Color.BLACK);
    status = text(18);
    status.setGravity(Gravity.CENTER);
    status.setPadding(dp(32), dp(32), dp(32), dp(32));
    root.addView(status, new FrameLayout.LayoutParams(-1, -1));
    border = new ImageView(this);
    border.setScaleType(ImageView.ScaleType.FIT_XY);
    root.addView(border, new FrameLayout.LayoutParams(-1, -1));
    root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
      if (r - l != or - ol || b - t != ob - ot) root.post(this::drawBorder);
    });
    setContentView(root);
    immersive();
    int[] keys = intent.getIntArrayExtra(EXTRA_MENU_KEYS);
    if (keys != null && keys.length == 2) menuKeys = keys;
    applyLook(intent);
    Uri files = uri(EXTRA_FILES), rom = uri(EXTRA_ROM), remoteSaves = uri(EXTRA_SAVES);
    if (files == null && rom == null || remoteSaves == null) {
      message(texts.getString(R.string.port_open_from_emugo));
      return;
    }
    if (crashedBefore()) {
      String report = crashReport(getIntent().getLongExtra(EXTRA_START, 0));
      failed(report != null ? report : texts.getString(R.string.port_crashed));
      return;
    }
    message(texts.getString(R.string.port_preparing));
    Tree tree = new Tree(getContentResolver());
    File gameFolder = new File(getFilesDir(), "game"), saveFolder = new File(getFilesDir(), "saves");
    saves = new SaveSync(tree, remoteSaves, saveFolder, new File(getFilesDir(), "saves.json"),
        new File(getFilesDir(), "conflicts"));
    work.execute(() -> {
      try {
        IntConsumer copying =
            percent -> runOnUiThread(() -> message(texts.getString(R.string.port_copying_x, percent)));
        if (rom != null) GameFiles.syncFile(tree, rom, gameFolder, copying);
        else if (markers().length == 0) Files.createDirectories(gameFolder.toPath());
        else GameFiles.sync(tree, files, markers(), this::wanted, gameFolder, copying);
        saves.sync();
        if (files != null) playerFiles(new PlayerFiles(tree, files, markers()));
        prepareGame(gameFolder);
        makeArtwork(tree, gameFolder);
        runOnUiThread(() -> {
          if (isFinishing() || isDestroyed()) return;
          status.setVisibility(View.GONE);
          running = processUsed = true;
          playerChanged(getIntent().getIntExtra(EXTRA_PLAYER, 0));
          startGame(root, gameFolder, saveFolder);
          if (resumed) resumeGame();
          else setPaused(true);
        });
      } catch (GameFiles.NoFiles e) {
        runOnUiThread(() -> message(texts.getString(R.string.port_no_files)));
      } catch (GameFiles.NoSpace e) {
        runOnUiThread(() -> message(texts.getString(
            R.string.port_no_space_x, Formatter.formatShortFileSize(this, e.missing))));
      } catch (Exception e) {
        Log.e(TAG, "Cannot prepare the game", e);
        failed(String.valueOf(e.getMessage()));
      }
    });
  }

  @Override
  protected void onResume() {
    super.onResume();
    resumed = true;
    immersive();
    if (!running || menuOpen) return;
    // Back from the Home button, another app or the lock screen: the game waits behind its menu.
    if (leftScreen) openMenu();
    else resumeGame();
    leftScreen = false;
  }

  @Override
  protected void onPause() {
    super.onPause();
    resumed = false;
    firstHeld.clear();
    secondHeld.clear();
    menuCombo = false;
    if (running) {
      if (!menuOpen) leftScreen = true;
      countPlayed();
      markPlaying(false);
      if (menuOpen && goesOnBehindMenu()) return; // it may be saving right now
      setPaused(true);
      work.execute(this::writeSaves);
    }
  }

  @Override
  protected void onDestroy() {
    stopNow();
    if (current == this) current = null;
    super.onDestroy();
    if (processUsed && needsNewProcess()) endProcess();
  }

  /** Once the last game's saves are written. */
  private static void endProcess() {
    work.execute(() -> android.os.Process.killProcess(android.os.Process.myPid()));
  }

  /** Ends the game without leaving the screen first, as when Android closes it. */
  private void stopNow() {
    closing = true;
    if (!running) return;
    running = false;
    stopGame();
    markPlaying(false);
    work.execute(this::writeSaves);
  }

  private void writeSaves() {
    try {
      saves.sync();
    } catch (Exception e) {
      Log.e(TAG, "Saves were not written to the ROMs folder", e);
    }
  }

  /** Ends the game, writes the saves back and leaves. EmuGo!'s access ends with this activity. */
  private void close() {
    if (closing) return;
    setResult(RESULT_OK, new Intent().putExtra(EXTRA_PLAYED, takePlayed()));
    if (!running) {
      closing = true;
      finish();
      return;
    }
    stopNow();
    // Queued behind the saves.
    work.execute(() -> runOnUiThread(this::finish));
  }

  @Override
  public void finish() {
    super.finish();
    overridePendingTransition(0, 0);
  }

  // ---- Input ----
  @Override
  public boolean dispatchKeyEvent(KeyEvent event) {
    int key = swap(event.getKeyCode());
    boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
    if (key == KeyEvent.KEYCODE_VOLUME_UP || key == KeyEvent.KEYCODE_VOLUME_DOWN
        || key == KeyEvent.KEYCODE_VOLUME_MUTE)
      return super.dispatchKeyEvent(event);
    if (!running) {
      if (down && event.getRepeatCount() == 0
          && (key == KeyEvent.KEYCODE_BACK || key == KeyEvent.KEYCODE_BUTTON_B))
        close();
      return true;
    }
    if (key == KeyEvent.KEYCODE_BACK) {
      if (down && event.getRepeatCount() == 0) openMenu();
      return true;
    }
    if (event.getRepeatCount() > 0) return true;
    if (key == menuKeys[0] || key == menuKeys[1]) {
      menuKey(event.getDevice(), event.getDeviceId(), key, down);
      return true;
    }
    return onKey(event.getDevice(), key, down) || super.dispatchKeyEvent(event);
  }

  /** Together they open the menu; one alone reaches the game when it is let go. */
  private void menuKey(InputDevice device, int id, int key, boolean down) {
    Set<Integer> holding = key == menuKeys[0] ? firstHeld : secondHeld;
    boolean held = down ? !holding.add(id) : holding.remove(id);
    if (!firstHeld.isEmpty() && !secondHeld.isEmpty() && !menuCombo) {
      menuCombo = true;
      openMenu();
    } else if (!down) {
      // Not after the menu took the press.
      if (held && !menuCombo && onKey(device, key, true))
        root.postDelayed(() -> {
          if (running) onKey(device, key, false);
        }, 80);
      if (firstHeld.isEmpty() && secondHeld.isEmpty()) menuCombo = false;
    }
  }

  @Override
  public boolean dispatchGenericMotionEvent(MotionEvent event) {
    return running && onMotion(event) || super.dispatchGenericMotionEvent(event);
  }

  private int swap(int key) {
    if (!swapButtons) return key;
    switch (key) {
      case KeyEvent.KEYCODE_BUTTON_A: return KeyEvent.KEYCODE_BUTTON_B;
      case KeyEvent.KEYCODE_BUTTON_B: return KeyEvent.KEYCODE_BUTTON_A;
      case KeyEvent.KEYCODE_BUTTON_X: return KeyEvent.KEYCODE_BUTTON_Y;
      case KeyEvent.KEYCODE_BUTTON_Y: return KeyEvent.KEYCODE_BUTTON_X;
      default: return key;
    }
  }

  // ---- Game menu ----
  /** EmuGo!'s own menu, which runs over there; the player's choice comes back as a result. */
  private void openMenu() {
    openMenu(false, role);
  }

  private void openMenu(boolean playTogether, int role) {
    if (!running || menuOpen) return;
    menuOpen = true;
    if (goesOnBehindMenu()) goOnBehindMenu();
    else setPaused(true);
    try {
      startActivityForResult(new Intent()
                                 .setClassName(EMUGO, EMUGO + ".PortMenuActivity")
                                 .putExtra(EXTRA_TITLE, getIntent().getStringExtra(EXTRA_TITLE))
                                 .putExtra(EXTRA_PLAY_TOGETHER, playTogether)
                                 .putExtra(EXTRA_ROLE, role)
                                 .putExtra(EXTRA_PLAYED, takePlayed()),
          MENU, ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle());
    } catch (RuntimeException e) {
      Log.e(TAG, "EmuGo!'s menu did not open", e);
      menuOpen = false;
      if (resumed) resumeGame();
    }
  }

  /** Runs before onResume. */
  @Override
  protected void onActivityResult(int request, int result, Intent data) {
    if (request != MENU) return;
    menuOpen = false;
    leftScreen = false;
    if (data == null) return;
    applyLook(data);
    if (running) playerChanged(data.getIntExtra(EXTRA_PLAYER, 0));
    String action = data.getStringExtra(EXTRA_ACTION);
    if ("quit".equals(action)) close();
    else if ("screenshot".equals(action) && running) takeScreenshot(this::saveScreenshot);
  }

  // Android starts the activity again after a crash, which could go on for ever. While the game is
  // on the screen this file holds the number of its start: finding it again means that it crashed.
  private File playingMark() {
    return new File(getFilesDir(), "playing");
  }

  private boolean crashedBefore() {
    String start = String.valueOf(getIntent().getLongExtra(EXTRA_START, 0));
    try {
      return start.equals(new String(Files.readAllBytes(playingMark().toPath()), StandardCharsets.UTF_8));
    } catch (IOException e) {
      return false;
    } finally {
      playingMark().delete();
    }
  }

  private void markPlaying(boolean playing) {
    if (!playing) {
      playingMark().delete();
      return;
    }
    String start = String.valueOf(getIntent().getLongExtra(EXTRA_START, 0));
    try {
      Files.write(playingMark().toPath(), start.getBytes(StandardCharsets.UTF_8));
    } catch (IOException e) {
      Log.w(TAG, "Cannot note the start", e);
    }
  }

  private void resumeGame() {
    markPlaying(true);
    playingSince = SystemClock.elapsedRealtime();
    setPaused(false);
  }

  /** Time played since the last call. */
  private long takePlayed() {
    countPlayed();
    long millis = played;
    played = 0;
    return millis;
  }

  private void countPlayed() {
    if (playingSince != 0) played += SystemClock.elapsedRealtime() - playingSince;
    playingSince = 0;
  }

  private void saveScreenshot(Bitmap picture) {
    Uri folder = uri(EXTRA_SCREENSHOTS);
    // Android allows no colon in a file's name.
    String title = String.valueOf(getIntent().getStringExtra(EXTRA_TITLE)).replace(":", "");
    shots.execute(() -> {
      int message = R.string.port_screenshot_failed;
      if (folder != null && picture != null) {
        String stamp = new SimpleDateFormat("yyyy-MM-dd HH-mm-ss", Locale.ROOT).format(new Date());
        try (OutputStream out = getContentResolver().openOutputStream(
                 new Tree(getContentResolver()).create(folder, title + " - " + stamp + ".png", false),
                 "wt")) {
          if (picture.compress(Bitmap.CompressFormat.PNG, 100, out))
            message = R.string.port_screenshot_saved;
        } catch (Exception e) {
          Log.e(TAG, "Cannot save the screenshot", e);
        }
      }
      int text = message;
      runOnUiThread(() -> notice(texts.getString(text)));
    });
  }

  // ---- Look ----
  private void applyLook(Intent look) {
    Bitmap icon = look.getParcelableExtra(EXTRA_AVATAR);
    if (icon != null) avatar = icon;
    foreground = look.getIntExtra(EXTRA_FOREGROUND, Color.WHITE);
    background = look.getIntExtra(EXTRA_BACKGROUND, Color.BLACK);
    borders = "NSO".equals(look.getStringExtra(EXTRA_BORDERS));
    WindowManager.LayoutParams params = getWindow().getAttributes();
    params.screenBrightness = look.getFloatExtra(EXTRA_BRIGHTNESS, -1);
    getWindow().setAttributes(params);
    drawBorder();
  }

  /** Where the game's picture is on the screen, on any thread, whenever that changes. */
  protected final void setPicture(RectF area) {
    runOnUiThread(() -> {
      picture = area;
      drawBorder();
    });
  }

  /** Whether the borders that the player chose may be around the picture. */
  protected boolean mayHaveBorders() {
    return true;
  }

  private void drawBorder() {
    if (border == null) return;
    int width = root.getWidth(), height = root.getHeight();
    boolean show = borders && mayHaveBorders() && picture != null && width > 0 && height > 0
        && NsoFrame.leavesSpace(picture, width);
    border.setImageBitmap(show ? NsoFrame.draw(width, height, picture, avatar) : null);
  }

  private void notice(String value) {
    if (isDestroyed()) return;
    TextView view = text(14);
    view.setText(value);
    view.setTextColor(background);
    int pad = dp(12);
    view.setPadding(pad, pad, pad, pad);
    GradientDrawable pill = new GradientDrawable();
    pill.setColor(foreground);
    pill.setCornerRadius(pad * 2);
    view.setBackground(pill);
    FrameLayout.LayoutParams params =
        new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
    params.bottomMargin = pad * 3;
    root.addView(view, params);
    view.postDelayed(() -> root.removeView(view), 3000);
  }

  // ---- Helpers ----
  /** The game is on the screen. On any thread. */
  final void clearMessage() {
    runOnUiThread(() -> {
      if (running) status.setVisibility(View.GONE);
    });
  }

  final void message(String value) {
    status.setVisibility(View.VISIBLE);
    status.bringToFront();
    status.setText(value);
  }

  private TextView text(int size) {
    TextView view = new TextView(this);
    view.setTextColor(Color.WHITE);
    view.setTextSize(size);
    try {
      view.setTypeface(Typeface.createFromAsset(getAssets(), "fonts/nunito.ttf"));
    } catch (RuntimeException ignored) {
    }
    return view;
  }

  private int dp(float value) {
    return (int) (value * getResources().getDisplayMetrics().density + .5f);
  }

  private Uri uri(String extra) {
    String value = getIntent().getStringExtra(extra);
    return value == null ? null : Uri.parse(value);
  }

  private Context localized(String language) {
    Locale locale = "Deutsch".equals(language) ? Locale.GERMAN
        : "English".equals(language) ? Locale.ENGLISH : null;
    if (locale == null) return this;
    Configuration configuration = new Configuration(getResources().getConfiguration());
    configuration.setLocale(locale);
    return createConfigurationContext(configuration);
  }

  private void immersive() {
    getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
  }
}
