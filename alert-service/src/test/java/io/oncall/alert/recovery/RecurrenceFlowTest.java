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
package io.oncall.alert.recovery;

import io.oncall.alert.incident.IncidentAggregator;
import io.oncall.alert.ingest.AlertIngestion;
import io.oncall.alert.ingest.GenericAlert;
import static org.assertj.core.api.Assertions.*;

import io.oncall.alert.*;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(
    properties = {
      "spring.datasource.url=${RECURRENCE_TEST_DB_URL:jdbc:h2:mem:recurrenceflow;MODE=MySQL;DB_CLOSE_DELAY=-1}",
      "spring.datasource.username=${RECURRENCE_TEST_DB_USER:sa}",
      "spring.datasource.password=${RECURRENCE_TEST_DB_PASSWORD:}",
      "spring.datasource.driver-class-name=",
      "oncall.webhook-secret=test-secret-with-at-least-32-characters",
      "oncall.admin-password=test-admin-password",
      "oncall.operator-password=test-operator-password",
      "oncall.worker-enabled=false",
      "oncall.messaging.mode=local",
      "oncall.notification.enabled=false",
      "oncall.knowledge.worker-enabled=false",
      "oncall.vector.enabled=false",
      "oncall.diagnosis.worker-enabled=false",
      "oncall.recovery.worker-enabled=false"
    })
@Transactional
class RecurrenceFlowTest {
  @Autowired JdbcTemplate jdbc;
  @Autowired AlertIngestion ingestion;
  @Autowired IncidentAggregator aggregator;
  String namespace;
  Instant first = Instant.parse("2026-11-07T01:00:00Z");
  Instant closed = first.plusSeconds(60);

  @BeforeEach
  void setup() {
    namespace = UUID.randomUUID().toString();
  }

  String event(String sourceId, String status, Instant starts, Instant occurred) {
    var alert =
        new GenericAlert(
            sourceId,
            status,
            "SEV2",
            "Recurring pool incident",
            "POOL_FAILURE",
            "order-service",
            "dev",
            "isolated",
            namespace,
            "demo",
            starts,
            occurred);
    ingestion.accept(
        "generic-demo", UUID.randomUUID().toString(), alert, UUID.randomUUID().toString());
    String eventId =
        jdbc.queryForObject(
            "SELECT id FROM alert_event WHERE source_event_id=? AND status=?",
            String.class,
            sourceId,
            status);
    aggregator.consume(eventId);
    return eventId;
  }

  String initial() {
    event(namespace + "-first", "FIRING", first, first);
    return jdbc.queryForObject(
        "SELECT id FROM incident WHERE namespace_name=?", String.class, namespace);
  }

  void close(String id) {
    jdbc.update(
        "UPDATE incident SET status='CLOSED',resolved_at=?,closed_at=? WHERE id=?",
        Timestamp.from(closed.minusSeconds(10)),
        Timestamp.from(closed),
        id);
    jdbc.update("DELETE FROM active_incident_group WHERE incident_id=?", id);
  }

  @Test
  void closedRecurrenceCreatesLinkedIncidentWithoutRewritingOldEndTimes() {
    String old = initial();
    close(old);
    event(namespace + "-again", "FIRING", first.plusSeconds(120), first.plusSeconds(120));
    String next =
        jdbc.queryForObject(
            "SELECT id FROM incident WHERE namespace_name=? AND status='OPEN'",
            String.class,
            namespace);
    assertThat(next).isNotEqualTo(old);
    assertThat(
            jdbc.queryForObject(
                "SELECT recurrence_of FROM incident WHERE id=?", String.class, next))
        .isEqualTo(old);
    assertThat(
            jdbc.queryForObject("SELECT closed_at FROM incident WHERE id=?", Timestamp.class, old)
                .toInstant())
        .isEqualTo(closed);
    assertThat(
            jdbc.queryForObject("SELECT resolved_at FROM incident WHERE id=?", Timestamp.class, old)
                .toInstant())
        .isEqualTo(closed.minusSeconds(10));
  }

  @Test
  void lateHistoricalFiringDoesNotCreateRecurrenceOrChangeClosedIncident() {
    String old = initial();
    close(old);
    event(namespace + "-late", "FIRING", first.plusSeconds(10), first.plusSeconds(20));
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM incident WHERE namespace_name=?", Integer.class, namespace))
        .isEqualTo(1);
    assertThat(
            jdbc.queryForObject("SELECT alert_count FROM incident WHERE id=?", Integer.class, old))
        .isEqualTo(1);
    assertThat(
            jdbc.queryForObject("SELECT closed_at FROM incident WHERE id=?", Timestamp.class, old)
                .toInstant())
        .isEqualTo(closed);
  }

  @Test
  void resolvedObservationPeriodReopensOnFreshFiringAndInvalidatesRecoveryTime() {
    String old = initial();
    jdbc.update(
        "UPDATE incident SET status='RESOLVED',resolved_at=? WHERE id=?",
        Timestamp.from(closed),
        old);
    event(namespace + "-new", "FIRING", first.plusSeconds(120), first.plusSeconds(120));
    assertThat(jdbc.queryForObject("SELECT status FROM incident WHERE id=?", String.class, old))
        .isEqualTo("INVESTIGATING");
    assertThat(
            jdbc.queryForObject(
                "SELECT resolved_at FROM incident WHERE id=?", Timestamp.class, old))
        .isNull();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM incident_timeline WHERE incident_id=? AND event_type='INCIDENT_REOPENED_FOR_INVESTIGATION'",
                Integer.class,
                old))
        .isEqualTo(1);
  }

  @Test
  void delayedResolvedSignalCannotMutateClosedIncident() {
    String old = initial();
    close(old);
    event(namespace + "-first", "RESOLVED", first, first.plusSeconds(120));
    assertThat(
            jdbc.queryForObject("SELECT alert_count FROM incident WHERE id=?", Integer.class, old))
        .isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT latest_status FROM alert_signal WHERE incident_id=?", String.class, old))
        .isEqualTo("FIRING");
    assertThat(
            jdbc.queryForObject("SELECT closed_at FROM incident WHERE id=?", Timestamp.class, old)
                .toInstant())
        .isEqualTo(closed);
  }
}
