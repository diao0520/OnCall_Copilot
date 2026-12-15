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
package io.oncall.alert.tools;

import java.time.Instant;
import java.util.List;

public final class ToolModels {
  private ToolModels() {}

  public record ServiceTarget(
      String id,
      String service,
      String environment,
      String displayName,
      boolean enabled,
      String provider,
      String metricsUrl,
      String tracesUrl,
      String logsUrl,
      String healthUrl,
      String externalServiceName,
      String logLabel,
      long version) {}

  public record TargetRequest(
      String service,
      String environment,
      String displayName,
      boolean enabled,
      String provider,
      String metricsUrl,
      String tracesUrl,
      String logsUrl,
      String healthUrl,
      String externalServiceName,
      String logLabel,
      Long expectedVersion) {}

  public record ToolRequest(
      String service,
      String environment,
      String tool,
      Instant from,
      Instant to,
      int limit,
      String selector,
      String keyword,
      int sampleIntervalSeconds) {
    public ToolRequest(
        String service,
        String environment,
        String tool,
        Instant from,
        Instant to,
        int limit,
        String selector,
        String keyword) {
      this(service, environment, tool, from, to, limit, selector, keyword, 30);
    }
  }

  public record Observation(
      String name, String value, String unit, Instant observedAt, String traceId) {}

  public record ToolOutcome(
      String status,
      String code,
      String sourceType,
      String origin,
      String summary,
      List<Observation> observations) {
    public ToolOutcome {
      observations = observations == null ? List.of() : List.copyOf(observations);
    }
  }

  public record ToolCall(
      String toolCallId,
      String sessionId,
      String incidentId,
      String requestedBy,
      String targetId,
      Long targetVersion,
      String service,
      String environment,
      String tool,
      String status,
      String errorCode,
      String sourceType,
      String origin,
      String summary,
      Instant queryStartAt,
      Instant queryEndAt,
      Instant startedAt,
      Instant completedAt,
      Long durationMs,
      List<Observation> observations,
      boolean current) {}

  public record Evidence(
      String evidenceId,
      String toolCallId,
      String sessionId,
      String incidentId,
      String targetId,
      long targetVersion,
      String service,
      String environment,
      String sourceType,
      String origin,
      String status,
      String summary,
      Instant observedAt,
      Instant queryStartAt,
      Instant queryEndAt,
      String resultHash,
      List<Observation> observations,
      boolean current,
      String sensitivity,
      Instant expiryAt) {}
}
