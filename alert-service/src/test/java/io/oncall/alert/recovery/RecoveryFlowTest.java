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
package io.oncall.alert.recovery;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.oncall.alert.tools.ToolConnector;
import io.oncall.alert.tools.ToolModels.*;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
    properties = {
      "spring.datasource.url=${RECOVERY_TEST_DB_URL:jdbc:h2:mem:recoveryflow;MODE=MySQL;DB_CLOSE_DELAY=-1}",
      "spring.datasource.username=${RECOVERY_TEST_DB_USER:sa}",
      "spring.datasource.password=${RECOVERY_TEST_DB_PASSWORD:}",
      "spring.datasource.driver-class-name=",
      "oncall.webhook-secret=test-secret-with-at-least-32-characters",
      "oncall.admin-password=test-admin-password",
      "oncall.operator-password=test-operator-password",
      "oncall.worker-enabled=false",
      "oncall.messaging.mode=local",
      "oncall.notification.enabled=false",
      "oncall.knowledge.worker-enabled=false",
      "oncall.vector.enabled=false",
      "oncall.diagnosis.worker-enabled=false",
      "oncall.recovery.worker-enabled=false",
      "oncall.tools.enabled=true",
      "oncall.tools.allowed-hosts=127.0.0.1",
      "oncall.requests-per-minute=20000",
      "oncall.scope-services=order-service",
      "oncall.scope-environments=dev"
    })
@AutoConfigureMockMvc
class RecoveryFlowTest {
  @Autowired MockMvc mvc;
  @Autowired JdbcTemplate jdbc;
  @Autowired ObjectMapper mapper;
  @Autowired ApplicationContext context;
  @MockitoBean ToolConnector connector;
  String incident, order, rule;

  record Reply(int status, JsonNode root) {
    JsonNode data() {
      return root.path("data");
    }

    String code() {
      return root.path("code").asText();
    }
  }

  String key() {
    return UUID.randomUUID().toString();
  }

  Reply call(String path, String method, Object body, String user, String key) throws Exception {
    var request = "POST".equals(method) ? post("/api/v1" + path) : get("/api/v1" + path);
    request
        .with(
            httpBasic(
                user, "admin".equals(user) ? "test-admin-password" : "test-operator-password"))
        .header("X-OnCall-Client", "web");
    if (key != null) request.header("Idempotency-Key", key);
    if (body != null)
      request.contentType("application/json").content(mapper.writeValueAsBytes(body));
    var response = mvc.perform(request).andReturn().getResponse();
    return new Reply(response.getStatus(), mapper.readTree(response.getContentAsString()));
  }

  JsonNode ok(String path, String method, Object body, String user, String key, int status)
      throws Exception {
    var result = call(path, method, body, user, key);
    assertThat(result.status()).as(result.root().toString()).isEqualTo(status);
    return result.data();
  }

