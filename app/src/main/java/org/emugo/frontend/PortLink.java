package org.emugo.frontend;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Playing a port together: carries the UDP packets of the two games through a {@link NetSession}.
 * Each game believes the other one runs on its own device. The host's game listens on 127.0.0.1 at
 * the port's number; on the guest's device this class listens there instead, and the packets come
 * out next to the host's game. Lasts until a player leaves or the game ends.
 *
 * <p>A host has one for each guest. Each sends from a port of its own, which is how the host's game
 * tells them apart.
 */
final class PortLink implements NetSession.Listener {
  static final int ALONE = 0, HOST = 1, GUEST = 2;
  /** Packets waiting to be sent. Beyond that they are dropped, as a slow network would do. */
  private static final int BACKLOG = 256;
  // Not getLoopbackAddress(): on Android that is ::1, where the games neither listen nor send.
  private static final InetAddress HERE = new InetSocketAddress("127.0.0.1", 0).getAddress();
  private static final List<PortLink> all = new CopyOnWriteArrayList<>();
  /** The running one, for a host the first; or null. */
  static volatile PortLink current;

  /** To the game, see holdGame(). Only on the main thread. */
  private static ServiceConnection held;

  final NetSession session;
  private final Context context;
  private final DatagramSocket socket;
  private final Handler main = new Handler(Looper.getMainLooper());
  /** Where this device's game is. A guest's game shows it with its first packet. */
  private volatile InetSocketAddress game;
  /** The host's Wi-Fi Direct group; a guest's is NetJoin's. */
  private WifiDirect wifi;
  private WifiManager.WifiLock lowLatency;
  private volatile boolean ended;
  private boolean sent, received; // for the log

  /** Call on the main thread while EmuGo! is in front. A host's other guests stay. */
  static PortLink start(Context context, NetSession session, Ports.Port port, WifiDirect wifi)
      throws IOException {
    if (!session.host || !hasRoom(port)) leaveAll();
    PortLink link = new PortLink(context.getApplicationContext(), session, port.udpPort, wifi);
    all.add(link);
    current = all.get(0);
    session.packets = link::toGame;
    session.start(link);
    Thread reader = new Thread(link::read, "EmuGo-port-link");
    reader.setDaemon(true);
    reader.setPriority(Thread.MAX_PRIORITY);
    reader.start();
    link.holdLowLatency();
    PortSessionService.start(context);
    holdGame(link.context, port);
    if (session.closed()) link.end(); // lost before there was a listener
    return link;
  }

  /**
   * Has Android treat the game like EmuGo! itself: behind our menu it goes on for the others, and
   * would get little of the processor there. Older add-ons do not have the service.
   */
  private static void holdGame(Context context, Ports.Port port) {
    if (held != null) return;
    ServiceConnection connection = new ServiceConnection() {
      @Override
      public void onServiceConnected(ComponentName name, IBinder service) {}

      @Override
      public void onServiceDisconnected(ComponentName name) {
        if (held == this) letGameGo(context); // it ended, and is not to be started again
      }
    };
    held = connection;
    Intent intent = new Intent().setClassName(port.pkg, "org.emugo.port.PlayingTogetherService");
    try {
      if (context.bindService(intent, connection, Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT))
        return;
    } catch (SecurityException e) {
      Log.w("EmuGo-net", "game not held: " + e.getMessage());
    }
    letGameGo(context);
  }

  private static void letGameGo(Context context) {
    ServiceConnection connection = held;
    held = null;
    if (connection != null) context.unbindService(connection);
  }

  /** Who this player is: ALONE, HOST or GUEST. */
  static int player() {
    PortLink link = current;
    return link == null ? ALONE : link.session.host ? HOST : GUEST;
  }

  /** Whether the host of this game can let someone else in. */
  static boolean hasRoom(Ports.Port port) {
    return player() != GUEST && all.size() < port.players - 1;
  }

