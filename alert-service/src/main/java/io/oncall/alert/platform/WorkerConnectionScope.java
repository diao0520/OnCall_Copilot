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
