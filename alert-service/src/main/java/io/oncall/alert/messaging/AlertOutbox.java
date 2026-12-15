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

import io.oncall.alert.platform.TraceContext;
import io.oncall.alert.platform.SqlDialect;
import io.oncall.common.BusinessException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Repository
public class AlertOutbox {
  private static final Logger LOG = LoggerFactory.getLogger(AlertOutbox.class);
  private final JdbcTemplate jdbc;
  private final MessagingProperties messaging;
  private final TransactionTemplate transaction;
  private final TransactionTemplate claimTransaction;

  public AlertOutbox(
      JdbcTemplate jdbc, MessagingProperties messaging, PlatformTransactionManager manager) {
    this.jdbc = jdbc;
    this.messaging = messaging;
    this.transaction = new TransactionTemplate(manager);
    this.claimTransaction = new TransactionTemplate(manager);
    claimTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    claimTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    claimTransaction.setTimeout(5);
  }

  public record Claimed(String id, String token, MessageEnvelope event) {}

  @Transactional(propagation = Propagation.MANDATORY)
  public void enqueue(String alertEventId, Instant now, String traceId) {
    jdbc.update(
        "INSERT INTO outbox_event(id,event_id,alert_event_id,status,next_attempt_at,created_at,trace_id) VALUES(?,?,?,?,?,?,?)",
        UUID.randomUUID().toString(),
        UUID.randomUUID().toString(),
        alertEventId,
        OutboxStatus.PENDING.name(),
        Timestamp.from(now),
        Timestamp.from(now),
        TraceContext.validId(traceId));
  }

  public List<String> candidates(int limit) {
    return jdbc.queryForList(
        "SELECT id FROM outbox_event WHERE (status=? AND (attempts=0 OR next_attempt_at<=?)) OR (status=? AND lease_until<?) ORDER BY created_at,id LIMIT ?",
        String.class,
        OutboxStatus.PENDING.name(),
        Timestamp.from(Instant.now()),
        OutboxStatus.PUBLISHING.name(),
        Timestamp.from(Instant.now()),
        limit);
  }

  private static final String READY =
      "((status=? AND (attempts=0 OR next_attempt_at<="
          + SqlDialect.CURRENT_TIMESTAMP_MICROS
          + ")) OR (status=? AND lease_until<"
          + SqlDialect.CURRENT_TIMESTAMP_MICROS
          + "))";

  public record Wave(List<Claimed> events, Instant leaseUntil, long selectedNanos) {}

  public Wave claimWave(int limit) {
    return claimTransaction.execute(tx -> claimWaveWithinTransaction(limit));
  }

  private Wave claimWaveWithinTransaction(int limit) {
    long selectionStarted = System.nanoTime();
    var rows =
        jdbc.query(
            "SELECT id,event_id,alert_event_id,created_at,trace_id FROM outbox_event WHERE "
                + READY
                + " ORDER BY created_at,id LIMIT ?"
                + SqlDialect.FOR_UPDATE_SKIP_LOCKED,
            (row, index) ->
                new Claimed(
                    row.getString("id"),
                    null,
                    new MessageEnvelope(
                        row.getString("event_id"),
                        "ALERT_RECEIVED",
                        1,
                        "ALERT",
                        row.getString("alert_event_id"),
                        1,
                        row.getTimestamp("created_at").toInstant(),
                        "alert-service",
                        row.getString("trace_id"))),
            OutboxStatus.PENDING.name(),
            OutboxStatus.PUBLISHING.name(),
            limit);
    long selectedNanos = System.nanoTime() - selectionStarted;
    if (rows.isEmpty()) return new Wave(List.of(), Instant.EPOCH, selectedNanos);
    String token = UUID.randomUUID().toString();
    Instant leaseUntil = Instant.now().plusSeconds(messaging.leaseSeconds());
    var params = new ArrayList<Object>();
    params.add(OutboxStatus.PUBLISHING.name());
    params.add(token);
    params.add(Timestamp.from(leaseUntil));
    for (var row : rows) params.add(row.id());
    jdbc.update(
        "UPDATE outbox_event SET status=?,claim_token=?,lease_until=?,"
            + "send_attempts=send_attempts+1 WHERE id IN ("
            + String.join(",", Collections.nCopies(rows.size(), "?"))
            + ")",
        params.toArray());
    return new Wave(
        rows.stream().map(row -> new Claimed(row.id(), token, row.event())).toList(),
        leaseUntil,
        selectedNanos);
  }

  public int writePublished(Claimed claimed) {
    return jdbc.update(
        "UPDATE outbox_event SET status=?,published_at=?,last_error=NULL,claim_token=NULL,lease_until=NULL WHERE id=? AND status=? AND claim_token=?",
        OutboxStatus.PUBLISHED.name(),
        Timestamp.from(Instant.now()),
        claimed.id(),
        OutboxStatus.PUBLISHING.name(),
        claimed.token());
  }

