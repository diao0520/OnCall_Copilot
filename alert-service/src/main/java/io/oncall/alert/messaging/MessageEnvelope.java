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
