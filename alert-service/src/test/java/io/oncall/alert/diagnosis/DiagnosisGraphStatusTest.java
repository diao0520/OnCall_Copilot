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
