package org.emugo.port.silksong;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Builds the archive that takes the place of the APK a Unity game normally sits in: the small files
 * of the player's copy, with Android's version of Unity's own C# modules and our C# half.
 */
final class GameData implements AutoCloseable {
  /** Unity has these only on a PC, and the game does not use them. */
  private static final List<String> PC_ONLY = Arrays.asList("UnityEngine.ClusterInputModule.dll",
      "UnityEngine.ClusterRendererModule.dll", "UnityEngine.VirtualTexturingModule.dll");
  static final String OURS = "EmuGo.Silksong.dll";
  private static final String DATA = "assets/bin/Data/";

  private final ZipOutputStream zip;
  private long written;

  /** game: the copied folder "Hollow Knight Silksong_Data". */
  static void build(File game, UnityPackage unity, byte[] ours, File target)
      throws IOException, JSONException {
    File part = new File(target.getPath() + ".part");
    part.delete();
    try (GameData data = new GameData(part)) {
      for (File file : files(game)) {
        String name = file.getName();
        if (name.equals("boot.config")) data.add(name, bootConfig(read(file)));
        else if (name.equals("ScriptingAssemblies.json")) data.add(name, assemblies(read(file)));
        else if (name.equals("RuntimeInitializeOnLoads.json")) data.add(name, starters(read(file)));
        else data.add(name, Files.readAllBytes(file.toPath()));
      }
      byte[] resources = Files.readAllBytes(unity.resources.toPath());
      data.add("unity default resources", resources);
      data.add("Resources/unity default resources", resources);
      data.add("Resources/unity_builtin_extra",
          Files.readAllBytes(new File(game, "Resources/unity_builtin_extra").toPath()));
      for (File file : files(new File(game, "Managed"))) {
        String name = file.getName();
        if (!name.endsWith(".dll") || PC_ONLY.contains(name)) continue;
        File android = new File(unity.managed, name);
        data.add("Managed/" + name, Files.readAllBytes((android.isFile() ? android : file).toPath()));
      }
      for (File file : files(unity.managed)) // those that only Android has, which the others refer to
        if (!new File(game, "Managed/" + file.getName()).exists())
          data.add("Managed/" + file.getName(), Files.readAllBytes(file.toPath()));
      data.add("Managed/" + OURS, ours);
      data.add("Managed/etc/mono/config",
          Files.readAllBytes(new File(game, "MonoBleedingEdge/etc/mono/config").toPath()));
    }
    Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
  }

  private GameData(File target) throws IOException {
    zip = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(target), 1 << 17));
    zip.setMethod(ZipOutputStream.STORED);
  }

  /** Uncompressed and aligned, as Unity reads the files in place. */
  private void add(String path, byte[] content) throws IOException {
    String name = DATA + path;
    ZipEntry entry = new ZipEntry(name);
    entry.setSize(content.length);
    entry.setCompressedSize(content.length);
    CRC32 crc = new CRC32();
    crc.update(content);
    entry.setCrc(crc.getValue());
    entry.setTime(315532800000L); // 1980
    int header = 30 + name.length(); // plain ASCII
    int padding = (int) (4 - (written + header) % 4) % 4;
    if (padding > 0) {
      // An extra field has a header of four bytes itself: an unused number and its length.
      byte[] extra = new byte[4 + padding];
      extra[0] = 0x35;
      extra[1] = (byte) 0xd9;
      extra[2] = (byte) padding;
      entry.setExtra(extra);
      header += extra.length;
    }
    zip.putNextEntry(entry);
    zip.write(content);
    zip.closeEntry();
    written += header + content.length;
  }

  @Override
  public void close() throws IOException {
    zip.close();
  }

  private static File[] files(File folder) throws IOException {
    File[] files = folder.listFiles(File::isFile);
    if (files == null) throw new IOException("Missing: " + folder.getName());
    Arrays.sort(files);
    return files;
  }

  private static String read(File file) throws IOException {
    return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private static byte[] bootConfig(String text) {
    StringBuilder out = new StringBuilder();
    for (String line : text.split("\r?\n"))
      if (!line.isEmpty() && !line.startsWith("gfx-threading-mode=")) out.append(line).append('\n');
    return bytes(out.append("gfx-threading-mode=2\nandroidStartInFullscreen=1\n")
                     .append("androidRenderOutsideSafeArea=1\n")
                     .toString());
  }

  private static byte[] assemblies(String text) throws JSONException {
    JSONObject json = new JSONObject(text);
    JSONArray names = json.getJSONArray("names"), types = json.getJSONArray("types");
    for (int i = names.length() - 1; i >= 0; i--)
      if (PC_ONLY.contains(names.getString(i))) {
        names.remove(i);
        types.remove(i);
      }
    names.put(OURS);
    types.put(16); // the game's own code
    return bytes(json.toString());
  }

  private static byte[] starters(String text) throws JSONException {
    JSONObject json = new JSONObject(text);
    json.getJSONArray("root").put(new JSONObject()
                                      .put("assemblyName", "EmuGo.Silksong")
                                      .put("nameSpace", "EmuGo")
                                      .put("className", "Pad")
                                      .put("methodName", "Init")
                                      .put("loadTypes", 1) // before the first scene
                                      .put("isUnityClass", false));
    return bytes(json.toString());
  }
}
