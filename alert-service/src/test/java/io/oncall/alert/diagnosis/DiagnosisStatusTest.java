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

import static io.oncall.alert.diagnosis.DiagnosisStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class DiagnosisStatusTest {
  private static final Map<DiagnosisStatus, Set<DiagnosisStatus>> EXPECTED =
      Map.of(
          QUEUED, Set.of(RETRIEVING, FAILED, CANCELLED),
          RETRIEVING, Set.of(QUEUED, GENERATING, PARTIAL, FAILED, CANCELLED),
          GENERATING, Set.of(QUEUED, WAITING_APPROVAL, COMPLETED, PARTIAL, FAILED, CANCELLED),
          WAITING_APPROVAL, Set.of(RUNNING, PARTIAL, CANCELLED),
          RUNNING, Set.of(COMPLETED, PARTIAL));

  static Stream<Arguments> transitions() {
    return Arrays.stream(values())
        .flatMap(from -> Arrays.stream(values()).map(to -> Arguments.of(from, to)));
  }

  @ParameterizedTest
  @MethodSource("transitions")
  void onlyExplicitTransitionsAreAllowed(DiagnosisStatus from, DiagnosisStatus to) {
    assertThat(from.canTransitionTo(to))
        .isEqualTo(EXPECTED.getOrDefault(from, Set.of()).contains(to));
  }
}
