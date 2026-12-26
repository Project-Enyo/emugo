package org.emugo.port.undertale;

import android.graphics.Bitmap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.widget.FrameLayout;
import java.io.File;
import java.util.Locale;
import java.util.function.Consumer;
import org.emugo.port.PortActivity;

/** Undertale from the player's own copy, run by Butterscotch. */
public final class UndertaleActivity extends PortActivity implements SurfaceHolder.Callback {
  // The data file's name tells which system the copy is for: Linux, Windows or macOS.
  private static final String[] DATA = {"game.unx", "data.win", "game.ios"};
  // GameMaker's os_type for each of them.
  private static final int[] OS_TYPES = {6, 0, 1};
  // GameMaker key codes. Undertale's controller support differs between versions, its keyboard
  // controls do not: Z confirms, X cancels, C opens the menu.
  private static final int LEFT = 37, UP = 38, RIGHT = 39, DOWN = 40;
  private static final int[] ARROWS = {LEFT, UP, RIGHT, DOWN};

  private GameThread game;
  // Arrow keys held by the D-pad's keys, its axis and the stick, as bits in ARROWS' order.
  private int keyArrows, hatArrows, stickArrows, sentArrows;

  @Override
  protected String[] markers() {
    return DATA;
  }

  @Override
  protected boolean wanted(String path) {
    if (path.endsWith("/")) return false;
    String name = path.toLowerCase(Locale.ROOT);
    for (String data : DATA)
      if (name.equals(data)) return true;
    return name.endsWith(".ogg") || name.endsWith(".wav") || name.endsWith(".txt")
        || name.endsWith(".dat") || name.endsWith(".ini");
  }

  @Override
  protected void startGame(FrameLayout parent, File files, File saves) {
    for (int i = 0; i < DATA.length; i++) {
      File data = find(files, DATA[i]);
      if (data == null) continue;
      game = new GameThread(data.getPath(), saves.getPath(), OS_TYPES[i], this::gameEnded, this::failed,
          this::setPicture);
      game.start();
      SurfaceView view = new SurfaceView(this);
      view.getHolder().addCallback(this);
      parent.addView(view, 0, new FrameLayout.LayoutParams(-1, -1));
      return;
    }
    failed(DATA[0]);
  }

  private static File find(File folder, String name) {
    File[] files = folder.listFiles();
    if (files != null)
      for (File file : files)
        if (file.getName().equalsIgnoreCase(name)) return file;
    return null;
  }

  @Override
  protected void setPaused(boolean paused) {
    if (game == null) return;
    if (paused) releaseKeys();
    game.setPaused(paused);
  }

  @Override
  protected void stopGame() {
    if (game != null) game.quit();
    game = null;
  }

  @Override
  protected void takeScreenshot(Consumer<Bitmap> done) {
    if (game != null) game.screenshot(done);
  }

  // ---- Surface ----
  @Override
  public void surfaceCreated(SurfaceHolder holder) {}

  @Override
  public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
    if (game != null) game.setSurface(holder.getSurface());
  }

  @Override
  public void surfaceDestroyed(SurfaceHolder holder) {
    if (game != null) game.setSurface(null);
  }

  // ---- Input ----
  @Override
  protected boolean onKey(int key, boolean down) {
    int arrow = key == KeyEvent.KEYCODE_DPAD_LEFT ? 1
        : key == KeyEvent.KEYCODE_DPAD_UP ? 2
        : key == KeyEvent.KEYCODE_DPAD_RIGHT ? 4
        : key == KeyEvent.KEYCODE_DPAD_DOWN ? 8 : 0;
    if (arrow != 0) {
      keyArrows = down ? keyArrows | arrow : keyArrows & ~arrow;
      sendArrows();
      return true;
    }
    int code = code(key);
    if (code == 0 || game == null) return false;
    game.key(code, down);
    return true;
  }

  private static int code(int key) {
    switch (key) {
      case KeyEvent.KEYCODE_BUTTON_A:
      case KeyEvent.KEYCODE_DPAD_CENTER:
      case KeyEvent.KEYCODE_Z:
        return 'Z';
      case KeyEvent.KEYCODE_BUTTON_B:
      case KeyEvent.KEYCODE_X:
        return 'X';
      case KeyEvent.KEYCODE_BUTTON_X:
      case KeyEvent.KEYCODE_BUTTON_Y:
      case KeyEvent.KEYCODE_BUTTON_START:
      case KeyEvent.KEYCODE_C:
        return 'C';
      case KeyEvent.KEYCODE_ENTER:
        return 13;
      case KeyEvent.KEYCODE_SHIFT_LEFT:
      case KeyEvent.KEYCODE_SHIFT_RIGHT:
        return 16;
      default:
        return 0;
    }
  }

  @Override
  protected boolean onMotion(MotionEvent event) {
    if (event.getActionMasked() != MotionEvent.ACTION_MOVE) return false;
    hatArrows = arrows(event.getAxisValue(MotionEvent.AXIS_HAT_X),
        event.getAxisValue(MotionEvent.AXIS_HAT_Y), 0.5f);
    stickArrows = arrows(event.getAxisValue(MotionEvent.AXIS_X),
        event.getAxisValue(MotionEvent.AXIS_Y), 0.4f);
    sendArrows();
    return true;
  }

  private static int arrows(float x, float y, float threshold) {
    return (x < -threshold ? 1 : 0) | (y < -threshold ? 2 : 0) | (x > threshold ? 4 : 0)
        | (y > threshold ? 8 : 0);
  }

  private void sendArrows() {
    if (game == null) return;
    int now = keyArrows | hatArrows | stickArrows;
    for (int i = 0; i < ARROWS.length; i++)
      if (((now ^ sentArrows) >> i & 1) != 0) game.key(ARROWS[i], (now >> i & 1) != 0);
    sentArrows = now;
  }

  /** Buttons let go while the pause menu is open never reach the game, so let go of all now. */
  private void releaseKeys() {
    keyArrows = hatArrows = stickArrows = 0;
    sendArrows();
    for (int code : new int[] {'Z', 'X', 'C', 13, 16}) game.key(code, false);
  }
}
