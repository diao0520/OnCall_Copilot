/*
 * Copyright 2026 mumu
 *
 * Li

censed under the Apache License, Version 2.0 (the "License");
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
package io.oncall.alert.tickets;

import io.oncall.alert.incident.IncidentRepository;
import io.oncall.alert.incident.IncidentView;
import io.oncall.alert.platform.Digests;
import static io.oncall.alert.tickets.TicketAccess.error;
import static io.oncall.alert.tickets.TicketModels.*;

import com.fasterxml.jackson.databind.*;
import io.oncall.alert.*;
import io.oncall.alert.diagnosis.DiagnosisApprovalGateway;
import io.oncall.alert.diagnosis.DiagnosisGraphService;
import io.oncall.alert.diagnosis.DiagnosisService;
import io.oncall.alert.diagnosis.DiagnosisStatus;
import io.oncall.alert.incident.IncidentStatus;
import io.oncall.alert.tickets.TicketPersistence.ApprovalRow;
import io.oncall.alert.tickets.TicketPersistence.WorkOrderRow;
import io.oncall.common.BusinessException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class TicketService implements DiagnosisApprovalGateway {
  private final DiagnosisGraphService graph;
  private final TicketPersistence persistence;
  private final IncidentRepository incidents;
  private final DiagnosisService diagnoses;
  private final TicketAccess access;
  private final ObjectMapper mapper;
  private final TransactionTemplate tx;
  private final TicketOutbox outbox;
  private final TicketRequestLedger ticketRequests;

  public TicketService(
      IncidentRepository incidents,
      DiagnosisService diagnoses,
      DiagnosisGraphService graph,
      TicketAccess access,
      ObjectMapper mapper,
      PlatformTransactionManager manager,
      TicketOutbox outbox,
      TicketRequestLedger ticketRequests,
      TicketPersistence persistence) {
    this.persistence = persistence;
    this.incidents = incidents;
    this.diagnoses = diagnoses;
    this.graph = graph;
    this.access = access;
    this.mapper = mapper;
    this.tx = new TransactionTemplate(manager);
    this.outbox = outbox;
    this.ticketRequests = ticketRequests;
  }

  public Capabilities capabilities(Authentication auth) {
    return access.capabilities(auth);
  }

  private <T> T atomic(Supplier<T> body) {
    return tx.execute(
        s -> {
          lock();
          return body.get();
        });
  }

  private void lock() {
    persistence.lockTicketWorkflow();
  }

  private IncidentView incident(String id, Authentication auth) {
    var i = incidents.get(id, auth);
    access.scope(i, auth);
    return i;
  }

  private IncidentView lockIncident(String id, Authentication auth) {
    incident(id, auth);
    persistence.lockIncident(id);
    return incident(id, auth);
  }

  private static Timestamp now() {
    return Timestamp.from(Instant.now());
  }

  private String json(Object value) {
    try {
      return mapper.writeValueAsString(value);
    } catch (Exception e) {
      throw new IllegalStateException("工单序列化失败");
    }
  }

  private JsonNode parse(String value) {
    try {
      return value == null ? null : mapper.readTree(value);
    } catch (Exception e) {
      throw new IllegalStateException("工单存储格式错误");
    }
  }

  private String key(String operation, String user, String supplied) {
    if (supplied == null || !supplied.matches("[A-Za-z0-9._:-]{1,100}"))
      throw error(400, "IDEMPOTENCY_KEY_REQUIRED");
    return Digests.key(operation, user, supplied);
  }

  private String prior(String key, String hash) {
    var previous = ticketRequests.find(key);
    if (previous == null) return null;
    if (!hash.equals(previous.hash())) throw error(409, "IDEMPOTENCY_CONFLICT");
    return previous.resourceId();
  }

  private void remember(String key, String hash, String resource) {
    ticketRequests.record(key, hash, resource);
  }

  private Payload payload(String raw) {
    try {
      return mapper.readValue(raw, Payload.class);
    } catch (Exception e) {
      throw new IllegalStateException("工单建议存储错误");
    }
  }

  private Payload normalized(Payload p) {
    if (p == null
        || p.title() == null
        || p.title().isBlank()
        || p.title().length() > 200
        || p.solutionProposal() == null
        || p.solutionProposal().isBlank()
        || p.solutionProposal().length() > 4000
        || p.assigneeId() == null
        || p.assigneeId().isBlank()
        || p.assigneeId().length() > 100) throw error(400, "TICKET_PAYLOAD_INVALID");
    return new Payload(p.title().trim(), p.solutionProposal().trim(), p.assigneeId().trim());
  }

  private static boolean usableDiagnosis(String status) {
    return DiagnosisStatus.COMPLETED.name().equals(status)
        || DiagnosisStatus.PARTIAL.name().equals(status);
  }

  private static boolean inactiveIncident(String status) {
    return IncidentStatus.RESOLVED.name().equals(status)
        || IncidentStatus.CLOSED.name().equals(status);
  }

  private void currentDiagnosis(ApprovalRow approval, Authentication auth, boolean deciding) {
    String session = approval.sessionId();
    if (session == null) return;
    var d = diagnoses.get(session, auth);
    if (!d.incidentId().equals(approval.incidentId())
        || !(usableDiagnosis(d.status())
            || (deciding && approval.id().equals(graph.waitingApproval(session))))
        || !d.evidenceCurrent()
        || d.report() == null) throw error(409, "EVIDENCE_REVOKED");
  }

  private void expire(String id) {
    tx.executeWithoutResult(
        s -> {
          lock();
          graph.lockApprovalWorkflow();
          int changed = persistence.expireApproval(id, now());
          if (changed == 1) {
            var expired = persistence.approval(id);
            graph.resolveApproval(expired.sessionId(), id, "APPROVAL_EXPIRED");
            incidents.timeline(
                expired.incidentId(), "APPROVAL_EXPIRED", "人工审批有效期已结束；审批ID " + id, "system");
          }
        });
  }

  public Approval create(CreateApproval request, String supplied, Authentication suppliedAuth) {
    return getApproval(createId(request, supplied, suppliedAuth, null), suppliedAuth);
  }

  private String createId(
      CreateApproval request,
      String supplied,
      Authentication suppliedAuth,
      String graphApprovalId) {
    Authentication auth = access.require(suppliedAuth, "REQUEST");
    incident(request.incidentId(), auth);
    if (request.expectedIncidentVersion() == null) throw error(400, "TICKET_PAYLOAD_INVALID");
    if (request.purpose() != null && !request.purpose().equals("PRIMARY"))
      throw error(400, "TICKET_PURPOSE_INVALID");
    if (!Set.of("LOW", "MEDIUM", "HIGH").contains(Objects.toString(request.riskLevel(), "")))
      throw error(400, "TICKET_PAYLOAD_INVALID");
    Payload payload =
        normalized(new Payload(request.title(), request.solutionProposal(), request.assigneeId()));
    access.assignee(payload.assigneeId());
    String operation = graphApprovalId == null ? "APPROVAL_CREATE" : "GRAPH_APPROVAL_CREATE";
    String key = key(operation, auth.getName(), supplied), hash = Digests.sha256(json(request));
    return atomic(
        () -> {
          access.require(auth, "REQUEST");
          if (request.sessionId() != null) graph.lockApprovalWorkflow();
          var inc = lockIncident(request.incidentId(), auth);
          String old = prior(key, hash);
          if (old != null) return old;
          if (inc.version() != request.expectedIncidentVersion())
            throw error(409, "INCIDENT_VERSION_CONFLICT");
          if (inactiveIncident(inc.status())) throw error(409, "APPROVAL_NOT_EXECUTABLE");
          if (request.sessionId() != null) {
            var d = diagnoses.get(request.sessionId(), auth);
            if (!d.incidentId().equals(inc.incidentId())
                || !(usableDiagnosis(d.status())
                    || (graphApprovalId != null
                        && graphApprovalId.equals(graph.waitingApproval(d.sessionId()))))
                || !d.evidenceCurrent()
                || d.report() == null) throw error(409, "EVIDENCE_REVOKED");
          }
          String created = graphApprovalId == null ? UUID.randomUUID().toString() : graphApprovalId;
          String content = json(payload);
          Instant instant = Instant.now();
          persistence.insertApproval(
              created,
              inc,
              request.sessionId(),
              auth.getName(),
              request.riskLevel(),
              content,
              instant);
          incidents.timeline(
              inc.incidentId(),
              "APPROVAL_REQUESTED",
              "申请创建人工处置主工单；审批ID " + created,
              auth.getName());
          remember(key, hash, created);
          return created;
        });
  }

  @Override
  public void validateRequest(Authentication auth, String assigneeId) {
    access.require(auth, "REQUEST");
    access.assignee(assigneeId);
  }

  @Override
  public void request(
      String sessionId,
      String token,
      String incidentId,
      long incidentVersion,
      String assigneeId,
      JsonNode report,
      DiagnosisStatus outcome,
      String code,
      Authentication auth) {
    String approvalId = UUID.randomUUID().toString();
    String title = "诊断建议 · " + incidentId;
    StringBuilder proposal = new StringBuilder(report.path("summary").asText());
    String risk = "LOW";
    for (var step : report.path("troubleshootingSteps")) {
      proposal.append("\n- ").append(step.path("action").asText());
      String stepRisk = step.path("riskLevel").asText("MEDIUM");
      if ("HIGH".equals(stepRisk) || ("MEDIUM".equals(stepRisk) && "LOW".equals(risk))) {
        risk = stepRisk;
      }
    }
    int draftEnd = Math.min(proposal.length(), 4000);
    if (draftEnd < proposal.length() && Character.isHighSurrogate(proposal.charAt(draftEnd - 1)))
      draftEnd--;
    String draft = proposal.substring(0, draftEnd);
    String draftRisk = risk;
    atomic(
        () -> {
          graph.lockApprovalWorkflow();
          graph.pauseForApproval(sessionId, token, approvalId, outcome, report, code);
          return createId(
              new CreateApproval(
                  incidentId,
                  incidentVersion,
                  sessionId,
                  title,
                  draft,
                  assigneeId,
                  "PRIMARY",
                  draftRisk),
              "diagnosis:" + sessionId,
              auth,
              approvalId);
        });
  }

  @Override
  public void expireWaiting() {
    var waiting = graph.waitingApprovals();
    if (!waiting.isEmpty())
      for (String approvalId : persistence.expiredPendingApprovals(waiting, now()))
        expire(approvalId);
  }

  @Override
  public io.oncall.alert.diagnosis.DiagnosisModels.Session cancelDiagnosis(
      String id, Authentication supplied) {
    var auth = access.require(supplied, "READ");
    return atomic(
        () -> {
          graph.lockApprovalWorkflow();
          String waiting = graph.waitingApproval(id);
          var cancelled = diagnoses.cancel(id, auth);
          if (waiting != null) {
            var row = persistence.approval(waiting);
            if (ApprovalStatus.Decision.CANCEL.next(row.status()) != null) {
              int changed =
                  persistence.saveDecision(
                      waiting,
                      ApprovalStatus.CANCELLED,
                      null,
                      auth.getName(),
                      "诊断会话已取消",
                      null,
                      null,
                      now());
              if (changed != 1) throw error(409, "APPROVAL_VERSION_CONFLICT");
              incidents.timeline(
                  row.incidentId(),
                  "APPROVAL_DECIDED",
                  "审批 " + waiting + " → " + ApprovalStatus.CANCELLED,
                  auth.getName());
            }
          }
          return cancelled;
        });
  }

  public Approval getApproval(String id, Authentication supplied) {
    Authentication auth = access.require(supplied, "READ");
    var before = persistence.approval(id);
    incident(before.incidentId(), auth);
    expire(id);
    return approval(persistence.approval(id), auth);
  }

  private boolean draftVisible(ApprovalRow approval, Authentication auth) {
    return !graph.isApprovalForSession(approval.sessionId(), approval.id())
        || diagnoses.get(approval.sessionId(), auth).evidenceCurrent();
  }

  private Approval approval(ApprovalRow r, Authentication auth) {
    boolean visible = draftVisible(r, auth);
    return new Approval(
        r.id(),
        r.incidentId(),
        r.sessionId(),
        r.status(),
        r.executionStatus(),
        r.version(),
        r.approvedVersion(),
        r.requestedBy(),
        r.approverId(),
        r.reason(),
        r.riskLevel(),
        r.purpose(),
        r.incidentVersion(),
        visible
            ? parse(r.originalPayload())
            : mapper.valueToTree(new Payload("诊断建议", "诊断依据已撤回或当前账号无权查看", "")),
        visible ? parse(r.approvedPayload()) : null,
        r.payloadHash(),
        r.approvedPayloadHash(),
        r.createdAt(),
        r.expiresAt(),
        r.decidedAt(),
        r.workOrderId(),
        visible ? r.errorCode() : "EVIDENCE_REVOKED");
  }

  public List<Approval> approvals(String incidentId, Authentication supplied) {
    Authentication auth = access.require(supplied, "READ");
    incident(incidentId, auth);
    return persistence.approvalIds(incidentId).stream().map(id -> getApproval(id, auth)).toList();
  }

  public Approval decide(
      String id, Decision request, String supplied, Authentication suppliedAuth) {
    var action = ApprovalStatus.Decision.parse(request.action());
    Authentication auth =
        access.require(
            suppliedAuth, action == ApprovalStatus.Decision.CANCEL ? "REQUEST" : "APPROVE");
    var initial = persistence.approval(id);
    incident(initial.incidentId(), auth);
    expire(id);
    String key = key("APPROVAL_DECIDE:" + id, auth.getName(), supplied),
        hash = Digests.sha256(json(request));
    atomic(
        () -> {
          access.require(auth, action == ApprovalStatus.Decision.CANCEL ? "REQUEST" : "APPROVE");
          var r = persistence.approval(id);
          if (r.sessionId() != null) graph.lockApprovalWorkflow();
          var inc = lockIncident(r.incidentId(), auth);
          String old = prior(key, hash);
          if (old != null) return old;
          if (action == null) throw error(400, "TICKET_ACTION_INVALID");
          if (action == ApprovalStatus.Decision.CANCEL) {
            if (!auth.getName().equals(r.requestedBy()) && !TicketAccess.role(auth, "ROLE_ADMIN"))
              throw error(403, "TICKET_ACTION_DENIED");
          } else if (auth.getName().equals(r.requestedBy()))
            throw error(403, "SELF_APPROVAL_FORBIDDEN");
          if (!r.expiresAt().isAfter(Instant.now())) throw error(409, "APPROVAL_EXPIRED");
          var target = action.target();
          Payload approved =
              normalized(
                  request.editedPayload() == null
                      ? payload(r.originalPayload())
                      : request.editedPayload());
          String approvedJson = json(approved), approvedHash = Digests.sha256(approvedJson);
          if (target.matches(r.status())
              && auth.getName().equals(r.approverId())
              && Objects.equals(request.reason(), r.reason())
              && request.expectedVersion() != null
              && r.version() == request.expectedVersion() + 1
              && (action != ApprovalStatus.Decision.APPROVE
                  || approvedHash.equals(r.approvedPayloadHash()))) {
            remember(key, hash, id);
            return id;
          }
          if (action.next(r.status()) == null) throw error(409, "APPROVAL_NOT_EXECUTABLE");
          if (request.expectedVersion() == null || r.version() != request.expectedVersion())
            throw error(409, "APPROVAL_VERSION_CONFLICT");
          if (request.reason() == null
              || request.reason().isBlank()
              || request.reason().length() > 1500) throw error(400, "TICKET_PAYLOAD_INVALID");
          if (action == ApprovalStatus.Decision.APPROVE) {
            var requester = access.require(access.current(r.requestedBy()), "REQUEST");
            access.assignee(approved.assigneeId());
            currentDiagnosis(r, auth, true);
            if (r.sessionId() != null && id.equals(graph.waitingApproval(r.sessionId()))) {
              access.require(requester, "DIAGNOSIS_RESUME");
              access.scope(inc, requester);
              currentDiagnosis(r, requester, true);
            }
            if (inc.version() != r.incidentVersion()) throw error(409, "INCIDENT_VERSION_CONFLICT");
            if (inactiveIncident(inc.status())) throw error(409, "APPROVAL_NOT_EXECUTABLE");
          }
          boolean approving = action == ApprovalStatus.Decision.APPROVE;
          int changed =
              persistence.saveDecision(
                  id,
                  target,
                  approving ? r.version() + 1 : null,
                  auth.getName(),
                  request.reason(),
                  approving ? approvedJson : null,
                  approving ? approvedHash : null,
                  now());
          if (changed != 1) throw error(409, "APPROVAL_VERSION_CONFLICT");
          incidents.timeline(
              inc.incidentId(), "APPROVAL_DECIDED", "审批 " + id + " → " + target, auth.getName());
          graph.resolveApproval(r.sessionId(), id, approving ? null : "APPROVAL_" + target.name());
          remember(key, hash, id);
          return id;
        });
    return getApproval(id, auth);
  }

  public WorkOrder execute(Execute request, String supplied, Authentication suppliedAuth) {
    Authentication auth = access.require(suppliedAuth, "EXECUTE");
    var initial = persistence.approval(request.approvalId());
    incident(initial.incidentId(), auth);
    expire(request.approvalId());
    String key = key("WORK_ORDER_EXECUTE", auth.getName(), supplied),
        hash = Digests.sha256(json(request));
    try {
      String id = atomic(() -> executeTransaction(request, key, hash, auth));
      return getOrder(id, auth);
    } catch (RuntimeException ex) {
      String code = ex instanceof BusinessException b ? b.code() : "TICKET_EXECUTION_FAILED";
      tx.executeWithoutResult(
          s -> {
            lock();
            var r = persistence.approval(request.approvalId());
            persistence.insertFailedExecution(
                request.approvalId(),
                request.approvedVersion() == null ? 0 : request.approvedVersion(),
                auth.getName(),
                code,
                now());
            if (!ApprovalStatus.Execution.SUCCEEDED.matches(r.executionStatus()))
              persistence.markApprovalFailed(request.approvalId(), code);
          });
      if (ex instanceof BusinessException b) throw b;
      throw error(409, "TICKET_EXECUTION_FAILED");
    }
  }

  private String executeTransaction(Execute request, String key, String hash, Authentication auth) {
    access.require(auth, "EXECUTE");
    var r = persistence.approval(request.approvalId());
    var inc = lockIncident(r.incidentId(), auth);
    var requester = access.require(access.current(r.requestedBy()), "REQUEST");
    if (graph.isApprovalForSession(r.sessionId(), r.id())) {
      access.require(requester, "DIAGNOSIS_RESUME");
      access.scope(inc, requester);
    }
    String prior = prior(key, hash);
    if (prior != null) {
      validateParticipants(r);
      return prior;
    }
    if (!ApprovalStatus.APPROVED.matches(r.status())
        || request.approvedVersion() == null
        || r.approvedVersion() == null
        || !r.approvedVersion().equals(request.approvedVersion()))
      throw error(409, "APPROVAL_NOT_EXECUTABLE");
    validateParticipants(r);
    if (ApprovalStatus.Execution.SUCCEEDED.matches(r.executionStatus())) {
      String existing = r.workOrderId();
      remember(key, hash, existing);
      return existing;
    }
    if (!r.expiresAt().isAfter(Instant.now())) throw error(409, "APPROVAL_EXPIRED");
    currentDiagnosis(r, auth, false);
    if (inactiveIncident(inc.status())) throw error(409, "APPROVAL_NOT_EXECUTABLE");
    var active = persistence.activePrimaryWorkOrders(inc.incidentId());
    if (!active.isEmpty()) {
      String existing = active.getFirst();
      markSuccess(r, existing, auth);
      remember(key, hash, existing);
      return existing;
    }
    if (inc.version() != r.incidentVersion()) throw error(409, "INCIDENT_VERSION_CONFLICT");
    if (inactiveIncident(inc.status())) throw error(409, "APPROVAL_NOT_EXECUTABLE");
    Payload approved = payload(r.approvedPayload());
    String id = UUID.randomUUID().toString();
    Timestamp instant = now();
    persistence.insertWorkOrder(id, inc, r.id(), approved, auth.getName(), instant);
    persistence.relateWorkOrder(inc.incidentId(), id, instant);
    persistence.reserveActiveWorkOrder(inc.incidentId(), id);
    if (!incidents.acknowledgeForPrimaryTicket(inc, approved.assigneeId(), instant))
      throw error(409, "INCIDENT_VERSION_CONFLICT");
    history(id, "CREATE", null, WorkOrderStatus.CREATED.name(), auth.getName(), "人工批准后创建");
    incidents.timeline(inc.incidentId(), "TICKET_CREATED", "创建工单 " + id, auth.getName());
    outbox.recordCreated(id, inc.incidentId());
    markSuccess(r, id, auth);
    remember(key, hash, id);
    return id;
  }

  private void validateParticipants(ApprovalRow r) {
    access.require(access.current(r.approverId()), "APPROVE");
    Payload approved = payload(r.approvedPayload());
    access.assignee(approved.assigneeId());
    if (!Digests.sha256(r.approvedPayload()).equals(r.approvedPayloadHash()))
      throw error(409, "APPROVAL_PAYLOAD_CHANGED");
  }

  private void markSuccess(ApprovalRow r, String id, Authentication auth) {
    persistence.markApprovalSucceeded(r.id(), id);
    persistence.insertSuccessfulExecution(r.id(), r.approvedVersion(), auth.getName(), id, now());
  }

  public List<Execution> executions(String id, Authentication auth) {
    getApproval(id, auth);
    return persistence.executions(id);
  }

  public WorkOrder getOrder(String id, Authentication supplied) {
    Authentication auth = access.require(supplied, "READ");
    var r = persistence.workOrder(id);
    incident(r.incidentId(), auth);
    return order(r, auth);
  }

  public List<WorkOrder> orders(String incidentId, Authentication supplied) {
    Authentication auth = access.require(supplied, "READ");
    incident(incidentId, auth);
    return persistence.workOrderIds(incidentId).stream().map(id -> getOrder(id, auth)).toList();
  }

  private WorkOrder order(WorkOrderRow r, Authentication auth) {
    boolean visible =
        r.approvalId() == null || draftVisible(persistence.approval(r.approvalId()), auth);
    return new WorkOrder(
        r.id(),
        r.incidentId(),
        r.approvalId(),
        r.orderNo(),
        visible ? r.title() : "诊断工单",
        r.severity(),
        r.service(),
        r.environment(),
        r.purpose(),
        r.assigneeId(),
        visible ? r.solutionProposal() : "诊断依据已撤回或当前账号无权查看",
        r.status(),
        r.version(),
        r.actualActions(),
        r.actionResult(),
        r.evidence(),
        r.performedAt(),
        r.createdBy(),
        r.createdAt(),
        r.updatedAt(),
        allowed(r.status(), auth));
  }

  private List<String> allowed(String status, Authentication auth) {
    var actions = new ArrayList<String>();
    for (var action : WorkOrderStatus.Action.values()) {
      if (access.permits(auth, action.permission) && action.next(status) != null)
        actions.add(action.name());
    }
    return List.copyOf(actions);
  }

  public WorkOrder act(String id, Action request, String supplied, Authentication suppliedAuth) {
    var action = WorkOrderStatus.Action.parse(request.action());
    String permission = action == null ? "EXECUTE" : action.permission;
    Authentication auth = access.require(suppliedAuth, permission);
    getOrder(id, auth);
    String key = key("WORK_ORDER_ACTION:" + id, auth.getName(), supplied),
        hash = Digests.sha256(json(request));
    atomic(
        () -> {
          access.require(auth, permission);
          var r = persistence.workOrder(id);
          var inc = lockIncident(r.incidentId(), auth);
          if (prior(key, hash) != null) return id;
          if (WorkOrderStatus.requiresRecoveryVerification(request.action()))
            throw error(409, "VERIFICATION_REQUIRED");
          if (request.expectedVersion() == null || r.version() != request.expectedVersion())
            throw error(409, "WORK_ORDER_VERSION_CONFLICT");
          if (request.reason() == null
              || request.reason().isBlank()
              || request.reason().length() > 1500) throw error(400, "TICKET_PAYLOAD_INVALID");
          String before = r.status();
          var target = action == null ? null : action.next(before);
          if (target == null) throw error(409, "TRANSITION_NOT_ALLOWED");
          if (action == WorkOrderStatus.Action.ASSIGN) access.assignee(request.assigneeId());
          if (action == WorkOrderStatus.Action.SUBMIT_FOR_VERIFICATION) {
            if (blank(request.actualActions())
                || blank(request.actionResult())
                || blank(request.evidence())
                || request.performedAt() == null
                || request.performedAt().isAfter(Instant.now())
                || request.performedAt().isBefore(r.createdAt()))
              throw error(400, "ACTUAL_ACTIONS_REQUIRED");
          }
          String after = target.name();
          int changed =
              persistence.updateWorkOrder(
                  id, before, action, target, r.assigneeId(), request, now());
          if (changed != 1) throw error(409, "WORK_ORDER_VERSION_CONFLICT");
          if (action == WorkOrderStatus.Action.SUBMIT_FOR_VERIFICATION)
            persistence.insertDisposition(id, request, auth.getName(), now());
          history(id, request.action(), before, after, auth.getName(), request.reason());
          incidents.timeline(
              inc.incidentId(),
              "TICKET_UPDATED",
              "工单 " + id + " " + before + " → " + after,
              auth.getName());
          outbox.recordUpdated(id, inc.incidentId());
          remember(key, hash, id);
          return id;
        });
    return getOrder(id, auth);
  }

  private static boolean blank(String v) {
    return v == null || v.isBlank() || v.length() > 4000;
  }

  public DispositionPage dispositions(String id, int page, int size, Authentication auth) {
    getOrder(id, auth);
    if (page < 1 || size < 1 || size > 100) throw error(400, "INVALID_PAGE");
    return persistence.dispositions(id, page, size);
  }

  public List<History> history(String id, Authentication auth) {
    getOrder(id, auth);
    return persistence.history(id);
  }

  private void history(
      String id, String action, String before, String after, String actor, String reason) {
    persistence.appendHistory(id, action, before, after, actor, reason, now());
  }
}
