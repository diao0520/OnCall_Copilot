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
package io.oncall.alert.notification;

import io.oncall.alert.policy.NotificationPolicy;
import io.oncall.alert.policy.NotificationStatus;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import io.oncall.alert.notification.internal.NoticeDeliveryRepository;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:notification;MODE=MySQL;DB_CLOSE_DELAY=-1",
      "oncall.webhook-secret=test-notification-secret-at-least-32-characters",
      "oncall.admin-password=test-admin-password",
      "oncall.operator-password=test-operator-password",
      "oncall.worker-enabled=false",
      "oncall.messaging.mode=local",
      "oncall.notification.enabled=false"
    })
@AutoConfigureMockMvc
class NotificationFlowTest {
  @Autowired JdbcTemplate jdbc;
  @Autowired MockMvc mvc;
  @Autowired NotificationTasks tasks;
  @Autowired NotificationPolicy policy;
  @Autowired PlatformTransactionManager manager;
  private final NotificationProperties enabled =
      new NotificationProperties(
          true,
          "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=test-key-0123456789abcdef",
          2,
          30,
          5,
          3);

  @BeforeEach
  void reset() {
    jdbc.update("DELETE FROM notification_task");
    jdbc.update("DELETE FROM incident");
    jdbc.update(
        "UPDATE notification_channel_gate SET paused=FALSE,version=0,updated_by=NULL,updated_at=NULL");
    jdbc.update("DELETE FROM reliability_audit WHERE target_id='WECOM'");
    resetGate();
  }

  private void resetGate() {
    jdbc.update(
        "UPDATE notification_channel_gate SET next_allowed_at=?",
        Timestamp.from(Instant.EPOCH.plusSeconds(1)));
  }

  private String incident() {
    String id = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO incident(id,group_key,title,severity,status,service,environment,cluster_name,namespace_name,first_occurred_at,last_observed_at) VALUES(?,?,'Connection pool exhausted','SEV2','OPEN','order-service','dev','test','default',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",
        id,
        UUID.randomUUID().toString());
    return id;
  }

  private void enqueue(String id) {
    new TransactionTemplate(manager).executeWithoutResult(tx -> tasks.enqueue(id));
  }

  private NotificationWorker worker(NotificationSender sender) {
    return new NotificationWorker(
        new NoticeDeliveryRepository(jdbc), sender, enabled, manager, policy);
  }

  private String status() {
    return jdbc.queryForObject("SELECT status FROM notification_task", String.class);
  }

