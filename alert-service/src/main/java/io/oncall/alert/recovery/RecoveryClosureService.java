/*
 * Copyright 2026 mumu
 *
 * Lic

ensed under the Apache License, Version 2.0 (the "License");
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
package io.oncall.alert.recovery;

import io.oncall.alert.policy.DependencyRules;
import io.oncall.alert.incident.IncidentView;
import io.oncall.alert.platform.Digests;
import static io.oncall.alert.recovery.RecoveryModels.*;
import static io.oncall.alert.recovery.RecoveryService.*;

import io.oncall.alert.*;
import io.oncall.alert.incident.IncidentStatus.Transition;
import io.oncall.alert.tickets.TicketOutbox;
import io.oncall.alert.tickets.WorkOrderRecoveryWrites;
import io.oncall.alert.tickets.WorkOrderStatus;
import java.time.*;
import java.util.*;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

@Service
public class RecoveryClosureService {
  private final RecoveryService service;
  private final TicketOutbox ticketOutbox;
  private final WorkOrderRecoveryWrites orderWrites;
  private final io.oncall.alert.tickets.TicketService tickets;

  public RecoveryClosureService(
      RecoveryService service,
      io.oncall.alert.tickets.TicketService tickets,
      TicketOutbox ticketOutbox,
      WorkOrderRecoveryWrites orderWrites) {
    this.service = service;
    this.tickets = tickets;
    this.ticketOutbox = ticketOutbox;
    this.orderWrites = orderWrites;
  }

  private RecoveryCheckRow valid(
      String checkId, String orderId, Authentication auth, boolean closing) {
    var row = service.checkRow(checkId);
    if (!orderId.equals(row.workOrderId())) throw error("RECOVERY_CHECK_MISMATCH");
    if (!"PASS".equals(row.result()) || !RecoveryCheckStatus.COMPLETED.name().equals(row.status()))
      throw error("VERIFICATION_REQUIRED");
    if (!service.current(row)
        || row.validUntil() == null
        || !row.validUntil().isAfter(Instant.now())) throw error("RECOVERY_CHECK_EXPIRED");
    var order = service.order(orderId, auth);
    long delta = order.version() - row.workOrderVersion();
    if ((!closing && delta != 0)
        || (closing && delta != 0 && delta != 1)
        || order.performedAt().isAfter(row.windowStart())) throw error("RECOVERY_CONTEXT_CHANGED");
    if (closing && delta != 0 && !checkId.equals(order.recoveryCheckId()))
      throw error("RECOVERY_CHECK_MISMATCH");
    noAlerts(row.incidentId(), row);
    return row;
  }

  private void noAlerts(String incident, RecoveryCheckRow check) {
    if (service.repository.hasFiringSignal(incident)) throw error("RECOVERY_ACTIVE_ALERTS");
    if (service.repository.hasUnpublishedFiringEvent(incident)
        || service.repository.hasUnlinkedFiringEventSince(incident, check))
      throw error("RECOVERY_PENDING_ALERTS");
  }

  private void form(Action body) {
    if (!Set.of("RESOLVE", "CLOSE").contains(Objects.toString(body.action(), "")))
      throw error("TRANSITION_NOT_ALLOWED");
    if (body.resolvedAt() == null
        || body.resolvedAt().isAfter(Instant.now())
        || body.customerImpact() == null
        || body.customerImpact().isBlank()
        || body.reason() == null
        || body.reason().isBlank()) throw error("RECOVERY_CLOSE_DETAILS_REQUIRED");
  }

  public Object orderAction(String id, Action body, String suppliedKey, Authentication supplied) {
    var auth = service.access.require(supplied, "EXECUTE");
    service.order(id, auth);
    String key = service.key("RECOVERY_ORDER:" + id, auth.getName(), suppliedKey),
        hash = Digests.sha256(service.json(body));
    service.tx.executeWithoutResult(
        t -> {
          service.lock();
          service.access.require(auth, "EXECUTE");
          var order = service.order(id, auth);
          var inc = service.incident(order.incidentId(), auth);
          service.repository.lockIncident(inc.incidentId());
          if (service.prior(key, hash) != null) return;
          if (order.version() != body.expectedVersion()) throw error("WORK_ORDER_VERSION_CONFLICT");
          form(body);
          boolean close = "CLOSE".equals(body.action());
          var transition = WorkOrderStatus.RecoveryTransition.verified(close);
          if (!transition.name().equals(body.action()) || !transition.allows(order.status()))
            throw error("TRANSITION_NOT_ALLOWED");
          var check = valid(body.checkId(), id, auth, close);

          if (!close
              && (body.resolvedAt().isBefore(order.performedAt())
                  || body.resolvedAt().isAfter(check.windowEnd())))
            throw error("RECOVERY_CLOSE_DETAILS_REQUIRED");
          orderWrites.applyVerification(
              id,
              body.checkId(),
              close,
              close ? order.resolvedAt() : body.resolvedAt(),
              close ? order.customerImpact() : body.customerImpact(),
              auth.getName(),
              body.reason());
          service.incidents.timeline(
              inc.incidentId(),
              "RECOVERY_" + body.action(),
              "工单 " + id + " 验证后 " + transition.to(),
              auth.getName());
          ticketOutbox.recordUpdated(id, inc.incidentId());
          service.remember(key, hash, id);
        });
    return tickets.getOrder(id, auth);
  }

  public IncidentView incidentAction(
      String id, Action body, String suppliedKey, Authentication supplied) {
    var auth = service.access.require(supplied, "EXECUTE");
    service.incident(id, auth);
    String key = service.key("RECOVERY_INCIDENT:" + id, auth.getName(), suppliedKey),
        hash = Digests.sha256(service.json(body));
    service.tx.executeWithoutResult(
        t -> {
          service.lock();
          service.dependencyRules.lock();
          service.access.require(auth, "EXECUTE");
          service.repository.lockIncident(id);
          var inc = service.incident(id, auth);
          if (service.prior(key, hash) != null) return;
          if (inc.version() != body.expectedVersion()) throw error("INCIDENT_VERSION_CONFLICT");
          form(body);
          boolean close = "CLOSE".equals(body.action());
          var action = close ? Transition.VERIFIED_CLOSE : Transition.VERIFIED_RESOLVE;
          if (!action.allows(inc.status())) throw error("TRANSITION_NOT_ALLOWED");
          noAlerts(id, service.checkRow(body.checkId()));
          var orders = service.workOrderQueries.recoveryOrdersForIncident(id);
          if (orders.isEmpty()) throw error("VERIFICATION_REQUIRED");
          for (var order : orders) {
            String status = order.status();
            if (close
                ? !status.equals(WorkOrderStatus.CLOSED.name())
                : !Set.of(WorkOrderStatus.RESOLVED.name(), WorkOrderStatus.CLOSED.name())
                    .contains(status)) throw error("RECOVERY_ACTIVE_WORK_ORDERS");
            var checks = service.mostRecentChecks(order.id());
            if (checks.isEmpty()) throw error("VERIFICATION_REQUIRED");
            var c = checks.getFirst();
            if (!service.current(c)
                || c.validUntil() == null
                || !c.validUntil().isAfter(Instant.now())
                || !"PASS".equals(c.result())
                || !RecoveryCheckStatus.COMPLETED.name().equals(c.status()))
              throw error("RECOVERY_CHECK_EXPIRED");
          }
          var selected = service.checkRow(body.checkId());
          if (!id.equals(selected.incidentId())
              || !service.current(selected)
              || !"PASS".equals(selected.result())) throw error("RECOVERY_CHECK_MISMATCH");
          if (!close
              && (body.resolvedAt().isBefore(inc.firstOccurredAt())
                  || body.resolvedAt().isAfter(selected.windowEnd())))
            throw error("RECOVERY_CLOSE_DETAILS_REQUIRED");
          var persisted = service.repository.persistedIncidentRecovery(id);
          service.incidents.recordRecoveryOutcome(
              inc,
              action,
              stamp(close ? persisted.resolvedAt() : body.resolvedAt()),
              close ? stamp(Instant.now()) : null,
              close ? persisted.customerImpact() : body.customerImpact());
          if (close) service.incidents.releaseActiveGroup(id);
          service.incidents.timeline(
              id,
              close ? "INCIDENT_CLOSED" : "INCIDENT_RESOLVED",
              "恢复验证后 " + action.target() + "；" + body.reason(),
              auth.getName());
          service.remember(key, hash, id);
        });
    return service.incident(id, auth);
  }
}
