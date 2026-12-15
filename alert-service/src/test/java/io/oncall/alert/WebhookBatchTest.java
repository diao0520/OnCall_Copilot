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
package io.oncall.alert;

import io.oncall.alert.reliability.OutboxDispatcher;
import io.oncall.alert.ingest.AlertIngestion;
import io.oncall.alert.ingest.GenericAlert;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:batch;MODE=MySQL;DB_CLOSE_DELAY=-1",
      "spring.datasource.username=sa",
      "spring.datasource.password=",
      "oncall.webhook-secret=test-secret-with-at-least-32-characters",
      "oncall.admin-password=test-admin-password",
      "oncall.operator-password=test-operator-password",
      "oncall.worker-enabled=false",
      "oncall.requests-per-minute=20000",
      "oncall.messaging.mode=local",
      "oncall.notification.enabled=false"
    })
@AutoConfigureMockMvc
class WebhookBatchTest {
  private static final String SECRET = "test-secret-with-at-least-32-characters";
  @Autowired JdbcTemplate jdbc;
  @Autowired MockMvc mvc;
  @Autowired ObjectMapper mapper;
  @Autowired AlertIngestion ingestion;
  @Autowired OutboxDispatcher dispatcher;

  @BeforeEach
  void clearDatabase() {
    for (String table :
        List.of(
            "notification_task",
            "reliability_audit",
            "mq_quarantine",
            "incident_timeline",
            "incident_alert_rel",
            "active_incident_group",
            "alert_signal",
            "processed_event",
            "outbox_event",
            "alert_delivery",
            "webhook_nonce",
            "alert_event",
            "incident")) jdbc.update("DELETE FROM " + table);
    jdbc.update(
        "UPDATE notification_channel_gate SET next_allowed_at=? WHERE channel='WECOM'",
        Timestamp.from(Instant.EPOCH));
  }

  @Test
  void signedSkyWalkingBatchCommitsTwoEventsWithOneNonce() throws Exception {
    long start = Instant.now().minusSeconds(1).toEpochMilli();
    String body =
        mapper.writeValueAsString(
            List.of(
                sky("order-id-1", start, "latency high"),
                sky("order-id-2", start, "latency high")));
    var result = webhook(body, UUID.randomUUID().toString());
    assertThat(result.getResponse().getStatus()).isEqualTo(202);
    assertThat(
            mapper
                .readTree(result.getResponse().getContentAsString())
                .path("data")
                .path("acceptedCount")
                .asInt())
        .isEqualTo(2);
    assertThat(count("alert_delivery")).isEqualTo(2);
    assertThat(count("alert_event")).isEqualTo(2);
    assertThat(count("outbox_event")).isEqualTo(2);
    assertThat(jdbc.queryForList("SELECT trace_id FROM outbox_event", String.class))
        .hasSize(2)
        .containsOnly(result.getResponse().getHeader("X-Request-Id"));
    assertThat(count("webhook_nonce")).isEqualTo(1);
    assertThat(count("incident")).isZero();
  }

  @Test
  void sameBatchNonceIsRejectedWithoutAddingDeliveries() throws Exception {
    String body =
        mapper.writeValueAsString(
            List.of(sky("order-id", Instant.now().toEpochMilli(), "latency high")));
    String nonce = UUID.randomUUID().toString();
    assertThat(webhook(body, nonce).getResponse().getStatus()).isEqualTo(202);
    assertThat(webhook(body, nonce).getResponse().getStatus()).isEqualTo(409);
    assertThat(count("alert_delivery")).isEqualTo(1);
    assertThat(count("webhook_nonce")).isEqualTo(1);
  }

  @Test
  void invalidSecondItemRejectsWholeBatchBeforePersistence() throws Exception {
    long time = Instant.now().toEpochMilli();
    var invalid = new java.util.HashMap<>(sky("bad-id", time, "latency high"));
    invalid.remove("ruleName");
    String body =
        mapper.writeValueAsString(List.of(sky("valid-id", time, "latency high"), invalid));
    assertThat(webhook(body, UUID.randomUUID().toString()).getResponse().getStatus())
        .isEqualTo(400);
    assertThat(count("alert_delivery")).isZero();
    assertThat(count("alert_event")).isZero();
    assertThat(count("outbox_event")).isZero();
    assertThat(count("webhook_nonce")).isZero();
  }

