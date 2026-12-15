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
package io.oncall.alert.diagnosis;

import io.oncall.alert.security.AuthSessions;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.oncall.common.BusinessException;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Component
public final class DiagnosisEventStream {
  static final int BATCH_SIZE = 100;
  private static final Logger LOG = LoggerFactory.getLogger(DiagnosisEventStream.class);
  private static final Duration POLL = Duration.ofMillis(500);
  private static final Duration ACCESS_CHECK = Duration.ofSeconds(1);
  private final Duration heartbeatInterval;
  private static final Duration CONNECTION_TIMEOUT = Duration.ofMinutes(5);
  private static final int MAX_CONNECTIONS = 64;

  private final DiagnosisService diagnosis;
  private final AuthSessions sessions;
  private final io.micrometer.core.instrument.Timer firstEventLatency;
  private final Semaphore capacity = new Semaphore(MAX_CONNECTIONS);
  private final Counter rejectedConnections;
  private final Counter eventPages;
  private final Counter accessChecks;
  private final java.util.concurrent.ExecutorService connections =
      Executors.newVirtualThreadPerTaskExecutor();

  public DiagnosisEventStream(
      DiagnosisService diagnosis,
      AuthSessions sessions,
      MeterRegistry metrics,
      SseProperties properties) {
    heartbeatInterval = Duration.ofSeconds(properties.heartbeatSeconds());
    this.diagnosis = diagnosis;
    this.sessions = sessions;
    this.firstEventLatency = metrics.timer("oncall.diagnosis.first_event.latency");
    Gauge.builder(
            "diagnosis.sse.connections.active",
            capacity,
            permits -> MAX_CONNECTIONS - permits.availablePermits())
        .register(metrics);
    rejectedConnections = metrics.counter("diagnosis.sse.connections.rejected");
    eventPages = metrics.counter("diagnosis.sse.event.pages");
    accessChecks = metrics.counter("diagnosis.sse.access.checks");
  }

  SseEmitter open(String id, long after, String bearer, Authentication initialAuth) {
    Instant createdAt = diagnosis.activeCreatedAt(id, initialAuth);
    if (!capacity.tryAcquire()) {
      rejectedConnections.increment();
      throw unavailable();
    }

    var emitter = new SseEmitter(CONNECTION_TIMEOUT.toMillis());
    var closed = new AtomicBoolean();
    emitter.onCompletion(() -> closed.set(true));
    emitter.onError(error -> closed.set(true));
    emitter.onTimeout(
        () -> {
          closed.set(true);
          emitter.complete();
        });
    try {
      connections.execute(() -> send(emitter, closed, id, after, bearer, initialAuth, createdAt));
    } catch (RejectedExecutionException rejected) {
      capacity.release();
      rejectedConnections.increment();
      throw unavailable();
    }
    return emitter;
  }

  private void send(
      SseEmitter emitter,
      AtomicBoolean closed,
      String id,
      long cursor,
      String bearer,
      Authentication initialAuth,
      Instant createdAt) {
    try {
      long heartbeatAt = System.nanoTime();
      long accessCheckedAt = heartbeatAt;
      boolean first = true;
      boolean firstBusinessEvent = cursor == 0 && createdAt != null;
      while (!closed.get()) {
        long now = System.nanoTime();
        boolean heartbeatDue = first || now - heartbeatAt >= heartbeatInterval.toNanos();
        boolean checkBeforePage = heartbeatDue || now - accessCheckedAt >= ACCESS_CHECK.toNanos();
        Authentication current = initialAuth;
        String status = null;
        if (checkBeforePage) {
          current = authenticate(bearer, initialAuth);
          status = diagnosis.eventStatus(id, current);
          accessCheckedAt = now;
        }
        if (heartbeatDue) {
          var heartbeat = SseEmitter.event().comment("heartbeat");
          if (first) heartbeat.reconnectTime(1500);
          emitter.send(heartbeat);
          heartbeatAt = System.nanoTime();
          first = false;
        }
        eventPages.increment();
        var events = diagnosis.eventPage(id, cursor);
        boolean terminalAfterPage = false;
        if (!checkBeforePage && !events.isEmpty()) {
          current = authenticate(bearer, initialAuth);
          terminalAfterPage =
              DiagnosisService.TERMINAL.contains(diagnosis.eventStatus(id, current));
          accessCheckedAt = now;
        }
        for (var event : events) {
          if (closed.get()) return;
          var visible = diagnosis.visibleEvent(id, event, current);
          String type =
              event.stage().startsWith("TOOL_")
                  ? "tool"
                  : DiagnosisService.TERMINAL.contains(event.status()) ? "terminal" : "progress";
          emitter.send(
              SseEmitter.event()
                  .id(Long.toString(event.sequence()))
                  .name(type)
                  .data(visible, MediaType.APPLICATION_JSON));
          if (firstBusinessEvent && !DiagnosisStatus.QUEUED.name().equals(event.stage())) {
            var elapsed = Duration.between(createdAt, Instant.now());
            if (!elapsed.isNegative()) firstEventLatency.record(elapsed);
            firstBusinessEvent = false;
          }
          cursor = event.sequence();
        }
        // A terminal status read after a page may refer to an event committed after that page.
        if (terminalAfterPage) {
          accessCheckedAt = now - ACCESS_CHECK.toNanos();
          continue;
        }
        if (events.size() == BATCH_SIZE) continue;
        if (status != null && DiagnosisService.TERMINAL.contains(status)) break;
        Thread.sleep(POLL);
      }
      emitter.complete();
    } catch (BusinessException | IOException disconnected) {
      emitter.complete();
    } catch (InterruptedException stopped) {
      Thread.currentThread().interrupt();
      emitter.complete();
    } catch (RuntimeException failure) {
      LOG.warn("Diagnosis event stream closed after {}", failure.getClass().getSimpleName());
      emitter.complete();
    } finally {
      capacity.release();
    }
  }

  private Authentication authenticate(String bearer, Authentication initialAuth) {
    accessChecks.increment();
    return bearer == null ? initialAuth : sessions.authenticate(bearer);
  }

  private static BusinessException unavailable() {
    return new BusinessException(503, "DIAGNOSIS_STREAM_BUSY", "诊断进度连接已满，请稍后重试");
  }

  @PreDestroy
  void shutdown() {
    connections.shutdownNow();
  }
}
