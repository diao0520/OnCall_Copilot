/*
 * Copyright 2026 mumu
 *
 * Lic

ensed under the Apache License, Version 2.0 (the "License");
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
package io.oncall.alert.recovery;

import io.oncall.alert.platform.Digests;
import static io.oncall.alert.recovery.RecoveryModels.*;
import static io.oncall.alert.recovery.RecoveryService.*;

import io.oncall.alert.platform.WorkerSchedulers;
import io.oncall.alert.tickets.WorkOrderStatus;
import io.oncall.alert.tools.*;
import io.oncall.alert.tools.ToolModels.*;
import jakarta.annotation.PreDestroy;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class RecoveryWorker {
  private final RecoveryService service;
  private final ToolConnector connector;
  private final RecoveryEvaluator evaluator;
  private final boolean enabled;
  private final int timeoutMs;
  private final ExecutorService executor =
      new ThreadPoolExecutor(
          1,
          1,
          0L,
          TimeUnit.MILLISECONDS,
          new ArrayBlockingQueue<>(4),
          r -> {
            Thread t = new Thread(r, "recovery-readonly");
            t.setDaemon(true);
            return t;
          },
          new ThreadPoolExecutor.AbortPolicy());

  public RecoveryWorker(
      RecoveryService service,
      ToolConnector connector,
      RecoveryEvaluator evaluator,
      RecoveryProperties properties,
      ToolsProperties tools) {
    this.service = service;
    this.connector = connector;
    this.evaluator = evaluator;
    this.enabled = properties.workerEnabled();
    this.timeoutMs = tools.timeoutMs();
  }

  @PreDestroy
  void stop() {
    executor.shutdownNow();
  }

  @Scheduled(
      scheduler = WorkerSchedulers.BACKGROUND,
      fixedDelayString = "${oncall.recovery.worker-delay-ms:1000}")
  public void scheduled() {
    if (enabled)
      try {
        dispatch();
      } catch (RuntimeException error) {
        org.slf4j.LoggerFactory.getLogger(RecoveryWorker.class)
            .warn("恢复验证调度失败 type={}", error.getClass().getSimpleName());
      }
  }

  public void dispatch() {
    String id =
        service.tx.execute(
            t -> {
              service.lock();
              return service.repository.claimNext(Instant.now());
            });
    if (id == null) return;
    var row = service.checkRow(id);
    String token = row.claimToken();
    Evaluation result;
    try {
      var auth = service.access.require(service.access.current(row.requestedBy()), "EXECUTE");
      var order = service.order(row.workOrderId(), auth);
      if (!Set.of(
                  WorkOrderStatus.WAITING_VERIFY.name(),
                  WorkOrderStatus.RESOLVED.name(),
                  WorkOrderStatus.CLOSED.name())
              .contains(order.status())
          || order.version() != row.workOrderVersion()
          || !service.current(row)) throw error("RECOVERY_CONTEXT_CHANGED");
      var rule = service.rule(row.ruleId(), row.ruleVersion());
      var target = service.targets.find(rule.service(), rule.environment());
      var request =
          new ToolRequest(
              rule.service(),
              rule.environment(),
              "query_metrics",
              row.windowStart(),
              row.windowEnd(),
              100,
              rule.selector(),
              "",
              rule.sampleIntervalSeconds());
      service.guard.validate(target, request, auth);
      Future<ToolOutcome> future = executor.submit(() -> connector.execute(target, request));
      ToolOutcome outcome;
      try {
        outcome = future.get(timeoutMs, TimeUnit.MILLISECONDS);
      } catch (Exception e) {
        future.cancel(true);
        throw error("RECOVERY_SOURCE_UNAVAILABLE");
      }
      auth = service.access.require(service.access.current(row.requestedBy()), "EXECUTE");
      service.order(row.workOrderId(), auth);
      if (!service.current(row)) throw error("RECOVERY_CONTEXT_CHANGED");
      result = evaluator.evaluate(rule, request.from(), request.to(), outcome, Instant.now());
    } catch (Exception e) {
      String code =
          e instanceof io.oncall.common.BusinessException b
                  && Set.of(
                          "RECOVERY_CONTEXT_CHANGED",
                          "RECOVERY_SOURCE_UNAVAILABLE",
                          "TICKET_PERMISSION_REVOKED",
                          "TICKET_SCOPE_DENIED")
                      .contains(b.code())
              ? b.code()
              : "RECOVERY_SOURCE_UNAVAILABLE";
      result = new Evaluation("UNKNOWN", code, List.of());
    }
    final Evaluation evaluated = result;
    service.tx.executeWithoutResult(
        t -> {
          service.lock();
          var current = service.checkRow(id);
          if (!token.equals(current.claimToken())
              || !RecoveryCheckStatus.RUNNING.name().equals(current.status())) return;
          var now = Instant.now();
          boolean valid = service.current(current) && current.leaseUntil().isAfter(now);
          try {
            var auth =
                service.access.require(service.access.current(current.requestedBy()), "EXECUTE");
            var o = service.order(current.workOrderId(), auth);
            valid =
                valid
                    && Set.of(
                            WorkOrderStatus.WAITING_VERIFY.name(),
                            WorkOrderStatus.RESOLVED.name(),
                            WorkOrderStatus.CLOSED.name())
                        .contains(o.status())
                    && o.version() == current.workOrderVersion();
          } catch (RuntimeException denied) {
            valid = false;
          }
          var finalResult =
              valid ? evaluated : new Evaluation("UNKNOWN", "RECOVERY_CONTEXT_CHANGED", List.of());
          var rule = service.rule(current.ruleId(), current.ruleVersion());
          String hash = io.oncall.alert.platform.Digests.sha256(service.json(finalResult.samples()));
          if (!service.repository.complete(
              id,
              token,
              finalResult,
              now,
              "PASS".equals(finalResult.result()) ? now.plusSeconds(rule.validSeconds()) : null,
              hash)) return;
          for (var sample : finalResult.samples()) service.repository.insertObservation(id, sample);
          service.incidents.timeline(
              current.incidentId(),
              "RECOVERY_VERIFIED",
              "恢复验证 " + id + " 结果 " + finalResult.result(),
              current.requestedBy());
        });
  }
}
