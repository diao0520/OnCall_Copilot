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

import java.util.Map;

public enum PostmortemStatus {
  DRAFT,
  IN_REVIEW,
  CHANGES_REQUESTED,
  APPROVED,
  PUBLISHED,
  WITHDRAWN;

  boolean editable() {
    return this == DRAFT || this == CHANGES_REQUESTED;
  }

  enum Action {
    SUBMIT(false, true, Map.of(DRAFT, IN_REVIEW, CHANGES_REQUESTED, IN_REVIEW)),
    APPROVE(true, true, Map.of(IN_REVIEW, APPROVED)),
    REJECT(true, false, Map.of(IN_REVIEW, CHANGES_REQUESTED)),
    PUBLISH(true, true, Map.of(APPROVED, PUBLISHED)),
    WITHDRAW(
        true,
        false,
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
            WITHDRAWN)),
    REVISE(false, false, Map.of(PUBLISHED, DRAFT, APPROVED, DRAFT, WITHDRAWN, DRAFT)),
    RETRY_INDEX(true, false, Map.of(PUBLISHED, PUBLISHED));

    final boolean elevated;
    final boolean requiresResolvedIncident;
    private final Map<PostmortemStatus, PostmortemStatus> transitions;

    Action(
        boolean elevated,
        boolean requiresResolvedIncident,
        Map<PostmortemStatus, PostmortemStatus> transitions) {
      this.elevated = elevated;
      this.requiresResolvedIncident = requiresResolvedIncident;
      this.transitions = transitions;
    }

    static Action parse(String value) {
      for (Action valueOfAction : values()) {
        if (valueOfAction.name().equals(value)) return valueOfAction;
      }
      return null;
    }

    PostmortemStatus next(PostmortemStatus current) {
      return transitions.get(current);
    }
  }
}
