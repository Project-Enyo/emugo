package org.emugo.frontend;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.media.*;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.util.ArrayList;
import java.util.Locale;
import java.util.zip.*;
import org.emugo.shared.Rumble;

public final class CoreActivity extends Activity {
  static {
    System.loadLibrary("emugo");
  }
  static native String nativeRun(
      CoreActivity owner, String core, String rom, String work, String saves, boolean autoStates);
  static native void nativeStop();
  static native void nativeLinkStart(boolean host);
  static native void nativeNetTiming(int rttMs, int latencyDiffMs);
  static native void nativeLinkStop();
  static native void nativeLinkPacket(byte[] data);
  private static final Object CORE_LOCK = new Object();
  /** Game Boy link play runs two linked Game Boys in this core, in lockstep like a console. */
  static final String DUAL_CORE = "tgbdual";
  /** Wi-Fi Direct group handed to the restarted game of a host. */
  private static WifiDirect handedWifi;
  static native void nativePause(boolean value);
  static native void nativeButtons(int port, int bits);
  static native void nativeAutoStates(boolean value);
  static native void nativeSetVariable(String key, String value);
  /** Core options this game runs with; a network guest must run with the same. */
  private final java.util.Map<String, String> coreOptions = new java.util.LinkedHashMap<>();
  private void setOption(String key, String value) {
    coreOptions.put(key, value);
    nativeSetVariable(key, value);
  }
  static native void nativeAxes(int port, int leftX, int leftY, int rightX, int rightY);
  static native void nativeNetRemote(int frame, int buttons, int lx, int ly, int rx, int ry);
  /** Serves fd under path through the VFS; returns the host's duplicate of fd, or -1. */
  static native int nativeMapFile(String path, int fd);
  static native void nativePointer(int x, int y, boolean pressed);
  static native void nativeClearFiles();
  static native void nativeFlush();
  static native void nativeSaveState();
  /** Runs a state command on the core thread; see Command in core.cpp. */
  static native void nativeCommand(int kind, String path, int index);
  static native void nativeRewind(boolean enabled);
  private static final int SAVE_SLOT = 1, LOAD_SLOT = 2, UNDO_LOAD = 3, REWIND_OPEN = 4,
                           REWIND_SEEK = 5, REWIND_RESUME = 6, REWIND_CANCEL = 7, NET_HOST = 8,
                           NET_GUEST = 9, NET_STOP = 10, NET_RESYNC_SAVE = 11,
                           NET_RESYNC_LOAD = 12, RELOAD = 13;
  /** The link cable's port, one of the 56400 to 56420 Gambatte offers; the host is the server. */
  private String linkPort = "56400";

  /**
   * A free port for the cable's server. One from an earlier session can still be taken: Gambatte
   * releases it only when the core shuts down completely, not when a game reloads.
   */
  private static String freeLinkPort() {
    for (int port = 56400; port <= 56420; port++) {
      try (java.net.ServerSocket probe = new java.net.ServerSocket()) {
        probe.setReuseAddress(false);
        probe.bind(new java.net.InetSocketAddress(port));
        return String.valueOf(port);
      } catch (IOException taken) {
      }
    }
    return "56400";
  }
  private final java.util.concurrent.ExecutorService saveSync =
      java.util.concurrent.Executors.newSingleThreadExecutor();
  private FrameView frame;
  private PocketDialog.Builder pauseMenu;
  private TheGamesDb pauseScraper;
  private IiDb pauseIiDb;
  private Dialog pauseDialog;
  private Runnable pauseBack;
  private AudioTrack audio;
  /** PS1 only, set per game in the pause menu. */
  private boolean swapCrossCircle, swapSquareTriangle;
  // Pressed buttons per player: from keys, and from hats, sticks and analog triggers.
  private final int[] keyBits = new int[2], hatBits = new int[2];
  private final Players players = new Players(this::onPlayerTwo);
  private boolean firstHeld, secondHeld, comboTriggered, menuShown;
  private volatile boolean paused;
  // Play time: counted while the core runs unpaused with EmuGo! in front.
  private long playSince;
  private boolean inForeground;
  private Rumble rumble, rumbleTwo;
  // Network play. net is set while a session runs (host: from the join on; guest: always).
  private volatile NetSession net;
  private boolean guest;
  /** A host whose game restarted with the two-Game-Boy core for a session. */
  private boolean relaunchedHost;
  /**
   * Two linked GBAs in one core: in a session each device shows its own player's system, on one
   * device (dualLocal) both sit side by side for two controllers.
   */
  private boolean dualGba, dualLocal;
  /**
   * A GBA game played alone, on the two-GBA core's solo mode: it notices a game waiting on its
   * link screen, and a session can carry the running game over.
   */
  private boolean soloGba;
  /** A game waiting for a link cable opened the link menu; it plays on underneath. */
  private boolean linkMenuShown;
  /** Runs once the running game's state is written for a link session to carry it over. */
  private Runnable afterCarryState;
  /** The game's last link request: 1 for a GBA with its own cartridge, 2 for one without. */
  private int linkRequestKind;
  private static final int LINK_CARTRIDGE = 1, LINK_NO_CARTRIDGE = 2, LINK_WIRELESS = 3;
  /** Chosen in Play together: player 2's GBA starts without a cartridge (single-pak games). */
  private boolean singlePakChoice;
  /**
   * A two-GBA guest's own save: it goes into the guest's GBA and is written back to this stem in
   * ROMs/emugo/saves, the guest's only save that is ever written. Null: nothing is kept.
   */
  private String ownSaveStem;
  private FileOutputStream guestRom;
  /** A link cable session (Game Boy): each device runs its own game. */
  private boolean link;
  /**
   * A guest that plays in a scratch folder, saving nothing: always in lockstep sessions, and in
   * link sessions with a borrowed game. A guest with its own game keeps its own saves.
   */
  private boolean scratch;
  private final java.util.concurrent.CountDownLatch linkGo = new java.util.concurrent.CountDownLatch(1);
  private WifiDirect wifi;
  private java.net.ServerSocket server;
  private NetGame netGame;
  private File loadedRom, runningCore;
  private TextView netStatus;
  private boolean netPlaying;
  private SuspendPoints suspendPoints;
  private boolean undoAvailable;
  // Waiting for the core: the suspend point being saved and its screenshot.
  private int savingSlot;
  private Bitmap savingShot;
  // Rewind timeline (main thread).
  private RewindOverlay rewindOverlay;
  private boolean rewindOpen, rewindReady;
  private int rewindSteps, rewindPosition, rewindDirection;
  private float secondsPerStep;
  private boolean zlKey, zrKey, zlAxis, zrAxis;
  private int repeatCount;
  private final Runnable rewindRepeat = new Runnable() {
    public void run() {
      if (!rewindOpen || rewindDirection == 0) return;
      stepRewind(rewindDirection);
      repeatCount++;
      main.postDelayed(this, repeatCount < 6 ? 120 : 45);
    }
  };
  // Set when the screen locked or the app left the foreground: the pause menu opens on return.
  private boolean pausedInBackground;
  private volatile boolean coreRunning;
  private int firstKey, secondKey;
  private Library library;
  private String gameTitle;
  private String fileTitle;
  private String saveStem;
  private volatile boolean autoStates;
  private File work;
  /** Where the core writes save files of its own: work/saves for ownSaves systems. */
  private File saves;
  private Library.SystemInfo info;
  private final Handler main = new Handler(Looper.getMainLooper());
  private String system;
  private boolean analogSystem;
  private Banner raPopup;
  private long playStarted;
  private String raGameImage;
  /** For Discord while there is no picture from RetroAchievements. */
  private String coverLink;
  private int raGameId;
  private final Runnable presenceTicker = new Runnable() {
    public void run() {
      updatePresence();
      main.postDelayed(this, 30000);
    }
  };
  private final RaBridge.Listener raListener = this::onRaEvent;
  private volatile boolean raActive;
  /** The two buttons that open the game menu together. */
  static int[] menuKeys(Library library) {
    String combo = library.get("menuCombo", "Start + Select");
    if (combo.equals("L3 + R3"))
      return new int[] {KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR};
    return new int[] {KeyEvent.KEYCODE_BUTTON_SELECT,
        combo.equals("Select + X") ? KeyEvent.KEYCODE_BUTTON_X : KeyEvent.KEYCODE_BUTTON_START};
  }

  /** The newest game screen of this process; it may be finishing. */
  static CoreActivity latest;

  /** Another game is about to start: saves and ends this one, as "Return to library" does. */
  void endForAnother() {
    closePauseMenu(false);
    setPaused(true);
    NetSession session = net;
    if (session != null) session.leave();
    nativeFlush();
    nativeStop();
    finish();
  }

