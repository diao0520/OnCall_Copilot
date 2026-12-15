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
