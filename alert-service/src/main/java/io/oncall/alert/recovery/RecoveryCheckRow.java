/*
 * Copyright 2026 mumu
 *
 * Licensed under the MIT + NO CLAUDE License (MITNC-1.0).
 * SPDX-License-Identifier: LicenseRef-MITNC-1.0
 *
 * You may obtain a copy of the License at
 *
 *     https://github.com/the-shop/mitnc/blob/main/LICENSE
 *
 * Section 2 (NO CLAUDE EXCLUSION AND RESERVATION OF RIGHTS) applies:
 * no license, permission, or right of any kind is granted to any Excluded Party.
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
