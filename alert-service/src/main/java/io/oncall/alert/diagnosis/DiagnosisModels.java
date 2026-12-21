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
