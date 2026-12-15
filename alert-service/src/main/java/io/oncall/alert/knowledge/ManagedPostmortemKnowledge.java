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
