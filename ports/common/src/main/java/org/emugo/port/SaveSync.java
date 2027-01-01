package org.emugo.port;

import android.net.Uri;
import android.util.Log;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeSet;
import org.json.JSONObject;

/**
 * Keeps the game's save folder and ROMs/emugo/saves/&lt;game&gt; the same, so saves travel with the
 * ROMs folder like those of every other game. The state after the last sync is remembered: that
 * tells a change on one side, deleted files included, from one on both. If both sides changed, the
 * newer file wins and the other is kept in the port's "conflicts" folder.
 *
 * <p>Android's storage service sometimes lists a folder as empty although its files are there. That
 * is an error and not a deletion: then nothing is changed, and the next sync makes up for it.
 */
final class SaveSync {
  private final Tree tree;
  private final Uri remote;
  private final File local, index, conflicts;

  SaveSync(Tree tree, Uri remote, File local, File index, File conflicts) {
    this.tree = tree;
    this.remote = remote;
    this.local = local;
    this.index = index;
    this.conflicts = conflicts;
  }

  synchronized void sync() throws IOException {
    Map<String, Tree.Doc> theirs = new HashMap<>();
    Map<String, Uri> folders = new HashMap<>();
    folders.put("", remote);
    listRemote(remote, "", theirs, folders);
    Map<String, File> ours = new HashMap<>();
    local.mkdirs();
    listLocal(local, "", ours);
    Map<String, String> last = readIndex();
    Map<String, String> next = new HashMap<>();
    TreeSet<String> paths = new TreeSet<>(theirs.keySet());
    paths.addAll(ours.keySet());
    paths.addAll(last.keySet());
    for (String path : paths)
      if (!theirs.containsKey(path) && tree.has(remote, path))
        throw new IOException("Android does not list " + path + ", but it is there");
    for (String path : paths) {
      Tree.Doc doc = theirs.get(path);
      File file = ours.get(path);
      String l = null, r = null, before = last.get(path);
      if (file != null)
        try (InputStream in = new FileInputStream(file)) {
          l = hash(in);
        }
      if (doc != null)
        try (InputStream in = tree.read(doc.uri)) {
          r = hash(in);
        }
      boolean takeTheirs;
      if (equal(l, r)) {
        if (l != null) next.put(path, l);
        continue;
      } else if (equal(l, before)) {
        takeTheirs = true;
      } else if (equal(r, before)) {
        takeTheirs = false;
      } else {
        // Changed on both sides. A changed file beats a deleted one.
        takeTheirs = doc != null && (file == null || doc.modified > file.lastModified());
        if (doc != null && file != null) keepLoser(path, takeTheirs ? file : null, doc);
      }
      if (takeTheirs) {
        File target = new File(local, path);
        if (doc == null) {
          // Deleted in the ROMs folder. Set aside rather than lost, should that be a mistake.
          File kept = new File(conflicts, System.currentTimeMillis() + "/" + path);
          kept.getParentFile().mkdirs();
          Files.move(target.toPath(), kept.toPath());
        } else {
          download(doc, target);
          next.put(path, r);
        }
      } else if (file == null) {
        tree.delete(doc.uri);
      } else {
        tree.write(doc != null ? doc.uri : create(path, folders), file);
        next.put(path, l);
      }
      Log.i("EmuGo-port", "Save " + path + (takeTheirs ? " taken from" : " written to") + " the ROMs folder");
    }
    writeIndex(next);
  }

  private void keepLoser(String path, File ours, Tree.Doc theirs) throws IOException {
    File kept = new File(conflicts, System.currentTimeMillis() + "/" + path);
    kept.getParentFile().mkdirs();
    if (ours != null) Files.copy(ours.toPath(), kept.toPath());
    else download(theirs, kept);
  }

  private void download(Tree.Doc doc, File target) throws IOException {
    target.getParentFile().mkdirs();
    File part = new File(target.getParentFile(), target.getName() + ".part");
    try (InputStream in = tree.read(doc.uri); OutputStream out = new FileOutputStream(part)) {
      in.transferTo(out);
    }
    Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
  }

  private Uri create(String path, Map<String, Uri> folders) throws IOException {
    int slash = path.lastIndexOf('/');
    return tree.create(folder(slash < 0 ? "" : path.substring(0, slash), folders),
        path.substring(slash + 1), false);
  }

  private Uri folder(String path, Map<String, Uri> folders) throws IOException {
    Uri found = folders.get(path);
    if (found != null) return found;
    int slash = path.lastIndexOf('/');
    Uri created = tree.create(folder(slash < 0 ? "" : path.substring(0, slash), folders),
        path.substring(slash + 1), true);
    folders.put(path, created);
    return created;
  }

  private void listRemote(Uri folder, String prefix, Map<String, Tree.Doc> out,
      Map<String, Uri> folders) throws IOException {
    for (Tree.Doc doc : tree.list(folder)) {
      String path = prefix + doc.name;
      if (doc.folder) {
        folders.put(path, doc.uri);
        listRemote(doc.uri, path + "/", out, folders);
      } else if (!ignored(doc.name)) {
        out.put(path, doc);
      }
    }
  }

  private static void listLocal(File folder, String prefix, Map<String, File> out) {
    File[] files = folder.listFiles();
    if (files == null) return;
    for (File file : files) {
      if (file.isDirectory()) listLocal(file, prefix + file.getName() + "/", out);
      else if (!ignored(file.getName())) out.put(prefix + file.getName(), file);
    }
  }

  /** Half-written copies and Syncthing's own files. */
  private static boolean ignored(String name) {
    return name.endsWith(".part") || name.startsWith(".syncthing") || name.endsWith(".tmp")
        || name.contains(".sync-conflict-");
  }

  private Map<String, String> readIndex() {
    Map<String, String> out = new HashMap<>();
    try {
      JSONObject json = new JSONObject(
          new String(Files.readAllBytes(index.toPath()), StandardCharsets.UTF_8));
      // Another ROMs folder is another history.
      if (!remote.toString().equals(json.optString("folder"))) return out;
      JSONObject files = json.getJSONObject("files");
      for (java.util.Iterator<String> keys = files.keys(); keys.hasNext();) {
        String key = keys.next();
        out.put(key, files.getString(key));
      }
    } catch (Exception ignored) {
    }
    return out;
  }

  private void writeIndex(Map<String, String> files) throws IOException {
    try {
      byte[] data = new JSONObject()
                        .put("folder", remote.toString())
                        .put("files", new JSONObject(files))
                        .toString()
                        .getBytes(StandardCharsets.UTF_8);
      Files.write(index.toPath(), data);
    } catch (org.json.JSONException e) {
      throw new IOException(e);
    }
  }

  private static String hash(InputStream in) throws IOException {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] buffer = new byte[65536];
      int n;
      while ((n = in.read(buffer)) > 0) digest.update(buffer, 0, n);
      return android.util.Base64.encodeToString(digest.digest(), android.util.Base64.NO_WRAP);
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IOException(e);
    }
  }

  private static boolean equal(String a, String b) {
    return java.util.Objects.equals(a, b);
  }
}
