package io.oncall.alert.notification;

import io.oncall.common.BusinessException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NotificationTasks {
  private final JdbcTemplate jdbc;

  public NotificationTasks(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void enqueue(String incidentId) {
    if (!jdbc.queryForList(
            "SELECT id FROM notification_task WHERE incident_id=? AND kind='INCIDENT_CREATED'",
            String.class,
            incidentId)
        .isEmpty()) return;
    var incident =
        jdbc.queryForMap(
            "SELECT id,title,severity,service,environment FROM incident WHERE id=?", incidentId);
    String message =
        "[OnCall "
            + incident.get("severity")
            + "] "
            + incident.get("title")
            + "\n服务："
            + incident.get("service")
            + "；环境："
            + incident.get("environment")
            + "\n事件："
            + incidentId
            + "\n请前往事件工作台确认和排查。";
    message = boundedMessage(message);
    try {
      jdbc.update(
          "INSERT INTO notification_task(id,incident_id,kind,status,message_text,next_attempt_at,created_at) VALUES(?,?,'INCIDENT_CREATED','PENDING',?,?,?)",
          UUID.randomUUID().toString(),
          incidentId,
          message,
          Timestamp.from(Instant.now()),
          Timestamp.from(Instant.now()));
    } catch (DuplicateKeyException e) {
      /* The unique business key resolves concurrent duplicate enqueue. */
    }
  }

  private String boundedMessage(String value) {
    StringBuilder result = new StringBuilder();
    int bytes = 0;
    for (int point : value.codePoints().toArray()) {
      String text = new String(Character.toChars(point));
      int size = text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
      if (bytes + size > 1800) break;
      result.append(text);
      bytes += size;
    }
    return result.toString();
  }

  public record Task(
      String id,
      String incidentId,
      String kind,
      String status,
      int attempts,
      Instant nextAttemptAt,
      Instant sentAt,
      String lastError) {}

  public List<Task> queryTasks() {
    return List.copyOf(
        jdbc.query(
            "SELECT * FROM notification_task ORDER BY created_at DESC,id LIMIT 100",
            (r, n) ->
                new Task(
                    r.getString("id"),
                    r.getString("incident_id"),
                    r.getString("kind"),
                    r.getString("status"),
                    r.getInt("attempts"),
                    r.getTimestamp("next_attempt_at").toInstant(),
                    r.getTimestamp("sent_at") == null
                        ? null
                        : r.getTimestamp("sent_at").toInstant(),
                    r.getString("last_error"))));
  }

  @Transactional
  public void retry(String id) {
    var rows =
        jdbc.queryForList(
            "SELECT status FROM notification_task WHERE id=? FOR UPDATE", String.class, id);
    if (rows.isEmpty()) throw new BusinessException(404, "NOTIFICATION_NOT_FOUND", "通知任务不存在");
    if (!rows.getFirst().equals("DLQ"))
      throw new BusinessException(409, "NOTIFICATION_RETRY_REJECTED", "仅明确失败的死信可重试；送达不确定任务需人工核对");
    jdbc.update(
        "UPDATE notification_task SET status='PENDING',attempts=0,last_error=NULL,next_attempt_at=? WHERE id=?",
        Timestamp.from(Instant.now()),
        id);
  }
}