  @Test
  void channelAdminPausesNewClaimsAndResumeKeepsTaskAndAudit() throws Exception {
    String path = "/api/v1/admin/notification-channels/wecom";
    var operator = httpBasic("operator", "test-operator-password");
    var admin = httpBasic("admin", "test-admin-password");
    assertThat(mvc.perform(get(path).with(operator)).andReturn().getResponse().getStatus())
        .isEqualTo(403);
    var initial = mvc.perform(get(path).with(admin)).andReturn().getResponse();
    assertThat(initial.getStatus()).isEqualTo(200);
    assertThat(initial.getContentAsString())
        .contains("\"runtimeEnabled\":false", "\"paused\":false")
        .doesNotContain("wecomWebhook", "qyapi", "key=");
    String pause =
        """
        {"paused":true,"expectedVersion":0,"reason":"Hold synthetic delivery"}
        """;
    assertThat(
            mvc.perform(
                    put(path).with(admin).contentType(MediaType.APPLICATION_JSON).content(pause))
                .andReturn()
                .getResponse()
                .getStatus())
        .isEqualTo(403);
    assertThat(
            mvc.perform(
                    put(path)
                        .with(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-OnCall-Client", "web")
                        .content(pause))
                .andReturn()
                .getResponse()
                .getStatus())
        .isEqualTo(200);
    assertThat(
            mvc.perform(
                    put(path)
                        .with(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-OnCall-Client", "web")
                        .content(pause))
                .andReturn()
                .getResponse()
                .getStatus())
        .isEqualTo(409);

    enqueue(incident());
    var calls = new AtomicInteger();
    var worker =
        worker(
            message -> {
              calls.incrementAndGet();
              return new NotificationSender.Result(NotificationSender.Outcome.SENT, "OK");
            });
    worker.dispatch();
    assertThat(status()).isEqualTo("PENDING");
    assertThat(calls).hasValue(0);
    assertThat(
            mvc.perform(
                    put(path)
                        .with(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-OnCall-Client", "web")
                        .content(
                            """
          {"paused":false,"expectedVersion":1,"reason":"Resume synthetic delivery"}
          """))
                .andReturn()
                .getResponse()
                .getStatus())
        .isEqualTo(200);
    worker.dispatch();
    assertThat(status()).isEqualTo("SENT");
    assertThat(calls).hasValue(1);
    assertThat(
            jdbc.queryForList(
                "SELECT action FROM reliability_audit WHERE target_id='WECOM'", String.class))
        .containsExactlyInAnyOrder("NOTIFICATION_CHANNEL_PAUSE", "NOTIFICATION_CHANNEL_RESUME");
  }

  @Test
  void taskNeedsBusinessTransactionAndEnqueueIsIdempotent() {
    String id = incident();
    assertThatThrownBy(() -> tasks.enqueue(id))
        .isInstanceOf(IllegalTransactionStateException.class);
    enqueue(id);
    enqueue(id);
    assertThat(tasks.queryTasks()).hasSize(1);
  }

  @Test
  void taskRollsBackWithIncidentTransaction() {
    String id = incident();
    assertThatThrownBy(
            () ->
                new TransactionTemplate(manager)
                    .executeWithoutResult(
                        tx -> {
                          tasks.enqueue(id);
                          throw new IllegalStateException("injected");
                        }))
        .isInstanceOf(IllegalStateException.class);
    assertThat(tasks.queryTasks()).isEmpty();
  }

  @Test
  void confirmedSuccessIsNotSentTwiceAndHttpRunsOutsideTransaction() {
    enqueue(incident());
    var calls = new AtomicInteger();
    var worker =
        worker(
            message -> {
              assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
              calls.incrementAndGet();
              assertThat(message).contains("order-service");
              return new NotificationSender.Result(NotificationSender.Outcome.SENT, "OK");
            });
    worker.dispatch();
    worker.dispatch();
    assertThat(status()).isEqualTo("SENT");
    assertThat(calls).hasValue(1);
  }

  @Test
  void competingWorkersClaimOnceAndThrottleAcrossInstances() throws Exception {
    enqueue(incident());
    enqueue(incident());
    var calls = new AtomicInteger();
    NotificationSender sender =
        message -> {
          calls.incrementAndGet();
          return new NotificationSender.Result(NotificationSender.Outcome.SENT, "OK");
        };
    var first = worker(sender);
    var second = worker(sender);
    var start = new CountDownLatch(1);
    try (var pool = Executors.newFixedThreadPool(2)) {
      var a =
          pool.submit(
              () -> {
                try {
                  start.await();
                  first.dispatch();
                } catch (InterruptedException e) {
                  throw new IllegalStateException(e);
                }
              });
      var b =
          pool.submit(
              () -> {
                try {
                  start.await();
                  second.dispatch();
                } catch (InterruptedException e) {
                  throw new IllegalStateException(e);
                }
              });
      start.countDown();
      a.get();
      b.get();
    }
    assertThat(calls).hasValue(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM notification_task WHERE status='PENDING'", Integer.class))
        .isEqualTo(1);
    resetGate();
    second.dispatch();
    assertThat(calls).hasValue(2);
  }

  @Test
  void definiteFailuresRetryFiveTimesThenRequireExplicitRetry() {
    enqueue(incident());
    var calls = new AtomicInteger();
    var worker =
        worker(
            message -> {
              calls.incrementAndGet();
              return new NotificationSender.Result(
                  NotificationSender.Outcome.RETRYABLE_FAILURE, "WECOM_REJECTED");
            });
    for (int i = 0; i < 5; i++) {
      resetGate();
      jdbc.update(
          "UPDATE notification_task SET next_attempt_at=?",
          Timestamp.from(Instant.EPOCH.plusSeconds(1)));
      worker.dispatch();
    }
    assertThat(status()).isEqualTo("DLQ");
    worker.dispatch();
    assertThat(calls).hasValue(5);
    tasks.retry(tasks.queryTasks().getFirst().id());
    assertThat(status()).isEqualTo("PENDING");
    assertThat(tasks.queryTasks().getFirst().attempts()).isZero();
  }

  @Test
  void uncertainDeliveryNeverAutomaticallyRetries() {
    enqueue(incident());
    var calls = new AtomicInteger();
    var worker =
        worker(
            message -> {
              calls.incrementAndGet();
              return new NotificationSender.Result(
                  NotificationSender.Outcome.DELIVERY_UNCERTAIN, "DELIVERY_UNCERTAIN");
            });
    worker.dispatch();
    resetGate();
    worker.dispatch();
    assertThat(status()).isEqualTo("DELIVERY_UNCERTAIN");
    assertThat(calls).hasValue(1);
    assertThatThrownBy(() -> tasks.retry(tasks.queryTasks().getFirst().id()))
        .hasMessageContaining("人工核对");
  }

  @Test
  void abandonedLeaseBecomesUncertainWithoutResending() {
    enqueue(incident());
    jdbc.update(
        "UPDATE notification_task SET status='CLAIMED',lease_until=?,claim_token=?",
        Timestamp.from(Instant.EPOCH.plusSeconds(1)),
        UUID.randomUUID().toString());
    var calls = new AtomicInteger();
    worker(
            message -> {
              calls.incrementAndGet();
              return new NotificationSender.Result(NotificationSender.Outcome.SENT, "OK");
            })
        .dispatch();
    assertThat(status()).isEqualTo("DELIVERY_UNCERTAIN");
    assertThat(calls).hasValue(0);
  }

  @Test
  void notificationWritesCheckSourceStateAndClaimToken() {
    enqueue(incident());
    var notices = new NoticeDeliveryRepository(jdbc);
    String id = tasks.queryTasks().getFirst().id();
    String token = UUID.randomUUID().toString();
    Instant now = Instant.now();
    assertThat(notices.retry(id, now)).isFalse();
    assertThat(notices.claim(id, token, now.minusSeconds(1))).isTrue();
    assertThat(notices.claim(id, UUID.randomUUID().toString(), now.plusSeconds(30))).isFalse();
    assertThat(notices.retry(id, now)).isFalse();
    notices.finish(id, UUID.randomUUID().toString(), NotificationStatus.SENT, now, now, null);
    assertThat(status()).isEqualTo("CLAIMED");
    notices.expireClaims(now);
    notices.finish(id, token, NotificationStatus.SENT, now, now, null);
    assertThat(status()).isEqualTo("DELIVERY_UNCERTAIN");
  }

  @Test
  void unicodePayloadStaysUnderWeComByteLimit() {
    String id = incident();
    jdbc.update("UPDATE incident SET title=? WHERE id=?", "告".repeat(500), id);
    enqueue(id);
    String text = jdbc.queryForObject("SELECT message_text FROM notification_task", String.class);
    assertThat(text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
        .isLessThanOrEqualTo(1800);
  }

  @Test
  void suppressedHistoricalTaskRemainsVisibleWithoutSendingOrRetrying() {
    String incidentId = incident();
    enqueue(incidentId);
    String original =
        jdbc.queryForObject("SELECT message_text FROM notification_task", String.class);
    String taskId = tasks.queryTasks().getFirst().id();
    jdbc.update(
        "UPDATE notification_task SET status='SUPPRESSED',last_error='HISTORICAL_TEST_SUPPRESSED' WHERE id=?",
        taskId);
    var calls = new AtomicInteger();
    var dispatcher =
        worker(
            message -> {
              calls.incrementAndGet();
              return new NotificationSender.Result(NotificationSender.Outcome.SENT, "OK");
            });
    dispatcher.dispatch();
    resetGate();
    dispatcher.dispatch();
    assertThat(calls).hasValue(0);
    assertThatThrownBy(() -> tasks.retry(taskId))
        .isInstanceOf(io.oncall.common.BusinessException.class)
        .extracting(error -> ((io.oncall.common.BusinessException) error).code())
        .isEqualTo("NOTIFICATION_RETRY_REJECTED");
    var retained = tasks.queryTasks();
    assertThat(retained).hasSize(1);
    assertThat(retained.getFirst().id()).isEqualTo(taskId);
    assertThat(retained.getFirst().incidentId()).isEqualTo(incidentId);
    assertThat(retained.getFirst().status()).isEqualTo("SUPPRESSED");
    assertThat(retained.getFirst().lastError()).isEqualTo("HISTORICAL_TEST_SUPPRESSED");
    assertThat(retained.getFirst().attempts()).isZero();
    assertThat(retained.getFirst().sentAt()).isNull();
    assertThat(
            jdbc.queryForObject(
                "SELECT message_text FROM notification_task WHERE id=?", String.class, taskId))
        .isEqualTo(original);
  }

  @Test
  void suppressedHistoryDoesNotBlockFreshPendingNotification() {
    String oldIncident = incident();
    jdbc.update("UPDATE incident SET title='old historical test' WHERE id=?", oldIncident);
    enqueue(oldIncident);
    jdbc.update(
        "UPDATE notification_task SET status='SUPPRESSED',last_error='HISTORICAL_TEST_SUPPRESSED'");
    String freshIncident = incident();
    jdbc.update("UPDATE incident SET title='fresh production event' WHERE id=?", freshIncident);
    enqueue(freshIncident);
    var calls = new AtomicInteger();
    worker(
            message -> {
              calls.incrementAndGet();
              assertThat(message)
                  .contains("fresh production event")
                  .doesNotContain("old historical test");
              return new NotificationSender.Result(NotificationSender.Outcome.SENT, "OK");
            })
        .dispatch();
    assertThat(calls).hasValue(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM notification_task WHERE incident_id=?",
                String.class,
                oldIncident))
        .isEqualTo("SUPPRESSED");
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM notification_task WHERE incident_id=?",
                String.class,
                freshIncident))
        .isEqualTo("SENT");
  }
}
