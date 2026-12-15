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

import static org.assertj.core.api.Assertions.*;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class OutboxMetricsTest {
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private JdbcTemplate jdbc;
  private OutboxMetrics metrics;

  @BeforeEach
  void setup() {
    var source =
        new DriverManagerDataSource(
            "jdbc:h2:mem:outbox-metrics-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    jdbc = new JdbcTemplate(source);
    jdbc.execute("CREATE TABLE outbox_event (status VARCHAR(24), created_at TIMESTAMP(6))");
    jdbc.execute("CREATE TABLE ticket_outbox (status VARCHAR(24), created_at TIMESTAMP(6))");
    metrics =
        new OutboxMetrics(
            new AlertOutbox(
                jdbc,
                null,
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(source)),
            meters);
  }

  @Test
  void gaugesIncludeRetriesAndLeasesAndExcludePublishedAndDeadLetters() {
    Instant now = Instant.now();
    insert("outbox_event", "PENDING", now.minusSeconds(10));
    insert("outbox_event", "PUBLISHING", now.minusSeconds(60));
    insert("outbox_event", "PUBLISHED", now.minusSeconds(1000));
    insert("outbox_event", "DLQ", now.minusSeconds(900));
    insert("ticket_outbox", "NEW", now.minusSeconds(120));
    insert("ticket_outbox", "PENDING", now.minusSeconds(40));
    insert("ticket_outbox", "PUBLISHING", now.minusSeconds(20));
    metrics.refreshBacklogs();

    assertThat(gauge("oncall.outbox.backlog", "alert")).isEqualTo(2);
    assertThat(gauge("oncall.outbox.oldest.pending.age", "alert")).isBetween(59.0, 70.0);
    assertThat(gauge("oncall.outbox.backlog", "ticket")).isEqualTo(3);
    assertThat(gauge("oncall.outbox.oldest.pending.age", "ticket")).isBetween(119.0, 130.0);

    jdbc.update("UPDATE outbox_event SET status='PUBLISHED'");
    jdbc.execute("DROP TABLE ticket_outbox");
    metrics.refreshBacklogs();
    assertThat(gauge("oncall.outbox.backlog", "alert")).isZero();
    assertThat(gauge("oncall.outbox.oldest.pending.age", "alert")).isZero();
    assertThat(gauge("oncall.outbox.backlog", "ticket")).isNaN();
    assertThat(gauge("oncall.outbox.oldest.pending.age", "ticket")).isNaN();
  }

  @Test
  void countsEachTransportOutcomeByQueueAndPreservesFailures() throws Exception {
    var expected = new IOException("test send failed");
    assertThatThrownBy(
            () ->
                metrics.publish(
                    OutboxMetrics.Queue.ALERT,
                    () -> {
                      throw expected;
                    }))
        .isSameAs(expected);
    metrics.publish(OutboxMetrics.Queue.ALERT, () -> {});
    metrics.publish(OutboxMetrics.Queue.TICKET, () -> {});
    assertThat(attempts("alert", "failure")).isEqualTo(1);
    assertThat(attempts("alert", "success")).isEqualTo(1);
    assertThat(attempts("ticket", "failure")).isZero();
    assertThat(attempts("ticket", "success")).isEqualTo(1);
  }

  private void insert(String table, String status, Instant createdAt) {
    jdbc.update("INSERT INTO " + table + " VALUES (?,?)", status, Timestamp.from(createdAt));
  }

  private double gauge(String name, String queue) {
    return meters.get(name).tag("outbox", queue).gauge().value();
  }

  private double attempts(String queue, String outcome) {
    return meters
        .get("oncall.outbox.publish.attempts")
        .tags("outbox", queue, "outcome", outcome)
        .counter()
        .count();
  }
}
