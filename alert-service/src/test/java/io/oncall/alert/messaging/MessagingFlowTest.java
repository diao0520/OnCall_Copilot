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
package io.oncall.alert.messaging;

import io.oncall.alert.policy.NotificationPolicy;
import io.oncall.alert.reliability.OutboxDispatcher;
import io.oncall.alert.incident.IncidentAggregator;
import io.oncall.alert.incident.IncidentRepository;
import io.oncall.alert.ingest.AlertIngestion;
import io.oncall.alert.ingest.GenericAlert;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;

import io.micrometer.core.instrument.MeterRegistry;
import io.oncall.alert.platform.TraceContext;
import io.oncall.alert.notification.NotificationProperties;
import io.oncall.alert.notification.NotificationSender;
import io.oncall.alert.notification.NotificationWorker;
import io.oncall.alert.notification.internal.NoticeDeliveryRepository;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:messaging;MODE=MySQL;DB_CLOSE_DELAY=-1",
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
class MessagingFlowTest {
  @Autowired JdbcTemplate jdbc;
  @Autowired io.oncall.alert.incident.IncidentRepository incidents;
  @Autowired AlertOutbox alertOutbox;
  @Autowired PlatformTransactionManager transactions;
  @Autowired NotificationPolicy notificationPolicy;
  @Autowired AlertIngestion ingestion;
  @Autowired MessageConsumer consumer;
  @Autowired OutboxDispatcher dispatcher;
  @Autowired MeterRegistry meters;
  @SpyBean MessageTransport transport;
  @SpyBean IncidentAggregator aggregator;

  @BeforeEach
  void clearDatabase() {
    for (String table :
        List.of(
            "notification_task",
            "notification_channel_gate",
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
            "incident")) {
      jdbc.update("DELETE FROM " + table);
    }
  }

  @Test
  void durableTraceSurvivesTransportAndNotificationWithoutLeakingToCaller() throws Exception {
    var original = event();
    String traceId =
        jdbc.queryForObject(
            "SELECT trace_id FROM outbox_event WHERE event_id=?", String.class, original.eventId());
    assertThat(traceId).matches("[a-f0-9-]{36}");
    assertThat(
            mapper.readValue(mapper.writeValueAsBytes(original), MessageEnvelope.class).traceId())
        .isNull();
    var outgoing = new AtomicReference<MessageEnvelope>();
    doAnswer(
            call -> {
              outgoing.set(call.getArgument(0));
              return call.callRealMethod();
            })
        .when(transport)
        .publish(any(MessageEnvelope.class));
    try (var outer = TraceContext.open("worker-previous")) {
      dispatcher.dispatch();
      assertThat(outgoing.get().traceId()).isEqualTo(traceId);
      assertThat(
              mapper
                  .readValue(mapper.writeValueAsBytes(outgoing.get()), MessageEnvelope.class)
                  .traceId())
          .isEqualTo(traceId);
      assertThat(jdbc.queryForObject("SELECT trace_id FROM notification_task", String.class))
          .isEqualTo(traceId);
      assertThat(TraceContext.currentId()).isEqualTo("worker-previous");

      jdbc.update(
          "INSERT INTO notification_channel_gate(channel,next_allowed_at) VALUES('WECOM',?)",
          Timestamp.from(Instant.EPOCH.plusSeconds(1)));
      var sentTrace = new AtomicReference<String>();
      new NotificationWorker(
              new NoticeDeliveryRepository(jdbc),
              message -> {
                sentTrace.set(TraceContext.currentId());
                assertThat(message).doesNotContain(traceId);
                return new NotificationSender.Result(NotificationSender.Outcome.SENT, "OK");
              },
              new NotificationProperties(
                  true,
                  "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=test-key-0123456789abcdef",
                  2,
                  30,
                  5,
                  3),
              transactions,
              notificationPolicy)
          .dispatch();
      assertThat(sentTrace).hasValue(traceId);
      assertThat(TraceContext.currentId()).isEqualTo("worker-previous");
    }
    assertThat(TraceContext.currentId()).isNull();
  }

  @Test
  void registeredOutboxTraceTakesPrecedenceOverEnvelopeTrace() {
    var legacy = event();
    var changed =
        new MessageEnvelope(
            legacy.eventId(),
            legacy.eventType(),
            legacy.schemaVersion(),
            legacy.aggregateType(),
            legacy.aggregateId(),
            legacy.aggregateVersion(),
            legacy.occurredAt(),
            legacy.producer(),
            "unrelated-event");
    assertThat(consumer.consume(changed)).isEqualTo(MessageConsumer.Result.PROCESSED);
    assertThat(jdbc.queryForObject("SELECT trace_id FROM notification_task", String.class))
        .isEqualTo(jdbc.queryForObject("SELECT trace_id FROM outbox_event", String.class))
        .isNotEqualTo("unrelated-event");
  }

