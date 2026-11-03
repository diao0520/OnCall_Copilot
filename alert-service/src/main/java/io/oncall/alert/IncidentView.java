package io.oncall.alert;

import java.time.Instant;

public record IncidentView(
    String incidentId,
    String title,
    String severity,
    String status,
    String service,
    String environment,
    String cluster,
    String namespace,
    int alertCount,
    long version,
    String assigneeId,
    Instant firstOccurredAt,
    Instant lastObservedAt) {}
