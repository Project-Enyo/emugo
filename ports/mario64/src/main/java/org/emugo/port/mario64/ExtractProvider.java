package org.emugo.port.mario64;

import android.content.ContentProvider;
import android.content.ContentProviderClient;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Process;
import android.os.RemoteException;
import android.util.Log;
import dev.net64.ghostship.GameAssets;
import java.io.File;
import java.io.IOException;

/** Runs Ghostship's extractor in a process of its own, which ends with it. */
public final class ExtractProvider extends ContentProvider {
  private static final String TAG = "EmuGo-port", RECIPES = "recipes", TO = "to", ERROR = "error";
  private static final int STACK = 16 << 20;

  /** Creates sm64.o2r in the folder "to"; blocks. */
  static void extract(Context context, File rom, File recipes, File to) throws IOException {
    Bundle arguments = new Bundle();
    arguments.putString(RECIPES, recipes.getPath());
    arguments.putString(TO, to.getPath());
    ContentProviderClient client = context.getContentResolver().acquireUnstableContentProviderClient(
        context.getPackageName() + ".extract");
    if (client == null) throw new IOException("No extractor");
    try {
      Bundle result = client.call("extract", rom.getPath(), arguments);
      String error = result == null ? "No answer" : result.getString(ERROR);
      if (error != null) throw new IOException(error);
    } catch (RemoteException e) {
      throw new IOException("The extractor crashed", e);
    } finally {
      try {
        client.call("end", null, null);
      } catch (RemoteException expected) {
        // The process is gone, as asked.
      }
      client.close();
    }
  }

  @Override
  public Bundle call(String method, String rom, Bundle arguments) {
    if ("end".equals(method)) Process.killProcess(Process.myPid());
    String[] error = {"Interrupted"};
    // A thread of our own for its stack: the ones that answer calls have a small one.
    Thread thread = new Thread(null, () -> {
      try {
        error[0] = new GameAssets().nativeGenerateGameArchive(
            rom, arguments.getString(RECIPES), arguments.getString(TO));
      } catch (Throwable e) {
        Log.e(TAG, "Cannot extract", e);
        error[0] = String.valueOf(e);
      }
    }, "Extract", STACK);
    thread.start();
    try {
      thread.join();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    Bundle result = new Bundle();
    result.putString(ERROR, error[0]);
    return result;
  }

  @Override
  public boolean onCreate() {
    return true;
  }

  @Override
  public Cursor query(Uri uri, String[] projection, String selection, String[] arguments, String order) {
    return null;
  }

  @Override
  public String getType(Uri uri) {
    return null;
  }

  @Override
  public Uri insert(Uri uri, ContentValues values) {
    return null;
  }

  @Override
  public int delete(Uri uri, String selection, String[] arguments) {
    return 0;
  }

  @Override
  public int update(Uri uri, ContentValues values, String selection, String[] arguments) {
    return 0;
  }
}
