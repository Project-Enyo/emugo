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
 * (hole punching). On top runs a small reliable, ordered stream, every packet sealed with AES-GCM
 * under the code's key, so {@link NetSession} works on it as on a TCP socket.
 */
final class UdpLink {
  private static final String[][] STUN = {
      {"stun.l.google.com", "19302"}, {"stun.cloudflare.com", "3478"},
      {"stun1.l.google.com", "19302"}};
  private static final int PROBE = 1, PROBE_ACK = 2, DATA = 3, ACK = 4, CLOSE = 5;
  private static final int MAX_PAYLOAD = 1100;
  private static final int WINDOW = 1024;

  private final DatagramSocket socket;
  private final SecretKeySpec key;
  private final SecureRandom random = new SecureRandom();
  private final Cipher sealer, opener;
  private volatile InetSocketAddress peer;
  private volatile boolean closed;

  UdpLink(byte[] key) throws IOException {
    socket = new DatagramSocket(); // dual stack: IPv6 where available reaches past most NATs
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
    InetSocketAddress mapped = stun();
    if (mapped != null) out.add(format(mapped));
    int port = socket.getLocalPort();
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
    android.util.Log.i("EmuGo-net", "candidates " + out);
    return out;
  }

  private static String format(InetSocketAddress address) {
    String host = address.getAddress().getHostAddress();
    int zone = host.indexOf('%');
    if (zone >= 0) host = host.substring(0, zone);
    return host + "|" + address.getPort();
  }

  static InetSocketAddress parse(String candidate) {
    int split = candidate.lastIndexOf('|');
    try {
      return new InetSocketAddress(InetAddress.getByName(candidate.substring(0, split)),
          Integer.parseInt(candidate.substring(split + 1)));
    } catch (Exception e) {
      return null;
    }
  }

  /** This socket's public address as STUN servers see it, or null. */
  private InetSocketAddress stun() {
    try {
      socket.setSoTimeout(1200);
      byte[] transaction = new byte[12];
      for (String[] server : STUN) {
        random.nextBytes(transaction);
        ByteBuffer request = ByteBuffer.allocate(20);
        request.putShort((short) 0x0001).putShort((short) 0).putInt(0x2112A442).put(transaction);
        InetAddress host;
        try {
          host = InetAddress.getByName(server[0]);
        } catch (Exception e) {
          continue;
        }
        socket.send(new DatagramPacket(request.array(), 20, host, Integer.parseInt(server[1])));
        byte[] buffer = new byte[512];
        DatagramPacket reply = new DatagramPacket(buffer, buffer.length);
        try {
          socket.receive(reply);
        } catch (SocketTimeoutException e) {
          continue;
        }
        InetSocketAddress mapped = parseStun(ByteBuffer.wrap(buffer, 0, reply.getLength()));
        if (mapped != null) return mapped;
      }
    } catch (IOException ignored) {
    } finally {
      try {
        socket.setSoTimeout(0);
      } catch (IOException ignored) {
      }
    }
    return null;
  }

  private static InetSocketAddress parseStun(ByteBuffer reply) {
    if (reply.remaining() < 20 || reply.getShort() != 0x0101) return null;
    int length = reply.getShort() & 0xffff;
    int cookie = reply.getInt();
    reply.position(reply.position() + 12);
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
   * Both sides do this at the same time, which opens the way through both routers.
   */
  boolean punch(List<String> remote, long timeoutMs) throws IOException {
    List<InetSocketAddress> targets = new ArrayList<>();
    for (String candidate : remote) {
      InetSocketAddress address = parse(candidate);
      if (address != null) targets.add(address);
    }
    long deadline = System.currentTimeMillis() + timeoutMs;
    socket.setSoTimeout(100);
    byte[] buffer = new byte[2048];
    boolean answered = false;
    try {
      while (System.currentTimeMillis() < deadline) {
        if (peer == null)
          for (InetSocketAddress target : targets) {
            try {
              send(target, PROBE, 0, 0, null, 0, 0);
            } catch (IOException unreachable) {
              // An address this device cannot reach (IPv6 without IPv6 here); the others may.
            }
          }
        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
        try {
          socket.receive(packet);
        } catch (SocketTimeoutException e) {
          continue;
        }
        byte[] plain = open(packet);
        if (plain == null) continue; // not ours
        InetSocketAddress from = (InetSocketAddress) packet.getSocketAddress();
        if (plain[0] == PROBE) {
          send(from, PROBE_ACK, 0, 0, null, 0, 0);
          if (peer == null) peer = from;
          if (answered) break;
        } else if (plain[0] == PROBE_ACK) {
          peer = from;
          answered = true;
          // A last probe so the other side gets its answer too, then go.
          send(from, PROBE, 0, 0, null, 0, 0);
          break;
        }
      }
    } finally {
      socket.setSoTimeout(0);
    }
    android.util.Log.i("EmuGo-net", "punched through to " + peer);
    return peer != null;
  }

  // ---- Packets ----

  private void send(InetSocketAddress to, int type, int seq, int ack, byte[] data, int offset,
      int length) throws IOException {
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
    byte[] packet = new byte[12 + sealed.length];
    System.arraycopy(nonce, 0, packet, 0, 12);
    System.arraycopy(sealed, 0, packet, 12, sealed.length);
    socket.send(new DatagramPacket(packet, packet.length, to));
  }

  /** The plain packet, or null for anything not sealed with this key. */
  private byte[] open(DatagramPacket packet) {
    if (packet.getLength() < 12 + 16 + 9) return null;
    synchronized (opener) {
      try {
        opener.init(Cipher.DECRYPT_MODE, key,
            new GCMParameterSpec(128, packet.getData(), packet.getOffset(), 12));
        return opener.doFinal(packet.getData(), packet.getOffset() + 12, packet.getLength() - 12);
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
    byte[] buffer = new byte[2048];
    try {
      while (!closed) {
        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
        socket.receive(packet);
        byte[] plain = open(packet);
        if (plain == null) continue;
        // The other side's address may change (a router re-mapping); follow authentic packets.
        peer = (InetSocketAddress) packet.getSocketAddress();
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
      socket.close();
    }, "EmuGo-udp-close").start();
    synchronized (window) {
      window.notifyAll();
    }
  }
}
