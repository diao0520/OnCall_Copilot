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

/** 持久化的流程及步骤状态。名称与现有检查点及 API 字符串契约一致。 */
public final class DiagnosisGraphStatus {
  private DiagnosisGraphStatus() {}

  public enum Checkpoint {
    READY,
    RUNNING,
    WAITING_APPROVAL,
    COMPLETED,
    FAILED,
    PARTIAL,
    CANCELLED;

    boolean allows(Checkpoint target) {
      return switch (this) {
        case READY ->
            target == READY
                || target == RUNNING
                || target == COMPLETED
                || target == FAILED
                || target == PARTIAL
                || target == CANCELLED;
        case RUNNING ->
            target == READY
                || target == WAITING_APPROVAL
                || target == FAILED
                || target == PARTIAL
                || target == CANCELLED;
        case WAITING_APPROVAL -> target == COMPLETED || target == PARTIAL || target == CANCELLED;
        case COMPLETED, FAILED, PARTIAL, CANCELLED -> false;
      };
    }

    static Checkpoint finished(DiagnosisStatus status) {
      return switch (status) {
        case COMPLETED -> COMPLETED;
        case FAILED -> FAILED;
        case PARTIAL -> PARTIAL;
        case CANCELLED -> CANCELLED;
        default -> throw new IllegalArgumentException("Invalid graph terminal state " + status);
      };
    }
  }

  public enum StepState {
    RUNNING,
    WAITING_APPROVAL,
    COMPLETED,
    FAILED,
    INTERRUPTED,
    CANCELLED;

    boolean isTerminal() {
      return this != RUNNING && this != WAITING_APPROVAL;
    }

    boolean allows(StepState target) {
      return switch (this) {
        case RUNNING ->
            target == WAITING_APPROVAL
                || target == COMPLETED
                || target == FAILED
                || target == INTERRUPTED
                || target == CANCELLED;
        case WAITING_APPROVAL -> target == COMPLETED || target == CANCELLED;
        case COMPLETED, FAILED, INTERRUPTED, CANCELLED -> false;
      };
    }
  }
}
