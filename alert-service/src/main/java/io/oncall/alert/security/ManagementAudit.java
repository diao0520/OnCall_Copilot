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
package io.oncall.alert.security;

import java.time.Instant;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class ManagementAudit {
  private final SecurityPersistence db;

  public ManagementAudit(SecurityPersistence db) {
    this.db = db;
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void record(
      String type, String resource, long version, String actor, String snapshot, Instant at) {
    db.managementAudit(type, resource, version, actor, snapshot, at);
  }
}
