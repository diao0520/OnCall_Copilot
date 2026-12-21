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
