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
package io.oncall.alert.postmortem;

public enum PostmortemIndexStatus {
  PENDING,
  CHUNKING,
  INDEXING,
  READY,
  FAILED,
  WAITING_CONFIGURATION,
  REVOKED;

  boolean retryable() {
    return this == FAILED || this == WAITING_CONFIGURATION;
  }

  boolean canAdvanceTo(PostmortemIndexStatus next) {
    return switch (this) {
      case PENDING, CHUNKING -> next == INDEXING || next == FAILED || next == WAITING_CONFIGURATION;
      case INDEXING ->
          next == INDEXING || next == READY || next == FAILED || next == WAITING_CONFIGURATION;
      case READY, FAILED, WAITING_CONFIGURATION, REVOKED -> false;
    };
  }
}
