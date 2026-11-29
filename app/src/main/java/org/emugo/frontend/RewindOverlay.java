package org.emugo.frontend;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import java.util.Locale;

/**
 * The rewind timeline shown over the paused game: how far back the picture is, a track from the
 * oldest moment on the left to the moment the timeline opened on the right, and the controls.
 */
final class RewindOverlay extends FrameLayout {
  private final Track track;
  private final float density;

  RewindOverlay(Context context, Library library) {
    super(context);
    density = context.getResources().getDisplayMetrics().density;
    LinearLayout column = new LinearLayout(context);
    column.setOrientation(LinearLayout.VERTICAL);
    track = new Track(context);
    track.setBackgroundColor(0xbf000000);
    column.addView(track, new LinearLayout.LayoutParams(-1, dp(64)));
    HintBar hints = HintBar.overPicture(context, library);
    hints.hint("L/R", context.getString(R.string.rewind_scrub));
    hints.hint("A", context.getString(R.string.rewind_resume_here));
    hints.hint("B", context.getString(R.string.rewind_cancel));
    column.addView(hints, new LinearLayout.LayoutParams(-1, dp(HintBar.HEIGHT)));
    addView(column, new LayoutParams(-1, -2, Gravity.BOTTOM));
  }

  private int dp(float value) {
    return Math.round(value * density);
  }

  /** steps: how many steps back exist; position: 0 (now) to steps; secondsPerStep for labels. */
  void show(int steps, int position, float secondsPerStep) {
    track.steps = steps;
    track.position = position;
    track.secondsPerStep = secondsPerStep;
    track.invalidate();
  }

  private final class Track extends View {
    int steps, position;
    float secondsPerStep;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    Track(Context context) {
      super(context);
      try {
        paint.setTypeface(Typeface.createFromAsset(context.getAssets(), "fonts/nunito-bold.ttf"));
      } catch (Exception ignored) {
      }
    }

    @Override
    protected void onDraw(Canvas canvas) {
      float d = density;
      float left = 18 * d, right = getWidth() - 18 * d;
      float labelWidth = 76 * d;
      float trackLeft = left + labelWidth, y = getHeight() / 2f;
      paint.setColor(0xffffffff);
      paint.setTextSize(18 * d);
      paint.setTextAlign(Paint.Align.LEFT);
      float seconds = position * secondsPerStep;
      String label = position == 0 ? "0.0 s"
                                   : String.format(Locale.getDefault(), "−%.1f s", seconds);
      canvas.drawText(label, left, y + 6 * d, paint);
      paint.setColor(0x40ffffff);
      canvas.drawRoundRect(new RectF(trackLeft, y - 2 * d, right, y + 2 * d), 2 * d, 2 * d, paint);
      float fraction = steps == 0 ? 1f : 1f - position / (float) steps;
      float x = trackLeft + (right - trackLeft) * fraction;
      paint.setColor(0xffffffff);
      // Filled: the history kept when resuming here. The rest to the right is dropped.
      canvas.drawRoundRect(new RectF(trackLeft, y - 2 * d, x, y + 2 * d), 2 * d, 2 * d, paint);
      canvas.drawCircle(x, y, 8 * d, paint);
    }
  }
}
