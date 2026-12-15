/*
 * Copyright 2026 mumu
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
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
