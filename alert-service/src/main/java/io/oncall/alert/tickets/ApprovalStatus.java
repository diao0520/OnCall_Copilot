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
package io.oncall.alert.tickets;

public enum ApprovalStatus {
  PENDING,
  APPROVED,
  REJECTED,
  CANCELLED,
  EXPIRED;

  boolean matches(String stored) {
    return name().equals(stored);
  }

  enum Execution {
    NOT_STARTED,
    FAILED,
    SUCCEEDED;

    boolean matches(String stored) {
      return name().equals(stored);
    }
  }

  enum Decision {
    APPROVE(APPROVED),
    REJECT(REJECTED),
    CANCEL(CANCELLED);

    private final ApprovalStatus status;

    Decision(ApprovalStatus status) {
      this.status = status;
    }

    ApprovalStatus target() {
      return status;
    }

    ApprovalStatus next(String source) {
      return PENDING.matches(source) ? status : null;
    }

    static Decision parse(String value) {
      for (var decision : values()) {
        if (decision.name().equals(value)) return decision;
      }
      return null;
    }
  }
}
