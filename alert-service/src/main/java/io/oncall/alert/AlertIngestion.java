package io.oncall.alert;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.oncall.common.BusinessException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AlertIngestion {
  private final JdbcTemplate jdbc;
  private final ObjectMapper mapper;

  public AlertIngestion(JdbcTemplate jdbc, ObjectMapper mapper) {
    this.jdbc = jdbc;
    this.mapper = mapper;
  }

  public record Accepted(String ingestId, int acceptedCount, boolean duplicateDelivery) {}

  @Transactional
  public Accepted accept(String source, String nonce, GenericAlert alert, String requestId) {
    return acceptBatch(source, nonce, List.of(alert), requestId);
  }

  @Transactional
  public Accepted acceptBatch(
      String source, String nonce, List<GenericAlert> alerts, String requestId) {
    if (alerts == null || alerts.isEmpty() || alerts.size() > 100)
      throw new BusinessException(400, "INVALID_BATCH", "告警批次须为1到100条");
    var sources =
        jdbc.queryForList(
            "SELECT enabled FROM alert_source WHERE code=? FOR UPDATE", Boolean.class, source);
    if (sources.isEmpty() || !sources.getFirst())
      throw new BusinessException(403, "SOURCE_DISABLED", "来源不存在或未启用");
    Instant now = Instant.now();
    jdbc.update(
        "DELETE FROM webhook_nonce WHERE source_code=? AND expires_at<?",
        source,
        Timestamp.from(now));
    if (!jdbc.queryForList(
            "SELECT nonce FROM webhook_nonce WHERE source_code=? AND nonce=?",
            String.class,
            source,
            nonce)
        .isEmpty()) throw new BusinessException(409, "NONCE_REPLAY", "该投递已使用相同nonce");
    jdbc.update(
        "INSERT INTO webhook_nonce(source_code,nonce,expires_at) VALUES(?,?,?)",
        source,
        nonce,
        Timestamp.from(now.plusSeconds(600)));
    String ingestId = UUID.randomUUID().toString();
    boolean allDuplicate = true;
    for (int index = 0; index < alerts.size(); index++)
      allDuplicate =
          persist(
                  source,
                  alerts.get(index),
                  requestId,
                  index == 0 ? ingestId : UUID.randomUUID().toString(),
                  now)
              && allDuplicate;
    return new Accepted(ingestId, alerts.size(), allDuplicate);
  }

  private boolean persist(
      String source, GenericAlert alert, String requestId, String ingestId, Instant now) {
    var priorGroups =
        jdbc.queryForList(
            "SELECT group_key FROM alert_event WHERE signal_key=?",
            String.class,
            alert.signalKey(source));
    if (priorGroups.stream().anyMatch(group -> !group.equals(alert.groupKey())))
      throw new BusinessException(409, "EVENT_SCOPE_CONFLICT", "同一告警周期不允许跨服务、环境或集群更新");
    String hash = payloadHash(alert);
    var existing =
        jdbc.queryForList(
            "SELECT id,payload_hash FROM alert_event WHERE source_code=? AND dedupe_key=?",
            source,
            alert.dedupeKey(source));
    boolean duplicate = !existing.isEmpty();
    if (duplicate && !hash.equals(existing.getFirst().get("payload_hash")))
      throw new BusinessException(409, "EVENT_PAYLOAD_CONFLICT", "同一业务事件内容发生变化，请提供新的事件标识或周期");
    String eventId =
        duplicate ? (String) existing.getFirst().get("id") : UUID.randomUUID().toString();
    if (!duplicate) insertEvent(eventId, source, alert, hash, now);
    jdbc.update(
        "INSERT INTO alert_delivery(id,source_code,event_id,request_id,duplicate_delivery,received_at) VALUES(?,?,?,?,?,?)",
        ingestId,
        source,
        eventId,
        requestId,
        duplicate,
        Timestamp.from(now));
    return duplicate;
  }

  private String payloadHash(GenericAlert alert) {
    try {
      return Digests.sha256(mapper.writeValueAsString(alert));
    } catch (JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }

  private void insertEvent(String id, String source, GenericAlert a, String hash, Instant now) {
    jdbc.update(
        "INSERT INTO alert_event(id,source_code,dedupe_key,signal_key,group_key,payload_hash,source_event_id,status,severity,title,alert_name,service,environment,cluster_name,namespace_name,instance,occurred_at,received_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
        id,
        source,
        a.dedupeKey(source),
        a.signalKey(source),
        a.groupKey(),
        hash,
        a.sourceEventId(),
        a.status(),
        a.mappedSeverity(),
        a.title().trim(),
        a.alertName(),
        a.service().toLowerCase(Locale.ROOT),
        a.environment(),
        a.cluster(),
        a.namespace() == null ? "" : a.namespace(),
        a.instance(),
        Timestamp.from(a.occurredAt()),
        Timestamp.from(now));
    jdbc.update(
        "INSERT INTO outbox_event(id,event_id,alert_event_id,status,next_attempt_at,created_at) VALUES(?,?,?,'PENDING',?,?)",
        UUID.randomUUID().toString(),
        UUID.randomUUID().toString(),
        id,
        Timestamp.from(now),
        Timestamp.from(now));
  }
}
