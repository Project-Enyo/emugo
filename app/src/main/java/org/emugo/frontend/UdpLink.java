package org.emugo.frontend;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.LinkedBlockingQueue;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * A direct connection between two devices over the internet without port forwarding: each side
 * learns its public address from public STUN servers, the addresses are swapped through
 * {@link Rendezvous}, and both send to each other at once so their routers let the replies in
 * (hole punching), guessing ports when a mobile network's router changes them. On top runs a small reliable, ordered stream, every packet sealed with AES-GCM
 * under the code's key, so {@link NetSession} works on it as on a TCP socket.
 */
final class UdpLink {
  private static final String[][] STUN = {
      {"stun.l.google.com", "19302"}, {"stun.cloudflare.com", "3478"},
      {"stun1.l.google.com", "19302"}};
  private static final int PROBE = 1, PROBE_ACK = 2, DATA = 3, ACK = 4, CLOSE = 5;
  private static final int MAX_PAYLOAD = 1100;
  private static final int WINDOW = 1024;
  /** Extra sockets a router that changes ports opens, so the other side's guesses can hit one. */
  private static final int EXTRA_SOCKETS = 200;
  /** Plain probing gets this long before port guessing starts. */
  private static final long PLAIN_MS = 1500;

  /** Router kinds as sent to the other side: one public port for everything, or one per destination. */
  static final String CONE = "c", SYMMETRIC = "s", UNKNOWN = "?";

  private volatile DatagramChannel channel;
  private final SecretKeySpec key;
  private final SecureRandom random = new SecureRandom();
  private final Cipher sealer, opener;
  private volatile InetSocketAddress peer;
  private volatile boolean closed;
  private InetSocketAddress publicAddress;
  private String nat = UNKNOWN;

  UdpLink(byte[] key) throws IOException {
    channel = DatagramChannel.open(); // dual stack: IPv6 where available reaches past most NATs
    channel.socket().bind(null);
    this.key = new SecretKeySpec(key, "AES");
    try {
      sealer = Cipher.getInstance("AES/GCM/NoPadding");
      opener = Cipher.getInstance("AES/GCM/NoPadding");
    } catch (java.security.GeneralSecurityException e) {
      throw new IOException(e);
    }
  }

  // ---- Candidates ----

  /** Addresses the other side can try: public (from STUN), then this device's own. */
  List<String> candidates() {
    List<String> out = new ArrayList<>();
    stun();
    if (publicAddress != null) out.add(format(publicAddress));
    int port = channel.socket().getLocalPort();
    try {
      for (NetworkInterface net : Collections.list(NetworkInterface.getNetworkInterfaces())) {
        if (!net.isUp() || net.isLoopback()) continue;
        for (InetAddress address : Collections.list(net.getInetAddresses())) {
          if (address.isLoopbackAddress() || address.isLinkLocalAddress()) continue;
          if (address instanceof Inet6Address && address.isSiteLocalAddress()) continue;
          out.add(format(new InetSocketAddress(address, port)));
        }
      }
    } catch (Exception ignored) {
    }
    android.util.Log.i("EmuGo-net", "candidates " + out + " nat " + nat);
    return out;
  }

  /** The public IPv4 address STUN saw, as a candidate, or null. Valid after candidates(). */
  String publicCandidate() {
    return publicAddress == null ? null : format(publicAddress);
  }

  /** CONE, SYMMETRIC or UNKNOWN. Valid after candidates(). */
  String nat() {
    return nat;
  }

  private static String format(InetSocketAddress address) {
    String host = address.getAddress().getHostAddress();
    int zone = host.indexOf('%');
    if (zone >= 0) host = host.substring(0, zone);
    return host + "|" + address.getPort();
  }

  static InetSocketAddress parse(String candidate) {
    if (candidate == null) return null;
    int split = candidate.lastIndexOf('|');
    try {
      return new InetSocketAddress(InetAddress.getByName(candidate.substring(0, split)),
          Integer.parseInt(candidate.substring(split + 1)));
    } catch (Exception e) {
      return null;
    }
  }

