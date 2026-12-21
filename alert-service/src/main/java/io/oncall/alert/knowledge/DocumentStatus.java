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
package io.oncall.alert.knowledge;

/** Content preparation state stored in kb_document_version.status. */
public enum DocumentStatus {
  UPLOADED,
  PARSING,
  CHUNKING,
  CHUNKED,
  FAILED;

  public boolean matches(Object stored) {
    return name().equals(stored);
  }

  boolean allowsFrom(String stored) {
    return switch (this) {
      case UPLOADED -> FAILED.matches(stored);
        // 租约过期后可从解析或切片阶段重新开始，已完成版本保持不变。
      case PARSING ->
          UPLOADED.matches(stored) || PARSING.matches(stored) || CHUNKING.matches(stored);
      case CHUNKING -> PARSING.matches(stored);
      case CHUNKED -> CHUNKING.matches(stored);
      case FAILED ->
          UPLOADED.matches(stored) || PARSING.matches(stored) || CHUNKING.matches(stored);
    };
  }
}
