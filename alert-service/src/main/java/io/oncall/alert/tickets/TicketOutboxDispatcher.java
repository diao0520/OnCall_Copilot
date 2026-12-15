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
