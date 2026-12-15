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

import static io.oncall.alert.knowledge.KnowledgeModels.*;
import static io.oncall.alert.knowledge.KnowledgeRepository.*;

import io.oncall.alert.platform.Digests;
import java.time.Instant;
import java.util.*;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class KnowledgeService {
  private final KnowledgeRepository repository;

  public KnowledgeService(KnowledgeRepository repository) {
    this.repository = repository;
  }

  @Transactional
  public Accepted upload(Upload request, Authentication auth) {
    repository.requireAdmin(auth);
    validate(request);
    repository.lock();
    String hash = Digests.sha256(request.content());
    if (repository.hasDuplicateDocument(request, hash))
      throw error(409, "DUPLICATE_DOCUMENT", "相同服务和环境中已存在相同内容，请使用显式版本更新");
    String docId = UUID.randomUUID().toString(), versionId = UUID.randomUUID().toString();
    Instant now = Instant.now();
    repository.insertDocument(docId, versionId, request, auth.getName(), now);
    return new Accepted(
        docId,
        versionId,
        repository.stageContentVersion(
            docId, versionId, 1, request.filename(), request.content(), hash, now));
  }

  @Transactional
  public Accepted newVersion(String docId, Upload request, Authentication auth) {
    repository.requireAdmin(auth);
    validate(request);
    requireVersion(request.expectedVersion());
    repository.lock();
    var document = locked(docId, auth);
    managedWriteGuard(document);
    checkVersion(document, request.expectedVersion());
    if (!request.title().trim().equals(document.title())
        || !request.docType().equals(document.docType())
        || !optional(request.component()).equals(document.component())
        || !repository.tagsJson(request.tags()).equals(document.tagsJson())
        || !optional(request.versionRange()).equals(document.versionRange())
        || !Objects.equals(request.effectiveFrom(), document.effectiveFrom())
        || !Objects.equals(request.effectiveTo(), document.effectiveTo())
        || !request.visibility().equals(document.visibility()))
      throw error(409, "DOCUMENT_METADATA_IMMUTABLE", "本阶段版本更新仅更换正文，不能改变主题元数据和权限");

    if (!request.service().equals(document.service())
        || !request.environment().equals(document.environment()))
      throw error(409, "DOCUMENT_SCOPE_IMMUTABLE", "版本更新不能改变文档服务或环境");
    if (repository.hasPendingIngestion(docId))
      throw error(409, "INDEXING_IN_PROGRESS", "文档已有正在处理的版本");
    String hash = Digests.sha256(request.content());
    if (repository.hasDuplicateVersion(docId, hash))
      throw error(409, "DUPLICATE_VERSION", "同一文档已有相同内容的版本");
    int next = repository.nextVersion(docId);
    String versionId = UUID.randomUUID().toString();
    Instant now = Instant.now();
    String taskId =
        repository.stageContentVersion(
            docId, versionId, next, request.filename(), request.content(), hash, now);
    repository.recordLatestVersion(docId, versionId, now);
    return new Accepted(docId, versionId, taskId);
  }

  @Transactional
  public DocumentView publish(String id, Publish request, Authentication auth) {
    repository.requireAdmin(auth);
    var doc = locked(id, auth);
    managedWriteGuard(doc);
    checkVersion(doc, request.expectedVersion());
    var versions = repository.lockVersionStatus(id, request.versionId());
    if (versions.isEmpty()) throw error(404, "VERSION_NOT_FOUND", "文档版本不存在");
    if (!DocumentStatus.CHUNKED.matches(versions.getFirst()))
      throw error(409, "VERSION_NOT_CHUNKED", "仅切片完成的版本可人工发布，当前未接入向量索引");
    if (doc.deprecated()) throw error(409, "DOCUMENT_DEPRECATED", "已弃用文档不能发布");
    if (request.versionId().equals(doc.activeVersionId()))
      throw error(409, "VERSION_ALREADY_PUBLISHED", "该版本已是当前有效版本");
    if (!repository.publishReview(id, request.versionId(), Instant.now()))
      throw error(409, "KNOWLEDGE_REVIEW_TRANSITION_REJECTED", "知识版本的审核状态不允许发布");
    repository.activateVersion(id, request.versionId(), Instant.now());
    return repository.detail(id, auth);
  }

  @Transactional
  public void delete(String id, long expectedVersion, Authentication auth) {
    repository.requireAdmin(auth);
    var doc = locked(id, auth);
    managedWriteGuard(doc);
    checkVersion(doc, expectedVersion);
    Instant now = Instant.now();
    repository.markDeletedAndCancelIngestion(id, now);
  }

  @Transactional
  public Accepted reindex(String id, long expectedVersion, Authentication auth) {
    repository.requireAdmin(auth);
    repository.lock();
    var doc = locked(id, auth);
    managedWriteGuard(doc);
    checkVersion(doc, expectedVersion);
    String versionId = doc.latestVersionId();
    var version = repository.lockVersionStatus(versionId);
    if (!DocumentStatus.UPLOADED.allowsFrom(version))
      throw error(409, "REINDEX_NOT_ALLOWED", "本阶段仅支持失败版本重试；已完成版本请显式上传新版");
    String taskId = repository.enqueueIngestion(id, versionId, Instant.now());
    repository.resetChunkStatus(versionId);
    repository.bumpDocument(id, Instant.now());
    return new Accepted(id, versionId, taskId);
  }

  private void managedWriteGuard(DocumentRow document) {
    if (document.managedPostmortemId() != null)
      throw error(409, "POSTMORTEM_MANAGED_DOCUMENT", "复盘知识只能经复盘修订、审核与发布管理");
  }

  private DocumentRow locked(String id, Authentication auth) {
    repository.lock();
    return repository.lockAuthorized(id, auth);
  }

  private void checkVersion(DocumentRow doc, long version) {
    if (doc.version() != version) throw error(409, "DOCUMENT_VERSION_CONFLICT", "文档已更新，请刷新后操作");
  }

  private void requireVersion(Long value) {
    if (value == null || value < 0) throw error(400, "EXPECTED_VERSION_REQUIRED", "请提供预期文档版本");
  }

  private void validate(Upload request) {
    DocumentTextExtractor.validateFilename(request.filename());
    DocumentTextExtractor.validateText(request.content());
    if (request.effectiveFrom() != null
        && request.effectiveTo() != null
        && !request.effectiveTo().isAfter(request.effectiveFrom()))
      throw error(400, "INVALID_EFFECTIVE_RANGE", "生效截止时间必须晚于起始时间");
  }

  private String optional(String value) {
    return value == null ? "" : value.trim();
  }
}
