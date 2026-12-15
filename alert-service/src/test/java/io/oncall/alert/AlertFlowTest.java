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
import io.oncall.alert.incident.IncidentAggregator;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:flow;MODE=MySQL;DB_CLOSE_DELAY=-1",
      "spring.datasource.username=sa",
      "spring.datasource.password=",
      "oncall.webhook-secret=test-secret-with-at-least-32-characters",
      "oncall.admin-password=test-admin-password",
      "oncall.operator-password=test-operator-password",
      "oncall.worker-enabled=false",
      "oncall.messaging.mode=local",
      "oncall.notification.enabled=false",
      "oncall.requests-per-minute=20000"
    })
@AutoConfigureMockMvc
class AlertFlowTest {
  private static final String SECRET = "test-secret-with-at-least-32-characters";
  private static final String WEBHOOK = "/api/v1/alerts/webhook/generic-demo";
  private static final Instant CYCLE = Instant.parse("2026-10-28T10:00:00Z");
  @Autowired MockMvc mvc;
  @Autowired JdbcTemplate jdbc;
  @Autowired ObjectMapper mapper;
  @Autowired OutboxDispatcher dispatcher;
  @Autowired io.micrometer.core.instrument.MeterRegistry meters;
  @SpyBean IncidentAggregator aggregator;

  @BeforeEach
  void clearDatabase() {
    for (String table :
        List.of(
            "notification_task",
            "notification_channel_gate",
            "mq_quarantine",
            "reliability_audit",
            "incident_timeline",
            "incident_alert_rel",
            "active_incident_group",
            "alert_signal",
            "processed_event",
            "outbox_event",
            "alert_delivery",
            "webhook_nonce",
            "alert_event",
            "incident")) {
      jdbc.update("DELETE FROM " + table);
    }
  }

  @Test
  void validWebhookCommitsDeliveryEventAndOutboxBeforeReturningAccepted() throws Exception {
    long initialIngest = meters.timer("oncall.ingest.latency").count();
    long initialConsume = meters.timer("oncall.mq.consume.latency").count();
    long initialAggregation = meters.timer("oncall.incident.aggregation.latency").count();
    MvcResult result = deliver(payload("event-1", "FIRING", "order-service", "dev", "pod-1"));
    assertThat(result.getResponse().getStatus()).isEqualTo(202);
    JsonNode data = mapper.readTree(result.getResponse().getContentAsString()).path("data");
    assertThat(data.path("ingestId").asText()).isNotBlank();
    assertThat(data.path("acceptedCount").asInt()).isEqualTo(1);
    assertThat(count("alert_delivery")).isEqualTo(1);
    assertThat(count("alert_event")).isEqualTo(1);
    assertThat(count("outbox_event")).isEqualTo(1);
    assertThat(count("incident")).isZero();
    dispatcher.dispatch();
    assertThat(count("incident")).isEqualTo(1);
    assertThat(count("incident_alert_rel")).isEqualTo(1);
    assertThat(meters.timer("oncall.ingest.latency").count()).isEqualTo(initialIngest + 1);
    assertThat(meters.timer("oncall.mq.consume.latency").count()).isEqualTo(initialConsume + 1);
    assertThat(meters.timer("oncall.incident.aggregation.latency").count())
        .isEqualTo(initialAggregation + 1);
    assertThat(jdbc.queryForObject("SELECT status FROM outbox_event", String.class))
        .isEqualTo("PUBLISHED");
  }

  @Test
  void tamperedBodyAndExpiredTimestampCannotCreateEvents() throws Exception {
    String original = payload("event-tamper", "FIRING", "order-service", "dev", "pod-1");
    String timestamp = Instant.now().toString();
    String nonce = UUID.randomUUID().toString();
    MvcResult tampered =
        mvc.perform(
                signed(original, timestamp, nonce)
                    .content(original.replace("order-service", "other-service")))
            .andReturn();
    assertThat(tampered.getResponse().getStatus()).isIn(401, 403);
    MvcResult expired =
        mvc.perform(
                signed(
                    original,
                    Instant.now().minusSeconds(600).toString(),
                    UUID.randomUUID().toString()))
            .andReturn();
    assertThat(expired.getResponse().getStatus()).isIn(401, 403);
    assertThat(count("alert_event")).isZero();
    assertThat(count("outbox_event")).isZero();
  }

