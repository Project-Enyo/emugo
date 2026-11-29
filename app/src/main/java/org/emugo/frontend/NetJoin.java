package org.emugo.frontend;

import android.app.Activity;
import android.app.ActivityOptions;
import android.content.Intent;
import android.content.pm.PackageManager;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;

/**
 * Join a game: lists games hosted nearby over Wi-Fi Direct, connects to the chosen one, waits to
 * be let in, then starts the game with this device's own copy or, without one, the copy the host
 * sends, kept in memory only.
 */
final class NetJoin {
  /** The Join a game screen. */
  interface Screen {
    /** Games found nearby; choose one with join(). */
    void showOffers(List<WifiDirect.Offer> offers);

    /** Joining is under way: a heading and an explanation, with Cancel. */
    void showStatus(String title, String text);

    /** Joining ended without starting a game (cancelled or failed); back to Home. */
    void closed();
  }

  static final int PERMISSION_REQUEST = 42;
  /** The Wi-Fi Direct group of the running guest session, left when it ends. */
  static WifiDirect wifi;

  private final Activity activity;
  private final Library library;
  private final Screen screen;
  private boolean open;
  private List<WifiDirect.Offer> offers = new ArrayList<>();
  private NetSession session;
  private NetGame game;
  private NetGame.Receiver receiver;
  private BackgroundWork.Scope transferWork;
  private boolean metadataSaving, borrowedGameComplete;
  private boolean launched;

  private NetJoin(Activity activity, Library library, Screen screen) {
    this.activity = activity;
    this.library = library;
    this.screen = screen;
  }

  /**
   * Finding hosts needs Wi-Fi scan results, which Android only gives with location access, also
   * on Android 13 and newer where Wi-Fi Direct itself needs only nearby devices.
   */
  private static String[] permissions() {
    return android.os.Build.VERSION.SDK_INT >= 33
        ? new String[] {WifiDirect.permission(), android.Manifest.permission.ACCESS_FINE_LOCATION,
              android.Manifest.permission.ACCESS_COARSE_LOCATION}
        : new String[] {android.Manifest.permission.ACCESS_FINE_LOCATION,
              android.Manifest.permission.ACCESS_COARSE_LOCATION};
  }

  static boolean permitted(Activity activity) {
    return activity.checkSelfPermission(WifiDirect.permission())
        == PackageManager.PERMISSION_GRANTED
        && activity.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
        == PackageManager.PERMISSION_GRANTED;
  }

  static void askPermission(Activity activity) {
    activity.requestPermissions(permissions(), PERMISSION_REQUEST);
  }

  /** Starts looking for games; null when Wi-Fi Direct is unavailable (a notice says so). */
  static NetJoin start(Activity activity, Library library, Screen screen) {
    NetJoin join = new NetJoin(activity, library, screen);
    return join.open() ? join : null;
  }

  private Online online;

  /** Joins an online game by its code; the screen shows how it goes. */
  static NetJoin withCode(Activity activity, Library library, Screen screen, String code) {
    NetJoin join = new NetJoin(activity, library, screen);
    join.open = true;
    join.choosing = true;
    join.status(R.string.looking_for_the_game, activity.getString(R.string.looking_for_the_game_detail));
    String name = CoreActivity.playerName(activity, library);
    join.online = Online.join(code, name, (link, hostName) -> {
      try {
        NetSession connected = NetSession.connect(link, name, hostName);
        activity.runOnUiThread(() -> {
          if (!join.open) {
            connected.close();
            return;
          }
          log("online link to " + hostName);
          join.session = connected;
          connected.start(join.listener);
          join.status(R.string.waiting_to_be_let_in,
              activity.getString(R.string.x_decides_who_joins, hostName));
        });
      } catch (IOException e) {
        link.close();
        activity.runOnUiThread(() -> join.fail(R.string.could_not_connect));
      }
    }, () -> join.fail(R.string.no_game_with_code));
    return join;
  }

  /** Looks again after a failed join, on the same screen. */
  private static void start(Activity activity, Library library, Screen screen, NetJoin join) {
    if (!join.open()) screen.closed();
  }

  static void endWifi() {
    WifiDirect direct = wifi;
    wifi = null;
    if (direct != null) direct.stop();
  }

  private boolean open() {
    endWifi();
    WifiDirect direct = new WifiDirect(activity);
    if (!direct.available()) {
      PocketNotice.show(activity, R.string.wifi_direct_unavailable);
      return false;
    }
    wifi = direct;
    open = true;
    screen.showOffers(offers);
    direct.browse(found -> {
      offers = found;
      if (open && session == null && !choosing) screen.showOffers(offers);
    });
    return true;
  }

