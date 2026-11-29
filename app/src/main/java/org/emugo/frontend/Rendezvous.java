package org.emugo.frontend;

import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Finding the other player for online play with nothing hosted by EmuGo!: both sides post short
 * messages to public Nostr relays under a room derived from the code. Relays pass them on but do
 * not keep them (ephemeral events). The content is encrypted with a key derived from the code, so
 * relays and anyone reading along only see noise; the key derivation is slow on purpose, which
 * makes trying all codes impractical.
 */
final class Rendezvous {
  static final String[] RELAYS = {
      "wss://relay.damus.io", "wss://nos.lol", "wss://relay.primal.net", "wss://relay.nostr.band",
      "wss://relay.snort.social", "wss://relay.nostr.net"};
  /** Ephemeral event kind (20000 to 29999: relays forward, never store). */
  private static final int KIND = 21470;

  interface Listener {
    /** A decrypted message from the other player, on a relay thread. */
    void onMessage(JSONObject message);
  }

  /** The room tag and the encryption key for a code (slow: a few hundred milliseconds). */
  static final class Secret {
    final String room;
    final byte[] key;

    Secret(String code) {
      try {
        PBEKeySpec spec = new PBEKeySpec(code.toCharArray(),
            "emugo-room-v1".getBytes(StandardCharsets.UTF_8), 200_000, 512);
        byte[] derived =
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        byte[] tag = new byte[32];
        key = new byte[32];
        System.arraycopy(derived, 0, tag, 0, 32);
        System.arraycopy(derived, 32, key, 0, 32);
        room = Schnorr.hex(tag);
      } catch (java.security.GeneralSecurityException e) {
        throw new IllegalStateException(e);
      }
    }
  }

  private final Secret secret;
  private final Listener listener;
  private final Schnorr identity = new Schnorr();
  private final String pubkey = Schnorr.hex(identity.publicKey);
  private final String subscription = "emugo" + new SecureRandom().nextInt(1_000_000);
  private final List<WebSocket> relays = new ArrayList<>();
  private final Set<String> seen = new HashSet<>();
  private final List<String> published = new ArrayList<>();
  private volatile boolean closed;

  Rendezvous(Secret secret, Listener listener) {
    this.secret = secret;
    this.listener = listener;
  }

  /** Connects to every relay in the background; messages arrive from any of them. */
  void open() {
    long since = System.currentTimeMillis() / 1000 - 60;
    for (String url : RELAYS) {
      new Thread(() -> {
        try {
          WebSocket relay = new WebSocket(url, this::received, null);
          synchronized (relays) {
            if (closed) {
              relay.close();
              return;
            }
            relays.add(relay);
            JSONObject filter = new JSONObject()
                                    .put("kinds", new JSONArray().put(KIND))
                                    .put("#t", new JSONArray().put(secret.room))
                                    .put("since", since);
            relay.send(new JSONArray().put("REQ").put(subscription).put(filter).toString());
            for (String event : published) relay.send(event);
          }
          android.util.Log.i("EmuGo-net", "relay " + url + " connected");
        } catch (Exception e) {
          android.util.Log.w("EmuGo-net", "relay " + url + ": " + e.getMessage());
        }
      }, "EmuGo-relay-connect").start();
    }
  }

  /** Posts an encrypted message to every relay, including ones that connect later. */
  void publish(JSONObject message) {
    try {
      String content = encrypt(message.toString().getBytes(StandardCharsets.UTF_8));
      long created = System.currentTimeMillis() / 1000;
      // NIP-01 event id: the hash of this exact serialization. Every value here is hex or
      // URL-safe Base64, so nothing needs escaping.
      String serialized = "[0,\"" + pubkey + "\"," + created + "," + KIND + ",[[\"t\",\""
          + secret.room + "\"]],\"" + content + "\"]";
      byte[] id = Schnorr.sha256(serialized.getBytes(StandardCharsets.UTF_8));
      JSONObject event = new JSONObject()
                             .put("id", Schnorr.hex(id))
                             .put("pubkey", pubkey)
                             .put("created_at", created)
                             .put("kind", KIND)
                             .put("tags", new JSONArray().put(new JSONArray().put("t").put(secret.room)))
                             .put("content", content)
                             .put("sig", Schnorr.hex(identity.sign(id)));
      String frame = new JSONArray().put("EVENT").put(event).toString();
      synchronized (relays) {
        published.add(frame);
        for (WebSocket relay : relays) relay.send(frame);
      }
    } catch (Exception e) {
      android.util.Log.w("EmuGo-net", "publish failed: " + e);
    }
  }

  private void received(String text) {
    try {
      JSONArray message = new JSONArray(text);
      if (!"EVENT".equals(message.optString(0))) return;
      JSONObject event = message.getJSONObject(2);
      if (pubkey.equals(event.optString("pubkey"))) return; // our own
      String id = event.optString("id");
      synchronized (seen) {
        if (!seen.add(id)) return; // the same event from another relay
      }
      byte[] plain = decrypt(event.getString("content"));
      if (plain == null) return; // someone else's room, or tampered
      listener.onMessage(new JSONObject(new String(plain, StandardCharsets.UTF_8)));
    } catch (Exception ignored) {
    }
  }

  private String encrypt(byte[] plain) throws java.security.GeneralSecurityException {
    byte[] nonce = new byte[12];
    new SecureRandom().nextBytes(nonce);
    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(secret.key, "AES"),
        new GCMParameterSpec(128, nonce));
    byte[] sealed = cipher.doFinal(plain);
    byte[] out = new byte[12 + sealed.length];
    System.arraycopy(nonce, 0, out, 0, 12);
    System.arraycopy(sealed, 0, out, 12, sealed.length);
    return Base64.encodeToString(out, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
  }

  private byte[] decrypt(String content) {
    try {
      byte[] data = Base64.decode(content, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
      if (data.length < 28) return null;
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(secret.key, "AES"),
          new GCMParameterSpec(128, data, 0, 12));
      return cipher.doFinal(data, 12, data.length - 12);
    } catch (Exception e) {
      return null;
    }
  }

  void close() {
    synchronized (relays) {
      closed = true;
      for (WebSocket relay : relays) relay.close();
      relays.clear();
    }
  }
}
