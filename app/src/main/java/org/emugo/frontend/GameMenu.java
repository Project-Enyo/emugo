package org.emugo.frontend;

import android.app.Activity;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.DateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

/**
 * The Select menu of a game: what is known about it, its save data and the game file itself.
 * Everything that touches the ROMs folder runs on a background thread; the menu fills in when it
 * is done.
 */
final class GameMenu {
  interface Host {
    TheGamesDb.Info details(Library.Game game);
    /** null when no metadata source is set up. */
    Runnable fixMatch(Library.Game game);
    RaProfile.Game achievements(Library.Game game);
    String emulator(Library.Game game);
    boolean secondScreenFree();
    void openOnSecondScreen(Library.Game game);
    void launch(Library.Game game);
    void pickFolder(Consumer<Uri> picked);
    void pickFile(Consumer<Uri> picked);
    /** The RetroArch folder already chosen, or asks for it once and remembers it. */
    void retroArchFolder(Consumer<Uri> picked);
    /** Favourites, Recent or the library changed: the list redraws. */
    void gamesChanged();
  }

  /** A file in the ROMs folder with what the menu shows about it. */
  static final class Doc {
    final String name, mime;
    final Uri uri;
    final long size, modified;

    Doc(String name, String mime, Uri uri, long size, long modified) {
      this.name = name;
      this.mime = mime;
      this.uri = uri;
      this.size = size;
      this.modified = modified;
    }

    boolean directory() {
      return DocumentsContract.Document.MIME_TYPE_DIR.equals(mime);
    }
  }

  /** The game's files: the ROM, the battery saves with clock and resume state, suspend points. */
  private static final class Files {
    Doc rom;
    final List<Doc> saves = new ArrayList<>();
    final List<Doc> states = new ArrayList<>();
    Doc ownSaves;
    Uri suspendFolder;
    int suspendPoints;
    long saveSize, saveTime;
  }

  private final Activity activity;
  private final Library library;
  private final Library.Game game;
  private final Host host;
  private final ManageMenu menu;
  private volatile Files files;

  private GameMenu(Activity activity, Library library, Library.Game game, Host host) {
    this.activity = activity;
    this.library = library;
    this.game = game;
    this.host = host;
    menu = new ManageMenu(activity, library);
  }

  static ManageMenu show(Activity activity, Library library, Library.Game game, Host host) {
    GameMenu owner = new GameMenu(activity, library, game, host);
    TheGamesDb.Info details = host.details(game);
    String subtitle = game.system.name;
    if (details != null && !details.missing) {
      String maker = !details.publisher.isEmpty() ? details.publisher : details.developer;
      if (!maker.isEmpty()) subtitle += "  |  " + maker;
      String year = year(details.date);
      if (!year.isEmpty()) subtitle += "  |  " + year;
    }
    owner.menu.header(null, details == null ? null : details.cover,
        activity.getResources().getIdentifier("tabler_device_gamepad", "drawable",
            activity.getPackageName()),
        details != null && !details.missing ? details.title : game.title, subtitle);
    owner.rebuild();
    owner.menu.show();
    owner.reload();
    return owner.menu;
  }

  private void rebuild() {
    menu.setSections(sections());
  }

  /** Looks the game's files up again, then shows what was found. */
  private void reload() {
    new Thread(() -> {
      Files found = find();
      activity.runOnUiThread(() -> {
        files = found;
        if (menu.isShowing()) rebuild();
      });
    }, "EmuGo-game-menu").start();
  }

  private String text(int id, Object... args) {
    return activity.getString(id, args);
  }

  private List<ManageMenu.Section> sections() {
    List<ManageMenu.Section> out = new ArrayList<>();
    DateFormat date = DateFormat.getDateInstance(DateFormat.MEDIUM);
    DateFormat dateTime = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT);
    TheGamesDb.Info details = host.details(game);

