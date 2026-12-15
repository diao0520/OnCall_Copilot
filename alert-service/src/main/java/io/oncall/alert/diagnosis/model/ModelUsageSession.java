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
