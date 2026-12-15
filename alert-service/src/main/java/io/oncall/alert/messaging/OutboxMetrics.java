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
package io.oncall.alert.messaging;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.oncall.alert.platform.WorkerSchedulers;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class OutboxMetrics {
  public enum Queue {
    ALERT("alert"),
    TICKET("ticket");

    private final String label;

    Queue(String label) {
      this.label = label;
    }
  }

  @FunctionalInterface
  public interface Send {
    void run() throws Exception;
  }

  private record Backlog(double count, Instant oldest) {
    double ageSeconds() {
      if (oldest == null) return Double.isNaN(count) ? Double.NaN : 0.0;
      return Math.max(0, Duration.between(oldest, Instant.now()).toMillis() / 1000.0);
    }
  }

  private static final class Series {
    private final Counter succeeded;
    private final Counter failed;
    private volatile Backlog backlog = new Backlog(Double.NaN, null);

    private Series(MeterRegistry registry, String label) {
      succeeded = attempts(registry, label, "success");
      failed = attempts(registry, label, "failure");
      Gauge.builder("oncall.outbox.backlog", this, series -> series.backlog.count())
          .description("Outbox records awaiting publication, including active leases and retries")
          .tag("outbox", label)
          .register(registry);
      Gauge.builder("oncall.outbox.oldest.pending.age", this, series -> series.backlog.ageSeconds())
          .description("Age of the oldest record still awaiting publication")
          .baseUnit("seconds")
          .tag("outbox", label)
          .register(registry);
    }

    private static Counter attempts(MeterRegistry registry, String label, String outcome) {
      return Counter.builder("oncall.outbox.publish.attempts")
          .description("Completed outbox transport attempts")
          .tags("outbox", label, "outcome", outcome)
          .register(registry);
    }
  }

  private final AlertOutbox storage;
  private final Map<Queue, Series> measurements = new EnumMap<>(Queue.class);

  public OutboxMetrics(AlertOutbox storage, MeterRegistry registry) {
    this.storage = storage;
    for (Queue queue : Queue.values()) measurements.put(queue, new Series(registry, queue.label));
  }

  @Scheduled(
      scheduler = WorkerSchedulers.DELIVERY,
      fixedDelayString = "${oncall.outbox.metrics-refresh-ms:15000}")
  void refreshBacklogs() {
    measurements.forEach(
        (queue, series) -> {
          try {
            var sample = storage.sampleBacklog(queue);
            series.backlog = new Backlog(sample.count(), sample.oldest());
          } catch (DataAccessException unavailable) {
            series.backlog = new Backlog(Double.NaN, null);
          }
        });
  }

  public void publish(Queue queue, Send send) throws Exception {
    Series series = measurements.get(queue);
    try {
      send.run();
    } catch (Exception failure) {
      series.failed.increment();
      throw failure;
    }
    series.succeeded.increment();
  }
}
