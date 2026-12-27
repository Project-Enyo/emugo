package org.emugo.frontend;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;

/**
 * Play together in a port's game menu: hosts the running game nearby or with a code, asks about
 * each player who wants to join, and hands the session to {@link PortLink} once the guest's game
 * starts. The built-in emulators have their own in CoreActivity, with states and inputs to share.
 */
final class PortHosting implements NetSession.Listener {
  static final int PERMISSION_REQUEST = 43;

  interface Screen {
    /** Back does this from now on. */
    void onBack(Runnable action);

    /** The page Play together was opened from. */
    void showMenu();

    /** The other player is in: on with the game. */
    void resume();

    /** Leaves the game for Home's join screen. */
    void joinFriend();
  }

  private final Activity activity;
  private final Library library;
  private final Ports.Port port;
  private final PocketDialog.Builder menu;
  private final Screen screen;
  private final Handler main = new Handler(Looper.getMainLooper());
  private WifiDirect wifi;
  private ServerSocket server;
  private Online online;
  private String code;
  private NetSession session;
  private boolean closed;
  private final Runnable codeExpired = this::hostOnline; // a new code every ten minutes

  PortHosting(Activity activity, Library library, Ports.Port port, PocketDialog.Builder menu,
      Screen screen) {
    this.activity = activity;
    this.library = library;
    this.port = port;
    this.menu = menu;
    this.screen = screen;
  }

  private String[] labels(int... values) {
    String[] out = new String[values.length];
    for (int i = 0; i < out.length; i++) out[i] = activity.getString(values[i]);
    return out;
  }

  void show() {
    screen.onBack(screen::showMenu);
    menu.replacePage(activity.getString(R.string.play_together),
        activity.getString(R.string.port_play_together_detail, port.title),
        labels(R.string.nearby_wifi_direct, R.string.online_with_a_code, R.string.join_a_friend), -1,
        (d, w) -> {
          if (w == 0) hostNearby();
          else if (w == 1) hostOnline();
          else screen.joinFriend();
        });
  }

  // ---- Nearby ----
  private void hostNearby() {
    if (activity.checkSelfPermission(WifiDirect.permission()) != PackageManager.PERMISSION_GRANTED) {
      activity.requestPermissions(new String[] {WifiDirect.permission()}, PERMISSION_REQUEST);
      return;
    }
    wifi = new WifiDirect(activity);
    if (!wifi.available()) {
      wifi = null;
      PocketNotice.show(activity, R.string.wifi_direct_unavailable);
      return;
    }
    preparing();
    try {
      server = new ServerSocket();
      server.setReuseAddress(true);
      server.bind(new InetSocketAddress(WifiDirect.PORT));
    } catch (IOException e) {
      nearbyFailed();
      return;
    }
    wifi.host(CoreActivity.playerName(activity, library), port.title, Library.PORTS.name,
        server.getLocalPort(), ok -> {
          if (server == null) return; // cancelled meanwhile
          if (!ok) {
            nearbyFailed();
            return;
          }
          waitNearby();
          acceptNext();
        });
  }

  void permissionAnswered(boolean granted) {
    if (granted) hostNearby();
    else PocketNotice.show(activity, R.string.nearby_permission_needed);
  }

  private void nearbyFailed() {
    stop();
    PocketNotice.show(activity, R.string.wifi_direct_unavailable);
  }

  private void waitNearby() {
    screen.onBack(this::stop);
    menu.replacePage(activity.getString(R.string.waiting_for_player),
        activity.getString(R.string.waiting_for_player_detail), labels(R.string.stop_waiting), -1,
        (d, w) -> stop());
  }

  private void acceptNext() {
    ServerSocket socket = server;
    if (socket == null) return;
    new Thread(() -> {
      try {
        NetSession next = NetSession.accept(socket.accept());
        main.post(() -> ask(next));
      } catch (IOException e) {
        // Closed by stop(), or a stranger: wait for the next one while still hosting.
        if (!socket.isClosed()) main.post(this::acceptNext);
      }
    }, "EmuGo-accept").start();
  }

  // ---- Online with a code ----
  private void hostOnline() {
    closeDoors();
    preparing();
    String next = Online.newCode();
    code = next;
    online = Online.host(next, CoreActivity.playerName(activity, library), () -> {
      if (next.equals(code)) showCode();
    }, (link, guest) -> {
      try {
        NetSession joined = NetSession.accept(link);
        main.post(() -> ask(joined));
      } catch (IOException e) {
        link.close();
      }
    });
    main.postDelayed(codeExpired, Online.VALID_MS);
  }

