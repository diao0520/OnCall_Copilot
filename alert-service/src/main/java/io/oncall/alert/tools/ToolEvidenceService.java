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
package io.oncall.alert.tools;

import io.oncall.alert.security.ScopeAccess;
import io.oncall.alert.incident.IncidentRepository;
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
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class ToolEvidenceService {
  private static final Duration EVIDENCE_TTL = Duration.ofHours(24);
  private static final String INTERNAL = "INTERNAL";
  private static final String RESTRICTED = "RESTRICTED";
  private static final List<String> PLAN =
      List.of("query_metrics", "query_traces", "search_logs", "health_check", "get_deployment");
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
  private final ToolsRepository repository;
  private final ToolProgress toolProgress;
  private final io.micrometer.core.instrument.MeterRegistry meters;
  private final ToolTargetRegistry targets;
  private final ToolGuard guard;
  private final IncidentRepository incidents;
  private final ScopeAccess scope;
  private final KnowledgeRepository knowledge;
  private final ObjectProvider<ToolConnector> connectors;
  private final UserDetailsService users;
  private final ObjectMapper mapper;
  private final TransactionTemplate tx;
  private final boolean enabled;
  private final int timeoutMs;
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
      ToolsRepository repository,
      ToolTargetRegistry targets,
      ToolGuard guard,
      IncidentRepository incidents,
      ScopeAccess scope,
      KnowledgeRepository knowledge,
      ObjectProvider<ToolConnector> connectors,
      UserDetailsService users,
      ObjectMapper mapper,
      PlatformTransactionManager manager,
      ToolProgress toolProgress,
      io.micrometer.core.instrument.MeterRegistry meters,
      ToolsProperties properties) {
    this.repository = repository;
    this.targets = targets;
    this.guard = guard;
    this.incidents = incidents;
    this.scope = scope;
    this.knowledge = knowledge;
    this.connectors = connectors;
    this.users = users;
    this.mapper = mapper;
    this.tx = new TransactionTemplate(manager);
    this.enabled = properties.enabled();
    this.timeoutMs = properties.timeoutMs();
    this.toolProgress = toolProgress;
    this.meters = meters;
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
    return collectSelected(sessionId, incidentId, auth, stillActive, PLAN);
  }

  public List<Evidence> collectSelected(
      String sessionId,
      String incidentId,
      Authentication auth,
      BooleanSupplier stillActive,
      List<String> selectedTools) {
    if (selectedTools == null
        || selectedTools.size() > PLAN.size()
        || selectedTools.stream().anyMatch(tool -> tool == null || !PLAN.contains(tool))
        || new HashSet<>(selectedTools).size() != selectedTools.size())
      throw ToolGuard.error(400, "TOOL_SELECTION_INVALID");
    List<String> selection = List.copyOf(selectedTools);
    if (!enabled) return List.of();
    requireSession(sessionId, incidentId, auth, true);
    for (String tool : selection) {
      if (!stillActive.getAsBoolean()) break;
      Authentication current = authenticate(auth.getName());
      var incident = incidents.get(incidentId, current);
      Instant now = Instant.now();
      var target = targets.find(incident.service(), incident.environment());
      var request =
          new ToolRequest(
              incident.service(),
              incident.environment(),
              tool,
              now.minusSeconds(600),
              now,
              10,
              "query_metrics".equals(tool)
                  ? MetricCatalog.diagnosisSelector(
                      incident.title(), target != null && "HTTP".equals(target.provider()))
                  : null,
              "");
      String callId = begin(sessionId, incidentId, current, target, request);
      if (callId == null) continue;
      ToolOutcome outcome;
      if (!stillActive.getAsBoolean()) {
        finish(callId, sessionId, incidentId, target, request, cancelled());
        break;
      }
      if (!sensitivityAllowed(sensitivity(source(tool)), current)) {
        finish(
            callId,
            sessionId,
            incidentId,
            target,
            request,
            new ToolOutcome(
                "DENIED", "TOOL_DENIED", source(tool), "CONFIGURATION", null, List.of()));
        continue;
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
          if (!sensitivityAllowed(sensitivity(source(tool)), after))
            throw ToolGuard.error(403, "TOOL_PERMISSION_REVOKED");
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
    ToolCallStatus target = ToolCallStatus.parse(status);
    if (target != ToolCallStatus.FAILED && target != ToolCallStatus.CANCELLED
        || code == null
        || !Set.of(
                "TOOL_LEASE_EXPIRED",
                "TOOL_SESSION_FAILED",
                "TOOL_CANCELLED",
                "TOOL_PERMISSION_REVOKED")
            .contains(code)) throw ToolGuard.error(400, "TOOL_TERMINATION_INVALID");
    tx.executeWithoutResult(
        transaction -> {
          repository.lockSessionStatus(sessionId);
          var ids = repository.lockRunningCalls(sessionId);
          Instant now = Instant.now();
          for (var row : ids) {
            long duration = Math.max(0, Duration.between(row.startedAt(), now).toMillis());
            repository.stopRunningCall(row.id(), target, code, now, duration);
          }
        });
  }

  private ToolOutcome invoke(ToolConnector connector, ServiceTarget target, ToolRequest request) {
    var timer = io.micrometer.core.instrument.Timer.start(meters);
    var outcome = invokeConnector(connector, target, request);
    ToolCallStatus result = outcome == null ? null : ToolCallStatus.parse(outcome.status());
    String status = ToolCallStatus.RUNNING.canTransitionTo(result) ? result.name() : "INVALID";
    var tool = PLAN.contains(request.tool()) ? request.tool() : "other";
    meters.counter("oncall.tool.calls", "tool", tool, "outcome", status).increment();
    timer.stop(meters.timer("oncall.tool.latency", "tool", tool));
    return outcome;
  }

  private ToolOutcome invokeConnector(
      ToolConnector connector, ServiceTarget target, ToolRequest request) {
    Future<ToolOutcome> future;
    try {
      future = executor.submit(() -> connector.execute(target, request));
    } catch (RejectedExecutionException ex) {
      return new ToolOutcome(
          "FAILED", "TOOL_BUSY", source(request.tool()), "CONFIGURATION", "只读连接器繁忙", List.of());
    }
    try {
      return future.get(timeoutMs, TimeUnit.MILLISECONDS);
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
          String sessionStatus = repository.lockSessionStatus(sessionId);
          if (!Set.of("RETRIEVING", "GENERATING").contains(sessionStatus)) return null;
          if (repository.callExists(sessionId, request.tool())) return null;
          if (repository.callCount(sessionId) >= 8)
            throw ToolGuard.error(429, "TOOL_BUDGET_EXCEEDED");
          String id = UUID.randomUUID().toString();
          repository.startCall(
              id, sessionId, incidentId, auth.getName(), target, request, Instant.now());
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
          String sessionStatus = repository.lockSessionStatus(sessionId);
          var row = repository.lockCall(callId);
          if (!ToolCallStatus.RUNNING.name().equals(row.status())) return;
          ToolOutcome value =
              Set.of("RETRIEVING", "GENERATING").contains(sessionStatus) ? outcome : cancelled();
          Instant now = Instant.now();
          long duration = Math.max(0, Duration.between(row.startedAt(), now).toMillis());

          if (!repository.finishCall(callId, value, json(value.observations()), now, duration))
            return;
          if (Set.of("SUCCESS", "PARTIAL").contains(value.status())
              && !value.observations().isEmpty())
            insertEvidence(
                callId, sessionId, incidentId, target, request, value, now, now.plus(EVIDENCE_TTL));
          event(sessionId, request.tool(), "FINISHED");
        });
  }

  private ToolOutcome safe(ToolOutcome outcome, int limit, String fallbackSource) {
    ToolCallStatus target = outcome == null ? null : ToolCallStatus.parse(outcome.status());
    if (!ToolCallStatus.RUNNING.canTransitionTo(target)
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
      Instant now,
      Instant expiryAt) {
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
    repository.insertEvidence(
        callId,
        sessionId,
        incidentId,
        target,
        request,
        outcome,
        observed,
        hash,
        payload,
        sensitivity(outcome.sourceType()),
        expiryAt);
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
          String sessionStatus = repository.lockSessionStatus(sessionId);
          // 取消与知识证据写入共享会话锁，迟到结果必须保持原终态。
          if (!ToolCallStatus.RUNNING.name().equals(repository.lockCall(callId).status())) return;
          repository.setCallStartedAt(callId, started);
          if (!Set.of("RETRIEVING", "GENERATING").contains(sessionStatus)) {
            Instant finished = Instant.now();
            repository.stopRunningCall(
                callId,
                ToolCallStatus.CANCELLED,
                "TOOL_CANCELLED",
                finished,
                Math.max(0, Duration.between(started, finished).toMillis()));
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
            var document = knowledge.getAuthorized(hit.docId(), current);
            var expiryAt = document.effectiveTo();
            insertEvidence(callId, sessionId, incidentId, null, request, outcome, now, expiryAt);
          }
          long retrievalDuration = Math.max(0, Duration.between(started, Instant.now()).toMillis());
          repository.finishKnowledgeCall(
              callId, available.isEmpty(), Instant.now(), retrievalDuration);
          event(sessionId, "search_knowledge", "FINISHED");
        });
  }

  public List<ToolCall> calls(String sessionId, Authentication auth) {
    requireSession(sessionId, null, auth, false);
    Map<String, Boolean> evidenceByCall = new HashMap<>();
    for (var item : list(sessionId, auth))
      evidenceByCall.merge(item.toolCallId(), item.current(), (left, right) -> left && right);
    return repository.calls(sessionId).stream()
        .map(
            r -> {
              String source = r.sourceType(), tool = r.toolName();
              String target = r.targetId();
              long version = r.targetVersion() == null ? 0L : r.targetVersion();
              boolean current =
                  evidenceByCall.getOrDefault(r.id(), true)
                      && sensitivityAllowed(sensitivity(source(tool)), auth)
                      && (tool.equals("search_knowledge")
                          || targetCurrent(target, version, r.service(), r.environment()));
              return new ToolCall(
                  r.id(),
                  sessionId,
                  r.incidentId(),
                  r.requestedBy(),
                  target,
                  r.targetVersion(),
                  r.service(),
                  r.environment(),
                  tool,
                  r.status(),
                  r.errorCode(),
                  source,
                  r.origin(),
                  current ? r.summary() : null,
                  r.queryStartAt(),
                  r.queryEndAt(),
                  r.startedAt(),
                  r.completedAt(),
                  r.durationMs(),
                  current ? observations(r.observationsJson()) : List.of(),
                  current);
            })
        .toList();
  }

  public List<Evidence> list(String sessionId, Authentication auth) {
    requireSession(sessionId, null, auth, false);
    return repository.evidence(sessionId).stream()
        .map(
            r -> {
              var evidence =
                  new Evidence(
                      r.id(),
                      r.toolCallId(),
                      sessionId,
                      r.incidentId(),
                      r.targetId(),
                      r.targetVersion(),
                      r.service(),
                      r.environment(),
                      r.sourceType(),
                      r.origin(),
                      r.status(),
                      r.summary(),
                      r.observedAt(),
                      r.queryStartAt(),
                      r.queryEndAt(),
                      r.resultHash(),
                      observations(r.observationsJson()),
                      true,
                      r.sensitivity(),
                      r.expiryAt());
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
                      null,
                      List.of(),
                      false,
                      evidence.sensitivity(),
                      evidence.expiryAt());
            })
        .toList();
  }

  public boolean current(Evidence evidence, Authentication auth) {
    try {
      requireSession(evidence.sessionId(), evidence.incidentId(), auth, false);
      var row =
          repository.findEvidence(
              evidence.evidenceId(), evidence.sessionId(), evidence.incidentId());
      if (row == null) return false;
      if (!Objects.equals(row.targetId(), evidence.targetId())
          || row.targetVersion() != evidence.targetVersion()
          || !Objects.equals(row.sourceType(), evidence.sourceType())
          || !Objects.equals(row.resultHash(), evidence.resultHash())) return false;
      String sensitivity = row.sensitivity();
      Instant expiry = row.expiryAt();
      if (!sensitivityAllowed(sensitivity, auth)
          || (expiry != null && !expiry.isAfter(Instant.now()))
          || (expiry == null && !"KB_REFERENCE".equals(evidence.sourceType()))) return false;
      if ("KB_REFERENCE".equals(evidence.sourceType())) {
        Map<String, String> refs = new HashMap<>();
        for (var item : observations(row.observationsJson())) refs.put(item.name(), item.value());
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
      Instant now = Instant.now(), from = doc.effectiveFrom(), to = doc.effectiveTo();
      if (!knowledge.isRetrievable(doc)
          || !versionId.equals(doc.activeVersionId())
          || doc.deprecated()
          || (from != null && from.isAfter(now))
          || (to != null && !to.isAfter(now))) return false;
      return repository.currentKnowledgeChunk(chunkId, versionId, docId);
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
    var row = repository.findSession(id);
    if (row == null) throw ToolGuard.error(404, "DIAGNOSIS_NOT_FOUND");
    String actual = row.incidentId();
    if (incidentId != null && !incidentId.equals(actual))
      throw ToolGuard.error(403, "TOOL_SESSION_SCOPE_DENIED");
    incidents.get(actual, auth);
    if (mutation
        && !auth.getName().equals(row.requestedBy())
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
    toolProgress.record(id, "TOOL_" + tool.toUpperCase(Locale.ROOT) + "_" + stage);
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

  private static String sensitivity(String sourceType) {
    return switch (sourceType) {
      case "METRIC_OBSERVATION", "HEALTH_RESULT", "DEPLOYMENT_INFO", "KB_REFERENCE" -> INTERNAL;
      default -> RESTRICTED;
    };
  }

  private boolean sensitivityAllowed(String sensitivity, Authentication auth) {
    return INTERNAL.equals(sensitivity) || (RESTRICTED.equals(sensitivity) && scope.admin(auth));
  }
}
