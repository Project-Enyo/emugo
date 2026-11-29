package org.emugo.frontend;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.function.Consumer;
import javax.net.ssl.SSLSocketFactory;

/** A small WebSocket client for text messages over wss://, enough to talk to Nostr relays. */
final class WebSocket {
  private final Socket socket;
  private final OutputStream out;
  private final DataInputStream in;
  private final SecureRandom random = new SecureRandom();
  private volatile boolean closed;

  /** Connects and upgrades (blocking); messages then go to the consumer on a reading thread. */
  WebSocket(String url, Consumer<String> messages, Runnable closedListener) throws IOException {
    URI uri = URI.create(url);
    String host = uri.getHost();
    int port = uri.getPort() > 0 ? uri.getPort() : 443;
    socket = SSLSocketFactory.getDefault().createSocket(host, port);
    socket.setSoTimeout(15000);
    out = socket.getOutputStream();
    in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
    byte[] nonce = new byte[16];
    random.nextBytes(nonce);
    String path = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
    String request = "GET " + path + " HTTP/1.1\r\nHost: " + host + "\r\nUpgrade: websocket\r\n"
        + "Connection: Upgrade\r\nSec-WebSocket-Key: "
        + android.util.Base64.encodeToString(nonce, android.util.Base64.NO_WRAP)
        + "\r\nSec-WebSocket-Version: 13\r\nUser-Agent: EmuGo\r\n\r\n";
    out.write(request.getBytes(StandardCharsets.US_ASCII));
    out.flush();
    String status = line();
    if (!status.contains(" 101")) throw new IOException("Relay refused: " + status);
    while (!line().isEmpty()) {
      // headers
    }
    socket.setSoTimeout(0);
    Thread reader = new Thread(() -> {
      try {
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        while (!closed) {
          int head = in.readUnsignedByte();
          int second = in.readUnsignedByte();
          boolean fin = (head & 0x80) != 0;
          int opcode = head & 0x0f;
          long length = second & 0x7f;
          if (length == 126) length = in.readUnsignedShort();
          else if (length == 127) length = in.readLong();
          if (length > (4 << 20)) throw new IOException("Frame too large");
          byte[] payload = new byte[(int) length];
          in.readFully(payload);
          if (opcode == 8) break;
          if (opcode == 9) {
            frame(10, payload);
            continue;
          }
          if (opcode == 1 || opcode == 0) {
            message.write(payload);
            if (fin) {
              messages.accept(new String(message.toByteArray(), StandardCharsets.UTF_8));
              message.reset();
            }
          }
        }
      } catch (IOException ignored) {
      }
      close();
      if (closedListener != null) closedListener.run();
    }, "EmuGo-relay");
    reader.setDaemon(true);
    reader.start();
  }

  private String line() throws IOException {
    StringBuilder text = new StringBuilder();
    int c;
    while ((c = in.read()) != -1) {
      if (c == '\n') break;
      if (c != '\r') text.append((char) c);
    }
    if (c == -1) throw new IOException("Relay closed");
    return text.toString();
  }

  void send(String text) {
    try {
      frame(1, text.getBytes(StandardCharsets.UTF_8));
    } catch (IOException e) {
      close();
    }
  }

  /** Client frames are always masked. */
  private synchronized void frame(int opcode, byte[] payload) throws IOException {
    if (closed) return;
    ByteArrayOutputStream frame = new ByteArrayOutputStream(payload.length + 14);
    frame.write(0x80 | opcode);
    if (payload.length < 126) {
      frame.write(0x80 | payload.length);
    } else if (payload.length < 65536) {
      frame.write(0x80 | 126);
      frame.write(payload.length >>> 8);
      frame.write(payload.length);
    } else {
      frame.write(0x80 | 127);
      for (int shift = 56; shift >= 0; shift -= 8) frame.write((int) ((long) payload.length >>> shift));
    }
    byte[] mask = new byte[4];
    random.nextBytes(mask);
    frame.write(mask);
    for (int i = 0; i < payload.length; i++) frame.write(payload[i] ^ mask[i & 3]);
    out.write(frame.toByteArray());
    out.flush();
  }

  /** Safe on any thread: closing TLS sends a last message, which the UI thread must not. */
  void close() {
    if (closed) return;
    closed = true;
    new Thread(() -> {
      try {
        socket.close();
      } catch (IOException ignored) {
      }
    }, "EmuGo-relay-close").start();
  }
}
