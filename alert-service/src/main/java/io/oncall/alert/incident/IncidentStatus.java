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
package io.oncall.alert.incident;

import java.util.Set;

public enum IncidentStatus {
  OPEN,
  ACKNOWLEDGED,
  INVESTIGATING,
  MITIGATED,
  RESOLVED,
  CLOSED;

  public enum Transition {
    ACKNOWLEDGE(ACKNOWLEDGED, true, OPEN),
    START_INVESTIGATION(INVESTIGATING, true, ACKNOWLEDGED),
    RELEASE_ACKNOWLEDGEMENT(OPEN, true, ACKNOWLEDGED),
    MARK_MITIGATED(MITIGATED, true, INVESTIGATING),
    RETURN_TO_INVESTIGATION(INVESTIGATING, true, MITIGATED),
    REOPEN_ON_FIRING(INVESTIGATING, false, RESOLVED),
    VERIFIED_RESOLVE(RESOLVED, false, MITIGATED),
    VERIFIED_CLOSE(CLOSED, false, RESOLVED),
    RECOVERY_OVERRIDE(CLOSED, false, MITIGATED),
    FORCE_CLOSE(CLOSED, false, OPEN, ACKNOWLEDGED, INVESTIGATING, MITIGATED, RESOLVED);

    private final IncidentStatus target;
    private final boolean manual;
    private final Set<IncidentStatus> sources;

    Transition(IncidentStatus target, boolean manual, IncidentStatus... sources) {
      this.target = target;
      this.manual = manual;
      this.sources = Set.of(sources);
    }

    public IncidentStatus target() {
      return target;
    }

    public boolean manual() {
      return manual;
    }

    public boolean allows(String source) {
      return sources.stream().anyMatch(status -> status.name().equals(source));
    }
  }
}
