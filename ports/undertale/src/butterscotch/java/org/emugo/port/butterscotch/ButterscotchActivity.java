package org.emugo.port.butterscotch;

import android.graphics.Bitmap;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.widget.FrameLayout;
import java.io.File;
import java.util.function.Consumer;
import org.emugo.port.PortActivity;

/** A GameMaker game run by Butterscotch: its picture, sound and life cycle. */
public abstract class ButterscotchActivity extends PortActivity implements SurfaceHolder.Callback {
  private GameThread game;

  /** Lets go of everything held: what is released while the game menu is open never arrives. */
  protected abstract void releaseInput();

  /** On the game's thread before each frame's input. */
  protected void beforeFrame() {}

  /** osType is GameMaker's os_type for the system that the data file was made for. */
  protected final void startGame(FrameLayout parent, File data, File saves, int osType) {
    game = new GameThread(data.getPath(), saves.getPath(), osType, this::beforeFrame, this::gameEnded,
        this::failed, this::setPicture);
    game.start();
    SurfaceView view = new SurfaceView(this);
    view.getHolder().addCallback(this);
    parent.addView(view, 0, new FrameLayout.LayoutParams(-1, -1));
  }

  /** Calls ButterscotchNative on the game's thread; nothing if no game runs. */
  protected final void input(Runnable call) {
    if (game != null) game.input(call);
  }

  protected static File find(File folder, String name) {
    File[] files = folder.listFiles();
    if (files != null)
      for (File file : files)
        if (file.getName().equalsIgnoreCase(name)) return file;
    return null;
  }

  @Override
  protected void setPaused(boolean paused) {
    if (game == null) return;
    if (paused) releaseInput();
    game.setPaused(paused);
  }

  @Override
  protected void stopGame() {
    if (game != null) game.quit();
    game = null;
  }

  @Override
  protected void takeScreenshot(Consumer<Bitmap> done) {
    if (game != null) game.screenshot(done);
  }

  @Override
  public void surfaceCreated(SurfaceHolder holder) {}

  @Override
  public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
    if (game != null) game.setSurface(holder.getSurface());
  }

  @Override
  public void surfaceDestroyed(SurfaceHolder holder) {
    if (game != null) game.setSurface(null);
  }
}
