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
package io.oncall.alert.tickets;

import io.oncall.alert.incident.IncidentView;
import static io.oncall.alert.tickets.TicketModels.*;

import io.oncall.alert.platform.Digests;
import io.oncall.alert.messaging.OutboxStatus;
import io.oncall.alert.messaging.TicketEvent;
import io.oncall.alert.platform.SqlDialect;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class TicketPersistence {
  private static final String READY =
      "(status=? OR (status=? AND next_attempt_at<=?)" + " OR (status=? AND lease_until<=?))";

  private final NamedParameterJdbcTemplate jdbc;

  TicketPersistence(NamedParameterJdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  record ApprovalRow(
      String id,
      String incidentId,
      String sessionId,
      String status,
      String executionStatus,
      long version,
      Long approvedVersion,
      String requestedBy,
      String approverId,
      String reason,
      String riskLevel,
      String purpose,
      long incidentVersion,
      String originalPayload,
      String approvedPayload,
      String payloadHash,
      String approvedPayloadHash,
      Instant createdAt,
      Instant expiresAt,
      Instant decidedAt,
      String workOrderId,
      String errorCode) {}

  record WorkOrderRow(
      String id,
      String incidentId,
      String approvalId,
      String orderNo,
      String title,
      String severity,
      String service,
      String environment,
      String purpose,
      String assigneeId,
      String solutionProposal,
      String status,
      long version,
      String actualActions,
      String actionResult,
      String evidence,
      Instant performedAt,
      String createdBy,
      Instant createdAt,
      Instant updatedAt) {}

  ApprovalRow approval(String id) {
    return jdbc
        .query(
            "SELECT id,incident_id,session_id,status,execution_status,version,approved_version,requested_by,approver_id,reason,risk_level,purpose,incident_version,original_payload,approved_payload,payload_hash,approved_payload_hash,created_at,expires_at,decided_at,work_order_id,error_code FROM approval_request WHERE id=:id",
            Map.of("id", id),
            (row, index) ->
                new ApprovalRow(
                    row.getString("id"),
                    row.getString("incident_id"),
                    row.getString("session_id"),
                    row.getString("status"),
                    row.getString("execution_status"),
                    row.getLong("version"),
                    row.getObject("approved_version", Long.class),
                    row.getString("requested_by"),
                    row.getString("approver_id"),
                    row.getString("reason"),
                    row.getString("risk_level"),
                    row.getString("purpose"),
                    row.getLong("incident_version"),
                    row.getString("original_payload"),
                    row.getString("approved_payload"),
                    row.getString("payload_hash"),
                    row.getString("approved_payload_hash"),
                    instant(row, "created_at"),
                    instant(row, "expires_at"),
                    instant(row, "decided_at"),
                    row.getString("work_order_id"),
                    row.getString("error_code")))
        .stream()
        .findFirst()
        .orElseThrow(() -> TicketAccess.error(404, "APPROVAL_NOT_FOUND"));
  }

  WorkOrderRow workOrder(String id) {
    return jdbc
        .query(
            "SELECT id,incident_id,approval_id,order_no,title,severity,service,environment,purpose,assignee_id,solution_proposal,status,version,actual_actions,action_result,evidence,performed_at,created_by,created_at,updated_at FROM work_order WHERE id=:id",
            Map.of("id", id),
            (row, index) ->
                new WorkOrderRow(
                    row.getString("id"),
                    row.getString("incident_id"),
                    row.getString("approval_id"),
                    row.getString("order_no"),
                    row.getString("title"),
                    row.getString("severity"),
                    row.getString("service"),
                    row.getString("environment"),
                    row.getString("purpose"),
                    row.getString("assignee_id"),
                    row.getString("solution_proposal"),
                    row.getString("status"),
                    row.getLong("version"),
                    row.getString("actual_actions"),
                    row.getString("action_result"),
                    row.getString("evidence"),
                    instant(row, "performed_at"),
                    row.getString("created_by"),
                    instant(row, "created_at"),
                    instant(row, "updated_at")))
        .stream()
        .findFirst()
        .orElseThrow(() -> TicketAccess.error(404, "WORK_ORDER_NOT_FOUND"));
  }

  private static Instant instant(ResultSet row, String column) throws SQLException {
    var timestamp = row.getTimestamp(column);
    return timestamp == null ? null : timestamp.toInstant();
  }

  List<String> expiredPendingApprovals(List<String> ids, Timestamp now) {
    return jdbc.queryForList(
        "SELECT id FROM approval_request WHERE id IN (:ids) AND status=:pending AND expires_at<=:now",
        Map.of("ids", ids, "pending", ApprovalStatus.PENDING.name(), "now", now),
        String.class);
  }

  int expireApproval(String id, Timestamp expiresAt) {
    return jdbc.update(
        """
        UPDATE approval_request SET status=:expired, version=version+1,
            error_code='APPROVAL_EXPIRED'
        WHERE id=:id AND status=:pending AND expires_at<=:expiresAt
        """,
        new MapSqlParameterSource()
            .addValue("id", id)
            .addValue("expiresAt", expiresAt)
            .addValue("expired", ApprovalStatus.EXPIRED.name())
            .addValue("pending", ApprovalStatus.PENDING.name()));
  }

  void insertApproval(
      String created,
      IncidentView inc,
      String sessionId,
      String actor,
      String risk,
      String content,
      Instant instant) {
    jdbc.update(
        """
        INSERT INTO approval_request(id, incident_id, session_id, status,
            execution_status, version, requested_by, risk_level, purpose,
            incident_version, original_payload, payload_hash, created_at, expires_at)
        VALUES (:id, :incidentId, :sessionId, :status, :executionStatus,0, :requestedBy,
            :riskLevel,'PRIMARY', :incidentVersion, :payload, :payloadHash, :createdAt,
            :expiresAt)
        """,
        new MapSqlParameterSource()
            .addValue("id", created)
            .addValue("incidentId", inc.incidentId())
            .addValue("sessionId", sessionId)
            .addValue("status", ApprovalStatus.PENDING.name())
            .addValue("executionStatus", ApprovalStatus.Execution.NOT_STARTED.name())
            .addValue("requestedBy", actor)
            .addValue("riskLevel", risk)
            .addValue("incidentVersion", inc.version())
            .addValue("payload", content)
            .addValue("payloadHash", Digests.sha256(content))
            .addValue("createdAt", Timestamp.from(instant))
            .addValue("expiresAt", Timestamp.from(instant.plusSeconds(1800))));
  }

  int saveDecision(
      String id,
      ApprovalStatus target,
      Long approvedVersion,
      String actor,
      String reason,
      String payload,
      String payloadHash,
      Timestamp decidedAt) {
    return jdbc.update(
        """
        UPDATE approval_request SET status=:status,version=version+1,
            approved_version=:approvedVersion,approver_id=:approver,reason=:reason,
            approved_payload=:payload,approved_payload_hash=:payloadHash,decided_at=:decidedAt
        WHERE id=:id AND status=:pending
        """,
        new MapSqlParameterSource("id", id)
            .addValue("pending", ApprovalStatus.PENDING.name())
            .addValue("status", target.name())
            .addValue("approvedVersion", approvedVersion)
            .addValue("approver", actor)
            .addValue("reason", reason)
            .addValue("payload", payload)
            .addValue("payloadHash", payloadHash)
            .addValue("decidedAt", decidedAt));
  }

  void insertFailedExecution(
      String approvalId, long approvedVersion, String actor, String code, Timestamp occurredAt) {
    jdbc.update(
        """
        INSERT INTO approval_execution(id, approval_id, approved_version, requested_by,
            status, error_code, occurred_at)
        VALUES (:id, :approvalId, :approvedVersion, :requestedBy, :status, :errorCode,
            :occurredAt)
        """,
        new MapSqlParameterSource()
            .addValue("id", UUID.randomUUID().toString())
            .addValue("approvalId", approvalId)
            .addValue("approvedVersion", approvedVersion)
            .addValue("requestedBy", actor)
            .addValue("status", ApprovalStatus.Execution.FAILED.name())
            .addValue("errorCode", code)
            .addValue("occurredAt", occurredAt));
  }

  void markApprovalFailed(String id, String code) {
    jdbc.update(
        """
        UPDATE approval_request SET execution_status=:status, error_code=:errorCode
        WHERE id=:id AND execution_status<>:succeeded
        """,
        new MapSqlParameterSource()
            .addValue("succeeded", ApprovalStatus.Execution.SUCCEEDED.name())
            .addValue("status", ApprovalStatus.Execution.FAILED.name())
            .addValue("errorCode", code)
            .addValue("id", id));
  }

  void insertWorkOrder(
      String id,
      IncidentView inc,
      String approvalId,
      Payload approved,
      String actor,
      Timestamp instant) {
    jdbc.update(
        """
        INSERT INTO work_order(id, incident_id, approval_id, order_no, title, severity, service,
            environment, purpose, assignee_id, solution_proposal, status, version, created_by,
            created_at, updated_at)
        VALUES (:id, :incidentId, :approvalId, :orderNo, :title, :severity, :service,
            :environment,'PRIMARY', :assigneeId, :solutionProposal, :status,0, :createdBy,
            :createdAt, :updatedAt)
        """,
        new MapSqlParameterSource()
            .addValue("id", id)
            .addValue("incidentId", inc.incidentId())
            .addValue("approvalId", approvalId)
            .addValue("orderNo", "WO-" + id)
            .addValue("title", approved.title())
            .addValue("severity", inc.severity())
            .addValue("service", inc.service())
            .addValue("environment", inc.environment())
            .addValue("assigneeId", approved.assigneeId())
            .addValue("solutionProposal", approved.solutionProposal())
            .addValue("status", WorkOrderStatus.CREATED.name())
            .addValue("createdBy", actor)
            .addValue("createdAt", instant)
            .addValue("updatedAt", instant));
  }

  void relateWorkOrder(String incidentId, String id, Timestamp instant) {
    jdbc.update(
        """
        INSERT INTO incident_ticket_rel(incident_id, work_order_id, purpose, created_at)
        VALUES (:incidentId, :workOrderId,'PRIMARY', :createdAt)
        """,
        new MapSqlParameterSource()
            .addValue("incidentId", incidentId)
            .addValue("workOrderId", id)
            .addValue("createdAt", instant));
  }

  void reserveActiveWorkOrder(String incidentId, String id) {
    jdbc.update(
        """
        INSERT INTO active_work_order(incident_id, purpose, work_order_id)
        VALUES (:incidentId,'PRIMARY', :workOrderId)
        """,
        new MapSqlParameterSource().addValue("incidentId", incidentId).addValue("workOrderId", id));
  }

  void markApprovalSucceeded(String approvalId, String id) {
    jdbc.update(
        """
        UPDATE approval_request SET execution_status=:status, work_order_id=:workOrderId,
            error_code=NULL
        WHERE id=:approvalId
        """,
        new MapSqlParameterSource()
            .addValue("workOrderId", id)
            .addValue("approvalId", approvalId)
            .addValue("status", ApprovalStatus.Execution.SUCCEEDED.name()));
  }

  void insertSuccessfulExecution(
      String approvalId, long approvedVersion, String actor, String id, Timestamp occurredAt) {
    jdbc.update(
        """
        INSERT INTO approval_execution(id, approval_id, approved_version, requested_by, status,
            work_order_id, occurred_at)
        VALUES (:id, :approvalId, :approvedVersion, :requestedBy, :status, :workOrderId,
            :occurredAt)
        """,
        new MapSqlParameterSource()
            .addValue("id", UUID.randomUUID().toString())
            .addValue("approvalId", approvalId)
            .addValue("approvedVersion", approvedVersion)
            .addValue("status", ApprovalStatus.Execution.SUCCEEDED.name())
            .addValue("requestedBy", actor)
            .addValue("workOrderId", id)
            .addValue("occurredAt", occurredAt));
  }

  int updateWorkOrder(
      String id,
      String source,
      WorkOrderStatus.Action action,
      WorkOrderStatus target,
      String existingAssignee,
      Action request,
      Timestamp updatedAt) {
    return jdbc.update(
        """
        UPDATE work_order SET status=:status, assignee_id=:assigneeId,
            actual_actions=COALESCE(:actualActions, actual_actions),
            action_result=COALESCE(:actionResult, action_result),
            evidence=COALESCE(:evidence, evidence), performed_at=COALESCE(:performedAt,
            performed_at), version=version+1, updated_at=:updatedAt
        WHERE id=:id AND version=:expectedVersion AND status=:source
        """,
        new MapSqlParameterSource()
            .addValue("status", target.name())
            .addValue("source", source)
            .addValue(
                "assigneeId",
                action == WorkOrderStatus.Action.ASSIGN ? request.assigneeId() : existingAssignee)
            .addValue(
                "actualActions",
                action == WorkOrderStatus.Action.SUBMIT_FOR_VERIFICATION
                    ? request.actualActions()
                    : null)
            .addValue(
                "actionResult",
                action == WorkOrderStatus.Action.SUBMIT_FOR_VERIFICATION
                    ? request.actionResult()
                    : null)
            .addValue(
                "evidence",
                action == WorkOrderStatus.Action.SUBMIT_FOR_VERIFICATION
                    ? request.evidence()
                    : null)
            .addValue(
                "performedAt",
                action == WorkOrderStatus.Action.SUBMIT_FOR_VERIFICATION
                    ? Timestamp.from(request.performedAt())
                    : null)
            .addValue("updatedAt", updatedAt)
            .addValue("id", id)
            .addValue("expectedVersion", request.expectedVersion()));
  }

  void insertDisposition(String id, Action request, String actor, Timestamp createdAt) {
    jdbc.update(
        """
        INSERT INTO work_order_disposition(id, work_order_id, work_order_version,
            actual_actions, action_result, evidence, performed_at, actor_id, reason,
            created_at)
        VALUES (:id, :workOrderId, :workOrderVersion, :actualActions, :actionResult,
            :evidence, :performedAt, :actorId, :reason, :createdAt)
        """,
        new MapSqlParameterSource()
            .addValue("id", UUID.randomUUID().toString())
            .addValue("workOrderId", id)
            .addValue("workOrderVersion", request.expectedVersion() + 1)
            .addValue("actualActions", request.actualActions())
            .addValue("actionResult", request.actionResult())
            .addValue("evidence", request.evidence())
            .addValue("performedAt", Timestamp.from(request.performedAt()))
            .addValue("actorId", actor)
            .addValue("reason", request.reason())
            .addValue("createdAt", createdAt));
  }

  void appendHistory(
      String id,
      String action,
      String before,
      String after,
      String actor,
      String reason,
      Timestamp occurredAt) {
    jdbc.update(
        """
        INSERT INTO work_order_history(id, work_order_id, action, from_status, to_status, actor_id,
            reason, occurred_at)
        VALUES (:id, :workOrderId, :action, :fromStatus, :toStatus, :actorId, :reason, :occurredAt)
        """,
        new MapSqlParameterSource()
            .addValue("id", UUID.randomUUID().toString())
            .addValue("workOrderId", id)
            .addValue("action", action)
            .addValue("fromStatus", before)
            .addValue("toStatus", after)
            .addValue("actorId", actor)
            .addValue("reason", reason)
            .addValue("occurredAt", occurredAt));
  }

  void lockTicketWorkflow() {
    jdbc.getJdbcOperations()
        .queryForObject(
            "SELECT id FROM diagnosis_dispatch_lock WHERE id=1 FOR UPDATE", Integer.class);
  }

  void lockIncident(String id) {
    jdbc.getJdbcOperations()
        .queryForObject("SELECT id FROM incident WHERE id=? FOR UPDATE", String.class, id);
  }

  List<String> approvalIds(String incidentId) {
    return jdbc.getJdbcOperations()
        .queryForList(
            "SELECT id FROM approval_request WHERE incident_id=? ORDER BY created_at DESC,id LIMIT 100",
            String.class,
            incidentId);
  }

  List<String> workOrderIds(String incidentId) {
    return jdbc.getJdbcOperations()
        .queryForList(
            "SELECT id FROM work_order WHERE incident_id=? ORDER BY created_at DESC,id LIMIT 100",
            String.class,
            incidentId);
  }

  List<String> activePrimaryWorkOrders(String incidentId) {
    return jdbc.getJdbcOperations()
        .queryForList(
            "SELECT work_order_id FROM active_work_order WHERE incident_id=? AND purpose='PRIMARY'",
            String.class,
            incidentId);
  }

  List<Execution> executions(String id) {
    return jdbc.query(
        """
        SELECT id,status,error_code,work_order_id,requested_by,approved_version,occurred_at
        FROM approval_execution WHERE approval_id=:approvalId ORDER BY occurred_at,id LIMIT 100
        """,
        Map.of("approvalId", id),
        (r, n) ->
            new Execution(
                r.getString("id"),
                r.getString("status"),
                r.getString("error_code"),
                r.getString("work_order_id"),
                r.getString("requested_by"),
                r.getLong("approved_version"),
                r.getTimestamp("occurred_at").toInstant()));
  }

  DispositionPage dispositions(String id, int page, int size) {
    long total =
        jdbc.getJdbcOperations()
            .queryForObject(
                "SELECT COUNT(*) FROM work_order_disposition WHERE work_order_id=?",
                Long.class,
                id);
    var items =
        jdbc.getJdbcOperations()
            .query(
                "SELECT * FROM work_order_disposition WHERE work_order_id=? ORDER BY work_order_version DESC"
                    + SqlDialect.PAGE_LIMIT_OFFSET,
                (r, n) ->
                    new Disposition(
                        r.getString("id"),
                        r.getString("work_order_id"),
                        r.getLong("work_order_version"),
                        r.getString("actual_actions"),
                        r.getString("action_result"),
                        r.getString("evidence"),
                        r.getTimestamp("performed_at") == null
                            ? null
                            : r.getTimestamp("performed_at").toInstant(),
                        r.getString("actor_id"),
                        r.getString("reason"),
                        r.getTimestamp("created_at").toInstant()),
                id,
                size,
                (long) (page - 1) * size);
    return new DispositionPage(List.copyOf(items), total, page, size);
  }

  List<History> history(String id) {
    return jdbc.getJdbcOperations()
        .query(
            "SELECT * FROM work_order_history WHERE work_order_id=? ORDER BY occurred_at,id LIMIT 100",
            (r, n) ->
                new History(
                    r.getString("id"),
                    r.getString("action"),
                    r.getString("from_status"),
                    r.getString("to_status"),
                    r.getString("actor_id"),
                    r.getString("reason"),
                    r.getTimestamp("occurred_at").toInstant()),
            id);
  }

  TicketRequestLedger.Entry findRequest(String key) {
    return jdbc
        .query(
            "SELECT payload_hash,resource_id FROM ticket_request WHERE request_key=:key",
            Map.of("key", key),
            (row, index) -> new TicketRequestLedger.Entry(row.getString(1), row.getString(2)))
        .stream()
        .findFirst()
        .orElse(null);
  }

  void recordRequest(String key, String hash, String resourceId) {
    jdbc.update(
        "INSERT INTO ticket_request(request_key,payload_hash,resource_id,created_at) VALUES(:key,:hash,:resourceId,:createdAt)",
        Map.of(
            "key",
            key,
            "hash",
            hash,
            "resourceId",
            resourceId,
            "createdAt",
            Timestamp.from(Instant.now())));
  }

  void saveVerification(
      String id,
      String checkId,
      WorkOrderStatus.RecoveryTransition transition,
      Instant resolvedAt,
      String customerImpact,
      Instant now,
      boolean close) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE work_order SET status=?,version=version+1,recovery_check_id=?,resolved_at=?,closed_at=?,customer_impact=?,updated_at=? WHERE id=?",
            transition.to().name(),
            checkId,
            Timestamp.from(resolvedAt),
            close ? Timestamp.from(now) : null,
            customerImpact,
            Timestamp.from(now),
            id);
  }

  void saveManualClosure(
      String id,
      WorkOrderStatus.RecoveryTransition transition,
      Instant resolvedAt,
      String customerImpact,
      Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE work_order SET status=?,version=version+1,resolved_at=?,closed_at=?,customer_impact=?,updated_at=? WHERE id=?",
            transition.to().name(),
            Timestamp.from(resolvedAt),
            Timestamp.from(now),
            customerImpact,
            Timestamp.from(now),
            id);
  }

  void releaseActiveOrder(String id) {
    jdbc.getJdbcOperations().update("DELETE FROM active_work_order WHERE work_order_id=?", id);
  }

  void appendTicketEvent(String workOrderId, String incidentId, String eventType) {
    jdbc.getJdbcOperations()
        .update(
            "INSERT INTO ticket_outbox(id,incident_id,work_order_id,event_type,status,created_at) VALUES(?,?,?,?,?,?)",
            UUID.randomUUID().toString(),
            incidentId,
            workOrderId,
            eventType,
            OutboxStatus.NEW.name(),
            Timestamp.from(Instant.now()));
  }

  List<String> ticketCandidates() {
    Timestamp now = Timestamp.from(Instant.now());
    return jdbc.getJdbcOperations()
        .queryForList(
            "SELECT id FROM ticket_outbox WHERE " + READY + " ORDER BY created_at,id LIMIT 20",
            String.class,
            OutboxStatus.NEW.name(),
            OutboxStatus.PENDING.name(),
            now,
            OutboxStatus.PUBLISHING.name(),
            now);
  }

  TicketOutbox.Claim claimTicket(String id, int leaseSeconds) {
    Instant now = Instant.now();
    Timestamp current = Timestamp.from(now);
    String token = UUID.randomUUID().toString();
    int claimed =
        jdbc.getJdbcOperations()
            .update(
                "UPDATE ticket_outbox SET status=?,claim_token=?,lease_until=?,send_attempts=send_attempts+1"
                    + " WHERE id=? AND "
                    + READY,
                OutboxStatus.PUBLISHING.name(),
                token,
                Timestamp.from(now.plusSeconds(leaseSeconds)),
                id,
                OutboxStatus.NEW.name(),
                OutboxStatus.PENDING.name(),
                current,
                OutboxStatus.PUBLISHING.name(),
                current);
    if (claimed == 0) return null;
    return jdbc.getJdbcOperations()
        .queryForObject(
            "SELECT event_type,incident_id,work_order_id,created_at,attempts FROM ticket_outbox WHERE id=?",
            (row, index) ->
                new TicketOutbox.Claim(
                    token,
                    new TicketEvent(
                        id,
                        row.getString("event_type"),
                        1,
                        row.getString("incident_id"),
                        row.getString("work_order_id"),
                        row.getTimestamp("created_at").toInstant()),
                    row.getInt("attempts")),
            id);
  }

  void markTicketPublished(TicketOutbox.Claim claim) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE ticket_outbox SET status=?,published_at=?,next_attempt_at=NULL,last_error=NULL,"
                + "claim_token=NULL,lease_until=NULL WHERE id=? AND status=? AND claim_token=?",
            OutboxStatus.PUBLISHED.name(),
            Timestamp.from(Instant.now()),
            claim.event().eventId(),
            OutboxStatus.PUBLISHING.name(),
            claim.token());
  }

  void recordTicketPublishFailure(TicketOutbox.Claim claim, Exception failure, int maxAttempts) {
    int attempts = claim.previousFailures() + 1;
    var state = OutboxStatus.afterFailure(attempts, maxAttempts);
    jdbc.getJdbcOperations()
        .update(
            "UPDATE ticket_outbox SET status=?,attempts=?,next_attempt_at=?,last_error=?,claim_token=NULL,"
                + "lease_until=NULL WHERE id=? AND status=? AND claim_token=?",
            state.name(),
            attempts,
            state == OutboxStatus.DLQ
                ? null
                : Timestamp.from(Instant.now().plusSeconds(Math.min(60, 1L << attempts))),
            failure.getClass().getSimpleName(),
            claim.event().eventId(),
            OutboxStatus.PUBLISHING.name(),
            claim.token());
  }

  List<TicketOutbox.Entry> recentTicketEvents() {
    return jdbc.getJdbcOperations()
        .query(
            "SELECT id,event_type,incident_id,work_order_id,status,attempts,send_attempts,next_attempt_at,"
                + "created_at,published_at,last_error FROM ticket_outbox ORDER BY created_at DESC,id LIMIT 100",
            (row, index) ->
                new TicketOutbox.Entry(
                    row.getString("id"),
                    row.getString("event_type"),
                    row.getString("incident_id"),
                    row.getString("work_order_id"),
                    row.getString("status"),
                    row.getInt("attempts"),
                    row.getInt("send_attempts"),
                    instant(row.getTimestamp("next_attempt_at")),
                    instant(row.getTimestamp("created_at")),
                    instant(row.getTimestamp("published_at")),
                    row.getString("last_error")));
  }

  private static Instant instant(Timestamp timestamp) {
    return timestamp == null ? null : timestamp.toInstant();
  }

  List<String> lockTicketEventStatus(String id) {
    return jdbc.getJdbcOperations()
        .queryForList("SELECT status FROM ticket_outbox WHERE id=? FOR UPDATE", String.class, id);
  }

  void replayTicketEvent(String id) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE ticket_outbox SET status=?,attempts=0,next_attempt_at=?,last_error=NULL,"
                + "claim_token=NULL,lease_until=NULL WHERE id=? AND status=?",
            OutboxStatus.PENDING.name(),
            Timestamp.from(Instant.now()),
            id,
            OutboxStatus.DLQ.name());
  }

  private static final String RECOVERY_COLUMNS =
      "SELECT id,incident_id,status,version,performed_at,resolved_at,customer_impact,recovery_check_id FROM work_order";

  private static final org.springframework.jdbc.core.RowMapper<WorkOrderQueries.RecoveryView>
      RECOVERY_VIEW =
          (row, index) -> {
            var performed = row.getTimestamp("performed_at");
            var resolved = row.getTimestamp("resolved_at");
            return new WorkOrderQueries.RecoveryView(
                row.getString("id"),
                row.getString("incident_id"),
                row.getString("status"),
                row.getLong("version"),
                performed == null ? null : performed.toInstant(),
                resolved == null ? null : resolved.toInstant(),
                row.getString("customer_impact"),
                row.getString("recovery_check_id"));
          };

  List<WorkOrderQueries.RecoveryView> recoveryOrder(String id) {
    return jdbc.query(
        RECOVERY_COLUMNS + " WHERE id=:id", java.util.Map.of("id", id), RECOVERY_VIEW);
  }

  List<WorkOrderQueries.RecoveryView> recoveryOrdersForIncident(String incidentId) {
    return jdbc.query(
        RECOVERY_COLUMNS + " WHERE incident_id=:id",
        java.util.Map.of("id", incidentId),
        RECOVERY_VIEW);
  }

  boolean hasOtherOpenOrders(String incidentId, String orderId) {
    var count =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM work_order WHERE incident_id=:incident AND id<>:orderId AND status<>:closed",
            Map.of(
                "incident",
                incidentId,
                "orderId",
                orderId,
                "closed",
                WorkOrderStatus.CLOSED.name()),
            Integer.class);
    return count != null && count > 0;
  }

  WorkOrderQueries.Page workOrderQueue(
      Set<String> services,
      Set<String> environments,
      String assignee,
      String status,
      String service,
      String environment,
      int page,
      int size) {
    var conditions =
        new StringBuilder(
            """
        FROM work_order w JOIN incident i ON i.id=w.incident_id
        WHERE i.service IN (:services) AND i.environment IN (:environments)
        """);
    var parameters =
        new MapSqlParameterSource()
            .addValue("services", services)
            .addValue("environments", environments)
            .addValue("size", size)
            .addValue("offset", (page - 1L) * size);
    if (assignee != null) {
      conditions.append(" AND w.assignee_id=:assignee");
      parameters.addValue("assignee", assignee);
    }
    if (status != null && !status.isBlank()) {
      conditions.append(" AND w.status=:status");
      parameters.addValue("status", status);
    }
    if (service != null && !service.isBlank()) {
      conditions.append(" AND i.service=:service");
      parameters.addValue("service", service);
    }
    if (environment != null && !environment.isBlank()) {
      conditions.append(" AND i.environment=:environment");
      parameters.addValue("environment", environment);
    }
    long total = jdbc.queryForObject("SELECT COUNT(*) " + conditions, parameters, Long.class);
    var rows =
        jdbc.query(
            """
        SELECT w.id,w.incident_id,w.order_no,w.title,w.severity,i.service,i.environment,
          w.assignee_id,w.status,w.created_at
        """
                + conditions
                + " ORDER BY w.created_at DESC,w.id"
                + SqlDialect.NAMED_PAGE_LIMIT_OFFSET,
            parameters,
            (row, index) ->
                new WorkOrderQueries.Summary(
                    row.getString("id"),
                    row.getString("incident_id"),
                    row.getString("order_no"),
                    row.getString("title"),
                    row.getString("severity"),
                    row.getString("service"),
                    row.getString("environment"),
                    row.getString("assignee_id"),
                    row.getString("status"),
                    row.getTimestamp("created_at").toInstant()));
    return new WorkOrderQueries.Page(rows, total, page, size);
  }
}
