package org.emugo.port;

import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * The files in the player's folder, for a port that reads some of them in place because they are
 * too big to copy. The access lasts for as long as the game is open.
 */
public final class PlayerFiles {
  public static final class Item {
    /** Below the folder that was listed, with slashes. */
    public final String path;
    public final long size, modified;
    private final Uri uri;

    private Item(String path, Tree.Doc doc) {
      this.path = path;
      this.size = doc.size;
      this.modified = doc.modified;
      this.uri = doc.uri;
    }
  }

  private final Tree tree;
  private final Uri folder;
  private final String[] markers;

  PlayerFiles(Tree tree, Uri folder, String[] markers) {
    this.tree = tree;
    this.folder = folder;
    this.markers = markers;
  }

  /** The files right in the port's folder and right in the game's, but in no folder below them. */
  public List<Item> top() throws IOException {
    List<Item> out = new ArrayList<>();
    for (Tree.Doc doc : tree.list(folder))
      if (!doc.folder) out.add(new Item(doc.name, doc));
    for (Tree.Doc doc : game())
      if (!doc.folder) out.add(new Item(doc.name, doc));
    return out;
  }

  /** Every file below this folder of the game, or nothing if the folder is not there. */
  public List<Item> list(String path) throws IOException {
    List<Tree.Doc> docs = game();
    for (String name : path.split("/")) {
      Uri next = null;
      for (Tree.Doc doc : docs)
        if (doc.folder && name.equalsIgnoreCase(doc.name)) next = doc.uri;
      if (next == null) return new ArrayList<>();
      docs = tree.list(next);
    }
    List<Item> out = new ArrayList<>();
    collect(docs, "", out);
    return out;
  }

  public InputStream read(Item item) throws IOException {
    return tree.read(item.uri);
  }

  /** For native code, which can read and seek in it like in any other file. On any thread. */
  public ParcelFileDescriptor open(Item item) throws IOException {
    ParcelFileDescriptor file = tree.resolver.openFileDescriptor(item.uri, "r");
    if (file == null) throw new FileNotFoundException(item.path);
    return file;
  }

  private List<Tree.Doc> game() throws IOException {
    List<Tree.Doc> root = GameFiles.findRoot(tree, folder, markers, 0);
    if (root == null) throw new GameFiles.NoFiles();
    return root;
  }

  private void collect(List<Tree.Doc> docs, String prefix, List<Item> out) throws IOException {
    for (Tree.Doc doc : docs)
      if (doc.folder) collect(tree.list(doc.uri), prefix + doc.name + "/", out);
      else out.add(new Item(prefix + doc.name, doc));
  }
}
