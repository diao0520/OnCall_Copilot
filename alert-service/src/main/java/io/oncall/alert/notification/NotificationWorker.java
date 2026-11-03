package io.oncall.alert.notification;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@ConditionalOnProperty(name = "oncall.notification.enabled", havingValue = "true")
public class NotificationWorker {
  private static final Logger LOG = LoggerFactory.getLogger(NotificationWorker.class);
  private final JdbcTemplate jdbc;
  private final NotificationSender sender;
  private final NotificationProperties properties;
  private final TransactionTemplate transaction;

  public NotificationWorker(
      JdbcTemplate jdbc,
      NotificationSender sender,
      NotificationProperties properties,
      PlatformTransactionManager manager) {
    this.jdbc = jdbc;
    this.sender = sender;
    this.properties = properties;
    transaction = new TransactionTemplate(manager);
  }

  private record Claim(String id, String token, String message) {}

  @Scheduled(fixedDelayString = "${oncall.notification.worker-delay-ms:500}")
  public void scheduled() {
    try {
      dispatch();
    } catch (Exception e) {
      LOG.warn("通知调度失败 type={}", e.getClass().getSimpleName());
    }
  }

  public void dispatch() {
    Claim claim = transaction.execute(tx -> claim());
    if (claim == null) return;
    NotificationSender.Result result;
    try {
      result = sender.send(claim.message());
    } catch (Exception e) {
      result =
          new NotificationSender.Result(
              NotificationSender.Outcome.DELIVERY_UNCERTAIN, "DELIVERY_UNCERTAIN");
    }
    finish(claim, result);
  }

  private Claim claim() {
    Instant now = jdbc.queryForObject("SELECT CURRENT_TIMESTAMP(6)", Timestamp.class).toInstant();
    jdbc.update(
        "UPDATE notification_task SET status='DELIVERY_UNCERTAIN',last_error='LEASE_EXPIRED',claim_token=NULL WHERE status='CLAIMED' AND lease_until<?",
        Timestamp.from(now));
    var gate =
        jdbc.queryForObject(
            "SELECT next_allowed_at FROM notification_channel_gate WHERE channel='WECOM' FOR UPDATE",
            Timestamp.class);
    if (gate != null && gate.toInstant().isAfter(now)) return null;
    var rows =
        jdbc.queryForList(
            "SELECT id,message_text FROM notification_task WHERE status='PENDING' AND (attempts=0 OR next_attempt_at<=?) ORDER BY created_at,id LIMIT 1 FOR UPDATE",
            Timestamp.from(now));
    if (rows.isEmpty()) return null;
    String id = (String) rows.getFirst().get("id"), token = UUID.randomUUID().toString();
    jdbc.update(
        "UPDATE notification_task SET status='CLAIMED',attempts=attempts+1,claim_token=?,lease_until=? WHERE id=?",
        token,
        Timestamp.from(now.plusSeconds(properties.leaseSeconds())),
        id);
    jdbc.update(
        "UPDATE notification_channel_gate SET next_allowed_at=? WHERE channel='WECOM'",
        Timestamp.from(now.plusSeconds(properties.minIntervalSeconds())));
    return new Claim(id, token, (String) rows.getFirst().get("message_text"));
  }

  private void finish(Claim claim, NotificationSender.Result result) {
    transaction.executeWithoutResult(
        tx -> {
          var rows =
              jdbc.queryForList(
                  "SELECT attempts FROM notification_task WHERE id=? AND status='CLAIMED' AND claim_token=? FOR UPDATE",
                  claim.id(),
                  claim.token());
          if (rows.isEmpty()) return;
          int attempts = ((Number) rows.getFirst().get("attempts")).intValue();
          String status =
              switch (result.outcome()) {
                case SENT -> "SENT";
                case DELIVERY_UNCERTAIN -> "DELIVERY_UNCERTAIN";
                case RETRYABLE_FAILURE -> attempts >= 5 ? "DLQ" : "PENDING";
              };
          String safeCode =
              result.code() != null && result.code().matches("[A-Z0-9_]{1,60}")
                  ? result.code()
                  : "DELIVERY_FAILED";
          jdbc.update(
              "UPDATE notification_task SET status=?,next_attempt_at=?,sent_at=?,last_error=?,claim_token=NULL,lease_until=NULL WHERE id=? AND claim_token=?",
              status,
              Timestamp.from(Instant.now().plusSeconds(Math.min(300, 1L << attempts))),
              status.equals("SENT") ? Timestamp.from(Instant.now()) : null,
              status.equals("SENT") ? null : safeCode,
              claim.id(),
              claim.token());
        });
  }
}
