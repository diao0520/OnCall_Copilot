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
package io.oncall.alert.tickets;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

class DispositionMigrationTest {
  @Test
  void migrationPreservesFullLegacyDispositionWithoutInventingItsSubmitter() {
    var source =
        new DriverManagerDataSource(
            "jdbc:h2:mem:legacy-" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
    var jdbc = new JdbcTemplate(source);
    jdbc.execute("CREATE TABLE incident(id VARCHAR(36) PRIMARY KEY)");
    jdbc.execute(
        "CREATE TABLE work_order(id VARCHAR(36) PRIMARY KEY,version BIGINT,actual_actions LONGTEXT,action_result LONGTEXT,evidence LONGTEXT,performed_at TIMESTAMP(6),updated_at TIMESTAMP(6))");
    Instant performed = Instant.parse("2026-11-01T00:00:00Z");
    jdbc.update(
        "INSERT INTO work_order VALUES(?,?,?,?,?,?,?)",
        "legacy-order",
        7,
        "Full old body",
        "Old result",
        "Old evidence",
        Timestamp.from(performed),
        Timestamp.from(performed.plusSeconds(30)));
    new ResourceDatabasePopulator(
            new ClassPathResource(
                "db/migration/common/V28__incident_notes_and_disposition_history.sql"))
        .execute(source);
    var row = jdbc.queryForMap("SELECT * FROM work_order_disposition");
    assertThat(row.get("actual_actions")).isEqualTo("Full old body");
    assertThat(row.get("action_result")).isEqualTo("Old result");
    assertThat(row.get("evidence")).isEqualTo("Old evidence");
    assertThat(((Number) row.get("work_order_version")).longValue()).isEqualTo(7);
    assertThat(row.get("actor_id")).isEqualTo("migration");
    assertThat(row.get("performed_at")).isEqualTo(Timestamp.from(performed));
    assertThat(row.get("reason").toString()).contains("original submitter is unavailable");
  }
}
