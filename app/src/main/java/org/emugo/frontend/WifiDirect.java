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

  private android.content.SharedPreferences memory() {
    return context.getSharedPreferences("wifi_direct", Context.MODE_PRIVATE);
  }

  /** This device's group id. It stays, so that guests know the group again. */
  private String ownId() {
    String known = memory().getString("id", null);
    if (known != null) return known;
    SecureRandom random = new SecureRandom();
    String letters = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    StringBuilder id = new StringBuilder();
    for (int i = 0; i < 4; i++) id.append(letters.charAt(random.nextInt(letters.length())));
    memory().edit().putString("id", id.toString()).apply();
    return id.toString();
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
  /** Those with a group in use, in the whole app. */
  private static final java.util.Set<WifiDirect> inUse = new java.util.HashSet<>();
  /** The host's announcement. */
  private WifiP2pDnsSdServiceInfo announcement;

  WifiDirect(Context context) {
    this.context = context.getApplicationContext();
    manager = this.context.getSystemService(WifiP2pManager.class);
    channel = manager == null ? null : manager.initialize(this.context, Looper.getMainLooper(), null);
  }

  boolean available() {
    return channel != null;
  }

  /** Waits for Wi-Fi to be turned on; for the whole app, since there is one switch. */
  private static BroadcastReceiver wanted;

  static boolean on(Context context) {
    return context.getSystemService(android.net.wifi.WifiManager.class).isWifiEnabled();
  }

  /** Wi-Fi Direct needs Wi-Fi to be on, though no network. Runs then once it is. */
  static void whenOn(android.app.Activity activity, Runnable then) {
    stopWaiting(activity);
    android.util.Log.i("EmuGo-net", "Wi-Fi is off, waiting for it");
    wanted = new BroadcastReceiver() {
      @Override
      public void onReceive(Context c, Intent intent) {
        if (wanted != this
            || intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, 0)
                != WifiP2pManager.WIFI_P2P_STATE_ENABLED
            || !on(c))
          return;
        stopWaiting(c);
        if (!activity.isFinishing() && !activity.isDestroyed()) then.run();
      }
    };
    activity.getApplicationContext().registerReceiver(
        wanted, new IntentFilter(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION));
  }

  /** Android's switch for Wi-Fi; apps cannot turn it on themselves. */
  static void showSwitch(android.app.Activity activity) {
    for (String action : new String[] {android.provider.Settings.Panel.ACTION_WIFI,
             android.provider.Settings.ACTION_WIFI_SETTINGS})
      try {
        activity.startActivity(new Intent(action));
        return;
      } catch (android.content.ActivityNotFoundException ignored) {
      }
  }

  /** Whoever wanted Wi-Fi to be on does not any more. */
  static void stopWaiting(Context context) {
    if (wanted == null) return;
    try {
      context.getApplicationContext().unregisterReceiver(wanted);
    } catch (IllegalArgumentException ignored) {
    }
    wanted = null;
  }

  private static final WifiP2pManager.ActionListener IGNORE = new WifiP2pManager.ActionListener() {
    public void onSuccess() {}

    public void onFailure(int reason) {}
  };

  /** Host: makes the group and announces the game; done() is told whether it worked. */
  void host(String hostName, String game, String system, int port,
      java.util.function.Consumer<Boolean> done) {
    String id = ownId();
    // Wi-Fi Direct group names start with "DIRECT-" and two characters; ours with DIRECT-EG.
    String network = groupName(id, hostName);
    String passphrase = passphrase(id);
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
            setGrouped(true);
            Map<String, String> record = new HashMap<>();
            record.put("h", trim(hostName));
            record.put("g", trim(game));
            record.put("s", system);
            record.put("n", network);
            record.put("p", passphrase);
            record.put("o", String.valueOf(port));
            manager.clearLocalServices(channel, IGNORE);
            announcement = WifiP2pDnsSdServiceInfo.newInstance("EmuGo", SERVICE, record);
            announceAgain();
            done.accept(true);
          }

          public void onFailure(int reason) {
            done.accept(false);
          }
        });
      }
    });
  }

  /** Host: others can find the group, also again after sessionStarted(). */
  void announceAgain() {
    stopDiscovery();
    manager.addLocalService(channel, announcement, IGNORE);
    keepDiscoverable();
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
          memory().edit().putString(
              offer.device.toLowerCase(java.util.Locale.ROOT), offer.network).apply();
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
    Runnable search = rediscover;
    dropLeftover(() -> {
      if (rediscover == search) search.run(); // not stopped meanwhile
    });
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
          setGrouped(true);
          listener.onConnected(info.groupOwnerAddress, offer.port);
        });
      }
    };
    context.registerReceiver(
        receiver, new IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION));
    joinFinished = finished;
    joinTimeout = timeout;
    main.postDelayed(timeout, 20000);
    dropLeftover(() -> {
      if (!finished[0]) connect(config, finished, timeout, 1);
    });
  }

  private void setGrouped(boolean now) {
    grouped = now;
    if (now) inUse.add(this);
    else inUse.remove(this);
  }

  /**
   * An EmuGo! that was ended while it hosted leaves its group behind, and with that Android shows
   * no other host and joins none. Groups in use and those of other apps stay.
   */
  @SuppressLint("MissingPermission")
  private void dropLeftover(Runnable then) {
    manager.requestGroupInfo(channel, group -> {
      String name = group == null ? null : group.getNetworkName();
      if (name == null || !inUse.isEmpty() || !GROUP.matcher(name).matches()) {
        then.run();
        return;
      }
      android.util.Log.i("EmuGo-net", "removing a group left behind");
      manager.removeGroup(channel, new WifiP2pManager.ActionListener() {
        public void onSuccess() {
          then.run();
        }

        public void onFailure(int reason) {
          then.run();
        }
      });
    });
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
  /**
   * Android lets an app in front scan four times in two minutes and ignores the rest. A scan every
   * ten seconds left EmuGo! blind for most of that time, just when the host appeared.
   */
  private static final int SCANS = 4;
  private static final long SCAN_WINDOW = 121_000, SCAN_INTERVAL = 40_000, SCAN_GAP = 5_000,
                            FIRST_SCAN = 8_000;
  /** When the last scans were, for the whole app: Android counts them across screens, too. */
  private static final java.util.ArrayDeque<Long> scanTimes = new java.util.ArrayDeque<>();
  /** Group owners that Wi-Fi Direct itself sees right now, by address. */
  private final java.util.Set<String> owners = new java.util.HashSet<>();

  /** Scans now, or as soon as Android allows it. */
  private void scanSoon() {
    if (scans == null) return;
    main.removeCallbacks(scanner);
    long now = android.os.SystemClock.elapsedRealtime();
    while (!scanTimes.isEmpty() && now - scanTimes.peekFirst() > SCAN_WINDOW) scanTimes.pollFirst();
    long wait = scanTimes.isEmpty() ? 0 : scanTimes.peekLast() + SCAN_GAP - now;
    if (scanTimes.size() >= SCANS)
      wait = Math.max(wait, scanTimes.peekFirst() + SCAN_WINDOW + 1 - now);
    if (wait > 0) {
      main.postDelayed(scanner, wait);
      return;
    }
    scanTimes.addLast(now);
    try {
      context.getSystemService(android.net.wifi.WifiManager.class).startScan();
    } catch (Exception ignored) {
    }
    // Three in two minutes leave one for a host that appears in between.
    main.postDelayed(scanner, SCAN_INTERVAL);
  }

  /**
   * A group owner nearby is the sign of a host, and shows within seconds, as often as one likes.
   * Only a scan tells the group's name; read then takes the one it had the last time.
   */
  private void lookForOwners(Runnable read) {
    manager.requestPeers(channel, peers -> {
      if (scans == null || peers == null) return;
      java.util.Set<String> now = new java.util.HashSet<>();
      for (android.net.wifi.p2p.WifiP2pDevice device : peers.getDeviceList())
        if (device.isGroupOwner()) now.add(device.deviceAddress.toLowerCase(java.util.Locale.ROOT));
      boolean fresh = !owners.containsAll(now);
      owners.clear();
      owners.addAll(now);
      read.run();
      if (fresh) scanSoon();
    });
  }

  /** Finds hosts by their group name in ordinary Wi-Fi scans, which every device supports. */
  @SuppressLint("MissingPermission")
  private void scanForGroups(Map<String, Offer> offers, OffersListener listener) {
    android.net.wifi.WifiManager wifi = context.getSystemService(android.net.wifi.WifiManager.class);
    if (wifi == null) return;
    Runnable read = () -> {
      // The name of each group by the owner's address: what was known, then what was last seen.
      Map<String, String> groups = new HashMap<>();
      Map<String, Long> times = new HashMap<>();
      android.content.SharedPreferences memory = memory();
      for (String owner : owners) {
        String known = memory.getString(owner, null);
        if (known != null) groups.put(owner, known);
      }
      // Android keeps old results; a host that is gone may still be among them.
      long now = android.os.SystemClock.elapsedRealtime() * 1000;
      try {
        for (android.net.wifi.ScanResult result : wifi.getScanResults()) {
          if (result.BSSID == null) continue;
          String owner = result.BSSID.toLowerCase(java.util.Locale.ROOT);
          if (now - result.timestamp > 30_000_000L) continue;
          if (result.timestamp < times.getOrDefault(owner, 0L)) continue;
          String ssid = result.getWifiSsid() == null ? result.SSID : result.getWifiSsid().toString();
          if (ssid == null) continue;
          if (ssid.startsWith("\"") && ssid.endsWith("\"")) ssid = ssid.substring(1, ssid.length() - 1);
          if (!GROUP.matcher(ssid).matches()) continue;
          times.put(owner, result.timestamp);
          groups.put(owner, ssid);
          if (!ssid.equals(memory.getString(owner, null)))
            memory.edit().putString(owner, ssid).apply();
        }
      } catch (SecurityException ignored) {
      }
      // An announced game stays for as long as its device is there.
      boolean changed = offers.values().removeIf(offer -> !groups.containsValue(offer.network)
          && !owners.contains(offer.device.toLowerCase(java.util.Locale.ROOT)));
      for (String ssid : groups.values()) {
        java.util.regex.Matcher match = GROUP.matcher(ssid);
        if (offers.containsKey(ssid) || !match.matches()) continue;
        Offer offer = new Offer();
        offer.device = ssid;
        offer.hostName = match.group(2).isEmpty() ? "EmuGo!" : match.group(2);
        offer.network = ssid;
        offer.passphrase = passphrase(match.group(1));
        offer.port = PORT;
        offers.put(ssid, offer);
        changed = true;
      }
      if (changed) {
        android.util.Log.i("EmuGo-net", "nearby: " + offers.size() + ", seen " + owners.size()
            + " owners, " + times.size() + " in scans");
        listener.onOffers(new ArrayList<>(offers.values()));
      }
    };
    scans = new BroadcastReceiver() {
      @Override
      public void onReceive(Context c, Intent intent) {
        if (WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION.equals(intent.getAction())) {
          lookForOwners(read);
          return;
        }
        read.run();
        // The radio was busy, often with looking for Wi-Fi Direct devices.
        if (!intent.getBooleanExtra(android.net.wifi.WifiManager.EXTRA_RESULTS_UPDATED, true))
          scanSoon();
      }
    };
    IntentFilter events =
        new IntentFilter(android.net.wifi.WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
    events.addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION);
    context.registerReceiver(scans, events);
    owners.clear();
    read.run();
    scanner = this::scanSoon;
    lookForOwners(read);
    // Most hosts show without it, and opening this screen a few times must not use up the scans.
    main.postDelayed(scanner, FIRST_SCAN);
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
    setGrouped(false);
  }

  /** The permission Wi-Fi Direct needs on this Android version. */
  static String permission() {
    return android.os.Build.VERSION.SDK_INT >= 33 ? "android.permission.NEARBY_WIFI_DEVICES"
                                                  : android.Manifest.permission.ACCESS_FINE_LOCATION;
  }
}
