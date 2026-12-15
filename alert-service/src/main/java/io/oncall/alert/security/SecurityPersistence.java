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
package io.oncall.alert.security;

import io.oncall.alert.platform.SqlDialect;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class SecurityPersistence {
  private final JdbcTemplate jdbc;

  public SecurityPersistence(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public record UserRow(
      String username,
      String displayName,
      String passwordHash,
      String role,
      boolean enabled,
      String services,
      String environments,
      String permissions,
      long version,
      Instant lockedUntil,
      int failures) {}

  private UserRow userRow(ResultSet row, int index) throws SQLException {
    Timestamp locked = row.getTimestamp("locked_until");
    return new UserRow(
        row.getString("username"),
        row.getString("display_name"),
        row.getString("password_hash"),
        row.getString("role_name"),
        row.getBoolean("enabled"),
        row.getString("services_json"),
        row.getString("environments_json"),
        row.getString("permissions_json"),
        row.getLong("version"),
        locked == null ? null : locked.toInstant(),
        row.getInt("failed_login_count"));
  }

  UserRow user(String name) {
    var rows = jdbc.query("SELECT * FROM managed_user WHERE username=?", this::userRow, name);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  UserRow lockUser(String name) {
    var rows =
        jdbc.query("SELECT * FROM managed_user WHERE username=? FOR UPDATE", this::userRow, name);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  boolean userExists(String name) {
    return jdbc.queryForObject(
            "SELECT COUNT(*) FROM managed_user WHERE username=?", Integer.class, name)
        > 0;
  }

  void seed(
      String name, String hash, String role, String services, String environments, Instant now) {
    jdbc.update(
        "INSERT INTO managed_user(username,display_name,password_hash,role_name,enabled,services_json,environments_json,version,updated_by,updated_at) VALUES(?,?,?,?,TRUE,?,?,0,'bootstrap',?)",
        name,
        name,
        hash,
        role,
        services,
        environments,
        Timestamp.from(now));
  }

  List<String> enabledUsernames() {
    return jdbc.queryForList(
        "SELECT username FROM managed_user WHERE enabled=TRUE ORDER BY username", String.class);
  }

  void updateFailure(String name, int count, Instant until) {
    jdbc.update(
        "UPDATE managed_user SET failed_login_count=?,locked_until=? WHERE username=?",
        count,
        until == null ? null : Timestamp.from(until),
        name);
  }

  void revokeIfLocked(String name, int maxFailures) {
    jdbc.update(
        "UPDATE auth_session SET revoked=TRUE WHERE username=? AND EXISTS (SELECT 1 FROM managed_user WHERE username=? AND failed_login_count>=?)",
        name,
        name,
        maxFailures);
  }

  void clearFailures(String name) {
    jdbc.update(
        "UPDATE managed_user SET failed_login_count=0,locked_until=NULL WHERE username=?", name);
  }

  void clearExpiredFailures(String name, Instant now) {
    jdbc.update(
        "UPDATE managed_user SET failed_login_count=0,locked_until=NULL WHERE username=? AND (locked_until IS NULL OR locked_until<=?)",
        name,
        Timestamp.from(now));
  }

  void createSession(String hash, String user, long version, Instant now, Instant expires) {
    jdbc.update(
        "INSERT INTO auth_session(token_hash,username,user_version,created_at,expires_at,revoked) VALUES(?,?,?,?,?,FALSE)",
        hash,
        user,
        version,
        Timestamp.from(now),
        Timestamp.from(expires));
  }

  record ActiveSession(String name, long version) {}

  ActiveSession activeSession(String hash, Instant now) {
    var rows =
        jdbc.query(
            "SELECT * FROM auth_session WHERE token_hash=? AND revoked=FALSE AND expires_at>?",
            (row, i) -> new ActiveSession(row.getString("username"), row.getLong("user_version")),
            hash,
            Timestamp.from(now));
    return rows.isEmpty() ? null : rows.getFirst();
  }

  void revokeSession(String hash, String name) {
    jdbc.update(
        "UPDATE auth_session SET revoked=TRUE WHERE token_hash=? AND username=?", hash, name);
  }

  void revokeSessions(String name) {
    jdbc.update("UPDATE auth_session SET revoked=TRUE WHERE username=?", name);
  }

  boolean bumpVersion(String name) {
    return jdbc.update("UPDATE managed_user SET version=version+1 WHERE username=?", name) == 1;
  }

  boolean unlock(String name, long version) {
    return jdbc.update(
            "UPDATE managed_user SET locked_until=NULL,failed_login_count=0,version=version+1 WHERE username=? AND version=?",
            name,
            version)
        == 1;
  }

  void authenticationAudit(String name, String actor, String event, String requestId) {
    jdbc.update(
        "INSERT INTO auth_audit(id,username,actor_id,event_type,request_id,created_at) VALUES(?,?,?,?,?,?)",
        UUID.randomUUID().toString(),
        name,
        actor,
        event,
        requestId == null ? "unknown" : requestId,
        Timestamp.from(Instant.now()));
  }

  void managementAudit(
      String type, String resource, long version, String actor, String snapshot, Instant at) {
    jdbc.update(
        "INSERT INTO management_audit(id,resource_type,resource_id,resource_version,actor_id,snapshot_json,created_at)"
            + " VALUES(?,?,?,?,?,?,?)",
        UUID.randomUUID().toString(),
        type,
        resource,
        version,
        actor,
        snapshot,
        Timestamp.from(at));
  }

  List<UserRow> users() {
    return jdbc.query("SELECT * FROM managed_user ORDER BY username", this::userRow);
  }

  void lockManagement() {
    jdbc.queryForObject("SELECT id FROM dispatcher_lock WHERE id=1 FOR UPDATE", Integer.class);
  }

  void lockUsers() {
    jdbc.queryForList("SELECT username FROM managed_user ORDER BY username FOR UPDATE");
  }

  int enabledAdmins() {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM managed_user WHERE enabled=TRUE AND role_name='ADMIN'",
        Integer.class);
  }

  void saveUser(
      String name,
      String displayName,
      String hash,
      String role,
      boolean enabled,
      String services,
      String environments,
      String permissions,
      long version,
      String actor,
      Instant now,
      boolean create) {
    if (create)
      jdbc.update(
          "INSERT INTO managed_user(username,display_name,password_hash,role_name,enabled,services_json,environments_json,version,updated_by,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?)",
          name,
          displayName,
          hash,
          role,
          enabled,
          services,
          environments,
          version,
          actor,
          Timestamp.from(now));
    else
      jdbc.update(
          "UPDATE managed_user SET display_name=?,password_hash=?,role_name=?,enabled=?,services_json=?,environments_json=?,version=?,updated_by=?,updated_at=? WHERE username=?",
          displayName,
          hash,
          role,
          enabled,
          services,
          environments,
          version,
          actor,
          Timestamp.from(now),
          name);
    jdbc.update("UPDATE managed_user SET permissions_json=? WHERE username=?", permissions, name);
  }

  record AuditRow(
      String id,
      String type,
      String resource,
      long version,
      String actor,
      String snapshot,
      Instant createdAt) {}

  List<AuditRow> audits(String type, String id, int size, int offset) {
    return jdbc.query(
        "SELECT * FROM management_audit WHERE resource_type=? AND resource_id=? ORDER BY created_at DESC,id DESC"
            + SqlDialect.PAGE_LIMIT_OFFSET,
        (row, i) ->
            new AuditRow(
                row.getString("id"),
                row.getString("resource_type"),
                row.getString("resource_id"),
                row.getLong("resource_version"),
                row.getString("actor_id"),
                row.getString("snapshot_json"),
                row.getTimestamp("created_at").toInstant()),
        type,
        id,
        size,
        offset);
  }

  long auditCount(String type, String id) {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM management_audit WHERE resource_type=? AND resource_id=?",
        Long.class,
        type,
        id);
  }
}