  /**
   * Asks every STUN server over IPv4 at once (a phone that prefers IPv6 would otherwise never
   * learn its public IPv4 address). Two servers seeing different ports means the router picks a
   * new port per destination, as mobile networks do; plain hole punching cannot reach those.
   */
  private void stun() {
    List<InetSocketAddress> mapped = new ArrayList<>();
    try {
      DatagramSocket socket = channel.socket();
      List<byte[]> transactions = new ArrayList<>();
      for (String[] server : STUN) {
        InetAddress host = null;
        try {
          for (InetAddress address : InetAddress.getAllByName(server[0]))
            if (address instanceof Inet4Address) {
              host = address;
              break;
            }
        } catch (Exception ignored) {
        }
        if (host == null) continue;
        byte[] transaction = new byte[12];
        random.nextBytes(transaction);
        ByteBuffer request = ByteBuffer.allocate(20);
        request.putShort((short) 0x0001).putShort((short) 0).putInt(0x2112A442).put(transaction);
        try {
          socket.send(new DatagramPacket(request.array(), 20, host, Integer.parseInt(server[1])));
          transactions.add(transaction);
        } catch (IOException ignored) {
          // No IPv4 route at all; the device's own addresses are all there is.
        }
      }
      long deadline = System.currentTimeMillis() + 1500;
      byte[] buffer = new byte[512];
      while (mapped.size() < transactions.size()) {
        long left = deadline - System.currentTimeMillis();
        if (left <= 0) break;
        socket.setSoTimeout((int) left);
        DatagramPacket reply = new DatagramPacket(buffer, buffer.length);
        try {
          socket.receive(reply);
        } catch (SocketTimeoutException e) {
          break;
        }
        InetSocketAddress address =
            parseStun(ByteBuffer.wrap(buffer, 0, reply.getLength()), transactions);
        if (address != null) mapped.add(address);
      }
    } catch (IOException ignored) {
    } finally {
      try {
        channel.socket().setSoTimeout(0);
      } catch (IOException ignored) {
      }
    }
    if (mapped.isEmpty()) return;
    publicAddress = mapped.get(0);
    if (mapped.size() < 2) return;
    nat = CONE;
    for (InetSocketAddress other : mapped)
      if (!other.equals(publicAddress)) nat = SYMMETRIC;
  }

  private static InetSocketAddress parseStun(ByteBuffer reply, List<byte[]> transactions) {
    if (reply.remaining() < 20 || reply.getShort() != 0x0101) return null;
    int length = reply.getShort() & 0xffff;
    int cookie = reply.getInt();
    byte[] transaction = new byte[12];
    reply.get(transaction);
    boolean ours = false;
    for (byte[] sent : transactions) ours |= java.util.Arrays.equals(sent, transaction);
    if (!ours) return null;
    int end = Math.min(reply.limit(), 20 + length);
    while (reply.position() + 4 <= end) {
      int type = reply.getShort() & 0xffff;
      int size = reply.getShort() & 0xffff;
      int next = reply.position() + ((size + 3) & ~3);
      if (type == 0x0020 && size >= 8) { // XOR-MAPPED-ADDRESS
        reply.get();
        int family = reply.get();
        int port = (reply.getShort() & 0xffff) ^ 0x2112;
        if (family == 1) {
          byte[] ip = new byte[4];
          reply.get(ip);
          for (int i = 0; i < 4; i++) ip[i] ^= (byte) (cookie >>> (24 - 8 * i));
          try {
            return new InetSocketAddress(InetAddress.getByAddress(ip), port);
          } catch (Exception e) {
            return null;
          }
        }
      }
      reply.position(Math.min(next, end));
    }
    return null;
  }

  // ---- Hole punching ----

