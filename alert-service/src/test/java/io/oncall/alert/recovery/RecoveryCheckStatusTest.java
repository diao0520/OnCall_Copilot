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
package io.oncall.alert.recovery;

import static io.oncall.alert.recovery.RecoveryCheckStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class RecoveryCheckStatusTest {
  static Stream<Arguments> transitions() {
    return Arrays.stream(values())
        .flatMap(from -> Arrays.stream(values()).map(to -> Arguments.of(from, to)));
  }

  @ParameterizedTest
  @MethodSource("transitions")
  void onlyExplicitTransitionsAreAllowed(RecoveryCheckStatus from, RecoveryCheckStatus to) {
    assertThat(from.canTransitionTo(to))
        .isEqualTo(
            from == QUEUED && to == RUNNING
                || from == RUNNING && (to == COMPLETED || to == FAILED));
    assertThat(from.canTransitionTo(null)).isFalse();
  }
}
