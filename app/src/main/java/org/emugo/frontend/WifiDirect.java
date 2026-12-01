package org.emugo.frontend;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.wifi.p2p.WifiP2pConfig;
import android.net.wifi.p2p.WifiP2pInfo;
import android.net.wifi.p2p.WifiP2pManager;
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceInfo;
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceRequest;
import android.os.Handler;
import android.os.Looper;
import java.net.InetAddress;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Wi-Fi Direct for playing together without a router. The host makes its own group with a
 * generated name and passphrase and announces it, with the game, over DNS-SD. Guests see it in
 * Join a game and connect with those credentials, so neither side has to accept a system dialog.
 * Anyone nearby could connect; the host still lets each player in.
 */
@SuppressLint("MissingPermission") // callers ask for the nearby devices / location permission
final class WifiDirect {
  static final String SERVICE = "_emugo._tcp";
  /** The host listens here; fixed, because the group name has no room for it. */
  static final int PORT = 47240;
  private static final String PREFIX = "DIRECT-EG";
  private static final java.util.regex.Pattern GROUP =
      java.util.regex.Pattern.compile("^DIRECT-EG([A-Z0-9]{4})-(.*)$");

  /**
   * The group's passphrase, derived from its id. Group owners on some devices (the Mangmi Air X)
   * never answer service discovery, so a guest must be able to join from the group name alone.
   * Anyone with EmuGo! nearby can work it out, as before from the announcement; the host still
   * lets each player in.
   */
  static String passphrase(String id) {
    try {
      byte[] hash = java.security.MessageDigest.getInstance("SHA-256")
                        .digest(("emugo-wifi-direct:" + id).getBytes("UTF-8"));
      StringBuilder out = new StringBuilder();
      for (int i = 0; i < 10; i++) out.append(String.format(java.util.Locale.ROOT, "%02x", hash[i]));
      return out.toString();
    } catch (Exception e) {
      return "emugo-" + id + "-play";
    }
  }

  /** A host name that fits the rest of a group name (32 bytes in all), in plain ASCII. */
  private static String groupName(String id, String hostName) {
    String safe = hostName == null ? "" : hostName.replaceAll("[^A-Za-z0-9 ._'-]", "").trim();
    String name = PREFIX + id + "-" + safe;
    return name.length() > 32 ? name.substring(0, 32).trim() : name;
  }

  /** A game announced nearby. */
  static final class Offer {
    String device, hostName, game, system, network, passphrase;
    int port;
  }

  interface OffersListener {
    void onOffers(List<Offer> offers);
  }

  interface ConnectListener {
    void onConnected(InetAddress host, int port);

    void onFailed();
  }

  private final Context context;
  private final WifiP2pManager manager;
  private final WifiP2pManager.Channel channel;
  private final Handler main = new Handler(Looper.getMainLooper());
  private BroadcastReceiver receiver;
  private Runnable rediscover;
  private boolean grouped;

  WifiDirect(Context context) {
    this.context = context.getApplicationContext();
    manager = this.context.getSystemService(WifiP2pManager.class);
    channel = manager == null ? null : manager.initialize(this.context, Looper.getMainLooper(), null);
  }

  boolean available() {
    return channel != null;
  }

  private static final WifiP2pManager.ActionListener IGNORE = new WifiP2pManager.ActionListener() {
    public void onSuccess() {}

    public void onFailure(int reason) {}
  };

