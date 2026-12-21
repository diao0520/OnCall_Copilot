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
package io.oncall.alert.platform;

import java.util.function.Supplier;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Selects worker connections before an outer transaction starts, then restores the caller scope.
 */
public final class WorkerConnectionScope {
  private static final ThreadLocal<Boolean> WORKER = new ThreadLocal<>();

  private WorkerConnectionScope() {}

  static boolean isWorker() {
    return Boolean.TRUE.equals(WORKER.get());
  }

  public static <T> T call(Supplier<T> work) {
    if (isWorker() || TransactionSynchronizationManager.isActualTransactionActive()) {
      return work.get();
    }
    WORKER.set(Boolean.TRUE);
    try {
      return work.get();
    } finally {
      WORKER.remove();
    }
  }

  public static Runnable wrap(Runnable work) {
    return () ->
        call(
            () -> {
              work.run();
              return null;
            });
  }
}
