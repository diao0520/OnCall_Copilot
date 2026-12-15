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
package io.oncall.alert.knowledge.vector;

import io.oncall.alert.platform.Digests;
import io.oncall.alert.knowledge.DocumentStatus;
import io.oncall.alert.knowledge.KnowledgeRepository;
import io.oncall.common.BusinessException;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.*;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class VectorIndexService {
  private final KnowledgeRepository knowledge;
  private final VectorProperties properties;

  public VectorIndexService(KnowledgeRepository knowledge, VectorProperties properties) {
    this.knowledge = knowledge;
    this.properties = properties;
  }

  public record Request(
      @NotBlank @Pattern(regexp = "[a-fA-F0-9-]{36}") String versionId,
      @NotNull @PositiveOrZero Long expectedVersion) {}

  public record Accepted(
      String indexId, String docId, String versionId, String status, String profileId) {}

  public record TaskView(
      String indexId,
      String docId,
      String versionId,
      String status,
      String profileId,
      String embeddingModel,
      String modelRevision,
      int dimension,
      String collection,
      int chunkCount,
      int attempts,
      String errorCode,
      Instant createdAt,
      Instant completedAt) {}

  public String profileId() {
    return Digests.key(
        properties.embeddingModel(),
        properties.modelRevision(),
        Integer.toString(properties.dimension()),
        properties.collection());
  }

  @Transactional
  public Accepted enqueue(String documentId, Request request, Authentication auth) {
    return enqueueInternal(documentId, request, auth, null);
  }

  @Transactional
  public Accepted enqueueManaged(
      String documentId, Request request, Authentication auth, String postmortemId) {
    return enqueueInternal(documentId, request, auth, postmortemId);
  }

  private Accepted enqueueInternal(
      String documentId, Request request, Authentication auth, String postmortemId) {
    knowledge.requireAdmin(auth);
    if (!properties.enabled())
      throw error(503, "VECTOR_NOT_CONFIGURED", "向量模型和Milvus尚未启用，关键词检索仍可使用");
    knowledge.lock();
    var document = knowledge.lockAuthorized(documentId, auth);
    String managed = document.managedPostmortemId();
    if (managed != null && !managed.equals(postmortemId))
      throw error(409, "POSTMORTEM_MANAGED_DOCUMENT", "复盘知识索引由审核发布工作流管理");
    if (postmortemId != null && !postmortemId.equals(managed))
      throw error(409, "POSTMORTEM_MANAGED_DOCUMENT", "复盘来源不匹配");
    if (postmortemId != null
        && !knowledge.reviewedPostmortemVersion(postmortemId, documentId, request.versionId()))
      throw error(409, "POSTMORTEM_REVIEW_REQUIRED", "复盘发布来源或审核不匹配");
    if (request.expectedVersion() == null || request.expectedVersion() < 0)
      throw error(400, "EXPECTED_VERSION_REQUIRED", "请提供预期文档版本");
    if (document.version() != request.expectedVersion())
      throw error(409, "DOCUMENT_VERSION_CONFLICT", "文档已更新，请刷新后操作");
    if (document.deprecated()) throw error(409, "DOCUMENT_DEPRECATED", "已弃用文档不能创建索引");
    var versions = knowledge.vectorSource(documentId, request.versionId());
    if (versions.isEmpty()) throw error(404, "VERSION_NOT_FOUND", "文档版本不存在");
    if (!DocumentStatus.CHUNKED.matches(versions.getFirst().status())
        || versions.getFirst().chunks() == 0)
      throw error(409, "VERSION_NOT_CHUNKED", "仅切片完成且非空的版本可以创建向量索引");
    registerProfile();
    var rows = knowledge.existingIndex(request.versionId(), profileId());
    if (!rows.isEmpty()) {
      var row = rows.getFirst();
      String id = row.id(), status = row.status();
      if (VectorIndexStatus.reusable(status))
        return new Accepted(id, documentId, request.versionId(), status, profileId());
      if (!VectorIndexStatus.PENDING.allowsFrom(status))
        throw error(409, "VECTOR_INDEX_RETRY_REJECTED", "该索引状态不能重试");
      knowledge.retryVectorIndex(id);
      knowledge.bumpDocument(documentId, Instant.now());
      return new Accepted(
          id, documentId, request.versionId(), VectorIndexStatus.PENDING.name(), profileId());
    }
    String id = UUID.randomUUID().toString();
    knowledge.insertVectorIndex(id, documentId, request.versionId(), profileId(), properties);
    knowledge.bumpDocument(documentId, Instant.now());
    return new Accepted(
        id, documentId, request.versionId(), VectorIndexStatus.PENDING.name(), profileId());
  }

  public TaskView get(String id, Authentication auth) {
    var rows = knowledge.vectorTasks(id);
    if (rows.isEmpty()) throw error(404, "VECTOR_INDEX_NOT_FOUND", "向量索引任务不存在");
    var task = rows.getFirst();
    knowledge.getAuthorized(task.docId(), auth);
    return task;
  }

  private void registerProfile() {
    var rows = knowledge.vectorProfileIds(properties.collection());
    if (!rows.isEmpty()) {
      if (!profileId().equals(rows.getFirst()))
        throw error(409, "VECTOR_COLLECTION_PROFILE_CONFLICT", "该集合已经绑定其他模型修订或维度，请配置新集合");
      return;
    }
    knowledge.insertVectorProfile(profileId(), properties);
  }

  private BusinessException error(int status, String code, String message) {
    return new BusinessException(status, code, message);
  }
}