  private boolean choosing;

  private void status(int title, String text) {
    if (open) screen.showStatus(activity.getString(title), text);
  }

  /** Joins the chosen game. */
  void join(WifiDirect.Offer offer) {
    if (choosing) return;
    choosing = true;
    choose(offer);
  }

  private static void log(String message) {
    android.util.Log.i("EmuGo-net", "join: " + message);
  }

  private void choose(WifiDirect.Offer offer) {
    log("joining " + offer.network);
    status(R.string.connecting, offer.hostName);
    wifi.join(offer, new WifiDirect.ConnectListener() {
      @Override
      public void onConnected(InetAddress host, int port) {
        log("group joined, host at " + host + ":" + port);
        new Thread(() -> {
          try {
            NetSession connected = NetSession.connect(new InetSocketAddress(host, port),
                CoreActivity.playerName(activity, library), offer.hostName);
            activity.runOnUiThread(() -> {
              if (!open) {
                connected.close();
                return;
              }
              session = connected;
              connected.start(listener);
              status(R.string.waiting_to_be_let_in,
                  activity.getString(R.string.x_decides_who_joins, offer.hostName));
            });
          } catch (IOException e) {
            log("socket failed: " + e);
            activity.runOnUiThread(() -> fail(R.string.could_not_connect));
          }
        }, "EmuGo-join").start();
      }

      @Override
      public void onFailed() {
        log("could not join the group");
        // Back to the list without this host; it may have stopped or restarted.
        Sounds.play(Sounds.Sound.CODE_ERROR);
        PocketNotice.show(activity, R.string.could_not_connect);
        offers.remove(offer);
        choosing = false;
        open = false;
        start(activity, library, screen, NetJoin.this);
      }
    });
  }

  private final NetSession.Listener listener = new NetSession.Listener() {
    @Override
    public void onMessage(int type, byte[] payload) {
      if (type != NetSession.GAME_DATA) log("message " + type);
      switch (type) {
        case NetSession.REFUSE: {
          String reason = NetSession.text(payload);
          fail(reason.equals("version") ? R.string.different_version
              : reason.equals("busy")   ? R.string.host_busy
                                        : R.string.join_refused);
          break;
        }
        case NetSession.SETUP:
          try (BackgroundWork.Scope ignored = BackgroundWork.begin()) {
            NetGame.forgetBorrowed();
            NetGame.setup = NetGame.decodeSetup(activity, payload);
            log("setup: " + NetGame.setup.options.size() + " options, "
                + NetGame.setup.bios.keySet());
          } catch (IOException e) {
            fail(R.string.could_not_connect);
          }
          break;
        case NetSession.GAME:
          try {
            game = NetGame.decode(payload);
          } catch (IOException e) {
            fail(R.string.could_not_connect);
            return;
          }
          status(R.string.getting_ready, game.title);
          new Thread(() -> {
            java.io.File core = game.guestCore(activity);
            activity.runOnUiThread(() -> {
              if (core != null) {
                corePath = core.getAbsolutePath();
                findGame();
              } else {
                log("fetching the host's core build " + game.coreMd5);
                transferWork = BackgroundWork.begin();
                session.send(NetSession.SEND_CORE, new byte[0]);
              }
            });
          }, "EmuGo-find").start();
          break;
        case NetSession.CORE: {
          java.io.File file = NetGame.sessionCore(activity, game.core, game.coreMd5);
          new Thread(() -> {
            boolean ok;
            try {
              file.getParentFile().mkdirs();
              java.io.File part = new java.io.File(file.getPath() + ".part");
              try (java.io.FileOutputStream out = new java.io.FileOutputStream(part)) {
                out.write(payload);
              }
              ok = game.coreMd5.equals(NetGame.md5(new java.io.FileInputStream(part)))
                  && part.renameTo(file);
            } catch (IOException e) {
              ok = false;
            }
            boolean saved = ok;
            activity.runOnUiThread(() -> {
              finishTransfer();
              if (!saved) {
                fail(R.string.could_not_connect);
                return;
              }
              file.setReadable(true, false);
              file.setWritable(false, false);
              corePath = file.getAbsolutePath();
              findGame();
            });
          }, "EmuGo-core").start();
          break;
        }
        case NetSession.GAME_DATA:
          if (receiver == null) return;
          try {
            receiver.write(payload);
            // Confirmed to the host, which shows the same percentage and sends more.
            java.io.ByteArrayOutputStream ack = new java.io.ByteArrayOutputStream(8);
            new java.io.DataOutputStream(ack).writeLong(receiver.received);
            session.send(NetSession.GAME_ACK, ack.toByteArray());
            int percent = (int) (Math.min(receiver.received, game.size) * 100
                / Math.max(1, game.size));
            if (percent != shownPercent) {
              shownPercent = percent;
              status(R.string.receiving_game, activity.getString(R.string.percent_x, percent));
            }
          } catch (IOException e) {
            fail(R.string.could_not_connect);
          }
          break;
        case NetSession.METADATA:
          if (game == null || receiver == null) break;
          metadataSaving = true;
          NetGame lentGame = game;
          new Thread(() -> {
            try (BackgroundWork.Scope ignored = BackgroundWork.begin()) {
              NetMetadata.save(library, lentGame, payload);
            } catch (Exception e) {
              log("metadata copy skipped: " + e.getMessage());
            }
            activity.runOnUiThread(() -> {
              metadataSaving = false;
              if (borrowedGameComplete) finishBorrowedGame();
            });
          }, "EmuGo-metadata").start();
          break;
        case NetSession.GAME_END:
          if (receiver == null) return;
          borrowedGameComplete = true;
          if (!metadataSaving) finishBorrowedGame();
          break;
        default:
          break;
      }
    }

    @Override
    public void onClosed(String reason) {
      log("session closed: " + reason);
      finishTransfer();
      if (!launched) fail(R.string.connection_lost_short);
    }
  };

