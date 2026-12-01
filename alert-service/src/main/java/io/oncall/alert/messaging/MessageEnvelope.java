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
