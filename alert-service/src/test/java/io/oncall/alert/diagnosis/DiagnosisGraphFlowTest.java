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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.oncall.alert.diagnosis.model.DiagnosisModelGateway;
import io.oncall.alert.knowledge.KnowledgeSearch;
import io.oncall.alert.tools.ToolConnector;
import io.oncall.common.BusinessException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:diagnosisgraph;MODE=MySQL;DB_CLOSE_DELAY=-1",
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
      "oncall.tools.enabled=true",
      "oncall.vector.enabled=false",
      "oncall.requests-per-minute=20000",
      "oncall.diagnosis.graph.max-tools=1",
      "oncall.diagnosis.graph.max-models=1",
      "oncall.diagnosis.graph.max-steps=2"
    })
@AutoConfigureMockMvc
class DiagnosisGraphFlowTest {
  @Autowired MockMvc mvc;
  @Autowired JdbcTemplate jdbc;
  @Autowired ObjectMapper mapper;
  @Autowired DiagnosisWorker worker;
  @Autowired io.oncall.alert.knowledge.KnowledgeWorker kbWorker;
  @Autowired DiagnosisGraphService graph;
  @MockitoBean DiagnosisModelGateway gateway;
  @MockitoBean ToolConnector connector;
  @MockitoSpyBean KnowledgeSearch search;
  String incident;

  @BeforeEach
  void setup() {
    for (String table :
        List.of(
            "diagnosis_graph_step",
            "diagnosis_graph_checkpoint",
            "tool_evidence",
            "tool_call",
            "tool_target",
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
    when(gateway.model()).thenReturn("fixture-graph-model");
    when(gateway.provider()).thenReturn("LOCAL");
    when(gateway.promptVersion()).thenReturn("fixture-graph-v1");
    incident = UUID.randomUUID().toString();
    var now = Timestamp.from(Instant.now());
    jdbc.update(
        "INSERT INTO incident(id,group_key,title,severity,status,service,environment,cluster_name,namespace_name,alert_count,version,first_occurred_at,last_observed_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)",
        incident,
        UUID.randomUUID().toString(),
        "Database pool timeout",
        "P1",
        "OPEN",
        "order-service",
        "dev",
        "local",
        "default",
        0,
        0,
        now,
        now);
  }

  JsonNode api(String path, Object body, String username, int expected) throws Exception {
    var request = body == null ? get("/api/v1" + path) : post("/api/v1" + path);
    request
        .with(
            httpBasic(
                username,
                "admin".equals(username) ? "test-admin-password" : "test-operator-password"))
        .header("X-OnCall-Client", "web")
        .header("Idempotency-Key", UUID.randomUUID().toString());
    if (body != null)
      request.contentType("application/json").content(mapper.writeValueAsBytes(body));
    var response = mvc.perform(request).andReturn().getResponse();
    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(expected);
    return mapper.readTree(response.getContentAsString()).path("data");
  }

  String start() throws Exception {
    return api("/incidents/" + incident + "/diagnoses", Map.of("expectedVersion", 0), "admin", 202)
        .path("sessionId")
        .asText();
  }

  String claimed(String id) {
    String token = UUID.randomUUID().toString();
    jdbc.update(
        "UPDATE diagnosis_session SET status='RETRIEVING',stage='RETRIEVING',claim_token=?,lease_until=? WHERE id=?",
        token,
        Timestamp.from(Instant.now().plusSeconds(60)),
        id);
    graph.beginClaim(id, token);
    return token;
  }

  void expire(String id) {
    jdbc.update(
        "UPDATE diagnosis_session SET lease_until=? WHERE id=?",
        Timestamp.from(Instant.now().minusSeconds(1)),
        id);
  }

  int count(String table, String id, String suffix) {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM " + table + " WHERE session_id=?" + suffix, Integer.class, id);
  }

  @Test
  void toolBudgetIsPersistedBeforeWorkerCanCallConnector() throws Exception {
    String id = start();
    worker.dispatch();
    var session = api("/diagnoses/" + id, null, "admin", 200);
    assertThat(session.path("status").asText()).isIn("FAILED", "PARTIAL");
    assertThat(session.path("errorCode").asText()).isEqualTo("DIAGNOSIS_GRAPH_BUDGET_EXHAUSTED");
    assertThat(
            jdbc.queryForObject(
                "SELECT tool_reserved FROM diagnosis_graph_checkpoint WHERE session_id=?",
                Integer.class,
                id))
        .isEqualTo(1);
    assertThat(count("diagnosis_graph_step", id, " AND status='RUNNING'")).isZero();
    verifyNoInteractions(connector);
    verify(gateway, never()).generate(any(), anyList());
    verify(gateway, never()).generate(any(), anyList(), anyList());
  }

  @Test
  void completedCheckpointsKeepBudgetAndAreNotExecutedTwice() throws Exception {
    String id = start(), token = claimed(id);
    assertThat(graph.begin(id, token, "RETRIEVE_KB", 1, 0, 0)).isTrue();
    graph.complete(id, token, "RETRIEVE_KB", null);
    assertThat(graph.completed(id, "RETRIEVE_KB")).isTrue();
    expire(id);
    assertThat(graph.recover(id)).isTrue();
    String next = claimed(id);
    assertThat(next).isNotEqualTo(token);
    assertThat(graph.begin(id, next, "RETRIEVE_KB", 1, 0, 0)).isFalse();
    assertThat(count("diagnosis_graph_step", id, " AND node='RETRIEVE_KB'")).isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT tool_reserved FROM diagnosis_graph_checkpoint WHERE session_id=?",
                Integer.class,
                id))
        .isEqualTo(1);
    verifyNoInteractions(connector);
  }

