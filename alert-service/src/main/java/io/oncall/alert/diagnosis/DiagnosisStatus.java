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
package io.oncall.alert.diagnosis;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.Set;
import java.util.stream.Collectors;

public enum DiagnosisStatus {
  QUEUED(false),
  RETRIEVING(false),
  GENERATING(false),
  RUNNING(false),
  WAITING_APPROVAL(false),
  COMPLETED(true),
  FAILED(true),
  PARTIAL(true),
  CANCELLED(true);

  private final boolean terminal;

  DiagnosisStatus(boolean terminal) {
    this.terminal = terminal;
  }

  boolean isTerminal() {
    return terminal;
  }

  public boolean canTransitionTo(DiagnosisStatus target) {
    return switch (this) {
      case QUEUED -> target == RETRIEVING || target == FAILED || target == CANCELLED;
      case RETRIEVING ->
          target == QUEUED
              || target == GENERATING
              || target == PARTIAL
              || target == FAILED
              || target == CANCELLED;
      case GENERATING ->
          target == QUEUED
              || target == WAITING_APPROVAL
              || target == COMPLETED
              || target == PARTIAL
              || target == FAILED
              || target == CANCELLED;
      case WAITING_APPROVAL -> target == RUNNING || target == PARTIAL || target == CANCELLED;
      case RUNNING -> target == COMPLETED || target == PARTIAL;
      case COMPLETED, FAILED, PARTIAL, CANCELLED -> false;
    };
  }

  static Set<String> sourcesFor(DiagnosisStatus target, DiagnosisStatus... candidates) {
    var sources = EnumSet.noneOf(DiagnosisStatus.class);
    for (DiagnosisStatus candidate : candidates) {
      if (candidate.canTransitionTo(target)) sources.add(candidate);
    }
    if (sources.isEmpty())
      throw new IllegalArgumentException("Unsupported diagnosis transition: " + target);
    return sources.stream().map(Enum::name).collect(Collectors.toUnmodifiableSet());
  }

  static Set<String> activeValues() {
    return valuesOf(false);
  }

  static Set<String> terminalValues() {
    return valuesOf(true);
  }

  private static Set<String> valuesOf(boolean terminal) {
    return Arrays.stream(values())
        .filter(value -> value.terminal == terminal)
        .map(Enum::name)
        .collect(Collectors.toUnmodifiableSet());
  }
}
