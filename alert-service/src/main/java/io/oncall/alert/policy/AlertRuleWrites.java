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

import io.oncall.alert.policy.DependencyRules.Rule;
import io.oncall.alert.policy.MaintenanceSilences.Active;
import io.oncall.alert.policy.MaintenanceSilences.Silence;
import io.oncall.alert.policy.NotificationPolicy.TaskState;
import io.oncall.alert.platform.AlertEventStatus;
import io.oncall.alert.platform.SqlDialect;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class AlertRuleWrites {
  private final NamedParameterJdbcTemplate queries;

  public AlertRuleWrites(JdbcTemplate jdbc) {
    this.queries = new NamedParameterJdbcTemplate(jdbc);
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void save(
      String id,
      String name,
      boolean enabled,
      int priority,
      boolean stopOnMatch,
      String conditions,
      String severity,
      long version,
      String actor,
      java.sql.Timestamp updatedAt,
      boolean create) {
    if (create)
      queries
          .getJdbcOperations()
          .update(
              "INSERT INTO alert_rule(id,name,enabled,priority,stop_on_match,conditions_json,severity,version,updated_by,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?)",
              id,
              name,
              enabled,
              priority,
              stopOnMatch,
              conditions,
              severity,
              version,
              actor,
              updatedAt);
    else
      queries
          .getJdbcOperations()
          .update(
              "UPDATE alert_rule SET name=?,enabled=?,priority=?,stop_on_match=?,conditions_json=?,severity=?,version=?,updated_by=?,updated_at=? WHERE id=?",
              name,
              enabled,
              priority,
              stopOnMatch,
              conditions,
              severity,
              version,
              actor,
              updatedAt,
              id);
  }

  public record AlertRuleRow(
      String id,
      String name,
      boolean enabled,
      int priority,
      boolean stopOnMatch,
      String conditions,
      String severity,
      long version) {}

  public List<AlertRuleRow> alertRules(boolean onlyEnabled) {
    String sql =
        "SELECT * FROM alert_rule"
            + (onlyEnabled ? " WHERE enabled=TRUE" : "")
            + " ORDER BY priority,id";
    return queries
        .getJdbcOperations()
        .query(
            sql,
            (r, i) ->
                new AlertRuleRow(
                    r.getString("id"),
                    r.getString("name"),
                    r.getBoolean("enabled"),
                    r.getInt("priority"),
                    r.getBoolean("stop_on_match"),
                    r.getString("conditions_json"),
                    r.getString("severity"),
                    r.getLong("version")));
  }

  public Long lockAlertRuleVersion(String id) {
    var rows =
        queries
            .getJdbcOperations()
            .queryForList("SELECT version FROM alert_rule WHERE id=? FOR UPDATE", Long.class, id);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  public void lockManagement() {
    queries
        .getJdbcOperations()
        .queryForObject("SELECT id FROM dispatcher_lock WHERE id=1 FOR UPDATE", Integer.class);
  }

  public void lockPolicy() {
    queries
        .getJdbcOperations()
        .queryForObject(
            "SELECT id FROM notification_policy_gate WHERE id=1 FOR UPDATE", Integer.class);
  }

  public List<Rule> dependencyRules() {
    return queries
        .getJdbcOperations()
        .query("SELECT * FROM dependency_rule ORDER BY id", this::dependency);
  }

  public List<Rule> dependencyRules(String environment, String cluster) {
    return queries
        .getJdbcOperations()
        .query(
            "SELECT * FROM dependency_rule WHERE enabled=TRUE AND environment=? AND cluster_name=? ORDER BY id",
            this::dependency,
            environment,
            cluster);
  }

  public Rule dependencyRule(String id) {
    var rows =
        queries
            .getJdbcOperations()
            .query("SELECT * FROM dependency_rule WHERE id=? ORDER BY id", this::dependency, id);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  private Rule dependency(java.sql.ResultSet row, int index) throws java.sql.SQLException {
    return new Rule(
        row.getString("id"),
        row.getLong("version"),
        row.getBoolean("enabled"),
        row.getString("primary_service"),
        row.getString("primary_alert"),
        row.getString("dependent_service"),
        row.getString("dependent_alert"),
        row.getString("environment"),
        row.getString("cluster_name"),
        row.getInt("window_seconds"),
        row.getString("resource_label"),
        row.getBoolean("suppress_created") ? List.of("INCIDENT_CREATED") : List.of());
  }

  public void saveDependencyRule(Rule rule, boolean create) {
    var values =
        new MapSqlParameterSource()
            .addValue("id", rule.id())
            .addValue("version", rule.version())
            .addValue("enabled", rule.enabled())
            .addValue("primaryService", rule.primaryService())
            .addValue("primaryAlert", rule.primaryAlert())
            .addValue("dependentService", rule.dependentService())
            .addValue("dependentAlert", rule.dependentAlert())
            .addValue("environment", rule.environment())
            .addValue("cluster", rule.cluster())
            .addValue("windowSeconds", rule.windowSeconds())
            .addValue("resourceLabel", rule.resourceLabel())
            .addValue("suppressCreated", !rule.notificationKinds().isEmpty());
    if (create) {
      queries.update(
          """
          INSERT INTO dependency_rule(version,enabled,primary_service,primary_alert,dependent_service,
            dependent_alert,environment,cluster_name,window_seconds,resource_label,suppress_created,id)
          VALUES(:version,:enabled,:primaryService,:primaryAlert,:dependentService,
            :dependentAlert,:environment,:cluster,:windowSeconds,:resourceLabel,:suppressCreated,:id)
          """,
          values);
    } else {
      queries.update(
          """
          UPDATE dependency_rule SET version=:version,enabled=:enabled,primary_service=:primaryService,
            primary_alert=:primaryAlert,dependent_service=:dependentService,dependent_alert=:dependentAlert,
            environment=:environment,cluster_name=:cluster,window_seconds=:windowSeconds,
            resource_label=:resourceLabel,suppress_created=:suppressCreated WHERE id=:id
          """,
          values);
    }
  }

  private static final String CURRENT =
      "SELECT DISTINCT e.id,s.incident_id,s.signal_key,e.service,e.alert_name,e.occurred_at,e.rule_snapshot_json"
          + " FROM alert_signal s JOIN incident i ON i.id=s.incident_id"
          + " JOIN incident_alert_rel ia ON ia.incident_id=i.id"
          + " JOIN alert_event e ON e.id=ia.event_id AND e.signal_key=s.signal_key"
          + " AND e.occurred_at=s.latest_occurred_at AND e.status=s.latest_status"
          + " WHERE s.latest_status=? AND i.status NOT IN ('RESOLVED','CLOSED')"
          + " AND i.environment=? AND i.cluster_name=?";

  private static final String ACTIVE_TASKS_SQL =
      """
            SELECT %s n.id,n.incident_id,n.kind,n.status,n.last_error,%s AS policy_now
            FROM (
              SELECT ? AS incident_id
              UNION
              SELECT dependent_incident_id FROM incident_auto_relation WHERE primary_incident_id=?
            ) targets
            JOIN notification_task n %s ON n.incident_id=targets.incident_id
            WHERE n.status=? OR (
              n.status=? AND n.last_error IN ('POLICY_DEPENDENCY','POLICY_MAINTENANCE')
            )
            ORDER BY n.id FOR UPDATE
            """
          .formatted(
              SqlDialect.MYSQL_STRAIGHT_JOIN,
              SqlDialect.CURRENT_TIMESTAMP_MICROS,
              SqlDialect.mysqlForceIndex("incident_id"));

  public record ActiveAlert(
      String id,
      String incident,
      String signal,
      String service,
      String name,
      Instant occurred,
      String snapshot) {}

  public List<ActiveAlert> activeAlerts(String environment, String cluster) {
    return queries
        .getJdbcOperations()
        .query(
            CURRENT,
            (row, index) ->
                new ActiveAlert(
                    row.getString("id"),
                    row.getString("incident_id"),
                    row.getString("signal_key"),
                    row.getString("service"),
                    row.getString("alert_name"),
                    row.getTimestamp("occurred_at").toInstant(),
                    row.getString("rule_snapshot_json")),
            AlertEventStatus.FIRING.name(),
            environment,
            cluster);
  }

  public boolean activePairExists(String left, String right) {
    return !queries
        .getJdbcOperations()
        .queryForList(
            "SELECT id FROM incident_relation WHERE left_incident_id=? AND right_incident_id=? AND active_slot=1",
            String.class,
            left,
            right)
        .isEmpty();
  }

  public boolean automaticRelationExists(String dependentEvent) {
    return !queries
        .getJdbcOperations()
        .queryForList(
            "SELECT relation_id FROM incident_auto_relation WHERE dependent_event_id=?",
            String.class,
            dependentEvent)
        .isEmpty();
  }

  public boolean activeRelation(String id) {
    return !queries
        .getJdbcOperations()
        .queryForList(
            "SELECT id FROM incident_relation WHERE id=? AND active_slot=1", String.class, id)
        .isEmpty();
  }

  public void insertAutomaticRelation(
      String id,
      ActiveAlert primary,
      ActiveAlert dependent,
      Rule rule,
      long deltaMillis,
      String snapshot) {
    var values =
        new MapSqlParameterSource()
            .addValue("id", id)
            .addValue("primaryIncident", primary.incident())
            .addValue("dependentIncident", dependent.incident())
            .addValue("primaryEvent", primary.id())
            .addValue("dependentEvent", dependent.id())
            .addValue("primarySignal", primary.signal())
            .addValue("dependentSignal", dependent.signal())
            .addValue("ruleId", rule.id())
            .addValue("ruleVersion", rule.version())
            .addValue("deltaMillis", deltaMillis)
            .addValue("snapshot", snapshot);
    queries.update(
        """
        INSERT INTO incident_auto_relation(relation_id,primary_incident_id,dependent_incident_id,primary_event_id,
          dependent_event_id,primary_signal_key,dependent_signal_key,rule_id,rule_version,delta_millis,match_json)
        VALUES(:id,:primaryIncident,:dependentIncident,:primaryEvent,:dependentEvent,:primarySignal,
          :dependentSignal,:ruleId,:ruleVersion,:deltaMillis,:snapshot)
        """,
        values);
  }

  public record RelationRow(
      String id,
      String primaryIncident,
      String dependentIncident,
      String primarySignal,
      String dependentSignal,
      long deltaMillis,
      String snapshot) {}

  private RelationRow relation(ResultSet row, int index) throws SQLException {
    return new RelationRow(
        row.getString("relation_id"),
        row.getString("primary_incident_id"),
        row.getString("dependent_incident_id"),
        row.getString("primary_signal_key"),
        row.getString("dependent_signal_key"),
        row.getLong("delta_millis"),
        row.getString("match_json"));
  }

  public RelationRow automaticRelation(String id) {
    var rows =
        queries
            .getJdbcOperations()
            .query("SELECT * FROM incident_auto_relation WHERE relation_id=?", this::relation, id);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  public List<RelationRow> activeAutomaticRelations(String incident) {
    return queries
        .getJdbcOperations()
        .query(
            "SELECT a.* FROM incident_auto_relation a JOIN incident_relation r ON r.id=a.relation_id"
                + " WHERE a.dependent_incident_id=? AND r.active_slot=1 ORDER BY a.relation_id",
            this::relation,
            incident);
  }

  public List<Silence> silences() {
    return List.copyOf(
        queries
            .getJdbcOperations()
            .query(
                "SELECT * FROM maintenance_silence ORDER BY created_at DESC,id",
                (row, index) -> silence(row, index)));
  }

  public Silence silence(String id) {
    var rows =
        queries
            .getJdbcOperations()
            .query(
                "SELECT * FROM maintenance_silence WHERE id=?",
                (row, index) -> silence(row, index),
                id);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  private Silence silence(ResultSet row, int index) throws SQLException {
    Timestamp cancelled = row.getTimestamp("cancelled_at");
    return new Silence(
        row.getString("id"),
        row.getString("service"),
        row.getString("environment"),
        row.getString("cluster_name"),
        row.getString("alert_name"),
        windowTime(row, "starts_at"),
        windowTime(row, "ends_at"),
        row.getString("reason"),
        row.getLong("version"),
        row.getString("created_by"),
        row.getTimestamp("created_at").toInstant(),
        row.getString("cancelled_by"),
        cancelled == null ? null : cancelled.toInstant(),
        row.getString("cancel_reason"));
  }

  private static LocalDateTime utc(Instant instant) {
    return LocalDateTime.ofInstant(instant.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
  }

  private static Instant windowTime(ResultSet row, String column) throws SQLException {
    return row.getObject(column, LocalDateTime.class).toInstant(ZoneOffset.UTC);
  }

  public List<Active> activeSilences(String incidentId, Instant now) {
    var instant = utc(now);
    return List.copyOf(
        queries
            .getJdbcOperations()
            .query(
                """
        SELECT m.id,m.reason,m.ends_at
        FROM maintenance_silence m
        WHERE m.cancelled_at IS NULL AND m.starts_at<=? AND m.ends_at>?
          AND EXISTS (
            SELECT 1
            FROM alert_signal s
            JOIN alert_event e ON e.signal_key=s.signal_key
              AND e.occurred_at=s.latest_occurred_at AND e.status=s.latest_status
            JOIN incident_alert_rel r ON r.event_id=e.id AND r.incident_id=s.incident_id
            WHERE s.incident_id=? AND s.latest_status=?
              AND e.service=m.service AND e.environment=m.environment
              AND e.cluster_name=m.cluster_name
              AND CHAR_LENGTH(e.cluster_name)=CHAR_LENGTH(m.cluster_name)
              AND (m.alert_name IS NULL OR (e.alert_name=m.alert_name
                AND CHAR_LENGTH(e.alert_name)=CHAR_LENGTH(m.alert_name)))
          )
        ORDER BY m.ends_at,m.id
        """,
                (row, index) ->
                    new Active(
                        row.getString("id"), row.getString("reason"), windowTime(row, "ends_at")),
                instant,
                instant,
                incidentId,
                AlertEventStatus.FIRING.name()));
  }

  public void insertSilence(
      String id,
      String service,
      String environment,
      String cluster,
      String alertName,
      Instant start,
      Instant end,
      String reason,
      String actor,
      Instant now) {
    queries.update(
        """
        INSERT INTO maintenance_silence(
          id,service,environment,cluster_name,alert_name,starts_at,ends_at,reason,version,created_by,created_at)
        VALUES(:id,:service,:environment,:cluster,:alert,:start,:end,:reason,1,:actor,:createdAt)
        """,
        new MapSqlParameterSource()
            .addValue("id", id)
            .addValue("service", service)
            .addValue("environment", environment)
            .addValue("cluster", cluster)
            .addValue("alert", alertName)
            .addValue("start", utc(start))
            .addValue("end", utc(end))
            .addValue("reason", reason)
            .addValue("actor", actor)
            .addValue("createdAt", Timestamp.from(now)));
  }

  public void cancelSilence(String id, String actor, String reason, Instant now) {
    queries.update(
        """
        UPDATE maintenance_silence
        SET version=version+1,cancelled_by=:actor,cancelled_at=:cancelledAt,cancel_reason=:reason
        WHERE id=:id
        """,
        new MapSqlParameterSource()
            .addValue("actor", actor)
            .addValue("cancelledAt", Timestamp.from(now))
            .addValue("reason", reason)
            .addValue("id", id));
  }

  public Instant databaseNow() {
    return SqlDialect.databaseNow(queries.getJdbcTemplate());
  }

  public record ObservedTask(TaskState state, Instant now) {}

  private TaskState task(ResultSet row, int index) throws SQLException {
    return new TaskState(
        row.getString("id"),
        row.getString("incident_id"),
        row.getString("kind"),
        row.getString("status"),
        row.getString("last_error"));
  }

  public List<TaskState> lockSuppressed(String cursor, int limit) {
    return queries
        .getJdbcOperations()
        .query(
            "SELECT id,incident_id,kind,status,last_error FROM notification_task"
                + " WHERE status=? AND last_error IN ('POLICY_DEPENDENCY','POLICY_MAINTENANCE')"
                + " AND id>? ORDER BY id LIMIT ? FOR UPDATE",
            this::task,
            NotificationStatus.SUPPRESSED.name(),
            cursor,
            limit);
  }

  public List<ObservedTask> lockAffectedTasks(String incident) {
    return queries
        .getJdbcOperations()
        .query(
            ACTIVE_TASKS_SQL,
            (row, index) ->
                new ObservedTask(task(row, index), row.getTimestamp("policy_now").toInstant()),
            incident,
            incident,
            NotificationStatus.PENDING.name(),
            NotificationStatus.SUPPRESSED.name());
  }

  public boolean releasedBeforeClaim(String taskId) {
    return !queries
        .getJdbcOperations()
        .queryForList(
            "SELECT id FROM notification_policy_audit WHERE task_id=? AND reason_code='POLICY_RELEASED' LIMIT 1",
            String.class,
            taskId)
        .isEmpty();
  }

  public boolean stillFiring(String incident) {
    return !queries
        .getJdbcOperations()
        .queryForList(
            "SELECT s.signal_key FROM alert_signal s JOIN incident i ON i.id=s.incident_id"
                + " WHERE s.incident_id=? AND s.latest_status=? AND i.status NOT IN ('RESOLVED','CLOSED') LIMIT 1",
            String.class,
            incident,
            AlertEventStatus.FIRING.name())
        .isEmpty();
  }

  public void recordTransition(
      String id,
      NotificationStatus before,
      NotificationStatus after,
      String reason,
      String ref,
      Instant now) {
    queries.update(
        """
        INSERT INTO notification_policy_audit(id,task_id,previous_status,new_status,reason_code,reason_ref,occurred_at)
        VALUES(:id,:taskId,:before,:after,:reason,:ref,:now)
        """,
        new MapSqlParameterSource()
            .addValue("id", UUID.randomUUID().toString())
            .addValue("taskId", id)
            .addValue("before", before.name())
            .addValue("after", after.name())
            .addValue("reason", reason)
            .addValue("ref", ref)
            .addValue("now", Timestamp.from(now)));
  }
}