  /**
   * Sends probes to every candidate until one answers; true once the other side is reachable.
   * Both sides do this at the same time, which opens the way through both routers. When that is
   * not enough because a router hands out a new port per destination (mobile data), the side
   * behind it opens many sockets towards the other side, and the other side guesses ports on its
   * public address until a guess meets one of them.
   */
  boolean punch(List<String> remote, String remotePublic, String remoteNat, long timeoutMs)
      throws IOException {
    List<InetSocketAddress> targets = new ArrayList<>();
    for (String candidate : remote) {
      InetSocketAddress address = parse(candidate);
      if (address != null && !targets.contains(address)) targets.add(address);
    }
    InetSocketAddress theirPublic = parse(remotePublic);
    if (theirPublic != null && !(theirPublic.getAddress() instanceof Inet4Address))
      theirPublic = null;
    if (remoteNat == null) remoteNat = UNKNOWN;
    // Guess their ports when their router may change them; open many sockets when ours may.
    boolean guess = theirPublic != null && !CONE.equals(remoteNat);
    boolean spread = theirPublic != null && !CONE.equals(nat);

    long started = System.currentTimeMillis();
    long deadline = started + timeoutMs;
    Selector selector = Selector.open();
    List<DatagramChannel> extras = new ArrayList<>();
    DatagramChannel chosen = null;
    boolean answered = false;
    ByteBuffer buffer = ByteBuffer.allocate(2048);
    int ring = 1;
    long nextKeepalive = 0;
    try {
      channel.configureBlocking(false);
      channel.register(selector, SelectionKey.OP_READ);
      long lastPlain = 0;
      while (System.currentTimeMillis() < deadline && !closed) {
        long now = System.currentTimeMillis();
        boolean hard = now - started >= PLAIN_MS;
        if (peer != null) {
          // Found: keep knocking on that one address until it answers too.
          if (now - lastPlain >= 100) {
            send(chosen, peer, PROBE);
            lastPlain = now;
          }
        } else {
          if (now - lastPlain >= 100) {
            for (InetSocketAddress target : targets) send(channel, target, PROBE);
            lastPlain = now;
          }
          if (hard && spread && extras.isEmpty()) {
            android.util.Log.i("EmuGo-net", "opening " + EXTRA_SOCKETS + " sockets towards " + theirPublic);
            for (int i = 0; i < EXTRA_SOCKETS; i++) {
              try {
                DatagramChannel extra = DatagramChannel.open();
                extra.socket().bind(null);
                extra.configureBlocking(false);
                extra.register(selector, SelectionKey.OP_READ);
                extras.add(extra);
              } catch (IOException e) {
                break; // out of sockets; the ones open will do
              }
            }
          }
          if (!extras.isEmpty() && now >= nextKeepalive) {
            // Each socket gets its own mapping in their router's direction; keep them open.
            for (DatagramChannel extra : extras) send(extra, theirPublic, PROBE);
            nextKeepalive = now + 1000;
          }
          if (hard && guess) {
            if (ring == 1) android.util.Log.i("EmuGo-net", "guessing ports of " + theirPublic);
            // Mobile routers often count up from the last port; nearby first, then anywhere.
            int base = theirPublic.getPort();
            for (int i = 0; i < 8; i++) {
              int port = i % 2 == 0 ? base + (ring % 2 == 1 ? 1 : -1) * ((ring + 1) / 2)
                                    : 1024 + random.nextInt(65536 - 1024);
              if (i % 2 == 0) ring++;
              if (port < 1024 || port > 65535) continue;
              send(channel, new InetSocketAddress(theirPublic.getAddress(), port), PROBE);
            }
          }
        }
        if (selector.select(10) == 0) continue;
        for (SelectionKey selected : selector.selectedKeys()) {
          DatagramChannel from = (DatagramChannel) selected.channel();
          while (true) {
            buffer.clear();
            InetSocketAddress sender;
            try {
              sender = (InetSocketAddress) from.receive(buffer);
            } catch (IOException e) {
              break; // an ICMP error from a wrong guess; nothing to read
            }
            if (sender == null) break;
            byte[] plain = open(buffer.array(), buffer.position());
            if (plain == null) continue; // not ours
            if (chosen == null) chosen = from;
            if (from != chosen) continue;
            if (plain[0] == PROBE) {
              send(chosen, sender, PROBE_ACK);
              if (peer == null) peer = sender;
              if (answered) break;
            } else if (plain[0] == PROBE_ACK) {
              peer = sender;
              answered = true;
              // A last probe so the other side gets its answer too, then go.
              send(chosen, sender, PROBE);
            }
          }
        }
        selector.selectedKeys().clear();
        if (answered) break;
      }
    } finally {
      selector.close();
      DatagramChannel keep = chosen != null ? chosen : channel;
      for (DatagramChannel extra : extras)
        if (extra != keep) extra.close();
      if (keep != channel) channel.close();
      channel = keep;
      channel.configureBlocking(true);
    }
    android.util.Log.i("EmuGo-net", "punched through to " + peer + (answered ? "" : " (one way)")
        + " after " + (System.currentTimeMillis() - started) + " ms, "
        + (chosen == null || extras.indexOf(chosen) < 0 ? "main socket" : "extra socket"));
    return peer != null;
  }

  // ---- Packets ----

