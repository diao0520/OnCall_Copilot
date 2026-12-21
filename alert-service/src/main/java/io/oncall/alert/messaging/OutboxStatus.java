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
package io.oncall.alert.messaging;

public enum OutboxStatus {
  NEW,
  PENDING,
  PUBLISHING,
  PUBLISHED,
  DLQ;

  public boolean matches(String stored) {
    return name().equals(stored);
  }

  public boolean canTransitionTo(OutboxStatus target) {
    return switch (this) {
      case NEW, PENDING -> target == PUBLISHING;
      case PUBLISHING ->
          target == PUBLISHING || target == PENDING || target == PUBLISHED || target == DLQ;
      case DLQ -> target == PENDING;
      case PUBLISHED -> false;
    };
  }

  public static OutboxStatus afterFailure(int failures, int maxAttempts) {
    return failures >= maxAttempts ? DLQ : PENDING;
  }
}
