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

import static org.assertj.core.api.Assertions.assertThat;

import io.oncall.alert.diagnosis.DiagnosisGraphStatus.Checkpoint;
import io.oncall.alert.diagnosis.DiagnosisGraphStatus.StepState;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class DiagnosisGraphStatusTest {
  private static final Map<Checkpoint, Set<Checkpoint>> CHECKPOINT_TRANSITIONS =
      Map.of(
          Checkpoint.READY,
          Set.of(
              Checkpoint.READY,
              Checkpoint.RUNNING,
              Checkpoint.COMPLETED,
              Checkpoint.PARTIAL,
              Checkpoint.FAILED,
              Checkpoint.CANCELLED),
          Checkpoint.RUNNING,
          Set.of(
              Checkpoint.READY,
              Checkpoint.WAITING_APPROVAL,
              Checkpoint.PARTIAL,
              Checkpoint.FAILED,
              Checkpoint.CANCELLED),
          Checkpoint.WAITING_APPROVAL,
          Set.of(Checkpoint.COMPLETED, Checkpoint.PARTIAL, Checkpoint.CANCELLED));

  private static final Map<StepState, Set<StepState>> STEP_TRANSITIONS =
      Map.of(
          StepState.RUNNING,
          Set.of(
              StepState.WAITING_APPROVAL,
              StepState.COMPLETED,
              StepState.FAILED,
              StepState.INTERRUPTED,
              StepState.CANCELLED),
          StepState.WAITING_APPROVAL,
          Set.of(StepState.COMPLETED, StepState.CANCELLED));

  static Stream<Arguments> checkpointStates() {
    return Arrays.stream(Checkpoint.values())
        .flatMap(
            source ->
                Arrays.stream(Checkpoint.values()).map(target -> Arguments.of(source, target)));
  }

  static Stream<Arguments> stepStates() {
    return Arrays.stream(StepState.values())
        .flatMap(
            source ->
                Arrays.stream(StepState.values()).map(target -> Arguments.of(source, target)));
  }

  @ParameterizedTest
  @MethodSource("checkpointStates")
  void validatesCheckpointTransition(Checkpoint source, Checkpoint target) {
    assertThat(source.allows(target))
        .isEqualTo(CHECKPOINT_TRANSITIONS.getOrDefault(source, Set.of()).contains(target));
  }

  @ParameterizedTest
  @MethodSource("stepStates")
  void validatesStepTransition(StepState source, StepState target) {
    assertThat(source.allows(target))
        .isEqualTo(STEP_TRANSITIONS.getOrDefault(source, Set.of()).contains(target));
  }
}
