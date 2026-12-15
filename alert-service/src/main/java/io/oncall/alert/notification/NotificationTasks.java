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
package io.oncall.alert.notification;

import io.oncall.alert.policy.NotificationPolicyTasks;
import io.oncall.alert.policy.NotificationStatus;
import io.oncall.alert.platform.TraceContext;
import io.oncall.alert.notification.internal.NoticeDeliveryRepository;
import io.oncall.common.BusinessException;
import java.time.Instant;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NotificationTasks implements NotificationPolicyTasks {
  private final NoticeDeliveryRepository notices;

  public NotificationTasks(NoticeDeliveryRepository notices) {
    this.notices = notices;
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void enqueue(String incidentId) {
    if (notices.hasCreationNotice(incidentId)) return;
    var incident = notices.incidentMessage(incidentId);
    String message =
        "[OnCall "
            + incident.severity()
            + "] "
            + incident.title()
            + "\n服务："
            + incident.service()
            + "；环境："
            + incident.environment()
            + "\n事件："
            + incidentId
            + "\n请前往事件工作台确认和排查。";
    if (incident.ownerId() != null)
      message += "\nOwner: " + incident.ownerTeam() + " / " + incident.ownerId();
    message = boundedMessage(message);
    try {
      notices.insertCreation(
          UUID.randomUUID().toString(),
          incidentId,
          message,
          Instant.now(),
          Instant.now(),
          TraceContext.currentId());
    } catch (DuplicateKeyException e) {
      /* The unique business key resolves concurrent duplicate enqueue. */
    }
  }

  private String boundedMessage(String value) {
    StringBuilder result = new StringBuilder();
    int bytes = 0;
    for (int point : value.codePoints().toArray()) {
      String text = new String(Character.toChars(point));
      int size = text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
      if (bytes + size > 1800) break;
      result.append(text);
      bytes += size;
    }
    return result.toString();
  }

  @org.springframework.transaction.annotation.Transactional(
      propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
  public void enqueueEscalation(String incidentId, long version, String message) {
    notices.insertEscalation(
        UUID.randomUUID().toString(), incidentId, "ESCALATED_" + version, message, Instant.now());
  }

  @Override
  public boolean transition(
      String id, NotificationStatus expected, NotificationStatus next, String failureReason) {
    if (!expected.permitsPolicyTransition(next)) return false;
    return notices.transition(id, expected, next, failureReason);
  }

  public record Task(
      String id,
      String incidentId,
      String kind,
      String status,
      int attempts,
      Instant nextAttemptAt,
      Instant sentAt,
      String lastError) {}

  public List<Task> queryTasks() {
    return notices.recent();
  }

  @Transactional
  public void retry(String id) {
    String status = notices.lockedStatus(id);
    if (status == null) throw new BusinessException(404, "NOTIFICATION_NOT_FOUND", "通知任务不存在");
    if (!NotificationStatus.DLQ.matches(status) || !notices.retry(id, Instant.now()))
      throw new BusinessException(409, "NOTIFICATION_RETRY_REJECTED", "仅明确失败的死信可重试；送达不确定任务需人工核对");
  }
}