    ManageMenu.Section about = new ManageMenu.Section(text(R.string.information));
    about.heading(text(R.string.game));
    about.info(text(R.string.title), details != null && !details.missing ? details.title : game.title);
    about.info(text(R.string.system_label), game.system.name);
    if (details != null && !details.missing) {
      about.info(text(R.string.developer), details.developer);
      about.info(text(R.string.publisher), details.publisher);
      about.info(text(R.string.released), details.date);
      about.info(text(R.string.genre), details.genre);
      about.info(text(R.string.players), details.players);
    }
    about.heading(text(R.string.play_history));
    boolean port = Ports.isPort(game);
    about.info(text(R.string.play_time),
        PlayHistory.formatDuration(activity, PlayHistory.playTime(library, game)));
    long last = PlayHistory.lastPlayed(library, game);
    about.info(text(R.string.last_played), last == 0 ? text(R.string.never) : dateTime.format(new Date(last)));
    RaProfile.Game achievements = host.achievements(game);
    if (achievements != null && achievements.total > 0) {
      about.heading("RetroAchievements");
      about.info(text(R.string.unlocked),
          text(R.string.n_of_n, achievements.unlocked, achievements.total));
      if (achievements.unlockedHardcore > 0)
        about.info(text(R.string.hardcore), text(R.string.n_of_n, achievements.unlockedHardcore,
            achievements.total));
    }
    about.heading(text(R.string.file));
    if (port) {
      about.info(text(R.string.folder), Ports.folderPath(library, Ports.of(game)));
    } else if (files != null && files.rom != null) {
      about.info(text(R.string.file_name), files.rom.name);
      if (files.rom.size > 0) about.info(text(R.string.size), size(files.rom.size));
    } else if (files == null) {
      about.info(text(R.string.file_name), text(R.string.loading));
    }
    if (!port) {
      about.info(text(R.string.folder), folderPath(game.uri));
      about.info(text(R.string.format), extension(files != null && files.rom != null ? files.rom.name
                                                                                     : game.uri.getLastPathSegment()));
    }
    about.info(text(R.string.runs_on), host.emulator(game));
    about.heading(text(R.string.save_data));
    if (files == null) {
      about.info(text(R.string.save_data), text(R.string.loading));
    } else {
      about.info(text(R.string.save_data), files.saves.isEmpty() && files.ownSaves == null
              ? text(R.string.none)
              : files.saveTime > 0
              ? text(R.string.x_saved_y, size(files.saveSize), dateTime.format(new Date(files.saveTime)))
              : size(files.saveSize));
      if (!port)
        about.info(text(R.string.suspend_points),
          text(R.string.n_of_n, files.suspendPoints, SuspendPoints.COUNT));
    }
    if (details != null && !details.missing && !details.description.isEmpty()) {
      about.heading(text(R.string.description));
      about.note(details.description);
    }
    out.add(about);

    ManageMenu.Section saves = new ManageMenu.Section(text(R.string.save_data));
    if (files == null) {
      saves.note(text(R.string.loading));
    } else {
      boolean hasSave = !files.saves.isEmpty() || files.ownSaves != null;
      if (hasSave)
        saves.action(text(R.string.back_up_save), text(R.string.back_up_save_detail), this::backUp);
      if (!port) {
        saves.action(text(R.string.restore_save), text(R.string.restore_save_detail), this::restore);
        saves.action(text(R.string.import_from_retroarch),
            text(R.string.import_from_retroarch_detail), this::importRetroArch);
      } else if (!hasSave) {
        saves.note(text(R.string.none));
      }
      if (hasSave || !files.states.isEmpty())
        saves.action(text(R.string.delete_save_data), text(R.string.delete_save_data_detail),
            this::deleteSave);
      if (files.suspendPoints > 0)
        saves.action(text(R.string.delete_suspend_points),
            text(R.string.delete_suspend_points_detail, files.suspendPoints), this::deleteSuspendPoints);
    }
    out.add(saves);

