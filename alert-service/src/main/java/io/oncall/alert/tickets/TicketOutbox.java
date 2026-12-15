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
package io.oncall.alert.tickets;

import io.oncall.alert.messaging.OutboxStatus;
import io.oncall.alert.messaging.TicketEvent;
import io.oncall.common.BusinessException;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Repository
public class TicketOutbox {
  private final TicketPersistence persistence;
  private final TransactionTemplate claims;

  TicketOutbox(TicketPersistence persistence, PlatformTransactionManager manager) {
    this.persistence = persistence;
    claims = new TransactionTemplate(manager);
    claims.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  @Transactional(propagation = Propagation.MANDATORY)
  void recordCreated(String workOrderId, String incidentId) {
    append(workOrderId, incidentId, "TICKET_CREATED");
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void recordUpdated(String workOrderId, String incidentId) {
    append(workOrderId, incidentId, "TICKET_UPDATED");
  }

  private void append(String workOrderId, String incidentId, String eventType) {
    persistence.appendTicketEvent(workOrderId, incidentId, eventType);
  }

  record Claim(String token, TicketEvent event, int previousFailures) {}

  List<String> candidates() {
    return persistence.ticketCandidates();
  }

  Claim claim(String id, int leaseSeconds) {
    return claims.execute(
        status -> {
          return persistence.claimTicket(id, leaseSeconds);
        });
  }

  void published(Claim claim) {
    persistence.markTicketPublished(claim);
  }

  void failed(Claim claim, Exception failure, int maxAttempts) {
    persistence.recordTicketPublishFailure(claim, failure, maxAttempts);
  }

  public record Entry(
      String eventId,
      String eventType,
      String incidentId,
      String workOrderId,
      String status,
      int attempts,
      int sendAttempts,
      Instant nextAttemptAt,
      Instant createdAt,
      Instant publishedAt,
      String lastError) {}

  public List<Entry> recent() {
    return persistence.recentTicketEvents();
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void requeue(String id) {
    var rows = persistence.lockTicketEventStatus(id);
    if (rows.isEmpty()) throw new BusinessException(404, "OUTBOX_NOT_FOUND", "工单投递记录不存在");
    if (!OutboxStatus.DLQ.matches(rows.getFirst()))
      throw new BusinessException(409, "REPLAY_NOT_ALLOWED", "仅死信工单事件可重放");
    persistence.replayTicketEvent(id);
  }
}
