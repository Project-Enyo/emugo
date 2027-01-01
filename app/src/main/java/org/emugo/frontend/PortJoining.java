package org.emugo.frontend;

import android.app.Activity;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.widget.LinearLayout;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Join a friend in a port's game menu, for games that can go on with it: the same as Home's Join a
 * game, but only for this game, which keeps running.
 */
final class PortJoining implements NetJoin.Screen {
  private final Activity activity;
  private final Library library;
  private final Ports.Port port;
  private final PocketDialog.Builder menu;
  private final PortHosting.Screen screen;
  private final StringBuilder code = new StringBuilder();
  private Runnable back;
  private NetJoin joining;
  private List<String> shown; // the hosts on the page, or null on another one
  private boolean closed;

  PortJoining(Activity activity, Library library, Ports.Port port, PocketDialog.Builder menu,
      PortHosting.Screen screen) {
    this.activity = activity;
    this.library = library;
    this.port = port;
    this.menu = menu;
    this.screen = screen;
  }

  /** back shows the page before. */
  void show(Runnable back) {
    this.back = back;
    cancel();
    shown = null;
    codeView = null;
    if (NetJoin.permitted(activity)) {
      joining = NetJoin.start(activity, library, this);
      if (joining != null) return;
    }
    // A code needs no permission; finding games nearby does, and asks when chosen.
    screen.onBack(back);
    menu.replacePage(activity.getString(R.string.join_game),
        new String[] {activity.getString(R.string.enter_a_code),
            activity.getString(R.string.find_games_nearby)},
        -1, (d, w) -> {
          if (w == 0) enterCode();
          else if (NetJoin.permitted(activity)) show(back);
          else NetJoin.askPermission(activity);
        });
  }

  void permissionAnswered() {
    if (NetJoin.permitted(activity)) show(back);
    else PocketNotice.show(activity, R.string.nearby_permission_needed);
  }

  private void leavePage() {
    cancel();
    back.run();
  }

  /** From a code or an attempt to join, back leads to the page that it was chosen on. */
  private void showAgain() {
    show(back);
  }

  @Override
  public void showOffers(List<WifiDirect.Offer> offers) {
    if (closed) return;
    List<WifiDirect.Offer> usable = new ArrayList<>();
    List<String> labels = new ArrayList<>();
    labels.add(activity.getString(R.string.enter_a_code));
    for (WifiDirect.Offer offer : offers) {
      // Some devices only show who hosts, not what.
      if (offer.game != null && !offer.game.isEmpty() && !port.title.startsWith(offer.game)) continue;
      usable.add(offer);
      labels.add(offer.hostName);
    }
    boolean off = !WifiDirect.on(activity);
    if (off) labels.add(activity.getString(R.string.turn_on_wifi));
    if (labels.equals(shown)) return; // the selection stays where it is
    screen.onBack(this::leavePage);
    menu.replacePage(activity.getString(R.string.join_game),
        activity.getString(
            usable.isEmpty() ? NetJoin.nobodyYet(activity) : R.string.choose_a_game_to_join),
        labels.toArray(new String[0]), -1, (d, w) -> {
          if (w == 0) enterCode();
          else if (w > usable.size()) WifiDirect.showSwitch(activity);
          else if (joining != null) joining.join(usable.get(w - 1));
        });
    shown = labels;
  }

  @Override
  public void showStatus(String title, String text) {
    if (closed) return;
    shown = null;
    codeView = null;
    screen.onBack(this::showAgain);
    menu.replacePage(title, text, new String[] {activity.getString(R.string.cancel)}, -1,
        (d, w) -> showAgain());
  }

  @Override
  public void showChoice(String title, String text, List<String> labels,
      java.util.function.IntConsumer chosen) {
    // Only for the built-in emulators.
  }

  /** It failed, or was cancelled. */
  @Override
  public void closed() {
    shown = null;
    if (joining == null) return;
    joining = null;
    if (!closed) showAgain();
  }

  @Override
  public boolean wants(NetGame game) {
    return Library.PORTS.folder.equals(game.system) && port.title.equals(game.title);
  }

  @Override
  public boolean takes(Library.Game game, NetSession session) {
    joining = null;
    try {
      PortLink link = PortLink.start(activity, session, port, null);
      if (PortHostActivity.latest != null) PortHostActivity.latest.links.add(link);
      session.send(NetSession.READY, new byte[0]);
      Sounds.play(Sounds.Sound.PLAYER_JOINED);
      screen.resume();
    } catch (IOException e) {
      session.leave();
      NetJoin.endWifi();
      PocketNotice.show(activity, R.string.could_not_connect);
      showAgain();
    }
    return true;
  }

