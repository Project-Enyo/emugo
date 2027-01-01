package org.emugo.frontend;

import android.app.Activity;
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

    /** A choice to make before the game starts; chosen gets the index of the picked label. */
    void showChoice(String title, String text, List<String> labels,
        java.util.function.IntConsumer chosen);

    /** Whether this game can be joined from here. */
    default boolean wants(NetGame game) {
      return true;
    }

    /** The session belongs to a game that is already running here. False starts the game. */
    default boolean takes(Library.Game port, NetSession session) {
      return false;
    }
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

  /**
   * What to say while no host is there: without Android's location setting, scans find nothing,
   * and only some devices are found in other ways.
   */
  static int nobodyYet(android.content.Context context) {
    if (!WifiDirect.on(context)) return R.string.wifi_is_off;
    return context.getSystemService(android.location.LocationManager.class).isLocationEnabled()
        ? R.string.looking_for_players : R.string.location_is_off;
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
    if (!WifiDirect.on(activity)) {
      open = true;
      screen.showOffers(offers);
      WifiDirect.whenOn(activity, () -> {
        if (open && session == null && !choosing) open();
      });
      return true;
    }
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
        InetSocketAddress address = new InetSocketAddress(host, port);
        connect(address, offer);
        // Only for as long as Android may still be setting up the network.
        long until = android.os.SystemClock.uptimeMillis() + 5000;
        reconnect = () -> {
          if (android.os.SystemClock.uptimeMillis() > until) return false;
          connect(address, offer);
          return true;
        };
      }

      @Override
      public void onFailed() {
        // A join already given up or already playing has nothing to fall back to.
        if (launched || !open) return;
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

  /**
   * Connects again after the first connection broke, or returns false; null when that is over.
   * Android can cut a connection that is made in the moment the group's network comes up.
   */
  private java.util.function.BooleanSupplier reconnect;

  private void connect(InetSocketAddress address, WifiDirect.Offer offer) {
    new Thread(() -> {
      try {
        NetSession connected = NetSession.connect(
            address, CoreActivity.playerName(activity, library), offer.hostName);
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

  private final NetSession.Listener listener = new NetSession.Listener() {
    @Override
    public void onMessage(int type, byte[] payload) {
      if (type != NetSession.GAME_DATA) log("message " + type);
      reconnect = null;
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
          if (!screen.wants(game)) {
            fail(activity.getString(R.string.friend_plays_x, game.title));
            return;
          }
          if (Library.PORTS.folder.equals(game.system)) {
            launchPort();
            break;
          }
          status(R.string.getting_ready, game.title);
          new Thread(() -> {
            java.io.File core = game.guestCore(activity);
            activity.runOnUiThread(() -> {
              if (core != null) {
                corePath = core.getAbsolutePath();
                chooseCartridge();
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
              chooseCartridge();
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
      java.util.function.BooleanSupplier again = reconnect;
      reconnect = null; // once
      if (!launched && open && "lost".equals(reason) && again != null && again.getAsBoolean()) {
        session = null;
        log("connecting once more");
        return;
      }
      if (!launched) fail(R.string.connection_lost_short);
    }
  };

  private String corePath;

  // ---- Two linked GBAs: the guest's own cartridge and save ----
  /** This device's cartridge for GBA 2 when it differs from the host's game, else null. */
  private Library.Game cartridge;
  /** The save that goes into GBA 2 and is written back here afterwards, or null for none. */
  private String ownSaveStem;

  /**
   * In a two-GBA session the guest picks the cartridge in its own GBA: the host's game, its own
   * copy of it, or another of its GBA games (Pokemon Sapphire against Ruby). Its save comes along,
   * so trades and progress stick. Skipped when the host chose a GBA without a cartridge.
   */
  /**
   * A running GBA game whose player chose Join a friend: its state continues as this device's
   * system in the friend's session. Set by the game, used by the next join.
   */
  static String carriedGameUri;
  static java.io.File carriedState;

  private static void forgetCarried() {
    if (carriedState != null) carriedState.delete();
    carriedState = null;
    carriedGameUri = null;
  }

  /** This device's own game in a two-GBA session, which it plays on alone afterwards. */
  private Library.Game ownGame;

  private void chooseCartridge() {
    NetGame.Setup setup = NetGame.setup;
    boolean singlePak = setup != null
        && "none".equals(setup.options.get("emugo_dualgba_rom2"));
    if (!NetGame.DUAL_GBA_CORE.equals(game.core) || singlePak) {
      findGame();
      return;
    }
    new Thread(() -> {
      Library.Game same = game.findOwn(activity, library);
      Library.SystemInfo gba = Library.system("gba");
      List<Library.Game> own = gba == null ? new ArrayList<>() : library.games(gba);
      activity.runOnUiThread(() -> {
        if (!open) return;
        List<Library.Game> picks = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        // First the host's game: this device's own copy when it has one, with its save.
        picks.add(same);
        labels.add(same != null ? same.title
                                : activity.getString(R.string.cartridge_hosts_game, game.title));
        for (Library.Game candidate : own) {
          if (same != null && candidate.uri.equals(same.uri)) continue;
          picks.add(candidate);
          labels.add(candidate.title);
        }
        // The game this player came from is the first choice: it continues where it was.
        for (int i = 1; i < picks.size(); i++) {
          Library.Game candidate = picks.get(i);
          if (candidate != null && candidate.uri.toString().equals(carriedGameUri)) {
            picks.add(0, picks.remove(i));
            labels.add(0, labels.remove(i));
            break;
          }
        }
        // Nothing to ask when the cartridge is known: the game this player came from (Join a
        // friend), this device's own copy of the host's game, or the host's game as the only one.
        Library.Game known = null;
        for (Library.Game candidate : picks)
          if (candidate != null && candidate.uri.toString().equals(carriedGameUri))
            known = candidate;
        if (known == null && same != null) known = same;
        if (known != null || picks.size() == 1) {
          sendCartridge(known != null ? known : picks.get(0), same);
          return;
        }
        screen.showChoice(activity.getString(R.string.cartridge_choice_title),
            activity.getString(R.string.cartridge_choice_detail), labels,
            index -> sendCartridge(picks.get(index), same));
      });
    }, "EmuGo-cartridges").start();
  }

  /** Sends the chosen cartridge (when it is another game) and its save, then fetches the host's. */
  private void sendCartridge(Library.Game pick, Library.Game sameCopy) {
    status(R.string.sending_your_game, pick == null ? game.title : pick.title);
    new Thread(() -> {
      try (BackgroundWork.Scope ignored = BackgroundWork.begin()) {
        boolean sameGame = pick == null || pick == sameCopy
            || game.md5.equals(NetGame.md5(activity, pick.uri));
        byte[] save = pick == null ? new byte[0] : readOwnSave(pick.saveStem);
        java.io.File carried = carriedState;
        boolean carry = pick != null && carried != null && carried.length() > 0
            && pick.uri.toString().equals(carriedGameUri);
        String md5 = game.md5;
        if (!sameGame) {
          md5 = NetGame.md5(activity, pick.uri);
          try (java.io.InputStream in = activity.getContentResolver().openInputStream(pick.uri)) {
            if (in == null) throw new IOException("cannot read " + pick.title);
            byte[] buffer = new byte[1 << 20];
            int n;
            long total = 0;
            while ((n = in.read(buffer)) > 0) {
              total += n;
              if (total > 64L << 20) throw new IOException("not a GBA game: " + pick.title);
              session.send(NetSession.GUEST_ROM, java.util.Arrays.copyOf(buffer, n));
            }
          }
        }
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        java.io.DataOutputStream out = new java.io.DataOutputStream(bytes);
        out.writeBoolean(!sameGame);
        out.writeUTF(md5);
        out.writeInt(save.length);
        out.write(save);
        if (carry) {
          try (java.io.InputStream in = new java.io.FileInputStream(carried)) {
            session.send(NetSession.GUEST_STATE, NetSession.readAll(in));
          }
        }
        session.send(NetSession.GUEST_CART, bytes.toByteArray());
        log("cartridge: " + (pick == null ? "the host's" : pick.title) + ", save "
            + save.length + " bytes" + (sameGame ? "" : ", game sent"));
        Library.Game chosen = sameGame ? null : pick;
        String stem = pick == null ? null : pick.saveStem;
        activity.runOnUiThread(() -> {
          cartridge = chosen;
          ownSaveStem = stem;
          ownGame = pick;
          status(R.string.getting_ready, game.title);
          findGame();
        });
      } catch (IOException e) {
        log("cartridge failed: " + e.getMessage());
        activity.runOnUiThread(() -> fail(R.string.could_not_connect));
      }
    }, "EmuGo-cartridge").start();
  }

  /** This device's battery save for a game, as EmuGo! keeps it (ROMs/emugo/saves), or none. */
  private byte[] readOwnSave(String stem) {
    if (stem == null) return new byte[0];
    try {
      android.net.Uri dir = library.findChild(library.ensureEmugo(), "saves");
      android.net.Uri file = library.findChild(dir, stem + ".srm");
      if (file == null) file = library.findChild(dir, stem + ".sav");
      if (file == null) return new byte[0];
      try (java.io.InputStream in = activity.getContentResolver().openInputStream(file)) {
        byte[] data = in == null ? new byte[0] : NetSession.readAll(in);
        return data.length <= 1 << 20 ? data : new byte[0];
      }
    } catch (Exception e) {
      return new byte[0];
    }
  }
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

  /** A port runs from this player's own files; EmuGo! only connects the two games. */
  private void launchPort() {
    Library.Game port = null;
    for (Library.Game known : Ports.games())
      if (known.title.equals(game.title) && Ports.of(known).udpPort != 0) port = known;
    if (port == null) {
      fail(R.string.different_version);
      return;
    }
    launched = true;
    open = false;
    if (screen.takes(port, session)) return;
    screen.closed();
    Ports.launch(activity, library, port, session);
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
    if (cartridge != null) intent.putExtra("dualRom2Uri", cartridge.uri.toString());
    if (ownSaveStem != null) intent.putExtra("dualOwnSaveStem", ownSaveStem);
    if (ownGame != null) {
      // Afterwards this player plays on alone with its own game, from where the session left it.
      intent.putExtra("soloUri", ownGame.uri.toString())
          .putExtra("soloTitle", ownGame.title)
          .putExtra("soloFileTitle", ownGame.fileTitle)
          .putExtra("soloSaveStem", ownGame.saveStem);
    }
    forgetCarried();
    Sounds.play(Sounds.Sound.LAUNCH);
    open = false;
    screen.closed(); // the launcher is back on Home when the game ends
    intent.addFlags(GameTask.FLAGS);
    GameTask.endRunning(activity);
    activity.startActivity(intent, LaunchDisplay.plain(activity).toBundle());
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
    WifiDirect.stopWaiting(activity);
    endWifi();
    screen.closed();
  }
}
