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
package io.oncall.alert.reliability;

import io.oncall.alert.policy.MaintenanceAudit;
import io.oncall.alert.notification.NotificationChannelAudit;
import io.oncall.alert.platform.SqlDialect;
import io.oncall.alert.tools.ToolTargetAudit;
import java.sql.Timestamp;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class ReliabilityAudit
    implements MaintenanceAudit, ToolTargetAudit, NotificationChannelAudit {
  private final NamedParameterJdbcTemplate jdbc;

  public ReliabilityAudit(NamedParameterJdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public void record(
      String actor, String action, String target, String reason, Timestamp occurredAt) {
    jdbc.update(
        "INSERT INTO reliability_audit(id,actor_id,action,target_id,reason,created_at) VALUES(:id,:actor,:action,:target,:reason,:occurredAt)",
        entry(actor, action, target, reason).addValue("occurredAt", occurredAt));
  }

  @Override
  public void recordUsingDatabaseClock(String actor, String action, String target, String reason) {
    jdbc.update(
        "INSERT INTO reliability_audit(id,actor_id,action,target_id,reason,created_at) VALUES(:id,:actor,:action,:target,:reason,%s)"
            .formatted(SqlDialect.CURRENT_TIMESTAMP),
        entry(actor, action, target, reason));
  }

  private MapSqlParameterSource entry(String actor, String action, String target, String reason) {
    return new MapSqlParameterSource("id", UUID.randomUUID().toString())
        .addValue("actor", actor)
        .addValue("action", action)
        .addValue("target", target)
        .addValue("reason", reason);
  }
}
