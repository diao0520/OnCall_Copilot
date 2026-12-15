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

import com.fasterxml.jackson.databind.JsonNode;
import io.oncall.alert.diagnosis.DiagnosisGraphStatus.Checkpoint;
import io.oncall.alert.diagnosis.DiagnosisGraphStatus.StepState;
import io.oncall.alert.tools.ToolsProperties;
import java.time.Instant;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** Persistent checkpoints for the existing read-only pipeline, not an adaptive agent graph. */
@Service
public class DiagnosisGraphService {
  static final String APPROVAL_NODE = "APPROVAL_GATE";
  public static final String VERSION = "readonly-checkpoints-v1";
  public static final String ADAPTIVE_VERSION = "readonly-adaptive-v1";

  private final DiagnosisProperties properties;
  private final ToolsProperties toolsProperties;

  public static final List<String> TOOLS =
      List.of("query_metrics", "query_traces", "search_logs", "health_check", "get_deployment");
  private static final Set<String> NODES =
      Set.of(
          "LOAD_INCIDENT",
          "QUERY_REWRITE",
          "RETRIEVE_KB",
          "RUN_TOOLS",
          "PLAN",
          "SUMMARIZE",
          APPROVAL_NODE,
          "FINALIZE");
  private final DiagnosisRepository repository;
  private final DiagnosisService sessions;
  private final TransactionTemplate tx;
  private final int maxTools, maxModels, maxSteps, deadlineSeconds;

  public record Step(
      String stepId,
      String node,
      int attempt,
      String status,
      long fencingToken,
      Instant startedAt,
      Instant completedAt,
      String errorCode) {}

  public record Decision(String tool, String decision) {}

  public record GraphView(
      String graphVersion,
      String node,
      String status,
      long fencingToken,
      int toolReservations,
      int modelReservations,
      int stepCount,
      int maxTools,
      int maxModels,
      int maxSteps,
      Instant deadlineAt,
      long version,
      List<Step> steps,
      List<Decision> decisions,
      String stopReason) {}

  public DiagnosisGraphService(
      DiagnosisRepository repository,
      DiagnosisService sessions,
      PlatformTransactionManager manager,
      DiagnosisProperties properties,
      ToolsProperties toolsProperties) {
    this.repository = repository;
    this.sessions = sessions;
    this.tx = new TransactionTemplate(manager);
    this.properties = properties;
    this.toolsProperties = toolsProperties;
    this.maxTools = properties.graph().maxTools();
    this.maxModels = properties.graph().maxModels();
    this.maxSteps = properties.graph().maxSteps();
    this.deadlineSeconds = properties.graph().deadlineSeconds();
  }