  @Test
  void forceCloseRequiresIndependentApprovalAndCommitsOneTimelineEvent() throws Exception {
    String id = incidentWithoutWorkOrder();
    String path = forceClosePath(id);
    var body = forceCloseRequest();
    String requestKey = key();
    var pending = ok(path, "POST", body, "operator", requestKey, 200);
    String approval = pending.path("id").asText();
    assertThat(pending.path("status").asText()).isEqualTo("PENDING");
    assertThat(ok(path, "POST", body, "operator", requestKey, 200).path("id").asText())
        .isEqualTo(approval);
    assertThat(call(path, "POST", body, "operator", key()).code())
        .isEqualTo("INCIDENT_FORCE_CLOSE_PENDING");
    String decisionPath = path + "/" + approval + "/decisions";
    assertThat(call(decisionPath, "POST", forceDecision("APPROVE"), "operator", key()).status())
        .isEqualTo(403);
    String decisionKey = key();
    var approved = ok(decisionPath, "POST", forceDecision("APPROVE"), "admin", decisionKey, 200);
    assertThat(approved.path("status").asText()).isEqualTo("APPROVED");
    assertThat(approved.path("reviewer").asText()).isEqualTo("admin");
    assertThat(approved.path("risk").asText()).isEqualTo("Residual risk");
    assertThat(ok(decisionPath, "POST", forceDecision("APPROVE"), "admin", decisionKey, 200))
        .isEqualTo(approved);
    assertThat(currentIncident(id).path("status").asText()).isEqualTo("CLOSED");
    assertThat(currentIncident(id).path("version").asLong()).isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM active_incident_group WHERE incident_id=?",
                Integer.class,
                id))
        .isZero();
    assertThat(
            jdbc.queryForList(
                "SELECT event_type FROM incident_timeline WHERE incident_id=? ORDER BY sequence_id",
                String.class,
                id))
        .containsExactly("INCIDENT_FORCE_CLOSE_REQUESTED", "INCIDENT_FORCE_CLOSED");
    assertThat(
            jdbc.queryForObject("SELECT resolved_at FROM incident WHERE id=?", Timestamp.class, id))
        .isNull();
    assertThat(
            call(
                    path,
                    "POST",
                    Map.of(
                        "expectedIncidentVersion",
                        1,
                        "reason",
                        "Repeated",
                        "risk",
                        "Residual risk",
                        "customerImpact",
                        "No ongoing impact"),
                    "operator",
                    key())
                .code())
        .isEqualTo("TRANSITION_NOT_ALLOWED");
  }

  @Test
  void forceCloseNeverSkipsAnOpenWorkOrderOrFiringSignal() throws Exception {
    String selfIncident = incidentWithoutWorkOrder();
    String selfPath = forceClosePath(selfIncident);
    String selfRequest =
        ok(selfPath, "POST", forceCloseRequest(), "admin", key(), 200).path("id").asText();
    assertThat(
            call(
                    selfPath + "/" + selfRequest + "/decisions",
                    "POST",
                    forceDecision("APPROVE"),
                    "admin",
                    key())
                .code())
        .isEqualTo("INCIDENT_FORCE_CLOSE_SELF_APPROVAL");

    var blocked = new java.util.HashMap<>(forceCloseRequest());
    blocked.put("expectedIncidentVersion", currentIncident(incident).path("version").asLong());
    assertThat(call(forceClosePath(incident), "POST", blocked, "operator", key()).code())
        .isEqualTo("RECOVERY_ACTIVE_WORK_ORDERS");

    String id = incidentWithoutWorkOrder();
    String path = forceClosePath(id);
    var pending = ok(path, "POST", forceCloseRequest(), "operator", key(), 200);
    String decisionPath = path + "/" + pending.path("id").asText() + "/decisions";
    jdbc.update(
        """
        INSERT INTO alert_signal(signal_key,incident_id,latest_status,latest_occurred_at)
        VALUES (?,?,?,CURRENT_TIMESTAMP)
        """,
        key(),
        id,
        "FIRING");
    assertThat(call(decisionPath, "POST", forceDecision("APPROVE"), "admin", key()).code())
        .isEqualTo("RECOVERY_ACTIVE_ALERTS");
    assertThat(currentIncident(id).path("status").asText()).isEqualTo("OPEN");
    assertThat(
            ok(decisionPath, "POST", forceDecision("REJECT"), "admin", key(), 200)
                .path("status")
                .asText())
        .isEqualTo("REJECTED");
  }

  @Test
  void forceCloseRejectsStaleAndExpiredReviewAndRollsBackOnAuditFailure() throws Exception {
    String id = incidentWithoutWorkOrder();
    String path = forceClosePath(id);
    String approval =
        ok(path, "POST", forceCloseRequest(), "operator", key(), 200).path("id").asText();
    String decisionPath = path + "/" + approval + "/decisions";
    String decisionKey = key();
    jdbc.update("UPDATE incident SET version=version+1 WHERE id=?", id);
    assertThat(call(decisionPath, "POST", forceDecision("APPROVE"), "admin", decisionKey).code())
        .isEqualTo("INCIDENT_VERSION_CONFLICT");
    jdbc.update(
        "UPDATE incident_force_close_request SET expires_at=? WHERE id=?",
        Timestamp.from(Instant.now().minusSeconds(1)),
        approval);
    assertThat(ok(path, "GET", null, "admin", null, 200).get(0).path("status").asText())
        .isEqualTo("EXPIRED");
    assertThat(call(decisionPath, "POST", forceDecision("APPROVE"), "admin", decisionKey).code())
        .isEqualTo("INCIDENT_FORCE_CLOSE_NOT_PENDING");

    var refreshed = new java.util.HashMap<>(forceCloseRequest());
    refreshed.put("expectedIncidentVersion", 1);
    String updated = ok(path, "POST", refreshed, "operator", key(), 200).path("id").asText();
    String currentDecisionPath = path + "/" + updated + "/decisions";
    jdbc.execute(
        "ALTER TABLE incident_timeline ADD CONSTRAINT injected_force_close_failure "
            + "CHECK (event_type <> 'INCIDENT_FORCE_CLOSED' OR incident_id <> '"
            + id
            + "')");
    try {
      assertThat(
              call(currentDecisionPath, "POST", forceDecision("APPROVE"), "admin", decisionKey)
                  .status())
          .isEqualTo(503);
      assertThat(currentIncident(id).path("status").asText()).isEqualTo("OPEN");
      assertThat(ok(path, "GET", null, "admin", null, 200).get(0).path("status").asText())
          .isEqualTo("PENDING");
      assertThat(
              jdbc.queryForObject(
                  "SELECT COUNT(*) FROM active_incident_group WHERE incident_id=?",
                  Integer.class,
                  id))
          .isEqualTo(1);
    } finally {
      jdbc.execute("ALTER TABLE incident_timeline DROP CONSTRAINT injected_force_close_failure");
    }
    assertThat(
            ok(currentDecisionPath, "POST", forceDecision("APPROVE"), "admin", decisionKey, 200)
                .path("status")
                .asText())
        .isEqualTo("APPROVED");
  }

  private String forceClosePath(String id) {
    return "/incidents/" + id + "/force-close-requests";
  }

  private JsonNode currentIncident(String id) throws Exception {
    return ok("/incidents/" + id, "GET", null, "admin", null, 200);
  }

  private Map<String, Object> forceCloseRequest() {
    return Map.of(
        "expectedIncidentVersion",
        0,
        "reason",
        "Emergency exception",
        "risk",
        "Residual risk",
        "customerImpact",
        "No ongoing impact");
  }

  private Map<String, String> forceDecision(String action) {
    return Map.of("decision", action, "reason", "Reviewed independently");
  }

  private String incidentWithoutWorkOrder() {
    String id = key(), group = key();
    var now = Timestamp.from(Instant.now());
    jdbc.update(
        """
      INSERT INTO incident(id,group_key,title,severity,status,service,environment,cluster_name,
          namespace_name,alert_count,version,first_occurred_at,last_observed_at)
      VALUES (?,?,'Force close fixture','SEV2','OPEN','order-service','dev','isolated','recovery',0,0,?,?)
      """,
        id,
        group,
        now,
        now);
    jdbc.update("INSERT INTO active_incident_group(group_key,incident_id) VALUES (?,?)", group, id);
    return id;
  }

  @BeforeEach
  void setup() throws Exception {
    for (String table : List.of("recovery_observation", "recovery_check", "recovery_rule_version"))
      if (jdbc.queryForObject(
              "SELECT COUNT(*) FROM information_schema.tables WHERE LOWER(table_name)=?",
              Integer.class,
              table)
          > 0) jdbc.update("DELETE FROM " + table);
    incident = key();
    var now = Timestamp.from(Instant.now());
    jdbc.update(
        "INSERT INTO incident(id,group_key,title,severity,status,service,environment,cluster_name,namespace_name,alert_count,version,first_occurred_at,last_observed_at) VALUES(?,?,?,'SEV2','OPEN','order-service','dev','isolated','recovery',0,0,?,?)",
        incident,
        key(),
        "Recovery verification",
        now,
        now);
    var approval =
        ok(
            "/approvals",
            "POST",
            Map.of(
                "incidentId",
                incident,
                "expectedIncidentVersion",
                0,
                "title",
                "Manual recovery",
                "solutionProposal",
                "Manual work only",
                "assigneeId",
                "operator",
                "purpose",
                "PRIMARY",
                "riskLevel",
                "LOW"),
            "operator",
            key(),
            200);
    var approved =
        ok(
            "/approvals/" + approval.path("approvalId").asText() + "/decisions",
            "POST",
            Map.of("action", "APPROVE", "expectedVersion", 0, "reason", "Reviewed"),
            "admin",
            key(),
            200);
    var created =
        ok(
            "/work-orders",
            "POST",
            Map.of(
                "approvalId",
                approved.path("approvalId").asText(),
                "approvedVersion",
                approved.path("approvedVersion").asLong()),
            "operator",
            key(),
            200);
    order = created.path("workOrderId").asText();
    created = action(created, "ASSIGN", Map.of("assigneeId", "operator"));
    created = action(created, "START", Map.of());
    created =
        action(
            created,
            "SUBMIT_FOR_VERIFICATION",
            Map.of(
                "actualActions",
                "Human repair record",
                "actionResult",
                "Repair submitted",
                "evidence",
                "Recorded observation",
                "performedAt",
                Instant.now().toString()));
    jdbc.update(
        "UPDATE work_order SET performed_at=?,created_at=? WHERE id=?",
        Timestamp.from(Instant.now().minusSeconds(300)),
        Timestamp.from(Instant.now().minusSeconds(600)),
        order);
    var targets =
        jdbc.queryForList(
            "SELECT id FROM tool_target WHERE service='order-service' AND environment='dev'");
    if (targets.isEmpty()) ok("/tool-targets", "POST", target(null), "admin", null, 200);
    else {
      long version =
          jdbc.queryForObject(
              "SELECT version FROM tool_target WHERE service='order-service' AND environment='dev'",
              Long.class);
      ok("/tool-targets", "POST", target(version), "admin", null, 200);
    }
    doAnswer(invocation -> samples(invocation.getArgument(1), 50))
        .when(connector)
        .execute(any(), any());
  }

  @Test
  void manualOverrideRequiresIndependentApprovalAndPreservesFailedVerification() throws Exception {
    doAnswer(invocation -> samples(invocation.getArgument(1), 150))
        .when(connector)
        .execute(any(), any());
    String check = startCheck(key()).path("checkId").asText();
    dispatch();
    jdbc.update("UPDATE incident SET status='MITIGATED',version=version+1 WHERE id=?", incident);
    String path = "/work-orders/" + order + "/recovery-overrides";
    var request = overrideRequest();
    String requestKey = key();
    var pending = ok(path, "POST", request, "admin", requestKey, 200);
    assertThat(ok(path, "POST", request, "admin", requestKey, 200).path("id").asText())
        .isEqualTo(pending.path("id").asText());
    var decision = Map.of("decision", "APPROVE", "reason", "Independently reviewed");
    String self = path + "/" + pending.path("id").asText() + "/decisions";
    assertThat(call(self, "POST", decision, "admin", key()).code())
        .isEqualTo("RECOVERY_OVERRIDE_SELF_APPROVAL");
    assertThat(call(self, "POST", decision, "operator", key()).status()).isEqualTo(403);
    jdbc.update(
        "UPDATE recovery_override SET expires_at=? WHERE id=?",
        Timestamp.from(Instant.now().minusSeconds(1)),
        pending.path("id").asText());
    assertThat(ok(path, "GET", null, "admin", null, 200).get(0).path("status").asText())
        .isEqualTo("EXPIRED");

    pending = ok(path, "POST", request, "operator", key(), 200);
    assertThat(pending.path("status").asText()).isEqualTo("PENDING");
    String review = path + "/" + pending.path("id").asText() + "/decisions";
    String reviewKey = key();
    assertThat(ok(review, "POST", decision, "admin", reviewKey, 200).path("status").asText())
        .isEqualTo("APPROVED");
    assertThat(ok(review, "POST", decision, "admin", reviewKey, 200).path("status").asText())
        .isEqualTo("APPROVED");
    assertThat(currentOrder().path("status").asText()).isEqualTo("CLOSED");
    assertThat(
            jdbc.queryForObject("SELECT status FROM incident WHERE id=?", String.class, incident))
        .isEqualTo("CLOSED");
    assertThat(
            jdbc.queryForObject(
                "SELECT result FROM recovery_check WHERE id=?", String.class, check))
        .isEqualTo("FAIL");
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM work_order_history WHERE work_order_id=? AND action='MANUAL_OVERRIDE'",
                Integer.class,
                order))
        .isEqualTo(1);
  }

  @Test
  void failedOverrideApprovalRollsBackBothModulesAndOutbox() throws Exception {
    jdbc.update("UPDATE incident SET status='MITIGATED',version=version+1 WHERE id=?", incident);
    String path = "/work-orders/" + order + "/recovery-overrides";
    var pending = ok(path, "POST", overrideRequest(), "operator", key(), 200);
    String overrideId = pending.path("id").asText();
    String review = path + "/" + overrideId + "/decisions";
    String reviewKey = key();
    var decision = Map.of("decision", "APPROVE", "reason", "Independently reviewed");
    long version = currentOrder().path("version").asLong();
    Integer outboxCount =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM ticket_outbox WHERE work_order_id=?", Integer.class, order);
    jdbc.execute(
        "ALTER TABLE recovery_override ADD CONSTRAINT injected_override_failure "
            + "CHECK (status <> 'APPROVED' OR id <> '"
            + overrideId
            + "')");
    try {
      assertThat(call(review, "POST", decision, "admin", reviewKey).status()).isEqualTo(503);
      assertThat(currentOrder().path("status").asText()).isEqualTo("WAITING_VERIFY");
      assertThat(currentOrder().path("version").asLong()).isEqualTo(version);
      assertThat(
              jdbc.queryForObject("SELECT status FROM incident WHERE id=?", String.class, incident))
          .isEqualTo("MITIGATED");
      assertThat(
              jdbc.queryForObject(
                  "SELECT status FROM recovery_override WHERE id=?", String.class, overrideId))
          .isEqualTo("PENDING");
      assertThat(
              jdbc.queryForObject(
                  "SELECT COUNT(*) FROM active_work_order WHERE work_order_id=?",
                  Integer.class,
                  order))
          .isEqualTo(1);
      assertThat(
              jdbc.queryForObject(
                  "SELECT COUNT(*) FROM work_order_history WHERE work_order_id=? AND action='MANUAL_OVERRIDE'",
                  Integer.class,
                  order))
          .isZero();
      assertThat(
              jdbc.queryForObject(
                  "SELECT COUNT(*) FROM ticket_outbox WHERE work_order_id=?", Integer.class, order))
          .isEqualTo(outboxCount);
    } finally {
      jdbc.execute("ALTER TABLE recovery_override DROP CONSTRAINT injected_override_failure");
    }
    assertThat(ok(review, "POST", decision, "admin", reviewKey, 200).path("status").asText())
        .isEqualTo("APPROVED");
  }

  @Test
  void manualOverrideCannotApproveAfterIncidentVersionChanges() throws Exception {
    jdbc.update("UPDATE incident SET status='MITIGATED',version=version+1 WHERE id=?", incident);
    String path = "/work-orders/" + order + "/recovery-overrides";
    var pending = ok(path, "POST", overrideRequest(), "operator", key(), 200);
    jdbc.update("UPDATE incident SET version=version+1 WHERE id=?", incident);
    var stale =
        call(
            path + "/" + pending.path("id").asText() + "/decisions",
            "POST",
            Map.of("decision", "APPROVE", "reason", "Stale"),
            "admin",
            key());
    assertThat(stale.code()).isEqualTo("RECOVERY_OVERRIDE_CONTEXT_CHANGED");
    assertThat(currentOrder().path("status").asText()).isEqualTo("WAITING_VERIFY");
  }

  private Map<String, Object> overrideRequest() throws Exception {
    long version =
        jdbc.queryForObject("SELECT version FROM incident WHERE id=?", Long.class, incident);
    return Map.of(
        "expectedOrderVersion", currentOrder().path("version").asLong(),
        "expectedIncidentVersion", version,
        "reason", "Telemetry does not cover this failure",
        "risk", "Fallback monitoring retained",
        "incompleteChecks", "Incomplete metric coverage",
        "customerImpact", "Human review confirmed impact",
        "resolvedAt", Instant.now().minusSeconds(30).toString());
  }

  @Test
  void operationsMeasureExplicitSamplesAndTraceUsesIncidentScope() throws Exception {
    Instant start = Instant.parse("2026-01-01T00:00:00Z");
    jdbc.update(
        "UPDATE incident SET first_occurred_at=?,acknowledged_at=?,resolved_at=? WHERE id=?",
        Timestamp.from(start),
        Timestamp.from(start.plusSeconds(10)),
        Timestamp.from(start.plusSeconds(30)),
        incident);
    var dashboard =
        ok(
            "/operations/incidents?service=order-service&environment=dev&from=2026-01-01T00:00:00Z&to=2026-01-02T00:00:00Z",
            "GET",
            null,
            "operator",
            null,
            200);
    assertThat(dashboard.path("groups").get(0).path("acknowledgementSamples").asLong())
        .isPositive();
    assertThat(dashboard.path("groups").get(0).path("recoverySamples").asLong()).isPositive();
    assertThat(dashboard.path("groups").get(0).path("mttrSeconds").asDouble())
        .isCloseTo(30.0, within(1.0));
    assertThat(
            ok("/operations/incidents?service=private-service", "GET", null, "operator", null, 200)
                .path("groups")
                .size())
        .isZero();

    var group = dashboard.path("groups").get(0);
    assertThat(group.path("activeSev1").asLong()).isZero();
    assertThat(group.path("activeSev2").asLong()).isPositive();
    assertThat(group.path("unacknowledged").asLong()).isZero();
    assertThat(group.path("oldestUnacknowledgedAt").isNull()).isTrue();

    String tracePath = "/incidents/" + incident + "/trace";
    var trace = ok(tracePath, "GET", null, "operator", null, 200).path("items");
    assertThat(trace.toString()).contains("WORK_ORDER", "APPROVAL", order);
    assertThat(trace.toString()).doesNotContain("Manual work only");
    jdbc.update("UPDATE incident SET service='private-service' WHERE id=?", incident);
    assertThat(call(tracePath, "GET", null, "operator", null).status()).isEqualTo(403);
  }

  @Test
  void workOrderQueueFiltersCurrentPrincipalAndIncidentScope() throws Exception {
    String path = "/work-orders/queue?service=order-service&environment=dev&status=WAITING_VERIFY";
    var data = ok(path, "GET", null, "operator", null, 200);
    assertThat(data.path("items").toString()).contains(order);
    assertThat(data.path("items").toString()).doesNotContain("Manual work only");
    assertThat(ok(path + "&mine=true", "GET", null, "operator", null, 200).path("items").toString())
        .contains(order);
    assertThat(ok(path + "&mine=true", "GET", null, "admin", null, 200).path("items").toString())
        .doesNotContain(order);
    assertThat(call("/work-orders/queue?status=BOGUS", "GET", null, "operator", null).status())
        .isEqualTo(400);
    assertThat(call("/work-orders/queue?size=101", "GET", null, "operator", null).status())
        .isEqualTo(400);
    jdbc.update("UPDATE incident SET service='private-service' WHERE id=?", incident);
    assertThat(
            ok("/work-orders/queue?service=private-service", "GET", null, "operator", null, 200)
                .path("total")
                .asLong())
        .isZero();
    assertThat(ok(path, "GET", null, "operator", null, 200).path("items").toString())
        .doesNotContain(order);
  }

  Map<String, Object> target(Long expected) {
    var body = new LinkedHashMap<String, Object>();
    body.put("service", "order-service");
    body.put("environment", "dev");
    body.put("displayName", "Controlled metrics");
    body.put("enabled", true);
    body.put("provider", "HTTP");
    body.put("metricsUrl", "http://127.0.0.1:19090");
    body.put("expectedVersion", expected);
    return body;
  }

  Map<String, Object> ruleBody() {
    var body = new LinkedHashMap<String, Object>();
    body.put("name", "Continuous heap recovery");
    body.put("service", "order-service");
    body.put("environment", "dev");
    body.put("selector", "HEAP_USED_BYTES");
    body.put("unit", "bytes");
    body.put("comparator", "LTE");
    body.put("threshold", 100);
    body.put("windowSeconds", 60);
    body.put("sampleIntervalSeconds", 30);
    body.put("minCoverage", 1.0);
    body.put("maxSampleAgeSeconds", 60);
    body.put("validSeconds", 120);
    body.put("enabled", true);
    return body;
  }

  String createRule() throws Exception {
    var saved = ok("/recovery-rules", "POST", ruleBody(), "admin", key(), 200);
    rule = saved.path("ruleId").asText();
    assertThat(rule).isNotBlank();
    return rule;
  }

  JsonNode action(JsonNode current, String action, Map<String, Object> extra) throws Exception {
    var body = new LinkedHashMap<String, Object>(extra);
    body.put("action", action);
    body.put("expectedVersion", current.path("version").asLong());
    body.put("reason", "Authorized human action");
    return ok(
        "/work-orders/" + current.path("workOrderId").asText() + "/actions",
        "POST",
        body,
        "admin",
        key(),
        200);
  }

  JsonNode currentOrder() throws Exception {
    return ok("/work-orders/" + order, "GET", null, "operator", null, 200);
  }

  JsonNode startCheck(String idempotency) throws Exception {
    if (rule == null) createRule();
    return ok(
        "/work-orders/" + order + "/recovery-checks",
        "POST",
        Map.of("ruleId", rule, "expectedWorkOrderVersion", currentOrder().path("version").asLong()),
        "operator",
        idempotency,
        200);
  }

  void dispatch() throws Exception {
    Object worker = context.getBean("recoveryWorker");
    worker.getClass().getMethod("dispatch").invoke(worker);
  }

  JsonNode check(String id) throws Exception {
    return ok("/recovery-checks/" + id, "GET", null, "operator", null, 200);
  }

  JsonNode runCheck() throws Exception {
    var accepted = startCheck(key());
    dispatch();
    return check(accepted.path("checkId").asText());
  }

  ToolOutcome samples(ToolRequest request, double value) {
    List<Observation> list = new ArrayList<>();
    String unit = "HTTP_ERROR_RATIO".equals(request.selector()) ? "ratio" : "bytes";
    for (Instant time = request.from();
        !time.isAfter(request.to());
        time = time.plusSeconds(request.sampleIntervalSeconds()))
      list.add(new Observation(request.selector(), Double.toString(value), unit, time, null));
    if (list.isEmpty() || !list.getLast().observedAt().equals(request.to()))
      list.add(
          new Observation(request.selector(), Double.toString(value), unit, request.to(), null));
    return new ToolOutcome(
        "SUCCESS",
        "OK",
        "METRIC_OBSERVATION",
        "REAL_REMOTE",
        "Controlled remote historical metrics",
        list);
  }

  Map<String, Object> recoveryAction(String action, JsonNode check, long version) {
    return Map.of(
        "action",
        action,
        "expectedVersion",
        version,
        "checkId",
        check.path("checkId").asText(),
        "reason",
        "Verified controlled window",
        "customerImpact",
        "Customer impact confirmed ended",
        "resolvedAt",
        check.path("windowEnd").asText());
  }

  @Test
  void completeRemoteWindowPassesWithTraceableObservations() throws Exception {
    var result = runCheck();
    assertThat(result.path("status").asText()).isEqualTo("COMPLETED");
    assertThat(result.path("result").asText()).isEqualTo("PASS");
    assertThat(result.path("observations")).isNotEmpty();
    assertThat(result.path("ruleVersion").asLong()).isGreaterThanOrEqualTo(0);
    assertThat(Instant.parse(result.path("windowStart").asText()))
        .isBefore(Instant.parse(result.path("windowEnd").asText()));
    assertThat(result.path("current").asBoolean()).isTrue();
    verify(connector, times(1)).execute(any(), any());
  }

  @Test
  void trustedThresholdBreachFailsRatherThanAveragingAway() throws Exception {
    doAnswer(
            invocation -> {
              var result = samples(invocation.getArgument(1), 50);
              var values = new ArrayList<>(result.observations());
              var point = values.get(1);
              values.set(
                  1, new Observation(point.name(), "150", "bytes", point.observedAt(), null));
              return new ToolOutcome(
                  "SUCCESS",
                  "OK",
                  "METRIC_OBSERVATION",
                  "REAL_REMOTE",
                  "Threshold excursion",
                  values);
            })
        .when(connector)
        .execute(any(), any());
    assertThat(runCheck().path("result").asText()).isEqualTo("FAIL");
  }

  @Test
  void missingSamplesAreUnknown() throws Exception {
    doAnswer(
            invocation -> {
              ToolRequest r = invocation.getArgument(1);
              return new ToolOutcome(
                  "SUCCESS",
                  "OK",
                  "METRIC_OBSERVATION",
                  "REAL_REMOTE",
                  "One point only",
                  List.of(new Observation(r.selector(), "50", "bytes", r.to(), null)));
            })
        .when(connector)
        .execute(any(), any());
    assertThat(runCheck().path("result").asText()).isEqualTo("UNKNOWN");
  }

  @Test
  void staleSampleWindowIsUnknown() throws Exception {
    doAnswer(
            invocation -> {
              ToolRequest r = invocation.getArgument(1);
              return new ToolOutcome(
                  "SUCCESS",
                  "OK",
                  "METRIC_OBSERVATION",
                  "REAL_REMOTE",
                  "Stale observations",
                  List.of(
                      new Observation(
                          r.selector(), "50", "bytes", r.from().minusSeconds(500), null)));
            })
        .when(connector)
        .execute(any(), any());
    assertThat(runCheck().path("result").asText()).isEqualTo("UNKNOWN");
  }

  @Test
  void futureSamplesCannotPass() throws Exception {
    doAnswer(
            invocation -> {
              ToolRequest r = invocation.getArgument(1);
              return new ToolOutcome(
                  "SUCCESS",
                  "OK",
                  "METRIC_OBSERVATION",
                  "REAL_REMOTE",
                  "Future data",
                  List.of(
                      new Observation(r.selector(), "50", "bytes", r.to().plusSeconds(300), null)));
            })
        .when(connector)
        .execute(any(), any());
    assertThat(runCheck().path("result").asText()).isEqualTo("UNKNOWN");
  }

  @Test
  void incorrectUnitIsUnknown() throws Exception {
    doAnswer(
            invocation -> {
              var result = samples(invocation.getArgument(1), 50);
              return new ToolOutcome(
                  "SUCCESS",
                  "OK",
                  "METRIC_OBSERVATION",
                  "REAL_REMOTE",
                  "Wrong unit",
                  result.observations().stream()
                      .map(o -> new Observation(o.name(), o.value(), "MB", o.observedAt(), null))
                      .toList());
            })
        .when(connector)
        .execute(any(), any());
    assertThat(runCheck().path("result").asText()).isEqualTo("UNKNOWN");
  }

  @ParameterizedTest
  @ValueSource(strings = {"REAL_LOCAL", "MOCK", "CONFIGURATION"})
  void nonRemoteSourcesCannotPass(String origin) throws Exception {
    doAnswer(
            invocation -> {
              var result = samples(invocation.getArgument(1), 50);
              return new ToolOutcome(
                  "SUCCESS",
                  "OK",
                  "METRIC_OBSERVATION",
                  origin,
                  "Source is not historical remote evidence",
                  result.observations());
            })
        .when(connector)
        .execute(any(), any());
    assertThat(runCheck().path("result").asText()).isEqualTo("UNKNOWN");
  }

  @Test
  void healthUpDoesNotStandInForMetricWindow() throws Exception {
    doAnswer(
            invocation ->
                new ToolOutcome(
                    "SUCCESS",
                    "OK",
                    "HEALTH_RESULT",
                    "REAL_REMOTE",
                    "Current health",
                    List.of(new Observation("health_status", "UP", null, Instant.now(), null))))
        .when(connector)
        .execute(any(), any());
    assertThat(runCheck().path("result").asText()).isEqualTo("UNKNOWN");
  }

  @Test
  void monitoringOfflineProducesUnknownWithoutPass() throws Exception {
    doThrow(new IllegalStateException("sensitive endpoint failure"))
        .when(connector)
        .execute(any(), any());
    var result = runCheck();
    assertThat(result.path("result").asText()).isEqualTo("UNKNOWN");
    assertThat(result.toString()).doesNotContain("sensitive endpoint failure");
  }

  @Test
  void checkStartIsIdempotentAndDifferentContentConflicts() throws Exception {
    String key = key();
    var first = startCheck(key);
    var repeated = startCheck(key);
    assertThat(repeated.path("checkId")).isEqualTo(first.path("checkId"));
    var body =
        Map.of(
            "ruleId",
            rule,
            "expectedWorkOrderVersion",
            currentOrder().path("version").asLong() + 1);
    assertThat(
            call("/work-orders/" + order + "/recovery-checks", "POST", body, "operator", key)
                .status())
        .isEqualTo(409);
  }

  @Test
  void adminCannotReadOrCreateChecksOutsideConfiguredScope() throws Exception {
    createRule();
    jdbc.update("UPDATE incident SET service='private-service' WHERE id=?", incident);
    assertThat(
            call(
                    "/work-orders/" + order + "/recovery-checks",
                    "POST",
                    Map.of("ruleId", rule, "expectedWorkOrderVersion", 3),
                    "admin",
                    key())
                .status())
        .isEqualTo(403);
  }

  @Test
  void operatorCannotRegisterRecoveryRules() throws Exception {
    assertThat(call("/recovery-rules", "POST", ruleBody(), "operator", key()).status())
        .isEqualTo(403);
  }

  @Test
  void beforeActualRepairCannotStartRecovery() throws Exception {
    createRule();
    jdbc.update("UPDATE work_order SET status='IN_PROGRESS',version=version+1 WHERE id=?", order);
    assertThat(
            call(
                    "/work-orders/" + order + "/recovery-checks",
                    "POST",
                    Map.of(
                        "ruleId",
                        rule,
                        "expectedWorkOrderVersion",
                        currentOrder().path("version").asLong()),
                    "operator",
                    key())
                .status())
        .isEqualTo(409);
  }

  @Test
  void unfinishedObservationWindowCannotPass() throws Exception {
    jdbc.update(
        "UPDATE work_order SET performed_at=? WHERE id=?",
        Timestamp.from(Instant.now().minusSeconds(5)),
        order);
    assertThat(runCheck().path("result").asText()).isEqualTo("UNKNOWN");
  }

  @Test
  void targetChangeWhileQueryRunsDiscardsPass() throws Exception {
    doAnswer(
            invocation -> {
              jdbc.update(
                  "UPDATE tool_target SET version=version+1 WHERE service='order-service' AND environment='dev'");
              return samples(invocation.getArgument(1), 50);
            })
        .when(connector)
        .execute(any(), any());
    assertThat(runCheck().path("result").asText()).isEqualTo("UNKNOWN");
  }

  @Test
  void newAlertInvalidatesExistingPass() throws Exception {
    var result = runCheck();
    String eventId = key();
    jdbc.update(
        "INSERT INTO alert_event(id,source_code,dedupe_key,signal_key,group_key,payload_hash,source_event_id,status,severity,title,alert_name,service,environment,cluster_name,namespace_name,instance,occurred_at,received_at) VALUES(?,'generic-demo',?,?,?, ?,?,'FIRING','SEV2','Fresh alert','RECOVERY','order-service','dev','isolated','recovery','demo',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",
        eventId,
        key(),
        key(),
        key(),
        key(),
        key());
    jdbc.update(
        "INSERT INTO incident_alert_rel(incident_id,event_id) VALUES(?,?)", incident, eventId);
    jdbc.update(
        "UPDATE incident SET version=version+1,last_observed_at=CURRENT_TIMESTAMP WHERE id=?",
        incident);
    assertThat(
            call(
                    "/work-orders/" + order + "/recovery-actions",
                    "POST",
                    recoveryAction("RESOLVE", result, currentOrder().path("version").asLong()),
                    "operator",
                    key())
                .status())
        .isEqualTo(409);
  }

  @Test
  void changedTargetInvalidatesPassBeforeResolve() throws Exception {
    var result = runCheck();
    jdbc.update(
        "UPDATE tool_target SET version=version+1 WHERE service='order-service' AND environment='dev'");
    assertThat(
            call(
                    "/work-orders/" + order + "/recovery-actions",
                    "POST",
                    recoveryAction("RESOLVE", result, currentOrder().path("version").asLong()),
                    "operator",
                    key())
                .status())
        .isEqualTo(409);
  }

  @Test
  void changedRepairInvalidatesPass() throws Exception {
    var result = runCheck();
    jdbc.update(
        "UPDATE work_order SET version=version+1,actual_actions='Further repair' WHERE id=?",
        order);
    assertThat(
            call(
                    "/work-orders/" + order + "/recovery-actions",
                    "POST",
                    recoveryAction("RESOLVE", result, currentOrder().path("version").asLong()),
                    "operator",
                    key())
                .status())
        .isEqualTo(409);
  }

  @Test
  void failedCheckCannotResolveOrClose() throws Exception {
    doAnswer(invocation -> samples(invocation.getArgument(1), 150))
        .when(connector)
        .execute(any(), any());
    var result = runCheck();
    for (String action : List.of("RESOLVE", "CLOSE"))
      assertThat(
              call(
                      "/work-orders/" + order + "/recovery-actions",
                      "POST",
                      recoveryAction(action, result, currentOrder().path("version").asLong()),
                      "operator",
                      key())
                  .status())
          .isEqualTo(409);
  }

  @Test
  void unknownCheckCannotResolveOrClose() throws Exception {
    doThrow(new IllegalStateException("offline")).when(connector).execute(any(), any());
    var result = runCheck();
    assertThat(
            call(
                    "/work-orders/" + order + "/recovery-actions",
                    "POST",
                    recoveryAction("RESOLVE", result, currentOrder().path("version").asLong()),
                    "operator",
                    key())
                .status())
        .isEqualTo(409);
  }

  @Test
  void manualOverrideCannotForgeAutomaticPass() throws Exception {
    var result = runCheck();
    assertThat(
            call(
                    "/work-orders/" + order + "/recovery-actions",
                    "POST",
                    recoveryAction(
                        "MANUAL_OVERRIDE", result, currentOrder().path("version").asLong()),
                    "admin",
                    key())
                .status())
        .isIn(400, 409);
  }

  @Test
  void validPassAllowsWorkOrderResolutionAndClosure() throws Exception {
    var result = runCheck();
    var resolved =
        ok(
            "/work-orders/" + order + "/recovery-actions",
            "POST",
            recoveryAction("RESOLVE", result, currentOrder().path("version").asLong()),
            "operator",
            key(),
            200);
    assertThat(resolved.path("status").asText()).isEqualTo("RESOLVED");
    var closed =
        ok(
            "/work-orders/" + order + "/recovery-actions",
            "POST",
            recoveryAction("CLOSE", result, resolved.path("version").asLong()),
            "operator",
            key(),
            200);
    assertThat(closed.path("status").asText()).isEqualTo("CLOSED");
  }

  @Test
  void activeCriticalSignalBlocksResolution() throws Exception {
    var result = runCheck();
    jdbc.update(
        "INSERT INTO alert_signal(signal_key,latest_status,latest_occurred_at,incident_id) VALUES(?,'FIRING',?,?)",
        key(),
        Timestamp.from(Instant.now()),
        incident);
    assertThat(
            call(
                    "/work-orders/" + order + "/recovery-actions",
                    "POST",
                    recoveryAction("RESOLVE", result, currentOrder().path("version").asLong()),
                    "operator",
                    key())
                .status())
        .isEqualTo(409);
  }

  @Test
  void incidentNeedsAllWorkOrdersResolvedBeforeRecovery() throws Exception {
    var result = runCheck();
    jdbc.update("UPDATE incident SET status='MITIGATED' WHERE id=?", incident);
    long version =
        jdbc.queryForObject("SELECT version FROM incident WHERE id=?", Long.class, incident);
    assertThat(
            call(
                    "/incidents/" + incident + "/recovery-actions",
                    "POST",
                    recoveryAction("RESOLVE", result, version),
                    "operator",
                    key())
                .status())
        .isEqualTo(409);
  }

  @Test
  void ruleVersionChangeInvalidatesExistingPass() throws Exception {
    var result = runCheck();
    var body = new LinkedHashMap<>(ruleBody());
    body.put("ruleId", rule);
    body.put("expectedVersion", result.path("ruleVersion").asLong());
    body.put("threshold", 99);
    ok("/recovery-rules", "POST", body, "admin", key(), 200);
    assertThat(
            call(
                    "/work-orders/" + order + "/recovery-actions",
                    "POST",
                    recoveryAction("RESOLVE", result, currentOrder().path("version").asLong()),
                    "operator",
                    key())
                .status())
        .isEqualTo(409);
  }

  @Test
  void expiredPassCannotResolve() throws Exception {
    var result = runCheck();
    jdbc.update(
        "UPDATE recovery_check SET valid_until=? WHERE id=?",
        Timestamp.from(Instant.now().minusSeconds(1)),
        result.path("checkId").asText());
    assertThat(
            call(
                    "/work-orders/" + order + "/recovery-actions",
                    "POST",
                    recoveryAction("RESOLVE", result, currentOrder().path("version").asLong()),
                    "operator",
                    key())
                .status())
        .isEqualTo(409);
  }

  @Test
  void repairChangedDuringExternalQueryCannotCommitPass() throws Exception {
    doAnswer(
            invocation -> {
              jdbc.update(
                  "UPDATE work_order SET status='IN_PROGRESS',version=version+1 WHERE id=?", order);
              return samples(invocation.getArgument(1), 50);
            })
        .when(connector)
        .execute(any(), any());
    assertThat(runCheck().path("result").asText()).isEqualTo("UNKNOWN");
  }

  @Test
  void leaseExpiryDuringExternalQueryCannotCommitPass() throws Exception {
    doAnswer(
            invocation -> {
              jdbc.update(
                  "UPDATE recovery_check SET lease_until=? WHERE work_order_id=? AND status='RUNNING'",
                  Timestamp.from(Instant.now().minusSeconds(1)),
                  order);
              return samples(invocation.getArgument(1), 50);
            })
        .when(connector)
        .execute(any(), any());
    assertThat(runCheck().path("result").asText()).isEqualTo("UNKNOWN");
  }

  @Test
  void sourcePermissionRevocationDuringQueryDoesNotCommitPass() throws Exception {
    doAnswer(
            invocation -> {
              jdbc.update("UPDATE managed_user SET enabled=FALSE WHERE username='operator'");
              return samples(invocation.getArgument(1), 50);
            })
        .when(connector)
        .execute(any(), any());
    var accepted = startCheck(key());
    dispatch();
    try {
      assertThat(
              jdbc.queryForObject(
                  "SELECT result FROM recovery_check WHERE id=?",
                  String.class,
                  accepted.path("checkId").asText()))
          .isEqualTo("UNKNOWN");
    } finally {
      jdbc.update("UPDATE managed_user SET enabled=TRUE WHERE username='operator'");
    }
  }

  @Test
  void abandonedWorkerIsMarkedUnknownAndNotRetried() throws Exception {
    var accepted = startCheck(key());
    jdbc.update(
        "UPDATE recovery_check SET status='RUNNING',claim_token=?,lease_until=? WHERE id=?",
        key(),
        Timestamp.from(Instant.now().minusSeconds(1)),
        accepted.path("checkId").asText());
    dispatch();
    var result = check(accepted.path("checkId").asText());
    assertThat(result.path("result").asText()).isEqualTo("UNKNOWN");
    assertThat(result.path("status").asText()).isEqualTo("FAILED");
    verifyNoInteractions(connector);
  }

  @Test
  void closureRejectsUnobservedRecoveryTime() throws Exception {
    var result = runCheck();
    var body =
        new LinkedHashMap<>(
            recoveryAction("RESOLVE", result, currentOrder().path("version").asLong()));
    body.put("resolvedAt", Instant.now().plusSeconds(60).toString());
    assertThat(
            call("/work-orders/" + order + "/recovery-actions", "POST", body, "operator", key())
                .status())
        .isIn(400, 409);
  }

  @Test
  void incidentCompletesOnlyAfterVerifiedWorkOrderAndPreservesIdempotency() throws Exception {
    var result = runCheck();
    var resolved =
        ok(
            "/work-orders/" + order + "/recovery-actions",
            "POST",
            recoveryAction("RESOLVE", result, currentOrder().path("version").asLong()),
            "operator",
            key(),
            200);
    var closed =
        ok(
            "/work-orders/" + order + "/recovery-actions",
            "POST",
            recoveryAction("CLOSE", result, resolved.path("version").asLong()),
            "operator",
            key(),
            200);
    assertThat(closed.path("status").asText()).isEqualTo("CLOSED");
    jdbc.update(
        "UPDATE incident SET status='MITIGATED',first_occurred_at=? WHERE id=?",
        Timestamp.from(Instant.now().minusSeconds(600)),
        incident);
    long version =
        jdbc.queryForObject("SELECT version FROM incident WHERE id=?", Long.class, incident);
    var inc =
        ok(
            "/incidents/" + incident + "/recovery-actions",
            "POST",
            recoveryAction("RESOLVE", result, version),
            "operator",
            key(),
            200);
    assertThat(inc.path("status").asText()).isEqualTo("RESOLVED");
    String idempotency = key();
    var body = recoveryAction("CLOSE", result, inc.path("version").asLong());
    var ended =
        ok(
            "/incidents/" + incident + "/recovery-actions",
            "POST",
            body,
            "operator",
            idempotency,
            200);
    assertThat(ended.path("status").asText()).isEqualTo("CLOSED");
    var repeated =
        ok(
            "/incidents/" + incident + "/recovery-actions",
            "POST",
            body,
            "operator",
            idempotency,
            200);
    assertThat(repeated.path("version")).isEqualTo(ended.path("version"));
  }

  @Test
  void missingIncidentActionCannotImplicitlyResolve() throws Exception {
    var result = runCheck();
    var body = new LinkedHashMap<>(recoveryAction("RESOLVE", result, 1));
    body.remove("action");
    assertThat(
            call("/incidents/" + incident + "/recovery-actions", "POST", body, "operator", key())
                .status())
        .isEqualTo(400);
  }

  @Test
  void changedRepairMakesHistoryNonCurrent() throws Exception {
    var result = runCheck();
    jdbc.update(
        "UPDATE work_order SET version=version+1,performed_at=? WHERE id=?",
        Timestamp.from(Instant.now()),
        order);
    assertThat(check(result.path("checkId").asText()).path("current").asBoolean()).isFalse();
  }

  @Test
  void closingWorkOrderRetainsPreviouslyResolvedFacts() throws Exception {
    var result = runCheck();
    var resolved =
        ok(
            "/work-orders/" + order + "/recovery-actions",
            "POST",
            recoveryAction("RESOLVE", result, currentOrder().path("version").asLong()),
            "operator",
            key(),
            200);
    var originalTime =
        jdbc.queryForObject(
            "SELECT resolved_at FROM work_order WHERE id=?", Timestamp.class, order);
    var body =
        new LinkedHashMap<>(recoveryAction("CLOSE", result, resolved.path("version").asLong()));
    body.put("customerImpact", "Changed customer impact after resolving");
    body.put(
        "resolvedAt", Instant.parse(result.path("windowEnd").asText()).minusSeconds(1).toString());
    var closed =
        ok("/work-orders/" + order + "/recovery-actions", "POST", body, "operator", key(), 200);
    assertThat(closed.path("status").asText()).isEqualTo("CLOSED");
    assertThat(
            jdbc.queryForObject(
                "SELECT resolved_at FROM work_order WHERE id=?", Timestamp.class, order))
        .isEqualTo(originalTime);
    assertThat(
            jdbc.queryForObject(
                "SELECT customer_impact FROM work_order WHERE id=?", String.class, order))
        .isEqualTo("Customer impact confirmed ended");
  }

  @Test
  void closingIncidentRetainsPreviouslyResolvedFacts() throws Exception {
    var result = runCheck();
    var resolved =
        ok(
            "/work-orders/" + order + "/recovery-actions",
            "POST",
            recoveryAction("RESOLVE", result, currentOrder().path("version").asLong()),
            "operator",
            key(),
            200);
    ok(
        "/work-orders/" + order + "/recovery-actions",
        "POST",
        recoveryAction("CLOSE", result, resolved.path("version").asLong()),
        "operator",
        key(),
        200);
    jdbc.update(
        "UPDATE incident SET status='MITIGATED',first_occurred_at=? WHERE id=?",
        Timestamp.from(Instant.now().minusSeconds(600)),
        incident);
    long version =
        jdbc.queryForObject("SELECT version FROM incident WHERE id=?", Long.class, incident);
    var inc =
        ok(
            "/incidents/" + incident + "/recovery-actions",
            "POST",
            recoveryAction("RESOLVE", result, version),
            "operator",
            key(),
            200);
    var originalTime =
        jdbc.queryForObject(
            "SELECT resolved_at FROM incident WHERE id=?", Timestamp.class, incident);
    var body = new LinkedHashMap<>(recoveryAction("CLOSE", result, inc.path("version").asLong()));
    body.put("customerImpact", "Rewritten impact");
    body.put(
        "resolvedAt", Instant.parse(result.path("windowEnd").asText()).minusSeconds(1).toString());
    var closed =
        ok("/incidents/" + incident + "/recovery-actions", "POST", body, "operator", key(), 200);
    assertThat(closed.path("status").asText()).isEqualTo("CLOSED");
    assertThat(
            jdbc.queryForObject(
                "SELECT resolved_at FROM incident WHERE id=?", Timestamp.class, incident))
        .isEqualTo(originalTime);
    assertThat(
            jdbc.queryForObject(
                "SELECT customer_impact FROM incident WHERE id=?", String.class, incident))
        .isEqualTo("Customer impact confirmed ended");
  }

  JsonNode closeVerifiedOrder(JsonNode result) throws Exception {
    var resolved =
        ok(
            "/work-orders/" + order + "/recovery-actions",
            "POST",
            recoveryAction("RESOLVE", result, currentOrder().path("version").asLong()),
            "operator",
            key(),
            200);
    return ok(
        "/work-orders/" + order + "/recovery-actions",
        "POST",
        recoveryAction("CLOSE", result, resolved.path("version").asLong()),
        "operator",
        key(),
        200);
  }

  void markMitigatedForIncidentRecovery() {
    jdbc.update(
        "UPDATE incident SET status='MITIGATED',first_occurred_at=? WHERE id=?",
        Timestamp.from(Instant.now().minusSeconds(600)),
        incident);
  }

  @Test
  void closedWorkOrderCanRefreshExpiredVerificationWithoutChangingHistoricalFacts()
      throws Exception {
    var original = runCheck();
    closeVerifiedOrder(original);
    markMitigatedForIncidentRecovery();
    long version =
        jdbc.queryForObject("SELECT version FROM incident WHERE id=?", Long.class, incident);
    var recovered =
        ok(
            "/incidents/" + incident + "/recovery-actions",
            "POST",
            recoveryAction("RESOLVE", original, version),
            "operator",
            key(),
            200);
    var oldResolved =
        jdbc.queryForObject(
            "SELECT resolved_at FROM work_order WHERE id=?", Timestamp.class, order);
    var oldClosed =
        jdbc.queryForObject("SELECT closed_at FROM work_order WHERE id=?", Timestamp.class, order);
    long oldVersion = currentOrder().path("version").asLong();
    jdbc.update(
        "UPDATE recovery_check SET valid_until=? WHERE id=?",
        Timestamp.from(Instant.now().minusSeconds(1)),
        original.path("checkId").asText());
    var refreshed = runCheck();
    assertThat(refreshed.path("result").asText()).isEqualTo("PASS");
    assertThat(currentOrder().path("status").asText()).isEqualTo("CLOSED");
    assertThat(currentOrder().path("version").asLong()).isEqualTo(oldVersion);
    assertThat(
            jdbc.queryForObject(
                "SELECT resolved_at FROM work_order WHERE id=?", Timestamp.class, order))
        .isEqualTo(oldResolved);
    assertThat(
            jdbc.queryForObject(
                "SELECT closed_at FROM work_order WHERE id=?", Timestamp.class, order))
        .isEqualTo(oldClosed);
    var ended =
        ok(
            "/incidents/" + incident + "/recovery-actions",
            "POST",
            recoveryAction("CLOSE", refreshed, recovered.path("version").asLong()),
            "operator",
            key(),
            200);
    assertThat(ended.path("status").asText()).isEqualTo("CLOSED");
  }

  @ParameterizedTest
  @ValueSource(strings = {"FAIL", "UNKNOWN"})
  void latestNegativeRecheckCannotBeBypassedWithOlderPass(String outcome) throws Exception {
    var original = runCheck();
    closeVerifiedOrder(original);
    markMitigatedForIncidentRecovery();
    long version =
        jdbc.queryForObject("SELECT version FROM incident WHERE id=?", Long.class, incident);
    if (outcome.equals("FAIL"))
      doAnswer(invocation -> samples(invocation.getArgument(1), 150))
          .when(connector)
          .execute(any(), any());
    else doThrow(new IllegalStateException("offline")).when(connector).execute(any(), any());
    var latest = runCheck();
    assertThat(latest.path("result").asText()).isEqualTo(outcome);
    assertThat(
            call(
                    "/incidents/" + incident + "/recovery-actions",
                    "POST",
                    recoveryAction("RESOLVE", original, version),
                    "operator",
                    key())
                .status())
        .isEqualTo(409);
  }

  @Test
  void closedIncidentRejectsAdditionalReadOnlyRecoveryChecks() throws Exception {
    var original = runCheck();
    closeVerifiedOrder(original);
    markMitigatedForIncidentRecovery();
    long version =
        jdbc.queryForObject("SELECT version FROM incident WHERE id=?", Long.class, incident);
    var resolved =
        ok(
            "/incidents/" + incident + "/recovery-actions",
            "POST",
            recoveryAction("RESOLVE", original, version),
            "operator",
            key(),
            200);
    ok(
        "/incidents/" + incident + "/recovery-actions",
        "POST",
        recoveryAction("CLOSE", original, resolved.path("version").asLong()),
        "operator",
        key(),
        200);
    assertThat(
            call(
                    "/work-orders/" + order + "/recovery-checks",
                    "POST",
                    Map.of(
                        "ruleId",
                        rule,
                        "expectedWorkOrderVersion",
                        currentOrder().path("version").asLong()),
                    "operator",
                    key())
                .status())
        .isEqualTo(409);
  }

  @Test
  void queuedRecheckAlreadyPreventsReusingOlderPass() throws Exception {
    var original = runCheck();
    closeVerifiedOrder(original);
    markMitigatedForIncidentRecovery();
    long version =
        jdbc.queryForObject("SELECT version FROM incident WHERE id=?", Long.class, incident);
    var queued = startCheck(key());
    assertThat(queued.path("status").asText()).isEqualTo("QUEUED");
    assertThat(
            call(
                    "/incidents/" + incident + "/recovery-actions",
                    "POST",
                    recoveryAction("RESOLVE", original, version),
                    "operator",
                    key())
                .status())
        .isEqualTo(409);
    assertThat(check(original.path("checkId").asText()).path("current").asBoolean()).isFalse();
  }

  @Test
  void businessErrorRatioRuleValidatesUnitAndThresholdRange() throws Exception {
    var body = ruleBody();
    body.put("selector", "HTTP_ERROR_RATIO");
    body.put("unit", "ratio");
    body.put("threshold", 0.05);
    var saved = ok("/recovery-rules", "POST", body, "admin", key(), 200);
    assertThat(saved.path("selector").asText()).isEqualTo("HTTP_ERROR_RATIO");
    assertThat(saved.path("unit").asText()).isEqualTo("ratio");
    for (double threshold : List.of(-0.01, 1.01)) {
      body.put("threshold", threshold);
      var rejected = call("/recovery-rules", "POST", body, "admin", key());
      assertThat(rejected.status()).isEqualTo(409);
      assertThat(rejected.code()).isEqualTo("RECOVERY_RULE_INVALID");
    }
    body.put("threshold", 0.05);
    body.put("unit", "percent");
    var rejected = call("/recovery-rules", "POST", body, "admin", key());
    assertThat(rejected.status()).isEqualTo(409);
    assertThat(rejected.code()).isEqualTo("RECOVERY_RULE_INVALID");
  }

  @Test
  void fiveSecondBusinessRecoveryPassesOnlyWithCompleteRequestedSamples() throws Exception {
    var body = ruleBody();
    body.put("selector", "HTTP_ERROR_RATIO");
    body.put("unit", "ratio");
    body.put("threshold", 0.05);
    body.put("sampleIntervalSeconds", 5);
    var saved = ok("/recovery-rules", "POST", body, "admin", key(), 200);
    rule = saved.path("ruleId").asText();
    doAnswer(invocation -> samples(invocation.getArgument(1), 0.01))
        .when(connector)
        .execute(any(), any());
    var result = runCheck();
    assertThat(result.path("result").asText()).isEqualTo("PASS");
    assertThat(result.path("observations").size()).isEqualTo(13);
    var request = org.mockito.ArgumentCaptor.forClass(ToolRequest.class);
    verify(connector).execute(any(), request.capture());
    assertThat(request.getValue().selector()).isEqualTo("HTTP_ERROR_RATIO");
    assertThat(request.getValue().sampleIntervalSeconds()).isEqualTo(5);
    for (JsonNode observation : result.path("observations"))
      assertThat(observation.path("unit").asText()).isEqualTo("ratio");
  }
}
