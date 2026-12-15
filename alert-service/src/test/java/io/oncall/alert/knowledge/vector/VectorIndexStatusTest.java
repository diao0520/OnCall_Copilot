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
package io.oncall.alert.knowledge.vector;

import static io.oncall.alert.knowledge.vector.VectorIndexStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class VectorIndexStatusTest {
  private static final Map<VectorIndexStatus, Set<VectorIndexStatus>> ALLOWED_TARGETS =
      Map.of(
          PENDING, Set.of(EMBEDDING, FAILED, DELETING),
          EMBEDDING, Set.of(EMBEDDING, INDEXING, FAILED, DELETING),
          INDEXING, Set.of(EMBEDDING, INDEXING, READY, FAILED, DELETING),
          READY, Set.of(DELETING),
          FAILED, Set.of(PENDING, DELETING),
          DELETING, Set.of(DELETED),
          DELETED, Set.of());

  @ParameterizedTest
  @EnumSource(VectorIndexStatus.class)
  void enforcesAllNormalTransitionsAndReusesOnlyLiveIndexes(VectorIndexStatus source) {
    for (var target : VectorIndexStatus.values())
      assertThat(target.allowsFrom(source.name()))
          .as("%s -> %s", source, target)
          .isEqualTo(ALLOWED_TARGETS.get(source).contains(target));
    assertThat(VectorIndexStatus.reusable(source.name()))
        .isEqualTo(Set.of(PENDING, EMBEDDING, INDEXING, READY).contains(source));
  }

  @ParameterizedTest
  @EnumSource(VectorIndexStatus.class)
  void rejectsMissingOrUnknownState(VectorIndexStatus target) {
    assertThat(target.allowsFrom(null)).isFalse();
    assertThat(target.allowsFrom("UNKNOWN")).isFalse();
  }
}