  public String backlog() {
    try {
      return jdbc.queryForObject(
          """
          SELECT COUNT(CASE WHEN ready THEN 1 END),
                 COALESCE(%s/1000,0),
                 COUNT(CASE WHEN NOT ready AND status=? THEN 1 END),
                 COUNT(CASE WHEN COALESCE(ready,FALSE)=FALSE AND status=? THEN 1 END)
          FROM (SELECT status,created_at,
             %s ready
             FROM outbox_event WHERE status IN (?,?)) candidates
          """
              .formatted(
                  SqlDialect.elapsedMicros(
                      "MIN(CASE WHEN ready THEN created_at END)",
                      SqlDialect.CURRENT_TIMESTAMP_MICROS),
                  READY),
          (row, index) ->
              row.getLong(1) + "," + row.getLong(2) + "," + row.getLong(3) + "," + row.getLong(4),
          OutboxStatus.PENDING.name(),
          OutboxStatus.PUBLISHING.name(),
          OutboxStatus.PENDING.name(),
          OutboxStatus.PUBLISHING.name(),
          OutboxStatus.PENDING.name(),
          OutboxStatus.PUBLISHING.name());
    } catch (org.springframework.dao.DataAccessException failure) {
      return "-1,-1,-1,-1";
    }
  }

  public Claimed claim(String id) {
    return transaction.execute(tx -> claimWithinTransaction(id));
  }

  private Claimed claimWithinTransaction(String id) {
    var rows = jdbc.queryForList("SELECT * FROM outbox_event WHERE id=? FOR UPDATE", id);
    if (rows.isEmpty()) return null;
    var row = rows.getFirst();
    String state = (String) row.get("status");
    Instant now = Instant.now();
    boolean pending =
        OutboxStatus.PENDING.matches(state)
            && (((Number) row.get("attempts")).intValue() == 0
                || !((Timestamp) row.get("next_attempt_at")).toInstant().isAfter(now));
    boolean expired =
        OutboxStatus.PUBLISHING.matches(state)
            && row.get("lease_until") != null
            && ((Timestamp) row.get("lease_until")).toInstant().isBefore(now);
    if (!pending && !expired) return null;
    String token = UUID.randomUUID().toString();
    jdbc.update(
        "UPDATE outbox_event SET status=?,claim_token=?,lease_until=?,send_attempts=send_attempts+1 WHERE id=?",
        OutboxStatus.PUBLISHING.name(),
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
            "alert-service",
            (String) row.get("trace_id"));
    return new Claimed(id, token, event);
  }

