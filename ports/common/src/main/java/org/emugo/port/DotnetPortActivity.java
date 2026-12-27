package org.emugo.port;

import android.content.res.AssetManager;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;

/**
 * A port whose game is a .NET program that uses SDL. The native half is dotnet.c in
 * common/src/main/cpp; common/dotnet.gradle puts the runtime into the APK.
 */
public abstract class DotnetPortActivity extends SdlPortActivity {
  static {
    // It uses Android's own cryptography, and gets to know Java only when Java loads it.
    System.loadLibrary("System.Security.Cryptography.Native.Android");
  }

  /** The runtime's assemblies as files, unpacked once per version. */
  protected final File unpackDotnet() throws IOException {
    AssetManager assets = getAssets();
    String version = assets.list("dotnet")[0];
    File parent = new File(getFilesDir(), "dotnet"), target = new File(parent, version);
    if (target.isDirectory()) return target;
    delete(parent);
    File part = new File(parent, "part");
    if (!part.mkdirs()) throw new IOException("Cannot create " + part);
    for (String name : assets.list("dotnet/" + version))
      try (InputStream in = assets.open("dotnet/" + version + "/" + name);
           OutputStream out = new FileOutputStream(new File(part, name))) {
        in.transferTo(out);
      }
    if (!part.renameTo(target)) throw new IOException("Cannot create " + target);
    return target;
  }

  private static void delete(File file) {
    File[] children = file.listFiles();
    if (children != null)
      for (File child : children) delete(child);
    file.delete();
  }

  /** For the first start; later the game's own setting counts. */
  protected final String language() {
    String chosen = getIntent().getStringExtra(EXTRA_LANGUAGE);
    return "Deutsch".equals(chosen) ? "de"
        : "English".equals(chosen) ? "en" : Locale.getDefault().getLanguage();
  }
}
