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

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.fasterxml.jackson.databind.*;
import io.oncall.alert.diagnosis.model.DiagnosisModelGateway;
import io.oncall.alert.knowledge.KnowledgeWorker;
import io.oncall.common.BusinessException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:diagnosis;MODE=MySQL;DB_CLOSE_DELAY=-1",
      "spring.datasource.username=sa",
      "spring.datasource.password=",
      "oncall.webhook-secret=test-secret-with-at-least-32-characters",
      "oncall.admin-password=test-admin-password",
      "oncall.operator-password=test-operator-password",
      "oncall.worker-enabled=false",
      "oncall.messaging.mode=local",
      "oncall.notification.enabled=false",
      "oncall.knowledge.worker-enabled=false",
      "oncall.diagnosis.worker-enabled=false",
      "oncall.tools.enabled=false",
      "oncall.requests-per-minute=20000"
    })
@AutoConfigureMockMvc
class DiagnosisFlowTest {
  @Autowired MockMvc mvc;
  @Autowired JdbcTemplate jdbc;
  @Autowired ObjectMapper mapper;
  @Autowired DiagnosisWorker worker;
  @Autowired DiagnosisService service;
  @Autowired DiagnosisApprovalGateway approvals;
  @Autowired io.micrometer.core.instrument.MeterRegistry meters;
  @Autowired KnowledgeWorker knowledgeWorker;
  @MockitoBean DiagnosisModelGateway gateway;
  String incident;

