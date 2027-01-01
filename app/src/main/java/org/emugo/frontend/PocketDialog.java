package org.emugo.frontend;

import android.app.Activity;
import android.app.Dialog;
import android.content.DialogInterface;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Static, controller-friendly menus that share the launcher's visual language. */
final class PocketDialog {
  private PocketDialog() {}

  static final class Builder {
    private final Activity activity;
    private String title;
    private String message;
    private String[] items;
    private int selectedIndex = -1;
    private DialogInterface.OnClickListener itemClick;
    private String positiveLabel;
    private DialogInterface.OnClickListener positiveClick;
    private String negativeLabel;
    private DialogInterface.OnClickListener negativeClick;
    private DialogInterface.OnCancelListener cancelListener;
    private View customView;
    private boolean dismissOnItemClick = true;
    private Dialog activeDialog;
    private LinearLayout activeContent;
    private FrameLayout activeFrame;
    private Uri headerLogo, backdrop;
    private RowScrollView activeScroll;
    private Runnable backAction;
    private java.util.function.Predicate<KeyEvent> pageKeys;
    private RichRow.Entry[] entries;
    private java.util.function.IntConsumer entryClick;
    private boolean leftKey, rightKey, leftAxis, rightAxis;
    private ThemePalette activeColors;
    private Typeface regularFont, boldFont;

    Builder(Activity activity) {
      this.activity = activity;
    }

    Builder setTitle(int value) {
      return setTitle(activity.getString(value));
    }

    Builder setTitle(String value) {
      title = value;
      return this;
    }

    Builder setMessage(int value) {
      return setMessage(activity.getString(value));
    }

    Builder setMessage(String value) {
      message = value;
      return this;
    }

    Builder setView(View value) {
      customView = value;
      return this;
    }

    Builder setItems(String[] values, DialogInterface.OnClickListener click) {
      items = values;
      itemClick = click;
      selectedIndex = -1;
      return this;
    }

    Builder setSingleChoiceItems(
        String[] values, int selected, DialogInterface.OnClickListener click) {
      items = values;
      itemClick = click;
      selectedIndex = selected;
      return this;
    }

    Builder setPositiveButton(int label, DialogInterface.OnClickListener click) {
      return setPositiveButton(activity.getString(label), click);
    }

    Builder setPositiveButton(String label, DialogInterface.OnClickListener click) {
      positiveLabel = label;
      positiveClick = click;
      return this;
    }

    Builder setNegativeButton(int label, DialogInterface.OnClickListener click) {
      return setNegativeButton(activity.getString(label), click);
    }

    Builder setNegativeButton(String label, DialogInterface.OnClickListener click) {
      negativeLabel = label;
      negativeClick = click;
      return this;
    }

    Builder setOnCancelListener(DialogInterface.OnCancelListener listener) {
      cancelListener = listener;
      return this;
    }

    /** Runs instead of cancelling when B or Android back is pressed. */
    Builder setOnBack(Runnable action) {
      backAction = action;
      return this;
    }

    /** Starts close to the top, for long menus such as the in-game pause menu. */
    Builder nearTop() {
      topPadding = 24;
      return this;
    }

    /** Until the next page: gets every key first, and keeps those it returns true for. */
    void setPageKeys(java.util.function.Predicate<KeyEvent> keys) {
      pageKeys = keys;
    }

    private int topPadding = 72;

    Builder keepOpenOnItemClick() {
      dismissOnItemClick = false;
      return this;
    }

    void replacePage(String pageTitle, String[] values, int selected,
        DialogInterface.OnClickListener click) {
      headerLogo = backdrop = null;
      pageKeys = null;
      title = pageTitle;
      message = null;
      customView = null;
      positiveLabel = null;
      negativeLabel = null;
      items = values;
      selectedIndex = selected;
      itemClick = click;
      entries = null;
      if (activeDialog != null) renderPage();
    }

    /** A page with a message above its choices, such as a status with a way out. */
    void replacePage(String pageTitle, String text, String[] values, int selected,
        DialogInterface.OnClickListener click) {
      headerLogo = backdrop = null;
      pageKeys = null;
      title = pageTitle;
      message = text;
      customView = null;
      positiveLabel = null;
      negativeLabel = null;
      items = values;
      selectedIndex = selected;
      itemClick = click;
      entries = null;
      if (activeDialog != null) renderPage();
    }

    /** A page with a message, a view (such as a code) and choices below it. */
    void replacePage(String pageTitle, String text, View view, String[] values, int selected,
        DialogInterface.OnClickListener click) {
      headerLogo = backdrop = null;
      pageKeys = null;
      title = pageTitle;
      message = text;
      customView = view;
      positiveLabel = null;
      negativeLabel = null;
      items = values;
      selectedIndex = selected;
      itemClick = click;
      entries = null;
      if (activeDialog != null) renderPage();
    }