  @Test
  void conflictInSecondItemRollsBackFirstItemAndNonce() throws Exception {
    long time = Instant.now().minusSeconds(1).toEpochMilli();
    String original = mapper.writeValueAsString(List.of(sky("existing-id", time, "latency high")));
    assertThat(webhook(original, UUID.randomUUID().toString()).getResponse().getStatus())
        .isEqualTo(202);
    String conflicting =
        mapper.writeValueAsString(
            List.of(
                sky("new-id", time, "new observation"),
                sky("existing-id", time, "changed business payload")));
    assertThat(webhook(conflicting, UUID.randomUUID().toString()).getResponse().getStatus())
        .isEqualTo(409);
    assertThat(count("alert_delivery")).isEqualTo(1);
    assertThat(count("alert_event")).isEqualTo(1);
    assertThat(count("outbox_event")).isEqualTo(1);
    assertThat(count("webhook_nonce")).isEqualTo(1);
    assertThat(jdbc.queryForObject("SELECT title FROM alert_event", String.class))
        .isEqualTo("latency high");
  }

  @Test
  void twoAggregatedGenericEventsAndReplayedConsumptionCreateOneNotification() {
    addGeneric("first");
    addGeneric("second");
    dispatcher.dispatch();
    assertThat(count("incident")).isEqualTo(1);
    assertThat(count("incident_alert_rel")).isEqualTo(2);
    assertThat(count("notification_task")).isEqualTo(1);
    jdbc.update("UPDATE outbox_event SET status='PENDING'");
    dispatcher.dispatch();
    assertThat(count("notification_task")).isEqualTo(1);
    assertThat(count("incident_alert_rel")).isEqualTo(2);
    assertThat(jdbc.queryForObject("SELECT status FROM notification_task", String.class))
        .isEqualTo("PENDING");
  }

  @Test
  void reliabilityReadEndpointsAreAdminOnly() throws Exception {
    for (String resource : List.of("dlq", "notifications")) {
      assertThat(
              mvc.perform(
                      get("/api/v1/admin/" + resource)
                          .with(httpBasic("operator", "test-operator-password")))
                  .andReturn()
                  .getResponse()
                  .getStatus())
          .isEqualTo(403);
      var allowed =
          mvc.perform(
                  get("/api/v1/admin/" + resource).with(httpBasic("admin", "test-admin-password")))
              .andReturn();
      assertThat(allowed.getResponse().getStatus()).isEqualTo(200);
      assertThat(mapper.readTree(allowed.getResponse().getContentAsString()).path("data").isArray())
          .isTrue();
    }
  }

  @Test
  void outboxReplayPreservesEventIdentityAndAuditsOneAcceptedAction() throws Exception {
    addGeneric("replay");
    String id = jdbc.queryForObject("SELECT id FROM outbox_event", String.class);
    String eventId = jdbc.queryForObject("SELECT event_id FROM outbox_event", String.class);
    jdbc.update("UPDATE outbox_event SET status='DLQ',attempts=5");
    String path = "/api/v1/admin/outbox/" + id + "/replay";
    assertThat(adminWrite(path, "operator", "confirmed retry").getResponse().getStatus())
        .isEqualTo(403);
    assertThat(jdbc.queryForObject("SELECT status FROM outbox_event", String.class))
        .isEqualTo("DLQ");
    assertThat(
            adminWrite(path, "admin", "operator confirmed broker recovery")
                .getResponse()
                .getStatus())
        .isEqualTo(200);
    assertThat(jdbc.queryForObject("SELECT status FROM outbox_event", String.class))
        .isEqualTo("PENDING");
    assertThat(jdbc.queryForObject("SELECT event_id FROM outbox_event", String.class))
        .isEqualTo(eventId);
    assertThat(jdbc.queryForObject("SELECT attempts FROM outbox_event", Integer.class)).isZero();
    assertThat(count("reliability_audit")).isEqualTo(1);
    assertThat(jdbc.queryForObject("SELECT actor_id FROM reliability_audit", String.class))
        .isEqualTo("admin");
    assertThat(adminWrite(path, "admin", "duplicate retry request").getResponse().getStatus())
        .isEqualTo(409);
    assertThat(count("reliability_audit")).isEqualTo(1);
  }

