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

import io.oncall.alert.policy.NotificationPolicy;
import io.oncall.alert.policy.NotificationStatus;
import io.oncall.alert.platform.TraceContext;
import io.oncall.alert.notification.internal.NoticeDeliveryRepository;
import io.oncall.alert.platform.CapacityStages;
import io.oncall.alert.platform.WorkerSchedulers;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@ConditionalOnProperty(name = "oncall.notification.enabled", havingValue = "true")
public class NotificationWorker {
  private static final Logger LOG = LoggerFactory.getLogger(NotificationWorker.class);
  private final NoticeDeliveryRepository notices;
  private final NotificationSender sender;
  private final NotificationProperties properties;
  private final TransactionTemplate transaction;
  private final NotificationPolicy policy;
  private String suppressedCursor = "";

  public NotificationWorker(
      NoticeDeliveryRepository notices,
      NotificationSender sender,
      NotificationProperties properties,
      PlatformTransactionManager manager,
      NotificationPolicy policy) {
    this.notices = notices;
    this.sender = sender;
    this.properties = properties;
    this.policy = policy;
    transaction = new TransactionTemplate(manager);
    transaction.setIsolationLevel(
        org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
  }

  private record Claim(String id, String token, String message, String traceId) {}

  @Scheduled(
      scheduler = WorkerSchedulers.DELIVERY,
      fixedDelayString = "${oncall.notification.worker-delay-ms:500}")
  public void scheduled() {
    try {
      dispatch();
    } catch (Exception e) {
      LOG.warn("通知调度失败 type={}", e.getClass().getSimpleName());
    }
  }

  public void dispatch() {
    var sample = CapacityStages.enabled() ? new NotificationPolicy.Sample() : null;
    Claim claim = transaction.execute(tx -> claim(sample));
    if (sample != null) {
      LOG.info(
          "CAP_NOTIFY {} {} {} {} {} {} {} {} {} {}",
          sample.connection,
          sample.lockEpoch,
          System.currentTimeMillis(),
          sample.branch,
          sample.waitNanos,
          System.nanoTime() - sample.locked,
          sample.rows,
          sample.checks,
          sample.transitions,
          sample.claimNanos);
    }
    if (claim == null) return;
    try (var context = TraceContext.open(claim.traceId())) {
      long sendStart = System.nanoTime();
      NotificationSender.Result result;
      try {
        result = sender.send(claim.message());
      } catch (Exception e) {
        result =
            new NotificationSender.Result(
                NotificationSender.Outcome.DELIVERY_UNCERTAIN, "DELIVERY_UNCERTAIN");
      }
      if (sample != null)
        LOG.info(
            "CAP_SEND {} {} {}",
            System.currentTimeMillis(),
            System.nanoTime() - sendStart,
            result.outcome());
      finish(claim, result);
      if (TraceContext.currentId() != null)
        LOG.debug("通知发送完成 taskId={} outcome={}", claim.id(), result.outcome());
    }
  }

  private Claim claim(NotificationPolicy.Sample sample) {
    if (sample != null) sample.connection = notices.connectionId();
    long lockStart = System.nanoTime();
    policy.lock();
    if (sample != null) {
      sample.locked = System.nanoTime();
      sample.waitNanos = sample.locked - lockStart;
      sample.lockEpoch = System.currentTimeMillis();
    }
    Instant now = notices.databaseNow();
    notices.expireClaims(now);
    var gate = notices.lockChannel();
    boolean limited = gate.nextAllowed().isAfter(now);
    if (sample != null) sample.branch = gate.paused() ? "paused" : limited ? "limited" : "open";
    suppressedCursor = policy.reconcileSuppressed(now, suppressedCursor, sample);
    if (gate.paused() || limited) return null;
    long claimStart = System.nanoTime();
    var rows = notices.lockPending(now, NotificationPolicy.BATCH_SIZE);
    if (sample != null) sample.rows += rows.size();
    var selected =
        rows.stream().filter(row -> policy.reconcileTask(now, sample, row.state())).findFirst();
    if (selected.isEmpty()) {
      if (sample != null) sample.claimNanos = System.nanoTime() - claimStart;
      return null;
    }
    var row = selected.get();
    String id = row.state().id(), token = UUID.randomUUID().toString();
    boolean claimed = notices.claim(id, token, now.plusSeconds(properties.leaseSeconds()));
    if (sample != null) sample.claimNanos = System.nanoTime() - claimStart;
    if (!claimed) return null;
    notices.reserveChannelUntil(now.plusSeconds(properties.minIntervalSeconds()));
    return new Claim(id, token, row.message(), row.traceId());
  }

  private void finish(Claim claim, NotificationSender.Result result) {
    transaction.executeWithoutResult(
        tx -> {
          Integer attempts = notices.claimedAttempts(claim.id(), claim.token());
          if (attempts == null) return;
          var status =
              switch (result.outcome()) {
                case SENT -> NotificationStatus.SENT;
                case DELIVERY_UNCERTAIN -> NotificationStatus.DELIVERY_UNCERTAIN;
                case RETRYABLE_FAILURE -> NotificationStatus.afterRetryableFailure(attempts);
              };
          String safeCode =
              result.code() != null && result.code().matches("[A-Z0-9_]{1,60}")
                  ? result.code()
                  : "DELIVERY_FAILED";
          notices.finish(
              claim.id(),
              claim.token(),
              status,
              Instant.now().plusSeconds(Math.min(300, 1L << attempts)),
              status == NotificationStatus.SENT ? Instant.now() : null,
              status == NotificationStatus.SENT ? null : safeCode);
        });
  }
}