  /** Host: makes the group and announces the game; done() is told whether it worked. */
  void host(String hostName, String game, String system, int port,
      java.util.function.Consumer<Boolean> done) {
    SecureRandom random = new SecureRandom();
    String letters = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    StringBuilder id = new StringBuilder();
    for (int i = 0; i < 4; i++) id.append(letters.charAt(random.nextInt(letters.length())));
    // Wi-Fi Direct group names start with "DIRECT-" and two characters; ours with DIRECT-EG.
    String network = groupName(id.toString(), hostName);
    String passphrase = passphrase(id.toString());
    // 2.4 GHz: discovery runs on the 2.4 GHz social channels, and many devices never look for a
    // group owner on 5 GHz (the Mangmi Air X picked channel 36 and the Pixel never found it).
    // On the channel of the Wi-Fi network this device is on: a radio that serves a network and
    // a group on different channels keeps switching between them, which adds up to half a
    // second of latency. A guest on the same network then needs no switching either.
    int frequency = currentFrequency();
    WifiP2pConfig.Builder builder = new WifiP2pConfig.Builder()
                                        .setNetworkName(network)
                                        .setPassphrase(passphrase)
                                        .enablePersistentMode(false);
    if (frequency > 0) builder.setGroupOperatingFrequency(frequency);
    else builder.setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_2GHZ);
    WifiP2pConfig config = builder.build();
    android.util.Log.i("EmuGo-net", "hosting on " + (frequency > 0 ? frequency + " MHz" : "2.4 GHz"));
    manager.removeGroup(channel, new WifiP2pManager.ActionListener() {
      public void onSuccess() {
        create();
      }

      public void onFailure(int reason) {
        create();
      }

      private void create() {
        manager.createGroup(channel, config, new WifiP2pManager.ActionListener() {
          public void onSuccess() {
            grouped = true;
            Map<String, String> record = new HashMap<>();
            record.put("h", trim(hostName));
            record.put("g", trim(game));
            record.put("s", system);
            record.put("n", network);
            record.put("p", passphrase);
            record.put("o", String.valueOf(port));
            manager.clearLocalServices(channel, IGNORE);
            manager.addLocalService(channel,
                WifiP2pDnsSdServiceInfo.newInstance("EmuGo", SERVICE, record), IGNORE);
            keepDiscoverable();
            done.accept(true);
          }

          public void onFailure(int reason) {
            done.accept(false);
          }
        });
      }
    });
  }

  /** The frequency of the Wi-Fi network this device is connected to, or 0. */
  @SuppressWarnings("deprecation")
  private int currentFrequency() {
    try {
      android.net.wifi.WifiManager wifi =
          context.getSystemService(android.net.wifi.WifiManager.class);
      android.net.wifi.WifiInfo info = wifi == null ? null : wifi.getConnectionInfo();
      int frequency = info == null ? -1 : info.getFrequency();
      // DFS channels (5260 to 5720 MHz) may not be allowed for a group owner.
      if (frequency >= 5260 && frequency <= 5720) return 0;
      return frequency > 2000 ? frequency : 0;
    } catch (Exception e) {
      return 0;
    }
  }

  // TXT records are small; long titles are cut.
  private static String trim(String value) {
    return value == null ? "" : value.length() > 60 ? value.substring(0, 60) : value;
  }

  /** The host has to keep discovery running to answer service requests. */
  private void keepDiscoverable() {
    rediscover = new Runnable() {
      public void run() {
        manager.discoverPeers(channel, IGNORE);
        main.postDelayed(this, 20000);
      }
    };
    rediscover.run();
  }

  /** Guest: looks for announced games until stop(); the list is replaced on every change. */
  void browse(OffersListener listener) {
    Map<String, Offer> offers = new HashMap<>();
    scanForGroups(offers, listener);
    manager.setDnsSdResponseListeners(channel, (name, type, device) -> {},
        (domain, record, device) -> {
          if (!domain.toLowerCase(java.util.Locale.ROOT).contains("_emugo")) return;
          Offer offer = new Offer();
          offer.device = device.deviceAddress;
          offer.hostName = record.getOrDefault("h", device.deviceName);
          offer.game = record.get("g");
          offer.system = record.get("s");
          offer.network = record.get("n");
          offer.passphrase = record.get("p");
          try {
            offer.port = Integer.parseInt(record.getOrDefault("o", "0"));
          } catch (NumberFormatException e) {
            return;
          }
          if (offer.network == null || offer.passphrase == null || offer.port == 0) return;
          offers.put(offer.network, offer); // replaces the scan's entry: this one has the game
          listener.onOffers(new ArrayList<>(offers.values()));
        });
    manager.clearServiceRequests(channel, IGNORE);
    manager.addServiceRequest(channel, WifiP2pDnsSdServiceRequest.newInstance(SERVICE), IGNORE);
    rediscover = new Runnable() {
      public void run() {
        manager.discoverServices(channel, IGNORE);
        main.postDelayed(this, 12000);
      }
    };
    rediscover.run();
  }

  /** The join in progress: done, and its give-up timer. */
  private boolean[] joinFinished;
  private Runnable joinTimeout;

  /**
   * Ends a join still in progress without telling its listener. A cancelled join's timer once
   * fired 20 s later, in the middle of the next join's game, and tore its connection down.
   */
  private void abandonJoin() {
    if (joinFinished != null) joinFinished[0] = true;
    if (joinTimeout != null) main.removeCallbacks(joinTimeout);
    joinFinished = null;
    joinTimeout = null;
  }

  /** Guest: joins the host's group and reports its address once connected. */
  void join(Offer offer, ConnectListener listener) {
    abandonJoin();
    stopDiscovery();
    WifiP2pConfig config = new WifiP2pConfig.Builder()
                               .setNetworkName(offer.network)
                               .setPassphrase(offer.passphrase)
                               .enablePersistentMode(false)
                               .build();
    boolean[] finished = {false};
    Runnable timeout = () -> {
      if (finished[0]) return;
      finished[0] = true;
      unregister();
      listener.onFailed();
    };
    receiver = new BroadcastReceiver() {
      @Override
      public void onReceive(Context c, Intent intent) {
        manager.requestConnectionInfo(channel, (WifiP2pInfo info) -> {
          if (finished[0] || info == null || !info.groupFormed || info.groupOwnerAddress == null)
            return;
          finished[0] = true;
          main.removeCallbacks(timeout);
          unregister();
          grouped = true;
          listener.onConnected(info.groupOwnerAddress, offer.port);
        });
      }
    };
    context.registerReceiver(
        receiver, new IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION));
    joinFinished = finished;
    joinTimeout = timeout;
    connect(config, finished, timeout, 1);
    main.postDelayed(timeout, 20000);
  }

  /**
   * The first connect often fails with BUSY while the discovery just stopped is still winding
   * down, or a stale invitation is pending; it is retried twice before the join gives up.
   */
  private void connect(WifiP2pConfig config, boolean[] finished, Runnable timeout, int attempt) {
    manager.connect(channel, config, new WifiP2pManager.ActionListener() {
      public void onSuccess() {}

      public void onFailure(int reason) {
        android.util.Log.w("EmuGo-net", "p2p connect attempt " + attempt + " failed: " + reason);
        if (finished[0]) return;
        if (attempt >= 3) {
          main.post(timeout);
          return;
        }
        manager.cancelConnect(channel, null);
        main.postDelayed(() -> {
          if (!finished[0]) connect(config, finished, timeout, attempt + 1);
        }, 1500);
      }
    });
  }

  private BroadcastReceiver scans;

  /** Finds hosts by their group name in ordinary Wi-Fi scans, which every device supports. */
  @SuppressLint("MissingPermission")
  private void scanForGroups(Map<String, Offer> offers, OffersListener listener) {
    android.net.wifi.WifiManager wifi = context.getSystemService(android.net.wifi.WifiManager.class);
    if (wifi == null) return;
    Runnable read = () -> {
      boolean changed = false;
      java.util.Set<String> seen = new java.util.HashSet<>();
      // Android keeps old results; a host that restarted has a new group name by now.
      long now = android.os.SystemClock.elapsedRealtime() * 1000;
      try {
        for (android.net.wifi.ScanResult result : wifi.getScanResults()) {
          if (now - result.timestamp > 30_000_000L) continue;
          String ssid = result.getWifiSsid() == null ? result.SSID : result.getWifiSsid().toString();
          if (ssid == null) continue;
          if (ssid.startsWith("\"") && ssid.endsWith("\"")) ssid = ssid.substring(1, ssid.length() - 1);
          java.util.regex.Matcher match = GROUP.matcher(ssid);
          if (!match.matches()) continue;
          seen.add(ssid);
          Offer offer = offers.get(ssid);
          if (offer != null) continue;
          offer = new Offer();
          offer.device = ssid;
          offer.hostName = match.group(2).isEmpty() ? "EmuGo!" : match.group(2);
          offer.network = ssid;
          offer.passphrase = passphrase(match.group(1));
          offer.port = PORT;
          offers.put(ssid, offer);
          changed = true;
        }
      } catch (SecurityException ignored) {
      }
      if (offers.keySet().retainAll(seen)) changed = true;
      if (changed) listener.onOffers(new ArrayList<>(offers.values()));
    };
    scans = new BroadcastReceiver() {
      @Override
      public void onReceive(Context c, Intent intent) {
        read.run();
      }
    };
    context.registerReceiver(
        scans, new IntentFilter(android.net.wifi.WifiManager.SCAN_RESULTS_AVAILABLE_ACTION));
    read.run();
    Runnable scan = new Runnable() {
      public void run() {
        if (scans == null) return;
        try {
          wifi.startScan(); // throttled by Android to a few per minute; results still arrive
        } catch (Exception ignored) {
        }
        main.postDelayed(this, 10000);
      }
    };
    scanner = scan;
    scan.run();
  }

  private Runnable scanner;

  private void unregister() {
    if (receiver == null) return;
    try {
      context.unregisterReceiver(receiver);
    } catch (IllegalArgumentException ignored) {
    }
    receiver = null;
  }

  private void stopDiscovery() {
    if (rediscover != null) main.removeCallbacks(rediscover);
    rediscover = null;
    if (scanner != null) main.removeCallbacks(scanner);
    scanner = null;
    if (scans != null) {
      try {
        context.unregisterReceiver(scans);
      } catch (IllegalArgumentException ignored) {
      }
      scans = null;
    }
    manager.stopPeerDiscovery(channel, IGNORE);
  }

  /**
   * Host, once the other player is in: no more discovery. It makes the radio hop between the
   * Wi-Fi Direct channels every few seconds, and the group goes quiet meanwhile: the game waits
   * up to 200 ms for input each time. The group itself stays up.
   */
  void sessionStarted() {
    stopDiscovery();
    manager.clearLocalServices(channel, IGNORE);
    android.util.Log.i("EmuGo-net", "discovery stopped for the session");
  }

  /** Ends hosting or joining and leaves the group. */
  void stop() {
    abandonJoin();
    stopDiscovery();
    unregister();
    manager.clearLocalServices(channel, IGNORE);
    manager.clearServiceRequests(channel, IGNORE);
    if (grouped) manager.removeGroup(channel, IGNORE);
    grouped = false;
  }

  /** The permission Wi-Fi Direct needs on this Android version. */
  static String permission() {
    return android.os.Build.VERSION.SDK_INT >= 33 ? "android.permission.NEARBY_WIFI_DEVICES"
                                                  : android.Manifest.permission.ACCESS_FINE_LOCATION;
  }
}