    ManageMenu.Section manage = new ManageMenu.Section(text(R.string.manage));
    manage.action(text(R.string.play), null, () -> {
      menu.dismiss();
      host.launch(game);
    });
    if (host.secondScreenFree())
      manage.action(text(R.string.on_second_screen), null, () -> {
        menu.dismiss();
        host.openOnSecondScreen(game);
      });
    boolean favourite = library.isFavourite(game);
    manage.action(text(favourite ? R.string.remove_from_favourites : R.string.add_to_favourites),
        null, () -> {
          boolean added = library.toggleFavourite(game);
          Sounds.play(added ? Sounds.Sound.TOGGLE_ON : Sounds.Sound.TOGGLE_OFF);
          host.gamesChanged();
          rebuild();
        });
    Runnable fix = host.fixMatch(game);
    if (fix != null)
      manage.action(text(R.string.scraper_fix_match), text(R.string.fix_match_detail), () -> {
        menu.dismiss();
        fix.run();
      });
    String recent = PlayHistory.gameEntry(game);
    if (PlayHistory.isRecent(activity, recent))
      manage.action(text(R.string.remove_from_recent), null, () -> {
        PlayHistory.removeRecent(activity, recent);
        host.gamesChanged();
        rebuild();
      });
    if (port) {
      Ports.Port info = Ports.of(game);
      manage.action(text(R.string.port_guide), text(R.string.port_guide_detail), () -> {
        menu.dismiss();
        Ports.showGuide(activity, library, info);
      });
      Ports.Published update = Ports.update(activity, info);
      if (update != null)
        manage.action(text(R.string.port_update), text(R.string.port_update_detail), () -> {
          menu.dismiss();
          Ports.offerAddOn(activity, info, update.url);
        });
      if (Ports.installed(activity, info))
        manage.action(text(R.string.port_remove_add_on), text(R.string.port_remove_add_on_detail),
            () -> {
              menu.dismiss();
              Ports.uninstall(activity, info);
            });
    } else {
      manage.action(text(R.string.delete_game), text(R.string.delete_game_detail), this::deleteGame);
    }
    out.add(manage);
    return out;
  }

  // ---- Finding the files ----
  private String ownStem() {
    return game.fileTitle.replaceAll("[^a-zA-Z0-9._-]", "_");
  }

  private Files find() {
    Files found = new Files();
    try {
      found.rom = describe(game.uri);
      Uri emugo = library.ensureEmugo();
      Uri savesFolder = library.findChild(emugo, "saves");
      String stem = game.saveStem.toLowerCase(Locale.ROOT);
      String own = ownStem().toLowerCase(Locale.ROOT);
      Set<String> saveNames = new HashSet<>();
      Set<String> stateNames = new HashSet<>();
      for (String name : new String[] {stem, own}) {
        saveNames.add(name + ".srm");
        saveNames.add(name + ".sav");
        saveNames.add(name + ".rtc");
        stateNames.add(name + ".state");
        stateNames.add(name + ".state.auto");
      }
      for (Doc doc : list(savesFolder)) {
        String name = doc.name.toLowerCase(Locale.ROOT);
        if (doc.directory()) {
          if (name.equals(stem) && game.system.ownSaves) found.ownSaves = doc;
        } else if (saveNames.contains(name)) {
          found.saves.add(doc);
        } else if (stateNames.contains(name)) {
          found.states.add(doc);
        }
      }
      for (Doc doc : found.saves) {
        found.saveSize += doc.size;
        found.saveTime = Math.max(found.saveTime, doc.modified);
      }
      if (found.ownSaves != null) found.saveSize += treeSize(found.ownSaves.uri);
      Uri states = library.findChild(emugo, "states");
      found.suspendFolder = library.findChild(states, game.saveStem);
      if (found.suspendFolder != null)
        for (Doc doc : list(found.suspendFolder))
          if (doc.name.startsWith("slot") && doc.name.endsWith(".state")) found.suspendPoints++;
    } catch (Exception ignored) {
    }
    return found;
  }

  private Doc describe(Uri uri) {
    try (Cursor c = activity.getContentResolver().query(uri,
             new String[] {DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                 DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE,
                 DocumentsContract.Document.COLUMN_LAST_MODIFIED},
             null, null, null)) {
      if (c != null && c.moveToFirst())
        return new Doc(c.getString(0), c.getString(1), uri, c.getLong(2), c.getLong(3));
    } catch (Exception ignored) {
    }
    return null;
  }

  private List<Doc> list(Uri folder) {
    return list(activity, library.root, folder);
  }

  static List<Doc> list(Context context, Uri tree, Uri folder) {
    List<Doc> out = new ArrayList<>();
    if (folder == null || tree == null) return out;
    try {
      Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(
          tree, DocumentsContract.getDocumentId(folder));
      try (Cursor c = context.getContentResolver().query(children,
               new String[] {DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                   DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                   DocumentsContract.Document.COLUMN_MIME_TYPE,
                   DocumentsContract.Document.COLUMN_SIZE,
                   DocumentsContract.Document.COLUMN_LAST_MODIFIED},
               null, null, null)) {
        while (c != null && c.moveToNext())
          out.add(new Doc(c.getString(1), c.getString(2),
              DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)), c.getLong(3),
              c.getLong(4)));
      }
    } catch (Exception ignored) {
    }
    return out;
  }

  private long treeSize(Uri folder) {
    long total = 0;
    for (Doc doc : list(folder)) total += doc.directory() ? treeSize(doc.uri) : doc.size;
    return total;
  }

  // ---- Save data ----
  private void backUp() {
    host.pickFolder(target -> background(R.string.save_backed_up, () -> {
      Uri folder = DocumentsContract.buildDocumentUriUsingTree(
          target, DocumentsContract.getTreeDocumentId(target));
      for (Doc doc : files.saves) copy(doc.uri, create(target, folder, doc.name));
      if (files.ownSaves != null) copyTree(files.ownSaves.uri, target,
          ensureFolder(target, folder, files.ownSaves.name));
    }));
  }

  /** A save file from anywhere replaces the game's; the clock file goes beside it. */
  private void restore() {
    host.pickFile(source -> {
      Doc picked = describe(source);
      String name = picked == null || picked.name == null ? "" : picked.name.toLowerCase(Locale.ROOT);
      String ending = name.endsWith(".rtc") ? ".rtc" : ".srm";
      confirmOverwrite(ending, () -> background(R.string.save_restored, () -> {
        replaceSave(ending, source);
      }));
    });
  }

  /** This game's files from the RetroArch folder: saves, clock and RetroArch's resume state. */
  private void importRetroArch() {
    host.retroArchFolder(tree -> {
      busy(true);
      new Thread(() -> {
        List<Doc> matches = new ArrayList<>();
        try {
          matches = retroArchFiles(tree);
        } catch (Exception ignored) {
        }
        List<Doc> found = matches;
        activity.runOnUiThread(() -> {
          busy(false);
          if (found.isEmpty()) {
            PocketNotice.show(activity, text(R.string.no_retroarch_save_for_x, game.title));
            return;
          }
          confirmOverwrite(".srm", () -> background(R.string.save_imported, () -> {
            for (Doc doc : found) {
              String name = doc.name.toLowerCase(Locale.ROOT);
              String ending = name.endsWith(".rtc") ? ".rtc"
                  : name.endsWith(".srm") || name.endsWith(".sav") ? ".srm"
                  : name.endsWith(".state.auto") ? ".state.auto" : null;
              if (ending != null) replaceSave(ending, doc.uri);
            }
          }));
        });
      }, "EmuGo-retroarch-save").start();
    });
  }

  private List<Doc> retroArchFiles(Uri tree) {
    String stem = game.saveStem.toLowerCase(Locale.ROOT);
    List<Doc> out = new ArrayList<>();
    ArrayDeque<Uri> pending = new ArrayDeque<>();
    pending.add(DocumentsContract.buildDocumentUriUsingTree(tree,
        DocumentsContract.getTreeDocumentId(tree)));
    int folders = 0;
    while (!pending.isEmpty() && folders++ < 400) {
      for (Doc doc : list(activity, tree, pending.removeFirst())) {
        if (doc.directory()) {
          pending.add(doc.uri);
          continue;
        }
        String name = doc.name.toLowerCase(Locale.ROOT);
        if (!name.startsWith(stem + ".")) continue;
        String ending = name.substring(stem.length());
        if (!ending.equals(".srm") && !ending.equals(".sav") && !ending.equals(".rtc")
            && !ending.equals(".state.auto"))
          continue;
        // RetroArch sorts saves by core: the newest one of each kind wins.
        String kind = ending.equals(".sav") ? ".srm" : ending;
        Doc earlier = null;
        for (Doc other : out)
          if (kindOf(other).equals(kind)) earlier = other;
        if (earlier != null && earlier.modified >= doc.modified) continue;
        if (earlier != null) out.remove(earlier);
        out.add(doc);
      }
    }
    return out;
  }

  private String kindOf(Doc doc) {
    String name = doc.name.toLowerCase(Locale.ROOT);
    return name.endsWith(".rtc") ? ".rtc" : name.endsWith(".state.auto") ? ".state.auto" : ".srm";
  }

  /** Writes the game's save of this kind from source; other spellings of it go. */
  private void replaceSave(String ending, Uri source) throws IOException {
    Uri emugo = library.ensureEmugo();
    Uri saves = library.ensureFolder("saves");
    if (emugo == null || saves == null) throw new IOException(text(R.string.choose_a_roms_folder_first));
    String stem = ending.equals(".state.auto") ? ownStem() : game.saveStem;
    String target = stem + (ending.equals(".state.auto") ? ".state" : ending);
    for (Doc doc : list(saves)) {
      String name = doc.name.toLowerCase(Locale.ROOT);
      String lower = stem.toLowerCase(Locale.ROOT);
      boolean same = ending.equals(".srm") ? name.equals(lower + ".sav")
          : ending.equals(".state.auto") ? name.equals(game.saveStem.toLowerCase(Locale.ROOT) + ".state.auto")
          : false;
      if (same) DocumentsContract.deleteDocument(activity.getContentResolver(), doc.uri);
    }
    Uri out = library.findChild(saves, target);
    if (out == null)
      out = DocumentsContract.createDocument(activity.getContentResolver(), saves,
          "application/octet-stream", target);
    copy(source, out);
    // The game's working copy is replaced from the ROMs folder the next time it starts.
    if (ending.equals(".srm")) localFile("save.srm").delete();
    if (ending.equals(".rtc")) localFile("save.rtc").delete();
  }

  private void deleteSave() {
    new PocketDialog.Builder(activity)
        .setTitle(R.string.delete_save_data)
        .setMessage(text(R.string.delete_save_data_confirm, game.title))
        .setPositiveButton(R.string.delete, (d, w) -> background(R.string.save_data_deleted, () -> {
          deleteSaveFiles();
        }))
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  private void deleteSaveFiles() {
    for (Doc doc : files.saves) delete(doc.uri);
    for (Doc doc : files.states) delete(doc.uri);
    if (files.ownSaves != null) delete(files.ownSaves.uri);
    for (String name : new String[] {"save.srm", "save.rtc", "state.sav"}) localFile(name).delete();
    deleteTree(localFile("saves"));
    deleteTree(new File(activity.getFilesDir(), "run/" + ownStem() + ".dualgba"));
  }

  private void deleteSuspendPoints() {
    new PocketDialog.Builder(activity)
        .setTitle(R.string.delete_suspend_points)
        .setMessage(text(R.string.delete_suspend_points_confirm, game.title))
        .setPositiveButton(R.string.delete, (d, w) -> background(R.string.suspend_points_deleted,
            () -> {
              if (files.suspendFolder != null) delete(files.suspendFolder);
            }))
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  // ---- The game itself ----
  private void deleteGame() {
    new PocketDialog.Builder(activity)
        .setTitle(text(R.string.delete_x, game.title))
        .setMessage(R.string.delete_game_question)
        .setItems(new String[] {text(R.string.delete_game_only), text(R.string.delete_game_and_saves),
                      text(R.string.cancel)},
            (d, which) -> {
              if (which == 2) return;
              boolean withSaves = which == 1;
              busy(true);
              new Thread(() -> {
                String error = null;
                try {
                  if (files == null) files = find();
                  Set<String> gone = deleteGameFiles();
                  if (withSaves) {
                    deleteSaveFiles();
                    if (files.suspendFolder != null) delete(files.suspendFolder);
                  }
                  deleteTree(new File(activity.getFilesDir(), "run/" + ownStem()));
                  library.forget(game.system, gone);
                  PlayHistory.forgetGame(library, game);
                  if (library.isFavourite(game)) library.toggleFavourite(game);
                } catch (Exception e) {
                  error = e.getMessage();
                }
                String failure = error;
                activity.runOnUiThread(() -> {
                  busy(false);
                  if (failure != null) {
                    PocketNotice.show(activity, text(R.string.could_not_delete_x, failure));
                    return;
                  }
                  menu.dismiss();
                  host.gamesChanged();
                  PocketNotice.show(activity, text(R.string.x_deleted, game.title));
                });
              }, "EmuGo-delete-game").start();
            })
        .show();
  }

  /** The ROM, and for a CUE or GDI sheet the track files it names. Returns their URIs. */
  private Set<String> deleteGameFiles() throws IOException {
    Set<String> gone = new HashSet<>();
    String name = files != null && files.rom != null && files.rom.name != null
        ? files.rom.name.toLowerCase(Locale.ROOT) : "";
    List<Uri> tracks = new ArrayList<>();
    if (name.endsWith(".cue") || name.endsWith(".gdi")) tracks = tracks(game.uri);
    if (!DocumentsContract.deleteDocument(activity.getContentResolver(), game.uri))
      throw new IOException(text(R.string.could_not_open));
    gone.add(game.uri.toString());
    for (Uri track : tracks)
      if (delete(track)) gone.add(track.toString());
    return gone;
  }

  /** Files named in a CUE or GDI sheet that sit beside it in the index. */
  private List<Uri> tracks(Uri sheet) {
    List<Uri> out = new ArrayList<>();
    Set<String> names = new HashSet<>();
    try (InputStream in = activity.getContentResolver().openInputStream(sheet)) {
      String text = new String(readAll(in), java.nio.charset.StandardCharsets.UTF_8);
      java.util.regex.Matcher quoted = java.util.regex.Pattern.compile("\"([^\"]+)\"").matcher(text);
      while (quoted.find()) names.add(quoted.group(1).toLowerCase(Locale.ROOT));
      // GDI sheets may name tracks without quotes: "1 0 4 2352 track01.bin 0".
      for (String line : text.split("\\r?\\n")) {
        String[] parts = line.trim().split("\\s+");
        if (parts.length >= 6 && !parts[4].startsWith("\""))
          names.add(parts[4].toLowerCase(Locale.ROOT));
      }
    } catch (Exception ignored) {
      return out;
    }
    String parent = parentId(sheet);
    List<Library.Item> candidates = new ArrayList<>();
    for (Library.Item item : library.indexed(game.system))
      if (names.contains(item.name.toLowerCase(Locale.ROOT)) && !item.uri.equals(sheet))
        candidates.add(item);
    for (Library.Item item : candidates)
      if (parent == null || parent.equals(parentId(item.uri))) out.add(item.uri);
    return out;
  }

  private static String parentId(Uri uri) {
    try {
      String id = DocumentsContract.getDocumentId(uri);
      int slash = id.lastIndexOf('/');
      return slash < 0 ? null : id.substring(0, slash);
    } catch (Exception e) {
      return null;
    }
  }

  // ---- Helpers ----
  private interface Work {
    void run() throws Exception;
  }

  /** Runs file work off the main thread, then reports and shows the menu's new state. */
  private void background(int done, Work work) {
    busy(true);
    new Thread(() -> {
      String error = null;
      try {
        work.run();
      } catch (Exception e) {
        error = e.getMessage() == null ? e.toString() : e.getMessage();
      }
      String failure = error;
      Files found = find();
      activity.runOnUiThread(() -> {
        busy(false);
        files = found;
        PocketNotice.show(activity, failure == null ? text(done) : text(R.string.failed_x, failure));
        if (menu.isShowing()) rebuild();
      });
    }, "EmuGo-game-files").start();
  }

  private void busy(boolean value) {
    if (value) PocketNotice.show(activity, R.string.working);
  }

  private void confirmOverwrite(String ending, Runnable then) {
    boolean exists = files != null && !files.saves.isEmpty();
    if (!exists || ending.equals(".rtc")) {
      then.run();
      return;
    }
    new PocketDialog.Builder(activity)
        .setTitle(R.string.replace_save)
        .setMessage(text(R.string.replace_save_confirm, game.title))
        .setPositiveButton(R.string.replace, (d, w) -> then.run())
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  private File localFile(String name) {
    return new File(new File(activity.getFilesDir(), "run/" + ownStem()), name);
  }

  private boolean delete(Uri uri) {
    try {
      return DocumentsContract.deleteDocument(activity.getContentResolver(), uri);
    } catch (Exception e) {
      return false;
    }
  }

  private static void deleteTree(File file) {
    File[] children = file.listFiles();
    if (children != null)
      for (File child : children) deleteTree(child);
    file.delete();
  }

  private Uri create(Uri tree, Uri folder, String name) throws IOException {
    for (Doc doc : list(activity, tree, folder))
      if (doc.name.equalsIgnoreCase(name) && !doc.directory()) return doc.uri;
    Uri out = DocumentsContract.createDocument(activity.getContentResolver(), folder,
        "application/octet-stream", name);
    if (out == null) throw new IOException(text(R.string.could_not_open));
    return out;
  }

  private Uri ensureFolder(Uri tree, Uri parent, String name) throws IOException {
    for (Doc doc : list(activity, tree, parent))
      if (doc.name.equalsIgnoreCase(name) && doc.directory()) return doc.uri;
    Uri out = DocumentsContract.createDocument(activity.getContentResolver(), parent,
        DocumentsContract.Document.MIME_TYPE_DIR, name);
    if (out == null) throw new IOException(text(R.string.could_not_open));
    return out;
  }

  private void copyTree(Uri source, Uri targetTree, Uri target) throws IOException {
    for (Doc doc : list(source)) {
      if (doc.directory()) copyTree(doc.uri, targetTree, ensureFolder(targetTree, target, doc.name));
      else copy(doc.uri, create(targetTree, target, doc.name));
    }
  }

  private void copy(Uri source, Uri target) throws IOException {
    try (InputStream in = activity.getContentResolver().openInputStream(source);
         OutputStream out = activity.getContentResolver().openOutputStream(target, "wt")) {
      if (in == null || out == null) throw new IOException(text(R.string.could_not_open));
      byte[] buffer = new byte[65536];
      int n;
      while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
    }
  }

  private static byte[] readAll(InputStream in) throws IOException {
    java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
    byte[] buffer = new byte[16384];
    int n;
    int total = 0;
    while ((n = in.read(buffer)) > 0 && total < 1 << 20) {
      bytes.write(buffer, 0, n);
      total += n;
    }
    return bytes.toByteArray();
  }

  private String size(long bytes) {
    return android.text.format.Formatter.formatShortFileSize(activity, bytes);
  }

  private static String extension(String name) {
    if (name == null) return "";
    int dot = name.lastIndexOf('.');
    return dot < 0 ? "" : name.substring(dot + 1).toUpperCase(Locale.ROOT);
  }

  /** "ROMs/gba" from the document id, for storage that names files by path. */
  private static String folderPath(Uri uri) {
    String parent = parentId(uri);
    if (parent == null) return "";
    int colon = parent.indexOf(':');
    return colon >= 0 ? parent.substring(colon + 1) : parent;
  }

  private static String year(String date) {
    if (date == null) return "";
    java.util.regex.Matcher m = java.util.regex.Pattern.compile("(19|20)\\d\\d").matcher(date);
    return m.find() ? m.group() : "";
  }
}
