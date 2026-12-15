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
import io.oncall.alert.diagnosis.model.*;
import io.oncall.alert.knowledge.*;
import io.oncall.alert.tools.*;
import io.oncall.alert.tools.ToolModels.*;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:adaptiveflow;MODE=MySQL;DB_CLOSE_DELAY=-1",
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
      "oncall.diagnosis.graph.adaptive-enabled=true",
      "oncall.vector.enabled=false",
      "oncall.requests-per-minute=20000"
    })
@AutoConfigureMockMvc
class DiagnosisAdaptiveFlowTest {
  @Autowired MockMvc mvc;
  @Autowired JdbcTemplate jdbc;
  @Autowired ObjectMapper mapper;
  @Autowired DiagnosisWorker worker;
  @Autowired KnowledgeWorker kbWorker;
  @Autowired DiagnosisReportParser parser;
  @MockitoBean DiagnosisModelGateway gateway;
  @MockitoBean ToolConnector connector;
  @Autowired DiagnosisGraphService graph;
  String incident;

  @BeforeEach
  void setup() throws Exception {
    for (String table :
        List.of(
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
    when(gateway.model()).thenReturn("fixture-model");
    when(gateway.provider()).thenReturn("LOCAL");
    when(gateway.promptVersion()).thenReturn("fixture-tools-v1");
    incident = UUID.randomUUID().toString();
    var now = Timestamp.from(Instant.now());
    jdbc.update(
        "INSERT INTO incident(id,group_key,title,severity,status,service,environment,cluster_name,namespace_name,alert_count,version,first_occurred_at,last_observed_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)",
        incident,
        UUID.randomUUID().toString(),
        "HikariPool timeout",
        "SEV2",
        "OPEN",
        "oncall-alert-service",
        "dev",
        "test",
        "test",
        0,
        0,
        now,
        now);
    api("/tool-targets", "POST", target(true, 0L), 200);
    when(connector.execute(any(), any()))
        .thenAnswer(
            call -> {
              ToolRequest request = call.getArgument(1);
              return fixture(request);
            });
    when(gateway.generate(any(), anyList(), anyList()))
        .thenAnswer(
            call -> {
              List<KnowledgeSearch.Hit> kb = call.getArgument(1);
              List<Evidence> live = call.getArgument(2);
              String refs =
                  mapper.writeValueAsString(
                      List.of(kb.getFirst().chunkId(), live.getFirst().evidenceId()));
              String json =
                  "{\"summary\":\"有只读观测但未确认根因\",\"possibleCauses\":[{\"title\":\"待验证假设\",\"confidence\":\"LOW\",\"reason\":\"参考知识和本次观测\",\"evidenceIds\":"
                      + refs
                      + "}],\"troubleshootingSteps\":[{\"order\":1,\"action\":\"人工核查\",\"expectedObservation\":\"确认时间范围\",\"riskLevel\":\"LOW\"}],\"limitations\":[\"未确认根因\"]}";
              return parser.parse(json, kb, live);
            });
  }

  ToolOutcome fixture(ToolRequest request) {
    var now = Instant.now();
    return switch (request.tool()) {
      case "query_metrics" ->
          new ToolOutcome(
              "PARTIAL",
              "CURRENT_SNAPSHOT_ONLY",
              "METRIC_OBSERVATION",
              "MOCK",
              "明确模拟的当前快照",
              List.of(new Observation("heap_used_bytes", "100", "bytes", now, null)));
      case "health_check" ->
          new ToolOutcome(
              "SUCCESS",
              "OK",
              "HEALTH_RESULT",
              "MOCK",
              "明确模拟的健康",
              List.of(new Observation("health_status", "UP", null, now, null)));
      case "get_deployment" ->
          new ToolOutcome(
              "SUCCESS",
              "OK",
              "DEPLOYMENT_INFO",
              "MOCK",
              "明确模拟的部署",
              List.of(new Observation("version", "fixture", null, now, null)));
      case "query_traces" ->
          new ToolOutcome(
              "NOT_CONFIGURED",
              "NOT_CONFIGURED",
              "TRACE_OBSERVATION",
              "CONFIGURATION",
              "未配置",
              List.of());
      default ->
          new ToolOutcome(
              "NOT_CONFIGURED", "NOT_CONFIGURED", "LOG_SAMPLE", "CONFIGURATION", "未配置", List.of());
    };
  }

  Map<String, Object> target(boolean enabled, long version) {
    return Map.of(
        "service",
        "oncall-alert-service",
        "environment",
        "dev",
        "displayName",
        "测试自身服务",
        "enabled",
        enabled,
        "provider",
        "SELF",
        "healthUrl",
        "http://127.0.0.1:8080/actuator/health",
        "expectedVersion",
        version);
  }

  JsonNode api(String path, String method, Object body, int expected) throws Exception {
    var request = "POST".equals(method) ? post("/api/v1" + path) : get("/api/v1" + path);
    request.with(httpBasic("admin", "test-admin-password")).header("X-OnCall-Client", "web");
    if (body != null)
      request.contentType("application/json").content(mapper.writeValueAsBytes(body));
    var response = mvc.perform(request).andReturn().getResponse();
    assertThat(response.getStatus()).as(path).isEqualTo(expected);
    return mapper.readTree(response.getContentAsString()).path("data");
  }

  String start() throws Exception {
    var response =
        mvc.perform(
                post("/api/v1/incidents/" + incident + "/diagnoses")
                    .with(httpBasic("admin", "test-admin-password"))
                    .header("X-OnCall-Client", "web")
                    .header("Idempotency-Key", UUID.randomUUID().toString())
                    .contentType("application/json")
                    .content("{\"expectedVersion\":0}"))
            .andReturn()
            .getResponse();
    assertThat(response.getStatus()).isEqualTo(202);
    return mapper.readTree(response.getContentAsString()).path("data").path("sessionId").asText();
  }

  void publish() throws Exception {
    var accepted =
        api(
            "/knowledge/documents",
            "POST",
            Map.of(
                "title",
                "HikariPool timeout",
                "docType",
                "RUNBOOK",
                "service",
                "oncall-alert-service",
                "environment",
                "dev",
                "visibility",
                "SCOPE",
                "filename",
                "pool.md",
                "content",
                "# HikariPool timeout\n人工核查连接池与当前观测，不执行命令。"),
            202);
    kbWorker.dispatch();
    var doc = api("/knowledge/documents/" + accepted.path("docId").asText(), "GET", null, 200);
    api(
        "/knowledge/documents/" + accepted.path("docId").asText() + "/publish",
        "POST",
        Map.of(
            "versionId",
            accepted.path("versionId").asText(),
            "expectedVersion",
            doc.path("version").asLong()),
        200);
  }

  @Test
  void selectedSubsetChargesIndividualCallsAndIgnoresUnselectedMissingTools() throws Exception {
    publish();
    when(gateway.plan(any(), anyList(), anyList())).thenReturn(List.of("health_check"));
    String id = start();
    worker.dispatch();
    var result = api("/diagnoses/" + id, "GET", null, 200);
    assertThat(result.path("status").asText())
        .as(result.toString() + graph.view(id))
        .isEqualTo("PARTIAL");
    assertThat(api("/diagnoses/" + id + "/tool-calls", "GET", null, 200)).hasSize(2);
    var view = graph.view(id);
    assertThat(view.graphVersion()).isEqualTo("readonly-adaptive-v1");
    assertThat(view.toolReservations()).isEqualTo(2);
    assertThat(view.modelReservations()).isEqualTo(2);
    assertThat(view.stepCount()).isEqualTo(1);
    assertThat(graph.completed(id, "SELECT_TOOL_HEALTH_CHECK")).isTrue();
    assertThat(graph.completed(id, "CHECK_EVIDENCE_HEALTH_CHECK")).isTrue();
  }

  @Test
  void emptyPlanIsExplicitPartialWithoutToolCalls() throws Exception {
    publish();
    when(gateway.plan(any(), anyList(), anyList())).thenReturn(List.of());
    when(gateway.generate(any(), anyList()))
        .thenReturn(
            mapper
                .createObjectNode()
                .put("summary", "Only historical knowledge")
                .set("limitations", mapper.createArrayNode().add("Unconfirmed")));
    String id = start();
    worker.dispatch();
    var result = api("/diagnoses/" + id, "GET", null, 200);
    assertThat(result.path("status").asText()).isEqualTo("PARTIAL");
    assertThat(result.path("errorCode").asText()).isEqualTo("DIAGNOSIS_TOOLS_PARTIAL");
    assertThat(graph.view(id).toolReservations()).isEqualTo(1);
    verifyNoInteractions(connector);
  }

  @Test
  void invalidPlanCannotInvokeAnyToolOrFinalModel() throws Exception {
    publish();
    when(gateway.plan(any(), anyList(), anyList()))
        .thenReturn(List.of("health_check", "health_check"));
    String id = start();
    worker.dispatch();
    var result = api("/diagnoses/" + id, "GET", null, 200);
    assertThat(result.path("errorCode").asText()).isEqualTo("DIAGNOSIS_INVALID_TOOL_PLAN");
    verifyNoInteractions(connector);
    verify(gateway, never()).generate(any(), anyList(), anyList());
  }

  @Test
  void noKnowledgeSkipsPlannerAndAllLiveTools() throws Exception {
    String id = start();
    worker.dispatch();
    assertThat(api("/diagnoses/" + id, "GET", null, 200).path("status").asText())
        .isEqualTo("PARTIAL");
    verify(gateway, never()).plan(any(), anyList(), anyList());
    verifyNoInteractions(connector);
  }

  @Test
  void completedPlanIsPersistedSeparatelyFromFinalReport() throws Exception {
    publish();
    when(gateway.plan(any(), anyList(), anyList())).thenReturn(List.of("health_check"));
    String id = start();
    worker.dispatch();
    assertThat(graph.plan(id).path("tools").get(0).asText()).isEqualTo("health_check");
    assertThat(graph.output(id))
        .as(api("/diagnoses/" + id, "GET", null, 200).toString() + graph.view(id))
        .isNotNull();
    assertThat(graph.output(id).path("summary").asText()).isNotBlank();
    verify(gateway, times(1)).plan(any(), anyList(), anyList());
  }

  @Test
  void realRemoteMetricsAndTraceCoverageStopsRemainingPlannedTools() throws Exception {
    publish();
    when(gateway.plan(any(), anyList(), anyList()))
        .thenReturn(List.of("query_metrics", "query_traces", "search_logs"));
    doAnswer(
            call -> {
              ToolRequest request = call.getArgument(1);
              return new ToolOutcome(
                  "SUCCESS",
                  "OK",
                  request.tool().equals("query_metrics")
                      ? "METRIC_OBSERVATION"
                      : "TRACE_OBSERVATION",
                  "REAL_REMOTE",
                  "Authorized remote observation",
                  List.of(new Observation("query", "1", "count", Instant.now(), null)));
            })
        .when(connector)
        .execute(any(), any());
    String id = start();
    worker.dispatch();
    var calls = api("/diagnoses/" + id + "/tool-calls", "GET", null, 200);
    assertThat(calls).hasSize(3);
    assertThat(graph.view(id).toolReservations()).isEqualTo(3);
    assertThat(graph.view(id).stepCount()).isEqualTo(2);
    assertThat(graph.view(id).stopReason()).isEqualTo("STOP_SUFFICIENT_REMOTE");
    assertThat(graph.completed(id, "RUN_TOOL_SEARCH_LOGS")).isFalse();
  }

  @Test
  void localHealthAndDeploymentNeverTriggerRemoteSufficiency() throws Exception {
    publish();
    when(gateway.plan(any(), anyList(), anyList()))
        .thenReturn(List.of("health_check", "get_deployment", "query_traces"));
    doAnswer(
            call -> {
              ToolRequest request = call.getArgument(1);
              if (request.tool().equals("query_traces")) return fixture(request);
              return new ToolOutcome(
                  "SUCCESS",
                  "OK",
                  request.tool().equals("health_check") ? "HEALTH_RESULT" : "DEPLOYMENT_INFO",
                  "REAL_LOCAL",
                  "Current local observation",
                  List.of(new Observation("state", "UP", null, Instant.now(), null)));
            })
        .when(connector)
        .execute(any(), any());
    String id = start();
    worker.dispatch();
    assertThat(graph.completed(id, "RUN_TOOL_QUERY_TRACES")).isTrue();
    assertThat(graph.view(id).stopReason()).isEqualTo("STOP_PLAN_EXHAUSTED");
    assertThat(api("/diagnoses/" + id, "GET", null, 200).path("status").asText())
        .isEqualTo("PARTIAL");
  }

  @Test
  void completedPlanAndToolRecoverWithoutReplanningOrRecalling() throws Exception {
    publish();
    when(gateway.plan(any(), anyList(), anyList())).thenReturn(List.of("health_check"));
    String id = start();
    worker.dispatch();
    var before = graph.view(id);
    jdbc.update(
        "DELETE FROM diagnosis_graph_step WHERE session_id=? AND node IN ('SUMMARIZE','FINALIZE')",
        id);
    jdbc.update(
        "UPDATE diagnosis_graph_checkpoint SET status='READY',node='CHECK_EVIDENCE_HEALTH_CHECK',result_json=NULL,model_reserved=1 WHERE session_id=?",
        id);
    jdbc.update(
        "UPDATE diagnosis_session SET status='RETRIEVING',stage='RETRIEVING',report_json=NULL,error_code=NULL,completed_at=NULL,claim_token='expired',lease_until=? WHERE id=?",
        Timestamp.from(Instant.now().minusSeconds(1)),
        id);
    clearInvocations(gateway, connector);
    worker.dispatch();
    var recovered = graph.view(id);
    assertThat(recovered.fencingToken()).isGreaterThan(before.fencingToken());
    assertThat(recovered.toolReservations()).isEqualTo(before.toolReservations());
    verify(gateway, never()).plan(any(), anyList(), anyList());
    verifyNoInteractions(connector);
    assertThat(api("/diagnoses/" + id, "GET", null, 200).path("report").isNull()).isFalse();
  }

  @Test
  void changedTargetDuringRecoveredPlanCannotProduceReport() throws Exception {
    publish();
    when(gateway.plan(any(), anyList(), anyList())).thenReturn(List.of("health_check"));
    String id = start();
    worker.dispatch();
    jdbc.update(
        "DELETE FROM diagnosis_graph_step WHERE session_id=? AND node IN ('SUMMARIZE','FINALIZE')",
        id);
    jdbc.update(
        "UPDATE diagnosis_graph_checkpoint SET status='READY',result_json=NULL,model_reserved=1 WHERE session_id=?",
        id);
    jdbc.update(
        "UPDATE diagnosis_session SET status='RETRIEVING',stage='RETRIEVING',report_json=NULL,error_code=NULL,claim_token='expired',lease_until=? WHERE id=?",
        Timestamp.from(Instant.now().minusSeconds(1)),
        id);
    jdbc.update("UPDATE tool_target SET version=version+1");
    clearInvocations(gateway, connector);
    worker.dispatch();
    var view = api("/diagnoses/" + id, "GET", null, 200);
    assertThat(view.path("errorCode").asText()).isEqualTo("DIAGNOSIS_EVIDENCE_REVOKED");
    assertThat(view.path("report").isNull()).isTrue();
    verifyNoInteractions(connector);
    verify(gateway, never()).plan(any(), anyList(), anyList());
  }

  @Test
  void cancellationAfterFirstToolPreventsNextSelectionAndSummary() throws Exception {
    publish();
    when(gateway.plan(any(), anyList(), anyList()))
        .thenReturn(List.of("health_check", "get_deployment"));
    String id = start();
    doAnswer(
            call -> {
              api("/diagnoses/" + id + "/cancel", "POST", Map.of(), 200);
              return fixture(call.getArgument(1));
            })
        .when(connector)
        .execute(any(), any());
    worker.dispatch();
    assertThat(api("/diagnoses/" + id, "GET", null, 200).path("status").asText())
        .isEqualTo("CANCELLED");
    assertThat(graph.completed(id, "RUN_TOOL_GET_DEPLOYMENT")).isFalse();
    verify(gateway, never()).generate(any(), anyList(), anyList());
  }

  @Test
  void insufficientModelBudgetDoesNotCallPlannerAndKeepsKnowledgePartial() throws Exception {
    publish();
    String id = start();
    String token = UUID.randomUUID().toString();
    jdbc.update(
        "UPDATE diagnosis_session SET status='RETRIEVING',claim_token=?,lease_until=? WHERE id=?",
        token,
        Timestamp.from(Instant.now().plusSeconds(30)),
        id);
    graph.beginClaim(id, token);
    jdbc.update("UPDATE diagnosis_graph_checkpoint SET max_models=1 WHERE session_id=?", id);
    jdbc.update(
        "UPDATE diagnosis_session SET status='RETRIEVING',lease_until=? WHERE id=?",
        Timestamp.from(Instant.now().minusSeconds(1)),
        id);
    worker.dispatch();
    var view = api("/diagnoses/" + id, "GET", null, 200);
    assertThat(view.path("status").asText()).isEqualTo("PARTIAL");
    assertThat(view.path("errorCode").asText()).isEqualTo("DIAGNOSIS_GRAPH_BUDGET_EXHAUSTED");
    verify(gateway, never()).plan(any(), anyList(), anyList());
    verifyNoInteractions(connector);
  }
}
