package io.oncall.alert.diagnosis;

import static io.oncall.alert.diagnosis.DiagnosisModels.*;

import com.fasterxml.jackson.databind.*;
import io.oncall.alert.*;
import io.oncall.alert.diagnosis.model.DiagnosisModelGateway;
import io.oncall.alert.diagnosis.model.DiagnosisReportParser;
import io.oncall.alert.knowledge.*;
import io.oncall.alert.tools.ToolEvidenceService;
import io.oncall.alert.tools.ToolModels.Evidence;
import io.oncall.common.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import java.lang.reflect.Proxy;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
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
  private static final int LEASE_SECONDS = 180;
  private final JdbcTemplate jdbc;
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

  private record Claim(
      String id, String token, String user, String incidentId, JsonNode snapshot) {}

  public DiagnosisWorker(
      JdbcTemplate jdbc,
      DiagnosisService service,
      IncidentRepository incidents,
      KnowledgeSearch search,
      DiagnosisModelGateway gateway,
      ObjectMapper mapper,
      UserDetailsService users,
      ToolEvidenceService tools,
      DiagnosisReportParser reportParser,
      PlatformTransactionManager manager,
      @Value("${oncall.diagnosis.worker-enabled:true}") boolean enabled) {
    this.jdbc = jdbc;
    this.service = service;
    this.incidents = incidents;
    this.search = search;
    this.gateway = gateway;
    this.mapper = mapper;
    this.users = users;
    this.tools = tools;
    this.reportParser = reportParser;
    this.tx = new TransactionTemplate(manager);
    this.enabled = enabled;
  }

  @Scheduled(fixedDelayString = "${oncall.diagnosis.worker-delay-ms:1000}")
  public void scheduled() {
    if (enabled)
      try {
        dispatch();
      } catch (Exception ex) {
        LOG.warn("诊断队列调度失败 type={}", ex.getClass().getSimpleName());
      }
  }

  public void dispatch() {
    Claim claim = tx.execute(t -> claim());
    if (claim == null) return;
    try {
      run(claim);
    } catch (Exception ex) {
      fail(claim, safeCode(ex));
    } finally {
      tx.executeWithoutResult(
          t -> {
            service.lock();
            jdbc.update(
                "UPDATE diagnosis_dispatch_lock SET running_session_id=NULL,lease_until=NULL WHERE id=1 AND running_session_id=?",
                claim.id());
          });
    }
  }

  private Claim claim() {
    service.lock();
    Instant now = Instant.now();
    var expired =
        jdbc.queryForList(
            "SELECT id FROM diagnosis_session WHERE status IN ('RETRIEVING','GENERATING') AND lease_until<?",
            String.class,
            Timestamp.from(now));
    for (String id : expired) {
      jdbc.update(
          "UPDATE diagnosis_session SET status='FAILED',stage='FAILED',error_code='DIAGNOSIS_LEASE_EXPIRED',completed_at=?,claim_token=NULL WHERE id=?",
          Timestamp.from(now),
          id);
      tools.finishRunning(id, "FAILED", "TOOL_LEASE_EXPIRED");
      service.event(id, "FAILED", "FAILED");
    }
    var running =
        jdbc.queryForList(
            "SELECT running_session_id FROM diagnosis_dispatch_lock WHERE id=1 AND running_session_id IS NOT NULL AND lease_until>?",
            Timestamp.from(now));
    if (!running.isEmpty()) return null;
    var queued =
        jdbc.queryForList(
            "SELECT id FROM diagnosis_session WHERE status='QUEUED' ORDER BY created_at,id LIMIT 1",
            String.class);
    if (queued.isEmpty()) return null;
    String id = queued.getFirst(), token = UUID.randomUUID().toString();
    var row = service.row(id);
    Timestamp lease = Timestamp.from(now.plusSeconds(LEASE_SECONDS));
    jdbc.update(
        "UPDATE diagnosis_session SET status='RETRIEVING',stage='RETRIEVING',claim_token=?,lease_until=? WHERE id=? AND status='QUEUED'",
        token,
        lease,
        id);
    jdbc.update(
        "UPDATE diagnosis_dispatch_lock SET running_session_id=?,lease_until=? WHERE id=1",
        id,
        lease);
    service.event(id, "RETRIEVING", "RETRIEVING");
    return new Claim(
        id,
        token,
        (String) row.get("requested_by"),
        (String) row.get("incident_id"),
        service.parse((String) row.get("snapshot_json")));
  }

  private Authentication authenticate(String username) {
    var user = users.loadUserByUsername(username);
    if (!user.isEnabled()
        || !user.isAccountNonExpired()
        || !user.isAccountNonLocked()
        || !user.isCredentialsNonExpired())
      throw DiagnosisService.error(403, "DIAGNOSIS_PERMISSION_REVOKED");
    return UsernamePasswordAuthenticationToken.authenticated(
        user.getUsername(), null, user.getAuthorities());
  }

  private void run(Claim claim) {
    Authentication auth = authenticate(claim.user());
    incidents.get(claim.incidentId(), auth);
    var row = service.row(claim.id());
    if (!gateway.model().equals(row.get("model"))
        || !gateway.provider().equals(row.get("provider"))
        || !gateway.promptVersion().equals(row.get("prompt_version")))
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
    var evidence = result.items().stream().filter(e -> service.current(e, retrievalAuth)).toList();
    if (!updateEvidence(claim, evidence)) return;
    List<Evidence> live = List.of();
    if (tools.isEnabled()) {
      if (!active(claim)) return;
      tools.recordKnowledge(claim.id(), claim.incidentId(), auth, evidence, retrievalStartedAt);
      live =
          tools.collect(claim.id(), claim.incidentId(), auth, () -> active(claim)).stream()
              .filter(item -> !"KB_REFERENCE".equals(item.sourceType()))
              .toList();
      if (!active(claim)) return;
    }
    if (evidence.isEmpty()) {
      JsonNode manual = manualReport();
      if (tools.isEnabled())
        ((com.fasterxml.jackson.databind.node.ObjectNode) manual)
            .set(
                "toolInputEvidenceIds",
                mapper.valueToTree(live.stream().map(Evidence::evidenceId).toList()));
      if (!live.isEmpty())
        if (tools.isEnabled())
          ((com.fasterxml.jackson.databind.node.ObjectNode) manual)
              .set("toolSources", reportParser.toolSources(live));
      complete(claim, "PARTIAL", manual, "DIAGNOSIS_KNOWLEDGE_INSUFFICIENT");
      return;
    }
    if (!stage(claim, "GENERATING")) return;
    auth = authenticate(claim.user());
    incidents.get(claim.incidentId(), auth);
    for (var item : evidence)
      if (!service.current(item, auth))
        throw DiagnosisService.error(409, "DIAGNOSIS_EVIDENCE_REVOKED");
    for (var item : live)
      if (!tools.current(item, auth))
        throw DiagnosisService.error(409, "DIAGNOSIS_EVIDENCE_REVOKED");
    JsonNode report =
        live.isEmpty()
            ? gateway.generate(claim.snapshot(), evidence)
            : gateway.generate(claim.snapshot(), evidence, live);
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
    boolean partial =
        tools.isEnabled()
            && tools.calls(claim.id(), auth).stream()
                .anyMatch(call -> !"SUCCESS".equals(call.status()));
    if (partial)
      ((com.fasterxml.jackson.databind.node.ArrayNode) report.path("limitations"))
          .add("部分工具未配置、失败或仅提供当前快照，查询范围与缺失项见工具记录；不能视为已完成全部实时验证。");
    complete(
        claim,
        partial ? "PARTIAL" : "COMPLETED",
        report,
        partial ? "DIAGNOSIS_TOOLS_PARTIAL" : null);
  }

  private boolean active(Claim claim) {
    return jdbc.queryForObject(
            "SELECT COUNT(*) FROM diagnosis_session WHERE id=? AND claim_token=? AND status IN ('RETRIEVING','GENERATING')",
            Integer.class,
            claim.id(),
            claim.token())
        == 1;
  }

  private boolean updateEvidence(Claim claim, List<KnowledgeSearch.Hit> hits) {
    return Boolean.TRUE.equals(
        tx.execute(
            t -> {
              service.lock();
              return jdbc.update(
                      "UPDATE diagnosis_session SET evidence_json=? WHERE id=? AND claim_token=? AND status='RETRIEVING'",
                      service.json(hits),
                      claim.id(),
                      claim.token())
                  == 1;
            }));
  }

  private boolean stage(Claim claim, String stage) {
    return Boolean.TRUE.equals(
        tx.execute(
            t -> {
              service.lock();
              int changed =
                  jdbc.update(
                      "UPDATE diagnosis_session SET status=?,stage=? WHERE id=? AND claim_token=? AND status='RETRIEVING'",
                      stage,
                      stage,
                      claim.id(),
                      claim.token());
              if (changed == 1) service.event(claim.id(), stage, stage);
              return changed == 1;
            }));
  }

  private void complete(Claim claim, String status, JsonNode report, String code) {
    tx.executeWithoutResult(
        t -> {
          service.lock();
          int changed =
              jdbc.update(
                  "UPDATE diagnosis_session SET status=?,stage=?,report_json=?,error_code=?,completed_at=?,claim_token=NULL,lease_until=NULL WHERE id=? AND claim_token=? AND status IN ('RETRIEVING','GENERATING')",
                  status,
                  status,
                  service.json(report),
                  code,
                  Timestamp.from(Instant.now()),
                  claim.id(),
                  claim.token());
          if (changed == 1) service.event(claim.id(), status, status);
        });
  }

  private void fail(Claim claim, String code) {
    tx.executeWithoutResult(
        t -> {
          service.lock();
          int changed =
              jdbc.update(
                  "UPDATE diagnosis_session SET status='FAILED',stage='FAILED',error_code=?,completed_at=?,claim_token=NULL,lease_until=NULL WHERE id=? AND claim_token=? AND status IN ('RETRIEVING','GENERATING')",
                  code,
                  Timestamp.from(Instant.now()),
                  claim.id(),
                  claim.token());
          if (changed == 1) {
            tools.finishRunning(claim.id(), "FAILED", "TOOL_SESSION_FAILED");
            service.event(claim.id(), "FAILED", "FAILED");
          }
        });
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
              "DIAGNOSIS_PERMISSION_REVOKED")
          .contains(code)) return code;
      if (business.status() == 403 || business.status() == 404)
        return "DIAGNOSIS_PERMISSION_REVOKED";
    }
    return "DIAGNOSIS_GENERATION_FAILED";
  }

  private JsonNode manualReport() {
    return mapper.valueToTree(
        Map.of(
            "summary",
            "缺少已发布且授权的知识证据，暂不推断故障原因。",
            "possibleCauses",
            List.of(),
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
