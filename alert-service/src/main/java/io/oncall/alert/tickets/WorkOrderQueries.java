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
