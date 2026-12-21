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
package io.oncall.alert.tickets;

import io.oncall.alert.platform.OnCallProperties;
import io.oncall.alert.messaging.MessagingProperties;
import io.oncall.alert.messaging.OutboxMetrics;
import io.oncall.alert.messaging.TicketEventPublisher;
import io.oncall.alert.platform.WorkerSchedulers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "oncall.messaging.mode", havingValue = "rocketmq")
public class TicketOutboxDispatcher {
  private static final Logger LOG = LoggerFactory.getLogger(TicketOutboxDispatcher.class);
  private final TicketOutbox outbox;
  private final TicketEventPublisher publisher;
  private final MessagingProperties messaging;
  private final OnCallProperties properties;
  private final OutboxMetrics metrics;

  public TicketOutboxDispatcher(
      TicketOutbox outbox,
      TicketEventPublisher publisher,
      MessagingProperties messaging,
      OnCallProperties properties,
      OutboxMetrics metrics) {
    this.outbox = outbox;
    this.publisher = publisher;
    this.messaging = messaging;
    this.properties = properties;
    this.metrics = metrics;
  }

  @Scheduled(
      scheduler = WorkerSchedulers.DELIVERY,
      fixedDelayString = "${oncall.ticket-outbox.delay-ms:1000}")
  public void scheduled() {
    if (properties.workerEnabled()) dispatch();
  }

  void dispatch() {
    for (String id : outbox.candidates()) {
      var claim = outbox.claim(id, messaging.leaseSeconds());
      if (claim == null) continue;
      try {
        metrics.publish(OutboxMetrics.Queue.TICKET, () -> publisher.publishTicket(claim.event()));
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        return;
      } catch (Exception failure) {
        LOG.warn("工单事件投递失败 eventId={} type={}", id, failure.getClass().getSimpleName());
        outbox.failed(claim, failure, messaging.maxAttempts());
        continue;
      }
      // If this write fails, the lease allows replay with the same event ID after an ambiguous ACK.
      outbox.published(claim);
    }
  }
}
