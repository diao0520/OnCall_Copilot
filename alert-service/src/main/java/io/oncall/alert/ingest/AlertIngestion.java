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
package io.oncall.alert.ingest;

import io.oncall.alert.policy.AlertRules;
import io.oncall.alert.platform.Digests;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.oncall.alert.ingest.AlertSourceWrites;
import io.oncall.alert.messaging.AlertOutbox;
import io.oncall.alert.platform.WebhookCapacityProbe;
import io.oncall.common.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AlertIngestion {
  private final AlertSourceWrites records;
  private final ObjectMapper mapper;
  private final AlertOutbox outbox;
  private final io.oncall.alert.policy.AlertRules rules;

  public AlertIngestion(
      AlertSourceWrites records,
      ObjectMapper mapper,
      io.oncall.alert.policy.AlertRules rules,
      AlertOutbox outbox) {
    this.records = records;
    this.mapper = mapper;
    this.outbox = outbox;
    this.rules = rules;
  }

  record WebhookSource(String type, String environment, String cluster, String namespace) {}

  WebhookCapacityProbe observeWebhookTransaction(HttpServletRequest request) {
    return WebhookCapacityProbe.enterTransaction(request, records::mysqlConnectionId);
  }

  WebhookSource lockWebhookSource(String sourceCode) {
    var source = records.lockSource(sourceCode);
    if (source == null || !source.enabled()) return null;
    return new WebhookSource(
        source.sourceType(), source.environment(), source.cluster(), source.namespace());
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
    if (!records.lockEnabled(source))
      throw new BusinessException(403, "SOURCE_DISABLED", "来源不存在或未启用");
    Instant now = Instant.now();
    records.deleteExpiredNonces(source, now);
    if (records.nonceExists(source, nonce))
      throw new BusinessException(409, "NONCE_REPLAY", "该投递已使用相同nonce");
    records.insertNonce(source, nonce, now.plusSeconds(600));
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
    var priorGroups = records.priorGroups(alert.signalKey(source));
    if (priorGroups.stream().anyMatch(group -> !group.equals(alert.groupKey())))
      throw new BusinessException(409, "EVENT_SCOPE_CONFLICT", "同一告警周期不允许跨服务、环境或集群更新");
    String hash = payloadHash(alert);
    var existing = records.existingEvent(source, alert.dedupeKey(source));
    boolean duplicate = existing != null;
    if (duplicate && !hash.equals(existing.payloadHash()))
      throw new BusinessException(409, "EVENT_PAYLOAD_CONFLICT", "同一业务事件内容发生变化，请提供新的事件标识或周期");
    String eventId = duplicate ? existing.id() : UUID.randomUUID().toString();
    if (!duplicate) insertEvent(eventId, source, alert, hash, now, requestId);
    records.insertDelivery(ingestId, source, eventId, requestId, duplicate, now);
    return duplicate;
  }

  private String payloadHash(GenericAlert alert) {
    try {
      return Digests.sha256(mapper.writeValueAsString(alert));
    } catch (JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }

  public io.oncall.alert.policy.AlertRules.Result evaluateRules(
      String source, GenericAlert alert) {
    Map<String, String> fields = new HashMap<>();
    fields.put("source", source);
    fields.put("service", alert.service().toLowerCase(Locale.ROOT));
    fields.put("environment", alert.environment());
    fields.put("cluster", alert.cluster());
    fields.put("namespace", alert.namespace());
    fields.put("instance", alert.instance());
    fields.put("status", alert.status());
    fields.put("severity", alert.mappedSeverity());
    fields.put("alertName", alert.alertName());
    if (alert.value() != null && Double.isFinite(alert.value()))
      fields.put("value", alert.value().toString());
    if (alert.labels() != null)
      alert.labels().forEach((key, value) -> fields.put("labels." + key, value));
    return rules.apply(fields, alert.mappedSeverity());
  }

  private void insertEvent(
      String id, String source, GenericAlert a, String hash, Instant now, String requestId) {
    var result = evaluateRules(source, a);
    records.insertEvent(id, source, a, hash, now, result.severity(), result.snapshotJson());
    outbox.enqueue(id, now, requestId);
  }
}
