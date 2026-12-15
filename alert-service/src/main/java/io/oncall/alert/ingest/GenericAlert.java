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
package io.oncall.alert.ingest;

import io.oncall.alert.platform.Digests;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.oncall.alert.platform.AlertEventStatus;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;

public record GenericAlert(
    @NotBlank @Size(max = 200) String sourceEventId,
    @NotBlank @Pattern(regexp = AlertEventStatus.VALID_INPUT) String status,
    @Pattern(regexp = "P0|P1|P2|SEV1|SEV2|SEV3|SEV4|UNKNOWN") String severity,
    @NotBlank @Size(max = 500) String title,
    @NotBlank @Size(max = 160) String alertName,
    @NotBlank @Pattern(regexp = "[A-Za-z0-9._-]{1,120}") String service,
    @NotBlank @Pattern(regexp = "dev|test|staging|prod") String environment,
    @NotBlank @Size(max = 100) String cluster,
    @Size(max = 100) String namespace,
    @Size(max = 160) String instance,
    @NotNull Instant startsAt,
    @NotNull Instant occurredAt,
    @JsonInclude(JsonInclude.Include.NON_NULL) Double value,
    @JsonInclude(JsonInclude.Include.NON_NULL) @Size(max = 50)
        Map<@NotBlank @Size(max = 100) String, @NotNull @Size(max = 500) String> labels) {
  public GenericAlert(
      String sourceEventId,
      String status,
      String severity,
      String title,
      String alertName,
      String service,
      String environment,
      String cluster,
      String namespace,
      String instance,
      Instant startsAt,
      Instant occurredAt) {
    this(
        sourceEventId,
        status,
        severity,
        title,
        alertName,
        service,
        environment,
        cluster,
        namespace,
        instance,
        startsAt,
        occurredAt,
        null,
        null);
  }

  @AssertTrue(message = "value must be finite")
  @com.fasterxml.jackson.annotation.JsonIgnore
  public boolean isFiniteValue() {
    return value == null || Double.isFinite(value);
  }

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
