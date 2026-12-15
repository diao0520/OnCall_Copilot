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
package io.oncall.alert.postmortem;

import static io.oncall.alert.postmortem.PostmortemStatus.*;
import static io.oncall.alert.postmortem.PostmortemStatus.Action.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class PostmortemStatusTest {
  @Test
  void enumeratesPermittedReviewTransitions() {
    var expected =
        Map.of(
            SUBMIT, Map.of(DRAFT, IN_REVIEW, CHANGES_REQUESTED, IN_REVIEW),
            APPROVE, Map.of(IN_REVIEW, APPROVED),
            REJECT, Map.of(IN_REVIEW, CHANGES_REQUESTED),
            PUBLISH, Map.of(APPROVED, PUBLISHED),
            WITHDRAW,
                Map.of(
                    DRAFT,
                    WITHDRAWN,
                    IN_REVIEW,
                    WITHDRAWN,
                    CHANGES_REQUESTED,
                    WITHDRAWN,
                    APPROVED,
                    WITHDRAWN,
                    PUBLISHED,
                    WITHDRAWN),
            REVISE, Map.of(APPROVED, DRAFT, PUBLISHED, DRAFT, WITHDRAWN, DRAFT),
            RETRY_INDEX, Map.of(PUBLISHED, PUBLISHED));
    for (var action : PostmortemStatus.Action.values())
      for (var status : PostmortemStatus.values())
        assertThat(action.next(status)).isEqualTo(expected.get(action).get(status));
    assertThat(PostmortemStatus.Action.parse("approve")).isNull();
  }

  @Test
  void backfillCanOnlyAdvanceReadyFromIndexing() {
    for (var status : PostmortemIndexStatus.values())
      assertThat(status.canAdvanceTo(PostmortemIndexStatus.READY))
          .isEqualTo(status == PostmortemIndexStatus.INDEXING);
    assertThat(PostmortemIndexStatus.REVOKED.canAdvanceTo(PostmortemIndexStatus.INDEXING))
        .isFalse();
    assertThat(PostmortemIndexStatus.FAILED.retryable()).isTrue();
    assertThat(PostmortemIndexStatus.WAITING_CONFIGURATION.retryable()).isTrue();
    assertThat(PostmortemIndexStatus.READY.retryable()).isFalse();
  }
}
