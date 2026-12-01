package io.oncall.alert.messaging;

import java.time.Instant;

public record TicketEvent(
    String eventId,
    String eventType,
    int schemaVersion,
    String incidentId,
    String workOrderId,
    Instant occurredAt) {}