  private void send(DatagramChannel through, InetSocketAddress to, int type) {
    try {
      send(through, to, type, 0, 0, null, 0, 0);
    } catch (IOException unreachable) {
      // An address this device cannot reach (IPv6 without IPv6 here); the others may.
    }
  }

  private void send(InetSocketAddress to, int type, int seq, int ack, byte[] data, int offset,
      int length) throws IOException {
    send(channel, to, type, seq, ack, data, offset, length);
  }

  private void send(DatagramChannel through, InetSocketAddress to, int type, int seq, int ack,
      byte[] data, int offset, int length) throws IOException {
    ByteBuffer plain = ByteBuffer.allocate(9 + length);
    plain.put((byte) type).putInt(seq).putInt(ack);
    if (data != null) plain.put(data, offset, length);
    byte[] nonce = new byte[12];
    random.nextBytes(nonce);
    byte[] sealed;
    synchronized (sealer) {
      try {
        sealer.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce));
        sealed = sealer.doFinal(plain.array());
      } catch (java.security.GeneralSecurityException e) {
        throw new IOException(e);
      }
    }
    ByteBuffer packet = ByteBuffer.allocate(12 + sealed.length);
    packet.put(nonce).put(sealed).flip();
    through.send(packet, to);
  }

  /** The plain packet, or null for anything not sealed with this key. */
  private byte[] open(byte[] data, int length) {
    if (length < 12 + 16 + 9) return null;
    synchronized (opener) {
      try {
        opener.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, data, 0, 12));
        return opener.doFinal(data, 12, length - 12);
      } catch (Exception e) {
        return null;
      }
    }
  }

  // ---- Reliable stream ----

  private static final byte[] END = new byte[0];
  private final LinkedBlockingQueue<byte[]> inbound = new LinkedBlockingQueue<>();
  private final TreeMap<Integer, byte[]> early = new TreeMap<>();
  private int expected;
  private final Object window = new Object();
  private final TreeMap<Integer, long[]> unacked = new TreeMap<>(); // seq -> {sentAt, tries}
  private final Map<Integer, byte[]> unackedData = new java.util.HashMap<>();
  private int nextSeq;
  private volatile long rto = 200;
  private long srtt = -1;

  /** Starts the stream once punch() found the other side. */
  void start() {
    Thread receiver = new Thread(this::receive, "EmuGo-udp-in");
    receiver.setPriority(Thread.MAX_PRIORITY);
    receiver.setDaemon(true);
    receiver.start();
    Thread timer = new Thread(this::retransmit, "EmuGo-udp-timer");
    timer.setDaemon(true);
    timer.start();
  }

  private void receive() {
    ByteBuffer buffer = ByteBuffer.allocate(2048);
    try {
      while (!closed) {
        buffer.clear();
        InetSocketAddress sender;
        try {
          sender = (InetSocketAddress) channel.receive(buffer);
        } catch (java.net.PortUnreachableException e) {
          continue; // an ICMP error left over from punching
        }
        byte[] plain = open(buffer.array(), buffer.position());
        if (plain == null) continue;
        // The other side's address may change (a router re-mapping); follow authentic packets.
        peer = sender;
        ByteBuffer data = ByteBuffer.wrap(plain);
        int type = data.get();
        int seq = data.getInt();
        int ack = data.getInt();
        switch (type) {
          case PROBE:
            send(peer, PROBE_ACK, 0, 0, null, 0, 0);
            break;
          case DATA: {
            byte[] payload = new byte[data.remaining()];
            data.get(payload);
            if (seq == expected) {
              inbound.add(payload);
              expected++;
              byte[] next;
              while ((next = early.remove(expected)) != null) {
                inbound.add(next);
                expected++;
              }
            } else if (seq - expected > 0 && seq - expected < WINDOW * 2) {
              early.put(seq, payload);
            }
            sendAck();
            break;
          }
          case ACK:
            acknowledged(ack, data.remaining() >= 4 ? data.getInt() : 0);
            break;
          case CLOSE:
            closed = true;
            inbound.add(END);
            break;
          default:
            break;
        }
      }
    } catch (IOException e) {
      if (!closed) android.util.Log.w("EmuGo-net", "udp receive: " + e);
    }
    closed = true;
    inbound.add(END);
  }

  /** Cumulative: everything before `next`; the bitmap marks packets received after it. */
  private void sendAck() throws IOException {
    int bitmap = 0;
    for (int i = 0; i < 32; i++)
      if (early.containsKey(expected + 1 + i)) bitmap |= 1 << i;
    byte[] extra = ByteBuffer.allocate(4).putInt(bitmap).array();
    send(peer, ACK, 0, expected, extra, 0, 4);
  }

  private void acknowledged(int next, int bitmap) {
    long now = System.currentTimeMillis();
    synchronized (window) {
      while (!unacked.isEmpty() && unacked.firstKey() - next < 0) {
        Map.Entry<Integer, long[]> first = unacked.pollFirstEntry();
        unackedData.remove(first.getKey());
        if (first.getValue()[1] == 1) measure(now - first.getValue()[0]);
      }
      for (int i = 0; i < 32; i++)
        if ((bitmap & (1 << i)) != 0) {
          long[] sent = unacked.remove(next + 1 + i);
          unackedData.remove(next + 1 + i);
          if (sent != null && sent[1] == 1) measure(now - sent[0]);
        }
      window.notifyAll();
    }
  }

  private void measure(long sample) {
    srtt = srtt < 0 ? sample : (srtt * 7 + sample) / 8;
    rto = Math.max(40, Math.min(1000, srtt * 3 / 2 + 20));
  }

  private void retransmit() {
    while (!closed) {
      try {
        Thread.sleep(10);
      } catch (InterruptedException e) {
        return;
      }
      long now = System.currentTimeMillis();
      List<Integer> due = new ArrayList<>();
      synchronized (window) {
        for (Map.Entry<Integer, long[]> entry : unacked.entrySet()) {
          long[] sent = entry.getValue();
          if (now - sent[0] >= rto * Math.min(8, sent[1])) {
            if (sent[1] > 40) { // about half a minute of silence: the link is gone
              close();
              return;
            }
            sent[0] = now;
            sent[1]++;
            due.add(entry.getKey());
          }
          if (due.size() >= 64) break;
        }
      }
      for (int seq : due) {
        byte[] data;
        synchronized (window) {
          data = unackedData.get(seq);
        }
        if (data == null) continue;
        try {
          send(peer, DATA, seq, 0, data, 0, data.length);
        } catch (IOException ignored) {
        }
      }
    }
  }

  private void write(byte[] data, int offset, int length) throws IOException {
    while (length > 0) {
      int size = Math.min(MAX_PAYLOAD, length);
      byte[] chunk = java.util.Arrays.copyOfRange(data, offset, offset + size);
      int seq;
      synchronized (window) {
        while (unacked.size() >= WINDOW && !closed) {
          try {
            window.wait(100);
          } catch (InterruptedException e) {
            throw new IOException(e);
          }
        }
        if (closed) throw new IOException("Connection closed");
        seq = nextSeq++;
        unacked.put(seq, new long[] {System.currentTimeMillis(), 1});
        unackedData.put(seq, chunk);
      }
      send(peer, DATA, seq, 0, chunk, 0, size);
      offset += size;
      length -= size;
    }
  }

  final InputStream input = new InputStream() {
    private byte[] current;
    private int position;

    @Override
    public int read() throws IOException {
      byte[] one = new byte[1];
      return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
      while (current == null || position >= current.length) {
        try {
          current = inbound.take();
        } catch (InterruptedException e) {
          throw new IOException(e);
        }
        position = 0;
        if (current == END) {
          inbound.add(END);
          return -1;
        }
      }
      int n = Math.min(length, current.length - position);
      System.arraycopy(current, position, buffer, offset, n);
      position += n;
      return n;
    }
  };

  final OutputStream output = new OutputStream() {
    @Override
    public void write(int b) throws IOException {
      UdpLink.this.write(new byte[] {(byte) b}, 0, 1);
    }

    @Override
    public void write(byte[] buffer, int offset, int length) throws IOException {
      UdpLink.this.write(buffer, offset, length);
    }
  };

  /** Safe on any thread: the goodbye packet is sent in the background. */
  void close() {
    if (closed) return;
    closed = true;
    inbound.add(END);
    InetSocketAddress last = peer;
    new Thread(() -> {
      try {
        if (last != null) send(last, CLOSE, 0, 0, null, 0, 0);
      } catch (IOException ignored) {
      }
      try {
        channel.close();
      } catch (IOException ignored) {
      }
    }, "EmuGo-udp-close").start();
    synchronized (window) {
      window.notifyAll();
    }
  }
}
