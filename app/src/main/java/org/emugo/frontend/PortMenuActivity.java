package org.emugo.frontend;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.view.WindowManager;
import java.util.ArrayList;
import java.util.List;

/**
 * The game menu for ports: the same one the built-in emulators have, opened by the add-on. It runs
 * here in EmuGo!, so the add-on needs none of its code; the choice goes back as the result.
 */
public class PortMenuActivity extends Activity {
  static final String EXTRA_TITLE = "org.emugo.port.TITLE";
  static final String EXTRA_PLAYED = "org.emugo.port.PLAYED";
  static final String EXTRA_ACTION = "org.emugo.port.ACTION";
  static final String EXTRA_PLAYER = "org.emugo.port.PLAYER";
  static final String EXTRA_PLAY_TOGETHER = "org.emugo.port.PLAY_TOGETHER";
  /** What the player is about to be in the game: PortLink.HOST, GUEST, or ALONE if that is open. */
  static final String EXTRA_ROLE = "org.emugo.port.ROLE";
  private static final String RESUME = "resume", SCREENSHOT = "screenshot", QUIT = "quit";

  // Looked up when the game starts, so the menu has its logo on the first frame.
  private static TheGamesDb scraper;
  private static IiDb iidb;
  private static Library.Game artworkGame;
  private static PortMenuActivity shown;

  private Library library;
  private Library.Game game;
  private PocketDialog.Builder menu;
  private Dialog dialog;
  private Runnable back;
  private PortHosting hosting;
  private PortJoining joining;

  static void prepareArtwork(Context context, Library.Game game) {
    if (artworkGame != null && artworkGame.saveStem.equals(game.saveStem)) return;
    artworkGame = game;
    if (scraper == null) {
      Library library = new Library(context.getApplicationContext());
      scraper = new TheGamesDb(library);
      iidb = new IiDb(library);
      scraper.setListener(new TheGamesDb.Listener() {
        @Override public void onGame(Library.Game changed, TheGamesDb.Info info) { artworkChanged(); }
        @Override public void onProgress(int done, int total, String error) {}
      });
      iidb.setListener(new IiDb.Listener() {
        @Override public void onGame(Library.Game changed, IiDb.Info info) { artworkChanged(); }
        @Override public void onError(String error) {}
      });
    }
    scraper.load(game);
    iidb.load(game);
  }

  private static void artworkChanged() {
    if (shown != null) shown.updateArtwork();
  }

  static void addPlayTime(Context context, String title, Intent data) {
    long millis = data == null ? 0 : data.getLongExtra(EXTRA_PLAYED, 0);
    if (millis <= 0 || title == null) return;
    Library library = new Library(context.getApplicationContext());
    for (Library.Game game : Ports.games())
      if (game.title.equals(title))
        new Thread(() -> PlayHistory.addTime(library, Library.favouriteKey(game), millis),
            "EmuGo-play-time").start();
  }

