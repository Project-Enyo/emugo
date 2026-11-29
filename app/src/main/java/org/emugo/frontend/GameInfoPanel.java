package org.emugo.frontend;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Read-only selected-game details; the correction action appears on the primary display. */
final class GameInfoPanel extends ScrollView {
  private final LinearLayout content;
  private final Typeface regular, bold;
  private final int foreground, muted;
  private Uri shownCover;

  private final int accent;
  private TextView action;

  GameInfoPanel(Context context, Typeface regular, Typeface bold, int background, int foreground,
      int muted, int accent) {
    super(context);
    this.regular = regular;
    this.bold = bold;
    this.foreground = foreground;
    this.muted = muted;
    this.accent = accent;
    // Flat like the launcher's lists: no card, the page background shows through.
    setFillViewport(true);
    setVerticalScrollBarEnabled(false);
    // The panel itself takes focus, so the D-pad scrolls the details; the button at the end
    // is reached by scrolling past the last of them.
    setFocusable(true);
    setFocusableInTouchMode(false);
    setDefaultFocusHighlightEnabled(false);
    setDescendantFocusability(FOCUS_BEFORE_DESCENDANTS);
    GradientDrawable thumb = new GradientDrawable();
    thumb.setColor(accent);
    thumb.setCornerRadius(dp(2));
    thumb.setSize(dp(4), dp(24));
    setVerticalScrollbarThumbDrawable(thumb);
    setOnFocusChangeListener((v, focused) -> showScrollbar(focused));
    content = new LinearLayout(context);
    content.setOrientation(LinearLayout.VERTICAL);
    content.setPadding(dp(8), 0, dp(8), dp(28));
    addView(content);
  }
  /** While the panel has focus, a scrollbar in the accent colour shows it is being scrolled. */
  private void showScrollbar(boolean shown) {
    setVerticalScrollBarEnabled(shown && canScroll());
    setScrollbarFadingEnabled(!shown);
    if (shown) awakenScrollBars();
  }
  private boolean canScroll() {
    return canScrollVertically(1) || canScrollVertically(-1);
  }
  /**
   * One D-pad step through the details: about a third of the panel. Returns false at the end,
   * where down moves on to the button instead.
   */
  boolean scrollStep(int direction) {
    if (!canScrollVertically(direction)) return false;
    smoothScrollBy(0, direction * Math.max(dp(48), getHeight() / 3));
    return true;
  }
  /** The "find a match" row, if shown; focus returns to the list from it. */
  View action() {
    return action != null && action.getParent() != null ? action : null;
  }
  /** No game highlighted: a controller in a soft circle, a title and a hint, centred. */
  private void showEmpty() {
    content.setGravity(Gravity.CENTER);
    android.widget.FrameLayout badge = new android.widget.FrameLayout(getContext());
    GradientDrawable circle = new GradientDrawable();
    circle.setShape(GradientDrawable.OVAL);
    circle.setColor(Color.argb(28, Color.red(foreground), Color.green(foreground),
        Color.blue(foreground)));
    badge.setBackground(circle);
    ImageView icon = new ImageView(getContext());
    icon.setImageResource(R.drawable.tabler_device_gamepad);
    icon.setColorFilter(muted);
    badge.addView(icon, new android.widget.FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER));
    LinearLayout.LayoutParams badgeParams = new LinearLayout.LayoutParams(dp(88), dp(88));
    badgeParams.gravity = Gravity.CENTER_HORIZONTAL;
    content.addView(badge, badgeParams);
    TextView title = label(getContext().getString(R.string.scraper_select_game), 20, true,
        foreground);
    title.setGravity(Gravity.CENTER);
    LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(-1, -2);
    titleParams.topMargin = dp(20);
    content.addView(title, titleParams);
    TextView hint = label(getContext().getString(R.string.scraper_select_game_hint), 15, false,
        muted);
    hint.setGravity(Gravity.CENTER);
    hint.setMaxWidth(dp(340));
    LinearLayout.LayoutParams hintParams = new LinearLayout.LayoutParams(-2, -2);
    hintParams.topMargin = dp(8);
    hintParams.gravity = Gravity.CENTER_HORIZONTAL;
    content.addView(hint, hintParams);
    scrollTo(0, 0);
  }
  private android.graphics.drawable.Drawable roundedCover(android.graphics.Bitmap image) {
    float scale = Math.min(1f, dp(250) / (float) Math.max(1, image.getHeight()));
    float radius = dp(12) / Math.max(.01f, scale);
    android.graphics.Bitmap out = android.graphics.Bitmap.createBitmap(image.getWidth(),
        image.getHeight(), android.graphics.Bitmap.Config.ARGB_8888);
    android.graphics.Canvas canvas = new android.graphics.Canvas(out);
    android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
    paint.setShader(new android.graphics.BitmapShader(image,
        android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP));
    canvas.drawRoundRect(0, 0, image.getWidth(), image.getHeight(), radius, radius, paint);
    return new android.graphics.drawable.BitmapDrawable(getResources(), out);
  }
  private int dp(int value) {
    return (int) (value * getResources().getDisplayMetrics().density + .5f);
  }
  private TextView label(String value, int size, boolean heavy, int color) {
    TextView text = new TextView(getContext());
    text.setText(value);
    text.setTextSize(size);
    text.setTypeface(heavy ? bold : regular);
    text.setTextColor(color);
    text.setLineSpacing(dp(2), 1f);
    text.setPadding(dp(14), 0, dp(14), 0);
    return text;
  }
  private LinearLayout fieldView(int title, String value) {
    if (value == null || value.isEmpty()) return null;
    LinearLayout field = new LinearLayout(getContext());
    field.setOrientation(LinearLayout.VERTICAL);
    field.addView(label(getContext().getString(title), 15, false, muted));
    LinearLayout.LayoutParams valueParams = new LinearLayout.LayoutParams(-1, -2);
    valueParams.topMargin = dp(4);
    field.addView(label(value, 17, false, foreground), valueParams);
    return field;
  }
  private void field(int title, String value) {
    LinearLayout field = fieldView(title, value);
    if (field == null) return;
    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
    params.topMargin = dp(20);
    content.addView(field, params);
  }
  private void pair(int leftTitle, String leftValue, int rightTitle, String rightValue) {
    LinearLayout left = fieldView(leftTitle, leftValue);
    LinearLayout right = fieldView(rightTitle, rightValue);
    if (left == null && right == null) return;
    LinearLayout row = new LinearLayout(getContext());
    row.setOrientation(LinearLayout.HORIZONTAL);
    if (left != null) {
      LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
      params.rightMargin = dp(12);
      row.addView(left, params);
    } else row.addView(new View(getContext()), new LinearLayout.LayoutParams(0, 1, 1));
    if (right != null)
      row.addView(right, new LinearLayout.LayoutParams(0, -2, 1));
    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
    params.topMargin = dp(20);
    content.addView(row, params);
  }
  private String shownKey;

  void show(Library.Game game, TheGamesDb.Info info, Runnable correct) {
    // Repeated updates with the same details must not rebuild the panel: that would reload the
    // cover and drop the focus from the "find a match" row.
    String key = game == null ? "" : Library.favouriteKey(game) + "\n" + (info == null ? "?"
        : info.missing + "\n" + info.title + "\n" + info.description + "\n" + info.date + "\n"
            + info.developer + "\n" + info.publisher + "\n" + info.genre + "\n" + info.players
            + "\n" + info.cover) + "\n" + (correct != null);
    if (key.equals(shownKey)) return;
    boolean newGame = shownKey == null || !shownKey.startsWith(
        game == null ? "\u0000" : Library.favouriteKey(game) + "\n");
    shownKey = key;
    boolean hadFocus = action != null && action.isFocused();
    content.removeAllViews();
    shownCover = null;
    if (game == null) {
      showEmpty();
      return;
    }
    content.setGravity(Gravity.TOP);
    String title = info != null && !info.title.isEmpty() ? info.title : game.title;
    TextView heading = label(title, 22, true, foreground);
    heading.setSingleLine(true);
    heading.setEllipsize(android.text.TextUtils.TruncateAt.END);
    content.addView(heading);
    if (info != null && info.cover != null) {
      ImageView cover = new ImageView(getContext());
      cover.setScaleType(ImageView.ScaleType.FIT_START);
      cover.setAdjustViewBounds(true);
      cover.setMaxHeight(dp(250));
      cover.setPadding(dp(14), 0, dp(14), 0);
      LinearLayout.LayoutParams coverParams = new LinearLayout.LayoutParams(-2, -2);
      coverParams.topMargin = dp(18);
      content.addView(cover, coverParams);
      Uri expected = info.cover;
      shownCover = expected;
      ImageCache.loadThumbnail(getContext(), expected, 960, image -> {
        if (!expected.equals(shownCover) || image == null) return;
        // Rounded box art: the corners belong to the image, not to an empty frame.
        cover.setImageDrawable(roundedCover(image));
      });
    }
    if (info == null) {
      field(R.string.scraper_status, getContext().getString(R.string.scraper_loading));
    } else if (info.missing) {
      field(R.string.scraper_status, getContext().getString(R.string.scraper_no_match));
    } else {
      field(R.string.scraper_description, info.description);
      pair(R.string.scraper_release_date, info.date,
          R.string.scraper_genre, info.genre);
      pair(R.string.scraper_developer, info.developer,
          R.string.scraper_publisher, info.publisher);
      field(R.string.scraper_players, info.players);
    }
    action = null;
    if (correct != null) {
      TextView row = label(getContext().getString(R.string.scraper_find_match), 17, false,
          foreground);
      row.setGravity(Gravity.CENTER_VERTICAL);
      row.setPadding(dp(14), dp(6), dp(14), dp(6));
      row.setMinHeight(dp(38));
      row.setFocusable(true);
      row.setFocusableInTouchMode(true);
      row.setDefaultFocusHighlightEnabled(false);
      row.setStateListAnimator(null);
      int selectedText = Color.luminance(accent) > 0.5 ? 0xff101112 : 0xfff7f7f5;
      row.setOnFocusChangeListener((v, focused) -> {
        if (focused) {
          GradientDrawable pill = new GradientDrawable();
          pill.setColor(accent);
          pill.setCornerRadius(dp(40));
          row.setBackground(pill);
        } else row.setBackground(null);
        row.setTextColor(focused ? selectedText : foreground);
      });
      LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
      params.topMargin = dp(18);
      content.addView(row, params);
      row.setOnClickListener(v -> correct.run());
      action = row;
      if (hadFocus) row.requestFocus();
    }
    // New details for the same game keep the place the player scrolled to.
    if (newGame) scrollTo(0, 0);
    if (isFocused()) post(() -> showScrollbar(true));
  }
}
