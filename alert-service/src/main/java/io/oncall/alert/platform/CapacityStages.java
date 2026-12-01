package io.oncall.alert.platform;

import org.slf4j.LoggerFactory;

public final class CapacityStages {
  private static final boolean ENABLED = Boolean.getBoolean("oncall.capacity.stages");

  private CapacityStages() {}

  private static final ThreadLocal<String> EVENT = new ThreadLocal<>();

  public static boolean enabled() {
    return ENABLED;
  }

  public static void begin(String eventId) {
    if (ENABLED) EVENT.set(eventId);
  }

  public static void end() {
    if (ENABLED) EVENT.remove();
  }

  public static void elapsed(String stage, long started) {
    if (ENABLED) mark(EVENT.get(), stage, System.nanoTime() - started);
  }

  public static void mark(String eventId, String stage, long durationNanos) {
    if (ENABLED && eventId != null && eventId.matches("[a-fA-F0-9-]{36}"))
      LoggerFactory.getLogger("io.oncall.alert.messaging.CapacityStages")
          .info("CAP_STAGE {} {} {} {}", eventId, stage, System.currentTimeMillis(), durationNanos);
  }
}
