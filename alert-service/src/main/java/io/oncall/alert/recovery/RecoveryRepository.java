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

import io.oncall.alert.incident.IncidentView;
import static io.oncall.alert.recovery.RecoveryModels.*;

import io.oncall.common.BusinessException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class RecoveryRepository {
  private static final List<String> ACTIVE_CHECKS =
      List.of(RecoveryCheckStatus.QUEUED.name(), RecoveryCheckStatus.RUNNING.name());
  private final NamedParameterJdbcTemplate jdbc;

  RecoveryRepository(NamedParameterJdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  void lockWorkflow() {
    jdbc.queryForObject(
        "SELECT id FROM diagnosis_dispatch_lock WHERE id=1 FOR UPDATE", Map.of(), Integer.class);
  }

  void lockIncident(String id) {
    jdbc.queryForObject(
        "SELECT id FROM incident WHERE id=:id FOR UPDATE", Map.of("id", id), String.class);
  }

  String lockOrderIncident(String orderId) {
    var rows =
        jdbc.queryForList(
            "SELECT i.id FROM incident i JOIN work_order w ON w.incident_id=i.id WHERE w.id=:id FOR UPDATE",
            Map.of("id", orderId),
            String.class);
    if (rows.isEmpty()) throw new BusinessException(404, "WORK_ORDER_NOT_FOUND", "工单不存在");
    return rows.getFirst();
  }

  long firingCount(String incident) {
    return jdbc.queryForObject(
        """
        SELECT COUNT(*) FROM incident_alert_rel r JOIN alert_event e ON e.id=r.event_id
        WHERE r.incident_id=:incident AND e.status='FIRING'
        """,
        Map.of("incident", incident),
        Long.class);
  }

  boolean hasActiveCheck(String order) {
    return jdbc.queryForObject(
            "SELECT COUNT(*) FROM recovery_check WHERE work_order_id=:order AND status IN (:states)",
            Map.of("order", order, "states", ACTIVE_CHECKS),
            Integer.class)
        > 0;
  }

  boolean hasFiringSignal(String incident) {
    return jdbc.queryForObject(
            "SELECT COUNT(*) FROM alert_signal WHERE incident_id=:incident AND latest_status='FIRING'",
            Map.of("incident", incident),
            Integer.class)
        > 0;
  }

  boolean hasUnpublishedFiringEvent(String incident) {
    return jdbc.queryForObject(
            """
        SELECT COUNT(*) FROM outbox_event o JOIN alert_event e ON e.id=o.alert_event_id
        JOIN incident i ON i.group_key=e.group_key WHERE i.id=:incident AND e.status='FIRING'
        AND o.status<>'PUBLISHED'
        """,
            Map.of("incident", incident),
            Integer.class)
        > 0;
  }

  boolean hasUnlinkedFiringEvent(String incident) {
    return jdbc.queryForObject(
            """
        SELECT COUNT(*) FROM alert_event e JOIN incident i ON i.group_key=e.group_key
        WHERE i.id=:incident AND e.status='FIRING'
        AND NOT EXISTS(SELECT 1 FROM incident_alert_rel r WHERE r.event_id=e.id)
        """,
            Map.of("incident", incident),
            Integer.class)
        > 0;
  }

  boolean hasUnlinkedFiringEventSince(String incident, RecoveryCheckRow check) {
    return jdbc.queryForObject(
            """
        SELECT COUNT(*) FROM alert_event e JOIN incident i ON i.group_key=e.group_key
        WHERE i.id=:incident AND e.status='FIRING' AND e.received_at>=:received AND e.occurred_at>=:occurred
        AND NOT EXISTS(SELECT 1 FROM incident_alert_rel r WHERE r.event_id=e.id)
        """,
            Map.of(
                "incident",
                incident,
                "received",
                stamp(check.createdAt()),
                "occurred",
                stamp(check.windowStart())),
            Integer.class)
        > 0;
  }

  record IncidentContext(String service, String environment, String severity) {}

  record IncidentRecovery(Instant resolvedAt, String customerImpact) {}

  IncidentContext incidentContext(String id) {
    return jdbc.queryForObject(
        "SELECT service,environment,severity FROM incident WHERE id=:id",
        Map.of("id", id),
        (r, n) ->
            new IncidentContext(
                r.getString("service"), r.getString("environment"), r.getString("severity")));
  }

  IncidentRecovery persistedIncidentRecovery(String id) {
    return jdbc.queryForObject(
        "SELECT resolved_at,customer_impact FROM incident WHERE id=:id",
        Map.of("id", id),
        (r, n) -> {
          var value = r.getTimestamp("resolved_at");
          return new IncidentRecovery(
              value == null ? null : value.toInstant(), r.getString("customer_impact"));
        });
  }

  List<Rule> rules(String service, String environment) {
    return jdbc.query(
        """
        SELECT r.* FROM recovery_rule_version r WHERE r.service=:service AND r.environment=:environment
        AND r.version=(SELECT MAX(v.version) FROM recovery_rule_version v WHERE v.rule_id=r.rule_id)
        ORDER BY r.updated_at DESC LIMIT 100
        """,
        Map.of("service", service, "environment", environment),
        RULE_ROW);
  }

  List<Rule> latestRules(String id) {
    return jdbc.query(
        "SELECT * FROM recovery_rule_version WHERE rule_id=:id ORDER BY version DESC LIMIT 1",
        Map.of("id", id),
        RULE_ROW);
  }

  Rule rule(String id, long version) {
    return jdbc.queryForObject(
        "SELECT * FROM recovery_rule_version WHERE rule_id=:id AND version=:version",
        Map.of("id", id, "version", version),
        RULE_ROW);
  }

  void insertRule(String id, long version, RuleRequest body, String actor, Instant now) {
    jdbc.update(
        """
        INSERT INTO recovery_rule_version
        (rule_id,version,name,service,environment,selector,unit,comparator,threshold,window_seconds,
         sample_interval_seconds,min_coverage,max_sample_age_seconds,valid_seconds,enabled,updated_by,updated_at)
        VALUES(:id,:version,:name,:service,:environment,:selector,:unit,:comparator,:threshold,:window,
          :interval,:coverage,:maxAge,:validSeconds,:enabled,:actor,:now)
        """,
        new MapSqlParameterSource()
            .addValue("id", id)
            .addValue("version", version)
            .addValue("name", body.name())
            .addValue("service", body.service())
            .addValue("environment", body.environment())
            .addValue("selector", body.selector())
            .addValue("unit", body.unit())
            .addValue("comparator", body.comparator())
            .addValue("threshold", body.threshold())
            .addValue("window", body.windowSeconds())
            .addValue("interval", body.sampleIntervalSeconds())
            .addValue("coverage", body.minCoverage())
            .addValue("maxAge", body.maxSampleAgeSeconds())
            .addValue("validSeconds", body.validSeconds())
            .addValue("enabled", body.enabled())
            .addValue("actor", actor)
            .addValue("now", stamp(now)));
  }

  private static final RowMapper<Rule> RULE_ROW =
      (r, rowNumber) ->
          new Rule(
              r.getString("rule_id"),
              r.getLong("version"),
              r.getString("name"),
              r.getString("service"),
              r.getString("environment"),
              r.getString("selector"),
              r.getString("unit"),
              r.getString("comparator"),
              r.getDouble("threshold"),
              r.getInt("window_seconds"),
              r.getInt("sample_interval_seconds"),
              r.getDouble("min_coverage"),
              r.getInt("max_sample_age_seconds"),
              r.getInt("valid_seconds"),
              r.getBoolean("enabled"),
              r.getTimestamp("updated_at").toInstant());

  void insertCheck(
      String id,
      String order,
      long orderVersion,
      IncidentView incident,
      Rule rule,
      long firing,
      String target,
      Long targetVersion,
      String actor,
      String code,
      Instant from,
      Instant to,
      Instant now) {
    jdbc.update(
        """
        INSERT INTO recovery_check
        (id,work_order_id,incident_id,rule_id,rule_version,work_order_version,incident_firing_count,
         service,environment,severity,target_id,target_version,requested_by,status,result,error_code,window_start,window_end,created_at)
        VALUES(:id,:order,:incident,:rule,:ruleVersion,:orderVersion,:firing,:service,:environment,:severity,
          :target,:targetVersion,:actor,:status,'UNKNOWN',:code,:from,:to,:now)
        """,
        new MapSqlParameterSource()
            .addValue("id", id)
            .addValue("order", order)
            .addValue("incident", incident.incidentId())
            .addValue("rule", rule.ruleId())
            .addValue("ruleVersion", rule.version())
            .addValue("orderVersion", orderVersion)
            .addValue("firing", firing)
            .addValue("service", incident.service())
            .addValue("environment", incident.environment())
            .addValue("severity", incident.severity())
            .addValue("target", target)
            .addValue("targetVersion", targetVersion)
            .addValue("actor", actor)
            .addValue(
                "status",
                code == null
                    ? RecoveryCheckStatus.QUEUED.name()
                    : RecoveryCheckStatus.COMPLETED.name())
            .addValue("code", code)
            .addValue("from", stamp(from))
            .addValue("to", stamp(to))
            .addValue("now", stamp(now)));
    if (code != null)
      jdbc.update(
          "UPDATE recovery_check SET completed_at=:now WHERE id=:id",
          Map.of("now", stamp(now), "id", id));
  }

  RecoveryCheckRow check(String id) {
    var rows =
        jdbc.query(
            "SELECT * FROM recovery_check WHERE id=:id", Map.of("id", id), RecoveryCheckRow.MAPPER);
    if (rows.isEmpty()) throw new BusinessException(404, "RECOVERY_NOT_FOUND", "恢复验证不存在");
    return rows.getFirst();
  }

  List<Sample> observations(String id) {
    return jdbc.query(
        "SELECT * FROM recovery_observation WHERE check_id=:id ORDER BY observed_at,id",
        Map.of("id", id),
        (r, n) ->
            new Sample(
                r.getString("id"),
                r.getString("metric_name"),
                r.getDouble("metric_value"),
                r.getString("unit"),
                r.getTimestamp("observed_at").toInstant(),
                r.getString("origin")));
  }

  List<String> checkIds(String order) {
    return jdbc.queryForList(
        "SELECT id FROM recovery_check WHERE work_order_id=:order ORDER BY created_at DESC,id DESC LIMIT 100",
        Map.of("order", order),
        String.class);
  }

  List<String> mostRecentCheckIds(String order) {
    return jdbc.queryForList(
        "SELECT id FROM recovery_check WHERE work_order_id=:order ORDER BY created_at DESC,id DESC LIMIT 1",
        Map.of("order", order),
        String.class);
  }

  List<RecoveryCheckRow> mostRecentChecks(String order) {
    return jdbc.query(
        "SELECT * FROM recovery_check WHERE work_order_id=:order ORDER BY created_at DESC,id DESC LIMIT 1",
        Map.of("order", order),
        RecoveryCheckRow.MAPPER);
  }

  String claimNext(Instant now) {
    jdbc.update(
        """
        UPDATE recovery_check SET status=:failed,result='UNKNOWN',error_code='RECOVERY_INTERRUPTED',
          completed_at=:now,claim_token=NULL,lease_until=NULL WHERE status=:running AND lease_until<:now
        """,
        Map.of(
            "running",
            RecoveryCheckStatus.RUNNING.sourceFor(RecoveryCheckStatus.FAILED),
            "failed",
            RecoveryCheckStatus.FAILED.name(),
            "now",
            stamp(now)));
    var ids =
        jdbc.queryForList(
            "SELECT id FROM recovery_check WHERE status=:queued ORDER BY created_at,id LIMIT 1",
            Map.of("queued", RecoveryCheckStatus.QUEUED.name()),
            String.class);
    if (ids.isEmpty()) return null;
    String id = ids.getFirst();
    int claimed =
        jdbc.update(
            """
        UPDATE recovery_check SET status=:running,claim_token=:token,lease_until=:until
        WHERE id=:id AND status=:queued
        """,
            Map.of(
                "running",
                RecoveryCheckStatus.RUNNING.name(),
                "queued",
                RecoveryCheckStatus.QUEUED.sourceFor(RecoveryCheckStatus.RUNNING),
                "token",
                UUID.randomUUID().toString(),
                "until",
                stamp(now.plusSeconds(15)),
                "id",
                id));
    return claimed == 1 ? id : null;
  }

  void insertObservation(String id, Sample sample) {
    jdbc.update(
        """
        INSERT INTO recovery_observation(id,check_id,metric_name,metric_value,unit,observed_at,origin)
        VALUES(:evidence,:check,:metric,:value,:unit,:observed,:origin)
        """,
        Map.of(
            "evidence",
            sample.evidenceId(),
            "check",
            id,
            "metric",
            sample.name(),
            "value",
            sample.value(),
            "unit",
            sample.unit(),
            "observed",
            stamp(sample.observedAt()),
            "origin",
            sample.origin()));
  }

  boolean complete(
      String id, String token, Evaluation result, Instant now, Instant validUntil, String hash) {
    return jdbc.update(
            """
        UPDATE recovery_check SET status=:completed,result=:result,error_code=:code,completed_at=:now,
        valid_until=:until,claim_token=NULL,lease_until=NULL,result_hash=:hash
        WHERE id=:id AND claim_token=:token AND status=:running
        """,
            new MapSqlParameterSource()
                .addValue("completed", RecoveryCheckStatus.COMPLETED.name())
                .addValue(
                    "running", RecoveryCheckStatus.RUNNING.sourceFor(RecoveryCheckStatus.COMPLETED))
                .addValue("result", result.result())
                .addValue("code", result.code())
                .addValue("now", stamp(now))
                .addValue("until", validUntil == null ? null : stamp(validUntil))
                .addValue("hash", hash)
                .addValue("id", id)
                .addValue("token", token))
        == 1;
  }

  record OverrideRow(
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
      long orderVersion,
      long incidentVersion,
      long firingCount,
      String checkHash) {}

  private static final RowMapper<OverrideRow> OVERRIDE_ROW =
      (row, index) ->
          new OverrideRow(
              row.getString("id"),
              row.getString("requester"),
              row.getString("reviewer"),
              row.getString("status"),
              row.getString("reason"),
              row.getString("risk"),
              row.getString("incomplete_checks"),
              row.getString("review_reason"),
              row.getTimestamp("expires_at").toInstant(),
              row.getString("customer_impact"),
              row.getTimestamp("resolved_at").toInstant(),
              row.getLong("order_version"),
              row.getLong("incident_version"),
              row.getLong("firing_count"),
              row.getString("check_hash"));

  private static final RowMapper<IncidentForceCloseService.Approval> FORCE_CLOSE_ROW =
      (r, n) ->
          new IncidentForceCloseService.Approval(
              r.getString("id"),
              r.getLong("incident_version"),
              RecoveryOverrideStatus.valueOf(r.getString("status")),
              r.getString("requester"),
              r.getString("reviewer"),
              r.getString("request_reason"),
              r.getString("risk"),
              r.getString("customer_impact"),
              r.getString("review_reason"),
              r.getTimestamp("created_at").toInstant(),
              r.getTimestamp("expires_at").toInstant(),
              r.getTimestamp("decided_at") == null
                  ? null
                  : r.getTimestamp("decided_at").toInstant());

  List<IncidentForceCloseService.Approval> forceCloseRequests(String incidentId) {
    return jdbc.query(
        "SELECT * FROM incident_force_close_request WHERE incident_id=:incident ORDER BY created_at DESC,id DESC LIMIT 50",
        Map.of("incident", incidentId),
        FORCE_CLOSE_ROW);
  }

  IncidentForceCloseService.Approval forceCloseRequest(String incidentId, String id) {
    var rows =
        jdbc.query(
            "SELECT * FROM incident_force_close_request WHERE incident_id=:incident AND id=:id",
            Map.of("incident", incidentId, "id", id),
            FORCE_CLOSE_ROW);
    if (rows.isEmpty())
      throw new BusinessException(404, "INCIDENT_FORCE_CLOSE_NOT_FOUND", "强制关闭申请不存在");
    return rows.getFirst();
  }

  boolean hasPendingForceClose(String incidentId, Instant now) {
    return jdbc.queryForObject(
            """
        SELECT COUNT(*) FROM incident_force_close_request
        WHERE incident_id=:incident AND status=:pending AND expires_at>:now
        """,
            Map.of(
                "incident",
                incidentId,
                "pending",
                RecoveryOverrideStatus.PENDING.name(),
                "now",
                Timestamp.from(now)),
            Integer.class)
        > 0;
  }

  void insertForceCloseRequest(
      String id,
      IncidentView incident,
      IncidentForceCloseService.Request request,
      String requester,
      Instant now,
      Instant expires) {
    jdbc.update(
        """
        INSERT INTO incident_force_close_request
          (id,incident_id,incident_version,status,requester,request_reason,risk,customer_impact,created_at,expires_at)
        VALUES (:id,:incident,:version,:status,:requester,:reason,:risk,:impact,:created,:expires)
        """,
        new MapSqlParameterSource("id", id)
            .addValue("incident", incident.incidentId())
            .addValue("version", incident.version())
            .addValue("status", RecoveryOverrideStatus.PENDING.name())
            .addValue("requester", requester)
            .addValue("reason", request.reason().trim())
            .addValue("risk", request.risk().trim())
            .addValue("impact", request.customerImpact().trim())
            .addValue("created", Timestamp.from(now))
            .addValue("expires", Timestamp.from(expires)));
  }

  boolean decideForceClose(
      String incident,
      String id,
      RecoveryOverrideStatus status,
      String reviewer,
      String reason,
      Instant now) {
    return jdbc.update(
            """
        UPDATE incident_force_close_request
        SET status=:status,reviewer=:reviewer,review_reason=:reason,decided_at=:now
        WHERE incident_id=:incident AND id=:id AND status=:pending AND expires_at>:now
        """,
            new MapSqlParameterSource("id", id)
                .addValue("incident", incident)
                .addValue("status", status.name())
                .addValue("pending", RecoveryOverrideStatus.PENDING.name())
                .addValue("reviewer", reviewer)
                .addValue("reason", reason.trim())
                .addValue("now", Timestamp.from(now)))
        == 1;
  }

  List<OverrideRow> overrides(String order) {
    return jdbc.query(
        "SELECT * FROM recovery_override WHERE work_order_id=:order ORDER BY created_at DESC,id DESC LIMIT 50",
        Map.of("order", order),
        OVERRIDE_ROW);
  }

  OverrideRow override(String order, String id) {
    var rows =
        jdbc.query(
            "SELECT * FROM recovery_override WHERE work_order_id=:order AND id=:id",
            Map.of("order", order, "id", id),
            OVERRIDE_ROW);
    if (rows.isEmpty())
      throw new BusinessException(404, "RECOVERY_OVERRIDE_NOT_FOUND", "未找到例外关闭申请");
    return rows.getFirst();
  }

  boolean hasPendingOverride(String order, Instant now) {
    return jdbc.queryForObject(
            """
        SELECT COUNT(*) FROM recovery_override WHERE work_order_id=:order AND status=:pending AND expires_at>:now
        """,
            Map.of(
                "order",
                order,
                "pending",
                RecoveryOverrideStatus.PENDING.name(),
                "now",
                stamp(now)),
            Integer.class)
        > 0;
  }

  void insertOverride(
      String id,
      String order,
      String incident,
      RecoveryOverrideService.Request body,
      long firing,
      String checkHash,
      String actor,
      Instant now) {
    jdbc.update(
        """
        INSERT INTO recovery_override
        (id,work_order_id,incident_id,order_version,incident_version,firing_count,check_hash,requester,
        status,reason,risk,incomplete_checks,customer_impact,resolved_at,created_at,expires_at)
        VALUES(:id,:order,:incident,:orderVersion,:incidentVersion,:firing,:hash,:actor,:status,:reason,:risk,
          :incomplete,:impact,:resolved,:now,:expires)
        """,
        new MapSqlParameterSource()
            .addValue("id", id)
            .addValue("order", order)
            .addValue("incident", incident)
            .addValue("orderVersion", body.expectedOrderVersion())
            .addValue("incidentVersion", body.expectedIncidentVersion())
            .addValue("firing", firing)
            .addValue("hash", checkHash)
            .addValue("actor", actor)
            .addValue("status", RecoveryOverrideStatus.PENDING.name())
            .addValue("reason", body.reason())
            .addValue("risk", body.risk())
            .addValue("incomplete", body.incompleteChecks())
            .addValue("impact", body.customerImpact())
            .addValue("resolved", stamp(body.resolvedAt()))
            .addValue("now", stamp(now))
            .addValue("expires", stamp(now.plusSeconds(1800))));
  }

  void decideOverride(
      String id, String actor, RecoveryOverrideStatus status, String reason, Instant now) {
    jdbc.update(
        "UPDATE recovery_override SET reviewer=:actor,status=:status,review_reason=:reason,reviewed_at=:now WHERE id=:id",
        Map.of(
            "actor",
            actor,
            "status",
            status.name(),
            "reason",
            reason,
            "now",
            stamp(now),
            "id",
            id));
  }

  private static Timestamp stamp(Instant value) {
    return Timestamp.from(value);
  }
}
