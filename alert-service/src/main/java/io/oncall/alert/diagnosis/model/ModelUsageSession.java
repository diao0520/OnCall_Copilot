package io.oncall.alert.diagnosis.model;

import java.util.function.Supplier;

/** Associates synchronous model calls with the worker's durable diagnosis session. */
public final class ModelUsageSession {
  private static final ThreadLocal<String> SESSION = new ThreadLocal<>();

  private ModelUsageSession() {}

  public static <T> T run(String sessionId, Supplier<T> task) {
    String previous = SESSION.get();
    SESSION.set(sessionId);
    try {
      return task.get();
    } finally {
      if (previous == null) SESSION.remove();
      else SESSION.set(previous);
    }
  }

  static String current() {
    return SESSION.get();
  }
}
