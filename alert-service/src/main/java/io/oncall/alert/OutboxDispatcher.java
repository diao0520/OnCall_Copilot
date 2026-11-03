package io.oncall.alert;

import io.oncall.alert.messaging.*;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.slf4j.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class OutboxDispatcher {
  private static final Logger LOG = LoggerFactory.getLogger(OutboxDispatcher.class);
  private final JdbcTemplate jdbc;
  private final MessageTransport transport;
  private final TransactionTemplate transaction;
  private final OnCallProperties properties;
  private final MessagingProperties messaging;

  private record Claimed(String id, String token, MessageEnvelope event) {}

  public OutboxDispatcher(
      JdbcTemplate jdbc,
      MessageTransport transport,
      PlatformTransactionManager manager,
      OnCallProperties properties,
      MessagingProperties messaging) {
    this.jdbc = jdbc;
    this.transport = transport;
    this.transaction = new TransactionTemplate(manager);
    this.properties = properties;
    this.messaging = messaging;
  }

  @Scheduled(fixedDelayString = "${oncall.worker-delay-ms:500}")
  public void scheduled() {
    if (properties.workerEnabled())
      try {
        dispatch();
      } catch (Exception e) {
        LOG.error("Outbox调度失败 type={}", e.getClass().getSimpleName());
      }
  }

  public void dispatch() {
    var ids =
        jdbc.queryForList(
            "SELECT id FROM outbox_event WHERE (status='PENDING' AND (attempts=0 OR next_attempt_at<=?)) OR (status='PUBLISHING' AND lease_until<?) ORDER BY created_at,id LIMIT 100",
            String.class,
            Timestamp.from(Instant.now()),
            Timestamp.from(Instant.now()));
    for (String id : ids) {
      Claimed claimed = transaction.execute(tx -> claim(id));
      if (claimed == null) continue;
      try {
        transport.publish(claimed.event());
        jdbc.update(
            "UPDATE outbox_event SET status='PUBLISHED',published_at=?,last_error=NULL,claim_token=NULL,lease_until=NULL WHERE id=? AND status='PUBLISHING' AND claim_token=?",
            Timestamp.from(Instant.now()),
            id,
            claimed.token());
      } catch (Exception e) {
        failure(claimed, e);
      }
    }
  }

  private Claimed claim(String id) {
    var rows = jdbc.queryForList("SELECT * FROM outbox_event WHERE id=? FOR UPDATE", id);
    if (rows.isEmpty()) return null;
    var row = rows.getFirst();
    String state = (String) row.get("status");
    Instant now = Instant.now();
    boolean pending =
        state.equals("PENDING")
            && (((Number) row.get("attempts")).intValue() == 0
                || !((Timestamp) row.get("next_attempt_at")).toInstant().isAfter(now));
    boolean expired =
        state.equals("PUBLISHING")
            && row.get("lease_until") != null
            && ((Timestamp) row.get("lease_until")).toInstant().isBefore(now);
    if (!pending && !expired) return null;
    String token = UUID.randomUUID().toString();
    jdbc.update(
        "UPDATE outbox_event SET status='PUBLISHING',claim_token=?,lease_until=?,send_attempts=send_attempts+1 WHERE id=?",
        token,
        Timestamp.from(now.plusSeconds(messaging.leaseSeconds())),
        id);
    var event =
        new MessageEnvelope(
            (String) row.get("event_id"),
            "ALERT_RECEIVED",
            1,
            "ALERT",
            (String) row.get("alert_event_id"),
            1,
            ((Timestamp) row.get("created_at")).toInstant(),
            "alert-service");
    return new Claimed(id, token, event);
  }

  private void failure(Claimed claimed, Exception error) {
    LOG.warn("Outbox发布失败 id={} type={}", claimed.id(), error.getClass().getSimpleName());
    transaction.executeWithoutResult(
        tx -> {
          var rows =
              jdbc.queryForList(
                  "SELECT attempts FROM outbox_event WHERE id=? AND status='PUBLISHING' AND claim_token=? FOR UPDATE",
                  claimed.id(),
                  claimed.token());
          if (rows.isEmpty()) return;
          int attempts = ((Number) rows.getFirst().get("attempts")).intValue() + 1;
          jdbc.update(
              "UPDATE outbox_event SET attempts=?,status=?,next_attempt_at=?,last_error=?,claim_token=NULL,lease_until=NULL WHERE id=? AND claim_token=?",
              attempts,
              attempts >= messaging.maxAttempts() ? "DLQ" : "PENDING",
              Timestamp.from(Instant.now().plusSeconds(Math.min(60, 1L << attempts))),
              error.getClass().getSimpleName(),
              claimed.id(),
              claimed.token());
        });
  }
}
