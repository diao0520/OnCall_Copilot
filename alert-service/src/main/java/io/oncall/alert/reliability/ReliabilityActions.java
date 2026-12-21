/*
 * Copyright 2026 mumu
 *
 * Licensed under the MIT + NO CLAUDE License (MITNC-1.0).
 * SPDX-License-Identifier: LicenseRef-MITNC-1.0
 *
 * You may obtain a copy of the License at
 *
 *     https://github.com/the-shop/mitnc/blob/main/LICENSE
 *
 * Section 2 (NO CLAUDE EXCLUSION AND RESERVATION OF RIGHTS) applies:
 * no license, permission, or right of any kind is granted to any Excluded Party.
 */
package io.oncall.alert.reliability;

import io.oncall.alert.messaging.AlertOutbox;
import io.oncall.alert.notification.NotificationTasks;
import io.oncall.alert.tickets.TicketOutbox;
import java.sql.Timestamp;
import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReliabilityActions {
  private final ReliabilityAudit audit;
  private final NotificationTasks notifications;
  private final TicketOutbox ticketOutbox;
  private final AlertOutbox alertOutbox;

  public ReliabilityActions(
      ReliabilityAudit audit,
      NotificationTasks notifications,
      TicketOutbox ticketOutbox,
      AlertOutbox alertOutbox) {
    this.audit = audit;
    this.notifications = notifications;
    this.ticketOutbox = ticketOutbox;
    this.alertOutbox = alertOutbox;
  }

  @Transactional
  public void replayOutbox(String id, String actor, String reason) {
    alertOutbox.requeue(id);
    audit(actor, "OUTBOX_REPLAY", id, reason);
  }

  @Transactional
  public void replayTicketOutbox(String id, String actor, String reason) {
    ticketOutbox.requeue(id);
    audit(actor, "TICKET_OUTBOX_REPLAY", id, reason);
  }

  @Transactional
  public void retryNotification(String id, String actor, String reason) {
    notifications.retry(id);
    audit(actor, "NOTIFICATION_RETRY", id, reason);
  }

  private void audit(String actor, String action, String id, String reason) {
    audit.record(actor, action, id, reason, Timestamp.from(Instant.now()));
  }
}
