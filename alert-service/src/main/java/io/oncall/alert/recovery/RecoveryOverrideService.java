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
package io.oncall.alert.recovery;

import io.oncall.alert.policy.DependencyRules;
import static io.oncall.alert.recovery.RecoveryService.*;

import io.oncall.alert.platform.Digests;
import io.oncall.alert.incident.IncidentStatus.Transition;
import io.oncall.alert.recovery.RecoveryRepository.OverrideRow;
import io.oncall.alert.tickets.TicketOutbox;
import io.oncall.alert.tickets.WorkOrderRecoveryWrites;
import io.oncall.alert.tickets.WorkOrderStatus;
import io.oncall.common.BusinessException;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

@Service
public class RecoveryOverrideService {
  private final RecoveryService recovery;
  private final TicketOutbox ticketOutbox;
  private final WorkOrderRecoveryWrites orderWrites;

  public RecoveryOverrideService(
      RecoveryService recovery, TicketOutbox ticketOutbox, WorkOrderRecoveryWrites orderWrites) {
    this.recovery = recovery;
    this.ticketOutbox = ticketOutbox;
    this.orderWrites = orderWrites;
  }

  public record Request(
      @NotNull @PositiveOrZero Long expectedOrderVersion,
      @NotNull @PositiveOrZero Long expectedIncidentVersion,
      @NotBlank @Size(max = 1500) String reason,
      @NotBlank @Size(max = 1500) String risk,
      @NotBlank @Size(max = 1500) String incompleteChecks,
      @NotBlank @Size(max = 1500) String customerImpact,
      @NotNull Instant resolvedAt) {}

  public record Decision(
      @NotBlank @Pattern(regexp = "APPROVE|REJECT") String decision,
      @NotBlank @Size(max = 1500) String reason) {}

  public record View(
      String id,
      String requester,
      String reviewer,
      String status,
      String reason,
      String risk,
      String incompleteChecks,
      String reviewReason,
      Instant expiresAt,
      String customerImpact,
      Instant resolvedAt,
      boolean canDecide) {}

  public List<View> list(String orderId, Authentication supplied) {
    var auth = recovery.access.require(supplied, "READ");
    recovery.order(orderId, auth);
    return recovery.repository.overrides(orderId).stream().map(row -> view(row, auth)).toList();
  }

  public View request(String orderId, Request body, String key, Authentication supplied) {
    var auth = recovery.access.require(supplied, "EXECUTE");
    String requestKey = recovery.key("OVERRIDE_REQUEST:" + orderId, auth.getName(), key);
    String hash = Digests.sha256(recovery.json(body));
    return recovery.tx.execute(
        tx -> {
          recovery.lock();
          String incidentId = recovery.repository.lockOrderIncident(orderId);
          var order = recovery.order(orderId, auth);
          var incident = recovery.incident(incidentId, auth);
          String existing = recovery.prior(requestKey, hash);
          if (existing != null) return view(recovery.repository.override(orderId, existing), auth);
          if (order.version() != body.expectedOrderVersion()
              || incident.version() != body.expectedIncidentVersion())
            throw error("RECOVERY_OVERRIDE_CONTEXT_CHANGED");
          requireEligible(orderId, incidentId, order.status(), incident.status());
          Instant now = Instant.now();
          var performed = order.performedAt();
          if (performed == null
              || body.resolvedAt().isBefore(performed)
              || body.resolvedAt().isAfter(now)) throw error("RECOVERY_CLOSE_DETAILS_REQUIRED");
          if (recovery.repository.hasPendingOverride(orderId, now))
            throw error("RECOVERY_OVERRIDE_PENDING");
          String id = UUID.randomUUID().toString();
          recovery.repository.insertOverride(
              id,
              orderId,
              incidentId,
              body,
              recovery.firingCount(incidentId),
              checkHash(orderId),
              auth.getName(),
              now);
          recovery.incidents.timeline(
              incidentId, "RECOVERY_OVERRIDE_REQUESTED", "人工例外关闭申请 " + id, auth.getName());
          recovery.remember(requestKey, hash, id);
          return view(recovery.repository.override(orderId, id), auth);
        });
  }

