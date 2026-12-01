package io.oncall.alert.notification.internal;

import io.oncall.alert.notification.NotificationPolicy.TaskState;
import io.oncall.alert.notification.NotificationTasks.Task;
import io.oncall.alert.platform.SqlDialect;
import io.oncall.alert.policy.NotificationStatus;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class NoticeDeliveryRepository {
  private final NamedParameterJdbcTemplate queries;

  public NoticeDeliveryRepository(JdbcTemplate jdbc) {
    this.queries = new NamedParameterJdbcTemplate(jdbc);
  }

  public record IncidentMessage(
      String title,
      String severity,
      String service,
      String environment,
      String ownerId,
      String ownerTeam) {}

  public record ChannelGate(Instant nextAllowed, boolean paused) {}

  public record ChannelSettings(
      String channel, boolean paused, long version, String updatedBy, Instant updatedAt) {}

  public record PendingDelivery(TaskState state, String message, String traceId) {}

  public boolean hasCreationNotice(String incidentId) {
    return !queries
        .getJdbcOperations()
        .queryForList(
            "SELECT id FROM notification_task WHERE incident_id=? AND kind='INCIDENT_CREATED'",
            String.class,
            incidentId)
        .isEmpty();
  }

  public IncidentMessage incidentMessage(String incidentId) {
    return queries
        .getJdbcOperations()
        .queryForObject(
            "SELECT title,severity,service,environment,owner_id,owner_team FROM incident WHERE id=?",
            (row, index) ->
                new IncidentMessage(
                    row.getString("title"),
                    row.getString("severity"),
                    row.getString("service"),
                    row.getString("environment"),
                    row.getString("owner_id"),
                    row.getString("owner_team")),
            incidentId);
  }

  public void insertCreation(
      String id,
      String incidentId,
      String message,
      Instant nextAttempt,
      Instant createdAt,
      String traceId) {
    queries
        .getJdbcOperations()
        .update(
            "INSERT INTO notification_task(id,incident_id,kind,status,message_text,next_attempt_at,created_at,trace_id) VALUES(?,?,'INCIDENT_CREATED','PENDING',?,?,?,?)",
            id,
            incidentId,
            message,
            Timestamp.from(nextAttempt),
            Timestamp.from(createdAt),
            traceId);
  }

  public void insertEscalation(
      String id, String incidentId, String kind, String message, Instant now) {
    Timestamp ts = Timestamp.from(now);
    queries
        .getJdbcOperations()
        .update(
            "INSERT INTO notification_task(id,incident_id,kind,status,message_text,next_attempt_at,created_at) VALUES(?,?,?,'PENDING',?,?,?)",
            id,
            incidentId,
            kind,
            message,
            ts,
            ts);
  }

  public boolean transition(
      String id, NotificationStatus expected, NotificationStatus next, String failureReason) {
    return queries
            .getJdbcOperations()
            .update(
                "UPDATE notification_task SET status=?,last_error=? WHERE id=? AND status=?",
                next.name(),
                failureReason,
                id,
                expected.name())
        == 1;
  }

  public List<Task> recent() {
    return List.copyOf(
        queries
            .getJdbcOperations()
            .query(
                "SELECT * FROM notification_task ORDER BY created_at DESC,id LIMIT 100",
                (row, index) -> {
                  Timestamp sent = row.getTimestamp("sent_at");
                  return new Task(
                      row.getString("id"),
                      row.getString("incident_id"),
                      row.getString("kind"),
                      row.getString("status"),
                      row.getInt("attempts"),
                      row.getTimestamp("next_attempt_at").toInstant(),
                      sent == null ? null : sent.toInstant(),
                      row.getString("last_error"));
                }));
  }

  public String lockedStatus(String id) {
    var rows =
        queries
            .getJdbcOperations()
            .queryForList(
                "SELECT status FROM notification_task WHERE id=? FOR UPDATE", String.class, id);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  public void retry(String id, Instant now) {
    queries
        .getJdbcOperations()
        .update(
            "UPDATE notification_task SET status='PENDING',attempts=0,last_error=NULL,next_attempt_at=? WHERE id=?",
            Timestamp.from(now),
            id);
  }

  public Long connectionId() {
    return queries.getJdbcOperations().queryForObject(SqlDialect.CONNECTION_ID_QUERY, Long.class);
  }

  public Instant databaseNow() {
    return SqlDialect.databaseNow(queries.getJdbcTemplate());
  }

  public void expireClaims(Instant now) {
    queries
        .getJdbcOperations()
        .update(
            "UPDATE notification_task SET status='DELIVERY_UNCERTAIN',last_error='LEASE_EXPIRED',claim_token=NULL WHERE status='CLAIMED' AND lease_until<?",
            Timestamp.from(now));
  }

  public ChannelSettings channelSettings() {
    return queries.queryForObject(
        """
        SELECT channel,paused,version,updated_by,updated_at
          FROM notification_channel_gate WHERE channel='WECOM'
        """,
        Map.of(),
        (row, index) -> {
          var updated = row.getTimestamp("updated_at");
          return new ChannelSettings(
              row.getString("channel"),
              row.getBoolean("paused"),
              row.getLong("version"),
              row.getString("updated_by"),
              updated == null ? null : updated.toInstant());
        });
  }

  public boolean changeChannel(boolean paused, String actor, long expectedVersion) {
    var parameters =
        new MapSqlParameterSource()
            .addValue("paused", paused)
            .addValue("actor", actor)
            .addValue("expectedVersion", expectedVersion);
    return queries.update(
            """
        UPDATE notification_channel_gate
        SET paused=:paused,version=version+1,updated_by=:actor,updated_at=CURRENT_TIMESTAMP
        WHERE channel='WECOM' AND version=:expectedVersion
        """,
            parameters)
        == 1;
  }

  public ChannelGate lockChannel() {
    return queries
        .getJdbcOperations()
        .queryForObject(
            "SELECT next_allowed_at,paused FROM notification_channel_gate WHERE channel='WECOM' FOR UPDATE",
            (row, index) ->
                new ChannelGate(
                    row.getTimestamp("next_allowed_at").toInstant(), row.getBoolean("paused")));
  }

  public List<PendingDelivery> lockPending(Instant now, int limit) {
    return queries
        .getJdbcOperations()
        .query(
            "SELECT id,incident_id,kind,status,last_error,message_text,trace_id FROM notification_task"
                + " WHERE status='PENDING' AND (attempts=0 OR next_attempt_at<=?)"
                + " ORDER BY created_at,id LIMIT ? FOR UPDATE",
            (row, index) ->
                new PendingDelivery(
                    new TaskState(
                        row.getString("id"),
                        row.getString("incident_id"),
                        row.getString("kind"),
                        row.getString("status"),
                        row.getString("last_error")),
                    row.getString("message_text"),
                    row.getString("trace_id")),
            Timestamp.from(now),
            limit);
  }

  public void claim(String id, String token, Instant leaseUntil) {
    queries
        .getJdbcOperations()
        .update(
            "UPDATE notification_task SET status='CLAIMED',attempts=attempts+1,claim_token=?,lease_until=? WHERE id=?",
            token,
            Timestamp.from(leaseUntil),
            id);
  }

  public void reserveChannelUntil(Instant until) {
    queries
        .getJdbcOperations()
        .update(
            "UPDATE notification_channel_gate SET next_allowed_at=? WHERE channel='WECOM'",
            Timestamp.from(until));
  }

  public Integer claimedAttempts(String id, String token) {
    var rows =
        queries
            .getJdbcOperations()
            .queryForList(
                "SELECT attempts FROM notification_task WHERE id=? AND status='CLAIMED' AND claim_token=? FOR UPDATE",
                Integer.class,
                id,
                token);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  public void finish(
      String id,
      String token,
      NotificationStatus status,
      Instant nextAttempt,
      Instant sentAt,
      String error) {
    queries
        .getJdbcOperations()
        .update(
            "UPDATE notification_task SET status=?,next_attempt_at=?,sent_at=?,last_error=?,claim_token=NULL,lease_until=NULL WHERE id=? AND claim_token=?",
            status.name(),
            Timestamp.from(nextAttempt),
            sentAt == null ? null : Timestamp.from(sentAt),
            error,
            id,
            token);
  }
}
