package org.emugo.frontend;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

/** Small controller button drawings used by the launcher footer. */
final class ControllerGlyph extends View {
  private final String button;
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

  /**
   * The glyph for a physical button in the user's layout. Takes the Nintendo name of the key
   * (A, B, X, Y, L, R, ZL/ZR, L/R, START, SELECT, DPAD); A and B are the bottom and right buttons.
   */
  static String name(Library library, String button) {
    return printed(library, Buttons.swapName(button));
  }

  /** The glyph of a printed button, ignoring Swap buttons (for online play codes). */
  static String printed(Library library, String button) {
    String layout = library.get("layout", "Nintendo");
    boolean ps = layout.equals("PlayStation"), xbox = !ps && !layout.equals("Nintendo");
    switch (button) {
      case "A":
        return ps ? "PS_CROSS" : "A";
      case "B":
        return ps ? "PS_CIRCLE" : "B";
      case "X":
        return ps ? "PS_SQUARE" : "X";
      case "Y":
        return ps ? "PS_TRIANGLE" : "Y";
      case "L":
        return ps ? "L1" : xbox ? "LB" : "L";
      case "R":
        return ps ? "R1" : xbox ? "RB" : "R";
      case "L/R":
        return ps ? "L1/R1" : xbox ? "LB/RB" : "L/R";
      case "ZL/ZR":
        return ps ? "L2/R2" : xbox ? "LT/RT" : "ZL/ZR";
      case "ZL+ZR":
        return ps ? "L2+R2" : xbox ? "LT+RT" : "ZL+ZR";
      case "START":
        return ps ? "OPTIONS" : xbox ? "MENU" : "START";
      case "SELECT":
        return ps ? "SHARE" : xbox ? "VIEW" : "SELECT";
      default:
        return button;
    }
  }

  /** Width in dp for a glyph drawn 24 dp high. */
  static int widthDp(String button) {
    return button.contains("/") || button.contains("+") ? 52 : button.length() > 4 && !button.startsWith("PS_") ? 42 : 24;
  }

  ControllerGlyph(Context context, String button, int color) {
    super(context);
    this.button = button;
    paint.setColor(color);
    paint.setStrokeWidth(1.8f);
    paint.setStrokeJoin(Paint.Join.ROUND);
    paint.setStrokeCap(Paint.Cap.ROUND);
    paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
    setContentDescription(button);
  }

  @Override
  protected void onDraw(Canvas canvas) {
    super.onDraw(canvas);
    canvas.save();
    canvas.scale(getHeight() / 24f, getHeight() / 24f);
    paint.setStyle(Paint.Style.STROKE);
    if (button.equals("UP") || button.equals("DOWN") || button.equals("LEFT")
        || button.equals("RIGHT")) {
      // The D-pad with the pressed direction filled in.
      Path cross = new Path();
      cross.moveTo(9, 2);
      cross.lineTo(15, 2);
      cross.lineTo(15, 9);
      cross.lineTo(22, 9);
      cross.lineTo(22, 15);
      cross.lineTo(15, 15);
      cross.lineTo(15, 22);
      cross.lineTo(9, 22);
      cross.lineTo(9, 15);
      cross.lineTo(2, 15);
      cross.lineTo(2, 9);
      cross.lineTo(9, 9);
      cross.close();
      canvas.drawPath(cross, paint);
      paint.setStyle(Paint.Style.FILL);
      RectF arm = button.equals("UP") ? new RectF(9, 2, 15, 9)
          : button.equals("DOWN")     ? new RectF(9, 15, 15, 22)
          : button.equals("LEFT")     ? new RectF(2, 9, 9, 15)
                                      : new RectF(15, 9, 22, 15);
      canvas.drawRect(arm, paint);
      paint.setStyle(Paint.Style.STROKE);
    } else if (button.equals("DPAD")) {
      Path cross = new Path();
      cross.moveTo(9, 2);
      cross.lineTo(15, 2);
      cross.lineTo(15, 9);
      cross.lineTo(22, 9);
      cross.lineTo(22, 15);
      cross.lineTo(15, 15);
      cross.lineTo(15, 22);
      cross.lineTo(9, 22);
      cross.lineTo(9, 15);
      cross.lineTo(2, 15);
      cross.lineTo(2, 9);
      cross.lineTo(9, 9);
      cross.close();
      canvas.drawPath(cross, paint);
    } else if (button.equals("PS_SQUARE")) {
      canvas.drawCircle(12, 12, 10, paint);
      canvas.drawRect(8, 8, 16, 16, paint);
    } else if (button.equals("PS_TRIANGLE")) {
      canvas.drawCircle(12, 12, 10, paint);
      Path triangle = new Path();
      triangle.moveTo(12, 7);
      triangle.lineTo(16.5f, 15);
      triangle.lineTo(7.5f, 15);
      triangle.close();
      canvas.drawPath(triangle, paint);
    } else if (button.equals("PS_CROSS") || button.equals("PS_CIRCLE")) {
      canvas.drawCircle(12, 12, 10, paint);
      if (button.equals("PS_CROSS")) {
        canvas.drawLine(8, 8, 16, 16, paint);
        canvas.drawLine(16, 8, 8, 16, paint);
      } else {
        canvas.drawCircle(12, 12, 4.5f, paint);
      }
    } else if (button.equals("A") || button.equals("B") || button.equals("X")
        || button.equals("Y")) {
      canvas.drawCircle(12, 12, 10, paint);
      drawLabel(canvas, button, 12, 15.8f, 12);
    } else if (button.contains("/")) {
      String[] pair = button.split("/");
      canvas.drawRoundRect(new RectF(1, 4, 24, 20), 4, 4, paint);
      canvas.drawRoundRect(new RectF(28, 4, 51, 20), 4, 4, paint);
      drawLabel(canvas, pair[0], 12.5f, 15, 8);
      drawLabel(canvas, pair[1], 39.5f, 15, 8);
    } else if (button.contains("+")) {
      // Both buttons together: two shoulder buttons joined by a plus.
      String[] pair = button.split("\\+");
      canvas.drawRoundRect(new RectF(1, 4, 23, 20), 4, 4, paint);
      canvas.drawRoundRect(new RectF(29, 4, 51, 20), 4, 4, paint);
      drawLabel(canvas, pair[0], 12, 15, 8);
      drawLabel(canvas, pair[1], 40, 15, 8);
      canvas.drawLine(24.5f, 12, 27.5f, 12, paint);
      canvas.drawLine(26, 10.5f, 26, 13.5f, paint);
    } else {
      float width = getWidth() * 24f / Math.max(1, getHeight());
      canvas.drawRoundRect(new RectF(1, 4, width - 1, 20), 4, 4, paint);
      drawLabel(canvas, button, width / 2, 15, button.length() > 2 ? 7 : button.length() > 1 ? 8 : 10);
    }
    canvas.restore();
  }

  private void drawLabel(Canvas canvas, String label, float x, float baseline, float size) {
    paint.setStyle(Paint.Style.FILL);
    paint.setTextSize(size);
    paint.setTextAlign(Paint.Align.CENTER);
    canvas.drawText(label, x, baseline, paint);
    paint.setStyle(Paint.Style.STROKE);
  }
}
