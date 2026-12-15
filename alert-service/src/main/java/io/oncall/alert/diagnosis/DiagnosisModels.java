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

import io.oncall.alert.incident.IncidentView;
import com.fasterxml.jackson.databind.JsonNode;
import io.oncall.alert.knowledge.KnowledgeSearch;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;

public final class DiagnosisModels {
  private DiagnosisModels() {}

  public record Start(
      @NotNull @PositiveOrZero Long expectedVersion,
      @Pattern(regexp = "[a-fA-F0-9-]{36}") String retryOf,
      @Size(max = 100) @Pattern(regexp = ".*\\S.*") String approvalAssigneeId) {
    public Start(Long expectedVersion, String retryOf) {
      this(expectedVersion, retryOf, null);
    }
  }

  public record Feedback(
      @NotBlank @Pattern(regexp = "HELPFUL|INACCURATE|INSUFFICIENT_EVIDENCE") String value) {}

  public record AlertSnapshot(
      String eventId,
      String title,
      String alertName,
      String severity,
      String status,
      String instance,
      Instant occurredAt) {}

  public record Snapshot(
      IncidentView incident,
      List<AlertSnapshot> alerts,
      int totalAlerts,
      int includedAlerts,
      boolean truncated,
      Instant capturedAt) {}

  public record Event(long sequence, String status, String stage, Instant occurredAt) {}

  public record Session(
      String sessionId,
      String incidentId,
      String status,
      String stage,
      String requestedBy,
      Instant createdAt,
      Instant completedAt,
      String errorCode,
      String retryOf,
      int attempt,
      String model,
      String provider,
      String promptVersion,
      JsonNode snapshot,
      List<KnowledgeSearch.Hit> evidence,
      JsonNode report,
      String feedback,
      boolean evidenceCurrent) {}
}
