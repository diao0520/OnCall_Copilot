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
package io.oncall.alert.knowledge;

import static io.oncall.alert.knowledge.DocumentStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class DocumentStatusTest {
  private static final Map<DocumentStatus, Set<DocumentStatus>> ALLOWED_TARGETS =
      Map.of(
          UPLOADED, Set.of(PARSING, FAILED),
          PARSING, Set.of(PARSING, CHUNKING, FAILED),
          CHUNKING, Set.of(PARSING, CHUNKED, FAILED),
          CHUNKED, Set.of(),
          FAILED, Set.of(UPLOADED));

  @ParameterizedTest
  @EnumSource(DocumentStatus.class)
  void enforcesAllTransitionsFromStoredState(DocumentStatus source) {
    for (var target : DocumentStatus.values())
      assertThat(target.allowsFrom(source.name()))
          .as("%s -> %s", source, target)
          .isEqualTo(ALLOWED_TARGETS.get(source).contains(target));
  }

  @ParameterizedTest
  @EnumSource(DocumentStatus.class)
  void rejectsMissingOrUnknownState(DocumentStatus target) {
    assertThat(target.allowsFrom(null)).isFalse();
    assertThat(target.allowsFrom("UNKNOWN")).isFalse();
  }
}
