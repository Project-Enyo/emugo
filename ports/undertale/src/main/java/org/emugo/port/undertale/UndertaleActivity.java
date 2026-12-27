package org.emugo.port.undertale;

import android.view.KeyEvent;
import android.view.MotionEvent;
import android.widget.FrameLayout;
import java.io.File;
import java.util.Locale;
import net.perfectdreams.butterscotch.android.ButterscotchNative;
import org.emugo.port.butterscotch.ButterscotchActivity;

/** Undertale from the player's own copy, run by Butterscotch. */
public final class UndertaleActivity extends ButterscotchActivity {
  // The data file's name tells which system the copy is for: Linux, Windows or macOS.
  private static final String[] DATA = {"game.unx", "data.win", "game.ios"};
  // GameMaker's os_type for each of them.
  private static final int[] OS_TYPES = {6, 0, 1};
  // GameMaker key codes. Undertale's controller support differs between versions, its keyboard
  // controls do not: Z confirms, X cancels, C opens the menu.
  private static final int LEFT = 37, UP = 38, RIGHT = 39, DOWN = 40;
  private static final int[] ARROWS = {LEFT, UP, RIGHT, DOWN};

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
      startGame(parent, data, saves, OS_TYPES[i]);
      return;
    }
    failed(DATA[0]);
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
    if (code == 0) return false;
    key(code, down);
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
    int now = keyArrows | hatArrows | stickArrows;
    for (int i = 0; i < ARROWS.length; i++)
      if (((now ^ sentArrows) >> i & 1) != 0) key(ARROWS[i], (now >> i & 1) != 0);
    sentArrows = now;
  }

  @Override
  protected void releaseInput() {
    keyArrows = hatArrows = stickArrows = 0;
    sendArrows();
    for (int code : new int[] {'Z', 'X', 'C', 13, 16}) key(code, false);
  }

  private void key(int code, boolean down) {
    input(() -> {
      if (down) ButterscotchNative.onKeyDown(code);
      else ButterscotchNative.onKeyUp(code);
    });
  }
}
