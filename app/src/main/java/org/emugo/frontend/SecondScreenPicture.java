package org.emugo.frontend;

import android.app.Presentation;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.view.Display;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.WindowManager;

/**
 * A game picture on the second screen, like the lower screen of a DS: two players on one
 * dual-screen device each get a screen of their own. Frames come from the core thread; a render
 * thread of its own draws the newest one, scaled to fit with square pixels.
 */
final class SecondScreenPicture {
  private final Presentation presentation;
  private final View view;

  private SecondScreenPicture(Context context, Display display) {
    presentation = new Presentation(context, display);
    view = new View(presentation.getContext());
    presentation.setContentView(view);
    if (presentation.getWindow() != null)
      presentation.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
  }

  /** Shows a picture on display, or returns null when the display cannot take one. */
  static SecondScreenPicture show(Context context, Display display) {
    if (display == null) return null;
    SecondScreenPicture picture = new SecondScreenPicture(context, display);
    try {
      picture.presentation.show();
      return picture;
    } catch (WindowManager.InvalidDisplayException e) {
      picture.view.release();
      return null;
    }
  }

  /** Core thread: a frame of width x height pixels, starting at offset with stride per row. */
  void update(int[] pixels, int offset, int stride, int width, int height) {
    view.update(pixels, offset, stride, width, height);
  }

  void dismiss() {
    view.release();
    try {
      presentation.dismiss();
    } catch (IllegalArgumentException ignored) {
      // The display went away already.
    }
  }

  private static final class View extends SurfaceView implements SurfaceHolder.Callback {
    private final Object lock = new Object();
    private int[] latest = new int[0];
    private int width, height;
    private boolean fresh, running = true, ready;
    private Bitmap bitmap;
    private final Paint paint = new Paint();
    private final Rect target = new Rect();

    View(Context context) {
      super(context);
      paint.setFilterBitmap(false);
      getHolder().addCallback(this);
      new Thread(this::renderLoop, "EmuGo-render-2").start();
    }

    void update(int[] pixels, int offset, int stride, int w, int h) {
      synchronized (lock) {
        if (latest.length < w * h) latest = new int[w * h];
        for (int y = 0; y < h; y++)
          System.arraycopy(pixels, offset + y * stride, latest, y * w, w);
        width = w;
        height = h;
        fresh = true;
        lock.notifyAll();
      }
    }

    void release() {
      synchronized (lock) {
        running = false;
        lock.notifyAll();
      }
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
      synchronized (lock) {
        ready = true;
        fresh = true;
        lock.notifyAll();
      }
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {
      synchronized (lock) {
        fresh = true;
        lock.notifyAll();
      }
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
      synchronized (lock) {
        ready = false;
      }
    }

    private void renderLoop() {
      while (true) {
        synchronized (lock) {
          while (running && (!fresh || !ready || width == 0)) {
            try {
              lock.wait();
            } catch (InterruptedException e) {
              return;
            }
          }
          if (!running) return;
          if (bitmap == null || bitmap.getWidth() != width || bitmap.getHeight() != height)
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
          bitmap.setPixels(latest, 0, width, 0, 0, width, height);
          fresh = false;
        }
        SurfaceHolder holder = getHolder();
        Canvas canvas = null;
        try {
          canvas = holder.lockHardwareCanvas();
          if (canvas == null) continue;
          canvas.drawColor(0xff000000);
          // As large as fits, square pixels, centred.
          float scale = Math.min(canvas.getWidth() / (float) bitmap.getWidth(),
              canvas.getHeight() / (float) bitmap.getHeight());
          int w = Math.round(bitmap.getWidth() * scale), h = Math.round(bitmap.getHeight() * scale);
          int left = (canvas.getWidth() - w) / 2, top = (canvas.getHeight() - h) / 2;
          target.set(left, top, left + w, top + h);
          canvas.drawBitmap(bitmap, null, target, paint);
        } catch (IllegalArgumentException | IllegalStateException ignored) {
          // The surface went away meanwhile.
        } finally {
          if (canvas != null) {
            try {
              holder.unlockCanvasAndPost(canvas);
            } catch (IllegalArgumentException | IllegalStateException ignored) {
            }
          }
        }
      }
    }
  }
}
