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
package io.oncall.alert.diagnosis;

import io.oncall.alert.security.ManagedIdentity;
import io.oncall.alert.incident.IncidentRepository;
import static io.oncall.alert.diagnosis.DiagnosisModels.*;

import com.fasterxml.jackson.databind.*;
import io.oncall.alert.*;
import io.oncall.alert.diagnosis.model.DiagnosisModelGateway;
import io.oncall.alert.diagnosis.model.DiagnosisReportParser;
import io.oncall.alert.diagnosis.model.ModelUsageSession;
import io.oncall.alert.knowledge.*;
import io.oncall.alert.platform.WorkerConnectionScope;
import io.oncall.alert.platform.WorkerSchedulers;
import io.oncall.alert.tools.ToolEvidenceService;
import io.oncall.alert.tools.ToolModels.Evidence;
import io.oncall.common.BusinessException;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletRequest;
import java.lang.reflect.Proxy;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.slf4j.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class DiagnosisWorker {
  private static final Logger LOG = LoggerFactory.getLogger(DiagnosisWorker.class);
  private static final int LEASE_SECONDS = 30;
  private final DiagnosisRepository repository;
  private final DiagnosisService service;
  private final IncidentRepository incidents;
  private final KnowledgeSearch search;
  private final DiagnosisModelGateway gateway;
  private final ObjectMapper mapper;
  private final UserDetailsService users;
  private final TransactionTemplate tx;
  private final boolean enabled;
  private final ToolEvidenceService tools;
  private final DiagnosisReportParser reportParser;
  private final DiagnosisGraphService graph;
  private final DiagnosisApprovalGateway approvals;
  private final ScheduledExecutorService heartbeat =
      Executors.newSingleThreadScheduledExecutor(
          r -> {
            var thread = new Thread(r, "diagnosis-lease");
            thread.setDaemon(true);
            return thread;
          });

  private record Claim(
      String id, String token, String user, String incidentId, JsonNode snapshot) {}

  public DiagnosisWorker(
      DiagnosisRepository repository,
      DiagnosisService service,
      IncidentRepository incidents,
      KnowledgeSearch search,
      DiagnosisModelGateway gateway,
      ObjectMapper mapper,
      UserDetailsService users,
      ToolEvidenceService tools,
      DiagnosisReportParser reportParser,
      DiagnosisGraphService graph,
      DiagnosisApprovalGateway approvals,
      PlatformTransactionManager manager,
      DiagnosisProperties properties) {
    this.repository = repository;
    this.service = service;
    this.incidents = incidents;
    this.search = search;
    this.gateway = gateway;
    this.mapper = mapper;
    this.users = users;
    this.tools = tools;
    this.reportParser = reportParser;
    this.graph = graph;
    this.approvals = approvals;
    this.tx = new TransactionTemplate(manager);
    this.enabled = properties.workerEnabled();
  }

  @Scheduled(
      scheduler = WorkerSchedulers.BACKGROUND,
      fixedDelayString = "${oncall.diagnosis.worker-delay-ms:1000}")
  public void scheduled() {
    if (enabled)
      try {
        approvals.expireWaiting();
        dispatch();
      } catch (Exception ex) {
        LOG.warn("诊断队列调度失败 type={}", ex.getClass().getSimpleName());
      }
  }

  public void dispatch() {
    Claim claim = tx.execute(t -> claim());
    if (claim == null) return;
    var renewal =
        heartbeat.scheduleAtFixedRate(
            WorkerConnectionScope.wrap(() -> renew(claim)), 10, 10, TimeUnit.SECONDS);
    try {
      run(claim);
    } catch (Exception ex) {
      fail(claim, safeCode(ex));
    } finally {
      renewal.cancel(false);
      tx.executeWithoutResult(
          t -> {
            service.lock();
            var row = service.row(claim.id());
            if (row.status().isTerminal())
              graph.finish(claim.id(), claim.token(), row.status(), row.errorCode());
            repository.releaseDispatch(claim.id(), claim.token());
          });
    }
  }

  private Claim claim() {
    service.lock();
    Instant now = Instant.now();
    var expired = repository.expiredSessionIds(now);
    for (String id : expired) {
      boolean recoverable = graph.recover(id);
      if (recoverable) {
        repository.requeueSession(id);
        service.event(id, DiagnosisStatus.QUEUED.name(), "GRAPH_RESUMING");
      } else {
        var checkpoint = graph.view(id);
        String code =
            checkpoint == null
                ? "DIAGNOSIS_LEASE_EXPIRED"
                : !checkpoint.deadlineAt().isAfter(now)
                    ? "DIAGNOSIS_GRAPH_DEADLINE_EXCEEDED"
                    : "DIAGNOSIS_EXECUTION_INTERRUPTED";
        repository.failExpiredSession(id, code, now);
        tools.finishRunning(id, "FAILED", "TOOL_LEASE_EXPIRED");
        service.event(id, DiagnosisStatus.FAILED.name(), DiagnosisStatus.FAILED.name());
      }
    }
    if (repository.hasRunningDispatch(now)) return null;
    var queued = repository.oldestQueuedSessions();
    if (queued.isEmpty()) return null;
    while (!queued.isEmpty()) {
      String candidate = queued.getFirst();
      var checkpoint = graph.view(candidate);
      String code =
          checkpoint == null
              ? null
              : !DiagnosisGraphService.supported(checkpoint.graphVersion())
                  ? "DIAGNOSIS_GRAPH_VERSION_CHANGED"
                  : !checkpoint.deadlineAt().isAfter(now)
                      ? "DIAGNOSIS_GRAPH_DEADLINE_EXCEEDED"
                      : null;
      if (code == null) break;
      repository.failIncompatibleSession(candidate, code, now);
      String previousToken = repository.graphClaimToken(candidate);
      graph.finish(candidate, previousToken, DiagnosisStatus.FAILED, code);
      service.event(candidate, DiagnosisStatus.FAILED.name(), DiagnosisStatus.FAILED.name());
      queued = repository.oldestQueuedSessions();
    }
    if (queued.isEmpty()) return null;
    String id = queued.getFirst(), token = UUID.randomUUID().toString();
    var row = service.row(id);
    Timestamp lease = Timestamp.from(now.plusSeconds(LEASE_SECONDS));
    repository.claimQueuedSession(id, token, lease);
    repository.claimDispatch(id, token, lease);
    graph.beginClaim(id, token);
    service.event(id, DiagnosisStatus.RETRIEVING.name(), DiagnosisStatus.RETRIEVING.name());
    return new Claim(
        id, token, row.requestedBy(), row.incidentId(), service.parse(row.snapshotJson()));
  }

  private Authentication authenticate(String username) {
    var user = users.loadUserByUsername(username);
    if (!user.isEnabled()
        || !user.isAccountNonExpired()
        || !user.isAccountNonLocked()
        || !user.isCredentialsNonExpired())
      throw DiagnosisService.error(403, "DIAGNOSIS_PERMISSION_REVOKED");
    if (users instanceof io.oncall.alert.security.ManagedIdentity managed
        && !managed.permissions(username).contains("diagnosis:run"))
      throw DiagnosisService.error(403, "DIAGNOSIS_PERMISSION_REVOKED");
    return UsernamePasswordAuthenticationToken.authenticated(
        user.getUsername(), null, user.getAuthorities());
  }

  private void run(Claim claim) {
    Authentication auth = authenticate(claim.user());
    incidents.get(claim.incidentId(), auth);
    var row = service.row(claim.id());
    if (!gateway.model().equals(row.model())
        || !gateway.provider().equals(row.provider())
        || !gateway.promptVersion().equals(row.promptVersion()))
      throw DiagnosisService.error(409, "DIAGNOSIS_PROFILE_CHANGED");
    var incident = claim.snapshot().path("incident");
    String title = incident.path("title").asText();
    String query = title.isBlank() ? incident.path("service").asText() : title;
    query = query.substring(0, Math.min(query.length(), 500));
    HttpServletRequest request =
        (HttpServletRequest)
            Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {HttpServletRequest.class},
                (proxy, method, args) ->
                    method.getName().equals("getAttribute") ? claim.id() : null);
    checkpoint(claim, "LOAD_INCIDENT");
    checkpoint(claim, "QUERY_REWRITE");
    List<KnowledgeSearch.Hit> evidence;
    if (!graph.completed(claim.id(), "RETRIEVE_KB")) {
      graph.begin(claim.id(), claim.token(), "RETRIEVE_KB", 1, 0, 0);
      Instant retrievalStartedAt = Instant.now();
      var result =
          search
              .search(
                  new KnowledgeSearch.Query(
                      query,
                      incident.path("service").asText(),
                      incident.path("environment").asText(),
                      null,
                      null,
                      4,
                      "HYBRID",
                      true),
                  auth,
                  request)
              .data();
      Authentication retrievalAuth = auth;
      evidence = result.items().stream().filter(e -> service.current(e, retrievalAuth)).toList();
      List<KnowledgeSearch.Hit> stored = evidence;
      tx.executeWithoutResult(
          t -> {
            if (!updateEvidence(claim, stored))
              throw DiagnosisService.error(409, "DIAGNOSIS_GRAPH_STALE_CLAIM");
            if (tools.isEnabled())
              tools.recordKnowledge(
                  claim.id(), claim.incidentId(), retrievalAuth, stored, retrievalStartedAt);
            graph.complete(claim.id(), claim.token(), "RETRIEVE_KB", null);
          });
    } else {
      evidence = service.evidence(service.row(claim.id()));
      for (var item : evidence)
        if (!service.current(item, auth))
          throw DiagnosisService.error(409, "DIAGNOSIS_EVIDENCE_REVOKED");
    }
    List<Evidence> live = List.of();
    if (tools.isEnabled() && graph.adaptive(claim.id())) {
      if (!evidence.isEmpty()) live = collectAdaptive(claim, evidence);
      if (!active(claim)) return;
    } else if (tools.isEnabled()) {
      if (!active(claim)) return;
      if (!graph.completed(claim.id(), "RUN_TOOLS")) {
        graph.begin(claim.id(), claim.token(), "RUN_TOOLS", 5, 0, 1);
        live =
            tools.collect(claim.id(), claim.incidentId(), auth, () -> active(claim)).stream()
                .filter(item -> !"KB_REFERENCE".equals(item.sourceType()))
                .toList();
        if (!active(claim)) return;
        graph.complete(claim.id(), claim.token(), "RUN_TOOLS", null);
      } else {
        live =
            tools.list(claim.id(), auth).stream()
                .filter(item -> !"KB_REFERENCE".equals(item.sourceType()))
                .toList();
        for (var item : live)
          if (!item.current() || !tools.current(item, auth))
            throw DiagnosisService.error(409, "DIAGNOSIS_EVIDENCE_REVOKED");
      }
    }
    auth = authenticate(claim.user());
    incidents.get(claim.incidentId(), auth);
    for (var item : evidence)
      if (!service.current(item, auth))
        throw DiagnosisService.error(409, "DIAGNOSIS_EVIDENCE_REVOKED");
    for (var item : live)
      if (!tools.current(item, auth))
        throw DiagnosisService.error(409, "DIAGNOSIS_EVIDENCE_REVOKED");
    if (evidence.isEmpty()) {
      var manual = manualReport();
      if (tools.isEnabled()) {
        manual.set(
            "toolInputEvidenceIds",
            mapper.valueToTree(live.stream().map(Evidence::evidenceId).toList()));
        manual.set("toolSources", reportParser.toolSources(live));
      }
      manual.set("confirmedFacts", reportParser.metricFacts(live));
      if (!manual.path("confirmedFacts").isEmpty())
        ((com.fasterxml.jackson.databind.node.ArrayNode) manual.path("missingEvidence")).remove(0);
      complete(claim, DiagnosisStatus.PARTIAL, manual, "DIAGNOSIS_KNOWLEDGE_INSUFFICIENT");
      return;
    }
    if (!beginGeneration(claim)) return;
    JsonNode report;
    boolean summarized = graph.completed(claim.id(), "SUMMARIZE");
    if (summarized) {
      report = graph.output(claim.id());
      if (report == null) throw DiagnosisService.error(409, "DIAGNOSIS_EXECUTION_INTERRUPTED");
    } else {
      graph.begin(claim.id(), claim.token(), "SUMMARIZE", 0, 1, 0);
      var reportEvidence = live;
      report =
          ModelUsageSession.run(
              claim.id(),
              () ->
                  reportEvidence.isEmpty()
                      ? gateway.generate(claim.snapshot(), evidence)
                      : gateway.generate(claim.snapshot(), evidence, reportEvidence));
    }
    auth = authenticate(claim.user());
    incidents.get(claim.incidentId(), auth);
    for (var item : evidence)
      if (!service.current(item, auth))
        throw DiagnosisService.error(409, "DIAGNOSIS_EVIDENCE_REVOKED");
    for (var item : live)
      if (!tools.current(item, auth))
        throw DiagnosisService.error(409, "DIAGNOSIS_EVIDENCE_REVOKED");
    if (tools.isEnabled())
      ((com.fasterxml.jackson.databind.node.ObjectNode) report)
          .set(
              "toolInputEvidenceIds",
              mapper.valueToTree(live.stream().map(Evidence::evidenceId).toList()));
    if (!summarized) graph.complete(claim.id(), claim.token(), "SUMMARIZE", report);
    boolean insufficient = !report.path("missingEvidence").isEmpty();
    boolean toolsPartial =
        tools.isEnabled()
            && ((graph.adaptive(claim.id()) && !remoteCoverage(live))
                || tools.calls(claim.id(), auth).stream()
                    .anyMatch(call -> !"SUCCESS".equals(call.status())));
    if (toolsPartial)
      ((com.fasterxml.jackson.databind.node.ArrayNode) report.path("limitations"))
          .add("部分工具未配置、失败或仅提供当前快照，查询范围与缺失项见工具记录；不能视为已完成全部实时验证。");
    DiagnosisStatus outcome =
        insufficient || toolsPartial ? DiagnosisStatus.PARTIAL : DiagnosisStatus.COMPLETED;
    String code =
        insufficient
            ? "DIAGNOSIS_EVIDENCE_INSUFFICIENT"
            : toolsPartial ? "DIAGNOSIS_TOOLS_PARTIAL" : null;
    if (row.approvalAssigneeId() != null && !report.path("troubleshootingSteps").isEmpty()) {
      approvals.request(
          claim.id(),
          claim.token(),
          claim.incidentId(),
          incident.path("version").asLong(),
          row.approvalAssigneeId(),
          report,
          outcome,
          code,
          auth);
      return;
    }
    complete(claim, outcome, report, code);
  }

  private List<Evidence> collectAdaptive(Claim claim, List<KnowledgeSearch.Hit> knowledge) {
    Authentication auth = revalidate(claim, knowledge);
    List<String> plan;
    if (!graph.completed(claim.id(), "PLAN")) {
      graph.begin(claim.id(), claim.token(), "PLAN", 0, 1, 0);
      plan =
          validatePlan(
              ModelUsageSession.run(
                  claim.id(),
                  () -> gateway.plan(claim.snapshot(), knowledge, DiagnosisGraphService.TOOLS)));
      revalidate(claim, knowledge);
      var output = mapper.createObjectNode();
      output.set("tools", mapper.valueToTree(plan));
      output.putArray("decisions");
      if (plan.isEmpty()) output.put("stopReason", "MODEL_STOP_NO_LIVE_EVIDENCE");
      graph.complete(claim.id(), claim.token(), "PLAN", output);
    } else {
      JsonNode stored = graph.plan(claim.id());
      if (stored == null || !stored.path("tools").isArray())
        throw DiagnosisService.error(409, "DIAGNOSIS_INVALID_TOOL_PLAN");
      var items = new ArrayList<String>();
      for (var item : stored.path("tools")) {
        if (!item.isTextual()) throw DiagnosisService.error(409, "DIAGNOSIS_INVALID_TOOL_PLAN");
        items.add(item.asText());
      }
      plan = validatePlan(items);
    }

    List<Evidence> live =
        tools.list(claim.id(), auth).stream()
            .filter(e -> !"KB_REFERENCE".equals(e.sourceType()))
            .toList();
    for (var item : live)
      if (!item.current() || !tools.current(item, auth))
        throw DiagnosisService.error(409, "DIAGNOSIS_EVIDENCE_REVOKED");
    if ("STOP_SUFFICIENT_REMOTE".equals(graph.view(claim.id()).stopReason())) return live;
    for (int index = 0; index < plan.size(); index++) {
      String tool = plan.get(index), suffix = tool.toUpperCase(Locale.ROOT);
      if (graph.completed(claim.id(), "CHECK_EVIDENCE_" + suffix)) continue;
      auth = revalidate(claim, knowledge);
      for (var item : live)
        if (!item.current() || !tools.current(item, auth))
          throw DiagnosisService.error(409, "DIAGNOSIS_EVIDENCE_REVOKED");
      checkpoint(claim, "SELECT_TOOL_" + suffix);
      if (!graph.completed(claim.id(), "RUN_TOOL_" + suffix)) {
        graph.begin(claim.id(), claim.token(), "RUN_TOOL_" + suffix, 1, 0, 1);
        live =
            tools.collectSelected(
                claim.id(), claim.incidentId(), auth, () -> active(claim), List.of(tool));
        if (!active(claim)) return live;
        graph.complete(claim.id(), claim.token(), "RUN_TOOL_" + suffix, null);
      } else {
        live =
            tools.list(claim.id(), auth).stream()
                .filter(e -> !"KB_REFERENCE".equals(e.sourceType()))
                .toList();
      }
      auth = revalidate(claim, knowledge);
      for (var item : live)
        if (!item.current() || !tools.current(item, auth))
          throw DiagnosisService.error(409, "DIAGNOSIS_EVIDENCE_REVOKED");
      boolean sufficient = remoteCoverage(live);
      String branch =
          sufficient
              ? "STOP_SUFFICIENT_REMOTE"
              : index == plan.size() - 1 ? "STOP_PLAN_EXHAUSTED" : "CONTINUE";
      if (!graph.completed(claim.id(), "CHECK_EVIDENCE_" + suffix)) {
        tx.executeWithoutResult(
            t -> {
              graph.begin(claim.id(), claim.token(), "CHECK_EVIDENCE_" + suffix, 0, 0, 0);
              graph.decision(claim.id(), claim.token(), tool, branch);
              graph.complete(claim.id(), claim.token(), "CHECK_EVIDENCE_" + suffix, null);
            });
      }
      if (sufficient) break;
    }
    return live;
  }

  private Authentication revalidate(Claim claim, List<KnowledgeSearch.Hit> knowledge) {
    Authentication auth = authenticate(claim.user());
    incidents.get(claim.incidentId(), auth);
    for (var item : knowledge)
      if (!service.current(item, auth))
        throw DiagnosisService.error(409, "DIAGNOSIS_EVIDENCE_REVOKED");
    return auth;
  }

  private static List<String> validatePlan(List<String> plan) {
    if (plan == null
        || plan.size() > 5
        || new HashSet<>(plan).size() != plan.size()
        || plan.stream()
            .anyMatch(tool -> tool == null || !DiagnosisGraphService.TOOLS.contains(tool)))
      throw DiagnosisService.error(409, "DIAGNOSIS_INVALID_TOOL_PLAN");
    return List.copyOf(plan);
  }

  /** Sampling coverage permits stopping collection, never confirms causality or recovery. */
  private static boolean remoteCoverage(List<Evidence> evidence) {
    var types =
        evidence.stream()
            .filter(item -> "REAL_REMOTE".equals(item.origin()) && "SUCCESS".equals(item.status()))
            .map(Evidence::sourceType)
            .collect(java.util.stream.Collectors.toSet());
    return types.contains("METRIC_OBSERVATION")
        && (types.contains("TRACE_OBSERVATION") || types.contains("LOG_SAMPLE"));
  }

  @PreDestroy
  void closeHeartbeat() {
    heartbeat.shutdownNow();
  }

  private void renew(Claim claim) {
    try {
      tx.executeWithoutResult(
          t -> {
            service.lock();
            if (!graph.active(claim.id(), claim.token())) return;
            Instant deadline = graph.view(claim.id()).deadlineAt();
            Instant lease = Instant.now().plusSeconds(LEASE_SECONDS);
            if (lease.isAfter(deadline)) lease = deadline;
            repository.renewSessionLease(claim.id(), claim.token(), lease);
            repository.renewDispatchLease(claim.id(), claim.token(), lease);
          });
    } catch (Exception ex) {
      LOG.warn("诊断租约续期失败 type={}", ex.getClass().getSimpleName());
    }
  }

  private void checkpoint(Claim claim, String node) {
    if (graph.begin(claim.id(), claim.token(), node, 0, 0, 0))
      graph.complete(claim.id(), claim.token(), node, null);
  }

  private boolean active(Claim claim) {
    return graph.active(claim.id(), claim.token());
  }

  private boolean updateEvidence(Claim claim, List<KnowledgeSearch.Hit> hits) {
    return Boolean.TRUE.equals(
        tx.execute(
            t -> {
              service.lock();
              if (!active(claim)) return false;
              return repository.updateRetrievalEvidence(
                  claim.id(), claim.token(), service.json(hits));
            }));
  }

  private boolean beginGeneration(Claim claim) {
    String stage = DiagnosisStatus.GENERATING.name();
    return Boolean.TRUE.equals(
        tx.execute(
            t -> {
              service.lock();
              if (!active(claim)) return false;
              int changed = repository.beginGeneration(claim.id(), claim.token());
              if (changed == 1) service.event(claim.id(), stage, stage);
              return changed == 1;
            }));
  }

  private void complete(Claim claim, DiagnosisStatus outcome, JsonNode report, String code) {
    String status = outcome.name();
    tx.executeWithoutResult(
        t -> {
          service.lock();
          if (!active(claim))
            throw DiagnosisService.error(409, "DIAGNOSIS_GRAPH_DEADLINE_EXCEEDED");
          checkpoint(claim, "FINALIZE");
          int changed =
              repository.completeSession(
                  claim.id(), claim.token(), outcome, service.json(report), code, Instant.now());
          if (changed == 1) {
            graph.finish(claim.id(), claim.token(), outcome, code);
            service.event(claim.id(), status, status);
          }
        });
  }

  private void fail(Claim claim, String code) {
    if ("DIAGNOSIS_GRAPH_BUDGET_EXHAUSTED".equals(code)) {
      try {
        if (partialBudget(claim, code)) return;
      } catch (Exception ex) {
        failTerminal(claim, safeCode(ex));
        return;
      }
    }
    failTerminal(claim, code);
  }

  private void failTerminal(Claim claim, String code) {
    tx.executeWithoutResult(
        t -> {
          service.lock();
          int changed =
              repository.failClaimedSession(claim.id(), claim.token(), code, Instant.now());
          if (changed == 1) {
            tools.finishRunning(claim.id(), "FAILED", "TOOL_SESSION_FAILED");
            service.event(claim.id(), DiagnosisStatus.FAILED.name(), DiagnosisStatus.FAILED.name());
          }
        });
  }

  private boolean partialBudget(Claim claim, String code) {
    return Boolean.TRUE.equals(
        tx.execute(
            t -> {
              service.lock();
              if (!active(claim)) return false;
              Authentication auth = authenticate(claim.user());
              incidents.get(claim.incidentId(), auth);
              var hits = service.evidence(service.row(claim.id()));
              for (var hit : hits)
                if (!service.current(hit, auth))
                  throw DiagnosisService.error(409, "DIAGNOSIS_EVIDENCE_REVOKED");
              var live =
                  tools.isEnabled()
                      ? tools.list(claim.id(), auth).stream()
                          .filter(e -> !"KB_REFERENCE".equals(e.sourceType()))
                          .toList()
                      : List.<Evidence>of();
              for (var e : live)
                if (!e.current() || !tools.current(e, auth))
                  throw DiagnosisService.error(409, "DIAGNOSIS_EVIDENCE_REVOKED");
              if (hits.isEmpty() && live.isEmpty()) return false;
              var report = (com.fasterxml.jackson.databind.node.ObjectNode) manualReport();
              report.put("summary", "诊断执行预算已耗尽；仅保留已授权证据与人工排查建议，尚未确认根因。");
              report.set(
                  "limitations",
                  mapper.valueToTree(List.of("诊断预算已耗尽，未继续调用工具或模型。", "仅供人工参考，尚未确认根因与恢复状态。")));
              report.set(
                  "knowledgeSources",
                  mapper.valueToTree(
                      hits.stream()
                          .map(
                              h ->
                                  Map.of(
                                      "documentId",
                                      h.docId(),
                                      "versionId",
                                      h.versionId(),
                                      "chunkId",
                                      h.chunkId(),
                                      "title",
                                      h.title(),
                                      "startLine",
                                      h.startLine(),
                                      "endLine",
                                      h.endLine()))
                          .toList()));
              if (tools.isEnabled()) {
                report.set(
                    "toolInputEvidenceIds",
                    mapper.valueToTree(live.stream().map(Evidence::evidenceId).toList()));
                report.set("toolSources", reportParser.toolSources(live));
              }
              graph.closeRunningStepForPartial(claim.id(), claim.token(), code);
              complete(claim, DiagnosisStatus.PARTIAL, report, code);
              tools.finishRunning(claim.id(), "FAILED", "TOOL_SESSION_FAILED");
              return true;
            }));
  }

  private String safeCode(Exception ex) {
    if (ex instanceof BusinessException business) {
      String code = business.code();
      if (code == null) return "DIAGNOSIS_GENERATION_FAILED";
      if (DiagnosisReportParser.isValidationCode(code)) return code;
      if (Set.of(
              "LLM_NOT_CONFIGURED",
              "LLM_UNAVAILABLE",
              "LLM_INTERRUPTED",
              "INVALID_LLM_RESPONSE",
              "LLM_TOOL_RESPONSE_REJECTED",
              "INVALID_DIAGNOSIS_REPORT",
              "LLM_INCOMPLETE_OUTPUT",
              "DIAGNOSIS_MODEL_BUSY",
              "DIAGNOSIS_MODEL_FAILED",
              "DIAGNOSIS_CONTEXT_INVALID",
              "DIAGNOSIS_INVALID_CITATION",
              "DIAGNOSIS_PROFILE_CHANGED",
              "DIAGNOSIS_EVIDENCE_REVOKED",
              "DIAGNOSIS_PERMISSION_REVOKED",
              "DIAGNOSIS_GRAPH_BUDGET_EXHAUSTED",
              "DIAGNOSIS_GRAPH_DEADLINE_EXCEEDED",
              "DIAGNOSIS_GRAPH_STALE_CLAIM",
              "DIAGNOSIS_GRAPH_VERSION_CHANGED",
              "DIAGNOSIS_GRAPH_NODE_RUNNING",
              "DIAGNOSIS_EXECUTION_INTERRUPTED",
              "DIAGNOSIS_INVALID_TOOL_PLAN")
          .contains(code)) return code;
      if (business.status() == 403 || business.status() == 404)
        return "DIAGNOSIS_PERMISSION_REVOKED";
    }
    return "DIAGNOSIS_GENERATION_FAILED";
  }

  private com.fasterxml.jackson.databind.node.ObjectNode manualReport() {
    return mapper.valueToTree(
        Map.of(
            "summary",
            "缺少已发布且授权的知识证据，暂不推断故障原因。",
            "possibleCauses",
            List.of(),
            "confirmedFacts",
            List.of(),
            "missingEvidence",
            List.of("缺少可核对的监控指标和查询窗口。", "缺少可用的知识来源和用于复核根因的独立观测。"),
            "troubleshootingSteps",
            List.of(
                Map.of(
                    "order",
                    1,
                    "action",
                    "人工核对关联告警、服务状态、近期变更和原始监控日志。",
                    "expectedObservation",
                    "补充可验证的实时指标与错误信息。",
                    "riskLevel",
                    "LOW")),
            "knowledgeSources",
            List.of(),
            "limitations",
            List.of("本次没有可引用的知识证据。", "未查询实时监控指标，不能确认真实根因。", "所有步骤仅供人工参考，不自动执行任何操作。")));
  }
}