    /** A page of rich rows (image, title, detail, trailing value) under an optional summary. */
    void replaceEntries(String pageTitle, String summary, RichRow.Entry[] values,
        java.util.function.IntConsumer click) {
      headerLogo = backdrop = null;
      pageKeys = null;
      title = pageTitle;
      message = summary;
      customView = null;
      positiveLabel = null;
      negativeLabel = null;
      items = null;
      entries = values;
      entryClick = click;
      if (activeDialog != null) renderPage();
    }

    void setArtwork(Uri logo, Uri banner) {
      if (java.util.Objects.equals(headerLogo, logo)
          && java.util.Objects.equals(backdrop, banner)) return;
      headerLogo = logo;
      backdrop = banner;
      if (activeDialog == null || activeContent == null) return;
      // Late artwork must not move the selection or the scroll position.
      int ordinal = -1, seen = 0;
      View focused = activeContent.findFocus();
      for (int index = 0; index < activeContent.getChildCount(); index++) {
        View child = activeContent.getChildAt(index);
        if (!child.isFocusable()) continue;
        if (child == focused) ordinal = seen;
        seen++;
      }
      renderPage();
      if (ordinal < 0) return;
      seen = 0;
      for (int index = 0; index < activeContent.getChildCount(); index++) {
        View child = activeContent.getChildAt(index);
        if (!child.isFocusable()) continue;
        if (seen++ == ordinal) {
          child.requestFocus();
          break;
        }
      }
    }

    private long lastNavigation;

