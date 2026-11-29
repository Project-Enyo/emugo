package org.emugo.frontend;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;

/**
 * The Game Boy link cable over an online session. Gambatte's cable is a TCP connection, which
 * cannot get through two home routers, so it runs through the session instead: on the guest the
 * emulator plugs into a stand-in server on this device, on the host a stand-in client plugs into
 * the emulator's own cable server, and the bytes travel as session messages in between.
 */
final class LinkTunnel {
  /**
   * 127.0.0.1, which Gambatte dials. Android's InetAddress.getLoopbackAddress() is ::1 instead,
   * where the emulator would find nothing listening.
   */
  private static final InetAddress LOOPBACK;

  static {
    InetAddress address;
    try {
      address = InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
    } catch (java.net.UnknownHostException e) {
      address = InetAddress.getLoopbackAddress();
    }
    LOOPBACK = address;
  }

  private final NetSession session;
  private final int hostPort;
  private ServerSocket listener;
  private volatile Socket cable;
  // Bytes from the other side before this side's cable is plugged in; Gambatte talks at once.
  private final java.util.List<byte[]> pending = new java.util.ArrayList<>();
  private volatile boolean closed;

  private LinkTunnel(NetSession session, int hostPort) {
    this.session = session;
    this.hostPort = hostPort;
  }

  /** Guest: a stand-in server on this device, on a free port Gambatte accepts (56400 to 56420). */
  static LinkTunnel guest(NetSession session) throws IOException {
    LinkTunnel tunnel = new LinkTunnel(session, 0);
    for (int port = 56400; port <= 56420 && tunnel.listener == null; port++) {
      try {
        ServerSocket socket = new ServerSocket();
        socket.bind(new InetSocketAddress(LOOPBACK, port));
        tunnel.listener = socket;
      } catch (IOException taken) {
      }
    }
    if (tunnel.listener == null) throw new IOException("No free link cable port");
    new Thread(() -> {
      try {
        Socket socket = tunnel.listener.accept();
        socket.setTcpNoDelay(true);
        tunnel.plugged(socket);
        session.send(NetSession.LINK_OPEN, new byte[0]);
        tunnel.pump(socket);
      } catch (IOException ignored) {
      }
    }, "EmuGo-cable").start();
    return tunnel;
  }

  /** Host: plugs into its own emulator's cable server once the guest's emulator plugs in. */
  static LinkTunnel host(NetSession session, int port) {
    return new LinkTunnel(session, port);
  }

  int port() {
    return listener == null ? 0 : listener.getLocalPort();
  }

  /** The other side's emulator connected its cable (host side). */
  void opened() {
    if (hostPort == 0 || cable != null) return;
    new Thread(() -> {
      try {
        Socket socket = new Socket();
        socket.connect(new InetSocketAddress(LOOPBACK, hostPort), 5000);
        socket.setTcpNoDelay(true);
        plugged(socket);
        pump(socket);
      } catch (IOException e) {
        android.util.Log.w("EmuGo-net", "link cable: " + e);
      }
    }, "EmuGo-cable").start();
  }

  /** This side's cable is in: whatever arrived for it so far goes first. */
  private void plugged(Socket socket) throws IOException {
    synchronized (pending) {
      OutputStream out = socket.getOutputStream();
      for (byte[] data : pending) out.write(data);
      out.flush();
      pending.clear();
      cable = socket;
    }
  }

  /** Bytes from the other side's cable, for this side's emulator. */
  void received(byte[] data) {
    synchronized (pending) {
      Socket socket = cable;
      if (socket == null) {
        pending.add(data);
        return;
      }
      try {
        OutputStream out = socket.getOutputStream();
        out.write(data);
        out.flush();
      } catch (IOException e) {
        close();
      }
    }
  }

  private void pump(Socket socket) throws IOException {
    InputStream in = socket.getInputStream();
    byte[] buffer = new byte[4096];
    int n;
    while (!closed && (n = in.read(buffer)) > 0)
      session.send(NetSession.LINK_DATA, java.util.Arrays.copyOf(buffer, n));
  }

  void close() {
    closed = true;
    try {
      if (cable != null) cable.close();
      if (listener != null) listener.close();
    } catch (IOException ignored) {
    }
  }
}
