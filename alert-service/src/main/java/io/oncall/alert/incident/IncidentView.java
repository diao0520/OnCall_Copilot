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
package io.oncall.alert.incident;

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