  /** The others here, for the notification. */
  static String names() {
    StringBuilder names = new StringBuilder();
    for (PortLink link : all)
      names.append(names.length() == 0 ? "" : ", ").append(link.session.peerName);
    return names.toString();
  }

  /** The Wi-Fi Direct group that guests of this host are in, or null. */
  static WifiDirect group() {
    for (PortLink link : all)
      if (link.wifi != null) return link.wifi;
    return null;
  }

  static void leaveAll() {
    for (PortLink link : all) link.leave();
  }

  private PortLink(Context context, NetSession session, int port, WifiDirect wifi) throws IOException {
    this.context = context;
    this.session = session;
    this.wifi = wifi;
    InetSocketAddress address = new InetSocketAddress(HERE, port);
    socket = new DatagramSocket(null);
    if (session.host) {
      socket.bind(new InetSocketAddress(HERE, 0));
      game = address;
    } else {
      socket.setReuseAddress(true);
      socket.bind(address);
    }
  }

  /** This device's game to the other one's. */
  private void read() {
    byte[] buffer = new byte[65536];
    DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
    while (!ended) {
      try {
        packet.setLength(buffer.length);
        socket.receive(packet);
      } catch (IOException e) {
        if (socket.isClosed()) return;
        continue; // the game is not listening yet
      }
      InetSocketAddress from = (InetSocketAddress) packet.getSocketAddress();
      if (session.host) {
        if (!from.equals(game)) continue;
      } else {
        game = from; // a new one when the game connects again
      }
      if (!sent) Log.i("EmuGo-net", "first packet from this device's game");
      sent = true;
      if (session.waiting() < BACKLOG)
        session.send(NetSession.NETPACKET, Arrays.copyOf(buffer, packet.getLength()));
    }
  }

  private void toGame(byte[] data) {
    InetSocketAddress target = game;
    if (!received) Log.i("EmuGo-net", "first packet from the other game");
    received = true;
    if (target == null || ended) return;
    try {
      socket.send(new DatagramPacket(data, data.length, target));
    } catch (IOException ignored) {
      // Lost, which UDP allows.
    }
  }

  @Override
  public void onMessage(int type, byte[] payload) {}

  @Override
  public void onClosed(String reason) {
    if (ended) return;
    boolean left = "bye".equals(reason);
    end();
    Sounds.play(left ? Sounds.Sound.PLAYER_LEFT : Sounds.Sound.DISCONNECTED);
    // The add-on is in front, so this cannot be EmuGo!'s own notice.
    Toast.makeText(context,
        L10n.wrap(context).getString(left ? R.string.x_left : R.string.connection_lost, session.peerName),
        Toast.LENGTH_LONG).show();
  }

  void leave() {
    if (ended) return;
    session.leave();
    end();
  }

  private void end() {
    if (ended) return;
    ended = true;
    all.remove(this);
    current = all.isEmpty() ? null : all.get(0);
    session.packets = null;
    socket.close();
    if (lowLatency != null) lowLatency.release();
    // Unless the next session has already begun, or others are still here.
    if (current == null) {
      PortSessionService.stop(context);
      main.post(() -> {
        if (current == null) letGameGo(context);
      });
    } else PortSessionService.start(context);
    // The goodbye needs the link for a moment longer.
    WifiDirect group = wifi != null ? wifi : session.host ? null : NetJoin.wifi;
    main.postDelayed(() -> {
      if (group == null) return;
      if (NetJoin.wifi == group) NetJoin.endWifi();
      else if (wifi == group && group() != group && PortHosting.open != group) group.stop();
    }, 1500);
  }

  private void holdLowLatency() {
    WifiManager manager = context.getSystemService(WifiManager.class);
    if (manager == null) return;
    lowLatency = manager.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "EmuGo port");
    lowLatency.setReferenceCounted(false);
    lowLatency.acquire();
    Log.i("EmuGo-net", "port link as " + (session.host ? "host" : "guest"));
  }
}
