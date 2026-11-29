package org.emugo.frontend;

import java.util.concurrent.atomic.AtomicInteger;

/** Tracks concurrent work for the launcher's activity indicator. */
final class BackgroundWork {
  private static final AtomicInteger running = new AtomicInteger();
  private BackgroundWork() {}

  static Scope begin() {
    running.incrementAndGet();
    return new Scope();
  }

  static boolean active() { return running.get() > 0; }

  static final class Scope implements AutoCloseable {
    private boolean closed;
    @Override public void close() {
      if (!closed) {
        closed = true;
        running.decrementAndGet();
      }
    }
  }
}