  @Test
  void unsupportedSchemaIsQuarantinedWithoutBusinessSideEffects() {
    MessageEnvelope valid = event();
    MessageEnvelope invalid =
        new MessageEnvelope(
            valid.eventId(),
            valid.eventType(),
            99,
            valid.aggregateType(),
            valid.aggregateId(),
            valid.aggregateVersion(),
            valid.occurredAt(),
            valid.producer());
    assertThat(consumer.consume(invalid)).isEqualTo(MessageConsumer.Result.QUARANTINED);
    assertThat(count("mq_quarantine")).isEqualTo(1);
    assertThat(count("incident")).isZero();
    assertThat(count("processed_event")).isZero();
  }

  @Test
  void unknownEventCannotUseConsumerToCreateIncident() {
    MessageEnvelope valid = event();
    MessageEnvelope unknown =
        new MessageEnvelope(
            UUID.randomUUID().toString(),
            valid.eventType(),
            1,
            valid.aggregateType(),
            valid.aggregateId(),
            1,
            valid.occurredAt(),
            valid.producer());
    assertThat(consumer.consume(unknown)).isEqualTo(MessageConsumer.Result.QUARANTINED);
    assertThat(count("incident")).isZero();
    assertThat(count("mq_quarantine")).isEqualTo(1);
  }

  @Test
  void changedAggregateIdCannotRetargetRegisteredEvent() {
    MessageEnvelope valid = event();
    MessageEnvelope changed =
        new MessageEnvelope(
            valid.eventId(),
            valid.eventType(),
            1,
            valid.aggregateType(),
            UUID.randomUUID().toString(),
            1,
            valid.occurredAt(),
            valid.producer());
    assertThat(consumer.consume(changed)).isEqualTo(MessageConsumer.Result.QUARANTINED);
    assertThat(count("incident")).isZero();
    assertThat(count("processed_event")).isZero();
  }

  @Test
  void replayOnlyCreatesOneLogicalSideEffect() {
    MessageEnvelope event = event();
    assertThat(consumer.consume(event)).isEqualTo(MessageConsumer.Result.PROCESSED);
    int timeline = count("incident_timeline");
    assertThat(consumer.consume(event)).isEqualTo(MessageConsumer.Result.DUPLICATE);
    assertThat(count("incident")).isEqualTo(1);
    assertThat(count("incident_alert_rel")).isEqualTo(1);
    assertThat(count("processed_event")).isEqualTo(1);
    assertThat(count("incident_timeline")).isEqualTo(timeline);
  }

  @Test
  void processedMarkerIsScopedToConsumerGroup() {
    MessageEnvelope event = event();
    jdbc.update(
        "INSERT INTO processed_event(event_id,consumer_group,processed_at) VALUES(?,'unrelated-consumer',CURRENT_TIMESTAMP)",
        event.eventId());
    assertThat(consumer.consume(event)).isEqualTo(MessageConsumer.Result.PROCESSED);
    assertThat(count("incident")).isEqualTo(1);
    assertThat(count("processed_event")).isEqualTo(2);
  }

  @Test
  void concurrentConsumersCommitOnlyOneIncidentAndMarker() throws Exception {
    MessageEnvelope event = event();
    var start = new CountDownLatch(1);
    try (var executor = Executors.newFixedThreadPool(2)) {
      var first =
          executor.submit(
              () -> {
                start.await();
                return consumer.consume(event);
              });
      var second =
          executor.submit(
              () -> {
                start.await();
                return consumer.consume(event);
              });
      start.countDown();
      assertThat(List.of(first.get(), second.get()))
          .containsExactlyInAnyOrder(
              MessageConsumer.Result.PROCESSED, MessageConsumer.Result.DUPLICATE);
    }
    assertThat(count("incident")).isEqualTo(1);
    assertThat(count("processed_event")).isEqualTo(1);
    assertThat(count("incident_alert_rel")).isEqualTo(1);
  }

  @Test
  void brokerFailureLeavesDurableIngressAndRetriableOutbox() throws Exception {
    event();
    doThrow(new IOException("controlled broker failure"))
        .when(transport)
        .publish(any(MessageEnvelope.class));
    dispatcher.dispatch();
    assertThat(count("alert_event")).isEqualTo(1);
    assertThat(count("alert_delivery")).isEqualTo(1);
    assertThat(status()).isEqualTo("PENDING");
    assertThat(jdbc.queryForObject("SELECT attempts FROM outbox_event", Integer.class))
        .isEqualTo(1);
    assertThat(count("incident")).isZero();
  }