  private void showCode() {
    screen.onBack(this::stop);
    CodeView view = new CodeView(activity, library, ThemePalette.resolve(activity, library).foreground);
    view.show(code);
    menu.replacePage(activity.getString(R.string.your_code),
        activity.getString(R.string.your_code_detail), view, labels(R.string.stop_waiting), -1,
        (d, w) -> stop());
  }

  // ---- Somebody wants to join ----
  private void preparing() {
    screen.onBack(this::stop);
    menu.replacePage(activity.getString(R.string.getting_ready), null, labels(R.string.cancel), -1,
        (d, w) -> stop());
  }

  private void ask(NetSession guest) {
    if (closed || session != null || server == null && online == null) {
      guest.send(NetSession.REFUSE, NetSession.text("busy"));
      guest.closeAfterSending();
      return;
    }
    session = guest;
    guest.start(this); // answers the guest, which gives up after eight silent seconds
    main.removeCallbacks(codeExpired);
    Sounds.play(Sounds.Sound.PLAYER_JOINED);
    screen.onBack(() -> refuse(guest));
    menu.replacePage(activity.getString(R.string.x_wants_to_join, guest.peerName), null,
        labels(R.string.let_them_join, R.string.refuse), -1, (d, w) -> {
          if (w == 0) admit(guest);
          else refuse(guest);
        });
  }

  private void refuse(NetSession guest) {
    guest.send(NetSession.REFUSE, NetSession.text("refused"));
    guest.closeAfterSending();
    session = null;
    waitAgain();
  }

  /** The announcement or the code is still good for someone else. */
  private void waitAgain() {
    if (online != null) {
      main.postDelayed(codeExpired, Online.VALID_MS);
      showCode();
    } else {
      waitNearby();
      acceptNext();
    }
  }

  private void admit(NetSession guest) {
    NetGame game = new NetGame();
    game.system = Library.PORTS.folder;
    game.title = game.fileTitle = game.saveStem = port.title;
    game.md5 = game.extension = "";
    guest.send(NetSession.GAME, game.encode());
    Runnable cancel = () -> {
      guest.leave();
      session = null;
      stop();
    };
    screen.onBack(cancel);
    menu.replacePage(activity.getString(R.string.getting_ready),
        activity.getString(R.string.x_is_getting_ready, guest.peerName), labels(R.string.cancel), -1,
        (d, w) -> cancel.run());
  }

  @Override
  public void onMessage(int type, byte[] payload) {
    NetSession guest = session;
    if (closed || guest == null) return;
    if (type == NetSession.SEND_CORE || type == NetSession.SEND_GAME) {
      // An EmuGo! from before ports could be played together.
      guest.send(NetSession.REFUSE, NetSession.text("version"));
      guest.closeAfterSending();
      session = null;
      waitAgain();
    } else if (type == NetSession.READY) {
      WifiDirect group = online == null ? wifi : null;
      if (group != null) group.sessionStarted();
      try {
        PortLink link = PortLink.start(activity, guest, port.udpPort, group);
        if (group != null) wifi = null; // the link's from now on
        session = null;
        PortHostActivity host = PortHostActivity.latest;
        if (host != null) host.link = link;
        closeDoors();
        screen.resume();
      } catch (IOException e) {
        guest.leave();
        session = null;
        stop();
        PocketNotice.show(activity, R.string.could_not_start_session);
      }
    }
  }

  @Override
  public void onClosed(String reason) {
    if (closed || session == null) return;
    session = null;
    Sounds.play(Sounds.Sound.DISCONNECTED);
    PocketNotice.show(activity, R.string.connection_lost_short);
    waitAgain();
  }

  private void closeDoors() {
    main.removeCallbacks(codeExpired);
    code = null;
    if (online != null) online.stop();
    online = null;
    if (server != null)
      try {
        server.close();
      } catch (IOException ignored) {
      }
    server = null;
  }

  /** Back to where Play together was chosen; nobody can join any more. */
  private void stop() {
    end();
    if (!closed) show();
  }

  private void end() {
    closeDoors();
    if (session != null) session.leave();
    session = null;
    if (wifi != null) wifi.stop();
    wifi = null;
  }

  /** The menu closed. */
  void close() {
    closed = true;
    end();
  }
}
