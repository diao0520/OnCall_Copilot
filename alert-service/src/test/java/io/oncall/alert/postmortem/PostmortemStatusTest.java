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
