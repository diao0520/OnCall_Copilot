/*
 * Copyright 2026 mumu
 *
 * Licensed under the MIT + NO CLAUDE License (MITNC-1.0).
 * SPDX-License-Identifier: LicenseRef-MITNC-1.0
 *
 * You may obtain a copy of the License at
 *
 *     https://github.com/the-shop/mitnc/blob/main/LICENSE
 *
 * Section 2 (NO CLAUDE EXCLUSION AND RESERVATION OF RIGHTS) applies:
 * no license, permission, or right of any kind is granted to any Excluded Party.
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
