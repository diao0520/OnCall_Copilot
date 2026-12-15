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

import io.oncall.alert.policy.AutomaticRelationIncidentWrites;
import io.oncall.alert.security.ScopeAccess;
import io.oncall.alert.incident.IncidentStatus;
import io.oncall.alert.incident.IncidentStatus.Transition;
import io.oncall.alert.platform.CapacityStages;
import io.oncall.alert.platform.SqlDialect;
import io.oncall.common.BusinessException;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class IncidentRepository implements AutomaticRelationIncidentWrites {
  public static final RowMapper<IncidentView> MAPPER =
      (rs, n) ->
          new IncidentView(
              rs.getString("id"),
              rs.getString("title"),
              rs.getString("severity"),
              rs.getString("status"),
              rs.getString("service"),
              rs.getString("environment"),
              rs.getString("cluster_name"),
              rs.getString("namespace_name"),
              rs.getInt("alert_count"),
              rs.getLong("version"),
              rs.getString("assignee_id"),
              rs.getTimestamp("first_occurred_at").toInstant(),
              rs.getTimestamp("last_observed_at").toInstant());
  private final ScopeAccess access;
  private final NamedParameterJdbcTemplate writes;

  public IncidentRepository(JdbcTemplate jdbc, ScopeAccess access) {
    this.writes = new NamedParameterJdbcTemplate(jdbc);
    this.access = access;
  }

  public IncidentView get(String id, Authentication auth) {
    return authorizedView(id, auth, false);
  }

  IncidentView getForUpdate(String id, Authentication auth) {
    return authorizedView(id, auth, true);
  }

  private IncidentView authorizedView(String id, Authentication auth, boolean forUpdate) {
    var rows =
        writes
            .getJdbcOperations()
            .query(
                "SELECT * FROM incident WHERE id=?" + (forUpdate ? SqlDialect.rowLock(false) : ""),
                MAPPER,
                id);
    if (rows.isEmpty()) throw new BusinessException(404, "INCIDENT_NOT_FOUND", "事件不存在");
    IncidentView incident = rows.getFirst();
    access.require(auth, incident.service(), incident.environment());
    return incident;
  }

  public record Page(List<IncidentView> items, long total, int page, int size) {}

  public Page list(
      int page, int size, String status, String environment, String service, Authentication auth) {
    List<Object> args = new ArrayList<>();
    StringBuilder where = new StringBuilder(" WHERE 1=1");
    appendScope(where, args, "", auth);
    appendFilter(where, args, "status", status);
    appendFilter(where, args, "environment", environment);
    appendFilter(where, args, "service", service);
    Long total =
        writes
            .getJdbcOperations()
            .queryForObject("SELECT COUNT(*) FROM incident" + where, Long.class, args.toArray());
    List<Object> paged = new ArrayList<>(args);
    paged.add(size);
    paged.add((long) (page - 1) * size);
    var items =
        writes
            .getJdbcOperations()
            .query(
                "SELECT * FROM incident"
                    + where
                    + " ORDER BY last_observed_at DESC,id"
                    + SqlDialect.PAGE_LIMIT_OFFSET,
                MAPPER,
                paged.toArray());
    return new Page(List.copyOf(items), total == null ? 0 : total, page, size);
  }

  private void appendFilter(StringBuilder sql, List<Object> args, String column, String value) {
    if (value != null && !value.isBlank()) {
      sql.append(" AND ").append(column).append("=?");
      args.add(value);
    }
  }

  private void appendSet(StringBuilder sql, List<Object> args, String column, Set<String> values) {
    if (values.isEmpty()) {
      sql.append(" AND 1=0");
      return;
    }
    sql.append(" AND ")
        .append(column)
        .append(" IN (")
        .append(String.join(",", Collections.nCopies(values.size(), "?")))
        .append(")");
    args.addAll(values);
  }

  void appendScope(StringBuilder sql, List<Object> args, String prefix, Authentication auth) {
    if (!access.admin(auth)) {
      appendSet(sql, args, prefix + "service", access.services(auth));
      appendSet(sql, args, prefix + "environment", access.environments(auth));
    }
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public int writeTransition(
      IncidentView incident,
      Transition action,
      String assignee,
      Timestamp acknowledgedAt,
      long expectedVersion) {
    if (!action.manual() || !action.allows(incident.status())) return 0;
    return writes.update(
        "UPDATE incident SET status=:status,version=version+1,assignee_id=:assignee,acknowledged_at=COALESCE(acknowledged_at,:acknowledgedAt) WHERE id=:id AND version=:version AND status=:source",
        new MapSqlParameterSource("status", action.target().name())
            .addValue("source", incident.status())
            .addValue("assignee", assignee)
            .addValue("acknowledgedAt", acknowledgedAt)
            .addValue("id", incident.incidentId())
            .addValue("version", expectedVersion));
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public boolean acknowledgeForPrimaryTicket(
      IncidentView incident, String assigneeId, Timestamp acknowledgedAt) {
    String status =
        Transition.ACKNOWLEDGE.allows(incident.status())
            ? IncidentStatus.ACKNOWLEDGED.name()
            : incident.status();
    return writes.update(
            "UPDATE incident SET status=:status,assignee_id=COALESCE(assignee_id,:assignee),acknowledged_at=COALESCE(acknowledged_at,:acknowledgedAt),version=version+1 WHERE id=:id AND version=:expectedVersion AND status=:source",
            new MapSqlParameterSource("status", status)
                .addValue("source", incident.status())
                .addValue("assignee", assigneeId)
                .addValue("acknowledgedAt", acknowledgedAt)
                .addValue("id", incident.incidentId())
                .addValue("expectedVersion", incident.version()))
        == 1;
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void recordRecoveryOutcome(
      IncidentView incident,
      Transition action,
      Timestamp resolvedAt,
      Timestamp closedAt,
      String customerImpact) {
    if (action.manual()
        || action == Transition.REOPEN_ON_FIRING
        || !action.allows(incident.status()))
      throw new BusinessException(409, "TRANSITION_NOT_ALLOWED", "当前状态不允许此操作");
    int changed =
        writes.update(
            """
        UPDATE incident SET status=:status,version=version+1,resolved_at=:resolvedAt,
            closed_at=:closedAt,customer_impact=:impact
        WHERE id=:id AND version=:version AND status=:source
        """,
            new MapSqlParameterSource("status", action.target().name())
                .addValue("resolvedAt", resolvedAt)
                .addValue("closedAt", closedAt)
                .addValue("impact", customerImpact)
                .addValue("id", incident.incidentId())
                .addValue("version", incident.version())
                .addValue("source", incident.status()));
    if (changed != 1) throw new BusinessException(409, "INCIDENT_VERSION_CONFLICT", "事件已更新，请刷新后操作");
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void releaseActiveGroup(String id) {
    writes.getJdbcOperations().update("DELETE FROM active_incident_group WHERE incident_id=?", id);
  }

  @Transactional(propagation = Propagation.MANDATORY)
  @Override
  public void insertAutomaticRelation(String id, String left, String right) {
    writes
        .getJdbcOperations()
        .update(
            "INSERT INTO incident_relation(id,left_incident_id,right_incident_id,relation_type,active_slot,create_reason,created_by,created_at)"
                + " VALUES(?,?,?,'RELATED',1,?,'system',?)",
            id,
            left,
            right,
            "依赖规则匹配；主故障待人工确认",
            Timestamp.from(java.time.Instant.now()));
  }

  public void timeline(String id, String type, String summary, String actor) {
    timeline(id, type, summary, actor, null);
  }

  @Override
  public void timeline(String id, String type, String summary, String actor, String relationId) {
    writes.update(
        """
        INSERT INTO incident_timeline(id,incident_id,event_type,summary,actor_id,occurred_at,relation_id)
        VALUES(:id,:incident,:eventType,:summary,:actor,:occurredAt,:relation)
        """,
        new MapSqlParameterSource("id", UUID.randomUUID().toString())
            .addValue("incident", id)
            .addValue("eventType", type)
            .addValue("summary", summary)
            .addValue("actor", actor)
            .addValue("occurredAt", Timestamp.from(Instant.now()))
            .addValue("relation", relationId));
  }

  public record Timeline(
      String id, String eventType, String summary, String actorId, Instant occurredAt) {}

  List<Timeline> timeline(String id, Authentication auth) {
    var incident = get(id, auth);
    var arguments = new ArrayList<Object>(List.of(incident.incidentId()));
    var sql =
        new StringBuilder(
            "SELECT entry.* FROM incident_timeline entry"
                + " LEFT JOIN incident_relation relation ON relation.id=entry.relation_id"
                + " AND (relation.left_incident_id=entry.incident_id OR relation.right_incident_id=entry.incident_id)"
                + " LEFT JOIN incident peer ON peer.id=CASE"
                + " WHEN relation.left_incident_id=entry.incident_id THEN relation.right_incident_id"
                + " ELSE relation.left_incident_id END"
                + " WHERE entry.incident_id=? AND (entry.relation_id IS NULL OR (peer.id IS NOT NULL");
    appendScope(sql, arguments, "peer.", auth);
    sql.append(")) ORDER BY entry.sequence_id LIMIT 500");
    return writes
        .getJdbcOperations()
        .query(
            sql.toString(),
            (r, n) ->
                new Timeline(
                    r.getString("id"),
                    r.getString("event_type"),
                    r.getString("summary"),
                    r.getString("actor_id"),
                    r.getTimestamp("occurred_at").toInstant()),
            arguments.toArray());
  }

  public record Alert(
      String eventId,
      String sourceEventId,
      String status,
      String severity,
      String instance,
      Instant occurredAt) {}

  List<Alert> alerts(String id, Authentication auth) {
    get(id, auth);
    return writes
        .getJdbcOperations()
        .query(
            "SELECT e.* FROM alert_event e JOIN incident_alert_rel rel ON rel.event_id=e.id WHERE rel.incident_id=? ORDER BY e.received_at,e.id LIMIT 500",
            (r, n) ->
                new Alert(
                    r.getString("id"),
                    r.getString("source_event_id"),
                    r.getString("status"),
                    r.getString("severity"),
                    r.getString("instance"),
                    r.getTimestamp("occurred_at").toInstant()),
            id);
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void recordAlertSignal(
      String key, String status, Instant occurred, String incidentId, boolean first) {
    var values =
        new MapSqlParameterSource("key", key)
            .addValue("status", status)
            .addValue("occurredAt", Timestamp.from(occurred))
            .addValue("incident", incidentId);
    if (first) {
      writes.update(
          """
          INSERT INTO alert_signal(signal_key,latest_status,latest_occurred_at,incident_id)
          VALUES(:key,:status,:occurredAt,:incident)
          """,
          values);
    } else {
      writes.update(
          """
          UPDATE alert_signal SET latest_status=:status,latest_occurred_at=:occurredAt,
              incident_id=:incident WHERE signal_key=:key
          """,
          values);
    }
  }

  record AggregationEvent(
      String id,
      String signal,
      String group,
      String status,
      Instant occurredAt,
      String title,
      String severity,
      String service,
      String environment,
      String cluster,
      String namespace) {}

  record SignalView(String incidentId, String status, Instant occurredAt) {}

  record ClosedIncident(String id, Instant closedAt) {}

  record AggregationState(
      String status, String severity, int count, Instant firstOccurredAt, Instant lastObservedAt) {}

  boolean hasAlertRelation(String eventId) {
    return !writes
        .getJdbcOperations()
        .queryForList(
            "SELECT event_id FROM incident_alert_rel WHERE event_id=?", String.class, eventId)
        .isEmpty();
  }

  AggregationEvent alertForAggregation(String eventId) {
    return writes
        .getJdbcOperations()
        .queryForObject(
            "SELECT id,signal_key,group_key,status,occurred_at,title,severity,service,environment,cluster_name,namespace_name FROM alert_event WHERE id=?",
            (row, index) ->
                new AggregationEvent(
                    row.getString(1),
                    row.getString(2),
                    row.getString(3),
                    row.getString(4),
                    row.getTimestamp(5).toInstant(),
                    row.getString(6),
                    row.getString(7),
                    row.getString(8),
                    row.getString(9),
                    row.getString(10),
                    row.getString(11)),
            eventId);
  }

  SignalView signal(String key) {
    return writes
        .getJdbcOperations()
        .query(
            "SELECT incident_id,latest_status,latest_occurred_at FROM alert_signal WHERE signal_key=?",
            (row, index) ->
                new SignalView(row.getString(1), row.getString(2), row.getTimestamp(3).toInstant()),
            key)
        .stream()
        .findFirst()
        .orElse(null);
  }

  String lockStatus(String id) {
    return writes
        .getJdbcOperations()
        .queryForObject(
            "SELECT status FROM incident WHERE id=?" + SqlDialect.rowLock(false), String.class, id);
  }

  String activeIncidentId(String group) {
    return writes
        .getJdbcOperations()
        .queryForList(
            "SELECT incident_id FROM active_incident_group WHERE group_key=?", String.class, group)
        .stream()
        .findFirst()
        .orElse(null);
  }

  void releaseGroup(String group, String incidentId) {
    writes
        .getJdbcOperations()
        .update(
            "DELETE FROM active_incident_group WHERE group_key=? AND incident_id=?",
            group,
            incidentId);
  }

  ClosedIncident lastClosed(String group) {
    return writes
        .getJdbcOperations()
        .query(
            "SELECT id,closed_at FROM incident WHERE group_key=? AND status=? ORDER BY closed_at DESC,id DESC LIMIT 1",
            (row, index) -> {
              var closed = row.getTimestamp(2);
              return new ClosedIncident(
                  row.getString(1), closed == null ? null : closed.toInstant());
            },
            group,
            IncidentStatus.CLOSED.name())
        .stream()
        .findFirst()
        .orElse(null);
  }

  void insertFromAlert(String id, AggregationEvent alert) {
    writes.update(
        """
        INSERT INTO incident(id,group_key,title,severity,status,service,environment,cluster_name,namespace_name,first_occurred_at,last_observed_at)
        VALUES(:id,:group,:title,:severity,:status,:service,:environment,:cluster,:namespace,:occurred,:occurred)
        """,
        new MapSqlParameterSource("id", id)
            .addValue("group", alert.group())
            .addValue("title", alert.title())
            .addValue("severity", alert.severity())
            .addValue("status", IncidentStatus.OPEN.name())
            .addValue("service", alert.service())
            .addValue("environment", alert.environment())
            .addValue("cluster", alert.cluster())
            .addValue("namespace", alert.namespace())
            .addValue("occurred", Timestamp.from(alert.occurredAt())));
  }

  void setRecurrence(String id, String previous) {
    writes
        .getJdbcOperations()
        .update("UPDATE incident SET recurrence_of=? WHERE id=?", previous, id);
  }

  void reserveGroup(String group, String id) {
    writes
        .getJdbcOperations()
        .update("INSERT INTO active_incident_group(group_key,incident_id) VALUES(?,?)", group, id);
  }

  AggregationState lockAggregationState(String id) {
    return writes
        .getJdbcOperations()
        .queryForObject(
            "SELECT status,severity,alert_count,first_occurred_at,last_observed_at FROM incident WHERE id=?"
                + SqlDialect.rowLock(false),
            (row, index) ->
                new AggregationState(
                    row.getString(1),
                    row.getString(2),
                    row.getInt(3),
                    row.getTimestamp(4).toInstant(),
                    row.getTimestamp(5).toInstant()),
            id);
  }

  void reopenForInvestigation(String id) {
    writes
        .getJdbcOperations()
        .update(
            "UPDATE incident SET status=?,resolved_at=NULL,version=version+1 WHERE id=? AND status=?",
            Transition.REOPEN_ON_FIRING.target().name(),
            id,
            IncidentStatus.RESOLVED.name());
  }

  void addAlertRelation(String id, String eventId) {
    writes
        .getJdbcOperations()
        .update("INSERT INTO incident_alert_rel(incident_id,event_id) VALUES(?,?)", id, eventId);
  }

  void markAlertSeveritySource(String id) {
    writes.getJdbcOperations().update("UPDATE incident SET severity_source='ALERT' WHERE id=?", id);
  }

  void observeAlert(String id, int beforeCount, String severity, Instant first, Instant last) {
    writes.update(
        "UPDATE incident SET alert_count=alert_count+1,version=version+:versionDelta,severity=:severity,first_occurred_at=:first,last_observed_at=:last WHERE id=:id",
        new MapSqlParameterSource("id", id)
            .addValue("versionDelta", beforeCount == 0 ? 0 : 1)
            .addValue("severity", severity)
            .addValue("first", Timestamp.from(first))
            .addValue("last", Timestamp.from(last)));
  }

  private IncidentNotes.Note mapNote(java.sql.ResultSet r, int n) throws java.sql.SQLException {
    return new IncidentNotes.Note(
        r.getString("id"),
        r.getString("incident_id"),
        r.getString("body"),
        r.getString("actor_id"),
        r.getTimestamp("created_at").toInstant(),
        r.getString("correction_of"),
        r.getString("reason"));
  }

  record ExistingNote(String hash, IncidentNotes.Note note) {}

  IncidentNotes.Page notes(String id, int page, int size) {
    long total =
        writes
            .getJdbcOperations()
            .queryForObject(
                "SELECT COUNT(*) FROM incident_note WHERE incident_id=?", Long.class, id);
    var items =
        writes
            .getJdbcOperations()
            .query(
                "SELECT * FROM incident_note WHERE incident_id=? ORDER BY created_at DESC,id DESC"
                    + SqlDialect.PAGE_LIMIT_OFFSET,
                this::mapNote,
                id,
                size,
                (long) (page - 1) * size);
    return new IncidentNotes.Page(List.copyOf(items), total, page, size);
  }

  ExistingNote noteByRequest(String key) {
    return writes
        .getJdbcOperations()
        .query(
            "SELECT * FROM incident_note WHERE request_key=?",
            (row, index) -> new ExistingNote(row.getString("payload_hash"), mapNote(row, index)),
            key)
        .stream()
        .findFirst()
        .orElse(null);
  }

  boolean noteExists(String note, String incident) {
    return !writes
        .getJdbcOperations()
        .queryForList(
            "SELECT id FROM incident_note WHERE id=? AND incident_id=?",
            String.class,
            note,
            incident)
        .isEmpty();
  }

  void insertNote(
      String id,
      String incident,
      String body,
      String actor,
      Instant at,
      String correction,
      String reason,
      String requestKey,
      String hash) {
    writes.update(
        """
        INSERT INTO incident_note(id,incident_id,body,actor_id,created_at,correction_of,reason,request_key,payload_hash)
        VALUES(:id,:incident,:body,:actor,:at,:correction,:reason,:requestKey,:hash)
        """,
        new MapSqlParameterSource("id", id)
            .addValue("incident", incident)
            .addValue("body", body)
            .addValue("actor", actor)
            .addValue("at", Timestamp.from(at))
            .addValue("correction", correction)
            .addValue("reason", reason)
            .addValue("requestKey", requestKey)
            .addValue("hash", hash));
  }

  IncidentNotes.Note note(String id) {
    return writes
        .getJdbcOperations()
        .queryForObject("SELECT * FROM incident_note WHERE id=?", this::mapNote, id);
  }

  private static final String RELATION_JOIN =
      " FROM incident_relation r JOIN incident peer ON peer.id=CASE WHEN r.left_incident_id=?"
          + " THEN r.right_incident_id ELSE r.left_incident_id END"
          + " WHERE (r.left_incident_id=? OR r.right_incident_id=?)";
  private static final String RELATION_SELECT = "SELECT peer.*,r.*,r.id AS relation_id";

  record RelationReceipt(String relationId, String hash) {}

  List<RelationReceipt> relationReceipts(String key) {
    return writes
        .getJdbcOperations()
        .query(
            "SELECT relation_id,payload_hash FROM incident_relation_request WHERE request_key=?",
            (row, index) ->
                new RelationReceipt(row.getString("relation_id"), row.getString("payload_hash")),
            key);
  }

  List<String> activeRelations(String left, String right) {
    return writes
        .getJdbcOperations()
        .queryForList(
            "SELECT id FROM incident_relation WHERE left_incident_id=? AND right_incident_id=? AND active_slot=1",
            String.class,
            left,
            right);
  }

  void insertRelated(String relationId, String left, String right, String reason, String actor) {
    writes
        .getJdbcOperations()
        .update(
            "INSERT INTO incident_relation(id,left_incident_id,right_incident_id,relation_type,active_slot,create_reason,created_by,created_at)"
                + " VALUES(?,?,?,'RELATED',1,?,?,?)",
            relationId,
            left,
            right,
            reason,
            actor,
            Timestamp.from(Instant.now()));
  }

  void rememberRelation(String key, String hash, String relationId) {
    writes.update(
        "INSERT INTO incident_relation_request(request_key,payload_hash,relation_id) VALUES(:key,:hash,:relation)",
        Map.of("key", key, "hash", hash, "relation", relationId));
  }

  void unlinkRelation(String relationId, String reason, String actor) {
    writes.update(
        """
        UPDATE incident_relation SET active_slot=NULL,unlink_reason=:reason,
            unlinked_by=:actor,unlinked_at=:at WHERE id=:id AND active_slot=1
        """,
        Map.of(
            "id",
            relationId,
            "reason",
            reason,
            "actor",
            actor,
            "at",
            Timestamp.from(Instant.now())));
  }

  boolean lockRelationPeer(String id) {
    return !writes
        .getJdbcOperations()
        .queryForList(
            "SELECT id FROM incident WHERE id=?" + SqlDialect.rowLock(false), String.class, id)
        .isEmpty();
  }

  IncidentRelations.Page relations(
      String id, boolean history, int page, int size, Authentication auth) {
    var args = new ArrayList<Object>(List.of(id, id, id));
    var sql = new StringBuilder(RELATION_JOIN);
    if (!history) sql.append(" AND r.active_slot=1");
    appendScope(sql, args, "peer.", auth);
    long total =
        writes
            .getJdbcOperations()
            .queryForObject("SELECT COUNT(*)" + sql, Long.class, args.toArray());
    args.add(size);
    args.add((long) (page - 1) * size);
    var items =
        writes
            .getJdbcOperations()
            .query(
                RELATION_SELECT
                    + sql
                    + " ORDER BY r.created_at DESC,r.id DESC"
                    + SqlDialect.PAGE_LIMIT_OFFSET,
                this::mapRelation,
                args.toArray());
    return new IncidentRelations.Page(List.copyOf(items), total, page, size);
  }

  List<IncidentRelations.Relation> relationDetails(
      String id, String relationId, Authentication auth) {
    var args = new ArrayList<Object>(List.of(id, id, id, relationId));
    var sql = new StringBuilder(RELATION_SELECT + RELATION_JOIN + " AND r.id=?");
    appendScope(sql, args, "peer.", auth);
    return writes.getJdbcOperations().query(sql.toString(), this::mapRelation, args.toArray());
  }

  private IncidentRelations.Relation mapRelation(ResultSet row, int index) throws SQLException {
    Timestamp unlinked = row.getTimestamp("unlinked_at");
    return new IncidentRelations.Relation(
        row.getString("relation_id"),
        row.getString("relation_type"),
        IncidentRepository.MAPPER.mapRow(row, index),
        row.getString("create_reason"),
        row.getString("created_by"),
        row.getTimestamp("created_at").toInstant(),
        row.getString("unlink_reason"),
        row.getString("unlinked_by"),
        unlinked == null ? null : unlinked.toInstant(),
        null);
  }

  List<OwnerRouting.Route> ownerRoutes() {
    return writes
        .getJdbcOperations()
        .query(
            "SELECT * FROM owner_route ORDER BY service,environment",
            (r, n) ->
                new OwnerRouting.Route(
                    r.getString("id"),
                    r.getString("service"),
                    r.getString("environment"),
                    r.getString("owner_id"),
                    r.getString("owner_team"),
                    r.getBoolean("enabled"),
                    r.getLong("version")));
  }

  void lockRouteManagement() {
    writes
        .getJdbcOperations()
        .queryForObject("SELECT id FROM dispatcher_lock WHERE id=1 FOR UPDATE", Integer.class);
  }

  boolean lockOwnerRoute(String id) {
    return !writes
        .getJdbcOperations()
        .queryForList("SELECT version FROM owner_route WHERE id=? FOR UPDATE", id)
        .isEmpty();
  }

  void insertOwnerRoute(String id, OwnerRouting.SaveRoute command, String actor) {
    writes
        .getJdbcOperations()
        .update(
            "INSERT INTO owner_route(id,service,environment,owner_id,owner_team,enabled,version,updated_by,updated_at) VALUES(?,?,?,?,?,?,1,?,?)",
            id,
            command.service(),
            command.environment(),
            command.ownerId(),
            command.ownerTeam(),
            command.enabled(),
            actor,
            Timestamp.from(Instant.now()));
  }

  int updateOwnerRoute(String id, OwnerRouting.SaveRoute command, String actor, long version) {
    return writes
        .getJdbcOperations()
        .update(
            "UPDATE owner_route SET service=?,environment=?,owner_id=?,owner_team=?,enabled=?,version=version+1,updated_by=?,updated_at=? WHERE id=? AND version=?",
            command.service(),
            command.environment(),
            command.ownerId(),
            command.ownerTeam(),
            command.enabled(),
            actor,
            Timestamp.from(Instant.now()),
            id,
            version);
  }

  void ownerRouteHistory(String id, OwnerRouting.SaveRoute command, String actor, long version) {
    writes
        .getJdbcOperations()
        .update(
            "INSERT INTO owner_route_history(id,route_id,version,service,environment,owner_id,owner_team,enabled,actor_id,created_at) VALUES(?,?,?,?,?,?,?,?,?,?)",
            UUID.randomUUID().toString(),
            id,
            version,
            command.service(),
            command.environment(),
            command.ownerId(),
            command.ownerTeam(),
            command.enabled(),
            actor,
            Timestamp.from(Instant.now()));
  }

  OwnerRouting.Owner ownerDetails(String id) {
    return writes
        .getJdbcOperations()
        .queryForObject(
            "SELECT owner_id,owner_team,severity_source FROM incident WHERE id=?",
            (r, n) -> new OwnerRouting.Owner(r.getString(1), r.getString(2), r.getString(3)),
            id);
  }

  OwnerRouting.Route routeFor(String service, String environment) {
    return writes
        .getJdbcOperations()
        .query(
            "SELECT id,service,environment,owner_id,owner_team,enabled,version FROM owner_route WHERE service=? AND environment=? AND enabled=TRUE",
            (r, n) ->
                new OwnerRouting.Route(
                    r.getString(1),
                    r.getString(2),
                    r.getString(3),
                    r.getString(4),
                    r.getString(5),
                    r.getBoolean(6),
                    r.getLong(7)),
            service,
            environment)
        .stream()
        .findFirst()
        .orElse(null);
  }

  void assignOwner(String id, String owner, String ownerTeam) {
    writes.update(
        "UPDATE incident SET owner_id=:owner,owner_team=:team WHERE id=:id",
        new MapSqlParameterSource("id", id).addValue("owner", owner).addValue("team", ownerTeam));
  }

  boolean escalateSeverity(String id, String severity, long version) {
    return writes.update(
            "UPDATE incident SET severity=:severity,severity_source='MANUAL',version=version+1 WHERE id=:id AND version=:version",
            new MapSqlParameterSource("id", id)
                .addValue("severity", severity)
                .addValue("version", version))
        == 1;
  }

  public boolean enterAggregation(int lockWaitSeconds) {
    boolean mysql =
        Boolean.TRUE.equals(
            writes
                .getJdbcOperations()
                .execute(
                    (ConnectionCallback<Boolean>)
                        connection -> {
                          if (!SqlDialect.isMySql(connection)) return false;
                          SqlDialect.setMysqlLockWait(connection, lockWaitSeconds);
                          return true;
                        }));
    long started = System.nanoTime();
    writes
        .getJdbcOperations()
        .queryForObject(
            "SELECT id FROM dispatcher_lock WHERE id=1" + SqlDialect.rowLock(mysql), Integer.class);
    CapacityStages.elapsed("lock", started);
    return mysql;
  }

  public void lockAggregationGroup(
      String group, String environment, String cluster, boolean legacySignal) {
    long started = System.nanoTime();
    writes
        .getJdbcOperations()
        .queryForObject(
            "SELECT id FROM notification_policy_gate WHERE id=1"
                + SqlDialect.rowLock(!legacySignal),
            Integer.class);
    CapacityStages.elapsed("policy_lock", started);
    started = System.nanoTime();
    if (!legacySignal) lockPolicyScope(environment, cluster);
    CapacityStages.elapsed("policy_scope", started);
    started = System.nanoTime();
    lockKey("GROUP", group);
    CapacityStages.elapsed("group_lock", started);
  }

  private void lockPolicyScope(String environment, String cluster) {
    boolean coupled =
        Boolean.TRUE.equals(
            writes
                .getJdbcOperations()
                .queryForObject(
                    """
        SELECT EXISTS(
          SELECT 1 FROM dependency_rule WHERE environment=? AND cluster_name=? AND enabled=TRUE
          UNION ALL
          SELECT 1 FROM incident i JOIN incident_auto_relation a ON a.primary_incident_id=i.id
            WHERE i.environment=? AND i.cluster_name=?
        )
        """,
                    Boolean.class,
                    environment,
                    cluster,
                    environment,
                    cluster));
    if (coupled)
      writes
          .getJdbcOperations()
          .update(
              "INSERT INTO aggregation_policy_scope(environment,cluster_name) VALUES(?,?)"
                  + SqlDialect.MYSQL_DUPLICATE_KEY_UPDATE
                  + "environment=aggregation_policy_scope.environment",
              environment,
              cluster);
  }

  public void lockQuarantine(String hash) {
    lockKey("QUARANTINE", hash);
  }

  private void lockKey(String type, String key) {
    writes
        .getJdbcOperations()
        .update(
            "INSERT INTO aggregation_lock(lock_type,lock_key) VALUES(?,?)"
                + SqlDialect.MYSQL_DUPLICATE_KEY_UPDATE
                + "lock_key=aggregation_lock.lock_key",
            type,
            key);
  }
}
