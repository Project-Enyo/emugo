package org.emugo.frontend;

import android.os.Handler;
import android.os.Looper;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Online play with a code, nothing hosted by EmuGo!: the host shows a code of eight button
 * presses, the guest enters it. Both meet through {@link Rendezvous}, swap addresses and punch a
 * direct {@link UdpLink}. A code is valid for ten minutes and for one player.
 */
final class Online {
  /** The buttons a code is made of, by their Nintendo names; index = digit. */
  static final String[] SYMBOLS = {"A", "B", "X", "Y", "UP", "DOWN", "LEFT", "RIGHT", "L", "R"};
  static final int LENGTH = 8;

  /** The place of a button in SYMBOLS, or -1. */
  static int symbol(int key) {
    switch (key) {
      case android.view.KeyEvent.KEYCODE_BUTTON_A: return 0;
      case android.view.KeyEvent.KEYCODE_BUTTON_B: return 1;
      case android.view.KeyEvent.KEYCODE_BUTTON_X: return 2;
      case android.view.KeyEvent.KEYCODE_BUTTON_Y: return 3;
      case android.view.KeyEvent.KEYCODE_DPAD_UP: return 4;
      case android.view.KeyEvent.KEYCODE_DPAD_DOWN: return 5;
      case android.view.KeyEvent.KEYCODE_DPAD_LEFT: return 6;
      case android.view.KeyEvent.KEYCODE_DPAD_RIGHT: return 7;
      case android.view.KeyEvent.KEYCODE_BUTTON_L1: return 8;
      case android.view.KeyEvent.KEYCODE_BUTTON_R1: return 9;
      default: return -1;
    }
  }

  static final long VALID_MS = 10 * 60 * 1000;
  /** Long enough for port guessing when one side is on mobile data. */
  private static final long PUNCH_MS = 20000;

  interface Linked {
    /** A punched, running link to the other device; on a background thread. */
    void onLink(UdpLink link, String peerName);
  }

  private final Handler main = new Handler(Looper.getMainLooper());
  private volatile Rendezvous rendezvous;
  private volatile boolean stopped;

  /** A new random code as digits, one per button. */
  static String newCode() {
    SecureRandom random = new SecureRandom();
    StringBuilder code = new StringBuilder();
    for (int i = 0; i < LENGTH; i++) code.append(random.nextInt(SYMBOLS.length));
    return code.toString();
  }

  private static JSONArray json(List<String> values) {
    JSONArray out = new JSONArray();
    for (String value : values) out.put(value);
    return out;
  }

  private static List<String> list(JSONArray values) {
    List<String> out = new ArrayList<>();
    for (int i = 0; values != null && i < values.length(); i++) out.add(values.optString(i));
    return out;
  }

  /**
   * Host: answers players who enter the code until stop(). ready() runs on the main thread once
   * the relays are being contacted; each player who gets through arrives at linked().
   */
  static Online host(String code, String myName, Runnable ready, Linked linked) {
    Online online = new Online();
    new Thread(() -> {
      Rendezvous.Secret secret = new Rendezvous.Secret(code);
      if (online.stopped) return;
      java.util.Set<String> answered = new java.util.HashSet<>();
      online.rendezvous = new Rendezvous(secret, message -> {
        if (online.stopped || !"join".equals(message.optString("r"))) return;
        String request = message.optString("id");
        // The guest asks again every few seconds until it hears back; punch once per guest.
        synchronized (answered) {
          if (!answered.add(request)) return;
        }
        String guest = message.optString("n", "?");
        List<String> theirs = list(message.optJSONArray("c"));
        // Each player gets a fresh socket, so one who gives up does not block the next.
        new Thread(() -> {
          try {
            UdpLink link = new UdpLink(secret.key);
            List<String> mine = link.candidates();
            online.rendezvous.publish(new JSONObject()
                                          .put("r", "host")
                                          .put("to", request)
                                          .put("n", myName)
                                          .put("c", json(mine))
                                          .put("p", link.publicCandidate())
                                          .put("nat", link.nat()));
            if (!online.stopped
                && link.punch(theirs, message.optString("p", null),
                    message.optString("nat", UdpLink.UNKNOWN), PUNCH_MS)) {
              link.start();
              linked.onLink(link, guest);
            } else {
              link.close();
            }
          } catch (Exception e) {
            android.util.Log.w("EmuGo-net", "online host: " + e);
          }
        }, "EmuGo-punch").start();
      });
      online.rendezvous.open();
      online.main.post(ready);
    }, "EmuGo-online").start();
    return online;
  }

  /** Guest: finds the game with this code; failed() runs on the main thread if it does not. */
  static Online join(String code, String myName, Linked linked, Runnable failed) {
    Online online = new Online();
    new Thread(() -> {
      try {
        Rendezvous.Secret secret = new Rendezvous.Secret(code);
        UdpLink link = new UdpLink(secret.key);
        List<String> mine = link.candidates();
        String request = Long.toHexString(new SecureRandom().nextLong());
        Object answered = new Object();
        JSONObject[] answer = {null};
        online.rendezvous = new Rendezvous(secret, message -> {
          if ("host".equals(message.optString("r")) && request.equals(message.optString("to")))
            synchronized (answered) {
              if (answer[0] == null) answer[0] = message;
              answered.notifyAll();
            }
        });
        online.rendezvous.open();
        JSONObject join = new JSONObject()
                              .put("r", "join")
                              .put("id", request)
                              .put("n", myName)
                              .put("c", json(mine))
                              .put("p", link.publicCandidate())
                              .put("nat", link.nat());
        long deadline = System.currentTimeMillis() + 25000;
        synchronized (answered) {
          // Asked again every few seconds: relays only pass messages on to those listening.
          while (answer[0] == null && !online.stopped && System.currentTimeMillis() < deadline) {
            online.rendezvous.publish(join);
            answered.wait(3000);
          }
        }
        if (answer[0] != null && !online.stopped
            && link.punch(list(answer[0].optJSONArray("c")), answer[0].optString("p", null),
                answer[0].optString("nat", UdpLink.UNKNOWN), PUNCH_MS)) {
          link.start();
          online.closeRendezvous();
          linked.onLink(link, answer[0].optString("n", "?"));
          return;
        }
        link.close();
      } catch (Exception e) {
        android.util.Log.w("EmuGo-net", "online join: " + e);
      }
      online.closeRendezvous();
      if (!online.stopped) online.main.post(failed);
    }, "EmuGo-online").start();
    return online;
  }

  private void closeRendezvous() {
    Rendezvous r = rendezvous;
    if (r != null) r.close();
  }

  void stop() {
    stopped = true;
    closeRendezvous();
  }
}
