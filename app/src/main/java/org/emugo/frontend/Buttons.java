package org.emugo.frontend;

import android.view.KeyEvent;

/**
 * Settings > Controls > Swap buttons: A and B trade places, and X and Y. Applied where keys come
 * in (launcher, dialogs, games), so everything after sees the swapped buttons. Online play codes
 * are the exception: they name the buttons printed on the controller.
 */
final class Buttons {
  private Buttons() {}

  static boolean swapped() {
    return Library.setting("swapButtons", false);
  }

  static int swap(int code) {
    if (!swapped()) return code;
    switch (code) {
      case KeyEvent.KEYCODE_BUTTON_A:
        return KeyEvent.KEYCODE_BUTTON_B;
      case KeyEvent.KEYCODE_BUTTON_B:
        return KeyEvent.KEYCODE_BUTTON_A;
      case KeyEvent.KEYCODE_BUTTON_X:
        return KeyEvent.KEYCODE_BUTTON_Y;
      case KeyEvent.KEYCODE_BUTTON_Y:
        return KeyEvent.KEYCODE_BUTTON_X;
      default:
        return code;
    }
  }

  /** The event with its button swapped, or the event itself when nothing changes. */
  static KeyEvent swap(KeyEvent event) {
    int code = swap(event.getKeyCode());
    if (code == event.getKeyCode()) return event;
    return new KeyEvent(event.getDownTime(), event.getEventTime(), event.getAction(), code,
        event.getRepeatCount(), event.getMetaState(), event.getDeviceId(), event.getScanCode(),
        event.getFlags(), event.getSource());
  }

  /** For hints: the printed button that does what the given button normally does. */
  static String swapName(String button) {
    if (!swapped()) return button;
    switch (button) {
      case "A":
        return "B";
      case "B":
        return "A";
      case "X":
        return "Y";
      case "Y":
        return "X";
      default:
        return button;
    }
  }
}
