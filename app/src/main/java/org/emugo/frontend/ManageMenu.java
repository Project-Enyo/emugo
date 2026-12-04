package org.emugo.frontend;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/**
 * The Select menu of a game or an app, after the Switch's software options: a header with the
 * picture, name and version, sections on the left and what the chosen section holds on the right.
 * Moving through the sections shows their contents; right or A goes into them, left or B back.
 */
final class ManageMenu {
  static final class Entry {
    static final int INFO = 0, ACTION = 1, NOTE = 2, HEADING = 3;
    final int kind;
    final String title, value;
    final Runnable action;

    private Entry(int kind, String title, String value, Runnable action) {
      this.kind = kind;
      this.title = title;
      this.value = value;
      this.action = action;
    }
  }

  static final class Section {
    final String title;
    final List<Entry> entries = new ArrayList<>();

    Section(String title) {
      this.title = title;
    }

    /** A label and its value; left out when there is no value. */
    Section info(String label, String value) {
      if (value != null && !value.isEmpty())
        entries.add(new Entry(Entry.INFO, label, value, null));
      return this;
    }

    Section heading(String text) {
      entries.add(new Entry(Entry.HEADING, text, null, null));
      return this;
    }

    Section note(String text) {
      entries.add(new Entry(Entry.NOTE, text, null, null));
      return this;
    }

    /** Something to do, with an optional line underneath that says what it does. */
    Section action(String title, String description, Runnable run) {
      entries.add(new Entry(Entry.ACTION, title, description, run));
      return this;
    }

    boolean isEmpty() {
      return entries.isEmpty();
    }
  }

  private final Activity activity;
  private final Library library;
  private final ThemePalette colors;
  private final Typeface regular, bold;
  private final int selectedText;
  private Dialog dialog;
  private LinearLayout sectionColumn, pane;
  private ScrollView paneScroll;
  private ImageView picture;
  private TextView titleView, subtitleView;
  private final List<View> sectionRows = new ArrayList<>();
  private final List<View> paneRows = new ArrayList<>();
  private List<Section> sections = new ArrayList<>();
  private int current;
  private long lastNavigation;
  private Runnable dismissed;

  ManageMenu(Activity activity, Library library) {
    this.activity = activity;
    this.library = library;
    colors = ThemePalette.resolve(activity, library);
    regular = font("fonts/nunito.ttf");
    bold = font("fonts/nunito-bold.ttf");
    selectedText = Color.luminance(colors.accent) > 0.5 ? 0xff101112 : 0xfff7f7f5;
    build();
  }

  void onDismiss(Runnable action) {
    dismissed = action;
  }

  /** The header: an icon (apps) or a cover to load (games), the name and a line under it. */
  void header(Drawable icon, Uri cover, int fallbackIcon, String title, String subtitle) {
    titleView.setText(title);
    subtitleView.setText(subtitle == null ? "" : subtitle);
    subtitleView.setVisibility(subtitle == null || subtitle.isEmpty() ? View.GONE : View.VISIBLE);
    picture.setColorFilter(null);
    if (icon != null) {
      // The icon shows until the cover, if any, has loaded.
      picture.setImageDrawable(icon);
    } else if (fallbackIcon != 0) {
      picture.setImageResource(fallbackIcon);
      picture.setColorFilter(colors.muted);
    }
    if (cover == null) return;
    String expected = cover.toString();
    picture.setTag(expected);
    ImageCache.loadThumbnail(activity, cover, 320, bitmap -> {
      if (bitmap == null || !expected.equals(picture.getTag())) return;
      picture.setColorFilter(null);
      picture.setImageBitmap(bitmap);
    });
  }

  /** Shows these sections; the chosen one stays chosen (by title) when they are rebuilt. */
  void setSections(List<Section> value) {
    String chosen = current < sections.size() ? sections.get(current).title : null;
    boolean inPane = dialog.isShowing() && paneHasFocus();
    int paneIndex = inPane ? paneRows.indexOf(dialog.getCurrentFocus()) : -1;
    sections = new ArrayList<>();
    for (Section section : value)
      if (!section.isEmpty()) sections.add(section);
    current = 0;
    for (int index = 0; index < sections.size(); index++)
      if (sections.get(index).title.equals(chosen)) current = index;
    sectionColumn.removeAllViews();
    sectionRows.clear();
    for (int index = 0; index < sections.size(); index++) sectionRows.add(sectionRow(index));
    linkVertically(sectionRows);
    renderPane();
    if (inPane && !paneRows.isEmpty()) {
      paneRows.get(Math.max(0, Math.min(paneRows.size() - 1, paneIndex))).requestFocus();
    } else if (!sectionRows.isEmpty()) {
      sectionRows.get(current).requestFocus();
    }
    paintSections();
  }

