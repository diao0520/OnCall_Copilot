package io.oncall.alert.diagnosis;

import static io.oncall.alert.diagnosis.DiagnosisModels.*;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.*;
import io.oncall.alert.*;
import io.oncall.alert.diagnosis.model.DiagnosisModelGateway;
import io.oncall.alert.knowledge.*;
import io.oncall.alert.tools.ToolEvidenceService;
import io.oncall.common.BusinessException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class DiagnosisService {
  static final Set<String> ACTIVE = Set.of("QUEUED", "RETRIEVING", "GENERATING");
  static final Set<String> TERMINAL = Set.of("COMPLETED", "FAILED", "PARTIAL", "CANCELLED");
  private final JdbcTemplate jdbc;
  private final IncidentRepository incidents;
  private final KnowledgeRepository knowledge;
  private final DiagnosisModelGateway gateway;
  private final ObjectMapper mapper;
  private final TransactionTemplate tx;
  private final ToolEvidenceService tools;

  public DiagnosisService(
      JdbcTemplate jdbc,
      IncidentRepository incidents,
      KnowledgeRepository knowledge,
      DiagnosisModelGateway gateway,
      ObjectMapper mapper,
      PlatformTransactionManager manager,
      ToolEvidenceService tools) {
    this.jdbc = jdbc;
    this.incidents = incidents;
    this.knowledge = knowledge;
    this.gateway = gateway;
    this.mapper = mapper;
    this.tx = new TransactionTemplate(manager);
    this.tools = tools;
  }

  public Snapshot preview(String id, Authentication auth) {
    return tx.execute(
        t -> {
          incidents.get(id, auth);
          jdbc.queryForObject("SELECT id FROM incident WHERE id=? FOR UPDATE", String.class, id);
          return snapshot(incidents.get(id, auth));
        });
  }

  private Snapshot snapshot(IncidentView incident) {
    var alerts =
        jdbc.query(
            "SELECT e.* FROM alert_event e JOIN incident_alert_rel r ON r.event_id=e.id WHERE r.incident_id=? ORDER BY e.occurred_at DESC,e.id LIMIT 30",
            (r, n) ->
                new AlertSnapshot(
                    r.getString("id"),
                    r.getString("title"),
                    r.getString("alert_name"),
                    r.getString("severity"),
                    r.getString("status"),
                    r.getString("instance"),
                    r.getTimestamp("occurred_at").toInstant()),
            incident.incidentId());
    int total =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM incident_alert_rel WHERE incident_id=?",
            Integer.class,
            incident.incidentId());
    return new Snapshot(
        incident, List.copyOf(alerts), total, alerts.size(), total > alerts.size(), Instant.now());
  }

  public Session start(String incidentId, Start request, String key, Authentication auth) {
    if (key == null || !key.matches("[A-Za-z0-9._:-]{1,100}"))
      throw error(400, "IDEMPOTENCY_KEY_REQUIRED");
    String id =
        tx.execute(
            t -> {
              lock();
              var incident = incidents.get(incidentId, auth);
              String requestKey = Digests.sha256(auth.getName() + "\n" + key),
                  hash =
                      Digests.sha256(
                          incidentId + "\n" + request.expectedVersion() + "\n" + request.retryOf());
              var prior =
                  jdbc.queryForList(
                      "SELECT session_id,payload_hash FROM diagnosis_request WHERE request_key=?",
                      requestKey);
              if (!prior.isEmpty()) {
                if (!hash.equals(prior.getFirst().get("payload_hash")))
                  throw error(409, "DIAGNOSIS_IDEMPOTENCY_CONFLICT");
                return (String) prior.getFirst().get("session_id");
              }
              jdbc.queryForObject(
                  "SELECT id FROM incident WHERE id=? FOR UPDATE", String.class, incidentId);
              incident = incidents.get(incidentId, auth);
              if (request.expectedVersion() == null
                  || request.expectedVersion() != incident.version())
                throw error(409, "INCIDENT_VERSION_CONFLICT");
              if (Set.of("RESOLVED", "CLOSED").contains(incident.status()))
                throw error(409, "INCIDENT_DIAGNOSIS_NOT_ALLOWED");
              int attempt = 1;
              if (request.retryOf() != null) {
                var parent = row(request.retryOf());
                if (!incidentId.equals(parent.get("incident_id")))
                  throw error(409, "DIAGNOSIS_RETRY_INCIDENT_MISMATCH");
                authorizeMutation(parent, auth);
                if (!TERMINAL.contains(parent.get("status")))
                  throw error(409, "DIAGNOSIS_RETRY_NOT_TERMINAL");
                attempt = ((Number) parent.get("attempt")).intValue() + 1;
                if (attempt > 3) throw error(429, "DIAGNOSIS_RETRY_LIMIT");
              }
              var active =
                  jdbc.queryForList(
                      "SELECT id FROM diagnosis_session WHERE incident_id=? AND status IN ('QUEUED','RETRIEVING','GENERATING') ORDER BY created_at LIMIT 1",
                      incidentId);
              String sessionId;
              if (!active.isEmpty()) sessionId = (String) active.getFirst().get("id");
              else {
                int queued =
                    jdbc.queryForObject(
                        "SELECT COUNT(*) FROM diagnosis_session WHERE status IN ('QUEUED','RETRIEVING','GENERATING')",
                        Integer.class);
                if (queued >= 20) throw error(429, "DIAGNOSIS_QUEUE_FULL");
                int recent =
                    jdbc.queryForObject(
                        "SELECT COUNT(*) FROM diagnosis_session WHERE incident_id=? AND created_at>?",
                        Integer.class,
                        incidentId,
                        Timestamp.from(Instant.now().minusSeconds(3600)));
                if (recent >= 10) throw error(429, "DIAGNOSIS_INCIDENT_RATE_LIMIT");
                sessionId = UUID.randomUUID().toString();
                var snapshot = snapshot(incident);
                jdbc.update(
                    "INSERT INTO diagnosis_session(id,incident_id,requested_by,status,stage,snapshot_json,evidence_json,model,provider,prompt_version,retry_of,attempt,created_at) VALUES(?,?,?,'QUEUED','QUEUED',?,'[]',?,?,?,?,?,?)",
                    sessionId,
                    incidentId,
                    auth.getName(),
                    json(snapshot),
                    gateway.model(),
                    gateway.provider(),
                    gateway.promptVersion(),
                    request.retryOf(),
                    attempt,
                    Timestamp.from(Instant.now()));
                event(sessionId, "QUEUED", "QUEUED");
              }
              jdbc.update(
                  "INSERT INTO diagnosis_request(request_key,payload_hash,session_id) VALUES(?,?,?)",
                  requestKey,
                  hash,
                  sessionId);
              return sessionId;
            });
    return get(id, auth);
  }

  public List<Session> list(String id, Authentication auth) {
    incidents.get(id, auth);
    return jdbc
        .queryForList(
            "SELECT id FROM diagnosis_session WHERE incident_id=? ORDER BY created_at DESC,id LIMIT 50",
            String.class,
            id)
        .stream()
        .map(s -> get(s, auth))
        .toList();
  }

  public Session get(String id, Authentication auth) {
    var row = row(id);
    incidents.get((String) row.get("incident_id"), auth);
    var evidence = evidence(row);
    boolean current = evidence.stream().allMatch(e -> current(e, auth));
    String status = (String) row.get("status"), errorCode = (String) row.get("error_code");
    JsonNode report = parse((String) row.get("report_json"));
    if (report != null) {
      var inputEvidence =
          tools.list(id, auth).stream()
              .filter(item -> !"KB_REFERENCE".equals(item.sourceType()))
              .toList();
      var available =
          inputEvidence.stream()
              .collect(java.util.stream.Collectors.toMap(item -> item.evidenceId(), item -> item));
      var ids = report.get("toolInputEvidenceIds");
      if (ids != null) {
        if (!ids.isArray() || ids.size() > 5) current = false;
        else
          for (var source : ids) {
            var item = available.get(source.asText());
            if (item == null || !item.current() || !tools.current(item, auth)) {
              current = false;
              break;
            }
          }
      } else if (inputEvidence.stream()
          .anyMatch(item -> !item.current() || !tools.current(item, auth))) current = false;
      if (report.path("toolSources").isArray())
        for (var source : report.path("toolSources")) {
          var item = available.get(source.path("evidenceId").asText());
          if (item == null || !item.current() || !tools.current(item, auth)) {
            current = false;
            break;
          }
        }
    }
    if (!current) {
      report = null;
      if ("COMPLETED".equals(status)) status = "PARTIAL";
      errorCode = "DIAGNOSIS_EVIDENCE_REVOKED";
    }
    var feedback =
        jdbc.queryForList(
            "SELECT feedback_value FROM diagnosis_feedback WHERE session_id=? AND user_id=?",
            String.class,
            id,
            auth.getName());
    return new Session(
        id,
        (String) row.get("incident_id"),
        status,
        (String) row.get("stage"),
        (String) row.get("requested_by"),
        time(row, "created_at"),
        time(row, "completed_at"),
        errorCode,
        (String) row.get("retry_of"),
        ((Number) row.get("attempt")).intValue(),
        (String) row.get("model"),
        (String) row.get("provider"),
        (String) row.get("prompt_version"),
        parse((String) row.get("snapshot_json")),
        current ? evidence : List.of(),
        report,
        feedback.isEmpty() ? null : feedback.getFirst(),
        current);
  }

  public Session cancel(String id, Authentication auth) {
    tx.executeWithoutResult(
        t -> {
          lock();
          var row = row(id);
          authorizeMutation(row, auth);
          if (ACTIVE.contains(row.get("status"))) {
            jdbc.update(
                "UPDATE diagnosis_session SET status='CANCELLED',stage='CANCELLED',completed_at=?,claim_token=NULL WHERE id=?",
                Timestamp.from(Instant.now()),
                id);
            tools.finishRunning(id, "CANCELLED", "TOOL_CANCELLED");
            event(id, "CANCELLED", "CANCELLED");
          }
        });
    return get(id, auth);
  }

  public Session feedback(String id, Feedback request, Authentication auth) {
    var view = get(id, auth);
    if (!Set.of("COMPLETED", "PARTIAL").contains(view.status()))
      throw error(409, "DIAGNOSIS_FEEDBACK_NOT_READY");
    tx.executeWithoutResult(
        t -> {
          lock();
          jdbc.update(
              "DELETE FROM diagnosis_feedback WHERE session_id=? AND user_id=?",
              id,
              auth.getName());
          jdbc.update(
              "INSERT INTO diagnosis_feedback(session_id,user_id,feedback_value,updated_at) VALUES(?,?,?,?)",
              id,
              auth.getName(),
              request.value(),
              Timestamp.from(Instant.now()));
        });
    return get(id, auth);
  }

  public List<Event> events(String id, long after, Authentication auth) {
    get(id, auth);
    return jdbc.query(
        "SELECT sequence_id,status,stage,occurred_at FROM diagnosis_event WHERE session_id=? AND sequence_id>? ORDER BY sequence_id LIMIT 100",
        (r, n) ->
            new Event(
                r.getLong("sequence_id"),
                r.getString("status"),
                r.getString("stage"),
                r.getTimestamp("occurred_at").toInstant()),
        id,
        after);
  }

  void lock() {
    jdbc.queryForObject(
        "SELECT id FROM diagnosis_dispatch_lock WHERE id=1 FOR UPDATE", Integer.class);
  }

  Map<String, Object> row(String id) {
    var rows = jdbc.queryForList("SELECT * FROM diagnosis_session WHERE id=?", id);
    if (rows.isEmpty()) throw error(404, "DIAGNOSIS_NOT_FOUND");
    return rows.getFirst();
  }

  void event(String id, String status, String stage) {
    jdbc.update(
        "INSERT INTO diagnosis_event(session_id,status,stage,occurred_at) VALUES(?,?,?,?)",
        id,
        status,
        stage,
        Timestamp.from(Instant.now()));
  }

  boolean current(KnowledgeSearch.Hit e, Authentication auth) {
    try {
      var doc = knowledge.getAuthorized(e.docId(), auth);
      Instant now = Instant.now(),
          from = KnowledgeRepository.time(doc, "effective_from"),
          to = KnowledgeRepository.time(doc, "effective_to");
      if (!e.versionId().equals(doc.get("active_version_id"))
          || Boolean.TRUE.equals(doc.get("deprecated"))
          || (from != null && from.isAfter(now))
          || (to != null && !to.isAfter(now))) return false;
      return jdbc.queryForObject(
              "SELECT COUNT(*) FROM kb_chunk_meta c JOIN kb_document_version v ON v.id=c.document_version_id WHERE c.id=? AND v.id=? AND v.document_id=? AND v.status='CHUNKED' AND v.review_status='PUBLISHED'",
              Integer.class,
              e.chunkId(),
              e.versionId(),
              e.docId())
          == 1;
    } catch (BusinessException ex) {
      if (ex.status() == 403 || ex.status() == 404) return false;
      throw ex;
    }
  }

  List<KnowledgeSearch.Hit> evidence(Map<String, Object> row) {
    try {
      return mapper.readValue(
          (String) row.get("evidence_json"), new TypeReference<List<KnowledgeSearch.Hit>>() {});
    } catch (Exception e) {
      throw new IllegalStateException("诊断证据数据格式不合法");
    }
  }

  private void authorizeMutation(Map<String, Object> row, Authentication auth) {
    incidents.get((String) row.get("incident_id"), auth);
    if (!auth.getName().equals(row.get("requested_by"))
        && auth.getAuthorities().stream().noneMatch(a -> a.getAuthority().equals("ROLE_ADMIN")))
      throw error(403, "DIAGNOSIS_OWNER_REQUIRED");
  }

  String json(Object value) {
    try {
      return mapper.writeValueAsString(value);
    } catch (Exception e) {
      throw new IllegalStateException("诊断数据序列化失败");
    }
  }

  JsonNode parse(String value) {
    if (value == null) return null;
    try {
      return mapper.readTree(value);
    } catch (Exception e) {
      throw new IllegalStateException("诊断数据读取失败");
    }
  }

  static Instant time(Map<String, Object> row, String key) {
    var value = row.get(key);
    return value == null ? null : ((Timestamp) value).toInstant();
  }

  static BusinessException error(int status, String code) {
    return new BusinessException(status, code, "诊断请求未完成，请检查当前权限、任务状态或稍后重试");
  }
}
