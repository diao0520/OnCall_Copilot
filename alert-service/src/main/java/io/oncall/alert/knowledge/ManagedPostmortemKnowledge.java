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
package io.oncall.alert.knowledge;

import java.time.Instant;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class ManagedPostmortemKnowledge {
  private final KnowledgeRepository repository;

  public ManagedPostmortemKnowledge(KnowledgeRepository repository) {
    this.repository = repository;
  }

  public record Revision(String documentId, String versionId) {}

  public void lock() {
    repository.lock();
  }

  public Revision stageRevision(
      String postmortemId,
      int revision,
      String title,
      String service,
      String environment,
      String author,
      String markdown) {
    return repository.stageManagedRevision(
        postmortemId, revision, title, service, environment, author, markdown);
  }

  public void withdraw(String postmortemId) {
    repository.withdrawManagedDocument(postmortemId);
  }

  public void retryChunking(String documentId, String versionId) {
    if (versionId == null || !DocumentStatus.UPLOADED.allowsFrom(chunkStatus(versionId))) return;
    repository.resetChunkStatus(versionId);
    repository.enqueueIngestion(documentId, versionId, Instant.now());
  }

  public String chunkStatus(String versionId) {
    return repository.chunkStatus(versionId);
  }

  public long documentVersion(String documentId) {
    return repository.documentVersion(documentId);
  }

  public String indexStatus(String indexId) {
    return repository.indexStatus(indexId);
  }

  public boolean publishReadyRevision(String documentId, String versionId, boolean advancePointer) {
    if (!repository.managedDocumentAvailable(documentId)) return false;
    if (!repository.publishReview(documentId, versionId, Instant.now())) return false;
    if (advancePointer) repository.activateVersion(documentId, versionId, Instant.now());
    return true;
  }
}
