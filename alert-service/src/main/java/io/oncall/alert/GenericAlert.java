package io.oncall.alert;

import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.Locale;

public record GenericAlert(
    @NotBlank @Size(max = 200) String sourceEventId,
    @NotBlank @Pattern(regexp = "FIRING|RESOLVED") String status,
    @Pattern(regexp = "P0|P1|P2|SEV1|SEV2|SEV3|SEV4|UNKNOWN") String severity,
    @NotBlank @Size(max = 500) String title,
    @NotBlank @Size(max = 160) String alertName,
    @NotBlank @Pattern(regexp = "[A-Za-z0-9._-]{1,120}") String service,
    @NotBlank @Pattern(regexp = "dev|test|staging|prod") String environment,
    @NotBlank @Size(max = 100) String cluster,
    @Size(max = 100) String namespace,
    @Size(max = 160) String instance,
    @NotNull Instant startsAt,
    @NotNull Instant occurredAt) {
  public String groupKey() {
    return Digests.key(
        environment,
        cluster,
        namespace == null ? "" : namespace,
        service.toLowerCase(Locale.ROOT),
        alertName);
  }

  public String signalKey(String source) {
    return Digests.key(source, sourceEventId, startsAt.toString());
  }

  public String dedupeKey(String source) {
    return Digests.key(signalKey(source), status);
  }

  public String mappedSeverity() {
    return severity == null
        ? "UNKNOWN"
        : switch (severity) {
          case "P0" -> "SEV1";
          case "P1" -> "SEV2";
          case "P2" -> "SEV3";
          default -> severity;
        };
  }
}
