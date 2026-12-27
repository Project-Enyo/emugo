package org.emugo.port.deltarune;

import android.view.KeyEvent;
import android.view.MotionEvent;
import android.widget.FrameLayout;
import java.io.File;
import java.util.Locale;
import net.perfectdreams.butterscotch.android.ButterscotchNative;
import org.emugo.port.butterscotch.ButterscotchActivity;

/**
 * Deltarune from the player's own copy, run by Butterscotch. The game is one program for the chapter
 * selection and one per chapter, which start each other; all of them share the saves.
 */
public final class DeltaruneActivity extends ButterscotchActivity {
  private static final int WINDOWS = 0; // GameMaker's os_type
  // GameMaker's order of buttons, which the game lets players change in its own settings.
  private static final int[] BUTTONS = {KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B,
      KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_BUTTON_L1,
      KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2,
      KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_THUMBL,
      KeyEvent.KEYCODE_BUTTON_THUMBR, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
      KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT};
  private static final int L2 = 6, R2 = 7, UP = 12, DOWN = 13, LEFT = 14, RIGHT = 15;

  private String controller;
  // Buttons held as keys and those that arrive as an axis, as bits in BUTTONS' order.
  private int keys, axes, sent;
  private float stickX, stickY;

  @Override
  protected String[] markers() {
    return new String[] {"chapter1_windows/data.win"};
  }

  @Override
  protected boolean wanted(String path) {
    String name = path.toLowerCase(Locale.ROOT);
    // Hidden files are not the game's: Syncthing keeps unfinished ones like that.
    if (new File(name).getName().startsWith(".")) return false;
    return !name.endsWith(".exe") && !name.endsWith(".dll");
  }

  @Override
  protected void startGame(FrameLayout parent, File files, File saves) {
    File data = find(files, "data.win");
    if (data == null) {
      failed("data.win");
      return;
    }
    // The name decides which button symbols the game shows.
    controller = "PlayStation".equals(getIntent().getStringExtra(EXTRA_LAYOUT))
        ? "DualSense Wireless Controller" : "Xbox Wireless Controller";
    startGame(parent, data, saves, WINDOWS);
  }

  @Override
  protected void beforeFrame() {
    // Every chapter starts without a controller.
    ButterscotchNative.gamepadConnected(0, controller);
  }

  // ---- Input ----
  @Override
  protected boolean onKey(int key, boolean down) {
    if (key == KeyEvent.KEYCODE_DPAD_CENTER) key = KeyEvent.KEYCODE_BUTTON_A;
    for (int i = 0; i < BUTTONS.length; i++)
      if (BUTTONS[i] == key) {
        keys = down ? keys | 1 << i : keys & ~(1 << i);
        sendButtons();
        return true;
      }
    int code = keyboard(key);
    if (code == 0) return false;
    input(() -> {
      if (down) ButterscotchNative.onKeyDown(code);
      else ButterscotchNative.onKeyUp(code);
    });
    return true;
  }

  private static int keyboard(int key) {
    switch (key) {
      case KeyEvent.KEYCODE_Z:
        return 'Z';
      case KeyEvent.KEYCODE_X:
        return 'X';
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
    float x = event.getAxisValue(MotionEvent.AXIS_HAT_X), y = event.getAxisValue(MotionEvent.AXIS_HAT_Y);
    axes = (x < -0.5f ? 1 << LEFT : 0) | (x > 0.5f ? 1 << RIGHT : 0) | (y < -0.5f ? 1 << UP : 0)
        | (y > 0.5f ? 1 << DOWN : 0)
        | (pressed(event, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE) ? 1 << L2 : 0)
        | (pressed(event, MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS) ? 1 << R2 : 0);
    sendButtons();
    sendStick(event.getAxisValue(MotionEvent.AXIS_X), event.getAxisValue(MotionEvent.AXIS_Y));
    return true;
  }

  private static boolean pressed(MotionEvent event, int axis, int other) {
    return Math.max(event.getAxisValue(axis), event.getAxisValue(other)) > 0.5f;
  }

  private void sendButtons() {
    int now = keys | axes;
    for (int i = 0; i < BUTTONS.length; i++)
      if (((now ^ sent) >> i & 1) != 0) {
        int button = i;
        boolean down = (now >> i & 1) != 0;
        input(() -> ButterscotchNative.gamepadButton(0, button, down));
      }
    sent = now;
  }

  private void sendStick(float x, float y) {
    if (x == stickX && y == stickY) return;
    stickX = x;
    stickY = y;
    input(() -> {
      ButterscotchNative.gamepadAxis(0, 0, x);
      ButterscotchNative.gamepadAxis(0, 1, y);
    });
  }

  @Override
  protected void releaseInput() {
    keys = axes = 0;
    sendButtons();
    sendStick(0, 0);
    input(() -> {
      for (int code : new int[] {'Z', 'X', 'C', 13, 16}) ButterscotchNative.onKeyUp(code);
    });
  }
}