  @Test
  void nonceReplayCannotRepeatPersistentSideEffects() throws Exception {
    String body = payload("event-replay", "FIRING", "order-service", "dev", "pod-1");
    String timestamp = Instant.now().toString();
    String nonce = UUID.randomUUID().toString();
    assertThat(mvc.perform(signed(body, timestamp, nonce)).andReturn().getResponse().getStatus())
        .isEqualTo(202);
    int replayStatus =
        mvc.perform(signed(body, timestamp, nonce)).andReturn().getResponse().getStatus();
    assertThat(replayStatus).isIn(401, 403, 409);
    assertThat(count("alert_delivery")).isEqualTo(1);
    assertThat(count("alert_event")).isEqualTo(1);
    assertThat(count("outbox_event")).isEqualTo(1);
  }

  @Test
  void thousandDeliveriesHaveOneEffectiveEventAndOneIncident() throws Exception {
    String body = payload("event-duplicate", "FIRING", "order-service", "dev", "pod-1");
    for (int index = 0; index < 1000; index++) {
      assertThat(deliver(body).getResponse().getStatus()).isEqualTo(202);
    }
    dispatcher.dispatch();
    assertThat(count("alert_delivery")).isEqualTo(1000);
    assertThat(count("alert_event")).isEqualTo(1);
    assertThat(count("outbox_event")).isEqualTo(1);
    assertThat(count("incident")).isEqualTo(1);
    assertThat(jdbc.queryForObject("SELECT alert_count FROM incident", Integer.class)).isEqualTo(1);
  }

  @Test
  void fiftyConcurrentInstancesAggregateWithoutLosingAnyEvents() throws Exception {
    CountDownLatch start = new CountDownLatch(1);
    List<Callable<Integer>> work = new ArrayList<>();
    for (int index = 0; index < 50; index++) {
      String body = payload("parallel-" + index, "FIRING", "order-service", "dev", "pod-" + index);
      work.add(
          () -> {
            start.await();
            return deliver(body).getResponse().getStatus();
          });
    }
    try (var executor = Executors.newFixedThreadPool(10)) {
      var futures = work.stream().map(executor::submit).toList();
      start.countDown();
      for (var future : futures) assertThat(future.get()).isEqualTo(202);
    }
    dispatcher.dispatch();
    assertThat(count("alert_event")).isEqualTo(50);
    assertThat(count("incident")).isEqualTo(1);
    assertThat(count("incident_alert_rel")).isEqualTo(50);
    assertThat(jdbc.queryForObject("SELECT alert_count FROM incident", Integer.class))
        .isEqualTo(50);
  }

  @Test
  void environmentClusterAndNamespaceBelongToAggregationScope() throws Exception {
    String base = payload("scope-dev", "FIRING", "order-service", "dev", "pod-1");
    assertThat(deliver(base).getResponse().getStatus()).isEqualTo(202);
    assertThat(
            deliver(payload("scope-prod", "FIRING", "order-service", "prod", "pod-2"))
                .getResponse()
                .getStatus())
        .isEqualTo(202);
    assertThat(
            deliver(
                    base.replace("scope-dev", "scope-cluster")
                        .replace("local-cluster", "other-cluster"))
                .getResponse()
                .getStatus())
        .isEqualTo(202);
    assertThat(
            deliver(base.replace("scope-dev", "scope-namespace").replace("default-ns", "other-ns"))
                .getResponse()
                .getStatus())
        .isEqualTo(202);
    dispatcher.dispatch();
    assertThat(count("incident")).isEqualTo(4);
  }

  @Test
  void repeatedDispatchDoesNotDuplicateRelationsCountsOrTimeline() throws Exception {
    deliver(payload("event-consume", "FIRING", "order-service", "dev", "pod-1"));
    dispatcher.dispatch();
    int timelineCount = count("incident_timeline");
    jdbc.update("UPDATE outbox_event SET status='PENDING'");
    dispatcher.dispatch();
    dispatcher.dispatch();
    assertThat(count("incident")).isEqualTo(1);
    assertThat(count("incident_alert_rel")).isEqualTo(1);
    assertThat(count("incident_timeline")).isEqualTo(timelineCount);
    assertThat(jdbc.queryForObject("SELECT alert_count FROM incident", Integer.class)).isEqualTo(1);
  }

