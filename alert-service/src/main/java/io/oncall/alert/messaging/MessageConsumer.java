package io.oncall.alert.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.oncall.alert.IncidentAggregator;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class MessageConsumer {
  public enum Result {
    PROCESSED,
    DUPLICATE,
    QUARANTINED
  }

  private final JdbcTemplate jdbc;
  private final IncidentAggregator aggregator;
  private final ObjectMapper mapper;
  private final MessagingProperties properties;
  private final TransactionTemplate transaction;

  public MessageConsumer(
      JdbcTemplate jdbc,
      IncidentAggregator aggregator,
      ObjectMapper mapper,
      MessagingProperties properties,
      PlatformTransactionManager manager) {
    this.jdbc = jdbc;
    this.aggregator = aggregator;
    this.mapper = mapper;
    this.properties = properties;
    this.transaction = new TransactionTemplate(manager);
    this.transaction.setTimeout(properties.consumeTimeoutSeconds());
  }

  public Result consume(MessageEnvelope envelope) {
    return transaction.execute(
        tx -> {
          lock();
          if (!valid(envelope)) {
            quarantineInside(bytes(envelope), "INVALID_SCHEMA", null);
            return Result.QUARANTINED;
          }
          var rows =
              jdbc.queryForList(
                  "SELECT alert_event_id FROM outbox_event WHERE event_id=?",
                  String.class,
                  envelope.eventId());
          if (rows.isEmpty() || !rows.getFirst().equals(envelope.aggregateId())) {
            quarantineInside(
                bytes(envelope), rows.isEmpty() ? "UNKNOWN_EVENT" : "PAYLOAD_MISMATCH", null);
            return Result.QUARANTINED;
          }
          if (!jdbc.queryForList(
                  "SELECT event_id FROM processed_event WHERE consumer_group=? AND event_id=?",
                  String.class,
                  properties.consumerGroup(),
                  envelope.eventId())
              .isEmpty()) return Result.DUPLICATE;
          aggregator.consume(envelope.aggregateId());
          jdbc.update(
              "INSERT INTO processed_event(event_id,consumer_group,processed_at) VALUES(?,?,?)",
              envelope.eventId(),
              properties.consumerGroup(),
              Timestamp.from(Instant.now()));
          return Result.PROCESSED;
        });
  }

  public void quarantine(byte[] payload, String reason, String brokerMessageId) {
    transaction.executeWithoutResult(
        tx -> {
          lock();
          quarantineInside(payload, reason, brokerMessageId);
        });
  }

  private void lock() {
    jdbc.execute(
        (org.springframework.jdbc.core.ConnectionCallback<Void>)
            connection -> {
              if ("MySQL".equalsIgnoreCase(connection.getMetaData().getDatabaseProductName())) {
                try (var statement = connection.createStatement()) {
                  statement.execute(
                      "SET SESSION innodb_lock_wait_timeout=" + properties.consumeTimeoutSeconds());
                }
              }
              return null;
            });
    jdbc.queryForObject("SELECT id FROM dispatcher_lock WHERE id=1 FOR UPDATE", Integer.class);
  }

  private void quarantineInside(byte[] body, String reason, String brokerId) {
    String hash = hashBytes(body);
    if (!jdbc.queryForList(
            "SELECT id FROM mq_quarantine WHERE consumer_group=? AND message_key=?",
            String.class,
            properties.consumerGroup(),
            hash)
        .isEmpty()) return;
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
    jdbc.update(
        "INSERT INTO mq_quarantine(id,consumer_group,message_key,reason,broker_message_id,payload_size,created_at) VALUES(?,?,?,?,?,?,?)",
        UUID.randomUUID().toString(),
        properties.consumerGroup(),
        hash,
        safeReason,
        safeBroker,
        body.length,
        Timestamp.from(Instant.now()));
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
