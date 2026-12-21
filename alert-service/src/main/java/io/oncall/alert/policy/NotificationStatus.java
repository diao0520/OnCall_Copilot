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
package io.oncall.alert.policy;

public enum NotificationStatus {
  PENDING,
  CLAIMED,
  SENT,
  DELIVERY_UNCERTAIN,
  DLQ,
  SUPPRESSED,
  CANCELLED;

  public boolean matches(String stored) {
    return name().equals(stored);
  }

  public static NotificationStatus afterRetryableFailure(int attempts) {
    return attempts >= 5 ? DLQ : PENDING;
  }

  public boolean permitsTransition(NotificationStatus next) {
    return switch (this) {
      case PENDING -> next == CLAIMED || permitsPolicyTransition(next);
      case CLAIMED -> next == PENDING || next == SENT || next == DELIVERY_UNCERTAIN || next == DLQ;
      case DLQ -> next == PENDING;
      case SUPPRESSED -> permitsPolicyTransition(next);
      case SENT, DELIVERY_UNCERTAIN, CANCELLED -> false;
    };
  }

  public boolean permitsPolicyTransition(NotificationStatus next) {
    return switch (this) {
      case PENDING -> next == SUPPRESSED || next == CANCELLED;
      case SUPPRESSED -> next == SUPPRESSED || next == PENDING || next == CANCELLED;
      default -> false;
    };
  }
}
