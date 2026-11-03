package io.oncall.alert;

import io.oncall.alert.notification.NotificationTasks;
import io.oncall.common.BusinessException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReliabilityActions {
  private final JdbcTemplate jdbc;
  private final NotificationTasks notifications;

  public ReliabilityActions(JdbcTemplate jdbc, NotificationTasks notifications) {
    this.jdbc = jdbc;
    this.notifications = notifications;
  }

  @Transactional
  public void replayOutbox(String id, String actor, String reason) {
    var rows =
        jdbc.queryForList(
            "SELECT status FROM outbox_event WHERE id=? FOR UPDATE", String.class, id);
    if (rows.isEmpty()) throw new BusinessException(404, "OUTBOX_NOT_FOUND", "发布记录不存在");
    if (!rows.getFirst().equals("DLQ"))
      throw new BusinessException(409, "REPLAY_NOT_ALLOWED", "仅发布死信允许重放");
    jdbc.update(
        "UPDATE outbox_event SET status='PENDING',attempts=0,next_attempt_at=?,last_error=NULL,claim_token=NULL,lease_until=NULL WHERE id=?",
        Timestamp.from(Instant.now()),
        id);
    audit(actor, "OUTBOX_REPLAY", id, reason);
  }

  @Transactional
  public void retryNotification(String id, String actor, String reason) {
    notifications.retry(id);
    audit(actor, "NOTIFICATION_RETRY", id, reason);
  }

  private void audit(String actor, String action, String id, String reason) {
    jdbc.update(
        "INSERT INTO reliability_audit(id,actor_id,action,target_id,reason,created_at) VALUES(?,?,?,?,?,?)",
        UUID.randomUUID().toString(),
        actor,
        action,
        id,
        reason,
        Timestamp.from(Instant.now()));
  }
}
