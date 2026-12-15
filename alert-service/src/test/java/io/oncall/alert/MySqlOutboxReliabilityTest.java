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
import io.oncall.alert.reliability.ReliabilityActions;
import io.oncall.alert.ingest.AlertIngestion;
import io.oncall.alert.ingest.GenericAlert;
import io.oncall.alert.platform.OnCallProperties;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.oncall.alert.messaging.AlertOutbox;
import io.oncall.alert.messaging.MessageConsumer;
import io.oncall.alert.messaging.MessageTransport;
import io.oncall.alert.messaging.MessagingProperties;
import io.oncall.alert.messaging.OutboxMetrics;
import java.io.IOException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(
    properties = {
      "spring.datasource.url=${OUTBOX_TEST_DB_URL}",
      "oncall.worker-enabled=false",
      "oncall.messaging.mode=local",
      "oncall.notification.enabled=false"
    })
@ActiveProfiles("mysql")
@EnabledIfEnvironmentVariable(named = "ONCALL_MYSQL_RELIABILITY_TEST", matches = "true")
@EnabledIfEnvironmentVariable(named = "OUTBOX_TEST_DB_URL", matches = ".+")
class MySqlOutboxReliabilityTest {
  @Autowired JdbcTemplate jdbc;
  @Autowired AlertIngestion ingestion;
  @Autowired MessageConsumer consumer;
  @Autowired PlatformTransactionManager manager;
  @Autowired OnCallProperties properties;
  @Autowired MessagingProperties messaging;
  @Autowired OutboxMetrics metrics;
  @Autowired AlertOutbox outbox;
  @Autowired ReliabilityActions actions;

  @BeforeAll
  static void requireCleanDatabase(@Autowired JdbcTemplate jdbc) {
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM alert_event", Integer.class)).isZero();
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM outbox_event", Integer.class)).isZero();
  }

  @Test
  void twoPublishersClaimDisjointWorkAndOnlyLeaseAvailableSlots() throws Exception {
    String service = service();
    var ids =
        List.of(
            register(service),
            register(service),
            register(service),
            register(service),
            register(service),
            register(service));
    var started = new CountDownLatch(4);
    var release = new CountDownLatch(1);
    var sent = new ConcurrentLinkedQueue<String>();
    var first =
        dispatcher(
            envelope -> {
              assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
              sent.add(envelope.eventId());
              started.countDown();
              await(release);
            });
    var second = dispatcher(envelope -> sent.add(envelope.eventId()));
    try (var executor = Executors.newFixedThreadPool(2)) {
      var firstRun = executor.submit(first::dispatch);
      try {
        await(started);
        assertThat(ids.stream().map(this::state).filter(s -> s.status().equals("PUBLISHING")))
            .hasSize(4);
        executor.submit(second::dispatch).get(10, TimeUnit.SECONDS);
        assertThat(ids.stream().map(this::state).filter(s -> s.status().equals("PUBLISHED")))
            .hasSize(2);
      } finally {
        release.countDown();
      }
      firstRun.get(10, TimeUnit.SECONDS);
    }
    assertThat(sent).containsExactlyInAnyOrderElementsOf(ids);
    assertThat(ids)
        .allSatisfy(id -> assertThat(state(id)).isEqualTo(new State("PUBLISHED", null, 0, 1)));
  }

  @Test
  void expiredClaimCanRecoverAfterPublisherStopsBeforeSending() {
    String id = register(service());
    var stopped =
        dispatcher(
            envelope -> {
              throw new SimulatedProcessExit();
            });
    assertThatThrownBy(stopped::dispatch)
        .isInstanceOf(IllegalStateException.class)
        .hasCauseInstanceOf(SimulatedProcessExit.class);
    State abandoned = state(id);
    assertThat(abandoned.status()).isEqualTo("PUBLISHING");
    assertThat(abandoned.token()).isNotBlank();
    assertThat(abandoned.failures()).isZero();
    assertThat(abandoned.sends()).isEqualTo(1);
    var sent = new ConcurrentLinkedQueue<String>();
    var replacement = dispatcher(envelope -> sent.add(envelope.eventId()));
    replacement.dispatch();
    assertThat(sent).isEmpty();

    expire(id);
    replacement.dispatch();
    assertThat(sent).containsExactly(id);
    assertThat(state(id)).isEqualTo(new State("PUBLISHED", null, 0, 2));
  }

