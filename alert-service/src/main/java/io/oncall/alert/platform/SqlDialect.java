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

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import org.springframework.jdbc.core.JdbcTemplate;

/** Shared SQL syntax used by MySQL and the local H2 MySQL-compatible profile. */
public final class SqlDialect {
  public static final String CURRENT_TIMESTAMP = "CURRENT_TIMESTAMP";
  public static final String CURRENT_TIMESTAMP_MICROS = "CURRENT_TIMESTAMP(6)";
  public static final String CONNECTION_ID_QUERY = "SELECT CONNECTION_ID()";
  public static final String PAGE_LIMIT_OFFSET = " LIMIT ? OFFSET ?";
  public static final String NAMED_PAGE_LIMIT_OFFSET = " LIMIT :size OFFSET :offset";
  public static final String FOR_UPDATE_SKIP_LOCKED = " FOR UPDATE SKIP LOCKED";
  public static final String MYSQL_STRAIGHT_JOIN = "/*! STRAIGHT_JOIN */";
  public static final String MYSQL_DUPLICATE_KEY_UPDATE = " ON DUPLICATE KEY UPDATE ";

  private SqlDialect() {}

  public static Instant databaseNow(JdbcTemplate jdbc) {
    return jdbc.queryForObject("SELECT " + CURRENT_TIMESTAMP_MICROS, Timestamp.class).toInstant();
  }

  /** The inputs are trusted SQL expressions supplied by query definitions in source code. */
  public static String elapsedMicros(String startExpression, String endExpression) {
    return "TIMESTAMPDIFF(MICROSECOND," + startExpression + "," + endExpression + ")";
  }

  public static boolean isMySql(Connection connection) throws SQLException {
    return "MySQL".equalsIgnoreCase(connection.getMetaData().getDatabaseProductName());
  }

  public static String rowLock(boolean shared) {
    return shared ? " FOR SHARE" : " FOR UPDATE";
  }

  public static String mysqlForceIndex(String indexName) {
    if (!indexName.matches("[a-zA-Z_][a-zA-Z0-9_]*"))
      throw new IllegalArgumentException("Invalid SQL index identifier");
    return "/*! FORCE INDEX (" + indexName + ") */";
  }

  public static void setMysqlLockWait(Connection connection, int seconds) throws SQLException {
    try (var statement = connection.createStatement()) {
      statement.execute("SET SESSION innodb_lock_wait_timeout=" + seconds);
    }
  }
}
