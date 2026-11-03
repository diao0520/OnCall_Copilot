package io.oncall.alert.tools;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.oncall.alert.*;
import io.oncall.alert.knowledge.*;
import io.oncall.alert.tools.ToolModels.*;
import io.oncall.common.BusinessException;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class ToolEvidenceService {
  private static final List<String> PLAN =
      List.of("query_metrics", "query_traces", "search_logs", "health_check", "get_deployment");
  private static final Set<String> STATUSES =
      Set.of("SUCCESS", "PARTIAL", "TIMEOUT", "FAILED", "DENIED", "NOT_CONFIGURED", "CANCELLED");
  private static final Set<String> ORIGINS =
      Set.of("REAL_LOCAL", "REAL_REMOTE", "CONFIGURATION", "MOCK");
  private static final Set<String> SOURCES =
      Set.of(
          "METRIC_OBSERVATION",
          "TRACE_OBSERVATION",
          "LOG_SAMPLE",
          "HEALTH_RESULT",
          "DEPLOYMENT_INFO",
          "KB_REFERENCE");
  private static final Set<String> CODES =
      Set.of(
          "OK",
          "CURRENT_SNAPSHOT_ONLY",
          "BUILD_VERSION_UNKNOWN",
          "NOT_CONFIGURED",
          "TOOL_DENIED",
          "TOOL_SELECTOR_DENIED",
          "TOOL_CONFIG_INVALID",
          "TOOL_REDIRECT_REJECTED",
          "TOOL_HTTP_FAILED",
          "TOOL_TIMEOUT",
          "TOOL_INVALID_RESPONSE",
          "TOOL_RESPONSE_TOO_LARGE",
          "TOOL_INTERRUPTED",
          "TOOL_UNAVAILABLE",
          "TOOL_ENDPOINT_DENIED",
          "TOOL_CANCELLED",
          "TOOL_OUTPUT_INVALID",
          "TOOL_TARGET_CHANGED",
          "TOOL_CONNECTOR_FAILED",
          "TOOL_BUSY",
          "TOOL_NO_DATA",
          "TOOL_PERMISSION_REVOKED");
  private final JdbcTemplate jdbc;
  private final ToolTargetRegistry targets;
  private final ToolGuard guard;
  private final IncidentRepository incidents;
  private final KnowledgeRepository knowledge;
  private final ObjectProvider<ToolConnector> connectors;
  private final UserDetailsService users;
  private final ObjectMapper mapper;
  private final TransactionTemplate tx;
  private final boolean enabled;
  private final ExecutorService executor =
      new ThreadPoolExecutor(
          2,
          2,
          0,
          TimeUnit.SECONDS,
          new ArrayBlockingQueue<>(8),
          task -> {
            Thread thread = new Thread(task, "oncall-readonly-tool");
            thread.setDaemon(true);
            return thread;
          },
          new ThreadPoolExecutor.AbortPolicy());

  public ToolEvidenceService(
      JdbcTemplate jdbc,
      ToolTargetRegistry targets,
      ToolGuard guard,
      IncidentRepository incidents,
      KnowledgeRepository knowledge,
      ObjectProvider<ToolConnector> connectors,
      UserDetailsService users,
      ObjectMapper mapper,
      PlatformTransactionManager manager,
      @Value("${oncall.tools.enabled:false}") boolean enabled) {
    this.jdbc = jdbc;
    this.targets = targets;
    this.guard = guard;
    this.incidents = incidents;
    this.knowledge = knowledge;
    this.connectors = connectors;
    this.users = users;
    this.mapper = mapper;
    this.tx = new TransactionTemplate(manager);
    this.enabled = enabled;
  }

  public boolean isEnabled() {
    return enabled;
  }

  @PreDestroy
  void close() {
    executor.shutdownNow();
  }

  public List<Evidence> collect(
      String sessionId, String incidentId, Authentication auth, BooleanSupplier stillActive) {
    if (!enabled) return List.of();
    requireSession(sessionId, incidentId, auth, true);
    for (String tool : PLAN) {
      if (!stillActive.getAsBoolean()) break;
      Authentication current = authenticate(auth.getName());
      var incident = incidents.get(incidentId, current);
      Instant now = Instant.now();
      var request =
          new ToolRequest(
              incident.service(),
              incident.environment(),
              tool,
              now.minusSeconds(600),
              now,
              10,
              "query_metrics".equals(tool) ? "HEAP_USED_BYTES" : null,
              "");
      var target = targets.find(incident.service(), incident.environment());
      String callId = begin(sessionId, incidentId, current, target, request);
      if (callId == null) continue;
      ToolOutcome outcome;
      if (!stillActive.getAsBoolean()) {
        finish(callId, sessionId, incidentId, target, request, cancelled());
        break;
      }
      try {
        if (target == null || !target.enabled()) outcome = unavailable(source(tool));
        else {
          guard.validate(target, request, current);
          var connector = connectors.getIfAvailable();
          outcome =
              connector == null ? unavailable(source(tool)) : invoke(connector, target, request);
        }
      } catch (BusinessException ex) {
        outcome =
            new ToolOutcome(
                "DENIED", "TOOL_DENIED", source(tool), "CONFIGURATION", "工具请求被安全约束拒绝", List.of());
      } catch (RuntimeException ex) {
        outcome =
            new ToolOutcome(
                "FAILED",
                "TOOL_CONNECTOR_FAILED",
                source(tool),
                "CONFIGURATION",
                "工具执行失败",
                List.of());
      }
      if (!stillActive.getAsBoolean()) outcome = cancelled();
      else if (target != null) {
        try {
          Authentication after = authenticate(auth.getName());
          incidents.get(incidentId, after);
          var latest = targets.find(target.service(), target.environment());
          if (latest == null || !latest.enabled() || latest.version() != target.version())
            outcome =
                new ToolOutcome(
                    "DENIED",
                    "TOOL_TARGET_CHANGED",
                    source(tool),
                    "CONFIGURATION",
                    "工具目标已变更，结果不再可用",
                    List.of());
        } catch (RuntimeException revoked) {
          finish(
              callId,
              sessionId,
              incidentId,
              target,
              request,
              new ToolOutcome(
                  "DENIED",
                  "TOOL_PERMISSION_REVOKED",
                  source(tool),
                  "CONFIGURATION",
                  "工具查询期间权限失效，观测已丢弃",
                  List.of()));
          throw ToolGuard.error(403, "TOOL_PERMISSION_REVOKED");
        }
      }
      finish(callId, sessionId, incidentId, target, request, outcome);
      if (!stillActive.getAsBoolean()) break;
    }
    return list(sessionId, authenticate(auth.getName())).stream()
        .filter(Evidence::current)
        .filter(item -> !item.sourceType().equals("KB_REFERENCE"))
        .toList();
  }

  public void finishRunning(String sessionId, String status, String code) {
    if (status == null
        || !Set.of("FAILED", "CANCELLED").contains(status)
        || code == null
        || !Set.of(
                "TOOL_LEASE_EXPIRED",
                "TOOL_SESSION_FAILED",
                "TOOL_CANCELLED",
                "TOOL_PERMISSION_REVOKED")
            .contains(code)) throw ToolGuard.error(400, "TOOL_TERMINATION_INVALID");
    tx.executeWithoutResult(
        transaction -> {
          jdbc.queryForMap("SELECT status FROM diagnosis_session WHERE id=? FOR UPDATE", sessionId);
          var ids =
              jdbc.queryForList(
                  "SELECT id,started_at FROM tool_call WHERE session_id=? AND status='RUNNING' FOR UPDATE",
                  sessionId);
          Instant now = Instant.now();
          for (var row : ids) {
            long duration =
                Math.max(
                    0,
                    Duration.between(((Timestamp) row.get("started_at")).toInstant(), now)
                        .toMillis());
            jdbc.update(
                "UPDATE tool_call SET status=?,error_code=?,summary='工具会话已终止，未使用未完成观测',observations_json='[]',completed_at=?,duration_ms=? WHERE id=? AND status='RUNNING'",
                status,
                code,
                Timestamp.from(now),
                duration,
                row.get("id"));
          }
        });
  }

  private ToolOutcome invoke(ToolConnector connector, ServiceTarget target, ToolRequest request) {
    Future<ToolOutcome> future;
    try {
      future = executor.submit(() -> connector.execute(target, request));
    } catch (RejectedExecutionException ex) {
      return new ToolOutcome(
          "FAILED", "TOOL_BUSY", source(request.tool()), "CONFIGURATION", "只读连接器繁忙", List.of());
    }
    try {
      return future.get(5, TimeUnit.SECONDS);
    } catch (TimeoutException ex) {
      future.cancel(true);
      return new ToolOutcome(
          "TIMEOUT", "TOOL_TIMEOUT", source(request.tool()), "CONFIGURATION", "只读查询超时", List.of());
    } catch (InterruptedException ex) {
      future.cancel(true);
      Thread.currentThread().interrupt();
      return new ToolOutcome(
          "CANCELLED",
          "TOOL_INTERRUPTED",
          source(request.tool()),
          "CONFIGURATION",
          "只读查询已中断",
          List.of());
    } catch (Exception ex) {
      return new ToolOutcome(
          "FAILED",
          "TOOL_CONNECTOR_FAILED",
          source(request.tool()),
          "CONFIGURATION",
          "只读查询失败",
          List.of());
    }
  }

  private String begin(
      String sessionId,
      String incidentId,
      Authentication auth,
      ServiceTarget target,
      ToolRequest request) {
    return tx.execute(
        status -> {
          requireSession(sessionId, incidentId, auth, true);
          var session =
              jdbc.queryForMap(
                  "SELECT status FROM diagnosis_session WHERE id=? FOR UPDATE", sessionId);
          if (!Set.of("RETRIEVING", "GENERATING").contains(session.get("status"))) return null;
          if (!jdbc.queryForList(
                  "SELECT id FROM tool_call WHERE session_id=? AND tool_name=?",
                  String.class,
                  sessionId,
                  request.tool())
              .isEmpty()) return null;
          if (jdbc.queryForObject(
                  "SELECT COUNT(*) FROM tool_call WHERE session_id=?", Integer.class, sessionId)
              >= 8) throw ToolGuard.error(429, "TOOL_BUDGET_EXCEEDED");
          String id = UUID.randomUUID().toString();
          jdbc.update(
              "INSERT INTO tool_call(id,session_id,incident_id,requested_by,target_id,target_version,service,environment,tool_name,status,observations_json,query_start_at,query_end_at,started_at) VALUES(?,?,?,?,?,?,?,?,?,'RUNNING','[]',?,?,?)",
              id,
              sessionId,
              incidentId,
              auth.getName(),
              target == null ? null : target.id(),
              target == null ? null : target.version(),
              request.service(),
              request.environment(),
              request.tool(),
              Timestamp.from(request.from()),
              Timestamp.from(request.to()),
              Timestamp.from(Instant.now()));
          event(sessionId, request.tool(), "STARTED");
          return id;
        });
  }

  private void finish(
      String callId,
      String sessionId,
      String incidentId,
      ServiceTarget target,
      ToolRequest request,
      ToolOutcome supplied) {
    ToolOutcome outcome = safe(supplied, request.limit(), source(request.tool()));
    tx.executeWithoutResult(
        status -> {
          var session =
              jdbc.queryForMap(
                  "SELECT status FROM diagnosis_session WHERE id=? FOR UPDATE", sessionId);
          var row =
              jdbc.queryForMap(
                  "SELECT started_at,status FROM tool_call WHERE id=? FOR UPDATE", callId);
          if (!"RUNNING".equals(row.get("status"))) return;
          ToolOutcome value =
              Set.of("RETRIEVING", "GENERATING").contains(session.get("status"))
                  ? outcome
                  : cancelled();
          Instant now = Instant.now();
          long duration =
              Math.max(
                  0,
                  Duration.between(((Timestamp) row.get("started_at")).toInstant(), now)
                      .toMillis());

          jdbc.update(
              "UPDATE tool_call SET status=?,error_code=?,source_type=?,origin=?,summary=?,observations_json=?,completed_at=?,duration_ms=? WHERE id=?",
              value.status(),
              value.code(),
              value.sourceType(),
              value.origin(),
              value.summary(),
              json(value.observations()),
              Timestamp.from(now),
              duration,
              callId);
          if (Set.of("SUCCESS", "PARTIAL").contains(value.status())
              && !value.observations().isEmpty())
            insertEvidence(callId, sessionId, incidentId, target, request, value, now);
          event(sessionId, request.tool(), "FINISHED");
        });
  }

  private ToolOutcome safe(ToolOutcome outcome, int limit, String fallbackSource) {
    if (outcome == null
        || !STATUSES.contains(outcome.status() == null ? "" : outcome.status())
        || !SOURCES.contains(outcome.sourceType() == null ? "" : outcome.sourceType())
        || !ORIGINS.contains(outcome.origin() == null ? "" : outcome.origin())
        || !CODES.contains(outcome.code() == null ? "" : outcome.code())
        || (!"CANCELLED".equals(outcome.status()) && !fallbackSource.equals(outcome.sourceType())))
      return new ToolOutcome(
          "FAILED",
          "TOOL_OUTPUT_INVALID",
          fallbackSource,
          "CONFIGURATION",
          "工具返回格式未通过安全检查",
          List.of());
    try {
      return new ToolOutcome(
          outcome.status(),
          outcome.code(),
          outcome.sourceType(),
          outcome.origin(),
          ToolOutputSanitizer.text(outcome.summary(), 1600),
          ToolOutputSanitizer.observations(outcome.observations(), limit));
    } catch (RuntimeException ex) {
      return new ToolOutcome(
          "FAILED",
          "TOOL_OUTPUT_INVALID",
          fallbackSource,
          "CONFIGURATION",
          "工具观测未通过安全检查",
          List.of());
    }
  }

  private void insertEvidence(
      String callId,
      String sessionId,
      String incidentId,
      ServiceTarget target,
      ToolRequest request,
      ToolOutcome outcome,
      Instant now) {
    String payload = json(outcome.observations());
    String hash =
        sha(
            outcome.sourceType()
                + "\n"
                + outcome.origin()
                + "\n"
                + outcome.summary()
                + "\n"
                + payload);
    Instant observed =
        outcome.observations().stream()
            .map(Observation::observedAt)
            .max(Comparator.naturalOrder())
            .orElse(now);
    jdbc.update(
        "INSERT INTO tool_evidence(id,tool_call_id,session_id,incident_id,target_id,target_version,service,environment,source_type,origin,status,summary,observed_at,query_start_at,query_end_at,result_hash,observations_json) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
        UUID.randomUUID().toString(),
        callId,
        sessionId,
        incidentId,
        target == null ? null : target.id(),
        target == null ? 0 : target.version(),
        request.service(),
        request.environment(),
        outcome.sourceType(),
        outcome.origin(),
        outcome.status(),
        outcome.summary(),
        Timestamp.from(observed),
        Timestamp.from(request.from()),
        Timestamp.from(request.to()),
        hash,
        payload);
  }

  public void recordKnowledge(
      String sessionId, String incidentId, Authentication auth, List<KnowledgeSearch.Hit> hits) {
    recordKnowledge(sessionId, incidentId, auth, hits, Instant.now());
  }

  public void recordKnowledge(
      String sessionId,
      String incidentId,
      Authentication auth,
      List<KnowledgeSearch.Hit> hits,
      Instant retrievalStartedAt) {
    if (!enabled) return;
    requireSession(sessionId, incidentId, auth, true);
    Authentication current = authenticate(auth.getName());
    var incident = incidents.get(incidentId, current);
    Instant now = Instant.now();
    var request =
        new ToolRequest(
            incident.service(),
            incident.environment(),
            "search_knowledge",
            now.minusSeconds(600),
            now,
            20,
            null,
            null);
    String callId = begin(sessionId, incidentId, current, null, request);
    if (callId == null) return;
    Instant started =
        retrievalStartedAt != null
                && !retrievalStartedAt.isAfter(now)
                && retrievalStartedAt.isAfter(now.minusSeconds(1800))
            ? retrievalStartedAt
            : now;
    List<KnowledgeSearch.Hit> available =
        hits == null
            ? List.of()
            : hits.stream()
                .limit(20)
                .filter(
                    hit -> knowledgeCurrent(hit.docId(), hit.versionId(), hit.chunkId(), current))
                .toList();
    tx.executeWithoutResult(
        status -> {
          var row =
              jdbc.queryForMap(
                  "SELECT status FROM diagnosis_session WHERE id=? FOR UPDATE", sessionId);
          jdbc.update(
              "UPDATE tool_call SET started_at=? WHERE id=?", Timestamp.from(started), callId);
          if (!Set.of("RETRIEVING", "GENERATING").contains(row.get("status"))) {
            jdbc.update(
                "UPDATE tool_call SET status='CANCELLED',error_code='TOOL_CANCELLED',completed_at=?,duration_ms=? WHERE id=?",
                Timestamp.from(Instant.now()),
                Math.max(0, Duration.between(started, Instant.now()).toMillis()),
                callId);
            event(sessionId, "search_knowledge", "FINISHED");
            return;
          }
          for (var hit : available) {
            var observations =
                List.of(
                    new Observation("document_id", hit.docId(), null, now, null),
                    new Observation("version_id", hit.versionId(), null, now, null),
                    new Observation("chunk_id", hit.chunkId(), null, now, null));
            var outcome =
                new ToolOutcome(
                    "SUCCESS",
                    "OK",
                    "KB_REFERENCE",
                    "REAL_LOCAL",
                    ToolOutputSanitizer.text(hit.title(), 300),
                    observations);
            insertEvidence(callId, sessionId, incidentId, null, request, outcome, now);
          }
          long retrievalDuration = Math.max(0, Duration.between(started, Instant.now()).toMillis());
          jdbc.update(
              "UPDATE tool_call SET status=?,error_code=?,source_type='KB_REFERENCE',origin='REAL_LOCAL',summary=?,observations_json='[]',completed_at=?,duration_ms=? WHERE id=?",
              available.isEmpty() ? "NOT_CONFIGURED" : "SUCCESS",
              available.isEmpty() ? "NOT_CONFIGURED" : "OK",
              available.isEmpty() ? "没有已发布的授权知识" : "已记录授权知识引用",
              Timestamp.from(Instant.now()),
              retrievalDuration,
              callId);
          event(sessionId, "search_knowledge", "FINISHED");
        });
  }

  public List<ToolCall> calls(String sessionId, Authentication auth) {
    requireSession(sessionId, null, auth, false);
    return jdbc.query(
        "SELECT * FROM tool_call WHERE session_id=? ORDER BY started_at,id",
        (r, n) -> {
          String source = r.getString("source_type"), tool = r.getString("tool_name");
          String target = r.getString("target_id");
          long version = r.getLong("target_version");
          boolean current =
              tool.equals("search_knowledge")
                  ? list(sessionId, auth).stream()
                      .filter(e -> e.toolCallId().equals(rString(r, "id")))
                      .allMatch(Evidence::current)
                  : targetCurrent(
                      target, version, r.getString("service"), r.getString("environment"));
          return new ToolCall(
              r.getString("id"),
              sessionId,
              r.getString("incident_id"),
              r.getString("requested_by"),
              target,
              r.getObject("target_version") == null ? null : version,
              r.getString("service"),
              r.getString("environment"),
              tool,
              r.getString("status"),
              r.getString("error_code"),
              source,
              r.getString("origin"),
              current ? r.getString("summary") : null,
              time(r.getTimestamp("query_start_at")),
              time(r.getTimestamp("query_end_at")),
              time(r.getTimestamp("started_at")),
              time(r.getTimestamp("completed_at")),
              r.getObject("duration_ms") == null ? null : r.getLong("duration_ms"),
              current ? observations(r.getString("observations_json")) : List.of(),
              current);
        },
        sessionId);
  }

  public List<Evidence> list(String sessionId, Authentication auth) {
    requireSession(sessionId, null, auth, false);
    return jdbc.query(
        "SELECT * FROM tool_evidence WHERE session_id=? ORDER BY observed_at,id",
        (r, n) -> {
          var evidence =
              new Evidence(
                  r.getString("id"),
                  r.getString("tool_call_id"),
                  sessionId,
                  r.getString("incident_id"),
                  r.getString("target_id"),
                  r.getLong("target_version"),
                  r.getString("service"),
                  r.getString("environment"),
                  r.getString("source_type"),
                  r.getString("origin"),
                  r.getString("status"),
                  r.getString("summary"),
                  time(r.getTimestamp("observed_at")),
                  time(r.getTimestamp("query_start_at")),
                  time(r.getTimestamp("query_end_at")),
                  r.getString("result_hash"),
                  observations(r.getString("observations_json")),
                  true);
          return current(evidence, auth)
              ? evidence
              : new Evidence(
                  evidence.evidenceId(),
                  evidence.toolCallId(),
                  sessionId,
                  evidence.incidentId(),
                  evidence.targetId(),
                  evidence.targetVersion(),
                  evidence.service(),
                  evidence.environment(),
                  evidence.sourceType(),
                  evidence.origin(),
                  evidence.status(),
                  null,
                  evidence.observedAt(),
                  evidence.queryStartAt(),
                  evidence.queryEndAt(),
                  evidence.resultHash(),
                  List.of(),
                  false);
        },
        sessionId);
  }

  public boolean current(Evidence evidence, Authentication auth) {
    try {
      requireSession(evidence.sessionId(), evidence.incidentId(), auth, false);
      var stored =
          jdbc.queryForList(
              "SELECT * FROM tool_evidence WHERE id=? AND session_id=? AND incident_id=?",
              evidence.evidenceId(),
              evidence.sessionId(),
              evidence.incidentId());
      if (stored.isEmpty()) return false;
      var row = stored.getFirst();
      if (!Objects.equals(row.get("target_id"), evidence.targetId())
          || ((Number) row.get("target_version")).longValue() != evidence.targetVersion()
          || !Objects.equals(row.get("source_type"), evidence.sourceType())
          || !Objects.equals(row.get("result_hash"), evidence.resultHash())) return false;
      if ("KB_REFERENCE".equals(evidence.sourceType())) {
        Map<String, String> refs = new HashMap<>();
        for (var item : observations((String) row.get("observations_json")))
          refs.put(item.name(), item.value());
        return knowledgeCurrent(
            refs.get("document_id"), refs.get("version_id"), refs.get("chunk_id"), auth);
      }
      return targetCurrent(
          evidence.targetId(),
          evidence.targetVersion(),
          evidence.service(),
          evidence.environment());
    } catch (BusinessException ex) {
      if (ex.status() == 403 || ex.status() == 404) return false;
      throw ex;
    }
  }

  private boolean knowledgeCurrent(
      String docId, String versionId, String chunkId, Authentication auth) {
    if (docId == null || versionId == null || chunkId == null) return false;
    try {
      var doc = knowledge.getAuthorized(docId, auth);
      Instant now = Instant.now(),
          from = KnowledgeRepository.time(doc, "effective_from"),
          to = KnowledgeRepository.time(doc, "effective_to");
      if (!versionId.equals(doc.get("active_version_id"))
          || Boolean.TRUE.equals(doc.get("deprecated"))
          || (from != null && from.isAfter(now))
          || (to != null && !to.isAfter(now))) return false;
      return jdbc.queryForObject(
              "SELECT COUNT(*) FROM kb_chunk_meta c JOIN kb_document_version v ON v.id=c.document_version_id WHERE c.id=? AND v.id=? AND v.document_id=? AND v.status='CHUNKED' AND v.review_status='PUBLISHED'",
              Integer.class,
              chunkId,
              versionId,
              docId)
          == 1;
    } catch (BusinessException ex) {
      if (ex.status() == 403 || ex.status() == 404) return false;
      throw ex;
    }
  }

  private boolean targetCurrent(String id, long version, String service, String environment) {
    var target = targets.find(service, environment);
    return target != null
        && target.enabled()
        && target.id().equals(id)
        && target.version() == version;
  }

  private void requireSession(String id, String incidentId, Authentication auth, boolean mutation) {
    var rows =
        jdbc.queryForList("SELECT incident_id,requested_by FROM diagnosis_session WHERE id=?", id);
    if (rows.isEmpty()) throw ToolGuard.error(404, "DIAGNOSIS_NOT_FOUND");
    var row = rows.getFirst();
    String actual = (String) row.get("incident_id");
    if (incidentId != null && !incidentId.equals(actual))
      throw ToolGuard.error(403, "TOOL_SESSION_SCOPE_DENIED");
    incidents.get(actual, auth);
    if (mutation
        && !auth.getName().equals(row.get("requested_by"))
        && auth.getAuthorities().stream().noneMatch(a -> a.getAuthority().equals("ROLE_ADMIN")))
      throw ToolGuard.error(403, "TOOL_SESSION_OWNER_REQUIRED");
  }

  private Authentication authenticate(String name) {
    var user = users.loadUserByUsername(name);
    if (!user.isEnabled()
        || !user.isAccountNonExpired()
        || !user.isAccountNonLocked()
        || !user.isCredentialsNonExpired()) throw ToolGuard.error(403, "TOOL_PERMISSION_REVOKED");
    return UsernamePasswordAuthenticationToken.authenticated(
        user.getUsername(), null, user.getAuthorities());
  }

  private void event(String id, String tool, String stage) {
    String status =
        jdbc.queryForObject("SELECT status FROM diagnosis_session WHERE id=?", String.class, id);
    jdbc.update(
        "INSERT INTO diagnosis_event(session_id,status,stage,occurred_at) VALUES(?,?,?,?)",
        id,
        status,
        "TOOL_" + tool.toUpperCase(Locale.ROOT) + "_" + stage,
        Timestamp.from(Instant.now()));
  }

  private static ToolOutcome unavailable(String source) {
    return new ToolOutcome(
        "NOT_CONFIGURED", "NOT_CONFIGURED", source, "CONFIGURATION", "该只读数据源尚未配置", List.of());
  }

  private static ToolOutcome cancelled() {
    return new ToolOutcome(
        "CANCELLED", "TOOL_CANCELLED", "HEALTH_RESULT", "CONFIGURATION", "诊断已取消，停止继续查询", List.of());
  }

  private static String source(String tool) {
    return switch (tool) {
      case "query_metrics" -> "METRIC_OBSERVATION";
      case "query_traces" -> "TRACE_OBSERVATION";
      case "search_logs" -> "LOG_SAMPLE";
      case "health_check" -> "HEALTH_RESULT";
      case "get_deployment" -> "DEPLOYMENT_INFO";
      default -> "KB_REFERENCE";
    };
  }

  private List<Observation> observations(String value) {
    try {
      return mapper.readValue(value, new TypeReference<List<Observation>>() {});
    } catch (Exception ex) {
      throw new IllegalStateException("工具观测存储格式错误");
    }
  }

  private String json(Object value) {
    try {
      return mapper.writeValueAsString(value);
    } catch (Exception ex) {
      throw new IllegalStateException("工具观测序列化失败");
    }
  }

  private static String sha(String value) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (Exception ex) {
      throw new IllegalStateException("证据摘要失败");
    }
  }

  private static Instant time(Timestamp value) {
    return value == null ? null : value.toInstant();
  }

  private static String rString(java.sql.ResultSet r, String key) {
    try {
      return r.getString(key);
    } catch (Exception ex) {
      throw new IllegalStateException("工具记录读取失败");
    }
  }
}
