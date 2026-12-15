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
