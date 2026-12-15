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
package io.oncall.alert.tools;

import io.oncall.alert.platform.SqlDialect;
import io.oncall.alert.tools.ToolModels.*;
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
class ToolsRepository {
  private final NamedParameterJdbcTemplate jdbc;

  ToolsRepository(NamedParameterJdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  private static final String TARGET_QUERY =
      """
      SELECT id,service,environment,display_name,enabled,provider,metrics_url,traces_url,logs_url,
          health_url,external_service_name,log_label,version FROM tool_target
      """;
  private static final RowMapper<ServiceTarget> TARGET_ROW =
      (row, index) ->
          new ServiceTarget(
              row.getString("id"),
              row.getString("service"),
              row.getString("environment"),
              row.getString("display_name"),
              row.getBoolean("enabled"),
              row.getString("provider"),
              row.getString("metrics_url"),
              row.getString("traces_url"),
              row.getString("logs_url"),
              row.getString("health_url"),
              row.getString("external_service_name"),
              row.getString("log_label"),
              row.getLong("version"));

  List<ServiceTarget> listTargets() {
    return jdbc.getJdbcOperations()
        .query(TARGET_QUERY + " ORDER BY service,environment", TARGET_ROW);
  }

  ServiceTarget findTarget(String service, String environment) {
    var rows =
        jdbc.query(
            TARGET_QUERY + " WHERE service=:service AND environment=:environment",
            Map.of("service", service, "environment", environment),
            TARGET_ROW);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  void lockDiagnosisDispatch() {
    jdbc.getJdbcOperations()
        .queryForObject(
            "SELECT id FROM diagnosis_dispatch_lock WHERE id=1 FOR UPDATE", Integer.class);
  }

  void insertTarget(String id, ServiceTarget proposed, String actor) {
    jdbc.update(
        """
        INSERT INTO tool_target(id,service,environment,display_name,enabled,provider,metrics_url,
            traces_url,logs_url,health_url,external_service_name,log_label,version,updated_by,updated_at)
        VALUES(:id,:service,:environment,:displayName,:enabled,:provider,:metricsUrl,:tracesUrl,
            :logsUrl,:healthUrl,:externalServiceName,:logLabel,0,:actor,%s)
        """
            .formatted(SqlDialect.CURRENT_TIMESTAMP),
        targetParams(id, proposed, actor)
            .addValue("service", proposed.service())
            .addValue("environment", proposed.environment()));
  }

  void updateTarget(String id, ServiceTarget proposed, String actor) {
    jdbc.update(
        """
        UPDATE tool_target SET display_name=:displayName,enabled=:enabled,provider=:provider,
            metrics_url=:metricsUrl,traces_url=:tracesUrl,logs_url=:logsUrl,health_url=:healthUrl,
            external_service_name=:externalServiceName,log_label=:logLabel,version=version+1,
            updated_by=:actor,updated_at=%s WHERE id=:id
        """
            .formatted(SqlDialect.CURRENT_TIMESTAMP),
        targetParams(id, proposed, actor));
  }

  private static MapSqlParameterSource targetParams(
      String id, ServiceTarget proposed, String actor) {
    return new MapSqlParameterSource("id", id)
        .addValue("displayName", proposed.displayName())
        .addValue("enabled", proposed.enabled())
        .addValue("provider", proposed.provider())
        .addValue("metricsUrl", proposed.metricsUrl())
        .addValue("tracesUrl", proposed.tracesUrl())
        .addValue("logsUrl", proposed.logsUrl())
        .addValue("healthUrl", proposed.healthUrl())
        .addValue("externalServiceName", proposed.externalServiceName())
        .addValue("logLabel", proposed.logLabel())
        .addValue("actor", actor);
  }

  void insertEvidence(
      String callId,
      String sessionId,
      String incidentId,
      ServiceTarget target,
      ToolRequest request,
      ToolOutcome outcome,
      Instant observed,
      String hash,
      String payload,
      String sensitivity,
      Instant expiryAt) {
    jdbc.update(
        """
        INSERT INTO tool_evidence(id,tool_call_id,session_id,incident_id,target_id,target_version,service,environment,
          source_type,origin,status,summary,observed_at,query_start_at,query_end_at,result_hash,observations_json,sensitivity,expiry_at)
        VALUES(:id,:callId,:sessionId,:incidentId,:targetId,:targetVersion,:service,:environment,
          :sourceType,:origin,:status,:summary,:observed,:queryStart,:queryEnd,:hash,:payload,:sensitivity,:expires)
        """,
        new MapSqlParameterSource()
            .addValue("id", UUID.randomUUID().toString())
            .addValue("callId", callId)
            .addValue("sessionId", sessionId)
            .addValue("incidentId", incidentId)
            .addValue("targetId", target == null ? null : target.id())
            .addValue("targetVersion", target == null ? 0 : target.version())
            .addValue("service", request.service())
            .addValue("environment", request.environment())
            .addValue("sourceType", outcome.sourceType())
            .addValue("origin", outcome.origin())
            .addValue("status", outcome.status())
            .addValue("summary", outcome.summary())
            .addValue("observed", Timestamp.from(observed))
            .addValue("queryStart", Timestamp.from(request.from()))
            .addValue("queryEnd", Timestamp.from(request.to()))
            .addValue("hash", hash)
            .addValue("payload", payload)
            .addValue("sensitivity", sensitivity)
            .addValue("expires", expiryAt == null ? null : Timestamp.from(expiryAt)));
  }

  void startCall(
      String id,
      String sessionId,
      String incidentId,
      String user,
      ServiceTarget target,
      ToolRequest request,
      Instant now) {
    jdbc.update(
        """
        INSERT INTO tool_call(id,session_id,incident_id,requested_by,target_id,target_version,service,environment,
          tool_name,status,observations_json,query_start_at,query_end_at,started_at)
        VALUES(:id,:sessionId,:incidentId,:requestedBy,:targetId,:targetVersion,:service,:environment,
          :tool,:running,'[]',:queryStart,:queryEnd,:started)
        """,
        new MapSqlParameterSource()
            .addValue("id", id)
            .addValue("sessionId", sessionId)
            .addValue("incidentId", incidentId)
            .addValue("requestedBy", user)
            .addValue("targetId", target == null ? null : target.id())
            .addValue("targetVersion", target == null ? null : target.version())
            .addValue("service", request.service())
            .addValue("environment", request.environment())
            .addValue("tool", request.tool())
            .addValue("running", ToolCallStatus.RUNNING.name())
            .addValue("queryStart", Timestamp.from(request.from()))
            .addValue("queryEnd", Timestamp.from(request.to()))
            .addValue("started", Timestamp.from(now)));
  }

  boolean finishCall(
      String callId, ToolOutcome value, String observations, Instant now, long duration) {
    var status = ToolCallStatus.valueOf(value.status());
    ToolCallStatus.RUNNING.requireTransitionTo(status);
    return jdbc.update(
            """
        UPDATE tool_call SET status=:status,error_code=:code,source_type=:sourceType,origin=:origin,
          summary=:summary,observations_json=:observations,completed_at=:completed,duration_ms=:duration
          WHERE id=:id AND status=:running
        """,
            new MapSqlParameterSource()
                .addValue("status", status.name())
                .addValue("running", ToolCallStatus.RUNNING.name())
                .addValue("code", value.code())
                .addValue("sourceType", value.sourceType())
                .addValue("origin", value.origin())
                .addValue("summary", value.summary())
                .addValue("observations", observations)
                .addValue("completed", Timestamp.from(now))
                .addValue("duration", duration)
                .addValue("id", callId))
        == 1;
  }

  void stopRunningCall(String id, ToolCallStatus status, String code, Instant now, long duration) {
    ToolCallStatus.RUNNING.requireTransitionTo(status);
    jdbc.update(
        """
        UPDATE tool_call SET status=:status,error_code=:code,
          summary='工具会话已终止，未使用未完成观测',observations_json='[]',completed_at=:completed,duration_ms=:duration
        WHERE id=:id AND status=:running
        """,
        new MapSqlParameterSource()
            .addValue("status", status.name())
            .addValue("running", ToolCallStatus.RUNNING.name())
            .addValue("code", code)
            .addValue("completed", Timestamp.from(now))
            .addValue("duration", duration)
            .addValue("id", id));
  }

  void setCallStartedAt(String callId, Instant started) {
    jdbc.update(
        "UPDATE tool_call SET started_at=:started WHERE id=:id",
        Map.of("started", Timestamp.from(started), "id", callId));
  }

  void finishKnowledgeCall(
      String callId, boolean empty, Instant completedAt, long retrievalDuration) {
    jdbc.update(
        """
        UPDATE tool_call SET status=:status,error_code=:code,source_type='KB_REFERENCE',origin='REAL_LOCAL',
          summary=:summary,observations_json='[]',completed_at=:completed,duration_ms=:duration
          WHERE id=:id AND status=:running
        """,
        new MapSqlParameterSource()
            .addValue(
                "status", (empty ? ToolCallStatus.NOT_CONFIGURED : ToolCallStatus.SUCCESS).name())
            .addValue("running", ToolCallStatus.RUNNING.name())
            .addValue("code", empty ? "NOT_CONFIGURED" : "OK")
            .addValue("summary", empty ? "没有已发布的授权知识" : "已记录授权知识引用")
            .addValue("completed", Timestamp.from(completedAt))
            .addValue("duration", retrievalDuration)
            .addValue("id", callId));
  }

  record CallRow(
      String id,
      String incidentId,
      String requestedBy,
      String targetId,
      Long targetVersion,
      String service,
      String environment,
      String toolName,
      String status,
      String errorCode,
      String sourceType,
      String origin,
      String summary,
      Instant queryStartAt,
      Instant queryEndAt,
      Instant startedAt,
      Instant completedAt,
      Long durationMs,
      String observationsJson) {}

  private static final String CALL_COLUMNS =
      "SELECT id,incident_id,requested_by,target_id,target_version,service,environment,tool_name,status,error_code,source_type,origin,summary,query_start_at,query_end_at,started_at,completed_at,duration_ms,observations_json FROM tool_call";

  private static final RowMapper<CallRow> CALL_ROW =
      (row, index) ->
          new CallRow(
              row.getString("id"),
              row.getString("incident_id"),
              row.getString("requested_by"),
              row.getString("target_id"),
              row.getObject("target_version", Long.class),
              row.getString("service"),
              row.getString("environment"),
              row.getString("tool_name"),
              row.getString("status"),
              row.getString("error_code"),
              row.getString("source_type"),
              row.getString("origin"),
              row.getString("summary"),
              instant(row, "query_start_at"),
              instant(row, "query_end_at"),
              instant(row, "started_at"),
              instant(row, "completed_at"),
              row.getObject("duration_ms", Long.class),
              row.getString("observations_json"));

  List<CallRow> calls(String sessionId) {
    return jdbc.query(
        CALL_COLUMNS + " WHERE session_id=:sessionId ORDER BY started_at,id",
        Map.of("sessionId", sessionId),
        CALL_ROW);
  }

  record EvidenceRow(
      String id,
      String toolCallId,
      String incidentId,
      String targetId,
      long targetVersion,
      String service,
      String environment,
      String sourceType,
      String origin,
      String status,
      String summary,
      Instant observedAt,
      Instant queryStartAt,
      Instant queryEndAt,
      String resultHash,
      String observationsJson,
      String sensitivity,
      Instant expiryAt) {}

  private static final String EVIDENCE_COLUMNS =
      "SELECT id,tool_call_id,incident_id,target_id,target_version,service,environment,source_type,origin,status,summary,observed_at,query_start_at,query_end_at,result_hash,observations_json,sensitivity,expiry_at FROM tool_evidence";

  private static final RowMapper<EvidenceRow> EVIDENCE_ROW =
      (row, index) ->
          new EvidenceRow(
              row.getString("id"),
              row.getString("tool_call_id"),
              row.getString("incident_id"),
              row.getString("target_id"),
              row.getLong("target_version"),
              row.getString("service"),
              row.getString("environment"),
              row.getString("source_type"),
              row.getString("origin"),
              row.getString("status"),
              row.getString("summary"),
              instant(row, "observed_at"),
              instant(row, "query_start_at"),
              instant(row, "query_end_at"),
              row.getString("result_hash"),
              row.getString("observations_json"),
              row.getString("sensitivity"),
              instant(row, "expiry_at"));

  List<EvidenceRow> evidence(String sessionId) {
    return jdbc.query(
        EVIDENCE_COLUMNS + " WHERE session_id=:sessionId ORDER BY observed_at,id",
        Map.of("sessionId", sessionId),
        EVIDENCE_ROW);
  }

  EvidenceRow findEvidence(String id, String session, String incident) {
    var rows =
        jdbc.query(
            EVIDENCE_COLUMNS + " WHERE id=:id AND session_id=:session AND incident_id=:incident",
            Map.of("id", id, "session", session, "incident", incident),
            EVIDENCE_ROW);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  record SessionOwner(String incidentId, String requestedBy) {}

  record RunningCall(String id, Instant startedAt) {}

  record LockedCall(Instant startedAt, String status) {}

  String lockSessionStatus(String sessionId) {
    return jdbc.queryForObject(
        "SELECT status FROM diagnosis_session WHERE id=:id FOR UPDATE",
        Map.of("id", sessionId),
        String.class);
  }

  List<RunningCall> lockRunningCalls(String sessionId) {
    return jdbc.query(
        "SELECT id,started_at FROM tool_call WHERE session_id=:id AND status=:running FOR UPDATE",
        Map.of("id", sessionId, "running", ToolCallStatus.RUNNING.name()),
        (row, index) -> new RunningCall(row.getString("id"), instant(row, "started_at")));
  }

  LockedCall lockCall(String id) {
    return jdbc.queryForObject(
        "SELECT started_at,status FROM tool_call WHERE id=:id FOR UPDATE",
        Map.of("id", id),
        (row, index) -> new LockedCall(instant(row, "started_at"), row.getString("status")));
  }

  boolean callExists(String sessionId, String tool) {
    return !jdbc.queryForList(
            "SELECT id FROM tool_call WHERE session_id=:id AND tool_name=:tool",
            Map.of("id", sessionId, "tool", tool),
            String.class)
        .isEmpty();
  }

  int callCount(String sessionId) {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM tool_call WHERE session_id=:id",
        Map.of("id", sessionId),
        Integer.class);
  }

  SessionOwner findSession(String id) {
    var rows =
        jdbc.query(
            "SELECT incident_id,requested_by FROM diagnosis_session WHERE id=:id",
            Map.of("id", id),
            (row, index) ->
                new SessionOwner(row.getString("incident_id"), row.getString("requested_by")));
    return rows.isEmpty() ? null : rows.getFirst();
  }

  boolean currentKnowledgeChunk(String chunkId, String versionId, String docId) {
    return jdbc.queryForObject(
            """
        SELECT COUNT(*) FROM kb_chunk_meta c JOIN kb_document_version v ON v.id=c.document_version_id
        WHERE c.id=:chunkId AND v.id=:versionId AND v.document_id=:docId
          AND v.status='CHUNKED' AND v.review_status='PUBLISHED'
        """,
            Map.of("chunkId", chunkId, "versionId", versionId, "docId", docId),
            Integer.class)
        == 1;
  }

  private static Instant instant(ResultSet row, String column) throws SQLException {
    var timestamp = row.getTimestamp(column);
    return timestamp == null ? null : timestamp.toInstant();
  }
}
