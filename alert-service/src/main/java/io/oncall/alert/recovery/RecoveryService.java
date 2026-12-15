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
import io.oncall.alert.security.ScopeAccess;
import io.oncall.alert.incident.IncidentRepository;
import io.oncall.alert.incident.IncidentView;
import io.oncall.alert.platform.Digests;
import static io.oncall.alert.recovery.RecoveryModels.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.oncall.alert.*;
import io.oncall.alert.incident.IncidentStatus;
import io.oncall.alert.tickets.*;
import io.oncall.alert.tickets.WorkOrderStatus;
import io.oncall.alert.tools.*;
import io.oncall.common.BusinessException;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class RecoveryService {
  final RecoveryRepository repository;
  final TicketAccess access;
  final IncidentRepository incidents;
  final ToolTargetRegistry targets;
  final ToolGuard guard;
  final TransactionTemplate tx;
  final ObjectMapper mapper;
  final ScopeAccess scope;
  final DependencyRules dependencyRules;
  final io.oncall.alert.tickets.WorkOrderQueries workOrderQueries;
  private final io.oncall.alert.tickets.TicketRequestLedger ticketRequests;

  public RecoveryService(
      RecoveryRepository repository,
      TicketAccess access,
      IncidentRepository incidents,
      ToolTargetRegistry targets,
      ToolGuard guard,
      PlatformTransactionManager manager,
      ObjectMapper mapper,
      ScopeAccess scope,
      DependencyRules dependencyRules,
      io.oncall.alert.tickets.TicketRequestLedger ticketRequests,
      io.oncall.alert.tickets.WorkOrderQueries workOrderQueries) {
    this.repository = repository;
    this.access = access;
    this.incidents = incidents;
    this.targets = targets;
    this.guard = guard;
    this.tx = new TransactionTemplate(manager);
    this.mapper = mapper;
    this.scope = scope;
    this.dependencyRules = dependencyRules;
    this.ticketRequests = ticketRequests;
    this.workOrderQueries = workOrderQueries;
  }

  static BusinessException error(String code) {
    return new BusinessException(409, code, "恢复验证或关闭条件未满足，请核对状态、规则及观测证据。");
  }

  void lock() {
    repository.lockWorkflow();
  }

  IncidentView incident(String id, Authentication auth) {
    var v = incidents.get(id, auth);
    access.scope(v, auth);
    return v;
  }

  io.oncall.alert.tickets.WorkOrderQueries.RecoveryView order(String id, Authentication auth) {
    var rows = workOrderQueries.recoveryOrder(id);
    if (rows.isEmpty()) throw new BusinessException(404, "WORK_ORDER_NOT_FOUND", "工单不存在");
    var row = rows.getFirst();
    incident(row.incidentId(), auth);
    return row;
  }

  static Timestamp stamp(Instant instant) {
    return Timestamp.from(instant);
  }

  long firingCount(String incident) {
    return repository.firingCount(incident);
  }

  String key(String action, String user, String key) {
    if (key == null || !key.matches("[A-Za-z0-9._:-]{1,100}"))
      throw error("IDEMPOTENCY_KEY_REQUIRED");
    return Digests.key(action, user, key);
  }

  String json(Object value) {
    try {
      return mapper.writeValueAsString(value);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  String prior(String key, String hash) {
    var previous = ticketRequests.find(key);
    if (previous == null) return null;
    if (!hash.equals(previous.hash())) throw error("IDEMPOTENCY_CONFLICT");
    return previous.resourceId();
  }

  void remember(String key, String hash, String id) {
    ticketRequests.record(key, hash, id);
  }

  public List<Rule> rules(String service, String environment, Authentication supplied) {
    var auth = access.require(supplied, "READ");
    requireScope(service, environment, auth);
    return repository.rules(service, environment);
  }

  void requireScope(String service, String environment, Authentication auth) {
    if (!scope.services(auth).contains(service) || !scope.environments(auth).contains(environment))
      throw new BusinessException(403, "TICKET_SCOPE_DENIED", "无权访问服务环境");
  }

  public Rule saveRule(RuleRequest body, Authentication supplied) {
    var auth = access.require(supplied, "APPROVE");
    requireScope(body.service(), body.environment(), auth);
    validate(body);
    return tx.execute(
        t -> {
          lock();
          access.require(auth, "APPROVE");
          String id = body.ruleId() == null ? UUID.randomUUID().toString() : body.ruleId();
          var old = repository.latestRules(id);
          long version = old.isEmpty() ? 0 : old.getFirst().version();
          if ((body.expectedVersion() == null ? 0 : body.expectedVersion()) != version)
            throw error("RECOVERY_RULE_VERSION_CONFLICT");
          if (!old.isEmpty()
              && (!body.service().equals(old.getFirst().service())
                  || !body.environment().equals(old.getFirst().environment())))
            throw error("RECOVERY_RULE_SCOPE_CHANGED");
          repository.insertRule(id, version + 1, body, auth.getName(), Instant.now());
          return rule(id, version + 1);
        });
  }

  private void validate(RuleRequest b) {
    String unit = MetricCatalog.unit(b.selector());
    if (unit.isEmpty()
        || !unit.equals(b.unit())
        || b.threshold() == null
        || !MetricCatalog.validValue(b.selector(), b.threshold())
        || !Set.of("LTE", "GTE").contains(Objects.toString(b.comparator(), ""))
        || b.windowSeconds() < 30
        || b.windowSeconds() > 1800
        || b.sampleIntervalSeconds() < 5
        || b.sampleIntervalSeconds() > b.windowSeconds()
        || b.minCoverage() < .8
        || b.minCoverage() > 1
        || !Double.isFinite(b.minCoverage())
        || b.maxSampleAgeSeconds() < 5
        || b.validSeconds() < 30
        || b.validSeconds() > 3600
        || b.windowSeconds() / b.sampleIntervalSeconds() > 99) throw error("RECOVERY_RULE_INVALID");
  }

  Rule rule(String id, long version) {
    return repository.rule(id, version);
  }

  Rule latest(String id) {
    var rows = repository.latestRules(id);
    if (rows.isEmpty()) throw error("RECOVERY_RULE_NOT_FOUND");
    return rows.getFirst();
  }

  public Check start(String orderId, Start body, String suppliedKey, Authentication supplied) {
    var auth = access.require(supplied, "EXECUTE");
    order(orderId, auth);
    String key = key("RECOVERY_START:" + orderId, auth.getName(), suppliedKey),
        hash = Digests.sha256(json(body));
    String id =
        tx.execute(
            t -> {
              lock();
              access.require(auth, "EXECUTE");
              var o = order(orderId, auth);
              var inc = incident(o.incidentId(), auth);
              repository.lockIncident(inc.incidentId());
              String old = prior(key, hash);
              if (old != null) return old;
              if (o.version() != body.expectedWorkOrderVersion())
                throw error("WORK_ORDER_VERSION_CONFLICT");
              if (repository.hasActiveCheck(orderId)) throw error("RECOVERY_CHECK_ACTIVE");
              if (!Set.of(
                          WorkOrderStatus.WAITING_VERIFY.name(),
                          WorkOrderStatus.RESOLVED.name(),
                          WorkOrderStatus.CLOSED.name())
                      .contains(o.status())
                  || IncidentStatus.CLOSED.name().equals(inc.status())
                  || o.performedAt() == null) throw error("RECOVERY_NOT_READY");
              Rule rule = latest(body.ruleId());
              if (!rule.enabled()
                  || !rule.service().equals(inc.service())
                  || !rule.environment().equals(inc.environment()))
                throw error("RECOVERY_RULE_SCOPE_CHANGED");
              Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS),
                  end = now,
                  from = end.minusSeconds(rule.windowSeconds());
              String code = null;
              if (from.isBefore(o.performedAt())) {
                from = o.performedAt();
                code = "RECOVERY_WINDOW_TOO_SHORT";
              }
              var target = targets.find(inc.service(), inc.environment());
              String created = UUID.randomUUID().toString();
              repository.insertCheck(
                  created,
                  orderId,
                  o.version(),
                  inc,
                  rule,
                  firingCount(inc.incidentId()),
                  target == null ? null : target.id(),
                  target == null ? null : target.version(),
                  auth.getName(),
                  code,
                  from,
                  end,
                  now);
              remember(key, hash, created);
              incidents.timeline(
                  inc.incidentId(), "RECOVERY_REQUESTED", "恢复验证任务 " + created, auth.getName());
              return created;
            });
    return get(id, auth);
  }

  RecoveryCheckRow checkRow(String id) {
    return repository.check(id);
  }

  public Check get(String id, Authentication supplied) {
    var auth = access.require(supplied, "READ");
    var r = checkRow(id);
    order(r.workOrderId(), auth);
    boolean current = current(r);
    List<Sample> samples = current ? repository.observations(id) : List.of();
    return new Check(
        id,
        r.workOrderId(),
        r.incidentId(),
        r.ruleId(),
        r.ruleVersion(),
        r.status(),
        r.result(),
        current ? r.errorCode() : "RECOVERY_CONTEXT_CHANGED",
        r.windowStart(),
        r.windowEnd(),
        r.createdAt(),
        r.completedAt(),
        r.validUntil(),
        samples,
        current);
  }

  public List<Check> list(String id, Authentication auth) {
    order(id, access.require(auth, "READ"));
    return repository.checkIds(id).stream().map(c -> get(c, auth)).toList();
  }

  List<RecoveryCheckRow> mostRecentChecks(String orderId) {
    return repository.mostRecentChecks(orderId);
  }

  boolean current(RecoveryCheckRow r) {
    try {
      var latest = latest(r.ruleId());
      var inc = repository.incidentContext(r.incidentId());
      var target = targets.find(r.service(), r.environment());
      var candidates = workOrderQueries.recoveryOrder(r.workOrderId());
      if (candidates.isEmpty()) return false;
      var order = candidates.getFirst();
      long delta = order.version() - r.workOrderVersion();
      boolean orderCurrent =
          (delta == 0
                  && Set.of(
                          WorkOrderStatus.WAITING_VERIFY.name(),
                          WorkOrderStatus.RESOLVED.name(),
                          WorkOrderStatus.CLOSED.name())
                      .contains(order.status()))
              || ((delta == 1 || delta == 2)
                  && Objects.equals(order.recoveryCheckId(), r.id())
                  && Set.of(WorkOrderStatus.RESOLVED.name(), WorkOrderStatus.CLOSED.name())
                      .contains(order.status()));
      boolean fresh =
          !"PASS".equals(r.result())
              || (r.validUntil() != null && r.validUntil().isAfter(Instant.now()));
      var newest = repository.mostRecentCheckIds(r.workOrderId());
      return fresh
          && !newest.isEmpty()
          && Objects.equals(newest.getFirst(), r.id())
          && orderCurrent
          && order.performedAt() != null
          && !order.performedAt().isAfter(r.windowStart())
          && latest.enabled()
          && latest.version() == r.ruleVersion()
          && Objects.equals(inc.service(), r.service())
          && Objects.equals(inc.environment(), r.environment())
          && Objects.equals(inc.severity(), r.severity())
          && firingCount(r.incidentId()) == r.incidentFiringCount()
          && target != null
          && target.enabled()
          && Objects.equals(target.id(), r.targetId())
          && r.targetVersion() != null
          && target.version() == r.targetVersion();
    } catch (RuntimeException e) {
      return false;
    }
  }
}
