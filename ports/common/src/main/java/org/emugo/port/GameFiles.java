package org.emugo.port;

import android.net.Uri;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.IntConsumer;

/**
 * The port's own copy of the game files. Game engines need real paths, which Android's document
 * folders do not have. Only new and changed files are copied.
 */
final class GameFiles {
  /** Which files the game needs, by path below the folder that holds one of the markers. */
  interface Filter {
    boolean wanted(String path);
  }

  static final class NoSpace extends IOException {
    final long missing;

    NoSpace(long missing) {
      this.missing = missing;
    }
  }

  static final class NoFiles extends IOException {}

  private static final int MAX_DEPTH = 5;
  private static final long RESERVE = 64L << 20;

  private static final class Entry {
    final String path;
    final Tree.Doc doc;

    Entry(String path, Tree.Doc doc) {
      this.path = path;
      this.doc = doc;
    }
  }

  /** Brings target up to date with the folder; percent is called with 0 to 100 while copying. */
  static void sync(Tree tree, Uri folder, String[] markers, Filter filter, File target,
      IntConsumer percent) throws IOException {
    List<Tree.Doc> root = findRoot(tree, folder, markers, 0);
    if (root == null) throw new NoFiles();
    sync(tree, root, filter, target, percent);
  }

  /** The same for a game that is a single file, such as a ROM. */
  static void syncFile(Tree tree, Uri file, File target, IntConsumer percent) throws IOException {
    sync(tree, Collections.singletonList(tree.document(file)), path -> true, target, percent);
  }

  private static void sync(Tree tree, List<Tree.Doc> root, Filter filter, File target,
      IntConsumer percent) throws IOException {
    List<Entry> entries = new ArrayList<>();
    collect(tree, root, "", filter, entries);
    Set<String> known = new HashSet<>();
    List<Entry> pending = new ArrayList<>();
    long bytes = 0, replaced = 0;
    for (Entry entry : entries) {
      known.add(entry.path);
      File file = new File(target, entry.path);
      // Copies carry the original's time, to the second: some file systems keep no more.
      if (file.isFile() && file.length() == entry.doc.size
          && file.lastModified() / 1000 == entry.doc.modified / 1000)
        continue;
      pending.add(entry);
      bytes += entry.doc.size;
      replaced += file.length();
    }
    removeOthers(target, "", known);
    target.mkdirs();
    long missing = bytes - replaced + RESERVE - target.getUsableSpace();
    if (!pending.isEmpty() && missing > 0) throw new NoSpace(missing);
    long done = 0;
    int shown = -1;
    byte[] buffer = new byte[1 << 17];
    for (Entry entry : pending) {
      File file = new File(target, entry.path);
      File parent = file.getParentFile();
      if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("Cannot create " + parent);
      File part = new File(parent, file.getName() + ".part");
      try (InputStream in = tree.read(entry.doc.uri); OutputStream out = new FileOutputStream(part)) {
        int n;
        while ((n = in.read(buffer)) > 0) {
          out.write(buffer, 0, n);
          done += n;
          int now = bytes == 0 ? 100 : (int) Math.min(100, done * 100 / bytes);
          if (now != shown) percent.accept(shown = now);
        }
      }
      part.setLastModified(entry.doc.modified);
      if (!part.renameTo(file)) throw new IOException("Cannot write " + entry.path);
    }
  }

  /** The folder with a marker in it, however deep the player copied the game. */
  private static List<Tree.Doc> findRoot(Tree tree, Uri folder, String[] markers, int depth)
      throws IOException {
    List<Tree.Doc> docs = tree.list(folder);
    for (Tree.Doc doc : docs)
      for (String marker : markers)
        if (marks(tree, doc, marker)) return docs;
    if (depth < MAX_DEPTH)
      for (Tree.Doc doc : docs)
        if (doc.folder) {
          List<Tree.Doc> found = findRoot(tree, doc.uri, markers, depth + 1);
          if (found != null) return found;
        }
    return null;
  }

  /** A marker is a file name, or the path of a file below the folder. */
  private static boolean marks(Tree tree, Tree.Doc doc, String marker) throws IOException {
    int slash = marker.indexOf('/');
    if (slash < 0) return !doc.folder && marker.equalsIgnoreCase(doc.name);
    if (!doc.folder || !marker.substring(0, slash).equalsIgnoreCase(doc.name)) return false;
    for (Tree.Doc child : tree.list(doc.uri))
      if (marks(tree, child, marker.substring(slash + 1))) return true;
    return false;
  }

  private static void collect(Tree tree, List<Tree.Doc> docs, String prefix, Filter filter,
      List<Entry> out) throws IOException {
    for (Tree.Doc doc : docs) {
      String path = prefix + doc.name;
      if (doc.folder) {
        if (filter.wanted(path + "/")) collect(tree, tree.list(doc.uri), path + "/", filter, out);
      } else if (filter.wanted(path)) {
        out.add(new Entry(path, doc));
      }
    }
  }

  private static void removeOthers(File folder, String prefix, Set<String> known) {
    File[] files = folder.listFiles();
    if (files == null) return;
    for (File file : files) {
      String path = prefix + file.getName();
      if (file.isDirectory()) {
        removeOthers(file, path + "/", known);
        file.delete(); // only works when it is empty
      } else if (!known.contains(path)) {
        file.delete();
      }
    }
  }

  private GameFiles() {}
}
