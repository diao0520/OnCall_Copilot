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
import io.oncall.alert.llm.ChatClient;
import io.oncall.alert.llm.LlmProperties;
import io.oncall.alert.tools.*;
import io.oncall.alert.tools.ToolModels.*;
import java.net.URI;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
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

  private void realMetric() throws Exception {
    doAnswer(
            call -> {
              ToolRequest request = call.getArgument(1);
              if (!"query_metrics".equals(request.tool())) return fixture(request);
              return new ToolOutcome(
                  "SUCCESS",
                  "OK",
                  "METRIC_OBSERVATION",
                  "REAL_REMOTE",
                  "订单错误率",
                  List.of(new Observation("request_error_rate", "2", "%", Instant.now(), null)));
            })
        .when(connector)
        .execute(any(), any());
  }

  private com.fasterxml.jackson.databind.node.ObjectNode proposal(KnowledgeSearch.Hit hit) {
    var output = mapper.createObjectNode();
    output
        .putArray("possibleCauses")
        .addObject()
        .put("title", "可能存在连接池耗尽")
        .put("reason", "需要核对连接池等待情况")
        .putArray("evidenceIds")
        .add(hit.chunkId());
    output
        .putArray("troubleshootingSteps")
        .addObject()
        .put("action", "检查连接池和慢查询")
        .put("expectedObservation", "事发窗口的等待连接数和超时日志")
        .putArray("knowledgeCitations")
        .addObject()
        .put("chunkId", hit.chunkId())
        .put("quote", hit.textContent().substring(0, 16));
    output.putArray("metricClaims");
    return output;
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "valid",
        "origin",
        "service",
        "name",
        "value",
        "unit",
        "queryStartAt",
        "queryEndAt"
      })
  void metricClaimsUseTheExactAuthorizedObservationAndNeverConfirmCause(String field)
      throws Exception {
    realMetric();
    publish();
    doAnswer(
            call -> {
              List<KnowledgeSearch.Hit> hits = call.getArgument(1);
              List<Evidence> live = call.getArgument(2);
              var proposal = proposal(hits.getFirst());
              var claim =
                  (com.fasterxml.jackson.databind.node.ObjectNode)
                      parser.metricFacts(live).get(0).deepCopy();
              claim.remove(List.of("sourceType", "observedAt"));
              if (!"valid".equals(field)) {
                claim.put(field, "forged-value");
              }
              proposal.withArray("metricClaims").add(claim);
              return parser.parseIncident(proposal.toString(), hits, live);
            })
        .when(gateway)
        .generate(any(), anyList(), anyList());
    String id = start();
    worker.dispatch();
    var view = api("/diagnoses/" + id, "GET", null, 200);
    assertThat(view.path("status").asText()).isEqualTo("PARTIAL");
    assertThat(view.path("errorCode").asText()).isEqualTo("DIAGNOSIS_EVIDENCE_INSUFFICIENT");
    var report = view.path("report");
    assertThat(report.toString()).doesNotContain("forged-value");
    assertThat(report.path("confirmedFacts")).hasSize(1);
    var fact = report.path("confirmedFacts").get(0);
    var source =
        api("/diagnoses/" + id + "/evidence", "GET", null, 200)
            .valueStream()
            .filter(item -> item.path("evidenceId").equals(fact.path("evidenceId")))
            .findFirst()
            .orElseThrow();
    assertThat(fact.path("name").asText()).isEqualTo("request_error_rate");
    assertThat(fact.path("value").asText()).isEqualTo("2");
    assertThat(fact.path("unit").asText()).isEqualTo("%");
    assertThat(fact.path("queryStartAt")).isEqualTo(source.path("queryStartAt"));
    assertThat(fact.path("queryEndAt")).isEqualTo(source.path("queryEndAt"));
    assertThat(report.path("possibleCauses").get(0).path("evidenceIds")).isEmpty();
    assertThat(report.path("possibleCauses").get(0).path("evidenceSupport").asText())
        .contains("没有可核验");
    assertThat(report.path("troubleshootingSteps").get(0).path("knowledgeCitation").path("chunkId"))
        .isEqualTo(report.path("knowledgeSources").get(0).path("chunkId"));
    assertThat(report.path("knowledgeSources").get(0).path("versionId").asText()).isNotBlank();
    assertThat(report.path("missingEvidence").toString().contains("不一致"))
        .isEqualTo(!"valid".equals(field));
  }

  @Test
  void expiredMetricDuringModelGenerationCannotBePublished() throws Exception {
    realMetric();
    publish();
    doAnswer(
            call -> {
              List<KnowledgeSearch.Hit> hits = call.getArgument(1);
              List<Evidence> live = call.getArgument(2);
              var metric =
                  live.stream()
                      .filter(item -> "METRIC_OBSERVATION".equals(item.sourceType()))
                      .findFirst()
                      .orElseThrow();
              jdbc.update(
                  "UPDATE tool_evidence SET expiry_at=? WHERE id=?",
                  Timestamp.from(Instant.now().minusSeconds(1)),
                  metric.evidenceId());
              return parser.parseIncident(proposal(hits.getFirst()).toString(), hits, live);
            })
        .when(gateway)
        .generate(any(), anyList(), anyList());
    String id = start();
    worker.dispatch();
    var view = api("/diagnoses/" + id, "GET", null, 200);
    assertThat(view.path("errorCode").asText()).isEqualTo("DIAGNOSIS_EVIDENCE_REVOKED");
    assertThat(view.path("report").isNull()).isTrue();
    assertThat(replay(id)).contains("event:terminal", "FAILED").doesNotContain("连接池耗尽");
  }

  @Test
  void knowledgeVersionWithdrawnAfterRetrievalNeverReachesModel() throws Exception {
    publish();
    doAnswer(
            call -> {
              ToolRequest request = call.getArgument(1);
              jdbc.update(
                  "UPDATE kb_document SET active_version_id=NULL WHERE active_version_id IS NOT NULL");
              return fixture(request);
            })
        .when(connector)
        .execute(any(), any());
    String id = start();
    worker.dispatch();
    var view = api("/diagnoses/" + id, "GET", null, 200);
    assertThat(view.path("status").asText()).isEqualTo("FAILED");
    assertThat(view.path("errorCode").asText()).isEqualTo("DIAGNOSIS_EVIDENCE_REVOKED");
    assertThat(view.path("report").isNull()).isTrue();
    verify(gateway, never()).generate(any(), anyList(), anyList());
  }

  @Test
  void runbookAloneStaysPartialAndInventedQuoteIsDropped() throws Exception {
    publish();
    doAnswer(
            call -> {
              List<KnowledgeSearch.Hit> hits = call.getArgument(1);
              List<Evidence> live = call.getArgument(2);
              var proposal = proposal(hits.getFirst());
              var citation =
                  (com.fasterxml.jackson.databind.node.ObjectNode)
                      proposal.at("/troubleshootingSteps/0/knowledgeCitations/0");
              citation.put("quote", "invented runbook quote");
              return parser.parseIncident(proposal.toString(), hits, live);
            })
        .when(gateway)
        .generate(any(), anyList(), anyList());
    String id = start();
    worker.dispatch();
    var view = api("/diagnoses/" + id, "GET", null, 200);
    assertThat(view.path("status").asText()).isEqualTo("PARTIAL");
    var report = view.path("report");
    assertThat(report.path("confirmedFacts")).isEmpty();
    assertThat(report.path("knowledgeSources")).isEmpty();
    assertThat(report.path("troubleshootingSteps").get(0).has("knowledgeCitation")).isFalse();
    assertThat(report.path("missingEvidence").toString()).contains("摘录未在");
    assertThat(report.toString()).doesNotContain("invented runbook quote");
    assertThat(replay(id)).contains("event:terminal", "PARTIAL").doesNotContain("连接池耗尽");
    assertThat(replay(id).split("event:terminal", -1)).hasSize(2);
    verify(gateway, times(1)).generate(any(), anyList(), anyList());
  }

  private String replay(String id) throws Exception {
    long cursor =
        jdbc.queryForObject(
            "SELECT MAX(sequence_id) FROM diagnosis_event WHERE session_id=? AND status='GENERATING'",
            Long.class,
            id);
    var stream =
        mvc.perform(
                get("/api/v1/diagnoses/" + id + "/events")
                    .header("Last-Event-ID", Long.toString(cursor))
                    .with(httpBasic("admin", "test-admin-password")))
            .andReturn();
    stream.getAsyncResult(4000);
    return stream.getResponse().getContentAsString();
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void modelCannotCiteUnknownOrOtherSessionToolEvidence(boolean foreignSession) throws Exception {
    realMetric();
    String reference = UUID.randomUUID().toString();
    if (foreignSession) {
      String original = start();
      worker.dispatch();
      reference =
          api("/diagnoses/" + original + "/evidence", "GET", null, 200)
              .valueStream()
              .filter(item -> "METRIC_OBSERVATION".equals(item.path("sourceType").asText()))
              .findFirst()
              .orElseThrow()
              .path("evidenceId")
              .asText();
    }
    String citationId = reference;
    publish();
    doAnswer(
            call -> {
              List<KnowledgeSearch.Hit> hits = call.getArgument(1);
              List<Evidence> live = call.getArgument(2);
              var proposal = proposal(hits.getFirst());
              ((com.fasterxml.jackson.databind.node.ArrayNode)
                      proposal.at("/possibleCauses/0/evidenceIds"))
                  .add(citationId);
              return parser.parseIncident(proposal.toString(), hits, live);
            })
        .when(gateway)
        .generate(any(), anyList(), anyList());
    String id = start();
    worker.dispatch();
    var view = api("/diagnoses/" + id, "GET", null, 200);
    assertThat(view.path("status").asText()).isEqualTo("FAILED");
    assertThat(view.path("errorCode").asText()).isEqualTo("DIAGNOSIS_REPORT_REFERENCE_UNKNOWN");
    assertThat(view.path("report").isNull()).isTrue();
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  @EnabledIfEnvironmentVariable(named = "ONCALL_REAL_MODEL_TEST", matches = "true")
  void sampleActualLocalModelThroughIncidentApi(boolean metricFixture) throws Exception {
    if (metricFixture) realMetric();
    publish();
    var properties =
        new LlmProperties(
            true,
            LlmProperties.Provider.LOCAL,
            URI.create("http://127.0.0.1:11434/v1/chat/completions"),
            "qwen3:1.7b",
            "",
            null,
            "",
            "",
            120,
            512);
    var actual =
        new DiagnosisModelGateway(new ChatClient(properties, mapper), properties, parser, mapper);
    when(gateway.model()).thenReturn(actual.model());
    when(gateway.promptVersion()).thenReturn(actual.promptVersion());
    doAnswer(call -> actual.generate(call.getArgument(0), call.getArgument(1), call.getArgument(2)))
        .when(gateway)
        .generate(any(), anyList(), anyList());
    String id = start();
    worker.dispatch();
    var view = api("/diagnoses/" + id, "GET", null, 200);
    var report = view.path("report");
    var evidence = api("/diagnoses/" + id + "/evidence", "GET", null, 200);
    var sample = mapper.createObjectNode().put("metricFixture", metricFixture);
    sample.set("diagnosis", view);
    sample.set("toolEvidence", evidence);
    System.out.println("FR025_REAL_SAMPLE " + sample);
    assertThat(view.path("status").asText()).isEqualTo("PARTIAL");
    assertThat(report.path("missingEvidence")).isNotEmpty();
    assertThat(report.toString()).doesNotContain("heap_used_bytes", "health_status");
    assertThat(report.path("confirmedFacts")).hasSize(metricFixture ? 1 : 0);
    for (var fact : report.path("confirmedFacts")) {
      var source =
          evidence
              .valueStream()
              .filter(item -> item.path("evidenceId").equals(fact.path("evidenceId")))
              .findFirst()
              .orElseThrow();
      assertThat(fact.path("origin")).isEqualTo(source.path("origin"));
      assertThat(fact.path("service")).isEqualTo(source.path("service"));
      assertThat(fact.path("queryStartAt")).isEqualTo(source.path("queryStartAt"));
      assertThat(fact.path("queryEndAt")).isEqualTo(source.path("queryEndAt"));
      assertThat(fact.path("name")).isEqualTo(source.at("/observations/0/name"));
      assertThat(fact.path("observedAt")).isEqualTo(source.at("/observations/0/observedAt"));
      assertThat(fact.path("value").asText()).isEqualTo("2");
      assertThat(fact.path("unit").asText()).isEqualTo("%");
    }
  }

  @Test
  void noKnowledgeStillShowsRealToolFactsWithoutModelGuess() throws Exception {
    String id = start();
    worker.dispatch();
    var view = api("/diagnoses/" + id, "GET", null, 200);
    assertThat(view.path("status").asText()).isEqualTo("PARTIAL");
    assertThat(view.path("report").path("possibleCauses")).isEmpty();
    assertThat(view.path("report").path("confirmedFacts")).isEmpty();
    assertThat(view.path("report").path("missingEvidence")).isNotEmpty();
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
  void expiredObservationsHideBothApiCopiesAndDependentReport() throws Exception {
    String id = start();
    worker.dispatch();
    String path = "/diagnoses/" + id;
    var fresh = api(path + "/evidence", "GET", null, 200);
    assertThat(fresh).hasSize(3);
    for (var item : fresh) {
      assertThat(item.path("sensitivity").asText()).isEqualTo("INTERNAL");
      assertThat(Instant.parse(item.path("expiryAt").asText())).isAfter(Instant.now());
    }
    jdbc.update(
        "UPDATE tool_evidence SET expiry_at=? WHERE session_id=?",
        Timestamp.from(Instant.now().minusSeconds(1)),
        id);
    for (var item : api(path + "/evidence", "GET", null, 200)) {
      assertThat(item.path("current").asBoolean()).isFalse();
      assertThat(item.path("summary").isNull()).isTrue();
      assertThat(item.path("resultHash").isNull()).isTrue();
      assertThat(item.path("observations")).isEmpty();
    }
    for (var call : api(path + "/tool-calls", "GET", null, 200)) {
      if (!Set.of("SUCCESS", "PARTIAL").contains(call.path("status").asText())) continue;
      assertThat(call.path("current").asBoolean()).isFalse();
      assertThat(call.path("summary").isNull()).isTrue();
      assertThat(call.path("observations")).isEmpty();
    }
    var diagnosis = api(path, "GET", null, 200);
    assertThat(diagnosis.path("report").isNull()).isTrue();
    assertThat(diagnosis.path("errorCode").asText()).isEqualTo("DIAGNOSIS_EVIDENCE_REVOKED");
  }

  @Test
  void sensitiveObservationIsHiddenFromScopedOperatorAndTheirModel() throws Exception {
    jdbc.update(
        "UPDATE managed_user SET services_json=?,environments_json=? WHERE username=?",
        "[\"oncall-alert-service\"]",
        "[\"dev\"]",
        "operator");
    doReturn(
            new ToolOutcome(
                "SUCCESS",
                "OK",
                "LOG_SAMPLE",
                "REAL_REMOTE",
                "sensitive log marker",
                List.of(
                    new Observation("message", "sensitive payload", null, Instant.now(), null))))
        .when(connector)
        .execute(
            any(), argThat(request -> request != null && "search_logs".equals(request.tool())));
    String id = start();
    worker.dispatch();
    String path = "/diagnoses/" + id;
    assertThat(api(path + "/evidence", "GET", null, 200).toString()).contains("sensitive payload");
    for (String suffix : List.of("/evidence", "/tool-calls", "")) {
      var response =
          mvc.perform(
                  get("/api/v1" + path + suffix)
                      .with(httpBasic("operator", "test-operator-password")))
              .andReturn()
              .getResponse();
      assertThat(response.getStatus()).isEqualTo(200);
      assertThat(response.getContentAsString())
          .doesNotContain("sensitive log marker", "sensitive payload");
      if (suffix.isEmpty())
        assertThat(
                mapper.readTree(response.getContentAsString()).path("data").path("report").isNull())
            .isTrue();
    }
    clearInvocations(connector, gateway);
    publish();
    var started =
        mvc.perform(
                post("/api/v1/incidents/" + incident + "/diagnoses")
                    .with(httpBasic("operator", "test-operator-password"))
                    .header("X-OnCall-Client", "web")
                    .header("Idempotency-Key", UUID.randomUUID().toString())
                    .contentType("application/json")
                    .content("{\"expectedVersion\":0}"))
            .andReturn()
            .getResponse();
    assertThat(started.getStatus()).isEqualTo(202);
    worker.dispatch();
    verify(connector, never())
        .execute(
            any(),
            argThat(request -> Set.of("search_logs", "query_traces").contains(request.tool())));
    verify(gateway)
        .generate(
            any(),
            anyList(),
            argThat(
                evidence ->
                    evidence.size() == 3
                        && evidence.stream()
                            .allMatch(item -> "INTERNAL".equals(item.sensitivity()))));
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
