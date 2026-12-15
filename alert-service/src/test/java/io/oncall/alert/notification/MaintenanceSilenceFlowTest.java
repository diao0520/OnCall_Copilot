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

import io.oncall.alert.policy.MaintenanceSilences;
import io.oncall.alert.policy.NotificationPolicy;
import io.oncall.alert.incident.IncidentAggregator;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.oncall.alert.notification.internal.NoticeDeliveryRepository;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(
    properties = {
      "spring.datasource.url=${maintenance-test.datasource.url:jdbc:h2:mem:maintenance-silence;MODE=MySQL;DB_CLOSE_DELAY=-1}",
      "spring.datasource.username=${maintenance-test.datasource.username:sa}",
      "spring.datasource.password=${maintenance-test.datasource.password:}",
      "oncall.webhook-secret=test-secret-with-at-least-32-characters",
      "oncall.admin-password=test-admin-password",
      "oncall.operator-password=test-operator-password",
      "oncall.scope-services=order-service",
      "oncall.scope-environments=dev",
      "oncall.worker-enabled=false",
      "oncall.messaging.mode=local",
      "oncall.notification.enabled=false"
    })
@AutoConfigureMockMvc
class MaintenanceSilenceFlowTest {
  private static final String ADMIN = "/api/v1/admin/maintenance-silences";
  private static final String INCIDENT = "/api/v1/incidents/{id}/maintenance-silences";

  @Autowired MockMvc mvc;
  @Autowired JdbcTemplate jdbc;
  @Autowired MaintenanceSilences silences;
  @Autowired NotificationPolicy policy;
  @Autowired IncidentAggregator aggregator;
  @Autowired PlatformTransactionManager transactions;

  @BeforeEach
  void resetNotificationFixtures() {
    jdbc.update("DELETE FROM notification_task");
    jdbc.update("DELETE FROM maintenance_silence");
    jdbc.update(
        "UPDATE notification_channel_gate SET next_allowed_at=CURRENT_TIMESTAMP WHERE channel='WECOM'");
  }

  @Test
  void enforcesAccessAndAuditsOnlyTheFirstVersionedCancellation() throws Exception {
    String incidentId = incident("prod");
    var admin = httpBasic("admin", "test-admin-password");
    var operator = httpBasic("operator", "test-operator-password");
    Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);

    mvc.perform(get(ADMIN).with(operator)).andExpect(status().isForbidden());
    mvc.perform(get(INCIDENT, incidentId).with(operator)).andExpect(status().isForbidden());
    mvc.perform(
            post(ADMIN)
                .with(operator)
                .header("X-OnCall-Client", "web")
                .contentType(MediaType.APPLICATION_JSON)
                .content(createBody("prod", null, now, now.plusSeconds(60))))
        .andExpect(status().isForbidden());
    mvc.perform(
            post(ADMIN)
                .with(admin)
                .header("X-OnCall-Client", "web")
                .contentType(MediaType.APPLICATION_JSON)
                .content(createBody("prod", null, now, now)))
        .andExpect(status().isBadRequest());