  @Test
  void lostPublishAcknowledgementCanReplaySameEventWithoutDuplicatingEffects() throws Exception {
    MessageEnvelope original = event();
    var failures =
        meters
            .get("oncall.outbox.publish.attempts")
            .tags("outbox", "alert", "outcome", "failure")
            .counter();
    var successes =
        meters
            .get("oncall.outbox.publish.attempts")
            .tags("outbox", "alert", "outcome", "success")
            .counter();
    var initialFailures = failures.count();
    var initialSuccesses = successes.count();
    var sentId = new AtomicReference<String>();
    doAnswer(
            call -> {
              MessageEnvelope sent = call.getArgument(0);
              sentId.set(sent.eventId());
              consumer.consume(sent);
              throw new IOException("controlled lost broker acknowledgement");
            })
        .when(transport)
        .publish(any(MessageEnvelope.class));
    dispatcher.dispatch();
    assertThat(sentId.get()).isEqualTo(original.eventId());
    assertThat(failures.count() - initialFailures).isEqualTo(1);
    assertThat(successes.count()).isEqualTo(initialSuccesses);
    assertThat(status()).isEqualTo("PENDING");
    assertThat(count("processed_event")).isEqualTo(1);
    assertThat(count("incident")).isEqualTo(1);
    int timeline = count("incident_timeline");
    doCallRealMethod().when(transport).publish(any(MessageEnvelope.class));
    makeRetryDue();
    dispatcher.dispatch();
    assertThat(status()).isEqualTo("PUBLISHED");
    assertThat(count("processed_event")).isEqualTo(1);
    assertThat(count("incident")).isEqualTo(1);
    assertThat(count("incident_timeline")).isEqualTo(timeline);
    assertThat(failures.count() - initialFailures).isEqualTo(1);
    assertThat(successes.count() - initialSuccesses).isEqualTo(1);
  }

  @Test
  void failureAfterAggregationRollsBackConsumerMarkerAndAllBusinessWrites() {
    MessageEnvelope event = event();
    doAnswer(
            call -> {
              call.callRealMethod();
              throw new IllegalStateException("controlled post-aggregation rollback");
            })
        .when(aggregator)
        .consume(anyString());
    assertThatThrownBy(() -> consumer.consume(event)).isInstanceOf(IllegalStateException.class);
    assertThat(count("incident")).isZero();
    assertThat(count("incident_alert_rel")).isZero();
    assertThat(count("incident_timeline")).isZero();
    assertThat(count("alert_signal")).isZero();
    assertThat(count("processed_event")).isZero();
    assertThat(status()).isEqualTo("PENDING");
  }

  @Test
  void unexpiredLeaseCannotBeStolenButExpiredLeaseCanRecover() {
    event();
    jdbc.update(
        "UPDATE outbox_event SET status='PUBLISHING',claim_token=?,lease_until=?",
        UUID.randomUUID().toString(),
        Timestamp.from(Instant.now().plusSeconds(120)));
    dispatcher.dispatch();
    assertThat(status()).isEqualTo("PUBLISHING");
    assertThat(count("incident")).isZero();
    jdbc.update("UPDATE outbox_event SET lease_until=?", Timestamp.from(Instant.EPOCH));
    dispatcher.dispatch();
    assertThat(status()).isEqualTo("PUBLISHED");
    assertThat(count("incident")).isEqualTo(1);
  }

  @Test
  void exhaustedPublicationRetriesBecomeDlqWithoutFurtherSends() throws Exception {
    event();
    doThrow(new IOException("controlled permanent outage"))
        .when(transport)
        .publish(any(MessageEnvelope.class));
    for (int i = 0; i < 5; i++) {
      makeRetryDue();
      dispatcher.dispatch();
    }
    assertThat(status()).isEqualTo("DLQ");
    assertThat(jdbc.queryForObject("SELECT attempts FROM outbox_event", Integer.class))
        .isEqualTo(5);
    int sends = jdbc.queryForObject("SELECT send_attempts FROM outbox_event", Integer.class);
    makeRetryDue();
    dispatcher.dispatch();
    assertThat(jdbc.queryForObject("SELECT send_attempts FROM outbox_event", Integer.class))
        .isEqualTo(sends);
    assertThat(count("incident")).isZero();
  }

