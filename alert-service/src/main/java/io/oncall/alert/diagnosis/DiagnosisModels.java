package io.oncall.alert.diagnosis;

import com.fasterxml.jackson.databind.JsonNode;
import io.oncall.alert.IncidentView;
import io.oncall.alert.knowledge.KnowledgeSearch;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;

public final class DiagnosisModels {
  private DiagnosisModels() {}

  public record Start(
      @NotNull @PositiveOrZero Long expectedVersion,
      @Pattern(regexp = "[a-fA-F0-9-]{36}") String retryOf) {}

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
