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
package io.oncall.alert.notification.internal;

import io.oncall.alert.policy.NotificationPolicy;
import io.oncall.alert.policy.NotificationStatus;
import io.oncall.alert.policy.NotificationPolicy.TaskState;
import io.oncall.alert.notification.NotificationTasks.Task;
import io.oncall.alert.platform.SqlDialect;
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
            "INSERT INTO notification_task(id,incident_id,kind,status,message_text,next_attempt_at,created_at,trace_id) VALUES(?,?,'INCIDENT_CREATED',?,?,?,?,?)",
            id,
            incidentId,
            NotificationStatus.PENDING.name(),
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
            "INSERT INTO notification_task(id,incident_id,kind,status,message_text,next_attempt_at,created_at) VALUES(?,?,?,?,?,?,?)",
            id,
            incidentId,
            kind,
            NotificationStatus.PENDING.name(),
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

  public boolean retry(String id, Instant now) {
    return queries
            .getJdbcOperations()
            .update(
                "UPDATE notification_task SET status=?,attempts=0,last_error=NULL,next_attempt_at=? WHERE id=? AND status=?",
                NotificationStatus.PENDING.name(),
                Timestamp.from(now),
                id,
                NotificationStatus.DLQ.name())
        == 1;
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
            "UPDATE notification_task SET status=?,last_error='LEASE_EXPIRED',claim_token=NULL WHERE status=? AND lease_until<?",
            NotificationStatus.DELIVERY_UNCERTAIN.name(),
            NotificationStatus.CLAIMED.name(),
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
        SET paused=:paused,version=version+1,updated_by=:actor,updated_at=%s
        WHERE channel='WECOM' AND version=:expectedVersion
        """
                .formatted(SqlDialect.CURRENT_TIMESTAMP),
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
                + " WHERE status=? AND (attempts=0 OR next_attempt_at<=?)"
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
            NotificationStatus.PENDING.name(),
            Timestamp.from(now),
            limit);
  }

  public boolean claim(String id, String token, Instant leaseUntil) {
    return queries
            .getJdbcOperations()
            .update(
                "UPDATE notification_task SET status=?,attempts=attempts+1,claim_token=?,lease_until=? WHERE id=? AND status=?",
                NotificationStatus.CLAIMED.name(),
                token,
                Timestamp.from(leaseUntil),
                id,
                NotificationStatus.PENDING.name())
        == 1;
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
                "SELECT attempts FROM notification_task WHERE id=? AND status=? AND claim_token=? FOR UPDATE",
                Integer.class,
                id,
                NotificationStatus.CLAIMED.name(),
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
    if (!NotificationStatus.CLAIMED.permitsTransition(status))
      throw new IllegalArgumentException("Invalid notification delivery result: " + status);
    queries
        .getJdbcOperations()
        .update(
            "UPDATE notification_task SET status=?,next_attempt_at=?,sent_at=?,last_error=?,claim_token=NULL,lease_until=NULL WHERE id=? AND status=? AND claim_token=?",
            status.name(),
            Timestamp.from(nextAttempt),
            sentAt == null ? null : Timestamp.from(sentAt),
            error,
            id,
            NotificationStatus.CLAIMED.name(),
            token);
  }
}