    String id = create("prod", null, now.minusSeconds(10), now.plusSeconds(600));
    mvc.perform(get(ADMIN).with(admin)).andExpect(status().isOk());
    mvc.perform(get(INCIDENT, incidentId).with(admin))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data[0].id").value(id));
    mvc.perform(
            post(ADMIN + "/{id}/cancel", id)
                .with(admin)
                .header("X-OnCall-Client", "web")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"expectedVersion\":2}"))
        .andExpect(status().isConflict());

    for (int i = 0; i < 2; i++) {
      mvc.perform(
              post(ADMIN + "/{id}/cancel", id)
                  .with(admin)
                  .header("X-OnCall-Client", "web")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"expectedVersion\":1,\"reason\":\"maintenance completed\"}"))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.data.version").value(2))
          .andExpect(jsonPath("$.data.cancelledBy").value("admin"));
    }
    assertThat(silences.active(incidentId, now)).isEmpty();
    assertThat(
            jdbc.queryForList(
                "SELECT action FROM reliability_audit WHERE target_id=?", String.class, id))
        .containsExactlyInAnyOrder("MAINTENANCE_SILENCE_CREATE", "MAINTENANCE_SILENCE_CANCEL");
  }

  @Test
  void matchesCurrentFiringAndUsesInclusiveStartAndExclusiveEnd() throws Exception {
    String incidentId = incident("dev");
    Instant start = Instant.now().truncatedTo(ChronoUnit.SECONDS).plusSeconds(60);
    Instant end = start.plusSeconds(60);
    String exact = create("dev", "Latency", start, end);
    String broad = create("dev", null, start, end);
    create("dev", "latency", start, end);
    create("dev", "Latency ", start, end);

    assertThat(silences.active(incidentId, start.minusNanos(1))).isEmpty();
    assertThat(silences.active(incidentId, start))
        .extracting(MaintenanceSilences.Active::id)
        .containsExactlyInAnyOrder(exact, broad);
    assertThat(silences.activeHold(incidentId, "INCIDENT_CREATED", start))
        .isEqualTo(silences.active(incidentId, start).getFirst().id());
    assertThat(silences.activeHold(incidentId, "INCIDENT_CREATED", end)).isNull();

    jdbc.update("UPDATE alert_signal SET latest_status='RESOLVED' WHERE incident_id=?", incidentId);
    assertThat(silences.active(incidentId, start)).isEmpty();
  }

  @Test
  void workerRechecksAndDeliversOnTheNextClaimAfterCancellation() throws Exception {
    String incidentId = incident("dev");
    Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
    String silenceId = create("dev", "Latency", now.minusSeconds(10), now.plusSeconds(600));
    String taskId = UUID.randomUUID().toString();
    jdbc.update(
        """
        INSERT INTO notification_task(id,incident_id,kind,status,message_text,next_attempt_at,created_at)
        VALUES(?,?,'INCIDENT_CREATED','PENDING','test notification',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
        """,
        taskId,
        incidentId);
    var sends = new AtomicInteger();
    var worker = worker(jdbc, sends);

    worker.dispatch();
    assertThat(taskStatus(taskId)).isEqualTo("SUPPRESSED");
    assertThat(sends).hasValue(0);
    assertThat(
            jdbc.queryForObject(
                "SELECT reason_ref FROM notification_policy_audit WHERE task_id=?",
                String.class,
                taskId))
        .isEqualTo(silenceId);

    mvc.perform(
            post(ADMIN + "/{id}/cancel", silenceId)
                .with(httpBasic("admin", "test-admin-password"))
                .header("X-OnCall-Client", "web")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"expectedVersion\":1}"))
        .andExpect(status().isOk());
    assertThat(taskStatus(taskId)).isEqualTo("SUPPRESSED");

    worker.dispatch();
    assertThat(taskStatus(taskId)).isEqualTo("SENT");
    assertThat(sends).hasValue(1);
  }

  @Test
  void suppressedHeadDoesNotPreventClaimingAnEligibleRetry() throws Exception {
    Instant now = Instant.now();
    create("dev", null, now.minusSeconds(30), now.plusSeconds(120));
    String held = taskInState("PENDING", null);
    jdbc.update(
        "UPDATE notification_task SET created_at=? WHERE id=?",
        Timestamp.from(now.minusSeconds(20)),
        held);
    String retry = UUID.randomUUID().toString();
    jdbc.update(
        """
        INSERT INTO notification_task(id,incident_id,kind,status,message_text,attempts,next_attempt_at,created_at)
        VALUES(?,?,'INCIDENT_CREATED','PENDING','eligible retry',1,?,?)
        """,
        retry,
        incident("test"),
        Timestamp.from(now.minusSeconds(10)),
        Timestamp.from(now.minusSeconds(1)));
    var sends = new AtomicInteger();
    workerAt(now.plusSeconds(1), sends).dispatch();
    assertThat(taskStatus(held)).isEqualTo("SUPPRESSED");
    assertThat(taskStatus(retry)).isEqualTo("SENT");
    assertThat(sends).hasValue(1);
  }

  @Test
  void aggregationHoldsImmediatelyAndNewWorkersRecheckBothWindowEnds() throws Exception {
    Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
    Instant firstEnd = now.plusSeconds(3600);
    Instant lastEnd = firstEnd.plusSeconds(60);
    String first = create("dev", "Latency", now.minusSeconds(10), firstEnd);
    String last = create("dev", null, now.minusSeconds(10), lastEnd);

    String eventId = alertEvent("dev", UUID.randomUUID().toString());
    new TransactionTemplate(transactions).executeWithoutResult(tx -> aggregator.consume(eventId));
    String incidentId =
        jdbc.queryForObject(
            "SELECT incident_id FROM incident_alert_rel WHERE event_id=?", String.class, eventId);
    String taskId =
        jdbc.queryForObject(
            "SELECT id FROM notification_task WHERE incident_id=?", String.class, incidentId);
    assertThat(taskStatus(taskId)).isEqualTo("SUPPRESSED");
    assertThat(
            jdbc.queryForObject(
                "SELECT reason_ref FROM notification_policy_audit WHERE task_id=?",
                String.class,
                taskId))
        .isEqualTo(first);

    String sentTask = taskInState("SENT", null);
    String claimedTask = taskInState("CLAIMED", lastEnd.plusSeconds(30));
    String uncertainTask = taskInState("DELIVERY_UNCERTAIN", null);
    var sends = new AtomicInteger();

    workerAt(firstEnd, sends).dispatch();
    assertThat(silences.activeHold(incidentId, "INCIDENT_CREATED", firstEnd)).isEqualTo(last);
    assertThat(taskStatus(taskId)).isEqualTo("SUPPRESSED");
    assertThat(sends).hasValue(0);

    workerAt(lastEnd, sends).dispatch();
    assertThat(taskStatus(taskId)).isEqualTo("SENT");
    assertThat(sends).hasValue(1);
    assertThat(taskStatus(sentTask)).isEqualTo("SENT");
    assertThat(taskStatus(claimedTask)).isEqualTo("CLAIMED");
    assertThat(taskStatus(uncertainTask)).isEqualTo("DELIVERY_UNCERTAIN");
    assertThat(
            jdbc.queryForList(
                "SELECT reason_code FROM notification_policy_audit WHERE task_id=?",
                String.class,
                taskId))
        .containsExactlyInAnyOrder("POLICY_MAINTENANCE", "POLICY_RELEASED");
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM notification_policy_audit WHERE task_id IN (?,?,?)",
                Integer.class,
                sentTask,
                claimedTask,
                uncertainTask))
        .isZero();
  }

  private String taskInState(String state, Instant leaseUntil) {
    String id = UUID.randomUUID().toString();
    jdbc.update(
        """
        INSERT INTO notification_task(id,incident_id,kind,status,message_text,next_attempt_at,
          created_at,claim_token,lease_until)
        VALUES(?,?,'INCIDENT_CREATED',?,'existing notification',CURRENT_TIMESTAMP,
          CURRENT_TIMESTAMP,?,?)
        """,
        id,
        incident("dev"),
        state,
        leaseUntil == null ? null : id,
        leaseUntil == null ? null : Timestamp.from(leaseUntil));
    return id;
  }

  private NotificationWorker workerAt(Instant now, AtomicInteger sends) {
    var workerJdbc = spy(jdbc);
    doReturn(Timestamp.from(now))
        .when(workerJdbc)
        .queryForObject("SELECT CURRENT_TIMESTAMP(6)", Timestamp.class);
    return worker(workerJdbc, sends);
  }

  private NotificationWorker worker(JdbcTemplate workerJdbc, AtomicInteger sends) {
    return new NotificationWorker(
        new NoticeDeliveryRepository(workerJdbc),
        message -> {
          sends.incrementAndGet();
          return new NotificationSender.Result(NotificationSender.Outcome.SENT, "OK");
        },
        new NotificationProperties(
            true,
            "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=test-key-0123456789abcdef",
            2,
            30,
            5,
            3),
        transactions,
        policy);
  }

  private String taskStatus(String id) {
    return jdbc.queryForObject("SELECT status FROM notification_task WHERE id=?", String.class, id);
  }

  private String create(String environment, String alertName, Instant start, Instant end)
      throws Exception {
    var result =
        mvc.perform(
                post(ADMIN)
                    .with(httpBasic("admin", "test-admin-password"))
                    .header("X-OnCall-Client", "web")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(createBody(environment, alertName, start, end)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.version").value(1))
            .andReturn();
    return com.jayway.jsonpath.JsonPath.read(
        result.getResponse().getContentAsString(), "$.data.id");
  }

  private static String createBody(
      String environment, String alertName, Instant start, Instant end) {
    return """
        {"service":"order-service","environment":"%s","cluster":"main","alertName":%s,
         "startsAt":"%s","endsAt":"%s","reason":"planned maintenance"}
        """
        .formatted(environment, alertName == null ? "null" : "\"" + alertName + "\"", start, end);
  }

  private String incident(String environment) {
    String id = UUID.randomUUID().toString();
    jdbc.update(
        """
        INSERT INTO incident(id,group_key,title,severity,status,service,environment,cluster_name,
          namespace_name,first_occurred_at,last_observed_at)
        VALUES(?,?,'Latency','SEV2','OPEN','order-service',?,'main','default',
          CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
        """,
        id,
        id,
        environment);
    String event = alertEvent(environment, id);
    jdbc.update("INSERT INTO incident_alert_rel(incident_id,event_id) VALUES(?,?)", id, event);
    jdbc.update(
        """
        INSERT INTO alert_signal(signal_key,latest_status,latest_occurred_at,incident_id)
        SELECT signal_key,status,occurred_at,? FROM alert_event WHERE id=?
        """,
        id,
        event);
    return id;
  }

  private String alertEvent(String environment, String groupKey) {
    String signal = UUID.randomUUID().toString();
    String event = UUID.randomUUID().toString();
    jdbc.update(
        """
        INSERT INTO alert_event(id,source_code,dedupe_key,signal_key,group_key,payload_hash,
          source_event_id,status,severity,title,alert_name,service,environment,cluster_name,
          namespace_name,occurred_at,received_at)
        VALUES(?,'generic-demo',?,?,?,?,?,'FIRING','SEV2','Latency','Latency','order-service',
          ?,'main','default',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
        """,
        event,
        event,
        signal,
        groupKey,
        event,
        signal,
        environment);
    return event;
  }
}
