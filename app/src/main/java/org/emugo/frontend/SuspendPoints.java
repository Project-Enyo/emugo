package org.emugo.frontend;

import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Four suspend points per game, like Switch Online: a save state and a screenshot each, kept in
 * ROMs/emugo/states/[game]/ so they sync with the rest of the folder. Every call that touches the
 * ROMs folder blocks and belongs on a background thread.
 */
final class SuspendPoints {
  static final int COUNT = 4;
  private final Context context;
  private final Library library;
  private final File local;
  private final String game;

  static final class Slot {
    final int number;
    Uri state, image;
    long time;

    Slot(int number) {
      this.number = number;
    }

    boolean exists() {
      return state != null;
    }
  }

  SuspendPoints(Context context, Library library, File work, String game) {
    this.context = context;
    this.library = library;
    this.local = new File(work, "slots");
    this.game = game;
    local.mkdirs();
  }

  /** Where the core writes a new suspend point before it is stored. */
  File stagingFile(int number) {
    return new File(local, "slot" + number + ".state");
  }

  private Uri folder(boolean create) throws IOException {
    Uri emugo = library.ensureEmugo();
    Uri states = library.findChild(emugo, "states");
    if (states == null && create)
      states = DocumentsContract.createDocument(context.getContentResolver(), emugo,
          DocumentsContract.Document.MIME_TYPE_DIR, "states");
    if (states == null) return null;
    Uri folder = library.findChild(states, game);
    if (folder == null && create)
      folder = DocumentsContract.createDocument(context.getContentResolver(), states,
          DocumentsContract.Document.MIME_TYPE_DIR, game);
    return folder;
  }

  List<Slot> list() {
    List<Slot> slots = new ArrayList<>();
    for (int i = 1; i <= COUNT; i++) slots.add(new Slot(i));
    try {
      Uri folder = folder(false);
      if (folder == null) return slots;
      Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(
          library.root, DocumentsContract.getDocumentId(folder));
      try (Cursor c = context.getContentResolver().query(children,
               new String[] {DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                   DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                   DocumentsContract.Document.COLUMN_LAST_MODIFIED},
               null, null, null)) {
        while (c != null && c.moveToNext()) {
          String name = c.getString(1);
          if (name == null || !name.startsWith("slot")) continue;
          int dot = name.indexOf('.');
          int number;
          try {
            number = Integer.parseInt(name.substring(4, dot < 0 ? name.length() : dot));
          } catch (NumberFormatException e) {
            continue;
          }
          if (number < 1 || number > COUNT) continue;
          Slot slot = slots.get(number - 1);
          Uri uri = DocumentsContract.buildDocumentUriUsingTree(library.root, c.getString(0));
          if (name.endsWith(".state")) {
            slot.state = uri;
            slot.time = c.getLong(2);
          } else if (name.endsWith(".png")) {
            slot.image = uri;
          }
        }
      }
    } catch (Exception ignored) {
    }
    return slots;
  }

  /** Copies a suspend point the core just wrote to the ROMs folder, with its screenshot. */
  void store(int number, Bitmap screenshot) throws IOException {
    Uri folder = folder(true);
    if (folder == null) throw new IOException("No ROMs folder");
    File staged = stagingFile(number);
    try (InputStream in = new FileInputStream(staged);
         OutputStream out = open(folder, "slot" + number + ".state", "application/octet-stream")) {
      copy(in, out);
    }
    if (screenshot != null)
      try (OutputStream out = open(folder, "slot" + number + ".png", "image/png")) {
        screenshot.compress(Bitmap.CompressFormat.PNG, 100, out);
      }
    staged.delete();
  }

  /** A local copy of a suspend point's state for the core to load. */
  File fetch(Slot slot) throws IOException {
    File target = new File(local, "load.state");
    try (InputStream in = context.getContentResolver().openInputStream(slot.state);
         OutputStream out = new FileOutputStream(target)) {
      if (in == null) throw new IOException("Cannot open suspend point");
      copy(in, out);
    }
    return target;
  }

  void delete(Slot slot) {
    for (Uri uri : new Uri[] {slot.state, slot.image}) {
      if (uri == null) continue;
      try {
        DocumentsContract.deleteDocument(context.getContentResolver(), uri);
      } catch (Exception ignored) {
      }
    }
  }

  private OutputStream open(Uri folder, String name, String mime) throws IOException {
    Uri file = library.findChild(folder, name);
    if (file == null)
      file = DocumentsContract.createDocument(context.getContentResolver(), folder, mime, name);
    OutputStream out = file == null ? null : context.getContentResolver().openOutputStream(file, "wt");
    if (out == null) throw new IOException("Cannot write " + name);
    return out;
  }

  private static void copy(InputStream in, OutputStream out) throws IOException {
    byte[] buffer = new byte[65536];
    int n;
    while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
  }
}
