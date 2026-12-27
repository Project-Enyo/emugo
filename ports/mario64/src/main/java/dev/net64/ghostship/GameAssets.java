package dev.net64.ghostship;

/** The name under which Ghostship exports its extractor. */
public final class GameAssets {
  static {
    System.loadLibrary("main");
  }

  /**
   * Writes sm64.o2r into the folder "to". The recipes folder holds config.yml and assets. Returns
   * null, or what went wrong. Blocks, and never frees its memory.
   */
  public native String nativeGenerateGameArchive(String rom, String recipes, String to);
}