  /** Caller must first authorize the diagnosis session. This view never includes model output. */
  public GraphView view(String id) {
    var row = repository.findCheckpoint(id);
    if (row == null) return null;
    var steps = repository.graphSteps(id);
    var plan = sessions.parse(row.planJson());
    return new GraphView(
        row.graphVersion(),
        row.node(),
        row.status().name(),
        row.fencingToken(),
        row.toolReserved(),
        row.modelReserved(),
        row.stepCount(),
        row.maxTools(),
        row.maxModels(),
        row.maxSteps(),
        row.deadlineAt(),
        row.version(),
        List.copyOf(steps),
        decisions(plan),
        stopReason(plan));
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void lockApprovalWorkflow() {
    sessions.lock();
  }

  public boolean isApprovalForSession(String sessionId, String approvalId) {
    return sessionId != null && repository.isApprovalForSession(sessionId, approvalId);
  }

  public String waitingApproval(String id) {
    var pending = repository.approvalPause(id);
    return pending == null ? null : pending.approvalId();
  }

  public List<String> waitingApprovals() {
    return repository.waitingApprovals();
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void pauseForApproval(
      String id,
      String token,
      String approvalId,
      DiagnosisStatus outcome,
      JsonNode report,
      String code) {
    if (!begin(id, token, APPROVAL_NODE, 0, 0, 0)) throw error("DIAGNOSIS_GRAPH_STALE_APPROVAL");
    repository.pauseForApproval(
        id, token, approvalId, outcome, sessions.json(report), code, Instant.now());
    sessions.event(id, DiagnosisStatus.WAITING_APPROVAL.name(), APPROVAL_NODE);
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void resolveApproval(String id, String approvalId, String decisionCode) {
    if (id == null) return;
    var pause = repository.approvalPause(id);
    if (pause == null || !approvalId.equals(pause.approvalId())) return;
    // 人工等待没有工作租约，恢复只推进已持久化的节点，不重放模型或工具。
    if (decisionCode == null) {
      repository.resumeApproval(id, approvalId);
      sessions.event(id, DiagnosisStatus.RUNNING.name(), APPROVAL_NODE);
    }
    var outcome =
        decisionCode == null
            ? pause.outcome()
            : "APPROVAL_CANCELLED".equals(decisionCode)
                ? DiagnosisStatus.CANCELLED
                : DiagnosisStatus.PARTIAL;
    String code = decisionCode == null ? sessions.row(id).errorCode() : decisionCode;
    repository.finishApproval(id, outcome, code, decisionCode == null, Instant.now());
    sessions.event(id, outcome.name(), outcome.name());
  }

  public void beginClaim(String id, String token) {
    tx.executeWithoutResult(
        t -> {
          sessions.lock();
          requireSession(id, token);
          var row = repository.findLockedCheckpoint(id);
          Instant now = Instant.now();
          if (row == null) {
            repository.initializeCheckpoint(
                id,
                properties.graph().adaptiveEnabled() && toolsProperties.enabled()
                    ? ADAPTIVE_VERSION
                    : VERSION,
                token,
                maxTools,
                maxModels,
                maxSteps,
                now.plusSeconds(deadlineSeconds),
                now);
          } else {
            if (!supported(row.graphVersion())) throw error("DIAGNOSIS_GRAPH_VERSION_CHANGED");
            if (!row.deadlineAt().isAfter(now)) throw error("DIAGNOSIS_GRAPH_DEADLINE_EXCEEDED");
            if (!row.status().allows(Checkpoint.READY)) throw error("DIAGNOSIS_GRAPH_STALE_CLAIM");
            repository.reclaimCheckpoint(id, token, now);
          }
        });
  }

  /**
   * Reserve the whole fixed tool batch before any external request. Reservations are never
   * refunded.
   */
  public boolean begin(String id, String token, String node, int tools, int models, int steps) {
    if (!validNode(node) || tools < 0 || models < 0 || steps < 0)
      throw new IllegalArgumentException("Invalid graph node");
    return Boolean.TRUE.equals(
        tx.execute(
            t -> {
              sessions.lock();
              requireSession(id, token);
              var row = checkpoint(id, token);
              if (completed(id, node)) return false;
              Instant now = Instant.now();
              if (!row.deadlineAt().isAfter(now)) throw error("DIAGNOSIS_GRAPH_DEADLINE_EXCEEDED");
              if ("PLAN".equals(node) && row.maxModels() - row.modelReserved() < 2)
                throw error("DIAGNOSIS_GRAPH_BUDGET_EXHAUSTED");
              if (row.toolReserved() + tools > row.maxTools()
                  || row.modelReserved() + models > row.maxModels()
                  || row.stepCount() + steps > row.maxSteps())
                throw error("DIAGNOSIS_GRAPH_BUDGET_EXHAUSTED");
              if (repository.hasRunningStep(id)) throw error("DIAGNOSIS_GRAPH_NODE_RUNNING");
              if (!row.status().allows(Checkpoint.RUNNING))
                throw error("DIAGNOSIS_GRAPH_STALE_CLAIM");
              int attempt = repository.nextAttempt(id, node);
              repository.startStep(id, node, attempt, row.fencingToken(), now);
              repository.reserveStep(id, node, tools, models, steps, now);
              sessions.event(id, repository.sessionStatus(id).name(), eventStage(node, "STARTED"));
              return true;
            }));
  }

  public boolean completed(String id, String node) {
    return repository.graphStepCompleted(id, node);
  }

  public boolean complete(String id, String token, String node, JsonNode output) {
    return Boolean.TRUE.equals(
        tx.execute(
            t -> {
              sessions.lock();
              requireSession(id, token);
              var row = checkpoint(id, token);
              Instant now = Instant.now();
              if (!row.deadlineAt().isAfter(now)) throw error("DIAGNOSIS_GRAPH_DEADLINE_EXCEEDED");
              if (!row.status().allows(Checkpoint.READY))
                throw error("DIAGNOSIS_GRAPH_STALE_CLAIM");
              int changed = repository.finishStep(id, node, row.fencingToken(), now);
              if (changed != 1) throw error("DIAGNOSIS_GRAPH_STALE_CLAIM");
              repository.saveStepOutput(
                  id,
                  output == null || "PLAN".equals(node) ? null : sessions.json(output),
                  "PLAN".equals(node) && output != null ? sessions.json(output) : null,
                  now);
              sessions.event(
                  id, repository.sessionStatus(id).name(), eventStage(node, "COMPLETED"));
              return true;
            }));
  }

  public JsonNode output(String id) {
    return sessions.parse(repository.graphOutput(id));
  }

  /** Called while dispatch lock is held for an expired session; false means no safe restart. */
  public boolean recover(String id) {
    return Boolean.TRUE.equals(
        tx.execute(
            t -> {
              sessions.lock();
              var row = repository.findLockedCheckpoint(id);
              if (row == null || !row.status().allows(Checkpoint.FAILED)) return false;
              int changed = repository.interruptRunningStep(id, Instant.now());
              boolean ready =
                  changed == 0
                      && supported(row.graphVersion())
                      && row.deadlineAt().isAfter(Instant.now())
                      && row.status().allows(Checkpoint.READY);
              repository.recordRecoveryStatus(id, ready, Instant.now());
              return ready;
            }));
  }

  void closeRunningStepForPartial(String id, String token, String code) {
    tx.executeWithoutResult(
        t -> {
          sessions.lock();
          requireSession(id, token);
          var row = checkpoint(id, token);
          if (row.status() != Checkpoint.RUNNING) return;
          var now = Instant.now();
          repository.finishRunningSteps(id, StepState.FAILED, code, row.fencingToken(), now);
          repository.recordRecoveryStatus(id, true, now);
        });
  }

  void finish(String id, String token, DiagnosisStatus status, String code) {
    var target = Checkpoint.finished(status);
    tx.executeWithoutResult(
        t -> {
          sessions.lock();
          var claim = repository.findLockedCheckpoint(id);
          if (claim == null
              || !Objects.equals(token, claim.claimToken())
              || !claim.status().allows(target)) return;
          repository.finishRunningSteps(
              id,
              target == Checkpoint.CANCELLED ? StepState.CANCELLED : StepState.FAILED,
              code,
              claim.fencingToken(),
              Instant.now());
          repository.finishCheckpoint(id, token, target, Instant.now());
        });
  }

  public boolean active(String id, String token) {
    Instant deadline = repository.activeDeadline(id, token, Instant.now());
    return deadline != null && deadline.isAfter(Instant.now());
  }

  private List<Decision> decisions(JsonNode value) {
    if (value == null || !value.path("decisions").isArray()) return List.of();
    var result = new ArrayList<Decision>();
    for (var item : value.path("decisions"))
      if (TOOLS.contains(item.path("tool").asText())
          && Set.of("CONTINUE", "STOP_SUFFICIENT_REMOTE", "STOP_PLAN_EXHAUSTED")
              .contains(item.path("decision").asText()))
        result.add(new Decision(item.path("tool").asText(), item.path("decision").asText()));
    return List.copyOf(result);
  }

  private String stopReason(JsonNode value) {
    if (value == null) return null;
    String reason = value.path("stopReason").asText();
    return Set.of("MODEL_STOP_NO_LIVE_EVIDENCE", "STOP_SUFFICIENT_REMOTE", "STOP_PLAN_EXHAUSTED")
            .contains(reason)
        ? reason
        : null;
  }

  private static String eventStage(String node, String action) {
    return "GRAPH_"
        + node.replace("CHECK_EVIDENCE_", "CHECK_")
            .replace("SELECT_TOOL_", "SELECT_")
            .replace("RUN_TOOL_", "RUN_")
        + "_"
        + action;
  }

  public static boolean supported(String version) {
    return VERSION.equals(version) || ADAPTIVE_VERSION.equals(version);
  }

  public boolean adaptive(String id) {
    var state = view(id);
    return state != null && ADAPTIVE_VERSION.equals(state.graphVersion());
  }

  private static boolean validNode(String node) {
    return NODES.contains(node)
        || TOOLS.stream()
            .anyMatch(
                tool ->
                    node.equals("SELECT_TOOL_" + tool.toUpperCase(Locale.ROOT))
                        || node.equals("RUN_TOOL_" + tool.toUpperCase(Locale.ROOT))
                        || node.equals("CHECK_EVIDENCE_" + tool.toUpperCase(Locale.ROOT)));
  }

  public JsonNode plan(String id) {
    return sessions.parse(repository.graphPlan(id));
  }

  /** Persist only public branch summaries, never hidden model reasoning. */
  public void decision(String id, String token, String tool, String decision) {
    if (!TOOLS.contains(tool)
        || !Set.of("CONTINUE", "STOP_SUFFICIENT_REMOTE", "STOP_PLAN_EXHAUSTED").contains(decision))
      throw new IllegalArgumentException("Invalid evidence decision");
    tx.executeWithoutResult(
        t -> {
          sessions.lock();
          requireSession(id, token);
          checkpoint(id, token);
          var value = plan(id);
          if (value == null || !value.isObject()) throw error("DIAGNOSIS_INVALID_TOOL_PLAN");
          var copy = (com.fasterxml.jackson.databind.node.ObjectNode) value.deepCopy();
          var decisions = copy.withArray("decisions");
          decisions.addObject().put("tool", tool).put("decision", decision);
          if (decision.startsWith("STOP_")) copy.put("stopReason", decision);
          repository.saveGraphPlan(id, sessions.json(copy), Instant.now());
        });
  }

  private void requireSession(String id, String token) {
    if (!repository.hasSessionClaim(id, token, Instant.now()))
      throw error("DIAGNOSIS_GRAPH_STALE_CLAIM");
  }

  private DiagnosisRepository.CheckpointRow checkpoint(String id, String token) {
    var row = repository.lockGraphCheckpoint(id);
    if (!token.equals(row.claimToken())) throw error("DIAGNOSIS_GRAPH_STALE_CLAIM");
    return row;
  }

  private static io.oncall.common.BusinessException error(String code) {
    return DiagnosisService.error(409, code);
  }
}
