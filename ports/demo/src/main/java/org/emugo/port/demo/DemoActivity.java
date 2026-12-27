package org.emugo.port.demo;

import java.io.File;
import org.emugo.port.SdlPortActivity;

/** The smallest port there is, as a template for new ones: a spinning cube. See ports/README.md. */
public final class DemoActivity extends SdlPortActivity {
  static {
    System.loadLibrary("emugo_demo");
  }

  /** The files by which the game's folder is recognised. The cube needs none. */
  @Override
  protected String[] markers() {
    return new String[0];
  }

  /** Whether the game needs this file; the others are not copied. */
  @Override
  protected boolean wanted(String path) {
    return true;
  }

  /** Environment variables for the game, as name, value... Most games need the path of saves here. */
  @Override
  protected String[] environment(File files, File saves) {
    return new String[0];
  }
}
