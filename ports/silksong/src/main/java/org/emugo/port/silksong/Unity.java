package org.emugo.port.silksong;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import dalvik.system.DexClassLoader;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;

/** Unity's player for Android, which this add-on neither contains nor was compiled against. */
final class Unity {
  private final Class<?> type;
  private final Object player;

  /** Loads Unity's native code as well. The game starts with the first onResume. */
  Unity(Activity activity, UnityPackage unity, Runnable ended) throws Exception {
    ClassLoader loader = new DexClassLoader(unity.dex.getPath(), null, unity.libraries.getPath(),
        activity.getClass().getClassLoader());
    type = loader.loadClass("com.unity3d.player.UnityPlayerForActivityOrService");
    Class<?> events = loader.loadClass("com.unity3d.player.IUnityPlayerLifecycleEvents");
    Object listener = Proxy.newProxyInstance(loader, new Class<?>[] {events}, (proxy, method, args) -> {
      switch (method.getName()) {
        case "onUnityPlayerQuitted": ended.run(); return null;
        case "hashCode": return System.identityHashCode(proxy);
        case "equals": return proxy == args[0];
        case "toString": return "EmuGo";
        default: return null;
      }
    });
    try {
      player = type.getConstructor(Context.class, events).newInstance(activity, listener);
    } catch (InvocationTargetException e) {
      throw e.getCause() instanceof Exception ? (Exception) e.getCause() : e;
    }
  }

  FrameLayout view() {
    return (FrameLayout) call("getFrameLayout");
  }

  SurfaceView surface() {
    return find((FrameLayout) call("getFrameLayout"));
  }

  private static SurfaceView find(ViewGroup group) {
    for (int i = 0; i < group.getChildCount(); i++) {
      View child = group.getChildAt(i);
      if (child instanceof SurfaceView) return (SurfaceView) child;
      if (child instanceof ViewGroup) {
        SurfaceView found = find((ViewGroup) child);
        if (found != null) return found;
      }
    }
    return null;
  }

  void setPaused(boolean paused) {
    call(paused ? "onPause" : "onResume");
  }

  void focusChanged(boolean focused) {
    call("windowFocusChanged", boolean.class, focused);
  }

  void configurationChanged(Configuration configuration) {
    call("configurationChanged", Configuration.class, configuration);
  }

  private Object call(String method) {
    try {
      return type.getMethod(method).invoke(player);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(method, e);
    }
  }

  private void call(String method, Class<?> parameter, Object value) {
    try {
      type.getMethod(method, parameter).invoke(player, value);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(method, e);
    }
  }
}
