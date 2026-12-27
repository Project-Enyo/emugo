package org.emugo.port.wipeout;

import android.system.Os;
import java.io.File;
import java.nio.file.Files;
import org.emugo.port.SdlPortActivity;

/** wipEout from the player's own game data, run by wipeout-rewrite. */
public final class WipeoutActivity extends SdlPortActivity {
  static {
    System.loadLibrary("emugo_wipeout");
  }

  /** The game's data folder, whether or not its parent "wipeout" was copied along. */
  @Override
  protected String[] markers() {
    return new String[] {"sound/wipeout.vb"};
  }

  @Override
  protected boolean wanted(String path) {
    return true;
  }

  @Override
  protected String[] environment(File files, File saves) throws Exception {
    // The game looks for its data in a folder "wipeout" below the one it runs in.
    File root = new File(getFilesDir(), "root"), link = new File(root, "wipeout");
    root.mkdirs();
    Files.deleteIfExists(link.toPath());
    Os.symlink(files.getPath(), link.getPath());
    return new String[] {"EMUGO_ROOT", root.getPath(), "EMUGO_SAVES", saves.getPath()};
  }
}
