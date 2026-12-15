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
package io.oncall.alert.ingest;

import io.oncall.alert.security.ManagementModels;
import io.oncall.alert.security.ManagementModels.SourceView;
import io.oncall.alert.platform.SqlDialect;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class AlertSourceWrites {
  private final JdbcTemplate jdbc;

  public AlertSourceWrites(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void save(
      String code,
      String displayName,
      boolean enabled,
      String sourceType,
      String environment,
      String cluster,
      String namespace,
      long version,
      boolean create) {
    if (create)
      jdbc.update(
          "INSERT INTO alert_source(code,display_name,enabled,source_type,environment,cluster_name,namespace_name,version) VALUES(?,?,?,?,?,?,?,?)",
          code,
          displayName,
          enabled,
          sourceType,
          environment,
          cluster,
          namespace,
          version);
    else
      jdbc.update(
          "UPDATE alert_source SET display_name=?,enabled=?,source_type=?,environment=?,cluster_name=?,namespace_name=?,version=? WHERE code=?",
          displayName,
          enabled,
          sourceType,
          environment,
          cluster,
          namespace,
          version,
          code);
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void initializeSkyWalking(String environment, String cluster, String namespace) {
    jdbc.update(
        "UPDATE alert_source SET environment=?,cluster_name=?,namespace_name=? WHERE code='skywalking-demo' AND environment='' AND version=0",
        environment,
        cluster,
        namespace);
  }

  public List<SourceView> sources() {
    return jdbc.query("SELECT * FROM alert_source ORDER BY code", this::source);
  }

  public SourceView lockSource(String code) {
    var rows = jdbc.query("SELECT * FROM alert_source WHERE code=? FOR UPDATE", this::source, code);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  private SourceView source(ResultSet row, int index) throws SQLException {
    return new SourceView(
        row.getString("code"),
        row.getString("display_name"),
        row.getBoolean("enabled"),
        row.getString("source_type"),
        row.getString("environment"),
        row.getString("cluster_name"),
        row.getString("namespace_name"),
        row.getLong("version"));
  }

  public boolean lockEnabled(String code) {
    var rows =
        jdbc.queryForList(
            "SELECT enabled FROM alert_source WHERE code=? FOR UPDATE", Boolean.class, code);
    return !rows.isEmpty() && rows.getFirst();
  }

  public void lockManagement() {
    jdbc.queryForObject("SELECT id FROM dispatcher_lock WHERE id=1 FOR UPDATE", Integer.class);
  }

  public boolean hasEvents(String code) {
    return jdbc.queryForObject(
            "SELECT COUNT(*) FROM alert_event WHERE source_code=?", Long.class, code)
        > 0;
  }

  public Long mysqlConnectionId() {
    return jdbc.execute(
        (ConnectionCallback<Long>)
            connection -> {
              if (!SqlDialect.isMySql(connection)) return null;
              try (var statement = connection.createStatement();
                  var row = statement.executeQuery(SqlDialect.CONNECTION_ID_QUERY)) {
                return row.next() ? row.getLong(1) : null;
              }
            });
  }

  public void deleteExpiredNonces(String source, Instant now) {
    jdbc.update(
        "DELETE FROM webhook_nonce WHERE source_code=? AND expires_at<?",
        source,
        Timestamp.from(now));
  }

  public boolean nonceExists(String source, String nonce) {
    return !jdbc.queryForList(
            "SELECT nonce FROM webhook_nonce WHERE source_code=? AND nonce=?",
            String.class,
            source,
            nonce)
        .isEmpty();
  }

  public void insertNonce(String source, String nonce, Instant expiresAt) {
    jdbc.update(
        "INSERT INTO webhook_nonce(source_code,nonce,expires_at) VALUES(?,?,?)",
        source,
        nonce,
        Timestamp.from(expiresAt));
  }

  public List<String> priorGroups(String signalKey) {
    return jdbc.queryForList(
        "SELECT group_key FROM alert_event WHERE signal_key=?", String.class, signalKey);
  }

  public record ExistingEvent(String id, String payloadHash) {}

  public ExistingEvent existingEvent(String source, String dedupeKey) {
    var rows =
        jdbc.query(
            "SELECT id,payload_hash FROM alert_event WHERE source_code=? AND dedupe_key=?",
            (row, index) -> new ExistingEvent(row.getString("id"), row.getString("payload_hash")),
            source,
            dedupeKey);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  public void insertEvent(
      String id,
      String source,
      GenericAlert a,
      String hash,
      Instant now,
      String severity,
      String snapshot) {
    jdbc.update(
        "INSERT INTO alert_event(id,source_code,dedupe_key,signal_key,group_key,payload_hash,source_event_id,status,severity,title,alert_name,service,environment,cluster_name,namespace_name,instance,occurred_at,received_at,rule_snapshot_json) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
        id,
        source,
        a.dedupeKey(source),
        a.signalKey(source),
        a.groupKey(),
        hash,
        a.sourceEventId(),
        a.status(),
        severity,
        a.title().trim(),
        a.alertName(),
        a.service().toLowerCase(Locale.ROOT),
        a.environment(),
        a.cluster(),
        a.namespace() == null ? "" : a.namespace(),
        a.instance(),
        Timestamp.from(a.occurredAt()),
        Timestamp.from(now),
        snapshot);
  }

  public void insertDelivery(
      String id, String source, String eventId, String requestId, boolean duplicate, Instant now) {
    jdbc.update(
        "INSERT INTO alert_delivery(id,source_code,event_id,request_id,duplicate_delivery,received_at) VALUES(?,?,?,?,?,?)",
        id,
        source,
        eventId,
        requestId,
        duplicate,
        Timestamp.from(now));
  }
}
