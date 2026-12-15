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
package io.oncall.alert.tickets;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.oncall.alert.platform.OnCallProperties;
import io.oncall.alert.knowledge.KnowledgeWorker;
import io.oncall.alert.messaging.MessagingProperties;
import io.oncall.alert.messaging.OutboxMetrics;
import io.oncall.alert.messaging.TicketEvent;
import java.io.IOException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.userdetails.*;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:ticketflow;MODE=MySQL;DB_CLOSE_DELAY=-1",
      "spring.datasource.username=sa",
      "spring.datasource.password=",
      "oncall.webhook-secret=test-secret-with-at-least-32-characters",
      "oncall.admin-password=test-admin-password",
      "oncall.operator-password=test-operator-password",
      "oncall.worker-enabled=false",
      "oncall.messaging.mode=local",
      "oncall.notification.enabled=false",
      "oncall.knowledge.worker-enabled=false",
      "oncall.vector.enabled=false",
      "oncall.diagnosis.worker-enabled=false",
      "oncall.tools.enabled=false",
      "oncall.requests-per-minute=20000",
      "oncall.scope-services=order-service",
      "oncall.scope-environments=dev"
    })
@AutoConfigureMockMvc
@AutoConfigureObservability
class TicketFlowTest {
  @Autowired MockMvc mvc;
  @Autowired JdbcTemplate jdbc;
  @Autowired ObjectMapper mapper;
  @Autowired UserDetailsService userService;
  @Autowired KnowledgeWorker knowledgeWorker;
  @Autowired TicketOutbox ticketOutbox;
  @Autowired OutboxMetrics outboxMetrics;
  @Autowired MeterRegistry meterRegistry;
  @Autowired OnCallProperties properties;
  @Autowired MessagingProperties messaging;
  String incident;
  UserDetails admin, operator;
  final String prefix = "/api/v1";

  record Reply(int status, JsonNode root) {
    JsonNode data() {
      return root.path("data");
    }

    String code() {
      return root.path("code").asText();
    }
  }

  @BeforeEach
  void setup() {
    var manager = userService;
    if (admin == null) {
      admin = manager.loadUserByUsername("admin");
      operator = manager.loadUserByUsername("operator");
    }
    jdbc.update("UPDATE managed_user SET enabled=TRUE WHERE username IN ('admin','operator')");
    jdbc.execute(
        "ALTER TABLE incident_ticket_rel DROP CONSTRAINT IF EXISTS injected_ticket_failure");
    for (String table :
        List.of(
            "ticket_outbox",
            "work_order_history",
            "active_work_order",
            "incident_ticket_rel",
            "approval_execution",
            "ticket_request",
            "work_order",
            "approval_request")) jdbc.update("DELETE FROM " + table);
    incident = UUID.randomUUID().toString();
    var now = Timestamp.from(Instant.now());
    jdbc.update(
        "INSERT INTO incident(id,group_key,title,severity,status,service,environment,cluster_name,namespace_name,alert_count,version,first_occurred_at,last_observed_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)",
        incident,
        UUID.randomUUID().toString(),
        "Order pool timeout",
        "SEV2",
        "OPEN",
        "order-service",
        "dev",
        "isolated",
        "tickets",
        0,
        0,
        now,
        now);
  }

  @AfterEach
  void restoreUsers() {
    jdbc.update("UPDATE managed_user SET enabled=TRUE WHERE username IN ('admin','operator')");
  }

  Reply call(String path, String method, Object body, String user, String key) throws Exception {
    var b = "POST".equals(method) ? post(prefix + path) : get(prefix + path);
    if (user != null)
      b.with(
          httpBasic(user, "admin".equals(user) ? "test-admin-password" : "test-operator-password"));
    b.header("X-OnCall-Client", "web");
    if (key != null) b.header("Idempotency-Key", key);
    if (body != null) b.contentType("application/json").content(mapper.writeValueAsBytes(body));
    var r = mvc.perform(b).andReturn().getResponse();
    return new Reply(r.getStatus(), mapper.readTree(r.getContentAsString()));
  }

  JsonNode ok(String path, String method, Object body, String user, String key, int status)
      throws Exception {
    var r = call(path, method, body, user, key);
    assertThat(r.status()).as(r.root().toString()).isEqualTo(status);
    return r.data();
  }

  @Test
  void prometheusRequiresAdminAndExportsBothOutboxes() throws Exception {
    var request = "/actuator/prometheus";
    assertThat(mvc.perform(get(request)).andReturn().getResponse().getStatus()).isEqualTo(401);
    assertThat(
            mvc.perform(get(request).with(httpBasic("operator", "test-operator-password")))
                .andReturn()
                .getResponse()
                .getStatus())
        .isEqualTo(403);
    var result =
        mvc.perform(get(request).with(httpBasic("admin", "test-admin-password")))
            .andReturn()
            .getResponse();
    assertThat(result.getStatus()).isEqualTo(200);
    assertThat(result.getContentAsString())
        .contains(
            "oncall_outbox_backlog{outbox=\"alert\"}",
            "oncall_outbox_oldest_pending_age_seconds{outbox=\"ticket\"}",
            "oncall_outbox_publish_attempts_total{outbox=\"ticket\",outcome=\"failure\"}");
  }

