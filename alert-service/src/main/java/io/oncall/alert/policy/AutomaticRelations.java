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

import com.fasterxml.jackson.databind.ObjectMapper;
import io.oncall.alert.policy.AlertRuleWrites.ActiveAlert;
import io.oncall.alert.policy.AlertRuleWrites.RelationRow;
import java.time.Duration;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
public class AutomaticRelations {
  public record Detail(
      String primaryIncidentId,
      String ruleId,
      long ruleVersion,
      long deltaMillis,
      boolean suppressionActive,
      List<String> notificationKinds,
      String dependentAlert,
      String primaryAlert,
      String environment,
      String cluster,
      int windowSeconds,
      String resourceLabel) {}

  private record Match(
      DependencyRules.Rule rule, ActiveAlert primary, ActiveAlert dependent, Duration gap) {}

  private final AlertRuleWrites storage;
  private final AutomaticRelationIncidentWrites incidents;
  private final DependencyRules rules;
  private final ObjectMapper mapper;

  public AutomaticRelations(
      AlertRuleWrites storage,
      AutomaticRelationIncidentWrites incidents,
      DependencyRules rules,
      ObjectMapper mapper) {
    this.storage = storage;
    this.incidents = incidents;
    this.rules = rules;
    this.mapper = mapper;
  }

  public void correlate(String eventId, String environment, String cluster) {
    var enabled = rules.inScope(environment, cluster);
    if (enabled.isEmpty()) return;
    var alerts = current(environment, cluster);
    var affected = alerts.stream().filter(alert -> alert.id().equals(eventId)).findFirst();
    if (affected.isEmpty()) return;
    for (var dependent : alerts) {
      var match = unique(dependent, alerts, enabled);
      if (match.isPresent()
          && (dependent.id().equals(eventId) || match.get().primary().id().equals(eventId)))
        create(match.get());
    }
  }

  private List<ActiveAlert> current(String environment, String cluster) {
    return storage.activeAlerts(environment, cluster);
  }

  private Optional<Match> unique(
      ActiveAlert dependent, List<ActiveAlert> alerts, List<DependencyRules.Rule> enabled) {
    var candidates = new LinkedHashMap<String, Match>();
    for (var rule : enabled) {
      if (!rule.dependentService().equals(dependent.service())
          || !rule.dependentAlert().equals(dependent.name())) continue;
      for (var primary : alerts) {
        if (!rule.primaryService().equals(primary.service())
            || !rule.primaryAlert().equals(primary.name())
            || primary.incident().equals(dependent.incident())
            || !shared(rule, primary, dependent)) continue;
        Duration gap = Duration.between(primary.occurred(), dependent.occurred());
        if (gap.abs().compareTo(Duration.ofSeconds(rule.windowSeconds())) > 0) continue;
        candidates.merge(
            rule.id() + ":" + primary.incident(),
            new Match(rule, primary, dependent, gap),
            (first, second) ->
                first.gap().abs().compareTo(second.gap().abs()) <= 0 ? first : second);
        if (candidates.size() > 1) return Optional.empty();
      }
    }
    return candidates.values().stream().findFirst();
  }

  private boolean shared(DependencyRules.Rule rule, ActiveAlert primary, ActiveAlert dependent) {
    if (rule.resourceLabel() == null) return true;
    String first = label(primary, rule.resourceLabel());
    String second = label(dependent, rule.resourceLabel());
    return !first.isBlank() && first.equals(second);
  }

  private String label(ActiveAlert alert, String key) {
    if (alert.snapshot() == null) return "";
    try {
      return mapper.readTree(alert.snapshot()).path("input").path("labels." + key).asText("");
    } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
      return "";
    }
  }

  private void create(Match match) {
    var rule = match.rule();
    var primary = match.primary();
    var dependent = match.dependent();
    String left =
        primary.incident().compareTo(dependent.incident()) < 0
            ? primary.incident()
            : dependent.incident();
    String right = left.equals(primary.incident()) ? dependent.incident() : primary.incident();
    if (storage.activePairExists(left, right) || storage.automaticRelationExists(dependent.id()))
      return;
    String id = UUID.randomUUID().toString();
    incidents.insertAutomaticRelation(id, left, right);
    storage.insertAutomaticRelation(
        id, primary, dependent, rule, match.gap().toMillis(), rules.json(rule));
    for (String endpoint : List.of(left, right))
      incidents.timeline(endpoint, "INCIDENT_RELATED", "自动关联事件：疑似主故障待确认", "system", id);
  }

  public Detail detail(String relationId) {
    var row = storage.automaticRelation(relationId);
    if (row == null) return null;
    var rule = snapshot(row);
    return new Detail(
        row.primaryIncident(),
        rule.id(),
        rule.version(),
        row.deltaMillis(),
        !rule.notificationKinds().isEmpty() && effective(row, rule),
        rule.notificationKinds(),
        rule.dependentAlert(),
        rule.primaryAlert(),
        rule.environment(),
        rule.cluster(),
        rule.windowSeconds(),
        rule.resourceLabel());
  }

  String suppressingRelation(String incidentId, String kind) {
    for (var row : storage.activeAutomaticRelations(incidentId)) {
      var rule = snapshot(row);
      if (rule.notificationKinds().contains(kind) && effective(row, rule)) return row.id();
    }
    return null;
  }

  private boolean effective(RelationRow row, DependencyRules.Rule rule) {
    if (!storage.activeRelation(row.id())) return false;
    var enabled = rules.inScope(rule.environment(), rule.cluster());
    if (enabled.stream()
        .noneMatch(
            candidate -> candidate.id().equals(rule.id()) && candidate.version() == rule.version()))
      return false;
    var alerts = current(rule.environment(), rule.cluster());
    return alerts.stream()
        .filter(
            alert ->
                alert.incident().equals(row.dependentIncident())
                    && alert.signal().equals(row.dependentSignal()))
        .anyMatch(
            alert ->
                unique(alert, alerts, enabled)
                    .filter(
                        match ->
                            match.rule().id().equals(rule.id())
                                && match.primary().incident().equals(row.primaryIncident())
                                && match.primary().signal().equals(row.primarySignal()))
                    .isPresent());
  }

  private DependencyRules.Rule snapshot(RelationRow row) {
    try {
      return mapper.readValue(row.snapshot(), DependencyRules.Rule.class);
    } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
      throw new IllegalStateException("自动关联判定快照无效", invalid);
    }
  }
}