  // ---- A code ----
  private static final long HOLD_MS = 3000; // as on Home
  private CodeView codeView; // while that page is shown
  private HintBar.HoldRing holdRing;
  private long holdStarted;
  /** Holding Select leads back; the ring fills meanwhile. */
  private final Runnable holding = new Runnable() {
    @Override
    public void run() {
      if (closed || codeView == null) return;
      float progress = (SystemClock.uptimeMillis() - holdStarted) / (float) HOLD_MS;
      if (progress >= 1f) {
        Sounds.play(Sounds.Sound.BACK);
        showAgain();
        return;
      }
      holdRing.setProgress(progress);
      codeView.postDelayed(this, 16);
    }
  };

  private void enterCode() {
    cancel();
    shown = null;
    code.setLength(0);
    int color = ThemePalette.resolve(activity, library).foreground;
    LinearLayout page = new LinearLayout(activity);
    page.setOrientation(LinearLayout.VERTICAL);
    CodeView view = new CodeView(activity, library, color);
    codeView = view;
    page.addView(view, new LinearLayout.LayoutParams(-1, dp(56)));
    // Touch screens without a controller tap the buttons instead.
    LinearLayout pad = new LinearLayout(activity);
    pad.setGravity(Gravity.CENTER);
    for (int i = 0; i < Online.SYMBOLS.length; i++) {
      int digit = i;
      ControllerGlyph button = new ControllerGlyph(
          activity, ControllerGlyph.printed(library, Online.SYMBOLS[i]), color);
      button.setFocusable(false);
      button.setOnClickListener(v -> digit(view, digit));
      LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(CodeView.side(activity), CodeView.side(activity));
      size.leftMargin = size.rightMargin = dp(3);
      pad.addView(button, size);
    }
    LinearLayout.LayoutParams below = new LinearLayout.LayoutParams(-1, -2);
    below.topMargin = dp(16);
    page.addView(pad, below);
    HintBar hints = new HintBar(activity, library, ThemePalette.resolve(activity, library).muted);
    hints.setGravity(Gravity.CENTER);
    holdRing = hints.holdHint("SELECT", activity.getString(R.string.delete_hold_to_go_back));
    hints.setOnClickListener(v -> delete(view)); // for touch screens; they have Android's back, too
    hints.setFocusable(false);
    LinearLayout.LayoutParams last = new LinearLayout.LayoutParams(-1, dp(HintBar.HEIGHT));
    last.topMargin = dp(16);
    page.addView(hints, last);
    screen.onBack(this::showAgain);
    menu.replacePage(activity.getString(R.string.enter_a_code),
        activity.getString(R.string.enter_code_hint), page, new String[0], -1, null);
    menu.setPageKeys(event -> codeKey(view, event));
  }

  /** Every button is part of the code; Select takes the last one back, and held it leads back. */
  private boolean codeKey(CodeView view, KeyEvent event) {
    int key = event.getKeyCode();
    int digit = Online.symbol(key);
    boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
    if (key == KeyEvent.KEYCODE_BUTTON_SELECT) {
      // Held keys repeat; only the first press starts the timer and only letting go stops it.
      if (down && event.getRepeatCount() == 0) {
        holdStarted = SystemClock.uptimeMillis();
        view.removeCallbacks(holding);
        view.post(holding);
      } else if (!down) {
        view.removeCallbacks(holding);
        holdRing.setProgress(0);
        if (SystemClock.uptimeMillis() - holdStarted < 400) delete(view);
      }
      return true;
    }
    if (digit < 0) return false;
    if (down && event.getRepeatCount() == 0) digit(view, digit);
    return true;
  }

  private void delete(CodeView view) {
    if (code.length() == 0) return;
    code.setLength(code.length() - 1);
    Sounds.play(Sounds.Sound.BACK);
    view.show(code.toString());
  }

  private void digit(CodeView view, int digit) {
    if (code.length() >= Online.LENGTH) return;
    code.append(digit);
    Sounds.play(Sounds.Sound.CODE_KEY);
    view.show(code.toString());
    if (code.length() == Online.LENGTH)
      joining = NetJoin.withCode(activity, library, this, code.toString());
  }

  private void cancel() {
    NetJoin before = joining;
    joining = null;
    if (before != null) before.cancel();
  }

  /** The menu closed. */
  void close() {
    closed = true;
    cancel();
  }

  private int dp(float value) {
    return Math.round(value * activity.getResources().getDisplayMetrics().density);
  }
}
