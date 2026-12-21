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
package io.oncall.common;

import java.time.Instant;

public record ApiResponse<T>(
    String code, String message, T data, String requestId, Instant timestamp) {
  public static <T> ApiResponse<T> of(String code, String message, T data, String requestId) {
    return new ApiResponse<>(code, message, data, requestId, Instant.now());
  }
}
