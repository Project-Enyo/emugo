package org.emugo.frontend;

import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The launcher's control hints: controller glyphs in the user's layout with short labels. The
 * Home and library footer uses it as is; over pictures (screenshots, rewind) it sits on a 75%
 * transparent black bar so it stays readable.
 */
final class HintBar extends LinearLayout {
  /** Height of the bar in dp. */
  static final int HEIGHT = 42;
  private final Library library;
  private final float density;
  private final int color;
  private Typeface font;

  HintBar(Context context, Library library, int color) {
    super(context);
    this.library = library;
    this.color = color;
    density = context.getResources().getDisplayMetrics().density;
    setOrientation(HORIZONTAL);
    setGravity(Gravity.CENTER_VERTICAL);
    setPadding(dp(18), 0, dp(18), 0);
    try {
      font = Typeface.createFromAsset(context.getAssets(), "fonts/nunito-bold.ttf");
    } catch (Exception ignored) {
    }
  }

  /** The bar for use over a picture: white hints on 75% transparent black. */
  static HintBar overPicture(Context context, Library library) {
    HintBar bar = new HintBar(context, library, 0xffffffff);
    bar.setBackgroundColor(0xbf000000);
    return bar;
  }

  private int dp(float value) {
    return Math.round(value * density);
  }

  void clear() {
    removeAllViews();
  }

  /** Plain text before the hints, such as the picture's name. */
  void text(String value) {
    TextView label = label(value);
    LayoutParams params = new LayoutParams(-2, -1);
    params.rightMargin = dp(18);
    addView(label, params);
  }

  /**
   * A button and what it does. The button is given by its Nintendo name (A, B, X, Y, L, R, L/R,
   * ZL/ZR, START, SELECT, DPAD) or as a glyph name, and drawn in the user's layout.
   */
  void hint(String button, String action) {
    String glyph = ControllerGlyph.name(library, button);
    LinearLayout item = new LinearLayout(getContext());
    item.setGravity(Gravity.CENTER_VERTICAL);
    LayoutParams itemParams = new LayoutParams(-2, -1);
    itemParams.rightMargin = dp(18);
    addView(item, itemParams);
    ControllerGlyph icon = new ControllerGlyph(getContext(), glyph, color);
    // Glyphs a little smaller than the footer used to draw them, labels larger and bold, so both
    // read from arm's length on a handheld.
    LayoutParams iconParams =
        new LayoutParams(dp(ControllerGlyph.widthDp(glyph) * 20f / 24f), dp(20));
    iconParams.rightMargin = dp(6);
    item.addView(icon, iconParams);
    item.addView(label(action));
  }

  /** A ring that fills while a button is held, before the hint's text. */
  static final class HoldRing extends android.view.View {
    private final android.graphics.Paint paint =
        new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
    private float progress;

    HoldRing(Context context, int color) {
      super(context);
      paint.setColor(color);
      paint.setStyle(android.graphics.Paint.Style.STROKE);
      paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
    }

    void setProgress(float value) {
      progress = value;
      invalidate();
    }

    @Override
    protected void onDraw(android.graphics.Canvas canvas) {
      float stroke = getHeight() / 8f;
      paint.setStrokeWidth(stroke);
      android.graphics.RectF box = new android.graphics.RectF(
          stroke, stroke, getWidth() - stroke, getHeight() - stroke);
      paint.setAlpha(70);
      canvas.drawOval(box, paint);
      paint.setAlpha(255);
      if (progress > 0) canvas.drawArc(box, -90, 360 * progress, false, paint);
    }
  }

  /** A hint for holding a button, with a ring that shows how long is left. */
  HoldRing holdHint(String button, String action) {
    hint(button, action);
    LinearLayout item = (LinearLayout) getChildAt(getChildCount() - 1);
    HoldRing ring = new HoldRing(getContext(), color);
    LayoutParams params = new LayoutParams(dp(16), dp(16));
    params.rightMargin = dp(6);
    item.addView(ring, 1, params);
    return ring;
  }

  private TextView label(String value) {
    TextView view = new TextView(getContext());
    view.setText(value);
    view.setTextColor(color);
    view.setTextSize(13);
    view.setSingleLine(true);
    view.setGravity(Gravity.CENTER_VERTICAL);
    if (font != null) view.setTypeface(font);
    return view;
  }
}
