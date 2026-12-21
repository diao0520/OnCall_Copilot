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
package io.oncall.alert.policy;

/** Incident-owned writes executed within the relation policy's transaction. */
public interface AutomaticRelationIncidentWrites {
  void insertAutomaticRelation(String id, String left, String right);

  void timeline(String id, String type, String summary, String actor, String relationId);
}
