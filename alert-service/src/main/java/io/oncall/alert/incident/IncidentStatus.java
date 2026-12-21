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
