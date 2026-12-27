package org.emugo.frontend;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * One network play session between two devices: the handshake, the game, the starting state, and
 * then each frame's input both ways. Messages are framed on a reliable stream (a TCP socket over
 * Wi-Fi Direct). The host is player 1, the guest player 2.
 *
 * <p>The session outlives activities: the guest connects from the launcher, then the game picks
 * the session up from {@link #current}.
 */
final class NetSession {
  static final int PROTOCOL = 7;

  // Message types.
  static final int HELLO = 1;        // guest: protocol, player name
  static final int REFUSE = 2;       // host: reason
  static final int GAME = 3;         // host: what is played and whether the game can be sent
  static final int SEND_GAME = 4;    // guest: does not have the game, please send it
  static final int GAME_DATA = 5;    // host: a piece of the game file
  static final int GAME_END = 6;     // host: the game file is complete
  static final int READY = 7;        // guest: the game is loaded, send the starting state
  static final int STATE = 8;        // host: input delay and the starting state
  static final int INPUT = 9;        // frame and input
  static final int CHECK = 10;       // frame and RAM checksum
  static final int RESYNC = 11;      // host: frame and a state that replaces the guest's
  static final int PAUSE = 12;       // 1 when the other player opened their menu, 0 when back
  static final int BYE = 13;         // leaving
  static final int PING = 14;
  static final int PONG = 15;
  static final int SEND_CORE = 16;   // guest: runs a different core build, please send yours
  static final int CORE = 17;        // host: its core library (lockstep needs identical code)
  static final int SETUP = 18;       // host: core options and BIOS files, before GAME
  static final int LINK_GO = 19;     // host: its link cable server is up, start the game
  static final int LINK_OPEN = 20;   // online: the guest's emulator plugged in its link cable
  static final int LINK_DATA = 21;   // online: link cable bytes
  static final int METADATA = 22;    // host: cached details and artwork for a borrowed game
  static final int GAME_ACK = 23;    // guest: bytes of the game received so far
  static final int NETPACKET = 24;   // a packet of the core's own link (gpSP), both ways
  static final int AUDIO_LATENCY = 25; // ms from a frame's sound to the sender's speaker
  static final int GUEST_ROM = 26;   // guest: a piece of its own GBA cartridge (two-GBA sessions)
  static final int GUEST_CART = 27;  // guest: its cartridge (own game or the host's) and its save
  static final int GUEST_STATE = 28; // guest: its running game, to continue from (two-GBA sessions)

  // Game sending: the host stays at most this far ahead of what the guest confirmed, so its
  // progress is the guest's and pings are not stuck behind megabytes of queued game data.
  private static final long WINDOW = 3L << 20;
  private final Object ackLock = new Object();
  private volatile long acked;

  /** Host: blocks until the guest has confirmed all but WINDOW bytes of `sent`. */
  void awaitAck(long sent) throws IOException {
    synchronized (ackLock) {
      while (!closed && sent - acked > WINDOW) {
        try {
          ackLock.wait(500);
        } catch (InterruptedException e) {
          throw new IOException("interrupted");
        }
      }
    }
    if (closed) throw new IOException("closed");
  }

  long acked() { return acked; }

  /** Called on the main thread. */
  interface Listener {
    void onMessage(int type, byte[] payload);

    void onClosed(String reason);
  }

  /** Called on the reading thread, for every input: the core waits for it. */
  interface InputSink {
    void onInput(int frame, int buttons, int lx, int ly, int rx, int ry);
  }

  static volatile NetSession current;

  final boolean host;
  final String peerName;
  /** The connection underneath: a TCP socket nearby, or a UdpLink online. */
  private final java.io.Closeable socket;
  private final java.net.InetAddress peer;
  /** Online: the link cable runs through this session instead of its own connection. */
  final boolean online;
  private final DataOutputStream out;
  private final DataInputStream in;
  private final Handler main = new Handler(Looper.getMainLooper());
  private volatile Listener listener;
  private volatile InputSink inputs;
  /** Online link cable bytes; handled on the reading thread, like inputs. */
  volatile java.util.function.Consumer<byte[]> cable;
  /** The core's netpacket link; handled on the reading thread, like inputs. */
  volatile java.util.function.Consumer<byte[]> packets;
  /** The other side's speaker delay in ms; handled on the reading thread. */
  volatile java.util.function.IntConsumer latency;
  /** The fastest of the last eight round trips: queued data only ever makes a ping slower. */
  volatile int liveRttMs = -1;
  private final int[] recentRtt = new int[8];
  private int rttSamples;
  private volatile boolean closed;
  // RAM checksums by frame, mine and theirs; the host compares them.
  private final Map<Integer, Integer> myChecks = new HashMap<>(), theirChecks = new HashMap<>();
  private volatile long pingSent;
  // Everything goes out through one writer thread: callers include the UI thread, where Android
  // forbids network I/O, and the core thread, which must not wait on the network.
  private final java.util.concurrent.LinkedBlockingQueue<byte[]> outbox =
      new java.util.concurrent.LinkedBlockingQueue<>();
  private static final byte[] CLOSE = new byte[0];
  private Thread writer;
  volatile int roundTripMs = -1;

  private NetSession(Socket socket, boolean host, String peerName) throws IOException {
    this(socket.getInputStream(), socket.getOutputStream(), socket, socket.getInetAddress(), host,
        peerName, false);
    socket.setTcpNoDelay(true);
  }

  private NetSession(InputStream input, OutputStream output, java.io.Closeable connection,
      java.net.InetAddress peer, boolean host, String peerName, boolean online) {
    this.socket = connection;
    this.peer = peer;
    this.host = host;
    this.peerName = peerName;
    this.online = online;
    out = new DataOutputStream(new java.io.BufferedOutputStream(output, 65536));
    in = new DataInputStream(new java.io.BufferedInputStream(input, 65536));
    writer = new Thread(this::write, "EmuGo-net-out");
    writer.setPriority(Thread.MAX_PRIORITY);
    writer.start();
  }

  private void write() {
    try {
      while (true) {
        byte[] message = outbox.take();
        if (message == CLOSE) break;
        out.write(message);
        // Inputs go out at once; a burst (game data) is flushed when the queue runs dry.
        if (outbox.isEmpty()) out.flush();
      }
      out.flush();
    } catch (IOException | InterruptedException e) {
      android.util.Log.w("EmuGo-net", "send failed: " + e);
    }
    try {
      socket.close();
    } catch (IOException ignored) {
    }
  }

  /** The host side of an accepted connection; reads the guest's HELLO first (blocking). */
  static NetSession accept(Socket socket) throws IOException {
    socket.setSoTimeout(10000);
    Hello hello = readHello(socket.getInputStream());
    socket.setSoTimeout(0);
    return admitted(new NetSession(socket, true, hello.name), hello);
  }

  /** The host side online: the guest's HELLO arrives over the punched link. */
  static NetSession accept(UdpLink link) throws IOException {
    Hello hello = readHello(link.input);
    return admitted(
        new NetSession(link.input, link.output, link::close, null, true, hello.name, true), hello);
  }

  /** The guest side online. */
  static NetSession connect(UdpLink link, String myName, String hostName) throws IOException {
    NetSession session =
        new NetSession(link.input, link.output, link::close, null, false, hostName, true);
    session.hello(myName);
    return session;
  }

  private static final class Hello {
    int protocol;
    String name;
  }

  /** A guest on another protocol version is told so and turned away. */
  private static NetSession admitted(NetSession session, Hello hello) throws IOException {
    if (hello.protocol != PROTOCOL) {
      session.send(REFUSE, text("version"));
      session.closeAfterSending();
      throw new IOException("Different EmuGo! version");
    }
    return session;
  }

  private void hello(String myName) throws IOException {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    DataOutputStream hello = new DataOutputStream(bytes);
    hello.writeInt(PROTOCOL);
    hello.writeUTF(myName);
    send(HELLO, bytes.toByteArray());
  }

  /** Reads the guest's HELLO, the first message; anything else is not an EmuGo! player. */
  private static Hello readHello(InputStream stream) throws IOException {
    DataInputStream peek = new DataInputStream(stream);
    int length = peek.readInt();
    int type = peek.readUnsignedByte();
    if (type != HELLO || length > 4096) throw new IOException("Not an EmuGo! player");
    byte[] payload = new byte[length];
    peek.readFully(payload);
    DataInputStream data = new DataInputStream(new java.io.ByteArrayInputStream(payload));
    Hello hello = new Hello();
    hello.protocol = data.readInt();
    hello.name = data.readUTF();
    return hello;
  }

  /** The guest side: connects and says hello (blocking). */
  static NetSession connect(InetSocketAddress address, String myName, String hostName)
      throws IOException {
    // Right after the group forms the guest may not have its address yet, or the host's server
    // is not listening on the new interface: the first connect then fails at once. A few tries
    // cover that moment instead of failing the whole join.
    Socket socket = null;
    IOException last = null;
    long until = SystemClock.uptimeMillis() + 12000;
    for (int attempt = 1; socket == null; attempt++) {
      Socket candidate = new Socket();
      try {
        candidate.connect(address, 4000);
        socket = candidate;
      } catch (IOException e) {
        last = e;
        try { candidate.close(); } catch (IOException ignored) {}
        android.util.Log.w("EmuGo-net", "connect attempt " + attempt + " failed: " + e);
        if (SystemClock.uptimeMillis() > until) throw last;
        try {
          Thread.sleep(700);
        } catch (InterruptedException interrupted) {
          throw last;
        }
      }
    }
    NetSession session = new NetSession(socket, false, hostName);
    session.hello(myName);
    return session;
  }

  /** Starts reading; messages go to the listener from now on. */
  private boolean started;

  /** Starts reading; messages go to the listener from now on. Again later only swaps it. */
  synchronized void start(Listener listener) {
    this.listener = listener;
    if (started) return;
    started = true;
    lastHeard = SystemClock.uptimeMillis();
    Thread reader = new Thread(this::read, "EmuGo-net");
    reader.setPriority(Thread.MAX_PRIORITY);
    reader.start();
    // A dropped Wi-Fi link sends no reset, so silence is the only sign: both sides ping every
    // second and give up after eight seconds without hearing anything.
    Thread watch = new Thread(() -> {
      while (!closed) {
        try {
          Thread.sleep(1000);
        } catch (InterruptedException e) {
          return;
        }
        if (closed) return;
        if (SystemClock.uptimeMillis() - lastHeard > 8000) {
          android.util.Log.w("EmuGo-net", "nothing heard for 8 s");
          try {
            socket.close(); // the reader fails and reports the loss
          } catch (IOException ignored) {
          }
          return;
        }
        ping();
      }
    }, "EmuGo-net-watch");
    watch.setDaemon(true);
    watch.start();
  }

  private volatile long lastHeard;

  void setListener(Listener listener) {
    this.listener = listener;
  }

  void setInputs(InputSink sink) {
    this.inputs = sink;
    if (sink != null) startFastInputs();
  }

  // ---- Fast inputs (Wi-Fi Direct) ----
  // Over TCP one lost packet holds back everything behind it until it is resent, about 200 ms
  // later on Android: the game stalls. Inputs therefore also go as UDP datagrams, each with the
  // last eight frames, so a lost one is covered by the next a frame later. TCP still carries
  // every input too; whichever copy arrives first counts.
  static final int FAST_PORT = WifiDirect.PORT + 1;
  private static final int FAST_FRAMES = 8;
  private java.net.DatagramSocket fast;
  private volatile java.net.InetSocketAddress fastPeer;
  private final short[][] recentInputs = new short[FAST_FRAMES][5];
  private final int[] recentFrames = new int[FAST_FRAMES];
  private int recentCount;

  private synchronized void startFastInputs() {
    if (fast != null || online || peer == null || closed) return;
    try {
      java.net.DatagramSocket socket = new java.net.DatagramSocket(null);
      socket.setReuseAddress(true);
      socket.bind(new InetSocketAddress(host ? FAST_PORT : 0));
      fast = socket;
      // The guest knows the host's address; the host learns the guest's from its datagrams.
      if (!host) fastPeer = new InetSocketAddress(peer, FAST_PORT);
      Thread reader = new Thread(() -> readFastInputs(socket), "EmuGo-net-fast");
      reader.setPriority(Thread.MAX_PRIORITY);
      reader.setDaemon(true);
      reader.start();
      android.util.Log.i("EmuGo-net", "fast inputs on UDP port " + socket.getLocalPort());
    } catch (IOException e) {
      android.util.Log.w("EmuGo-net", "fast inputs unavailable, TCP only: " + e);
    }
  }

  private void readFastInputs(java.net.DatagramSocket socket) {
    byte[] buffer = new byte[1 + FAST_FRAMES * 14];
    java.net.DatagramPacket packet = new java.net.DatagramPacket(buffer, buffer.length);
    while (!closed) {
      try {
        socket.receive(packet);
      } catch (IOException e) {
        return;
      }
      // Only the other player's device: the one this session's connection goes to.
      if (!peer.equals(packet.getAddress())) continue;
      if (host && fastPeer == null)
        fastPeer = new InetSocketAddress(packet.getAddress(), packet.getPort());
      InputSink sink = inputs;
      int count = packet.getLength() > 0 ? buffer[0] & 0xFF : 0;
      if (sink == null || packet.getLength() < 1 + count * 14) continue;
      java.nio.ByteBuffer data = java.nio.ByteBuffer.wrap(buffer, 1, count * 14);
      for (int i = 0; i < count; i++) {
        int frame = data.getInt();
        int buttons = data.getShort() & 0xFFFF;
        sink.onInput(frame, buttons, data.getShort(), data.getShort(), data.getShort(),
            data.getShort());
      }
    }
  }

  /** Core thread: this frame's input with the ones before it, in one datagram. */
  private void sendFastInput(int frame, int buttons, int lx, int ly, int rx, int ry) {
    java.net.DatagramSocket socket = fast;
    java.net.InetSocketAddress target = fastPeer;
    int slot = recentCount++ % FAST_FRAMES;
    recentFrames[slot] = frame;
    short[] input = recentInputs[slot];
    input[0] = (short) buttons;
    input[1] = (short) lx;
    input[2] = (short) ly;
    input[3] = (short) rx;
    input[4] = (short) ry;
    if (socket == null || target == null) return;
    int count = Math.min(recentCount, FAST_FRAMES);
    java.nio.ByteBuffer data = java.nio.ByteBuffer.allocate(1 + count * 14);
    data.put((byte) count);
    for (int i = 0; i < count; i++) {
      int at = (recentCount - 1 - i) % FAST_FRAMES; // newest first
      data.putInt(recentFrames[at]);
      for (short value : recentInputs[at]) data.putShort(value);
    }
    try {
      socket.send(new java.net.DatagramPacket(data.array(), data.position(), target));
    } catch (IOException ignored) {
      // TCP carries the input as well.
    }
  }

  /** The other device's address (the link cable server, for a guest). */
  java.net.InetAddress peerAddress() {
    return peer;
  }

  int localPort() {
    return host ? 0 : 1;
  }

  private void read() {
    String reason = null;
    try {
      while (!closed) {
        int length = in.readInt();
        int type = in.readUnsignedByte();
        if (length < 0 || length > (64 << 20)) throw new IOException("Bad message");
        byte[] payload = new byte[length];
        in.readFully(payload);
        lastHeard = SystemClock.uptimeMillis();
        if (type == INPUT) {
          InputSink sink = inputs;
          DataInputStream data = new DataInputStream(new java.io.ByteArrayInputStream(payload));
          int frame = data.readInt();
          int buttons = data.readUnsignedShort();
          int lx = data.readShort(), ly = data.readShort(), rx = data.readShort(),
              ry = data.readShort();
          if (sink != null) sink.onInput(frame, buttons, lx, ly, rx, ry);
          continue;
        }
        if (type == LINK_DATA) {
          java.util.function.Consumer<byte[]> sink = cable;
          if (sink != null) sink.accept(payload);
          continue;
        }
        if (type == AUDIO_LATENCY && payload.length == 4) {
          java.util.function.IntConsumer sink = latency;
          if (sink != null)
            sink.accept(new DataInputStream(new java.io.ByteArrayInputStream(payload)).readInt());
          continue;
        }
        if (type == NETPACKET) {
          java.util.function.Consumer<byte[]> sink = packets;
          if (sink != null) sink.accept(payload);
          continue;
        }
        if (type == PING) {
          send(PONG, payload);
          continue;
        }
        if (type == GAME_ACK && payload.length == 8) {
          long value = new DataInputStream(new java.io.ByteArrayInputStream(payload)).readLong();
          synchronized (ackLock) {
            acked = value;
            ackLock.notifyAll();
          }
          deliver(GAME_ACK, payload);
          continue;
        }
        if (type == PONG) {
          // Only the handshake's pings decide the input delay. The fastest one counts: pings
          // stuck behind the game being sent measure the queue, not the network.
          int rtt = (int) (SystemClock.uptimeMillis() - pingSent);
          if (roundTripMs < 0 || !delayFixed && rtt < roundTripMs) roundTripMs = rtt;
          recentRtt[rttSamples++ % recentRtt.length] = rtt;
          int fastest = Integer.MAX_VALUE;
          for (int i = 0; i < Math.min(rttSamples, recentRtt.length); i++)
            fastest = Math.min(fastest, recentRtt[i]);
          liveRttMs = fastest;
          continue;
        }
        if (type == CHECK) {
          DataInputStream data = new DataInputStream(new java.io.ByteArrayInputStream(payload));
          int frame = data.readInt(), crc = data.readInt();
          if (compareCheck(frame, crc, false)) deliver(CHECK, payload);
          continue;
        }
        if (type == BYE) {
          reason = "bye";
          break;
        }
        deliver(type, payload);
      }
    } catch (IOException e) {
      if (!closed) {
        reason = "lost";
        android.util.Log.w("EmuGo-net", "connection lost: " + e);
      }
    }
    boolean wasOpen = !closed;
    close();
    if (wasOpen) {
      String why = reason == null ? "lost" : reason;
      main.post(() -> {
        Listener l = listener;
        if (l != null) l.onClosed(why);
      });
    }
  }

  private void deliver(int type, byte[] payload) {
    main.post(() -> {
      Listener l = listener;
      if (l != null) l.onMessage(type, payload);
    });
  }

  /**
   * Records a checksum; true when the host finds both sides' sums for a frame and they differ.
   */
  private synchronized boolean compareCheck(int frame, int crc, boolean mine) {
    (mine ? myChecks : theirChecks).put(frame, crc);
    Integer other = (mine ? theirChecks : myChecks).get(frame);
    if (other == null) return false;
    myChecks.remove(frame);
    theirChecks.remove(frame);
    // Old unmatched sums (a resync happened in between) are dropped.
    myChecks.keySet().removeIf(f -> f < frame);
    theirChecks.keySet().removeIf(f -> f < frame);
    return host && other != crc;
  }

  /** Queues a message; never blocks on the network. */
  void send(int type, byte[] payload) {
    if (closed) return;
    byte[] message = new byte[5 + payload.length];
    int length = payload.length;
    message[0] = (byte) (length >>> 24);
    message[1] = (byte) (length >>> 16);
    message[2] = (byte) (length >>> 8);
    message[3] = (byte) length;
    message[4] = (byte) type;
    System.arraycopy(payload, 0, message, 5, length);
    outbox.add(message);
  }

  void sendInput(int frame, int buttons, int lx, int ly, int rx, int ry) {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream(14);
    DataOutputStream data = new DataOutputStream(bytes);
    try {
      data.writeInt(frame);
      data.writeShort(buttons);
      data.writeShort(lx);
      data.writeShort(ly);
      data.writeShort(rx);
      data.writeShort(ry);
    } catch (IOException ignored) {
    }
    send(INPUT, bytes.toByteArray());
    sendFastInput(frame, buttons, lx, ly, rx, ry);
  }

  /** Sends this side's checksum; true when the host finds the two sides out of step. */
  boolean sendCheck(int frame, int crc) {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream(8);
    DataOutputStream data = new DataOutputStream(bytes);
    try {
      data.writeInt(frame);
      data.writeInt(crc);
    } catch (IOException ignored) {
    }
    send(CHECK, bytes.toByteArray());
    return compareCheck(frame, crc, true);
  }

  void ping() {
    pingSent = SystemClock.uptimeMillis();
    send(PING, new byte[0]);
  }

  private volatile boolean delayFixed;
  private int fixedDelay;

  /**
   * Frames of input delay for the measured round trip: half of it, plus one for jitter. Decided
   * once; both sides must use the same value for the whole session.
   */
  synchronized int inputDelay() {
    if (!delayFixed) {
      int rtt = roundTripMs < 0 ? 40 : roundTripMs;
      fixedDelay = Math.max(2, Math.min(8, (int) Math.ceil(rtt / 2.0 / 16.7) + 1));
      delayFixed = true;
      android.util.Log.i("EmuGo-net", "round trip " + rtt + " ms, input delay " + fixedDelay);
    }
    return fixedDelay;
  }

  /** Messages that are still to be sent. */
  int waiting() {
    return outbox.size();
  }

  boolean closed() {
    return closed;
  }

  /** Closes once everything queued is sent, such as a refusal. */
  void closeAfterSending() {
    closed = true;
    outbox.add(CLOSE);
    if (current == this) current = null;
  }

  /** Says goodbye and closes once everything queued is sent. */
  void leave() {
    android.util.Log.i("EmuGo-net", "leaving session with " + peerName);
    send(BYE, new byte[0]);
    closed = true;
    outbox.add(CLOSE);
    if (current == this) current = null;
  }

  void close() {
    if (!closed) android.util.Log.i("EmuGo-net", "closing session with " + peerName);
    closed = true;
    outbox.clear();
    outbox.add(CLOSE);
    java.net.DatagramSocket fastSocket = fast;
    if (fastSocket != null) fastSocket.close();
    try {
      socket.close();
    } catch (IOException ignored) {
    }
    if (current == this) current = null;
  }

  static byte[] text(String value) {
    return value.getBytes(StandardCharsets.UTF_8);
  }

  static String text(byte[] value) {
    return new String(value, StandardCharsets.UTF_8);
  }

  /** Reads a whole stream; for game files sent to the guest. */
  static byte[] readAll(InputStream in) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] buffer = new byte[65536];
    int n;
    while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
    return out.toByteArray();
  }

  static void copy(InputStream in, OutputStream out) throws IOException {
    byte[] buffer = new byte[65536];
    int n;
    while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
  }
}