  @Test
  void sameVersionCanOnlyBeAcknowledgedOnceAndIllegalTransitionsCannotMutateState()
      throws Exception {
    String id = createIncident("transition", "order-service", "dev");
    int before = count("incident_timeline");
    assertThat(transition(id, "ACKNOWLEDGE", 0).getResponse().getStatus()).isEqualTo(200);
    var stale = transition(id, "ACKNOWLEDGE", 0).getResponse();
    assertThat(stale.getStatus()).isEqualTo(409);
    var rejected = transition(id, "CLOSE", 1).getResponse();
    assertThat(rejected.getStatus()).isEqualTo(409);
    for (var response : List.of(stale, rejected)) {
      var details = mapper.readTree(response.getContentAsString()).path("data");
      assertThat(details.path("currentStatus").asText()).isEqualTo("ACKNOWLEDGED");
      assertThat(details.path("currentVersion").asInt()).isEqualTo(1);
      assertThat(details.path("allowedActions").get(0).asText()).isEqualTo("START_INVESTIGATION");
    }
    assertThat(jdbc.queryForObject("SELECT status FROM incident WHERE id=?", String.class, id))
        .isEqualTo("ACKNOWLEDGED");
    assertThat(jdbc.queryForObject("SELECT version FROM incident WHERE id=?", Integer.class, id))
        .isEqualTo(1);
    assertThat(count("incident_timeline")).isEqualTo(before + 1);
  }

