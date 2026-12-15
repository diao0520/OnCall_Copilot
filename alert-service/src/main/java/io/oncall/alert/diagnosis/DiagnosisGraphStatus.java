/*
 * Copyright 2026 mumu
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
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
