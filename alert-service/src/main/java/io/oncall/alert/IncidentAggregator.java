package io.oncall.alert;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class IncidentAggregator {
  private final JdbcTemplate jdbc;
  private final IncidentRepository repository;
  private final io.oncall.alert.notification.NotificationTasks notifications;

  public IncidentAggregator(
      JdbcTemplate jdbc,
      IncidentRepository repository,
      io.oncall.alert.notification.NotificationTasks notifications) {
    this.jdbc = jdbc;
    this.repository = repository;
    this.notifications = notifications;
  }

  public void consume(String eventId) {
    if (!jdbc.queryForList(
            "SELECT event_id FROM incident_alert_rel WHERE event_id=?", String.class, eventId)
        .isEmpty()) return;
    Map<String, Object> e = jdbc.queryForMap("SELECT * FROM alert_event WHERE id=?", eventId);
    String signal = text(e, "signal_key"), state = text(e, "status");
    Instant occurred = time(e, "occurred_at");
    var previous = jdbc.queryForList("SELECT * FROM alert_signal WHERE signal_key=?", signal);
    if (!previous.isEmpty()) {
      Map<String, Object> old = previous.getFirst();
      int comparison = occurred.compareTo(time(old, "latest_occurred_at"));
      if (comparison < 0 || (comparison == 0 && text(old, "latest_status").equals("RESOLVED")))
        return;
    }
    String incidentId = previous.isEmpty() ? null : (String) previous.getFirst().get("incident_id");
    if (state.equals("FIRING")) incidentId = findOrCreateIncident(e);
    if (incidentId != null)
      jdbc.queryForObject(
          "SELECT id FROM incident WHERE id=? FOR UPDATE", String.class, incidentId);
    if (previous.isEmpty())
      jdbc.update(
          "INSERT INTO alert_signal(signal_key,latest_status,latest_occurred_at,incident_id) VALUES(?,?,?,?)",
          signal,
          state,
          Timestamp.from(occurred),
          incidentId);
    else
      jdbc.update(
          "UPDATE alert_signal SET latest_status=?,latest_occurred_at=?,incident_id=? WHERE signal_key=?",
          state,
          Timestamp.from(occurred),
          incidentId,
          signal);
    if (incidentId != null) relate(incidentId, e);
  }

  private String findOrCreateIncident(Map<String, Object> event) {
    String group = text(event, "group_key");
    var active =
        jdbc.queryForList(
            "SELECT incident_id FROM active_incident_group WHERE group_key=?", String.class, group);
    if (!active.isEmpty()) return active.getFirst();
    String id = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO incident(id,group_key,title,severity,status,service,environment,cluster_name,namespace_name,first_occurred_at,last_observed_at) VALUES(?,?,?,?,'OPEN',?,?,?,?,?,?)",
        id,
        group,
        text(event, "title"),
        text(event, "severity"),
        text(event, "service"),
        text(event, "environment"),
        text(event, "cluster_name"),
        text(event, "namespace_name"),
        event.get("occurred_at"),
        event.get("occurred_at"));
    jdbc.update("INSERT INTO active_incident_group(group_key,incident_id) VALUES(?,?)", group, id);
    repository.timeline(id, "INCIDENT_CREATED", "收到告警，创建待认领事件", "system");
    notifications.enqueue(id);
    return id;
  }

  private void relate(String id, Map<String, Object> event) {
    var current = jdbc.queryForMap("SELECT * FROM incident WHERE id=? FOR UPDATE", id);
    jdbc.update(
        "INSERT INTO incident_alert_rel(incident_id,event_id) VALUES(?,?)", id, text(event, "id"));
    Instant occurred = time(event, "occurred_at");
    Instant first =
        occurred.isBefore(time(current, "first_occurred_at"))
            ? occurred
            : time(current, "first_occurred_at");
    Instant last =
        occurred.isAfter(time(current, "last_observed_at"))
            ? occurred
            : time(current, "last_observed_at");
    String severity =
        rank(text(event, "severity")) < rank(text(current, "severity"))
            ? text(event, "severity")
            : text(current, "severity");
    int count = ((Number) current.get("alert_count")).intValue();
    jdbc.update(
        "UPDATE incident SET alert_count=alert_count+1,version=version+?,severity=?,first_occurred_at=?,last_observed_at=? WHERE id=?",
        count == 0 ? 0 : 1,
        severity,
        Timestamp.from(first),
        Timestamp.from(last),
        id);
    repository.timeline(
        id,
        event.get("status").equals("RESOLVED") ? "ALERT_RESOLVED" : "ALERT_GROUPED",
        event.get("status").equals("RESOLVED")
            ? "收到源恢复信号，仍需独立恢复验证"
            : "按 environment/cluster/namespace/service/alertName 聚合告警",
        "system");
  }

  private int rank(String severity) {
    return switch (severity) {
      case "SEV1" -> 1;
      case "SEV2" -> 2;
      case "SEV3" -> 3;
      case "SEV4" -> 4;
      default -> 5;
    };
  }

  private String text(Map<String, Object> row, String key) {
    return (String) row.get(key);
  }

  private Instant time(Map<String, Object> row, String key) {
    return ((Timestamp) row.get(key)).toInstant();
  }
}
