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
package io.oncall.alert;

import io.oncall.alert.incident.IncidentAggregator;
import io.oncall.alert.ingest.AlertIngestion;
import io.oncall.alert.ingest.GenericAlert;
import static org.assertj.core.api.Assertions.*;

import io.oncall.alert.messaging.MessageConsumer;
import io.oncall.alert.messaging.MessageEnvelope;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(
    properties = {
      "oncall.worker-enabled=false",
      "oncall.messaging.mode=local",
      "oncall.notification.enabled=false"
    })
@ActiveProfiles("mysql")
@EnabledIfEnvironmentVariable(named = "ONCALL_MYSQL_RELIABILITY_TEST", matches = "true")
class MySqlReliabilityTest {
  @Autowired JdbcTemplate jdbc;
  @Autowired AlertIngestion ingestion;
  @Autowired IncidentAggregator aggregator;
  @Autowired PlatformTransactionManager manager;
  @Autowired io.oncall.alert.tickets.TicketService tickets;

  @Autowired MessageConsumer consumer;

  @Test
  void concurrentGroupConsumptionKeepsOneTaskAndRejectsOldFiringAfterResolution() throws Exception {
    String service = "capacity-regression-" + UUID.randomUUID();
    Instant start = Instant.now().minusSeconds(20).truncatedTo(ChronoUnit.SECONDS);
    var first = register(service, UUID.randomUUID().toString(), "pod-1", "FIRING", start, start);
    String secondSignal = UUID.randomUUID().toString();
    var second = register(service, secondSignal, "pod-2", "FIRING", start, start);
    var startTogether = new CountDownLatch(1);
    try (var executor = Executors.newFixedThreadPool(3)) {
      var futures =
          List.of(first, first, second).stream()
              .map(
                  event ->
                      executor.submit(
                          () -> {
                            if (!startTogether.await(5, TimeUnit.SECONDS))
                              throw new IllegalStateException();
                            return consumer.consume(event);
                          }))
              .toList();
      startTogether.countDown();
      assertThat(
              List.of(
                  futures.get(0).get(15, TimeUnit.SECONDS),
                  futures.get(1).get(15, TimeUnit.SECONDS),
                  futures.get(2).get(15, TimeUnit.SECONDS)))
          .containsExactlyInAnyOrder(
              MessageConsumer.Result.PROCESSED,
              MessageConsumer.Result.PROCESSED,
              MessageConsumer.Result.DUPLICATE);
    }

    var recovered =
        register(service, secondSignal, "pod-2", "RESOLVED", start, start.plusSeconds(2));
    String lateSignal = UUID.randomUUID().toString();
    var earlyRecovery =
        register(service, lateSignal, "pod-3", "RESOLVED", start, start.plusSeconds(2));
    var oldFiring = register(service, lateSignal, "pod-3", "FIRING", start, start.plusSeconds(1));
    assertThat(consumer.consume(recovered)).isEqualTo(MessageConsumer.Result.PROCESSED);
    assertThat(consumer.consume(earlyRecovery)).isEqualTo(MessageConsumer.Result.PROCESSED);
    assertThat(consumer.consume(oldFiring)).isEqualTo(MessageConsumer.Result.PROCESSED);
    assertThat(
            jdbc.queryForList(
                "SELECT alert_count FROM incident WHERE service=?", Integer.class, service))
        .containsExactly(3);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM notification_task n JOIN incident i ON i.id=n.incident_id WHERE i.service=?",
                Integer.class,
                service))
        .isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT latest_status FROM alert_signal WHERE signal_key=(SELECT signal_key FROM alert_event WHERE id=?)",
                String.class,
                recovered.aggregateId()))
        .isEqualTo("RESOLVED");
  }

  @Test
  void sameGroupWaitsWhileAnotherGroupInTheSameScopeCommits() throws Exception {
    String service = "capacity-parallel-" + UUID.randomUUID();
    Instant start = Instant.now().minusSeconds(20).truncatedTo(ChronoUnit.SECONDS);
    var first = register(service, UUID.randomUUID().toString(), "pod-1", "FIRING", start, start);
    var same = register(service, UUID.randomUUID().toString(), "pod-2", "FIRING", start, start);
    var other =
        register(service + "-other", UUID.randomUUID().toString(), "pod-3", "FIRING", start, start);
    var outer = new TransactionTemplate(manager);
    outer.setIsolationLevel(
        org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
    var firstWrote = new CountDownLatch(1);
    var letFirstCommit = new CountDownLatch(1);
    try (var executor = Executors.newFixedThreadPool(3)) {
      var firstCommit =
          executor.submit(
              () ->
                  outer.execute(
                      tx -> {
                        var result = consumer.consume(first);
                        firstWrote.countDown();
                        try {
                          if (!letFirstCommit.await(10, TimeUnit.SECONDS))
                            throw new IllegalStateException();
                        } catch (InterruptedException interrupted) {
                          Thread.currentThread().interrupt();
                          throw new IllegalStateException(interrupted);
                        }
                        return result;
                      }));
      try {
        assertThat(firstWrote.await(5, TimeUnit.SECONDS)).isTrue();
        var sameCommit = executor.submit(() -> consumer.consume(same));
        String schema = jdbc.queryForObject("SELECT DATABASE()", String.class);
        boolean waiting = false;
        for (int attempt = 0; attempt < 100 && !waiting && !sameCommit.isDone(); attempt++) {
          // MySQL 8.0.12 的带过滤聚合查询漏报了无过滤快照中可见的等待行。
          waiting =
              jdbc
                  .queryForList(
                      """
                  SELECT l.OBJECT_SCHEMA,l.OBJECT_NAME,l.LOCK_STATUS
                  FROM performance_schema.data_lock_waits w
                  LEFT JOIN performance_schema.data_locks l
                    ON l.ENGINE=w.ENGINE AND l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                  """)
                  .stream()
                  .anyMatch(
                      lock ->
                          schema.equals(lock.get("OBJECT_SCHEMA"))
                              && "aggregation_lock".equals(lock.get("OBJECT_NAME"))
                              && "WAITING".equals(lock.get("LOCK_STATUS")));
          if (!waiting) Thread.sleep(20);
        }
        assertThat(waiting).as("同组消费者等待本库的分组锁").isTrue();
        var otherCommit = executor.submit(() -> consumer.consume(other));
        assertThat(otherCommit.get(5, TimeUnit.SECONDS))
            .isEqualTo(MessageConsumer.Result.PROCESSED);
        assertThat(sameCommit.isDone()).isFalse();
        assertThat(firstCommit.isDone()).isFalse();
        letFirstCommit.countDown();
        assertThat(firstCommit.get(5, TimeUnit.SECONDS))
            .isEqualTo(MessageConsumer.Result.PROCESSED);
        assertThat(sameCommit.get(5, TimeUnit.SECONDS)).isEqualTo(MessageConsumer.Result.PROCESSED);
      } finally {
        letFirstCommit.countDown();
      }
    }
    assertThat(
            jdbc.queryForList(
                "SELECT alert_count FROM incident WHERE service=?", Integer.class, service))
        .containsExactly(2);
  }

  private MessageEnvelope register(
      String service,
      String token,
      String instance,
      String state,
      Instant start,
      Instant occurred) {
    String requestId = UUID.randomUUID().toString();
    var alert =
        new GenericAlert(
            token,
            state,
            "SEV2",
            "MySQL group concurrency",
            "CAPACITY_CONCURRENCY",
            service,
            "dev",
            "mysql-validation",
            "validation",
            instance,
            start,
            occurred);
    ingestion.accept("generic-demo", requestId, alert, requestId);
    return jdbc.queryForObject(
        "SELECT o.event_id,o.alert_event_id,o.created_at FROM outbox_event o"
            + " JOIN alert_delivery d ON d.event_id=o.alert_event_id WHERE d.request_id=?",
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
        requestId);
  }

  @Test
  void allProjectTablesUseInnoDbAndExpectedForeignKeysExist() {
    assertThat(jdbc.queryForObject("SELECT @@session.time_zone", String.class)).isEqualTo("+00:00");
    var engines =
        jdbc.queryForList(
            "SELECT ENGINE FROM information_schema.tables WHERE table_schema=DATABASE()",
            String.class);
    assertThat(engines).hasSize(73).allMatch(engine -> engine.equalsIgnoreCase("InnoDB"));
    assertThat(jdbc.queryForObject("SELECT @@session.default_storage_engine", String.class))
        .isEqualToIgnoringCase("InnoDB");
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.REFERENTIAL_CONSTRAINTS WHERE CONSTRAINT_SCHEMA=DATABASE()",
                Integer.class))
        .isEqualTo(62);
  }

  @Test
  void rollbackRemovesIngestionAggregationTimelineAndConsumerSideEffects() {
    String token = UUID.randomUUID().toString(), service = "rollback-" + token;
    String messageId = UUID.randomUUID().toString();
    var alert =
        new GenericAlert(
            token,
            "FIRING",
            "SEV2",
            "MySQL rollback verification",
            "ROLLBACK_CHECK",
            service,
            "dev",
            "mysql-validation",
            "validation",
            "pod-1",
            Instant.now(),
            Instant.now());
    var eventId = new AtomicReference<String>();
    assertThatThrownBy(
            () ->
                new TransactionTemplate(manager)
                    .executeWithoutResult(
                        tx -> {
                          ingestion.accept("generic-demo", token, alert, token);
                          String id =
                              jdbc.queryForObject(
                                  "SELECT id FROM alert_event WHERE source_event_id=?",
                                  String.class,
                                  token);
                          eventId.set(id);
                          aggregator.consume(id);
                          jdbc.update(
                              "INSERT INTO processed_event(event_id,processed_at) VALUES(?,CURRENT_TIMESTAMP)",
                              messageId);
                          jdbc.update(
                              "UPDATE outbox_event SET status='PUBLISHED' WHERE alert_event_id=?",
                              id);
                          assertThat(
                                  jdbc.queryForObject(
                                      "SELECT COUNT(*) FROM incident WHERE service=?",
                                      Integer.class,
                                      service))
                              .isEqualTo(1);
                          throw new IntentionalRollback();
                        }))
        .isInstanceOf(IntentionalRollback.class);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM alert_event WHERE source_event_id=?", Integer.class, token))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM alert_delivery WHERE request_id=?", Integer.class, token))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM webhook_nonce WHERE nonce=?", Integer.class, token))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE alert_event_id=?",
                Integer.class,
                eventId.get()))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM processed_event WHERE event_id=?", Integer.class, messageId))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM incident WHERE service=?", Integer.class, service))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM incident_alert_rel WHERE event_id=?",
                Integer.class,
                eventId.get()))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM active_incident_group WHERE group_key=?",
                Integer.class,
                alert.groupKey()))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM alert_signal WHERE signal_key=?",
                Integer.class,
                alert.signalKey("generic-demo")))
        .isZero();
  }

  @Test
  void databaseRejectsOrphanDelivery() {
    String id = UUID.randomUUID().toString();
    assertThatThrownBy(
            () ->
                jdbc.update(
                    "INSERT INTO alert_delivery(id,source_code,event_id,request_id,duplicate_delivery,received_at) VALUES(?,'generic-demo',?,?,FALSE,CURRENT_TIMESTAMP)",
                    id,
                    UUID.randomUUID().toString(),
                    id))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM alert_delivery WHERE id=?", Integer.class, id))
        .isZero();
  }

  private static final class IntentionalRollback extends RuntimeException {}

  @Test
  void everyProjectTableAndColumnHasADescription() {
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.tables WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME<>'flyway_schema_history'",
                Integer.class))
        .isEqualTo(72);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.tables WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME<>'flyway_schema_history' AND TRIM(TABLE_COMMENT)=''",
                Integer.class))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.columns WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME<>'flyway_schema_history'",
                Integer.class))
        .isEqualTo(695);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.columns WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME<>'flyway_schema_history' AND TRIM(COLUMN_COMMENT)=''",
                Integer.class))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT EXTRA FROM information_schema.columns WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='incident_timeline' AND COLUMN_NAME='sequence_id'",
                String.class))
        .contains("auto_increment");
  }

  @Test
  void approvalAndTicketCommitTogetherInsideRollbackBoundary() {
    String incidentId = UUID.randomUUID().toString();
    var approvalId = new AtomicReference<String>();
    var workId = new AtomicReference<String>();
    var operator =
        org.springframework.security.authentication.UsernamePasswordAuthenticationToken
            .authenticated(
                "operator",
                null,
                java.util.List.of(
                    new org.springframework.security.core.authority.SimpleGrantedAuthority(
                        "ROLE_ONCALL")));
    var admin =
        org.springframework.security.authentication.UsernamePasswordAuthenticationToken
            .authenticated(
                "admin",
                null,
                java.util.List.of(
                    new org.springframework.security.core.authority.SimpleGrantedAuthority(
                        "ROLE_ADMIN")));
    assertThatThrownBy(
            () ->
                new TransactionTemplate(manager)
                    .executeWithoutResult(
                        transaction -> {
                          jdbc.update(
                              "INSERT INTO incident(id,group_key,title,severity,status,service,environment,cluster_name,namespace_name,alert_count,version,first_occurred_at,last_observed_at) VALUES(?,?,?,'SEV2','OPEN','order-service','dev','isolated','mysql-ticket',0,0,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",
                              incidentId,
                              UUID.randomUUID().toString(),
                              "Transactional ticket verification");
                          var approval =
                              tickets.create(
                                  new io.oncall.alert.tickets.TicketModels.CreateApproval(
                                      incidentId,
                                      0L,
                                      null,
                                      "Manual observation",
                                      "Record human observations only",
                                      "operator",
                                      "PRIMARY",
                                      "LOW"),
                                  UUID.randomUUID().toString(),
                                  operator);
                          approvalId.set(approval.approvalId());
                          var approved =
                              tickets.decide(
                                  approval.approvalId(),
                                  new io.oncall.alert.tickets.TicketModels.Decision(
                                      "APPROVE", approval.version(), "Reviewed manual scope", null),
                                  UUID.randomUUID().toString(),
                                  admin);
                          var command =
                              new io.oncall.alert.tickets.TicketModels.Execute(
                                  approval.approvalId(), approved.approvedVersion());
                          var order =
                              tickets.execute(command, UUID.randomUUID().toString(), operator);
                          workId.set(order.workOrderId());
                          var repeated =
                              tickets.execute(command, UUID.randomUUID().toString(), operator);
                          assertThat(repeated.workOrderId()).isEqualTo(order.workOrderId());
                          assertThat(
                                  jdbc.queryForObject(
                                      "SELECT COUNT(*) FROM ticket_outbox WHERE work_order_id=?",
                                      Integer.class,
                                      order.workOrderId()))
                              .isEqualTo(1);
                          assertThat(
                                  jdbc.queryForObject(
                                      "SELECT status FROM incident WHERE id=?",
                                      String.class,
                                      incidentId))
                              .isEqualTo("ACKNOWLEDGED");
                          throw new IntentionalRollback();
                        }))
        .isInstanceOf(IntentionalRollback.class);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM approval_request WHERE id=?",
                Integer.class,
                approvalId.get()))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM work_order WHERE id=?", Integer.class, workId.get()))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM ticket_outbox WHERE work_order_id=?",
                Integer.class,
                workId.get()))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM approval_execution WHERE approval_id=?",
                Integer.class,
                approvalId.get()))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM incident WHERE id=?", Integer.class, incidentId))
        .isZero();
  }
}
