package io.oncall.alert.messaging;

import java.time.Instant;

public record MessageEnvelope(
    String eventId,
    String eventType,
    int schemaVersion,
    String aggregateType,
    String aggregateId,
    long aggregateVersion,
    Instant occurredAt,
    String producer) {}
