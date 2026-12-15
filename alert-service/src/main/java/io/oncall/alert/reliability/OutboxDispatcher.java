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
package io.oncall.alert.reliability;

import io.oncall.alert.platform.OnCallProperties;
import io.oncall.alert.messaging.*;
import io.oncall.alert.messaging.AlertOutbox.Claimed;
import io.oncall.alert.messaging.AlertOutbox.Wave;
import io.oncall.alert.platform.CapacityStages;
import io.oncall.alert.platform.WorkerConnectionScope;
import io.oncall.alert.platform.WorkerSchedulers;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class OutboxDispatcher {
  private static final Logger LOG = LoggerFactory.getLogger(OutboxDispatcher.class);
  private final AlertOutbox outbox;
  private final MessageTransport transport;
  private final int publishSlots;
  private final OnCallProperties properties;
  private final MessagingProperties messaging;
  private final OutboxMetrics metrics;
  private static final int BATCH_LIMIT = 100;
  private long lastScheduledEnd;

  @Autowired
  public OutboxDispatcher(
      AlertOutbox outbox,
      MessageTransport transport,
      OnCallProperties properties,
      MessagingProperties messaging,
      OutboxMetrics metrics) {
    this(
        outbox,
        transport,
        properties,
        messaging,
        metrics,
        "rocketmq".equals(messaging.mode()) ? messaging.publishSlots() : 0);
  }

  public OutboxDispatcher(
      AlertOutbox outbox,
      MessageTransport transport,
      OnCallProperties properties,
      MessagingProperties messaging,
      OutboxMetrics metrics,
      int publishSlots) {
    if (publishSlots < 0 || publishSlots > 32) throw new IllegalArgumentException("publish-slots");
    this.publishSlots = publishSlots;
    this.outbox = outbox;
    this.transport = transport;
    this.properties = properties;
    this.messaging = messaging;
    this.metrics = metrics;
  }

  @Scheduled(
      scheduler = WorkerSchedulers.DELIVERY,
      fixedDelayString = "${oncall.worker-delay-ms:500}")
  public void scheduled() {
    if (properties.workerEnabled())
      try {
        long started = System.nanoTime();
        long gap = lastScheduledEnd == 0 ? -1 : started - lastScheduledEnd;
        try {
          dispatch(
              CapacityStages.enabled() && Boolean.getBoolean("oncall.capacity.outbox-rounds"), gap);
        } finally {
          lastScheduledEnd = System.nanoTime();
        }
      } catch (Exception e) {
        LOG.error("Outbox调度失败 type={}", e.getClass().getSimpleName());
      }
  }

  public void dispatch() {
    dispatch(false, -1);
  }

  private synchronized void dispatch(boolean sample, long gap) {
    if (publishSlots > 0) {
      dispatchBatch(sample, gap);
    } else {
      dispatchSerial(sample, gap);
    }
  }

  private void dispatchSerial(boolean sample, long gap) {
    long startEpoch = sample ? System.currentTimeMillis() : 0;
    String before = sample ? outbox.backlog() : "";
    long queryStarted = System.nanoTime();
    var ids = outbox.candidates(BATCH_LIMIT);
    long queryNanos = System.nanoTime() - queryStarted;
    int claims = 0, confirmed = 0, written = 0;
    for (String id : ids) {
      long claimStarted = System.nanoTime();
      Claimed claimed = outbox.claim(id);
      if (claimed == null) continue;
      claims++;
      CapacityStages.mark(claimed.event().eventId(), "claim", System.nanoTime() - claimStarted);
      try {
        long publishStarted = System.nanoTime();
        publish(claimed);
        confirmed++;
        CapacityStages.mark(
            claimed.event().eventId(), "broker", System.nanoTime() - publishStarted);
        long writeStarted = System.nanoTime();
        written += outbox.writePublished(claimed);
        CapacityStages.mark(
            claimed.event().eventId(), "outbox_write", System.nanoTime() - writeStarted);
      } catch (Exception e) {
        outbox.failure(claimed, e);
      }
    }
    if (sample) {
      String after = outbox.backlog();
      LOG.info(
          "CAP_OUTBOX_ROUND {} {} {} {} {} {} {} {} {} {}",
          startEpoch,
          System.currentTimeMillis(),
          gap,
          queryNanos,
          ids.size(),
          claims,
          confirmed,
          written,
          before,
          after);
    }
  }

  private enum Publication {
    UNCONFIRMED,
    CONFIRMED,
    WRITTEN
  }

  private void dispatchBatch(boolean sample, long gap) {
    long startEpoch = sample ? System.currentTimeMillis() : 0;
    String before = sample ? outbox.backlog() : "";
    long selectNanos = 0;
    int claims = 0, confirmed = 0, written = 0;
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      while (claims < BATCH_LIMIT) {
        int limit = Math.min(publishSlots, BATCH_LIMIT - claims);
        long waveStarted = System.nanoTime();
        Wave wave = outbox.claimWave(limit);
        long waveEpoch = System.currentTimeMillis();
        long waveNanos = System.nanoTime() - waveStarted;
        selectNanos += wave.selectedNanos();
        if (sample)
          LOG.info(
              "CAP_OUTBOX_WAVE {} {} {} {}",
              waveEpoch,
              wave.events().size(),
              wave.selectedNanos(),
              waveNanos);
        if (wave.events().isEmpty()) break;
        claims += wave.events().size();
        var tasks = new ArrayList<Future<Publication>>(wave.events().size());
        for (Claimed event : wave.events()) {
          CapacityStages.mark(event.event().eventId(), "claim", 0);
          tasks.add(
              executor.submit(
                  () ->
                      WorkerConnectionScope.call(() -> publishClaimed(event, wave.leaseUntil()))));
        }
        for (var task : tasks) {
          Publication result = task.get();
          if (result != Publication.UNCONFIRMED) confirmed++;
          if (result == Publication.WRITTEN) written++;
        }
        if (wave.events().size() < limit) break;
      }
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Outbox dispatch interrupted", interrupted);
    } catch (java.util.concurrent.ExecutionException failed) {
      throw new IllegalStateException("Outbox send worker failed", failed.getCause());
    }
    if (sample)
      LOG.info(
          "CAP_OUTBOX_ROUND {} {} {} {} {} {} {} {} {} {}",
          startEpoch,
          System.currentTimeMillis(),
          gap,
          selectNanos,
          claims,
          claims,
          confirmed,
          written,
          before,
          outbox.backlog());
  }

  private Publication publishClaimed(Claimed claimed, Instant leaseUntil) {
    if (!Instant.now().plusMillis(messaging.sendTimeoutMs()).isBefore(leaseUntil))
      return Publication.UNCONFIRMED;
    long sendStarted = System.nanoTime();
    try {
      publish(claimed);
    } catch (Exception error) {
      outbox.failure(claimed, error);
      return Publication.UNCONFIRMED;
    }
    CapacityStages.mark(claimed.event().eventId(), "broker", System.nanoTime() - sendStarted);
    long writeStarted = System.nanoTime();
    try {
      int saved = outbox.writePublished(claimed);
      if (saved > 0)
        CapacityStages.mark(
            claimed.event().eventId(), "outbox_write", System.nanoTime() - writeStarted);
      return saved > 0 ? Publication.WRITTEN : Publication.CONFIRMED;
    } catch (org.springframework.dao.DataAccessException missedWrite) {
      LOG.warn(
          "Outbox broker confirmed but write failed id={} type={}",
          claimed.id(),
          missedWrite.getClass().getSimpleName());
      return Publication.CONFIRMED;
    }
  }

  private void publish(Claimed claimed) throws Exception {
    metrics.publish(OutboxMetrics.Queue.ALERT, () -> transport.publish(claimed.event()));
  }
}