    Dialog show() {
      Library library = new Library(activity);
      activeColors = ThemePalette.resolve(activity, library);
      regularFont = font("fonts/nunito.ttf");
      boldFont = font("fonts/nunito-bold.ttf");
      Dialog dialog = new Dialog(activity, android.R.style.Theme_Material_NoActionBar) {
        @Override
        public boolean dispatchKeyEvent(KeyEvent original) {
          KeyEvent event = Buttons.swap(original);
          int key = event.getKeyCode();
          boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
          if (down) Sounds.wake();
          if (pageKeys != null && pageKeys.test(event)) return true;
          if (down && (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN
                  || key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT
                  || key == KeyEvent.KEYCODE_BUTTON_L2 || key == KeyEvent.KEYCODE_BUTTON_R2))
            lastNavigation = android.os.SystemClock.uptimeMillis();
          if (down && event.getRepeatCount() == 0
              && (key == KeyEvent.KEYCODE_BUTTON_A || key == KeyEvent.KEYCODE_DPAD_CENTER)
              && getCurrentFocus() != null && !(getCurrentFocus() instanceof EditText)) {
            // Actions with a sound of their own (screenshot, game start) replace the select.
            int before = Sounds.played;
            boolean handled = super.dispatchKeyEvent(event);
            if (Sounds.played == before) Sounds.play(Sounds.Sound.SELECT);
            return handled;
          }
          if (key == KeyEvent.KEYCODE_BUTTON_B || key == KeyEvent.KEYCODE_BACK) {
            if (getCurrentFocus() instanceof EditText && key == KeyEvent.KEYCODE_BACK)
              return super.dispatchKeyEvent(event);
            if (down && event.getRepeatCount() == 0) {
              Sounds.play(Sounds.Sound.BACK);
              if (backAction != null) backAction.run();
              else cancel();
            }
            return true;
          }
          if (key == KeyEvent.KEYCODE_BUTTON_L2 || key == KeyEvent.KEYCODE_BUTTON_R2) {
            trigger(key == KeyEvent.KEYCODE_BUTTON_L2, false, down);
            return true;
          }
          return super.dispatchKeyEvent(event);
        }
        @Override
        public boolean dispatchGenericMotionEvent(MotionEvent event) {
          int source = event.getSource();
          if (event.getActionMasked() == MotionEvent.ACTION_MOVE
              && ((source & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
                  || (source & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD)) {
            axis(true, Math.max(event.getAxisValue(MotionEvent.AXIS_LTRIGGER),
                event.getAxisValue(MotionEvent.AXIS_BRAKE)));
            axis(false, Math.max(event.getAxisValue(MotionEvent.AXIS_RTRIGGER),
                event.getAxisValue(MotionEvent.AXIS_GAS)));
          }
          return super.dispatchGenericMotionEvent(event);
        }
      };
      if (cancelListener != null)
        dialog.setOnCancelListener(cancelListener);

      FrameLayout frame = new FrameLayout(activity);
      frame.setBackgroundColor(activeColors.background);
      activeFrame = frame;
      RowScrollView scroll = new RowScrollView(activity);
      frame.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
      LinearLayout content = new LinearLayout(activity);
      content.setOrientation(LinearLayout.VERTICAL);
      content.setPadding(dp(8), dp(topPadding), dp(8), dp(topPadding == 72 ? 48 : 24));
      int width =
          Math.min(dp(390), activity.getResources().getDisplayMetrics().widthPixels - dp(48));
      scroll.addView(content,
          new FrameLayout.LayoutParams(width, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
      activeDialog = dialog;
      activeContent = content;
      activeScroll = scroll;
      renderPage();
      dialog.setContentView(frame);
      Sounds.init(activity);
      dialog.getWindow().getDecorView().getViewTreeObserver().addOnGlobalFocusChangeListener(
          (before, after) -> {
            if (before != null && after != null
                && android.os.SystemClock.uptimeMillis() - lastNavigation < 250)
              Sounds.play(Sounds.Sound.MOVE);
          });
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
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
      }
      return dialog;
    }

    private void renderPage() {
      LinearLayout content = activeContent;
      Dialog dialog = activeDialog;
      ThemePalette colors = activeColors;
      Typeface regular = regularFont;
      Typeface bold = boldFont;
      content.removeAllViews();
      activeScroll.scrollTo(0, 0);
      if (activeFrame != null) {
        activeFrame.setBackgroundColor(colors.background);
        if (backdrop != null) {
          String expected = backdrop.toString();
          ImageCache.loadThumbnail(activity, backdrop, 960, bitmap -> {
            if (activeFrame != null && backdrop != null
                && expected.equals(backdrop.toString()))
              activeFrame.setBackground(Wallpaper.artwork(activity, new Library(activity), bitmap));
          });
        }
      }
      if (title != null) {
        TextView heading = label(title, 22, colors.foreground, bold);
        if (headerLogo == null) {
          content.addView(heading);
        } else {
          // A fixed slot: the title shows in it until the logo replaces it, and its height
          // leaves room for every row of the page, so the menu never has to scroll.
          FrameLayout slot = new FrameLayout(activity);
          heading.setGravity(Gravity.CENTER_VERTICAL);
          slot.addView(heading, new FrameLayout.LayoutParams(-1, -1));
          ImageView logo = new ImageView(activity);
          logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
          logo.setVisibility(View.INVISIBLE);
          slot.addView(logo, new FrameLayout.LayoutParams(-1, -1));
          content.addView(slot, new LinearLayout.LayoutParams(-1, logoHeight()));
          String expected = headerLogo.toString();
          ImageCache.loadThumbnail(activity, headerLogo, 560, bitmap -> {
            if (bitmap != null && headerLogo != null && expected.equals(headerLogo.toString())) {
              logo.setImageBitmap(bitmap);
              logo.setVisibility(View.VISIBLE);
              heading.setVisibility(View.INVISIBLE);
            }
          });
        }
        gap(content, 22);
      }
      if (message != null) {
        TextView explanation = label(message, 14, colors.muted, regular);
        content.addView(explanation);
        gap(content, 20);
      }
      if (customView != null) {
        styleFields(customView, colors, regular);
        if (customView.getParent() instanceof ViewGroup)
          ((ViewGroup) customView.getParent()).removeView(customView);
        content.addView(customView);
        gap(content, 18);
      }

      View preferred = null;
      if (entries != null) {
        for (int index = 0; index < entries.length; index++) {
          final int choice = index;
          View row = RichRow.create(activity, colors, regular, bold, entries[index],
              () -> {
                if (entryClick != null) entryClick.accept(choice);
              });
          LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
          params.bottomMargin = dp(2);
          content.addView(row, params);
          if (preferred == null && row.isFocusable()) preferred = row;
        }
      }
      if (items != null) {
        for (int index = 0; index < items.length; index++) {
          final int choice = index;
          View row = option(content, items[index], colors, regular, index == selectedIndex, () -> {
            if (itemClick != null)
              itemClick.onClick(dialog, choice);
            if (dismissOnItemClick) dialog.dismiss();
          });
          if (preferred == null)
            preferred = row;
        }
      }
      if (positiveLabel != null) {
        View row = option(content, positiveLabel, colors, regular, false, () -> {
          if (positiveClick != null)
            positiveClick.onClick(dialog, DialogInterface.BUTTON_POSITIVE);
          dialog.dismiss();
        });
        if (preferred == null && items == null)
          preferred = row;
      }
      if (negativeLabel != null)
        option(content, negativeLabel, colors, regular, false, () -> {
          if (negativeClick != null)
            negativeClick.onClick(dialog, DialogInterface.BUTTON_NEGATIVE);
          dialog.dismiss();
        });

      if (preferred != null) {
        View first = preferred;
        if (dialog.isShowing()) first.requestFocus();
        else first.post(() -> first.requestFocus());
      }
    }

    /** Between a title line and 72 dp, whatever the rows below leave free on this screen. */
    private int logoHeight() {
      int rows = (items == null ? 0 : items.length) + (entries == null ? 0 : entries.length)
          + (positiveLabel != null ? 1 : 0) + (negativeLabel != null ? 1 : 0);
      int screen = activity.getResources().getDisplayMetrics().heightPixels;
      int used = dp(topPadding) + dp(topPadding == 72 ? 48 : 24) + dp(22) + rows * dp(40)
          + (message != null ? dp(40) : 0);
      return Math.max(dp(36), Math.min(dp(72), screen - used));
    }

    private void axis(boolean left, float value) {
      boolean pressed = left ? leftAxis : rightAxis;
      if (value >= 0.55f) pressed = true;
      else if (value <= 0.25f) pressed = false;
      trigger(left, true, pressed);
    }

    /** LT/RT jump three rows, like the launcher menus. */
    private void trigger(boolean left, boolean axis, boolean pressed) {
      boolean was = left ? leftKey || leftAxis : rightKey || rightAxis;
      if (left) {
        if (axis) leftAxis = pressed;
        else leftKey = pressed;
      } else {
        if (axis) rightAxis = pressed;
        else rightKey = pressed;
      }
      boolean is = left ? leftKey || leftAxis : rightKey || rightAxis;
      if (!was && is && activeScroll != null) activeScroll.jump(left ? -3 : 3);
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

    private TextView label(String value, int size, int color, Typeface face) {
      TextView text = new TextView(activity);
      text.setText(value);
      text.setTextSize(size);
      text.setTextColor(color);
      text.setTypeface(face);
      return text;
    }

    private void gap(LinearLayout content, int height) {
      content.addView(new View(activity), new LinearLayout.LayoutParams(1, dp(height)));
    }

    private View option(
        LinearLayout content, String name, ThemePalette colors, Typeface face,
        boolean selected, Runnable action) {
      TextView row = label(name, 17, colors.foreground, face);
      int checkId = activity.getResources().getIdentifier(
          "tabler_check", "drawable", activity.getPackageName());
      Drawable check = selected && checkId != 0 ? activity.getDrawable(checkId).mutate() : null;
      if (check != null) {
        check.setBounds(0, 0, dp(18), dp(18));
        check.setTint(colors.foreground);
        row.setCompoundDrawablesRelative(null, null, check, null);
        row.setContentDescription(name + ", " + activity.getString(R.string.selected));
      }
      row.setGravity(Gravity.CENTER_VERTICAL);
      row.setPadding(dp(14), dp(6), dp(14), dp(6));
      row.setMinHeight(dp(38));
      row.setFocusable(true);
      row.setFocusableInTouchMode(true);
      row.setDefaultFocusHighlightEnabled(false);
      row.setStateListAnimator(null);
      row.setForeground(null);
      row.setOnClickListener(v -> action.run());
      // On press, like the launcher's rows, so the action runs (and plays any sound of its own)
      // before the dialog decides whether to play the select sound.
      row.setOnKeyListener((v, key, e) -> {
        if (key != KeyEvent.KEYCODE_BUTTON_A && key != KeyEvent.KEYCODE_DPAD_CENTER
            && key != KeyEvent.KEYCODE_ENTER)
          return false;
        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) action.run();
        return true;
      });
      row.setOnFocusChangeListener((v, focused) -> {
        int selectedText = Color.luminance(colors.accent) > 0.5
            ? 0xff101112 : 0xfff7f7f5;
        row.setTextColor(focused ? selectedText : colors.foreground);
        if (check != null) check.setTint(focused ? selectedText : colors.foreground);
        if (focused) {
          GradientDrawable pill = new GradientDrawable();
          pill.setColor(colors.accent);
          pill.setCornerRadius(dp(40));
          row.setBackground(pill);
        } else {
          row.setBackground(null);
        }
      });
      LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
      params.bottomMargin = dp(2);
      content.addView(row, params);
      return row;
    }

    private void styleFields(View view, ThemePalette colors, Typeface face) {
      if (view instanceof EditText) {
        EditText field = (EditText) view;
        field.setTypeface(face);
        field.setTextColor(colors.foreground);
        field.setHintTextColor(colors.muted);
        field.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable outline = new GradientDrawable();
        outline.setColor(colors.background);
        outline.setStroke(dp(1), colors.muted);
        field.setBackground(outline);
      }
      if (view instanceof ViewGroup) {
        ViewGroup group = (ViewGroup) view;
        for (int index = 0; index < group.getChildCount(); index++)
          styleFields(group.getChildAt(index), colors, face);
      }
    }
  }
}
