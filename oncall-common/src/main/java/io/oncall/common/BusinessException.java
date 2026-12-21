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

public class BusinessException extends RuntimeException {
  private final int status;
  private final String code;
  private final Object details;

  public BusinessException(int status, String code, String message) {
    this(status, code, message, null);
  }

  public BusinessException(int status, String code, String message, Object details) {
    super(message);
    this.details = details;
    this.status = status;
    this.code = code;
  }

  public Object details() {
    return details;
  }

  public int status() {
    return status;
  }

  public String code() {
    return code;
  }
}