  @Test
  void repeatedPoisonPayloadIsQuarantinedOnceAndOnlyHashIsPersisted() {
    byte[] body = "{invalid schema with untrusted text}".getBytes(StandardCharsets.UTF_8);
    consumer.quarantine(body, "INVALID_SCHEMA", "broker-message-1");
    consumer.quarantine(body, "INVALID_SCHEMA", "broker-message-2");
    assertThat(count("mq_quarantine")).isEqualTo(1);
    assertThat(jdbc.queryForObject("SELECT message_key FROM mq_quarantine", String.class))
        .matches("[a-f0-9]{64}");
    assertThat(jdbc.queryForObject("SELECT payload_size FROM mq_quarantine", Integer.class))
        .isEqualTo(body.length);
    assertThat(count("incident")).isZero();
  }

  private MessageEnvelope event() {
    String token = UUID.randomUUID().toString();
    Instant now = Instant.now();
    var alert =
        new GenericAlert(
            token,
            "FIRING",
            "SEV2",
            "Messaging integration test",
            "MYSQL_POOL_EXHAUSTED",
            "order-service",
            "dev",
            "messaging-test",
            "default",
            "pod-1",
            now,
            now);
    ingestion.accept("generic-demo", UUID.randomUUID().toString(), alert, token);
    return jdbc.queryForObject(
        "SELECT event_id,alert_event_id,created_at FROM outbox_event WHERE alert_event_id=(SELECT id FROM alert_event WHERE source_event_id=?)",
        (row, n) ->
            new MessageEnvelope(
                row.getString("event_id"),
                "ALERT_RECEIVED",
                1,
                "ALERT",
                row.getString("alert_event_id"),
                1,
                row.getTimestamp("created_at").toInstant(),
                "alert-service"),
        token);
  }

  private void makeRetryDue() {
    jdbc.update("UPDATE outbox_event SET next_attempt_at=?", Timestamp.from(Instant.EPOCH));
  }

  private String status() {
    return jdbc.queryForObject("SELECT status FROM outbox_event", String.class);
  }

  private int count(String table) {
    return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
  }

  @Autowired com.fasterxml.jackson.databind.ObjectMapper mapper;
  @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;
  @Autowired MessagingProperties messagingProperties;

  @Test
  void renamedConsumerGroupCanRecordItsMarkerWithoutRepeatingBusinessEffects() {
    MessageEnvelope envelope = event();
    assertThat(consumer.consume(envelope)).isEqualTo(MessageConsumer.Result.PROCESSED);
    int timeline = count("incident_timeline");
    MessagingProperties p = messagingProperties;
    var nextProperties =
        new MessagingProperties(
            p.mode(),
            p.namesrv(),
            p.topic(),
            "renamed-incident-consumer",
            p.producerGroup(),
            true,
            p.sendTimeoutMs(),
            p.leaseSeconds(),
            p.maxAttempts(),
            p.consumeTimeoutSeconds());
    var next =
        new MessageConsumer(
            incidents, alertOutbox, aggregator, mapper, nextProperties, transactionManager, meters);
    assertThat(next.consume(envelope)).isEqualTo(MessageConsumer.Result.PROCESSED);
    assertThat(count("processed_event")).isEqualTo(2);
    assertThat(count("incident_alert_rel")).isEqualTo(1);
    assertThat(count("notification_task")).isEqualTo(1);
    assertThat(count("incident_timeline")).isEqualTo(timeline);
  }

  @Test
  void consumerDeadlineRollsBackBusinessAndMarker() {
    MessageEnvelope envelope = event();
    MessagingProperties p = messagingProperties;
    var timeoutProperties =
        new MessagingProperties(
            p.mode(),
            p.namesrv(),
            p.topic(),
            p.consumerGroup(),
            p.producerGroup(),
            true,
            p.sendTimeoutMs(),
            p.leaseSeconds(),
            p.maxAttempts(),
            1);
    var timed =
        new MessageConsumer(
            incidents,
            alertOutbox,
            aggregator,
            mapper,
            timeoutProperties,
            transactionManager,
            meters);
    doAnswer(
            call -> {
              call.callRealMethod();
              Thread.sleep(1200);
              return null;
            })
        .when(aggregator)
        .consume(anyString());
    assertThatThrownBy(() -> timed.consume(envelope))
        .isInstanceOf(org.springframework.transaction.TransactionTimedOutException.class);
    assertThat(count("processed_event")).isZero();
    assertThat(count("incident")).isZero();
    assertThat(count("notification_task")).isZero();
  }
}
