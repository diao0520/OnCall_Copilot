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
package io.oncall.alert.policy;

import java.time.Instant;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
public class NotificationPolicy {
  public static final int BATCH_SIZE = 32;

  public static final class Sample {
    public long connection, lockEpoch, waitNanos, locked, claimNanos;
    public String branch;
    public int rows, checks, transitions;
  }

  private record Reason(String code, String ref) {}

  private final AlertRuleWrites storage;
  private final NotificationPolicyTasks tasks;
  private final DependencyRules rules;
  private final AutomaticRelations automatic;
  private final List<NotificationHoldSource> additionalHolds;

  public NotificationPolicy(
      AlertRuleWrites storage,
      DependencyRules rules,
      AutomaticRelations automatic,
      List<NotificationHoldSource> additionalHolds,
      NotificationPolicyTasks tasks) {
    this.storage = storage;
    this.tasks = tasks;
    this.rules = rules;
    this.automatic = automatic;
    this.additionalHolds = List.copyOf(additionalHolds);
  }

  public void lock() {
    rules.lock();
  }

  public String reconcileSuppressed(Instant now, String cursor, Sample sample) {
    var rows = storage.lockSuppressed(cursor, BATCH_SIZE);
    if (sample != null) sample.rows += rows.size();
    for (var row : rows) reconcileTask(now, sample, row);
    return rows.size() < BATCH_SIZE ? "" : rows.getLast().id();
  }

  public void onAlert(String incidentId) {
    for (var row : storage.lockAffectedTasks(incidentId))
      reconcileTask(row.now(), null, row.state());
  }

  public record TaskState(String id, String incidentId, String kind, String status, String error) {}

  public boolean reconcileTask(Instant now, Sample sample, TaskState task) {
    if (sample != null) sample.checks++;
    String id = task.id();
    String incident = task.incidentId();
    String kind = task.kind();
    String stored = task.status();
    NotificationStatus previous;
    if (NotificationStatus.PENDING.matches(stored)) previous = NotificationStatus.PENDING;
    else if (NotificationStatus.SUPPRESSED.matches(stored))
      previous = NotificationStatus.SUPPRESSED;
    else return false;
    var reason = reason(incident, kind, now);
    if (reason != null) {
      if (previous != NotificationStatus.SUPPRESSED || !reason.code().equals(task.error()))
        if (transition(id, previous, NotificationStatus.SUPPRESSED, reason, now) && sample != null)
          sample.transitions++;
      return false;
    } else if (previous == NotificationStatus.SUPPRESSED) {
      if (storage.stillFiring(incident)) {
        if (transition(
                id, previous, NotificationStatus.PENDING, new Reason("POLICY_RELEASED", null), now)
            && sample != null) sample.transitions++;
      } else {
        if (transition(
                id,
                previous,
                NotificationStatus.CANCELLED,
                new Reason("ALERT_RECOVERED", null),
                now)
            && sample != null) sample.transitions++;
      }
    } else if (storage.releasedBeforeClaim(id) && !storage.stillFiring(incident)) {
      if (transition(
              id, previous, NotificationStatus.CANCELLED, new Reason("ALERT_RECOVERED", null), now)
          && sample != null) sample.transitions++;
      return false;
    }
    return true;
  }

  private Reason reason(String incident, String kind, Instant now) {
    String relation = automatic.suppressingRelation(incident, kind);
    if (relation != null) return new Reason("POLICY_DEPENDENCY", relation);
    for (var source : additionalHolds) {
      String hold = source.activeHold(incident, kind, now);
      if (hold != null) return new Reason("POLICY_MAINTENANCE", hold);
    }
    return null;
  }

  private boolean transition(
      String id, NotificationStatus before, NotificationStatus after, Reason reason, Instant now) {
    if (!tasks.transition(
        id, before, after, after == NotificationStatus.PENDING ? null : reason.code()))
      return false;
    storage.recordTransition(id, before, after, reason.code(), reason.ref(), now);
    return true;
  }
}