  @BeforeEach
  void setup() {
    for (String table :
        List.of(
            "diagnosis_feedback",
            "diagnosis_event",
            "diagnosis_request",
            "diagnosis_session",
            "kb_retrieval_hit",
            "kb_retrieval_session",
            "kb_vector_index",
            "kb_vector_profile",
            "kb_ingestion_task",
            "kb_chunk_meta",
            "kb_document_version",
            "kb_document")) jdbc.update("DELETE FROM " + table);
    jdbc.update(
        "UPDATE diagnosis_dispatch_lock SET running_session_id=NULL,lease_until=NULL WHERE id=1");
    when(gateway.model()).thenReturn("fixture-local-model");
    when(gateway.provider()).thenReturn("LOCAL");
    when(gateway.promptVersion()).thenReturn("fixture-v1");
    incident = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO incident(id,group_key,title,severity,status,service,environment,cluster_name,namespace_name,alert_count,version,first_occurred_at,last_observed_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)",
        incident,
        UUID.randomUUID().toString(),
        "HikariPool timeout",
        "P1",
        "OPEN",
        "order-service",
        "dev",
        "local",
        "default",
        0,
        0,
        Timestamp.from(Instant.now()),
        Timestamp.from(Instant.now()));
  }

  JsonNode request(String path, String key, Object body, int status) throws Exception {
    var b =
        body == null
            ? get(path)
            : post(path).contentType("application/json").content(mapper.writeValueAsString(body));
    return request(b, key, "admin", status);
  }

  private JsonNode request(
      org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder b,
      String key,
      String user,
      int status)
      throws Exception {
    b.with(httpBasic(user, "test-" + user + "-password")).header("X-OnCall-Client", "web");
    if (key != null) b.header("Idempotency-Key", incident + key);
    var result = mvc.perform(b).andReturn().getResponse();
    assertThat(result.getStatus()).as(result.getContentAsString()).isEqualTo(status);
    return mapper.readTree(result.getContentAsString()).path("data");
  }

  @Test
  void idempotentCreationAndActiveDedupPreserveSnapshot() throws Exception {
    var first =
        request(
            "/api/v1/incidents/" + incident + "/diagnoses",
            "request-1",
            Map.of("expectedVersion", 0),
            202);
    var duplicate =
        request(
            "/api/v1/incidents/" + incident + "/diagnoses",
            "request-1",
            Map.of("expectedVersion", 0),
            202);
    var repeated =
        request(
            "/api/v1/incidents/" + incident + "/diagnoses",
            "request-2",
            Map.of("expectedVersion", 0),
            202);
    assertThat(first.path("sessionId").asText())
        .isEqualTo(duplicate.path("sessionId").asText())
        .isEqualTo(repeated.path("sessionId").asText());
    assertThat(first.path("snapshot").path("incident").path("version").asLong()).isZero();
    assertThat(first.path("status").asText()).isEqualTo("QUEUED");
  }

  @Test
  void conflictAndMissingKeyAreRejected() throws Exception {
    request(
        "/api/v1/incidents/" + incident + "/diagnoses", null, Map.of("expectedVersion", 0), 400);
    request(
        "/api/v1/incidents/" + incident + "/diagnoses",
        "request-1",
        Map.of("expectedVersion", 1),
        409);
  }

  @Test
  void cancellationAndRetryCreateIndependentHistory() throws Exception {
    var first =
        request(
            "/api/v1/incidents/" + incident + "/diagnoses",
            "request-1",
            Map.of("expectedVersion", 0),
            202);
    var id = first.path("sessionId").asText();
    var cancelled = request("/api/v1/diagnoses/" + id + "/cancel", null, Map.of(), 200);
    assertThat(cancelled.path("status").asText()).isEqualTo("CANCELLED");
    var retry =
        request(
            "/api/v1/incidents/" + incident + "/diagnoses",
            "request-2",
            Map.of("expectedVersion", 0, "retryOf", id),
            202);
    assertThat(retry.path("sessionId").asText()).isNotEqualTo(id);
    assertThat(retry.path("attempt").asInt()).isEqualTo(2);
    assertThat(request("/api/v1/incidents/" + incident + "/diagnoses", null, null, 200).size())
        .isEqualTo(2);
  }

  @Test
  void operatorCannotReadForeignIncident() throws Exception {
    jdbc.update("UPDATE incident SET service='private-service' WHERE id=?", incident);
    var response =
        mvc.perform(
                get("/api/v1/incidents/" + incident + "/diagnosis-preview")
                    .with(httpBasic("operator", "test-operator-password")))
            .andReturn()
            .getResponse();
    assertThat(response.getStatus()).isEqualTo(403);
  }

  private String start() throws Exception {
    return request(
            "/api/v1/incidents/" + incident + "/diagnoses",
            "first",
            Map.of("expectedVersion", 0),
            202)
        .path("sessionId")
        .asText();
  }

  private String publish() throws Exception {
    var accepted =
        request(
            "/api/v1/knowledge/documents",
            null,
            Map.of(
                "title",
                "HikariPool timeout",
                "docType",
                "RUNBOOK",
                "service",
                "order-service",
                "environment",
                "dev",
                "visibility",
                "SCOPE",
                "filename",
                "pool.md",
                "content",
                "# HikariPool timeout\n人工检查连接池等待线程和超时日志。"),
            202);
    knowledgeWorker.dispatch();
    String id = accepted.path("docId").asText();
    var doc = request("/api/v1/knowledge/documents/" + id, null, null, 200);
    request(
        "/api/v1/knowledge/documents/" + id + "/publish",
        null,
        Map.of(
            "versionId",
            accepted.path("versionId").asText(),
            "expectedVersion",
            doc.path("version").asLong()),
        200);
    return id;
  }

  private String startForApproval() throws Exception {
    publish();
    when(gateway.generate(any(), anyList()))
        .thenReturn(
            mapper.readTree(
                """
        {"summary":"Pool pressure","troubleshootingSteps":[{"action":"Check pool capacity"}]}
        """));
    String id =
        request(
                post("/api/v1/incidents/" + incident + "/diagnoses")
                    .contentType("application/json")
                    .content(
                        """
                    {"expectedVersion":0,"approvalAssigneeId":"operator"}
                    """),
                "graph-approval",
                "operator",
                202)
            .path("sessionId")
            .asText();
    worker.dispatch();
    assertThat(request("/api/v1/diagnoses/" + id, null, null, 200).path("status").asText())
        .isEqualTo("WAITING_APPROVAL");
    return id;
  }

  private String waitingApproval(String id) {
    return jdbc.queryForObject(
        "SELECT graph_approval_id FROM diagnosis_session WHERE id=?", String.class, id);
  }

  @Test
  void graphResumesOnlyAfterIndependentApprovalAndExecutionRemainsIdempotent() throws Exception {
    String id = startForApproval();
    String approval = waitingApproval(id);
    var graph = request("/api/v1/diagnoses/" + id + "/steps", null, null, 200);
    assertThat(graph.path("node").asText()).isEqualTo("APPROVAL_GATE");
    assertThat(graph.path("status").asText()).isEqualTo("WAITING_APPROVAL");
    worker.dispatch();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM work_order WHERE incident_id=?", Integer.class, incident))
        .isZero();
    var decision =
        Map.of(
            "action",
            "APPROVE",
            "expectedVersion",
            0,
            "reason",
            "Verified",
            "editedPayload",
            Map.of(
                "title",
                "Reviewed",
                "solutionProposal",
                "Reviewed steps",
                "assigneeId",
                "operator"));
    String path = "/api/v1/approvals/" + approval + "/decisions";
    request(
        post(path).contentType("application/json").content(mapper.writeValueAsString(decision)),
        "unauthorized",
        "operator",
        403);
    var approved = request(path, "approve", decision, 200);
    assertThat(request(path, "approve", decision, 200).path("approvedVersion"))
        .isEqualTo(approved.path("approvedVersion"));
    assertThat(approved.at("/originalPayload/solutionProposal").asText())
        .contains("Check pool capacity");
    assertThat(approved.at("/approvedPayload/title").asText()).isEqualTo("Reviewed");
    assertThat(
            jdbc.queryForList(
                "SELECT status FROM diagnosis_event WHERE session_id=? ORDER BY sequence_id",
                String.class,
                id))
        .containsSubsequence("WAITING_APPROVAL", "RUNNING", "COMPLETED");
    var execute =
        Map.of("approvalId", approval, "approvedVersion", approved.path("approvedVersion").asInt());
    var order = request("/api/v1/work-orders", "execute-graph", execute, 200);
    assertThat(
            request("/api/v1/work-orders", "execute-graph-retry", execute, 200).path("workOrderId"))
        .isEqualTo(order.path("workOrderId"));
    verify(gateway, times(1)).generate(any(), anyList());
  }

  @Test
  void expiredGraphApprovalFinalizesPartialWithoutReplayingDiagnosis() throws Exception {
    String id = startForApproval();
    String approval = waitingApproval(id);
    jdbc.update(
        "UPDATE approval_request SET expires_at=? WHERE id=?",
        Timestamp.from(Instant.now().minusSeconds(1)),
        approval);
    approvals.expireWaiting();
    var diagnosis = request("/api/v1/diagnoses/" + id, null, null, 200);
    assertThat(diagnosis.path("status").asText()).isEqualTo("PARTIAL");
    assertThat(diagnosis.path("errorCode").asText()).isEqualTo("APPROVAL_EXPIRED");
    request(
        "/api/v1/work-orders",
        "expired-execute",
        Map.of("approvalId", approval, "approvedVersion", 1),
        409);
    verify(gateway, times(1)).generate(any(), anyList());
  }

  @Test
  void revokedDraftIsHiddenWhileReviewersCanRejectAndLateExecutionFails() throws Exception {
    String id = startForApproval();
    String approval = waitingApproval(id);
    jdbc.update("UPDATE kb_document SET deprecated=TRUE");
    String path = "/api/v1/approvals/" + approval;
    var redacted = request(path, null, null, 200);
    assertThat(redacted.path("errorCode").asText()).isEqualTo("EVIDENCE_REVOKED");
    assertThat(redacted.toString()).doesNotContain("Pool pressure", "Check pool capacity");
    request(
        path + "/decisions",
        "revoked-approve",
        Map.of("action", "APPROVE", "expectedVersion", 0, "reason", "Attempted"),
        409);
    request(
        path + "/decisions",
        "revoked-reject",
        Map.of("action", "REJECT", "expectedVersion", 0, "reason", "Evidence withdrawn"),
        200);
    var diagnosis = request("/api/v1/diagnoses/" + id, null, null, 200);
    assertThat(diagnosis.path("status").asText()).isEqualTo("PARTIAL");
    assertThat(diagnosis.path("report").isNull()).isTrue();
    request(
        "/api/v1/work-orders",
        "rejected-execute",
        Map.of("approvalId", approval, "approvedVersion", 1),
        409);
    verify(gateway, times(1)).generate(any(), anyList());
  }

  @Test
  void cancellingWaitingDiagnosisCancelsItsApproval() throws Exception {
    String id = startForApproval();
    String approval = waitingApproval(id);
    var cancelled = request("/api/v1/diagnoses/" + id + "/cancel", null, Map.of(), 200);
    assertThat(cancelled.path("status").asText()).isEqualTo("CANCELLED");
    assertThat(request("/api/v1/approvals/" + approval, null, null, 200).path("status").asText())
        .isEqualTo("CANCELLED");
    request(
        "/api/v1/approvals/" + approval + "/decisions",
        "late-cancelled",
        Map.of("action", "APPROVE", "expectedVersion", 0, "reason", "Late"),
        409);
  }

  @Test
  void knowledgeMissingProducesPartialWithoutCallingModel() throws Exception {
    String id = start();
    worker.dispatch();
    var result = request("/api/v1/diagnoses/" + id, null, null, 200);
    assertThat(result.path("status").asText()).isEqualTo("PARTIAL");
    assertThat(result.path("report").path("possibleCauses").size()).isZero();
    assertThat(result.path("report").path("confirmedFacts")).isEmpty();
    assertThat(result.path("report").path("missingEvidence")).isNotEmpty();
    assertThat(result.path("report").has("toolInputEvidenceIds")).isFalse();
    verify(gateway, never()).generate(any(), anyList());
  }

  @Test
  void modelFailureRecordsSafeCodeAndCanRetry() throws Exception {
    publish();
    when(gateway.generate(any(), anyList()))
        .thenThrow(new BusinessException(503, "LLM_UNAVAILABLE", "never disclose secrets"));
    String id = start();
    worker.dispatch();
    var result = request("/api/v1/diagnoses/" + id, null, null, 200);
    assertThat(result.path("status").asText()).isEqualTo("FAILED");
    assertThat(result.path("errorCode").asText()).isEqualTo("LLM_UNAVAILABLE");
    assertThat(result.toString()).doesNotContain("never disclose");
    request(
        "/api/v1/incidents/" + incident + "/diagnoses",
        "retry",
        Map.of("expectedVersion", 0, "retryOf", id),
        202);
  }

  @Test
  void revokedKnowledgeHidesWholeReportAndEvidence() throws Exception {
    String document = publish();
    when(gateway.generate(any(), anyList()))
        .thenReturn(mapper.readTree("{\"summary\":\"sensitive evidence summary\"}"));
    String id = start();
    worker.dispatch();
    assertThat(request("/api/v1/diagnoses/" + id, null, null, 200).path("status").asText())
        .isEqualTo("COMPLETED");
    jdbc.update("UPDATE kb_document SET deprecated=TRUE WHERE id=?", document);
    var result = request("/api/v1/diagnoses/" + id, null, null, 200);
    assertThat(result.path("status").asText()).isEqualTo("PARTIAL");
    assertThat(result.path("report").isNull()).isTrue();
    assertThat(result.path("evidence").size()).isZero();
    assertThat(result.toString()).doesNotContain("sensitive evidence summary");
    long cursor =
        jdbc.queryForObject(
            "SELECT MAX(sequence_id) FROM diagnosis_event WHERE session_id=? AND status='GENERATING'",
            Long.class,
            id);
    var replay =
        mvc.perform(
                get("/api/v1/diagnoses/" + id + "/events")
                    .header("Last-Event-ID", Long.toString(cursor))
                    .with(httpBasic("admin", "test-admin-password")))
            .andReturn();
    replay.getAsyncResult(4000);
    assertThat(replay.getResponse().getContentAsString())
        .contains("event:terminal", "PARTIAL")
        .doesNotContain("COMPLETED", "sensitive evidence summary");
    verify(gateway, times(1)).generate(any(), anyList());
  }

  @Test
  void replayRetentionKeepsActiveEventsAndTerminalReports() throws Exception {
    String expired = start();
    worker.dispatch();
    var old = Timestamp.from(Instant.now().minusSeconds(86_400));
    jdbc.update("UPDATE diagnosis_session SET completed_at=? WHERE id=?", old, expired);
    jdbc.update("UPDATE diagnosis_event SET occurred_at=? WHERE session_id=?", old, expired);
    String active =
        request(
                "/api/v1/incidents/" + incident + "/diagnoses",
                "second-retention-window",
                Map.of("expectedVersion", 0),
                202)
            .path("sessionId")
            .asText();
    assertThat(active).isNotEqualTo(expired);
    jdbc.update("UPDATE diagnosis_event SET occurred_at=? WHERE session_id=?", old, active);

    service.expireReplayBefore(Instant.now().minusSeconds(3600));

    assertThat(service.eventPage(expired, 0)).isEmpty();
    assertThat(service.eventPage(active, 0)).isNotEmpty();
    assertThat(request("/api/v1/diagnoses/" + expired, null, null, 200).path("status").asText())
        .isEqualTo("PARTIAL");
  }

  @Test
  void durableSseCursorDoesNotRestartOrRepeatOldEvents() throws Exception {
    String id = start();
    worker.dispatch();
    long last =
        jdbc.queryForObject(
            "SELECT MAX(sequence_id) FROM diagnosis_event WHERE session_id=?", Long.class, id);
    var stream =
        mvc.perform(
                get("/api/v1/diagnoses/" + id + "/events")
                    .param("after", Long.toString(last))
                    .with(httpBasic("admin", "test-admin-password")))
            .andReturn();
    stream.getAsyncResult(4000);
    var response = stream.getResponse();
    assertThat(response.getStatus()).isEqualTo(200);
    assertThat(response.getContentType()).startsWith("text/event-stream");
    assertThat(response.getContentAsString())
        .contains("heartbeat")
        .doesNotContain("event: progress");
    verify(gateway, never()).generate(any(), anyList());
  }

  @Test
  void openSseReceivesNewToolAndTerminalEventsAndReplaysAfterDisconnect() throws Exception {
    String id = start();
    var firstEvent = meters.timer("oncall.diagnosis.first_event.latency");
    long before = firstEvent.count();
    String path = "/api/v1/diagnoses/" + id + "/events";
    var stream = mvc.perform(get(path).with(httpBasic("admin", "test-admin-password"))).andReturn();
    assertThat(stream.getRequest().isAsyncStarted()).isTrue();

    jdbc.update(
        "INSERT INTO diagnosis_event(session_id,status,stage,occurred_at) VALUES(?,'QUEUED','TOOL_QUERY_METRICS_STARTED',CURRENT_TIMESTAMP)",
        id);
    long toolSequence =
        jdbc.queryForObject(
            "SELECT MAX(sequence_id) FROM diagnosis_event WHERE session_id=?", Long.class, id);
    long deadline = System.nanoTime() + java.time.Duration.ofSeconds(4).toNanos();
    var response = stream.getResponse();
    while (!response.getContentAsString().contains("TOOL_QUERY_METRICS_STARTED")
        && System.nanoTime() < deadline) Thread.sleep(20);
    assertThat(response.getContentAsString())
        .contains("heartbeat", "event:tool", "TOOL_QUERY_METRICS_STARTED")
        .doesNotContain("event:terminal");
    assertThat(stream.getRequest().isAsyncStarted()).isTrue();

    mvc.perform(
        post("/api/v1/diagnoses/" + id + "/cancel")
            .with(httpBasic("admin", "test-admin-password"))
            .header("X-OnCall-Client", "web"));
    stream.getAsyncResult(4000);
    assertThat(response.getContentAsString()).contains("event:terminal", "CANCELLED");

    var replay =
        mvc.perform(
                get(path)
                    .header("Last-Event-ID", Long.toString(toolSequence))
                    .with(httpBasic("admin", "test-admin-password")))
            .andReturn();
    replay.getAsyncResult(4000);
    assertThat(replay.getResponse().getContentAsString())
        .contains("event:terminal", "CANCELLED")
        .doesNotContain("TOOL_QUERY_METRICS_STARTED");
    assertThat(firstEvent.count()).isEqualTo(before + 1);
  }

  @Test
  void expiredModelLeaseFailsWithoutReplay() throws Exception {
    String id = start();
    jdbc.update(
        "UPDATE diagnosis_session SET status='GENERATING',lease_until=?,claim_token=? WHERE id=?",
        Timestamp.from(Instant.now().minusSeconds(1)),
        UUID.randomUUID().toString(),
        id);
    worker.dispatch();
    var result = request("/api/v1/diagnoses/" + id, null, null, 200);
    assertThat(result.path("errorCode").asText()).isEqualTo("DIAGNOSIS_LEASE_EXPIRED");
    verify(gateway, never()).generate(any(), anyList());
  }

  @Test
  void cancellationCannotBeOverwrittenByLateModelReply() throws Exception {
    publish();
    String id = start();
    when(gateway.generate(any(), anyList()))
        .thenAnswer(
            call -> {
              request("/api/v1/diagnoses/" + id + "/cancel", null, Map.of(), 200);
              return mapper.readTree("{\"summary\":\"late\"}");
            });
    worker.dispatch();
    assertThat(request("/api/v1/diagnoses/" + id, null, null, 200).path("status").asText())
        .isEqualTo("CANCELLED");
  }

  @Test
  void feedbackIsValidatedAndPersisted() throws Exception {
    String id = start();
    request("/api/v1/diagnoses/" + id + "/feedback", null, Map.of("value", "HELPFUL"), 409);
    worker.dispatch();
    var feedback =
        request(
            "/api/v1/diagnoses/" + id + "/feedback",
            null,
            Map.of("value", "INSUFFICIENT_EVIDENCE"),
            200);
    assertThat(feedback.path("feedback").asText()).isEqualTo("INSUFFICIENT_EVIDENCE");
    request("/api/v1/diagnoses/" + id + "/feedback", null, Map.of("value", "ARBITRARY"), 400);
  }

  @Test
  void crossIncidentRetryAndIdempotencyParameterChangeAreRejected() throws Exception {
    String id = start();
    request(
        "/api/v1/incidents/" + incident + "/diagnoses", "first", Map.of("expectedVersion", 1), 409);
    request("/api/v1/diagnoses/" + id + "/cancel", null, Map.of(), 200);
    String newIncident = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO incident(id,group_key,title,severity,status,service,environment,cluster_name,namespace_name,alert_count,version,first_occurred_at,last_observed_at) SELECT ?,?,title,severity,status,service,environment,cluster_name,namespace_name,alert_count,version,first_occurred_at,last_observed_at FROM incident WHERE id=?",
        newIncident,
        UUID.randomUUID().toString(),
        incident);
    request(
        "/api/v1/incidents/" + newIncident + "/diagnoses",
        "cross",
        Map.of("expectedVersion", 0, "retryOf", id),
        409);
  }

  @Test
  void nonexistentPreviewReturnsNotFound() throws Exception {
    request("/api/v1/incidents/" + UUID.randomUUID() + "/diagnosis-preview", null, null, 404);
  }

  @Test
  void globalModelLeasePreventsParallelWorkerCalls() throws Exception {
    publish();
    String id = start();
    var entered = new java.util.concurrent.CountDownLatch(1);
    var release = new java.util.concurrent.CountDownLatch(1);
    when(gateway.generate(any(), anyList()))
        .thenAnswer(
            call -> {
              entered.countDown();
              if (!release.await(10, java.util.concurrent.TimeUnit.SECONDS))
                throw new IllegalStateException("timeout");
              return mapper.readTree("{\"summary\":\"result\"}");
            });
    var running = java.util.concurrent.CompletableFuture.runAsync(worker::dispatch);
    try {
      assertThat(entered.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
      worker.dispatch();
      verify(gateway, times(1)).generate(any(), anyList());
    } finally {
      release.countDown();
      running.get(10, java.util.concurrent.TimeUnit.SECONDS);
    }
    assertThat(request("/api/v1/diagnoses/" + id, null, null, 200).path("status").asText())
        .isEqualTo("COMPLETED");
  }

  @Test
  void closedIncidentCannotStartDiagnosis() throws Exception {
    jdbc.update("UPDATE incident SET status='CLOSED' WHERE id=?", incident);
    request(
        "/api/v1/incidents/" + incident + "/diagnoses",
        "closed",
        Map.of("expectedVersion", 0),
        409);
  }

  @Test
  void activeRetryIsRejectedAndRetryChainIsLimited() throws Exception {
    String id = start();
    request(
        "/api/v1/incidents/" + incident + "/diagnoses",
        "active-retry",
        Map.of("expectedVersion", 0, "retryOf", id),
        409);
    request("/api/v1/diagnoses/" + id + "/cancel", null, Map.of(), 200);
    jdbc.update("UPDATE diagnosis_session SET attempt=3 WHERE id=?", id);
    request(
        "/api/v1/incidents/" + incident + "/diagnoses",
        "limited-retry",
        Map.of("expectedVersion", 0, "retryOf", id),
        429);
  }

  @Test
  void snapshotRemainsImmutableWhenIncidentChanges() throws Exception {
    var preview = request("/api/v1/incidents/" + incident + "/diagnosis-preview", null, null, 200);
    assertThat(preview.path("includedAlerts").asInt()).isZero();
    String id = start();
    jdbc.update("UPDATE incident SET title='Changed title',version=version+1 WHERE id=?", incident);
    var session = request("/api/v1/diagnoses/" + id, null, null, 200);
    assertThat(session.path("snapshot").path("incident").path("title").asText())
        .isEqualTo("HikariPool timeout");
    assertThat(session.path("snapshot").path("incident").path("version").asInt()).isZero();
  }

  @Test
  void operatorCannotCancelAnothersSessionDespiteIncidentAccess() throws Exception {
    String id = start();
    var response =
        mvc.perform(
                post("/api/v1/diagnoses/" + id + "/cancel")
                    .with(httpBasic("operator", "test-operator-password"))
                    .header("X-OnCall-Client", "web"))
            .andReturn()
            .getResponse();
    assertThat(response.getStatus()).isEqualTo(403);
  }

  @Test
  void modelProfileChangeFailsWithoutInvokingNewProvider() throws Exception {
    String id = start();
    when(gateway.provider()).thenReturn("EXTERNAL");
    worker.dispatch();
    var result = request("/api/v1/diagnoses/" + id, null, null, 200);
    assertThat(result.path("errorCode").asText()).isEqualTo("DIAGNOSIS_PROFILE_CHANGED");
    verify(gateway, never()).generate(any(), anyList());
  }

  @Test
  void sameKeyStillReturnsFinishedSessionWithoutNewModelCalls() throws Exception {
    String id = start();
    worker.dispatch();
    var repeated =
        request(
            "/api/v1/incidents/" + incident + "/diagnoses",
            "first",
            Map.of("expectedVersion", 0),
            202);
    assertThat(repeated.path("sessionId").asText()).isEqualTo(id);
    assertThat(repeated.path("status").asText()).isEqualTo("PARTIAL");
  }

  @Test
  void eventReplayReturnsProgressAndRejectsInvalidCursor() throws Exception {
    String id = start();
    worker.dispatch();
    var stream =
        mvc.perform(
                get("/api/v1/diagnoses/" + id + "/events")
                    .with(httpBasic("admin", "test-admin-password")))
            .andReturn();
    stream.getAsyncResult(4000);
    var response = stream.getResponse();
    assertThat(response.getContentAsString()).contains("event:progress").contains("QUEUED");
    response =
        mvc.perform(
                get("/api/v1/diagnoses/" + id + "/events")
                    .header("Last-Event-ID", "bad")
                    .with(httpBasic("admin", "test-admin-password")))
            .andReturn()
            .getResponse();
    assertThat(response.getStatus()).isEqualTo(400);
  }

  @Test
  void negativeLastEventIdIsRejected() throws Exception {
    String id = start();
    var response =
        mvc.perform(
                get("/api/v1/diagnoses/" + id + "/events")
                    .header("Last-Event-ID", "-1")
                    .with(httpBasic("admin", "test-admin-password")))
            .andReturn()
            .getResponse();
    assertThat(response.getStatus()).isEqualTo(400);
  }

  private void cloneSession(String source, String targetIncident, String status) {
    jdbc.update(
        "INSERT INTO diagnosis_session(id,incident_id,requested_by,status,stage,snapshot_json,evidence_json,model,provider,prompt_version,attempt,created_at) SELECT ?,?,requested_by,?,stage,snapshot_json,evidence_json,model,provider,prompt_version,attempt,created_at FROM diagnosis_session WHERE id=?",
        UUID.randomUUID().toString(),
        targetIncident,
        status,
        source);
  }

  @Test
  void globalQueueLimitRejectsNewIncidentWithoutDroppingExistingTasks() throws Exception {
    String id = start();
    for (int i = 0; i < 19; i++) cloneSession(id, incident, "QUEUED");
    String other = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO incident(id,group_key,title,severity,status,service,environment,cluster_name,namespace_name,alert_count,version,first_occurred_at,last_observed_at) SELECT ?,?,title,severity,status,service,environment,cluster_name,namespace_name,alert_count,version,first_occurred_at,last_observed_at FROM incident WHERE id=?",
        other,
        UUID.randomUUID().toString(),
        incident);
    request("/api/v1/incidents/" + other + "/diagnoses", "full", Map.of("expectedVersion", 0), 429);
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM diagnosis_session", Integer.class))
        .isEqualTo(20);
  }

  @Test
  void perIncidentHourlyLimitBoundsRepeatedCancelledTasks() throws Exception {
    String id = start();
    request("/api/v1/diagnoses/" + id + "/cancel", null, Map.of(), 200);
    for (int i = 0; i < 9; i++) cloneSession(id, incident, "CANCELLED");
    request(
        "/api/v1/incidents/" + incident + "/diagnoses",
        "rate-limited",
        Map.of("expectedVersion", 0),
        429);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "DIAGNOSIS_REPORT_EMPTY", "DIAGNOSIS_REPORT_TOO_LARGE", "DIAGNOSIS_REPORT_JSON_INVALID",
        "DIAGNOSIS_REPORT_JSON_TRAILING", "DIAGNOSIS_REPORT_FIELDS_INVALID",
            "DIAGNOSIS_REPORT_ARRAY_INVALID",
        "DIAGNOSIS_REPORT_TEXT_INVALID", "DIAGNOSIS_REPORT_ENUM_INVALID",
            "DIAGNOSIS_REPORT_STEP_ORDER_INVALID",
        "DIAGNOSIS_REPORT_REFERENCE_UNKNOWN", "DIAGNOSIS_REPORT_REFERENCE_DUPLICATE",
            "DIAGNOSIS_REPORT_EVIDENCE_INVALID"
      })
  void preciseValidationCodesPersistAndRetriesPreserveOriginalHistory(String code)
      throws Exception {
    publish();
    when(gateway.generate(any(), anyList()))
        .thenThrow(new BusinessException(503, code, "private-model-payload-do-not-expose"));
    String first = start();
    worker.dispatch();
    var failure = request("/api/v1/diagnoses/" + first, null, null, 200);
    assertThat(failure.path("status").asText()).isEqualTo("FAILED");
    assertThat(failure.path("errorCode").asText()).isEqualTo(code);
    assertThat(failure.path("report").isNull()).isTrue();
    assertThat(failure.toString()).doesNotContain("private-model-payload");
    doThrow(new BusinessException(503, "LLM_UNAVAILABLE", "private-second-payload"))
        .when(gateway)
        .generate(any(), anyList());
    var retry =
        request(
            "/api/v1/incidents/" + incident + "/diagnoses",
            "validation-retry",
            Map.of("expectedVersion", 0, "retryOf", first),
            202);
    String next = retry.path("sessionId").asText();
    assertThat(next).isNotEqualTo(first);
    worker.dispatch();
    assertThat(request("/api/v1/diagnoses/" + next, null, null, 200).path("errorCode").asText())
        .isEqualTo("LLM_UNAVAILABLE");
    var original = request("/api/v1/diagnoses/" + first, null, null, 200);
    assertThat(original.path("errorCode").asText()).isEqualTo(code);
    assertThat(original.path("report").isNull()).isTrue();
    assertThat(request("/api/v1/incidents/" + incident + "/diagnoses", null, null, 200).size())
        .isEqualTo(2);
  }

  @ParameterizedTest
  @org.junit.jupiter.params.provider.NullSource
  @ValueSource(strings = {"DIAGNOSIS_REPORT_SECRET"})
  void unknownValidationLookingCodeCannotBypassSafeCodeWhitelist(String code) throws Exception {
    publish();
    when(gateway.generate(any(), anyList()))
        .thenThrow(new BusinessException(503, code, "secret-raw-response"));
    String id = start();
    worker.dispatch();
    var failure = request("/api/v1/diagnoses/" + id, null, null, 200);
    assertThat(failure.path("errorCode").asText()).isEqualTo("DIAGNOSIS_GENERATION_FAILED");
    assertThat(failure.path("report").isNull()).isTrue();
    assertThat(failure.toString()).doesNotContain("secret-raw-response", "DIAGNOSIS_REPORT_SECRET");
  }
}
