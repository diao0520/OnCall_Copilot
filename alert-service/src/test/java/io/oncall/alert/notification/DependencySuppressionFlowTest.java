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
package io.oncall.alert.notification;

import io.oncall.alert.reliability.OutboxDispatcher;
import io.oncall.alert.ingest.GenericAlert;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.oncall.alert.messaging.MessageConsumer;
import io.oncall.alert.messaging.MessageEnvelope;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.config.TaskManagementConfigUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(
    properties = {
      "spring.datasource.url=${p1.datasource.url:${P1_TEST_DB_URL:jdbc:h2:mem:p1-dependencies-${random.uuid};MODE=MySQL;DB_CLOSE_DELAY=-1}}",
      "spring.datasource.username=${p1.datasource.username:${P1_TEST_DB_USER:sa}}",
      "spring.datasource.password=${p1.datasource.password:${P1_TEST_DB_PASSWORD:}}",
      "spring.datasource.driver-class-name=",
      "oncall.webhook-secret=test-secret-with-at-least-32-characters",
      "oncall.admin-password=test-admin-password",
      "oncall.messaging.mode=local",
      "oncall.notification.enabled=true",
      "oncall.notification.wecom-webhook=https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=dependency-test-only"
    })
@AutoConfigureMockMvc
@Import(DependencySuppressionFlowTest.ControlledDelivery.class)
class DependencySuppressionFlowTest {
  private static final String RULES = "/api/v1/admin/dependency-rules";
  private static final String RELATIONS = "/api/v1/incidents/{id}/relations";
  private static final String SECRET = "test-secret-with-at-least-32-characters";
  private static final String KIND = "INCIDENT_CREATED";
  private static final String CLUSTER = "dependency-test";
  private static final String RESOURCE = "resource";

  @Autowired MockMvc mvc;
  @Autowired ObjectMapper mapper;
  @Autowired JdbcTemplate jdbc;
  @Autowired OutboxDispatcher outbox;
  @Autowired MessageConsumer consumer;
  @Autowired NotificationWorker worker;
  @Autowired PlatformTransactionManager transactionManager;
  @Autowired RecordedDelivery delivery;

  private Instant origin;

  @BeforeAll
  static void requireIsolatedDatabase(@Autowired JdbcTemplate jdbc) {
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM alert_event", Long.class))
        .as("P1 需要空的独立测试库")
        .isZero();
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notification_task", Long.class)).isZero();
  }

  @BeforeEach
  void prepare() {
    origin = Instant.now().truncatedTo(ChronoUnit.SECONDS).minusSeconds(10);
    delivery.bodies.clear();
  }

  @Test
  void primaryRecoveryReleasesOnlyTheOneDependentStillFiring() throws Exception {
    var primary = signal("database", "DatabaseDown", "shared-db", 0);
    var dependents =
        List.of(
            signal("orders", "OrderErrors", "shared-db", 1),
            signal("checkout", "CheckoutErrors", "shared-db", 2),
            signal("inventory", "InventoryErrors", "shared-db", 3),
            signal("payments", "PaymentErrors", "shared-db", 4));
    var rules = new ArrayList<Rule>();
    for (var dependent : dependents) {
      rules.add(createRule(primary, dependent));
    }
    var primaryId = fire(primary);
    var dependentIds = new ArrayList<String>();
    for (var dependent : dependents) {
      dependentIds.add(fire(dependent));
    }
    var suppressed = new ArrayList<Task>();
    for (int index = 0; index < dependents.size(); index++) {
      var dependentId = dependentIds.get(index);
      assertAutomatic(dependentId, primaryId, rules.get(index), (index + 1) * 1_000L);
      suppressed.add(assertSuppressed(dependentId));
    }
    tick(6);
    assertDeliveryFor(primaryId);
    assertThat(task(primaryId).status()).isEqualTo("SENT");

    for (int index = 1; index < dependents.size(); index++) {
      resolve(dependents.get(index));
    }
    assertThat(signalStatus(dependentIds.getFirst())).isEqualTo("FIRING");
    for (var recoveredId : dependentIds.subList(1, dependentIds.size())) {
      assertThat(signalStatus(recoveredId)).isEqualTo("RESOLVED");
    }
    resolve(primary);
    assertThat(signalStatus(primaryId)).isEqualTo("RESOLVED");
    assertThat(task(dependentIds.getFirst()))
        .isEqualTo(new Task(suppressed.getFirst().id(), "PENDING", 0, null));
    assertDeliveryFor(primaryId);

    tick(6);
    assertDeliveryFor(primaryId, dependentIds.getFirst());
    var released = task(dependentIds.getFirst());
    assertThat(released.id()).isEqualTo(suppressed.getFirst().id());
    assertThat(released.status()).isEqualTo("SENT");
    assertThat(released.attempts()).isEqualTo(1);
    for (int index = 1; index < dependentIds.size(); index++) {
      assertThat(task(dependentIds.get(index)))
          .isEqualTo(new Task(suppressed.get(index).id(), "CANCELLED", 0, "ALERT_RECOVERED"));
    }
    for (var dependentId : dependentIds) {
      var items = relations(dependentId);
      assertThat(items)
          .singleElement()
          .satisfies(
              relation ->
                  assertThat(relation.path("automatic").path("suppressionActive"))
                      .isEqualTo(mapper.getNodeFactory().booleanNode(false)));
    }
  }

