package io.oncall.alert.diagnosis;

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
      String status,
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

  record ClaimRow(String token, long fencingToken) {}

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
              row.getString("status"),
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
              row.getString("status"),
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

  String sessionStatus(String id) {
    var statuses =
        jdbc.getJdbcOperations()
            .queryForList("SELECT status FROM diagnosis_session WHERE id=?", String.class, id);
    if (statuses.isEmpty()) throw DiagnosisService.error(404, "DIAGNOSIS_NOT_FOUND");
    return statuses.getFirst();
  }

  boolean hasSessionClaim(String id, String token, Instant now) {
    return jdbc.getJdbcOperations()
            .queryForObject(
                "SELECT COUNT(*) FROM diagnosis_session WHERE id=? AND claim_token=? AND status IN ('RETRIEVING','GENERATING') AND lease_until>?",
                Integer.class,
                id,
                token,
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
            "INSERT INTO diagnosis_graph_checkpoint(session_id,graph_version,node,status,fencing_token,claim_token,tool_reserved,model_reserved,step_count,max_tools,max_models,max_steps,deadline_at,version,updated_at) VALUES(?,?,'CHECKPOINT_INIT','READY',1,?,0,0,0,?,?,?,?,0,?)",
            id,
            graphVersion,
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
            "UPDATE diagnosis_graph_checkpoint SET claim_token=?,fencing_token=fencing_token+1,version=version+1,status='READY',updated_at=? WHERE session_id=?",
            token,
            Timestamp.from(now),
            id);
  }

  boolean hasRunningStep(String id) {
    return jdbc.getJdbcOperations()
            .queryForObject(
                "SELECT COUNT(*) FROM diagnosis_graph_step WHERE session_id=? AND status='RUNNING'",
                Integer.class,
                id)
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
            "INSERT INTO diagnosis_graph_step(id,session_id,node,attempt,status,fencing_token,started_at) VALUES(?,?,?,?,'RUNNING',?,?)",
            UUID.randomUUID().toString(),
            id,
            node,
            attempt,
            fencingToken,
            Timestamp.from(now));
  }

  void reserveStep(String id, String node, int tools, int models, int steps, Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_graph_checkpoint SET node=?,status='RUNNING',tool_reserved=tool_reserved+?,model_reserved=model_reserved+?,step_count=step_count+?,version=version+1,updated_at=? WHERE session_id=?",
            node,
            tools,
            models,
            steps,
            Timestamp.from(now),
            id);
  }

  boolean graphStepCompleted(String id, String node) {
    return jdbc.getJdbcOperations()
            .queryForObject(
                "SELECT COUNT(*) FROM diagnosis_graph_step WHERE session_id=? AND node=? AND status='COMPLETED'",
                Integer.class,
                id,
                node)
        > 0;
  }

  int finishStep(String id, String node, long fencingToken, Instant now) {
    return jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_graph_step SET status='COMPLETED',completed_at=? WHERE session_id=? AND node=? AND status='RUNNING' AND fencing_token=?",
            Timestamp.from(now),
            id,
            node,
            fencingToken);
  }

  void saveStepOutput(String id, String resultJson, String planJson, Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_graph_checkpoint SET status='READY',result_json=COALESCE(?,result_json),plan_json=COALESCE(?,plan_json),version=version+1,updated_at=? WHERE session_id=?",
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
            "UPDATE diagnosis_graph_step SET status='INTERRUPTED',error_code='DIAGNOSIS_EXECUTION_INTERRUPTED',completed_at=? WHERE session_id=? AND status='RUNNING'",
            Timestamp.from(now),
            id);
  }

  void recordRecoveryStatus(String id, boolean ready, Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_graph_checkpoint SET status=?,version=version+1,updated_at=? WHERE session_id=?",
            ready ? "READY" : "FAILED",
            Timestamp.from(now),
            id);
  }

  ClaimRow lockGraphClaim(String id) {
    var rows =
        jdbc.getJdbcOperations()
            .query(
                "SELECT claim_token,fencing_token FROM diagnosis_graph_checkpoint WHERE session_id=? FOR UPDATE",
                (row, index) ->
                    new ClaimRow(row.getString("claim_token"), row.getLong("fencing_token")),
                id);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  void finishRunningSteps(String id, String status, String code, long fencingToken, Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_graph_step SET status=?,error_code=?,completed_at=? WHERE session_id=? AND status='RUNNING' AND fencing_token=?",
            status,
            code,
            Timestamp.from(now),
            id,
            fencingToken);
  }

  void finishCheckpoint(String id, String token, String status, Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_graph_checkpoint SET status=?,version=version+1,updated_at=? WHERE session_id=? AND claim_token=?",
            status,
            Timestamp.from(now),
            id,
            token);
  }

  Instant activeDeadline(String id, String token, Instant now) {
    var rows =
        jdbc.getJdbcOperations()
            .query(
                "SELECT c.deadline_at FROM diagnosis_graph_checkpoint c JOIN diagnosis_session s ON s.id=c.session_id WHERE c.session_id=? AND c.claim_token=? AND s.claim_token=? AND s.status IN ('RETRIEVING','GENERATING') AND s.lease_until>?",
                (row, index) -> instant(row, "deadline_at"),
                id,
                token,
                token,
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
      String status,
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
      Instant completedAt) {}

  SessionRow session(String id) {
    var rows =
        jdbc.query(
            """
        SELECT incident_id,requested_by,status,stage,snapshot_json,evidence_json,report_json,model,
            provider,prompt_version,retry_of,attempt,error_code,created_at,completed_at
        FROM diagnosis_session WHERE id=:id
        """,
            Map.of("id", id),
            (row, index) ->
                new SessionRow(
                    row.getString("incident_id"),
                    row.getString("requested_by"),
                    row.getString("status"),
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
                    instant(row, "completed_at")));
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
    return jdbc.getJdbcOperations()
        .queryForList(
            "SELECT id FROM diagnosis_session WHERE incident_id=? AND status IN ('QUEUED','RETRIEVING','GENERATING') ORDER BY created_at LIMIT 1",
            String.class,
            incidentId);
  }

  int activeSessionCount() {
    return jdbc.getJdbcOperations()
        .queryForObject(
            "SELECT COUNT(*) FROM diagnosis_session WHERE status IN ('QUEUED','RETRIEVING','GENERATING')",
            Integer.class);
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
      int attempt,
      Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "INSERT INTO diagnosis_session(id,incident_id,requested_by,status,stage,snapshot_json,evidence_json,model,provider,prompt_version,retry_of,attempt,created_at) VALUES(?,?,?,'QUEUED','QUEUED',?,'[]',?,?,?,?,?,?)",
            sessionId,
            incidentId,
            user,
            snapshot,
            model,
            provider,
            promptVersion,
            retryOf,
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

  void cancelSession(String id, Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_session SET status='CANCELLED',stage='CANCELLED',completed_at=?,claim_token=NULL WHERE id=?",
            Timestamp.from(now),
            id);
  }

  void cancelRunningSteps(String id, Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_graph_step SET status='CANCELLED',error_code='TOOL_CANCELLED',completed_at=? WHERE session_id=? AND status='RUNNING'",
            Timestamp.from(now),
            id);
  }

  void cancelCheckpoint(String id, Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_graph_checkpoint SET status='CANCELLED',version=version+1,updated_at=? WHERE session_id=?",
            Timestamp.from(now),
            id);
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
            "SELECT id FROM diagnosis_session WHERE status IN ('RETRIEVING','GENERATING') AND lease_until<?",
            String.class,
            Timestamp.from(now));
  }

  void requeueSession(String id) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_session SET status='QUEUED',stage='QUEUED',claim_token=NULL,lease_until=NULL WHERE id=?",
            id);
  }

  void failExpiredSession(String id, String code, Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_session SET status='FAILED',stage='FAILED',error_code=?,completed_at=?,claim_token=NULL WHERE id=?",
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
            "SELECT id FROM diagnosis_session WHERE status='QUEUED' ORDER BY created_at,id LIMIT 1",
            String.class);
  }

  void failIncompatibleSession(String id, String code, Instant now) {
    jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_session SET status='FAILED',stage='FAILED',error_code=?,completed_at=?,claim_token=NULL,lease_until=NULL WHERE id=?",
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
            "UPDATE diagnosis_session SET status='RETRIEVING',stage='RETRIEVING',claim_token=?,lease_until=? WHERE id=? AND status='QUEUED'",
            token,
            lease,
            id);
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
            "UPDATE diagnosis_session SET lease_until=? WHERE id=? AND claim_token=? AND status IN ('RETRIEVING','GENERATING')",
            Timestamp.from(lease),
            id,
            token);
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
                "UPDATE diagnosis_session SET evidence_json=? WHERE id=? AND claim_token=? AND status='RETRIEVING'",
                evidence,
                id,
                token)
        == 1;
  }

  int updateStage(String id, String token, String stage) {
    return jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_session SET status=?,stage=? WHERE id=? AND claim_token=? AND status IN ('RETRIEVING','GENERATING')",
            stage,
            stage,
            id,
            token);
  }

  int completeSession(
      String id, String token, String status, String report, String code, Instant now) {
    return jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_session SET status=?,stage=?,report_json=?,error_code=?,completed_at=?,claim_token=NULL,lease_until=NULL WHERE id=? AND claim_token=? AND status IN ('RETRIEVING','GENERATING')",
            status,
            status,
            report,
            code,
            Timestamp.from(now),
            id,
            token);
  }

  int failClaimedSession(String id, String token, String code, Instant now) {
    return jdbc.getJdbcOperations()
        .update(
            "UPDATE diagnosis_session SET status='FAILED',stage='FAILED',error_code=?,completed_at=?,claim_token=NULL,lease_until=NULL WHERE id=? AND claim_token=? AND status IN ('RETRIEVING','GENERATING')",
            code,
            Timestamp.from(now),
            id,
            token);
  }
}
