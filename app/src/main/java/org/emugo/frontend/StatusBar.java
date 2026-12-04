package org.emugo.frontend;

import android.bluetooth.BluetoothAdapter;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.BatteryManager;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Date;

/**
 * The status line at the top right of the launcher and its menus: Wi-Fi, Bluetooth, background
 * work, the time and the battery. It refreshes itself every second while it is on screen.
 */
final class StatusBar extends LinearLayout {
  /** Height of the bar in dp. */
  static final int HEIGHT = 40;
  private final int muted, background;
  private final Typeface font;
  private ImageView spinner;
  private android.animation.ObjectAnimator spinning;
  private final Runnable tick = new Runnable() {
    public void run() {
      update();
      postDelayed(this, 1000);
    }
  };

  StatusBar(Context context, int muted, int background, Typeface font) {
    super(context);
    this.muted = muted;
    this.background = background;
    this.font = font;
    setGravity(Gravity.CENTER_VERTICAL);
    setPadding(dp(18), 0, dp(18), 0);
    update();
  }

  @Override
  protected void onAttachedToWindow() {
    super.onAttachedToWindow();
    removeCallbacks(tick);
    post(tick);
  }

  @Override
  protected void onDetachedFromWindow() {
    removeCallbacks(tick);
    if (spinning != null) spinning.cancel();
    super.onDetachedFromWindow();
  }

  private int dp(float value) {
    return (int) (value * getResources().getDisplayMetrics().density + .5f);
  }

  void update() {
    removeAllViews();
    addView(new View(getContext()), new LayoutParams(0, 1, 1));
    Context context = getContext();
    boolean wifi = false;
    int wifiStrength = NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED;
    boolean bluetooth = false;
    try {
      ConnectivityManager cm =
          (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
      NetworkCapabilities cap = cm.getNetworkCapabilities(cm.getActiveNetwork());
      wifi = cap != null && cap.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
      if (wifi) wifiStrength = cap.getSignalStrength();
    } catch (Exception ignored) {
    }
    try {
      BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
      bluetooth = adapter != null && adapter.isEnabled();
    } catch (Exception ignored) {
    }
    String wifiIcon = "tabler_wifi_off";
    if (wifi)
      wifiIcon =
          wifiStrength == NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED || wifiStrength >= -55
          ? "tabler_wifi"
          : wifiStrength >= -67 ? "tabler_wifi_2"
          : wifiStrength >= -80 ? "tabler_wifi_1"
                                : "tabler_wifi_0";
    icon(wifiIcon, true, muted);
    icon("tabler_bluetooth", bluetooth, muted);
    if (spinner != null && spinner.getParent() instanceof ViewGroup)
      ((ViewGroup) spinner.getParent()).removeView(spinner);
    if (BackgroundWork.active()) {
      if (spinner == null) {
        spinner = new ImageView(context);
        spinner.setImageResource(R.drawable.tabler_loader);
        spinner.setContentDescription(context.getString(R.string.loading));
        spinning = android.animation.ObjectAnimator.ofFloat(spinner, View.ROTATION, 0f, 360f);
        spinning.setDuration(3000);
        spinning.setRepeatCount(android.animation.ValueAnimator.INFINITE);
        spinning.setInterpolator(new android.view.animation.LinearInterpolator());
      }
      spinner.setColorFilter(muted);
      LayoutParams params = new LayoutParams(dp(16), dp(16));
      params.rightMargin = dp(5);
      addView(spinner, params);
      if (!spinning.isRunning()) spinning.start();
    } else if (spinning != null && spinning.isRunning()) {
      spinning.cancel();
      spinner.setRotation(0);
    }
    icon("tabler_clock", true, muted);
    TextView time = label(android.text.format.DateFormat.getTimeFormat(context).format(new Date()),
        muted);
    LayoutParams timeParams = new LayoutParams(-2, -1);
    timeParams.rightMargin = dp(10);
    addView(time, timeParams);
    try {
      BatteryManager battery = (BatteryManager) context.getSystemService(Context.BATTERY_SERVICE);
      int level = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
      Intent state =
          context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
      boolean charging = state != null && state.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
      String batteryIcon = charging ? "tabler_battery_charging"
          : level <= 25             ? "tabler_battery_1"
          : level <= 50             ? "tabler_battery_2"
          : level <= 75             ? "tabler_battery_3"
                                    : "tabler_battery_4";
      boolean light = Color.luminance(background) > 0.5;
      int color = charging ? muted
          : level <= 5     ? (light ? 0xffd32f2f : 0xffff5c5c)
          : level <= 20    ? (light ? 0xffb88600 : 0xfff5c542)
                           : muted;
      icon(batteryIcon, true, color);
      addView(label(level + "%", color));
    } catch (Exception ignored) {
    }
  }

  private void icon(String name, boolean active, int color) {
    int drawable = getResources().getIdentifier(name, "drawable", getContext().getPackageName());
    if (drawable == 0) return;
    ImageView icon = new ImageView(getContext());
    icon.setImageResource(drawable);
    icon.setColorFilter(color);
    icon.setAlpha(active ? 1f : 0.3f);
    LayoutParams params = new LayoutParams(dp(16), dp(16));
    params.rightMargin = dp(5);
    addView(icon, params);
  }

  private TextView label(String value, int color) {
    TextView text = new TextView(getContext());
    text.setText(value);
    text.setTextColor(color);
    text.setTextSize(12);
    if (font != null) text.setTypeface(font);
    text.setGravity(Gravity.CENTER_VERTICAL);
    return text;
  }
}
