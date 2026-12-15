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

import io.oncall.alert.platform.WorkerSchedulers;
import java.util.*;
import org.slf4j.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class KnowledgeWorker {
  private static final Logger LOG = LoggerFactory.getLogger(KnowledgeWorker.class);
  private final KnowledgeRepository repository;
  private final MarkdownChunker chunker;
  private final TransactionTemplate transaction;
  private final boolean enabled;

  public KnowledgeWorker(
      KnowledgeRepository repository,
      MarkdownChunker chunker,
      PlatformTransactionManager manager,
      KnowledgeProperties properties) {
    this.repository = repository;
    this.chunker = chunker;
    this.transaction = new TransactionTemplate(manager);
    this.enabled = properties.workerEnabled();
  }

  @Scheduled(
      scheduler = WorkerSchedulers.BACKGROUND,
      fixedDelayString = "${oncall.knowledge.worker-delay-ms:500}")
  public void scheduled() {
    if (enabled)
      try {
        dispatch();
      } catch (Exception e) {
        LOG.warn("知识任务调度失败 type={}", e.getClass().getSimpleName());
      }
  }

  public void dispatch() {
    for (int batch = 0; batch < 10; batch++) {
      var claim = transaction.execute(tx -> repository.claimIngestion());
      if (claim == null) return;
      try {
        if (!stage(claim, DocumentStatus.PARSING)) continue;
        if (claim.content().isBlank()) throw new IllegalArgumentException("EMPTY_CONTENT");
        if (!stage(claim, DocumentStatus.CHUNKING)) continue;
        var chunks = chunker.split(claim.content());
        if (chunks.isEmpty() || chunks.size() > 200)
          throw new IllegalArgumentException("CHUNK_LIMIT");
        transaction.executeWithoutResult(tx -> repository.completeIngestion(claim, chunks));
      } catch (Exception e) {
        fail(claim, e);
      }
    }
  }

  private boolean stage(KnowledgeRepository.IngestionClaim claim, DocumentStatus state) {
    return Boolean.TRUE.equals(
        transaction.execute(tx -> repository.advanceIngestion(claim, state)));
  }

  private void fail(KnowledgeRepository.IngestionClaim claim, Exception error) {
    String code =
        error instanceof IllegalArgumentException
            ? "INVALID_MARKDOWN_OR_CHUNK_LIMIT"
            : "CHUNKING_FAILED";
    LOG.warn("知识切片失败 taskId={} type={}", claim.taskId(), error.getClass().getSimpleName());
    transaction.executeWithoutResult(tx -> repository.failIngestion(claim, code));
  }
}