  void show() {
    dialog.show();
    Window window = dialog.getWindow();
    if (window != null) {
      window.setLayout(-1, -1);
      window.setWindowAnimations(0);
      Brightness.apply(activity, window);
      window.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
          | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
          | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
          | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }
    if (!sectionRows.isEmpty()) sectionRows.get(current).requestFocus();
  }

  void dismiss() {
    if (dialog.isShowing()) dialog.dismiss();
  }

  boolean isShowing() {
    return dialog.isShowing();
  }

  private void build() {
    dialog = new Dialog(activity, android.R.style.Theme_Material_NoActionBar) {
      @Override
      public boolean dispatchKeyEvent(KeyEvent original) {
        KeyEvent event = Buttons.swap(original);
        return key(event) || super.dispatchKeyEvent(event);
      }
    };
    dialog.setOnDismissListener(d -> {
      if (dismissed != null) dismissed.run();
    });
    FrameLayout frame = new FrameLayout(activity);
    frame.setBackgroundColor(colors.background);
    // The launcher's status line on top, then the page.
    LinearLayout page = new LinearLayout(activity);
    page.setOrientation(LinearLayout.VERTICAL);
    frame.addView(page, new FrameLayout.LayoutParams(-1, -1));
    page.addView(new StatusBar(activity, colors.muted, colors.background, regular),
        new LinearLayout.LayoutParams(-1, dp(StatusBar.HEIGHT)));
    LinearLayout root = new LinearLayout(activity);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setPadding(dp(28), 0, dp(28), dp(18));
    page.addView(root, new LinearLayout.LayoutParams(-1, 0, 1));

    LinearLayout header = new LinearLayout(activity);
    header.setGravity(Gravity.CENTER_VERTICAL);
    picture = new ImageView(activity);
    picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
    picture.setClipToOutline(true);
    picture.setOutlineProvider(new android.view.ViewOutlineProvider() {
      @Override
      public void getOutline(View view, android.graphics.Outline outline) {
        outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(10));
      }
    });
    LinearLayout.LayoutParams pictureParams = new LinearLayout.LayoutParams(dp(64), dp(64));
    pictureParams.rightMargin = dp(18);
    header.addView(picture, pictureParams);
    LinearLayout names = new LinearLayout(activity);
    names.setOrientation(LinearLayout.VERTICAL);
    titleView = label("", 22, colors.foreground, bold);
    titleView.setSingleLine(true);
    titleView.setEllipsize(TextUtils.TruncateAt.END);
    names.addView(titleView);
    subtitleView = label("", 14, colors.muted, regular);
    subtitleView.setSingleLine(true);
    subtitleView.setEllipsize(TextUtils.TruncateAt.END);
    names.addView(subtitleView);
    header.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
    root.addView(header, new LinearLayout.LayoutParams(-1, dp(76)));

    LinearLayout columns = new LinearLayout(activity);
    columns.setOrientation(LinearLayout.HORIZONTAL);
    root.addView(columns, new LinearLayout.LayoutParams(-1, 0, 1));
    ScrollView sectionScroll = new ScrollView(activity);
    sectionScroll.setVerticalScrollBarEnabled(false);
    sectionScroll.setFillViewport(true);
    sectionColumn = new LinearLayout(activity);
    sectionColumn.setOrientation(LinearLayout.VERTICAL);
    sectionColumn.setPadding(0, dp(14), dp(14), dp(14));
    sectionScroll.addView(sectionColumn, new FrameLayout.LayoutParams(-1, -2));
    columns.addView(sectionScroll, new LinearLayout.LayoutParams(0, -1, .34f));
    paneScroll = new ScrollView(activity);
    paneScroll.setVerticalScrollBarEnabled(false);
    paneScroll.setFillViewport(true);
    paneScroll.setFocusable(false);
    paneScroll.setDefaultFocusHighlightEnabled(false);
    pane = new LinearLayout(activity);
    pane.setOrientation(LinearLayout.VERTICAL);
    pane.setPadding(dp(22), dp(14), dp(4), dp(24));
    paneScroll.addView(pane, new FrameLayout.LayoutParams(-1, -2));
    columns.addView(paneScroll, new LinearLayout.LayoutParams(0, -1, .66f));


