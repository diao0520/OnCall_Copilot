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
package io.oncall.alert.recovery;

public enum RecoveryCheckStatus {
  QUEUED,
  RUNNING,
  COMPLETED,
  FAILED;

  public boolean canTransitionTo(RecoveryCheckStatus target) {
    return switch (this) {
      case QUEUED -> target == RUNNING;
      case RUNNING -> target == COMPLETED || target == FAILED;
      case COMPLETED, FAILED -> false;
    };
  }

  String sourceFor(RecoveryCheckStatus target) {
    if (!canTransitionTo(target))
      throw new IllegalArgumentException("Illegal recovery check transition");
    return name();
  }
}
