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
package io.oncall.alert.messaging;

import static io.oncall.alert.messaging.OutboxStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

class OutboxStatusTest {
  private static final Map<OutboxStatus, Set<OutboxStatus>> EXPECTED =
      Map.of(
          NEW, Set.of(PUBLISHING),
          PENDING, Set.of(PUBLISHING),
          PUBLISHING, Set.of(PUBLISHING, PENDING, PUBLISHED, DLQ),
          PUBLISHED, Set.of(),
          DLQ, Set.of(PENDING));

  static Stream<Arguments> transitions() {
    return Arrays.stream(values())
        .flatMap(source -> Arrays.stream(values()).map(target -> Arguments.of(source, target)));
  }

  @ParameterizedTest
  @MethodSource("transitions")
  void validatesAllPersistedStatePairs(OutboxStatus source, OutboxStatus target) {
    assertThat(source.canTransitionTo(target)).isEqualTo(EXPECTED.get(source).contains(target));
  }

  @ParameterizedTest
  @CsvSource({"1,3,PENDING", "2,3,PENDING", "3,3,DLQ", "4,3,DLQ"})
  void failureLimitDeterminesWhetherToRetryOrDeadLetter(
      int failures, int maxAttempts, OutboxStatus expected) {
    assertThat(afterFailure(failures, maxAttempts)).isEqualTo(expected);
    assertThat(PUBLISHING.canTransitionTo(expected)).isTrue();
  }
}
