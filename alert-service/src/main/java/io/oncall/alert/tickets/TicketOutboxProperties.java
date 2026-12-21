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
package io.oncall.alert.tickets;

import jakarta.validation.constraints.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("oncall.ticket-outbox")
public record TicketOutboxProperties(
    @DefaultValue("oncall-ticket-event") @Pattern(regexp = "[A-Za-z0-9_-]{1,100}") String topic) {
  public TicketOutboxProperties {
    if (topic == null || !topic.matches("[A-Za-z0-9_-]{1,100}"))
      throw new IllegalArgumentException("Invalid ticket outbox topic");
  }
}