  static void start(Activity from, Library.Game game) {
    Intent i = new Intent(from, CoreActivity.class);
    i.putExtra("uri", game.uri.toString());
    i.putExtra("core", game.system.core);
    i.putExtra("system", game.system.folder);
    i.putExtra("systemName", game.system.name);
    i.putExtra("title", game.title);
    i.putExtra("fileTitle", game.fileTitle);
    i.putExtra("saveStem", game.saveStem);
    // A task of its own, so the Home button cannot clear the game away; see GameTask.
    i.addFlags(GameTask.FLAGS);
    GameTask.endRunning(from);
    // No slide animation into the game; finish() does the same on the way out.
    from.startActivity(i, LaunchDisplay.prepare(from, i));
  }
  @Override
  public void finish() {
    super.finish();
    if (Build.VERSION.SDK_INT < 34) overridePendingTransition(0, 0);
  }
  @Override
  protected void attachBaseContext(android.content.Context base) {
    super.attachBaseContext(L10n.wrap(base));
  }
  @Override
  public void onCreate(Bundle state) {
    super.onCreate(state);
    latest = this;
    org.emugo.shared.Splash.skip(this);
    if (Build.VERSION.SDK_INT >= 34) overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    getWindow().getDecorView().setSystemUiVisibility(5894 | 1024 | 512);
    library = new Library(this);
    main.post(this::preparePauseArtwork);
    Brightness.apply(this, getWindow());
    gameTitle = getIntent().getStringExtra("title");
    fileTitle = getIntent().getStringExtra("fileTitle");
    if (fileTitle == null) fileTitle = gameTitle;
    system = getIntent().getStringExtra("system");
    analogSystem = "n64".equals(system);
    saveStem = getIntent().getStringExtra("saveStem");
    guest = getIntent().getBooleanExtra("netGuest", false);
    relaunchedHost = getIntent().getBooleanExtra("netHost", false);
    if (relaunchedHost) {
      net = NetSession.current;
      if (net == null || net.closed()) {
        finish();
        return;
      }
      // Letting the guest in led straight here, so the session starts reading now.
      net.setInputs(CoreActivity::nativeNetRemote);
      net.start(netListener);
      for (int i = 0; i < 3; i++) main.postDelayed(net::ping, 150L * i);
      wifi = handedWifi;
      handedWifi = null;
      if (wifi != null) wifi.sessionStarted();
    }
    dualGba = NetGame.DUAL_GBA_CORE.equals(getIntent().getStringExtra("core"));
    dualLocal = dualGba && getIntent().getBooleanExtra("dualLocal", false);
    soloGba = "gba".equals(system) && !dualGba && !guest && !relaunchedHost;
    ownSaveStem = dualGba ? getIntent().getStringExtra("dualOwnSaveStem") : null;
    link = guest && getIntent().getBooleanExtra("netLink", false);
    scratch = guest && !(link && getIntent().getBooleanExtra("netOwnGame", false))
        || relaunchedHost && DUAL_CORE.equals(getIntent().getStringExtra("core"));
    if (guest) {
      net = NetSession.current;
      if (net == null || net.closed()) {
        finish();
        return;
      }
      net.setListener(netListener);
      net.setInputs(CoreActivity::nativeNetRemote);
    }
    autoStates = library.autoStates(Library.gameKey(system, saveStem));
    readButtonSwaps();
    int[] menuKeys = menuKeys(library);
    firstKey = menuKeys[0];
    secondKey = menuKeys[1];
    playStarted = System.currentTimeMillis();
    updatePresence();
    Library.Game shown = currentGame();
    if (shown != null && !guest) DiscordPresence.findCover(shown, link -> {
      coverLink = link;
      if (!isFinishing() && !isDestroyed()) updatePresence();
    });
    setPaused(false); // a pause left over from the previous game
    frame = new FrameView();
    setContentView(frame);
    rumble = library.get("rumble", true) ? new Rumble(this, true) : null;
    rumbleTwo = library.get("rumble", true) ? new Rumble(this, false) : null;
    Sounds.init(this);
    nativeRewind(library.get("rewind", true)
        && !NetGame.DUAL_GBA_CORE.equals(getIntent().getStringExtra("core")));
    applyBorders();
    DiscordPresence.avatarUrl(this); // refreshes the remembered avatar while on the main thread
    PlayerAvatar.load(this, library, frame::setAvatar);
    TextView loading = new TextView(this);
    loading.setText(getString(R.string.preparing_x, gameTitle));
    loading.setTextColor(-1);
    loading.setGravity(Gravity.CENTER);
    addContentView(loading, new ViewGroup.LayoutParams(-1, -1));
    raPopup = new Banner(this);
    new Thread(() -> prepare(loading), "EmuGo-core").start();
  }
  private void prepare(TextView loading) {
    info = Library.system(system);
    BackgroundWork.Scope preparation = BackgroundWork.begin();
    try {
      String coreName = getIntent().getStringExtra("core");
      String raw = getIntent().getStringExtra("uri");
      if (coreName == null || raw == null)
        throw new IOException(getString(R.string.missing_game));
      // A guest plays in a scratch folder that is deleted afterwards: the host's game and saves
      // must not mix with this device's own.
      // The two-GBA core has a folder of its own: its states hold both systems and must never
      // meet the game's ordinary ones.
      work = scratch ? new File(getFilesDir(), "run/.netplay")
                     : new File(getFilesDir(), "run/" + fileTitle.replaceAll("[^a-zA-Z0-9._-]", "_")
                         + (dualGba ? ".dualgba" : ""));
      if (scratch) deleteTree(work);
      work.mkdirs();
      saves = info != null && info.ownSaves ? new File(work, "saves") : work;
      saves.mkdirs();
      // A session starts from the host's power-on.
      if (guest || dualGba || relaunchedHost) autoStates = false;
      if (!autoStates) new File(work, "state.sav").delete();
      if (soloGba) {
        // Continuing alone after a link session: the session's state, not the older resume one.
        if (getIntent().getBooleanExtra("soloCarried", false))
          new File(work, "state.sav").delete();
        else
          new File(work, "dualgba_solo.st").delete();
      }
      // The restarted host loads its save but writes nothing back: the two-Game-Boy core keeps
      // save memory differently and must not touch the real one.
      if (!scratch || relaunchedHost) restoreSave();
      File core;
      String sessionCore = getIntent().getStringExtra("corePath");
      try {
        // A guest runs exactly the host's core build.
        core = sessionCore != null ? new File(sessionCore)
            : downloadCore(soloGba ? NetGame.DUAL_GBA_CORE : coreName);
      } catch (IOException e) {
        throw new CoreFailure(e.getMessage());
      }
      runningCore = core;
      Library.Media media = info == null ? Library.Media.COPY : info.media;
      Uri game = Uri.parse(raw);
      File rom = guest && NetGame.borrowed != null ? linkBorrowed()
          : media == Library.Media.LINK ? linkDisc(game)
          : media == Library.Media.ARCHIVE   ? linkArchive(game)
          : media == Library.Media.FOLDER    ? linkFolder(game)
                                             : copyGame(game);
      loadedRom = rom;
      if (guest) applyHostSetup();
      else prepareBios();
      if (dualGba) dualGbaOptions();
      if (soloGba) {
        setOption("emugo_dualgba_mode", "solo");
        // Known games ask the moment their link screen opens.
        String code = gbaGameCode();
        setOption("emugo_dualgba_probe",
            NetGame.linkMenuOnRequest(code) && NetGame.wirelessCounter(code) == null
                ? "fast" : "slow");
        String counter = NetGame.wirelessCounter(code);
        setOption("emugo_dualgba_wireless", counter != null ? counter : "off");
        setOption("emugo_dualgba_intro", library.get("bootIntros", true) ? "on" : "off");
      }
      if (dualLocal) {
        android.view.Display other = DeviceDisplays.secondary(
            (android.hardware.display.DisplayManager) getSystemService(DISPLAY_SERVICE));
        if (other != null) {
          splitScreens = true;
          main.post(() -> {
            if (isFinishing()) return;
            secondPicture = SecondScreenPicture.show(this, other);
            if (secondPicture == null) {
              // The second screen would not take it: both side by side here after all.
              splitScreens = false;
              if (frame != null && frame.coreAspect > 0) frame.coreAspect *= 2;
            }
          });
        }
      }
      try {
        prepareAssets();
      } catch (IOException e) {
        throw new CoreFailure(e.getMessage());
      }
      if ("n64".equals(system)) {
        // The host draws in software only, so parallel_n64 uses its software RDP.
        setOption("parallel-n64-gfxplugin", "angrylion");
        setOption("parallel-n64-rspplugin", "auto");
      }
      if ("psx".equals(system)) {
        // Without an answer pcsx_rearmed keeps a card in memory that games can save to but that
        // is never handed over, so nothing reaches save.srm. Slot 2 would lose saves the same
        // way; it stays empty.
        setOption("pcsx_rearmed_memcard1", "libretro");
        setOption("pcsx_rearmed_memcard2", "none");
      }
      // RetroAchievements would read both GBAs as one; two-GBA play goes without.
      raActive = !dualGba && RaBridge.prepare(this, library, system, raListener);
      suspendPoints = new SuspendPoints(this, library, work, saveStem != null ? saveStem : safeTitle());
      main.post(() -> ((ViewGroup) loading.getParent()).removeView(loading));
      preparation.close();
      coreRunning = true;
      main.post(this::updatePlayClock);
      String error;
      try {
        if (DUAL_CORE.equals(coreName)) dualScreen(guest ? 2 : 1);
        if (relaunchedHost) {
          // The guest gets the setup of this, the restarted game, and says READY when it runs.
          NetGame description = describeGame();
          byte[] setup = setupPayload();
          main.post(() -> {
            netGame = description;
            setPaused(true);
            raPopup.show(getString(R.string.getting_ready),
                getString(R.string.x_is_getting_ready, net.peerName), null);
            net.send(NetSession.SETUP, setup);
            net.send(NetSession.GAME, description.encode());
          });
        }
        // The host sends its state once this side runs the game; with a link cable, it first
        // opens the cable's server and then says go.
        if (guest) net.send(NetSession.READY, new byte[0]);
        if (link) {
          if (!linkGo.await(30, java.util.concurrent.TimeUnit.SECONDS))
            throw new IOException(getString(R.string.could_not_start_session));
        }
        // One emulator at a time: a game restarting with another core waits for the old one.
        synchronized (CORE_LOCK) {
          error = nativeRun(this, core.getAbsolutePath(), rom.getAbsolutePath(),
              work.getAbsolutePath(), saves.getAbsolutePath(), autoStates);
        }
      } finally {
        coreRunning = false;
        main.post(this::updatePlayClock);
      }
      if (!error.isEmpty())
        throw new CoreFailure(error);
      saveSync.shutdown();
      try {
        saveSync.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS);
      } catch (InterruptedException ignored) {
      }
      syncSave(true);
      if (guest || relaunchedHost) {
        nativeClearFiles();
        if (scratch) deleteTree(work);
        NetGame.forgetBorrowed();
      }
      main.post(this::finish);
    } catch (Exception e) {
      preparation.close();
      Library.Game game = currentGame();
      if (guest) {
        NetSession session = net;
        if (session != null) session.leave();
        NetGame.forgetBorrowed();
      }
      if (!guest && e instanceof CoreFailure && game != null
          && (ExternalEmulators.find(this, game.system) != null
              || RetroArchLauncher.canRun(this, game))) {
        // The built-in core is unavailable or broken: the standalone app or RetroArch takes
        // over without asking.
        main.post(() -> GameLauncher.withoutBuiltIn(this, game, this::finish));
        return;
      }
      String message = e.getMessage();
      main.post(()
                    -> new PocketDialog.Builder(this)
                           .setTitle(R.string.could_not_start_game)
                           .setMessage(message)
                           .setPositiveButton(R.string.ok, (d, w) -> finish())
                           .show());
    }
  }
  /**
   * Copies the user's own BIOS files from ROMs/bios into the core's system folder. With a BIOS
   * present, gambatte and mGBA run the real boot sequence (logo and chime); "Boot intros" off
   * tells them to skip it.
   */
  private void prepareBios() {
    // Other systems: each listed file is copied from ROMs/bios when present, and removed from
    // the core's system folder when it is not.
    Uri biosFolder = library.findChild(library.rootDocument(), "bios");
    if (info != null)
      for (String[] entry : info.bios) {
        File destination = new File(work, entry[1]);
        destination.getParentFile().mkdirs();
        destination.delete();
        try {
          Uri bios = library.findChild(biosFolder, entry[0]);
          if (bios != null)
            try (InputStream in = getContentResolver().openInputStream(bios);
                 OutputStream out = new FileOutputStream(destination)) {
              copy(in, out);
            }
        } catch (Exception ignored) {
          destination.delete();
        }
      }
    String source = "gb".equals(system) ? "gb.bin"
        : "gbc".equals(system)          ? "gbc.bin"
        : "gba".equals(system)          ? "gba.bin"
        : "psx".equals(system)          ? "ps1.bin"
                                        : null;
    if (source == null) return;
    // pcsx_rearmed looks for known BIOS names and falls back to its built-in open HLE BIOS.
    String target = "psx".equals(system) ? "scph5501.bin" : source.replace(".bin", "_bios.bin");
    File destination = new File(work, target);
    destination.delete();
    try {
      Uri bios = library.findChild(library.findChild(library.rootDocument(), "bios"), source);
      if (bios != null)
        try (InputStream in = getContentResolver().openInputStream(bios);
            OutputStream out = new FileOutputStream(destination)) {
          copy(in, out);
        }
    } catch (Exception ignored) {
      destination.delete();
    }
    boolean intro = library.get("bootIntros", true) && destination.length() > 0;
    setOption("gambatte_gb_bootloader", intro ? "enabled" : "disabled");
    setOption("mgba_use_bios", destination.length() > 0 ? "ON" : "OFF");
    setOption("mgba_skip_bios", intro ? "OFF" : "ON");
    setOption("pcsx_rearmed_bios", "auto");
    setOption("pcsx_rearmed_show_bios_bootlogo", intro ? "enabled" : "disabled");
  }
  /** Cartridge games: copied into the work folder, a .zip unpacked to its first file. */
  private File copyGame(Uri uri) throws IOException {
    File rom = new File(work, "game" + extension(uri));
    try (InputStream in = getContentResolver().openInputStream(uri);
         OutputStream out = new FileOutputStream(rom)) {
      if (in == null)
        throw new IOException(getString(R.string.could_not_open_rom));
      copy(in, out);
    }
    if (!rom.getName().toLowerCase(Locale.ROOT).endsWith(".zip"))
      return rom;
    try (ZipInputStream zip = new ZipInputStream(new FileInputStream(rom))) {
      ZipEntry entry;
      while ((entry = zip.getNextEntry()) != null) {
        if (entry.isDirectory())
          continue;
        String filename = new File(entry.getName()).getName();
        if (filename.isEmpty())
          continue;
        File extracted = new File(work, filename);
        try (OutputStream out = new FileOutputStream(extracted)) {
          copy(zip, out);
        }
        return extracted;
      }
    }
    throw new IOException(getString(R.string.archive_has_no_game_file));
  }
  private static String documentName(Uri uri) {
    String id = android.provider.DocumentsContract.getDocumentId(uri);
    String name = id.substring(id.lastIndexOf('/') + 1);
    return name.contains(":") ? name.substring(name.indexOf(':') + 1) : name;
  }
  private Uri parentFolder(Uri uri) {
    String id = android.provider.DocumentsContract.getDocumentId(uri);
    int slash = id.lastIndexOf('/');
    return slash < 0 ? null
                     : android.provider.DocumentsContract.buildDocumentUriUsingTree(
                           library.root, id.substring(0, slash));
  }
  /** An empty folder in the work folder for linked files; earlier links are dropped. */
  private File freshFolder(String name) {
    File folder = new File(work, name);
    nativeClearFiles();
    deleteTree(folder);
    folder.mkdirs();
    return folder;
  }
  private static void deleteTree(File file) {
    // Links are deleted themselves, never followed.
    File[] children = java.nio.file.Files.isSymbolicLink(file.toPath()) ? null : file.listFiles();
    if (children != null)
      for (File child : children) deleteTree(child);
    file.delete();
  }
  /**
   * Disc games are read in place: each file is opened through SAF and appears in the work folder
   * under its own name. A .cue or .gdi is copied (it is tiny) and the tracks it lists are linked
   * next to it; .ccd and .mds images bring their files with the same name.
   */
  private File linkDisc(Uri uri) throws IOException {
    File disc = freshFolder("disc");
    String name = documentName(uri);
    String lower = name.toLowerCase(Locale.ROOT);
    File target = new File(disc, name);
    boolean sheet = lower.endsWith(".cue") || lower.endsWith(".gdi");
    if (!sheet)
      link(target, uri);
    java.util.List<Library.Item> siblings = null;
    if (lower.endsWith(".ccd") || lower.endsWith(".mds")) {
      String stem = lower.substring(0, lower.lastIndexOf('.') + 1);
      siblings = library.children(parentFolder(uri));
      for (Library.Item item : siblings)
        if (item.name.toLowerCase(Locale.ROOT).startsWith(stem) && !item.name.equals(name))
          link(new File(disc, item.name), item.uri);
    }
    if (!sheet)
      return target;
    ByteArrayOutputStream text = new ByteArrayOutputStream();
    try (InputStream in = getContentResolver().openInputStream(uri)) {
      if (in == null)
        throw new IOException(getString(R.string.could_not_open_rom));
      copy(in, text);
    }
    try (OutputStream out = new FileOutputStream(target)) {
      text.writeTo(out);
    }
    siblings = library.children(parentFolder(uri));
    for (String named : Library.sheetTracks(name, text.toString("UTF-8"))) {
      String track = new File(named).getName();
      Library.Item match = null;
      for (Library.Item item : siblings)
        if (item.name.equalsIgnoreCase(track)) match = item;
      if (match == null)
        throw new IOException(getString(R.string.missing_disc_file_x, track));
      link(new File(disc, track), match.uri);
    }
    return target;
  }
  /**
   * Arcade sets and DOS games: the archive keeps its name, which identifies the game. BIOS sets
   * and parent sets from the same folder are linked next to it, so clones find their parent.
   */
  private File linkArchive(Uri uri) throws IOException {
    File content = freshFolder("content");
    String name = documentName(uri);
    File target = new File(content, name);
    link(target, uri);
    String stem = name.toLowerCase(Locale.ROOT);
    stem = stem.contains(".") ? stem.substring(0, stem.lastIndexOf('.')) : stem;
    for (Library.Item item : library.children(parentFolder(uri))) {
      String other = item.name.toLowerCase(Locale.ROOT);
      if (other.equals(name.toLowerCase(Locale.ROOT)) || item.directory())
        continue;
      String otherStem = other.contains(".") ? other.substring(0, other.lastIndexOf('.')) : other;
      if ((info != null && info.hidden.contains(other))
          || (!otherStem.isEmpty() && stem.startsWith(otherStem)))
        link(new File(content, item.name), item.uri);
    }
    return target;
  }
  /** ScummVM: every file in the game's folder, subfolders included, is linked in place. */
  private File linkFolder(Uri uri) throws IOException {
    File content = freshFolder("content");
    linkTree(parentFolder(uri), content, 0);
    return new File(content, documentName(uri));
  }
  private void linkTree(Uri folder, File target, int depth) throws IOException {
    if (folder == null || depth > 6)
      return;
    for (Library.Item item : library.children(folder)) {
      File destination = new File(target, item.name);
      if (item.directory()) {
        destination.mkdirs();
        linkTree(item.uri, destination, depth + 1);
      } else {
        link(destination, item.uri);
      }
    }
  }
  /**
   * Some cores need libretro's system files (blueMSX machines, PPSSPP fonts, ScummVM themes).
   * They are downloaded once, like cores, and linked into the work folder.
   */
  private void prepareAssets() throws IOException {
    if (info == null || info.assets == null)
      return;
    File pack = new File(getFilesDir(), "assets/" + info.assets);
    File done = new File(pack, ".complete");
    if (!done.exists()) {
      deleteTree(pack);
      pack.mkdirs();
      URL url = new URL(
          "https://buildbot.libretro.com/assets/system/" + Uri.encode(info.assets) + ".zip");
      HttpURLConnection c = (HttpURLConnection) url.openConnection();
      c.setConnectTimeout(15000);
      c.setReadTimeout(30000);
      if (c.getResponseCode() != 200)
        throw new IOException(
            getString(R.string.core_download_failed_x, "HTTP " + c.getResponseCode()));
      String root = pack.getCanonicalPath() + File.separator;
      try (ZipInputStream zip = new ZipInputStream(c.getInputStream())) {
        ZipEntry entry;
        while ((entry = zip.getNextEntry()) != null) {
          File file = new File(pack, entry.getName());
          if (!file.getCanonicalPath().startsWith(root))
            continue; // no paths outside the pack
          if (entry.isDirectory()) {
            file.mkdirs();
            continue;
          }
          file.getParentFile().mkdirs();
          try (OutputStream out = new FileOutputStream(file)) {
            copy(zip, out);
          }
        }
      }
      done.createNewFile();
    }
    File[] entries = pack.listFiles();
    if (entries == null)
      return;
    for (File entry : entries) {
      if (entry.getName().startsWith("."))
        continue;
      File destination = new File(work, entry.getName());
      if (java.nio.file.Files.isSymbolicLink(destination.toPath()))
        continue;
      try {
        android.system.Os.symlink(entry.getAbsolutePath(), destination.getPath());
      } catch (android.system.ErrnoException ignored) {
      }
    }
  }
  /** The built-in core could not be downloaded or loaded, or it rejected the game. */
  private static final class CoreFailure extends IOException {
    CoreFailure(String message) {
      super(message);
    }
  }
  private Library.Game currentGame() {
    Library.SystemInfo info = Library.system(system);
    String raw = getIntent().getStringExtra("uri");
    return info == null || raw == null
        ? null
        : new Library.Game(info, gameTitle, fileTitle, saveStem, Uri.parse(raw));
  }
  /**
   * Serves a SAF document under target: through the host's VFS, and as a link to the open file
   * (/proc/self/fd) for cores that open files themselves. The host keeps its own duplicate.
   */
  private void link(File target, Uri uri) throws IOException {
    try (ParcelFileDescriptor descriptor = getContentResolver().openFileDescriptor(uri, "r")) {
      if (descriptor == null)
        throw new IOException(getString(R.string.could_not_open_rom));
      target.delete();
      int fd = nativeMapFile(target.getPath(), descriptor.getFd());
      if (fd >= 0)
        try {
          android.system.Os.symlink("/proc/self/fd/" + fd, target.getPath());
        } catch (android.system.ErrnoException ignored) {
          // The VFS path still works for cores that use it.
        }
    }
  }
  private File downloadCore(String name) throws IOException {
    File bundled = NetGame.bundledCore(this, name);
    if (bundled != null) {
      if (bundled.exists()) return bundled;
      throw new CoreFailure(getString(R.string.could_not_start_session));
    }
    File dir = new File(getFilesDir(), "cores");
    dir.mkdirs();
    File so = new File(dir, name + "_libretro_android.so");
    if (so.exists() && so.length() > 10000)
      return so;
    String zipName = name + "_libretro_android.so.zip";
    File archive = new File(dir, zipName);
    Uri emugo = library.ensureEmugo();
    Uri coreDir = library.findChild(emugo, "cores");
    try {
      if (coreDir == null && emugo != null)
        coreDir = android.provider.DocumentsContract.createDocument(getContentResolver(), emugo,
            android.provider.DocumentsContract.Document.MIME_TYPE_DIR, "cores");
      Uri synced = library.findChild(coreDir, zipName);
      if (synced != null)
        try (InputStream in = getContentResolver().openInputStream(synced);
            OutputStream out = new FileOutputStream(archive)) {
          copy(in, out);
        }
    } catch (Exception ignored) {
    }
    if (!archive.exists() || archive.length() == 0) {
      IOException last = null;
      for (String suffix : new String[] {"_libretro_android.so.zip", "_libretro.so.zip"}) {
        try {
          URL url = new URL(
              "https://buildbot.libretro.com/nightly/android/latest/arm64-v8a/" + name + suffix);
          HttpURLConnection c = (HttpURLConnection) url.openConnection();
          c.setConnectTimeout(15000);
          c.setReadTimeout(30000);
          if (c.getResponseCode() != 200)
            throw new IOException("HTTP " + c.getResponseCode());
          try (InputStream in = c.getInputStream();
              OutputStream out = new FileOutputStream(archive)) {
            copy(in, out);
          }
          last = null;
          break;
        } catch (IOException e) {
          last = e;
        }
      }
      if (last != null)
        throw new IOException(getString(R.string.core_download_failed_x, last.getMessage()));
      try {
        if (coreDir != null) {
          Uri target = library.findChild(coreDir, zipName);
          if (target == null)
            target = android.provider.DocumentsContract.createDocument(
                getContentResolver(), coreDir, "application/zip", zipName);
          try (InputStream in = new FileInputStream(archive);
              OutputStream out = getContentResolver().openOutputStream(target, "wt")) {
            copy(in, out);
          }
        }
      } catch (Exception ignored) {
      }
    }
    try (ZipInputStream zip = new ZipInputStream(new FileInputStream(archive))) {
      ZipEntry entry;
      while ((entry = zip.getNextEntry()) != null) {
        if (entry.getName().endsWith(".so")) {
          try (OutputStream out = new FileOutputStream(so)) {
            copy(zip, out);
          }
          so.setReadable(true, false);
          so.setWritable(false, false);
          return so;
        }
      }
    }
    throw new IOException(getString(R.string.no_core_library_in_archive));
  }
  private static void copy(InputStream in, OutputStream out) throws IOException {
    byte[] b = new byte[65536];
    int n;
    while ((n = in.read(b)) > 0) out.write(b, 0, n);
  }
  private static String extension(Uri uri) {
    String s = uri.getLastPathSegment();
    if (s == null)
      return ".rom";
    int n = s.lastIndexOf('.');
    return n < 0 ? ".rom" : s.substring(n);
  }
  /** Called by the core thread; pixels is reused by the host and only valid during the call. */
  void onFrame(int[] pixels, int width, int height) {
    if (splitScreens && width % 2 == 0) {
      // Two GBAs side by side: player 1 here, player 2 on the second screen.
      int half = width / 2;
      if (leftHalf.length < half * height) leftHalf = new int[half * height];
      for (int y = 0; y < height; y++)
        System.arraycopy(pixels, y * width, leftHalf, y * half, half);
      frame.update(leftHalf, half, height);
      SecondScreenPicture picture = secondPicture;
      if (picture != null) picture.update(pixels, half, width, half, height);
      return;
    }
    frame.update(pixels, width, height);
  }
  /**
   * Two GBAs on a dual-screen device: one per screen, like a DS. The core still draws them side
   * by side; onFrame splits the picture.
   */
  private volatile boolean splitScreens;
  private volatile SecondScreenPicture secondPicture;
  private int[] leftHalf = new int[0];
  /** Called by the core thread when the game changes a player's rumble motors (0..0xffff). */
  void onRumble(int port, int strong, int weak) {
    // In network play only this device's own player rumbles here.
    NetSession session = net;
    int local = session == null ? port : port == session.localPort() ? 0 : -1;
    Rumble r = local == 0 ? rumble : local == 1 ? rumbleTwo : null;
    if (r != null) r.set(strong, weak);
  }
  void onAudioFormat(int sampleRate) {
    audio = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build())
                // Room for a quarter second, but only 50 ms used at first: emulation is paced by
                // this buffer, so whatever it holds is how far the sound lags the picture.
                .setBufferSizeInBytes(Math.max(
                    AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_STEREO,
                        AudioFormat.ENCODING_PCM_16BIT),
                    sampleRate * 4 / 4))
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
    audioRate = sampleRate;
    audioWritten = 0;
    audioTarget = audioBase = Math.max(sampleRate / 20, 256);
    audio.setBufferSizeInFrames(audioTarget);
    audioUnderruns = 0;
    android.util.Log.i("EmuGo-audio", sampleRate + " Hz, buffer " + audio.getBufferSizeInFrames()
        + " of " + audio.getBufferCapacityInFrames() + " frames");
    if (!paused) audio.play();
  }
  /**
   * Core thread: the game changed its sample rate. Played at the old one it would be too high or
   * too low, and too fast or too slow, as the sound paces the game. The track goes on without a
   * gap, and its buffer keeps its length in time.
   */
  void onAudioRate(int sampleRate) {
    AudioTrack a = audio;
    int before = audioRate;
    if (a == null || sampleRate == before) return;
    if (a.setPlaybackRate(sampleRate) != AudioTrack.SUCCESS) {
      android.util.Log.w("EmuGo-audio", "cannot change to " + sampleRate + " Hz, new track");
      alignFrames = recentCount = 0;
      onAudioFormat(sampleRate);
      a.release();
      return;
    }
    audioRate = sampleRate;
    audioBase = Math.max(sampleRate / 20, 256);
    alignFrames = (int) ((long) alignFrames * sampleRate / before);
    int result = a.setBufferSizeInFrames(
        Math.max(audioBase, (int) ((long) audioTarget * sampleRate / before)));
    if (result > 0) audioTarget = result;
    recentCount = 0;
    android.util.Log.i("EmuGo-audio", "now " + sampleRate + " Hz instead of " + before
        + ", buffer " + audioTarget + " frames");
  }
  /**
   * Starts or stops the play-time clock to match the game: running, unpaused and in front. A
   * guest playing the host's game has no game of its own to count.
   */
  private void updatePlayClock() {
    boolean running = coreRunning && !paused && inForeground && !scratch && system != null;
    long now = android.os.SystemClock.elapsedRealtime();
    if (running) {
      if (playSince == 0) playSince = now;
      return;
    }
    if (playSince == 0) return;
    long millis = now - playSince;
    playSince = 0;
    String key = Library.gameKey(system, saveStem != null ? saveStem : safeTitle());
    new Thread(() -> PlayHistory.addTime(library, key, millis), "EmuGo-play-time").start();
  }
  /** Pauses the core and silences already-buffered audio at the same moment. */
  private void setPaused(boolean value) {
    NetSession session = net;
    if (session != null && netPlaying && value != paused)
      session.send(NetSession.PAUSE, new byte[] {(byte) (value ? 1 : 0)});
    paused = value;
    nativePause(value);
    updatePlayClock();
    for (Rumble r : new Rumble[] {rumble, rumbleTwo})
      if (r != null) r.setPaused(value);
    AudioTrack a = audio;
    if (a == null) return;
    try {
      if (value) {
        a.pause();
        a.flush();
        audioWritten = 0;
      } else {
        a.play();
      }
    } catch (IllegalStateException ignored) {
    }
  }
  /**
   * Called by the core thread once per frame. Waits until the AudioTrack has room for all of it,
   * which paces emulation by the audio clock. Returns false when it could not pace (no track,
   * paused, closing), so the host falls back to its timer.
   */
  private int audioTarget, audioBase, audioUnderruns;
  /** The rate the sound plays at now; the track may have been made for another. */
  private int audioRate;
  private long audioWritten, lastLatencyLog;
  private volatile int myLatencyMs = -1, peerLatencyMs = -1;

  /** In a session both sides tell each other how late their speaker is; the core lines up. */
  private void shareLatency(int ms) {
    myLatencyMs = ms;
    NetSession session = net;
    if (session == null) return;
    if (session.latency == null) session.latency = value -> {
      peerLatencyMs = value;
      pushNetTiming(session);
    };
    java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream(4);
    try {
      new java.io.DataOutputStream(bytes).writeInt(ms);
    } catch (IOException ignored) {
    }
    session.send(NetSession.AUDIO_LATENCY, bytes.toByteArray());
    pushNetTiming(session);
  }

  /**
   * Called by the core thread when this device is heard earlier than the other one: the gap
   * becomes silence, and the buffer grows by as much so the game keeps its pace. Every sound
   * after it is heard that much later.
   */
  void onSoundDelay(int ms) {
    AudioTrack a = audio;
    if (a == null || paused || ms == 0) return;
    int rate = audioRate;
    if (ms < 0) {
      // Heard later than the other one: give back silence added before. The buffer shrinks;
      // what is queued plays out and the game then writes that much later relative to it.
      int frames = Math.min(alignFrames, rate * -ms / 1000);
      if (frames <= 0) return;
      int result = a.setBufferSizeInFrames(Math.max(audioBase, audioTarget - frames));
      if (result > 0) {
        alignFrames -= Math.max(0, audioTarget - result);
        audioTarget = result;
      }
      android.util.Log.i("EmuGo-audio", "sound delay reduced by " + (frames * 1000 / rate)
          + " ms, buffer now " + audioTarget + " frames");
      recentCount = 0;
      lastLatencyLog = 0;
      return;
    }
    int room = rate * ALIGN_MAX_MS / 1000 - alignFrames;
    int frames = Math.min(Math.min(rate * ms / 1000, room),
        a.getBufferCapacityInFrames() - audioTarget);
    if (frames <= 0) return;
    alignFrames += frames;
    int result = a.setBufferSizeInFrames(audioTarget + frames);
    if (result > 0) audioTarget = result;
    short[] silence = new short[frames * 2];
    int offset = 0;
    while (offset < silence.length) {
      int written = a.write(silence, offset, silence.length - offset,
          AudioTrack.WRITE_NON_BLOCKING);
      if (written <= 0) break;
      offset += written;
      audioWritten += written / 2;
    }
    android.util.Log.i("EmuGo-audio", "sound delayed by " + (offset / 2 * 1000 / rate)
        + " ms, buffer now " + audioTarget + " frames");
    // Fresh figures for the other side, which compares against them.
    recentCount = 0;
    lastLatencyLog = 0;
  }

  private void pushNetTiming(NetSession session) {
    int mine = myLatencyMs, theirs = peerLatencyMs;
    nativeNetTiming(session.liveRttMs,
        mine >= 0 && theirs >= 0 ? theirs - mine : Integer.MIN_VALUE);
  }
  private final android.media.AudioTimestamp audioStamp = new android.media.AudioTimestamp();

  /**
   * Every five seconds: how late the sound really is. Frames written minus frames the speaker
   * has played covers EmuGo!'s buffer and Android's mixer, driver and any Bluetooth link.
   */
  private void logAudioLatency(AudioTrack a, long now) {
    // Sessions measure more often: the two games line up from these figures.
    if (now - lastLatencyLog < (net != null ? 2_000_000_000L : 5_000_000_000L)) return;
    lastLatencyLog = now;
    if (!a.getTimestamp(audioStamp)) return;
    int rate = Math.max(1, audioRate);
    // The timestamp is a little old; the frames played since then are not still waiting.
    long played = audioStamp.framePosition + (now - audioStamp.nanoTime) * rate / 1_000_000_000L;
    long late = (audioWritten - played) * 1000 / rate;
    // Only steady figures count: after the sound ran dry the track's clock restarts and the
    // figure is off by up to a few hundred ms. The middle of the last three is shared.
    int underruns = a.getUnderrunCount();
    boolean steady = underruns == latencyUnderruns && audioWritten > rate;
    latencyUnderruns = underruns;
    if (steady) {
      recentLatency[recentCount++ % 3] = (int) late;
      if (recentCount >= 3) {
        int[] sorted = recentLatency.clone();
        java.util.Arrays.sort(sorted);
        shareLatency(sorted[1]);
      }
    } else {
      recentCount = 0;
    }
    android.media.AudioDeviceInfo device = a.getRoutedDevice();
    android.util.Log.i("EmuGo-audio", "latency " + late + " ms (buffer " + audioTarget
        + " frames, " + (a.getPerformanceMode() == AudioTrack.PERFORMANCE_MODE_LOW_LATENCY
            ? "low latency" : "normal") + " track, underruns " + a.getUnderrunCount()
        + ", output " + (device == null ? "?" : device.getType() + " " + device.getProductName())
        + (net != null ? ", in a session" : "") + ")");
  }
  private int latencyUnderruns, recentCount;
  private final int[] recentLatency = new int[3];
  /** Silence added to line this device up with the other one, in frames; can be taken back. */
  private int alignFrames;
  private static final int ALIGN_MAX_MS = 120;
  private long lastAudioCall;
  // Set when a session starts: the buffer goes back to its smallest size.
  private volatile boolean audioReset;

  boolean onAudio(short[] pcm, int length) {
    AudioTrack a = audio;
    if (a == null || paused) return false;
    long now = System.nanoTime();
    // In a session the game waits for the other player now and then; the sound runs dry while
    // it does. That is not the core being slow, and a bigger buffer would only make every
    // following sound late by the same amount for the rest of the session.
    boolean stalled = net != null && now - lastAudioCall > 25_000_000L;
    lastAudioCall = now;
    if (audioReset) {
      audioReset = false;
      alignFrames = 0;
      recentCount = 0;
      int result = a.setBufferSizeInFrames(audioBase);
      if (result > 0) audioTarget = result;
      audioUnderruns = a.getUnderrunCount();
      android.util.Log.i("EmuGo-audio", "session start, buffer " + audioTarget + " frames");
    }
    // A core that cannot keep up makes the sound run dry; it gets a little more buffer each
    // time, up to the track's capacity.
    int underruns = a.getUnderrunCount();
    if (underruns > audioUnderruns && stalled) audioUnderruns = underruns;
    if (underruns > audioUnderruns) {
      audioUnderruns = underruns;
      int bigger = Math.min(a.getBufferCapacityInFrames(), audioTarget + audioTarget / 4);
      int result = bigger > audioTarget ? a.setBufferSizeInFrames(bigger) : -1;
      if (result > 0) {
        audioTarget = result;
        android.util.Log.i("EmuGo-audio", "underrun, buffer now " + audioTarget + " frames");
      }
    }
    logAudioLatency(a, now);
    int offset = 0;
    long deadline = System.nanoTime() + 250_000_000L;
    try {
      while (offset < length) {
        int written = a.write(pcm, offset, length - offset, AudioTrack.WRITE_NON_BLOCKING);
        if (written < 0) return false;
        offset += written;
        audioWritten += written / 2;
        if (offset >= length) break;
        // A stalled track (paused by the system, disconnected output) must not freeze the game.
        if (paused || !coreRunning || System.nanoTime() > deadline) return false;
        try {
          Thread.sleep(1);
        } catch (InterruptedException e) {
          return false;
        }
      }
    } catch (IllegalStateException e) {
      return false;
    }
    return true;
  }
  private String safeTitle() {
    return fileTitle.replaceAll("[^a-zA-Z0-9._-]", "_");
  }
  /** Called by the core thread with the core's display aspect ratio (0 when unknown). */
  void onGeometry(float aspect) {
    if (frame != null)
      frame.coreAspect = splitScreens ? aspect / 2 : aspect;
  }
  /** Called by the core thread whenever save RAM was written to the work folder. */
  void onSaveWritten() {
    syncLater(false);
  }
  /** Called by the core thread after it wrote the automatic state on request. */
  void onStateWritten() {
    syncLater(true);
  }
  private void syncLater(boolean includeState) {
    try {
      saveSync.execute(() -> syncSave(includeState));
    } catch (java.util.concurrent.RejectedExecutionException ignored) {
      // The game is closing; the final sync covers it.
    }
  }
  /**
   * Copies the work folder's battery save (and clock) to ROMs/emugo/saves; on exit also the
   * automatic state. Battery files use the ROM's file name, like RetroArch.
   */
  private synchronized void syncSave(boolean includeState) {
    if (work == null || library.root == null) return;
    if (scratch) {
      if (ownSaveStem != null && guest) syncOwnSave();
      return;
    }
    try {
      Uri dir = library.ensureEmugo();
      Uri saves = library.findChild(dir, "saves");
      if (saves == null)
        saves = android.provider.DocumentsContract.createDocument(getContentResolver(), dir,
            android.provider.DocumentsContract.Document.MIME_TYPE_DIR, "saves");
      for (String[] pair : new String[][] {
               {"save.srm", ".srm"}, {"save.rtc", ".rtc"}, {"state.sav", ".state"}}) {
        boolean state = pair[0].equals("state.sav");
        if (state && (!autoStates || !includeState)) continue;
        File source = new File(work, pair[0]);
        if (!source.exists())
          continue;
        String stem = !state && saveStem != null ? saveStem : safeTitle();
        String name = stem + pair[1];
        Uri out = library.findChild(saves, name);
        if (out == null)
          out = android.provider.DocumentsContract.createDocument(
              getContentResolver(), saves, "application/octet-stream", name);
        try (InputStream in = new FileInputStream(source);
            OutputStream stream = getContentResolver().openOutputStream(out, "wt")) {
          copy(in, stream);
        }
      }
      if (info != null && info.ownSaves)
        syncTree(this.saves, folder(saves, saveStem != null ? saveStem : safeTitle()));
    } catch (Exception ignored) {
    }
  }
  /** A two-GBA guest: its GBA's save goes back to its own save file, nothing else is kept. */
  private void syncOwnSave() {
    File source = new File(work, "save.srm");
    if (!source.exists() || source.length() == 0) return;
    try {
      Uri dir = library.ensureEmugo();
      Uri saves = folder(dir, "saves");
      Uri out = library.findChild(saves, ownSaveStem + ".srm");
      if (out == null && library.findChild(saves, ownSaveStem + ".sav") != null)
        out = library.findChild(saves, ownSaveStem + ".sav");
      if (out == null)
        out = android.provider.DocumentsContract.createDocument(
            getContentResolver(), saves, "application/octet-stream", ownSaveStem + ".srm");
      try (InputStream in = new FileInputStream(source);
          OutputStream stream = getContentResolver().openOutputStream(out, "wt")) {
        copy(in, stream);
      }
    } catch (Exception e) {
      android.util.Log.w("EmuGo-net", "own save not written: " + e);
    }
  }
  // Files the core wrote itself, by path, with the modification time last copied to the ROMs
  // folder: ROMs/emugo/saves/<ROM name>/ mirrors work/saves.
  private final java.util.Map<String, Long> syncedSaves = new java.util.HashMap<>();
  private Uri folder(Uri parent, String name) throws IOException {
    Uri found = library.findChild(parent, name);
    return found != null
        ? found
        : android.provider.DocumentsContract.createDocument(getContentResolver(), parent,
              android.provider.DocumentsContract.Document.MIME_TYPE_DIR, name);
  }
  private void syncTree(File source, Uri target) throws IOException {
    File[] files = source.listFiles();
    if (files == null || target == null)
      return;
    for (File file : files) {
      if (file.isDirectory()) {
        syncTree(file, folder(target, file.getName()));
        continue;
      }
      Long synced = syncedSaves.get(file.getPath());
      if (synced != null && synced == file.lastModified())
        continue;
      Uri out = library.findChild(target, file.getName());
      if (out == null)
        out = android.provider.DocumentsContract.createDocument(
            getContentResolver(), target, "application/octet-stream", file.getName());
      try (InputStream in = new FileInputStream(file);
           OutputStream stream = getContentResolver().openOutputStream(out, "wt")) {
        copy(in, stream);
      }
      syncedSaves.put(file.getPath(), file.lastModified());
    }
  }
  private void restoreTree(Uri source, File target) throws IOException {
    if (source == null)
      return;
    target.mkdirs();
    for (Library.Item item : library.children(source)) {
      File destination = new File(target, item.name);
      if (item.directory()) {
        restoreTree(item.uri, destination);
        continue;
      }
      try (InputStream in = getContentResolver().openInputStream(item.uri);
           OutputStream out = new FileOutputStream(destination)) {
        if (in != null)
          copy(in, out);
      }
      syncedSaves.put(destination.getPath(), destination.lastModified());
    }
  }
  private void restoreSave() {
    try {
      Uri dir = library.findChild(library.ensureEmugo(), "saves");
      String own = safeTitle();
      String rom = saveStem != null ? saveStem : own;
      // Most specific first: EmuGo!'s own automatic state wins over one imported from RetroArch.
      String[][] groups = {
          {"state.sav", own + ".state", rom + ".state", rom + ".state.auto", own + ".state.auto"},
          {"save.srm", rom + ".srm", rom + ".sav", own + ".srm", own + ".sav"},
          {"save.rtc", rom + ".rtc", own + ".rtc"}};
      for (String[] group : groups) {
        if (group[0].equals("state.sav") && !autoStates) continue;
        Uri source = null;
        for (int i = 1; i < group.length && source == null; i++)
          source = library.findChild(dir, group[i]);
        if (source != null)
          try (InputStream in = getContentResolver().openInputStream(source);
              OutputStream out = new FileOutputStream(new File(work, group[0]))) {
            copy(in, out);
          }
      }
      if (info != null && info.ownSaves)
        restoreTree(library.findChild(dir, saveStem != null ? saveStem : own), saves);
    } catch (Exception ignored) {
    }
  }
  /** Called by the core thread when a nativeCommand finished. */
  void onCommand(int kind, int value) {
    main.post(() -> commandDone(kind, value));
  }
  private void commandDone(int kind, int value) {
    if (isFinishing()) return;
    if (kind >= NET_HOST) {
      netCommandDone(kind, value);
      return;
    }
    switch (kind) {
      case SAVE_SLOT: {
        Runnable carry = afterCarryState;
        if (carry != null) {
          afterCarryState = null;
          carry.run();
          return;
        }
        int slot = savingSlot;
        Bitmap shot = savingShot;
        savingShot = null;
        if (value == 0) {
          PocketNotice.show(this, R.string.suspend_point_failed);
          return;
        }
        saveSync.execute(() -> {
          try {
            suspendPoints.store(slot, shot);
            main.post(() -> PocketNotice.show(this, getString(R.string.suspend_point_saved_x, slot)));
          } catch (Exception e) {
            main.post(() -> PocketNotice.show(this, R.string.suspend_point_failed));
          }
        });
        break;
      }
      case LOAD_SLOT:
        if (value != 0) {
          undoAvailable = true;
          PocketNotice.show(this, R.string.suspend_point_loaded);
        } else {
          PocketNotice.show(this, R.string.suspend_point_failed);
        }
        break;
      case UNDO_LOAD:
        if (value != 0) {
          undoAvailable = false;
          PocketNotice.show(this, R.string.load_undone);
        }
        break;
      case REWIND_OPEN:
        rewindSteps = value & 0xffff;
        secondsPerStep = (value >>> 16) / 1000f;
        if (!rewindOpen) return;
        if (rewindSteps == 0) {
          PocketNotice.show(this, R.string.nothing_to_rewind);
          finishRewind(REWIND_CANCEL, true);
          return;
        }
        rewindReady = true;
        rewindOverlay.show(rewindSteps, rewindPosition, secondsPerStep);
        break;
      default:
        break;
    }
  }
  private void menu() {
    menu(true);
  }

  /** The pause menu; with pause false the game plays on underneath, music and all. */
  private void menu(boolean pause) {
    if (menuShown)
      return;
    menuShown = true;
    linkMenuShown = false;
    if (pause) setPaused(true);
    preparePauseArtwork();
    pauseMenu = new PocketDialog.Builder(this)
        .nearTop()
        .keepOpenOnItemClick()
        .setOnCancelListener(d -> {
          menuShown = false;
          linkMenuShown = false;
          pauseMenu = null;
          pauseDialog = null;
          pauseBack = null;
          setPaused(false);
        });
    showGameMenu();
    pauseMenu.setOnBack(() -> {
      if (pauseBack != null) pauseBack.run();
    });
    pauseDialog = pauseMenu.show();
  }
  private void closePauseMenu(boolean resume) {
    Dialog dialog = pauseDialog;
    pauseDialog = null;
    pauseMenu = null;
    pauseBack = null;
    menuShown = false;
    linkMenuShown = false;
    if (dialog != null) dialog.dismiss();
    if (resume) setPaused(false);
  }
  private void showGameMenu() {
    if (linkMenuShown) {
      // From the link menu into the full menu: now the game pauses, as for any menu.
      linkMenuShown = false;
      setPaused(true);
    }
    pauseBack = () -> closePauseMenu(true);
    java.util.List<Integer> list = new ArrayList<>();
    list.add(R.string.resume_game);
    // Suspend points and rewind would pull the game away from the other player.
    if (net == null && !dualGba) list.add(R.string.suspend_points);
    list.add(R.string.take_screenshot);
    if (raActive) list.add(R.string.achievements);
    // Only where the console has a second player: two controllers, or a link cable.
    if (net != null) list.add(R.string.leave_session);
    else if (dualLocal) list.add(R.string.play_alone_again);
    else if (NetGame.playTogether(system, getIntent().getStringExtra("core"), loadedRom))
      list.add(R.string.play_together);
    if (!guest && (NetGame.twoControllers(system) || dualLocal)) list.add(R.string.controllers);
    // The second screen is free while a game runs: an app can open there.
    if (DeviceDisplays.secondary(
            (android.hardware.display.DisplayManager) getSystemService(DISPLAY_SERVICE)) != null)
      list.add(R.string.second_screen_apps);
    list.add(R.string.emulation);
    list.add(R.string.return_to_library);
    int[] items = new int[list.size()];
    for (int i = 0; i < items.length; i++) items[i] = list.get(i);
    pauseMenu.replacePage(gameTitle, labels(items), -1, (d, choice) -> {
      int item = items[choice];
      if (item == R.string.take_screenshot) {
        Sounds.play(Sounds.Sound.SHUTTER);
        Screenshots.save(this, library, frame.snapshot(), gameTitle);
        closePauseMenu(true);
      } else if (item == R.string.suspend_points) {
        showSuspendMenu();
      } else if (item == R.string.play_together) {
        showPlayTogetherMenu();
      } else if (item == R.string.leave_session) {
        leaveSession();
      } else if (item == R.string.play_alone_again) {
        restartAlone();
      } else if (item == R.string.controllers) {
        showControllersMenu();
      } else if (item == R.string.achievements) {
        showAchievementsMenu();
      } else if (item == R.string.second_screen_apps) {
        showSecondScreenApps();
      } else if (item == R.string.emulation) {
        showEmulationMenu();
      } else if (item == R.string.return_to_library) {
        NetSession session = net;
        if (session != null) session.leave();
        closePauseMenu(false);
        setPaused(true);
        nativeStop();
        finish();
        GameTask.showLibrary(this);
      } else {
        closePauseMenu(true);
      }
    });
    updatePauseArtwork();
  }
  private void updatePauseArtwork() {
    if (pauseMenu == null || pauseScraper == null || pauseIiDb == null) return;
    Library.Game game = currentGame();
    if (game == null) return;
    TheGamesDb.Info ss = pauseScraper.remembered(game);
    IiDb.Info ii = pauseIiDb.remembered(game);
    String source = library.get("artworkSource", "Automatic");
    Uri logo = MainActivity.artwork(source, ss == null ? null : ss.logo,
        ii == null ? null : ii.logo);
    String mode = library.get("gameBanners", "Both");
    Uri backdrop = mode.equals("Both") || mode.equals("Pause")
        ? MainActivity.artwork(source, ss == null ? null : ss.banner,
            ii == null ? null : ii.banner) : null;
    pauseMenu.setArtwork(logo, backdrop);
  }
  /**
   * The game's logo and banner are looked up once, when the game starts, and kept: a menu
   * opened later shows them on its first frame instead of redrawing itself when they arrive.
   */
  private void preparePauseArtwork() {
    if (pauseScraper != null || isFinishing() || isDestroyed()) return;
    pauseScraper = new TheGamesDb(library);
    pauseIiDb = new IiDb(library);
    pauseScraper.setListener(new TheGamesDb.Listener() {
      @Override public void onGame(Library.Game game, TheGamesDb.Info info) {
        updatePauseArtwork();
      }
      @Override public void onProgress(int done, int total, String error) {}
    });
    pauseIiDb.setListener(new IiDb.Listener() {
      @Override public void onGame(Library.Game game, IiDb.Info info) { updatePauseArtwork(); }
      @Override public void onError(String error) {}
    });
    Library.Game artworkGame = currentGame();
    if (artworkGame != null) {
      pauseScraper.load(artworkGame);
      pauseIiDb.load(artworkGame);
    }
  }
  private void closePauseArtwork() {
    if (pauseScraper != null) pauseScraper.close();
    if (pauseIiDb != null) pauseIiDb.close();
    pauseScraper = null;
    pauseIiDb = null;
  }
  /** Apps to open on the second screen; the game resumes here once one is chosen. */
  private void showSecondScreenApps() {
    pauseBack = this::showGameMenu;
    SecondScreenApps.show(this, pauseMenu, () -> closePauseMenu(true));
  }

  /** Switch Online style: four suspend points with screenshots, the automatic state, undo. */
  private void showSuspendMenu() {
    pauseBack = this::showGameMenu;
    SuspendPoints points = suspendPoints;
    if (points == null) return;
    Bitmap shot = frame.snapshot();
    new Thread(() -> {
      java.util.List<SuspendPoints.Slot> slots = points.list();
      main.post(() -> {
        if (pauseMenu == null) return;
        showSuspendEntries(slots, shot);
      });
    }, "EmuGo-suspend").start();
  }
  private void showSuspendEntries(java.util.List<SuspendPoints.Slot> slots, Bitmap shot) {
    java.util.List<RichRow.Entry> entries = new ArrayList<>();
    java.util.List<Runnable> actions = new ArrayList<>();
    if (undoAvailable) {
      entries.add(new RichRow.Entry(getString(R.string.undo_last_load),
          getString(R.string.undo_last_load_detail), null, null, false));
      actions.add(() -> {
        nativeCommand(UNDO_LOAD, null, 0);
        closePauseMenu(true);
      });
    }
    File auto = work == null ? null : new File(work, "state.sav");
    if (autoStates && auto != null && auto.exists()) {
      entries.add(new RichRow.Entry(getString(R.string.automatic_state),
          when(auto.lastModified()), null, null, false));
      actions.add(() -> confirmLoad(getString(R.string.automatic_state), () -> {
        nativeCommand(LOAD_SLOT, auto.getAbsolutePath(), 0);
        closePauseMenu(true);
      }, this::showSuspendMenu));
    }
    for (SuspendPoints.Slot slot : slots) {
      String title = getString(R.string.suspend_point_x, slot.number);
      String image = slot.image == null ? null : slot.image + "#" + slot.time;
      RichRow.Entry entry = new RichRow.Entry(title,
          slot.exists() ? when(slot.time) : getString(R.string.empty), null,
          slot.exists() ? image : null, !slot.exists());
      entries.add(slot.exists() && image != null ? entry.wide() : entry);
      actions.add(() -> showSlotMenu(slot, shot));
    }
    pauseMenu.replaceEntries(getString(R.string.suspend_points), null,
        entries.toArray(new RichRow.Entry[0]), index -> actions.get(index).run());
  }
  private String when(long time) {
    return android.text.format.DateUtils.formatDateTime(this, time,
        android.text.format.DateUtils.FORMAT_SHOW_DATE | android.text.format.DateUtils.FORMAT_SHOW_TIME
            | android.text.format.DateUtils.FORMAT_ABBREV_MONTH);
  }
  private void showSlotMenu(SuspendPoints.Slot slot, Bitmap shot) {
    pauseBack = this::showSuspendMenu;
    String title = getString(R.string.suspend_point_x, slot.number);
    int[] items = slot.exists()
        ? new int[] {R.string.load_suspend_point, R.string.save_here, R.string.delete}
        : new int[] {R.string.save_here};
    pauseMenu.replacePage(title, labels(items), -1, (d, choice) -> {
      int item = items[choice];
      if (item == R.string.load_suspend_point) {
        confirmLoad(title, () -> loadSlot(slot), () -> showSlotMenu(slot, shot));
      } else if (item == R.string.save_here) {
        if (!slot.exists()) {
          saveSlot(slot.number, shot);
          return;
        }
        pauseBack = () -> showSlotMenu(slot, shot);
        pauseMenu.replacePage(getString(R.string.overwrite_x, title),
            labels(R.string.cancel, R.string.overwrite), 0, (d2, w) -> {
              if (w == 1) saveSlot(slot.number, shot);
              else showSlotMenu(slot, shot);
            });
      } else if (item == R.string.delete) {
        pauseBack = () -> showSlotMenu(slot, shot);
        pauseMenu.replacePage(getString(R.string.delete_x, title),
            labels(R.string.cancel, R.string.delete), 0, (d2, w) -> {
              if (w != 1) {
                showSlotMenu(slot, shot);
                return;
              }
              new Thread(() -> {
                suspendPoints.delete(slot);
                main.post(this::showSuspendMenu);
              }, "EmuGo-suspend").start();
            });
      }
    });
  }
  /** Loading replaces the current game; Undo last load brings it back. */
  private void confirmLoad(String title, Runnable load, Runnable back) {
    pauseBack = back;
    pauseMenu.replacePage(getString(R.string.load_x, title),
        labels(R.string.cancel, R.string.load_suspend_point), 1, (d, w) -> {
          if (w == 1) load.run();
          else back.run();
        });
  }
  private void loadSlot(SuspendPoints.Slot slot) {
    closePauseMenu(false);
    new Thread(() -> {
      try {
        File state = suspendPoints.fetch(slot);
        nativeCommand(LOAD_SLOT, state.getAbsolutePath(), 0);
      } catch (Exception e) {
        main.post(() -> PocketNotice.show(this, R.string.suspend_point_failed));
      }
      main.post(() -> setPaused(false));
    }, "EmuGo-suspend").start();
  }
  private void saveSlot(int number, Bitmap shot) {
    savingSlot = number;
    savingShot = shot == null ? null
        : Bitmap.createScaledBitmap(shot, 480, Math.max(1, 480 * shot.getHeight() / shot.getWidth()),
            true);
    nativeCommand(SAVE_SLOT, suspendPoints.stagingFile(number).getAbsolutePath(), 0);
    closePauseMenu(true);
  }
  // Rewind: ZL+ZR pauses on a timeline; L and R move through it, A resumes there, B cancels.
  private void openRewind() {
    if (rewindOpen || menuShown || !coreRunning || !library.get("rewind", true) || net != null)
      return;
    rewindOpen = true;
    rewindReady = false;
    rewindPosition = 0;
    rewindDirection = 0;
    releaseAll();
    setPaused(true);
    Sounds.play(Sounds.Sound.REWIND);
    rewindOverlay = new RewindOverlay(this, library);
    addContentView(rewindOverlay, new ViewGroup.LayoutParams(-1, -1));
    rewindOverlay.show(0, 0, 0);
    nativeCommand(REWIND_OPEN, null, 0);
  }
  /** direction 1 goes back in time, -1 forward. */
  private void stepRewind(int direction) {
    if (!rewindReady) return;
    int next = Math.max(0, Math.min(rewindSteps, rewindPosition + direction));
    if (next == rewindPosition) return;
    rewindPosition = next;
    rewindOverlay.show(rewindSteps, rewindPosition, secondsPerStep);
    nativeCommand(REWIND_SEEK, null, rewindPosition);
  }
  private void finishRewind(int how, boolean resume) {
    if (!rewindOpen) return;
    rewindOpen = false;
    rewindReady = false;
    rewindDirection = 0;
    main.removeCallbacks(rewindRepeat);
    nativeCommand(how, null, 0);
    if (rewindOverlay != null) ((ViewGroup) rewindOverlay.getParent()).removeView(rewindOverlay);
    rewindOverlay = null;
    if (resume) setPaused(false);
  }
  /** Starts moving through the timeline (1 back, -1 forward) until released (0). */
  private void holdRewind(int direction) {
    if (direction == rewindDirection) return;
    rewindDirection = direction;
    main.removeCallbacks(rewindRepeat);
    if (direction == 0) return;
    repeatCount = 0;
    stepRewind(direction);
    main.postDelayed(rewindRepeat, 350);
  }
  // The D-pad as a hat or the left stick, pushed left or right on the timeline.
  private int stickDirection;
  private boolean rewindKey(KeyEvent e) {
    int code = e.getKeyCode();
    boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
    int direction = code == KeyEvent.KEYCODE_BUTTON_L1 || code == KeyEvent.KEYCODE_DPAD_LEFT ? 1
        : code == KeyEvent.KEYCODE_BUTTON_R1 || code == KeyEvent.KEYCODE_DPAD_RIGHT          ? -1
                                                                                             : 0;
    if (direction != 0) {
      if (down && e.getRepeatCount() == 0) holdRewind(direction);
      else if (!down && rewindDirection == direction) holdRewind(0);
      return true;
    }
    if (down && e.getRepeatCount() == 0) {
      if (code == KeyEvent.KEYCODE_BUTTON_A && rewindReady)
        finishRewind(REWIND_RESUME, true);
      else if (code == KeyEvent.KEYCODE_BUTTON_B || code == KeyEvent.KEYCODE_BACK)
        finishRewind(REWIND_CANCEL, true);
    }
    return true;
  }
  /** ZL and ZR held together, as keys or as analog triggers, open the timeline. */
  private void triggersChanged() {
    if ((zlKey || zlAxis) && (zrKey || zrAxis)) main.post(this::openRewind);
  }
  private void applyBorders() {
    String style = Borders.style(library);
    frame.setBorderStyle(style);
    if (Borders.CONSOLE.equals(style) && Borders.hasConsoleBezel(system))
      new Thread(() -> {
        Bitmap bezel = Borders.consoleBezel(this, system);
        main.post(() -> frame.setBezel(bezel));
      }, "EmuGo-bezel").start();
    else
      frame.setBezel(null);
  }
  // ---- Network play ----

  /** This player's name for the other side: Discord, RetroAchievements or the device. */
  static String playerName(Context context, Library library) {
    String name = DiscordPresence.playerName(context);
    if (name.isEmpty()) name = library.get("raUser", "");
    if (name == null || name.isEmpty())
      name = android.provider.Settings.Global.getString(
          context.getContentResolver(), android.provider.Settings.Global.DEVICE_NAME);
    return name == null || name.isEmpty() ? Build.MODEL : name;
  }

  /** Two linked Game Boys: each player sees and hears only their own. */
  private void dualScreen(int player) {
    setOption("tgbdual_gblink_enable", "enabled");
    setOption("tgbdual_single_screen_mp", player == 1 ? "player 1 only" : "player 2 only");
    setOption("tgbdual_audio_output", player == 1 ? "Game Boy #1" : "Game Boy #2");
  }

  /** Guest: the host's BIOS files, served from memory, and its core options. */
  private void applyHostSetup() throws IOException {
    NetGame.Setup setup = NetGame.setup;
    if (setup == null) return;
    for (java.util.Map.Entry<String, android.os.ParcelFileDescriptor> bios : setup.bios.entrySet()) {
      File target = new File(work, bios.getKey());
      target.getParentFile().mkdirs();
      target.delete();
      int fd = nativeMapFile(target.getPath(), bios.getValue().getFd());
      if (fd >= 0)
        try {
          android.system.Os.symlink("/proc/self/fd/" + fd, target.getPath());
        } catch (android.system.ErrnoException ignored) {
        }
    }
    for (java.util.Map.Entry<String, String> option : setup.options.entrySet())
      setOption(option.getKey(), option.getValue());
  }

  /** The BIOS files in the core's system folder, as prepareBios placed them. */
  private java.util.List<File> biosFiles() {
    java.util.List<File> files = new ArrayList<>();
    if (info != null)
      for (String[] entry : info.bios) {
        File file = new File(work, entry[1]);
        if (file.isFile() && file.length() > 0) files.add(file);
      }
    for (String name : new String[] {"gb_bios.bin", "gbc_bios.bin", "gba_bios.bin", "scph5501.bin"}) {
      File file = new File(work, name);
      if (file.isFile() && file.length() > 0 && !files.contains(file)) files.add(file);
    }
    return files;
  }

  /** Core options and BIOS files for the guest, so both run exactly the same machine. */
  private byte[] setupPayload() throws IOException {
    java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
    java.io.DataOutputStream out = new java.io.DataOutputStream(bytes);
    out.writeInt(coreOptions.size());
    for (java.util.Map.Entry<String, String> option : coreOptions.entrySet()) {
      out.writeUTF(option.getKey());
      out.writeUTF(option.getValue());
    }
    java.util.List<File> files = biosFiles();
    out.writeInt(files.size());
    String root = work.getCanonicalPath() + File.separator;
    for (File file : files) {
      String name = file.getCanonicalPath().startsWith(root)
          ? file.getCanonicalPath().substring(root.length()) : file.getName();
      byte[] data;
      try (java.io.InputStream in = new FileInputStream(file)) {
        data = NetSession.readAll(in);
      }
      out.writeUTF(name);
      out.writeInt(data.length);
      out.write(data);
    }
    return bytes.toByteArray();
  }

  /** The borrowed game the host sent, served from memory under its own name. */
  private File linkBorrowed() throws IOException {
    File content = freshFolder("content");
    String name = NetGame.borrowedName == null ? "game.rom" : NetGame.borrowedName;
    File target = new File(content, name);
    android.os.ParcelFileDescriptor file = NetGame.borrowed;
    int fd = nativeMapFile(target.getPath(), file.getFd());
    if (fd < 0) throw new IOException(getString(R.string.could_not_open_rom));
    try {
      android.system.Os.symlink("/proc/self/fd/" + fd, target.getPath());
    } catch (android.system.ErrnoException ignored) {
    }
    return target;
  }

  private void showPlayTogetherMenu() {
    boolean fromGame = linkMenuShown;
    // Opened by the game itself: back means not now, and the game never stopped.
    pauseBack = fromGame ? () -> closePauseMenu(true) : this::showGameMenu;
    boolean cable = "gba".equals(system) && !NetGame.gbaWirelessOnly(loadedRom)
        && !(fromGame && linkRequestKind == LINK_WIRELESS);
    java.util.List<String> rows = new java.util.ArrayList<>(java.util.Arrays.asList(
        labels(R.string.nearby_wifi_direct, R.string.online_with_a_code)));
    // A friend hosts: this game is saved and the join screen opens, own game and save ready.
    int joinRow = soloGba ? rows.size() : -1;
    if (soloGba) rows.add(getString(R.string.join_a_friend));
    int pairRow = cable ? rows.size() : -1;
    int singlePakRow = -1;
    if (cable) {
      rows.add(getString(R.string.on_this_device));
      // Single-pak games send themselves to a GBA without a cartridge: that needs the BIOS.
      if (hasGbaBios()) {
        singlePakRow = rows.size();
        rows.add(getString(R.string.player_two_without_cartridge) + ": "
            + getString(singlePakChoice ? R.string.on : R.string.off));
      }
    }
    int notNowRow = fromGame ? rows.size() : -1;
    if (fromGame) rows.add(getString(R.string.not_now));
    int singlePak = singlePakRow, notNow = notNowRow;
    pauseMenu.replacePage(getString(fromGame ? R.string.link_cable : R.string.play_together),
        fromGame ? getString(linkRequestKind == LINK_WIRELESS ? R.string.wireless_request_detail
                                                              : R.string.link_request_detail,
                       gameTitle)
            : getString(cable ? R.string.play_together_gba_detail : R.string.play_together_detail),
        rows.toArray(new String[0]), -1, (d, w) -> {
          if (w == 0) startHosting();
          else if (w == 1) startOnlineHosting();
          else if (w == joinRow) joinFriend();
          else if (w == pairRow) restartForPair();
          else if (w == singlePak) {
            singlePakChoice = !singlePakChoice;
            showPlayTogetherMenu();
          } else if (w == notNow) {
            closePauseMenu(true);
          }
        });
  }

  /** Called by the core thread: the game waits on its link screen for another GBA. */
  @SuppressWarnings("unused")
  void onLinkRequest(int kind) {
    String code = gbaGameCode();
    android.util.Log.i("EmuGo-link", "the game " + code + (kind == LINK_WIRELESS
        ? " is looking for a Wireless Adapter"
        : " is waiting for a link cable ("
            + (kind == LINK_NO_CARTRIDGE ? "to send itself to a GBA without a cartridge"
                                         : "for a GBA with its own cartridge") + ")"));
    if (!NetGame.linkMenuOnRequest(code)) return;
    // Emerald waits on no link screen: only its wireless counter opens the menu.
    if (NetGame.wirelessCounter(code) != null && kind != LINK_WIRELESS) return;
    main.post(() -> {
      if (isFinishing() || menuShown || net != null || !soloGba || rewindOpen) return;
      linkRequestKind = kind;
      // Single-pak: player 2's GBA starts without a cartridge and is sent the game.
      singlePakChoice = kind == LINK_NO_CARTRIDGE && hasGbaBios();
      menu(false);
      linkMenuShown = true;
      showPlayTogetherMenu();
    });
  }

  /** The four letters at 0xAC of a GBA cartridge's header, such as AMKP. */
  private String gbaGameCode() {
    File rom = loadedRom;
    if (rom == null) return "";
    try (java.io.RandomAccessFile in = new java.io.RandomAccessFile(rom, "r")) {
      byte[] code = new byte[4];
      in.seek(0xAC);
      in.readFully(code);
      return new String(code, java.nio.charset.StandardCharsets.US_ASCII);
    } catch (IOException e) {
      return "";
    }
  }

  /** Saves this game and opens Home's join screen; the friend's session takes it from there. */
  private void joinFriend() {
    closePauseMenu(false);
    setPaused(true);
    File state = new File(getFilesDir(), "run/join.state");
    state.delete();
    NetJoin.carriedState = null;
    afterCarryState = () -> {
      nativeSetVariable("emugo_dualgba_carry", "now");
      NetJoin.carriedGameUri = getIntent().getStringExtra("uri");
      NetJoin.carriedState = state.length() > 0 ? state : null;
      openJoinScreen();
    };
    nativeSetVariable("emugo_dualgba_carry", "entry");
    nativeCommand(SAVE_SLOT, state.getAbsolutePath(), 0);
  }

  private void openJoinScreen() {
    nativeFlush();
    nativeStop();
    Intent home = new Intent(this, MainActivity.class)
                      .putExtra(MainActivity.EXTRA_JOIN_GAME, true)
                      .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    startActivity(home, ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle());
    finish();
  }

  private boolean hasGbaBios() {
    try {
      return library.findChild(library.findChild(library.rootDocument(), "bios"), "gba.bin") != null;
    } catch (Exception e) {
      return false;
    }
  }

  /** The two-GBA core's settings for this device: whose system, the cartridges, the clock. */
  private void dualGbaOptions() {
    setOption("emugo_dualgba_mode", "linked");
    setOption("emugo_dualgba_player", guest ? "2" : "1");
    setOption("emugo_dualgba_view", dualLocal ? "both" : "own");
    if (!guest) {
      // A guest takes these from the host's setup, so both devices build the same two systems.
      setOption("emugo_dualgba_rom2",
          getIntent().getBooleanExtra("dualSinglePak", false) ? "none" : "same");
      setOption("emugo_dualgba_link",
          getIntent().getBooleanExtra("dualWireless", false) ? "wireless" : "cable");
      setOption("emugo_dualgba_clock", String.valueOf(System.currentTimeMillis() / 1000));
      setOption("emugo_dualgba_intro", library.get("bootIntros", true) ? "on" : "off");
    }
    // The other player's save and cartridge arrive from the guest, if it brings its own; nothing
    // of an earlier guest's stays behind.
    new File(work, "dualgba_other.sav").delete();
    new File(work, "dualgba_state2.st").delete();
    if (!getIntent().getBooleanExtra("dualCarried", false))
      new File(work, "dualgba_state1.st").delete();
    if (!guest) {
      new File(work, "dualgba_rom2.gba").delete();
      new File(work, "dualgba_rom2.gba.part").delete();
    }
    if (!guest) return;
    String rom2 = getIntent().getStringExtra("dualRom2Uri");
    if (rom2 != null) {
      // This device's own, different cartridge for its GBA; the host has received a copy.
      try (InputStream in = getContentResolver().openInputStream(Uri.parse(rom2));
          OutputStream out = new FileOutputStream(new File(work, "dualgba_rom2.gba"))) {
        if (in != null) copy(in, out);
      } catch (IOException e) {
        android.util.Log.w("EmuGo-net", "own cartridge unreadable: " + e);
      }
      setOption("emugo_dualgba_rom2", "file");
    }
    if (ownSaveStem != null) restoreOwnSave();
  }

  /** The guest's own save as its GBA's save RAM, so the scratch folder never starts empty. */
  private void restoreOwnSave() {
    try {
      Uri dir = library.findChild(library.ensureEmugo(), "saves");
      Uri source = library.findChild(dir, ownSaveStem + ".srm");
      if (source == null) source = library.findChild(dir, ownSaveStem + ".sav");
      if (source == null) return;
      try (InputStream in = getContentResolver().openInputStream(source);
          OutputStream out = new FileOutputStream(new File(work, "save.srm"))) {
        copy(in, out);
      }
    } catch (Exception e) {
      android.util.Log.w("EmuGo-net", "own save unreadable: " + e);
    }
  }

  /** Host: the guest's cartridge, in 1 MB pieces, then what it is and the guest's save. */
  private void receiveGuestRom(byte[] piece) {
    try {
      if (guestRom == null)
        guestRom = new FileOutputStream(new File(work, "dualgba_rom2.gba.part"));
      guestRom.write(piece);
    } catch (IOException e) {
      android.util.Log.w("EmuGo-net", "guest cartridge: " + e);
    }
  }

  private void receiveGuestCart(byte[] payload) throws IOException {
    java.io.DataInputStream in =
        new java.io.DataInputStream(new java.io.ByteArrayInputStream(payload));
    boolean ownGame = in.readBoolean();
    String md5 = in.readUTF();
    byte[] save = new byte[Math.max(0, Math.min(in.readInt(), 1 << 20))];
    in.readFully(save);
    if (guestRom != null) {
      guestRom.close();
      guestRom = null;
    }
    File part = new File(work, "dualgba_rom2.gba.part");
    File rom2 = new File(work, "dualgba_rom2.gba");
    if (ownGame && part.exists() && md5.equals(NetGame.md5(new FileInputStream(part)))
        && part.renameTo(rom2)) {
      setOption("emugo_dualgba_rom2", "file");
    } else {
      part.delete();
      if (!"none".equals(coreOptions.get("emugo_dualgba_rom2")))
        setOption("emugo_dualgba_rom2", "same");
    }
    File other = new File(work, "dualgba_other.sav");
    if (save.length > 0) {
      try (OutputStream out = new FileOutputStream(other)) {
        out.write(save);
      }
    } else {
      other.delete();
    }
    android.util.Log.i("EmuGo-net", "guest cartridge: " + (ownGame ? "its own game" : "this game")
        + ", save " + save.length + " bytes");
  }

  /** Two players on this device: both GBAs side by side, the second controller is player 2. */
  private void restartForPair() {
    carryRunningGame(carried -> {
      Intent restart = new Intent(getIntent())
                           .putExtra("core", NetGame.DUAL_GBA_CORE)
                           .putExtra("dualLocal", true)
                           .putExtra("dualCarried", carried)
                           .putExtra("dualSinglePak", singlePakChoice);
      restartWith(restart);
    });
  }

  /**
   * A GBA game played alone goes into a link session as it is: its state becomes player 1's
   * start in the two-GBA core's folder. Then restart runs, told whether that worked.
   */
  private void carryRunningGame(java.util.function.Consumer<Boolean> restart) {
    if (!soloGba) {
      restart.accept(false);
      return;
    }
    File folder = new File(getFilesDir(),
        "run/" + fileTitle.replaceAll("[^a-zA-Z0-9._-]", "_") + ".dualgba");
    folder.mkdirs();
    File state = new File(folder, "dualgba_state1.st");
    state.delete();
    afterCarryState = () -> {
      nativeSetVariable("emugo_dualgba_carry", "now");
      restart.accept(state.length() > 0);
    };
    // A game waiting on its link screen goes in as that screen opened, to see the cable.
    nativeSetVariable("emugo_dualgba_carry", "entry");
    nativeCommand(SAVE_SLOT, state.getAbsolutePath(), 0);
  }

  /** Back to one GBA with the system's usual core. */
  private void restartAlone() {
    continueAlone(0, soloIntent(getIntent().getStringExtra("uri"), gameTitle, fileTitle, saveStem));
  }

  /** A game of this device's library alone, as Home starts it. */
  private Intent soloIntent(String uri, String title, String file, String stem) {
    Library.SystemInfo systemInfo = Library.system(system);
    return new Intent(this, CoreActivity.class)
        .putExtra("uri", uri)
        .putExtra("core", systemInfo != null ? systemInfo.core : "mgba")
        .putExtra("system", system)
        .putExtra("systemName", getIntent().getStringExtra("systemName"))
        .putExtra("title", title)
        .putExtra("fileTitle", file)
        .putExtra("saveStem", stem);
  }

  /**
   * After two linked GBAs: player (0 or 1) plays on alone from where the session left its
   * system, save included, in the game that solo intent starts.
   */
  private void continueAlone(int player, Intent solo) {
    File container = new File(work, "dualgba_end.st");
    container.delete();
    String file = solo.getStringExtra("fileTitle");
    File folder = new File(getFilesDir(),
        "run/" + (file == null ? "game" : file).replaceAll("[^a-zA-Z0-9._-]", "_"));
    afterCarryState = () -> {
      boolean ok = extractPlayerState(container, player, new File(folder, "dualgba_solo.st"));
      container.delete();
      restartWith(solo.putExtra("soloCarried", ok));
    };
    nativeCommand(SAVE_SLOT, container.getAbsolutePath(), 0);
  }

  /** The two-GBA state is [frame][length, state] for each system; one system's goes to out. */
  private static boolean extractPlayerState(File container, int player, File out) {
    try (java.io.RandomAccessFile in = new java.io.RandomAccessFile(container, "r")) {
      long at = 4;
      for (int i = 0; ; i++) {
        in.seek(at);
        byte[] word = new byte[4];
        in.readFully(word);
        long length = (word[0] & 0xffL) | (word[1] & 0xffL) << 8 | (word[2] & 0xffL) << 16
            | (word[3] & 0xffL) << 24;
        if (length <= 0 || at + 4 + length > in.length()) return false;
        if (i == player) {
          byte[] state = new byte[(int) length];
          in.readFully(state);
          out.getParentFile().mkdirs();
          try (OutputStream o = new FileOutputStream(out)) {
            o.write(state);
          }
          return true;
        }
        at += 4 + length;
      }
    } catch (IOException e) {
      android.util.Log.w("EmuGo-net", "linked state unreadable: " + e);
      return false;
    }
  }

  private void restartWith(Intent restart) {
    closePauseMenu(false);
    setPaused(true);
    nativeFlush();
    nativeStop();
    startActivity(restart, ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle());
    finish();
  }

  private static final int NEARBY_PERMISSION = 41;

  private void startHosting() {
    if (checkSelfPermission(WifiDirect.permission())
        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
      requestPermissions(new String[] {WifiDirect.permission()}, NEARBY_PERMISSION);
      return;
    }
    if (!WifiDirect.on(this)) {
      WifiDirect.whenOn(this, () -> {
        if (pauseMenu != null && net == null) startHosting();
      });
      pauseBack = this::stopHosting;
      pauseMenu.replacePage(getString(R.string.wifi_is_off_title), getString(R.string.wifi_is_off),
          labels(R.string.turn_on_wifi, R.string.cancel), -1, (d, w) -> {
            if (w == 0) WifiDirect.showSwitch(this);
            else stopHosting();
          });
      WifiDirect.showSwitch(this);
      return;
    }
    wifi = new WifiDirect(this);
    if (!wifi.available()) {
      PocketNotice.show(this, R.string.wifi_direct_unavailable);
      return;
    }
    pauseBack = this::stopHosting;
    pauseMenu.replacePage(getString(R.string.getting_ready), null, labels(R.string.cancel), -1,
        (d, w) -> stopHosting());
    Library.Game game = currentGame();
    new Thread(() -> {
      try {
        netGame = describeGame();
        server = new java.net.ServerSocket();
        server.setReuseAddress(true);
        server.bind(new java.net.InetSocketAddress(WifiDirect.PORT));
        int port = server.getLocalPort();
        main.post(() -> wifi.host(playerName(this, library), gameTitle,
            getIntent().getStringExtra("systemName"), port, ok -> {
              if (!ok) {
                stopHosting();
                PocketNotice.show(this, R.string.wifi_direct_unavailable);
                return;
              }
              showWaitingForPlayer();
              acceptNext();
            }));
      } catch (Exception e) {
        main.post(() -> {
          stopHosting();
          PocketNotice.show(this, R.string.wifi_direct_unavailable);
        });
      }
    }, "EmuGo-host").start();
  }

  /** What is played, for the guest: blocking (hashes the game and core). */
  private NetGame describeGame() throws IOException {
    Library.Game game = currentGame();
    NetGame description = new NetGame();
    description.system = system;
    description.core = getIntent().getStringExtra("core");
    description.title = gameTitle;
    description.fileTitle = fileTitle;
    description.saveStem = saveStem;
    description.md5 = NetGame.md5(this, game.uri);
    description.extension = loadedRom == null ? "" : loadedRom.getName();
    description.size = loadedRom == null ? 0 : loadedRom.length();
    description.canSend =
        NetGame.sendable(info == null ? Library.Media.COPY : info.media, loadedRom);
    try (java.io.InputStream in = new FileInputStream(runningCore)) {
      description.coreMd5 = NetGame.md5(in);
    }
    description.link = NetGame.linkSystem(system, description.core);
    return description;
  }

  // ---- Online with a code ----
  private Online onlineHost;
  private String onlineCode;
  private boolean hostingOnline;
  private LinkTunnel tunnel;
  private final Runnable codeExpired = () -> {
    if (hostingOnline && net == null) startOnlineHosting(); // a new code every ten minutes
  };

  private void startOnlineHosting() {
    closeServer();
    hostingOnline = true;
    pauseBack = this::stopHosting;
    pauseMenu.replacePage(getString(R.string.getting_ready), null, labels(R.string.cancel), -1,
        (d, w) -> stopHosting());
    new Thread(() -> {
      try {
        NetGame description = describeGame();
        main.post(() -> {
          if (!hostingOnline || pauseMenu == null) return;
          netGame = description;
          onlineCode = Online.newCode();
          String code = onlineCode;
          onlineHost = Online.host(code, playerName(this, library), () -> {
            if (code.equals(onlineCode)) showCode();
          }, (link, guestName) -> {
            try {
              NetSession session = NetSession.accept(link);
              main.post(() -> askToJoin(session));
            } catch (IOException e) {
              link.close();
            }
          });
          main.removeCallbacks(codeExpired);
          main.postDelayed(codeExpired, Online.VALID_MS);
        });
      } catch (IOException e) {
        main.post(() -> {
          stopHosting();
          PocketNotice.show(this, R.string.could_not_start_session);
        });
      }
    }, "EmuGo-host").start();
  }

  private void showCode() {
    if (pauseMenu == null || onlineCode == null) return;
    pauseBack = this::stopHosting;
    CodeView view = new CodeView(this, library, ThemePalette.resolve(this, library).foreground);
    view.show(onlineCode);
    pauseMenu.replacePage(getString(R.string.your_code), getString(R.string.your_code_detail),
        view, labels(R.string.stop_waiting), -1, (d, w) -> stopHosting());
  }

  @Override
  public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
    super.onRequestPermissionsResult(code, permissions, results);
    if (code != NEARBY_PERMISSION || pauseMenu == null) return;
    if (results.length > 0 && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED)
      startHosting();
    else
      PocketNotice.show(this, R.string.nearby_permission_needed);
  }

  private void showWaitingForPlayer() {
    if (pauseMenu == null) return;
    pauseBack = this::stopHosting;
    pauseMenu.replacePage(getString(R.string.waiting_for_player),
        getString(R.string.waiting_for_player_detail), labels(R.string.stop_waiting), -1,
        (d, w) -> stopHosting());
  }

  /** Waits for the next player on the server socket; each one is asked about on screen. */
  private void acceptNext() {
    java.net.ServerSocket socket = server;
    if (socket == null) return;
    new Thread(() -> {
      try {
        NetSession session = NetSession.accept(socket.accept());
        main.post(() -> askToJoin(session));
      } catch (IOException e) {
        // Closed by stopHosting, or a stranger: wait for the next one while still hosting.
        if (server != null && !server.isClosed()) main.post(this::acceptNext);
      }
    }, "EmuGo-accept").start();
  }

  private void askToJoin(NetSession session) {
    if (pauseMenu == null || net != null) {
      session.send(NetSession.REFUSE, NetSession.text("busy"));
      session.closeAfterSending();
      return;
    }
    Sounds.play(Sounds.Sound.PLAYER_JOINED);
    pauseBack = () -> refuse(session);
    pauseMenu.replacePage(getString(R.string.x_wants_to_join, session.peerName), null,
        labels(R.string.let_them_join, R.string.refuse), -1, (d, w) -> {
          if (w == 0) admit(session);
          else refuse(session);
        });
  }

  private void refuse(NetSession session) {
    session.send(NetSession.REFUSE, NetSession.text("refused"));
    session.closeAfterSending();
    if (hostingOnline) {
      showCode(); // the code stays valid for someone else
      return;
    }
    showWaitingForPlayer();
    acceptNext();
  }

  private void admit(NetSession session) {
    String linkCore = linkCore();
    if (linkCore != null) {
      restartForLink(session, linkCore);
      return;
    }
    if (wifi != null) wifi.sessionStarted();
    net = session;
    session.setInputs(CoreActivity::nativeNetRemote);
    session.start(netListener);
    new Thread(() -> {
      try (BackgroundWork.Scope ignored = BackgroundWork.begin()) {
        session.send(NetSession.SETUP, setupPayload());
        session.send(NetSession.GAME, netGame.encode());
      } catch (IOException e) {
        session.close();
      }
    }, "EmuGo-setup").start();
    for (int i = 0; i < 3; i++) main.postDelayed(session::ping, 150L * i);
    pauseBack = () -> {};
    pauseMenu.replacePage(getString(R.string.getting_ready),
        getString(R.string.x_is_getting_ready, session.peerName), labels(R.string.cancel), -1,
        (d, w) -> leaveSession());
  }

  private void stopHosting() {
    WifiDirect.stopWaiting(this);
    hostingOnline = false;
    closeServer();
    if (wifi != null && net == null) {
      wifi.stop();
      wifi = null;
    }
    if (pauseMenu != null) {
      if (linkMenuShown) showPlayTogetherMenu();
      else showGameMenu();
    }
  }

  private void closeServer() {
    // A code is for one player: once someone is in, or hosting stops, it is gone.
    Online host = onlineHost;
    onlineHost = null;
    onlineCode = null;
    main.removeCallbacks(codeExpired);
    if (host != null) host.stop();
    java.net.ServerSocket socket = server;
    server = null;
    if (socket != null)
      try {
        socket.close();
      } catch (IOException ignored) {
      }
  }

  /** The host streams its game file to a guest without it, in 1 MB pieces. */
  private void sendGame(NetSession session) {
    File file = loadedRom;
    new Thread(() -> {
      try (BackgroundWork.Scope ignored = BackgroundWork.begin();
           java.io.InputStream in = new FileInputStream(file)) {
        byte[] details = NetMetadata.pack(library, currentGame());
        if (details != null) session.send(NetSession.METADATA, details);
        byte[] buffer = new byte[1 << 20];
        long sent = 0, total = file.length();
        sendingTotal = total;
        showSendProgress(session, 0);
        int n;
        while ((n = in.read(buffer)) > 0 && !session.closed()) {
          session.awaitAck(sent);
          session.send(NetSession.GAME_DATA, java.util.Arrays.copyOf(buffer, n));
          sent += n;
        }
        session.send(NetSession.GAME_END, new byte[0]);
      } catch (IOException e) {
        session.close();
      }
    }, "EmuGo-send").start();
  }

  private long sendingTotal;
  private int shownSendPercent = -1;

  /** The percentage is what the guest confirmed, so both screens show the same number. */
  private void showSendProgress(NetSession session, long received) {
    int percent = (int) (Math.min(received, sendingTotal) * 100 / Math.max(1, sendingTotal));
    main.post(() -> {
      if (pauseMenu == null || net != session || percent == shownSendPercent) return;
      shownSendPercent = percent;
      pauseMenu.replacePage(getString(R.string.sending_game),
          getString(R.string.percent_x, percent), labels(R.string.cancel), -1,
          (d, w) -> leaveSession());
    });
  }

  private File netStateFile() {
    return new File(work, "net.state");
  }

  private final NetSession.Listener netListener = new NetSession.Listener() {
    @Override
    public void onMessage(int type, byte[] payload) {
      NetSession session = net;
      if (session == null) return;
      try {
        switch (type) {
          case NetSession.SEND_CORE:
            if (!guest) {
              File core = runningCore;
              new Thread(() -> {
                try (BackgroundWork.Scope ignored = BackgroundWork.begin();
                     java.io.InputStream in = new FileInputStream(core)) {
                  session.send(NetSession.CORE, NetSession.readAll(in));
                } catch (IOException e) {
                  session.close();
                }
              }, "EmuGo-send-core").start();
            }
            break;
          case NetSession.SEND_GAME:
            if (!guest && netGame.canSend) sendGame(session);
            break;
          case NetSession.GUEST_ROM:
            if (!guest && dualGba) receiveGuestRom(payload);
            break;
          case NetSession.GUEST_CART:
            if (!guest && dualGba) receiveGuestCart(payload);
            break;
          case NetSession.GUEST_STATE:
            // The guest's game continues where it was, as player 2's system.
            if (!guest && dualGba) {
              try (OutputStream out = new FileOutputStream(new File(work, "dualgba_state2.st"))) {
                out.write(payload);
              }
              android.util.Log.i("EmuGo-net", "guest continues its running game");
            }
            break;
          case NetSession.GAME_ACK:
            if (!guest) showSendProgress(session, session.acked());
            break;
          case NetSession.READY:
            // The game starts afresh for both: the boot plays on both screens, from the host's BIOS.
            if (!guest && netGame.link && NetGame.netpacketLink(netGame.core)) {
              // gpSP: both games start afresh and the link runs through this session.
              link = true;
              setOption("gpsp_serial", "auto");
              nativeCommand(RELOAD, null, 0);
            } else if (!guest && netGame.link) {
              // Two Game Boys and a cable: this one becomes the cable's server and starts afresh.
              link = true;
              new Thread(() -> {
                linkPort = freeLinkPort();
                android.util.Log.i("EmuGo-net", "link cable server on port " + linkPort);
                main.post(() -> {
                  setOption("gambatte_gb_link_mode", "Network Server");
                  setOption("gambatte_gb_link_network_port", linkPort);
                  nativeCommand(RELOAD, null, 0);
                });
              }, "EmuGo-port").start();
            } else if (!guest) {
              nativeCommand(NET_HOST, netStateFile().getAbsolutePath(), session.inputDelay() | 256);
            }
            break;
          case NetSession.STATE: {
            if (!guest) break;
            java.io.DataInputStream in =
                new java.io.DataInputStream(new java.io.ByteArrayInputStream(payload));
            int delay = in.readInt();
            writeInflated(in, netStateFile());
            nativeCommand(NET_GUEST, netStateFile().getAbsolutePath(), delay);
            break;
          }
          case NetSession.RESYNC: {
            if (!guest) break;
            java.io.DataInputStream in =
                new java.io.DataInputStream(new java.io.ByteArrayInputStream(payload));
            int frame = in.readInt();
            writeInflated(in, netStateFile());
            nativeCommand(NET_RESYNC_LOAD, netStateFile().getAbsolutePath(), frame);
            break;
          }
          case NetSession.CHECK:
            // The host found the two games out of step: the guest gets the host's state.
            if (!guest) nativeCommand(NET_RESYNC_SAVE, netStateFile().getAbsolutePath(), 0);
            break;
          case NetSession.LINK_OPEN:
            if (tunnel != null) tunnel.opened();
            break;
          case NetSession.LINK_GO:
            if (guest && "netpacket".equals(NetSession.text(payload))) {
              setOption("gpsp_serial", "auto");
              session.packets = CoreActivity::nativeLinkPacket;
              nativeLinkStart(false);
              linkStarted(session);
              linkGo.countDown();
            } else if (guest) {
              linkPort = NetSession.text(payload);
              if (session.online) {
                tunnel = LinkTunnel.guest(session);
                session.cable = tunnel::received;
              }
              connectLinkCable();
              linkStarted(session);
              linkGo.countDown();
            }
            break;
          case NetSession.PAUSE:
            otherPaused = payload.length > 0 && payload[0] == 1;
            updateNetStatus();
            break;
          default:
            break;
        }
      } catch (IOException e) {
        session.close();
      }
    }

    @Override
    public void onClosed(String reason) {
      sessionEnded(reason);
    }
  };

  private boolean otherPaused, waitingForOther;
  private final java.util.List<Long> resyncTimes = new ArrayList<>();
  private android.net.wifi.WifiManager.WifiLock lowLatency;

  /** Wi-Fi power saving adds latency; it is off while a session runs. */
  private void holdLowLatency(boolean hold) {
    if (hold && lowLatency == null) {
      android.net.wifi.WifiManager wifi =
          getApplicationContext().getSystemService(android.net.wifi.WifiManager.class);
      if (wifi == null) return;
      lowLatency = wifi.createWifiLock(
          android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "EmuGo netplay");
      lowLatency.setReferenceCounted(false);
      lowLatency.acquire();
    } else if (!hold && lowLatency != null) {
      lowLatency.release();
      lowLatency = null;
    }
  }

  // The overlay waits a second, so short gaps in the link do not make it flash.
  private final Runnable showWaiting = () -> {
    waitingForOther = true;
    updateNetStatus();
  };

  private static void writeInflated(java.io.InputStream in, File target) throws IOException {
    try (java.io.InputStream inflated = new java.util.zip.InflaterInputStream(in);
         java.io.OutputStream out = new FileOutputStream(target)) {
      copy(inflated, out);
    }
  }

  /** Sends a state file compressed: STATE with the input delay, RESYNC with the frame. */
  private void sendState(NetSession session, int type, int header) {
    File file = netStateFile();
    new Thread(() -> {
      try {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        java.io.DataOutputStream out = new java.io.DataOutputStream(bytes);
        out.writeInt(header);
        java.util.zip.DeflaterOutputStream deflated = new java.util.zip.DeflaterOutputStream(
            out, new java.util.zip.Deflater(1));
        try (java.io.InputStream in = new FileInputStream(file)) {
          copy(in, deflated);
        }
        deflated.finish();
        session.send(type, bytes.toByteArray());
      } catch (IOException e) {
        session.close();
      }
    }, "EmuGo-state").start();
  }

  /** Main thread, from onCommand: the network commands' results. */
  private void netCommandDone(int kind, int value) {
    NetSession session = net;
    if (session == null) return;
    switch (kind) {
      case NET_HOST:
        holdLowLatency(true);
        if (value == 0) {
          leaveSession();
          PocketNotice.show(this, R.string.could_not_start_session);
          return;
        }
        sendState(session, NetSession.STATE, session.inputDelay());
        closeServer();
        netPlaying = true;
        audioReset = true;
        Sounds.play(Sounds.Sound.CONNECTED);
        raPopup.show(getString(R.string.playing_with_x, session.peerName), null, null);
        if (pauseMenu != null) closePauseMenu(true);
        else setPaused(false);
        break;
      case NET_GUEST:
        holdLowLatency(true);
        if (value == 0) {
          leaveSession();
          return;
        }
        netPlaying = true;
        audioReset = true;
        Sounds.play(Sounds.Sound.CONNECTED);
        raPopup.show(getString(R.string.playing_with_x, session.peerName), null, null);
        break;
      case RELOAD:
        if (value == 0) {
          leaveSession();
          PocketNotice.show(this, R.string.could_not_start_session);
          return;
        }
        if (NetGame.netpacketLink(netGame.core)) {
          session.packets = CoreActivity::nativeLinkPacket;
          nativeLinkStart(true);
          session.send(NetSession.LINK_GO, NetSession.text("netpacket"));
          closeServer();
          linkStarted(session);
          if (pauseMenu != null) closePauseMenu(true);
          else setPaused(false);
          break;
        }
        // The cable's server is listening now; the guest can start and connect. Online, the
        // cable runs through the session.
        if (session.online) {
          tunnel = LinkTunnel.host(session, Integer.parseInt(linkPort));
          session.cable = tunnel::received;
        }
        session.send(NetSession.LINK_GO, NetSession.text(linkPort));
        closeServer();
        linkStarted(session);
        if (pauseMenu != null) closePauseMenu(true);
        else setPaused(false);
        break;
      case NET_RESYNC_SAVE: {
        // A game that keeps drifting apart cannot be played together; better to end clearly
        // than to keep jumping the guest back.
        long now = android.os.SystemClock.uptimeMillis();
        resyncTimes.add(now);
        resyncTimes.removeIf(t -> now - t > 30000);
        if (resyncTimes.size() > 4) {
          android.util.Log.w("EmuGo-net", "games keep drifting apart, ending the session");
          resyncTimes.clear();
          PocketNotice.show(this, R.string.out_of_sync);
          leaveSession();
          break;
        }
        if (value >= 0) sendState(session, NetSession.RESYNC, value);
        break;
      }
      default:
        break;
    }
  }

  private void linkStarted(NetSession session) {
    holdLowLatency(true);
    netPlaying = true;
    audioReset = true;
    Sounds.play(Sounds.Sound.CONNECTED);
    raPopup.show(getString(R.string.link_cable_with_x, session.peerName), null, null);
  }

  /** Guest: the link cable connects to the host, the Wi-Fi Direct group owner. */
  private void connectLinkCable() {
    // Online the emulator plugs into the tunnel's stand-in server on this device.
    if (tunnel != null) linkPort = String.valueOf(tunnel.port());
    byte[] address = tunnel != null ? new byte[] {127, 0, 0, 1} : net.peerAddress().getAddress();
    String digits = String.format(Locale.ROOT, "%03d%03d%03d%03d", address[0] & 255,
        address[1] & 255, address[2] & 255, address[3] & 255);
    setOption("gambatte_gb_link_mode", "Network Client");
    setOption("gambatte_gb_link_network_port", linkPort);
    for (int i = 0; i < 12; i++)
      setOption("gambatte_gb_link_network_server_ip_" + (i + 1), String.valueOf(digits.charAt(i)));
  }

  /** Called by the core thread with a packet of the core's own link (gpSP). */
  void onLinkPacket(byte[] data) {
    NetSession session = net;
    if (session != null) session.send(NetSession.NETPACKET, data);
  }

  /** Called by the core thread with this side's input for a frame. */
  void onNetInput(int frame, int buttons, int lx, int ly, int rx, int ry) {
    NetSession session = net;
    if (session != null) session.sendInput(frame, buttons, lx, ly, rx, ry);
  }

  /** Called by the core thread with a RAM checksum; the host compares it with the guest's. */
  void onNetCheck(int frame, int crc) {
    NetSession session = net;
    if (session != null && session.sendCheck(frame, crc))
      nativeCommand(NET_RESYNC_SAVE, netStateFile().getAbsolutePath(), 0);
  }

  /** Called by the core thread when it starts or stops waiting for the other player. */
  void onNetWait(boolean waiting) {
    main.post(() -> {
      main.removeCallbacks(showWaiting);
      if (waiting) {
        main.postDelayed(showWaiting, 700);
      } else {
        waitingForOther = false;
        updateNetStatus();
      }
    });
  }

  private void updateNetStatus() {
    NetSession session = net;
    boolean show = session != null && netPlaying && (waitingForOther || otherPaused) && !paused;
    if (!show) {
      if (netStatus != null) netStatus.setVisibility(View.GONE);
      return;
    }
    if (netStatus == null) {
      netStatus = new TextView(this);
      netStatus.setTextColor(0xffffffff);
      netStatus.setTextSize(15);
      netStatus.setBackgroundColor(0xbf000000);
      int pad = Math.round(12 * getResources().getDisplayMetrics().density);
      netStatus.setPadding(pad * 2, pad, pad * 2, pad);
      try {
        netStatus.setTypeface(Typeface.createFromAsset(getAssets(), "fonts/nunito-bold.ttf"));
      } catch (Exception ignored) {
      }
      addContentView(netStatus, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
    }
    netStatus.setText(otherPaused ? getString(R.string.x_opened_the_menu, session.peerName)
                                  : getString(R.string.waiting_for_x, session.peerName));
    netStatus.setVisibility(View.VISIBLE);
  }

  private void leaveSession() {
    NetSession session = net;
    if (session != null) session.leave();
    sessionEnded("left");
  }

  /** The session is over: the host plays on alone, a guest goes back to the library. */
  private void sessionEnded(String reason) {
    NetSession session = net;
    if (session == null) return;
    net = null;
    boolean wasPlaying = netPlaying;
    netPlaying = false;
    otherPaused = false;
    waitingForOther = false;
    updateNetStatus();
    nativeCommand(NET_STOP, null, 0);
    session.packets = null;
    session.latency = null;
    peerLatencyMs = -1;
    nativeLinkStop();
    closeServer();
    hostingOnline = false;
    if (tunnel != null) tunnel.close();
    tunnel = null;
    holdLowLatency(false);
    main.removeCallbacks(showWaiting);
    // The goodbye needs the link for a moment longer.
    WifiDirect group = wifi;
    wifi = null;
    main.postDelayed(() -> {
      if (group != null) group.stop();
      if (guest) NetJoin.endWifi();
    }, 1500);
    if (!"left".equals(reason)) {
      Sounds.play("bye".equals(reason) ? Sounds.Sound.PLAYER_LEFT : Sounds.Sound.DISCONNECTED);
      raPopup.show(getString("bye".equals(reason) ? R.string.x_left : R.string.connection_lost,
                       session.peerName),
          null, null);
    }
    long goodbye = wasPlaying && !"left".equals(reason) ? 2500 : 0;
    String soloUri = getIntent().getStringExtra("soloUri");
    if (dualGba && !guest) {
      // Two linked GBAs: each player plays on alone from where the session left their system.
      main.postDelayed(() -> {
        if (!isFinishing()) restartAlone();
      }, goodbye);
    } else if (dualGba && soloUri != null) {
      main.postDelayed(() -> {
        if (!isFinishing())
          continueAlone(1, soloIntent(soloUri, getIntent().getStringExtra("soloTitle"),
              getIntent().getStringExtra("soloFileTitle"),
              getIntent().getStringExtra("soloSaveStem")));
      }, goodbye);
    } else if (guest && scratch) {
      main.postDelayed(() -> {
        closePauseMenu(false);
        setPaused(true);
        nativeStop();
      }, goodbye);
    } else if (pauseMenu != null) {
      showGameMenu();
    } else if (paused) {
      setPaused(false); // a restarted host that was still waiting for the guest plays on alone
    }
  }

  /**
   * The core a session restarts this game with, or null to keep the running one: Game Boy
   * games link inside the dual core, GBA games through gpSP's link.
   */
  private String linkCore() {
    String core = getIntent().getStringExtra("core");
    if (("gb".equals(system) || "gbc".equals(system)) && !DUAL_CORE.equals(core))
      return DUAL_CORE;
    if ("gba".equals(system)) {
      // Wireless Adapter games link in gpSP; every cable game in the two-GBA core.
      // Wireless-only games link in gpSP; every other one in the two-GBA core, by cable or,
      // when the game asked for its Wireless Adapter, with an adapter each.
      String wanted = NetGame.gbaWirelessOnly(loadedRom) ? NetGame.GBA_LINK_CORE
                                                         : NetGame.DUAL_GBA_CORE;
      return wanted.equals(core) ? null : wanted;
    }
    return null;
  }

  /**
   * Restarts this game with two linked Game Boys for the session; the session and the Wi-Fi
   * Direct group carry over to the new game, which sends the guest its setup.
   */
  private void restartForLink(NetSession session, String linkCore) {
    carryRunningGame(carried -> restartForLink(session, linkCore, carried));
  }

  private void restartForLink(NetSession session, String linkCore, boolean carried) {
    NetSession.current = session;
    handedWifi = wifi;
    wifi = null;
    closeServer();
    hostingOnline = false;
    Intent restart = new Intent(getIntent())
                         .putExtra("core", linkCore)
                         .putExtra("netHost", true)
                         .putExtra("dualCarried", carried)
                         .putExtra("dualWireless", linkRequestKind == LINK_WIRELESS)
                         .putExtra("dualSinglePak", singlePakChoice);
    restart.removeExtra("dualLocal");
    closePauseMenu(false);
    setPaused(true);
    nativeFlush();
    nativeStop();
    startActivity(restart, ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle());
    finish();
  }

  // ---- Controllers on this device ----

  private void showControllersMenu() {
    pauseBack = this::showGameMenu;
    String one = players.assigned(0)
        ? (players.builtIn(0) ? getString(R.string.built_in_controls) : players.name(0))
        : getString(R.string.no_controller);
    String two = players.assigned(1) ? players.name(1) : getString(R.string.press_a_button_to_join);
    String[] rows = {getString(R.string.player_x, 1) + "  ·  " + one,
        getString(R.string.player_x, 2) + "  ·  " + two, getString(R.string.swap_players),
        getString(R.string.remove_player_two)};
    pauseMenu.replacePage(getString(R.string.controllers), rows, -1, (d, w) -> {
      if (w == 2) {
        players.swap();
        releaseAll();
      } else if (w == 3) {
        players.resetPlayerTwo();
        releaseAll();
      }
      showControllersMenu();
    });
  }

  private String[] labels(int... ids) {
    String[] labels = new String[ids.length];
    for (int index = 0; index < ids.length; index++) labels[index] = getString(ids[index]);
    return labels;
  }
  private void showAchievementsMenu() {
    pauseBack = this::showGameMenu;
    String[] rows = RaBridge.nativeAchievements();
    String[] summary = RaBridge.nativeSummary().split("\t", -1);
    String header = null;
    if (summary.length >= 7) {
      header = getString(R.string.x_of_x_achievements_unlocked, summary[2], summary[3]) + "  ·  "
          + getString(R.string.x_of_x_points, summary[4], summary[5])
          + (summary[6].equals("1") ? "  ·  " + getString(R.string.hardcore) : "");
    }
    java.util.List<RichRow.Entry> entries = new ArrayList<>();
    for (String row : rows) {
      String[] part = row.split("\t", -1);
      if (part[0].equals("H") && !entries.isEmpty() && entries.get(entries.size() - 1).header)
        entries.remove(entries.size() - 1); // section left empty by filtered rows
      if (part[0].equals("H")) {
        entries.add(
            RichRow.Entry.header(getString(RaBridge.bucketLabel(Integer.parseInt(part[1])))));
      } else if (part.length >= 7) {
        boolean unlocked = part[1].equals("1");
        String detail = part[3] + (part[5].isEmpty() ? "" : "  ·  " + part[5]);
        entries.add(new RichRow.Entry(part[2], detail, part[4], part[6], !unlocked));
      }
    }
    if (!entries.isEmpty() && entries.get(entries.size() - 1).header)
      entries.remove(entries.size() - 1);
    if (entries.isEmpty()) {
      pauseMenu.replacePage(getString(R.string.achievements),
          labels(R.string.no_achievements_for_this_game), -1, (d, w) -> showGameMenu());
      return;
    }
    pauseMenu.replaceEntries(summary.length >= 7 && !summary[0].isEmpty()
            ? summary[0]
            : getString(R.string.achievements),
        header, entries.toArray(new RichRow.Entry[0]), index -> {});
  }
  void onRaEvent(int kind, int value, String title, String text, String imageUrl) {
    if (raPopup == null || isFinishing()) return;
    if (kind == RaBridge.LOADED) {
      // Bookkeeping that must happen even with RA notifications turned off.
      if (value > 0)
        getSharedPreferences("local", 0).edit()
            .putString("raGameRom:" + value, getIntent().getStringExtra("uri")).apply();
      raGameImage = imageUrl;
      raGameId = value;
      updatePresence();
      main.removeCallbacks(presenceTicker);
      main.postDelayed(presenceTicker, 30000);
    }
    if (kind == RaBridge.ERROR && value != RaBridge.NO_GAME_LOADED) {
      // Server errors such as unsupported-emulator warnings stay out of the game.
      android.util.Log.w("EmuGo-RA", title + ": " + text);
      return;
    }
    if (!library.get("raNotifications", true)) return;
    if (kind == RaBridge.ERROR) {
      String key = "raUnknownShown:" + system + "/" + gameTitle;
      android.content.SharedPreferences local = getSharedPreferences("local", 0);
      if (local.getBoolean(key, false)) return;
      local.edit().putBoolean(key, true).apply();
    }
    switch (kind) {
      case RaBridge.UNLOCK:
        raPopup.show(
            title, text + "  ·  " + getString(R.string.x_points, String.valueOf(value)), imageUrl);
        break;
      case RaBridge.LOADED: {
        String[] counts = text.split("/");
        String summary = counts.length == 2 && !counts[1].equals("0")
            ? getString(R.string.x_of_x_achievements_unlocked, counts[0], counts[1])
            : getString(R.string.this_game_has_no_achievements_yet);
        raPopup.show(title, summary, imageUrl);
        break;
      }
      case RaBridge.LEADERBOARD:
        raPopup.show(getString(value == 0 ? R.string.leaderboard_attempt_started
                             : value == 1 ? R.string.leaderboard_attempt_failed
                                          : R.string.leaderboard_submitted),
            value == 2 ? title + "  ·  " + text : title, null);
        break;
      case RaBridge.COMPLETED:
        raPopup.show(getString(value != 0 ? R.string.mastered_x : R.string.completed_x, title),
            null, imageUrl);
        break;
      case RaBridge.CONNECTION:
        raPopup.show(getString(value == 0 ? R.string.retroachievements_offline
                                          : R.string.retroachievements_reconnected),
            value == 0 ? getString(R.string.ra_offline_detail) : null, null);
        break;
      case RaBridge.LOGIN_FAILED:
        raPopup.show(getString(R.string.ra_sign_in_failed), text, null);
        break;
      case RaBridge.ERROR:
        raPopup.show("RetroAchievements",
            value == RaBridge.NO_GAME_LOADED ? getString(R.string.ra_game_not_recognized) : text,
            null);
        break;
      default:
        break;
    }
  }
  /** Discord: game title, then RetroAchievements rich presence or the system name. */
  private void updatePresence() {
    String systemName = getIntent().getStringExtra("systemName");
    String state = raActive ? RaBridge.nativeRichPresence() : "";
    // RA scripts often append stat blocks like "[Normal] [◻◻◻] [⚪x04] [0Pts.]"; Discord gets
    // only the readable sentence.
    if (state != null)
      state = state.replaceAll("\\[[^\\]]*\\]", "").replaceAll("\\s{2,}", " ")
                  .replaceAll("[\\s,;:|·-]+$", "").trim();
    if (state == null || state.isEmpty()) state = systemName;
    DiscordPresence.playing(this, gameTitle, state,
        raGameImage != null && !raGameImage.isEmpty() ? raGameImage : coverLink, systemName, playStarted,
        raGameId > 0 ? "https://retroachievements.org/game/" + raGameId : null);
  }
  private void showEmulationMenu() {
    pauseBack = this::showGameMenu;
    pauseMenu.replacePage(getString(R.string.emulation),
        "psx".equals(system)
            ? labels(R.string.borders, R.string.display_modes, R.string.automatic_states,
                R.string.swap_cross_circle, R.string.swap_square_triangle)
            : labels(R.string.borders, R.string.display_modes, R.string.automatic_states), -1,
        (d, w) -> {
          if (w == 0)
            showBordersMenu();
          if (w == 1)
            showDisplayModesMenu();
          if (w == 2)
            showAutoStatesMenu();
          if (w == 3)
            showButtonSwapMenu(R.string.swap_cross_circle, Library.CROSS_CIRCLE_OVERRIDES);
          if (w == 4)
            showButtonSwapMenu(R.string.swap_square_triangle, Library.SQUARE_TRIANGLE_OVERRIDES);
        });
  }
  private void readButtonSwaps() {
    if (!"psx".equals(system)) return;
    String key = Library.gameKey(system, saveStem);
    swapCrossCircle = Boolean.TRUE.equals(library.override(Library.CROSS_CIRCLE_OVERRIDES, key));
    swapSquareTriangle =
        Boolean.TRUE.equals(library.override(Library.SQUARE_TRIANGLE_OVERRIDES, key));
  }
  /** Applies to this game only; the menus keep their buttons. */
  private void showButtonSwapMenu(int title, String setting) {
    pauseBack = this::showEmulationMenu;
    String key = Library.gameKey(system, saveStem);
    boolean on = Boolean.TRUE.equals(library.override(setting, key));
    pauseMenu.replacePage(getString(title), labels(R.string.off, R.string.on), on ? 1 : 0,
        (d, w) -> {
          library.setOverride(setting, key, w == 1 ? Boolean.TRUE : null);
          // A button held right now would otherwise stay pressed under its old name.
          releaseAll();
          readButtonSwaps();
          showEmulationMenu();
        });
  }
  private void showBordersMenu() {
    pauseBack = this::showEmulationMenu;
    String[] styles = {Borders.NSO, Borders.CONSOLE, Borders.NONE};
    String current = Borders.style(library);
    int selected = 0;
    for (int i = 0; i < styles.length; i++)
      if (styles[i].equals(current)) selected = i;
    pauseMenu.replacePage(getString(R.string.borders), borderLabels(this), selected, (d, w) -> {
      library.put("borders", styles[w]);
      applyBorders();
      showEmulationMenu();
    });
  }
  static String[] borderLabels(Context context) {
    return new String[] {context.getString(R.string.border_nso),
        context.getString(R.string.border_console), context.getString(R.string.off)};
  }
  /** Default follows Settings > Emulation; On and Off apply to this game only. */
  private void showAutoStatesMenu() {
    pauseBack = this::showEmulationMenu;
    String key = Library.gameKey(system, saveStem);
    Boolean override = library.autoStatesOverride(key);
    String fallback = getString(library.get("autoStates", false) ? R.string.on : R.string.off);
    String[] options = {
        getString(R.string.default_x, fallback), getString(R.string.on), getString(R.string.off)};
    int selected = override == null ? 0 : override ? 1 : 2;
    pauseMenu.replacePage(getString(R.string.automatic_states), options, selected, (d, w) -> {
      library.setAutoStatesOverride(key, w == 0 ? null : Boolean.valueOf(w == 1));
      autoStates = library.autoStates(key);
      nativeAutoStates(autoStates);
      showEmulationMenu();
    });
  }
  private void showDisplayModesMenu() {
    pauseBack = this::showEmulationMenu;
    pauseMenu.replacePage(getString(R.string.display_modes),
        new String[] {"Game Boy", "Game Boy Color", getString(R.string.crt_filter)}, -1,
        (d, w) -> {
          if (w == 0)
            showConsoleDisplayMenu(true);
          if (w == 1)
            showConsoleDisplayMenu(false);
          if (w == 2)
            showBooleanMenu(getString(R.string.crt_filter), CrtFilter.SETTING, true,
                this::showDisplayModesMenu);
        });
  }
  private void showConsoleDisplayMenu(boolean gameBoy) {
    pauseBack = this::showDisplayModesMenu;
    String[] labels = gameBoy
        ? labels(R.string.green_palette, R.string.dot_matrix, R.string.lcd_blending)
        : labels(R.string.screen_filter, R.string.lcd_blending);
    String[] keys = gameBoy
        ? new String[] {"gbGreen", "gbDotMatrix", "gbLcd"}
        : new String[] {"gbcScreenFilter", "gbcLcd"};
    pauseMenu.replacePage(gameBoy ? "Game Boy" : "Game Boy Color", labels, -1,
        (d, w) -> showBooleanMenu(labels[w], keys[w], true,
            () -> showConsoleDisplayMenu(gameBoy)));
  }
  private void showBooleanMenu(
      String label, String key, boolean defaultValue, Runnable parentMenu) {
    pauseBack = parentMenu;
    pauseMenu.replacePage(label, labels(R.string.off, R.string.on),
        library.get(key, defaultValue) ? 1 : 0, (d, w) -> {
          boolean enabled = w == 1;
          library.put(key, enabled);
          frame.refreshFilters();
          parentMenu.run();
        });
  }
  /** The libretro button for a key, with this game's PS1 swaps applied. */
  private int retroButton(int code) {
    int id = layoutButton(code);
    // libretro's B, A, Y and X are Cross, Circle, Square and Triangle.
    if (swapCrossCircle && (id == 0 || id == 8)) return 8 - id;
    if (swapSquareTriangle && (id == 1 || id == 9)) return 10 - id;
    return id;
  }
  private int layoutButton(int code) {
    boolean nintendo = library.get("layout", "Nintendo").equals("Nintendo");
    switch (code) {
      case KeyEvent.KEYCODE_BUTTON_A:
        return nintendo ? 8 : 0;
      case KeyEvent.KEYCODE_BUTTON_B:
        return nintendo ? 0 : 8;
      case KeyEvent.KEYCODE_BUTTON_X:
        return nintendo ? 9 : 1;
      case KeyEvent.KEYCODE_BUTTON_Y:
        return nintendo ? 1 : 9;
      case KeyEvent.KEYCODE_BUTTON_L1:
        return 10;
      case KeyEvent.KEYCODE_BUTTON_R1:
        return 11;
      case KeyEvent.KEYCODE_BUTTON_L2:
        return 12;
      case KeyEvent.KEYCODE_BUTTON_R2:
        return 13;
      case KeyEvent.KEYCODE_BUTTON_THUMBL:
        return 14;
      case KeyEvent.KEYCODE_BUTTON_THUMBR:
        return 15;
      case KeyEvent.KEYCODE_BUTTON_START:
        return 3;
      case KeyEvent.KEYCODE_BUTTON_SELECT:
        return 2;
      case KeyEvent.KEYCODE_DPAD_UP:
        return 4;
      case KeyEvent.KEYCODE_DPAD_DOWN:
        return 5;
      case KeyEvent.KEYCODE_DPAD_LEFT:
        return 6;
      case KeyEvent.KEYCODE_DPAD_RIGHT:
        return 7;
      default:
        return -1;
    }
  }
  private void pulse(int port, int id) {
    if (id < 0)
      return;
    keyBits[port] |= 1 << id;
    sendButtons(port);
    main.postDelayed(() -> {
      keyBits[port] &= ~(1 << id);
      sendButtons(port);
    }, 100);
  }
  private void sendButtons(int port) {
    nativeButtons(port, keyBits[port] | hatBits[port]);
  }
  /**
   * The player whose input an event is: 0 or 1 on this device, always 0 in network play (the
   * other player is on the other device), -1 to ignore.
   */
  private int portOf(InputDevice device) {
    // One-player consoles: every controller plays the one player.
    if (!NetGame.twoControllers(system) && !dualLocal) return 0;
    int port = players.port(device);
    return net != null && port >= 0 ? 0 : port;
  }
  private void releaseAll() {
    for (int port = 0; port < 2; port++) {
      keyBits[port] = 0;
      hatBits[port] = 0;
      nativeButtons(port, 0);
    }
  }
  private void onPlayerTwo(String name) {
    if (net != null) return;
    Sounds.play(Sounds.Sound.PLAYER_JOINED);
    raPopup.show(getString(R.string.player_two_joined), name, null);
  }
  private Rumble rumbleFor(int port) {
    return port == 0 ? rumble : rumbleTwo;
  }
  @Override
  public boolean dispatchKeyEvent(KeyEvent original) {
    KeyEvent e = Buttons.swap(original);
    int code = e.getKeyCode();
    boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
    if (code == KeyEvent.KEYCODE_BUTTON_L2 || code == KeyEvent.KEYCODE_BUTTON_R2) {
      if (code == KeyEvent.KEYCODE_BUTTON_L2) zlKey = down;
      else zrKey = down;
      if (!rewindOpen) triggersChanged();
    }
    if (rewindOpen) return rewindKey(e);
    if (code == firstKey || code == secondKey) {
      if (e.getRepeatCount() > 0)
        return true;
      if (code == firstKey)
        firstHeld = down;
      else
        secondHeld = down;
      if (firstHeld && secondHeld && !comboTriggered) {
        comboTriggered = true;
        main.post(this::menu);
      }
      if (!down) {
        int port = portOf(e.getDevice());
        if (!comboTriggered && port >= 0)
          pulse(port, retroButton(code));
        if (!firstHeld && !secondHeld)
          comboTriggered = false;
      }
      return true;
    }
    int id = retroButton(code);
    if (id >= 0) {
      int port = portOf(e.getDevice());
      if (port < 0) return true;
      Rumble motor = rumbleFor(port);
      if (motor != null) motor.useDevice(e.getDevice());
      if (down)
        keyBits[port] |= 1 << id;
      else
        keyBits[port] &= ~(1 << id);
      sendButtons(port);
      return true;
    }
    return super.dispatchKeyEvent(e);
  }
  @Override
  public void onBackPressed() {
    menu();
  }
  @Override
  protected void onResume() {
    super.onResume();
    inForeground = true;
    updatePlayClock();
    if (raPopup != null) raPopup.activate();
    if (pausedInBackground) {
      pausedInBackground = false;
      menu();
    }
  }
  @Override
  protected void onPause() {
    super.onPause();
    inForeground = false;
    updatePlayClock();
    if (raPopup != null) raPopup.deactivate();
    if (rewindOpen) finishRewind(REWIND_RESUME, false);
    if (coreRunning && !isFinishing() && !menuShown) {
      // Screen lock or leaving the app: the game waits behind the pause menu.
      setPaused(true);
      pausedInBackground = true;
    }
    // Write save RAM and the automatic state before Android may kill the backgrounded process,
    // for example while an update installs.
    nativeFlush();
    if (!isFinishing()) nativeSaveState();
    // Cores with their own save files are copied out too.
    if (info != null && info.ownSaves) syncLater(false);
  }
  private static int axis(float value) {
    if (Math.abs(value) < 0.12f) return 0;
    return Math.max(-32768, Math.min(32767, Math.round(value * 32767f)));
  }
  @Override
  public boolean dispatchGenericMotionEvent(MotionEvent event) {
    int source = event.getSource();
    if (event.getActionMasked() != MotionEvent.ACTION_MOVE
        || ((source & InputDevice.SOURCE_JOYSTICK) != InputDevice.SOURCE_JOYSTICK
            && (source & InputDevice.SOURCE_GAMEPAD) != InputDevice.SOURCE_GAMEPAD))
      return super.dispatchGenericMotionEvent(event);
    int port = portOf(event.getDevice());
    if (port < 0) return true;
    Rumble motor = rumbleFor(port);
    if (motor != null) motor.useDevice(event.getDevice());
    float lx = event.getAxisValue(MotionEvent.AXIS_X), ly = event.getAxisValue(MotionEvent.AXIS_Y);
    float rx = event.getAxisValue(MotionEvent.AXIS_Z), ry = event.getAxisValue(MotionEvent.AXIS_RZ);
    float hx = event.getAxisValue(MotionEvent.AXIS_HAT_X);
    float hy = event.getAxisValue(MotionEvent.AXIS_HAT_Y);
    float lt = Math.max(event.getAxisValue(MotionEvent.AXIS_LTRIGGER),
        event.getAxisValue(MotionEvent.AXIS_BRAKE));
    float rt = Math.max(event.getAxisValue(MotionEvent.AXIS_RTRIGGER),
        event.getAxisValue(MotionEvent.AXIS_GAS));
    if (rewindOpen) {
      // Left and right on the D-pad or left stick move through the timeline like L and R.
      float x = hx != 0 ? hx : lx;
      int direction = x < -0.5f ? 1 : x > 0.5f ? -1 : 0;
      if (direction != stickDirection) {
        stickDirection = direction;
        holdRewind(direction);
      }
    } else {
      stickDirection = 0;
      nativeAxes(port, axis(lx), axis(ly), axis(rx), axis(ry));
    }
    int next = 0;
    // D-pads that report as a hat, and the left stick on digital-only systems.
    float dx = hx != 0 ? hx : analogSystem ? 0 : lx;
    float dy = hy != 0 ? hy : analogSystem ? 0 : ly;
    if (dy < -0.5f) next |= 1 << 4;
    if (dy > 0.5f) next |= 1 << 5;
    if (dx < -0.5f) next |= 1 << 6;
    if (dx > 0.5f) next |= 1 << 7;
    if (lt > 0.5f) next |= 1 << 12;
    if (rt > 0.5f) next |= 1 << 13;
    if (zlAxis != lt > 0.5f || zrAxis != rt > 0.5f) {
      zlAxis = lt > 0.5f;
      zrAxis = rt > 0.5f;
      triggersChanged();
    }
    if (rewindOpen) return true;
    if (next != hatBits[port]) {
      hatBits[port] = next;
      sendButtons(port);
    }
    return true;
  }
  @Override
  protected void onDestroy() {
    inForeground = false;
    updatePlayClock();
    closePauseArtwork();
    SecondScreenPicture picture = secondPicture;
    secondPicture = null;
    if (picture != null) picture.dismiss();
    NetSession session = net;
    if (session != null) session.leave();
    net = null;
    closeServer();
    if (wifi != null) wifi.stop();
    if (guest) NetJoin.endWifi();
    holdLowLatency(false);
    // Android may destroy this screen only after the next game has begun; it stopped then already.
    if (latest == this) {
      nativeStop();
      latest = null;
    }
    main.removeCallbacks(presenceTicker);
    RaBridge.detach(raListener);
    if (raPopup != null) raPopup.release();
    if (rumble != null) rumble.stop();
    if (rumbleTwo != null) rumbleTwo.stop();
    if (frame != null) frame.release();
    if (audio != null) {
      audio.pause();
      audio.flush();
      audio.stop();
      audio.release();
      audio = null;
    }
    nativeClearFiles();
    super.onDestroy();
  }
  /**
   * The game picture. Drawn on its own surface by a render thread with the GPU canvas, so neither
   * the core thread nor the UI thread waits on the display. No OpenGL context is created.
   */
  final class FrameView extends SurfaceView implements SurfaceHolder.Callback {
    private final Object frameLock = new Object();
    // Written by the core thread under frameLock: the newest frame, palette and blending applied.
    private int[] latest = new int[0];
    private int[] previousFrame = new int[0];
    private int latestWidth, latestHeight, previousWidth, previousHeight;
    private boolean fresh, redraw, rendering = true;
    // Render thread only, except snapshot() which holds drawLock.
    private final Object drawLock = new Object();
    private Bitmap bitmap;
    private Bitmap screenMask;
    private int maskWidth, maskHeight, maskScale;
    private boolean surfaceReady;
    private final Thread renderer;
    private final Paint paint = new Paint();
    private final String system = getIntent().getStringExtra("system");
    private final boolean gameBoy = "gb".equals(system);
    private final boolean gameBoyColor = "gbc".equals(system);
    private final boolean superNintendo = "snes".equals(system);
    private final boolean fourByThree = "psx".equals(system) || "n64".equals(system);
    /** Drawn with square pixels like the GBA instead of the core's 4:3. */
    private final boolean genesis = "genesis".equals(system);
    private volatile boolean lcdBlend;
    private volatile boolean filter;
    private volatile boolean green;
    private volatile boolean crt;
    private final CrtFilter crtFilter = new CrtFilter(system);
    private int[] crtPixels = new int[0];
    /** Aspect ratio the core reports; used for systems without a fixed one. */
    volatile float coreAspect;
    // Borders (render thread and snapshot, under drawLock).
    private String borderStyle = Borders.NONE;
    private Bitmap avatar, bezel, nsoFrame;
    private Rect bezelWindow;
    private final Paint smooth = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    // Where the picture was last drawn, for the touch screen.
    private final RectF picture = new RectF();
    private static final int[] DMG_PALETTE = {
        0xff0f380f, 0xff306230, 0xff8bac0f, 0xff9bbc0f
    };
    FrameView() {
      super(CoreActivity.this);
      paint.setFilterBitmap(false);
      paint.setAntiAlias(false);
      paint.setDither(false);
      getHolder().addCallback(this);
      refreshFilters();
      renderer = new Thread(this::renderLoop, "EmuGo-render");
      renderer.start();
    }
    @Override
    public void surfaceCreated(SurfaceHolder holder) {
      synchronized (drawLock) {
        surfaceReady = true;
      }
      requestRedraw();
    }
    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
      requestRedraw();
    }
    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
      // Waits for a frame being drawn, so nothing draws on a surface that is gone.
      synchronized (drawLock) {
        surfaceReady = false;
      }
    }
    void setBorderStyle(String style) {
      synchronized (drawLock) {
        borderStyle = style;
        nsoFrame = null;
      }
      requestRedraw();
    }
    void setAvatar(Bitmap image) {
      synchronized (drawLock) {
        avatar = image;
        nsoFrame = null;
      }
      requestRedraw();
    }
    void setBezel(Bitmap image) {
      Rect window = image == null ? null : Borders.window(image);
      synchronized (drawLock) {
        bezel = image;
        bezelWindow = window;
      }
      requestRedraw();
    }
    void release() {
      synchronized (frameLock) {
        rendering = false;
        frameLock.notifyAll();
      }
    }
    private void requestRedraw() {
      synchronized (frameLock) {
        redraw = true;
        frameLock.notifyAll();
      }
    }
    private void renderLoop() {
      while (true) {
        // The width of a frame that still has to go through the CRT filter, or 0.
        int crtWidth = 0, crtHeight = 0;
        synchronized (frameLock) {
          while (rendering && !fresh && !redraw) {
            try {
              frameLock.wait();
            } catch (InterruptedException e) {
              return;
            }
          }
          if (!rendering) return;
          if (fresh && crt) {
            // Only copied here: the core thread waits for this lock.
            crtWidth = latestWidth;
            crtHeight = latestHeight;
            int n = crtWidth * crtHeight;
            if (crtPixels.length < n) crtPixels = new int[n];
            System.arraycopy(latest, 0, crtPixels, 0, n);
          } else if (fresh) {
            synchronized (drawLock) {
              if (bitmap == null || bitmap.getWidth() != latestWidth
                  || bitmap.getHeight() != latestHeight)
                bitmap = Bitmap.createBitmap(latestWidth, latestHeight, Bitmap.Config.ARGB_8888);
              bitmap.setPixels(latest, 0, latestWidth, 0, 0, latestWidth, latestHeight);
            }
          }
          fresh = false;
          redraw = false;
        }
        synchronized (drawLock) {
          if (crtWidth > 0) {
            bitmap = crtFilter.frame(crtPixels, crtWidth, crtHeight);
          }
          if (!surfaceReady || bitmap == null) continue;
          SurfaceHolder holder = getHolder();
          Canvas canvas = null;
          try {
            canvas = holder.lockHardwareCanvas();
            if (canvas == null) continue;
            canvas.drawColor(0xff000000);
            drawFrame(canvas, canvas.getWidth(), canvas.getHeight(), true);
          } catch (IllegalArgumentException | IllegalStateException ignored) {
            // The surface went away between the check and the lock.
          } finally {
            if (canvas != null) {
              try {
                holder.unlockCanvasAndPost(canvas);
              } catch (IllegalArgumentException | IllegalStateException ignored) {
              }
            }
          }
        }
      }
    }
    /** Exactly what is on screen: scaling, palette, blending and LCD overlays included. */
    Bitmap snapshot() {
      synchronized (drawLock) {
        if (bitmap == null || getWidth() == 0 || getHeight() == 0) return null;
        if (crt && crtFilter.needsGpu()) {
          // A picture remembers that it needs the GPU, which a canvas on a bitmap refuses.
          Picture recording = new Picture();
          Canvas canvas = recording.beginRecording(getWidth(), getHeight());
          canvas.drawColor(0xff000000);
          drawFrame(canvas, getWidth(), getHeight(), false);
          recording.endRecording();
          return Bitmap.createBitmap(
              recording, getWidth(), getHeight(), Bitmap.Config.ARGB_8888);
        }
        Bitmap shot = Bitmap.createBitmap(getWidth(), getHeight(), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(shot);
        canvas.drawColor(0xff000000);
        drawFrame(canvas, getWidth(), getHeight(), false);
        return shot;
      }
    }
    /** Touches on the picture become the libretro pointer (the DS touch screen). */
    @Override
    public boolean onTouchEvent(MotionEvent event) {
      RectF area;
      synchronized (picture) {
        if (picture.isEmpty())
          return false;
        area = new RectF(picture);
      }
      int action = event.getActionMasked();
      boolean pressed = action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE;
      float x = (event.getX() - area.left) / area.width() * 2f - 1f;
      float y = (event.getY() - area.top) / area.height() * 2f - 1f;
      boolean inside = x >= -1f && x <= 1f && y >= -1f && y <= 1f;
      nativePointer(Math.round(Math.max(-1f, Math.min(1f, x)) * 0x7fff),
          Math.round(Math.max(-1f, Math.min(1f, y)) * 0x7fff), pressed && inside);
      return true;
    }
    void refreshFilters() {
      lcdBlend = gameBoy
          ? library.get("gbLcd", true) : gameBoyColor && library.get("gbcLcd", true);
      filter = gameBoy
          ? library.get("gbDotMatrix", true)
          : gameBoyColor && library.get("gbcScreenFilter", true);
      green = gameBoy && library.get("gbGreen", true);
      crt = CrtFilter.suits(system) && library.get(CrtFilter.SETTING, true);
      synchronized (frameLock) {
        previousWidth = previousHeight = 0;
        // The frame on screen is made again: the CRT filter changes its pixels.
        if (latestWidth > 0) fresh = true;
      }
      requestRedraw();
    }
    /** Core thread: palette and frame blending into reused buffers, then hands the frame over. */
    void update(int[] p, int w, int h) {
      int n = w * h;
      boolean toGreen = green, blend = lcdBlend;
      synchronized (frameLock) {
        if (latest.length < n) latest = new int[n];
        int[] out = latest;
        if (toGreen) {
          for (int i = 0; i < n; i++) {
            int color = p[i];
            int luminance = ((color >> 16 & 255) * 54 + (color >> 8 & 255) * 183
                + (color & 255) * 19) >> 8;
            out[i] = DMG_PALETTE[Math.min(3, luminance >> 6)];
          }
        } else {
          System.arraycopy(p, 0, out, 0, n);
        }
        if (blend) {
          if (previousFrame.length < n) previousFrame = new int[n];
          int[] old = previousFrame;
          if (previousWidth == w && previousHeight == h) {
            for (int i = 0; i < n; i++) {
              int color = out[i];
              int before = old[i];
              old[i] = color;
              out[i] = 0xff000000
                  | ((((color >> 16 & 255) + (before >> 16 & 255)) / 2) << 16)
                  | ((((color >> 8 & 255) + (before >> 8 & 255)) / 2) << 8)
                  | ((color & 255) + (before & 255)) / 2;
            }
          } else {
            System.arraycopy(out, 0, old, 0, n);
          }
          previousWidth = w;
          previousHeight = h;
        }
        latestWidth = w;
        latestHeight = h;
        fresh = true;
        frameLock.notifyAll();
      }
    }
    private void drawFrame(Canvas c, int viewWidth, int viewHeight, boolean onScreen) {
      if (bitmap == null) return;
      // The area the game is fitted into: the screen, or a console bezel's window.
      RectF area = new RectF(0, 0, viewWidth, viewHeight);
      RectF bezelRect = null;
      if (Borders.CONSOLE.equals(borderStyle) && bezel != null) {
        float scale = Math.min(viewWidth / (float) bezel.getWidth(),
            viewHeight / (float) bezel.getHeight());
        float w = bezel.getWidth() * scale, h = bezel.getHeight() * scale;
        float left = (viewWidth - w) / 2f, top = (viewHeight - h) / 2f;
        bezelRect = new RectF(left, top, left + w, top + h);
        area.set(left + bezelWindow.left * scale, top + bezelWindow.top * scale,
            left + bezelWindow.right * scale, top + bezelWindow.bottom * scale);
      }
      RectF drawn = new RectF();
      if (!gameBoy && !gameBoyColor) {
        float aspect = superNintendo || fourByThree ? 4f / 3f
            : coreAspect > 0 && !genesis            ? coreAspect
                             : bitmap.getWidth() / (float) bitmap.getHeight();
        float width = Math.min(area.width(), area.height() * aspect);
        float height = width / aspect;
        int left = Math.round(area.left + (area.width() - width) / 2f);
        int top = Math.round(area.top + (area.height() - height) / 2f);
        Rect target = new Rect(left, top, left + Math.round(width), top + Math.round(height));
        if (crt) crtFilter.draw(c, bitmap, target);
        else c.drawBitmap(bitmap, null, target, paint);
        drawn.set(left, top, left + width, top + height);
      } else {
        float fit = Math.min(
            area.width() / bitmap.getWidth(), area.height() / bitmap.getHeight());
        float scale = fit >= 1f ? Math.max(1, (int) Math.floor(fit)) : fit;
        float w = bitmap.getWidth() * scale, h = bitmap.getHeight() * scale;
        float left = area.left + (area.width() - w) / 2f;
        float top = area.top + (area.height() - h) / 2f;
        c.drawBitmap(bitmap, null, new RectF(left, top, left + w, top + h), paint);
        drawn.set(left, top, left + w, top + h);
        if (filter && scale >= 2f) {
          int integerScale = (int) scale;
          ensureScreenMask(bitmap.getWidth(), bitmap.getHeight(), integerScale);
          if (screenMask != null)
            c.drawBitmap(screenMask, left, top, paint);
        }
      }
      if (bezelRect != null) {
        c.drawBitmap(bezel, null, bezelRect, smooth);
      } else if (Borders.NSO.equals(borderStyle) && org.emugo.shared.NsoFrame.leavesSpace(drawn, viewWidth)) {
        // Built once per layout and drawn over the game: only its rounded window is clear.
        if (nsoFrame == null || nsoFrame.getWidth() != viewWidth
            || nsoFrame.getHeight() != viewHeight || !drawn.equals(nsoWindow)) {
          nsoFrame = org.emugo.shared.NsoFrame.draw(viewWidth, viewHeight, drawn, avatar);
          nsoWindow.set(drawn);
        }
        c.drawBitmap(nsoFrame, 0, 0, null);
      }
      if (onScreen)
        synchronized (picture) {
          picture.set(drawn);
        }
    }
    private final RectF nsoWindow = new RectF();
    private void ensureScreenMask(int sourceWidth, int sourceHeight, int scale) {
      if (screenMask != null && maskWidth == sourceWidth && maskHeight == sourceHeight
          && maskScale == scale) return;
      maskWidth = sourceWidth;
      maskHeight = sourceHeight;
      maskScale = scale;
      screenMask = null;
      long width = (long) sourceWidth * scale;
      long height = (long) sourceHeight * scale;
      if (width * height > 3000000L) return;
      int[] pixels = new int[(int) (width * height)];
      for (int y = 0; y < height; y++) {
        int cellY = y % scale;
        for (int x = 0; x < width; x++) {
          int cellX = x % scale;
          if (gameBoy) {
            if (cellX == 0 || cellY == 0) pixels[(int) (y * width + x)] = 0x48000000;
          } else if (gameBoyColor) {
            int shade = cellY == scale - 1 ? 0x18000000 : 0;
            int tint = cellX * 3 < scale ? 0x0aff0000
                : cellX * 3 < scale * 2 ? 0x0a00ff00 : 0x0a0000ff;
            pixels[(int) (y * width + x)] = shade | tint;
          }
        }
      }
      screenMask = Bitmap.createBitmap(pixels, (int) width, (int) height,
          Bitmap.Config.ARGB_8888);
    }
  }
}
