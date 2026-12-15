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
