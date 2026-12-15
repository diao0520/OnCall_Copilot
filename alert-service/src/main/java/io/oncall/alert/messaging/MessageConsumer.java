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

import io.oncall.alert.incident.IncidentAggregator;
import io.oncall.alert.incident.IncidentRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.oncall.alert.platform.TraceContext;
import io.oncall.alert.platform.CapacityStages;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class MessageConsumer {
  private static final Logger LOG = LoggerFactory.getLogger(MessageConsumer.class);

  public enum Result {
    PROCESSED,
    DUPLICATE,
    QUARANTINED
  }

  private final AlertOutbox storage;
  private final io.micrometer.core.instrument.MeterRegistry meters;
  private final IncidentAggregator aggregator;
  private final ObjectMapper mapper;
  private final MessagingProperties properties;
  private final TransactionTemplate transaction;
  private final IncidentRepository incidents;

  public MessageConsumer(
      IncidentRepository incidents,
      AlertOutbox storage,
      IncidentAggregator aggregator,
      ObjectMapper mapper,
      MessagingProperties properties,
      PlatformTransactionManager manager,
      io.micrometer.core.instrument.MeterRegistry meters) {
    this.incidents = incidents;
    this.storage = storage;
    this.meters = meters;
    this.aggregator = aggregator;
    this.mapper = mapper;
    this.properties = properties;
    this.transaction = new TransactionTemplate(manager);
    this.transaction.setIsolationLevel(
        org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
    this.transaction.setTimeout(properties.consumeTimeoutSeconds());
  }

  public Result consume(MessageEnvelope envelope) {
    String eventId = envelope == null ? null : envelope.eventId();
    long started = System.nanoTime();
    CapacityStages.mark(eventId, "consume", 0);
    CapacityStages.begin(eventId);
    Result result;
    Instant[] received = new Instant[1];
    try {
      result =
          transaction.execute(
              tx -> {
                CapacityStages.elapsed("tx_begin", started);
                if (CapacityStages.enabled()
                    && eventId != null
                    && eventId.matches("[a-fA-F0-9-]{36}")) {
                  Long connectionId = storage.connectionId();
                  org.slf4j.LoggerFactory.getLogger(MessageConsumer.class)
                      .info("CAP_TX {} {} {}", eventId, connectionId, System.currentTimeMillis());
                }
                boolean mysql = incidents.enterAggregation(properties.consumeTimeoutSeconds());
                long held = System.nanoTime();
                if (!valid(envelope)) {
                  quarantineInside(bytes(envelope), "INVALID_SCHEMA", null, mysql);
                  return Result.QUARANTINED;
                }
                long phase = System.nanoTime();
                var routing = storage.routing(envelope.eventId());
                CapacityStages.elapsed("identity", phase);
                if (routing == null || !envelope.aggregateId().equals(routing.alertId())) {
                  quarantineInside(
                      bytes(envelope),
                      routing == null ? "UNKNOWN_EVENT" : "PAYLOAD_MISMATCH",
                      null,
                      mysql);
                  return Result.QUARANTINED;
                }
                try (var context = TraceContext.open(routing.traceId())) {
                  if (mysql) {
                    var event = routing;
                    incidents.lockAggregationGroup(
                        event.group(), event.environment(), event.cluster(), event.legacy());
                    held = System.nanoTime();
                  }
                  phase = System.nanoTime();
                  boolean duplicate =
                      storage.processed(properties.consumerGroup(), envelope.eventId());
                  CapacityStages.elapsed("dedup", phase);
                  if (duplicate) return Result.DUPLICATE;
                  received[0] = routing.receivedAt();
                  phase = System.nanoTime();
                  if (mysql) aggregator.consumeWithPolicyLock(envelope.aggregateId());
                  else aggregator.consume(envelope.aggregateId());
                  CapacityStages.elapsed("aggregate", phase);
                  phase = System.nanoTime();
                  storage.markProcessed(
                      envelope.eventId(), properties.consumerGroup(), Instant.now());
                  CapacityStages.elapsed("processed_write", phase);
                  CapacityStages.mark(eventId, "processed", System.nanoTime() - started);
                  if (CapacityStages.enabled()) {
                    long lockAcquired = held;
                    org.springframework.transaction.support.TransactionSynchronizationManager
                        .registerSynchronization(
                            new org.springframework.transaction.support
                                .TransactionSynchronization() {
                              private long before;

                              @Override
                              public void beforeCommit(boolean readOnly) {
                                before = System.nanoTime();
                                CapacityStages.elapsed("lock_held_precommit", lockAcquired);
                              }

                              @Override
                              public void afterCommit() {
                                CapacityStages.elapsed("commit_return", before);
                              }
                            });
                  }
                  if (LOG.isDebugEnabled() && TraceContext.currentId() != null)
                    logAggregationOnCommit(envelope.eventId(), TraceContext.currentId());
                  return Result.PROCESSED;
                }
              });
    } catch (RuntimeException failure) {
      meters.counter("oncall.mq.consume.failure", "reason", "retry").increment();
      meters.counter("oncall.mq.consume.attempts", "outcome", "retry").increment();
      throw failure;
    } finally {
      CapacityStages.end();
      meters
          .timer("oncall.mq.consume.latency")
          .record(System.nanoTime() - started, java.util.concurrent.TimeUnit.NANOSECONDS);
    }
    meters
        .counter(
            "oncall.mq.consume.attempts",
            "outcome",
            result.name().toLowerCase(java.util.Locale.ROOT))
        .increment();
    if (result == Result.QUARANTINED)
      meters.counter("oncall.mq.consume.failure", "reason", "quarantined").increment();
    if (result == Result.PROCESSED) {
      CapacityStages.mark(eventId, "commit", System.nanoTime() - started);
      var latency = java.time.Duration.between(received[0], Instant.now());
      if (!latency.isNegative())
        meters.timer("oncall.incident.aggregation.latency").record(latency);
    }
    return result;
  }

  private void logAggregationOnCommit(String eventId, String traceId) {
    org.springframework.transaction.support.TransactionSynchronizationManager
        .registerSynchronization(
            new org.springframework.transaction.support.TransactionSynchronization() {
              @Override
              public void afterCommit() {
                try (var context = TraceContext.open(traceId)) {
                  LOG.debug("告警聚合已提交 eventId={}", eventId);
                }
              }
            });
  }

  public void quarantine(byte[] payload, String reason, String brokerMessageId) {
    long started = System.nanoTime();
    try {
      transaction.executeWithoutResult(
          tx -> {
            boolean mysql = incidents.enterAggregation(properties.consumeTimeoutSeconds());
            quarantineInside(payload, reason, brokerMessageId, mysql);
          });
      meters.counter("oncall.mq.consume.attempts", "outcome", "quarantined").increment();
      meters.counter("oncall.mq.consume.failure", "reason", "quarantined").increment();
    } catch (RuntimeException failure) {
      meters.counter("oncall.mq.consume.attempts", "outcome", "retry").increment();
      meters.counter("oncall.mq.consume.failure", "reason", "retry").increment();
      throw failure;
    } finally {
      meters
          .timer("oncall.mq.consume.latency")
          .record(System.nanoTime() - started, java.util.concurrent.TimeUnit.NANOSECONDS);
    }
  }

  private void quarantineInside(byte[] body, String reason, String brokerId, boolean mysql) {
    String hash = hashBytes(body);
    if (mysql) incidents.lockQuarantine(hash);
    if (storage.quarantined(properties.consumerGroup(), hash)) return;
    String safeReason =
        java.util.Set.of(
                    "INVALID_SCHEMA",
                    "UNKNOWN_EVENT",
                    "PAYLOAD_MISMATCH",
                    "INVALID_JSON",
                    "PAYLOAD_TOO_LARGE")
                .contains(reason)
            ? reason
            : "INVALID_SCHEMA";
    String safeBroker =
        brokerId != null && brokerId.matches("[A-Za-z0-9_-]{1,128}") ? brokerId : null;
    storage.recordQuarantine(properties.consumerGroup(), hash, safeReason, safeBroker, body.length);
  }

  private String hashBytes(byte[] body) {
    try {
      return java.util.HexFormat.of()
          .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(body));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private byte[] bytes(MessageEnvelope envelope) {
    try {
      return mapper.writeValueAsBytes(envelope);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }

  private boolean valid(MessageEnvelope e) {
    return e != null
        && uuid(e.eventId())
        && uuid(e.aggregateId())
        && e.schemaVersion() == 1
        && e.aggregateVersion() == 1
        && "ALERT_RECEIVED".equals(e.eventType())
        && "ALERT".equals(e.aggregateType())
        && "alert-service".equals(e.producer())
        && e.occurredAt() != null;
  }

  private boolean uuid(String value) {
    return value != null && value.matches("[a-fA-F0-9]{8}-(?:[a-fA-F0-9]{4}-){3}[a-fA-F0-9]{12}");
  }
}