  @Test
  void committedEventsArePublishedOncePerDispatchAndRetainTheirIds() throws Exception {
    var order = execute(approved());
    action(order, "ASSIGN", Map.of("assigneeId", "operator"));
    var queued = ticketOutbox.recent();
    assertThat(queued).extracting(TicketOutbox.Entry::status).containsOnly("NEW");

    List<TicketEvent> published = new ArrayList<>();
    var dispatcher =
        new TicketOutboxDispatcher(
            ticketOutbox, published::add, messaging, properties, outboxMetrics);
    dispatcher.dispatch();
    dispatcher.dispatch();

    assertThat(published)
        .extracting(TicketEvent::eventId)
        .containsExactlyInAnyOrderElementsOf(
            queued.stream().map(TicketOutbox.Entry::eventId).toList());
    assertThat(published)
        .extracting(TicketEvent::eventType)
        .containsExactlyInAnyOrder("TICKET_CREATED", "TICKET_UPDATED");
    assertThat(published)
        .allSatisfy(
            event -> {
              assertThat(event.incidentId()).isEqualTo(incident);
              assertThat(event.workOrderId()).isEqualTo(workId(order));
              assertThat(event.schemaVersion()).isEqualTo(1);
            });
    assertThat(ticketOutbox.recent())
        .allSatisfy(
            entry -> {
              assertThat(entry.status()).isEqualTo("PUBLISHED");
              assertThat(entry.publishedAt()).isNotNull();
              assertThat(entry.sendAttempts()).isEqualTo(1);
            });
  }

  @Test
  void failureRetriesThenAdminReplayPreservesTheEventAndAudit() throws Exception {
    execute(approved());
    String id = ticketOutbox.recent().getFirst().eventId();
    var failing =
        new TicketOutboxDispatcher(
            ticketOutbox,
            event -> {
              throw new IOException("private provider details");
            },
            messaging,
            properties,
            outboxMetrics);
    var failures =
        meterRegistry
            .get("oncall.outbox.publish.attempts")
            .tags("outbox", "ticket", "outcome", "failure")
            .counter();
    double before = failures.count();
    failing.dispatch();
    var pending = ticketOutbox.recent().getFirst();
    assertThat(pending.status()).isEqualTo("PENDING");
    assertThat(pending.nextAttemptAt()).isNotNull();
    assertThat(pending.lastError()).isEqualTo("IOException");
    failing.dispatch();
    assertThat(ticketOutbox.recent().getFirst().sendAttempts()).isEqualTo(1);

    for (int attempt = 1; attempt < messaging.maxAttempts(); attempt++) {
      jdbc.update(
          "UPDATE ticket_outbox SET next_attempt_at=? WHERE id=?",
          Timestamp.from(Instant.EPOCH),
          id);
      failing.dispatch();
    }
    assertThat(failures.count() - before).isEqualTo(messaging.maxAttempts());
    var dead = ticketOutbox.recent().getFirst();
    assertThat(dead.status()).isEqualTo("DLQ");
    assertThat(dead.attempts()).isEqualTo(messaging.maxAttempts());
    String path = "/admin/ticket-outbox/" + id + "/replay";
    var body = Map.of("reason", "Broker restored");
    assertThat(call("/admin/ticket-outbox", "GET", null, "operator", null).status()).isEqualTo(403);
    assertThat(call(path, "POST", body, "operator", null).status()).isEqualTo(403);
    assertThat(
            ok("/admin/ticket-outbox", "GET", null, "admin", null, 200)
                .get(0)
                .path("eventId")
                .asText())
        .isEqualTo(id);
    ok(path, "POST", body, "admin", null, 200);
    assertThat(call(path, "POST", body, "admin", null).status()).isEqualTo(409);
    assertThat(
            jdbc.queryForObject(
                "SELECT reason FROM reliability_audit WHERE action='TICKET_OUTBOX_REPLAY' AND target_id=?",
                String.class,
                id))
        .isEqualTo("Broker restored");

    List<TicketEvent> published = new ArrayList<>();
    new TicketOutboxDispatcher(ticketOutbox, published::add, messaging, properties, outboxMetrics)
        .dispatch();
    assertThat(published).extracting(TicketEvent::eventId).containsExactly(id);
    var replayed = ticketOutbox.recent().getFirst();
    assertThat(replayed.status()).isEqualTo("PUBLISHED");
    assertThat(replayed.attempts()).isZero();
    assertThat(replayed.sendAttempts()).isEqualTo(dead.sendAttempts() + 1);
  }

