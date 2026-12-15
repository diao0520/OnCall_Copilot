/*
 * Copyright 2026 mumu
 *
 * Lice

nsed under the Apache License, Version 2.0 (the "License");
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

import io.oncall.alert.incident.IncidentRepository;
import io.oncall.alert.incident.IncidentView;
import io.oncall.alert.platform.Digests;
import static io.oncall.alert.diagnosis.DiagnosisModels.*;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.*;
import io.oncall.alert.*;
import io.oncall.alert.diagnosis.model.DiagnosisModelGateway;
import io.oncall.alert.incident.IncidentStatus;
import io.oncall.alert.knowledge.*;
import io.oncall.alert.tools.ToolEvidenceService;
import io.oncall.common.BusinessException;
import java.time.Instant;
import java.util.*;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class DiagnosisService {
  static final Set<String> TERMINAL = DiagnosisStatus.terminalValues();
  private final DiagnosisRepository repository;
  private final IncidentRepository incidents;
  private final KnowledgeRepository knowledge;
  private final DiagnosisModelGateway gateway;
  private final ObjectMapper mapper;
  private final TransactionTemplate tx;
  private final ToolEvidenceService tools;

  public DiagnosisService(
      IncidentRepository incidents,
      KnowledgeRepository knowledge,
      DiagnosisModelGateway gateway,
      ObjectMapper mapper,
      PlatformTransactionManager manager,
      ToolEvidenceService tools,
      DiagnosisRepository repository) {
    this.incidents = incidents;
    this.knowledge = knowledge;
    this.gateway = gateway;
    this.mapper = mapper;
    this.tx = new TransactionTemplate(manager);
    this.tools = tools;
    this.repository = repository;
  }

  public Snapshot preview(String id, Authentication auth) {
    return tx.execute(
        t -> {
          incidents.get(id, auth);
          repository.lockIncident(id);
          return snapshot(incidents.get(id, auth));
        });
  }

  private Snapshot snapshot(IncidentView incident) {
    var alerts = repository.incidentAlerts(incident.incidentId());
    int total = repository.totalIncidentAlerts(incident.incidentId());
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
                          incidentId
                              + "\n"
                              + request.expectedVersion()
                              + "\n"
                              + request.retryOf()
                              + (request.approvalAssigneeId() == null
                                  ? ""
                                  : "\n" + request.approvalAssigneeId()));
              var prior = repository.findRequest(requestKey);
              if (prior != null) {
                if (!hash.equals(prior.payloadHash()))
                  throw error(409, "DIAGNOSIS_IDEMPOTENCY_CONFLICT");
                return prior.sessionId();
              }
              repository.lockIncident(incidentId);
              incident = incidents.get(incidentId, auth);
              if (request.expectedVersion() == null
                  || request.expectedVersion() != incident.version())
                throw error(409, "INCIDENT_VERSION_CONFLICT");
              if (Set.of(IncidentStatus.RESOLVED.name(), IncidentStatus.CLOSED.name())
                  .contains(incident.status())) throw error(409, "INCIDENT_DIAGNOSIS_NOT_ALLOWED");
              int attempt = 1;
              if (request.retryOf() != null) {
                var parent = row(request.retryOf());
                if (!incidentId.equals(parent.incidentId()))
                  throw error(409, "DIAGNOSIS_RETRY_INCIDENT_MISMATCH");
                authorizeMutation(parent, auth);
                if (!parent.status().isTerminal()) throw error(409, "DIAGNOSIS_RETRY_NOT_TERMINAL");
                attempt = parent.attempt() + 1;
                if (attempt > 3) throw error(429, "DIAGNOSIS_RETRY_LIMIT");
              }
              var active = repository.activeSessionIds(incidentId);
              String sessionId;
              if (!active.isEmpty()) {
                sessionId = active.getFirst();
                var existing = row(sessionId);
                if (request.approvalAssigneeId() != null
                    && (!auth.getName().equals(existing.requestedBy())
                        || !request.approvalAssigneeId().equals(existing.approvalAssigneeId())))
                  throw error(409, "DIAGNOSIS_APPROVAL_SESSION_CONFLICT");
              } else {
                int queued = repository.activeSessionCount();
                if (queued >= 20) throw error(429, "DIAGNOSIS_QUEUE_FULL");
                int recent =
                    repository.recentSessionCount(incidentId, Instant.now().minusSeconds(3600));
                if (recent >= 10) throw error(429, "DIAGNOSIS_INCIDENT_RATE_LIMIT");
                sessionId = UUID.randomUUID().toString();
                var snapshot = snapshot(incident);
                repository.insertSession(
                    sessionId,
                    incidentId,
                    auth.getName(),
                    json(snapshot),
                    gateway.model(),
                    gateway.provider(),
                    gateway.promptVersion(),
                    request.retryOf(),
                    request.approvalAssigneeId(),
                    attempt,
                    Instant.now());
                event(sessionId, DiagnosisStatus.QUEUED.name(), DiagnosisStatus.QUEUED.name());
              }
              repository.recordRequest(requestKey, hash, sessionId);
              return sessionId;
            });
    return get(id, auth);
  }

  public List<Session> list(String id, Authentication auth) {
    incidents.get(id, auth);
    return repository.incidentSessionIds(id).stream().map(s -> get(s, auth)).toList();
  }

  public Session get(String id, Authentication auth) {
    var row = row(id);
    incidents.get(row.incidentId(), auth);
    var evidence = evidence(row);
    boolean current = evidence.stream().allMatch(e -> current(e, auth));
    DiagnosisStatus status = row.status();
    String errorCode = row.errorCode();
    JsonNode report = parse(row.reportJson());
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
      if (status == DiagnosisStatus.COMPLETED) status = DiagnosisStatus.PARTIAL;
      errorCode = "DIAGNOSIS_EVIDENCE_REVOKED";
    }
    var feedback = repository.feedbackValues(id, auth.getName());
    return new Session(
        id,
        row.incidentId(),
        status.name(),
        row.stage(),
        row.requestedBy(),
        row.createdAt(),
        row.completedAt(),
        errorCode,
        row.retryOf(),
        row.attempt(),
        row.model(),
        row.provider(),
        row.promptVersion(),
        parse(row.snapshotJson()),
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
          if (row.status().canTransitionTo(DiagnosisStatus.CANCELLED)) {
            repository.cancelSession(id, Instant.now());
            tools.finishRunning(id, "CANCELLED", "TOOL_CANCELLED");
            repository.cancelRunningSteps(id, Instant.now());
            repository.cancelCheckpoint(id, Instant.now());
            event(id, DiagnosisStatus.CANCELLED.name(), DiagnosisStatus.CANCELLED.name());
          }
        });
    return get(id, auth);
  }

  public Session feedback(String id, Feedback request, Authentication auth) {
    var view = get(id, auth);
    if (!Set.of(DiagnosisStatus.COMPLETED.name(), DiagnosisStatus.PARTIAL.name())
        .contains(view.status())) throw error(409, "DIAGNOSIS_FEEDBACK_NOT_READY");
    tx.executeWithoutResult(
        t -> {
          lock();
          repository.deleteFeedback(id, auth.getName());
          repository.insertFeedback(id, auth.getName(), request.value(), Instant.now());
        });
    return get(id, auth);
  }

  String eventStatus(String id, Authentication auth) {
    var row = row(id);
    incidents.get(row.incidentId(), auth);
    return row.status().name();
  }

  Instant activeCreatedAt(String id, Authentication auth) {
    var row = row(id);
    incidents.get(row.incidentId(), auth);
    return row.status().isTerminal() ? null : row.createdAt();
  }

  Event visibleEvent(String id, Event event, Authentication auth) {
    if (!DiagnosisStatus.COMPLETED.name().equals(event.status())) return event;
    String status = get(id, auth).status();
    return event.status().equals(status)
        ? event
        : new Event(event.sequence(), status, status, event.occurredAt());
  }

  List<Event> eventPage(String id, long after) {
    return repository.page(id, after, DiagnosisEventStream.BATCH_SIZE);
  }

  @Transactional
  void expireReplayBefore(Instant cutoff) {
    repository.expireBefore(cutoff);
  }

  void lock() {
    repository.lockDispatch();
  }

  DiagnosisRepository.SessionRow row(String id) {
    return repository.session(id);
  }

  void event(String id, String status, String stage) {
    repository.append(id, status, stage);
  }

  boolean current(KnowledgeSearch.Hit e, Authentication auth) {
    try {
      var doc = knowledge.getAuthorized(e.docId(), auth);
      Instant now = Instant.now(), from = doc.effectiveFrom(), to = doc.effectiveTo();
      if (!knowledge.isRetrievable(doc)
          || !e.versionId().equals(doc.activeVersionId())
          || doc.deprecated()
          || (from != null && from.isAfter(now))
          || (to != null && !to.isAfter(now))) return false;
      return repository.matchingCurrentChunkCount(e.chunkId(), e.versionId(), e.docId()) == 1;
    } catch (BusinessException ex) {
      if (ex.status() == 403 || ex.status() == 404) return false;
      throw ex;
    }
  }

  List<KnowledgeSearch.Hit> evidence(DiagnosisRepository.SessionRow row) {
    try {
      return mapper.readValue(
          row.evidenceJson(), new TypeReference<List<KnowledgeSearch.Hit>>() {});
    } catch (Exception e) {
      throw new IllegalStateException("诊断证据数据格式不合法");
    }
  }

  private void authorizeMutation(DiagnosisRepository.SessionRow row, Authentication auth) {
    incidents.get(row.incidentId(), auth);
    if (!auth.getName().equals(row.requestedBy())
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

  static BusinessException error(int status, String code) {
    return new BusinessException(status, code, "诊断请求未完成，请检查当前权限、任务状态或稍后重试");
  }
}