  @Test
  void outboxReplayValidatesReasonAndMissingResource() throws Exception {
    addGeneric("reason");
    String id = jdbc.queryForObject("SELECT id FROM outbox_event", String.class);
    jdbc.update("UPDATE outbox_event SET status='DLQ'");
    assertThat(
            adminWrite("/api/v1/admin/outbox/" + id + "/replay", "admin", " ")
                .getResponse()
                .getStatus())
        .isEqualTo(400);
    assertThat(jdbc.queryForObject("SELECT status FROM outbox_event", String.class))
        .isEqualTo("DLQ");
    assertThat(
            adminWrite(
                    "/api/v1/admin/outbox/" + UUID.randomUUID() + "/replay",
                    "admin",
                    "missing record")
                .getResponse()
                .getStatus())
        .isEqualTo(404);
    assertThat(count("reliability_audit")).isZero();
  }

  @Test
  void notificationRetryOnlyAcceptsExplicitFailureAndAudits() throws Exception {
    addGeneric("notification");
    dispatcher.dispatch();
    String id = jdbc.queryForObject("SELECT id FROM notification_task", String.class);
    String path = "/api/v1/admin/notifications/" + id + "/retry";
    jdbc.update("UPDATE notification_task SET status='DLQ',attempts=5");
    assertThat(adminWrite(path, "operator", "retry requested").getResponse().getStatus())
        .isEqualTo(403);
    assertThat(adminWrite(path, "admin", "confirmed delivery failure").getResponse().getStatus())
        .isEqualTo(200);
    assertThat(jdbc.queryForObject("SELECT status FROM notification_task", String.class))
        .isEqualTo("PENDING");
    assertThat(count("reliability_audit")).isEqualTo(1);
    assertThat(jdbc.queryForObject("SELECT action FROM reliability_audit", String.class))
        .isEqualTo("NOTIFICATION_RETRY");
    jdbc.update("UPDATE notification_task SET status='DELIVERY_UNCERTAIN'");
    assertThat(adminWrite(path, "admin", "cannot confirm delivery").getResponse().getStatus())
        .isEqualTo(409);
    assertThat(jdbc.queryForObject("SELECT status FROM notification_task", String.class))
        .isEqualTo("DELIVERY_UNCERTAIN");
    assertThat(count("reliability_audit")).isEqualTo(1);
    assertThat(jdbc.queryForObject("SELECT sent_at FROM notification_task", Timestamp.class))
        .isNull();
  }

  @Test
  void notificationRetryRejectsBlankReasonAndMissingTask() throws Exception {
    assertThat(
            adminWrite("/api/v1/admin/notifications/" + UUID.randomUUID() + "/retry", "admin", " ")
                .getResponse()
                .getStatus())
        .isEqualTo(400);
    assertThat(
            adminWrite(
                    "/api/v1/admin/notifications/" + UUID.randomUUID() + "/retry",
                    "admin",
                    "missing task")
                .getResponse()
                .getStatus())
        .isEqualTo(404);
    assertThat(count("reliability_audit")).isZero();
  }

  private Map<String, Object> sky(String id, long time, String message) {
    return Map.of(
        "scopeId",
        1,
        "scope",
        "SERVICE",
        "name",
        "order-service",
        "id0",
        id,
        "id1",
        "",
        "ruleName",
        "service_resp_time_rule",
        "alarmMessage",
        message,
        "startTime",
        time,
        "tags",
        List.of());
  }

  private MvcResult webhook(String body, String nonce) throws Exception {
    String timestamp = Instant.now().toString();
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
    String signature =
        "sha256="
            + HexFormat.of()
                .formatHex(
                    mac.doFinal(
                        (timestamp + "\n" + nonce + "\n" + body).getBytes(StandardCharsets.UTF_8)));
    return mvc.perform(
            post("/api/v1/alerts/webhook/skywalking-demo")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .header("X-OnCall-Timestamp", timestamp)
                .header("X-OnCall-Nonce", nonce)
                .header("X-OnCall-Signature", signature))
        .andReturn();
  }

  private MvcResult adminWrite(String path, String username, String reason) throws Exception {
    String password = username.equals("admin") ? "test-admin-password" : "test-operator-password";
    return mvc.perform(
            post(path)
                .with(httpBasic(username, password))
                .header("X-OnCall-Client", "web")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of("reason", reason))))
        .andReturn();
  }

  private void addGeneric(String id) {
    Instant time = Instant.parse("2026-10-28T10:00:00Z");
    var alert =
        new GenericAlert(
            id,
            "FIRING",
            "SEV2",
            "Batch notification test",
            "POOL_HIGH",
            "order-service",
            "dev",
            "batch-cluster",
            "default",
            "pod-" + id,
            time,
            time);
    ingestion.accept(
        "generic-demo", UUID.randomUUID().toString(), alert, UUID.randomUUID().toString());
  }

  private int count(String table) {
    return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
  }
}
