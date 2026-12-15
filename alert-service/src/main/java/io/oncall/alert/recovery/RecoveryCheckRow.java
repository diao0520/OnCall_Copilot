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

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import org.springframework.jdbc.core.RowMapper;

/** The persisted recovery check, including the context and lease used to validate its result. */
record RecoveryCheckRow(
    String id,
    String workOrderId,
    String incidentId,
    String ruleId,
    long ruleVersion,
    long workOrderVersion,
    long incidentFiringCount,
    String service,
    String environment,
    String severity,
    String targetId,
    Long targetVersion,
    String requestedBy,
    String status,
    String result,
    String errorCode,
    Instant windowStart,
    Instant windowEnd,
    Instant createdAt,
    Instant completedAt,
    Instant validUntil,
    String claimToken,
    Instant leaseUntil) {
  static final RowMapper<RecoveryCheckRow> MAPPER =
      (row, index) ->
          new RecoveryCheckRow(
              row.getString("id"),
              row.getString("work_order_id"),
              row.getString("incident_id"),
              row.getString("rule_id"),
              row.getLong("rule_version"),
              row.getLong("work_order_version"),
              row.getLong("incident_firing_count"),
              row.getString("service"),
              row.getString("environment"),
              row.getString("severity"),
              row.getString("target_id"),
              nullableLong(row, "target_version"),
              row.getString("requested_by"),
              row.getString("status"),
              row.getString("result"),
              row.getString("error_code"),
              time(row, "window_start"),
              time(row, "window_end"),
              time(row, "created_at"),
              time(row, "completed_at"),
              time(row, "valid_until"),
              row.getString("claim_token"),
              time(row, "lease_until"));

  private static Long nullableLong(ResultSet row, String column) throws SQLException {
    long value = row.getLong(column);
    return row.wasNull() ? null : value;
  }

  private static Instant time(ResultSet row, String column) throws SQLException {
    var value = row.getTimestamp(column);
    return value == null ? null : value.toInstant();
  }
}
