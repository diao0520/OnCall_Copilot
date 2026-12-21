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

import io.oncall.alert.security.ScopeAccess;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

@Service
public class WorkOrderQueries {
  private final TicketPersistence persistence;
  private final TicketAccess access;
  private final ScopeAccess scope;

  public WorkOrderQueries(TicketPersistence persistence, TicketAccess access, ScopeAccess scope) {
    this.persistence = persistence;
    this.access = access;
    this.scope = scope;
  }

  public record RecoveryView(
      String id,
      String incidentId,
      String status,
      long version,
      Instant performedAt,
      Instant resolvedAt,
      String customerImpact,
      String recoveryCheckId) {}

  public List<RecoveryView> recoveryOrder(String id) {
    return persistence.recoveryOrder(id);
  }

  public List<RecoveryView> recoveryOrdersForIncident(String incidentId) {
    return persistence.recoveryOrdersForIncident(incidentId);
  }

  public boolean hasOtherOpenOrders(String incidentId, String orderId) {
    return persistence.hasOtherOpenOrders(incidentId, orderId);
  }

  public record Summary(
      String workOrderId,
      String incidentId,
      String orderNo,
      String title,
      String severity,
      String service,
      String environment,
      String assigneeId,
      String status,
      Instant createdAt) {}

  public record Page(List<Summary> items, long total, int page, int size) {}

  Page queue(
      int page,
      int size,
      String status,
      boolean mine,
      String service,
      String environment,
      Authentication supplied) {
    Authentication auth = access.require(supplied, "READ");
    Set<String> services = scope.services(auth);
    Set<String> environments = scope.environments(auth);
    if (status != null && !status.isBlank()) {
      try {
        WorkOrderStatus.valueOf(status);
      } catch (IllegalArgumentException invalid) {
        throw TicketAccess.error(400, "INVALID_WORK_ORDER_STATUS");
      }
    }
    if (services.isEmpty() || environments.isEmpty()) return new Page(List.of(), 0, page, size);

    return persistence.workOrderQueue(
        services,
        environments,
        mine ? auth.getName() : null,
        status,
        service,
        environment,
        page,
        size);
  }
}
