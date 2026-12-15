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
package io.oncall.alert.postmortem;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public final class PostmortemModels {
  private PostmortemModels() {}

  public record Create(@NotNull @PositiveOrZero Long expectedIncidentVersion) {}

  public record ActionItem(
      @Pattern(regexp = "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}") String itemId,
      @NotBlank @Size(max = 500) String title,
      @NotBlank @Size(max = 100) String ownerId,
      @NotNull LocalDate dueDate,
      @NotBlank @Pattern(regexp = "OPEN|IN_PROGRESS|DONE|CANCELLED") String status) {}

  public record Content(
      @NotBlank @Size(max = 300) String title,
      @NotBlank @Size(max = 4000) String summary,
      @NotBlank @Size(max = 4000) String rootCause,
      boolean rootCauseConfirmed,
      @NotBlank @Size(max = 4000) String impact,
      @NotBlank @Size(max = 8000) String actualActions,
      @NotBlank @Size(max = 4000) String recoverySummary,
      @NotBlank @Size(max = 4000) String limitations,
      @Size(max = 4000) String actionItems,
      @JsonInclude(JsonInclude.Include.NON_EMPTY) List<ActionItem> actionRegister) {
    public Content {
      if (actionRegister == null) actionRegister = List.of();
    }
  }

  public record Edit(
      @NotNull @PositiveOrZero Long expectedVersion,
      @NotBlank @Size(max = 300) String title,
      @NotBlank @Size(max = 4000) String summary,
      @NotBlank @Size(max = 4000) String rootCause,
      boolean rootCauseConfirmed,
      @NotBlank @Size(max = 4000) String impact,
      @NotBlank @Size(max = 8000) String actualActions,
      @NotBlank @Size(max = 4000) String recoverySummary,
      @NotBlank @Size(max = 4000) String limitations,
      @Size(max = 4000) String actionItems,
      @JsonInclude(JsonInclude.Include.NON_NULL) @Size(max = 30)
          List<@NotNull @Valid ActionItem> actionRegister) {
    public Content content(Content previous, List<ActionItem> items) {
      return new Content(
          title,
          summary,
          rootCause,
          rootCauseConfirmed,
          impact,
          actualActions,
          recoverySummary,
          limitations,
          actionItems == null ? previous.actionItems() : actionItems,
          items);
    }
  }

  public record Action(
      @NotBlank @Pattern(regexp = "SUBMIT|APPROVE|REJECT|PUBLISH|WITHDRAW|REVISE|RETRY_INDEX")
          String action,
      @NotNull @PositiveOrZero Long expectedVersion,
      @NotBlank @Size(max = 1500) String reason) {}

  public record RevisionView(
      int revision,
      String status,
      String contentHash,
      String reviewedHash,
      String reviewerId,
      Content content,
      JsonNode snapshot,
      String kbVersionId,
      String indexStatus) {}

  public record History(
      String action, String actorId, String reason, int revision, Instant occurredAt) {}

  public record View(
      String postmortemId,
      String incidentId,
      String status,
      long version,
      int revision,
      String authorId,
      String reviewerId,
      String reviewReason,
      Content content,
      JsonNode snapshot,
      String contentHash,
      String reviewedHash,
      String kbDocumentId,
      String kbVersionId,
      String indexId,
      String indexStatus,
      String errorCode,
      Instant createdAt,
      Instant updatedAt,
      List<History> history) {}
}