  @Test
  void confirmedSendWithFailedWritebackRetriesWithoutDuplicatingAggregation() {
    String id = register(service());
    var results = new ConcurrentLinkedQueue<MessageConsumer.Result>();
    var publisher = dispatcher(envelope -> results.add(consumer.consume(envelope)));
    jdbc.execute(
        """
        CREATE TRIGGER outbox_test_fail_ack_write BEFORE UPDATE ON outbox_event FOR EACH ROW
        BEGIN
          IF NEW.event_id='%s' AND NEW.status='PUBLISHED' THEN
            SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Controlled outbox write failure';
          END IF;
        END
        """
            .formatted(id));
    try {
      publisher.dispatch();
      assertThat(results).containsExactly(MessageConsumer.Result.PROCESSED);
      State failed = state(id);
      assertThat(failed.status()).isEqualTo("PUBLISHING");
      assertThat(failed.token()).isNotBlank();
      assertThat(failed.failures()).isZero();
    } finally {
      jdbc.execute("DROP TRIGGER outbox_test_fail_ack_write");
    }

    expire(id);
    publisher.dispatch();
    assertThat(results)
        .containsExactly(MessageConsumer.Result.PROCESSED, MessageConsumer.Result.DUPLICATE);
    assertThat(state(id)).isEqualTo(new State("PUBLISHED", null, 0, 2));
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM incident_alert_rel r JOIN outbox_event o ON o.alert_event_id=r.event_id WHERE o.event_id=?",
                Integer.class,
                id))
        .isEqualTo(1);
  }

  @Test
  void staleAcknowledgementCannotOverwriteReplacementLease() throws Exception {
    String id = register(service());
    var firstStarted = new CountDownLatch(1);
    var firstAck = new CountDownLatch(1);
    var secondStarted = new CountDownLatch(1);
    var secondAck = new CountDownLatch(1);
    var first =
        dispatcher(
            envelope -> {
              firstStarted.countDown();
              await(firstAck);
            });
    var second =
        dispatcher(
            envelope -> {
              secondStarted.countDown();
              await(secondAck);
            });
    try (var executor = Executors.newFixedThreadPool(2)) {
      var firstRun = executor.submit(first::dispatch);
      try {
        await(firstStarted);
        String originalToken = state(id).token();
        expire(id);
        var secondRun = executor.submit(second::dispatch);
        await(secondStarted);
        String replacementToken = state(id).token();
        assertThat(replacementToken).isNotBlank().isNotEqualTo(originalToken);
        firstAck.countDown();
        firstRun.get(10, TimeUnit.SECONDS);
        assertThat(state(id)).isEqualTo(new State("PUBLISHING", replacementToken, 0, 2));
        secondAck.countDown();
        secondRun.get(10, TimeUnit.SECONDS);
      } finally {
        firstAck.countDown();
        secondAck.countDown();
      }
    }
    assertThat(state(id)).isEqualTo(new State("PUBLISHED", null, 0, 2));
  }

  @Test
  void partialSendFailureBacksOffGoesToDlqAndCanBeReplayed() {
    String service = service();
    String succeeds = register(service);
    String fails = register(service);
    var sent = new ConcurrentLinkedQueue<String>();
    var publisher =
        dispatcher(
            envelope -> {
              sent.add(envelope.eventId());
              if (envelope.eventId().equals(fails))
                throw new IOException("Controlled broker failure");
            });
    publisher.dispatch();
    assertThat(sent).containsExactlyInAnyOrder(succeeds, fails);
    assertThat(state(succeeds)).isEqualTo(new State("PUBLISHED", null, 0, 1));
    assertThat(state(fails)).isEqualTo(new State("PENDING", null, 1, 1));
    assertThat(
            jdbc.queryForObject(
                "SELECT next_attempt_at > created_at FROM outbox_event WHERE event_id=?",
                Boolean.class,
                fails))
        .isTrue();

    for (int attempt = 1; attempt < messaging.maxAttempts(); attempt++) {
      jdbc.update(
          "UPDATE outbox_event SET next_attempt_at=? WHERE event_id=?",
          Timestamp.from(Instant.now().minusSeconds(60)),
          fails);
      publisher.dispatch();
    }
    assertThat(state(fails))
        .isEqualTo(new State("DLQ", null, messaging.maxAttempts(), messaging.maxAttempts()));
    String outboxId =
        jdbc.queryForObject("SELECT id FROM outbox_event WHERE event_id=?", String.class, fails);
    actions.replayOutbox(outboxId, "admin", "Controlled broker recovery");
    dispatcher(envelope -> sent.add(envelope.eventId())).dispatch();
    assertThat(state(fails))
        .isEqualTo(new State("PUBLISHED", null, 0, messaging.maxAttempts() + 1));
    assertThat(sent.stream().filter(succeeds::equals)).hasSize(1);
  }

  @Test
  void outOfOrderRedeliveryPreservesClosedIncidentAndItsRecurrence() {
    String service = service();
    Instant first = Instant.now().truncatedTo(ChronoUnit.SECONDS).minusSeconds(240);
    String oldSignal = UUID.randomUUID().toString();
    String original = register(service, oldSignal, "FIRING", first, first);
    dispatcher(envelope -> consumer.consume(envelope)).dispatch();
    assertThat(state(original).status()).isEqualTo("PUBLISHED");
    String closed =
        jdbc.queryForObject("SELECT id FROM incident WHERE service=?", String.class, service);
    Instant closedAt = first.plusSeconds(60);
    new TransactionTemplate(manager)
        .executeWithoutResult(
            tx -> {
              jdbc.update(
                  "UPDATE incident SET status='CLOSED',resolved_at=?,closed_at=? WHERE id=?",
                  Timestamp.from(closedAt.minusSeconds(10)),
                  Timestamp.from(closedAt),
                  closed);
              jdbc.update("DELETE FROM active_incident_group WHERE incident_id=?", closed);
            });

    String old = register(service, oldSignal, "RESOLVED", first, first.plusSeconds(20));
    String fresh = register(service, first.plusSeconds(120));
    var recurrenceApplied = new CountDownLatch(1);
    var results = new ConcurrentLinkedQueue<MessageConsumer.Result>();
    dispatcher(
            envelope -> {
              if (envelope.eventId().equals(old)) await(recurrenceApplied);
              results.add(consumer.consume(envelope));
              if (envelope.eventId().equals(fresh)) recurrenceApplied.countDown();
              results.add(consumer.consume(envelope));
            })
        .dispatch();
    assertThat(results)
        .containsExactlyInAnyOrder(
            MessageConsumer.Result.PROCESSED, MessageConsumer.Result.DUPLICATE,
            MessageConsumer.Result.PROCESSED, MessageConsumer.Result.DUPLICATE);
    assertThat(state(old).status()).isEqualTo("PUBLISHED");
    assertThat(state(fresh).status()).isEqualTo("PUBLISHED");
    assertThat(
            jdbc.queryForObject(
                    "SELECT closed_at FROM incident WHERE id=?", Timestamp.class, closed)
                .toInstant())
        .isEqualTo(closedAt);
    assertThat(
            jdbc.queryForList(
                "SELECT alert_count FROM incident WHERE service=?", Integer.class, service))
        .containsExactlyInAnyOrder(1, 1);
    assertThat(
            jdbc.queryForObject(
                "SELECT latest_status FROM alert_signal WHERE incident_id=?", String.class, closed))
        .isEqualTo("FIRING");
    assertThat(
            jdbc.queryForObject(
                "SELECT recurrence_of FROM incident WHERE service=? AND status='OPEN'",
                String.class,
                service))
        .isEqualTo(closed);
  }

  private OutboxDispatcher dispatcher(MessageTransport transport) {
    return new OutboxDispatcher(outbox, transport, properties, messaging, metrics, 4);
  }

  private String register(String service) {
    return register(service, Instant.now());
  }

  private String register(String service, Instant occurred) {
    return register(service, UUID.randomUUID().toString(), "FIRING", occurred, occurred);
  }

  private String register(
      String service, String sourceId, String status, Instant starts, Instant occurred) {
    String requestId = UUID.randomUUID().toString();
    ingestion.accept(
        "generic-demo",
        requestId,
        new GenericAlert(
            sourceId,
            status,
            "SEV2",
            "Outbox MySQL fixture",
            "OUTBOX_TEST",
            service,
            "dev",
            "outbox-integration",
            "isolated",
            "pod",
            starts,
            occurred),
        requestId);
    return jdbc.queryForObject(
        """
        SELECT o.event_id FROM outbox_event o JOIN alert_delivery d ON d.event_id=o.alert_event_id
        WHERE d.request_id=?
        """,
        String.class,
        requestId);
  }

  private void expire(String id) {
    jdbc.update(
        "UPDATE outbox_event SET lease_until=? WHERE event_id=?",
        Timestamp.from(Instant.now().minusSeconds(60)),
        id);
  }

  private State state(String id) {
    return jdbc.queryForObject(
        """
        SELECT status,claim_token,attempts,send_attempts FROM outbox_event WHERE event_id=?
        """,
        (row, index) -> new State(row.getString(1), row.getString(2), row.getInt(3), row.getInt(4)),
        id);
  }

  private String service() {
    return "outbox-test-" + UUID.randomUUID();
  }

  private static void await(CountDownLatch latch) throws InterruptedException {
    if (!latch.await(10, TimeUnit.SECONDS))
      throw new IllegalStateException("Timed out at test latch");
  }

  private record State(String status, String token, int failures, int sends) {}

  private static final class SimulatedProcessExit extends Error {}
}
