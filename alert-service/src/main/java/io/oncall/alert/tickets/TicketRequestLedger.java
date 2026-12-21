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
package io.oncall.alert.tickets;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class TicketRequestLedger {
  public record Entry(String hash, String resourceId) {}

  private final TicketPersistence persistence;

  public TicketRequestLedger(TicketPersistence persistence) {
    this.persistence = persistence;
  }

  public Entry find(String key) {
    return persistence.findRequest(key);
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void record(String key, String hash, String resourceId) {
    persistence.recordRequest(key, hash, resourceId);
  }
}