    dialog.setContentView(frame);
    Sounds.init(activity);
    dialog.getWindow().getDecorView().getViewTreeObserver().addOnGlobalFocusChangeListener(
        (before, after) -> {
          if (before != null && after != null
              && android.os.SystemClock.uptimeMillis() - lastNavigation < 250)
            Sounds.play(Sounds.Sound.MOVE);
          paintSections();
        });
  }

  private boolean key(KeyEvent event) {
    int key = event.getKeyCode();
    boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
    boolean first = down && event.getRepeatCount() == 0;
    if (down) Sounds.wake();
    if (down && (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN
            || key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT))
      lastNavigation = android.os.SystemClock.uptimeMillis();
    boolean inPane = paneHasFocus();
    if (key == KeyEvent.KEYCODE_BUTTON_B || key == KeyEvent.KEYCODE_BACK) {
      if (first) {
        Sounds.play(Sounds.Sound.BACK);
        if (inPane) backToSections();
        else dismiss();
      }
      return true;
    }
    if (key == KeyEvent.KEYCODE_BUTTON_SELECT) {
      if (first) {
        Sounds.play(Sounds.Sound.CLOSE);
        dismiss();
      }
      return true;
    }
    if (key == KeyEvent.KEYCODE_DPAD_LEFT) {
      if (first && inPane) backToSections();
      return true;
    }
    boolean confirm = key == KeyEvent.KEYCODE_BUTTON_A || key == KeyEvent.KEYCODE_DPAD_CENTER
        || key == KeyEvent.KEYCODE_ENTER;
    if (!inPane && (key == KeyEvent.KEYCODE_DPAD_RIGHT || confirm)) {
      if (first && enterPane() && confirm) Sounds.play(Sounds.Sound.SELECT);
      return true;
    }
    if (inPane && key == KeyEvent.KEYCODE_DPAD_RIGHT) return true;
    if (inPane && dialog.getCurrentFocus() == paneScroll
        && (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN)) {
      if (down) paneScroll.smoothScrollBy(0, key == KeyEvent.KEYCODE_DPAD_UP ? -dp(48) : dp(48));
      return true;
    }
    if (inPane && confirm) {
      if (first) {
        View focused = dialog.getCurrentFocus();
        int index = paneRows.indexOf(focused);
        Entry entry = index < 0 ? null : actionAt(index);
        if (entry != null) {
          int before = Sounds.played;
          entry.action.run();
          if (Sounds.played == before) Sounds.play(Sounds.Sound.SELECT);
        }
      }
      return true;
    }
    return false;
  }

  private boolean paneHasFocus() {
    View focused = dialog.getCurrentFocus();
    return focused != null && (focused == paneScroll || paneRows.contains(focused));
  }

  private boolean enterPane() {
    if (!paneRows.isEmpty()) {
      paneRows.get(0).requestFocus();
      return true;
    }
    // Only information: the pane itself takes focus, so up and down scroll through it.
    if (pane.getHeight() > paneScroll.getHeight()) {
      paneScroll.setFocusable(true);
      paneScroll.requestFocus();
      return true;
    }
    return false;
  }

  private void backToSections() {
    paneScroll.setFocusable(false);
    if (current < sectionRows.size()) sectionRows.get(current).requestFocus();
  }

  private Entry actionAt(int rowIndex) {
    int seen = 0;
    for (Entry entry : sections.get(current).entries) {
      if (entry.kind != Entry.ACTION) continue;
      if (seen++ == rowIndex) return entry;
    }
    return null;
  }

  private View sectionRow(int index) {
    TextView row = label(sections.get(index).title, 17, colors.foreground, regular);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setSingleLine(true);
    row.setEllipsize(TextUtils.TruncateAt.END);
    row.setPadding(dp(16), dp(8), dp(14), dp(8));
    row.setMinHeight(dp(42));
    row.setFocusable(true);
    row.setFocusableInTouchMode(true);
    row.setDefaultFocusHighlightEnabled(false);
    row.setId(View.generateViewId());
    row.setOnFocusChangeListener((v, focused) -> {
      if (focused && current != index) {
        current = index;
        renderPane();
      }
    });
    row.setOnClickListener(v -> {
      current = index;
      renderPane();
      enterPane();
    });
    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
    params.bottomMargin = dp(4);
    sectionColumn.addView(row, params);
    return row;
  }

  /**
   * The focused section is an accent pill; while its contents have focus, the chosen section's
   * name stays in the accent colour.
   */
  private void paintSections() {
    View focused = dialog.getCurrentFocus();
    boolean inPane = paneHasFocus();
    for (int index = 0; index < sectionRows.size(); index++) {
      TextView row = (TextView) sectionRows.get(index);
      boolean hasFocus = row == focused;
      row.setBackground(hasFocus ? pill(colors.accent) : null);
      row.setTextColor(hasFocus ? selectedText
          : inPane && index == current ? colors.accent : colors.foreground);
    }
  }

  private void renderPane() {
    pane.removeAllViews();
    paneRows.clear();
    paneScroll.scrollTo(0, 0);
    if (current >= sections.size()) return;
    boolean firstLine = true;
    for (Entry entry : sections.get(current).entries) {
      switch (entry.kind) {
        case Entry.HEADING: {
          TextView heading = label(entry.title, 13, colors.muted, bold);
          LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
          params.topMargin = dp(firstLine ? 2 : 16);
          params.bottomMargin = dp(4);
          pane.addView(heading, params);
          break;
        }
        case Entry.INFO: {
          LinearLayout line = new LinearLayout(activity);
          line.setPadding(dp(4), dp(6), dp(4), dp(6));
          TextView name = label(entry.title, 15, colors.muted, regular);
          line.addView(name, new LinearLayout.LayoutParams(0, -2, .42f));
          TextView value = label(entry.value, 15, colors.foreground, regular);
          line.addView(value, new LinearLayout.LayoutParams(0, -2, .58f));
          pane.addView(line, new LinearLayout.LayoutParams(-1, -2));
          break;
        }
        case Entry.NOTE: {
          TextView note = label(entry.title, 14, colors.muted, regular);
          note.setPadding(dp(4), dp(4), dp(4), dp(8));
          pane.addView(note, new LinearLayout.LayoutParams(-1, -2));
          break;
        }
        default:
          paneRows.add(actionRow(entry));
      }
      firstLine = false;
    }
    linkVertically(paneRows);
    for (View row : paneRows) row.setNextFocusLeftId(row.getId());
  }

  private View actionRow(Entry entry) {
    LinearLayout row = new LinearLayout(activity);
    row.setOrientation(LinearLayout.VERTICAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setPadding(dp(16), dp(8), dp(16), dp(8));
    row.setMinimumHeight(dp(44));
    row.setFocusable(true);
    row.setFocusableInTouchMode(true);
    row.setDefaultFocusHighlightEnabled(false);
    row.setId(View.generateViewId());
    TextView name = label(entry.title, 17, colors.foreground, regular);
    row.addView(name);
    TextView detail = null;
    if (entry.value != null && !entry.value.isEmpty()) {
      detail = label(entry.value, 13, colors.muted, regular);
      row.addView(detail);
    }
    TextView description = detail;
    row.setOnFocusChangeListener((v, focused) -> {
      row.setBackground(focused ? pill(colors.accent) : null);
      name.setTextColor(focused ? selectedText : colors.foreground);
      if (description != null) description.setTextColor(focused ? selectedText : colors.muted);
    });
    row.setOnClickListener(v -> entry.action.run());
    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
    params.bottomMargin = dp(4);
    pane.addView(row, params);
    return row;
  }

  /** Up and down stay within the column: the first row is the top, the last the bottom. */
  private static void linkVertically(List<View> rows) {
    for (int index = 0; index < rows.size(); index++) {
      View row = rows.get(index);
      row.setNextFocusUpId(rows.get(Math.max(0, index - 1)).getId());
      row.setNextFocusDownId(rows.get(Math.min(rows.size() - 1, index + 1)).getId());
      row.setNextFocusRightId(row.getId());
    }
  }

  private GradientDrawable pill(int color) {
    GradientDrawable pill = new GradientDrawable();
    pill.setColor(color);
    pill.setCornerRadius(dp(40));
    return pill;
  }

  private TextView label(String value, int size, int color, Typeface face) {
    TextView text = new TextView(activity);
    text.setText(value);
    text.setTextSize(size);
    text.setTextColor(color);
    text.setTypeface(face);
    return text;
  }

  private Typeface font(String path) {
    try {
      return Typeface.createFromAsset(activity.getAssets(), path);
    } catch (Exception ignored) {
      return Typeface.DEFAULT;
    }
  }

  private int dp(float value) {
    return (int) (value * activity.getResources().getDisplayMetrics().density + 0.5f);
  }
}