  @Test
  void onlyOwnerOrAdminCanReleaseAcknowledgementAndPreserveFirstAckTime() throws Exception {
    String id = createIncident("release-ack", "order-service", "dev");
    assertThat(transition(id, "ACKNOWLEDGE", 0).getResponse().getStatus()).isEqualTo(200);
    var acknowledgedAt =
        jdbc.queryForObject("SELECT acknowledged_at FROM incident WHERE id=?", Timestamp.class, id);
    assertThat(acknowledgedAt).isNotNull();
    assertThat(transition(id, "RELEASE_ACKNOWLEDGEMENT", 1, "operator").getResponse().getStatus())
        .isEqualTo(403);
    var rejected = transition(id, "CLOSE", 1, "operator").getResponse();
    assertThat(rejected.getStatus()).isEqualTo(409);
    assertThat(mapper.readTree(rejected.getContentAsString()).at("/data/allowedActions/0").asText())
        .isEqualTo("START_INVESTIGATION");
    assertThat(mapper.readTree(rejected.getContentAsString()).at("/data/allowedActions").size())
        .isEqualTo(1);
    jdbc.update("UPDATE incident SET owner_id=? WHERE id=?", "operator", id);
    assertThat(transition(id, "RELEASE_ACKNOWLEDGEMENT", 1, "operator").getResponse().getStatus())
        .isEqualTo(200);
    assertThat(transition(id, "RELEASE_ACKNOWLEDGEMENT", 1).getResponse().getStatus())
        .isEqualTo(409);
    assertThat(transition(id, "RELEASE_ACKNOWLEDGEMENT", 2).getResponse().getStatus())
        .isEqualTo(409);
    assertThat(jdbc.queryForObject("SELECT status FROM incident WHERE id=?", String.class, id))
        .isEqualTo("OPEN");
    assertThat(jdbc.queryForObject("SELECT assignee_id FROM incident WHERE id=?", String.class, id))
        .isNull();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM incident_timeline WHERE incident_id=? AND event_type=? AND actor_id=?",
                Integer.class,
                id,
                "ACK_RELEASED",
                "operator"))
        .isEqualTo(1);
    assertThat(transition(id, "ACKNOWLEDGE", 2).getResponse().getStatus()).isEqualTo(200);
    assertThat(
            jdbc.queryForObject(
                "SELECT acknowledged_at FROM incident WHERE id=?", Timestamp.class, id))
        .isEqualTo(acknowledgedAt);
  }

  @Test
  void concurrentAcknowledgementsOnlyCommitOneVersionAndTimelineEntry() throws Exception {
    String id = createIncident("ack-race", "order-service", "dev");
    int before = count("incident_timeline");
    CountDownLatch start = new CountDownLatch(1);
    Callable<Integer> ack =
        () -> {
          start.await();
          return transition(id, "ACKNOWLEDGE", 0).getResponse().getStatus();
        };
    try (var executor = Executors.newFixedThreadPool(2)) {
      var first = executor.submit(ack);
      var second = executor.submit(ack);
      start.countDown();
      assertThat(List.of(first.get(), second.get())).containsExactlyInAnyOrder(200, 409);
    }
    assertThat(jdbc.queryForObject("SELECT version FROM incident WHERE id=?", Integer.class, id))
        .isEqualTo(1);
    assertThat(count("incident_timeline")).isEqualTo(before + 1);
  }

  @Test
  void allIncidentResourcesRequireAuthenticationAndEnforceCurrentObjectScope() throws Exception {
    String allowed = createIncident("scope-allowed", "order-service", "dev");
    String denied = createIncident("scope-denied", "payment-service", "prod");
    for (String suffix : List.of("", "/alerts", "/timeline")) {
      assertThat(
              mvc.perform(get("/api/v1/incidents/" + denied + suffix))
                  .andReturn()
                  .getResponse()
                  .getStatus())
          .isEqualTo(401);
      assertThat(
              mvc.perform(
                      get("/api/v1/incidents/" + denied + suffix)
                          .with(httpBasic("operator", "test-operator-password")))
                  .andReturn()
                  .getResponse()
                  .getStatus())
          .isEqualTo(403);
      assertThat(
              mvc.perform(
                      get("/api/v1/incidents/" + allowed + suffix)
                          .with(httpBasic("operator", "test-operator-password")))
                  .andReturn()
                  .getResponse()
                  .getStatus())
          .isEqualTo(200);
    }
    MvcResult list =
        mvc.perform(get("/api/v1/incidents").with(httpBasic("operator", "test-operator-password")))
            .andReturn();
    assertThat(list.getResponse().getStatus()).isEqualTo(200);
    JsonNode data = mapper.readTree(list.getResponse().getContentAsString()).path("data");
    assertThat(data.path("total").asInt()).isEqualTo(1);
    assertThat(data.path("items").get(0).path("incidentId").asText()).isEqualTo(allowed);
    assertThat(
            mvc.perform(
                    post("/api/v1/incidents/" + denied + "/transitions")
                        .with(httpBasic("operator", "test-operator-password"))
                        .header("X-OnCall-Client", "web")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                            mapper.writeValueAsString(
                                Map.of(
                                    "action",
                                    "ACKNOWLEDGE",
                                    "expectedVersion",
                                    0,
                                    "reason",
                                    "operator investigation"))))
                .andReturn()
                .getResponse()
                .getStatus())
        .isEqualTo(403);
  }

  @Test
  void firingAndResolvedAreDistinctEventsAndResolutionDoesNotCloseIncident() throws Exception {
    deliver(payload("cycle-1", "FIRING", "order-service", "dev", "pod-1"));
    dispatcher.dispatch();
    deliver(
        payload("cycle-1", "RESOLVED", "order-service", "dev", "pod-1")
            .replace(CYCLE.toString() + "\"}", CYCLE.plusSeconds(60).toString() + "\"}"));
    dispatcher.dispatch();
    assertThat(count("alert_event")).isEqualTo(2);
    assertThat(count("incident")).isEqualTo(1);
    assertThat(jdbc.queryForObject("SELECT status FROM incident", String.class)).isEqualTo("OPEN");
  }

  @Test
  void orphanResolvedEventCannotCreateIncident() throws Exception {
    assertThat(
            deliver(payload("orphan-resolved", "RESOLVED", "order-service", "dev", "pod-1"))
                .getResponse()
                .getStatus())
        .isEqualTo(202);
    dispatcher.dispatch();
    assertThat(count("alert_event")).isEqualTo(1);
    assertThat(count("incident")).isZero();
  }

  @Test
  void malformedPayloadUnknownEnvironmentAndInvalidPagingAreRejected() throws Exception {
    String valid = payload("invalid", "FIRING", "order-service", "dev", "pod-1");
    assertThat(deliver(valid.replace("\"dev\"", "\"unregistered-env\"")).getResponse().getStatus())
        .isEqualTo(400);
    assertThat(deliver("{broken-json").getResponse().getStatus()).isEqualTo(400);
    assertThat(count("alert_event")).isZero();
    assertThat(
            mvc.perform(
                    get("/api/v1/incidents?size=101")
                        .with(httpBasic("admin", "test-admin-password")))
                .andReturn()
                .getResponse()
                .getStatus())
        .isEqualTo(400);
  }

  @Test
  void missingClientHeaderCannotAuthorizeBrowserStateChanges() throws Exception {
    String id = createIncident("csrf-header", "order-service", "dev");
    int before = count("incident_timeline");
    MvcResult result =
        mvc.perform(
                post("/api/v1/incidents/" + id + "/transitions")
                    .with(httpBasic("admin", "test-admin-password"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        mapper.writeValueAsString(
                            Map.of(
                                "action",
                                "ACKNOWLEDGE",
                                "expectedVersion",
                                0,
                                "reason",
                                "missing CSRF client header"))))
            .andReturn();
    assertThat(result.getResponse().getStatus()).isEqualTo(403);
    assertThat(jdbc.queryForObject("SELECT status FROM incident WHERE id=?", String.class, id))
        .isEqualTo("OPEN");
    assertThat(count("incident_timeline")).isEqualTo(before);
  }

  @Test
  void sourceResolutionWatermarkPreventsLateFiringFromCreatingIncident() throws Exception {
    String resolved =
        payload("late-cycle", "RESOLVED", "order-service", "dev", "pod-1")
            .replace(
                "\"occurredAt\":\"" + CYCLE + "\"",
                "\"occurredAt\":\"" + CYCLE.plusSeconds(60) + "\"");
    assertThat(deliver(resolved).getResponse().getStatus()).isEqualTo(202);
    dispatcher.dispatch();
    assertThat(
            deliver(payload("late-cycle", "FIRING", "order-service", "dev", "pod-1"))
                .getResponse()
                .getStatus())
        .isEqualTo(202);
    dispatcher.dispatch();
    assertThat(count("alert_event")).isEqualTo(2);
    assertThat(count("incident")).isZero();
    assertThat(jdbc.queryForObject("SELECT latest_status FROM alert_signal", String.class))
        .isEqualTo("RESOLVED");
  }

  @Test
  void sameBusinessEventWithChangedContentIsAConflictNotSilentDuplicate() throws Exception {
    String body = payload("event-conflict", "FIRING", "order-service", "dev", "pod-1");
    assertThat(deliver(body).getResponse().getStatus()).isEqualTo(202);
    assertThat(
            deliver(body.replace("Connection pool exhausted", "Different condition"))
                .getResponse()
                .getStatus())
        .isEqualTo(409);
    assertThat(count("alert_event")).isEqualTo(1);
    assertThat(count("outbox_event")).isEqualTo(1);
  }

  @Test
  void invalidSignatureShortNonceAndOversizeBodyAreRejectedBeforePersistence() throws Exception {
    String body = payload("invalid-envelope", "FIRING", "order-service", "dev", "pod-1");
    MvcResult badSignature =
        mvc.perform(
                signed(body, Instant.now().toString(), UUID.randomUUID().toString())
                    .with(
                        request -> {
                          request.removeHeader("X-OnCall-Signature");
                          request.addHeader("X-OnCall-Signature", "sha256=not-hex");
                          return request;
                        }))
            .andReturn();
    assertThat(badSignature.getResponse().getStatus()).isIn(401, 403);
    MvcResult shortNonce = mvc.perform(signed(body, Instant.now().toString(), "short")).andReturn();
    assertThat(shortNonce.getResponse().getStatus()).isIn(400, 401, 403);
    MvcResult oversize = deliver("x".repeat(1024 * 1024 + 1));
    assertThat(oversize.getResponse().getStatus()).isEqualTo(413);
    assertThat(count("alert_event")).isZero();
    assertThat(count("outbox_event")).isZero();
  }

  @Test
  void investigationMitigationAndReturnFollowTheVersionedStateMachine() throws Exception {
    String id = createIncident("investigation-chain", "order-service", "dev");
    int before = count("incident_timeline");
    List<String> actions =
        List.of("ACKNOWLEDGE", "START_INVESTIGATION", "MARK_MITIGATED", "RETURN_TO_INVESTIGATION");
    List<String> states = List.of("ACKNOWLEDGED", "INVESTIGATING", "MITIGATED", "INVESTIGATING");
    for (int index = 0; index < actions.size(); index++) {
      MvcResult result = transition(id, actions.get(index), index);
      assertThat(result.getResponse().getStatus()).isEqualTo(200);
      JsonNode data = mapper.readTree(result.getResponse().getContentAsString()).path("data");
      assertThat(data.path("status").asText()).isEqualTo(states.get(index));
      assertThat(data.path("version").asInt()).isEqualTo(index + 1);
    }
    assertThat(count("incident_timeline")).isEqualTo(before + actions.size());
    assertThat(transition(id, "MARK_RESOLVED", 4).getResponse().getStatus()).isEqualTo(409);
    assertThat(count("incident_timeline")).isEqualTo(before + actions.size());
  }

  @Test
  void failedConsumerRollsBackBusinessWritesAndRetainsOutboxForRetry() throws Exception {
    assertThat(
            deliver(payload("rollback-consume", "FIRING", "order-service", "dev", "pod-1"))
                .getResponse()
                .getStatus())
        .isEqualTo(202);
    doAnswer(
            invocation -> {
              invocation.callRealMethod();
              throw new IllegalStateException("test failure after business writes");
            })
        .when(aggregator)
        .consume(anyString());
    dispatcher.dispatch();
    assertThat(count("incident")).isZero();
    assertThat(count("incident_alert_rel")).isZero();
    assertThat(count("incident_timeline")).isZero();
    assertThat(count("processed_event")).isZero();
    assertThat(jdbc.queryForObject("SELECT status FROM outbox_event", String.class))
        .isEqualTo("PENDING");
    assertThat(jdbc.queryForObject("SELECT attempts FROM outbox_event", Integer.class))
        .isEqualTo(1);
    doCallRealMethod().when(aggregator).consume(anyString());
    jdbc.update(
        "UPDATE outbox_event SET next_attempt_at=?",
        java.sql.Timestamp.from(Instant.now().minusSeconds(1)));
    dispatcher.dispatch();
    assertThat(count("incident")).isEqualTo(1);
    assertThat(count("processed_event")).isEqualTo(1);
    assertThat(jdbc.queryForObject("SELECT status FROM outbox_event", String.class))
        .isEqualTo("PUBLISHED");
  }

  @Test
  void poisonEventReachesDeadLetterAfterBoundedRetriesWithoutBusinessWrites() throws Exception {
    assertThat(
            deliver(payload("poison-consume", "FIRING", "order-service", "dev", "pod-1"))
                .getResponse()
                .getStatus())
        .isEqualTo(202);
    doThrow(new IllegalStateException("test poison event")).when(aggregator).consume(anyString());
    for (int attempt = 1; attempt <= 5; attempt++) {
      jdbc.update(
          "UPDATE outbox_event SET next_attempt_at=?",
          java.sql.Timestamp.from(Instant.now().minusSeconds(1)));
      dispatcher.dispatch();
      assertThat(jdbc.queryForObject("SELECT attempts FROM outbox_event", Integer.class))
          .isEqualTo(attempt);
    }
    assertThat(jdbc.queryForObject("SELECT status FROM outbox_event", String.class))
        .isEqualTo("DLQ");
    assertThat(count("incident")).isZero();
    assertThat(count("processed_event")).isZero();
    dispatcher.dispatch();
    assertThat(jdbc.queryForObject("SELECT attempts FROM outbox_event", Integer.class))
        .isEqualTo(5);
  }

  @Test
  void crossScopeResolutionCannotReuseExistingSourceEventCycle() throws Exception {
    createIncident("cross-scope", "order-service", "dev");
    var rejected =
        deliver(
            payload("cross-scope", "RESOLVED", "payment-service", "prod", "private-prod-instance"));
    assertThat(rejected.getResponse().getStatus()).isEqualTo(409);
    assertThat(count("alert_event")).isEqualTo(1);
    assertThat(count("outbox_event")).isEqualTo(1);
    assertThat(jdbc.queryForObject("SELECT latest_status FROM alert_signal", String.class))
        .isEqualTo("FIRING");
  }

  @Test
  void authenticatedRoutingErrorsKeepTheirHttpSemantics() throws Exception {
    String id = createIncident("routing", "order-service", "dev");
    assertThat(
            mvc.perform(
                    post("/api/v1/incidents/" + id + "/transitions")
                        .with(httpBasic("admin", "test-admin-password"))
                        .header("X-OnCall-Client", "web")
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("unsupported"))
                .andReturn()
                .getResponse()
                .getStatus())
        .isEqualTo(415);
    assertThat(
            mvc.perform(
                    get("/api/v1/missing-resource").with(httpBasic("admin", "test-admin-password")))
                .andReturn()
                .getResponse()
                .getStatus())
        .isEqualTo(404);
    assertThat(
            mvc.perform(
                    get("/api/v1/incidents/" + id + "/transitions")
                        .with(httpBasic("admin", "test-admin-password")))
                .andReturn()
                .getResponse()
                .getStatus())
        .isEqualTo(405);
    assertThat(jdbc.queryForObject("SELECT version FROM incident WHERE id=?", Integer.class, id))
        .isZero();
  }

  @Test
  void outboxResponseHasDatabaseIndependentFieldsAndRequiresAdmin() throws Exception {
    deliver(payload("outbox-view", "FIRING", "order-service", "dev", "pod-1"));
    dispatcher.dispatch();
    var result =
        mvc.perform(get("/api/v1/admin/outbox").with(httpBasic("admin", "test-admin-password")))
            .andReturn();
    assertThat(result.getResponse().getStatus()).isEqualTo(200);
    var first = mapper.readTree(result.getResponse().getContentAsString()).path("data").get(0);
    assertThat(first.path("status").asText()).isEqualTo("PUBLISHED");
    assertThat(first.path("eventId").asText()).isNotBlank();
    assertThat(
            mvc.perform(
                    get("/api/v1/admin/outbox")
                        .with(httpBasic("operator", "test-operator-password")))
                .andReturn()
                .getResponse()
                .getStatus())
        .isEqualTo(403);
  }

  private int count(String table) {
    return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
  }

  private String createIncident(String eventId, String service, String environment)
      throws Exception {
    assertThat(
            deliver(payload(eventId, "FIRING", service, environment, "pod-1"))
                .getResponse()
                .getStatus())
        .isEqualTo(202);
    dispatcher.dispatch();
    return jdbc.queryForObject(
        "SELECT id FROM incident WHERE service=? AND environment=?",
        String.class,
        service,
        environment);
  }

  private MvcResult transition(String id, String action, int version) throws Exception {
    return transition(id, action, version, "admin");
  }

  private MvcResult transition(String id, String action, int version, String username)
      throws Exception {
    return mvc.perform(
            post("/api/v1/incidents/" + id + "/transitions")
                .with(httpBasic(username, "test-" + username + "-password"))
                .header("X-OnCall-Client", "web")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    mapper.writeValueAsString(
                        Map.of(
                            "action",
                            action,
                            "expectedVersion",
                            version,
                            "reason",
                            "oncall confirmed mitigation and remaining risk"))))
        .andReturn();
  }

  private MvcResult deliver(String body) throws Exception {
    return mvc.perform(signed(body, Instant.now().toString(), UUID.randomUUID().toString()))
        .andReturn();
  }

  private MockHttpServletRequestBuilder signed(String body, String timestamp, String nonce)
      throws Exception {
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
    String signature =
        "sha256="
            + HexFormat.of()
                .formatHex(
                    mac.doFinal(
                        (timestamp + "\n" + nonce + "\n" + body).getBytes(StandardCharsets.UTF_8)));
    return post(WEBHOOK)
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .header("X-OnCall-Timestamp", timestamp)
        .header("X-OnCall-Nonce", nonce)
        .header("X-OnCall-Signature", signature);
  }

  private String payload(
      String id, String status, String service, String environment, String instance) {
    return """
            {"sourceEventId":"%s","status":"%s","severity":"P1",\
            "title":"Connection pool exhausted","alertName":"MYSQL_POOL_EXHAUSTED",\
            "service":"%s","environment":"%s","cluster":"local-cluster",\
            "namespace":"default-ns","instance":"%s","startsAt":"%s","occurredAt":"%s"}
            """
        .formatted(id, status, service, environment, instance, CYCLE, CYCLE)
        .strip();
  }
}
