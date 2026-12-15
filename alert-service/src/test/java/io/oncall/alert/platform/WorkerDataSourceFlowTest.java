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
package io.oncall.alert.platform;

import static org.assertj.core.api.Assertions.*;

import com.zaxxer.hikari.HikariDataSource;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(
    properties = {
      "spring.datasource.url=${WORKER_POOL_TEST_DB_URL:jdbc:h2:mem:worker-pools;MODE=MySQL;DB_CLOSE_DELAY=-1}",
      "oncall.datasource.worker.enabled=true",
      "oncall.datasource.worker.maximum-pool-size=1",
      "oncall.datasource.worker.minimum-idle=0",
      "oncall.datasource.web.maximum-pool-size=2",
      "oncall.datasource.web.minimum-idle=0",
      "spring.datasource.hikari.connection-timeout=700",
      "oncall.webhook-secret=test-secret-with-at-least-32-characters",
      "oncall.admin-password=test-admin-password",
      "oncall.operator-password=test-operator-password",
      "oncall.worker-enabled=false",
      "oncall.messaging.mode=local",
      "oncall.notification.enabled=false",
      "oncall.diagnosis.worker-enabled=false",
      "oncall.knowledge.worker-enabled=false",
      "oncall.vector.enabled=false",
      "oncall.recovery.worker-enabled=false",
      "oncall.postmortem.worker-enabled=false"
    })
class WorkerDataSourceFlowTest {
  @Autowired
  @Qualifier("oncallWebDataSource")
  HikariDataSource web;

  @Autowired
  @Qualifier("oncallWorkerDataSource")
  HikariDataSource worker;

  @Autowired DataSource routed;
  @Autowired Flyway flyway;
  @Autowired Environment environment;
  @Autowired JdbcTemplate jdbc;
  @Autowired PlatformTransactionManager manager;

  @Test
  void migratesWebAndWorkerUsesTheSameSchema() {
    if (environment.getProperty("spring.flyway.url") != null) {
      assertThat(flyway.getConfiguration().getDataSource()).isNotSameAs(web);
    } else {
      assertThat(flyway.getConfiguration().getDataSource()).isSameAs(web);
    }
    assertThat(routed).isNotSameAs(web).isNotSameAs(worker);
    assertThat(
            WorkerConnectionScope.call(
                () -> jdbc.queryForObject("SELECT COUNT(*) FROM managed_user", Integer.class)))
        .isGreaterThanOrEqualTo(2);
  }

  @Test
  void saturatedPoolsDoNotBlockEachOther() throws Exception {
    try (var pinnedWorker = worker.getConnection()) {
      assertThat(sessionId()).isPositive();
      assertThatThrownBy(() -> WorkerConnectionScope.call(this::sessionId))
          .isInstanceOf(CannotGetJdbcConnectionException.class);
      assertThat(sessionId()).isPositive();
    }
    try (var pinnedWeb = web.getConnection();
        var secondPinnedWeb = web.getConnection()) {
      assertThat(WorkerConnectionScope.call(this::sessionId)).isPositive();
      assertThatThrownBy(this::sessionId).isInstanceOf(CannotGetJdbcConnectionException.class);
    }
  }

  @Test
  void nestedWorkKeepsItsTransactionConnectionAndOutboxStyleWritesRollBack() {
    var tx = new TransactionTemplate(manager);
    tx.executeWithoutResult(
        status -> {
          Long session = sessionId();
          assertThat(WorkerConnectionScope.call(this::sessionId)).isEqualTo(session);
          assertThat(web.getHikariPoolMXBean().getActiveConnections()).isEqualTo(1);
        });

    String auditId = UUID.randomUUID().toString();
    WorkerConnectionScope.call(
        () ->
            tx.execute(
                status -> {
                  Long session = sessionId();
                  assertThat(worker.getHikariPoolMXBean().getActiveConnections()).isEqualTo(1);
                  tx.executeWithoutResult(
                      nested -> {
                        assertThat(sessionId()).isEqualTo(session);
                        jdbc.update(
                            "INSERT INTO reliability_audit(id,actor_id,action,target_id,reason,created_at) VALUES(?,?,?,?,?,?)",
                            auditId,
                            "worker-test",
                            "ROLLBACK",
                            "demo",
                            "test",
                            Timestamp.from(Instant.now()));
                      });
                  status.setRollbackOnly();
                  return null;
                }));
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM reliability_audit WHERE id=?", Integer.class, auditId))
        .isZero();
    assertThat(WorkerConnectionScope.isWorker()).isFalse();
  }

  private Long sessionId() {
    String sql =
        web.getJdbcUrl().startsWith("jdbc:mysql:")
            ? "SELECT CONNECTION_ID()"
            : "SELECT SESSION_ID()";
    return jdbc.queryForObject(sql, Long.class);
  }
}
