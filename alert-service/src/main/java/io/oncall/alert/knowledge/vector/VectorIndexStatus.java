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
package io.oncall.alert.knowledge.vector;

import java.util.List;

/** Per-profile vector task state. DELETING remains until store cleanup succeeds. */
public enum VectorIndexStatus {
  PENDING,
  EMBEDDING,
  INDEXING,
  READY,
  FAILED,
  DELETING,
  DELETED;

  public static List<String> deletionSourceValues() {
    return List.of(PENDING.name(), EMBEDDING.name(), INDEXING.name(), READY.name(), FAILED.name());
  }

  public boolean matches(Object stored) {
    return name().equals(stored);
  }

  static boolean reusable(Object stored) {
    return PENDING.matches(stored)
        || EMBEDDING.matches(stored)
        || INDEXING.matches(stored)
        || READY.matches(stored);
  }

  public boolean allowsFrom(String stored) {
    return switch (this) {
      case PENDING -> FAILED.matches(stored);
      case EMBEDDING ->
          PENDING.matches(stored) || EMBEDDING.matches(stored) || INDEXING.matches(stored);
      case INDEXING -> EMBEDDING.matches(stored) || INDEXING.matches(stored);
      case READY -> INDEXING.matches(stored);
      case FAILED ->
          PENDING.matches(stored) || EMBEDDING.matches(stored) || INDEXING.matches(stored);
      case DELETING -> stored != null && deletionSourceValues().contains(stored);
      case DELETED -> DELETING.matches(stored);
    };
  }
}
