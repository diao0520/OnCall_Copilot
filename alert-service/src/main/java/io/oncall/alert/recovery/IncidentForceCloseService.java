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
import io.oncall.alert.incident.IncidentView;
import static io.oncall.alert.recovery.RecoveryService.error;
import static io.oncall.alert.recovery.RecoveryService.stamp;

import io.oncall.alert.platform.Digests;
import io.oncall.alert.incident.IncidentStatus;
import io.oncall.alert.incident.IncidentStatus.Transition;
import io.oncall.alert.tickets.WorkOrderStatus;
import io.oncall.common.BusinessException;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

@Service
public class IncidentForceCloseService {
  private static final long APPROVAL_TTL_SECONDS = 1800;
  private final RecoveryService recovery;

  public IncidentForceCloseService(RecoveryService recovery) {
    this.recovery = recovery;
  }

  public record Request(
      @NotNull @PositiveOrZero Long expectedIncidentVersion,
      @NotBlank @Size(max = 1500) String reason,
      @NotBlank @Size(max = 1500) String risk,
      @NotBlank @Size(max = 1500) String customerImpact) {}

  public enum DecisionAction {
    APPROVE,
    REJECT
  }

  public record Decision(
      @NotNull DecisionAction decision, @NotBlank @Size(max = 1500) String reason) {}

  public record Approval(
      String id,
      long incidentVersion,
      RecoveryOverrideStatus status,
      String requester,
      String reviewer,
      String reason,
      String risk,
      String customerImpact,
      String reviewReason,
      Instant createdAt,
      Instant expiresAt,
      Instant decidedAt) {}

  public List<Approval> list(String incidentId, Authentication supplied) {
    var auth = recovery.access.require(supplied, "READ");
    recovery.incident(incidentId, auth);
    return recovery.repository.forceCloseRequests(incidentId).stream().map(this::current).toList();
  }

  public Approval request(
      String incidentId, Request body, String suppliedKey, Authentication supplied) {
    var auth = recovery.access.require(supplied, "EXECUTE");
    recovery.incident(incidentId, auth);
    String key =
        recovery.key("INCIDENT_FORCE_CLOSE_REQUEST:" + incidentId, auth.getName(), suppliedKey);
    String hash = Digests.sha256(recovery.json(body));
    return recovery.tx.execute(
        tx -> {
          IncidentView incident = lock(incidentId, auth);
          var requester = recovery.access.require(auth, "EXECUTE");
          recovery.access.scope(incident, requester);
          String prior = recovery.prior(key, hash);
          if (prior != null)
            return current(recovery.repository.forceCloseRequest(incidentId, prior));

          if (incident.version() != body.expectedIncidentVersion())
            throw error("INCIDENT_VERSION_CONFLICT");
          requireEligible(incident);
          Instant now = Instant.now();
          if (recovery.repository.hasPendingForceClose(incidentId, now))
            throw error("INCIDENT_FORCE_CLOSE_PENDING");
          String id = UUID.randomUUID().toString();
          recovery.repository.insertForceCloseRequest(
              id, incident, body, auth.getName(), now, now.plusSeconds(APPROVAL_TTL_SECONDS));
          recovery.incidents.timeline(
              incidentId, "INCIDENT_FORCE_CLOSE_REQUESTED", "申请强制关闭 " + id, auth.getName());
          recovery.remember(key, hash, id);
          return current(recovery.repository.forceCloseRequest(incidentId, id));
        });
  }

