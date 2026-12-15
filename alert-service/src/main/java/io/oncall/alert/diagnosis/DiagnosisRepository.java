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
package io.oncall.alert.diagnosis;

import io.oncall.alert.diagnosis.DiagnosisGraphStatus.Checkpoint;
import io.oncall.alert.diagnosis.DiagnosisGraphStatus.StepState;
import io.oncall.alert.diagnosis.DiagnosisModels.Event;
import io.oncall.alert.tools.ToolProgress;
import java.sql.ResultSet;
import java.sql.SQLException;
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
class DiagnosisRepository implements ToolProgress {
  private static final int RETENTION_BATCH_SIZE = 250;
  private final NamedParameterJdbcTemplate jdbc;

  DiagnosisRepository(NamedParameterJdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public void record(String sessionId, String stage) {
    String status =
        jdbc.queryForObject(
            "SELECT status FROM diagnosis_session WHERE id=:sessionId",
            Map.of("sessionId", sessionId),
            String.class);
    append(sessionId, status, stage);
  }

  void append(String sessionId, String status, String stage) {
    jdbc.update(
        """
        INSERT INTO diagnosis_event(session_id,status,stage,occurred_at)
        VALUES(:sessionId,:status,:stage,:occurredAt)
        """,
        new MapSqlParameterSource("sessionId", sessionId)
            .addValue("status", status)
            .addValue("stage", stage)
            .addValue("occurredAt", Timestamp.from(Instant.now())));
  }

  List<Event> page(String sessionId, long after, int limit) {
    return jdbc.query(
        """
        SELECT sequence_id,status,stage,occurred_at FROM diagnosis_event
        WHERE session_id=:sessionId AND sequence_id>:after ORDER BY sequence_id LIMIT :limit
        """,
        Map.of("sessionId", sessionId, "after", after, "limit", limit),
        (row, index) ->
            new Event(
                row.getLong("sequence_id"),
                row.getString("status"),
                row.getString("stage"),
                row.getTimestamp("occurred_at").toInstant()));
  }

  void expireBefore(Instant cutoff) {
    var expired =
        jdbc.queryForList(
            """
        SELECT e.sequence_id FROM diagnosis_event e
        JOIN diagnosis_session d ON d.id=e.session_id
        WHERE d.completed_at<:cutoff AND e.occurred_at<:cutoff AND d.status IN (:terminal)
        ORDER BY e.sequence_id LIMIT :limit
        """,
            Map.of(
                "cutoff",
                Timestamp.from(cutoff),
                "terminal",
                DiagnosisStatus.terminalValues(),
                "limit",
                RETENTION_BATCH_SIZE),
            Long.class);
    if (expired.isEmpty()) return;
    jdbc.batchUpdate(
        "DELETE FROM diagnosis_event WHERE sequence_id=:id",
        expired.stream()
            .map(id -> new MapSqlParameterSource("id", id))
            .toArray(MapSqlParameterSource[]::new));
  }

  record CheckpointRow(
      String graphVersion,
      String node,
      Checkpoint status,
      long fencingToken,
      String claimToken,
      int toolReserved,
      int modelReserved,
      int stepCount,
      int maxTools,
      int maxModels,
      int maxSteps,
      Instant deadlineAt,
      long version,
      String planJson) {}

  private static final String CHECKPOINT_SQL =
      """
      SELECT graph_version,node,status,fencing_token,claim_token,tool_reserved,model_reserved,
          step_count,max_tools,max_models,max_steps,deadline_at,version,plan_json
      FROM diagnosis_graph_checkpoint WHERE session_id=?
      """;

  private static final RowMapper<CheckpointRow> CHECKPOINT_ROW =
      (row, index) ->
          new CheckpointRow(
              row.getString("graph_version"),
              row.getString("node"),
              Checkpoint.valueOf(row.getString("status")),
              row.getLong("fencing_token"),
              row.getString("claim_token"),
              row.getInt("tool_reserved"),
              row.getInt("model_reserved"),
              row.getInt("step_count"),
              row.getInt("max_tools"),
              row.getInt("max_models"),
              row.getInt("max_steps"),
              instant(row, "deadline_at"),
              row.getLong("version"),
              row.getString("plan_json"));

  private static final RowMapper<DiagnosisGraphService.Step> STEP_ROW =
      (row, index) ->
          new DiagnosisGraphService.Step(
              row.getString("id"),
              row.getString("node"),
              row.getInt("attempt"),
              StepState.valueOf(row.getString("status")).name(),
              row.getLong("fencing_token"),
              instant(row, "started_at"),
              instant(row, "completed_at"),
              row.getString("error_code"));

  CheckpointRow findCheckpoint(String id) {
    var rows = jdbc.getJdbcOperations().query(CHECKPOINT_SQL, CHECKPOINT_ROW, id);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  CheckpointRow findLockedCheckpoint(String id) {
    var rows = jdbc.getJdbcOperations().query(CHECKPOINT_SQL + " FOR UPDATE", CHECKPOINT_ROW, id);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  CheckpointRow lockGraphCheckpoint(String id) {
    return jdbc.getJdbcOperations()
        .queryForObject(CHECKPOINT_SQL + " FOR UPDATE", CHECKPOINT_ROW, id);
  }

  DiagnosisStatus sessionStatus(String id) {
    var statuses =
        jdbc.getJdbcOperations()
            .queryForList("SELECT status FROM diagnosis_session WHERE id=?", String.class, id);
    if (statuses.isEmpty()) throw DiagnosisService.error(404, "DIAGNOSIS_NOT_FOUND");
    return DiagnosisStatus.valueOf(statuses.getFirst());
  }

  boolean hasSessionClaim(String id, String token, Instant now) {
    return jdbc.getJdbcOperations()
            .queryForObject(
                "SELECT COUNT(*) FROM diagnosis_session WHERE id=? AND claim_token=? AND status IN (?,?) AND lease_until>?",
                Integer.class,
                id,
                token,
                DiagnosisStatus.RETRIEVING.name(),
                DiagnosisStatus.GENERATING.name(),
                Timestamp.from(now))
        == 1;
  }

  private static Instant instant(ResultSet row, String column) throws SQLException {
    var value = row.getTimestamp(column);
    return value == null ? null : value.toInstant();
  }

  List<DiagnosisGraphService.Step> graphSteps(String id) {
    return jdbc.getJdbcOperations()
        .query(
            "SELECT id,node,attempt,status,fencing_token,started_at,completed_at,error_code FROM diagnosis_graph_step WHERE session_id=? ORDER BY started_at,id",
            STEP_ROW,
            id);
  }

  void initializeCheckpoint(
      String id,
      String graphVersion,
      String token,
      int maxTools,
      int maxModels,
      int maxSteps,
      Instant deadline,
      Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "INSERT INTO diagnosis_graph_checkpoint(session_id,graph_version,node,status,fencing_token,claim_token,tool_reserved,model_reserved,step_count,max_tools,max_models,max_steps,deadline_at,version,updated_at) VALUES(?,?,'CHECKPOINT_INIT',?,1,?,0,0,0,?,?,?,?,0,?)",
            id,
            graphVersion,
            Checkpoint.READY.name(),
            token,
            maxTools,
            maxModels,
            maxSteps,
            Timestamp.from(deadline),
            Timestamp.from(now));
  }

  void reclaimCheckpoint(String id, String token, Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_graph_checkpoint SET claim_token=?,fencing_token=fencing_token+1,version=version+1,status=?,updated_at=? WHERE session_id=?",
            token,
            Checkpoint.READY.name(),
            Timestamp.from(now),
            id);
  }

  boolean hasRunningStep(String id) {
    return jdbc.getJdbcOperations()
            .queryForObject(
                "SELECT COUNT(*) FROM diagnosis_graph_step WHERE session_id=? AND status=?",
                Integer.class,
                id,
                StepState.RUNNING.name())
        > 0;
  }

  int nextAttempt(String id, String node) {
    return jdbc.getJdbcOperations()
        .queryForObject(
            "SELECT COALESCE(MAX(attempt),0)+1 FROM diagnosis_graph_step WHERE session_id=? AND node=?",
            Integer.class,
            id,
            node);
  }

  void startStep(String id, String node, int attempt, long fencingToken, Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "INSERT INTO diagnosis_graph_step(id,session_id,node,attempt,status,fencing_token,started_at) VALUES(?,?,?,?,?,?,?)",
            UUID.randomUUID().toString(),
            id,
            node,
            attempt,
            StepState.RUNNING.name(),
            fencingToken,
            Timestamp.from(now));
  }