  public View decide(
      String orderId, String id, Decision body, String key, Authentication supplied) {
    var auth = recovery.access.require(supplied, "APPROVE");
    String requestKey = recovery.key("OVERRIDE_DECIDE:" + id, auth.getName(), key);
    String hash = Digests.sha256(recovery.json(body));
    return recovery.tx.execute(
        tx -> {
          recovery.lock();
          recovery.dependencyRules.lock();
          String incidentId = recovery.repository.lockOrderIncident(orderId);
          var order = recovery.order(orderId, auth);
          var incident = recovery.incident(incidentId, auth);
          var row = recovery.repository.override(orderId, id);
          if (auth.getName().equals(row.requester()))
            throw new BusinessException(403, "RECOVERY_OVERRIDE_SELF_APPROVAL", "申请人不能审批自己的例外关闭");
          if (recovery.prior(requestKey, hash) != null) return view(row, auth);
          Instant now = Instant.now();
          if (!RecoveryOverrideStatus.PENDING.name().equals(row.status())
              || !row.expiresAt().isAfter(now)) throw error("RECOVERY_OVERRIDE_NOT_PENDING");
          boolean approved = "APPROVE".equals(body.decision());
          if (approved) {
            recovery.access.require(recovery.access.current(row.requester()), "EXECUTE");
            recovery.order(orderId, recovery.access.current(row.requester()));
            if (order.version() != row.orderVersion()
                || incident.version() != row.incidentVersion()
                || recovery.firingCount(incidentId) != row.firingCount()
                || !checkHash(orderId).equals(row.checkHash()))
              throw error("RECOVERY_OVERRIDE_CONTEXT_CHANGED");
            requireEligible(orderId, incidentId, order.status(), incident.status());
            orderWrites.applyManualClosure(
                orderId,
                row.resolvedAt(),
                row.customerImpact(),
                now,
                auth.getName(),
                body.reason());
            recovery.incidents.recordRecoveryOutcome(
                incident,
                Transition.RECOVERY_OVERRIDE,
                stamp(row.resolvedAt()),
                stamp(now),
                row.customerImpact());
            orderWrites.releaseActiveOrder(orderId);
            recovery.incidents.releaseActiveGroup(incidentId);
            ticketOutbox.recordUpdated(orderId, incidentId);
          }
          recovery.repository.decideOverride(
              id,
              auth.getName(),
              approved ? RecoveryOverrideStatus.APPROVED : RecoveryOverrideStatus.REJECTED,
              body.reason(),
              now);
          recovery.incidents.timeline(
              incidentId,
              approved ? "RECOVERY_OVERRIDE_APPROVED" : "RECOVERY_OVERRIDE_REJECTED",
              "人工例外关闭审批 " + id,
              auth.getName());
          recovery.remember(requestKey, hash, id);
          return view(recovery.repository.override(orderId, id), auth);
        });
  }

  private View view(OverrideRow row, Authentication auth) {
    Instant expires = row.expiresAt();
    String stored = row.status();
    String status =
        RecoveryOverrideStatus.PENDING.name().equals(stored) && !expires.isAfter(Instant.now())
            ? RecoveryOverrideStatus.EXPIRED.name()
            : stored;
    boolean canDecide =
        RecoveryOverrideStatus.PENDING.name().equals(status)
            && !auth.getName().equals(row.requester())
            && recovery.access.permits(auth, "APPROVE");
    return new View(
        row.id(),
        row.requester(),
        row.reviewer(),
        status,
        row.reason(),
        row.risk(),
        row.incompleteChecks(),
        row.reviewReason(),
        expires,
        row.customerImpact(),
        row.resolvedAt(),
        canDecide);
  }

  private String checkHash(String orderId) {
    var rows = recovery.mostRecentChecks(orderId);
    if (rows.isEmpty()) return Digests.sha256("");
    var check = rows.getFirst();
    return Digests.sha256(String.join(":", check.id(), check.status(), check.result()));
  }

  private void requireEligible(
      String orderId, String incidentId, String orderStatus, String incidentStatus) {
    if (!WorkOrderStatus.RecoveryTransition.MANUAL_OVERRIDE.allows(orderStatus)
        || !Transition.RECOVERY_OVERRIDE.allows(incidentStatus))
      throw error("RECOVERY_OVERRIDE_NOT_ELIGIBLE");
    if (recovery.workOrderQueries.hasOtherOpenOrders(incidentId, orderId))
      throw error("RECOVERY_ACTIVE_WORK_ORDERS");
    if (recovery.repository.hasActiveCheck(orderId)) throw error("RECOVERY_OVERRIDE_CHECK_RUNNING");
    if (recovery.repository.hasFiringSignal(incidentId)) throw error("RECOVERY_ACTIVE_ALERTS");
    if (recovery.repository.hasUnlinkedFiringEvent(incidentId))
      throw error("RECOVERY_PENDING_ALERTS");
  }
}