  @Test
  void inFlightRequestIsInterruptedRatherThanSilentlyReplayed() throws Exception {
    String id = start(), token = claimed(id);
    assertThat(graph.begin(id, token, "RUN_TOOLS", 1, 0, 1)).isTrue();
    expire(id);
    assertThat(graph.recover(id)).isFalse();
    assertThat(count("diagnosis_graph_step", id, " AND status='INTERRUPTED'")).isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT tool_reserved FROM diagnosis_graph_checkpoint WHERE session_id=?",
                Integer.class,
                id))
        .isEqualTo(1);
    verifyNoInteractions(connector);
  }

  @Test
  void staleClaimCannotPublishLateNodeOutput() throws Exception {
    String id = start(), stale = claimed(id);
    assertThat(graph.begin(id, stale, "LOAD_INCIDENT", 0, 0, 0)).isTrue();
    graph.complete(id, stale, "LOAD_INCIDENT", null);
    expire(id);
    assertThat(graph.recover(id)).isTrue();
    String current = claimed(id);
    assertThat(graph.begin(id, current, "SUMMARIZE", 0, 1, 0)).isTrue();
    assertThatThrownBy(
            () ->
                graph.complete(
                    id,
                    stale,
                    "SUMMARIZE",
                    mapper.createObjectNode().put("summary", "late private response")))
        .isInstanceOf(BusinessException.class)
        .satisfies(
            error ->
                assertThat(((BusinessException) error).code())
                    .isEqualTo("DIAGNOSIS_GRAPH_STALE_CLAIM"));
    assertThat(graph.completed(id, "SUMMARIZE")).isFalse();
    graph.complete(
        id, current, "SUMMARIZE", mapper.createObjectNode().put("summary", "current report"));
    assertThat(graph.output(id).path("summary").asText()).isEqualTo("current report");
  }

  @Test
  void modelAndStepBudgetsRemainHardLimits() throws Exception {
    String id = start(), token = claimed(id);
    assertThat(graph.begin(id, token, "QUERY_REWRITE", 0, 1, 1)).isTrue();
    graph.complete(id, token, "QUERY_REWRITE", null);
    assertThatThrownBy(() -> graph.begin(id, token, "SUMMARIZE", 0, 1, 0))
        .isInstanceOf(BusinessException.class)
        .satisfies(
            error ->
                assertThat(((BusinessException) error).code())
                    .isEqualTo("DIAGNOSIS_GRAPH_BUDGET_EXHAUSTED"));
    assertThat(
            jdbc.queryForObject(
                "SELECT model_reserved FROM diagnosis_graph_checkpoint WHERE session_id=?",
                Integer.class,
                id))
        .isEqualTo(1);
    assertThat(count("diagnosis_graph_step", id, " AND node='SUMMARIZE'")).isZero();
  }

  @Test
  void expiredDeadlineCannotBeResetByAnotherClaim() throws Exception {
    String id = start(), token = claimed(id);
    graph.begin(id, token, "LOAD_INCIDENT", 0, 0, 0);
    graph.complete(id, token, "LOAD_INCIDENT", null);
    jdbc.update(
        "UPDATE diagnosis_graph_checkpoint SET deadline_at=? WHERE session_id=?",
        Timestamp.from(Instant.now().minusSeconds(1)),
        id);
    expire(id);
    assertThat(graph.recover(id)).isFalse();
    assertThatThrownBy(() -> claimed(id))
        .isInstanceOf(BusinessException.class)
        .satisfies(
            error ->
                assertThat(((BusinessException) error).code())
                    .isEqualTo("DIAGNOSIS_GRAPH_DEADLINE_EXCEEDED"));
  }

  @Test
  void cancellationPreventsNextNodeAndLeavesTerminalSession() throws Exception {
    String id = start(), token = claimed(id);
    graph.begin(id, token, "LOAD_INCIDENT", 0, 0, 0);
    graph.complete(id, token, "LOAD_INCIDENT", null);
    api("/diagnoses/" + id + "/cancel", Map.of(), "admin", 200);
    assertThatThrownBy(() -> graph.begin(id, token, "RETRIEVE_KB", 1, 0, 0))
        .isInstanceOf(BusinessException.class);
    assertThat(count("diagnosis_graph_step", id, " AND node='RETRIEVE_KB'")).isZero();
    assertThat(api("/diagnoses/" + id, null, "admin", 200).path("status").asText())
        .isEqualTo("CANCELLED");
    verifyNoInteractions(connector);
  }

  @Test
  void stepsApiRechecksScopeAndDoesNotExposeModelPayload() throws Exception {
    String id = start(), token = claimed(id);
    graph.begin(id, token, "SUMMARIZE", 0, 1, 0);
    graph.complete(
        id, token, "SUMMARIZE", mapper.createObjectNode().put("summary", "private-model-payload"));
    var view = api("/diagnoses/" + id + "/steps", null, "admin", 200);
    assertThat(view.isNull()).isFalse();
    assertThat(view.toString()).doesNotContain(token, "private-model-payload");
    api("/diagnoses/" + id + "/steps", null, "operator", 200);
    jdbc.update("UPDATE incident SET service='private-service' WHERE id=?", incident);
    api("/diagnoses/" + id + "/steps", null, "operator", 403);
    api("/diagnoses/" + UUID.randomUUID() + "/steps", null, "admin", 404);
  }

  @Test
  void expiredLeaseCannotCompleteAnOtherwiseValidNode() throws Exception {
    String id = start(), token = claimed(id);
    graph.begin(id, token, "SUMMARIZE", 0, 1, 0);
    expire(id);
    assertThatThrownBy(
            () ->
                graph.complete(
                    id,
                    token,
                    "SUMMARIZE",
                    mapper.createObjectNode().put("summary", "expired reply")))
        .isInstanceOf(BusinessException.class)
        .satisfies(
            error ->
                assertThat(((BusinessException) error).code())
                    .isEqualTo("DIAGNOSIS_GRAPH_STALE_CLAIM"));
    assertThat(graph.completed(id, "SUMMARIZE")).isFalse();
  }

  @Test
  void stepBudgetCannotBeExceededByASecondIteration() throws Exception {
    String id = start(), token = claimed(id);
    graph.begin(id, token, "QUERY_REWRITE", 0, 0, 2);
    graph.complete(id, token, "QUERY_REWRITE", null);
    assertThatThrownBy(() -> graph.begin(id, token, "RUN_TOOLS", 0, 0, 1))
        .isInstanceOf(BusinessException.class)
        .satisfies(
            error ->
                assertThat(((BusinessException) error).code())
                    .isEqualTo("DIAGNOSIS_GRAPH_BUDGET_EXHAUSTED"));
    assertThat(
            jdbc.queryForObject(
                "SELECT step_count FROM diagnosis_graph_checkpoint WHERE session_id=?",
                Integer.class,
                id))
        .isEqualTo(2);
    assertThat(count("diagnosis_graph_step", id, " AND node='RUN_TOOLS'")).isZero();
  }

  @Test
  void workerLeaseAllowsRecoveryAndOldFinallyCannotReleaseReplacementOwner() throws Exception {
    String id = start(), replacement = UUID.randomUUID().toString();
    doAnswer(
            call -> {
              Instant lease =
                  jdbc.queryForObject(
                          "SELECT lease_until FROM diagnosis_session WHERE id=?",
                          Timestamp.class,
                          id)
                      .toInstant();
              Instant deadline =
                  jdbc.queryForObject(
                          "SELECT deadline_at FROM diagnosis_graph_checkpoint WHERE session_id=?",
                          Timestamp.class,
                          id)
                      .toInstant();
              assertThat(lease).isBefore(deadline.minusSeconds(60));
              jdbc.update(
                  "UPDATE diagnosis_session SET claim_token=?,lease_until=? WHERE id=?",
                  replacement,
                  Timestamp.from(Instant.now().plusSeconds(60)),
                  id);
              graph.beginClaim(id, replacement);
              jdbc.update(
                  "UPDATE diagnosis_dispatch_lock SET running_session_id=?,lease_until=?,claim_token=? WHERE id=1",
                  id,
                  Timestamp.from(Instant.now().plusSeconds(60)),
                  replacement);
              return call.callRealMethod();
            })
        .when(search)
        .search(any(), any(), any());
    worker.dispatch();
    assertThat(
            jdbc.queryForObject(
                "SELECT running_session_id FROM diagnosis_dispatch_lock WHERE id=1", String.class))
        .isEqualTo(id);
    assertThat(
            jdbc.queryForObject(
                "SELECT claim_token FROM diagnosis_session WHERE id=?", String.class, id))
        .isEqualTo(replacement);
    assertThat(graph.completed(id, "RETRIEVE_KB")).isFalse();
    verifyNoInteractions(connector);
  }

  @Test
  void recoveredWorkerReusesCompletedRetrievalAndPreservesReservations() throws Exception {
    String id = start(), token = claimed(id);
    graph.begin(id, token, "RETRIEVE_KB", 1, 0, 0);
    graph.complete(id, token, "RETRIEVE_KB", null);
    expire(id);
    worker.dispatch();
    assertThat(api("/diagnoses/" + id, null, "admin", 200).path("errorCode").asText())
        .isEqualTo("DIAGNOSIS_GRAPH_BUDGET_EXHAUSTED");
    assertThat(
            jdbc.queryForObject(
                "SELECT fencing_token FROM diagnosis_graph_checkpoint WHERE session_id=?",
                Long.class,
                id))
        .isEqualTo(2);
    assertThat(
            jdbc.queryForObject(
                "SELECT tool_reserved FROM diagnosis_graph_checkpoint WHERE session_id=?",
                Integer.class,
                id))
        .isEqualTo(1);
    assertThat(count("diagnosis_graph_step", id, " AND node='RETRIEVE_KB'")).isEqualTo(1);
    verify(search, never()).search(any(), any(), any());
    verifyNoInteractions(connector);
  }

  @Test
  void liveWorkerRenewsShortLeaseWithoutExtendingOverallDeadline() throws Exception {
    String id = start();
    doAnswer(
            call -> {
              Timestamp firstLease =
                  jdbc.queryForObject(
                      "SELECT lease_until FROM diagnosis_session WHERE id=?", Timestamp.class, id);
              Timestamp deadline =
                  jdbc.queryForObject(
                      "SELECT deadline_at FROM diagnosis_graph_checkpoint WHERE session_id=?",
                      Timestamp.class,
                      id);
              Thread.sleep(11_000);
              Timestamp renewedLease =
                  jdbc.queryForObject(
                      "SELECT lease_until FROM diagnosis_session WHERE id=?", Timestamp.class, id);
              assertThat(renewedLease.toInstant()).isAfter(firstLease.toInstant().plusSeconds(5));
              assertThat(
                      jdbc.queryForObject(
                          "SELECT deadline_at FROM diagnosis_graph_checkpoint WHERE session_id=?",
                          Timestamp.class,
                          id))
                  .isEqualTo(deadline);
              return call.callRealMethod();
            })
        .when(search)
        .search(any(), any(), any());
    worker.dispatch();
    assertThat(api("/diagnoses/" + id, null, "admin", 200).path("errorCode").asText())
        .isEqualTo("DIAGNOSIS_GRAPH_BUDGET_EXHAUSTED");
  }

  @Test
  void oldHeartbeatCannotRenewReplacementOwnersLease() throws Exception {
    String id = start(), replacement = UUID.randomUUID().toString();
    doAnswer(
            call -> {
              Timestamp replacementLease =
                  Timestamp.from(
                      Instant.now()
                          .plusSeconds(70)
                          .truncatedTo(java.time.temporal.ChronoUnit.MICROS));
              jdbc.update(
                  "UPDATE diagnosis_session SET claim_token=?,lease_until=? WHERE id=?",
                  replacement,
                  replacementLease,
                  id);
              graph.beginClaim(id, replacement);
              jdbc.update(
                  "UPDATE diagnosis_dispatch_lock SET running_session_id=?,lease_until=?,claim_token=? WHERE id=1",
                  id,
                  replacementLease,
                  replacement);
              Thread.sleep(11_000);
              assertThat(
                      jdbc.queryForObject(
                          "SELECT lease_until FROM diagnosis_session WHERE id=?",
                          Timestamp.class,
                          id))
                  .isEqualTo(replacementLease);
              assertThat(
                      jdbc.queryForObject(
                          "SELECT lease_until FROM diagnosis_dispatch_lock WHERE id=1",
                          Timestamp.class))
                  .isEqualTo(replacementLease);
              return call.callRealMethod();
            })
        .when(search)
        .search(any(), any(), any());
    worker.dispatch();
    assertThat(
            jdbc.queryForObject(
                "SELECT claim_token FROM diagnosis_dispatch_lock WHERE id=1", String.class))
        .isEqualTo(replacement);
    assertThat(graph.completed(id, "RETRIEVE_KB")).isFalse();
  }

  @Test
  void invalidQueuedCheckpointDoesNotBlockLaterValidTask() throws Exception {
    String invalid = start(), token = claimed(invalid);
    graph.begin(invalid, token, "LOAD_INCIDENT", 0, 0, 0);
    graph.complete(invalid, token, "LOAD_INCIDENT", null);
    jdbc.update(
        "UPDATE diagnosis_graph_checkpoint SET graph_version='incompatible-version' WHERE session_id=?",
        invalid);
    jdbc.update(
        "UPDATE diagnosis_session SET status='QUEUED',stage='QUEUED',claim_token=NULL,lease_until=NULL WHERE id=?",
        invalid);
    String other = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO incident(id,group_key,title,severity,status,service,environment,cluster_name,namespace_name,alert_count,version,first_occurred_at,last_observed_at) SELECT ?,?,title,severity,status,service,environment,cluster_name,namespace_name,alert_count,version,first_occurred_at,last_observed_at FROM incident WHERE id=?",
        other,
        UUID.randomUUID().toString(),
        incident);
    incident = other;
    String valid = start();
    worker.dispatch();
    assertThat(api("/diagnoses/" + invalid, null, "admin", 200).path("errorCode").asText())
        .isEqualTo("DIAGNOSIS_GRAPH_VERSION_CHANGED");
    assertThat(api("/diagnoses/" + valid, null, "admin", 200).path("errorCode").asText())
        .isEqualTo("DIAGNOSIS_GRAPH_BUDGET_EXHAUSTED");
    verify(search, times(1)).search(any(), any(), any());
  }

  @Test
  void budgetExhaustionWithAuthorizedKnowledgeProducesPartialManualReport() throws Exception {
    var accepted =
        api(
            "/knowledge/documents",
            Map.of(
                "title",
                "Database pool timeout",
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
                "# Database pool timeout\nInspect pool saturation manually. Never execute commands."),
            "admin",
            202);
    kbWorker.dispatch();
    var document =
        api("/knowledge/documents/" + accepted.path("docId").asText(), null, "admin", 200);
    api(
        "/knowledge/documents/" + accepted.path("docId").asText() + "/publish",
        Map.of(
            "versionId",
            accepted.path("versionId").asText(),
            "expectedVersion",
            document.path("version").asLong()),
        "admin",
        200);
    String id = start();
    worker.dispatch();
    var result = api("/diagnoses/" + id, null, "admin", 200);
    assertThat(result.path("status").asText()).isEqualTo("PARTIAL");
    assertThat(result.path("errorCode").asText()).isEqualTo("DIAGNOSIS_GRAPH_BUDGET_EXHAUSTED");
    assertThat(result.path("report").isNull()).isFalse();
    assertThat(result.path("evidence")).isNotEmpty();
    assertThat(result.path("report").path("possibleCauses")).isEmpty();
    verifyNoInteractions(connector);
    verify(gateway, never()).generate(any(), anyList());
    verify(gateway, never()).generate(any(), anyList(), anyList());
  }
}
