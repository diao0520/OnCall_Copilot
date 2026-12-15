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

import io.oncall.alert.knowledge.KnowledgeRepository;
import io.oncall.alert.knowledge.KnowledgeRepository.VectorClaim;
import io.oncall.alert.platform.WorkerSchedulers;
import java.util.*;
import org.slf4j.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class VectorIndexWorker {
  private static final Logger LOG = LoggerFactory.getLogger(VectorIndexWorker.class);
  private static final int LEASE_SECONDS = 90;
  private final KnowledgeRepository repository;
  private final VectorProperties properties;
  private final VectorIndexService service;
  private final EmbeddingClient embedding;
  private final MilvusVectorStore store;
  private final TransactionTemplate transaction;
  private final boolean workerEnabled;

  public VectorIndexWorker(
      KnowledgeRepository repository,
      VectorProperties properties,
      VectorIndexService service,
      EmbeddingClient embedding,
      MilvusVectorStore store,
      PlatformTransactionManager manager,
      VectorWorkerProperties workerProperties) {
    this.repository = repository;
    this.properties = properties;
    this.service = service;
    this.embedding = embedding;
    this.store = store;
    this.transaction = new TransactionTemplate(manager);
    this.workerEnabled = workerProperties.workerEnabled();
  }

  @Scheduled(
      scheduler = WorkerSchedulers.BACKGROUND,
      fixedDelayString = "${oncall.vector.worker-delay-ms:1000}")
  public void scheduled() {
    if (workerEnabled && properties.enabled())
      try {
        dispatch();
      } catch (Exception e) {
        LOG.warn("向量索引调度失败 type={}", e.getClass().getSimpleName());
      }
  }

  public void dispatch() {
    if (!properties.enabled()) return;
    cleanupDeleted();
    for (int attempt = 0; attempt < 5; attempt++) {
      VectorClaim claim =
          transaction.execute(
              tx -> repository.claimVectorIndex(service.profileId(), LEASE_SECONDS));
      if (claim == null) return;
      try {
        build(claim);
      } catch (Exception e) {
        fail(claim, e);
      }
    }
  }

  private void build(VectorClaim claim) {
    var entries = new ArrayList<MilvusVectorStore.Entry>();
    int batchSize = properties.batchSize();
    for (int start = 0; start < claim.chunks().size(); start += batchSize) {
      var batch = claim.chunks().subList(start, Math.min(start + batchSize, claim.chunks().size()));
      var vectors =
          embedding.embed(batch.stream().map(KnowledgeRepository.SourceChunk::text).toList());
      validate(vectors, batch.size());
      if (!stage(claim, VectorIndexStatus.EMBEDDING)) {
        compensateIfDeleted(claim);
        return;
      }
      for (int i = 0; i < batch.size(); i++)
        entries.add(
            new MilvusVectorStore.Entry(
                batch.get(i).id(), claim.versionId(), List.copyOf(vectors.get(i))));
    }
    if (!stage(claim, VectorIndexStatus.INDEXING)) {
      compensateIfDeleted(claim);
      return;
    }
    store.ensureCollection();
    for (int start = 0; start < entries.size(); start += batchSize) {
      store.upsert(
          List.copyOf(entries.subList(start, Math.min(start + batchSize, entries.size()))));
      if (!stage(claim, VectorIndexStatus.INDEXING)) {
        compensateIfDeleted(claim);
        return;
      }
    }
    boolean committed =
        Boolean.TRUE.equals(transaction.execute(tx -> repository.completeVectorIndex(claim)));
    if (!committed) compensateIfDeleted(claim);
  }

  private void validate(List<List<Float>> vectors, int count) {
    if (vectors == null || vectors.size() != count)
      throw new IllegalArgumentException("INVALID_EMBEDDING_BATCH");
    for (var vector : vectors) {
      if (vector == null || vector.size() != properties.dimension())
        throw new IllegalArgumentException("INVALID_EMBEDDING_DIMENSION");
      double norm = 0;
      for (Float value : vector) {
        if (value == null || !Float.isFinite(value))
          throw new IllegalArgumentException("INVALID_EMBEDDING_VALUE");
        norm += (double) value * value;
      }
      if (norm == 0 || !Double.isFinite(norm))
        throw new IllegalArgumentException("INVALID_EMBEDDING_NORM");
    }
  }

  private boolean stage(VectorClaim claim, VectorIndexStatus status) {
    return Boolean.TRUE.equals(
        transaction.execute(tx -> repository.advanceVectorIndex(claim, status, LEASE_SECONDS)));
  }

  private void fail(VectorClaim claim, Exception exception) {
    LOG.warn("向量索引失败 indexId={} type={}", claim.id(), exception.getClass().getSimpleName());
    transaction.executeWithoutResult(tx -> repository.failVectorIndex(claim));
    compensateIfDeleted(claim);
  }

  private void compensateIfDeleted(VectorClaim claim) {
    var deletion =
        transaction.execute(
            tx -> repository.compensateDeletedVectorIndex(claim, service.profileId()));
    if (deletion == null) return;
    try {
      store.deleteVersion(claim.versionId());
      repository.completeVectorDeletion(deletion, service.profileId());
    } catch (Exception e) {
      LOG.warn("在途向量写入删除补偿待重试 indexId={} type={}", claim.id(), e.getClass().getSimpleName());
    }
  }

  private void cleanupDeleted() {
    transaction.executeWithoutResult(tx -> repository.stageDeletedVectorIndexes());
    for (var row : repository.vectorDeletionBatch(service.profileId())) {
      try {
        store.deleteVersion(row.versionId());
        repository.completeVectorDeletion(row, service.profileId());
      } catch (Exception e) {
        LOG.warn("向量删除补偿待重试 indexId={} type={}", row.id(), e.getClass().getSimpleName());
      }
    }
  }
}