  @Test
  void maintenanceOutlastsDependencyAndOnlyTheLastHoldReleases() throws Exception {
    var primary = signal("datastore", "DatastoreDown", "shared-store", 0);
    var dependent = signal("settlement-overlap", "SettlementOverlapErrors", "shared-store", 1);
    createRule(primary, dependent);
    var primaryId = fire(primary);
    var dependentId = fire(dependent);
    assertSuppressed(dependentId);
    var created =
        mvc.perform(
                post("/api/v1/admin/maintenance-silences")
                    .with(httpBasic("admin", "test-admin-password"))
                    .header("X-OnCall-Client", "web")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        mapper
                            .createObjectNode()
                            .put("service", dependent.service())
                            .put("environment", "prod")
                            .put("cluster", CLUSTER)
                            .put("alertName", dependent.alert())
                            .put("reason", "数据库维护")
                            .put("startsAt", Instant.now().minusSeconds(5).toString())
                            .put("endsAt", Instant.now().plusSeconds(120).toString())
                            .toString()))
            .andExpect(status().isOk())
            .andReturn();
    var silence = mapper.readTree(created.getResponse().getContentAsByteArray()).path("data");
    resolve(primary);
    tick(4);
    assertDeliveryFor(primaryId);
    assertThat(task(dependentId).status()).isEqualTo("SUPPRESSED");
    assertThat(task(dependentId).lastError()).isEqualTo("POLICY_MAINTENANCE");
    mvc.perform(
            post("/api/v1/admin/maintenance-silences/{id}/cancel", silence.path("id").asText())
                .with(httpBasic("admin", "test-admin-password"))
                .header("X-OnCall-Client", "web")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    mapper
                        .createObjectNode()
                        .put("expectedVersion", silence.path("version").asLong())
                        .put("reason", "维护完成")
                        .toString()))
        .andExpect(status().isOk());
    tick(6);
    assertDeliveryFor(primaryId, dependentId);
    assertThat(task(dependentId).status()).isEqualTo("SENT");
    assertThat(task(dependentId).attempts()).isEqualTo(1);
  }

  @Test
  void listsRulesAndRejectsStaleUpdates() throws Exception {
    var primary = signal("cache", "CacheDown", "shared-cache", 0);
    var dependent = signal("catalog", "CatalogErrors", "shared-cache", 1);
    var original = createRule(primary, dependent);
    assertListed(original, true);
    var disable =
        ruleBody(primary, dependent)
            .put("id", original.id())
            .put("expectedVersion", original.version())
            .put("enabled", false);
    var updated = saveRule(disable);
    assertThat(updated.id()).isEqualTo(original.id());
    assertThat(updated.version()).isGreaterThan(original.version());
    postRule(disable).andExpect(status().isConflict());
    assertListed(updated, false);
  }

  @Test
  void latePrimaryMatchesByEventTimeBeforeTheNotificationTick() throws Exception {
    var primary = signal("gateway", "GatewayDown", null, 0);
    var dependent = signal("search", "SearchErrors", null, 2);
    var rule = createRule(primary, dependent);
    var dependentId = fire(dependent);
    assertThat(task(dependentId).status()).isEqualTo("PENDING");
    assertThat(relations(dependentId)).isEmpty();

    var primaryId = fire(primary);
    tick(3);
    assertAutomatic(dependentId, primaryId, rule, 2_000L);
    assertSuppressed(dependentId);
    assertDeliveryFor(primaryId);
  }

  @Test
  void concurrentConsumptionAndRedeliveryKeepOneRelationAndOneTask() throws Exception {
    var primary = signal("broker", "BrokerDown", "queue", 0);
    var dependent = signal("billing", "BillingErrors", "queue", 1);
    var rule = createRule(primary, dependent);
    ingest(primary, "FIRING", primary.start());
    ingest(dependent, "FIRING", dependent.start());
    var primaryMessage = envelope(primary);
    var dependentMessage = envelope(dependent);
    var start = new CyclicBarrier(2);
    try (var pool = Executors.newFixedThreadPool(2)) {
      var first =
          pool.submit(
              () -> {
                start.await(10, TimeUnit.SECONDS);
                return consumer.consume(primaryMessage);
              });
      var second =
          pool.submit(
              () -> {
                start.await(10, TimeUnit.SECONDS);
                return consumer.consume(dependentMessage);
              });
      assertThat(first.get(30, TimeUnit.SECONDS)).isEqualTo(MessageConsumer.Result.PROCESSED);
      assertThat(second.get(30, TimeUnit.SECONDS)).isEqualTo(MessageConsumer.Result.PROCESSED);
    }
    assertThat(consumer.consume(dependentMessage)).isEqualTo(MessageConsumer.Result.DUPLICATE);
    assertThat(consumer.consume(primaryMessage)).isEqualTo(MessageConsumer.Result.DUPLICATE);
    outbox.dispatch();

    var primaryId = incidentId(primary);
    var dependentId = incidentId(dependent);
    tick(4);
    assertAutomatic(dependentId, primaryId, rule, 1_000L);
    assertSuppressed(dependentId);
    assertDeliveryFor(primaryId);
  }

  @Test
  void unlinkSurvivesReplayAndRevokedScopeHidesTheRelationFromEitherEnd() throws Exception {
    var primary = signal("network", "NetworkDown", null, 0);
    var dependent = signal("proxy", "ProxyErrors", null, 1);
    createRule(primary, dependent);
    var primaryId = fire(primary);
    var dependentId = fire(dependent);
    var suppressed = assertSuppressed(dependentId);
    var relationId = relations(dependentId).get(0).path("relationId").asText();
    var username = "p1-" + UUID.randomUUID().toString().substring(0, 12);
    saveViewer(username, -1, primary.service(), dependent.service());
    viewerRelations(username, primaryId, 1);
    viewerRelations(username, dependentId, 1);

    saveViewer(username, 0, primary.service());
    viewerRelations(username, primaryId, 0);
    viewerUnlinkDenied(username, primaryId, relationId);
    saveViewer(username, 1, dependent.service());
    viewerRelations(username, dependentId, 0);
    viewerUnlinkDenied(username, dependentId, relationId);

    var removed =
        data(
            mvc.perform(
                post(RELATIONS + "/{relationId}/unlink", primaryId, relationId)
                    .with(httpBasic("admin", "test-admin-password"))
                    .header("X-OnCall-Client", "web")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"reason\":\"confirmed independent alerts\"}")));
    assertThat(removed.path("automatic").path("suppressionActive"))
        .isEqualTo(mapper.getNodeFactory().booleanNode(false));
    assertThat(consumer.consume(envelope(primary))).isEqualTo(MessageConsumer.Result.DUPLICATE);
    assertThat(consumer.consume(envelope(dependent))).isEqualTo(MessageConsumer.Result.DUPLICATE);
    ingest(dependent, "FIRING", dependent.start());
    outbox.dispatch();
    tick(4);
    for (var endpoint : List.of(primaryId, dependentId)) {
      assertThat(relations(endpoint)).isEmpty();
      mvc.perform(
              get(RELATIONS, endpoint)
                  .param("history", "true")
                  .with(httpBasic("admin", "test-admin-password")))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.data.total").value(1))
          .andExpect(jsonPath("$.data.items[0].relationId").value(relationId));
    }
    var released = task(dependentId);
    assertThat(released.id()).isEqualTo(suppressed.id());
    assertThat(released.status()).isEqualTo("SENT");
    assertThat(released.attempts()).isEqualTo(1);
    assertDeliveryFor(primaryId, dependentId);
  }

  @Test
  void ambiguousPrimaryCandidatesLeaveTheDependentSendable() throws Exception {
    var first = signal("redis-east", "RedisDown", "shared-cache", 0);
    var second = signal("redis-west", "RedisDown", "shared-cache", 1);
    var dependent = signal("cart", "CartErrors", "shared-cache", 2);
    createRule(first, dependent);
    createRule(second, dependent);
    var firstId = fire(first);
    var secondId = fire(second);
    var dependentId = fire(dependent);
    assertThat(relations(dependentId)).isEmpty();
    assertThat(task(dependentId).status()).isEqualTo("PENDING");
    tick(4);
    assertThat(task(dependentId).status()).isEqualTo("SENT");
    assertDeliveryFor(firstId, secondId, dependentId);
  }

  @Test
  void resourceAndWindowMismatchesAndNoRuleUseTheOriginalDeliveryPath() throws Exception {
    origin = origin.minusSeconds(70);
    var primary = signal("storage", "StorageDown", "disk-a", 0);
    var wrongResource = signal("reports", "ReportErrors", "disk-b", 1);
    var outsideWindow = signal("archive", "ArchiveErrors", "disk-a", 61);
    var noRule = signal("metrics", "MetricsErrors", "disk-a", 2);
    createRule(primary, wrongResource);
    createRule(primary, outsideWindow);
    var primaryId = fire(primary);
    var unrelated = List.of(fire(wrongResource), fire(outsideWindow), fire(noRule));
    for (var id : unrelated) {
      assertThat(relations(id)).isEmpty();
      assertThat(task(id).status()).isEqualTo("PENDING");
    }
    tick(5);
    for (var id : unrelated) {
      assertThat(task(id).status()).isEqualTo("SENT");
      assertThat(task(id).attempts()).isEqualTo(1);
    }
    assertDeliveryFor(primaryId, unrelated.get(0), unrelated.get(1), unrelated.get(2));
  }

  @Test
  void scopeMigrationSerializesWithConsumptionAndAppliesOnlyToTheNewCluster() throws Exception {
    String newCluster = CLUSTER + "-moved";
    var oldPrimary = signal("p1-move-primary", "MovePrimary", null, 0);
    var newPrimary = signal(oldPrimary.service(), oldPrimary.alert(), null, 0);
    var oldDependent = signal("p1-move-dependent", "MoveDependent", null, 1);
    var newDependent = signal(oldDependent.service(), oldDependent.alert(), null, 1);
    var rule = createRule(oldPrimary, oldDependent);
    var oldPrimaryId = fire(oldPrimary);
    ingest(newPrimary, "FIRING", newPrimary.start(), newCluster);
    outbox.dispatch();
    var newPrimaryId = incidentId(newPrimary);
    ingest(oldDependent, "FIRING", oldDependent.start());
    ingest(newDependent, "FIRING", newDependent.start(), newCluster);
    var oldEnvelope = envelope(oldDependent);
    var newEnvelope = envelope(newDependent);
    var move =
        ruleBody(newPrimary, newDependent)
            .put("cluster", newCluster)
            .put("id", rule.id())
            .put("expectedVersion", rule.version());

    var moved =
        raceWithPolicyUpdate(
            () -> saveRule(move),
            () -> {
              assertThat(consumer.consume(oldEnvelope)).isEqualTo(MessageConsumer.Result.PROCESSED);
              assertThat(consumer.consume(newEnvelope)).isEqualTo(MessageConsumer.Result.PROCESSED);
              return null;
            });

    assertThat(moved.version()).isEqualTo(rule.version() + 1);
    var oldDependentId = incidentId(oldDependent);
    var newDependentId = incidentId(newDependent);
    assertThat(relations(oldDependentId)).isEmpty();
    assertThat(relations(oldPrimaryId)).isEmpty();
    assertThat(task(oldDependentId).status()).isEqualTo("PENDING");
    assertAutomatic(newDependentId, newPrimaryId, moved, 1_000L);
    assertThat(assertSuppressed(newDependentId).lastError()).isEqualTo("POLICY_DEPENDENCY");
    assertThat(consumer.consume(oldEnvelope)).isEqualTo(MessageConsumer.Result.DUPLICATE);
    assertThat(consumer.consume(newEnvelope)).isEqualTo(MessageConsumer.Result.DUPLICATE);
    outbox.dispatch();
    tick(5);
    assertDeliveryFor(oldPrimaryId, newPrimaryId, oldDependentId);
  }

  @Test
  void maintenanceCancellationSerializesWithClaimAndSendsOnlyOnce() throws Exception {
    var signal = signal("p1-maintenance-race", "MaintenanceRace", null, 0);
    var silence =
        data(
            mvc.perform(
                post("/api/v1/admin/maintenance-silences")
                    .with(httpBasic("admin", "test-admin-password"))
                    .header("X-OnCall-Client", "web")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        mapper
                            .createObjectNode()
                            .put("service", signal.service())
                            .put("environment", "prod")
                            .put("cluster", CLUSTER)
                            .put("alertName", signal.alert())
                            .put("reason", "concurrent claim")
                            .put("startsAt", Instant.now().minusSeconds(5).toString())
                            .put("endsAt", Instant.now().plusSeconds(120).toString())
                            .toString())));
    var incidentId = fire(signal);
    var suppressed = assertSuppressed(incidentId);
    assertThat(suppressed.lastError()).isEqualTo("POLICY_MAINTENANCE");
    jdbc.update(
        "UPDATE notification_channel_gate SET next_allowed_at=? WHERE channel='WECOM'",
        Timestamp.from(Instant.parse("2000-01-01T00:00:00Z")));

    raceWithPolicyUpdate(
        () ->
            data(
                mvc.perform(
                    post(
                            "/api/v1/admin/maintenance-silences/{id}/cancel",
                            silence.path("id").asText())
                        .with(httpBasic("admin", "test-admin-password"))
                        .header("X-OnCall-Client", "web")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                            mapper
                                .createObjectNode()
                                .put("expectedVersion", silence.path("version").asLong())
                                .put("reason", "maintenance completed")
                                .toString()))),
        () -> {
          worker.dispatch();
          return null;
        });

    assertThat(task(incidentId)).isEqualTo(new Task(suppressed.id(), "SENT", 1, null));
    tick(3);
    assertDeliveryFor(incidentId);
    assertThat(
            jdbc.queryForList(
                "SELECT reason_code FROM notification_policy_audit WHERE task_id=?",
                String.class,
                suppressed.id()))
        .containsExactlyInAnyOrder("POLICY_MAINTENANCE", "POLICY_RELEASED");
  }

  @Test
  void crossClusterManualRelationSerializesWithAggregationWithoutDuplicatingSideEffects()
      throws Exception {
    String peerCluster = CLUSTER + "-manual-peer";
    var source = signal("p1-manual-source", "ManualSource", null, 0);
    var peer = signal("p1-manual-peer", "ManualPeer", null, 0);
    var sourceId = fire(source);
    ingest(peer, "FIRING", peer.start(), peerCluster);
    outbox.dispatch();
    var peerId = incidentId(peer);
    var additional = signal(peer.service(), peer.alert(), null, 1);
    ingest(additional, "FIRING", additional.start(), peerCluster);
    var message = envelope(additional);
    var body =
        mapper
            .createObjectNode()
            .put("targetIncidentId", peerId)
            .put("reason", "cross-cluster incident review");
    String key = UUID.randomUUID().toString();

    var relation =
        raceWithPolicyUpdate(
            () ->
                data(
                    mvc.perform(
                        post(RELATIONS, sourceId)
                            .with(httpBasic("admin", "test-admin-password"))
                            .header("X-OnCall-Client", "web")
                            .header("Idempotency-Key", key)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(mapper.writeValueAsBytes(body)))),
            () -> {
              assertThat(consumer.consume(message)).isEqualTo(MessageConsumer.Result.PROCESSED);
              return null;
            });

    assertThat(incidentId(additional)).isEqualTo(peerId);
    assertThat(consumer.consume(message)).isEqualTo(MessageConsumer.Result.DUPLICATE);
    for (String incidentId : List.of(sourceId, peerId)) {
      assertThat(relations(incidentId))
          .singleElement()
          .satisfies(
              item -> {
                assertThat(item.path("relationId").asText())
                    .isEqualTo(relation.path("relationId").asText());
                assertThat(item.hasNonNull("automatic")).isFalse();
              });
      assertThat(task(incidentId).status()).isEqualTo("PENDING");
    }
    outbox.dispatch();
    tick(4);
    assertDeliveryFor(sourceId, peerId);
  }

  private <T> T raceWithPolicyUpdate(Callable<T> update, Callable<Void> concurrent)
      throws Exception {
    var changed = new CountDownLatch(1);
    var beforeCommit = new CountDownLatch(1);
    var contenderStarted = new CountDownLatch(1);
    try (var executor = Executors.newFixedThreadPool(2)) {
      var mutation =
          executor.submit(
              () ->
                  new TransactionTemplate(transactionManager)
                      .execute(
                          status -> {
                            try {
                              T result = update.call();
                              changed.countDown();
                              if (!beforeCommit.await(10, TimeUnit.SECONDS)) {
                                throw new IllegalStateException(
                                    "Concurrent transaction did not reach the policy gate");
                              }
                              return result;
                            } catch (Exception exception) {
                              throw new IllegalStateException("Policy update failed", exception);
                            }
                          }));
      try {
        assertThat(changed.await(10, TimeUnit.SECONDS)).isTrue();
        var contender =
            executor.submit(
                () -> {
                  contenderStarted.countDown();
                  return concurrent.call();
                });
        assertThat(contenderStarted.await(10, TimeUnit.SECONDS)).isTrue();
        assertThatThrownBy(() -> contender.get(200, TimeUnit.MILLISECONDS))
            .isInstanceOf(TimeoutException.class);
        beforeCommit.countDown();
        T result = mutation.get(15, TimeUnit.SECONDS);
        contender.get(15, TimeUnit.SECONDS);
        return result;
      } finally {
        beforeCommit.countDown();
      }
    }
  }

  private Signal signal(String service, String alert, String resource, long offsetSeconds) {
    return new Signal(
        UUID.randomUUID().toString(), service, alert, resource, origin.plusSeconds(offsetSeconds));
  }

  private ObjectNode ruleBody(Signal primary, Signal dependent) {
    var body =
        mapper
            .createObjectNode()
            .put("enabled", true)
            .put("primaryService", primary.service())
            .put("primaryAlert", primary.alert())
            .put("dependentService", dependent.service())
            .put("dependentAlert", dependent.alert())
            .put("environment", "prod")
            .put("cluster", CLUSTER)
            .put("windowSeconds", 60);
    if (primary.resource() != null) body.put("resourceLabel", RESOURCE);
    body.putArray("notificationKinds").add(KIND);
    return body;
  }

  private Rule createRule(Signal primary, Signal dependent) throws Exception {
    return saveRule(ruleBody(primary, dependent));
  }

  private Rule saveRule(ObjectNode body) throws Exception {
    var saved = data(postRule(body));
    assertThat(saved.path("id").asText()).isNotBlank();
    assertThat(saved.path("version").isIntegralNumber()).isTrue();
    return new Rule(saved.path("id").asText(), saved.path("version").asLong());
  }

  private ResultActions postRule(ObjectNode body) throws Exception {
    return mvc.perform(
        post(RULES)
            .with(httpBasic("admin", "test-admin-password"))
            .header("X-OnCall-Client", "web")
            .contentType(MediaType.APPLICATION_JSON)
            .content(mapper.writeValueAsBytes(body)));
  }

  private void assertListed(Rule expected, boolean enabled) throws Exception {
    var result = data(mvc.perform(get(RULES).with(httpBasic("admin", "test-admin-password"))));
    var items = result.isArray() ? result : result.path("items");
    assertThat(items)
        .anySatisfy(
            item -> {
              assertThat(item.path("id").asText()).isEqualTo(expected.id());
              assertThat(item.path("version").asLong()).isEqualTo(expected.version());
              assertThat(item.path("enabled").isBoolean()).isTrue();
              assertThat(item.path("enabled").asBoolean()).isEqualTo(enabled);
              assertThat(item.path("notificationKinds"))
                  .containsExactly(mapper.getNodeFactory().textNode(KIND));
            });
  }

  private JsonNode data(ResultActions response) throws Exception {
    return mapper
        .readTree(
            response
                .andExpect(status().is2xxSuccessful())
                .andReturn()
                .getResponse()
                .getContentAsByteArray())
        .path("data");
  }

  private JsonNode relations(String incidentId) throws Exception {
    var page =
        data(
            mvc.perform(
                get(RELATIONS, incidentId).with(httpBasic("admin", "test-admin-password"))));
    assertThat(page.path("items").isArray()).isTrue();
    return page.path("items");
  }

  private void saveViewer(String username, long version, String... services) throws Exception {
    var body =
        Map.of(
            "expectedVersion",
            version,
            "displayName",
            username,
            "role",
            "VIEWER",
            "enabled",
            true,
            "services",
            List.of(services),
            "environments",
            List.of("prod"),
            "password",
            "p1-viewer-password",
            "permissions",
            List.of("incident:write"));
    mvc.perform(
            put("/api/v1/admin/users/{username}", username)
                .with(httpBasic("admin", "test-admin-password"))
                .header("X-OnCall-Client", "web")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsBytes(body)))
        .andExpect(status().isOk());
  }

  private void viewerRelations(String username, String incidentId, int count) throws Exception {
    for (String history : List.of("false", "true")) {
      mvc.perform(
              get(RELATIONS, incidentId)
                  .param("history", history)
                  .with(httpBasic(username, "p1-viewer-password")))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.data.total").value(count))
          .andExpect(jsonPath("$.data.items.length()").value(count));
    }
  }

  private void viewerUnlinkDenied(String username, String incidentId, String relationId)
      throws Exception {
    mvc.perform(
            post(RELATIONS + "/{relationId}/unlink", incidentId, relationId)
                .with(httpBasic(username, "p1-viewer-password"))
                .header("X-OnCall-Client", "web")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"unlink\"}"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("RELATION_NOT_FOUND"));
  }

  private void assertAutomatic(String dependent, String primary, Rule rule, long delta)
      throws Exception {
    var fromDependent = relations(dependent);
    var fromPrimary = relations(primary);
    assertThat(fromDependent).hasSize(1);
    var relation = fromDependent.get(0);
    assertThat(relation.path("otherIncident").path("incidentId").asText()).isEqualTo(primary);
    var automatic = relation.path("automatic");
    assertThat(automatic.path("primaryIncidentId").asText()).isEqualTo(primary);
    assertThat(automatic.path("ruleId").asText()).isEqualTo(rule.id());
    assertThat(automatic.path("ruleVersion").asLong(-1)).isEqualTo(rule.version());
    assertThat(automatic.path("deltaMillis").asLong(-1)).isEqualTo(delta);
    assertThat(automatic.path("suppressionActive").asBoolean()).isTrue();
    assertThat(automatic.path("notificationKinds"))
        .containsExactly(mapper.getNodeFactory().textNode(KIND));
    assertThat(fromPrimary)
        .filteredOn(
            item -> item.path("otherIncident").path("incidentId").asText().equals(dependent))
        .singleElement()
        .satisfies(
            reverse -> {
              assertThat(reverse.path("relationId").asText())
                  .isEqualTo(relation.path("relationId").asText())
                  .isNotBlank();
              assertThat(reverse.path("automatic")).isEqualTo(automatic);
            });
  }

  private String fire(Signal signal) throws Exception {
    ingest(signal, "FIRING", signal.start());
    outbox.dispatch();
    return incidentId(signal);
  }

  private void resolve(Signal signal) throws Exception {
    ingest(signal, "RESOLVED", origin.plusSeconds(6));
    outbox.dispatch();
  }

  private String signalStatus(String incidentId) {
    return jdbc.queryForObject(
        "SELECT latest_status FROM alert_signal WHERE incident_id=?", String.class, incidentId);
  }

  private void ingest(Signal signal, String state, Instant occurredAt) throws Exception {
    ingest(signal, state, occurredAt, CLUSTER);
  }

  private void ingest(Signal signal, String state, Instant occurredAt, String cluster)
      throws Exception {
    byte[] body =
        mapper.writeValueAsBytes(
            new GenericAlert(
                signal.id(),
                state,
                "P1",
                signal.alert(),
                signal.alert(),
                signal.service(),
                "prod",
                cluster,
                "default",
                "test-instance",
                signal.start(),
                occurredAt,
                null,
                signal.resource() == null ? null : Map.of(RESOURCE, signal.resource())));
    var timestamp = Instant.now().toString();
    var nonce = UUID.randomUUID().toString();
    var mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
    mac.update((timestamp + "\n" + nonce + "\n").getBytes(StandardCharsets.UTF_8));
    mvc.perform(
            post("/api/v1/alerts/webhook/generic-demo")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .header("X-OnCall-Timestamp", timestamp)
                .header("X-OnCall-Nonce", nonce)
                .header(
                    "X-OnCall-Signature", "sha256=" + HexFormat.of().formatHex(mac.doFinal(body))))
        .andExpect(status().isAccepted());
  }

  private String incidentId(Signal signal) {
    return jdbc.queryForObject(
        """
        SELECT rel.incident_id FROM alert_event ae JOIN incident_alert_rel rel ON rel.event_id=ae.id
        WHERE ae.source_event_id=? AND ae.status='FIRING'
        """,
        String.class,
        signal.id());
  }

  private MessageEnvelope envelope(Signal signal) {
    return jdbc.queryForObject(
        """
        SELECT queued.event_id, queued.alert_event_id, queued.created_at
        FROM outbox_event queued JOIN alert_event ae ON ae.id=queued.alert_event_id
        WHERE ae.source_event_id=? AND ae.status='FIRING'
        """,
        (row, index) ->
            new MessageEnvelope(
                row.getString(1),
                "ALERT_RECEIVED",
                1,
                "ALERT",
                row.getString(2),
                1,
                row.getTimestamp(3).toInstant(),
                "alert-service"),
        signal.id());
  }

  private Task task(String incidentId) {
    var rows =
        jdbc.query(
            "SELECT id,status,attempts,last_error FROM notification_task WHERE incident_id=? AND kind=?",
            (row, index) ->
                new Task(row.getString(1), row.getString(2), row.getInt(3), row.getString(4)),
            incidentId,
            KIND);
    assertThat(rows).as("事件 %s 的通知任务", incidentId).hasSize(1);
    return rows.getFirst();
  }

  private Task assertSuppressed(String incidentId) {
    var task = task(incidentId);
    assertThat(task.status()).isEqualTo("SUPPRESSED");
    assertThat(task.attempts()).isZero();
    return task;
  }

  private void tick(int count) {
    for (int index = 0; index < count; index++) {
      jdbc.update(
          "UPDATE notification_channel_gate SET next_allowed_at=? WHERE channel='WECOM'",
          Timestamp.from(Instant.parse("2000-01-01T00:00:00Z")));
      worker.dispatch();
    }
  }

  private void assertDeliveryFor(String... incidentIds) {
    assertThat(delivery.bodies).hasSize(incidentIds.length);
    for (String incidentId : incidentIds) {
      assertThat(delivery.bodies)
          .filteredOn(body -> body.path("text").path("content").asText().contains(incidentId))
          .singleElement()
          .satisfies(body -> assertThat(body.path("msgtype").asText()).isEqualTo("text"));
    }
  }

  private record Signal(String id, String service, String alert, String resource, Instant start) {}

  private record Rule(String id, long version) {}

  private record Task(String id, String status, int attempts, String lastError) {}

  static class RecordedDelivery {
    private final List<JsonNode> bodies = new CopyOnWriteArrayList<>();
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class ControlledDelivery {
    @Bean
    static BeanDefinitionRegistryPostProcessor manualWorkerTicks() {
      return (BeanDefinitionRegistry registry) ->
          registry.removeBeanDefinition(
              TaskManagementConfigUtils.SCHEDULED_ANNOTATION_PROCESSOR_BEAN_NAME);
    }

    @Bean
    RecordedDelivery recordedDelivery() {
      return new RecordedDelivery();
    }

    @Bean
    @Primary
    WeComSender controlledSender(
        ObjectMapper mapper, NotificationProperties properties, RecordedDelivery delivery) {
      return new WeComSender(
          mapper,
          properties,
          (endpoint, body, timeout) -> {
            delivery.bodies.add(mapper.readTree(body));
            return new WeComSender.Response(200, "{\"errcode\":0}");
          });
    }
  }
}