  public Approval decide(
      String incidentId, String id, Decision body, String suppliedKey, Authentication supplied) {
    var auth = recovery.access.require(supplied, "APPROVE");
    recovery.incident(incidentId, auth);
    String key = recovery.key("INCIDENT_FORCE_CLOSE_DECIDE:" + id, auth.getName(), suppliedKey);
    String hash = Digests.sha256(recovery.json(body));
    return recovery.tx.execute(
        tx -> {
          IncidentView incident = lock(incidentId, auth);
          var reviewer = recovery.access.require(auth, "APPROVE");
          recovery.access.scope(incident, reviewer);
          var request = recovery.repository.forceCloseRequest(incidentId, id);
          if (request.requester().equals(auth.getName()))
            throw new BusinessException(403, "INCIDENT_FORCE_CLOSE_SELF_APPROVAL", "强制关闭须由独立人员审批");
          if (recovery.prior(key, hash) != null) return current(request);
          if (current(request).status() != RecoveryOverrideStatus.PENDING)
            throw error("INCIDENT_FORCE_CLOSE_NOT_PENDING");

          Instant now = Instant.now();
          boolean approved = body.decision() == DecisionAction.APPROVE;
          var target = approved ? RecoveryOverrideStatus.APPROVED : RecoveryOverrideStatus.REJECTED;
          if (approved) {
            var requester =
                recovery.access.require(recovery.access.current(request.requester()), "EXECUTE");
            recovery.access.scope(incident, requester);
            if (incident.version() != request.incidentVersion())
              throw error("INCIDENT_VERSION_CONFLICT");
            requireEligible(incident);
            var persisted = recovery.repository.persistedIncidentRecovery(incidentId);
            // 已恢复事件保留原恢复时间。未验证恢复的事件以例外关闭审计记录标识。
            Instant resolvedAt = persisted.resolvedAt();
            if (now.isBefore(incident.firstOccurredAt())
                || (resolvedAt != null && now.isBefore(resolvedAt)))
              throw error("RECOVERY_CLOSE_DETAILS_REQUIRED");
            recovery.incidents.recordRecoveryOutcome(
                incident,
                Transition.FORCE_CLOSE,
                resolvedAt == null ? null : stamp(resolvedAt),
                stamp(now),
                request.customerImpact());
            recovery.incidents.releaseActiveGroup(incidentId);
          }
          if (!recovery.repository.decideForceClose(
              incidentId, id, target, auth.getName(), body.reason(), now))
            throw error("INCIDENT_FORCE_CLOSE_NOT_PENDING");
          recovery.incidents.timeline(
              incidentId,
              approved ? "INCIDENT_FORCE_CLOSED" : "INCIDENT_FORCE_CLOSE_REJECTED",
              approved
                  ? incident.status()
                      + " → "
                      + IncidentStatus.CLOSED
                      + "，审批 "
                      + id
                      + "，"
                      + body.reason().trim()
                  : "已驳回强制关闭 " + id + "，" + body.reason().trim(),
              auth.getName());
          recovery.remember(key, hash, id);
          return current(recovery.repository.forceCloseRequest(incidentId, id));
        });
  }

  private IncidentView lock(String id, Authentication auth) {
    recovery.lock();
    recovery.dependencyRules.lock();
    recovery.repository.lockIncident(id);
    return recovery.incident(id, auth);
  }

  private void requireEligible(IncidentView incident) {
    String id = incident.incidentId();
    if (!Transition.FORCE_CLOSE.allows(incident.status())) throw error("TRANSITION_NOT_ALLOWED");
    if (recovery.workOrderQueries.recoveryOrdersForIncident(id).stream()
        .anyMatch(order -> !WorkOrderStatus.CLOSED.name().equals(order.status())))
      throw error("RECOVERY_ACTIVE_WORK_ORDERS");
    if (recovery.repository.hasFiringSignal(id)) throw error("RECOVERY_ACTIVE_ALERTS");
    if (recovery.repository.hasUnpublishedFiringEvent(id)
        || recovery.repository.hasUnlinkedFiringEvent(id)) throw error("RECOVERY_PENDING_ALERTS");
  }

  private Approval current(Approval request) {
    if (request.status() == RecoveryOverrideStatus.PENDING
        && !request.expiresAt().isAfter(Instant.now()))
      return new Approval(
          request.id(),
          request.incidentVersion(),
          RecoveryOverrideStatus.EXPIRED,
          request.requester(),
          request.reviewer(),
          request.reason(),
          request.risk(),
          request.customerImpact(),
          request.reviewReason(),
          request.createdAt(),
          request.expiresAt(),
          request.decidedAt());
    return request;
  }
}
