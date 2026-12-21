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
package io.oncall.alert.messaging;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;

public record MessageEnvelope(
    String eventId,
    String eventType,
    int schemaVersion,
    String aggregateType,
    String aggregateId,
    long aggregateVersion,
    Instant occurredAt,
    String producer,
    @JsonInclude(JsonInclude.Include.NON_NULL) String traceId) {
  public MessageEnvelope(
      String eventId,
      String eventType,
      int schemaVersion,
      String aggregateType,
      String aggregateId,
      long aggregateVersion,
      Instant occurredAt,
      String producer) {
    this(
        eventId,
        eventType,
        schemaVersion,
        aggregateType,
        aggregateId,
        aggregateVersion,
        occurredAt,
        producer,
        null);
  }
}
