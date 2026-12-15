/*
 * Copyright 2026 mumu
 *
 * Licen

sed under the Apache License, Version 2.0 (the "License");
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
package io.oncall.alert.postmortem;

import io.oncall.alert.incident.IncidentRepository;
import io.oncall.alert.incident.IncidentView;
import io.oncall.alert.platform.Digests;
import static io.oncall.alert.postmortem.PostmortemModels.*;

import com.fasterxml.jackson.databind.*;
import io.oncall.alert.*;
import io.oncall.alert.knowledge.ManagedPostmortemKnowledge;
import io.oncall.alert.postmortem.PostmortemRepository.RevisionRow;
import io.oncall.alert.postmortem.PostmortemRepository.RootRow;
import io.oncall.alert.tickets.TicketAccess;
import io.oncall.common.BusinessException;
import java.util.*;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PostmortemService {
  final PostmortemRepository repository;
  final ObjectMapper mapper;
  final TicketAccess access;
  final IncidentRepository incidents;
  private final ManagedPostmortemKnowledge knowledge;
  final TransactionTemplate tx;

  public PostmortemService(
      PostmortemRepository repository,
      ObjectMapper mapper,
      TicketAccess access,
      IncidentRepository incidents,
      ManagedPostmortemKnowledge knowledge,
      PlatformTransactionManager manager) {
    this.repository = repository;
    this.mapper = mapper;
    this.access = access;
    this.incidents = incidents;
    this.knowledge = knowledge;
    this.tx = new TransactionTemplate(manager);
  }

  static BusinessException error(String code) {
    return new BusinessException(409, code, "复盘操作条件不满足，请核对权限、修订与审核状态。");
  }

  void lock() {
    repository.lockWorkflow();
    knowledge.lock();
  }

  String json(Object v) {
    try {
      return mapper.writeValueAsString(v);
    } catch (Exception e) {
      throw new IllegalStateException("复盘序列化失败");
    }
  }

  JsonNode parse(String v) {
    try {
      return mapper.readTree(v);
    } catch (Exception e) {
      throw new IllegalStateException("复盘存储格式无效");
    }
  }

  Content content(String raw) {
    try {
      return mapper.readValue(raw, Content.class);
    } catch (Exception e) {
      throw new IllegalStateException("复盘正文格式无效");
    }
  }

  IncidentView incident(String id, Authentication auth) {
    var v = incidents.get(id, auth);
    access.scope(v, auth);
    return v;
  }

  String key(String action, Authentication auth, String key) {
    if (key == null || !key.matches("[A-Za-z0-9._:-]{1,100}"))
      throw error("IDEMPOTENCY_KEY_REQUIRED");
    return Digests.key(action, auth.getName(), key);
  }

  void history(String id, int revision, String action, String actor, String reason) {
    repository.history(id, revision, action, actor, reason);
  }

  void validateVersion(RootRow p, long version) {
    if (p.version() != version) throw error("POSTMORTEM_VERSION_CONFLICT");
  }

  void author(RootRow p, Authentication auth) {
    if (!auth.getName().equals(p.authorId()))
      throw new BusinessException(403, "POSTMORTEM_AUTHOR_REQUIRED", "仅作者可编辑和提交复盘");
  }

  private void validate(Content c) {
    if (c == null) throw error("POSTMORTEM_CONTENT_INVALID");
    String[] values = {
      c.title(),
      c.summary(),
      c.rootCause(),
      c.impact(),
      c.actualActions(),
      c.recoverySummary(),
      c.limitations()
    };
    int[] limits = {300, 4000, 4000, 4000, 8000, 4000, 4000};
    for (int n = 0; n < values.length; n++)
      if (values[n] == null
          || values[n].isBlank()
          || values[n].length() > limits[n]
          || values[n].indexOf(0) >= 0) throw error("POSTMORTEM_CONTENT_INVALID");
    if (c.actionItems() != null
        && (c.actionItems().length() > 4000 || c.actionItems().indexOf(0) >= 0))
      throw error("POSTMORTEM_CONTENT_INVALID");
  }

  private List<ActionItem> prepareActionItems(
      List<ActionItem> requested, List<ActionItem> current, IncidentView incident) {
    if (requested == null) return current;
    var previous = new HashMap<String, ActionItem>();
    for (var item : current) previous.put(item.itemId(), item);
    var seen = new HashSet<String>();
    var result = new ArrayList<ActionItem>();
    for (var item : requested) {
      var prior = previous.get(item.itemId());
      if ((item.itemId() != null && (prior == null || !seen.add(item.itemId())))
          || item.title().indexOf(0) >= 0
          || item.dueDate().getYear() < 1000
          || item.dueDate().getYear() > 9999) throw error("POSTMORTEM_ACTION_ITEM_INVALID");
      if (prior == null || !prior.ownerId().equals(item.ownerId())) {
        try {
          access.scope(incident, access.current(item.ownerId()));
        } catch (BusinessException e) {
          throw error("POSTMORTEM_ACTION_OWNER_INVALID");
        }
      }
      result.add(
          new ActionItem(
              prior == null ? UUID.randomUUID().toString() : prior.itemId(),
              item.title().strip(),
              item.ownerId(),
              item.dueDate(),
              item.status()));
    }
    return List.copyOf(result);
  }

  public View create(String incidentId, Create body, String supplied, Authentication provided) {
    var auth = access.require(provided, "REQUEST");
    incident(incidentId, auth);
    String key = key("POSTMORTEM_CREATE:" + incidentId, auth, supplied),
        hash = Digests.sha256(json(body));
    String id =
        tx.execute(
            t -> {
              lock();
              access.require(auth, "REQUEST");
              repository.lockIncident(incidentId);
              var inc = incident(incidentId, auth);
              var previous = repository.prior(key, hash);
              if (previous != null) return previous;
              if (inc.version() != body.expectedIncidentVersion())
                throw error("INCIDENT_VERSION_CONFLICT");
              if (!Set.of("RESOLVED", "CLOSED").contains(inc.status()))
                throw error("POSTMORTEM_INCIDENT_NOT_READY");
              var snapshot = repository.snapshot(incidentId);
              String created = UUID.randomUUID().toString();
              Content content =
                  new Content(
                      "复盘：" + inc.title().substring(0, Math.min(297, inc.title().length())),
                      "源事件 " + incidentId + "，服务 " + inc.service() + "，状态 " + inc.status(),
                      "尚未人工确认，必须根据真实证据补充",
                      false,
                      "待人工确认客户影响与持续时间",
                      "请核对快照中的工单实际处置记录；未记录项不得猜测",
                      "请核对快照中的恢复验证与时间；缺失项标记未知",
                      "此草稿由确定性模板汇总真实记录；不代表模型诊断或已确认根因",
                      "",
                      List.of());
              repository.insertRoot(created, incidentId, auth.getName());
              insertRevision(created, 1, content, snapshot);
              history(created, 1, "CREATE", auth.getName(), "基于真实事件快照创建人工待核实草稿");
              incidents.timeline(
                  incidentId, "POSTMORTEM_CREATED", "复盘草稿 " + created, auth.getName());
              repository.remember(key, hash, created);
              return created;
            });
    return get(id, auth);
  }

  private void insertRevision(String id, int revision, Content content, JsonNode snapshot) {
    String serialized = json(content), revisionId = UUID.randomUUID().toString();
    repository.insertRevision(
        revisionId, id, revision, serialized, json(snapshot), Digests.sha256(serialized));
    repository.replaceActionItems(revisionId, content.actionRegister());
  }

  public View get(String id, Authentication provided) {
    var auth = access.require(provided, "READ");
    var p = repository.root(id);
    incident(p.incidentId(), auth);
    var r = repository.revision(p);
    var history = repository.history(id);
    return new View(
        id,
        p.incidentId(),
        p.status().name(),
        p.version(),
        p.currentRevision(),
        p.authorId(),
        r.reviewerId(),
        r.reviewReason(),
        content(r.contentJson()),
        parse(r.snapshotJson()),
        r.contentHash(),
        r.reviewedHash(),
        r.kbDocumentId(),
        r.kbVersionId(),
        r.indexId(),
        r.indexStatus().name(),
        r.errorCode(),
        p.createdAt(),
        p.updatedAt(),
        history);
  }

  public List<RevisionView> revisions(String id, Authentication auth) {
    get(id, auth);
    return repository.revisions(id).stream()
        .map(
            row ->
                new RevisionView(
                    row.revision(),
                    row.status().name(),
                    row.contentHash(),
                    row.reviewedHash(),
                    row.reviewerId(),
                    content(row.contentJson()),
                    parse(row.snapshotJson()),
                    row.kbVersionId(),
                    row.indexStatus().name()))
        .toList();
  }

  public List<View> list(String incidentId, Authentication provided) {
    var auth = access.require(provided, "READ");
    incident(incidentId, auth);
    return repository.idsForIncident(incidentId).stream().map(id -> get(id, auth)).toList();
  }

  public View edit(String id, Edit body, String supplied, Authentication provided) {
    var auth = access.require(provided, "REQUEST");
    var before = repository.root(id);
    incident(before.incidentId(), auth);
    String key = key("POSTMORTEM_EDIT:" + id, auth, supplied), hash = Digests.sha256(json(body));
    tx.executeWithoutResult(
        t -> {
          lock();
          access.require(auth, "REQUEST");
          var p = repository.root(id);
          var inc = incident(p.incidentId(), auth);
          author(p, auth);
          if (repository.prior(key, hash) != null) return;
          validateVersion(p, body.expectedVersion());
          if (!p.status().editable()) throw error("POSTMORTEM_EDIT_NOT_ALLOWED");
          var row = repository.revision(p);
          var previous = content(row.contentJson());
          var actions = prepareActionItems(body.actionRegister(), previous.actionRegister(), inc);
          var updated = body.content(previous, actions);
          validate(updated);
          String raw = json(updated);
          repository.edit(id, p.currentRevision(), raw, Digests.sha256(raw));
          repository.replaceActionItems(row.id(), actions);
          repository.bump(id, p.status());
          history(id, p.currentRevision(), "EDIT", auth.getName(), "更新人工修订正文并使旧审核失效");
          repository.remember(key, hash, id);
        });
    return get(id, auth);
  }

  public View act(String id, Action body, String supplied, Authentication provided) {
    var action = PostmortemStatus.Action.parse(body.action());
    boolean elevated = action != null && action.elevated;
    var auth = access.require(provided, elevated ? "APPROVE" : "REQUEST");
    var before = repository.root(id);
    incident(before.incidentId(), auth);
    String key = key("POSTMORTEM_ACTION:" + id, auth, supplied), hash = Digests.sha256(json(body));
    tx.executeWithoutResult(
        t -> {
          lock();
          access.require(auth, elevated ? "APPROVE" : "REQUEST");
          var p = repository.root(id);
          incident(p.incidentId(), auth);
          if (repository.prior(key, hash) != null) return;
          validateVersion(p, body.expectedVersion());
          var r = repository.revision(p);
          PostmortemStatus status = p.status();
          int rev = p.currentRevision();
          if (body.reason() == null || body.reason().isBlank() || body.reason().length() > 1500)
            throw error("POSTMORTEM_REASON_REQUIRED");
          if (action == null) throw error("POSTMORTEM_TRANSITION_NOT_ALLOWED");
          PostmortemStatus next = action.next(status);
          if (action.requiresResolvedIncident
              && !Set.of("RESOLVED", "CLOSED").contains(incident(p.incidentId(), auth).status()))
            throw error("POSTMORTEM_INCIDENT_NOT_READY");
          switch (action) {
            case SUBMIT -> {
              author(p, auth);
              if (next == null) throw error("POSTMORTEM_TRANSITION_NOT_ALLOWED");
              validate(content(r.contentJson()));
            }
            case APPROVE, REJECT -> {
              if (auth.getName().equals(p.authorId()))
                throw new BusinessException(
                    403, "POSTMORTEM_SELF_REVIEW_FORBIDDEN", "作者不能审核自己提交的修订");
              if (next == null) throw error("POSTMORTEM_TRANSITION_NOT_ALLOWED");
              access.require(access.current(p.authorId()), "REQUEST");
              repository.review(
                  r.id(),
                  auth.getName(),
                  body.reason(),
                  action == PostmortemStatus.Action.APPROVE ? r.contentHash() : null);
            }
            case PUBLISH -> {
              if (next == null || !Objects.equals(r.contentHash(), r.reviewedHash()))
                throw error("POSTMORTEM_REVIEW_REQUIRED");
              participants(p, r);
              publish(p, r, auth);
            }
            case WITHDRAW -> {
              if (next == null) throw error("POSTMORTEM_TRANSITION_NOT_ALLOWED");
              repository.withdraw(id);
              knowledge.withdraw(id);
            }
            case REVISE -> {
              author(p, auth);
              if (next == null) throw error("POSTMORTEM_TRANSITION_NOT_ALLOWED");
              insertRevision(id, rev + 1, content(r.contentJson()), parse(r.snapshotJson()));
              repository.advanceRevision(id);
            }
            case RETRY_INDEX -> {
              if (next == null || !r.indexStatus().retryable())
                throw error("POSTMORTEM_INDEX_RETRY_REJECTED");
              participants(p, r);
              knowledge.retryChunking(r.kbDocumentId(), r.kbVersionId());
              repository.retryIndex(r.id());
            }
          }
          if (action != PostmortemStatus.Action.REVISE
              && action != PostmortemStatus.Action.WITHDRAW)
            repository.setReviewStatus(r.id(), next);
          repository.bump(id, next);
          history(id, rev, action.name(), auth.getName(), body.reason());
          incidents.timeline(
              p.incidentId(),
              "POSTMORTEM_" + action,
              "复盘 " + id + " 修订 " + rev + "：" + body.reason(),
              auth.getName());
          repository.remember(key, hash, id);
        });
    return get(id, auth);
  }

  void participants(RootRow p, RevisionRow r) {
    access.require(access.current(p.authorId()), "REQUEST");
    access.require(access.current(r.reviewerId()), "APPROVE");
    if (Objects.equals(p.authorId(), r.reviewerId())
        || !Objects.equals(r.contentHash(), r.reviewedHash()))
      throw error("POSTMORTEM_REVIEW_REQUIRED");
  }

  private String markdown(Content c) {
    return "# "
        + c.title()
        + "\n\n## 概述\n"
        + c.summary()
        + "\n\n## 根因（"
        + (c.rootCauseConfirmed() ? "人工已确认" : "尚未确认")
        + "）\n"
        + c.rootCause()
        + "\n\n## 影响\n"
        + c.impact()
        + "\n\n## 实际处置\n"
        + c.actualActions()
        + "\n\n## 恢复验证\n"
        + c.recoverySummary()
        + "\n\n## 限制\n"
        + c.limitations()
        + "\n\n## 行动项\n"
        + Objects.toString(c.actionItems(), "")
        + actionMarkdown(c.actionRegister());
  }

  private String actionMarkdown(List<ActionItem> items) {
    var out = new StringBuilder();
    for (var item : items)
      out.append("\n\n- ")
          .append(item.title().replace('\n', ' ').replace('\r', ' '))
          .append("（负责人 ")
          .append(item.ownerId())
          .append("，截止 ")
          .append(item.dueDate())
          .append("，状态 ")
          .append(item.status())
          .append("）");
    return out.toString();
  }

  private String sourceMarkdown(RootRow p, RevisionRow r) {
    StringBuilder out =
        new StringBuilder("\n\n## 真实来源\nIncident: ")
            .append(p.incidentId())
            .append("\nPostmortem: ")
            .append(p.id())
            .append(" / revision ")
            .append(r.revision())
            .append("\n\n## 原始事件时间线\n");
    var events = parse(r.snapshotJson()).path("timeline");
    int count = 0;
    for (var item : events) {
      if (count++ >= 100) {
        out.append("其余事件请查看源Incident审计记录。\n");
        break;
      }
      String summary = item.path("summary").asText();
      out.append("- ")
          .append(item.path("occurred_at").asText())
          .append(" ")
          .append(item.path("event_type").asText())
          .append("：")
          .append(summary.substring(0, Math.min(300, summary.length())))
          .append("\n");
    }
    if (count == 0) out.append("暂无时间线记录，不能推测缺失时间。\n");
    return out.toString();
  }

  private void publish(RootRow p, RevisionRow r, Authentication auth) {
    var inc = incident(p.incidentId(), auth);
    var content = content(r.contentJson());
    var staged =
        knowledge.stageRevision(
            p.id(),
            r.revision(),
            content.title(),
            inc.service(),
            inc.environment(),
            p.authorId(),
            markdown(content) + sourceMarkdown(p, r));
    repository.attachKnowledge(r.id(), staged.documentId(), staged.versionId());
  }
}
