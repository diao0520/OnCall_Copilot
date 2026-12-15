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
package io.oncall.alert.knowledge;

import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;

public final class KnowledgeModels {
  private KnowledgeModels() {}

  public record Upload(
      @NotBlank @Size(max = 300) String title,
      @NotBlank @Pattern(regexp = "RUNBOOK|POSTMORTEM|FAQ|ARCHITECTURE|CHANGELOG|INCIDENT_SOLUTION")
          String docType,
      @NotBlank @Pattern(regexp = "[a-z0-9._-]{1,120}") String service,
      @NotBlank @Pattern(regexp = "dev|test|staging|prod") String environment,
      @Size(max = 120) String component,
      @Size(max = 20) List<@NotBlank @Size(max = 60) String> tags,
      @Size(max = 100) String versionRange,
      Instant effectiveFrom,
      Instant effectiveTo,
      @NotBlank @Pattern(regexp = "SCOPE|OWNER") String visibility,
      @NotBlank @Size(max = 200000) String content,
      @NotBlank @Size(max = 160) String filename,
      @PositiveOrZero Long expectedVersion) {}

  public record Accepted(String docId, String versionId, String taskId) {}

  public record VersionView(
      String versionId,
      int versionNo,
      String status,
      String reviewStatus,
      int chunkCount,
      String contentSha256,
      Instant createdAt,
      String errorCode) {}

  public record Summary(
      String docId,
      String title,
      String docType,
      String service,
      String environment,
      String component,
      List<String> tags,
      String ownerId,
      String visibility,
      boolean deprecated,
      long version,
      String activeVersionId,
      String latestVersionId,
      String status,
      int chunkCount,
      Instant updatedAt,
      String indexKind,
      String embeddingStatus) {}

  public record DocumentView(
      String docId,
      String title,
      String docType,
      String service,
      String environment,
      String component,
      List<String> tags,
      String ownerId,
      String visibility,
      boolean deprecated,
      long version,
      String activeVersionId,
      String latestVersionId,
      String indexKind,
      String embeddingStatus,
      String versionRange,
      Instant effectiveFrom,
      Instant effectiveTo,
      List<VersionView> versions) {}

  public record Page(List<Summary> items, long total, int page, int size) {}

  public record ChunkView(
      String chunkId,
      String versionId,
      int chunkNo,
      String sectionTitle,
      int startLine,
      int endLine,
      String textContent,
      String textSha256) {}

  public record TaskView(
      String taskId,
      String docId,
      String versionId,
      String status,
      int attempts,
      String errorCode,
      Instant createdAt,
      Instant completedAt) {}

  public record Publish(
      @NotBlank String versionId, @NotNull @PositiveOrZero Long expectedVersion) {}

  public record Revision(@NotNull @PositiveOrZero Long expectedVersion) {}
}
