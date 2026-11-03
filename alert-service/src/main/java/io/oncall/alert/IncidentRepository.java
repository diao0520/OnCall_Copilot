package io.oncall.alert;

import io.oncall.common.BusinessException;
import java.sql.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Repository;

@Repository
public class IncidentRepository {
  public static final RowMapper<IncidentView> MAPPER =
      (rs, n) ->
          new IncidentView(
              rs.getString("id"),
              rs.getString("title"),
              rs.getString("severity"),
              rs.getString("status"),
              rs.getString("service"),
              rs.getString("environment"),
              rs.getString("cluster_name"),
              rs.getString("namespace_name"),
              rs.getInt("alert_count"),
              rs.getLong("version"),
              rs.getString("assignee_id"),
              rs.getTimestamp("first_occurred_at").toInstant(),
              rs.getTimestamp("last_observed_at").toInstant());
  private final JdbcTemplate jdbc;
  private final ScopeAccess access;

  public IncidentRepository(JdbcTemplate jdbc, ScopeAccess access) {
    this.jdbc = jdbc;
    this.access = access;
  }

  public IncidentView get(String id, Authentication auth) {
    var rows = jdbc.query("SELECT * FROM incident WHERE id=?", MAPPER, id);
    if (rows.isEmpty()) throw new BusinessException(404, "INCIDENT_NOT_FOUND", "事件不存在");
    IncidentView incident = rows.getFirst();
    access.require(auth, incident.service(), incident.environment());
    return incident;
  }

  public record Page(List<IncidentView> items, long total, int page, int size) {}

  public Page list(
      int page, int size, String status, String environment, String service, Authentication auth) {
    List<Object> args = new ArrayList<>();
    StringBuilder where = new StringBuilder(" WHERE 1=1");
    if (!access.admin(auth)) {
      appendSet(where, args, "service", access.services());
      appendSet(where, args, "environment", access.environments());
    }
    appendFilter(where, args, "status", status);
    appendFilter(where, args, "environment", environment);
    appendFilter(where, args, "service", service);
    Long total =
        jdbc.queryForObject("SELECT COUNT(*) FROM incident" + where, Long.class, args.toArray());
    List<Object> paged = new ArrayList<>(args);
    paged.add(size);
    paged.add((long) (page - 1) * size);
    var items =
        jdbc.query(
            "SELECT * FROM incident"
                + where
                + " ORDER BY last_observed_at DESC,id LIMIT ? OFFSET ?",
            MAPPER,
            paged.toArray());
    return new Page(List.copyOf(items), total == null ? 0 : total, page, size);
  }

  private void appendFilter(StringBuilder sql, List<Object> args, String column, String value) {
    if (value != null && !value.isBlank()) {
      sql.append(" AND ").append(column).append("=?");
      args.add(value);
    }
  }

  private void appendSet(StringBuilder sql, List<Object> args, String column, Set<String> values) {
    if (values.isEmpty()) {
      sql.append(" AND 1=0");
      return;
    }
    sql.append(" AND ")
        .append(column)
        .append(" IN (")
        .append(String.join(",", Collections.nCopies(values.size(), "?")))
        .append(")");
    args.addAll(values);
  }

  public void timeline(String id, String type, String summary, String actor) {
    jdbc.update(
        "INSERT INTO incident_timeline(id,incident_id,event_type,summary,actor_id,occurred_at) VALUES(?,?,?,?,?,?)",
        UUID.randomUUID().toString(),
        id,
        type,
        summary,
        actor,
        Timestamp.from(java.time.Instant.now()));
  }
}