  void reserveStep(String id, String node, int tools, int models, int steps, Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_graph_checkpoint SET node=?,status=?,tool_reserved=tool_reserved+?,model_reserved=model_reserved+?,step_count=step_count+?,version=version+1,updated_at=? WHERE session_id=?",
            node,
            Checkpoint.RUNNING.name(),
            tools,
            models,
            steps,
            Timestamp.from(now),
            id);
  }

  boolean graphStepCompleted(String id, String node) {
    return jdbc.getJdbcOperations()
            .queryForObject(
                "SELECT COUNT(*) FROM diagnosis_graph_step WHERE session_id=? AND node=? AND status=?",
                Integer.class,
                id,
                node,
                StepState.COMPLETED.name())
        > 0;
  }

  int finishStep(String id, String node, long fencingToken, Instant now) {
    return jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_graph_step SET status=?,completed_at=? WHERE session_id=? AND node=? AND status=? AND fencing_token=?",
            StepState.COMPLETED.name(),
            Timestamp.from(now),
            id,
            node,
            StepState.RUNNING.name(),
            fencingToken);
  }

  void saveStepOutput(String id, String resultJson, String planJson, Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_graph_checkpoint SET status=?,result_json=COALESCE(?,result_json),plan_json=COALESCE(?,plan_json),version=version+1,updated_at=? WHERE session_id=?",
            Checkpoint.READY.name(),
            resultJson,
            planJson,
            Timestamp.from(now),
            id);
  }

  String graphOutput(String id) {
    var rows =
        jdbc.getJdbcOperations()
            .queryForList(
                "SELECT result_json FROM diagnosis_graph_checkpoint WHERE session_id=?",
                String.class,
                id);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  String graphPlan(String id) {
    var rows =
        jdbc.getJdbcOperations()
            .queryForList(
                "SELECT plan_json FROM diagnosis_graph_checkpoint WHERE session_id=?",
                String.class,
                id);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  int interruptRunningStep(String id, Instant now) {
    return jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_graph_step SET status=?,error_code='DIAGNOSIS_EXECUTION_INTERRUPTED',completed_at=? WHERE session_id=? AND status=?",
            StepState.INTERRUPTED.name(),
            Timestamp.from(now),
            id,
            StepState.RUNNING.name());
  }

  void recordRecoveryStatus(String id, boolean ready, Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_graph_checkpoint SET status=?,version=version+1,updated_at=? WHERE session_id=?",
            (ready ? Checkpoint.READY : Checkpoint.FAILED).name(),
            Timestamp.from(now),
            id);
  }

  void finishRunningSteps(
      String id, StepState status, String code, long fencingToken, Instant now) {
    if (!StepState.RUNNING.allows(status) || !status.isTerminal())
      throw new IllegalArgumentException("Only a terminal step status can close a running step");
    jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_graph_step SET status=?,error_code=?,completed_at=? WHERE session_id=? AND status=? AND fencing_token=?",
            status.name(),
            code,
            Timestamp.from(now),
            id,
            StepState.RUNNING.name(),
            fencingToken);
  }

  void finishCheckpoint(String id, String token, Checkpoint status, Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_graph_checkpoint SET status=?,version=version+1,updated_at=? WHERE session_id=? AND claim_token=?",
            status.name(),
            Timestamp.from(now),
            id,
            token);
  }

  Instant activeDeadline(String id, String token, Instant now) {
    var rows =
        jdbc.getJdbcOperations()
            .query(
                "SELECT c.deadline_at FROM diagnosis_graph_checkpoint c JOIN diagnosis_session s ON s.id=c.session_id WHERE c.session_id=? AND c.claim_token=? AND s.claim_token=? AND s.status IN (?,?) AND s.lease_until>?",
                (row, index) -> instant(row, "deadline_at"),
                id,
                token,
                token,
                DiagnosisStatus.RETRIEVING.name(),
                DiagnosisStatus.GENERATING.name(),
                Timestamp.from(now));
    return rows.isEmpty() ? null : rows.getFirst();
  }

  void saveGraphPlan(String id, String planJson, Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_graph_checkpoint SET plan_json=?,version=version+1,updated_at=? WHERE session_id=?",
            planJson,
            Timestamp.from(now),
            id);
  }

  record SessionRow(
      String incidentId,
      String requestedBy,
      DiagnosisStatus status,
      String stage,
      String snapshotJson,
      String evidenceJson,
      String reportJson,
      String model,
      String provider,
      String promptVersion,
      String retryOf,
      int attempt,
      String errorCode,
      Instant createdAt,
      Instant completedAt,
      String approvalAssigneeId) {}

  SessionRow session(String id) {
    var rows =
        jdbc.query(
            """
        SELECT incident_id,requested_by,status,stage,snapshot_json,evidence_json,report_json,model,
            provider,prompt_version,retry_of,attempt,error_code,created_at,completed_at,approval_assignee_id
        FROM diagnosis_session WHERE id=:id
        """,
            Map.of("id", id),
            (row, index) ->
                new SessionRow(
                    row.getString("incident_id"),
                    row.getString("requested_by"),
                    DiagnosisStatus.valueOf(row.getString("status")),
                    row.getString("stage"),
                    row.getString("snapshot_json"),
                    row.getString("evidence_json"),
                    row.getString("report_json"),
                    row.getString("model"),
                    row.getString("provider"),
                    row.getString("prompt_version"),
                    row.getString("retry_of"),
                    row.getInt("attempt"),
                    row.getString("error_code"),
                    instant(row, "created_at"),
                    instant(row, "completed_at"),
                    row.getString("approval_assignee_id")));
    if (rows.isEmpty()) throw DiagnosisService.error(404, "DIAGNOSIS_NOT_FOUND");
    return rows.getFirst();
  }

  void lockIncident(String id) {
    jdbc.getJdbcOperations()
        .queryForObject("SELECT id FROM incident WHERE id=? FOR UPDATE", String.class, id);
  }

  List<DiagnosisModels.AlertSnapshot> incidentAlerts(String id) {
    return jdbc.getJdbcOperations()
        .query(
            "SELECT e.* FROM alert_event e JOIN incident_alert_rel r ON r.event_id=e.id WHERE r.incident_id=? ORDER BY e.occurred_at DESC,e.id LIMIT 30",
            (r, n) ->
                new DiagnosisModels.AlertSnapshot(
                    r.getString("id"),
                    r.getString("title"),
                    r.getString("alert_name"),
                    r.getString("severity"),
                    r.getString("status"),
                    r.getString("instance"),
                    r.getTimestamp("occurred_at").toInstant()),
            id);
  }

  int totalIncidentAlerts(String id) {
    return jdbc.getJdbcOperations()
        .queryForObject(
            "SELECT COUNT(*) FROM incident_alert_rel WHERE incident_id=?", Integer.class, id);
  }

  record RequestRow(String sessionId, String payloadHash) {}

  RequestRow findRequest(String key) {
    var rows =
        jdbc.query(
            "SELECT session_id,payload_hash FROM diagnosis_request WHERE request_key=:key",
            Map.of("key", key),
            (result, index) ->
                new RequestRow(result.getString("session_id"), result.getString("payload_hash")));
    return rows.isEmpty() ? null : rows.getFirst();
  }

  List<String> activeSessionIds(String incidentId) {
    return jdbc.queryForList(
        """
        SELECT id FROM diagnosis_session WHERE incident_id=:id AND status IN (:statuses)
        ORDER BY created_at LIMIT 1
        """,
        Map.of("id", incidentId, "statuses", DiagnosisStatus.activeValues()),
        String.class);
  }

  int activeSessionCount() {
    return jdbc.getJdbcOperations()
        .queryForObject(
            "SELECT COUNT(*) FROM diagnosis_session WHERE status IN (?,?,?)",
            Integer.class,
            DiagnosisStatus.QUEUED.name(),
            DiagnosisStatus.RETRIEVING.name(),
            DiagnosisStatus.GENERATING.name());
  }

  int recentSessionCount(String incidentId, Instant after) {
    return jdbc.getJdbcOperations()
        .queryForObject(
            "SELECT COUNT(*) FROM diagnosis_session WHERE incident_id=? AND created_at>?",
            Integer.class,
            incidentId,
            Timestamp.from(after));
  }

  void insertSession(
      String sessionId,
      String incidentId,
      String user,
      String snapshot,
      String model,
      String provider,
      String promptVersion,
      String retryOf,
      String approvalAssigneeId,
      int attempt,
      Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "INSERT INTO diagnosis_session(id,incident_id,requested_by,status,stage,snapshot_json,evidence_json,model,provider,prompt_version,retry_of,approval_assignee_id,attempt,created_at) VALUES(?,?,?,?,?,?,'[]',?,?,?,?,?,?,?)",
            sessionId,
            incidentId,
            user,
            DiagnosisStatus.QUEUED.name(),
            DiagnosisStatus.QUEUED.name(),
            snapshot,
            model,
            provider,
            promptVersion,
            retryOf,
            approvalAssigneeId,
            attempt,
            Timestamp.from(now));
  }

  void recordRequest(String requestKey, String hash, String sessionId) {
    jdbc.getJdbcOperations()
        .update(
            "INSERT INTO diagnosis_request(request_key,payload_hash,session_id) VALUES(?,?,?)",
            requestKey,
            hash,
            sessionId);
  }

  List<String> incidentSessionIds(String id) {
    return jdbc.getJdbcOperations()
        .queryForList(
            "SELECT id FROM diagnosis_session WHERE incident_id=? ORDER BY created_at DESC,id LIMIT 50",
            String.class,
            id);
  }

  List<String> feedbackValues(String id, String user) {
    return jdbc.getJdbcOperations()
        .queryForList(
            "SELECT feedback_value FROM diagnosis_feedback WHERE session_id=? AND user_id=?",
            String.class,
            id,
            user);
  }

  boolean isApprovalForSession(String sessionId, String approvalId) {
    return jdbc.getJdbcOperations()
            .queryForObject(
                "SELECT COUNT(*) FROM diagnosis_session WHERE id=? AND graph_approval_id=?",
                Integer.class,
                sessionId,
                approvalId)
        == 1;
  }

  record ApprovalPause(String approvalId, DiagnosisStatus outcome) {}

  ApprovalPause approvalPause(String id) {
    return jdbc
        .getJdbcOperations()
        .query(
            """
            SELECT graph_approval_id, graph_report_status FROM diagnosis_session
            WHERE id=? AND graph_approval_id IS NOT NULL AND status=?
            """,
            (row, index) ->
                new ApprovalPause(
                    row.getString("graph_approval_id"),
                    DiagnosisStatus.valueOf(row.getString("graph_report_status"))),
            id,
            DiagnosisStatus.WAITING_APPROVAL.name())
        .stream()
        .findFirst()
        .orElse(null);
  }

  void pauseForApproval(
      String id,
      String token,
      String approvalId,
      DiagnosisStatus outcome,
      String report,
      String code,
      Instant now) {
    String waiting = DiagnosisStatus.WAITING_APPROVAL.name();
    int changed =
        jdbc.getJdbcOperations()
            .update(
                """
        UPDATE diagnosis_session SET status=?, stage=?, graph_approval_id=?, graph_report_status=?,
            report_json=?, error_code=?, claim_token=NULL, lease_until=NULL
        WHERE id=? AND claim_token=? AND status=?
        """,
                waiting,
                waiting,
                approvalId,
                outcome.name(),
                report,
                code,
                id,
                token,
                DiagnosisStatus.GENERATING.name());
    if (changed != 1) throw DiagnosisService.error(409, "DIAGNOSIS_GRAPH_STALE_CLAIM");
    int paused =
        jdbc.getJdbcOperations()
            .update(
                """
        UPDATE diagnosis_graph_step SET status=?
        WHERE session_id=? AND node=? AND status=?
        """,
                StepState.WAITING_APPROVAL.name(),
                id,
                DiagnosisGraphService.APPROVAL_NODE,
                StepState.RUNNING.name());
    if (paused != 1) throw DiagnosisService.error(409, "DIAGNOSIS_GRAPH_STALE_CLAIM");
    finishCheckpoint(id, token, Checkpoint.WAITING_APPROVAL, now);
    releaseDispatch(id, token);
  }

  void resumeApproval(String id, String approvalId) {
    String running = DiagnosisStatus.RUNNING.name();
    int changed =
        jdbc.getJdbcOperations()
            .update(
                "UPDATE diagnosis_session SET status=?,stage=? WHERE id=? AND graph_approval_id=? AND status=?",
                running,
                DiagnosisGraphService.APPROVAL_NODE,
                id,
                approvalId,
                DiagnosisStatus.WAITING_APPROVAL.name());
    if (changed != 1) throw DiagnosisService.error(409, "DIAGNOSIS_GRAPH_STALE_APPROVAL");
  }

  void finishApproval(
      String id, DiagnosisStatus outcome, String code, boolean approved, Instant now) {
    var source = approved ? DiagnosisStatus.RUNNING : DiagnosisStatus.WAITING_APPROVAL;
    int changed =
        jdbc.update(
            """
        UPDATE diagnosis_session SET status=:target,stage=:target,error_code=:code,
            completed_at=:completedAt WHERE id=:id AND status IN (:sources)
        """,
            new MapSqlParameterSource("id", id)
                .addValue("target", outcome.name())
                .addValue("code", code)
                .addValue("completedAt", Timestamp.from(now))
                .addValue("sources", DiagnosisStatus.sourcesFor(outcome, source)));
    if (changed != 1) throw DiagnosisService.error(409, "DIAGNOSIS_GRAPH_STALE_APPROVAL");
    var checkpoint = findLockedCheckpoint(id);
    var target = Checkpoint.finished(outcome);
    if (checkpoint == null || !checkpoint.status().allows(target))
      throw DiagnosisService.error(409, "DIAGNOSIS_GRAPH_STALE_APPROVAL");
    int finished =
        jdbc.getJdbcOperations()
            .update(
                """
        UPDATE diagnosis_graph_step SET status=?,error_code=?,completed_at=?
        WHERE session_id=? AND node=? AND status=?
        """,
                (approved ? StepState.COMPLETED : StepState.CANCELLED).name(),
                approved ? null : code,
                Timestamp.from(now),
                id,
                DiagnosisGraphService.APPROVAL_NODE,
                StepState.WAITING_APPROVAL.name());
    if (finished != 1) throw DiagnosisService.error(409, "DIAGNOSIS_GRAPH_STALE_APPROVAL");
    finishCheckpoint(id, checkpoint.claimToken(), target, now);
  }

  List<String> waitingApprovals() {
    return jdbc.getJdbcOperations()
        .queryForList(
            "SELECT graph_approval_id FROM diagnosis_session WHERE status=? AND graph_approval_id IS NOT NULL",
            String.class,
            DiagnosisStatus.WAITING_APPROVAL.name());
  }

  void cancelSession(String id, Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_session SET status=?,stage=?,completed_at=?,claim_token=NULL,lease_until=NULL WHERE id=? AND status IN (?,?,?,?)",
            DiagnosisStatus.CANCELLED.name(),
            DiagnosisStatus.CANCELLED.name(),
            Timestamp.from(now),
            id,
            DiagnosisStatus.QUEUED.name(),
            DiagnosisStatus.RETRIEVING.name(),
            DiagnosisStatus.GENERATING.name(),
            DiagnosisStatus.WAITING_APPROVAL.name());
  }

  void cancelRunningSteps(String id, Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_graph_step SET status=?,error_code='TOOL_CANCELLED',completed_at=? WHERE session_id=? AND status IN (?,?)",
            StepState.CANCELLED.name(),
            Timestamp.from(now),
            id,
            StepState.RUNNING.name(),
            StepState.WAITING_APPROVAL.name());
  }

  void cancelCheckpoint(String id, Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_graph_checkpoint SET status=?,version=version+1,updated_at=? WHERE session_id=? AND status IN (?,?,?)",
            Checkpoint.CANCELLED.name(),
            Timestamp.from(now),
            id,
            Checkpoint.READY.name(),
            Checkpoint.RUNNING.name(),
            Checkpoint.WAITING_APPROVAL.name());
  }

  void deleteFeedback(String id, String user) {
    jdbc.getJdbcOperations()
        .update("DELETE FROM diagnosis_feedback WHERE session_id=? AND user_id=?", id, user);
  }

  void insertFeedback(String id, String user, String value, Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "INSERT INTO diagnosis_feedback(session_id,user_id,feedback_value,updated_at) VALUES(?,?,?,?)",
            id,
            user,
            value,
            Timestamp.from(now));
  }

  void lockDispatch() {
    jdbc.getJdbcOperations()
        .queryForObject(
            "SELECT id FROM diagnosis_dispatch_lock WHERE id=1 FOR UPDATE", Integer.class);
  }

  int matchingCurrentChunkCount(String chunkId, String versionId, String docId) {
    return jdbc.getJdbcOperations()
        .queryForObject(
            "SELECT COUNT(*) FROM kb_chunk_meta c JOIN kb_document_version v ON v.id=c.document_version_id WHERE c.id=? AND v.id=? AND v.document_id=? AND v.status='CHUNKED' AND v.review_status='PUBLISHED'",
            Integer.class,
            chunkId,
            versionId,
            docId);
  }

  void releaseDispatch(String id, String token) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_dispatch_lock SET running_session_id=NULL,lease_until=NULL,claim_token=NULL WHERE id=1 AND running_session_id=? AND claim_token=?",
            id,
            token);
  }

  List<String> expiredSessionIds(Instant now) {
    return jdbc.getJdbcOperations()
        .queryForList(
            "SELECT id FROM diagnosis_session WHERE status IN (?,?) AND lease_until<?",
            String.class,
            DiagnosisStatus.RETRIEVING.name(),
            DiagnosisStatus.GENERATING.name(),
            Timestamp.from(now));
  }

  void requeueSession(String id) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_session SET status=?,stage=?,claim_token=NULL,lease_until=NULL WHERE id=? AND status IN (?,?)",
            DiagnosisStatus.QUEUED.name(),
            DiagnosisStatus.QUEUED.name(),
            id,
            DiagnosisStatus.RETRIEVING.name(),
            DiagnosisStatus.GENERATING.name());
  }

  void failExpiredSession(String id, String code, Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_session SET status=?,stage=?,error_code=?,completed_at=?,claim_token=NULL WHERE id=?",
            DiagnosisStatus.FAILED.name(),
            DiagnosisStatus.FAILED.name(),
            code,
            Timestamp.from(now),
            id);
  }

  boolean hasRunningDispatch(Instant now) {
    return !jdbc.getJdbcOperations()
        .queryForList(
            "SELECT running_session_id FROM diagnosis_dispatch_lock WHERE id=1 AND running_session_id IS NOT NULL AND lease_until>?",
            Timestamp.from(now))
        .isEmpty();
  }

  List<String> oldestQueuedSessions() {
    return jdbc.getJdbcOperations()
        .queryForList(
            "SELECT id FROM diagnosis_session WHERE status=? ORDER BY created_at,id LIMIT 1",
            String.class,
            DiagnosisStatus.QUEUED.name());
  }

  void failIncompatibleSession(String id, String code, Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_session SET status=?,stage=?,error_code=?,completed_at=?,claim_token=NULL,lease_until=NULL WHERE id=?",
            DiagnosisStatus.FAILED.name(),
            DiagnosisStatus.FAILED.name(),
            code,
            Timestamp.from(now),
            id);
  }

  String graphClaimToken(String id) {
    return jdbc.getJdbcOperations()
        .queryForObject(
            "SELECT claim_token FROM diagnosis_graph_checkpoint WHERE session_id=?",
            String.class,
            id);
  }

  void claimQueuedSession(String id, String token, Timestamp lease) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_session SET status=?,stage=?,claim_token=?,lease_until=? WHERE id=? AND status=?",
            DiagnosisStatus.RETRIEVING.name(),
            DiagnosisStatus.RETRIEVING.name(),
            token,
            lease,
            id,
            DiagnosisStatus.QUEUED.name());
  }

  void claimDispatch(String id, String token, Timestamp lease) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_dispatch_lock SET running_session_id=?,lease_until=?,claim_token=? WHERE id=1",
            id,
            lease,
            token);
  }

  void renewSessionLease(String id, String token, Instant lease) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_session SET lease_until=? WHERE id=? AND claim_token=? AND status IN (?,?)",
            Timestamp.from(lease),
            id,
            token,
            DiagnosisStatus.RETRIEVING.name(),
            DiagnosisStatus.GENERATING.name());
  }

  void renewDispatchLease(String id, String token, Instant lease) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_dispatch_lock SET lease_until=? WHERE id=1 AND running_session_id=? AND claim_token=?",
            Timestamp.from(lease),
            id,
            token);
  }

  boolean updateRetrievalEvidence(String id, String token, String evidence) {
    return jdbc.getJdbcOperations()
            .update(
                "UPDATE diagnosis_session SET evidence_json=? WHERE id=? AND claim_token=? AND status=?",
                evidence,
                id,
                token,
                DiagnosisStatus.RETRIEVING.name())
        == 1;
  }

  int beginGeneration(String id, String token) {
    var target = DiagnosisStatus.GENERATING;
    return jdbc.update(
        """
        UPDATE diagnosis_session SET status=:target,stage=:target
        WHERE id=:id AND claim_token=:token AND status IN (:sources)
        """,
        Map.of(
            "id",
            id,
            "token",
            token,
            "target",
            target.name(),
            "sources",
            DiagnosisStatus.sourcesFor(target, DiagnosisStatus.RETRIEVING)));
  }

  int completeSession(
      String id, String token, DiagnosisStatus outcome, String report, String code, Instant now) {
    if (outcome != DiagnosisStatus.COMPLETED && outcome != DiagnosisStatus.PARTIAL)
      throw new IllegalArgumentException(
          "Report can only finalize a successful or partial diagnosis");
    return jdbc.update(
        """
        UPDATE diagnosis_session SET status=:target,stage=:target,report_json=:report,error_code=:code,
            completed_at=:completedAt,claim_token=NULL,lease_until=NULL
        WHERE id=:id AND claim_token=:token AND status IN (:sources)
        """,
        new MapSqlParameterSource("id", id)
            .addValue("token", token)
            .addValue("target", outcome.name())
            .addValue("report", report)
            .addValue("code", code)
            .addValue("completedAt", Timestamp.from(now))
            .addValue(
                "sources",
                DiagnosisStatus.sourcesFor(
                    outcome, DiagnosisStatus.RETRIEVING, DiagnosisStatus.GENERATING)));
  }

  int failClaimedSession(String id, String token, String code, Instant now) {
    return jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_session SET status=?,stage=?,error_code=?,completed_at=?,claim_token=NULL,lease_until=NULL WHERE id=? AND claim_token=? AND status IN (?,?)",
            DiagnosisStatus.FAILED.name(),
            DiagnosisStatus.FAILED.name(),
            code,
            Timestamp.from(now),
            id,
            token,
            DiagnosisStatus.RETRIEVING.name(),
            DiagnosisStatus.GENERATING.name());
  }
}
