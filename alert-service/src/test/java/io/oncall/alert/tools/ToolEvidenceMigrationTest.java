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
package io.oncall.alert.tools;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class ToolEvidenceMigrationTest {
  @Test
  void backfillsHistoricalEvidenceWithoutChangingReferencesOrPayload() {
    var dataSource =
        new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
    var flyway =
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration/common");
    flyway.target("36").load().migrate();
    var jdbc = new JdbcTemplate(dataSource);
    var observed = Timestamp.from(Instant.parse("2026-11-20T08:15:30.123456Z"));
    jdbc.update(
        "INSERT INTO incident(id,group_key,title,severity,status,service,environment,cluster_name,namespace_name,first_occurred_at,last_observed_at) VALUES ('incident','group','title','SEV2','OPEN','order','dev','test','test',?,?)",
        observed,
        observed);
    jdbc.update(
        "INSERT INTO diagnosis_session(id,incident_id,requested_by,status,stage,snapshot_json,evidence_json,model,provider,prompt_version,attempt,created_at) VALUES ('session','incident','admin','COMPLETED','COMPLETED','{}','[]','fixture','LOCAL','fixture',1,?)",
        observed);
    for (var original :
        Map.of("metric", "METRIC_OBSERVATION", "logs", "LOG_SAMPLE", "knowledge", "KB_REFERENCE")
            .entrySet()) {
      jdbc.update(
          "INSERT INTO tool_call(id,session_id,incident_id,requested_by,service,environment,tool_name,status,observations_json,query_start_at,query_end_at,started_at) VALUES (?,'session','incident','admin','order','dev',?,'SUCCESS','[]',?,?,?)",
          original.getKey(),
          original.getKey(),
          observed,
          observed,
          observed);
      jdbc.update(
          "INSERT INTO tool_evidence(id,tool_call_id,session_id,incident_id,target_version,service,environment,source_type,origin,status,summary,observed_at,query_start_at,query_end_at,result_hash,observations_json) VALUES (?,?,'session','incident',0,'order','dev',?,'REAL_LOCAL','SUCCESS','original summary',?,?,?,'original hash','[]')",
          original.getKey(),
          original.getKey(),
          original.getValue(),
          observed,
          observed,
          observed);
    }
    flyway.target("38").load().migrate();
    var rows =
        jdbc.queryForList(
            "SELECT id,tool_call_id,summary,result_hash,sensitivity,expiry_at FROM tool_evidence");
    assertThat(rows).hasSize(3);
    var expectedExpiry = Timestamp.from(observed.toInstant().plusSeconds(86400));
    for (var row : rows) {
      assertThat(row.get("tool_call_id")).isEqualTo(row.get("id"));
      assertThat(row.get("summary")).isEqualTo("original summary");
      assertThat(row.get("result_hash")).isEqualTo("original hash");
      assertThat(row.get("sensitivity"))
          .isEqualTo("logs".equals(row.get("id")) ? "RESTRICTED" : "INTERNAL");
      assertThat(row.get("expiry_at"))
          .isEqualTo("knowledge".equals(row.get("id")) ? null : expectedExpiry);
    }
  }
}
