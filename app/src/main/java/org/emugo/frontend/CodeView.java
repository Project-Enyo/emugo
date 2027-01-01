package org.emugo.frontend;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;

/**
 * An online play code as button glyphs in the player's own controller layout: eight slots, the
 * entered ones showing their button, the rest a quiet dot.
 */
final class CodeView extends LinearLayout {
  private final Library library;
  private final int color;
  private final float density;

  CodeView(Context context, Library library, int color) {
    super(context);
    this.library = library;
    this.color = color;
    density = context.getResources().getDisplayMetrics().density;
    setOrientation(HORIZONTAL);
    setGravity(Gravity.CENTER);
    show("");
  }

  private int dp(float value) {
    return Math.round(value * density);
  }

  /** How large the buttons to tap can be for all of them to be beside each other, with 3 dp around each. */
  static int side(Context context) {
    android.util.DisplayMetrics screen = context.getResources().getDisplayMetrics();
    // What dialogs leave free at the sides, see PocketDialog.
    float room = screen.widthPixels - 64 * screen.density;
    return Math.round(Math.min(30 * screen.density, room / Online.SYMBOLS.length - 6 * screen.density));
  }

  /** digits: one per entered button (see Online.SYMBOLS). */
  void show(String digits) {
    removeAllViews();
    for (int i = 0; i < Online.LENGTH; i++) {
      View slot;
      if (i < digits.length()) {
        String glyph = ControllerGlyph.printed(library, Online.SYMBOLS[digits.charAt(i) - '0']);
        slot = new ControllerGlyph(getContext(), glyph, color);
      } else {
        slot = new View(getContext()) {
          final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

          @Override
          protected void onDraw(Canvas canvas) {
            paint.setColor(color);
            paint.setAlpha(90);
            canvas.drawCircle(getWidth() / 2f, getHeight() / 2f, getHeight() / 8f, paint);
          }
        };
      }
      String glyph = i < digits.length()
          ? ControllerGlyph.printed(library, Online.SYMBOLS[digits.charAt(i) - '0']) : "A";
      int width = glyph.length() > 4 && !glyph.startsWith("PS_") && !isDirection(glyph) ? 52 : 36;
      LayoutParams params = new LayoutParams(dp(width), dp(36));
      params.leftMargin = params.rightMargin = dp(4);
      addView(slot, params);
    }
  }

  private static boolean isDirection(String glyph) {
    return glyph.equals("UP") || glyph.equals("DOWN") || glyph.equals("LEFT")
        || glyph.equals("RIGHT");
  }
}