  private String corePath;
  private int shownPercent = -1;

  /** This device's own copy of the game, or the host's sent into memory. */
  private void findGame() {
    new Thread(() -> {
      Library.Game own = game.findOwn(activity, library);
      activity.runOnUiThread(() -> {
        if (own != null) launch(own.uri.toString());
        else if (game.canSend) receive();
        else fail(activity.getString(R.string.you_need_x, game.title));
      });
    }, "EmuGo-find").start();
  }

  /** The host sends its copy; it goes straight into memory. */
  private void receive() {
    try {
      receiver = new NetGame.Receiver(NetGame.memoryFile(activity, "emugo-borrowed"));
    } catch (IOException e) {
      fail(R.string.could_not_connect);
      return;
    }
    shownPercent = 0;
    status(R.string.receiving_game, activity.getString(R.string.percent_x, 0));
    borrowedGameComplete = false;
    metadataSaving = false;
    transferWork = BackgroundWork.begin();
    session.send(NetSession.SEND_GAME, new byte[0]);
  }

  private void finishBorrowedGame() {
    if (!open || receiver == null || !borrowedGameComplete) return;
    NetGame.borrowed = receiver.file;
    NetGame.borrowedName = game.extension.isEmpty() ? "game.rom" : game.extension;
    receiver = null;
    finishTransfer();
    launch("netplay:borrowed");
  }

  private void finishTransfer() {
    if (transferWork != null) transferWork.close();
    transferWork = null;
  }

  private void launch(String uri) {
    finishTransfer();
    launched = true;
    NetSession.current = session;
    Library.SystemInfo info = Library.system(game.system);
    Intent intent = new Intent(activity, CoreActivity.class)
                        .putExtra("uri", uri)
                        .putExtra("core", game.core)
                        .putExtra("system", game.system)
                        .putExtra("systemName", info == null ? game.system : info.name)
                        .putExtra("title", game.title)
                        .putExtra("fileTitle", game.fileTitle)
                        .putExtra("saveStem", game.saveStem)
                        .putExtra("corePath", corePath)
                        .putExtra("netLink", game.link)
                        .putExtra("netOwnGame", !uri.equals("netplay:borrowed"))
                        .putExtra("netGuest", true);
    Sounds.play(Sounds.Sound.LAUNCH);
    open = false;
    screen.closed(); // the launcher is back on Home when the game ends
    activity.startActivity(intent, ActivityOptions.makeCustomAnimation(activity, 0, 0).toBundle());
  }

  private void fail(int message) {
    fail(activity.getString(message));
  }

  private void fail(String message) {
    // The stack shows which step gave up, for logcat after a failed join.
    android.util.Log.w("EmuGo-net", "join failed: " + message, new Throwable("join failure"));
    Sounds.play(Sounds.Sound.CODE_ERROR);
    PocketNotice.show(activity, message);
    cancel();
  }

  /** Leaves the screen: stops looking, or abandons a join in progress. */
  void cancel() {
    finishTransfer();
    if (launched || !open) return;
    log("cancelled");
    open = false;
    NetSession open = session;
    session = null;
    if (open != null) open.leave();
    if (receiver != null) {
      try {
        receiver.file.close();
      } catch (IOException ignored) {
      }
      receiver = null;
    }
    NetGame.forgetBorrowed();
    if (online != null) online.stop();
    endWifi();
    screen.closed();
  }
}
