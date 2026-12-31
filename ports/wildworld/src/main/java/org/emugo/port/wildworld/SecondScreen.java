package org.emugo.port.wildworld;

import android.app.Activity;
import android.app.Presentation;
import android.os.Bundle;
import android.view.Display;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;

/** The other screen of the DS on a display of its own. */
final class SecondScreen extends Presentation implements SurfaceHolder.Callback {
  private final Activity game;

  private SecondScreen(Activity game, Display display) {
    super(game, display);
    this.game = game;
  }

  /** Or null when the display cannot take it. */
  static SecondScreen show(Activity game, Display display) {
    SecondScreen screen = new SecondScreen(game, display);
    try {
      screen.show();
      return screen;
    } catch (WindowManager.InvalidDisplayException e) {
      return null;
    }
  }

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    setCancelable(false);
    SurfaceView view = new SurfaceView(getContext());
    view.getHolder().addCallback(this);
    view.setOnTouchListener((v, event) -> onFinger(event));
    view.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    setContentView(view);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
  }

  private boolean onFinger(MotionEvent event) {
    int action = event.getActionMasked(), lifted = event.getActionIndex();
    boolean over = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL;
    for (int i = 0; i < event.getPointerCount(); i++)
      WildWorldActivity.nativeSecondTouch(event.getPointerId(i),
          !over && !(action == MotionEvent.ACTION_POINTER_UP && i == lifted), event.getX(i), event.getY(i));
    return true;
  }

  // After a touch here, Android sends the buttons here as well.
  @Override
  public boolean dispatchKeyEvent(KeyEvent event) {
    return game.dispatchKeyEvent(event);
  }

  @Override
  public boolean dispatchGenericMotionEvent(MotionEvent event) {
    return game.dispatchGenericMotionEvent(event);
  }

  @Override
  public void surfaceCreated(SurfaceHolder holder) {}

  @Override
  public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
    WildWorldActivity.nativeSecondSurface(holder.getSurface(), width, height);
  }

  @Override
  public void surfaceDestroyed(SurfaceHolder holder) {
    WildWorldActivity.nativeSecondSurface(null, 0, 0);
  }
}