  public void failure(Claimed claimed, Exception error) {
    LOG.warn("Outbox发布失败 id={} type={}", claimed.id(), error.getClass().getSimpleName());
    transaction.executeWithoutResult(
        tx -> {
          var rows =
              jdbc.queryForList(
                  "SELECT attempts FROM outbox_event WHERE id=? AND status=? AND claim_token=? FOR UPDATE",
                  claimed.id(),
                  OutboxStatus.PUBLISHING.name(),
                  claimed.token());
          if (rows.isEmpty()) return;
          int attempts = ((Number) rows.getFirst().get("attempts")).intValue() + 1;
          jdbc.update(
              "UPDATE outbox_event SET attempts=?,status=?,next_attempt_at=?,last_error=?,claim_token=NULL,lease_until=NULL WHERE id=? AND status=? AND claim_token=?",
              attempts,
              OutboxStatus.afterFailure(attempts, messaging.maxAttempts()).name(),
              Timestamp.from(Instant.now().plusSeconds(Math.min(60, 1L << attempts))),
              error.getClass().getSimpleName(),
              claimed.id(),
              OutboxStatus.PUBLISHING.name(),
              claimed.token());
        });
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void requeue(String id) {
    var rows =
        jdbc.queryForList(
            "SELECT status FROM outbox_event WHERE id=? FOR UPDATE", String.class, id);
    if (rows.isEmpty()) throw new BusinessException(404, "OUTBOX_NOT_FOUND", "发布记录不存在");
    if (!OutboxStatus.DLQ.matches(rows.getFirst()))
      throw new BusinessException(409, "REPLAY_NOT_ALLOWED", "仅发布死信允许重放");
    jdbc.update(
        "UPDATE outbox_event SET status=?,attempts=0,next_attempt_at=?,last_error=NULL,claim_token=NULL,lease_until=NULL WHERE id=? AND status=?",
        OutboxStatus.PENDING.name(),
        Timestamp.from(Instant.now()),
        id,
        OutboxStatus.DLQ.name());
  }

  public record Outbox(
      String id,
      String eventId,
      String status,
      int attempts,
      Instant nextAttemptAt,
      Instant createdAt,
      Instant publishedAt,
      String lastError) {}

  public record Quarantine(
      String id,
      String consumerGroup,
      String reason,
      String messageKey,
      int payloadSize,
      Instant createdAt) {}

  public List<Outbox> recentOutbox() {
    return jdbc.query(
        "SELECT id,event_id,status,attempts,next_attempt_at,created_at,published_at,last_error FROM outbox_event ORDER BY created_at DESC,id LIMIT 100",
        (r, n) ->
            new Outbox(
                r.getString("id"),
                r.getString("event_id"),
                r.getString("status"),
                r.getInt("attempts"),
                r.getTimestamp("next_attempt_at").toInstant(),
                r.getTimestamp("created_at").toInstant(),
                r.getTimestamp("published_at") == null
                    ? null
                    : r.getTimestamp("published_at").toInstant(),
                r.getString("last_error")));
  }

  public List<Quarantine> recentQuarantine() {
    return jdbc.query(
        "SELECT * FROM mq_quarantine ORDER BY created_at DESC LIMIT 100",
        (r, n) ->
            new Quarantine(
                r.getString("id"),
                r.getString("consumer_group"),
                r.getString("reason"),
                r.getString("message_key"),
                r.getInt("payload_size"),
                r.getTimestamp("created_at").toInstant()));
  }

  record Routing(
      String alertId,
      String group,
      String environment,
      String cluster,
      boolean legacy,
      String traceId,
      Instant receivedAt) {}

  Routing routing(String eventId) {
    var rows =
        jdbc.query(
            """
                        SELECT o.alert_event_id,o.trace_id,e.group_key,e.environment,e.cluster_name,e.received_at,
                               EXISTS(SELECT 1 FROM alert_event prior WHERE prior.signal_key=e.signal_key
                                      AND prior.group_key<>e.group_key) AS legacy_signal
                        FROM outbox_event o JOIN alert_event e ON e.id=o.alert_event_id
                        WHERE o.event_id=?
                        """,
            (row, index) ->
                new Routing(
                    row.getString("alert_event_id"),
                    row.getString("group_key"),
                    row.getString("environment"),
                    row.getString("cluster_name"),
                    row.getBoolean("legacy_signal"),
                    row.getString("trace_id"),
                    row.getTimestamp("received_at").toInstant()),
            eventId);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  Long connectionId() {
    return jdbc.queryForObject(SqlDialect.CONNECTION_ID_QUERY, Long.class);
  }

  boolean processed(String group, String eventId) {
    return !jdbc.queryForList(
            "SELECT event_id FROM processed_event WHERE consumer_group=? AND event_id=?",
            String.class,
            group,
            eventId)
        .isEmpty();
  }

  void markProcessed(String eventId, String group, Instant now) {
    jdbc.update(
        "INSERT INTO processed_event(event_id,consumer_group,processed_at) VALUES(?,?,?)",
        eventId,
        group,
        Timestamp.from(now));
  }

  boolean quarantined(String group, String hash) {
    return !jdbc.queryForList(
            "SELECT id FROM mq_quarantine WHERE consumer_group=? AND message_key=?",
            String.class,
            group,
            hash)
        .isEmpty();
  }

  void recordQuarantine(
      String group, String hash, String reason, String brokerId, int payloadSize) {
    jdbc.update(
        "INSERT INTO mq_quarantine(id,consumer_group,message_key,reason,broker_message_id,payload_size,created_at) VALUES(?,?,?,?,?,?,?)",
        UUID.randomUUID().toString(),
        group,
        hash,
        reason,
        brokerId,
        payloadSize,
        Timestamp.from(Instant.now()));
  }

  record BacklogSample(long count, Instant oldest) {}

  BacklogSample sampleBacklog(OutboxMetrics.Queue queue) {
    String sql =
        switch (queue) {
          case ALERT -> "SELECT COUNT(*), MIN(created_at) FROM outbox_event WHERE status IN (?,?)";
          case TICKET ->
              "SELECT COUNT(*), MIN(created_at) FROM ticket_outbox WHERE status IN (?,?,?)";
        };
    return jdbc.query(
        connection -> {
          var query = connection.prepareStatement(sql);
          int parameter = 1;
          if (queue == OutboxMetrics.Queue.TICKET)
            query.setString(parameter++, OutboxStatus.NEW.name());
          query.setString(parameter++, OutboxStatus.PENDING.name());
          query.setString(parameter, OutboxStatus.PUBLISHING.name());
          org.springframework.jdbc.datasource.DataSourceUtils.applyTimeout(
              query, jdbc.getDataSource(), 3);
          return query;
        },
        rows -> {
          if (!rows.next()) throw new org.springframework.dao.EmptyResultDataAccessException(1);
          var oldest = rows.getTimestamp(2);
          return new BacklogSample(rows.getLong(1), oldest == null ? null : oldest.toInstant());
        });
  }
}
