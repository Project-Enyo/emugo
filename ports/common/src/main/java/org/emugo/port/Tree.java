package org.emugo.port;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/** Folders of the player's ROMs folder, which EmuGo! lends for as long as the game is open. */
final class Tree {
  static final class Doc {
    final String name;
    final Uri uri;
    final boolean folder;
    final long size, modified;

    Doc(String name, Uri uri, boolean folder, long size, long modified) {
      this.name = name;
      this.uri = uri;
      this.folder = folder;
      this.size = size;
      this.modified = modified;
    }
  }

  private static final String[] COLUMNS = {Document.COLUMN_DOCUMENT_ID,
      Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE,
      Document.COLUMN_LAST_MODIFIED};
  final ContentResolver resolver;

  Tree(ContentResolver resolver) {
    this.resolver = resolver;
  }

  /** Throws when the folder cannot be listed, which is not the same as an empty one. */
  List<Doc> list(Uri folder) throws IOException {
    List<Doc> out = new ArrayList<>();
    Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(
        folder, DocumentsContract.getDocumentId(folder));
    try (Cursor c = resolver.query(children, COLUMNS, null, null, null)) {
      if (c == null) throw new IOException("Cannot list " + folder);
      while (c.moveToNext())
        out.add(doc(DocumentsContract.buildDocumentUriUsingTree(folder, c.getString(0)), c));
    } catch (RuntimeException e) {
      throw new IOException("Cannot list " + folder, e);
    }
    return out;
  }

  Doc document(Uri uri) throws IOException {
    try (Cursor c = resolver.query(uri, COLUMNS, null, null, null)) {
      if (c == null || !c.moveToFirst()) throw new FileNotFoundException(uri.toString());
      return doc(uri, c);
    } catch (RuntimeException e) {
      throw new IOException("Cannot find " + uri, e);
    }
  }

  /** Whether there is a file at a path below a folder, listed or not. Only for storage whose ids are paths. */
  boolean has(Uri folder, String path) {
    try {
      document(DocumentsContract.buildDocumentUriUsingTree(
          folder, DocumentsContract.getDocumentId(folder) + "/" + path));
      return true;
    } catch (IOException e) {
      return false;
    }
  }

  private static Doc doc(Uri uri, Cursor c) {
    return new Doc(c.getString(1), uri, Document.MIME_TYPE_DIR.equals(c.getString(2)),
        c.getLong(3), c.getLong(4));
  }

  InputStream read(Uri file) throws IOException {
    InputStream in = resolver.openInputStream(file);
    if (in == null) throw new FileNotFoundException(file.toString());
    return in;
  }

  void write(Uri file, File source) throws IOException {
    try (InputStream in = new FileInputStream(source);
        OutputStream out = resolver.openOutputStream(file, "wt")) {
      if (out == null) throw new FileNotFoundException(file.toString());
      in.transferTo(out);
    }
  }

  Uri create(Uri folder, String name, boolean directory) throws IOException {
    // A generic type: with a specific one Android would append its usual extension.
    Uri created = DocumentsContract.createDocument(resolver, folder,
        directory ? Document.MIME_TYPE_DIR : "application/octet-stream", name);
    if (created == null) throw new IOException("Cannot create " + name);
    return created;
  }

  void delete(Uri file) throws IOException {
    DocumentsContract.deleteDocument(resolver, file);
  }
}