  @Override
  protected void attachBaseContext(Context base) {
    super.attachBaseContext(L10n.wrap(base));
  }

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    // Only a port, signed like EmuGo!, may open this.
    String caller = getCallingPackage();
    String title = getIntent().getStringExtra(EXTRA_TITLE);
    for (Library.Game port : Ports.games())
      if (port.title.equals(title)) game = port;
    if (caller == null || game == null
        || getPackageManager().checkSignatures(getPackageName(), caller)
            != PackageManager.SIGNATURE_MATCH) {
      finish();
      return;
    }
    library = new Library(this);
    if (state == null) addPlayTime(this, title, getIntent());
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    getWindow().getDecorView().setBackgroundColor(ThemePalette.resolve(this, library).background);
    Brightness.apply(this, getWindow());
    shown = this;
    prepareArtwork(this, game);
    menu = new PocketDialog.Builder(this)
               .nearTop()
               .keepOpenOnItemClick()
               .setOnCancelListener(d -> done(RESUME));
    Ports.Port port = Ports.of(game);
    if (port.udpPort != 0) hosting = new PortHosting(this, library, port, menu, hostingScreen);
    keepGame(port);
    role = getIntent().getIntExtra(EXTRA_ROLE, PortLink.ALONE);
    if (hosting != null) hosting.only = role == PortLink.HOST;
    // Add-ons from before roles may not notice a friend in the middle of the game.
    if (hosting != null && port.joinsInGame && getIntent().hasExtra(EXTRA_ROLE))
      joining = new PortJoining(this, library, port, menu, hostingScreen);
    fromGame = hosting != null && PortLink.current == null
        && getIntent().getBooleanExtra(EXTRA_PLAY_TOGETHER, false);
    if (fromGame) playTogether(() -> done(RESUME));
    else showMenu();
    menu.setOnBack(() -> back.run());
    dialog = menu.show();
  }

  @Override
  protected void onDestroy() {
    if (shown == this) shown = null;
    if (hosting != null) hosting.close();
    if (joining != null) joining.close();
    if (dialog != null) dialog.dismiss();
    if (gameKept != null) unbindService(gameKept);
    gameKept = null;
    super.onDestroy();
  }

  private android.content.ServiceConnection gameKept;

  /** Behind this menu Android takes the game for one that nobody needs, and may end it. */
  private void keepGame(Ports.Port port) {
    android.content.ServiceConnection connection = new android.content.ServiceConnection() {
      @Override public void onServiceConnected(android.content.ComponentName name, android.os.IBinder binder) {}
      @Override public void onServiceDisconnected(android.content.ComponentName name) {
        if (gameKept != this) return;
        gameKept = null; // it ended, and is not to be started again
        unbindService(this);
      }
    };
    try {
      // Add-ons from before do not have it.
      if (bindService(new Intent().setClassName(port.pkg, "org.emugo.port.PlayingTogetherService"),
              connection, Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT))
        gameKept = connection;
      else unbindService(connection);
    } catch (SecurityException | IllegalArgumentException e) {
      android.util.Log.w("EmuGo-port", "Game not kept: " + e.getMessage());
    }
  }

  private int role;

  /** The page that fits what the player is about to do in the game. */
  private void playTogether(Runnable back) {
    if (role == PortLink.GUEST && joining != null && PortLink.current == null) joining.show(back);
    else hosting.show();
  }

  /** The game itself has asked for Play together: back leads to it, not to the menu. */
  private boolean fromGame;

  private final PortHosting.Screen hostingScreen = new PortHosting.Screen() {
    @Override
    public void onBack(Runnable action) {
      back = action;
    }

    @Override
    public void showMenu() {
      if (fromGame) done(RESUME);
      else PortMenuActivity.this.showMenu();
    }

    @Override
    public void resume() {
      done(RESUME);
    }

    @Override
    public void joinFriend() {
      if (joining != null) {
        joining.show(hosting::show);
        return;
      }
      if (PortHostActivity.latest != null) PortHostActivity.latest.joinNext = true;
      done(QUIT);
    }
  };

  @Override
  public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
    super.onRequestPermissionsResult(code, permissions, results);
    if (code == PortHosting.PERMISSION_REQUEST && hosting != null)
      hosting.permissionAnswered(
          results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED);
    if (code == NetJoin.PERMISSION_REQUEST && joining != null) joining.permissionAnswered();
  }

  private void showMenu() {
    back = () -> done(RESUME);
    List<Integer> items = new ArrayList<>();
    items.add(R.string.resume_game);
    items.add(R.string.take_screenshot);
    PortLink link = PortLink.current;
    boolean more = link != null && hosting != null && PortLink.hasRoom(Ports.of(game));
    if (more) items.add(R.string.let_someone_else_join);
    if (link != null) items.add(R.string.leave_session);
    else if (hosting != null) items.add(R.string.play_together);
    if (SecondScreenApps.available(this)) items.add(R.string.second_screen_apps);
    items.add(R.string.borders);
    items.add(R.string.return_to_library);
    String[] labels = new String[items.size()];
    for (int i = 0; i < labels.length; i++) labels[i] = getString(items.get(i));
    menu.replacePage(game.title, labels, -1, (d, w) -> {
      int item = items.get(w);
      if (item == R.string.take_screenshot) {
        Sounds.play(Sounds.Sound.SHUTTER);
        done(SCREENSHOT);
      } else if (item == R.string.play_together || item == R.string.let_someone_else_join) {
        playTogether(this::showMenu);
      } else if (item == R.string.leave_session) {
        PortLink.leaveAll();
        showMenu();
      } else if (item == R.string.second_screen_apps) {
        back = this::showMenu;
        SecondScreenApps.show(this, menu, () -> done(RESUME));
      } else if (item == R.string.borders) {
        showBorders();
      } else {
        done(item == R.string.return_to_library ? QUIT : RESUME);
      }
    });
    PortArtwork.retry(); // the game may have made its pictures just now
    updateArtwork();
  }

  private void showBorders() {
    back = this::showMenu;
    // Slot has no bezels for ports, so there is no Console style here.
    String[] styles = {Borders.NSO, Borders.NONE};
    menu.replacePage(getString(R.string.borders),
        new String[] {getString(R.string.border_nso), getString(R.string.off)},
        Borders.NSO.equals(Borders.style(library)) ? 0 : 1, (d, w) -> {
          library.put("borders", styles[w]);
          showMenu();
        });
  }

  private void updateArtwork() {
    if (menu == null || scraper == null || back == null) return;
    TheGamesDb.Info ss = scraper.remembered(game);
    IiDb.Info ii = iidb.remembered(game);
    String source = library.get("artworkSource", "Automatic");
    Uri logo = MainActivity.artwork(source, ss == null ? null : ss.logo, ii == null ? null : ii.logo);
    String mode = library.get("gameBanners", "Both");
    Uri backdrop = mode.equals("Both") || mode.equals("Pause")
        ? MainActivity.artwork(source, ss == null ? null : ss.banner, ii == null ? null : ii.banner)
        : null;
    TheGamesDb.Info own = PortArtwork.apply(this, library, game, null, this::updateArtwork);
    if (own != null && own.logo != null) logo = own.logo;
    if (own != null && own.banner != null && (mode.equals("Both") || mode.equals("Pause")))
      backdrop = own.banner;
    menu.setArtwork(logo, backdrop);
  }

  private void done(String action) {
    if (isFinishing()) return;
    Intent result = new Intent().putExtra(EXTRA_ACTION, action)
                        .putExtra(EXTRA_PLAYER, PortLink.player());
    Ports.addLook(this, library, result);
    // An icon that came too late for the start is in place by now.
    result.putExtra("org.emugo.port.AVATAR", PlayerAvatar.stored(this, library));
    setResult(RESULT_OK, result);
    finish();
    overridePendingTransition(0, 0);
  }
}
