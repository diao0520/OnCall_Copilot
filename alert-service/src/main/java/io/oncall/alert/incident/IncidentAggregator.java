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

import io.oncall.alert.policy.AutomaticRelations;
import io.oncall.alert.policy.DependencyRules;
import io.oncall.alert.policy.NotificationPolicy;
import io.oncall.alert.incident.IncidentStatus;
import io.oncall.alert.platform.AlertEventStatus;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
public class IncidentAggregator {
  private final IncidentRepository repository;
  private final io.oncall.alert.notification.NotificationTasks notifications;
  private final OwnerRouting routing;
  private final io.oncall.alert.policy.DependencyRules dependencyRules;
  private final io.oncall.alert.policy.AutomaticRelations automaticRelations;
  private final io.oncall.alert.policy.NotificationPolicy notificationPolicy;

  public IncidentAggregator(
      IncidentRepository repository,
      io.oncall.alert.notification.NotificationTasks notifications,
      OwnerRouting routing,
      io.oncall.alert.policy.DependencyRules dependencyRules,
      io.oncall.alert.policy.AutomaticRelations automaticRelations,
      io.oncall.alert.policy.NotificationPolicy notificationPolicy) {
    this.repository = repository;
    this.notifications = notifications;
    this.routing = routing;
    this.dependencyRules = dependencyRules;
    this.automaticRelations = automaticRelations;
    this.notificationPolicy = notificationPolicy;
  }

  public void consume(String eventId) {
    dependencyRules.lock();
    consumeWithPolicyLock(eventId);
  }

  public void consumeWithPolicyLock(String eventId) {
    if (repository.hasAlertRelation(eventId)) return;
    var e = repository.alertForAggregation(eventId);
    var previous = repository.signal(e.signal());
    if (previous != null) {
      int comparison = e.occurredAt().compareTo(previous.occurredAt());
      if (comparison < 0
          || (comparison == 0 && AlertEventStatus.RESOLVED.name().equals(previous.status())))
        return;
    }
    String incidentId = previous == null ? null : previous.incidentId();
    if (AlertEventStatus.FIRING.name().equals(e.status())) {
      incidentId = findOrCreateIncident(e);
      if (incidentId == null) return;
    }
    if (incidentId != null) {
      if (IncidentStatus.CLOSED.name().equals(repository.lockStatus(incidentId))) return;
    }
    repository.recordAlertSignal(
        e.signal(), e.status(), e.occurredAt(), incidentId, previous == null);
    if (incidentId != null) {
      relate(incidentId, e);
      long policyStarted = System.nanoTime();
      if (AlertEventStatus.FIRING.name().equals(e.status()))
        automaticRelations.correlate(eventId, e.environment(), e.cluster());
      io.oncall.alert.platform.CapacityStages.elapsed("fr008_relation", policyStarted);
      policyStarted = System.nanoTime();
      notificationPolicy.onAlert(incidentId);
      io.oncall.alert.platform.CapacityStages.elapsed("fr008_notify", policyStarted);
    }
  }

  private String findOrCreateIncident(IncidentRepository.AggregationEvent event) {
    String currentId = repository.activeIncidentId(event.group());
    if (currentId != null) {
      if (!IncidentStatus.CLOSED.name().equals(repository.lockStatus(currentId))) return currentId;
      repository.releaseGroup(event.group(), currentId);
    }
    var prior = repository.lastClosed(event.group());
    if (prior != null && prior.closedAt() != null && !event.occurredAt().isAfter(prior.closedAt()))
      return null;
    String id = UUID.randomUUID().toString();
    repository.insertFromAlert(id, event);
    if (prior != null) {
      repository.setRecurrence(id, prior.id());
      repository.timeline(id, "INCIDENT_RECURRENCE", "同类故障复发，关联已关闭事件 " + prior.id(), "system");
    }
    repository.reserveGroup(event.group(), id);
    repository.timeline(id, "INCIDENT_CREATED", "收到告警，创建待认领事件", "system");
    routing.routeNew(id, event.service(), event.environment());
    notifications.enqueue(id);
    return id;
  }

  private void relate(String id, IncidentRepository.AggregationEvent event) {
    var current = repository.lockAggregationState(id);
    if (IncidentStatus.CLOSED.name().equals(current.status())) return;
    if (AlertEventStatus.FIRING.name().equals(event.status())
        && IncidentStatus.RESOLVED.name().equals(current.status())) {
      repository.reopenForInvestigation(id);
      repository.timeline(
          id, "INCIDENT_REOPENED_FOR_INVESTIGATION", "观察期收到新的FIRING，重新调查并要求新的恢复验证", "system");
    }
    repository.addAlertRelation(id, event.id());
    var occurred = event.occurredAt();
    var first = occurred.isBefore(current.firstOccurredAt()) ? occurred : current.firstOccurredAt();
    var last = occurred.isAfter(current.lastObservedAt()) ? occurred : current.lastObservedAt();
    String severity =
        rank(event.severity()) < rank(current.severity()) ? event.severity() : current.severity();
    if (!severity.equals(current.severity())) repository.markAlertSeveritySource(id);
    repository.observeAlert(id, current.count(), severity, first, last);
    boolean resolved = AlertEventStatus.RESOLVED.name().equals(event.status());
    repository.timeline(
        id,
        resolved ? "ALERT_RESOLVED" : "ALERT_GROUPED",
        resolved ? "收到源恢复信号，仍需独立恢复验证" : "按 environment/cluster/namespace/service/alertName 聚合告警",
        "system");
  }

  private int rank(String severity) {
    return switch (severity) {
      case "SEV1" -> 1;
      case "SEV2" -> 2;
      case "SEV3" -> 3;
      case "SEV4" -> 4;
      default -> 5;
    };
  }
}
