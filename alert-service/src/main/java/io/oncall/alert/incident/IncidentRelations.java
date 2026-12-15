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
import io.oncall.alert.security.ScopeAccess;
import io.oncall.alert.platform.Digests;
import io.oncall.common.BusinessException;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.*;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class IncidentRelations {
  public record Create(
      @NotBlank @Size(max = 36) String targetIncidentId,
      @NotBlank @Size(max = 1500) String reason) {}

  public record Unlink(@NotBlank @Size(max = 1500) String reason) {}

  public record Relation(
      String relationId,
      String type,
      IncidentView otherIncident,
      String reason,
      String createdBy,
      Instant createdAt,
      String unlinkReason,
      String unlinkedBy,
      Instant unlinkedAt,
      AutomaticRelations.Detail automatic) {}

  public record Page(List<Relation> items, long total, int page, int size) {}

  private final IncidentRepository incidents;
  private final ScopeAccess scope;
  private final AutomaticRelations automatic;
  private final DependencyRules rules;

  public IncidentRelations(
      IncidentRepository incidents,
      ScopeAccess scope,
      AutomaticRelations automatic,
      DependencyRules rules) {
    this.incidents = incidents;
    this.scope = scope;
    this.automatic = automatic;
    this.rules = rules;
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Page list(String incidentId, boolean history, int page, int size, Authentication auth) {
    var incident = incidents.get(incidentId, auth);
    String id = incident.incidentId();
    var pageData = incidents.relations(id, history, page, size, auth);
    return new Page(
        pageData.items().stream().map(this::withAutomatic).toList(), pageData.total(), page, size);
  }

  @Transactional(isolation = Isolation.READ_COMMITTED)
  public Relation create(String id, Create request, String supplied, Authentication auth) {
    rules.lock();
    var source = incidents.get(id, auth);
    var target = peer(request.targetIncidentId(), auth);
    String sourceId = source.incidentId();
    String targetId = target.incidentId();
    if (sourceId.equals(targetId))
      throw new BusinessException(400, "INCIDENT_RELATION_SELF", "不能关联事件自身");
    String left = sourceId.compareTo(targetId) < 0 ? sourceId : targetId;
    String right = left.equals(sourceId) ? targetId : sourceId;
    lockPair(left, right);
    source = incidents.get(sourceId, auth);
    target = peer(targetId, auth);
    requireWrite(auth);
    if (!source.environment().equals(target.environment()))
      throw new BusinessException(409, "INCIDENT_RELATION_ENVIRONMENT_MISMATCH", "仅支持同环境内关联事件");
    if (supplied == null || !supplied.matches("[A-Za-z0-9._:-]{1,100}"))
      throw new BusinessException(400, "IDEMPOTENCY_KEY_REQUIRED", "请提供幂等键");
    String reason = request.reason().strip();
    String key = Digests.key("INCIDENT_RELATION", sourceId, auth.getName(), supplied);
    String hash = Digests.key(targetId, reason);
    var receipts = incidents.relationReceipts(key);
    if (!receipts.isEmpty()) {
      var receipt = receipts.getFirst();
      var result = readRelation(sourceId, receipt.relationId(), auth);
      if (!hash.equals(receipt.hash()))
        throw new BusinessException(409, "IDEMPOTENCY_CONFLICT", "幂等键已用于不同请求");
      return result;
    }
    var active = incidents.activeRelations(left, right);
    String relationId;
    if (active.isEmpty()) {
      relationId = UUID.randomUUID().toString();
      incidents.insertRelated(relationId, left, right, reason, auth.getName());
      timeline(left, right, relationId, "INCIDENT_RELATED", "关联事件", auth);
    } else {
      relationId = active.getFirst();
    }
    incidents.rememberRelation(key, hash, relationId);
    return readRelation(sourceId, relationId, auth);
  }

  @Transactional(isolation = Isolation.READ_COMMITTED)
  public Relation unlink(String id, String relationId, Unlink request, Authentication auth) {
    rules.lock();
    String sourceId = incidents.get(id, auth).incidentId();
    var before = readRelation(sourceId, relationId, auth);
    String targetId = before.otherIncident().incidentId();
    String left = sourceId.compareTo(targetId) < 0 ? sourceId : targetId;
    String right = left.equals(sourceId) ? targetId : sourceId;
    lockPair(left, right);
    incidents.get(sourceId, auth);
    var current = readRelation(sourceId, relationId, auth);
    requireWrite(auth);
    if (current.unlinkedAt() != null) return current;
    incidents.unlinkRelation(current.relationId(), request.reason().strip(), auth.getName());
    timeline(left, right, current.relationId(), "INCIDENT_RELATION_REMOVED", "解除关联事件", auth);
    return readRelation(sourceId, relationId, auth);
  }

  private void lockPair(String left, String right) {
    for (String id : List.of(left, right)) if (!incidents.lockRelationPeer(id)) throw notFound();
  }

  private void requireWrite(Authentication auth) {
    if (!scope.hasPermission(auth, "incident:write"))
      throw new BusinessException(403, "ACTION_PERMISSION_DENIED", "当前账号没有执行此操作的权限");
  }

  private IncidentView peer(String id, Authentication auth) {
    try {
      return incidents.get(id, auth);
    } catch (BusinessException exception) {
      if (Set.of("SCOPE_DENIED", "INCIDENT_NOT_FOUND").contains(exception.code())) throw notFound();
      throw exception;
    }
  }

  private Relation readRelation(String id, String relationId, Authentication auth) {
    return incidents.relationDetails(id, relationId, auth).stream()
        .findFirst()
        .map(this::withAutomatic)
        .orElseThrow(IncidentRelations::notFound);
  }

  private Relation withAutomatic(Relation value) {
    return new Relation(
        value.relationId(),
        value.type(),
        value.otherIncident(),
        value.reason(),
        value.createdBy(),
        value.createdAt(),
        value.unlinkReason(),
        value.unlinkedBy(),
        value.unlinkedAt(),
        automatic.detail(value.relationId()));
  }

  private void timeline(
      String left,
      String right,
      String relationId,
      String type,
      String message,
      Authentication auth) {
    incidents.timeline(left, type, message, auth.getName(), relationId);
    incidents.timeline(right, type, message, auth.getName(), relationId);
  }

  private static BusinessException notFound() {
    return new BusinessException(404, "RELATION_NOT_FOUND", "未找到可访问的关联事件");
  }
}