  @Test
  void concurrentClaimsAndStaleResultsAreFenced() throws Exception {
    execute(approved());
    String id = ticketOutbox.recent().getFirst().eventId();
    TicketOutbox.Claim original;
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var gate = new CountDownLatch(1);
      Callable<TicketOutbox.Claim> contender =
          () -> {
            gate.await();
            return ticketOutbox.claim(id, 30);
          };
      var first = pool.submit(contender);
      var second = pool.submit(contender);
      gate.countDown();
      var winners =
          java.util.stream.Stream.of(first.get(), second.get()).filter(Objects::nonNull).toList();
      assertThat(winners).hasSize(1);
      original = winners.getFirst();
    }
    jdbc.update(
        "UPDATE ticket_outbox SET lease_until=? WHERE id=?", Timestamp.from(Instant.EPOCH), id);
    var reclaimed = ticketOutbox.claim(id, 30);
    assertThat(reclaimed).isNotNull();
    assertThat(reclaimed.token()).isNotEqualTo(original.token());
    assertThat(reclaimed.event()).isEqualTo(original.event());
    ticketOutbox.published(original);
    ticketOutbox.failed(original, new IOException(), 1);
    assertThat(ticketOutbox.recent().getFirst().status()).isEqualTo("PUBLISHING");
    ticketOutbox.published(reclaimed);
    assertThat(ticketOutbox.recent().getFirst().status()).isEqualTo("PUBLISHED");
    assertThat(ticketOutbox.recent().getFirst().sendAttempts()).isEqualTo(2);
  }

  String key() {
    return UUID.randomUUID().toString();
  }

  Map<String, Object> proposal() {
    return Map.of(
        "incidentId",
        incident,
        "expectedIncidentVersion",
        0,
        "title",
        "Investigate database pool",
        "solutionProposal",
        "Manually inspect pool utilization and traces; no automated commands.",
        "assigneeId",
        "operator",
        "purpose",
        "PRIMARY",
        "riskLevel",
        "LOW");
  }

  JsonNode request() throws Exception {
    return ok("/approvals", "POST", proposal(), "operator", key(), 200);
  }

  String approvalId(JsonNode a) {
    return a.path("approvalId").asText();
  }

  String workId(JsonNode w) {
    return w.path("workOrderId").asText();
  }

  JsonNode approve(JsonNode a) throws Exception {
    return ok(
        "/approvals/" + approvalId(a) + "/decisions",
        "POST",
        Map.of(
            "action",
            "APPROVE",
            "expectedVersion",
            a.path("version").asLong(),
            "reason",
            "Reviewed service scope and manual plan."),
        "admin",
        key(),
        200);
  }

  JsonNode approved() throws Exception {
    return approve(request());
  }

  JsonNode execute(JsonNode a) throws Exception {
    return ok(
        "/work-orders",
        "POST",
        Map.of("approvalId", approvalId(a), "approvedVersion", a.path("version").asLong()),
        "operator",
        key(),
        200);
  }

  JsonNode action(JsonNode order, String action, Map<String, Object> extra) throws Exception {
    var body = new LinkedHashMap<String, Object>(extra);
    body.put("action", action);
    body.put("expectedVersion", order.path("version").asLong());
    body.putIfAbsent("reason", "Authorized manual workflow action.");
    return ok("/work-orders/" + workId(order) + "/actions", "POST", body, "admin", key(), 200);
  }

  int rows(String table) {
    return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
  }

  void denied(Reply r, int status, String code) {
    assertThat(r.status()).as(r.root().toString()).isEqualTo(status);
    assertThat(r.code()).isEqualTo(code);
  }

  @Test
  void requestDoesNotCreateWorkOrderAndApprovalIsSeparateFromExecution() throws Exception {
    var a = request();
    assertThat(a.path("status").asText()).isEqualTo("PENDING");
    assertThat(rows("work_order")).isZero();
    var decided = approve(a);
    assertThat(decided.path("status").asText()).isEqualTo("APPROVED");
    assertThat(rows("work_order")).isZero();
    var w = execute(decided);
    assertThat(w.path("status").asText()).isEqualTo("CREATED");
    assertThat(rows("work_order")).isEqualTo(1);
    assertThat(rows("incident_ticket_rel")).isEqualTo(1);
    assertThat(rows("ticket_outbox")).isEqualTo(1);
    assertThat(
            jdbc.queryForObject("SELECT status FROM incident WHERE id=?", String.class, incident))
        .isEqualTo("ACKNOWLEDGED");
  }

  @Test
  void incidentNotesAreAppendOnlyIdempotentAndCorrectionsRetainOriginal() throws Exception {
    String path = "/incidents/" + incident + "/notes", requestKey = key();
    var original =
        ok(path, "POST", Map.of("body", "Original finding"), "operator", requestKey, 200);
    var replay = ok(path, "POST", Map.of("body", "Original finding"), "operator", requestKey, 200);
    assertThat(replay.path("noteId")).isEqualTo(original.path("noteId"));
    denied(
        call(path, "POST", Map.of("body", "Overwrite attempt"), "operator", requestKey),
        409,
        "IDEMPOTENCY_CONFLICT");
    assertThat(call(path, "POST", Map.of("body", "Missing key"), "operator", null).status())
        .isEqualTo(400);
    assertThat(
            call(
                    path,
                    "POST",
                    Map.of(
                        "body",
                        "Correction without reason",
                        "correctionOf",
                        original.path("noteId").asText()),
                    "operator",
                    key())
                .status())
        .isEqualTo(400);
    assertThat(
            call(
                    path,
                    "POST",
                    Map.of(
                        "body",
                        "Unknown original",
                        "correctionOf",
                        UUID.randomUUID().toString(),
                        "reason",
                        "Typo"),
                    "operator",
                    key())
                .status())
        .isEqualTo(404);
    var correction =
        ok(
            path,
            "POST",
            Map.of(
                "body",
                "Corrected finding",
                "correctionOf",
                original.path("noteId").asText(),
                "reason",
                "Checked deployment logs"),
            "operator",
            key(),
            200);
    assertThat(correction.path("actorId").asText()).isEqualTo("operator");
    var page = ok(path, "GET", null, "operator", null, 200);
    assertThat(page.path("total").asInt()).isEqualTo(2);
    assertThat(
            jdbc.queryForObject(
                "SELECT body FROM incident_note WHERE id=?",
                String.class,
                original.path("noteId").asText()))
        .isEqualTo("Original finding");
    jdbc.update("UPDATE incident SET service='private-service' WHERE id=?", incident);
    assertThat(call(path, "GET", null, "operator", null).status()).isEqualTo(403);
    assertThat(call(path, "POST", Map.of("body", "Unauthorized"), "operator", key()).status())
        .isEqualTo(403);
  }

  @Test
  void resubmittedDispositionRetainsFullPreviousContentAndReplayDoesNotAppend() throws Exception {
    var order = execute(approved());
    order = action(order, "ASSIGN", Map.of("assigneeId", "operator"));
    order = action(order, "START", Map.of());
    order =
        action(
            order,
            "SUBMIT_FOR_VERIFICATION",
            Map.of(
                "actualActions",
                "First procedure",
                "actionResult",
                "First result",
                "evidence",
                "First logs",
                "performedAt",
                Instant.now().toString()));
    order = action(order, "RETURN_TO_PROGRESS", Map.of());
    String actionKey = key(), path = "/work-orders/" + workId(order);
    var body =
        Map.of(
            "action",
            "SUBMIT_FOR_VERIFICATION",
            "expectedVersion",
            order.path("version").asLong(),
            "reason",
            "Second verification",
            "actualActions",
            "Second procedure",
            "actionResult",
            "Second result",
            "evidence",
            "Second logs",
            "performedAt",
            Instant.now().toString());
    ok(path + "/actions", "POST", body, "admin", actionKey, 200);
    ok(path + "/actions", "POST", body, "admin", actionKey, 200);
    var history = ok(path + "/dispositions", "GET", null, "operator", null, 200);
    assertThat(history.path("total").asInt()).isEqualTo(2);
    assertThat(history.path("items").get(1).path("actualActions").asText())
        .isEqualTo("First procedure");
    assertThat(history.path("items").get(1).path("actionResult").asText())
        .isEqualTo("First result");
    assertThat(history.path("items").get(1).path("evidence").asText()).isEqualTo("First logs");
    assertThat(history.path("items").get(1).path("actorId").asText()).isEqualTo("admin");
    assertThat(history.path("items").get(0).path("actualActions").asText())
        .isEqualTo("Second procedure");
    assertThat(call(path + "/dispositions?size=0", "GET", null, "operator", null).status())
        .isEqualTo(400);
    jdbc.update("UPDATE incident SET service='private-service' WHERE id=?", incident);
    assertThat(call(path + "/dispositions", "GET", null, "operator", null).status()).isEqualTo(403);
  }

  @Test
  void adminCannotApproveOwnRequest() throws Exception {
    var a = ok("/approvals", "POST", proposal(), "admin", key(), 200);
    denied(
        call(
            "/approvals/" + approvalId(a) + "/decisions",
            "POST",
            Map.of("action", "APPROVE", "expectedVersion", 0, "reason", "Self approval attempt"),
            "admin",
            key()),
        403,
        "SELF_APPROVAL_FORBIDDEN");
    assertThat(rows("work_order")).isZero();
  }

  @Test
  void operatorCannotApproveAndCapabilitiesAreExplicit() throws Exception {
    var caps = ok("/ticket-capabilities", "GET", null, "operator", null, 200);
    assertThat(caps.path("canRequest").asBoolean()).isTrue();
    assertThat(caps.path("canApprove").asBoolean()).isFalse();
    var a = request();
    assertThat(
            call(
                    "/approvals/" + approvalId(a) + "/decisions",
                    "POST",
                    Map.of("action", "APPROVE", "expectedVersion", 0, "reason", "Attempt"),
                    "operator",
                    key())
                .status())
        .isEqualTo(403);
    assertThat(rows("work_order")).isZero();
  }

  @Test
  void evenAdminCannotCrossConfiguredServiceScope() throws Exception {
    jdbc.update("UPDATE incident SET service='private-service' WHERE id=?", incident);
    denied(call("/approvals", "POST", proposal(), "admin", key()), 403, "TICKET_SCOPE_DENIED");
    assertThat(rows("approval_request")).isZero();
  }

  @Test
  void sameRequestKeyReturnsSameApprovalAndDifferentPayloadConflicts() throws Exception {
    String key = key();
    var a = ok("/approvals", "POST", proposal(), "operator", key, 200);
    var same = ok("/approvals", "POST", proposal(), "operator", key, 200);
    assertThat(approvalId(same)).isEqualTo(approvalId(a));
    var changed = new LinkedHashMap<>(proposal());
    changed.put("title", "Different proposal");
    denied(call("/approvals", "POST", changed, "operator", key), 409, "IDEMPOTENCY_CONFLICT");
    assertThat(rows("approval_request")).isEqualTo(1);
  }

  @Test
  void missingIdempotencyKeyCannotCreateApproval() throws Exception {
    assertThat(call("/approvals", "POST", proposal(), "operator", null).status()).isEqualTo(400);
    assertThat(rows("approval_request")).isZero();
  }

  @Test
  void repeatedApproveReturnsOneLogicalDecision() throws Exception {
    var a = request();
    String key = key();
    var body = Map.of("action", "APPROVE", "expectedVersion", 0, "reason", "Approve once");
    var first = ok("/approvals/" + approvalId(a) + "/decisions", "POST", body, "admin", key, 200);
    var second = ok("/approvals/" + approvalId(a) + "/decisions", "POST", body, "admin", key, 200);
    assertThat(second.path("version")).isEqualTo(first.path("version"));
    assertThat(rows("work_order")).isZero();
  }

  @Test
  void rejectedApprovalNeverExecutes() throws Exception {
    var a = request();
    var rejected =
        ok(
            "/approvals/" + approvalId(a) + "/decisions",
            "POST",
            Map.of("action", "REJECT", "expectedVersion", 0, "reason", "Evidence insufficient"),
            "admin",
            key(),
            200);
    denied(
        call(
            "/work-orders",
            "POST",
            Map.of(
                "approvalId", approvalId(a), "approvedVersion", rejected.path("version").asLong()),
            "operator",
            key()),
        409,
        "APPROVAL_NOT_EXECUTABLE");
    assertThat(rows("work_order")).isZero();
  }

  @Test
  void cancelledApprovalNeverExecutes() throws Exception {
    var a = request();
    var cancelled =
        ok(
            "/approvals/" + approvalId(a) + "/decisions",
            "POST",
            Map.of("action", "CANCEL", "expectedVersion", 0, "reason", "Withdraw proposal"),
            "operator",
            key(),
            200);
    denied(
        call(
            "/work-orders",
            "POST",
            Map.of(
                "approvalId", approvalId(a), "approvedVersion", cancelled.path("version").asLong()),
            "operator",
            key()),
        409,
        "APPROVAL_NOT_EXECUTABLE");
    assertThat(rows("work_order")).isZero();
  }

  @Test
  void expiredPendingApprovalCannotBeApproved() throws Exception {
    var a = request();
    jdbc.update(
        "UPDATE approval_request SET expires_at=? WHERE id=?",
        Timestamp.from(Instant.now().minusSeconds(1)),
        approvalId(a));
    denied(
        call(
            "/approvals/" + approvalId(a) + "/decisions",
            "POST",
            Map.of("action", "APPROVE", "expectedVersion", 0, "reason", "Late"),
            "admin",
            key()),
        409,
        "APPROVAL_EXPIRED");
    assertThat(rows("work_order")).isZero();
  }

  @Test
  void alreadyApprovedButExpiredCannotCreateTicket() throws Exception {
    var a = approved();
    jdbc.update(
        "UPDATE approval_request SET expires_at=? WHERE id=?",
        Timestamp.from(Instant.now().minusSeconds(1)),
        approvalId(a));
    denied(
        call(
            "/work-orders",
            "POST",
            Map.of("approvalId", approvalId(a), "approvedVersion", a.path("version").asLong()),
            "operator",
            key()),
        409,
        "APPROVAL_EXPIRED");
    assertThat(rows("work_order")).isZero();
  }

  @Test
  void incidentChangeInvalidatesApprovedPayload() throws Exception {
    var a = approved();
    jdbc.update("UPDATE incident SET version=version+1 WHERE id=?", incident);
    denied(
        call(
            "/work-orders",
            "POST",
            Map.of("approvalId", approvalId(a), "approvedVersion", a.path("version").asLong()),
            "operator",
            key()),
        409,
        "INCIDENT_VERSION_CONFLICT");
    assertThat(rows("work_order")).isZero();
  }

  @Test
  void approvalVersionCannotBeInventedByClient() throws Exception {
    var a = approved();
    assertThat(
            call(
                    "/work-orders",
                    "POST",
                    Map.of("approvalId", approvalId(a), "approvedVersion", 99),
                    "operator",
                    key())
                .status())
        .isEqualTo(409);
    assertThat(rows("work_order")).isZero();
  }

  @Test
  void repeatedExecutionAfterResponseLossReturnsSameTicket() throws Exception {
    var a = approved();
    String key = key();
    var body = Map.of("approvalId", approvalId(a), "approvedVersion", a.path("version").asLong());
    var first = ok("/work-orders", "POST", body, "operator", key, 200);
    var repeated = ok("/work-orders", "POST", body, "operator", key, 200);
    var otherKey = ok("/work-orders", "POST", body, "operator", key(), 200);
    assertThat(workId(first)).isEqualTo(workId(repeated)).isEqualTo(workId(otherKey));
    assertThat(rows("work_order")).isEqualTo(1);
    assertThat(rows("ticket_outbox")).isEqualTo(1);
  }

  @Test
  void twoApprovedPrimaryRequestsConvergeToSameActiveTicket() throws Exception {
    var a = approved();
    var b = approved();
    var gate = new CountDownLatch(1);
    var pool = Executors.newFixedThreadPool(2);
    try {
      Future<JsonNode> one =
          pool.submit(
              () -> {
                gate.await();
                return execute(a);
              });
      Future<JsonNode> two =
          pool.submit(
              () -> {
                gate.await();
                return execute(b);
              });
      gate.countDown();
      assertThat(workId(one.get(15, TimeUnit.SECONDS)))
          .isEqualTo(workId(two.get(15, TimeUnit.SECONDS)));
      assertThat(rows("work_order")).isEqualTo(1);
      assertThat(rows("active_work_order")).isEqualTo(1);
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void requesterDisabledAfterApprovalCannotBeExecutedByAdmin() throws Exception {
    var a = approved();
    jdbc.update("UPDATE managed_user SET enabled=FALSE WHERE username='operator'");
    assertThat(
            call(
                    "/work-orders",
                    "POST",
                    Map.of(
                        "approvalId", approvalId(a), "approvedVersion", a.path("version").asLong()),
                    "admin",
                    key())
                .status())
        .isEqualTo(403);
    assertThat(rows("work_order")).isZero();
  }

  @Test
  void relationFailureRollsBackTicketIncidentHistoryAndOutboxButKeepsFailureAudit()
      throws Exception {
    var a = approved();
    jdbc.execute(
        "ALTER TABLE incident_ticket_rel ADD CONSTRAINT injected_ticket_failure CHECK (1=0)");
    try {
      var failed =
          call(
              "/work-orders",
              "POST",
              Map.of("approvalId", approvalId(a), "approvedVersion", a.path("version").asLong()),
              "operator",
              key());
      assertThat(failed.status()).isIn(409, 503);
      assertThat(rows("work_order")).isZero();
      assertThat(rows("active_work_order")).isZero();
      assertThat(rows("incident_ticket_rel")).isZero();
      assertThat(rows("work_order_history")).isZero();
      assertThat(rows("ticket_outbox")).isZero();
      assertThat(
              jdbc.queryForObject("SELECT status FROM incident WHERE id=?", String.class, incident))
          .isEqualTo("OPEN");
      assertThat(
              jdbc.queryForObject(
                  "SELECT COUNT(*) FROM approval_execution WHERE status='FAILED'", Integer.class))
          .isPositive();
      assertThat(
              jdbc.queryForObject(
                  "SELECT COUNT(*) FROM incident_timeline WHERE incident_id=? AND event_type='TICKET_CREATED'",
                  Integer.class,
                  incident))
          .isZero();
    } finally {
      jdbc.execute("ALTER TABLE incident_ticket_rel DROP CONSTRAINT injected_ticket_failure");
    }
    assertThat(workId(execute(a))).isNotBlank();
  }

  @Test
  void orderActionsRespectVersionAndKeepAppendOnlyHistory() throws Exception {
    var created = execute(approved());
    var assigned = action(created, "ASSIGN", Map.of("assigneeId", "operator"));
    assertThat(assigned.path("status").asText()).isEqualTo("ASSIGNED");
    denied(
        call(
            "/work-orders/" + workId(created) + "/actions",
            "POST",
            Map.of(
                "action",
                "START",
                "expectedVersion",
                created.path("version").asLong(),
                "reason",
                "Stale version"),
            "admin",
            key()),
        409,
        "WORK_ORDER_VERSION_CONFLICT");
    var started = action(assigned, "START", Map.of());
    assertThat(started.path("status").asText()).isEqualTo("IN_PROGRESS");
    assertThat(
            ok("/work-orders/" + workId(created) + "/history", "GET", null, "operator", null, 200)
                .size())
        .isGreaterThanOrEqualTo(3);
  }

  @Test
  void cannotSubmitForVerificationWithoutActualActions() throws Exception {
    var assigned = action(execute(approved()), "ASSIGN", Map.of("assigneeId", "operator"));
    var started = action(assigned, "START", Map.of());
    assertThat(
            call(
                    "/work-orders/" + workId(started) + "/actions",
                    "POST",
                    Map.of(
                        "action",
                        "SUBMIT_FOR_VERIFICATION",
                        "expectedVersion",
                        started.path("version").asLong(),
                        "reason",
                        "AI says repaired"),
                    "admin",
                    key())
                .status())
        .isIn(400, 409);
    assertThat(
            ok("/work-orders/" + workId(started), "GET", null, "operator", null, 200)
                .path("status")
                .asText())
        .isEqualTo("IN_PROGRESS");
  }

  @Test
  void waitingForVerificationDoesNotPermitResolvedOrClosed() throws Exception {
    var assigned = action(execute(approved()), "ASSIGN", Map.of("assigneeId", "operator"));
    var started = action(assigned, "START", Map.of());
    var waiting =
        action(
            started,
            "SUBMIT_FOR_VERIFICATION",
            Map.of(
                "actualActions",
                "Manually reviewed pool utilization and adjusted isolated test settings.",
                "actionResult",
                "Awaiting observation window.",
                "evidence",
                "Manual record fixture",
                "performedAt",
                Instant.now().toString()));
    assertThat(waiting.path("status").asText()).isEqualTo("WAITING_VERIFY");
    for (String action : List.of("RESOLVE", "CLOSE")) {
      denied(
          call(
              "/work-orders/" + workId(waiting) + "/actions",
              "POST",
              Map.of(
                  "action",
                  action,
                  "expectedVersion",
                  waiting.path("version").asLong(),
                  "reason",
                  "Attempt without recovery evidence"),
              "admin",
              key()),
          409,
          "VERIFICATION_REQUIRED");
    }
  }

  @Test
  void createdCannotJumpToStarted() throws Exception {
    var created = execute(approved());
    denied(
        call(
            "/work-orders/" + workId(created) + "/actions",
            "POST",
            Map.of(
                "action",
                "START",
                "expectedVersion",
                created.path("version").asLong(),
                "reason",
                "Invalid shortcut"),
            "admin",
            key()),
        409,
        "TRANSITION_NOT_ALLOWED");
  }

  @Test
  void unauthorizedAndCrossScopeReadersCannotSeeApprovalOrTicket() throws Exception {
    var a = approved();
    var w = execute(a);
    assertThat(call("/approvals/" + approvalId(a), "GET", null, null, null).status())
        .isEqualTo(401);
    jdbc.update("UPDATE incident SET environment='prod' WHERE id=?", incident);
    denied(
        call("/approvals/" + approvalId(a), "GET", null, "admin", null),
        403,
        "TICKET_SCOPE_DENIED");
    denied(
        call("/work-orders/" + workId(w), "GET", null, "admin", null), 403, "TICKET_SCOPE_DENIED");
  }

  @Test
  void manualEditedPayloadIsBoundWithoutOverwritingOriginalSuggestion() throws Exception {
    var a = request();
    var decided =
        ok(
            "/approvals/" + approvalId(a) + "/decisions",
            "POST",
            Map.of(
                "action",
                "APPROVE",
                "expectedVersion",
                0,
                "reason",
                "Changed after review",
                "editedPayload",
                Map.of(
                    "title",
                    "Reviewed title",
                    "solutionProposal",
                    "Manually inspect connection waiters first.",
                    "assigneeId",
                    "admin")),
            "admin",
            key(),
            200);
    assertThat(decided.path("originalPayload").path("title").asText())
        .isEqualTo("Investigate database pool");
    assertThat(decided.path("approvedPayload").path("title").asText()).isEqualTo("Reviewed title");
    assertThat(decided.path("payloadHash").asText())
        .isNotEqualTo(decided.path("approvedPayloadHash").asText());
    var w = execute(decided);
    assertThat(w.path("title").asText()).isEqualTo("Reviewed title");
    assertThat(w.path("assigneeId").asText()).isEqualTo("admin");
  }

  @Test
  void approverDisabledAfterApprovalCannotBeExecutedByRequester() throws Exception {
    var a = approved();
    jdbc.update("UPDATE managed_user SET enabled=FALSE WHERE username='admin'");
    assertThat(
            call(
                    "/work-orders",
                    "POST",
                    Map.of(
                        "approvalId", approvalId(a), "approvedVersion", a.path("version").asLong()),
                    "operator",
                    key())
                .status())
        .isEqualTo(403);
    assertThat(rows("work_order")).isZero();
  }

  @Test
  void withdrawnKnowledgeInvalidatesDiagnosisBoundApprovalBeforeExecution() throws Exception {
    var accepted =
        ok(
            "/knowledge/documents",
            "POST",
            Map.of(
                "title",
                "Ticket evidence",
                "docType",
                "RUNBOOK",
                "service",
                "order-service",
                "environment",
                "dev",
                "visibility",
                "SCOPE",
                "filename",
                "ticket-evidence.md",
                "content",
                "# Ticket evidence\nInspect connection waiters manually."),
            "admin",
            null,
            202);
    knowledgeWorker.dispatch();
    String docId = accepted.path("docId").asText(), versionId = accepted.path("versionId").asText();
    var doc = ok("/knowledge/documents/" + docId, "GET", null, "admin", null, 200);
    ok(
        "/knowledge/documents/" + docId + "/publish",
        "POST",
        Map.of("versionId", versionId, "expectedVersion", doc.path("version").asLong()),
        "admin",
        null,
        200);
    var chunk =
        jdbc.queryForMap(
            "SELECT * FROM kb_chunk_meta WHERE document_version_id=? ORDER BY chunk_no LIMIT 1",
            versionId);
    var hit =
        new io.oncall.alert.knowledge.KnowledgeSearch.Hit(
            docId,
            versionId,
            (String) chunk.get("id"),
            "Ticket evidence",
            (String) chunk.get("section_title"),
            ((Number) chunk.get("start_line")).intValue(),
            ((Number) chunk.get("end_line")).intValue(),
            (String) chunk.get("text_content"),
            1,
            1.0,
            1,
            1);
    String session = UUID.randomUUID().toString();
    var instant = Timestamp.from(Instant.now());
    jdbc.update(
        "INSERT INTO diagnosis_session(id,incident_id,requested_by,status,stage,snapshot_json,evidence_json,report_json,model,provider,prompt_version,attempt,created_at,completed_at) VALUES(?,?,?,'COMPLETED','COMPLETED','{}',?,'{}','fixture','LOCAL','fixture-v1',1,?,?)",
        session,
        incident,
        "operator",
        mapper.writeValueAsString(List.of(hit)),
        instant,
        instant);
    var proposed = new LinkedHashMap<String, Object>(proposal());
    proposed.put("sessionId", session);
    var a = approve(ok("/approvals", "POST", proposed, "operator", key(), 200));
    jdbc.update("UPDATE kb_document SET deprecated=TRUE WHERE id=?", docId);
    denied(
        call(
            "/work-orders",
            "POST",
            Map.of("approvalId", approvalId(a), "approvedVersion", a.path("version").asLong()),
            "operator",
            key()),
        409,
        "EVIDENCE_REVOKED");
    assertThat(rows("work_order")).isZero();
  }

  @Test
  void executionHistoryRetainsFailureAndSuccessWithCurrentScopeChecks() throws Exception {
    var a = approved();
    jdbc.execute(
        "ALTER TABLE incident_ticket_rel ADD CONSTRAINT injected_ticket_failure CHECK (1=0)");
    try {
      assertThat(
              call(
                      "/work-orders",
                      "POST",
                      Map.of(
                          "approvalId",
                          approvalId(a),
                          "approvedVersion",
                          a.path("version").asLong()),
                      "operator",
                      key())
                  .status())
          .isIn(409, 503);
    } finally {
      jdbc.execute("ALTER TABLE incident_ticket_rel DROP CONSTRAINT injected_ticket_failure");
    }
    execute(a);
    var history =
        ok("/approvals/" + approvalId(a) + "/executions", "GET", null, "operator", null, 200);
    assertThat(history.size()).isEqualTo(2);
    assertThat(history.findValuesAsText("status")).containsExactlyInAnyOrder("FAILED", "SUCCEEDED");
    assertThat(history.toString())
        .doesNotContain("INSERT INTO", "injected_ticket_failure", "password");
    jdbc.update("UPDATE incident SET service='private-service' WHERE id=?", incident);
    denied(
        call("/approvals/" + approvalId(a) + "/executions", "GET", null, "admin", null),
        403,
        "TICKET_SCOPE_DENIED");
  }

  @Test
  void expiredApprovalReadRecordsSingleTimelineAudit() throws Exception {
    var a = request();
    jdbc.update(
        "UPDATE approval_request SET expires_at=? WHERE id=?",
        Timestamp.from(Instant.now().minusSeconds(1)),
        approvalId(a));
    var first = ok("/approvals/" + approvalId(a), "GET", null, "operator", null, 200);
    var repeated = ok("/approvals/" + approvalId(a), "GET", null, "admin", null, 200);
    assertThat(first.path("status").asText()).isEqualTo("EXPIRED");
    assertThat(repeated.path("version").asLong()).isEqualTo(first.path("version").asLong());
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM incident_timeline WHERE incident_id=? AND event_type='APPROVAL_EXPIRED'",
                Integer.class,
                incident))
        .isEqualTo(1);
  }

  @Test
  void concurrentVersionedActionsProduceOneWinnerAndOneConflict() throws Exception {
    var assigned = action(execute(approved()), "ASSIGN", Map.of("assigneeId", "operator"));
    var body =
        Map.of(
            "action",
            "START",
            "expectedVersion",
            assigned.path("version").asLong(),
            "reason",
            "Concurrent manual start");
    var gate = new CountDownLatch(1);
    var pool = Executors.newFixedThreadPool(2);
    try {
      Future<Reply> one =
          pool.submit(
              () -> {
                gate.await();
                return call(
                    "/work-orders/" + workId(assigned) + "/actions", "POST", body, "admin", key());
              });
      Future<Reply> two =
          pool.submit(
              () -> {
                gate.await();
                return call(
                    "/work-orders/" + workId(assigned) + "/actions",
                    "POST",
                    body,
                    "operator",
                    key());
              });
      gate.countDown();
      var a = one.get(15, TimeUnit.SECONDS);
      var b = two.get(15, TimeUnit.SECONDS);
      assertThat(List.of(a.status(), b.status())).containsExactlyInAnyOrder(200, 409);
      assertThat((a.status() == 409 ? a : b).code()).isEqualTo("WORK_ORDER_VERSION_CONFLICT");
      assertThat(
              jdbc.queryForObject(
                  "SELECT COUNT(*) FROM work_order_history WHERE work_order_id=? AND action='START'",
                  Integer.class,
                  workId(assigned)))
          .isEqualTo(1);
    } finally {
      pool.shutdownNow();
    }
  }
}
