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
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:toolflow;MODE=MySQL;DB_CLOSE_DELAY=-1",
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
      "oncall.requests-per-minute=20000"
    })
@AutoConfigureMockMvc
class DiagnosisToolsFlowTest {
  @Autowired MockMvc mvc;
  @Autowired JdbcTemplate jdbc;
  @Autowired ObjectMapper mapper;
  @Autowired DiagnosisWorker worker;
  @Autowired KnowledgeWorker kbWorker;
  @Autowired DiagnosisReportParser parser;
  @MockitoBean DiagnosisModelGateway gateway;
  @MockitoBean ToolConnector connector;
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
  void mixedEvidencePartialAndTargetRevocationHideWholeReport() throws Exception {
    publish();
    String id = start();
    worker.dispatch();
    var view = api("/diagnoses/" + id, "GET", null, 200);
    assertThat(view.path("status").asText()).isEqualTo("PARTIAL");
    assertThat(view.path("errorCode").asText()).isEqualTo("DIAGNOSIS_TOOLS_PARTIAL");
    assertThat(view.path("report").path("toolSources")).hasSize(1);
    assertThat(api("/diagnoses/" + id + "/tool-calls", "GET", null, 200)).hasSize(6);
    assertThat(api("/diagnoses/" + id + "/evidence", "GET", null, 200).size())
        .isGreaterThanOrEqualTo(4);
    api("/tool-targets", "POST", target(false, 0), 200);
    var hidden = api("/diagnoses/" + id, "GET", null, 200);
    assertThat(hidden.path("report").isNull()).isTrue();
    assertThat(hidden.path("evidenceCurrent").asBoolean()).isFalse();
    var exposed = api("/diagnoses/" + id + "/evidence", "GET", null, 200);
    for (var item : exposed)
      if (!"KB_REFERENCE".equals(item.path("sourceType").asText())) {
        assertThat(item.path("current").asBoolean()).isFalse();
        assertThat(item.path("observations")).isEmpty();
      }
  }

  @Test
  void noKnowledgeStillShowsRealToolFactsWithoutModelGuess() throws Exception {
    String id = start();
    worker.dispatch();
    var view = api("/diagnoses/" + id, "GET", null, 200);
    assertThat(view.path("status").asText()).isEqualTo("PARTIAL");
    assertThat(view.path("report").path("possibleCauses")).isEmpty();
    assertThat(view.path("report").path("toolSources")).hasSize(3);
    verify(gateway, never()).generate(any(), anyList());
    verify(gateway, never()).generate(any(), anyList(), anyList());
  }

  @Test
  void cancellationStopsNextToolAndDoesNotInvokeModel() throws Exception {
    publish();
    String id = start();
    var calls = new AtomicInteger();
    doAnswer(
            call -> {
              calls.incrementAndGet();
              jdbc.update(
                  "UPDATE diagnosis_session SET status='CANCELLED',stage='CANCELLED',claim_token=NULL WHERE id=?",
                  id);
              return fixture(call.getArgument(1));
            })
        .when(connector)
        .execute(any(), any());
    worker.dispatch();
    assertThat(calls).hasValue(1);
    assertThat(api("/diagnoses/" + id, "GET", null, 200).path("status").asText())
        .isEqualTo("CANCELLED");
    verify(gateway, never()).generate(any(), anyList(), anyList());
  }

  @Test
  void unseenCitationDoesNotBypassInputEvidenceRevocation() throws Exception {
    publish();
    doAnswer(
            call -> {
              List<KnowledgeSearch.Hit> kb = call.getArgument(1);
              String refs = mapper.writeValueAsString(List.of(kb.getFirst().chunkId()));
              String json =
                  "{\"summary\":\"摘要包含来自工具的观察信息\",\"possibleCauses\":[{\"title\":\"待验证假设\",\"confidence\":\"LOW\",\"reason\":\"参考知识\",\"evidenceIds\":"
                      + refs
                      + "}],\"troubleshootingSteps\":[{\"order\":1,\"action\":\"人工核查\",\"expectedObservation\":\"确认观察\",\"riskLevel\":\"LOW\"}],\"limitations\":[\"未确认根因\"]}";
              return parser.parse(json, kb);
            })
        .when(gateway)
        .generate(any(), anyList(), anyList());
    String id = start();
    worker.dispatch();
    var view = api("/diagnoses/" + id, "GET", null, 200);
    assertThat(view.path("report").path("summary").asText()).contains("来自工具");
    assertThat(view.path("report").path("toolInputEvidenceIds")).hasSize(3);
    assertThat(view.path("report").has("toolSources")).isFalse();
    api("/tool-targets", "POST", target(false, 0), 200);
    var hidden = api("/diagnoses/" + id, "GET", null, 200);
    assertThat(hidden.path("report").isNull()).isTrue();
    assertThat(hidden.toString()).doesNotContain("摘要包含来自工具");
  }

  @Test
  void expiredSessionTerminatesRunningToolAuditWithoutReplay() throws Exception {
    String id = start();
    var start = Timestamp.from(Instant.now().minusSeconds(300));
    var end = Timestamp.from(Instant.now().minusSeconds(200));
    jdbc.update(
        "UPDATE diagnosis_session SET status='GENERATING',stage='GENERATING',claim_token='expired',lease_until=? WHERE id=?",
        end,
        id);
    jdbc.update(
        "INSERT INTO tool_call(id,session_id,incident_id,requested_by,service,environment,tool_name,status,observations_json,query_start_at,query_end_at,started_at) VALUES(?,?,?,?,?,?,?,'RUNNING','[]',?,?,?)",
        UUID.randomUUID().toString(),
        id,
        incident,
        "admin",
        "oncall-alert-service",
        "dev",
        "health_check",
        start,
        end,
        start);
    worker.dispatch();
    var view = api("/diagnoses/" + id, "GET", null, 200);
    assertThat(view.path("status").asText()).isEqualTo("FAILED");
    var calls = api("/diagnoses/" + id + "/tool-calls", "GET", null, 200);
    assertThat(calls.get(0).path("status").asText()).isEqualTo("FAILED");
    assertThat(calls.get(0).path("errorCode").asText()).isEqualTo("TOOL_LEASE_EXPIRED");
    assertThat(calls.get(0).path("completedAt").isNull()).isFalse();
    verifyNoInteractions(connector);
  }
}
