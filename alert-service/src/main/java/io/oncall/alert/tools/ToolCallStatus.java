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
package io.oncall.alert.tools;

public enum ToolCallStatus {
  RUNNING,
  SUCCESS,
  PARTIAL,
  TIMEOUT,
  FAILED,
  DENIED,
  NOT_CONFIGURED,
  CANCELLED;

  public boolean canTransitionTo(ToolCallStatus target) {
    return this == RUNNING && target != null && target != RUNNING;
  }

  void requireTransitionTo(ToolCallStatus target) {
    if (!canTransitionTo(target))
      throw new IllegalArgumentException("Illegal tool call transition");
  }

  static ToolCallStatus parse(String value) {
    if (value == null) return null;
    try {
      return valueOf(value);
    } catch (IllegalArgumentException unknown) {
      return null;
    }
  }
}
